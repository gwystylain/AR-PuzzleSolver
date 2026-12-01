package com.puzzlesolver.core

import com.puzzlesolver.core.puzzle.bombs.BombBoard
import com.puzzlesolver.core.puzzle.bombs.BombPlan
import com.puzzlesolver.core.puzzle.bombs.BudgetOutcome
import com.puzzlesolver.core.puzzle.bombs.BudgetPlanner
import com.puzzlesolver.core.puzzle.bombs.Detonation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BudgetPlannerTest {

    private val sim = Detonation()

    /** A wall of 2026-11-30, as the user corrected it: nine mines on the model, six for real. */
    private val wall = BombBoard.parse(
        """
        .......................W..........W..................W.R........
        ................B.W...........................W.................
        G............................W..................................
        ....W....B...W....................W.......W........B...........W
        ..................W....................................R........
        .................W......W...............R......W........W.......
        ...............W............B.........W.........RR..............
        """
    )

    private fun within(board: BombBoard, budget: Int, seconds: Long = 8): BombPlan {
        val outcome = BudgetPlanner().plan(board, budget, System.nanoTime() + seconds * 1_000_000_000L)
        assertTrue("expected a plan within $budget, got $outcome", outcome is BudgetOutcome.Within)
        val plan = (outcome as BudgetOutcome.Within).plan
        assertTrue("${plan.totalMines} mines over a budget of $budget", plan.totalMines <= budget)
        assertClears(board, plan)
        return plan
    }

    /** Fired again with nothing taken from how it was planned, ties broken both ways. */
    private fun assertClears(start: BombBoard, plan: BombPlan) {
        var board = start
        for ((i, round) in plan.rounds.withIndex()) {
            for (m in round.mines) assertTrue("round $i puts a mine on a lit button", board.isPlaceable(m))
            val result = sim.fire(board, round.mines)
            assertTrue("round $i fires onto a red", !result.losesGame)
            val other = sim.fire(board, round.mines, reverse = true)
            assertTrue("round $i depends on a tie", !other.losesGame && other.damage.contentEquals(result.damage))
            board = board.afterDetonation(result.damage, round.mines)
        }
        assertTrue("board not cleared:\n$board", board.isCleared)
    }

    @Test
    fun `one mine clears a ring of eight in one detonation`() {
        val ring = BombBoard.parse(
            """
            WWW
            W.W
            WWW
            """
        )
        val plan = within(ring, budget = 3)
        assertEquals(1, plan.roundCount)
        assertEquals("mines that do nothing are dropped", 1, plan.totalMines)
    }

    @Test
    fun `a tight budget is met, in however many detonations it takes`() {
        val plan = within(wall, budget = 6)
        println("budget 6: ${plan.totalMines} mines in ${plan.roundCount} detonation(s)")
    }

    @Test
    fun `held to a budget, a slow search keeps looking until the time is up`() {
        // Two threads stand in for the phone's six slower ones. With this seed the search
        // once decided, a dozen failed restarts a thread in, that six could not be done,
        // and said "over budget" with half its time left -- on a wall six mines clear. The
        // phone did the same on 2026-12-01, and the plan the team gets is final.
        val outcome = BudgetPlanner(threads = 2, salt = 1003).plan(wall, 6, System.nanoTime() + 15_000_000_000L)
        assertTrue("expected a plan within 6, got $outcome", outcome is BudgetOutcome.Within)
        assertClears(wall, (outcome as BudgetOutcome.Within).plan)
    }

    @Test
    fun `a generous budget is spent on fewer detonations`() {
        val tight = within(wall, budget = 6)
        val generous = within(wall, budget = 12)
        println("budget 12: ${generous.totalMines} mines in ${generous.roundCount} detonation(s)")
        assertTrue(generous.roundCount <= tight.roundCount)
        assertEquals("twelve mines clear this wall in one go", 1, generous.roundCount)
    }

    @Test
    fun `a budget the board cannot be cleared within says so, and shows the cheapest`() {
        val outcome = BudgetPlanner().plan(wall, 2, System.nanoTime() + 4_000_000_000L)
        assertTrue("expected over budget, got $outcome", outcome is BudgetOutcome.Over)
        val over = outcome as BudgetOutcome.Over
        assertTrue(over.cheapest != null && over.cheapest!!.totalMines > 2)
    }
}
