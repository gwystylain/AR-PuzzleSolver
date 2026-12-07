package com.puzzlesolver.app.ui

import android.util.Log
import androidx.activity.compose.BackHandler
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
 * colours, filled in by everyone in the lobby; once every display is in, every phone shows its
 * player what to hit next, inner bands first.
 *
 * Spellinator's lobby -- the same server, host and join, seats kept across a dropped link --
 * with a map of the room in place of the letters. The host says how many play, two to five:
 * the colours in play are that many of blue, green, orange, pink and brown, in that order.
 * Each player taps their own colour. Anyone taps a display on the map and taps its bands'
 * colours from the inside out, leaving empty the ones the round does not use. The plan is
 * worked out on every phone from the board, the same on each, and each player steps through
 * their own route with Back and Next: the display to hit pulses on the map, the bands to hit
 * on it swelling, with an arrow in from the display before. Nothing is spelt out in words.
 */
@Composable
fun InsideOutScreen(
    state: SpellState,
    /** The server in use, Spellinator's, or null if none has been set. */
    server: String?,
    onHost: () -> Unit,
    onJoin: (String) -> Unit,
    onLeave: () -> Unit,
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
        if (room != null) {
            RoomView(room, state.link, onLeave, onSetPlayers, onSetRings, onSetColour, onReset)
        } else {
            Lobbies(state, server, onHost, onJoin, onEditServer = { editingServer = true })
        }
        NoticeBanner(state.notice, onDismissNotice, Modifier.align(Alignment.TopCenter))
    }
    if (editingServer) {
        ServerDialog(server, onSetServer, onDone = { editingServer = false })
    }
}

/** The room's colours, as [InsideOutBoard.COLOURS] spells them. */
internal val INSIDE_OUT_COLOURS: Map<Char, Color> = mapOf(
    'B' to Color(0xFF3D8BFF),
    'G' to Color(0xFF34D66A),
    'O' to Color(0xFFFF8A1F),
    'P' to Color(0xFFFF6FB5),
    'N' to Color(0xFFB0753F),
)

private val NAMES = mapOf('B' to "Blue", 'G' to "Green", 'O' to "Orange", 'P' to "Pink", 'N' to "Brown")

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
            "Everyone fills in the displays' rings; each phone then shows its player what to hit next.",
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
         * the plan has gone by the time the visit starts -- every band inside the target's own,
         * so those are always the innermost lit -- or, at the end, by the route's last hit.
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
 * Where everything goes on a map [width] by [height]: the room a square at the top, north up,
 * each display a disc of rings just inside its wall.
 */
private class MapGeometry(width: Float, height: Float) {
    val side = min(width, height) * 0.94f
    val left = (width - side) / 2f
    val top = min((height - side) / 2f, side * 0.03f)

    /** A display's outer radius. */
    val radius = side * 0.088f

    val centres: List<Offset> = InsideOutRoom.PLACES.map { p ->
        val inset = radius * 1.25f / side
        val x = when {
            p.x <= 0.0 -> inset
            p.x >= 1.0 -> 1f - inset
            else -> p.x.toFloat()
        }
        val y = when {
            p.y <= 0.0 -> inset
            p.y >= 1.0 -> 1f - inset
            else -> p.y.toFloat()
        }
        Offset(left + x * side, top + (1f - y) * side)
    }

    val middle = Offset(left + side / 2f, top + side / 2f)

    /** The display a tap at [at] is on, or null. */
    fun displayAt(at: Offset): Int? {
        val nearest = centres.indices.minByOrNull { (centres[it] - at).getDistance() } ?: return null
        return nearest.takeIf { (centres[it] - at).getDistance() <= radius * 1.5f }
    }
}

/**
 * The room from above: its walls, and every display as a disc of its bands, inner band in the
 * middle. With a [focus], the display to hit next pulses in [tint] -- the bands to hit on it
 * swelling and fading, a halo round it -- an arrow comes in from the display before, and the
 * bands gone by then are faint.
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
        animationSpec = infiniteRepeatable(tween(750, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse",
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
            Size(g.side, g.side),
            CornerRadius(g.side * 0.03f),
            style = Stroke(width = 2.dp.toPx()),
        )
        drawCentred(
            measurer,
            "N ↑",
            Offset(g.left + g.side * 0.07f, g.top + g.side * 0.06f),
            TextStyle(color = TEXT_FAINT, fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
        )
        val target = focus?.target
        val from = focus?.from
        if (target != null && from != null) {
            arrow(g.centres[from], g.centres[target.display], g.middle, g.radius, tint)
        }
        for (d in g.centres.indices) {
            display(
                g.centres[d],
                g.radius,
                rings[d],
                cleared = focus?.cleared?.get(d) ?: 0,
                targets = focus?.targets(d) ?: 0,
                tint = tint,
                pulse = pulse,
                editing = d == editing,
            )
        }
    }
}

/** [text] centred on [at]. */
private fun DrawScope.drawCentred(measurer: TextMeasurer, text: String, at: Offset, style: TextStyle) {
    val layout = measurer.measure(text, style)
    drawText(layout, topLeft = Offset(at.x - layout.size.width / 2f, at.y - layout.size.height / 2f))
}

/**
 * A display of [radius] at [centre]: its bands as rings, inner first from the middle out. A
 * band unset is one the round does not use, drawn as a hairline. Bands in [cleared] are faint;
 * bands in [targets] pulse in [tint] with [pulse], and the display gets a halo.
 */
private fun DrawScope.display(
    centre: Offset,
    radius: Float,
    bands: String,
    cleared: Int,
    targets: Int,
    tint: Color,
    pulse: Float,
    editing: Boolean,
) {
    val hole = radius * 0.36f
    val step = (radius - hole) / InsideOutBoard.RINGS
    drawCircle(SCREEN, hole, centre)
    for ((i, band) in bands.withIndex()) {
        val r = hole + step * (i + 0.5f)
        val bit = 1 shl i
        when {
            band == InsideOutBoard.UNSET -> drawCircle(UNSET_BAND, r, centre, style = Stroke(width = step * 0.3f))
            band == InsideOutBoard.OFF -> drawCircle(OFF_BAND, r, centre, style = Stroke(width = step * 0.75f))
            targets and bit != 0 -> drawCircle(
                tint.copy(alpha = 0.7f + 0.3f * pulse),
                r,
                centre,
                style = Stroke(width = step * (0.7f + 0.3f * pulse)),
            )
            cleared and bit != 0 -> drawCircle(colourOf(band).copy(alpha = 0.14f), r, centre, style = Stroke(width = step * 0.5f))
            else -> drawCircle(colourOf(band), r, centre, style = Stroke(width = step * 0.75f))
        }
    }
    if (targets != 0) {
        drawCircle(
            tint.copy(alpha = 0.2f + 0.45f * pulse),
            radius + step * (0.8f + 0.6f * pulse),
            centre,
            style = Stroke(width = 3.dp.toPx()),
        )
    }
    if (editing) drawCircle(Color.White, radius + step * 0.6f, centre, style = Stroke(width = 2.dp.toPx()))
}

/**
 * A walk from the display at [from] to the one at [to], each [radius] across, as an arrow
 * bowed towards [middle], so a walk along a wall clears the displays between. A walk to the
 * display next door bows well out into the room: drawn straight, the gap between two
 * neighbours leaves room for little more than the head.
 */
private fun DrawScope.arrow(from: Offset, to: Offset, middle: Offset, radius: Float, colour: Color) {
    val length = (to - from).getDistance()
    if (length < radius * 2.2f) return
    val bow = if (length < radius * 4f) 0.6f else 0.2f
    val unit = (to - from) / length
    var normal = Offset(-unit.y, unit.x)
    val half = (from + to) / 2f
    if ((middle - half).x * normal.x + (middle - half).y * normal.y < 0f) normal = -normal
    val control = half + normal * (length * bow)
    // Off the discs along the curve's own direction at each end, clear of the target's halo.
    val leave = (control - from) / (control - from).getDistance()
    val arrive = (to - control) / (to - control).getDistance()
    val start = from + leave * (radius * 1.05f)
    val end = to - arrive * (radius * 1.45f)
    val width = 3.5.dp.toPx()
    val curve = Path().apply {
        moveTo(start.x, start.y)
        quadraticTo(control.x, control.y, end.x, end.y)
    }
    drawPath(curve, colour, style = Stroke(width = width, cap = StrokeCap.Round))
    val head = radius * 0.5f
    val side = Offset(-arrive.y, arrive.x)
    drawLine(colour, end, end - arrive * head + side * (head * 0.6f), width, StrokeCap.Round)
    drawLine(colour, end, end - arrive * head - side * (head * 0.6f), width, StrokeCap.Round)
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
            "$set of ${InsideOutBoard.DISPLAYS} displays set. Tap a display, then its rings' colours from the " +
                "inside out; leave rings the round does not use empty."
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
                    Text("Inside first. Leave unused rings empty.", color = TEXT_FAINT, fontSize = 12.sp)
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
                BandKey("Off", KEY_DARK, TEXT, Modifier.weight(1f)) { put(InsideOutBoard.OFF) }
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
