package com.puzzlesolver.spell.server

import com.puzzlesolver.spell.ClientMessage
import com.puzzlesolver.spell.ErrorCode
import com.puzzlesolver.spell.Game
import com.puzzlesolver.spell.GameMode
import com.puzzlesolver.spell.InsideOutBoard
import com.puzzlesolver.spell.Lexicon
import com.puzzlesolver.spell.Protocol
import com.puzzlesolver.spell.ServerMessage
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An Inside Out lobby: the host says how many play, anyone sets any display's bands, and each
 * player says which colour is theirs.
 */
class InsideOutLobbyTest {

    private class FakePeer : Peer {
        val received = mutableListOf<ServerMessage>()
        override fun send(text: String) {
            received += Protocol.decodeServer(text)
        }
        override fun close(code: Short, reason: String) = Unit
        fun state(): ServerMessage.State = received.filterIsInstance<ServerMessage.State>().last()
        fun lobbies(): List<String> = received.filterIsInstance<ServerMessage.Lobbies>().last().lobbies.map { it.id }
        fun lastError(): String? = (received.lastOrNull() as? ServerMessage.Error)?.code
        fun colourOf(player: Int): String? = state().players.first { it.id == player }.colour
    }

    private val lobbies = LobbyManager(Lexicon.of("TOP"), ServerConfig(graceMillis = 60_000), clock = { 1_000_000L })

    private fun FakePeer.say(m: ClientMessage) = lobbies.onMessage(this, m)

    private fun room(): Pair<FakePeer, FakePeer> {
        val p1 = FakePeer().apply { say(ClientMessage.Host(GameMode.INSIDE_OUT)) }
        val p2 = FakePeer().apply { say(ClientMessage.Join(p1.state().lobby)) }
        return p1 to p2
    }

    @Test
    fun `inside out lobbies are listed only to phones browsing for them, two players and blank displays to start`() {
        val words = FakePeer().apply { say(ClientMessage.Browse()) }
        val rooms = FakePeer().apply { say(ClientMessage.Browse(Game.INSIDE_OUT)) }
        val (p1, _) = room()
        assertEquals(listOf(p1.state().lobby), rooms.lobbies())
        assertTrue(words.received.filterIsInstance<ServerMessage.Lobbies>().all { it.lobbies.isEmpty() })
        assertEquals(GameMode.INSIDE_OUT, p1.state().mode)
        assertEquals(InsideOutBoard.DEFAULT_PLAYERS, p1.state().ioPlayers)
        assertEquals(List(InsideOutBoard.DISPLAYS) { InsideOutBoard.EMPTY }, p1.state().ioRings)
    }

    @Test
    fun `anyone sets any display, and two at once both stand`() {
        val (p1, p2) = room()
        p2.say(ClientMessage.SetRings(1, 0, "BBO-."))
        p1.say(ClientMessage.SetRings(1, 7, "OOOOO"))
        assertEquals("BBO-.", p1.state().ioRings[0])
        assertEquals("OOOOO", p2.state().ioRings[7])
    }

    @Test
    fun `only the host says how many play, and a colour taken out of play goes with its bands`() {
        val (p1, p2) = room()
        p2.say(ClientMessage.SetInsideOutPlayers(1, 4))
        assertEquals(ErrorCode.NOT_HOST, p2.lastError())
        p1.say(ClientMessage.SetInsideOutPlayers(1, 4))
        assertEquals(4, p2.state().ioPlayers)
        p1.say(ClientMessage.SetRings(2, 3, "BOPGB"))
        p2.say(ClientMessage.SetColour(2, "G"))
        assertEquals("G", p1.colourOf(2))
        p1.say(ClientMessage.SetInsideOutPlayers(3, 3))
        assertEquals("BOP.B", p1.state().ioRings[3])
        assertNull(p1.colourOf(2))
    }

    @Test
    fun `a colour not in play is not taken, from a ring or a player`() {
        val (p1, p2) = room()
        // Two play: blue and orange.
        p2.say(ClientMessage.SetRings(1, 2, "BOGNB"))
        assertEquals("BO..B", p1.state().ioRings[2])
        p2.say(ClientMessage.SetColour(2, "O"))
        p2.say(ClientMessage.SetColour(3, "G"))
        assertEquals("O", p1.colourOf(2))
        p2.say(ClientMessage.SetColour(4, null))
        assertNull(p1.colourOf(2))
    }

    @Test
    fun `the host's reset wipes the displays and keeps the players' colours`() {
        val (p1, p2) = room()
        p2.say(ClientMessage.SetRings(1, 5, "OBOBO"))
        p2.say(ClientMessage.SetColour(2, "B"))
        p2.say(ClientMessage.ResetBoard(3))
        assertEquals(ErrorCode.NOT_HOST, p2.lastError())
        p1.say(ClientMessage.ResetBoard(1))
        assertEquals(List(InsideOutBoard.DISPLAYS) { InsideOutBoard.EMPTY }, p2.state().ioRings)
        assertEquals("B", p1.colourOf(2))
    }

    @Test
    fun `other lobbies have no displays, and send none`() {
        val p1 = FakePeer().apply { say(ClientMessage.Host(GameMode.LINK)) }
        p1.say(ClientMessage.SetRings(1, 0, "BBBBB"))
        assertEquals(ErrorCode.BAD_REQUEST, p1.lastError())
        p1.say(ClientMessage.SetInsideOutPlayers(2, 3))
        assertEquals(ErrorCode.BAD_REQUEST, p1.lastError())
        assertEquals(0, p1.state().ioPlayers)
        assertTrue(p1.state().ioRings.isEmpty())
    }
}
