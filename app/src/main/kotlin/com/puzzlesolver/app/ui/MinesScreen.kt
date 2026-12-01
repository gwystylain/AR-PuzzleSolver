package com.puzzlesolver.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.puzzlesolver.app.mines.MinesController
import com.puzzlesolver.core.puzzle.bombs.Button
import com.puzzlesolver.core.puzzle.bombs.ScannedWall
import com.puzzlesolver.spell.LobbySummary
import com.puzzlesolver.spell.MinesBoard
import com.puzzlesolver.spell.MinesPlan
import com.puzzlesolver.spell.Rules
import com.puzzlesolver.spell.client.Link
import com.puzzlesolver.spell.client.Room
import com.puzzlesolver.spell.client.ServerAddress
import com.puzzlesolver.spell.client.SpellState

/**
 * Mines, played as a lobby: whoever hosts scans the wall, and everyone in the lobby sees the
 * board and the plan on their own phone, corrects any button they can see is wrong, and sets
 * the mines the room gives for the round.
 *
 * - **Not in a lobby**: the open Mines lobbies, and a button to host one. The same server and
 *   seats as Spellinator, Sequence and Jigsaw.
 * - **The host, before the scan**: the camera, with everything on it in a rail down the
 *   right-hand side -- sideways the screen's height is what the seven rows need, and the
 *   preview already loses a tenth of the frame top and bottom to fill a screen wider than
 *   the camera's 16:9. The lobby, the budget and the count run in the rail.
 * - **Everyone else, before the scan**: the lobby, waiting for the host's board, and the
 *   budget, which anyone may set while the host scans.
 * - **Once there is a board**: every button on the wall, numbered from the green, in the
 *   wall's own two-column panels, each button to mine ringed and numbered by its detonation.
 *
 * **Anyone corrects the board.** A tap steps a button through black, white, blue and red --
 * never magenta: no mine is on the wall when it is scanned -- and the host's phone works the
 * plan out again for everyone. **Nothing is planned until the budget is set**; then the plan
 * is the fewest detonations those mines can be spent in. The host starts the next round,
 * which clears the board and the budget.
 *
 * Laid out sideways: MainActivity holds the screen in landscape while Mines is up, because the
 * wall is seven buttons by sixty-four and the camera sees nearly twice as much of it that way.
 */
@Composable
fun MinesScreen(
    scan: MinesController.State,
    lobby: SpellState,
    /** The server in use, Spellinator's, or null if none has been set. */
    server: String?,
    onHost: () -> Unit,
    onJoin: (String) -> Unit,
    onLeave: () -> Unit,
    onScan: () -> Unit,
    onFinish: () -> Unit,
    onCancelScan: () -> Unit,
    /** Host only: the next round -- a new scan, and the budget to set again. */
    onNewRound: () -> Unit,
    /** A button corrected: column, row, and what it really is. */
    onCell: (Int, Int, Char) -> Unit,
    onBudget: (Int?) -> Unit,
    onNudgeLattice: (Boolean) -> Unit,
    onDismissNotice: (Long) -> Unit,
    /** Returns what is wrong with the address, or null once it is set. */
    onSetServer: (String) -> String?,
) {
    var editingServer by remember { mutableStateOf(false) }
    var editingBudget by remember { mutableStateOf(false) }
    val room = lobby.room
    Box(Modifier.fillMaxSize()) {
        when {
            room == null -> Lobbies(lobby, server, onHost, onJoin, onEditServer = { editingServer = true })
            room.minesBoard == null && room.isHost ->
                Scanning(scan, room, onScan, onFinish, onCancelScan, onNudgeLattice, onLeave, onBudget) { editingBudget = true }
            room.minesBoard == null -> Waiting(room, lobby.link, onLeave, onBudget) { editingBudget = true }
            else -> Answer(room, lobby.link, onLeave, onNewRound, onCell, onBudget) { editingBudget = true }
        }
        NoticeBanner(lobby.notice, onDismissNotice, Modifier.align(Alignment.TopCenter))
    }
    if (editingServer) ServerDialog(server, onSetServer, onDone = { editingServer = false })
    if (editingBudget && room != null) {
        BudgetDialog(room.budget, onSet = { onBudget(it); editingBudget = false }, onDismiss = { editingBudget = false })
    }
}

// --- Not in a lobby ------------------------------------------------------

@Composable
private fun Lobbies(
    state: SpellState,
    server: String?,
    onHost: () -> Unit,
    onJoin: (String) -> Unit,
    onEditServer: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .background(BACKGROUND)
            .safeDrawingPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Mines", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 22.sp)
            Spacer(Modifier.width(12.dp))
            Text(
                "Host to scan the wall; join to see the plan and correct it.",
                color = SUBTLE,
                fontSize = 13.sp,
                modifier = Modifier.weight(1f),
            )
            if (server != null) LinkPill(state.link)
        }
        Spacer(Modifier.height(12.dp))
        if (server == null) {
            Text(
                "No server set. Mines needs one to put phones in a lobby together: the same one as Spellinator.",
                color = SUBTLE,
                fontSize = 14.sp,
            )
            Spacer(Modifier.height(12.dp))
            BigButton("Set the server", GO, enabled = true, onClick = onEditServer)
            return@Column
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.width(260.dp)) {
                BigButton(
                    text = if (state.joining) "Opening a lobby" else "Host and scan",
                    colour = GO,
                    enabled = !state.joining,
                    onClick = onHost,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "Server: ${ServerAddress.describe(server)}",
                    color = FAINT,
                    fontSize = 12.sp,
                    modifier = Modifier.clickable(onClick = onEditServer).padding(vertical = 8.dp),
                )
            }
            Column(Modifier.weight(1f)) {
                Text("OPEN LOBBIES", color = FAINT, fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                if (state.lobbies.isEmpty()) {
                    Text(
                        if (state.link is Link.Online) "None yet. Host one and it shows up here on everyone else's phone."
                        else "Waiting for the server.",
                        color = SUBTLE,
                        fontSize = 14.sp,
                    )
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(state.lobbies, key = { it.id }) { lobby ->
                            LobbyRow(lobby, enabled = !state.joining) { onJoin(lobby.id) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LobbyRow(lobby: LobbySummary, enabled: Boolean, onJoin: () -> Unit) {
    val full = lobby.players >= Rules.MAX_PLAYERS
    Row(
        Modifier
            .fillMaxWidth()
            .background(CARD, RoundedCornerShape(14.dp))
            .clickable(enabled = enabled && !full, onClick = onJoin)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .alpha(if (full) 0.5f else 1f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(lobby.id, color = Color.White, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 22.sp, letterSpacing = 3.sp)
        Spacer(Modifier.width(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (n in 1..Rules.MAX_PLAYERS) {
                Box(Modifier.size(10.dp).background(if (n <= lobby.players) GO else KEY, CircleShape))
            }
        }
        Spacer(Modifier.weight(1f))
        Text(if (full) "Full" else "Join ›", color = GO, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

// --- In a lobby ----------------------------------------------------------

/** The lobby in a line: its code, who is in it, the link, and the way out. */
@Composable
private fun LobbyLine(
    room: Room,
    link: Link,
    onLeave: () -> Unit,
    /** What goes in the space between the players and the link, if anything. */
    middle: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Lobby ", color = SUBTLE, fontSize = 13.sp)
        Text(room.lobby, color = Color.White, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 18.sp, letterSpacing = 2.sp)
        Spacer(Modifier.width(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (player in room.players) {
                val colour = PLAYER_COLOURS[player.id - 1]
                Box(
                    Modifier
                        .alpha(if (player.online) 1f else 0.45f)
                        .background(colour, RoundedCornerShape(6.dp))
                        .then(if (player.id == room.me) Modifier.border(2.dp, Color.White, RoundedCornerShape(6.dp)) else Modifier)
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                ) {
                    Text(
                        "P${player.id}" + if (player.id == room.host) " host" else "",
                        color = INK,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                    )
                }
            }
        }
        if (middle == null) {
            Spacer(Modifier.weight(1f))
        } else {
            Spacer(Modifier.width(12.dp))
            middle()
            Spacer(Modifier.width(12.dp))
        }
        LinkPill(link)
        Spacer(Modifier.width(6.dp))
        LeaveButton(onLeave)
    }
}

/** The round's mines: set by anyone, at any time; the plan waits for it. */
@Composable
private fun BudgetControl(budget: Int?, onBudget: (Int?) -> Unit, onEdit: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Mines", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        if (budget == null) {
            Button(
                onClick = onEdit,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                modifier = Modifier.height(34.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AMBER),
            ) { Text("Set", color = INK, fontWeight = FontWeight.Bold) }
        } else {
            Small("-") { if (budget > MinesBoard.BUDGETS.first) onBudget(budget - 1) }
            Box(
                Modifier
                    .background(KEY, RoundedCornerShape(8.dp))
                    .clickable(onClick = onEdit)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) { Text("$budget", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold) }
            Small("+") { if (budget < MinesBoard.BUDGETS.last) onBudget(budget + 1) }
        }
    }
}

/** Typing the budget in: two digits at most, OK to set it, Clear for none. */
@Composable
private fun BudgetDialog(budget: Int?, onSet: (Int?) -> Unit, onDismiss: () -> Unit) {
    var typed by remember { mutableStateOf(budget?.toString() ?: "") }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.background(CARD, RoundedCornerShape(16.dp)).padding(16.dp).width(260.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Mines for this round", color = Color.White, fontWeight = FontWeight.SemiBold)
            Text(typed.ifEmpty { "–" }, color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Bold)
            for (row in listOf("123", "456", "789")) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (d in row) Digit(d.toString()) { if (typed.length < 2) typed = (typed + d).trimStart('0') }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Digit("⌫") { typed = typed.dropLast(1) }
                Digit("0") { if (typed.isNotEmpty() && typed.length < 2) typed += "0" }
                Digit("OK", colour = GO) {
                    val n = typed.toIntOrNull()
                    if (n == null) onSet(null) else if (n in MinesBoard.BUDGETS) onSet(n)
                }
            }
            Text(
                "Clear",
                color = SUBTLE,
                fontSize = 13.sp,
                modifier = Modifier.clickable { onSet(null) }.padding(6.dp),
            )
        }
    }
}

@Composable
private fun Digit(label: String, colour: Color = KEY, onClick: () -> Unit) {
    Box(
        Modifier.size(64.dp, 48.dp).background(colour, RoundedCornerShape(10.dp)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = if (colour == GO) INK else Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold) }
}

/** Everyone but the host, before the scan: the lobby, and the budget to set meanwhile. */
@Composable
private fun Waiting(room: Room, link: Link, onLeave: () -> Unit, onBudget: (Int?) -> Unit, onEditBudget: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .background(BACKGROUND)
            .safeDrawingPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        LobbyLine(room, link, onLeave)
        Text(
            if (room.host > 0) "P${room.host} is scanning the wall. The board shows here when the scan is done."
            else "Waiting for the host's scan.",
            color = Color.White,
            fontSize = 16.sp,
        )
        BudgetControl(room.budget, onBudget, onEdit = onEditBudget)
        Text(
            "Anyone may set the round's mines, now or once the board is in. Nothing is planned until they are.",
            color = SUBTLE,
            fontSize = 13.sp,
        )
    }
}

@Composable
private fun Scanning(
    state: MinesController.State,
    room: Room,
    onScan: () -> Unit,
    onFinish: () -> Unit,
    onCancel: () -> Unit,
    onNudgeLattice: (Boolean) -> Unit,
    onLeave: () -> Unit,
    onBudget: (Int?) -> Unit,
    onEditBudget: () -> Unit,
) {
    val scanning = state.phase == MinesController.Phase.SCANNING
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
                    if (scanning && state.greenFound) "Column ${state.columns} of ${state.expectedColumns}" else room.lobby,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = if (scanning && state.greenFound) FontFamily.Default else FontFamily.Monospace,
                    fontSize = 16.sp,
                    modifier = Modifier.weight(1f),
                )
                if (!scanning) {
                    Text("${room.players.size} in", color = SUBTLE, fontSize = 12.sp)
                    Spacer(Modifier.width(6.dp))
                    Text("Leave", color = SUBTLE, fontSize = 12.sp, modifier = Modifier.clickable(onClick = onLeave).padding(4.dp))
                }
            }
            if (!scanning) {
                // Side by side and short: the rail is narrow, and its height is the
                // screen's, which the phone's own text size eats into.
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Chip("All rows", state.wallInView)
                    Chip("Green", state.greenFound)
                }
                Text(
                    if (state.wallInView && state.greenFound) "Ready: tap Scan, then pan slowly right." else state.message,
                    color = Color.White,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                BudgetControl(room.budget, onBudget, onEdit = onEditBudget)
            } else {
                LinearProgressIndicator(
                    progress = { (state.columns.toFloat() / state.expectedColumns).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                    color = if (state.lostTrack) AMBER else GO,
                )
                Text(
                    state.message,
                    color = if (state.lostTrack) AMBER else Color.White,
                    fontSize = 13.sp,
                    fontWeight = if (state.lostTrack) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                state.wall?.let { wall ->
                    Overview(wall, null, state.expectedColumns, Modifier.fillMaxWidth(), height = 22.dp)
                }
            }
            Spacer(Modifier.weight(1f))
            if (scanning) {
                Button(
                    onClick = onFinish,
                    enabled = state.greenFound,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = GO),
                ) { Text("Finish here", color = Color.Black) }
                OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                    Text("Cancel", color = Color.White)
                }
            } else {
                CameraRow(state.camera, onNudgeLattice)
                Button(
                    onClick = onScan,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = GO),
                ) { Text("Scan", color = Color.Black, fontSize = 18.sp, fontWeight = FontWeight.Bold) }
            }
        }
    }
}

/** The rail the controls sit in, down the right-hand side while aiming and scanning. */
private val RAIL = 240.dp

/**
 * Both exposures, and a step either way for the lattice's. Normally left alone: the
 * lattice steers itself while aiming, and is here for the room that proves otherwise,
 * because the trip there is the expensive part.
 *
 * The colour exposure has no buttons. It is Gems' preset, the face colours are measured
 * at it, and on 2026-11-12 four taps of Colour + (1/250 s to 1/15 s) clipped every blue
 * LED to white and ruined the scan.
 */
@Composable
private fun CameraRow(camera: String, onNudgeLattice: (Boolean) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Lattice", color = Color.White, fontSize = 12.sp)
            Small("-") { onNudgeLattice(false) }
            Small("+") { onNudgeLattice(true) }
        }
        Text(camera, color = SUBTLE, fontSize = 9.sp, lineHeight = 11.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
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

@Composable
private fun Answer(
    room: Room,
    link: Link,
    onLeave: () -> Unit,
    onNewRound: () -> Unit,
    onCell: (Int, Int, Char) -> Unit,
    onBudget: (Int?) -> Unit,
    onEditBudget: () -> Unit,
) {
    val text = room.minesBoard ?: return
    val wall = remember(text) { ScannedWall.parse(text.replace(MinesBoard.ROW_BREAK, '\n')) }
    val plan = room.minesPlan
    val rounds = remember(plan, wall) { roundsByCell(plan, wall.cols * wall.rows) }
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(BACKGROUND)
            .safeDrawingPadding(),
    ) {
        // Sideways, all seven rows of the board have to be on screen under the header --
        // the lobby, the mines and what the plan is -- whatever the header holds just now: a
        // note over budget runs to two lines, a wall with unread buttons adds one. So the
        // header is measured and the buttons are as big as the height it leaves. (Sized for
        // the header before the lobby came, the board lost its last two rows off the
        // bottom; seen on the phone, 2026-12-01.) The plan in words scrolls on below.
        val density = LocalDensity.current
        var header by remember { mutableStateOf(110.dp) }
        val cell = ((maxHeight - header - BOARD_CHROME) / wall.rows).coerceIn(18.dp, 40.dp)
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.onSizeChanged { header = with(density) { it.height.toDp() } }) {
                Spacer(Modifier.height(2.dp))
                Panel(padding = 10.dp) {
                    LobbyLine(room, link, onLeave) {
                        Overview(wall, rounds, wall.cols, Modifier.weight(1f), height = 26.dp)
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BudgetControl(room.budget, onBudget, onEditBudget)
                        Spacer(Modifier.width(16.dp))
                        Box(Modifier.weight(1f)) { Status(room) }
                        // Only the host starts a new round: it clears the board for everyone.
                        if (room.isHost) {
                            Spacer(Modifier.width(12.dp))
                            Button(
                                onClick = onNewRound,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB3261E)),
                            ) { Text("New round", fontSize = 14.sp) }
                        }
                    }
                    if (wall.unknownCount > 0) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "${wall.unknownCount} button(s) could not be read (?). They are planned around as if " +
                                "red. Tap one to set it.",
                            color = AMBER,
                            fontSize = 13.sp,
                        )
                    }
                }
            }

            Board(wall, rounds, { col, row ->
                val now = MinesBoard.at(text, col, row)
                if (now != null && now != MinesBoard.GREEN) onCell(col, row, MinesBoard.next(now))
            }, cell)

            if (plan != null && plan.rounds.isNotEmpty()) Rounds(plan, wall)

            Text(
                "Columns count from the green button's, rows from the top. Anyone may tap a button to correct it -- " +
                    "black, white, blue, red -- and the plan is worked out again for everyone.",
                color = SUBTLE,
                fontSize = 12.sp,
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** What the plan is, or why there is none yet. */
@Composable
private fun Status(room: Room) {
    val plan = room.minesPlan
    val (text, colour) = when {
        room.budget == null -> "Set the round's mines, and the plan is worked out." to AMBER
        !room.minesCurrent -> "Sending..." to SUBTLE
        // Nothing is shown until it is final, so nobody starts pressing a plan that changes.
        plan == null -> (
            if (room.isHost) "Working out the fewest detonations. The plan shows once it is final."
            else "P${room.host}'s phone is working out the plan. It shows once it is final."
            ) to Color.White
        !plan.within -> plan.note to AMBER
        else -> plan.note to GO
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (room.budget != null && room.minesCurrent && plan == null) {
            CircularProgressIndicator(Modifier.size(18.dp), color = GO, strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(text, color = colour, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Which detonations each cell is pressed in, as a bitmask: bit n is round n+1. */
private fun roundsByCell(plan: MinesPlan?, cells: Int): IntArray {
    val out = IntArray(cells)
    plan?.rounds?.forEachIndexed { n, round -> for (m in round) if (m in out.indices) out[m] = out[m] or (1 shl n) }
    return out
}

/** The plan in words, one detonation at a time, in the order they have to happen. */
@Composable
private fun Rounds(plan: MinesPlan, wall: ScannedWall) {
    Panel {
        for ((n, round) in plan.rounds.withIndex()) {
            if (n > 0) Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).background(roundColour(n), RoundedCornerShape(6.dp)))
                Spacer(Modifier.width(8.dp))
                Text(
                    "Detonation ${n + 1}: ${round.size} mine${if (round.size == 1) "" else "s"}, then press green",
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                round.sortedWith(compareBy({ it % wall.cols }, { it / wall.cols }))
                    .joinToString("   ") { m -> "col ${m % wall.cols + 1} row ${m / wall.cols + 1}" },
                color = SUBTLE,
                fontSize = 13.sp,
            )
        }
    }
}

/**
 * The whole wall at once, small: the green at the left, every lit button in its colour,
 * and the mines to place as dots in their round's colour. A map, not something to tap.
 */
@Composable
private fun Overview(
    wall: ScannedWall,
    rounds: IntArray?,
    expectedColumns: Int,
    modifier: Modifier,
    height: Dp = 54.dp,
) {
    val cols = maxOf(wall.cols, expectedColumns)
    Canvas(
        modifier
            .background(Color(0xFF14191F), RoundedCornerShape(8.dp))
            .padding(6.dp)
            .height(height),
    ) {
        val cell = minOf(size.width / cols, size.height / wall.rows)
        val r = cell * 0.38f
        for (c in 0 until cols) {
            for (row in 0 until wall.rows) {
                val centre = Offset(c * cell + cell / 2, row * cell + cell / 2)
                if (c >= wall.cols) {
                    drawCircle(Color(0xFF1E252D), r, centre)
                    continue
                }
                val kind = wall.kindAt(c, row)
                val mask = rounds?.getOrNull(row * wall.cols + c) ?: 0
                val colour = when {
                    mask != 0 -> roundColour(Integer.numberOfTrailingZeros(mask))
                    else -> buttonColour(kind)
                }
                drawCircle(colour, if (mask != 0) r * 1.25f else r, centre)
            }
        }
    }
}

/** The wall, big enough to read and tap: scrolls sideways, two columns to a panel. */
@Composable
private fun Board(wall: ScannedWall, rounds: IntArray, onCorrect: (Int, Int) -> Unit, cell: Dp) {
    val measurer = rememberTextMeasurer()
    val header: Dp = 18.dp
    val gap: Dp = 6.dp
    val density = LocalDensity.current
    val panels = (wall.cols + 1) / 2
    val width = cell * wall.cols + gap * (panels - 1)
    Box(
        Modifier
            .fillMaxWidth()
            .background(Color(0xFF14191F), RoundedCornerShape(12.dp))
            .horizontalScroll(rememberScrollState())
            .padding(8.dp),
    ) {
        Canvas(
            Modifier
                .width(width)
                .height(header + cell * wall.rows)
                .pointerInput(wall) {
                    detectTapGestures { p ->
                        with(density) {
                            val row = ((p.y - header.toPx()) / cell.toPx()).toInt()
                            val col = columnAt(p.x, cell.toPx(), gap.toPx(), wall.cols)
                            if (col != null && row in 0 until wall.rows) onCorrect(col, row)
                        }
                    }
                },
        ) {
            val c = cell.toPx()
            val h = header.toPx()
            val g = gap.toPx()
            for (panel in 0 until panels) {
                val x0 = panel * (2 * c + g)
                val w = if (panel * 2 + 1 < wall.cols) 2 * c else c
                drawRoundRect(Color(0xFF232A33), Offset(x0, h), Size(w, c * wall.rows), CornerRadius(6.dp.toPx()))
            }
            for (col in 0 until wall.cols) {
                val x = columnX(col, c, g)
                label(measurer, "${col + 1}", Offset(x + c / 2, h / 2), if (col == 0) GREEN else SUBTLE, 10.sp)
                for (row in 0 until wall.rows) {
                    drawButton(
                        measurer,
                        wall.kindAt(col, row),
                        rounds[row * wall.cols + col],
                        Offset(x + c / 2, h + row * c + c / 2),
                        c,
                    )
                }
            }
        }
    }
}

private fun columnX(col: Int, cell: Float, gap: Float): Float = col * cell + (col / 2) * gap

private fun columnAt(x: Float, cell: Float, gap: Float, cols: Int): Int? {
    val panel = (x / (2 * cell + gap)).toInt()
    val within = x - panel * (2 * cell + gap)
    if (within >= 2 * cell) return null
    val col = panel * 2 + (within / cell).toInt()
    return col.takeIf { it in 0 until cols }
}

private fun DrawScope.drawButton(measurer: TextMeasurer, kind: Int, mask: Int, centre: Offset, cell: Float) {
    val r = cell * 0.32f
    val unknown = ScannedWall.isUnknown(kind)
    drawCircle(buttonColour(kind), r, centre)
    if (kind == Button.EMPTY || unknown) drawCircle(Color(0xFF4A535E), r, centre, style = Stroke(width = 1.5f))
    if (unknown) label(measurer, "?", centre, AMBER, 14.sp)
    if (mask != 0) {
        val first = Integer.numberOfTrailingZeros(mask)
        drawCircle(Color(0xCC000000), r + 5f, centre, style = Stroke(width = 8f))
        drawCircle(roundColour(first), r + 5f, centre, style = Stroke(width = 4.5f))
        val text = (0 until 8).filter { mask and (1 shl it) != 0 }.joinToString(",") { "${it + 1}" }
        label(measurer, text, centre, roundColour(first), if (text.length > 1) 11.sp else 15.sp)
    }
}

private fun DrawScope.label(measurer: TextMeasurer, text: String, centre: Offset, colour: Color, size: androidx.compose.ui.unit.TextUnit) {
    val layout = measurer.measure(text, TextStyle(color = colour, fontSize = size, fontWeight = FontWeight.Bold))
    drawText(layout, topLeft = Offset(centre.x - layout.size.width / 2f, centre.y - layout.size.height / 2f))
}

private fun buttonColour(kind: Int): Color = when (kind) {
    Button.EMPTY -> Color(0xFF15191E)
    Button.WHITE -> Color(0xFFF2F2F2)
    Button.BLUE -> Color(0xFF3D8BFF)
    Button.HAZARD -> Color(0xFFFF3B3B)
    Button.GREEN -> GREEN
    Button.MINE -> Color(0xFFE040FB)
    else -> Color(0xFF15191E)
}

/** Detonation colours: the first is the one to do now, and the loudest. */
private fun roundColour(n: Int): Color = when (n) {
    0 -> Color(0xFFFF8800)
    1 -> Color(0xFF00D5FF)
    2 -> Color(0xFFFFE14D)
    else -> Color(0xFFB388FF)
}

@Composable
private fun Panel(padding: Dp = 14.dp, content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .background(PANEL, RoundedCornerShape(12.dp))
            .padding(padding),
    ) {
        Column { content() }
    }
}

/**
 * The board's height besides its rows: the gap above it, its padding and the column
 * numbers, and a little to spare.
 */
private val BOARD_CHROME = 8.dp + 8.dp + 18.dp + 8.dp + 4.dp

private val PANEL = Color(0xCC101418)
private val BACKGROUND = Color(0xFF0B0E11)
private val CARD = Color(0xFF151A20)
private val KEY = Color(0xFF1F2730)
private val INK = Color(0xFF06121F)
private val FAINT = Color(0xFF6F7B87)
private val SUBTLE = Color(0xFFB9C4CF)
private val GO = Color(0xFF39FF88)
private val AMBER = Color(0xFFFFD166)
private val GREEN = Color(0xFF33DD66)
