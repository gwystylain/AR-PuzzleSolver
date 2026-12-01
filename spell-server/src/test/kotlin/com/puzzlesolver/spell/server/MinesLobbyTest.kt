package com.puzzlesolver.spell.server

import com.puzzlesolver.spell.ClientMessage
import com.puzzlesolver.spell.ErrorCode
import com.puzzlesolver.spell.Game
import com.puzzlesolver.spell.GameMode
import com.puzzlesolver.spell.Lexicon
import com.puzzlesolver.spell.MinesBoard
import com.puzzlesolver.spell.MinesPlan
import com.puzzlesolver.spell.Protocol
import com.puzzlesolver.spell.ServerMessage
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A Mines lobby: the host's scan of the wall, corrected by anyone, a budget set by anyone,
 * and the host's plan -- kept only while it answers the board and budget as they stand.
 */
class MinesLobbyTest {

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

    /** Seven rows of four: the green, a white, a blue and a red, and room to put mines. */
    private val wall = listOf("....", "....", "GWB.", "....", "...R", "....", "....").joinToString("/")

    /** P1 hosts a Mines lobby, P2 joins. */
    private fun room(): Pair<FakePeer, FakePeer> {
        val p1 = FakePeer().apply { say(ClientMessage.Host(GameMode.MINES)) }
        val p2 = FakePeer().apply { say(ClientMessage.Join(p1.state().lobby)) }
        return p1 to p2
    }

    @Test
    fun `mines lobbies are listed only to phones browsing for them`() {
        val words = FakePeer().apply { say(ClientMessage.Browse()) }
        val walls = FakePeer().apply { say(ClientMessage.Browse(Game.MINES)) }
        val (p1, _) = room()
        assertEquals(listOf(p1.state().lobby), walls.lobbies())
        assertTrue(words.received.filterIsInstance<ServerMessage.Lobbies>().all { it.lobbies.isEmpty() })
        assertEquals(GameMode.MINES, p1.state().mode)
        assertNull(p1.state().minesBoard)
        assertNull(p1.state().budget)
    }

    @Test
    fun `only the host sends the scan, and everyone sees it`() {
        val (p1, p2) = room()
        p2.say(ClientMessage.SetMinesBoard(1, wall))
        assertEquals(ErrorCode.NOT_HOST, p2.lastError())
        assertNull(p1.state().minesBoard)
        p1.say(ClientMessage.SetMinesBoard(1, wall))
        assertEquals(wall, p2.state().minesBoard)
    }

    @Test
    fun `anyone corrects a button but the green, and anyone sets the budget`() {
        val (p1, p2) = room()
        p1.say(ClientMessage.SetMinesBoard(1, wall))
        p2.say(ClientMessage.SetMinesCell(1, 1, 2, "B"))
        assertEquals('B', MinesBoard.at(p1.state().minesBoard!!, 1, 2))
        p2.say(ClientMessage.SetMinesCell(2, 0, 2, "W"))
        assertEquals('G', MinesBoard.at(p1.state().minesBoard!!, 0, 2), "the green is left alone")
        p1.say(ClientMessage.SetBudget(2, 5))
        assertEquals(5, p2.state().budget)
        p2.say(ClientMessage.SetBudget(3, 4))
        assertEquals(4, p1.state().budget)
    }

    @Test
    fun `a magenta correction is refused, as is a budget of nothing`() {
        val (p1, _) = room()
        p1.say(ClientMessage.SetMinesBoard(1, wall))
        val refused = ClientMessage.SetMinesCell(2, 1, 2, "X")
        assertNotNull(refused.problem())
        assertNotNull(ClientMessage.SetBudget(3, 0).problem())
    }

    @Test
    fun `a plan is kept only while it answers the board and budget as they stand`() {
        val (p1, p2) = room()
        p1.say(ClientMessage.SetMinesBoard(1, wall))
        p1.say(ClientMessage.SetBudget(2, 3))
        val rev = p1.state().minesRev
        val plan = MinesPlan(rev, listOf(listOf(4)), "1 mine in 1 detonation")
        p1.say(ClientMessage.SetMinesPlan(3, plan))
        assertEquals(plan, p2.state().minesPlan)

        // A correction makes it out of date: gone, for everyone.
        p2.say(ClientMessage.SetMinesCell(1, 3, 2, "W"))
        assertNull(p1.state().minesPlan)
        assertTrue(p1.state().minesRev > rev)

        // And a plan for the old board, arriving late, is not taken.
        p1.say(ClientMessage.SetMinesPlan(4, plan))
        assertNull(p2.state().minesPlan)

        // Only the host plans.
        p2.say(ClientMessage.SetMinesPlan(2, plan.copy(rev = p2.state().minesRev)))
        assertEquals(ErrorCode.NOT_HOST, p2.lastError())
    }

    @Test
    fun `the first plan for a board and budget stands - a second never replaces it`() {
        val (p1, p2) = room()
        p1.say(ClientMessage.SetMinesBoard(1, wall))
        p2.say(ClientMessage.SetBudget(1, 3))
        val rev = p1.state().minesRev
        val first = MinesPlan(rev, listOf(listOf(4)), "1 mine in 1 detonation")
        p1.say(ClientMessage.SetMinesPlan(2, first))
        p1.say(ClientMessage.SetMinesPlan(3, MinesPlan(rev, listOf(listOf(5), listOf(6)), "2 mines in 2 detonations")))
        assertEquals(first, p2.state().minesPlan)
        assertEquals(3, p1.state().players.first { it.id == 1 }.ack, "taken in, though not kept")

        // A change of board or budget is a new revision, and its plan is taken.
        p2.say(ClientMessage.SetBudget(2, 4))
        val next = MinesPlan(p1.state().minesRev, listOf(listOf(4), listOf(5)), "2 mines in 2 detonations")
        p1.say(ClientMessage.SetMinesPlan(4, next))
        assertEquals(next, p2.state().minesPlan)
    }

    @Test
    fun `a new round clears the board, the budget and the plan`() {
        val (p1, p2) = room()
        p1.say(ClientMessage.SetMinesBoard(1, wall))
        p2.say(ClientMessage.SetBudget(1, 6))
        p1.say(ClientMessage.SetMinesPlan(2, MinesPlan(p1.state().minesRev, listOf(listOf(4)))))
        p1.say(ClientMessage.SetMinesBoard(3, null))
        val st = p2.state()
        assertNull(st.minesBoard)
        assertNull(st.budget)
        assertNull(st.minesPlan)
    }
}
