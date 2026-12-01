package com.puzzlesolver.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.puzzlesolver.app.link.LinkController
import com.puzzlesolver.core.puzzle.link.LinkColour
import com.puzzlesolver.core.puzzle.link.LinkPanel
import com.puzzlesolver.core.puzzle.link.LinkWall
import com.puzzlesolver.spell.LinkPlan
import com.puzzlesolver.spell.client.Link
import com.puzzlesolver.spell.client.Room
import com.puzzlesolver.spell.client.SpellState
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Link, played as a lobby: the host pans the wall once while every panel is lit, and every
 * phone in the lobby gets the board, with its own panels on it.
 *
 * Who presses what depends on how many are in the lobby when the scan is in (see
 * LinkTeamPlanner): alone, the shortest walk; two, every pair split between them; three or
 * more, the host walks one panel of every pair along the wall from one end, and the others
 * take the twins in turn. A phone shows "Your turn" in green, and "Not your turn" in red
 * with the panel it has next, so its player can find it while the other presses theirs.
 *
 * - **Not in a lobby**: the open Link lobbies, and a button to host one.
 * - **The host, before the board is in**: the camera, with the controls in a rail down the
 *   right, as before the lobby came.
 * - **Everyone else, before the board is in**: the lobby, waiting for the host's scan.
 * - **Once there is a board**: the whole wall, every panel's turn number on it in the colour
 *   of whoever presses it, the pair now joined by a line. Only the host has **Next** and
 *   **Back** (top right) and **Rescan** (top left); everyone's screen follows the host's.
 *   **Colours** shows the panels as read, to check against the wall before the first press,
 *   and on the host's phone **Fix** steps a button through the five colours -- the board
 *   goes to everyone and is planned again.
 *
 * Held sideways, as Mines is: the wall is two bands of panels and some sixty buttons long.
 */
@Composable
fun LinkScreen(
    scan: LinkController.State,
    lobby: SpellState,
    /** The server in use, Spellinator's, or null if none has been set. */
    server: String?,
    onHost: () -> Unit,
    onJoin: (String) -> Unit,
    onLeave: () -> Unit,
    onScan: () -> Unit,
    onFinish: () -> Unit,
    onCancelScan: () -> Unit,
    /** Host only: a new scan, for everyone. */
    onRescan: () -> Unit,
    /** Host only: a button of a panel set by hand -- panel, then the button within it. */
    onCorrect: (Int, Int) -> Unit,
    /** Host only: the turn to show. */
    onStep: (Int) -> Unit,
    onNudgeExposure: (Boolean) -> Unit,
    onDismissNotice: (Long) -> Unit,
    /** Returns what is wrong with the address, or null once it is set. */
    onSetServer: (String) -> String?,
) {
    var editingServer by remember { mutableStateOf(false) }
    val room = lobby.room
    Box(Modifier.fillMaxSize()) {
        when {
            room == null -> WallLobbies(
                "Link",
                "Host to scan the wall; join to get your panels to press.",
                lobby,
                server,
                onHost,
                onJoin,
                onEditServer = { editingServer = true },
            )
            room.linkBoard == null && room.isHost ->
                Scanning(scan, room, onScan, onFinish, onCancelScan, onNudgeExposure, onLeave)
            room.linkBoard == null -> Waiting(room, lobby.link, onLeave)
            else -> Answer(room, lobby.link, onLeave, onRescan, onCorrect, onStep)
        }
        NoticeBanner(lobby.notice, onDismissNotice, Modifier.align(Alignment.TopCenter))
    }
    if (editingServer) ServerDialog(server, onSetServer, onDone = { editingServer = false })
}

// --- Before the board ------------------------------------------------------------

/** Everyone but the host, before the scan: the lobby, and what they will be doing. */
@Composable
private fun Waiting(room: Room, link: Link, onLeave: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .background(BACKGROUND)
            .safeDrawingPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        WallLobbyLine(room, link, onLeave)
        Text(
            if (room.host > 0) "P${room.host} is scanning the wall. Your panels show here when the scan is in."
            else "Waiting for the host's scan.",
            color = Color.White,
            fontSize = 16.sp,
        )
        Text(teamLine(room.players.size), color = SUBTLE, fontSize = 13.sp)
    }
}

/** What a team of [players] does, in a line. */
private fun teamLine(players: Int): String = when {
    players <= 1 -> "Alone, the host walks every pair."
    players == 2 -> "Two of you: every pair is split, one panel each, both at once. The host steps on when both are pressed."
    else -> "$players of you: the host walks one panel of every pair along the wall, and the rest of you take the twins in " +
        "turn. Your phone says when it is your turn, and which panel is yours next."
}

@Composable
private fun Scanning(
    state: LinkController.State,
    room: Room,
    onScan: () -> Unit,
    onFinish: () -> Unit,
    onCancel: () -> Unit,
    onNudgeExposure: (Boolean) -> Unit,
    onLeave: () -> Unit,
) {
    val scanning = state.phase == LinkController.Phase.SCANNING
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(RAIL)
                .safeDrawingPadding()
                .padding(8.dp)
                .background(PANEL, RoundedCornerShape(12.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (scanning) "${state.panels} panels, ${state.pairs} pairs" else room.lobby,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = if (scanning) FontFamily.Default else FontFamily.Monospace,
                    fontSize = 16.sp,
                    modifier = Modifier.weight(1f),
                )
                if (!scanning) {
                    Text("${room.players.size} in", color = SUBTLE, fontSize = 12.sp)
                    Spacer(Modifier.width(6.dp))
                    Text("Leave", color = SUBTLE, fontSize = 12.sp, modifier = Modifier.clickable(onClick = onLeave).padding(4.dp))
                }
            }
            if (scanning) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Chip("Left end", state.leftEnd)
                    Chip("Right end", state.rightEnd)
                }
            } else {
                Chip("${state.inView} panel${if (state.inView == 1) "" else "s"} in view", state.inView > 0)
            }
            Text(
                when {
                    state.phase == LinkController.Phase.DONE -> "Scan in: sending it to the lobby."
                    !scanning && state.inView > 0 -> "Ready: start at one end, tap Scan, and pan to the other."
                    else -> state.message
                },
                color = if (state.lostTrack) AMBER else Color.White,
                fontSize = 12.sp,
                fontWeight = if (state.lostTrack) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (scanning) {
                state.wall?.let { wall -> MiniMap(wall, Modifier.fillMaxWidth().height(44.dp)) }
            }
            Spacer(Modifier.weight(1f))
            if (scanning) {
                Button(
                    onClick = onFinish,
                    enabled = state.panels >= 2,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = GO),
                ) { Text("Done", color = Color.Black) }
                OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                    Text("Cancel", color = Color.White)
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Exposure", color = Color.White, fontSize = 12.sp)
                        Small("-") { onNudgeExposure(false) }
                        Small("+") { onNudgeExposure(true) }
                    }
                    Text(state.camera, color = SUBTLE, fontSize = 9.sp, lineHeight = 11.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                Button(
                    onClick = if (state.phase == LinkController.Phase.DONE) onCancel else onScan,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = GO),
                ) {
                    Text(
                        if (state.phase == LinkController.Phase.DONE) "Scan again" else "Scan",
                        color = Color.Black,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

/** The rail the controls sit in while aiming and scanning. */
private val RAIL = 240.dp

/** The panels read so far, small, in their colours. */
@Composable
private fun MiniMap(wall: LinkWall, modifier: Modifier) {
    Canvas(modifier.background(Color(0xFF14191F), RoundedCornerShape(8.dp)).padding(4.dp)) {
        if (wall.size == 0) return@Canvas
        val b = minOf(size.width / wall.cols, size.height / wall.rows)
        for (p in wall.panels) for (k in 0 until LinkPanel.CELLS) {
            drawCircle(
                colourOf(p.cells[k]),
                b * 0.4f,
                Offset((p.col + k % 3) * b + b / 2, (p.row + k / 3) * b + b / 2),
            )
        }
    }
}

@Composable
private fun Small(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp), modifier = Modifier.height(32.dp)) {
        Text(label, color = Color.White, fontSize = 14.sp)
    }
}

@Composable
private fun Chip(label: String, on: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).background(if (on) GO else Color(0xFF55606B), RoundedCornerShape(5.dp)))
        Spacer(Modifier.width(6.dp))
        Text(label, color = if (on) Color.White else SUBTLE, fontSize = 13.sp)
    }
}

// --- The answer -----------------------------------------------------------------------

/**
 * The plan as the board draws it: for every panel, its turn and who presses it. The host of
 * the plan is the one it was made with, [LinkPlan.players]' first -- the lobby's host as a
 * rule, but a plan outlives a host who leaves mid-round.
 */
private class Walk(wall: LinkWall, val plan: LinkPlan) {
    val turns = plan.turns
    val alone: Boolean = plan.players.size == 1
    val planHost: Int = plan.players.first()

    /** The turn each panel is pressed in, or -1. */
    val turnOf = IntArray(wall.size) { -1 }

    /** Who presses each panel, or 0. */
    val byOf = IntArray(wall.size)

    /** Whether a panel is pressed first in its turn: the host's, alone. */
    val firstOf = BooleanArray(wall.size)

    /** Panels with no twin in the plan, or a twin that reads differently. */
    val doubtful = BooleanArray(wall.size) { true }

    init {
        turns.forEachIndexed { k, t ->
            if (t.host !in wall.panels.indices || t.other !in wall.panels.indices) return@forEachIndexed
            turnOf[t.host] = k
            turnOf[t.other] = k
            byOf[t.host] = planHost
            byOf[t.other] = t.by
            firstOf[t.host] = true
            val same = wall.panels[t.host].cells.contentEquals(wall.panels[t.other].cells) &&
                wall.panels[t.host].unknownCount == 0
            doubtful[t.host] = !same
            doubtful[t.other] = !same
        }
    }

    /** The panels [player] presses in turn [k], if any. */
    fun mine(k: Int, player: Int?): List<Int> {
        val t = turns.getOrNull(k) ?: return emptyList()
        return buildList {
            if (planHost == player) add(t.host)
            if (t.by == player && (t.by != planHost || alone)) add(t.other)
        }
    }

    /** The first turn from [from] on in which [player] presses something, or -1. */
    fun nextFor(player: Int?, from: Int): Int {
        for (k in from until turns.size) if (mine(k, player).isNotEmpty()) return k
        return -1
    }
}

@Composable
private fun Answer(
    room: Room,
    link: Link,
    onLeave: () -> Unit,
    onRescan: () -> Unit,
    onCorrect: (Int, Int) -> Unit,
    onStep: (Int) -> Unit,
) {
    val text = room.linkBoard ?: return
    val wall = remember(text) { runCatching { LinkWall.parse(text) }.getOrNull() } ?: return
    val plan = room.linkPlan
    val walk = remember(plan, wall) { plan?.let { Walk(wall, it) } }
    val step = room.linkStep
    val host = room.isHost
    var showColours by remember { mutableStateOf(false) }
    var fixing by remember { mutableStateOf(false) }
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(BACKGROUND)
            .safeDrawingPadding(),
    ) {
        // Sized to the wall's own shape: a button is the width over the columns, and the
        // height is the rows plus room for the names above and below. Sideways, the header
        // and the board then both fit the screen's height at once, and nothing else is shown.
        val boardWidth = maxWidth - 24.dp - 16.dp
        val button = boardWidth / (wall.cols.coerceAtLeast(LinkPanel.SIZE) + 1)
        val boardHeight = (button * (wall.rows.coerceAtLeast(LinkPanel.SIZE) + 3)).coerceIn(90.dp, 260.dp)
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Spacer(Modifier.height(2.dp))
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (host) {
                        Button(
                            onClick = onRescan,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB3261E)),
                        ) { Text("Rescan", fontSize = 14.sp) }
                    }
                    Box(Modifier.weight(1f)) { TurnBanner(room, wall, walk, step) }
                    Toggle("Path", !showColours) { showColours = false }
                    Toggle("Colours", showColours) { showColours = true }
                    if (host && showColours) {
                        Toggle(if (fixing) "Fix: tap a button" else "Fix", fixing) { fixing = !fixing }
                    }
                    if (host && walk != null) {
                        // Stepping is for the path; on Colours the pair being stepped to is not shown.
                        val canBack = !showColours && step > 0
                        Spacer(Modifier.width(4.dp))
                        OutlinedButton(onClick = { onStep(step - 1) }, enabled = canBack) {
                            Text("Back", color = if (canBack) Color.White else SUBTLE)
                        }
                        Button(
                            onClick = { onStep(step + 1) },
                            enabled = !showColours && step < walk.turns.size,
                            modifier = Modifier.widthIn(min = 120.dp).height(52.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = GO),
                        ) { Text("Next", color = Color.Black, fontSize = 18.sp, fontWeight = FontWeight.Bold) }
                    }
                }
                Spacer(Modifier.height(6.dp))
                WallLobbyLine(room, link, onLeave)
            }

            Board(
                wall = wall,
                walk = walk,
                step = step,
                me = room.me,
                showColours = showColours,
                height = boardHeight,
                onTap = { panel, cell ->
                    when {
                        !host -> Unit
                        showColours && fixing -> onCorrect(panel, cell)
                        !showColours -> walk?.turnOf?.getOrNull(panel)?.takeIf { it >= 0 }?.let(onStep)
                    }
                },
            )
        }
    }
}

/**
 * Whose turn it is, for this phone. Alone there is nothing to say -- the board says it.
 * With a team: the host's own panel and their partner's; a player's own panel, now -- or,
 * when it is someone else's turn, a warning and the panel to find for their next.
 */
@Composable
private fun TurnBanner(room: Room, wall: LinkWall, walk: Walk?, step: Int) {
    val me = room.me
    val (text, colour) = when {
        walk == null -> (if (room.isHost) "Working out who presses what..." else "P${room.host}'s phone is working out who presses what...") to SUBTLE
        walk.alone && room.players.size <= 1 -> return
        step >= walk.turns.size -> "Every pair matched" to GO
        me == null || me !in walk.plan.players -> "You joined after the plan was made: this round is theirs" to SUBTLE
        else -> {
            val now = walk.mine(step, me)
            val turn = walk.turns[step]
            when {
                now.isNotEmpty() && walk.planHost == me && turn.by != me ->
                    "You ${wall.label(turn.host)}  ·  P${turn.by} ${wall.label(turn.other)}" to GO
                now.isNotEmpty() -> "Your turn: ${now.joinToString(" then ") { wall.label(it) }}" to GO
                else -> {
                    val next = walk.nextFor(me, step + 1)
                    val whose = if (turn.by == walk.planHost) "P${walk.planHost}" else "P${turn.by}"
                    if (next < 0) {
                        "Not your turn: $whose's. Your pairs are done" to STOP
                    } else {
                        "Not your turn: $whose's. Yours next: ${walk.mine(next, me).joinToString { wall.label(it) }}" to STOP
                    }
                }
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (walk == null) {
            CircularProgressIndicator(Modifier.size(18.dp), color = GO, strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text,
            color = when (colour) {
                SUBTLE -> SUBTLE
                STOP -> Color.White
                else -> Color.Black
            },
            fontSize = if (colour == SUBTLE) 14.sp else 18.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = if (colour == SUBTLE) Modifier else Modifier
                .background(colour, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

/**
 * The wall, every panel where it is on it. On the path, each panel is a plain tile carrying
 * its turn's number; its buttons' colours are in Colours only.
 *
 * Alone, the first of each pair to press has its number in a filled disc and its twin in a
 * ring; the pair now is orange, joined by the one line on the board, with an arrow along its
 * middle. With a team, each number is in the colour of whoever presses it -- this phone's own
 * bright and ringed in white, everyone else's dimmer -- and the pair now is joined by a line.
 * Its panels are outlined in white, or in green where this phone presses one now; when it is
 * someone else's turn, this phone's next panel is outlined in red, so it can be found in time
 * but is plainly not to be pressed yet. Pairs done have their numbers greyed; a panel whose
 * twin reads differently, or that has none, is outlined in amber.
 */
@Composable
private fun Board(
    wall: LinkWall,
    walk: Walk?,
    step: Int,
    me: Int?,
    showColours: Boolean,
    height: Dp,
    onTap: (Int, Int) -> Unit,
) {
    val measurer = rememberTextMeasurer()
    val alone = walk?.alone ?: true
    val nowColour = if (alone) NOW else Color.White
    // This phone's panels now, and its next ones when this turn is not theirs.
    val mineNow = remember(walk, step, me) { if (walk == null || alone) emptyList() else walk.mine(step, me) }
    val upcoming = remember(walk, step, me) {
        if (walk == null || alone || walk.mine(step, me).isNotEmpty()) emptyList()
        else walk.nextFor(me, step + 1).let { k -> if (k < 0) emptyList() else walk.mine(k, me) }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .background(Color(0xFF14191F), RoundedCornerShape(12.dp))
            .padding(8.dp),
    ) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(height)
                .pointerInput(wall, showColours) {
                    detectTapGestures { p ->
                        val g = geometry(wall, size.width.toFloat(), size.height.toFloat())
                        val col = ((p.x - g.x0) / g.b).toInt()
                        val row = ((p.y - g.y0) / g.b).toInt()
                        for ((i, panel) in wall.panels.withIndex()) {
                            val dc = col - panel.col
                            val dr = row - panel.row
                            if (dc in 0..2 && dr in 0..2) {
                                onTap(i, dr * 3 + dc)
                                break
                            }
                        }
                    }
                },
        ) {
            if (wall.size == 0) return@Canvas
            val g = geometry(wall, size.width, size.height)
            val b = g.b
            fun centre(i: Int) = Offset(g.x0 + wall.panels[i].centreX * b + b / 2, g.y0 + wall.panels[i].centreY * b + b / 2)

            // Panels.
            for ((i, p) in wall.panels.withIndex()) {
                val n = walk?.turnOf?.get(i) ?: -1
                val now = !showColours && n == step
                val topLeft = Offset(g.x0 + p.col * b - b * 0.15f, g.y0 + p.row * b - b * 0.15f)
                val tile = Size(b * 3.3f, b * 3.3f)
                drawRoundRect(Color(0xFF232A33), topLeft, tile, CornerRadius(b * 0.4f))
                if (walk != null && walk.doubtful[i]) drawRoundRect(AMBER, topLeft, tile, CornerRadius(b * 0.4f), style = Stroke(2.dp.toPx()))
                val next = !showColours && i in upcoming
                if (next) drawRoundRect(STOP, topLeft, tile, CornerRadius(b * 0.4f), style = Stroke(4.dp.toPx()))
                val mine = now && i in mineNow
                if (now) drawRoundRect(if (mine) GO else nowColour, topLeft, tile, CornerRadius(b * 0.4f), style = Stroke(if (mine) 4.dp.toPx() else 3.dp.toPx()))
                // The buttons' colours only in Colours: on the path a panel is a plain tile and
                // its number, which is all there is to press by.
                if (showColours) {
                    for (k in 0 until LinkPanel.CELLS) {
                        val c = Offset(g.x0 + (p.col + k % 3) * b + b / 2, g.y0 + (p.row + k / 3) * b + b / 2)
                        val colour = p.cells[k]
                        drawCircle(colourOf(colour), b * 0.38f, c)
                        if (colour == LinkColour.UNKNOWN) label(measurer, "?", c, AMBER, (b * 0.5f).toSp())
                    }
                }
                // The panel's name, above the top band and below the others.
                val band = wall.bandOf(i)
                val nameY = if (band == 0) topLeft.y - b * 0.55f else topLeft.y + tile.height + b * 0.55f
                val nameColour = when {
                    now && i in mineNow -> GO
                    now -> nowColour
                    next -> STOP
                    else -> SUBTLE
                }
                label(measurer, wall.label(i), Offset(centre(i).x, nameY), nameColour, (b * 0.62f).toSp())
            }

            if (walk == null || showColours) return@Canvas

            // One line, the pair now's. Alone, with an arrow from the first press to the
            // second; with a team, both press at once, and the colours say who.
            val r = b * 1.05f
            walk.turns.getOrNull(step)?.let { t ->
                if (t.host !in wall.panels.indices || t.other !in wall.panels.indices) return@let
                val from = centre(t.host)
                val to = centre(t.other)
                drawLine(nowColour, from, to, strokeWidth = b * 0.32f, cap = StrokeCap.Round)
                if (alone) {
                    val discs = wall.panels.indices.filter { walk.turnOf[it] >= 0 }.map(::centre)
                    arrowHead(from, to, discs, r, NOW, b * 0.9f)
                }
            }
            // Numbers on top of everything.
            for (i in wall.panels.indices) {
                val n = walk.turnOf[i]
                if (n < 0) continue
                val c = centre(i)
                if (alone) {
                    val colour = when {
                        n == step -> NOW
                        n < step -> Color(0xFF55606B)
                        else -> Color.White
                    }
                    if (walk.firstOf[i]) {
                        drawCircle(colour, r, c)
                        label(measurer, "${n + 1}", c, Color.Black, (b * 1.05f).toSp())
                    } else {
                        drawCircle(Color(0xFF0B0E11), r, c)
                        drawCircle(colour, r, c, style = Stroke(b * 0.16f))
                        label(measurer, "${n + 1}", c, colour, (b * 1.05f).toSp())
                    }
                } else {
                    val by = walk.byOf[i]
                    val mine = by == me
                    val colour = when {
                        n < step -> Color(0xFF55606B)
                        by in 1..PLAYER_COLOURS.size -> PLAYER_COLOURS[by - 1].copy(alpha = if (mine || n == step) 1f else 0.55f)
                        else -> Color.White
                    }
                    drawCircle(colour, r, c)
                    if (mine && n >= step) drawCircle(Color.White, r, c, style = Stroke(b * 0.2f))
                    label(measurer, "${n + 1}", c, Color.Black, (b * 1.05f).toSp())
                }
            }
        }
    }
}

/** Where the wall sits in the canvas: button size and the top-left corner, room left for names above and below. */
private class Geometry(val b: Float, val x0: Float, val y0: Float)

private fun geometry(wall: LinkWall, width: Float, height: Float): Geometry {
    val cols = wall.cols.coerceAtLeast(LinkPanel.SIZE) + 1f
    val rows = wall.rows.coerceAtLeast(LinkPanel.SIZE) + 3f
    val b = minOf(width / cols, height / rows)
    val x0 = (width - wall.cols * b) / 2f
    val y0 = (height - wall.rows * b) / 2f
    return Geometry(b, x0, y0)
}

/**
 * An arrowhead on the line from [from] to [to], as near halfway along as it can be with
 * none of it under a number disc ([discs], radius [r]) -- those are drawn over it, and a
 * line along a band runs through the middle of every panel it passes. Halfway when nowhere
 * is clear; none on a line too short to carry one.
 */
private fun DrawScope.arrowHead(from: Offset, to: Offset, discs: List<Offset>, r: Float, colour: Color, length: Float) {
    val d = hypot(to.x - from.x, to.y - from.y)
    if (d < length * 3f) return
    val ux = (to.x - from.x) / d
    val uy = (to.y - from.y) / d
    val angle = atan2(uy, ux)
    fun tipAt(along: Float) = Offset(from.x + ux * along, from.y + uy * along)
    val reach = r + length * 0.2f
    fun clear(tip: Offset): Boolean {
        val (a, c) = arms(tip, angle, length)
        return discs.all { p -> distanceToSegment(p, tip, a) > reach && distanceToSegment(p, tip, c) > reach }
    }
    // The tip half an arrow past halfway puts the arrow's middle at halfway; then step out
    // either side of that, nearer first.
    val middle = d / 2f + length / 2f
    val stride = length / 8f
    var tip = tipAt(middle)
    search@ for (k in 0..(d / stride).toInt()) {
        for (along in floatArrayOf(middle + k * stride, middle - k * stride)) {
            if (along !in length..d) continue
            if (clear(tipAt(along))) {
                tip = tipAt(along)
                break@search
            }
        }
    }
    val (a, c) = arms(tip, angle, length)
    drawLine(colour, tip, a, strokeWidth = length * 0.3f, cap = StrokeCap.Round)
    drawLine(colour, tip, c, strokeWidth = length * 0.3f, cap = StrokeCap.Round)
}

private const val ARROW_SPREAD = 0.5f

/** The ends of an arrowhead's two arms, back from [tip] pointing at [angle]. */
private fun arms(tip: Offset, angle: Float, length: Float) = Pair(
    Offset(tip.x - length * cos(angle - ARROW_SPREAD), tip.y - length * sin(angle - ARROW_SPREAD)),
    Offset(tip.x - length * cos(angle + ARROW_SPREAD), tip.y - length * sin(angle + ARROW_SPREAD)),
)

private fun distanceToSegment(p: Offset, a: Offset, b: Offset): Float {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val len2 = dx * dx + dy * dy
    val t = if (len2 == 0f) 0f else (((p.x - a.x) * dx + (p.y - a.y) * dy) / len2).coerceIn(0f, 1f)
    return hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy))
}

private fun DrawScope.label(measurer: TextMeasurer, text: String, centre: Offset, colour: Color, size: TextUnit) {
    val layout = measurer.measure(text, TextStyle(color = colour, fontSize = size, fontWeight = FontWeight.Bold))
    drawText(layout, topLeft = Offset(centre.x - layout.size.width / 2f, centre.y - layout.size.height / 2f))
}

@Composable
private fun Toggle(label: String, on: Boolean, onClick: () -> Unit) {
    Text(
        label,
        color = if (on) Color.Black else Color.White,
        fontSize = 13.sp,
        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
        modifier = Modifier
            .background(if (on) GO else Color(0xFF232A33), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

@Composable
private fun Panel(content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .background(PANEL, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Column { content() }
    }
}

/** The five colours as the practice game draws them. */
private fun colourOf(colour: Int): Color = when (colour) {
    LinkColour.RED -> Color(0xFFFF3B3B)
    LinkColour.YELLOW -> Color(0xFFFFE03B)
    LinkColour.GREEN -> Color(0xFF4DFF6E)
    LinkColour.BLUE -> Color(0xFF3B8FFF)
    LinkColour.PURPLE -> Color(0xFFB94DFF)
    else -> Color(0xFF4A535E)
}

/** Link's accent on the landing page. */
internal val LINK_ACCENT = Color(0xFF3BC9FF)

private val BACKGROUND = Color(0xFF0B0E11)
private val PANEL = Color(0xCC101418)
private val SUBTLE = Color(0xFFB9C4CF)
private val GO = Color(0xFF39FF88)
private val AMBER = Color(0xFFFFD166)
private val NOW = Color(0xFFFF8800)

/** Not this phone's turn: its next panel, and the warning. */
private val STOP = Color(0xFFFF3B3B)
