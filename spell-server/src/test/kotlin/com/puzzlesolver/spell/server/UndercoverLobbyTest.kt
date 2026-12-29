package com.puzzlesolver.spell.server

import com.puzzlesolver.spell.ClientMessage
import com.puzzlesolver.spell.ErrorCode
import com.puzzlesolver.spell.Game
import com.puzzlesolver.spell.GameMode
import com.puzzlesolver.spell.Lexicon
import com.puzzlesolver.spell.Protocol
import com.puzzlesolver.spell.ServerMessage
import com.puzzlesolver.spell.UndercoverResult
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An Undercover lobby: the host's scan and its answer, which everyone else only watches. */
class UndercoverLobbyTest {

    private class FakePeer : Peer {
        val received = mutableListOf<ServerMessage>()
        override fun send(text: String) {
            received += Protocol.decodeServer(text)
        }
        override fun close(code: Short, reason: String) = Unit
        fun state(): ServerMessage.State = received.filterIsInstance<ServerMessage.State>().last()
        fun lobbies(): List<String> = received.filterIsInstance<ServerMessage.Lobbies>().last().lobbies.map { it.id }
    }

    private val lobbies = LobbyManager(Lexicon.of("TOP"), ServerConfig(graceMillis = 60_000), clock = { 1_000_000L })

    private fun FakePeer.say(m: ClientMessage) = lobbies.onMessage(this, m)

    private val answer = UndercoverResult("RGB..RG..BRG", listOf(5, 6), listOf(listOf(0, 1), listOf(10, 11)))

    private fun room(): Pair<FakePeer, FakePeer> {
        val p1 = FakePeer().apply { say(ClientMessage.Host(GameMode.UNDERCOVER)) }
        val p2 = FakePeer().apply { say(ClientMessage.Join(p1.state().lobby)) }
        return p1 to p2
    }

    @Test
    fun `undercover lobbies are listed only to phones browsing for them`() {
        val link = FakePeer().apply { say(ClientMessage.Browse(Game.LINK)) }
        val undercover = FakePeer().apply { say(ClientMessage.Browse(Game.UNDERCOVER)) }
        val (p1, _) = room()
        assertEquals(listOf(p1.state().lobby), undercover.lobbies())
        assertTrue(link.received.filterIsInstance<ServerMessage.Lobbies>().all { it.lobbies.isEmpty() })
        assertEquals(GameMode.UNDERCOVER, p1.state().mode)
        assertNull(p1.state().undercover)
    }

    @Test
    fun `only the host sends the answer, and a new round clears it for everyone`() {
        val (p1, p2) = room()
        p2.say(ClientMessage.SetUndercover(1, answer))
        assertEquals(ErrorCode.NOT_HOST, (p2.received.last() as ServerMessage.Error).code)
        p1.say(ClientMessage.SetUndercover(1, answer))
        assertEquals(answer, p2.state().undercover)
        p1.say(ClientMessage.SetUndercover(2, null))
        assertNull(p2.state().undercover)
    }

    @Test
    fun `the answer outlives the host who scanned it`() {
        val (p1, p2) = room()
        p1.say(ClientMessage.SetUndercover(1, answer))
        p1.say(ClientMessage.Leave)
        assertEquals(2, p2.state().host)
        assertEquals(answer, p2.state().undercover)
        p2.say(ClientMessage.SetUndercover(1, null))
        assertNull(p2.state().undercover, "and the next host starts the next round")
    }

    @Test
    fun `an answer is refused in any other lobby`() {
        val p = FakePeer().apply { say(ClientMessage.Host(GameMode.LINK)) }
        p.say(ClientMessage.SetUndercover(1, answer))
        assertEquals(ErrorCode.BAD_REQUEST, (p.received.last() as ServerMessage.Error).code)
    }
}
