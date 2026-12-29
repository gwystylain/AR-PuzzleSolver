package com.puzzlesolver.app

import com.puzzlesolver.app.insideout.InsideOutCamera
import com.puzzlesolver.app.insideout.InsideOutPlans
import com.puzzlesolver.app.insideout.InsideOutScanner
import com.puzzlesolver.core.puzzle.insideout.InsideOutPlanner
import com.puzzlesolver.core.puzzle.insideout.RingColour
import com.puzzlesolver.spell.InsideOutBoard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The lobby's board as the planner takes it: colours as players, dark bands, and nothing until it is all in. */
class InsideOutPlansTest {

    private val full = listOf("BBBBB", "BOBOB", "OOOOO", "B-O--", "OBOBO", "BBOOB", "-----", "OOBBO")

    @Test
    fun `the displays are named clockwise from the north wall`() {
        assertEquals(listOf("N", "E1", "E2", "S1", "S2", "S3", "W1", "W2"), InsideOutPlans.NAMES)
    }

    @Test
    fun `each colour is its player, in the pool's order, and a dark band is off`() {
        val rings = InsideOutPlans.rings(full, players = 2)!!
        assertEquals(listOf(0, 1, 0, 1, 0), rings[1])
        assertEquals(listOf(0, InsideOutPlanner.OFF, 1, InsideOutPlanner.OFF, InsideOutPlanner.OFF), rings[3])
        val five = InsideOutPlans.rings(listOf("GPNOB") + full.drop(1), players = 5)!!
        assertEquals(listOf(3, 2, 4, 1, 0), five[0])
    }

    @Test
    fun `no plan while a display is not set at all, or a colour is out of play`() {
        assertNull(InsideOutPlans.plan(listOf(InsideOutBoard.EMPTY) + full.drop(1), players = 2))
        assertNull(InsideOutPlans.rings(listOf("BBBBG") + full.drop(1), players = 2))
        assertNull(InsideOutPlans.plan(List(InsideOutBoard.DISPLAYS) { InsideOutBoard.EMPTY }, players = 2))
    }

    @Test
    fun `a band left unset is one the round does not use`() {
        // Some rounds light two of a display's five bands; the rest are left as they are.
        val rings = InsideOutPlans.rings(listOf("BO...") + full.drop(1), players = 2)!!
        assertEquals(listOf(0, 1, InsideOutPlanner.OFF, InsideOutPlanner.OFF, InsideOutPlanner.OFF), rings[0])
        val plan = InsideOutPlans.plan(listOf("BO...") + full.drop(1), players = 2)!!
        assertEquals(listOf(listOf(0)), plan.visits.filter { it.display == 0 && it.colour == 0 }.map { it.rings })
    }

    @Test
    fun `outer bands go before inner ones`() {
        val first = InsideOutPlans.plan(listOf("BO...") + full.drop(1), players = 2)!!.visits.filter { it.display == 0 }
        assertEquals("orange, outside, then blue", listOf(1, 0), first.map { it.colour })
    }

    @Test
    fun `every colour the lobby can spell can be scanned, and spelt back`() {
        assertEquals(InsideOutBoard.COLOURS.toSet(), InsideOutScanner.COLOURS.keys)
        val read = listOf(RingColour.BLUE, RingColour.RED, null, RingColour.BROWN, RingColour.PINK)
        assertEquals("BG.NP", InsideOutScanner.spell(read))
        assertEquals(true, InsideOutBoard.isValidRings(InsideOutScanner.spell(read)))
    }

    @Test
    fun `light is turned down when clipped, up when dim, and left alone when right`() {
        assertEquals(1.0, InsideOutCamera.lightFactor(195f), 0.0)
        assertEquals(true, InsideOutCamera.lightFactor(255f) < 1)
        assertEquals(true, InsideOutCamera.lightFactor(235f) < 1)
        assertEquals(true, InsideOutCamera.lightFactor(60f) > 2)
    }

    @Test
    fun `every display has a place in words`() {
        assertEquals(InsideOutBoard.DISPLAYS, InsideOutPlans.WHERE.size)
        assertEquals("South wall, middle", InsideOutPlans.WHERE[InsideOutPlans.NAMES.indexOf("S2")])
    }

    @Test
    fun `a full board is planned, every lit band once`() {
        val plan = InsideOutPlans.plan(full, players = 2)
        assertNotNull(plan)
        plan!!
        val lit = full.sumOf { d -> d.count { it != InsideOutBoard.OFF } }
        assertEquals(lit, plan.visits.sumOf { it.hits })
    }
}
