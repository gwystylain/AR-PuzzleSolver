package com.puzzlesolver.core

import com.puzzlesolver.core.puzzle.undercover.UndercoverSolver
import com.puzzlesolver.core.puzzle.undercover.UndercoverSolver.Fit
import com.puzzlesolver.core.puzzle.undercover.UndercoverWall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is a board, what is the shape, and where the shape is in the boards. */
class UndercoverSolverTest {

    /** Two boards a side of the shape, an L of red, yellow, green and blue, which board 3 hides. */
    private fun wall(shape: List<String> = listOf("R..", "YGB"), hidden: List<String> = listOf("RPP", "YGB")) = UndercoverWall.parse(
        listOf(
            "PPGPP.GGPGG.......PGPGG.PPGPG",
            "GPPGP.PGGPG..${shape[0]}..PG${hidden[0]}.GPPGP",
            "PGPPG.GPPGP..${shape[1]}..GP${hidden[1]}.PGGPP",
            "GGPGP.PGPGG.......PPGGP.GPGPG",
        ).joinToString("/"),
    )

    @Test
    fun `the shape is the small thing between the boards`() {
        val w = wall()
        assertEquals(4, w.boards.size)
        assertEquals(13..15, w.shapeSection!!.first..w.shapeSection!!.last)
        assertEquals(4, w.shape.size)
        assertEquals("the wall reads back as written", w.describe(), UndercoverWall.parse(w.describe()).describe())
    }

    @Test
    fun `it is found where every button is the same`() {
        val w = wall()
        val a = UndercoverSolver.solve(w)!!
        assertEquals(Fit.EXACT, a.fit)
        assertEquals(1, a.finds.size)
        assertEquals(listOf(1 to 20, 2 to 20, 2 to 21, 2 to 22), a.finds[0].map { it / w.cols to it % w.cols })
        assertEquals("button for button", a.shape.map { w.cells[it] }, a.finds[0].map { w.cells[it] })
    }

    @Test
    fun `turned is looked for only when it is nowhere the right way up`() {
        // The same L a half turn round: B G Y over the last one's R.
        val w = wall(hidden = listOf("BGY", "PPR"))
        val a = UndercoverSolver.solve(w)!!
        assertEquals(Fit.TURNED, a.fit)
        assertEquals(1, a.finds.size)
        assertEquals("button for button", a.shape.map { w.cells[it] }, a.finds[0].map { w.cells[it] })
    }

    @Test
    fun `one button misread is offered as a near miss, and nothing like it as nothing`() {
        val near = UndercoverSolver.solve(wall(hidden = listOf("RPP", "YGP")))!!
        assertEquals(Fit.NEAR, near.fit)
        assertEquals(1, near.differences)
        assertNull(UndercoverSolver.solve(wall(hidden = listOf("GPG", "PGP"))))
    }

    @Test
    fun `every exact place is given when chance has made two`() {
        val twice = wall().describe().trim().lines().toMutableList()
        twice[1] = twice[1].replaceRange(0, 3, "RPP")
        twice[2] = twice[2].replaceRange(0, 3, "YGB")
        val a = UndercoverSolver.solve(UndercoverWall.parse(twice.joinToString("/")))!!
        assertEquals(Fit.EXACT, a.fit)
        assertEquals(2, a.finds.size)
    }

    @Test
    fun `no shape until there is a board on both sides of it`() {
        val rows = wall().describe().trim().lines()
        val left = UndercoverWall.parse(rows.joinToString("/") { it.substring(0, 17) })
        assertNull("it may be the edge of a board coming into view", left.shapeSection)
        assertNull(UndercoverSolver.solve(left))
        val more = UndercoverWall.parse(rows.joinToString("/") { it.substring(0, 23) })
        assertNotNull(more.shapeSection)
        assertTrue(UndercoverSolver.solve(more)!!.fit == Fit.EXACT)
    }

    @Test
    fun `the wall in the doc is found once, in its second board`() {
        val w = UndercoverWall.parse("RYGBP..RY..GRYBP/PGBYR..G...YGPRB/GBRPY......BPGYR")
        val a = UndercoverSolver.solve(w)!!
        assertEquals(2, w.boards.size)
        assertEquals(Fit.EXACT to 1, a.fit to a.total)
        assertTrue(a.finds[0].all { it % w.cols in w.boards[1] })
    }
}
