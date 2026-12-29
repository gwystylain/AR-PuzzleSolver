package com.puzzlesolver.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Surface
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.ar.core.ArCoreApk
import com.google.ar.core.exceptions.UnavailableException
import com.puzzlesolver.app.frame.ArCoreFrameSource
import com.puzzlesolver.app.frame.Camera2FrameSource
import com.puzzlesolver.app.frame.CameraProbe
import com.puzzlesolver.app.frame.CameraTuning
import com.puzzlesolver.app.frame.FrameSource
import com.puzzlesolver.app.frame.VideoFrameSource
import com.puzzlesolver.app.pipeline.ScanPipeline
import com.puzzlesolver.core.canvas.CanvasSpec
import com.puzzlesolver.core.puzzle.gems.GemAdapter
import com.puzzlesolver.core.puzzle.bombs.BombAdapter
import com.puzzlesolver.core.puzzle.bombs.ScannedWall
import com.puzzlesolver.core.puzzle.gems.GemColour
import com.puzzlesolver.core.puzzle.gems.GemPattern
import com.puzzlesolver.core.puzzle.link.LinkColour
import com.puzzlesolver.core.puzzle.link.LinkPanel
import com.puzzlesolver.core.puzzle.link.LinkScanner
import com.puzzlesolver.core.puzzle.link.LinkWall
import com.puzzlesolver.core.puzzle.undercover.UndercoverScanner
import com.puzzlesolver.core.puzzle.undercover.UndercoverWall
import com.puzzlesolver.core.puzzle.spot.SpotFinder
import com.puzzlesolver.core.puzzle.terminal.TerminalAdapter
import com.puzzlesolver.app.record.LogCapture
import com.puzzlesolver.app.record.SessionStore
import com.puzzlesolver.app.insideout.InsideOutScanner
import com.puzzlesolver.app.jigsaw.JigsawController
import com.puzzlesolver.app.spell.SpellController
import com.puzzlesolver.app.spot.SpotController
import com.puzzlesolver.app.spot.SpotLobby
import com.puzzlesolver.app.mines.MinesController
import com.puzzlesolver.app.mines.MinesLobbyPlanner
import com.puzzlesolver.app.link.LinkController
import com.puzzlesolver.app.link.LinkLobbyPlanner
import com.puzzlesolver.app.undercover.UndercoverController
import com.puzzlesolver.app.ui.LandingScreen
import com.puzzlesolver.app.ui.LinkScreen
import com.puzzlesolver.app.ui.UndercoverScreen
import com.puzzlesolver.app.ui.PuzzleSolverTheme
import com.puzzlesolver.app.ui.InsideOutScreen
import com.puzzlesolver.app.ui.ScanScreen
import com.puzzlesolver.app.ui.JigsawScreen
import com.puzzlesolver.app.ui.JumbleScreen
import com.puzzlesolver.app.ui.SequenceScreen
import com.puzzlesolver.app.ui.SimonColour
import com.puzzlesolver.app.ui.SimonScreen
import com.puzzlesolver.app.ui.SpellScreen
import com.puzzlesolver.app.ui.SpotScreen
import com.puzzlesolver.app.ui.MinesScreen
import com.puzzlesolver.app.ui.StrategyScreen
import com.puzzlesolver.core.puzzle.strategy.StageSplits
import com.puzzlesolver.core.puzzle.strategy.StrategyRoom
import com.puzzlesolver.core.puzzle.strategy.StrategySplits
import com.puzzlesolver.core.puzzle.strategy.StrategyStages

/**
 * Hosts the GL surface and the Compose overlay.
 *
 * Kept deliberately thin. All the interesting state lives in [ScanPipeline], which
 * knows nothing about Android lifecycle, so it can also be driven from a test.
 */
class MainActivity : ComponentActivity() {

    private lateinit var glView: GLSurfaceView
    private lateinit var pipeline: ScanPipeline
    private lateinit var sessionStore: SessionStore

    private var arSource: ArCoreFrameSource? = null
    private var sessionResumed = false

    /**
     * The run's log, written to the phone rather than to a laptop's logcat.
     *
     * Created eagerly because it is the artifact whose absence cannot be repaired: a
     * capture can be retaken while still at the wall, and a log of a run that already
     * happened cannot be.
     */
    private val logCapture by lazy { LogCapture(java.io.File(getExternalFilesDir(null), "logs")) }

    /**
     * Set when the user stops the log by hand, so the auto-start does not undo it.
     *
     * Without this the button would appear not to work: Gems is still the active mode a
     * fiftieth of a second later, and the poll below would start a fresh log on the very
     * next tick.
     */
    private var loggingSuppressed = false

    private var isLogging by mutableStateOf(false)
    private var logSummary by mutableStateOf<String?>(null)

    /** Recomposed from the pipeline's published state each frame. */
    private var uiState by mutableStateOf(ScanPipeline.UiState())
    private var recording by mutableStateOf(false)
    private var replayName by mutableStateOf<String?>(null)

    /** Mirror of the pipeline's gem targets, so Compose recomposes when they change. */
    private var gemTargets by mutableStateOf<List<GemPattern>>(emptyList())

    /**
     * The guide room on screen -- Strategy or Gridlock -- or null while scanning. The
     * guides are game modes with the camera off.
     *
     * While one is up the scan is paused the same way leaving the app pauses it: the GL
     * view stops and the source gives the camera back. Not stopped outright, because the
     * user is switching rooms, not leaving, and the wall fit they had is worth keeping
     * for when they switch back.
     */
    private var guideRoom by mutableStateOf<StrategyRoom?>(null)

    /**
     * Whether Spellinator is on screen. Like a guide it has no use for the camera, so the
     * scan is paused the same way while it is up.
     *
     * The landing page going up over it does not close it: Back from the lobby keeps the
     * connection and the seat, so a stray Back costs nothing. Picking another mode closes
     * it, and even then the server holds the seat for two minutes.
     */
    private var spellOpen by mutableStateOf(false)
    private lateinit var spell: SpellController

    /**
     * Whether Jumble is on screen. The camera is off for it as for Spellinator, whose
     * server and [SpellController] it shares, and the landing page going up over it does
     * not close it either: the letters typed are still there after a stray Back.
     */
    private var jumbleOpen by mutableStateOf(false)

    /**
     * Whether Sequence is on screen: the board room, on Spellinator's server and
     * [SpellController], with the camera off and its seat kept across a stray Back the same way.
     */
    private var sequenceOpen by mutableStateOf(false)

    /**
     * Whether Inside Out is on screen: the room's displays filled in by hand on a map, on
     * Spellinator's server and [SpellController] like Sequence, with the camera off.
     */
    private var insideOutOpen by mutableStateOf(false)

    /** Inside Out: the host's scan, with a camera session of its own while it is up. */
    private lateinit var insideOutScan: InsideOutScanner

    /**
     * Whether Simon Says is on screen, and its log of presses. No camera, no server; the
     * log is kept across a stray Back and only Clear wipes it.
     */
    private var simonOpen by mutableStateOf(false)
    private var simonLog by mutableStateOf(emptyList<SimonColour>())

    /**
     * Whether Jigsaw is on screen: the floor room, on Spellinator's server and
     * [SpellController] like Sequence, with this app's camera off. Its photos are taken with
     * the phone's own camera app ([jigsawShot]) and read by [jigsaw].
     */
    private var jigsawOpen by mutableStateOf(false)
    private lateinit var jigsaw: JigsawController

    /**
     * Spot's round: the photos taken so far and, once there are six, what differs in each.
     * Kept across a trip to another room and back, like Spellinator's seat; Reset is how a
     * round is thrown away.
     */
    private lateinit var spot: SpotController

    /**
     * Spot as a lobby: the host's round goes to everyone in it, and everyone else's phone
     * fetches the answer's pictures.
     */
    private lateinit var spotLobby: SpotLobby

    /** Spot played on this phone alone, without a lobby -- for when there is no server. */
    private var spotAlone by mutableStateOf(false)

    /**
     * Mines: the wall scanned in one pan and solved on a board of the app's own. Kept
     * across a trip to another room and back, so an answer is not lost to a stray Back;
     * Rescan is how it is thrown away.
     */
    private lateinit var mines: MinesController

    /** Mines: on the host's phone, plans the lobby's board within its budget for everyone. */
    private lateinit var minesPlanner: MinesLobbyPlanner

    /** Link: the wall read in one pan while it is lit, on the host's phone. Kept like Mines'. */
    private lateinit var link: LinkController

    /** Link: on the host's phone, works out who in the lobby presses what. */
    private lateinit var linkPlanner: LinkLobbyPlanner

    /** Undercover: the wall read in one pan on the host's phone, and the shape found in it. */
    private lateinit var undercover: UndercoverController

    /** A guide, Spellinator, Jumble, Sequence, Jigsaw, Simon Says or Inside Out is up, so the camera is off. */
    private val cameraFree: Boolean
        get() = guideRoom != null || spellOpen || jumbleOpen || sequenceOpen || jigsawOpen || simonOpen ||
            insideOutOpen

    /**
     * Whether the landing page is up. True at launch, cleared by any mode choice --
     * from the page or the debug broadcast alike -- and raised again by
     * Back from the HUD or a guide.
     *
     * It is an overlay, not a state of its own: whatever was running keeps running
     * underneath, so the camera is warm by the time the first card is tapped, and going
     * Back to the page and picking the same room again costs nothing.
     */
    private var showLanding by mutableStateOf(true)

    /**
     * The levels each guide offers, read from the bundled stages rather than written
     * down here, so a newly transcribed level shows up by being in the data. Two small
     * text files, read once.
     */
    private val guideLevels: Map<StrategyRoom, List<Int>> by lazy {
        StrategyRoom.entries.associateWith { StrategyStages.levels(it).keys.toList() }
    }

    /** The level each room was last on, so switching rooms and back keeps the place. */
    private var guideLevel by mutableStateOf<Map<StrategyRoom, Int>>(emptyMap())

    /** Whether the HUD shows the debug panel; switched on the landing page, kept for the session. */
    private var showDebugPanel by mutableStateOf(false)

    /** How many are playing; asked the first time a guide opens and kept for the session. */
    private var strategyPlayers by mutableStateOf<Int?>(null)

    /** Stages and their team splits per room and level, read on a worker the first time a guide is opened. */
    private var strategyGuides by mutableStateOf<Map<StrategyRoom, Map<Int, List<StageSplits>>>>(emptyMap())
    private var strategyLoading = false

    /**
     * Whether to take the camera over from ARCore, so exposure can be set.
     *
     * **Off by default, on measurement rather than principle.** On a CPH2655 with ARCore
     * 1.48, shared camera mode discards the app's capture request entirely: 1/250 s at
     * ISO 100 read back as 1/100 s at ISO 2008, before ARCore's first resume, after it,
     * and re-asserted a beat later; even `CONTROL_EFFECT_MODE_MONO` left the preview in
     * colour. The same request through plain Camera2 with no ARCore present is honoured
     * exactly -- `--ez camprobe true` re-runs that check in one second.
     *
     * So it buys nothing here, and it is not free: ARCore cannot use a hardware depth
     * sensor while sharing, and the wall fit converges faster with one. Zero benefit
     * against a real cost is an easy default.
     *
     * `--ez sharedcam true` turns it back on, which is worth doing on a new ARCore
     * release or a different phone -- the HUD's "asked" versus "actual" lines say within
     * seconds whether it took.
     */
    private var useSharedCamera = false

    /**
     * Whether to pick the camera config with the largest image rather than the highest
     * frame rate. Also launch-time, for the same reason.
     */
    private var preferDetail = false

    private var launchShutterMicros = 0L
    private var launchIso = 0

    /**
     * Standalone Camera2 check, run instead of the AR session when asked for.
     *
     * Instead of, not alongside: only one thing can hold the camera, and the whole point
     * of the probe is that ARCore is nowhere near it.
     */
    private var probe: CameraProbe? = null

    /**
     * Lets the debug controls be driven from adb instead of by tapping.
     *
     *   adb shell am broadcast -a com.puzzlesolver.app.DEBUG \
     *       --ef flat 0.5 --ei expect 9 --es pin bombs --ez rescan true
     *
     * Worth having beyond convenience: tapping requires knowing where the buttons are,
     * and Compose does not publish its nodes to uiautomator, so the alternative is
     * screenshotting the live camera feed to hunt for coordinates. This is also the only
     * way to script a repeatable sequence of debug states.
     */
    private val debugReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            intent ?: return
            if (intent.hasExtra("flat")) {
                val d = intent.getFloatExtra("flat", 0f)
                pipeline.setForcedFlatWall(d)
                Log.i(TAG, "debug: forced flat wall = ${d}m")
            }
            if (intent.hasExtra("expect")) {
                val n = intent.getIntExtra("expect", 0)
                pipeline.setExpectedCells(if (n > 0) n else null)
                Log.i(TAG, "debug: expected cells = $n")
            }
            intent.getStringExtra("pin")?.let {
                selectPuzzleMode(it)
                Log.i(TAG, "debug: pinned puzzle = $it")
            }
            intent.getStringExtra("gem")?.let { spec ->
                // 1-based on the wire to match the digits drawn on the wall and the
                // labels on the target buttons; nothing else in the app is 1-based, so
                // converting here keeps that oddity at the boundary.
                val slot = intent.getIntExtra("gemslot", 1) - 1
                val pattern = parseGemPattern(spec)
                if (pattern == null) {
                    Log.w(TAG, "debug: unrecognised gem pattern '$spec'")
                } else {
                    pipeline.setGemTarget(slot, pattern)
                    gemTargets = pipeline.gemTargets.all()
                    Log.i(TAG, "debug: gem target ${slot + 1} = $pattern")
                }
            }
            if (intent.getBooleanExtra("gemclear", false)) {
                pipeline.clearGemTargets()
                gemTargets = pipeline.gemTargets.all()
                Log.i(TAG, "debug: gem targets cleared")
            }
            // The Load targets button: true arms a load, false cancels one.
            if (intent.hasExtra("gemload")) {
                pipeline.setGemTargetLoad(intent.getBooleanExtra("gemload", true))
            }
            if (intent.getBooleanExtra("dump", false)) {
                val f = java.io.File(getExternalFilesDir(null), "canvas-dump.png")
                pipeline.requestMirrorDump(f)
                Log.i(TAG, "debug: canvas dump requested -> $f")
            }
            if (intent.getBooleanExtra("gemdump", false)) {
                startGemCapture(
                    intent.getIntExtra("gemframes", CAPTURE_FRAMES),
                    intent.getIntExtra("gemevery", CAPTURE_INTERVAL_MS.toInt()).toLong(),
                )
            }
            if (intent.getBooleanExtra("termdump", false)) {
                startTerminalCapture(
                    intent.getIntExtra("termframes", CAPTURE_FRAMES),
                    intent.getIntExtra("termevery", CAPTURE_INTERVAL_MS.toInt()).toLong(),
                )
            }
            intent.getStringExtra("cam")?.let { applyCameraCommand(it) }
            if (intent.hasExtra("ev")) {
                val ev = intent.getIntExtra("ev", 0)
                pipeline.tuning()?.update { it.copy(evSteps = ev) }
                pipeline.setAutoExposureEnabled(false)
                Log.i(TAG, "debug: exposure compensation = $ev steps")
            }
            if (intent.hasExtra("shutter")) {
                // Microseconds on the wire; `am broadcast` has no long extra that reads
                // nicely, and a shutter in microseconds is a number a person can type.
                val micros = intent.getIntExtra("shutter", 0).toLong()
                if (micros > 0) {
                    pipeline.tuning()?.update {
                        it.copy(mode = CameraTuning.Mode.MANUAL, exposureNanos = micros * 1000L)
                    }
                    pipeline.setAutoExposureEnabled(false)
                    Log.i(TAG, "debug: shutter = ${micros}us")
                }
            }
            if (intent.hasExtra("iso")) {
                val iso = intent.getIntExtra("iso", 0)
                if (iso > 0) {
                    pipeline.tuning()?.update { it.copy(mode = CameraTuning.Mode.MANUAL, iso = iso) }
                    pipeline.setAutoExposureEnabled(false)
                    Log.i(TAG, "debug: iso = $iso")
                }
            }
            if (intent.hasExtra("sharedcam")) {
                useSharedCamera = intent.getBooleanExtra("sharedcam", false)
                Log.i(TAG, "debug: sharedCamera = $useSharedCamera; restarting the camera")
                startLiveSource()
            }
            if (intent.hasExtra("detail")) {
                preferDetail = intent.getBooleanExtra("detail", false)
                Log.i(TAG, "debug: preferDetail = $preferDetail; restarting the camera")
                startLiveSource()
            }
            if (intent.getBooleanExtra("rescan", false)) {
                pipeline.restartScan()
                Log.i(TAG, "debug: rescan")
            }
            if (intent.getBooleanExtra("newwall", false)) {
                pipeline.restartEverything()
                Log.i(TAG, "debug: restart everything")
            }
            // Spot's two buttons, for a scripted round without a hand on the phone to
            // jog the aim.
            if (intent.getBooleanExtra("spotshot", false)) {
                spot.takePhoto()
                Log.i(TAG, "debug: spot photo")
            }
            // A round kept on the phone, put through as if taken now: the folder's name under
            // files/spot/, e.g. --es spotround 20261124-191453.
            intent.getStringExtra("spotround")?.let { name ->
                val dir = java.io.File(getExternalFilesDir(null), "spot/$name")
                val files = (1..SpotFinder.PHOTOS).map { java.io.File(dir, "$it.jpg") }.filter { it.isFile }
                Log.i(TAG, "debug: spot round $name, ${files.size} photos")
                spot.replay(files)
            }
            if (intent.getBooleanExtra("spothost", false)) {
                spell.hostSpot()
                Log.i(TAG, "debug: spot host")
            }
            if (intent.hasExtra("spotalone")) {
                spotAlone = intent.getBooleanExtra("spotalone", false)
                Log.i(TAG, "debug: spot alone = $spotAlone")
            }
            if (intent.getBooleanExtra("spotreset", false)) {
                spot.reset()
                Log.i(TAG, "debug: spot reset")
            }
            // Mines' buttons, likewise: scan, finish where it is, and start again.
            if (intent.getBooleanExtra("minesscan", false)) {
                mines.startScan()
                Log.i(TAG, "debug: mines scan")
            }
            if (intent.getBooleanExtra("minesfinish", false)) {
                mines.finishScan()
                Log.i(TAG, "debug: mines finish")
            }
            if (intent.getBooleanExtra("minesrescan", false)) {
                mines.rescan()
                Log.i(TAG, "debug: mines rescan")
            }
            // Link's, the same way, and a board typed in: rows separated by '/', a letter
            // (R Y G B P) for every lit button and '.' for every dark one.
            if (intent.getBooleanExtra("linkscan", false)) {
                link.startScan()
                Log.i(TAG, "debug: link scan")
            }
            if (intent.getBooleanExtra("linkfinish", false)) {
                link.finishScan()
                Log.i(TAG, "debug: link finish")
            }
            if (intent.getBooleanExtra("linkrescan", false)) {
                link.rescan()
                Log.i(TAG, "debug: link rescan")
            }
            intent.getStringExtra("linkboard")?.let { rows ->
                try {
                    link.showBoard(LinkWall.parse(rows))
                    Log.i(TAG, "debug: link board")
                } catch (e: IllegalArgumentException) {
                    Log.w(TAG, "debug: link board not read: ${e.message}")
                }
            }
            // The Link lobby: host one, and step the host's plan.
            if (intent.getBooleanExtra("linkhost", false)) {
                spell.hostLink()
                Log.i(TAG, "debug: link host")
            }
            if (intent.hasExtra("linkstep")) {
                val step = intent.getIntExtra("linkstep", 0)
                spell.setLinkStep(step)
                Log.i(TAG, "debug: link step $step")
            }
            // Undercover's, the same way as Link's.
            if (intent.getBooleanExtra("undercoverhost", false)) {
                spell.hostUndercover()
                Log.i(TAG, "debug: undercover host")
            }
            if (intent.getBooleanExtra("undercoverscan", false)) {
                undercover.startScan()
                Log.i(TAG, "debug: undercover scan")
            }
            if (intent.getBooleanExtra("undercoverfinish", false)) {
                undercover.finishScan()
                Log.i(TAG, "debug: undercover finish")
            }
            if (intent.getBooleanExtra("undercoverrescan", false)) {
                undercover.rescan()
                spell.setUndercover(null)
                Log.i(TAG, "debug: undercover rescan")
            }
            intent.getStringExtra("undercoverboard")?.let { rows ->
                try {
                    undercover.showBoard(UndercoverWall.parse(rows))
                    Log.i(TAG, "debug: undercover board")
                } catch (e: IllegalArgumentException) {
                    Log.w(TAG, "debug: undercover board not read: ${e.message}")
                }
            }
            // A board to show as the answer, rows separated by '/', in board.txt's letters:
            // the answer screen can then be looked at without a wall to scan.
            intent.getStringExtra("minesboard")?.let { rows ->
                try {
                    mines.showBoard(ScannedWall.parse(rows.replace('/', '\n')))
                    Log.i(TAG, "debug: mines board")
                } catch (e: IllegalArgumentException) {
                    Log.w(TAG, "debug: mines board not read: ${e.message}")
                }
            }
        }
    }

    /**
     * Parses `outer/middle/centre`, e.g. `red/yellow/blue`.
     *
     * Trailing rings may be left off or given as `-` to leave them unset, which is a
     * wildcard rather than a colour -- the same partial target the dialog produces
     * after one or two taps.
     */
    private fun parseGemPattern(spec: String): GemPattern? {
        val parts = spec.split('/', ',')
        if (parts.isEmpty() || parts.size > 3) return null
        var pattern = GemPattern.BLANK
        for ((index, raw) in parts.withIndex()) {
            val name = raw.trim().lowercase()
            if (name.isEmpty() || name == "-") continue
            val colour = GemColour.ALL.firstOrNull { GemColour.name(it) == name } ?: return null
            pattern = pattern.withZone(GemPattern.ZONE_ORDER[index], colour)
        }
        return pattern
    }

    /**
     * One-word camera commands, so the dials can be driven without tapping.
     *
     * Worth more here than the tap targets are: exposure is the setting most likely to
     * need a dozen tries in a room where you cannot see the screen well, and a scripted
     * sweep beats squinting at a HUD over a wall of LEDs.
     */
    private fun applyCameraCommand(command: String) {
        val tuning = pipeline.tuning()
        if (tuning == null) {
            Log.w(TAG, "debug: no camera control on this source")
            return
        }
        when (command.trim().lowercase()) {
            "darker" -> pipeline.nudgeExposure(darker = true)
            "brighter" -> pipeline.nudgeExposure(darker = false)
            "manual" -> pipeline.setCameraMode(CameraTuning.Mode.MANUAL)
            "auto" -> pipeline.setCameraMode(CameraTuning.Mode.AUTO)
            "ledwall" -> pipeline.applyCameraPreset()
            "reset" -> pipeline.resetCamera()
            "aelock" -> pipeline.setCameraLocks(true, tuning.settings.lockAwb)
            "aefree" -> pipeline.setCameraLocks(false, tuning.settings.lockAwb)
            "awblock" -> pipeline.setCameraLocks(tuning.settings.lockAe, true)
            "awbfree" -> pipeline.setCameraLocks(tuning.settings.lockAe, false)
            "mono" -> pipeline.tuning()?.update { it.copy(diagnosticMono = true) }
            "nomono" -> pipeline.tuning()?.update { it.copy(diagnosticMono = false) }
            "autoev" -> pipeline.setAutoExposureEnabled(true)
            "noautoev" -> pipeline.setAutoExposureEnabled(false)
            else -> {
                Log.w(TAG, "debug: unrecognised camera command '$command'")
                return
            }
        }
        Log.i(TAG, "debug: cam $command -> ${tuning.describeRequest()}")
    }

    private val requestCamera = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            toast("Camera permission is required to scan a wall")
        } else if (!cameraFree) {
            startLiveSource()
        }
    }

    private val pickVideo = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> uri?.let { openReplay(it) } }

    /** Jigsaw: the phone's camera app, saving into the file [JigsawController.photoTarget] made. */
    private val jigsawShot = registerForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        jigsaw.photoTaken(taken)
    }

    /** Jigsaw: a photo already taken, from the gallery. Needs no permission. */
    private val jigsawPick = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { jigsaw.photoPicked(it) }
    }

    /** Inside Out: the colours in play when a scan was asked for, while the camera permission was. */
    private var insideOutScanWanted: String? = null

    private val insideOutCameraPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val pool = insideOutScanWanted
        insideOutScanWanted = null
        when {
            !granted -> toast("The camera permission is needed to scan; you can fill the displays in by hand")
            pool != null && insideOutOpen -> insideOutScan.start(pool)
        }
    }

    private fun scanInsideOut(pool: String) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            insideOutScanWanted = pool
            insideOutCameraPermission.launch(Manifest.permission.CAMERA)
            return
        }
        insideOutScan.start(pool)
    }

    /** The region a photo was asked for while the camera permission was being asked for. */
    private var jigsawShotWanted: Int? = null

    private val jigsawCameraPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val region = jigsawShotWanted
        jigsawShotWanted = null
        when {
            !granted -> toast("The camera permission is needed to take the photo; you can choose one instead")
            region != null -> launchJigsawCamera(region)
        }
    }

    /**
     * The camera app holds the camera while it is up, so this app must have let go of it --
     * which it has, Jigsaw being a room without the camera -- and, since the app asks for the
     * camera itself, Android lets another app take the photo only once it has the permission.
     */
    private fun takeJigsawPhoto(region: Int) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            jigsawShotWanted = region
            jigsawCameraPermission.launch(Manifest.permission.CAMERA)
            return
        }
        launchJigsawCamera(region)
    }

    private fun launchJigsawCamera(region: Int) {
        try {
            jigsawShot.launch(jigsaw.photoTarget(region))
        } catch (e: ActivityNotFoundException) {
            toast("No camera app to take it with; choose a photo instead")
        }
    }

    private fun pickJigsawPhoto(region: Int) {
        jigsaw.picking(region)
        try {
            jigsawPick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (e: ActivityNotFoundException) {
            toast("No gallery to choose a photo from")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        sessionStore = SessionStore(this)
        spell = SpellController(this)

        // Canvas resolution is a launch-time choice because the GL textures are sized
        // from it, so it cannot be changed on a live pipeline:
        //
        //   adb shell am start -n com.puzzlesolver.app/.MainActivity --ef res 0.0005
        //
        // Note that canvas texels are *metric*, so texels-per-cell depends only on the
        // puzzle's physical cell size -- not on how close you stand. A 3 cm cell is ~20
        // texels at the 1.5 mm default however much of the frame it fills. Wall-scale
        // puzzles with 5-10 cm cells are comfortable at the default; anything
        // desk-sized needs a finer canvas, at the cost of covering less wall.
        // Launch-time exposure, applied before the camera is ever opened. Kept
        // separate from the broadcast because the two reach the camera at completely
        // different moments, and on this device only one of them lands -- see
        // docs/CAMERA_CONTROL.md.
        launchShutterMicros = intent?.getIntExtra("shutter", 0)?.toLong() ?: 0L
        launchIso = intent?.getIntExtra("iso", 0) ?: 0

        useSharedCamera = intent?.getBooleanExtra("sharedcam", false) ?: false
        preferDetail = intent?.getBooleanExtra("detail", false) ?: false
        Log.i(TAG, "launch: sharedCamera=$useSharedCamera preferDetail=$preferDetail")

        val metresPerTexel = intent?.getFloatExtra("res", 0f)
            ?.takeIf { it > 0f } ?: CanvasSpec().metresPerTexel
        val spec = CanvasSpec(metresPerTexel = metresPerTexel)
        Log.i(TAG, "canvas: ${"%.4f".format(spec.metresPerTexel)} m/texel, " +
            "${"%.2f".format(spec.widthMetres)}m wide")
        pipeline = ScanPipeline(spec = spec, displayRotationProvider = ::currentDisplayRotation)
        spot = SpotController(
            this,
            take = { pipeline.takeSpotPhoto(it) },
            hold = { pipeline.spotExposureHeld = it },
        )
        // Spot is played as a lobby: the host's round goes to it as it is taken.
        spotLobby = SpotLobby(
            setTaken = { spell.setSpotTaken(it) },
            setResult = { spell.setSpotResult(it) },
            putPicture = { round, photo, jpeg -> spell.putSpotPicture(round, photo, jpeg) },
            fetchPicture = { round, photo -> spell.spotPicture(round, photo) },
            hosting = { spell.spot.value.room?.isHost == true },
        )
        spot.onKept = spotLobby::kept
        spot.onFound = spotLobby::found
        spot.onReset = spotLobby::reset
        jigsaw = JigsawController(this)
        insideOutScan = InsideOutScanner(
            this,
            displayDegrees = { currentDisplayRotation() * 90 },
            onTaken = { display, rings -> spell.setInsideOutRings(display, rings) },
        )
        mines = MinesController(this) { pipeline.tuning() }
        pipeline.minesFrames = mines::onFrame
        // The host's scan goes to its Mines lobby; the host's phone plans it for everyone.
        mines.onScanned = { wall -> spell.setMinesBoard(MinesLobbyPlanner.boardText(wall)) }
        minesPlanner = MinesLobbyPlanner(publish = { spell.setMinesPlan(it) }, record = { mines.record(it) })
        link = LinkController(this) { pipeline.tuning() }
        pipeline.linkFrames = link::onFrame
        // Link likewise: the host's scan goes to its lobby, and the host's phone works out
        // who presses what for whoever is in it.
        linkPlanner = LinkLobbyPlanner(publish = { spell.setLinkPlan(it) }, record = { link.record(it) })
        link.onScanned = { wall ->
            linkPlanner.scanned(wall)
            spell.setLinkBoard(LinkLobbyPlanner.boardText(wall))
        }
        undercover = UndercoverController(this) { pipeline.tuning() }
        pipeline.undercoverFrames = undercover::onFrame
        undercover.onScanned = { result -> spell.setUndercover(result) }

        glView = GLSurfaceView(this).apply {
            preserveEGLContextOnPause = true
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
            setRenderer(pipeline)
            // Continuous rather than on-demand: frames arrive from the camera whenever
            // they arrive, and the user was explicit that throughput beats battery.
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }

        gemTargets = pipeline.gemTargets.all()

        setContent {
            PuzzleSolverTheme {
                val spellState by spell.state.collectAsState()
                val spellServer by spell.server.collectAsState()
                val spellVariant by spell.variant.collectAsState()
                val jumbleState by spell.jumble.collectAsState()
                val sequenceState by spell.sequence.collectAsState()
                val insideOutState by spell.insideOut.collectAsState()
                val insideOutScanState by insideOutScan.state.collectAsState()
                val jigsawState by spell.jigsaw.collectAsState()
                val jigsawPhotos by jigsaw.state.collectAsState()
                val spotState by spot.state.collectAsState()
                val spotRoom by spell.spot.collectAsState()
                val spotPictures by spotLobby.pictures.collectAsState()
                val minesState by mines.state.collectAsState()
                val minesLobby by spell.mines.collectAsState()
                val linkState by link.state.collectAsState()
                val linkLobby by spell.link.collectAsState()
                val undercoverState by undercover.state.collectAsState()
                val undercoverLobby by spell.undercover.collectAsState()
                // Mines is held sideways, whatever the rotation lock says. The wall is 7
                // buttons by 64: sideways the camera sees about 15 columns at a time
                // against 9 upright, each stays in view nearly twice as long, and twice
                // as many lit buttons are there to find the place again by. The answer is
                // the same shape. Either way up: the camera follows the display, and the
                // half turn between the two is caught per frame. Link is the same wall's
                // shape -- two bands of panels some sixty buttons long -- and goes sideways
                // too, and Undercover is that wall lit another way. Every other mode goes
                // back to the manifest's choice.
                val sidewaysOnScreen = (uiState.isMinesMode || uiState.isLinkMode || uiState.isUndercoverMode) &&
                    !showLanding && !cameraFree
                LaunchedEffect(sidewaysOnScreen) {
                    requestedOrientation = if (sidewaysOnScreen) {
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    } else {
                        ActivityInfo.SCREEN_ORIENTATION_FULL_USER
                    }
                }
                // Mines is played as a lobby: its session is open while Mines is on screen,
                // and every change to the lobby goes to the planner, which on the host's
                // phone works the plan out for everyone. Leaving keeps the seat for a while.
                val minesInPlay = uiState.isMinesMode && !showLanding && !cameraFree
                LaunchedEffect(minesInPlay) {
                    if (minesInPlay) spell.openMines() else spell.closeMines()
                }
                LaunchedEffect(minesLobby.room) { minesPlanner.onRoom(minesLobby.room) }
                // And Link, the same way.
                val linkInPlay = uiState.isLinkMode && !showLanding && !cameraFree
                LaunchedEffect(linkInPlay) {
                    if (linkInPlay) spell.openLink() else spell.closeLink()
                }
                LaunchedEffect(linkLobby.room) { linkPlanner.onRoom(linkLobby.room) }
                val undercoverInPlay = uiState.isUndercoverMode && !showLanding && !cameraFree
                LaunchedEffect(undercoverInPlay) {
                    if (undercoverInPlay) spell.openUndercover() else spell.closeUndercover()
                }
                // And Spot: everyone but the host fetches the answer's pictures as they come.
                val spotInPlay = uiState.isSpotMode && !showLanding && !cameraFree
                LaunchedEffect(spotInPlay) {
                    if (spotInPlay) spell.openSpot() else spell.closeSpot()
                }
                LaunchedEffect(spotRoom.room) { spotLobby.onRoom(spotRoom.room) }
                // Back from the HUD or a guide goes to the landing page, which is the
                // one place a room is picked: there is no menu to swipe in any more.
                BackHandler(enabled = !showLanding) { showLanding = true }
                Box(Modifier.fillMaxSize()) {
                    AndroidView(factory = { glView }, modifier = Modifier.fillMaxSize())
                    ScanScreen(
                        state = uiState,
                        isRecording = recording,
                        replayName = replayName,
                        onRestartScan = { pipeline.restartScan() },
                        onRestartAll = { pipeline.restartEverything() },
                        onToggleRecording = { toggleRecording() },
                        isLogging = isLogging,
                        logSummary = logSummary,
                        onToggleLogging = { toggleLogging() },
                        // One button, routed by which live wall is in play. The two
                        // recorders write different things -- a colour frame plus rings,
                        // and a luma frame plus a row per display -- but from the room
                        // they are the same action and deserve the same button.
                        onCapture = {
                            if (uiState.liveTerminal) {
                                startTerminalCapture(CAPTURE_FRAMES, CAPTURE_INTERVAL_MS)
                            } else {
                                startGemCapture(CAPTURE_FRAMES, CAPTURE_INTERVAL_MS)
                            }
                        },
                        onPickVideo = { pickVideo.launch(arrayOf("video/*")) },
                        onOpenLastRecording = { openLastRecording() },
                        onReturnToLive = { startLiveSource() },
                        gemTargets = gemTargets,
                        onSetGemTarget = { slot, pattern ->
                            pipeline.setGemTarget(slot, pattern)
                            gemTargets = pipeline.gemTargets.all()
                            // Into the log, because "no match in view" and "no target
                            // entered" look identical afterwards and are not the same
                            // finding at all.
                            Log.i(
                                TAG,
                                "gem target ${slot + 1} = " +
                                    if (pattern.isBlank) "-" else pattern.toString(),
                            )
                        },
                        onLoadGemTargets = { pipeline.toggleGemTargetLoad() },
                        onGemSlit = { pipeline.setGemSlit(it) },
                        onNudgeExposure = { pipeline.nudgeExposure(it) },
                        onSetCameraManual = {
                            pipeline.setCameraMode(
                                if (it) CameraTuning.Mode.MANUAL else CameraTuning.Mode.AUTO
                            )
                        },
                        onSetCameraLocks = { ae, awb -> pipeline.setCameraLocks(ae, awb) },
                        onLedPreset = { pipeline.applyCameraPreset() },
                        onAutoExposure = { pipeline.setAutoExposureEnabled(it) },
                        onResetCamera = { pipeline.resetCamera() },
                        onForceFlatWall = { pipeline.setForcedFlatWall(it) },
                        onExpectCells = { pipeline.setExpectedCells(it) },
                        showDebug = showDebugPanel,
                        takeover = if (spellOpen) {
                            {
                                SpellScreen(
                                    state = spellState,
                                    server = spellServer,
                                    onHost = { spell.host() },
                                    onJoin = { spell.join(it) },
                                    onLeave = { spell.leave() },
                                    onType = { spell.type(it) },
                                    onBackspace = { spell.backspace() },
                                    onClear = { spell.clear() },
                                    onLength = { spell.setLength(it) },
                                    onDismissNotice = { spell.dismissNotice(it) },
                                    onSetServer = { spell.setServer(it) },
                                    variant = spellVariant,
                                    onVariant = { spell.setVariant(it) },
                                    onSolve = { spell.solve() },
                                    onSaveWord = { spell.saveWord() },
                                    onUndoSaved = { spell.undoSaved() },
                                    onNewRound = { spell.newRound() },
                                )
                            }
                        } else if (jumbleOpen) {
                            {
                                JumbleScreen(
                                    state = jumbleState,
                                    server = spellServer,
                                    onType = { spell.typeJumble(it) },
                                    onBackspace = { spell.backspaceJumble() },
                                    onClear = { spell.clearJumble() },
                                    onSetServer = { spell.setServer(it) },
                                )
                            }
                        } else if (sequenceOpen) {
                            {
                                SequenceScreen(
                                    state = sequenceState,
                                    server = spellServer,
                                    onHost = { spell.hostSequence() },
                                    onJoin = { spell.joinSequence(it) },
                                    onLeave = { spell.leaveSequence() },
                                    onSetSlot = { slot, value -> spell.setSlot(slot, value) },
                                    onCount = { spell.count() },
                                    onCountBack = { spell.countBack() },
                                    onReset = { spell.resetBoard() },
                                    onDismissNotice = { spell.dismissSequenceNotice(it) },
                                    onSetServer = { spell.setServer(it) },
                                )
                            }
                        } else if (insideOutOpen) {
                            {
                                InsideOutScreen(
                                    state = insideOutState,
                                    server = spellServer,
                                    scan = insideOutScanState,
                                    onScan = { scanInsideOut(it) },
                                    onAimScan = { insideOutScan.aim(it) },
                                    onCloseScan = { insideOutScan.stop() },
                                    onHost = { spell.hostInsideOut() },
                                    onJoin = { spell.joinInsideOut(it) },
                                    onLeave = { spell.leaveInsideOut() },
                                    onSetPlayers = { spell.setInsideOutPlayers(it) },
                                    onSetRings = { display, rings -> spell.setInsideOutRings(display, rings) },
                                    onSetColour = { spell.setInsideOutColour(it) },
                                    onReset = { spell.resetInsideOut() },
                                    onDismissNotice = { spell.dismissInsideOutNotice(it) },
                                    onSetServer = { spell.setServer(it) },
                                )
                            }
                        } else if (jigsawOpen) {
                            {
                                JigsawScreen(
                                    state = jigsawState,
                                    server = spellServer,
                                    photos = jigsawPhotos,
                                    onHost = { spell.hostJigsaw() },
                                    onJoin = { spell.joinJigsaw(it) },
                                    onLeave = { spell.leaveJigsaw() },
                                    onTakePhoto = { takeJigsawPhoto(it) },
                                    onPickPhoto = { pickJigsawPhoto(it) },
                                    onDraw = { region, cells -> jigsaw.draw(region, cells) },
                                    onSend = { region, cells -> spell.setRegion(region, cells) },
                                    onCloseDraft = { jigsaw.closeDraft() },
                                    onReset = { spell.resetJigsaw() },
                                    onDismissNotice = { spell.dismissJigsawNotice(it) },
                                    onSetServer = { spell.setServer(it) },
                                )
                            }
                        } else if (simonOpen) {
                            {
                                SimonScreen(
                                    log = simonLog,
                                    onPress = { simonLog = simonLog + it },
                                    onClear = { simonLog = emptyList() },
                                )
                            }
                        } else guideRoom?.let { room -> {
                            val levels = guideLevels.getValue(room)
                            StrategyScreen(
                                title = room.displayName,
                                // Gridlock's boards are drawn butted together: the gap
                                // between them is not part of the wall the team sees.
                                // Strategy's is a strip of green tiles on the wall itself.
                                showWalls = room != StrategyRoom.GRIDLOCK,
                                levels = levels,
                                stages = strategyGuides[room] ?: emptyMap(),
                                level = guideLevel[room] ?: levels.first(),
                                onSelectLevel = { guideLevel = guideLevel + (room to it) },
                                players = strategyPlayers,
                                onSelectPlayers = {
                                    Log.i(TAG, "guide: $it players")
                                    strategyPlayers = it
                                },
                            )
                        } } ?: if (uiState.isSpotMode) {
                            // Unlike the other takeovers this one has the camera behind it:
                            // Spot is a camera mode whose HUD is entirely its own.
                            {
                                SpotScreen(
                                    state = spotState,
                                    camera = uiState,
                                    lobby = spotRoom,
                                    pictures = spotPictures,
                                    server = spellServer,
                                    alone = spotAlone,
                                    onTakePhoto = { spot.takePhoto() },
                                    onReset = { spot.reset() },
                                    onHost = {
                                        spot.reset()
                                        spell.hostSpot()
                                    },
                                    onJoin = {
                                        spot.reset()
                                        spell.joinSpot(it)
                                    },
                                    onLeave = {
                                        spell.leaveSpot()
                                        spot.reset()
                                    },
                                    onAlone = { spotAlone = it },
                                    onDismissNotice = { spell.dismissSpotNotice(it) },
                                    onSetServer = { spell.setServer(it) },
                                )
                            }
                        } else if (uiState.isMinesMode) {
                            // Camera behind it while aiming and scanning; the answer covers it.
                            {
                                MinesScreen(
                                    scan = minesState,
                                    lobby = minesLobby,
                                    server = spellServer,
                                    onHost = { spell.hostMines() },
                                    onJoin = { spell.joinMines(it) },
                                    onLeave = {
                                        spell.leaveMines()
                                        mines.rescan()
                                    },
                                    onScan = { mines.startScan() },
                                    onFinish = { mines.finishScan() },
                                    onCancelScan = { mines.rescan() },
                                    onNewRound = {
                                        mines.rescan()
                                        spell.setMinesBoard(null)
                                    },
                                    onCell = { col, row, kind -> spell.setMinesCell(col, row, kind) },
                                    onBudget = { spell.setBudget(it) },
                                    onNudgeLattice = { mines.nudgeLattice(it) },
                                    onDismissNotice = { spell.dismissMinesNotice(it) },
                                    onSetServer = { spell.setServer(it) },
                                )
                            }
                        } else if (uiState.isLinkMode) {
                            // Like Mines: the camera behind it while scanning, the answer over it.
                            {
                                LinkScreen(
                                    scan = linkState,
                                    lobby = linkLobby,
                                    server = spellServer,
                                    onHost = { spell.hostLink() },
                                    onJoin = { spell.joinLink(it) },
                                    onLeave = {
                                        spell.leaveLink()
                                        link.rescan()
                                    },
                                    onScan = { link.startScan() },
                                    onFinish = { link.finishScan() },
                                    onCancelScan = { link.rescan() },
                                    onRescan = {
                                        link.rescan()
                                        spell.setLinkBoard(null)
                                    },
                                    onCorrect = { panel, cell -> correctLink(linkLobby.room?.linkBoard, panel, cell) },
                                    onStep = { spell.setLinkStep(it) },
                                    onNudgeExposure = { link.nudgeExposure(it) },
                                    onDismissNotice = { spell.dismissLinkNotice(it) },
                                    onSetServer = { spell.setServer(it) },
                                )
                            }
                        } else if (uiState.isUndercoverMode) {
                            {
                                UndercoverScreen(
                                    scan = undercoverState,
                                    lobby = undercoverLobby,
                                    server = spellServer,
                                    onHost = {
                                        undercover.rescan()
                                        spell.hostUndercover()
                                    },
                                    onJoin = { spell.joinUndercover(it) },
                                    onLeave = {
                                        spell.leaveUndercover()
                                        undercover.rescan()
                                    },
                                    onScan = { undercover.startScan() },
                                    onFinish = { undercover.finishScan() },
                                    onCancelScan = { undercover.rescan() },
                                    onRescan = {
                                        undercover.rescan()
                                        spell.setUndercover(null)
                                    },
                                    onNudgeExposure = { undercover.nudgeExposure(it) },
                                    onDismissNotice = { spell.dismissUndercoverNotice(it) },
                                    onSetServer = { spell.setServer(it) },
                                )
                            }
                        } else null,
                    )
                    LandingScreen(
                        modes = pipeline.puzzleModes,
                        visible = showLanding,
                        onSelectMode = { selectPuzzleMode(it) },
                        onSelectGuide = { enterGuide(it) },
                        onSelectSpell = { enterSpell() },
                        onSelectJumble = { enterJumble() },
                        onSelectSequence = { enterSequence() },
                        onSelectJigsaw = { enterJigsaw() },
                        onSelectSimon = { enterSimon() },
                        onSelectInsideOut = { enterInsideOut() },
                        onSelectSpot = { selectPuzzleMode(SpotFinder.ID) },
                        onSelectLink = { selectPuzzleMode(LinkScanner.ID) },
                        onSelectUndercover = { selectPuzzleMode(UndercoverScanner.ID) },
                        debug = showDebugPanel,
                        onToggleDebug = { showDebugPanel = !showDebugPanel },
                    )
                }
            }
        }

        // Poll the pipeline's published state. A frame-rate-independent 20 Hz is
        // plenty for text that a human reads, and it keeps the GL thread free of
        // any coupling to Compose.
        glView.postDelayed(object : Runnable {
            override fun run() {
                uiState = pipeline.state.get()
                // The slots change behind the UI's back when a load off the wall lands.
                // The same list comes back until they do, so this recomposes nothing
                // the rest of the time.
                gemTargets = pipeline.gemTargets.all()
                arSource?.let { recording = it.isRecording }
                // The two live-camera modes get the log started for them the moment the
                // mode becomes active, for the same reason Gems gets the LED-wall preset:
                // there is one trip to the room, and a setting whose absence is only
                // discovered afterwards is not one to leave to memory. An explicit Stop
                // is respected.
                val liveMode = uiState.isGemsMode || uiState.isTerminalMode || uiState.isSpotMode ||
                    uiState.isMinesMode || uiState.isLinkMode || uiState.isUndercoverMode
                if (liveMode && !cameraFree && !loggingSuppressed && !logCapture.isRunning) {
                    startLogging()
                }
                isLogging = logCapture.isRunning
                logSummary = logCapture.describe().takeIf { it.isNotEmpty() }
                checkForCameraFallback()
                glView.postDelayed(this, 50)
            }
        }, 50)
    }

    /**
     * Rebuilds the camera without sharing if sharing has failed.
     *
     * This is the one failure that cannot be recovered in place: a session created to
     * share the camera cannot fall back to letting ARCore open one, so once the shared
     * path gives up that session will never produce another frame. Rebuilding costs the
     * exposure dial and the wall fit; not rebuilding costs the app.
     *
     * Once only. If the plain path fails too, the problem is not the sharing and
     * restarting the source in a loop would only hide it.
     */
    private fun checkForCameraFallback() {
        if (!useSharedCamera || cameraFallbackDone) return
        if (pipeline.frameSource.get()?.cameraFailed != true) return
        cameraFallbackDone = true
        useSharedCamera = false
        Log.w(TAG, "shared camera failed; restarting without it, exposure control is gone")
        toast("Camera sharing failed on this device: no exposure control")
        startLiveSource()
    }

    private var cameraFallbackDone = false

    override fun onResume() {
        super.onResume()
        // A guide, Spellinator or Jumble keeps the camera off across a background trip as
        // well as within one.
        if (!cameraFree) resumeScanning()
        ContextCompat.registerReceiver(
            this,
            debugReceiver,
            IntentFilter(DEBUG_ACTION),
            ContextCompat.RECEIVER_EXPORTED,
        )
    }

    override fun onPause() {
        super.onPause()
        // The camera goes with the screen; what has been taken is already in the lobby.
        insideOutScan.stop()
        if (!cameraFree) pauseScanning()
        try {
            unregisterReceiver(debugReceiver)
        } catch (_: IllegalArgumentException) {
            // Not registered; harmless.
        }
    }

    /** Starts or resumes whatever should be driving frames, asking for the camera first if need be. */
    private fun resumeScanning() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestCamera.launch(Manifest.permission.CAMERA)
        } else if (intent?.getBooleanExtra("camprobe", false) == true && probe == null) {
            runCameraProbe()
        } else if (pipeline.frameSource.get() == null) {
            startLiveSource()
        } else {
            resumeSource(pipeline.frameSource.get())
        }
        glView.onResume()
    }

    private fun pauseScanning() {
        glView.onPause()
        // Whatever is driving, not just ARCore: the plain camera holds the device open
        // and has to give it back, or coming out of the background finds it taken.
        pipeline.frameSource.get()?.pause()
        sessionResumed = false
    }

    // --- Guide rooms -----------------------------------------------------

    private fun enterGuide(room: StrategyRoom) {
        Log.i(TAG, "mode selected: ${room.id} guide")
        showLanding = false
        val wasScanning = !cameraFree
        closeSpell()
        closeJumble()
        closeSequence()
        closeJigsaw()
        simonOpen = false
        guideRoom = room
        closeInsideOut()
        if (wasScanning) pauseScanning()
        loadStrategyGuides()
    }

    private fun enterSpell() {
        Log.i(TAG, "mode selected: spellinator")
        showLanding = false
        val wasScanning = !cameraFree
        guideRoom = null
        closeJumble()
        closeSequence()
        closeJigsaw()
        simonOpen = false
        spellOpen = true
        closeInsideOut()
        if (wasScanning) pauseScanning()
        spell.open()
    }

    private fun closeSpell() {
        if (!spellOpen) return
        spellOpen = false
        spell.close()
    }

    private fun enterJumble() {
        Log.i(TAG, "mode selected: jumble")
        showLanding = false
        val wasScanning = !cameraFree
        guideRoom = null
        closeSpell()
        closeSequence()
        closeJigsaw()
        simonOpen = false
        jumbleOpen = true
        closeInsideOut()
        if (wasScanning) pauseScanning()
        spell.openJumble()
    }

    private fun closeJumble() {
        if (!jumbleOpen) return
        jumbleOpen = false
        spell.closeJumble()
    }

    private fun enterSequence() {
        Log.i(TAG, "mode selected: sequence")
        showLanding = false
        val wasScanning = !cameraFree
        guideRoom = null
        closeSpell()
        closeJumble()
        closeJigsaw()
        simonOpen = false
        sequenceOpen = true
        closeInsideOut()
        if (wasScanning) pauseScanning()
        spell.openSequence()
    }

    private fun closeSequence() {
        if (!sequenceOpen) return
        sequenceOpen = false
        spell.closeSequence()
    }

    private fun enterJigsaw() {
        Log.i(TAG, "mode selected: jigsaw")
        showLanding = false
        val wasScanning = !cameraFree
        guideRoom = null
        closeSpell()
        closeJumble()
        closeSequence()
        simonOpen = false
        jigsawOpen = true
        closeInsideOut()
        if (wasScanning) pauseScanning()
        spell.openJigsaw()
    }

    private fun closeJigsaw() {
        if (!jigsawOpen) return
        jigsawOpen = false
        spell.closeJigsaw()
    }

    private fun enterInsideOut() {
        Log.i(TAG, "mode selected: inside out")
        showLanding = false
        val wasScanning = !cameraFree
        guideRoom = null
        closeSpell()
        closeJumble()
        closeSequence()
        closeJigsaw()
        simonOpen = false
        insideOutOpen = true
        if (wasScanning) pauseScanning()
        spell.openInsideOut()
    }

    private fun closeInsideOut() {
        if (!insideOutOpen) return
        insideOutOpen = false
        insideOutScan.stop()
        spell.closeInsideOut()
    }

    private fun enterSimon() {
        Log.i(TAG, "mode selected: simon")
        showLanding = false
        val wasScanning = !cameraFree
        guideRoom = null
        closeSpell()
        closeJumble()
        closeSequence()
        closeJigsaw()
        simonOpen = true
        closeInsideOut()
        if (wasScanning) pauseScanning()
    }

    /** Back to a camera mode from a guide, Spellinator, Jumble, Sequence, Jigsaw, Simon Says or Inside Out. */
    private fun leaveCameraFree() {
        if (!cameraFree) return
        guideRoom = null
        closeSpell()
        closeJumble()
        closeSequence()
        closeJigsaw()
        closeInsideOut()
        simonOpen = false
        resumeScanning()
    }

    /**
     * Reads every room's stages and team splits once, off the main thread, the room on
     * screen first.
     *
     * The splits are worked out ahead of time and bundled next to the stage files (see
     * `StrategySplits`): finding them takes minutes of search, reading them a moment. A
     * stage file corrected without regenerating its splits fails the tests, so what is
     * read here always matches the stages.
     */
    private fun loadStrategyGuides() {
        if (strategyLoading) return
        strategyLoading = true
        val rooms = listOfNotNull(guideRoom) + StrategyRoom.entries.filter { it != guideRoom }
        Thread({
            for (room in rooms) {
                val levels = StrategySplits.levels(room)
                runOnUiThread { strategyGuides = strategyGuides + (room to levels) }
            }
        }, "strategy-guides").start()
    }

    override fun onDestroy() {
        super.onDestroy()
        spell.release()
        spot.release()
        spotLobby.release()
        jigsaw.release()
        insideOutScan.release()
        mines.release()
        minesPlanner.release()
        link.release()
        linkPlanner.release()
        undercover.release()
        probe?.close()
        pipeline.release()
        pipeline.frameSource.get()?.close()
    }

    // --- Sources ---------------------------------------------------------

    private fun runCameraProbe() {
        val micros = if (launchShutterMicros > 0) launchShutterMicros else 4000L
        val iso = if (launchIso > 0) launchIso else 100
        val id = try {
            getSystemService(android.hardware.camera2.CameraManager::class.java).cameraIdList.first()
        } catch (e: Exception) {
            toast("probe: no camera: ${e.message}")
            return
        }
        val p = CameraProbe(this)
        probe = p
        p.run(id, micros * 1000L, iso)
        glView.postDelayed({ toast(p.result) }, 3000)
    }

    /**
     * Link, the host's Fix: steps one button of one panel of the lobby's [board] through the
     * five colours, and sends the board corrected -- everyone sees it, and it is planned again.
     */
    private fun correctLink(board: String?, panel: Int, cell: Int) {
        val wall = board?.let { runCatching { LinkWall.parse(it) }.getOrNull() } ?: return
        if (panel !in wall.panels.indices || cell !in 0 until LinkPanel.CELLS) return
        val now = wall.panels[panel].cells[cell]
        val next = (now + 1).mod(LinkColour.COUNT)
        linkPlanner.corrected(panel, cell, next)
        link.record("corrected ${wall.label(panel)} button ${cell + 1}: ${LinkColour.name(now)} -> ${LinkColour.name(next)}\n")
        spell.setLinkBoard(LinkLobbyPlanner.boardText(wall.withCell(panel, cell, next)))
    }

    /**
     * Chooses the puzzle type, and with it the camera.
     *
     * The two are not independent any more. Four modes read the camera frame directly and
     * want no pose at all, so they run on a plain Camera2 source; everything else needs
     * the pose and runs on ARCore. Gems is there because ARCore will not pass its
     * exposure request through to the sensor, Terminal because the wall it reads is
     * being played while it is read and there is nothing worth accumulating, Spot
     * because it compares photos of a flat screen, which needs no pose to line up, and
     * Mines for Gems' exposure and because its answer is drawn in the app, not on the wall. Switching
     * modes therefore switches the source, which is heavier than it used to be -- but it
     * happens on a deliberate tap, and the alternative is a mode that cannot see the
     * wall it is pointed at.
     */
    private fun selectPuzzleMode(id: String?) {
        Log.i(TAG, "mode selected: ${id ?: "automatic"}")
        showLanding = false
        leaveCameraFree()
        pipeline.selectPuzzleMode(id)
        val wantsLiveCamera = id == GemAdapter.ID || id == TerminalAdapter.ID || id == SpotFinder.ID ||
            id == BombAdapter.ID || id == LinkScanner.ID || id == UndercoverScanner.ID
        if (wantsLiveCamera != usingLiveCamera) {
            usingLiveCamera = wantsLiveCamera
            startLiveSource()
        }
    }

    /** True while the plain Camera2 source is driving, i.e. Gems, Terminal, Spot or Mines. */
    private var usingLiveCamera = false

    private fun startLiveSource() {
        if (usingLiveCamera) {
            Log.i(TAG, "startLiveSource(): plain Camera2 for the pose-free modes")
            swapSource {
                arSource = null
                Camera2FrameSource(this).also { source ->
                    if (launchShutterMicros > 0 || launchIso > 0) {
                        source.tuning.update { t ->
                            t.copy(
                                mode = CameraTuning.Mode.MANUAL,
                                exposureNanos = if (launchShutterMicros > 0) {
                                    launchShutterMicros * 1000L
                                } else {
                                    t.exposureNanos
                                },
                                iso = if (launchIso > 0) launchIso else t.iso,
                            )
                        }
                    }
                }
            }
            replayName = null
            return
        }
        val ready = ensureArCore()
        Log.i(TAG, "startLiveSource(): arcoreReady=$ready")
        if (!ready) return
        swapSource {
            ArCoreFrameSource(
                context = this,
                useSharedCamera = useSharedCamera,
                preferDetail = preferDetail,
            ).also {
                if (launchShutterMicros > 0 || launchIso > 0) {
                    it.tuning.update { s ->
                        s.copy(
                            mode = CameraTuning.Mode.MANUAL,
                            exposureNanos = if (launchShutterMicros > 0) {
                                launchShutterMicros * 1000L
                            } else {
                                s.exposureNanos
                            },
                            iso = if (launchIso > 0) launchIso else s.iso,
                        )
                    }
                }
                it.create()
                arSource = it
            }
        }
        replayName = null
        resumeArSession()
    }

    private fun openReplay(uri: Uri) {
        // An ARCore recording is an MP4 with extra tracks, so we cannot tell the two
        // apart by extension. Try the faithful path first and fall back to plain
        // decode, telling the user which one they got -- the difference matters,
        // because only the AR dataset path reproduces the real geometry.
        if (ensureArCore()) {
            try {
                swapSource {
                    ArCoreFrameSource(this, playbackDataset = uri).also {
                        it.create()
                        arSource = it
                    }
                }
                resumeArSession()
                replayName = "AR recording"
                toast("Replaying with recorded ARCore tracking")
                return
            } catch (e: Exception) {
                Log.i(TAG, "not an ARCore dataset, falling back to plain video", e)
            }
        }
        swapSource {
            arSource = null
            VideoFrameSource(this, uri)
        }
        replayName = "plain video (vision-only)"
        toast("No AR data in this file: detection only, geometry is approximate")
    }

    private fun openLastRecording() {
        val last = sessionStore.mostRecentRecording()
        if (last == null) {
            toast("No recordings yet")
            return
        }
        openReplay(last)
    }

    private fun swapSource(factory: () -> FrameSource) {
        val previous = pipeline.frameSource.get()

        // Retire the outgoing AR session before building the incoming one, and clear
        // the resumed flag with it.
        //
        // That flag is the whole reason replay never worked. resumeArSession() is a
        // no-op while it believes a session is already running, so a freshly created
        // playback session was left paused and every update() on it threw
        // SessionPausedException -- which surfaced as a replay that silently did
        // nothing while the live camera carried on underneath.
        val outgoing = arSource
        outgoing?.pause()
        sessionResumed = false

        val next = try {
            factory()
        } catch (e: Exception) {
            Log.e(TAG, "failed to create frame source", e)
            toast("Could not open that source: ${e.message}")
            // The factory failed, so arSource is still the outgoing one. Put it back
            // rather than leaving the app with a paused camera and no way to recover.
            if (arSource === outgoing) resumeArSession()
            return
        }
        // Resume before publishing, not after. The GL thread starts calling update()
        // the instant the source is visible to it, and a session that is not resumed
        // yet throws SessionPausedException on every one of those calls. Harmless in
        // itself -- the next frame succeeds -- but it buried the genuine failure above
        // in identical noise, which cost more than the race ever did.
        resumeSource(next)
        pipeline.frameSource.set(next)
        // attachTexture must run on the GL thread; the renderer owns the texture name.
        glView.queueEvent {
            previous?.close()
            pipeline.restartEverything()
        }
    }

    /**
     * Starts whichever source is in play.
     *
     * Generic rather than ARCore-specific since Gems arrived: the plain camera needs
     * resuming exactly as much, and an earlier version of this only knew how to start an
     * ARCore session, so picking Gems produced a black screen and no error anywhere.
     *
     * [sessionResumed] still guards only the ARCore path, where a double resume is what
     * it was written to prevent; the camera source is idempotent about it.
     */
    private fun resumeSource(source: FrameSource?) {
        if (source == null) return
        if (source === arSource && sessionResumed) return
        try {
            source.resume()
            if (source === arSource) sessionResumed = true
        } catch (e: Exception) {
            Log.e(TAG, "source resume failed", e)
            toast("Could not start the camera: ${e.message}")
        }
    }

    private fun resumeArSession() = resumeSource(arSource)

    private fun toggleRecording() {
        val source = arSource
        if (source == null) {
            toast("Recording needs the live camera")
            return
        }
        if (source.isRecording) {
            source.stopRecording()
            recording = false
            toast("Recording saved")
            return
        }
        // ARCore refuses to begin recording on a running session, so bounce it.
        val destination = sessionStore.newRecordingUri()
        source.pause()
        sessionResumed = false
        if (source.startRecording(destination)) {
            resumeArSession()
            recording = true
            toast("Recording; replay it later to debug this scan")
        } else {
            resumeArSession()
            toast("Could not start recording")
        }
    }

    private fun ensureArCore(): Boolean {
        return try {
            when (ArCoreApk.getInstance().requestInstall(this, true)) {
                ArCoreApk.InstallStatus.INSTALLED -> true
                // ARCore is installing; Play hands control back and we retry in onResume.
                ArCoreApk.InstallStatus.INSTALL_REQUESTED -> false
            }
        } catch (e: UnavailableException) {
            toast("ARCore is not available on this device: ${e.message}")
            false
        }
    }

    /**
     * Display rotation as a `Surface.ROTATION_*` constant, which ARCore needs to build
     * its camera-texture transform.
     */
    private fun currentDisplayRotation(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.rotation ?: Surface.ROTATION_0
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.rotation
        }

    // --- Getting the run off the phone ----------------------------------

    /**
     * Starts writing this process's log to a file on the phone.
     *
     * The heartbeat has always been written; until now it was only ever *read* over adb,
     * which quietly made a cable a precondition for the mode most likely to need
     * diagnosing and least likely to have one. The ring buffer is shared with every
     * other process and wraps without saying so, so "plug the phone in afterwards" is
     * not a substitute -- by then the interesting part may be gone.
     */
    private fun startLogging() {
        if (logCapture.start(logHeader())) {
            Log.i(TAG, "logging to ${logCapture.file?.absolutePath}")
        } else {
            toast(logCapture.failure ?: "Could not start logging")
        }
    }

    private fun toggleLogging() {
        if (logCapture.isRunning) {
            // Only a deliberate stop suppresses the auto-start; anything else and the
            // button would look broken in Gems, where the poll would restart it at once.
            loggingSuppressed = true
            logCapture.stop()
            toast("Log saved: ${logCapture.file?.name}")
        } else {
            loggingSuppressed = false
            startLogging()
        }
    }

    /**
     * What `device.txt` used to carry, written into the log itself.
     *
     * In the file rather than beside it because the two get separated: a log pasted into
     * a message arrives without the folder it came from, and a run whose device, build
     * and camera settings are unknown supports whichever conclusion the reader already
     * had.
     */
    private fun logHeader(): List<String> = listOf(
        "device:  ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})",
        "android: ${Build.VERSION.RELEASE} (sdk ${Build.VERSION.SDK_INT})",
        "app:     ${packageManager.getPackageInfo(packageName, 0).versionName}",
        // In the header rather than left to ARCore's own log lines, which the tag filter
        // drops: the version is worth a line and the running commentary is not.
        "arcore:  ${versionOf("com.google.ar.core")}",
        "flags:   sharedcam=$useSharedCamera detail=$preferDetail",
    )

    private fun versionOf(pkg: String): String = try {
        packageManager.getPackageInfo(pkg, 0).versionName ?: "unknown"
    } catch (e: Exception) {
        "not installed"
    }

    /**
     * Starts recording what the gem scanner is reading, into the app's files directory.
     *
     * This is what [toggleRecording] is for every other mode. It has to be a different
     * thing rather than a branch inside it: an ARCore dataset replays through ARCore's
     * own tracker and is a regression test of the whole stack, and Gems has no tracker,
     * no pose and no ARCore session to record from. What it has instead is a frame and
     * the reading made of that frame, which is all its answer ever depended on -- so
     * that is what gets written. See [com.puzzlesolver.app.record.GemRecorder].
     *
     * Reachable from a button and from the debug broadcast. The button is the one that
     * matters, because a capture is only worth anything while the phone is pointed at
     * the wall; the broadcast is for scripting a sequence, and for triggering one
     * without the tap jogging the aim.
     */
    private fun startGemCapture(frames: Int, intervalMillis: Long) {
        val directory = java.io.File(getExternalFilesDir(null), "gems")
        pipeline.startGemCapture(directory, frames, intervalMillis)
        Log.i(TAG, "gem capture: $frames frames every ${intervalMillis}ms -> $directory")
        toast("Capturing $frames frames -- keep the wall in view")
    }

    /**
     * The same, for the terminal wall.
     *
     * Its own directory rather than a shared one, because the two write different formats
     * and the offline tools that read them -- `TerminalReplay` and `TerminalWallTest` --
     * take a directory and expect everything in it to be theirs.
     */
    private fun startTerminalCapture(frames: Int, intervalMillis: Long) {
        val directory = java.io.File(getExternalFilesDir(null), "terminal")
        pipeline.startTerminalCapture(directory, frames, intervalMillis)
        Log.i(TAG, "terminal capture: $frames frames every ${intervalMillis}ms -> $directory")
        toast("Capturing $frames frames -- keep the wall in view")
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private companion object {
        const val TAG = "MainActivity"
        const val DEBUG_ACTION = "com.puzzlesolver.app.DEBUG"

        /**
         * Twelve frames just under a second apart.
         *
         * Long enough to span a pan, an auto-exposure step and most of a round; short
         * enough that the phone is still pointed where the user meant it to be by the
         * end. Both are overridable from the broadcast, because the right answer depends
         * on which of those turns out to be the problem and that is not known in advance.
         */
        const val CAPTURE_FRAMES = 12
        const val CAPTURE_INTERVAL_MS = 900L
    }
}
