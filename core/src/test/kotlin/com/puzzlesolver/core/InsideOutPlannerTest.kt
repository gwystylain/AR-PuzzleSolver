package com.puzzlesolver.core

import com.puzzlesolver.core.puzzle.insideout.InsideOutPlan
import com.puzzlesolver.core.puzzle.insideout.InsideOutPlanner
import com.puzzlesolver.core.puzzle.insideout.InsideOutPlanner.Companion.OFF
import com.puzzlesolver.core.puzzle.insideout.InsideOutRoom
import com.puzzlesolver.core.puzzle.insideout.InsideOutTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Inside Out's plans: the user's own example, every plan against every order of hits on small
 * rooms, the rules kept on full ones, and how long the room's own size takes to plan.
 */
class InsideOutPlannerTest {

    private val blue = 0
    private val green = 1

    @Test
    fun `the user's example - blue opens the shared display, green waits on it last`() {
        // Three displays in a row, a hit a second, a second's walk between neighbours.
        // Display 1 blue/blue, 2 blue outside green, 3 green/green. Bands are listed inner first.
        val walk = arrayOf(intArrayOf(0, 10, 20), intArrayOf(10, 0, 10), intArrayOf(20, 10, 0))
        val plan = InsideOutPlanner(walk, hit = 10).plan(
            listOf(listOf(blue, blue), listOf(green, blue), listOf(green, green)),
            colours = 2,
        )
        // "blue player hits ring 2 then double hits ring one, green player double hits ring 3
        // then hits ring two."
        assertEquals(listOf(1 to 1, 0 to 2), plan.path(blue).map { it.display to it.hits })
        assertEquals(listOf(2 to 2, 1 to 1), plan.path(green).map { it.display to it.hits })
        assertEquals(blue, plan.path(green)[1].after)
        assertEquals(40, plan.finish)
        assertTrue(plan.optimal)
        assertRulesKept(plan, listOf(listOf(blue, blue), listOf(green, blue), listOf(green, green)), walk, 10)
    }

    @Test
    fun `no order of single hits is quicker, nor as quick with less walking`() {
        val random = Random(7)
        repeat(150) { trial ->
            val displays = 2 + trial % 3
            val colours = 2 + trial % 2
            val rings = List(displays) { List(1 + random.nextInt(3)) { random.nextInt(colours) } }
            val walk = walks(random, displays)
            val hit = 5 + random.nextInt(15)
            val plan = InsideOutPlanner(walk, hit).plan(rings, colours)
            assertTrue(plan.optimal)
            assertRulesKept(plan, rings, walk, hit)
            val best = bruteForce(rings, colours, walk, hit)
            assertEquals("trial $trial: $rings", best, plan.finish to plan.walking)
        }
    }

    @Test
    fun `a dark band is skipped, and joins the bands either side of it`() {
        val walk = arrayOf(intArrayOf(0, 10), intArrayOf(10, 0))
        val rings = listOf(listOf(green, blue, OFF, blue), listOf(green, OFF, OFF, OFF, OFF))
        val plan = InsideOutPlanner(walk, hit = 10).plan(rings, colours = 2)
        assertEquals(listOf(0 to listOf(3, 1)), plan.path(blue).map { it.display to it.rings })
        assertEquals(listOf(1 to listOf(0), 0 to listOf(0)), plan.path(green).map { it.display to it.rings })
        assertRulesKept(plan, rings, walk, 10)
    }

    @Test
    fun `an empty room, and a colour with nothing to hit`() {
        val planner = InsideOutPlanner(InsideOutTiming())
        val empty = planner.plan(List(InsideOutRoom.DISPLAYS) { emptyList() }, colours = 3)
        assertEquals(0, empty.finish)
        assertTrue(empty.visits.isEmpty())
        val one = planner.plan(List(InsideOutRoom.DISPLAYS) { listOf(blue) }, colours = 3)
        assertTrue(one.path(green).isEmpty())
        assertEquals(0, one.done(green))
    }

    @Test
    fun `full rooms keep the rules, and plan within the budget`() {
        val timing = InsideOutTiming()
        val walk = timing.walks()
        val planner = InsideOutPlanner(walk, timing.hit)
        val random = Random(2026_12_07)
        for (colours in 2..5) {
            var optimal = 0
            var slowest = 0L
            var mostNodes = 0L
            val rounds = 5
            repeat(rounds) {
                val rings = room(random, colours)
                val t0 = System.nanoTime()
                val plan = planner.plan(rings, colours)
                slowest = max(slowest, (System.nanoTime() - t0) / 1_000_000)
                mostNodes = max(mostNodes, plan.nodes)
                if (plan.optimal) optimal++
                assertRulesKept(plan, rings, walk, timing.hit)
            }
            println("inside out: $colours colours, $optimal/$rounds optimal, slowest $slowest ms, most nodes $mostNodes")
        }
    }

    @Test
    fun `the same rings always give the same plan`() {
        // Every phone in the lobby plans for itself, so they must agree.
        val rings = room(Random(3), 4)
        val a = InsideOutPlanner(InsideOutTiming()).plan(rings, 4)
        val b = InsideOutPlanner(InsideOutTiming()).plan(rings, 4)
        assertEquals(a.visits, b.visits)
        assertEquals(a.finish to a.walking, b.finish to b.walking)
    }

    @Test
    fun `the room's walks - neighbours near, across far, and the same both ways`() {
        val walk = InsideOutTiming().walks()
        assertEquals(InsideOutRoom.DISPLAYS, walk.size)
        for (a in walk.indices) for (b in walk.indices) assertEquals(walk[a][b], walk[b][a])
        // 2 and 3 share the east wall; 3 and 7 face each other across the room.
        assertTrue(walk[1][2] < walk[2][6])
        // 8 is beside 1, round the north-west corner.
        assertTrue(walk[7][0] < walk[7][3])
    }

    // --- Helpers -----------------------------------------------------------

    /** A full room: every band lit, each a random player's colour, every player with at least one. */
    private fun room(random: Random, colours: Int): List<List<Int>> {
        while (true) {
            val rings = List(InsideOutRoom.DISPLAYS) { List(InsideOutRoom.RINGS) { random.nextInt(colours) } }
            if (rings.flatten().toSet().size == colours) return rings
        }
    }

    /** Walks between displays at random places in a room ten seconds across. */
    private fun walks(random: Random, displays: Int): Array<IntArray> {
        val xs = DoubleArray(displays) { random.nextDouble() * 100 }
        val ys = DoubleArray(displays) { random.nextDouble() * 100 }
        return Array(displays) { a -> IntArray(displays) { b -> hypot(xs[a] - xs[b], ys[a] - ys[b]).roundToInt() } }
    }

    /**
     * The quickest round, and its least walking, over every order the single hits can be made
     * in -- one band at a time, never two of a colour together unless that is quicker -- each
     * hit as early as its player and its band allow. Rounding a walk can break the triangle
     * inequality by a tenth, so this is a check of the model, not of a shortcut.
     */
    private fun bruteForce(rings: List<List<Int>>, colours: Int, walk: Array<IntArray>, hit: Int): Pair<Int, Int> {
        val displays = rings.size
        val next = IntArray(displays)
        val avail = IntArray(displays)
        val pos = IntArray(colours) { -1 }
        val free = IntArray(colours)
        var best = Int.MAX_VALUE to Int.MAX_VALUE
        val total = rings.sumOf { it.size }

        fun go(done: Int, end: Int, walked: Int) {
            if (done == total) {
                if (end < best.first || (end == best.first && walked < best.second)) best = end to walked
                return
            }
            for (d in 0 until displays) {
                if (next[d] == rings[d].size) continue
                val c = rings[d][rings[d].size - 1 - next[d]]
                val step = if (pos[c] < 0) 0 else walk[pos[c]][d]
                val start = max(if (pos[c] < 0) 0 else free[c] + step, avail[d])
                val finish = start + hit
                val oldAvail = avail[d]
                val oldPos = pos[c]
                val oldFree = free[c]
                next[d]++
                avail[d] = finish
                pos[c] = d
                free[c] = finish
                go(done + 1, max(end, finish), walked + step)
                next[d]--
                avail[d] = oldAvail
                pos[c] = oldPos
                free[c] = oldFree
            }
        }
        go(0, 0, 0)
        return best
    }

    /**
     * Every lit band cleared once, by its own colour, outside first; nobody in two places at
     * once or faster than they can walk; the times the plan reports adding up.
     */
    private fun assertRulesKept(plan: InsideOutPlan, rings: List<List<Int>>, walk: Array<IntArray>, hit: Int) {
        val cleared = HashMap<Pair<Int, Int>, Int>()
        for (v in plan.visits) {
            assertEquals(v.start + v.hits * hit, v.end)
            assertTrue(v.start >= v.arrive)
            for (r in v.rings) {
                assertEquals("display ${v.display} band $r", rings[v.display][r], v.colour)
                assertTrue("band cleared twice", cleared.put(v.display to r, v.start) == null)
            }
        }
        for ((d, bands) in rings.withIndex()) {
            val lit = bands.indices.filter { bands[it] != OFF }
            assertEquals(lit.size, lit.count { (d to it) in cleared })
            // Each band cleared only after the band outside it has gone.
            val visits = plan.visits.filter { it.display == d }.sortedBy { it.start }
            for ((a, b) in visits.zipWithNext()) {
                assertTrue(a.rings.last() > b.rings.first())
                assertTrue(b.start >= a.end)
            }
        }
        for (c in plan.visits.map { it.colour }.toSet()) {
            for ((a, b) in plan.path(c).zipWithNext()) {
                assertEquals(a.end + walk[a.display][b.display], b.arrive)
            }
        }
        assertEquals(plan.visits.maxOfOrNull { it.end } ?: 0, plan.finish)
        assertEquals(
            plan.visits.map { it.colour }.toSet().sumOf { c ->
                plan.path(c).zipWithNext().sumOf { (a, b) -> walk[a.display][b.display] }
            },
            plan.walking,
        )
        assertEquals(plan.visits.sortedWith(compareBy({ it.start }, { it.display })), plan.visits)
    }
}
