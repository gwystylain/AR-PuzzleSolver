package com.puzzlesolver.app.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.puzzlesolver.app.undercover.UndercoverController
import com.puzzlesolver.core.puzzle.link.LinkColour
import com.puzzlesolver.core.puzzle.undercover.UndercoverWall
import com.puzzlesolver.spell.UndercoverFit
import com.puzzlesolver.spell.UndercoverResult
import com.puzzlesolver.spell.client.Link
import com.puzzlesolver.spell.client.Room
import com.puzzlesolver.spell.client.SpellState

/**
 * Undercover, played as a lobby: the host pans the wall once, and every phone gets the boards
 * with the shape picked out where it is hidden.
 *
 * - **Not in a lobby**: the open Undercover lobbies, and a button to host one.
 * - **The host, before the answer is in**: the camera, with the controls in a rail down the
 *   right, as Link has.
 * - **Everyone else, before the answer is in**: the lobby, waiting for the host's scan.
 * - **Once it is in**: the whole wall, dimmed but for the shape and where it is hidden, both
 *   outlined; and under it the board it is in again, as big as the screen has room for. Only
 *   the host has **Rescan**.
 *
 * Held sideways, as Link is: the wall is seven buttons by some sixty.
 */
@Composable
fun UndercoverScreen(
    scan: UndercoverController.State,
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
    onNudgeExposure: (Boolean) -> Unit,
    onDismissNotice: (Long) -> Unit,
    /** Returns what is wrong with the address, or null once it is set. */
    onSetServer: (String) -> String?,
) {
    var editingServer by remember { mutableStateOf(false) }
    val room = lobby.room
    val result = room?.undercover
    Box(Modifier.fillMaxSize()) {
        when {
            room == null -> WallLobbies(
                "Undercover",
                "Host to scan the wall; join to see where the shape is hidden.",
                lobby,
                server,
                onHost,
                onJoin,
                onEditServer = { editingServer = true },
            )
            result != null -> Answer(room, result, lobby.link, onLeave, onRescan)
            room.isHost -> Scanning(scan, room, onScan, onFinish, onCancelScan, onNudgeExposure, onLeave)
            else -> Waiting(room, lobby.link, onLeave)
        }
        NoticeBanner(lobby.notice, onDismissNotice, Modifier.align(Alignment.TopCenter))
    }
    if (editingServer) ServerDialog(server, onSetServer, onDone = { editingServer = false })
}

// --- Before the answer -----------------------------------------------------------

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
            if (room.host > 0) "P${room.host} is scanning the wall. The answer shows here when the scan is in."
            else "Waiting for the host's scan.",
            color = Color.White,
            fontSize = 16.sp,
        )
    }
}

@Composable
private fun Scanning(
    state: UndercoverController.State,
    room: Room,
    onScan: () -> Unit,
    onFinish: () -> Unit,
    onCancel: () -> Unit,
    onNudgeExposure: (Boolean) -> Unit,
    onLeave: () -> Unit,
) {
    val scanning = state.phase == UndercoverController.Phase.SCANNING
    val done = state.phase == UndercoverController.Phase.DONE
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(240.dp)
                .safeDrawingPadding()
                .padding(8.dp)
                .background(PANEL, RoundedCornerShape(12.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (scanning) "${state.boards} of 6 boards" else room.lobby,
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
                    Lamp("Shape", state.shapeSeen)
                    Lamp("Found", state.found)
                }
            } else {
                Lamp("${state.inView} buttons in view", state.inView > 0)
            }
            Text(
                when {
                    done -> "Scan in: sending it to the lobby."
                    state.problem != null -> state.problem
                    !scanning && state.inView > 0 -> "Ready: start at one end, tap Scan, and pan to the other."
                    else -> state.message
                },
                color = if (state.lostTrack || state.problem != null) AMBER else Color.White,
                fontSize = 12.sp,
                fontWeight = if (state.lostTrack) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            val soFar = state.result
            if (scanning && soFar != null) {
                val wall = remember(soFar.board) { wallOf(soFar) }
                if (wall != null) {
                    Box(Modifier.fillMaxWidth().height(44.dp).background(BOARD, RoundedCornerShape(8.dp)).padding(4.dp)) {
                        WallPicture(wall, soFar, 0 until wall.cols, Modifier.fillMaxSize(), numbered = false)
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            if (scanning) {
                Button(
                    onClick = onFinish,
                    enabled = state.boards > 0,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = GO),
                ) { Text("Done", color = Color.Black) }
                OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                    Text("Cancel", color = Color.White)
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Exposure", color = Color.White, fontSize = 12.sp)
                    for (brighter in listOf(false, true)) {
                        OutlinedButton(
                            onClick = { onNudgeExposure(brighter) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            modifier = Modifier.height(32.dp),
                        ) { Text(if (brighter) "+" else "-", color = Color.White, fontSize = 14.sp) }
                    }
                }
                Text(state.camera, color = SUBTLE, fontSize = 9.sp, lineHeight = 11.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Button(
                    onClick = if (done) onCancel else onScan,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = GO),
                ) {
                    Text(if (done) "Scan again" else "Scan", color = Color.Black, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun Lamp(label: String, on: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).background(if (on) GO else Color(0xFF55606B), RoundedCornerShape(5.dp)))
        Spacer(Modifier.width(6.dp))
        Text(label, color = if (on) Color.White else SUBTLE, fontSize = 13.sp)
    }
}

// --- The answer -----------------------------------------------------------------------

@Composable
private fun Answer(room: Room, result: UndercoverResult, link: Link, onLeave: () -> Unit, onRescan: () -> Unit) {
    val wall = remember(result.board) { wallOf(result) } ?: return
    // The boards it is in, by their number from the left.
    val hits = remember(result) { result.finds.mapNotNull { find -> boardOf(wall, find) }.distinct() }
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(BACKGROUND)
            .safeDrawingPadding(),
    ) {
        val button = (maxWidth - 40.dp) / (wall.cols + 1)
        val wallHeight = minOf(button * (wall.rows + 2.4f), maxHeight * 0.45f)
        Column(
            Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().background(PANEL, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (room.isHost) {
                    Button(
                        onClick = onRescan,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB3261E)),
                    ) { Text("Rescan", fontSize = 14.sp) }
                }
                Box(Modifier.weight(1f)) {
                    WallLobbyLine(room, link, onLeave) {
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Verdict(wall, result, hits) }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().background(BOARD, RoundedCornerShape(12.dp)).padding(8.dp)) {
                WallPicture(wall, result, 0 until wall.cols, Modifier.fillMaxWidth().height(wallHeight), numbered = true)
            }
            if (hits.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (n in hits.take(MAX_CLOSE_UPS)) {
                        val board = wall.boards[n]
                        Box(Modifier.weight(1f).fillMaxHeight().background(BOARD, RoundedCornerShape(12.dp)).padding(8.dp)) {
                            WallPicture(wall, result, board.first..board.last, Modifier.fillMaxSize(), numbered = true)
                        }
                    }
                }
            }
        }
    }
}

/** Which board, in as few words as it takes; and when it is not the plain answer, why not. */
@Composable
private fun Verdict(wall: UndercoverWall, result: UndercoverResult, hits: List<Int>) {
    val boards = hits.map { it + 1 }.sorted().joinToString(" and ")
    val where = if (hits.size == 1) "Board $boards" else "Boards $boards"
    val (text, colour) = when {
        result.shape.isEmpty() -> "No shape seen between the boards" to AMBER
        result.finds.isEmpty() -> "The shape is not in the ${wall.boards.size} boards read" to AMBER
        result.fit == UndercoverFit.NEAR && result.total > result.finds.size ->
            "Not exact. ${result.total} close fits" to AMBER
        result.fit == UndercoverFit.NEAR -> "Not exact. Nearest: $where" to AMBER
        result.total > 1 -> "Fits ${result.total} places" to AMBER
        result.fit == UndercoverFit.TURNED -> "$where, turned" to GO
        else -> where to GO
    }
    Text(
        text,
        color = Color.Black,
        fontSize = 18.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.background(colour, RoundedCornerShape(10.dp)).padding(horizontal = 14.dp, vertical = 5.dp),
    )
}

private fun wallOf(result: UndercoverResult): UndercoverWall? = runCatching { UndercoverWall.parse(result.board) }.getOrNull()

/** The board, numbered from 0, that [find] is in. */
private fun boardOf(wall: UndercoverWall, find: List<Int>): Int? =
    find.firstOrNull()?.let { cell -> wall.boards.indexOfFirst { cell % wall.cols in it } }?.takeIf { it >= 0 }

/**
 * Columns [columns] of the wall, every button in its colour. Once the shape has been found the
 * rest are dimmed, and the shape and every place it is hidden are outlined: the shape in white,
 * where it is hidden in a slow green pulse (amber when it is not an exact fit).
 */
@Composable
private fun WallPicture(wall: UndercoverWall, result: UndercoverResult, columns: IntRange, modifier: Modifier, numbered: Boolean) {
    val measurer = rememberTextMeasurer()
    val picked = remember(result) { (result.finds.flatten() + result.shape).toSet() }
    val found = result.finds.isNotEmpty()
    val pulse by rememberInfiniteTransition(label = "undercover").animateFloat(
        0.35f, 1f, infiniteRepeatable(tween(700, easing = LinearEasing), RepeatMode.Reverse), label = "pulse",
    )
    Box(modifier) {
        // The buttons do not change with the pulse, so they are not drawn again for it.
        Canvas(Modifier.fillMaxSize()) {
            val g = Grid(size, columns, wall, numbered)
            for (row in 0 until wall.rows) for (col in columns) {
                val colour = wall.at(col, row)
                if (colour == UndercoverWall.DARK) continue
                val bright = !found || row * wall.cols + col in picked
                drawCircle(faceOf(colour).copy(alpha = if (bright) 1f else DIM), g.b * if (bright) 0.42f else 0.36f, g.centre(col, row))
            }
            if (numbered) {
                for ((n, board) in wall.boards.withIndex()) {
                    if (board.first !in columns) continue
                    val hit = result.finds.any { find -> find.any { it % wall.cols in board } }
                    val text = measurer.measure(
                        "${n + 1}",
                        TextStyle(color = if (!hit) SUBTLE else if (result.fit == UndercoverFit.NEAR) AMBER else GO, fontSize = (g.b * 0.95f).toSp(), fontWeight = FontWeight.Bold),
                    )
                    val middle = (g.centre(board.first, 0).x + g.centre(board.last, 0).x) / 2f
                    drawText(text, topLeft = Offset(middle - text.size.width / 2f, g.y0 - g.b * 0.25f - text.size.height))
                }
            }
        }
        if (found || result.shape.isNotEmpty()) {
            Canvas(Modifier.fillMaxSize()) {
                val g = Grid(size, columns, wall, numbered)
                val stroke = maxOf(g.b * 0.16f, 2.dp.toPx())
                if (result.shape.all { it % wall.cols in columns }) outline(g, wall.cols, result.shape.toSet(), Color.White, stroke)
                val colour = if (result.fit == UndercoverFit.NEAR) AMBER else GO
                for (find in result.finds) {
                    if (!find.all { it % wall.cols in columns }) continue
                    val cells = find.toSet()
                    outline(g, wall.cols, cells, colour.copy(alpha = 0.45f * pulse), stroke * 2.8f)
                    outline(g, wall.cols, cells, colour, stroke)
                }
            }
        }
    }
}

/** Where the columns shown sit in the canvas: a button's size, and the top-left corner. */
private class Grid(size: Size, private val columns: IntRange, wall: UndercoverWall, numbered: Boolean) {
    private val shown = columns.last - columns.first + 1
    private val above = if (numbered) 1.4f else 0.3f
    val b: Float = minOf(size.width / (shown + 0.6f), size.height / (wall.rows + above + 0.4f))
    val x0: Float = (size.width - shown * b) / 2f
    val y0: Float = (size.height - (wall.rows + above + 0.4f) * b) / 2f + above * b

    fun corner(col: Int, row: Int) = Offset(x0 + (col - columns.first) * b, y0 + row * b)
    fun centre(col: Int, row: Int) = corner(col, row) + Offset(b / 2f, b / 2f)
}

/** A line round the outside of [cells]: every side of one that is not a side of another. */
private fun DrawScope.outline(g: Grid, cols: Int, cells: Set<Int>, colour: Color, width: Float) {
    for (cell in cells) {
        val c = cell % cols
        val r = cell / cols
        fun side(neighbour: Int, from: Offset, to: Offset) {
            if (neighbour !in cells) drawLine(colour, from, to, width, StrokeCap.Round)
        }
        val a = g.corner(c, r)
        val d = g.corner(c + 1, r + 1)
        side(cell - cols, a, Offset(d.x, a.y))
        side(cell + cols, Offset(a.x, d.y), d)
        side(if (c > 0) cell - 1 else -1, a, Offset(a.x, d.y))
        side(if (c < cols - 1) cell + 1 else -1, Offset(d.x, a.y), d)
    }
}

/** The five colours as Link draws them, and grey for one lit but not named. */
private fun faceOf(colour: Int): Color = when (colour) {
    LinkColour.RED -> Color(0xFFFF3B3B)
    LinkColour.YELLOW -> Color(0xFFFFE03B)
    LinkColour.GREEN -> Color(0xFF4DFF6E)
    LinkColour.BLUE -> Color(0xFF3B8FFF)
    LinkColour.PURPLE -> Color(0xFFB94DFF)
    else -> Color(0xFF9AA6B2)
}

/** Undercover's accent on the landing page. */
internal val UNDERCOVER_ACCENT = Color(0xFF2EE6A8)

/** Boards shown again close up: the one it is in, or two when it fits more than once. */
private const val MAX_CLOSE_UPS = 2

/** How bright the buttons that are not the answer stay: enough to check the board against the wall. */
private const val DIM = 0.38f

private val BACKGROUND = Color(0xFF0B0E11)
private val BOARD = Color(0xFF14191F)
private val PANEL = Color(0xCC101418)
private val SUBTLE = Color(0xFFB9C4CF)
private val GO = Color(0xFF39FF88)
private val AMBER = Color(0xFFFFD166)
