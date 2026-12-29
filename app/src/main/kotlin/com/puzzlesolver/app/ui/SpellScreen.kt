package com.puzzlesolver.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.puzzlesolver.spell.LetterMask
import com.puzzlesolver.spell.GameMode
import com.puzzlesolver.spell.LobbySummary
import com.puzzlesolver.spell.PlayerState
import com.puzzlesolver.spell.Rules
import com.puzzlesolver.spell.TicTacToe
import com.puzzlesolver.spell.client.Link
import com.puzzlesolver.spell.client.Notice
import com.puzzlesolver.spell.client.Room
import com.puzzlesolver.spell.client.ServerAddress
import com.puzzlesolver.spell.client.SpellState
import kotlinx.coroutines.delay

/** The landing page's id for Spellinator; not a scanning mode, so not in the registry. */
const val SPELLINATOR_ID = "spellinator"

/**
 * Spellinator: everyone in the lobby types the letters they can see, and every phone shows
 * a word of the chosen length spelt from all of them together, each letter in the colour of
 * the player who has it.
 *
 * Two screens. Until you are in a lobby, the open lobbies and a button to host one. Once
 * in, from top to bottom: whose lobby and how good the link is, the word length (anyone
 * can change it, for everyone), everyone's letters, the word, and your own letters over a
 * keypad.
 *
 * The keypad is the app's own, not the phone's keyboard: what is typed is a string of
 * unrelated letters, which is exactly what autocorrect, prediction and auto-capitalisation
 * exist to "fix". A key also fires on touch-down rather than release, which is worth the
 * tens of milliseconds on a screen whose whole point is to be quick.
 */
@Composable
fun SpellScreen(
    state: SpellState,
    /** The server in use, or null if none has been set. */
    server: String?,
    onHost: () -> Unit,
    onJoin: (String) -> Unit,
    onLeave: () -> Unit,
    onType: (Char) -> Unit,
    onBackspace: () -> Unit,
    onClear: () -> Unit,
    onLength: (Int) -> Unit,
    onDismissNotice: (Long) -> Unit,
    /** Returns what is wrong with the address, or null once it is set. */
    onSetServer: (String) -> String?,
    /** What a lobby hosted from here plays: classic, or a variant switched on at the foot of the list. */
    variant: GameMode,
    onVariant: (GameMode) -> Unit,
    onSolve: () -> Unit,
    onSaveWord: () -> Unit,
    onUndoSaved: () -> Unit,
    onNewRound: () -> Unit,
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
            RoomView(
                room, state.link, onLeave, onType, onBackspace, onClear, onLength,
                Round(onSolve, onSaveWord, onUndoSaved, onNewRound),
            )
        } else {
            LobbyView(state, server, onHost, onJoin, variant, onVariant, onEditServer = { editingServer = true })
        }
        NoticeBanner(state.notice, onDismissNotice, Modifier.align(Alignment.TopCenter))
    }
    if (editingServer) {
        ServerDialog(server, onSetServer, onDone = { editingServer = false })
    }
}

// --- Not in a lobby ------------------------------------------------------

@Composable
private fun LobbyView(
    state: SpellState,
    server: String?,
    onHost: () -> Unit,
    onJoin: (String) -> Unit,
    variant: GameMode,
    onVariant: (GameMode) -> Unit,
    onEditServer: () -> Unit,
) {
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Spellinator", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 22.sp)
            Spacer(Modifier.weight(1f))
            if (server != null) LinkPill(state.link)
        }
        Spacer(Modifier.height(16.dp))

        if (server == null) {
            Text(
                "No server set. Spellinator needs one to put phones in a lobby together.",
                color = TEXT_DIM,
                fontSize = 14.sp,
            )
            Spacer(Modifier.height(12.dp))
            BigButton("Set the server", ACCENT, enabled = true, onClick = onEditServer)
            return@Column
        }

        BigButton(
            text = when {
                state.joining -> "Opening a lobby"
                variant != GameMode.CLASSIC -> "Host ${variant.title}"
                else -> "Host a lobby"
            },
            colour = ACCENT,
            enabled = !state.joining,
            onClick = onHost,
        )
        Spacer(Modifier.height(22.dp))
        Text(
            "OPEN LOBBIES",
            color = TEXT_FAINT,
            fontSize = 11.sp,
            letterSpacing = 2.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(8.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (state.lobbies.isEmpty()) {
                Text(
                    if (state.link is Link.Online) {
                        "None yet. Host one and it shows up here on everyone else's phone."
                    } else {
                        "Waiting for the server."
                    },
                    color = TEXT_DIM,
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
        Spacer(Modifier.height(8.dp))
        // One switch per variant, at most one on; with neither, a lobby plays classic.
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (mode in VARIANTS) {
                VariantSwitch(mode, on = variant == mode) { onVariant(if (it) mode else GameMode.CLASSIC) }
            }
        }
        Text(
            "Server: ${ServerAddress.describe(server)}",
            color = TEXT_FAINT,
            fontSize = 12.sp,
            modifier = Modifier
                .clickable(onClick = onEditServer)
                .padding(vertical = 8.dp),
        )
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
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .alpha(if (full) 0.5f else 1f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            lobby.id,
            color = Color.White,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 24.sp,
            letterSpacing = 3.sp,
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            // A count, so one colour: the seats taken need not be the first ones, and P1's
            // orange on a lobby whose P1 has left would say otherwise.
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (n in 1..Rules.MAX_PLAYERS) {
                    Box(
                        Modifier
                            .size(10.dp)
                            .background(if (n <= lobby.players) ACCENT else KEY, CircleShape),
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            if (lobby.mode != GameMode.CLASSIC) {
                Text(lobby.mode.titleWithLevel, color = ACCENT, fontSize = 12.sp)
            }
            Text("${lobby.length}-letter words", color = TEXT_DIM, fontSize = 12.sp)
        }
        Text(if (full) "Full" else "Join ›", color = ACCENT, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** The variants, in the order their switches are listed. */
private val VARIANTS = listOf(GameMode.ONE_AND_DONE, GameMode.TIC_TAC_TOE, GameMode.LEVELS_6_PLUS)

private val GameMode.title: String
    get() = when (this) {
        GameMode.CLASSIC -> "Classic"
        GameMode.ONE_AND_DONE -> "One and Done 2.0"
        GameMode.TIC_TAC_TOE -> "Tic-Tac-Toe"
        GameMode.LEVELS_6_PLUS -> "Levels 6+"
        GameMode.SEQUENCE -> "Sequence"
        GameMode.JIGSAW -> "Jigsaw"
        GameMode.MINES -> "Mines"
        GameMode.LINK -> "Link"
        GameMode.SPOT -> "Spot"
        GameMode.INSIDE_OUT -> "Inside Out"
        GameMode.UNDERCOVER -> "Undercover"
    }

/**
 * The Spellinator level the variant is for, which the room itself does not show; none for
 * Levels 6+, whose name already says.
 */
private val GameMode.level: Int?
    get() = when (this) {
        GameMode.CLASSIC, GameMode.LEVELS_6_PLUS, GameMode.SEQUENCE, GameMode.JIGSAW, GameMode.MINES, GameMode.LINK,
        GameMode.SPOT, GameMode.INSIDE_OUT, GameMode.UNDERCOVER -> null
        GameMode.ONE_AND_DONE -> 4
        GameMode.TIC_TAC_TOE -> 2
    }

private val GameMode.titleWithLevel: String
    get() = level?.let { "$title · level $it" } ?: title

/** The variant's rule in a line, shown in the room for those that change which words count. */
private val GameMode.rule: String?
    get() = when (this) {
        GameMode.TIC_TAC_TOE -> "Every word has an O or an X"
        GameMode.LEVELS_6_PLUS -> "No letter twice in a word"
        else -> null
    }

private val GameMode.blurb: String
    get() = when (this) {
        GameMode.CLASSIC, GameMode.SEQUENCE, GameMode.JIGSAW, GameMode.MINES, GameMode.LINK, GameMode.SPOT,
        GameMode.INSIDE_OUT, GameMode.UNDERCOVER -> ""
        GameMode.ONE_AND_DONE -> "Three words, no letter used twice. The host submits each wave's letters and saves the word."
        GameMode.TIC_TAC_TOE -> "Only words with an O or an X in them."
        GameMode.LEVELS_6_PLUS -> "No word uses a letter twice."
    }

/**
 * A variant, for the lobbies this phone hosts, with the level of the game it is for. At the
 * foot of the list because it is set once and lived with, like the debug switch on the
 * landing page.
 */
@Composable
private fun VariantSwitch(mode: GameMode, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(CARD, RoundedCornerShape(12.dp))
            .clickable { onChange(!on) }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(mode.title, color = TEXT, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                mode.level?.let {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Level $it",
                        color = INK,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .background(ACCENT, RoundedCornerShape(6.dp))
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
            Text(mode.blurb, color = TEXT_DIM, fontSize = 12.sp)
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = on,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = ACCENT, checkedThumbColor = INK),
        )
    }
}

// --- In a lobby ----------------------------------------------------------

/** The host's One and Done 2.0 controls, passed down together. */
private class Round(val solve: () -> Unit, val save: () -> Unit, val undo: () -> Unit, val newRound: () -> Unit)

@Composable
private fun RoomView(
    room: Room,
    link: Link,
    onLeave: () -> Unit,
    onType: (Char) -> Unit,
    onBackspace: () -> Unit,
    onClear: () -> Unit,
    onLength: (Int) -> Unit,
    round: Round,
) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
        // Sideways, the words and the keypad sit side by side rather than stacked, or the
        // keypad would leave the words a strip one line high.
        if (maxWidth > maxHeight) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1.3f).fillMaxHeight()) {
                    RoomTop(room, link, onLeave, onLength, round)
                    Spacer(Modifier.height(8.dp))
                    SuggestionPanel(room, round, Modifier.weight(1f))
                }
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.Bottom) {
                    MyLetters(room, onClear)
                    Spacer(Modifier.height(8.dp))
                    Keypad(room, onType, onBackspace)
                }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                RoomTop(room, link, onLeave, onLength, round)
                Spacer(Modifier.height(8.dp))
                SuggestionPanel(room, round, Modifier.weight(1f))
                Spacer(Modifier.height(8.dp))
                MyLetters(room, onClear)
                Spacer(Modifier.height(8.dp))
                Keypad(room, onType, onBackspace)
            }
        }
    }
}

@Composable
private fun ColumnScope.RoomTop(room: Room, link: Link, onLeave: () -> Unit, onLength: (Int) -> Unit, round: Round) {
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
        Box(
            Modifier
                .background(if (me != null) PLAYER_COLOURS[me - 1] else KEY, RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
        ) {
            Text(
                if (me != null) "You: P$me" else "Rejoining",
                color = if (me != null) INK else TEXT_DIM,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
            )
        }
        Spacer(Modifier.weight(1f))
        LinkPill(link)
        Spacer(Modifier.width(6.dp))
        LeaveButton(onLeave)
    }
    if (!room.seated) {
        Text(
            "Reconnecting. Keep typing: your letters go through when it is back.",
            color = AMBER,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
    Spacer(Modifier.height(8.dp))
    LengthPicker(room.length, onLength)
    Spacer(Modifier.height(8.dp))
    Players(room)
    if (room.mode == GameMode.ONE_AND_DONE) {
        Spacer(Modifier.height(8.dp))
        RoundStrip(room, round)
    }
    room.mode.rule?.let { rule ->
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .background(CARD, RoundedCornerShape(12.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(room.mode.titleWithLevel, color = TEXT, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Text(rule, color = ACCENT, fontSize = 12.sp)
        }
    }
}

/**
 * The One and Done 2.0 round so far: three slots, filled as the host saves words, and whose
 * job saving is. Undo is the host's, for a tap on the wrong word.
 */
@Composable
private fun RoundStrip(room: Room, round: Round) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(CARD, RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (room.done) {
                    "All three words saved"
                } else {
                    "One and Done 2.0 · word ${room.saved.size + 1} of ${Rules.ONE_AND_DONE_WORDS}"
                },
                color = TEXT,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.weight(1f))
            Text(
                if (room.isHost) "You save" else "P${room.host} saves",
                color = if (room.host > 0) PLAYER_COLOURS[room.host - 1] else TEXT_DIM,
                fontSize = 12.sp,
            )
            if (room.isHost && room.saved.isNotEmpty()) {
                Spacer(Modifier.width(10.dp))
                Box(
                    Modifier
                        .background(KEY, RoundedCornerShape(8.dp))
                        .clickable(onClick = round.undo)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text("Undo", color = TEXT, fontSize = 12.sp)
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (i in 0 until Rules.ONE_AND_DONE_WORDS) {
                val word = room.saved.getOrNull(i)
                Box(
                    Modifier
                        .weight(1f)
                        .height(30.dp)
                        .background(if (word != null) ACCENT.copy(alpha = 0.18f) else KEY, RoundedCornerShape(8.dp))
                        .then(if (word != null) Modifier.border(1.dp, ACCENT, RoundedCornerShape(8.dp)) else Modifier),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        word ?: "${i + 1}",
                        color = if (word != null) Color.White else TEXT_FAINT,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                    )
                }
            }
        }
    }
}

/** Two taps, so a stray thumb does not give up the seat. */
@Composable
internal fun LeaveButton(onLeave: () -> Unit) {
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(armed) {
        if (armed) {
            delay(3_000)
            armed = false
        }
    }
    Box(
        Modifier
            .background(if (armed) RED else KEY, RoundedCornerShape(8.dp))
            .clickable {
                if (armed) onLeave() else armed = true
            }
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(if (armed) "Tap to leave" else "Leave", color = Color.White, fontSize = 13.sp)
    }
}

@Composable
private fun LengthPicker(length: Int, onLength: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Letters", color = TEXT_DIM, fontSize = 13.sp, modifier = Modifier.width(56.dp))
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            for (n in Rules.LENGTHS) {
                val on = n == length
                Box(
                    Modifier
                        .weight(1f)
                        .height(42.dp)
                        .background(if (on) ACCENT else KEY, RoundedCornerShape(10.dp))
                        .clickable { onLength(n) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "$n",
                        color = if (on) INK else TEXT,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Players(room: Room) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (player in room.players) PlayerChip(player, isMe = player.id == room.me)
    }
}

@Composable
private fun PlayerChip(player: PlayerState, isMe: Boolean) {
    val colour = PLAYER_COLOURS[player.id - 1]
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier
            .alpha(if (player.online) 1f else 0.45f)
            .background(CARD, shape)
            .then(if (isMe) Modifier.border(1.dp, colour, shape) else Modifier)
            .padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .background(colour, RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp))
                .padding(horizontal = 6.dp, vertical = 4.dp),
        ) {
            Text("P${player.id}", color = INK, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        }
        Spacer(Modifier.width(6.dp))
        Text(
            player.letters.ifEmpty { if (player.online) "--" else "offline" },
            color = if (player.letters.isEmpty()) TEXT_FAINT else TEXT,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
        )
    }
}

/**
 * The one word to spell: of the chosen length, from the lobby's letters, the one with the
 * fewest different letters, then letters from the most players, then first alphabetically
 * -- the server ranks them (`Lexicon.find`). The first word found is held: more letters, or
 * a better word turning up, do not replace it, until a player clears their letters or the
 * length changes, so a word the team has started spelling never moves under them. Each of
 * its letters is a tile in the colour of the player who has it, so
 * every player sees at a glance which letters are theirs to put in; a letter more than one
 * player has is split between their colours, since any of them can supply it. A line per
 * player under it says the same in words, for anyone who cannot tell two colours apart.
 */
@Composable
private fun SuggestionPanel(room: Room, round: Round, modifier: Modifier) {
    val word = room.word
    val oneAndDone = room.mode == GameMode.ONE_AND_DONE
    val ticTacToe = room.mode == GameMode.TIC_TAC_TOE
    val noRepeats = room.mode == GameMode.LEVELS_6_PLUS
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier
            .fillMaxWidth()
            .background(CARD, shape)
            .then(if (word != null) Modifier.border(2.dp, ACCENT.copy(alpha = 0.6f), shape) else Modifier)
            .padding(12.dp),
        contentAlignment = Alignment.Center,
    ) {
        when {
            room.done -> RoundDone(room, round)
            oneAndDone && word == null && !room.solved -> AwaitingSubmit(room, round)
            room.everyone == 0 -> Hint(
                if (oneAndDone) {
                    "Type the letters you can see. Each word uses a letter at most once, and no letter twice in the round."
                } else if (ticTacToe) {
                    "Type the letters you can see. Every word has an O or an X, and any letter can be used more than once."
                } else if (noRepeats) {
                    "Type the letters you can see. Everyone's letters count, and no word uses a letter twice."
                } else {
                    "Type the letters you can see. Everyone's letters count, and any letter can be used more than once."
                },
            )
            word == null && room.current -> Hint(
                if (oneAndDone && room.used != 0) {
                    "No ${room.length}-letter word from these letters without one already used."
                } else if (ticTacToe && room.everyone and TicTacToe.LETTERS == 0) {
                    "No O or X yet, and every word needs one."
                } else if (ticTacToe) {
                    "No ${room.length}-letter word with an O or an X from these letters."
                } else if (noRepeats) {
                    "No ${room.length}-letter word without a repeated letter from these letters."
                } else {
                    "No ${room.length}-letter word from these letters."
                },
            )
            word != null -> {
                val owners = word.map { c -> room.players.filter { c in it.letters }.map { it.id } }
                Column(
                    Modifier.alpha(if (room.current) 1f else 0.6f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "SPELL THIS",
                        color = TEXT_FAINT,
                        fontSize = 11.sp,
                        letterSpacing = 2.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(10.dp))
                    WordTiles(word, owners)
                    Spacer(Modifier.height(14.dp))
                    WhoHasWhat(word, owners, room.me)
                    Spacer(Modifier.height(14.dp))
                    when {
                        oneAndDone && room.isHost -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SmallButton("Save word ${room.saved.size + 1}", enabled = room.current, onClick = round.save)
                                SmallButton("Solve again", enabled = room.seated, outlined = true, onClick = round.solve)
                            }
                            Spacer(Modifier.height(8.dp))
                            Hint("Save it once it is spelt, then everyone clears for the next wave. Solve again if more letters came in.")
                        }
                        oneAndDone -> Hint("Held until P${room.host} saves it or someone clears their letters")
                        else -> Text(
                            "Held until someone clears their letters",
                            color = TEXT_FAINT,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }
        // The word is the server's and lags a keypress by a round trip; this says so rather
        // than leaving an old answer looking like the new one.
        if (!room.current) {
            CircularProgressIndicator(
                Modifier.align(Alignment.TopEnd).size(14.dp),
                color = ACCENT,
                strokeWidth = 2.dp,
            )
        }
    }
}

/**
 * One and Done 2.0 before the host submits. Nothing is suggested while letters are still
 * coming in: a word taken as soon as one can be made spends letters -- the vowels above all --
 * that a look at the whole pool would have saved for the waves to come.
 */
@Composable
private fun AwaitingSubmit(room: Room, round: Round) {
    val inPlay = Integer.bitCount(room.everyone and room.used.inv())
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            "WAVE ${room.saved.size + 1}",
            color = TEXT_FAINT,
            fontSize = 11.sp,
            letterSpacing = 2.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            if (inPlay == 1) "1 letter in play" else "$inPlay letters in play",
            color = TEXT,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(12.dp))
        if (room.isHost) {
            SmallButton("Submit", enabled = room.seated && inPlay > 0, onClick = round.solve)
            Spacer(Modifier.height(8.dp))
            Hint("Tap once everyone's letters are in, to get the word that spends the rarest ones.")
        } else {
            Hint("Type the letters you can see. P${room.host} submits once they are all in.")
        }
    }
}

/** One and Done 2.0 with three words saved: the round, and for the host a fresh one. */
@Composable
private fun RoundDone(room: Room, round: Round) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            "ROUND COMPLETE",
            color = TEXT_FAINT,
            fontSize = 11.sp,
            letterSpacing = 2.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(12.dp))
        for (word in room.saved) {
            Text(
                word,
                color = Color.White,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 28.sp,
                letterSpacing = 3.sp,
            )
        }
        Spacer(Modifier.height(16.dp))
        if (room.isHost) {
            SmallButton("New round", enabled = true, onClick = round.newRound)
        } else {
            Hint("P${room.host} can start a new round.")
        }
    }
}

@Composable
private fun SmallButton(text: String, enabled: Boolean, outlined: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier
            .height(46.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .then(if (outlined) Modifier.border(1.dp, ACCENT, shape) else Modifier.background(ACCENT, shape))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = if (outlined) 14.dp else 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (outlined) ACCENT else INK, fontWeight = FontWeight.Bold, fontSize = 16.sp)
    }
}

/** The word as big tiles, each filled with its owners' colours side by side. */
@Composable
private fun WordTiles(word: String, owners: List<List<Int>>) {
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val gap = 6.dp
        val tile = minOf(64.dp, (maxWidth - gap * (word.length - 1)) / word.length)
        val fontSize = with(LocalDensity.current) { (tile * 0.6f).toSp() }
        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            word.forEachIndexed { i, c ->
                val shape = RoundedCornerShape(tile * 0.18f)
                Box(
                    Modifier
                        .size(width = tile, height = tile * 1.2f)
                        .clip(shape)
                        .background(KEY),
                    contentAlignment = Alignment.Center,
                ) {
                    if (owners[i].isNotEmpty()) {
                        Row(Modifier.fillMaxSize()) {
                            for (id in owners[i]) {
                                Box(Modifier.weight(1f).fillMaxHeight().background(PLAYER_COLOURS[id - 1]))
                            }
                        }
                    }
                    Text(
                        "$c",
                        color = if (owners[i].isEmpty()) TEXT else INK,
                        fontWeight = FontWeight.Bold,
                        fontSize = fontSize,
                    )
                }
            }
        }
    }
}

/** "P1  T", "P2  O" -- each player's share of the word, in the word's order. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WhoHasWhat(word: String, owners: List<List<Int>>, me: Int?) {
    val shares = owners.flatten().distinct().sorted().map { id ->
        id to word.filterIndexed { i, _ -> id in owners[i] }.toList().distinct().joinToString(" ")
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for ((id, letters) in shares) {
            val colour = PLAYER_COLOURS[id - 1]
            val shape = RoundedCornerShape(8.dp)
            Row(
                Modifier
                    .background(KEY, shape)
                    .then(if (id == me) Modifier.border(1.dp, colour, shape) else Modifier)
                    .padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .background(colour, RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp))
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                ) {
                    Text(if (id == me) "You" else "P$id", color = INK, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
                Spacer(Modifier.width(6.dp))
                Text(letters, color = TEXT, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, color = TEXT_DIM, fontSize = 14.sp, modifier = Modifier.padding(4.dp))
}

@Composable
private fun MyLetters(room: Room, onClear: () -> Unit) {
    val colour = room.me?.let { PLAYER_COLOURS[it - 1] } ?: TEXT_DIM
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier
                .weight(1f)
                .height(40.dp)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (room.letters.isEmpty()) {
                Text("Your letters", color = TEXT_FAINT, fontSize = 14.sp)
            }
            for (c in room.letters) {
                Box(
                    Modifier
                        .size(width = 26.dp, height = 34.dp)
                        .background(colour, RoundedCornerShape(6.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("$c", color = INK, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier
                .height(40.dp)
                .alpha(if (room.letters.isEmpty()) 0.4f else 1f)
                .border(1.dp, RED, RoundedCornerShape(10.dp))
                .clickable(enabled = room.letters.isNotEmpty(), onClick = onClear)
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text("Clear all", color = RED, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        }
    }
}

/**
 * QWERTY, because that is where thumbs already know the letters are. A key is lit in your
 * colour if it is one of your letters, and marked if someone else has it, so a glance shows
 * what the lobby has between you.
 */
@Composable
private fun Keypad(room: Room, onType: (Char) -> Unit, onBackspace: () -> Unit) {
    val mine = LetterMask.of(room.letters)
    val anyone = room.everyone
    val colour = room.me?.let { PLAYER_COLOURS[it - 1] } ?: ACCENT
    val full = room.letters.length >= Rules.MAX_LETTERS
    val used = room.used
    val marked = if (room.mode == GameMode.TIC_TAC_TOE) TicTacToe.LETTERS else 0
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // Every row adds up to ten key-widths, so all the letter keys are the same size.
        KeyRow {
            for (c in "QWERTYUIOP") LetterKey(c, mine, anyone, used, marked, colour, full, onType)
        }
        KeyRow {
            Spacer(Modifier.weight(0.5f))
            for (c in "ASDFGHJKL") LetterKey(c, mine, anyone, used, marked, colour, full, onType)
            Spacer(Modifier.weight(0.5f))
        }
        KeyRow {
            Spacer(Modifier.weight(1.5f))
            for (c in "ZXCVBNM") LetterKey(c, mine, anyone, used, marked, colour, full, onType)
            Key("⌫", KEY_DARK, TEXT, enabled = room.letters.isNotEmpty(), weight = 1.5f, onPress = onBackspace)
        }
    }
}

@Composable
internal fun KeyRow(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp), content = content)
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.LetterKey(
    c: Char,
    mine: Int,
    anyone: Int,
    used: Int,
    /** Tic-Tac-Toe: the letters every word needs one of, outlined so they are found fast. */
    marked: Int,
    colour: Color,
    full: Boolean,
    onType: (Char) -> Unit,
) {
    // A letter a saved word has used is out of play for the round, whoever has it: still
    // typeable, since it may well be on the wall, but drawn as spent.
    val isUsed = LetterMask.contains(used, c)
    val isMine = !isUsed && LetterMask.contains(mine, c)
    val isTheirs = !isUsed && !isMine && LetterMask.contains(anyone, c)
    Key(
        label = "$c",
        background = when {
            isUsed -> KEY_USED
            isMine -> colour
            isTheirs -> KEY_THEIRS
            else -> KEY
        },
        textColour = when {
            isUsed -> TEXT_FAINT
            isMine -> INK
            else -> TEXT
        },
        enabled = !full,
        weight = 1f,
        struck = isUsed,
        outlined = LetterMask.contains(marked, c),
        onPress = { onType(c) },
    )
}

/**
 * Fires on touch-down, with a tick, and darkens while held. [badge], when there is one, sits
 * small in the top corner -- Jumble's count of a letter typed more than once.
 */
@Composable
internal fun androidx.compose.foundation.layout.RowScope.Key(
    label: String,
    background: Color,
    textColour: Color,
    enabled: Boolean,
    weight: Float,
    struck: Boolean = false,
    badge: String? = null,
    outlined: Boolean = false,
    onPress: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val press by rememberUpdatedState(onPress)
    var held by remember { mutableStateOf(false) }
    Box(
        Modifier
            .weight(weight)
            .height(52.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .background(if (held) background.copy(alpha = 0.6f) else background, RoundedCornerShape(8.dp))
            .then(if (outlined) Modifier.border(2.dp, ACCENT, RoundedCornerShape(8.dp)) else Modifier)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(
                    onPress = {
                        press()
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        held = true
                        tryAwaitRelease()
                        held = false
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = textColour,
            fontWeight = FontWeight.Bold,
            fontSize = 20.sp,
            textDecoration = if (struck) TextDecoration.LineThrough else null,
        )
        if (badge != null) {
            Text(
                badge,
                color = textColour,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 4.dp),
            )
        }
    }
}

// --- Shared pieces ---------------------------------------------------------

@Composable
internal fun LinkPill(link: Link) {
    val (colour, text) = when (link) {
        is Link.Online -> {
            val ms = link.rttMillis
            when {
                ms == null -> GREEN to "Online"
                ms < 150 -> GREEN to "$ms ms"
                ms < 400 -> AMBER to "$ms ms"
                else -> RED to "$ms ms"
            }
        }
        Link.Connecting -> AMBER to "Connecting"
        is Link.Offline -> RED to "Reconnecting"
        Link.Idle -> TEXT_FAINT to "Offline"
    }
    Row(
        Modifier
            .background(CARD, RoundedCornerShape(12.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).background(colour, CircleShape))
        Spacer(Modifier.width(6.dp))
        Text(text, color = TEXT, fontSize = 12.sp)
    }
}

@Composable
internal fun BigButton(text: String, colour: Color, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(60.dp)
            .alpha(if (enabled) 1f else 0.6f)
            .background(colour, RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = INK, fontWeight = FontWeight.Bold, fontSize = 18.sp)
    }
}

/** A line across the top that clears itself. */
@Composable
internal fun NoticeBanner(notice: Notice?, onDismiss: (Long) -> Unit, modifier: Modifier) {
    LaunchedEffect(notice?.id) {
        val id = notice?.id ?: return@LaunchedEffect
        delay(4_000)
        onDismiss(id)
    }
    AnimatedVisibility(
        visible = notice != null,
        enter = fadeIn() + slideInVertically { -it },
        exit = fadeOut(),
        modifier = modifier,
    ) {
        Box(
            Modifier
                .padding(12.dp)
                .fillMaxWidth()
                .background(Color(0xFF2A2F36), RoundedCornerShape(12.dp))
                .clickable { notice?.let { onDismiss(it.id) } }
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Text(notice?.text.orEmpty(), color = Color.White, fontSize = 14.sp)
        }
    }
}

/**
 * The one place the phone's own keyboard appears: an address is a word, and typed once.
 * Autocorrect is still off, since "duckdns" is not in anyone's dictionary. Jumble asks the
 * same server, and sets it here too.
 */
@Composable
internal fun ServerDialog(server: String?, onSetServer: (String) -> String?, onDone: () -> Unit) {
    var text by remember { mutableStateOf(server?.let { ServerAddress.describe(it) } ?: "") }
    var problem by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Spellinator server") },
        text = {
            Column {
                Text(
                    "The address of the lobby server, e.g. spell.example.org. Leave it empty for " +
                        "the one built into the app.",
                    fontSize = 14.sp,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        problem = null
                    },
                    singleLine = true,
                    isError = problem != null,
                    supportingText = problem?.let { { Text(it) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                problem = onSetServer(text)
                if (problem == null) onDone()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } },
    )
}

private val BACKGROUND = Color(0xFF0B0E11)
private val CARD = Color(0xFF151A20)
private val KEY = Color(0xFF1F2730)
private val KEY_DARK = Color(0xFF2A333D)
/** A letter someone else has: lifted off the plain keys, but nowhere near a player colour. */
private val KEY_THEIRS = Color(0xFF3A4654)
/** One and Done 2.0: a letter a saved word has used, sunk below the plain keys. */
private val KEY_USED = Color(0xFF12161B)
private val INK = Color(0xFF06121F)
private val TEXT = Color(0xFFDDE5EC)
private val TEXT_DIM = Color(0xFF9AA6B2)
private val TEXT_FAINT = Color(0xFF6F7B87)
internal val SPELL_ACCENT = Color(0xFF2ED3C6)
private val ACCENT = SPELL_ACCENT
private val GREEN = Color(0xFF33DD77)
private val AMBER = Color(0xFFFFC53D)
private val RED = Color(0xFFFF5C5C)
