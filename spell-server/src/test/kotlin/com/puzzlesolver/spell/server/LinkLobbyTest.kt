package com.puzzlesolver.spell.server

import com.puzzlesolver.spell.ClientMessage
import com.puzzlesolver.spell.ErrorCode
import com.puzzlesolver.spell.Game
import com.puzzlesolver.spell.GameMode
import com.puzzlesolver.spell.Lexicon
import com.puzzlesolver.spell.LinkPlan
import com.puzzlesolver.spell.LinkTurn
import com.puzzlesolver.spell.Protocol
import com.puzzlesolver.spell.ServerMessage
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A Link lobby: the host's scan of the wall, the host's plan for whoever is seated, and the
 * host stepping through it -- everyone else only watches.
 */
class LinkLobbyTest {

    private class FakePeer : Peer {
        val received = mutableListOf<ServerMessage>()
        override fun send(text: String) {
            received += Protocol.decodeServer(text)
        }
        override fun close(code: Short, reason: String) = Unit
        fun state(): ServerMessage.State = received.filterIsInstance<ServerMessage.State>().last()
        fun lobbies(): List<String> = received.filterIsInstance<ServerMessage.Lobbies>().last().lobbies.map { it.id }
        fun lastError(): String? = (received.lastOrNull() as? ServerMessage.Error)?.code
    }

    private val lobbies = LobbyManager(Lexicon.of("TOP"), ServerConfig(graceMillis = 60_000), clock = { 1_000_000L })

    private fun FakePeer.say(m: ClientMessage) = lobbies.onMessage(this, m)

    /** Two panels, one pair. */
    private val wall = listOf("RGB.RGB", "RGB.RGB", "RGB.RGB").joinToString("/")

    private fun room(): Pair<FakePeer, FakePeer> {
        val p1 = FakePeer().apply { say(ClientMessage.Host(GameMode.LINK)) }
        val p2 = FakePeer().apply { say(ClientMessage.Join(p1.state().lobby)) }
        return p1 to p2
    }

    private fun plan(rev: Long, by: Int = 2) = LinkPlan(rev, listOf(1, 2), listOf(LinkTurn(0, 1, by)), "test")

    @Test
    fun `link lobbies are listed only to phones browsing for them`() {
        val words = FakePeer().apply { say(ClientMessage.Browse()) }
        val walls = FakePeer().apply { say(ClientMessage.Browse(Game.LINK)) }
        val mines = FakePeer().apply { say(ClientMessage.Browse(Game.MINES)) }
        val (p1, _) = room()
        assertEquals(listOf(p1.state().lobby), walls.lobbies())
        assertTrue(words.received.filterIsInstance<ServerMessage.Lobbies>().all { it.lobbies.isEmpty() })
        assertTrue(mines.received.filterIsInstance<ServerMessage.Lobbies>().all { it.lobbies.isEmpty() })
        assertEquals(GameMode.LINK, p1.state().mode)
        assertNull(p1.state().linkBoard)
    }

    @Test
    fun `only the host sends the board, plans and steps`() {
        val (p1, p2) = room()
        p2.say(ClientMessage.SetLinkBoard(1, wall))
        assertEquals(ErrorCode.NOT_HOST, p2.lastError())
        p1.say(ClientMessage.SetLinkBoard(1, wall))
        assertEquals(wall, p2.state().linkBoard)
        val rev = p2.state().linkRev
        p2.say(ClientMessage.SetLinkPlan(2, plan(rev)))
        assertEquals(ErrorCode.NOT_HOST, p2.lastError())
        p1.say(ClientMessage.SetLinkPlan(2, plan(rev)))
        assertEquals(plan(rev), p2.state().linkPlan)
        p2.say(ClientMessage.SetLinkStep(3, 1))
        assertEquals(ErrorCode.NOT_HOST, p2.lastError())
        p1.say(ClientMessage.SetLinkStep(3, 1))
        assertEquals(1, p2.state().linkStep)
    }

    @Test
    fun `a plan for a board since changed is dropped, and a new board starts over`() {
        val (p1, p2) = room()
        p1.say(ClientMessage.SetLinkBoard(1, wall))
        val rev = p1.state().linkRev
        p1.say(ClientMessage.SetLinkPlan(2, plan(rev)))
        p1.say(ClientMessage.SetLinkStep(3, 1))
        val corrected = wall.replaceFirst('R', 'P')
        p1.say(ClientMessage.SetLinkBoard(4, corrected))
        assertNull(p2.state().linkPlan, "the plan was for the board before the correction")
        assertEquals(0, p2.state().linkStep)
        p1.say(ClientMessage.SetLinkPlan(5, plan(rev)))
        assertNull(p2.state().linkPlan, "and one planned for it still is")
        p1.say(ClientMessage.SetLinkPlan(6, plan(p1.state().linkRev)))
        assertEquals(p1.state().linkRev, p2.state().linkPlan?.rev)
        p1.say(ClientMessage.SetLinkBoard(7, null))
        assertNull(p2.state().linkBoard)
        assertNull(p2.state().linkPlan)
    }

    @Test
    fun `a new plan for the same board replaces the last, and starts again only if it differs`() {
        val (p1, p2) = room()
        p1.say(ClientMessage.SetLinkBoard(1, wall))
        val rev = p1.state().linkRev
        p1.say(ClientMessage.SetLinkPlan(2, plan(rev)))
        p1.say(ClientMessage.SetLinkStep(3, 1))
        p1.say(ClientMessage.SetLinkPlan(4, plan(rev)))
        assertEquals(1, p2.state().linkStep, "the same plan again keeps the place")
        p1.say(ClientMessage.SetLinkPlan(5, plan(rev, by = 1).copy(players = listOf(1))))
        assertEquals(listOf(1), p2.state().linkPlan?.players)
        assertEquals(0, p2.state().linkStep, "a different plan starts from the first pair")
    }

    @Test
    fun `the step stays within the plan`() {
        val (p1, p2) = room()
        p1.say(ClientMessage.SetLinkStep(1, 3))
        assertEquals(0, p2.state().linkStep, "no plan, nowhere to step")
        p1.say(ClientMessage.SetLinkBoard(2, wall))
        p1.say(ClientMessage.SetLinkPlan(3, plan(p1.state().linkRev)))
        p1.say(ClientMessage.SetLinkStep(4, 9))
        assertEquals(1, p2.state().linkStep, "one turn: done is step 1")
    }

    @Test
    fun `the next host steps on when the host leaves`() {
        val (p1, p2) = room()
        p1.say(ClientMessage.SetLinkBoard(1, wall))
        p1.say(ClientMessage.SetLinkPlan(2, plan(p1.state().linkRev)))
        p1.say(ClientMessage.Leave)
        assertEquals(2, p2.state().host)
        p2.say(ClientMessage.SetLinkStep(1, 1))
        assertEquals(1, p2.state().linkStep)
        assertEquals(wall, p2.state().linkBoard, "the board stays with the lobby")
    }
}
