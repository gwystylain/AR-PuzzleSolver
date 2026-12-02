package com.puzzlesolver.app.spot

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.puzzlesolver.core.image.RgbImage
import com.puzzlesolver.core.puzzle.spot.SpotFinder
import com.puzzlesolver.spell.SpotBoard
import com.puzzlesolver.spell.SpotPhoto
import com.puzzlesolver.spell.SpotResult
import com.puzzlesolver.spell.client.Room
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Spot played as a lobby on the Spellinator server: the host takes the photos and compares
 * them, and everyone else in the lobby sees the answer on their own phone.
 *
 * On the host's phone it passes the round on as it goes -- each photo kept as a count, then
 * the answer once the photos are compared, then the pictures -- through the functions it is
 * given, which are the lobby session's. Outside a lobby, or on a phone that is not its host,
 * [hosting] says so and nothing is made or sent.
 *
 * **The pictures are not the photos.** In the room the link can be 50 KB/s, and seven whole
 * photos as JPEGs were 660 KB: a quarter of a minute up and as long again down, with every
 * one of them arriving at the end. But every photo is the same picture but for one thing.
 * So each photo goes as the part of it round its difference only, at full resolution -- a
 * few KB as WebP -- and the picture itself goes once, as the background: the photos'
 * per-pixel median, which is the picture with none of the differences in it, smaller and
 * coarser since it only has to say where things are. 40 to 70 KB a round, the crops first.
 *
 * On everyone else's phone it fetches those as the server says it has them, one at a time,
 * crops first, into [pictures]; the results screen lays each photo's crop over the background
 * where it belongs and draws the box on it.
 */
class SpotLobby(
    private val setTaken: (Int) -> Unit,
    private val setResult: (SpotResult?) -> Unit,
    private val putPicture: (String, Int, ByteArray) -> Unit,
    private val fetchPicture: suspend (String, Int) -> ByteArray?,
    /** This phone is the host of a Spot lobby, so its round is the lobby's. */
    private val hosting: () -> Boolean,
) {
    /** The lobby's answer's pictures as fetched so far. */
    data class Pictures(
        /** The round they are of; null before there is an answer. */
        val round: String? = null,
        /** Each photo's crop round its difference, photo by photo. */
        val crops: List<ImageBitmap?> = emptyList(),
        /** The picture with no difference in it, which the crops are laid over. */
        val background: ImageBitmap? = null,
        /** This phone took the round itself, so has its own pictures and fetches none. */
        val own: Boolean = false,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _pictures = MutableStateFlow(Pictures())
    val pictures: StateFlow<Pictures> = _pictures.asStateFlow()

    // Main thread only.
    private val own = HashSet<String>()
    private var room: Room? = null
    private var fetcher: Job? = null

    // --- The host's round ----------------------------------------------------

    fun kept(number: Int) = setTaken(number)

    /**
     * Sends the answer at once, then each photo's crop as soon as it is made, then the
     * background: in that order, since the crops are what a player is looking for.
     */
    fun found(round: String, result: SpotFinder.Result) {
        own += round
        if (!hosting()) return
        setResult(resultOf(round, result))
        val compared = result.photos.filter { usable(it) }
        scope.launch {
            for (photo in compared) {
                val screen = photo.screen ?: continue
                val rect = cropRect(photo.differences.first(), screen.width, screen.height)
                val started = System.nanoTime()
                val bytes = withContext(Dispatchers.Default) { webp(bitmap(crop(screen, rect)), CROP_QUALITY) } ?: continue
                Log.i(TAG, "crop ${photo.index} of $round: ${bytes.size} bytes in ${(System.nanoTime() - started) / 1_000_000} ms")
                putPicture(round, photo.index, bytes)
            }
            val started = System.nanoTime()
            val bytes = withContext(Dispatchers.Default) {
                val middle = median(compared.mapNotNull { it.screen }) ?: return@withContext null
                val full = bitmap(middle)
                // The longer side, so a screen photographed sideways is not sent twice the size.
                val scale = min(1f, BACKGROUND_SIDE.toFloat() / max(full.width, full.height))
                val small = Bitmap.createScaledBitmap(full, (full.width * scale).roundToInt(), (full.height * scale).roundToInt(), true)
                if (small !== full) full.recycle()
                webp(small, BACKGROUND_QUALITY)
            } ?: return@launch
            Log.i(TAG, "background of $round: ${bytes.size} bytes in ${(System.nanoTime() - started) / 1_000_000} ms")
            putPicture(round, SpotBoard.BACKGROUND, bytes)
        }
    }

    /** A new round, for everyone. */
    fun reset() = setResult(null)

    // --- Everyone else's ----------------------------------------------------

    /** Called on every change of the lobby: fetches whatever of the answer has come and is not here. */
    fun onRoom(room: Room?) {
        this.room = room
        val result = room?.spotResult
        if (result == null) {
            if (_pictures.value != Pictures()) _pictures.value = Pictures()
            return
        }
        if (result.round in own) {
            if (_pictures.value.round != result.round) _pictures.value = Pictures(result.round, own = true)
            return
        }
        if (_pictures.value.round != result.round) {
            _pictures.value = Pictures(result.round, List(result.photos.size) { null })
        }
        if (fetcher?.isActive != true) fetcher = scope.launch { fetchAll() }
    }

    /**
     * Fetches, one at a time, every picture the lobby has and this phone has not: the crops
     * in photo order, then the background. Ends when there is nothing more to fetch for now;
     * the next change of the lobby starts it again.
     */
    private suspend fun fetchAll() {
        while (true) {
            val room = room ?: return
            val result = room.spotResult ?: return
            if (result.round in own) return
            val shown = _pictures.value
            if (shown.round != result.round) return
            val next = result.photos.indices.firstOrNull { k ->
                result.photos[k].crop != null && room.spotPictures and (1 shl k) != 0 && shown.crops.getOrNull(k) == null
            } ?: SpotBoard.BACKGROUND.takeIf { room.spotPictures and (1 shl it) != 0 && shown.background == null }
                ?: return
            if (!fetch(result.round, next)) return
        }
    }

    /**
     * One picture, tried again -- a second or two apart, then five -- while its round is the
     * lobby's, up to [FETCH_GIVE_UP_MILLIS]. False when it could not be had.
     */
    private suspend fun fetch(round: String, picture: Int): Boolean {
        var wait = 500L
        val started = System.currentTimeMillis()
        while (System.currentTimeMillis() - started < FETCH_GIVE_UP_MILLIS) {
            val bytes = fetchPicture(round, picture)
            val image = bytes?.let { withContext(Dispatchers.Default) { decode(it) } }
            val shown = _pictures.value
            if (shown.round != round) return false
            if (image != null) {
                _pictures.value = if (picture == SpotBoard.BACKGROUND) {
                    shown.copy(background = image)
                } else {
                    shown.copy(crops = shown.crops.toMutableList().also { if (picture in it.indices) it[picture] = image })
                }
                return true
            }
            delay(wait)
            wait = (wait * 2).coerceAtMost(5_000)
        }
        Log.w(TAG, "picture $picture of $round could not be fetched")
        return false
    }

    fun release() {
        scope.cancel()
    }

    companion object {
        private const val TAG = "SpotLobby"
        private const val FETCH_GIVE_UP_MILLIS = 120_000L

        /**
         * A crop is its box and three quarters again of it on every side -- enough of what is
         * round the difference to find it by -- and at least [CROP_LEAST] pixels each way.
         */
        private const val CROP_PAD = 0.75f
        private const val CROP_LEAST = 64

        /** WebP quality of a crop: the difference itself, so kept fine. A few KB each. */
        private const val CROP_QUALITY = 80

        /**
         * The background's longer side and WebP quality: it only has to say where things are,
         * the crops carry the detail. 17 to 28 KB on the rounds of 2026-11-24.
         */
        private const val BACKGROUND_SIDE = 640
        private const val BACKGROUND_QUALITY = 50

        /** A photo that was compared and has its difference: what gets a crop and goes into the background. */
        private fun usable(p: SpotFinder.Photo): Boolean = p.screen != null && p.note == null && p.differences.isNotEmpty()

        /**
         * The lobby's answer for a round compared on this phone: each photo's one box and its
         * crop's place, to the thousandth of the screen -- what a socket message has room
         * for -- or why it was left out; and the screen's shape.
         */
        fun resultOf(round: String, result: SpotFinder.Result): SpotResult {
            val screen = result.photos.firstOrNull { usable(it) }?.screen
            return SpotResult(
                round,
                result.photos.take(SpotBoard.PHOTOS).map { p ->
                    val d = p.differences.firstOrNull()
                    val s = p.screen
                    when {
                        s == null -> SpotPhoto(note = SpotBoard.LOST)
                        p.note == SpotFinder.NOTE_BLANK -> SpotPhoto(note = SpotBoard.BLANK)
                        p.note != null -> SpotPhoto(note = SpotBoard.UNLINED)
                        d == null -> SpotPhoto()
                        else -> {
                            val r = cropRect(d, s.width, s.height)
                            SpotPhoto(
                                listOf(thousandth(d.left), thousandth(d.top), thousandth(d.right), thousandth(d.bottom)),
                                d.faint,
                                crop = listOf(r[0].toFloat() / s.width, r[1].toFloat() / s.height, r[2].toFloat() / s.width, r[3].toFloat() / s.height)
                                    .map { thousandth(it) },
                            )
                        }
                    }
                },
                aspect = screen?.let { (it.width.toFloat() / it.height * 1000).roundToInt() / 1000f } ?: 0f,
            )
        }

        /** Where a difference's crop is, in pixels of a [w] by [h] screen: left, top, right, bottom. */
        fun cropRect(d: SpotFinder.Difference, w: Int, h: Int): IntArray {
            val left = d.left * w
            val top = d.top * h
            val right = d.right * w
            val bottom = d.bottom * h
            val padX = max((right - left) * CROP_PAD, CROP_LEAST.toFloat())
            val padY = max((bottom - top) * CROP_PAD, CROP_LEAST.toFloat())
            val x0 = (left - padX).toInt().coerceIn(0, w - 1)
            val y0 = (top - padY).toInt().coerceIn(0, h - 1)
            val x1 = (right + padX).roundToInt().coerceIn(x0 + 1, w)
            val y1 = (bottom + padY).roundToInt().coerceIn(y0 + 1, h)
            return intArrayOf(x0, y0, x1, y1)
        }

        /** The part of [image] inside [rect], as left, top, right, bottom. */
        fun crop(image: RgbImage, rect: IntArray): RgbImage {
            val w = rect[2] - rect[0]
            val h = rect[3] - rect[1]
            val out = RgbImage(w, h)
            for (y in 0 until h) {
                System.arraycopy(image.data, ((rect[1] + y) * image.width + rect[0]) * 3, out.data, y * w * 3, w * 3)
            }
            return out
        }

        /**
         * The per-pixel median of [images] -- every one the same size; the most common size is
         * taken if they are not. Each photo differs from the others in one thing, so this is
         * the picture with none of the differences in it. Null with none to take it of.
         */
        fun median(images: List<RgbImage>): RgbImage? {
            val size = images.groupingBy { it.width to it.height }.eachCount().maxByOrNull { it.value }?.key ?: return null
            val same = images.filter { it.width == size.first && it.height == size.second }
            val n = same.size
            val out = RgbImage(size.first, size.second)
            val values = IntArray(n)
            for (i in out.data.indices) {
                for (k in 0 until n) {
                    // Insertion sort, kept as it goes: seven values at most.
                    val v = same[k].data[i].toInt() and 0xFF
                    var j = k - 1
                    while (j >= 0 && values[j] > v) {
                        values[j + 1] = values[j]
                        j--
                    }
                    values[j + 1] = v
                }
                out.data[i] = (if (n % 2 == 1) values[n / 2] else (values[n / 2 - 1] + values[n / 2]) / 2).toByte()
            }
            return out
        }

        /** Back from the lobby's answer to what the results screen draws. */
        fun shown(result: SpotResult, pictures: Pictures): List<SpotController.Shown> =
            result.photos.mapIndexed { k, p ->
                val box = p.box
                val note = when (p.note) {
                    SpotBoard.BLANK -> SpotFinder.NOTE_BLANK
                    SpotBoard.UNLINED -> SpotFinder.NOTE_UNLINED
                    else -> null
                }
                // A photo left out has no picture here: the background would show a picture
                // where it had none, or one it could not be lined up with.
                val pictured = p.note == null && p.crop != null
                SpotController.Shown(
                    image = if (pictured) pictures.background else null,
                    differences = if (box == null) emptyList() else listOf(SpotFinder.Difference(box[0], box[1], box[2], box[3], 0f, p.faint)),
                    note = note,
                    coming = pictured && pictures.background == null,
                    crop = if (pictured) pictures.crops.getOrNull(k) else null,
                    cropRect = p.crop,
                    aspect = result.aspect,
                )
            }

        private fun thousandth(v: Float): Float = ((v * 1000).roundToInt() / 1000f).coerceIn(0f, 1f)

        private fun bitmap(image: RgbImage): Bitmap =
            Bitmap.createBitmap(image.toArgb(), image.width, image.height, Bitmap.Config.ARGB_8888)

        @Suppress("DEPRECATION")
        private fun webp(bitmap: Bitmap, quality: Int): ByteArray? = try {
            val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
            val bytes = ByteArrayOutputStream().also { bitmap.compress(format, quality, it) }.toByteArray()
            bitmap.recycle()
            bytes.takeIf { it.size <= SpotBoard.MAX_PICTURE_BYTES }
        } catch (e: Exception) {
            Log.w(TAG, "could not make a picture", e)
            null
        }

        private fun decode(bytes: ByteArray): ImageBitmap? =
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }
}
