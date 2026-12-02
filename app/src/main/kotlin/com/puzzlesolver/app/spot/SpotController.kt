package com.puzzlesolver.app.spot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.puzzlesolver.core.image.RgbImage
import com.puzzlesolver.core.puzzle.spot.ScreenLocator
import com.puzzlesolver.core.puzzle.spot.SpotFinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One round of Spot: seven photos taken, then compared.
 *
 * Each photo is checked the moment it is taken -- is the screen in it, and is there a
 * picture on it -- because that is the one moment it can still be retaken: the room moves
 * on to the next picture a few seconds later. A photo without the screen in it is not
 * kept, nor one of the plain green screen the room shows between pictures, and the user
 * is told why while the picture is still up.
 *
 * Every round is also written to the phone, under `files/spot/`, as the photos taken and
 * a line per photo of what was found. Not for the user: for the next time a round comes
 * out wrong, so that it can be replayed at a desk (`SpotReplay`) rather than described.
 *
 * [take] asks the camera for its next frame; the pipeline answers on its own thread, and
 * everything heavier than a hand-off runs on one worker thread of its own, so the
 * [ScreenLocator] -- which reuses its buffers -- is only ever used from one thread.
 *
 * [hold] keeps the camera's exposure where it is from the round's first photo until
 * Reset, so every photo of a round is taken at the same exposure. See
 * `ScanPipeline.spotExposureHeld` for what happened when it was not.
 *
 * [onKept], [onFound] and [onReset] tell a lobby what the round is doing -- see
 * [SpotLobby] -- and are all called on the main thread.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SpotController(
    context: Context,
    private val take: ((RgbImage?) -> Unit) -> Unit,
    private val hold: (Boolean) -> Unit = {},
) {
    enum class Phase { TAKING, FINDING, DONE }

    /** One photo's answer, ready to draw. */
    class Shown(
        /** The straightened screen; null when it was not found in this photo. */
        val image: ImageBitmap?,
        val differences: List<SpotFinder.Difference>,
        /** Why the photo was left out of the comparison, when it was. */
        val note: String? = null,
        /** The picture is on its way from the lobby's host, so [image] is not there yet. */
        val coming: Boolean = false,
        /**
         * From a lobby: the photo round its difference, laid over [image] -- which is then the
         * round's background, the picture with no difference in it -- at [cropRect].
         */
        val crop: ImageBitmap? = null,
        /** Where [crop] goes: left, top, right, bottom, each a fraction of the screen. */
        val cropRect: List<Float>? = null,
        /** The screen's width over its height, for laying the card out before [image] comes; 0 if not known. */
        val aspect: Float = 0f,
    )

    data class State(
        val phase: Phase = Phase.TAKING,
        /** The screen from each photo kept so far, straightened on its outline. */
        val thumbnails: List<ImageBitmap> = emptyList(),
        /** A photo has been asked for and not yet checked. */
        val busy: Boolean = false,
        /** Why the last photo was not kept, until the next one is. */
        val message: String? = null,
        val results: List<Shown> = emptyList(),
        val status: String = "",
        /** The round's name once compared: the folder it is kept in on the phone. */
        val round: String? = null,
    ) {
        val target: Int get() = SpotFinder.PHOTOS
    }

    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val worker = Dispatchers.Default.limitedParallelism(1)
    private val locator = ScreenLocator()
    /** Logs each step of lining the photos up, so a round that comes out wrong says where. */
    private val finder = SpotFinder(log = { Log.i(TAG, it) })

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** A photo was kept: how many of the round there are now. */
    var onKept: (Int) -> Unit = {}

    /** The round's photos are compared: the round's name, and what was found. */
    var onFound: (String, SpotFinder.Result) -> Unit = { _, _ -> }

    /** The round was thrown away. */
    var onReset: () -> Unit = {}

    // Main thread only. The worker is handed copies.
    private val photos = ArrayList<RgbImage>()
    private val screens = ArrayList<ScreenLocator.Screen>()
    private var round: File? = null

    /**
     * Bumped by [reset]. Anything that finishes for an earlier round -- a photo still being
     * checked, a comparison still running -- finds it changed and drops its result, so a
     * Reset mid-way is a clean start and not a race.
     */
    private var generation = 0

    fun takePhoto() {
        val s = _state.value
        if (s.phase != Phase.TAKING || s.busy) return
        val gen = generation
        _state.update { it.copy(busy = true, message = null) }
        // A camera that never answers must not leave the shutter dead.
        val watchdog = scope.launch {
            delay(SHOT_TIMEOUT_MS)
            if (gen == generation && _state.value.busy) {
                _state.update { it.copy(busy = false, message = "The camera did not answer; try again") }
            }
        }
        take { frame ->
            scope.launch {
                watchdog.cancel()
                if (gen != generation) return@launch
                if (frame == null) {
                    _state.update { it.copy(busy = false, message = "No camera frame; try again") }
                    return@launch
                }
                keep(frame, gen)
            }
        }
    }

    /**
     * Debug: takes a round's photos from [files] -- `1.jpg` on, as a round is kept on the
     * phone -- instead of the camera, one after another as if the shutter had been tapped
     * for each. For trying a round, alone or as a lobby's host, with no screen to point at.
     * Not saved as a round of its own.
     */
    fun replay(files: List<File>) {
        reset()
        val gen = generation
        scope.launch {
            for (file in files) {
                if (gen != generation || _state.value.phase != Phase.TAKING) return@launch
                val frame = withContext(worker) { decode(file) }
                if (frame == null) {
                    Log.w(TAG, "replay: could not read ${file.name}")
                    continue
                }
                _state.update { it.copy(busy = true, message = null) }
                // Not kept on the phone again: it is a copy of a round that already is.
                keep(frame, gen, store = false)
            }
        }
    }

    private fun decode(file: File): RgbImage? {
        val bitmap = BitmapFactory.decodeFile(file.path) ?: return null
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val image = RgbImage(bitmap.width, bitmap.height)
        for (i in pixels.indices) {
            val p = pixels[i]
            image.set(i % bitmap.width, i / bitmap.width, (p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF)
        }
        bitmap.recycle()
        return image
    }

    private suspend fun keep(frame: RgbImage, gen: Int, store: Boolean = true) {
        val checked = withContext(worker) {
            val screen = locator.locate(frame.luma())
            val detail = screen?.let { finder.detail(frame, it) } ?: 0f
            Checked(
                screen,
                screen?.let { bitmap(finder.straighten(frame, it, THUMBNAIL_WIDTH)) },
                locator.lastFailure,
                screen != null && finder.hasPicture(frame, screen),
                detail,
            )
        }
        if (gen != generation) return
        val screen = checked.screen
        if (screen == null || checked.thumbnail == null) {
            Log.i(TAG, "photo not kept: ${checked.failure}")
            _state.update {
                it.copy(busy = false, message = "Couldn't find the whole screen in that one (${checked.failure}). Take it again.")
            }
            return
        }
        if (!checked.picture) {
            Log.i(TAG, "photo not kept: no picture on the screen (detail %.1f)".format(Locale.US, checked.detail))
            _state.update {
                it.copy(busy = false, message = "There's no picture on the screen in that one. Take it when the picture is up.")
            }
            return
        }
        photos.add(frame)
        screens.add(screen)
        val number = photos.size
        if (number == 1) hold(true)
        if (store) save(frame, number)
        Log.i(TAG, "photo $number of ${SpotFinder.PHOTOS} kept")
        _state.update { it.copy(busy = false, thumbnails = it.thumbnails + checked.thumbnail) }
        onKept(number)
        if (number >= SpotFinder.PHOTOS) find(gen)
    }

    private class Checked(
        val screen: ScreenLocator.Screen?,
        val thumbnail: ImageBitmap?,
        val failure: String,
        val picture: Boolean,
        val detail: Float,
    )

    private fun find(gen: Int) {
        _state.update { it.copy(phase = Phase.FINDING) }
        val taken = photos.toList()
        val found = screens.toList()
        val dir = round
        val name = dir?.name ?: STAMP.format(Date())
        scope.launch {
            val shown = withContext(worker) {
                val result = finder.find(taken, found)
                Log.i(TAG, "${result.status} in ${result.millis} ms")
                dir?.let { writeReport(it, result) }
                result to result.photos.map { p -> Shown(p.screen?.let { bitmap(it) }, p.differences, p.note) }
            }
            if (gen != generation) return@launch
            _state.update { it.copy(phase = Phase.DONE, results = shown.second, status = shown.first.status, round = name) }
            onFound(name, shown.first)
        }
    }

    /** Throws the round away and starts a new one, whatever it was doing. */
    fun reset() {
        generation++
        photos.clear()
        screens.clear()
        round = null
        hold(false)
        _state.value = State()
        Log.i(TAG, "reset")
        onReset()
    }

    fun release() {
        scope.cancel()
    }

    // --- Keeping the round ----------------------------------------------

    private fun save(frame: RgbImage, number: Int) {
        val dir = round ?: File(app.getExternalFilesDir(null), "spot/" + STAMP.format(Date())).also {
            round = it
        }
        scope.launch(worker) {
            try {
                dir.mkdirs()
                val b = Bitmap.createBitmap(frame.toArgb(), frame.width, frame.height, Bitmap.Config.ARGB_8888)
                File(dir, "$number.jpg").outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
                b.recycle()
            } catch (e: Exception) {
                // Losing the copy costs a replay, never the round.
                Log.w(TAG, "could not save photo $number", e)
            }
        }
    }

    private fun writeReport(dir: File, result: SpotFinder.Result) {
        try {
            dir.mkdirs()
            File(dir, "found.txt").writeText(
                buildString {
                    appendLine("${result.status} in ${result.millis} ms")
                    for (p in result.photos) {
                        append("${p.index + 1}.jpg: ")
                        appendLine(
                            when {
                                p.screen == null -> "screen not found"
                                p.note != null -> "left out: ${p.note}"
                                p.differences.isEmpty() -> "no difference"
                                p.differences[0].faint -> p.differences.joinToString { d ->
                                    "[%.3f,%.3f - %.3f,%.3f] %.0f".format(Locale.US, d.left, d.top, d.right, d.bottom, d.score)
                                } + " faint"
                                else -> p.differences.joinToString { d ->
                                    "[%.3f,%.3f - %.3f,%.3f] %.0f".format(Locale.US, d.left, d.top, d.right, d.bottom, d.score)
                                }
                            }
                        )
                    }
                }
            )
        } catch (e: Exception) {
            Log.w(TAG, "could not write the round's report", e)
        }
    }

    private fun bitmap(image: RgbImage): ImageBitmap =
        Bitmap.createBitmap(image.toArgb(), image.width, image.height, Bitmap.Config.ARGB_8888).asImageBitmap()

    private companion object {
        const val TAG = "SpotController"

        /**
         * Long enough for a camera mid-retune, and for a round's first photo to wait out the
         * meter (3.5 s at most); short enough that a dead one is noticed.
         */
        const val SHOT_TIMEOUT_MS = 5_000L

        const val THUMBNAIL_WIDTH = 320
        const val JPEG_QUALITY = 92

        val STAMP = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
    }
}
