package com.puzzlesolver.app.insideout

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.puzzlesolver.core.image.RgbImage
import com.puzzlesolver.core.puzzle.insideout.InsideOutRoom
import com.puzzlesolver.core.puzzle.insideout.RingColour
import com.puzzlesolver.core.puzzle.insideout.RingReader
import com.puzzlesolver.core.puzzle.insideout.RoomScan
import com.puzzlesolver.spell.InsideOutBoard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The host's scan of the room: the camera's frames read one after another ([RingReader]), each
 * display taken as it settles ([RoomScan]) and handed over at once for the lobby.
 *
 * **What was seen is kept** under `files/insideout/` on the phone: the frame each display was
 * taken from, some of those that would not read, and what was measured. The bands' colours
 * have only been guessed at, so the first scans in the room are what will set them right.
 */
class InsideOutScanner(
    context: Context,
    private val displayDegrees: () -> Int,
    /** A display's bands, as the lobby spells them, on the main thread. */
    private val onTaken: (Int, String) -> Unit,
) {
    data class State(
        val open: Boolean = false,
        val preview: ImageBitmap? = null,
        /** The display being looked for; null once all are in. */
        val current: Int? = 0,
        /** The last display is taken and still in view: time to turn to the next. */
        val leaving: Boolean = false,
        /** The bands taken in this scan, by display; null for one not taken yet. */
        val taken: List<String?> = List(InsideOutRoom.DISPLAYS) { null },
        /** The display in view as read now: its corners in the preview's pixels, x then y, and its bands. */
        val corners: FloatArray? = null,
        val reading: String? = null,
        /** Why nothing is being read, for the player; null when it is. */
        val hint: String? = null,
        val error: String? = null,
    )

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val files = Executors.newSingleThreadExecutor()
    private val reader = RingReader()
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var camera: InsideOutCamera? = null

    /** Starts a scan of the whole room from the north wall, with the colours of [pool] in play. */
    fun start(pool: String) {
        stop()
        val run = Run(pool)
        _state.value = State(open = true)
        camera = InsideOutCamera(app, displayDegrees, run::onFrame, onError = { why ->
            main.post { if (camera != null && this.run === run) _state.value = _state.value.copy(error = why) }
        }).also {
            run.camera = it
            this.run = run
            it.start()
        }
    }

    fun stop() {
        camera?.close()
        camera = null
        run = null
        if (_state.value.open) _state.value = State()
    }

    /** Looks at [display] next, taken already or not. */
    fun aim(display: Int) {
        run?.let { synchronized(it.scan) { it.scan.aim(display) } }
    }

    fun release() {
        stop()
        files.shutdown()
    }

    @Volatile
    private var run: Run? = null

    /** One scan, its frames all on the camera's thread. */
    private inner class Run(pool: String) {
        val scan = RoomScan()
        var camera: InsideOutCamera? = null
        private val colours = pool.map { COLOURS.getValue(it) }
        private val dir = File(app.getExternalFilesDir(null), "$DIR/${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}")
        private var settling = 0
        private var missed = 0
        private var lastMiss = 0L

        fun onFrame(image: RgbImage) {
            if (run !== this) return
            val result = reader.read(image)
            if (settling > 0) settling-- else {
                val factor = InsideOutCamera.lightFactor(result.peak)
                if (factor != 1.0) {
                    camera?.scaleLight(factor, result.inView)
                    settling = SETTLE
                }
            }
            val read = result.read
            val named = read?.colours(colours)
            val at: Int?
            val next: Int?
            val leaving: Boolean
            synchronized(scan) {
                at = scan.onPhoto(named, result.inView)
                next = scan.current
                leaving = scan.leaving
            }
            val spelt = named?.let(::spell)
            if (at != null && spelt != null) {
                Log.i(TAG, "${InsideOutPlans.NAMES[at]}: $spelt ${describe(read)}")
                keep(image, "${at + 1}-${InsideOutPlans.NAMES[at]}", "$spelt ${describe(read)}")
                main.post { if (run === this) onTaken(at, spelt) }
            } else if (result.inView && spelt == null) {
                miss(image, result.failure.ifEmpty { "colour not told: ${read?.let(::describe)}" })
            }
            val hint = when {
                spelt != null -> null
                read != null -> "Can't tell a ring's colour yet. Hold still."
                result.inView -> "Hold still, square on to the screen."
                result.failure == RingReader.CUT_OFF -> "Step back: the rings run off the edge."
                result.failure == RingReader.TOO_FAR -> "Move closer."
                else -> "Point the camera at the display."
            }
            val preview = preview(image)
            main.post {
                if (run !== this) return@post
                val was = _state.value
                _state.value = was.copy(
                    preview = preview,
                    current = next,
                    leaving = leaving,
                    taken = if (at != null) was.taken.toMutableList().also { it[at] = spelt } else was.taken,
                    corners = read?.corners?.let { c -> FloatArray(8) { (c[it] / PREVIEW_STEP).toFloat() } },
                    reading = spelt,
                    hint = hint,
                )
            }
        }

        private fun miss(image: RgbImage, why: String) {
            val now = System.currentTimeMillis()
            if (missed >= MOST_MISSES || now - lastMiss < MISS_EVERY_MS) return
            lastMiss = now
            missed++
            Log.i(TAG, "not read: $why")
            keep(image, "missed-%02d".format(missed), why)
        }

        private fun keep(image: RgbImage, name: String, about: String) {
            files.execute {
                try {
                    dir.mkdirs()
                    val bitmap = Bitmap.createBitmap(image.toArgb(), image.width, image.height, Bitmap.Config.ARGB_8888)
                    File(dir, "$name.jpg").outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                    File(dir, "read.txt").appendText("$name: $about\n")
                } catch (e: Exception) {
                    // Losing the copy costs a replay, never the scan.
                    Log.w(TAG, "could not keep a frame", e)
                }
            }
        }
    }

    private fun describe(read: RingReader.Read?): String =
        read?.bands?.joinToString(" ", prefix = "fit %.2f ".format(read.fit)) {
            if (it.lit) "h%.0f s%.2f v%.0f".format(it.hue, it.saturation, it.level) else "-"
        }.orEmpty()

    private fun preview(image: RgbImage): ImageBitmap {
        val w = image.width / PREVIEW_STEP
        val h = image.height / PREVIEW_STEP
        val pixels = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val i = (y * PREVIEW_STEP * image.width + x * PREVIEW_STEP) * 3
            pixels[y * w + x] = (0xFF shl 24) or ((image.data[i].toInt() and 0xFF) shl 16) or
                ((image.data[i + 1].toInt() and 0xFF) shl 8) or (image.data[i + 2].toInt() and 0xFF)
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888).asImageBitmap()
    }

    companion object {
        private const val TAG = "InsideOutScan"
        private const val DIR = "insideout"
        private const val PREVIEW_STEP = 2

        /** Frames for a new exposure to reach the sensor and come back. */
        private const val SETTLE = 6
        private const val MOST_MISSES = 30
        private const val MISS_EVERY_MS = 2_000L

        /** The lobby's letters as colours: red is G there. */
        val COLOURS: Map<Char, RingColour> = mapOf(
            'B' to RingColour.BLUE,
            'O' to RingColour.ORANGE,
            'P' to RingColour.PINK,
            'G' to RingColour.RED,
            'N' to RingColour.BROWN,
        )
        private val LETTERS = COLOURS.entries.associate { (letter, colour) -> colour to letter }

        /** Bands as read, inner first, as the lobby spells them; a band not lit is one not used. */
        fun spell(bands: List<RingColour?>): String =
            String(CharArray(bands.size) { i -> bands[i]?.let { LETTERS.getValue(it) } ?: InsideOutBoard.UNSET })
    }
}
