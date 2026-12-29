package com.puzzlesolver.app.undercover

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.puzzlesolver.app.frame.CameraTuning
import com.puzzlesolver.core.image.RgbImage
import com.puzzlesolver.core.puzzle.undercover.UndercoverScanner
import com.puzzlesolver.core.puzzle.undercover.UndercoverSolver
import com.puzzlesolver.core.puzzle.undercover.UndercoverWall
import com.puzzlesolver.spell.LinkBoard
import com.puzzlesolver.spell.UndercoverBoard
import com.puzzlesolver.spell.UndercoverFit
import com.puzzlesolver.spell.UndercoverResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.PrintWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The host's scan of the Undercover wall: pan it once, end to end, and hand the lobby the
 * boards and where the shape is hidden in them ([onScanned]). Worked out here and sent whole,
 * so every other phone only draws it.
 *
 * As Link's ([com.puzzlesolver.app.link.LinkController]): frames arrive on the pipeline's
 * solver thread through [onFrame], the scanner lives on that thread alone, and each scan is
 * kept under `files/undercover/<date-time>/` -- the frames, what the scanner made of each
 * (`scan.txt`), and the answer (`board.txt`) -- to be replayed at a desk (`UndercoverReplay`).
 */
class UndercoverController(
    context: Context,
    /** The live camera's dials, when there is a camera. */
    private val tuning: () -> CameraTuning?,
) {
    enum class Phase { AIMING, SCANNING, DONE }

    data class State(
        val phase: Phase = Phase.AIMING,
        val message: String = "Stand back until the wall's full height is in view",
        val inView: Int = 0,
        val boards: Int = 0,
        val shapeSeen: Boolean = false,
        val found: Boolean = false,
        val lostTrack: Boolean = false,
        /** Why the last scan came to nothing, until the next one starts. */
        val problem: String? = null,
        /** The wall and answer as read so far: growing while scanning, final once done. */
        val result: UndercoverResult? = null,
        /** What the camera is doing. */
        val camera: String = "",
    )

    private val app = context.applicationContext

    /** Called with the answer once a scan is done, on the solver thread. */
    @Volatile
    var onScanned: ((UndercoverResult) -> Unit)? = null

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    // Solver thread only.
    private val scanner = UndercoverScanner(log = { if (scanning) scanText?.println(it) })
    private var scanning = false
    private var lastSnapshotNanos = 0L
    private var aimingSinceNanos = 0L
    private var scanDir: File? = null
    private var scanText: PrintWriter? = null
    private var framesText: PrintWriter? = null
    private var savedFrames = 0
    private var unsavedFrames = 0

    private val startRequested = AtomicBoolean(false)
    private val finishRequested = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)

    private val writer = ThreadPoolExecutor(
        2, 2, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(WRITE_QUEUE), ThreadPoolExecutor.DiscardPolicy(),
    )

    // --- From the screen ---------------------------------------------------

    fun startScan() {
        if (_state.value.phase != Phase.AIMING) return
        startRequested.set(true)
        _state.update { it.copy(phase = Phase.SCANNING, message = "Pan slowly to the other end", problem = null) }
        Log.i(TAG, "scan requested")
    }

    /** Ends the scan where it is and hands on what was read. */
    fun finishScan() {
        if (_state.value.phase == Phase.SCANNING) finishRequested.set(true)
    }

    /** Back to aiming, whatever was happening. */
    fun rescan() {
        cancelRequested.set(true)
        finishRequested.set(false)
        _state.update { State(camera = it.camera) }
        Log.i(TAG, "rescan")
    }

    /** Shows [wall] as though it had just been scanned. */
    fun showBoard(wall: UndercoverWall) {
        cancelRequested.set(true)
        val result = resultOf(wall)
        Log.i(TAG, "board shown by hand: ${describe(result)}")
        _state.update { it.copy(phase = Phase.DONE, result = result, problem = null) }
        onScanned?.invoke(result)
    }

    /** One stop either way on the camera, for a room the preset gets wrong. */
    fun nudgeExposure(brighter: Boolean) {
        val t = tuning() ?: return
        if (if (brighter) t.brighter() else t.darker()) Log.i(TAG, "exposure ${if (brighter) "up" else "down"}: ${t.describeRequest()}")
    }

    fun release() {
        writer.shutdown()
    }

    // --- From the solver thread ----------------------------------------------

    /** One camera frame, upright. The frame is the caller's again once this returns. */
    fun onFrame(frame: RgbImage, timestampNanos: Long) {
        if (cancelRequested.getAndSet(false)) {
            closeScan()
            scanning = false
            scanner.reset()
        }
        if (startRequested.getAndSet(false)) {
            scanner.reset()
            scanning = true
            openScan()
        }

        val progress = scanner.offer(frame, timestampNanos)
        if (!scanning) {
            _state.update {
                if (it.phase != Phase.AIMING) it else it.copy(
                    message = progress.message,
                    inView = progress.inView,
                    camera = describeCamera(),
                )
            }
            // Started afresh every couple of seconds while aiming, so what it says is about now.
            if (timestampNanos - aimingSinceNanos > AIM_WINDOW_NANOS) {
                scanner.reset()
                aimingSinceNanos = timestampNanos
            }
            return
        }
        saveFrame(frame, timestampNanos)

        val finish = finishRequested.getAndSet(false) || progress.phase == UndercoverScanner.Phase.DONE
        val due = finish || timestampNanos - lastSnapshotNanos > SNAPSHOT_NANOS
        if (due) lastSnapshotNanos = timestampNanos
        val wall = if (due) scanner.result() else null
        val result = wall?.let(::resultOf)
        _state.update {
            if (it.phase != Phase.SCANNING) it else it.copy(
                message = progress.message,
                inView = progress.inView,
                boards = progress.boards,
                shapeSeen = progress.shapeSeen,
                found = progress.found,
                lostTrack = progress.phase == UndercoverScanner.Phase.LOST,
                result = result ?: it.result,
                camera = describeCamera(),
            )
        }
        if (finish) finish(result, byHand = progress.phase != UndercoverScanner.Phase.DONE)
    }

    private fun finish(result: UndercoverResult?, byHand: Boolean) {
        scanning = false
        val how = if (byHand) "finished by hand" else "scanned end to end"
        if (result != null) {
            Log.i(TAG, "$how: ${describe(result)}")
            keepBoard("== $how\n${result.board.replace(LinkBoard.ROW_BREAK, '\n')}\n\n${describe(result)}\n")
        }
        closeScan()
        if (result == null || !UndercoverBoard.isValid(result)) {
            val why = if (result == null) "No lit buttons were read." else "That did not come out as one wall."
            Log.w(TAG, why)
            _state.update { State(problem = "$why Scan again, panning slowly.", camera = it.camera) }
            return
        }
        // Cancelled as it finished: the user has moved on, and so should the lobby not.
        if (_state.value.phase != Phase.SCANNING) return
        _state.update { it.copy(phase = Phase.DONE, result = result) }
        onScanned?.invoke(result)
    }

    // --- Keeping the scan --------------------------------------------------------------

    private fun openScan() {
        closeScan()
        try {
            val dir = File(app.getExternalFilesDir(null) ?: app.filesDir, "undercover/" + STAMP.format(Date())).apply { mkdirs() }
            scanDir = dir
            scanText = PrintWriter(File(dir, "scan.txt").bufferedWriter())
            framesText = PrintWriter(File(dir, "frames.txt").bufferedWriter())
            savedFrames = 0
            unsavedFrames = 0
            scanText?.println("camera: ${describeCamera()}")
        } catch (e: Exception) {
            Log.w(TAG, "could not open the scan log", e)
        }
    }

    /** Keeps one frame, full size and JPEG 95, as Link does, so a replay sees what the phone saw. */
    private fun saveFrame(frame: RgbImage, t: Long) {
        val dir = scanDir ?: return
        if (savedFrames >= MAX_SAVED_FRAMES) return
        if (writer.queue.remainingCapacity() == 0) {
            unsavedFrames++
            return
        }
        val name = "%04d.jpg".format(savedFrames++)
        framesText?.println("$name $t")
        val copy = RgbImage(frame.width, frame.height, frame.data.copyOf())
        writer.execute {
            try {
                val b = Bitmap.createBitmap(copy.toArgb(), copy.width, copy.height, Bitmap.Config.ARGB_8888)
                File(dir, name).outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
                b.recycle()
            } catch (e: Exception) {
                Log.w(TAG, "could not save $name", e)
            }
        }
    }

    private fun keepBoard(text: String) {
        val dir = scanDir ?: return
        try {
            File(dir, "board.txt").writeText(text)
        } catch (e: Exception) {
            Log.w(TAG, "could not write the board", e)
        }
    }

    private fun closeScan() {
        if (framesText != null) scanText?.println("frames saved: $savedFrames, not saved (writers behind): $unsavedFrames")
        framesText?.close()
        framesText = null
        scanText?.close()
        scanText = null
        scanDir = null
    }

    private fun describeCamera(): String {
        val t = tuning() ?: return "no camera"
        return "${t.describeRequest()} (got ${t.reported.describe()})"
    }

    companion object {
        private const val TAG = "Undercover"

        private const val SNAPSHOT_NANOS = 400_000_000L
        private const val AIM_WINDOW_NANOS = 2_000_000_000L

        /** Half a minute at thirty frames a second; a whole pan is ten or twenty seconds. */
        private const val MAX_SAVED_FRAMES = 900
        private const val JPEG_QUALITY = 95
        private const val WRITE_QUEUE = 12

        private val STAMP = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)

        /** The wall and where its shape is hidden, as the lobby carries it. */
        fun resultOf(wall: UndercoverWall): UndercoverResult {
            val board = wall.describe().trim().replace('\n', LinkBoard.ROW_BREAK)
            val answer = UndercoverSolver.solve(wall) ?: return UndercoverResult(board, wall.shape)
            return UndercoverResult(
                board = board,
                shape = answer.shape,
                finds = answer.finds,
                fit = when (answer.fit) {
                    UndercoverSolver.Fit.EXACT -> UndercoverFit.EXACT
                    UndercoverSolver.Fit.TURNED -> UndercoverFit.TURNED
                    UndercoverSolver.Fit.NEAR -> UndercoverFit.NEAR
                },
                total = answer.total,
            )
        }

        private fun describe(r: UndercoverResult): String {
            val cols = r.board.indexOf(LinkBoard.ROW_BREAK).let { if (it < 0) r.board.length else it }
            fun at(cells: List<Int>) = cells.joinToString(" ") { "${it % cols + 1},${it / cols + 1}" }
            return if (r.shape.isEmpty()) "no shape seen"
            else "shape at ${at(r.shape)} (column,row); ${r.fit} in ${r.total} places: ${r.finds.joinToString(" | ", transform = ::at)}"
        }
    }
}
