package com.puzzlesolver.app.ui

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.SweepGradientShader
import androidx.compose.ui.graphics.lerp
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.puzzlesolver.app.insideout.InsideOutPlans
import com.puzzlesolver.app.insideout.InsideOutScanner
import com.puzzlesolver.core.puzzle.insideout.InsideOutPlan
import com.puzzlesolver.core.puzzle.insideout.InsideOutRoom
import com.puzzlesolver.core.puzzle.insideout.Visit
import com.puzzlesolver.spell.InsideOutBoard
import com.puzzlesolver.spell.client.Link
import com.puzzlesolver.spell.client.Room
import com.puzzlesolver.spell.client.ServerAddress
import com.puzzlesolver.spell.client.SpellState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.min

/** The landing page's id for Inside Out; like Sequence, not a scanning mode, so not in the registry. */
const val INSIDE_OUT_ID = "inside_out"

private const val TAG = "InsideOut"

/**
 * Inside Out: the room's eight displays, each framed by five bands of light in the players'
 * colours, scanned by the host and put right by anyone; once every display is in, every phone
 * shows its player what to hit next, outer bands first.
 *
 * Spellinator's lobby -- the same server, host and join, seats kept across a dropped link --
 * with a map of the room in place of the letters. The host says how many play, two to five:
 * the colours in play are that many of blue, orange, pink, red and brown, in that order.
 * Each player taps their own colour. The host scans the displays with the camera, and each
 * goes to the lobby as it is read ([InsideOutScanScreen]). Anyone taps a display on the map to
 * correct its bands, or to fill it in by hand, leaving empty the ones not in use. The plan is
 * worked out on every phone from the board, the same on each, and each player steps through
 * their own route with Back and Next: on the map a light runs round the bands to hit, and a
 * pulsing arrow comes in from the display before. Nothing is spelt out in words.
 */
@Composable
fun InsideOutScreen(
    state: SpellState,
    /** The server in use, Spellinator's, or null if none has been set. */
    server: String?,
    scan: InsideOutScanner.State,
    onHost: () -> Unit,
    onJoin: (String) -> Unit,
    onLeave: () -> Unit,
    /** Host only: scan the room, these colours being in play. */
    onScan: (String) -> Unit,
    onAimScan: (Int) -> Unit,
    onCloseScan: () -> Unit,
    onSetPlayers: (Int) -> Unit,
    onSetRings: (Int, String) -> Unit,
    onSetColour: (Char?) -> Unit,
    onReset: () -> Unit,
    onDismissNotice: (Long) -> Unit,
    /** Returns what is wrong with the address, or null once it is set. */
    onSetServer: (String) -> String?,
) {
    var editingServer by remember { mutableStateOf(false) }
    Box(
        Modifier
            .fillMaxSize()
            .background(BACKGROUND)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        val room = state.room
        val hosting = room?.isHost == true
        LaunchedEffect(hosting) { if (!hosting) onCloseScan() }
        if (room != null) {
            RoomView(room, state.link, onLeave, onScan, onSetPlayers, onSetRings, onSetColour, onReset)
        } else {
            Lobbies(state, server, onHost, onJoin, onEditServer = { editingServer = true })
        }
        NoticeBanner(state.notice, onDismissNotice, Modifier.align(Alignment.TopCenter))
    }
    if (scan.open) InsideOutScanScreen(scan, onAimScan, onCloseScan)
    if (editingServer) {
        ServerDialog(server, onSetServer, onDone = { editingServer = false })
    }
}

/** The room's colours, as [InsideOutBoard.COLOURS] spells them: red is G there. */
internal val INSIDE_OUT_COLOURS: Map<Char, Color> = mapOf(
    'B' to Color(0xFF3D8BFF),
    'G' to Color(0xFFFF2D3A),
    'O' to Color(0xFFFF8A1F),
    'P' to Color(0xFFFF6FB5),
    'N' to Color(0xFFB0753F),
)

private val NAMES = mapOf('B' to "Blue", 'G' to "Red", 'O' to "Orange", 'P' to "Pink", 'N' to "Brown")

private fun colourOf(c: Char): Color = INSIDE_OUT_COLOURS[c] ?: UNSET_BAND

private fun nameOf(c: Char): String = NAMES[c] ?: "?"

// --- Not in a lobby ------------------------------------------------------

@Composable
private fun Lobbies(
    state: SpellState,
    server: String?,
    onHost: () -> Unit,
    onJoin: (String) -> Unit,
    onEditServer: () -> Unit,
) {
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Inside Out", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 22.sp)
            Spacer(Modifier.weight(1f))
            if (server != null) LinkPill(state.link)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "The host scans the room's displays; each phone then shows its player what to hit next.",
            color = TEXT_DIM,
            fontSize = 13.sp,
        )
        Spacer(Modifier.height(16.dp))
        if (server == null) {
            Text(
                "No server set. Inside Out needs one to put phones in a lobby together: the same one as Spellinator.",
                color = TEXT_DIM,
                fontSize = 14.sp,
            )
            Spacer(Modifier.height(12.dp))
            BigButton("Set the server", ACCENT, enabled = true, onClick = onEditServer)
            return@Column
        }
        BigButton(
            text = if (state.joining) "Opening a lobby" else "Host a lobby",
            colour = ACCENT,
            enabled = !state.joining,
            onClick = onHost,
        )
        Spacer(Modifier.height(22.dp))
        Text("OPEN LOBBIES", color = TEXT_FAINT, fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (state.lobbies.isEmpty()) {
                Text(
                    if (state.link is Link.Online) "None yet. Host one and it shows up here on everyone else's phone."
                    else "Waiting for the server.",
                    color = TEXT_DIM,
                    fontSize = 14.sp,
                )
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.lobbies, key = { it.id }) { lobby ->
                        WallLobbyRow(lobby, enabled = !state.joining) { onJoin(lobby.id) }
                    }
                }
            }
        }
        Text(
            "Server: ${ServerAddress.describe(server)}",
            color = TEXT_FAINT,
            fontSize = 12.sp,
            modifier = Modifier.clickable(onClick = onEditServer).padding(vertical = 8.dp),
        )
    }
}

// --- In a lobby ----------------------------------------------------------

/** Where the plan stands for the board on screen. */
private sealed interface Planning {
    /** Some display is not set yet. */
    data object Waiting : Planning

    data object Working : Planning

    data class Ready(val plan: InsideOutPlan) : Planning
}

/**
 * What the map shows of this phone's route at one step of it: the visit to make, where it is
 * walked from, and the bands gone by then.
 */
private class Focus(
    /** The visit to make now; null once the route is done. */
    val target: Visit?,
    /** The display walked from to make it: null at the start of the route, or staying put. */
    val from: Int?,
    /** Each display's bands cleared by everyone by the time of [target], a bit a band. */
    val cleared: IntArray,
) {
    /** [target]'s bands on [display], a bit a band; none on any other display. */
    fun targets(display: Int): Int =
        target?.takeIf { it.display == display }?.rings?.fold(0) { m, r -> m or (1 shl r) } ?: 0

    companion object {
        /**
         * [route]'s step [step], [route.size] being the end of it. The bands cleared are those
         * the plan has gone by the time the visit starts -- every band outside the target's own,
         * so those are always the outermost lit -- or, at the end, by the route's last hit.
         */
        fun of(plan: InsideOutPlan, route: List<Visit>, step: Int): Focus {
            val target = route.getOrNull(step)
            val from = if (target != null && step > 0) route[step - 1].display.takeIf { it != target.display } else null
            val time = target?.start ?: route.lastOrNull()?.end ?: 0
            val cleared = IntArray(InsideOutBoard.DISPLAYS)
            for (v in plan.visits) {
                if (v.end <= time) for (r in v.rings) cleared[v.display] = cleared[v.display] or (1 shl r)
            }
            return Focus(target, from, cleared)
        }
    }
}

@Composable
private fun RoomView(
    room: Room,
    link: Link,
    onLeave: () -> Unit,
    onScan: (String) -> Unit,
    onSetPlayers: (Int) -> Unit,
    onSetRings: (Int, String) -> Unit,
    onSetColour: (Char?) -> Unit,
    onReset: () -> Unit,
) {
    val players = room.ioPlayers.takeIf { it in InsideOutBoard.PLAYERS } ?: InsideOutBoard.DEFAULT_PLAYERS
    val pool = InsideOutBoard.pool(players)
    val rings = room.ioRings.takeIf { it.size == InsideOutBoard.DISPLAYS } ?: List(InsideOutBoard.DISPLAYS) { InsideOutBoard.EMPTY }
    val planning by produceState<Planning>(Planning.Waiting, rings, players) {
        if (!InsideOutBoard.complete(rings)) {
            value = Planning.Waiting
            return@produceState
        }
        value = Planning.Working
        // A burst of taps -- a display corrected band by band -- is planned once, at its end.
        delay(250)
        val plan = withContext(Dispatchers.Default) {
            val t0 = System.nanoTime()
            InsideOutPlans.plan(rings, players)?.also { plan ->
                val ms = (System.nanoTime() - t0) / 1_000_000
                Log.i(TAG, "plan: $players players, $ms ms, finish ${plan.finish}, walking ${plan.walking}, optimal ${plan.optimal}, nodes ${plan.nodes}")
                for ((i, c) in pool.withIndex()) {
                    Log.i(TAG, "plan: ${nameOf(c)} " + plan.path(i).joinToString(" ") { v ->
                        InsideOutPlans.NAMES[v.display] + if (v.hits > 1) "x${v.hits}" else ""
                    })
                }
            }
        }
        value = if (plan == null) Planning.Waiting else Planning.Ready(plan)
    }
    var editing by remember(room.lobby) { mutableStateOf<Int?>(null) }
    val plan = (planning as? Planning.Ready)?.plan
    val mine = room.colour?.takeIf { it in pool }
    val route = if (plan != null && mine != null) plan.path(pool.indexOf(mine)) else null
    // Each phone steps through its own route, from the top again whenever the route changes.
    var step by remember(route) { mutableIntStateOf(0) }
    val focus = if (plan != null && route != null) Focus.of(plan, route, step.coerceIn(0, route.size)) else null
    val tint = mine?.let { colourOf(it) } ?: Color.White

    Box(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
            val width = maxWidth
            val height = maxHeight
            if (width > height) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    RoomMap(rings, focus, tint, editing, { editing = it }, Modifier.fillMaxHeight().width(height))
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        Top(room, link, onLeave)
                        Spacer(Modifier.height(8.dp))
                        Team(room, players, pool, onSetPlayers, onSetColour, onReset)
                        Spacer(Modifier.weight(1f))
                        if (room.isHost) ScanButton(rings) { onScan(pool) }
                        Spacer(Modifier.height(8.dp))
                        Steps(planning, rings, mine, route, step, tint) { step = it }
                    }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Top(room, link, onLeave)
                    Spacer(Modifier.height(8.dp))
                    Team(room, players, pool, onSetPlayers, onSetColour, onReset)
                    Spacer(Modifier.height(6.dp))
                    RoomMap(rings, focus, tint, editing, { editing = it }, Modifier.weight(1f).fillMaxWidth())
                    Spacer(Modifier.height(10.dp))
                    if (room.isHost) {
                        ScanButton(rings) { onScan(pool) }
                        Spacer(Modifier.height(8.dp))
                    }
                    Steps(planning, rings, mine, route, step, tint) { step = it }
                }
            }
        }

        val display = editing
        if (display != null) {
            BackHandler { editing = null }
            RingEditor(
                display = display,
                bands = rings[display],
                pool = pool,
                onSet = { onSetRings(display, it) },
                onNext = { editing = (display + 1) % InsideOutBoard.DISPLAYS },
                onDismiss = { editing = null },
            )
        }
    }
}

@Composable
private fun Top(room: Room, link: Link, onLeave: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Lobby ", color = TEXT_DIM, fontSize = 14.sp)
        Text(
            room.lobby,
            color = Color.White,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 20.sp,
            letterSpacing = 2.sp,
        )
        Spacer(Modifier.width(10.dp))
        val me = room.me
        Text(
            if (me == null) "Rejoining" else "You: P$me" + if (room.isHost) " · host" else "",
            color = TEXT_DIM,
            fontSize = 13.sp,
        )
        Spacer(Modifier.weight(1f))
        LinkPill(link)
        Spacer(Modifier.width(6.dp))
        LeaveButton(onLeave)
    }
    if (!room.seated) {
        Text(
            "Reconnecting. Keep going: your rings go through when it is back.",
            color = AMBER,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/**
 * How many play -- the host's to change -- and which colour is whose: a chip per colour in
 * play, with the seats that have taken it, and this phone's own picked out. A tap on a colour
 * takes it; on this phone's own, gives it back.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Team(
    room: Room,
    players: Int,
    pool: String,
    onSetPlayers: (Int) -> Unit,
    onSetColour: (Char?) -> Unit,
    onReset: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("PLAYERS", color = TEXT_FAINT, fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(10.dp))
            for (n in InsideOutBoard.PLAYERS) {
                val on = n == players
                val shape = RoundedCornerShape(8.dp)
                Box(
                    Modifier
                        .padding(end = 6.dp)
                        .size(width = 38.dp, height = 32.dp)
                        .alpha(if (on || room.isHost) 1f else 0.35f)
                        .background(if (on) ACCENT else KEY, shape)
                        .clickable(enabled = room.isHost && !on) { onSetPlayers(n) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("$n", color = if (on) INK else TEXT, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
            }
            Spacer(Modifier.weight(1f))
            if (room.isHost) {
                ResetButton(enabled = room.ioRings.any { it != InsideOutBoard.EMPTY }, onReset = onReset)
            } else if (room.host > 0) {
                Text("P${room.host} sets", color = TEXT_FAINT, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (c in pool) {
                val mine = room.colour == c
                val seats = room.players.filter { it.colour?.firstOrNull() == c }.map { it.id }
                val shape = RoundedCornerShape(10.dp)
                Row(
                    Modifier
                        .background(if (mine) colourOf(c) else CARD, shape)
                        .border(if (mine) 2.dp else 1.dp, if (mine) Color.White else colourOf(c), shape)
                        .clickable { onSetColour(if (mine) null else c) }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!mine) Box(Modifier.size(10.dp).background(colourOf(c), CircleShape))
                    if (!mine) Spacer(Modifier.width(6.dp))
                    Text(nameOf(c), color = if (mine) INK else TEXT, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    if (seats.isNotEmpty()) {
                        Text(
                            "  " + seats.joinToString(" ") { "P$it" },
                            color = if (mine) INK.copy(alpha = 0.7f) else TEXT_FAINT,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }
        val unpicked = room.players.filter { p -> p.colour?.firstOrNull()?.let { it in pool } != true }.map { it.id }
        val hint = when {
            room.me in unpicked -> "Tap your colour."
            unpicked.isNotEmpty() -> "Not picked yet: " + unpicked.joinToString(", ") { "P$it" }
            else -> null
        }
        Text(hint ?: "", color = if (room.me in unpicked) AMBER else TEXT_FAINT, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

/** Two taps, so a stray thumb does not wipe everyone's rings. */
@Composable
private fun ResetButton(enabled: Boolean, onReset: () -> Unit) {
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(armed) {
        if (armed) {
            delay(3_000)
            armed = false
        }
    }
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier
            .alpha(if (enabled) 1f else 0.4f)
            .background(if (armed) RED else Color.Transparent, shape)
            .border(1.dp, RED, shape)
            .clickable(enabled = enabled) {
                if (armed) {
                    armed = false
                    onReset()
                } else {
                    armed = true
                }
            }
            .padding(horizontal = 12.dp, vertical = 7.dp),
    ) {
        Text(if (armed) "Tap to wipe" else "Wipe", color = if (armed) Color.White else RED, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
    }
}

// --- The map -------------------------------------------------------------

/**
 * Where everything goes on a map [width] by [height]: the room as a box at the top, north up,
 * as tall as the space allows up to half as tall again as it is wide, and its displays on a
 * grid of three columns and four rows -- N in the middle of the top row, the east wall's two
 * down the right, the west wall's down the left, the south wall's three along the bottom --
 * each as large as its cell allows, the room's own shape: wider than tall.
 */
private class MapGeometry(width: Float, height: Float) {
    val roomWidth: Float
    val roomHeight: Float

    init {
        var w = width * 0.98f
        var h = height * 0.98f
        if (h > w * 1.5f) h = w * 1.5f
        if (h < w * 0.9f) w = h / 0.9f
        roomWidth = w
        roomHeight = h
    }

    val left = (width - roomWidth) / 2f
    val top = min((height - roomHeight) / 2f, roomHeight * 0.01f)
    private val pad = roomWidth * 0.025f
    private val cellWidth = (roomWidth - 2 * pad) / 3f
    private val cellHeight = (roomHeight - 2 * pad) / 4f

    /** Every display's size: as wide as its cell allows, and between 1.15 and 1.7 times as wide as tall. */
    val size: Size = run {
        var h = min(cellHeight * 0.84f, cellWidth * 0.93f / 1.15f)
        val w = min(cellWidth * 0.93f, h * 1.7f)
        h = min(h, w / 1.15f)
        Size(w, h)
    }

    val centres: List<Offset> = InsideOutRoom.PLACES.map { p ->
        val column = when {
            p.x < 0.4 -> 0
            p.x > 0.6 -> 2
            else -> 1
        }
        val row = when {
            p.y >= 1.0 -> 0
            p.y <= 0.0 -> 3
            p.y > 0.5 -> 1
            else -> 2
        }
        Offset(left + pad + cellWidth * (column + 0.5f), top + pad + cellHeight * (row + 0.5f))
    }

    val middle = Offset(left + roomWidth / 2f, top + roomHeight / 2f)

    /** Where the compass mark goes: the top-left cell, which has no display. */
    val compass = Offset(left + pad + cellWidth * 0.3f, top + pad + cellHeight * 0.25f)

    /** The display a tap at [at] is on, or near: within its cell. */
    fun displayAt(at: Offset): Int? = centres.indices.firstOrNull {
        val c = centres[it]
        kotlin.math.abs(at.x - c.x) <= cellWidth / 2f && kotlin.math.abs(at.y - c.y) <= cellHeight / 2f
    }

    /** The point on the edge of the display at [centre], [gap] out from it, in the direction [unit]. */
    fun edge(centre: Offset, unit: Offset, gap: Float): Offset {
        val hw = size.width / 2f + gap
        val hh = size.height / 2f + gap
        val t = min(
            if (unit.x != 0f) hw / kotlin.math.abs(unit.x) else Float.MAX_VALUE,
            if (unit.y != 0f) hh / kotlin.math.abs(unit.y) else Float.MAX_VALUE,
        )
        return centre + unit * t
    }
}

/**
 * The room from above, its displays face on: each a dark screen in five rectangles of light,
 * inner band nearest the screen. With a [focus], the bands to hit on the display to hit next
 * have a light running round them in [tint], one arrow comes in from the display before,
 * pulsing, and the bands gone by then are faint.
 */
@Composable
private fun RoomMap(
    rings: List<String>,
    focus: Focus?,
    tint: Color,
    editing: Int?,
    onTap: (Int) -> Unit,
    modifier: Modifier,
) {
    val measurer = rememberTextMeasurer()
    val tap by rememberUpdatedState(onTap)
    val beat = rememberInfiniteTransition(label = "target")
    val pulse by beat.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(650, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse",
    )
    val spin by beat.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart),
        label = "spin",
    )
    Canvas(
        modifier.pointerInput(Unit) {
            detectTapGestures { at ->
                MapGeometry(size.width.toFloat(), size.height.toFloat()).displayAt(at)?.let { tap(it) }
            }
        },
    ) {
        val g = MapGeometry(size.width, size.height)
        drawRoundRect(
            WALL,
            Offset(g.left, g.top),
            Size(g.roomWidth, g.roomHeight),
            CornerRadius(g.roomWidth * 0.03f),
            style = Stroke(width = 2.dp.toPx()),
        )
        drawCentred(
            measurer,
            "N ↑",
            g.compass,
            TextStyle(color = TEXT_FAINT, fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
        )
        val target = focus?.target
        for (d in g.centres.indices) {
            val targets = focus?.targets(d) ?: 0
            display(
                g.centres[d],
                g.size,
                rings[d],
                cleared = focus?.cleared?.get(d) ?: 0,
                targets = targets,
                tint = tint,
                // Read only where it is drawn, so a map with nothing to hit is not redrawn every frame.
                spin = if (targets != 0) spin else 0f,
                editing = d == editing,
            )
        }
        val from = focus?.from
        if (target != null && from != null) {
            arrow(g, g.centres[from], g.centres[target.display], tint, pulse)
        }
    }
}

/** [text] centred on [at]. */
private fun DrawScope.drawCentred(measurer: TextMeasurer, text: String, at: Offset, style: TextStyle) {
    val layout = measurer.measure(text, style)
    drawText(layout, topLeft = Offset(at.x - layout.size.width / 2f, at.y - layout.size.height / 2f))
}

/**
 * A rectangle [inset] in from one [outer] by [size] at [centre], its corners cut as the room's
 * displays' are: the cut shrinks inward with the inset, so the bands stay evenly apart.
 */
private fun frame(centre: Offset, size: Size, inset: Float, outerCut: Float): Path {
    val l = centre.x - size.width / 2f + inset
    val t = centre.y - size.height / 2f + inset
    val r = centre.x + size.width / 2f - inset
    val b = centre.y + size.height / 2f - inset
    val c = (outerCut - inset * 0.414f).coerceAtLeast(0f)
    return Path().apply {
        moveTo(l + c, t)
        lineTo(r - c, t)
        lineTo(r, t + c)
        lineTo(r, b - c)
        lineTo(r - c, b)
        lineTo(l + c, b)
        lineTo(l, b - c)
        lineTo(l, t + c)
        close()
    }
}

/**
 * A display of [size] at [centre]: a dark screen framed by its bands, inner first from the
 * screen out. A band unset is one the round does not use, drawn as a hairline. Bands in
 * [cleared] are faint; bands in [targets] are [tint], with a brighter light running round
 * them, [spin] of the way round.
 */
private fun DrawScope.display(
    centre: Offset,
    size: Size,
    bands: String,
    cleared: Int,
    targets: Int,
    tint: Color,
    spin: Float,
    editing: Boolean,
) {
    val pitch = size.height * 0.075f
    val stroke = pitch * 0.72f
    val cut = size.height * 0.16f
    val screen = pitch * InsideOutBoard.RINGS + pitch * 0.35f
    drawPath(frame(centre, size, screen, cut), SCREEN)
    for ((i, band) in bands.withIndex()) {
        // Band 0, the inner, is nearest the screen.
        val inset = pitch * (InsideOutBoard.RINGS - 1 - i) + pitch / 2f
        val path = frame(centre, size, inset, cut)
        val bit = 1 shl i
        when {
            band == InsideOutBoard.UNSET -> drawPath(path, UNSET_BAND, style = Stroke(width = 1.dp.toPx()))
            band == InsideOutBoard.OFF -> drawPath(path, OFF_BAND, style = Stroke(width = stroke))
            targets and bit != 0 -> {
                drawPath(path, tint.copy(alpha = 0.45f), style = Stroke(width = stroke))
                drawPath(path, runningLight(centre, tint, spin), style = Stroke(width = stroke * 1.15f))
            }
            cleared and bit != 0 -> drawPath(path, colourOf(band).copy(alpha = 0.14f), style = Stroke(width = stroke * 0.6f))
            else -> drawPath(path, colourOf(band), style = Stroke(width = stroke))
        }
    }
    if (editing) {
        drawPath(frame(centre, size, -4.dp.toPx(), cut), Color.White, style = Stroke(width = 2.dp.toPx()))
    }
}

/**
 * A light running round a band: [tint] brightening to near white at its head, fading out
 * behind, its head [spin] of a turn round [centre].
 */
private fun runningLight(centre: Offset, tint: Color, spin: Float): ShaderBrush {
    val head = lerp(tint, Color.White, 0.6f)
    val shader = SweepGradientShader(
        centre,
        listOf(tint.copy(alpha = 0f), tint.copy(alpha = 0f), tint, head),
        listOf(0f, 0.55f, 0.93f, 1f),
    )
    shader.setLocalMatrix(android.graphics.Matrix().apply { setRotate(spin * 360f, centre.x, centre.y) })
    return ShaderBrush(shader)
}

/**
 * The walk from the display at [from] to the one at [to] as an arrow, pulsing with [pulse]:
 * bowed towards the room's middle, so a walk along a wall clears the displays between, and
 * well out into the room for a display next door, which a straight line would barely reach.
 */
private fun DrawScope.arrow(g: MapGeometry, from: Offset, to: Offset, colour: Color, pulse: Float) {
    val length = (to - from).getDistance()
    if (length < 1f) return
    val unit = (to - from) / length
    var normal = Offset(-unit.y, unit.x)
    val half = (from + to) / 2f
    if ((g.middle - half).x * normal.x + (g.middle - half).y * normal.y < 0f) normal = -normal
    val near = length < g.size.width * 1.6f
    val control = half + normal * (length * if (near) 0.75f else 0.2f)
    // Off the displays along the curve's own direction at each end.
    val leave = (control - from) / (control - from).getDistance()
    val arrive = (to - control) / (to - control).getDistance()
    val gap = 4.dp.toPx()
    val start = g.edge(from, leave, gap)
    val end = g.edge(to, -arrive, gap)
    val width = (3f + 2.5f * pulse).dp.toPx()
    val ink = colour.copy(alpha = 0.55f + 0.45f * pulse)
    val curve = Path().apply {
        moveTo(start.x, start.y)
        quadraticTo(control.x, control.y, end.x, end.y)
    }
    drawPath(curve, ink, style = Stroke(width = width, cap = StrokeCap.Round))
    val head = g.size.height * 0.22f
    val side = Offset(-arrive.y, arrive.x)
    drawLine(ink, end, end - arrive * head + side * (head * 0.6f), width, StrokeCap.Round)
    drawLine(ink, end, end - arrive * head - side * (head * 0.6f), width, StrokeCap.Round)
}

// --- The scan ------------------------------------------------------------

/** The host's way into the scan: large until the room is in, then a slim way to do it again. */
@Composable
private fun ScanButton(rings: List<String>, onScan: () -> Unit) {
    val done = InsideOutBoard.complete(rings)
    Box(
        Modifier
            .fillMaxWidth()
            .height(if (done) 38.dp else 60.dp)
            .background(if (done) KEY else ACCENT, RoundedCornerShape(if (done) 12.dp else 16.dp))
            .clickable(onClick = onScan),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (done) "Scan again" else "Scan the room",
            color = if (done) TEXT_DIM else INK,
            fontWeight = FontWeight.Bold,
            fontSize = if (done) 14.sp else 18.sp,
        )
    }
}

// --- The route -----------------------------------------------------------

/**
 * Under the map: how far filling in has got, and once the plan is made, Back and Next through
 * this phone's own route, a visit a step. The map shows the step; nothing here spells it out.
 */
@Composable
private fun Steps(
    planning: Planning,
    rings: List<String>,
    mine: Char?,
    route: List<Visit>?,
    step: Int,
    tint: Color,
    onStep: (Int) -> Unit,
) {
    val note: String? = when {
        planning is Planning.Waiting -> {
            val set = rings.count { InsideOutBoard.isSet(it) }
            "$set of ${InsideOutBoard.DISPLAYS} displays set. The host scans them; tap one to fix its rings, or to fill it in by hand."
        }
        planning is Planning.Working -> "Working out the quickest way round…"
        mine == null -> "Tap your colour above to see your route."
        route.isNullOrEmpty() -> "None of the rings are yours this round."
        else -> null
    }
    if (note != null || route == null) {
        Text(
            note ?: "",
            color = if (mine == null && planning is Planning.Ready) AMBER else TEXT_DIM,
            fontSize = 14.sp,
            modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 4.dp),
        )
        return
    }
    val at = step.coerceIn(0, route.size)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        StepButton("‹ Back", KEY, TEXT, enabled = at > 0, Modifier.weight(1f)) { onStep(at - 1) }
        Text(
            if (at < route.size) "${at + 1} / ${route.size}" else "Done",
            color = if (at < route.size) TEXT_DIM else tint,
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.width(76.dp),
        )
        StepButton("Next ›", tint, INK, enabled = at < route.size, Modifier.weight(1f)) { onStep(at + 1) }
    }
}

@Composable
private fun StepButton(
    label: String,
    background: Color,
    textColour: Color,
    enabled: Boolean,
    modifier: Modifier,
    onPress: () -> Unit,
) {
    Box(
        modifier
            .height(60.dp)
            .alpha(if (enabled) 1f else 0.3f)
            .background(background, RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, onClick = onPress),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = textColour, fontWeight = FontWeight.Bold, fontSize = 18.sp)
    }
}

// --- Setting a display's rings -------------------------------------------

/**
 * One display's five bands, up from the bottom over the dimmed map. The bands are in a row,
 * inner on the left; a colour tapped goes in the band picked out and the pick moves on to the
 * next band still unset, so a display is five taps from the inside out. A band tapped is
 * picked instead. Back unsets the last band set; Next goes on to the next display clockwise,
 * the way round the room. Every tap goes to the lobby at once.
 */
@Composable
private fun RingEditor(
    display: Int,
    bands: String,
    pool: String,
    onSet: (String) -> Unit,
    onNext: () -> Unit,
    onDismiss: () -> Unit,
) {
    val dismiss by rememberUpdatedState(onDismiss)
    var picked by remember(display) { mutableStateOf(bands.indexOf(InsideOutBoard.UNSET).takeIf { it >= 0 } ?: 0) }
    var seen by remember(display) { mutableStateOf(bands) }
    var shown by remember(display) { mutableStateOf(bands) }
    if (bands != seen) {
        seen = bands
        shown = bands
    }

    fun send(next: String) {
        shown = next
        onSet(next)
    }

    fun put(band: Char) {
        val next = shown.substring(0, picked) + band + shown.substring(picked + 1)
        send(next)
        val unset = (picked + 1 until next.length).firstOrNull { next[it] == InsideOutBoard.UNSET }
            ?: (0 until picked).firstOrNull { next[it] == InsideOutBoard.UNSET }
        picked = unset ?: min(picked + 1, InsideOutBoard.RINGS - 1)
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(SCRIM)
            .pointerInput(Unit) { detectTapGestures { dismiss() } },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .background(CARD, RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
                // Taps on the panel itself, between the keys, are not taps outside it.
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(InsideOutPlans.WHERE[display], color = TEXT, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Text("Inner ring on the left. Leave unused rings empty.", color = TEXT_FAINT, fontSize = 12.sp)
                }
                BandKey("Done", ACCENT, INK, Modifier.width(84.dp), onPress = onDismiss)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((i, band) in shown.withIndex()) {
                    val shape = RoundedCornerShape(10.dp)
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(44.dp)
                                .background(
                                    when (band) {
                                        InsideOutBoard.UNSET -> EMPTY_KEY
                                        InsideOutBoard.OFF -> OFF_BAND
                                        else -> colourOf(band)
                                    },
                                    shape,
                                )
                                .border(if (i == picked) 3.dp else 1.dp, if (i == picked) Color.White else KEY, shape)
                                .clickable { picked = i },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                when (band) {
                                    InsideOutBoard.UNSET -> "?"
                                    InsideOutBoard.OFF -> "off"
                                    else -> ""
                                },
                                color = TEXT_FAINT,
                                fontSize = 13.sp,
                            )
                        }
                        Text(
                            when (i) {
                                0 -> "inner"
                                InsideOutBoard.RINGS - 1 -> "outer"
                                else -> "${i + 1}"
                            },
                            color = TEXT_FAINT,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (c in pool) BandKey(nameOf(c), colourOf(c), INK, Modifier.weight(1f).height(56.dp)) { put(c) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BandKey("⌫ Back", KEY_DARK, TEXT, Modifier.weight(1f), enabled = shown.any { it != InsideOutBoard.UNSET }) {
                    val last = shown.indexOfLast { it != InsideOutBoard.UNSET }
                    send(shown.substring(0, last) + InsideOutBoard.UNSET + shown.substring(last + 1))
                    picked = last
                }
                BandKey("Clear", KEY_DARK, RED, Modifier.weight(1f), enabled = shown != InsideOutBoard.EMPTY) {
                    send(InsideOutBoard.EMPTY)
                    picked = 0
                }
                BandKey("Next ›", KEY, TEXT, Modifier.weight(1f), onPress = onNext)
            }
        }
    }
}

@Composable
private fun BandKey(
    label: String,
    background: Color,
    textColour: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onPress: () -> Unit,
) {
    Box(
        modifier
            .height(48.dp)
            .alpha(if (enabled) 1f else 0.35f)
            .background(background, RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onPress),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = textColour, fontWeight = FontWeight.Bold, fontSize = 15.sp)
    }
}

// Spellinator's, so the online rooms read as one family; only the accent is Inside Out's own.
private val BACKGROUND = Color(0xFF0B0E11)
private val CARD = Color(0xFF151A20)
private val KEY = Color(0xFF1F2730)
private val KEY_DARK = Color(0xFF2A333D)
private val EMPTY_KEY = Color(0xFF12171D)
private val SCRIM = Color(0x99000000)
private val INK = Color(0xFF06121F)
private val TEXT = Color(0xFFDDE5EC)
private val TEXT_DIM = Color(0xFF9AA6B2)
private val TEXT_FAINT = Color(0xFF6F7B87)
private val AMBER = Color(0xFFFFC53D)
private val RED = Color(0xFFFF5C5C)
private val WALL = Color(0xFF3A4550)
private val SCREEN = Color(0xFF0E1216)
private val UNSET_BAND = Color(0xFF3A4550)
private val OFF_BAND = Color(0xFF050608)
internal val INSIDE_OUT_ACCENT = Color(0xFF00E5D4)
private val ACCENT = INSIDE_OUT_ACCENT
