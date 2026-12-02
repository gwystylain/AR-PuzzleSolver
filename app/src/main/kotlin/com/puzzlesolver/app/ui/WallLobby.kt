package com.puzzlesolver.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.puzzlesolver.spell.LobbySummary
import com.puzzlesolver.spell.Rules
import com.puzzlesolver.spell.client.Link
import com.puzzlesolver.spell.client.Room
import com.puzzlesolver.spell.client.ServerAddress
import com.puzzlesolver.spell.client.SpellState

/*
 * The lobby pieces of the scanned walls, Mines and Link: both are played as a lobby on the
 * Spellinator server, where the host scans and everyone else sees the answer on their own
 * phone. Laid out for a phone held sideways.
 */

/** Not in a lobby: the open lobbies of this game, and a button to host one. */
@Composable
internal fun WallLobbies(
    title: String,
    /** A line on what hosting and joining are for. */
    blurb: String,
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
            Text(title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 22.sp)
            Spacer(Modifier.width(12.dp))
            Text(blurb, color = SUBTLE, fontSize = 13.sp, modifier = Modifier.weight(1f))
            if (server != null) LinkPill(state.link)
        }
        Spacer(Modifier.height(12.dp))
        if (server == null) {
            Text(
                "No server set. $title needs one to put phones in a lobby together: the same one as Spellinator.",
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
                            WallLobbyRow(lobby, enabled = !state.joining) { onJoin(lobby.id) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun WallLobbyRow(lobby: LobbySummary, enabled: Boolean, onJoin: () -> Unit) {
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

/** The lobby in a line: its code, who is in it, the link, and the way out. */
@Composable
internal fun WallLobbyLine(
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
        PlayerChips(room)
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

/** Everyone seated, in their colours: this phone's outlined, the host's marked. */
@Composable
internal fun PlayerChips(room: Room) {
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
}

private val BACKGROUND = Color(0xFF0B0E11)
private val CARD = Color(0xFF151A20)
private val KEY = Color(0xFF1F2730)
private val INK = Color(0xFF06121F)
private val FAINT = Color(0xFF6F7B87)
private val SUBTLE = Color(0xFFB9C4CF)
private val GO = Color(0xFF39FF88)
