package com.puzzlesolver.core

import com.puzzlesolver.core.puzzle.link.LinkPairer
import com.puzzlesolver.core.puzzle.link.LinkPlanner
import com.puzzlesolver.core.puzzle.link.LinkTeamPlanner
import com.puzzlesolver.core.puzzle.link.LinkWall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.random.Random

/**
 * The team plans: two players splitting every pair, and three or four with the host on the
 * easy walk and the rest taking turns -- each checked against every order on small boards,
 * and the practice board planned for every team size.
 */
class LinkTeamPlannerTest {

    private val practice = LinkWall.parse(
        """
        BRG.RRB.PPP.GYP.GRR.BRG.RRG.BRB.BGG.GRR.YGB.GYP.RBP.RBY.BBB.RBY
        PRP.RGY.YPG.BYP.GBB.PRP.BPB.BRY.GBB.GBB.RPR.BYP.RPR.RBY.GRG.RBY
        RRG.GGY.YPY.GRR.RYB.RRG.PPY.PPP.GBY.RYB.BBB.GRR.RGY.RBG.RGP.RBG
        ...............................................................
        YPB.RBP.BBB.GRR.RRB.RBP.GRR.PPP.BRB.YGB.GBY.RBP.BGG.RRG.YPB.GBY
        BYY.RPR.GRG.YPG.RGY.YYP.YPG.YPG.BRY.RPR.PBG.YYP.GBB.BPB.BYY.PBG
        YBR.RGY.RGP.YPP.GGY.YGR.YPP.YPY.PPP.BBB.BBP.YGR.GBY.PPY.YBR.BBP
        """
    )

    @Test
    fun `alone, the team plan is the shortest walk`() {
        val pairing = LinkPairer.pair(practice)
        val team = LinkTeamPlanner.plan(practice, pairing, 1)
        val alone = LinkPlanner.plan(practice, pairing)
        assertEquals(alone.steps.map { it.first to it.second }, team.turns.map { it.hostPanel to it.otherPanel })
        assertTrue(team.turns.all { it.by == 0 })
    }

    @Test
    fun `two players split every pair, as quick as any order allows`() {
        val random = Random(11)
        repeat(40) { trial ->
            val (xs, ys, pairs) = board(random, 1 + trial % 6)
            val plan = LinkTeamPlanner.plan(xs, ys, pairs, 2)
            assertEquals(2, plan.players)
            assertTrue(plan.turns.all { it.by == 1 })
            assertEveryPairOnce(plan, pairs)
            assertEquals("trial $trial", bruteForceTwo(xs, ys, pairs), twoCost(xs, ys, plan), 1e-3f)
        }
    }

    @Test
    fun `with three or four players the host walks the shortest walk from an end, and the rest take turns`() {
        val random = Random(5)
        repeat(40) { trial ->
            val (xs, ys, pairs) = board(random, 1 + trial % 6)
            for (players in 3..4) {
                val plan = LinkTeamPlanner.plan(xs, ys, pairs, players)
                val takers = players - 1
                assertEveryPairOnce(plan, pairs)
                plan.turns.forEachIndexed { k, t -> assertEquals("trial $trial turn $k", 1 + k % takers, t.by) }
                val first = xs[plan.turns.first().hostPanel]
                assertTrue("trial $trial starts at an end", abs(first - xs.min()) < 0.5f || abs(first - xs.max()) < 0.5f)
                assertEquals("trial $trial, $players players", bruteForceHost(xs, ys, pairs), hostWalk(xs, ys, plan), 1e-3f)
            }
        }
    }

    @Test
    fun `of host walks as short, the one with the least running for the rest`() {
        // Four pairs straddling the bands, two slots apart: the host sweeps the top band either
        // way and from either end at the same length; the others run least when the twins
        // they take in turn are near each other.
        val wall = LinkWall.parse(
            """
            RRR.GGG.BBB.YYY
            RRR.GGG.BBB.YYY
            RRR.GGG.BBB.YYY
            ...............
            BBB.YYY.RRR.GGG
            BBB.YYY.RRR.GGG
            BBB.YYY.RRR.GGG
            """
        )
        val pairing = LinkPairer.pair(wall)
        val plan = LinkTeamPlanner.plan(wall, pairing, 3)
        val xs = FloatArray(wall.size) { wall.panels[it].centreX }
        val ys = FloatArray(wall.size) { wall.panels[it].centreY }
        // Sweeping one band leaves the others crossing two slots each time (16 in all); going
        // down and along -- T1 B1 B2 T2 -- is as short for the host and leaves them one
        // diagonal hop each.
        val bestRunning = bruteForceRunning(xs, ys, pairing.pairs, 2, hostLimit = 12f)
        assertEquals(12f, plan.walks[0], 1e-3f)
        assertEquals(bestRunning, plan.walks[1] + plan.walks[2], 1e-3f)
        assertTrue(bestRunning < 16f)

        // And on random boards, for three and four players.
        val random = Random(23)
        repeat(30) { trial ->
            val (rx, ry, pairs) = board(random, 2 + trial % 5)
            for (players in 3..4) {
                val p = LinkTeamPlanner.plan(rx, ry, pairs, players)
                val host = bruteForceHost(rx, ry, pairs)
                val running = (1 until players).sumOf { p.walks[it].toDouble() }.toFloat()
                assertEquals("trial $trial, $players players", bruteForceRunning(rx, ry, pairs, players - 1, host), running, 1e-3f)
            }
        }
    }

    @Test
    fun `the practice board plans for every team size`() {
        val pairing = LinkPairer.pair(practice)
        for (players in 1..5) {
            val started = System.nanoTime()
            val plan = LinkTeamPlanner.plan(practice, pairing, players)
            val millis = (System.nanoTime() - started) / 1e6
            println(
                "$players player(s): walks ${plan.walks.joinToString { "%.0f".format(it) }}, ${"%.0f".format(millis)} ms: " +
                    plan.turns.joinToString(" ") { "${practice.label(it.hostPanel)}/${practice.label(it.otherPanel)}@${it.by}" },
            )
            assertTrue(plan.optimal)
            assertEquals(16, plan.turns.size)
            assertEquals((0 until 32).toSet(), plan.turns.flatMap { listOf(it.hostPanel, it.otherPanel) }.toSet())
            for (t in plan.turns) assertEquals(t.otherPanel, pairing.partner[t.hostPanel])
            if (players >= 3) {
                // The host's shortest walk from an end is fifteen steps of four buttons: each
                // to the next slot along, or straight up or down to the other band -- the
                // band below is four buttons down, as far as the next slot is along.
                assertEquals(60f, plan.walks[0], 1e-3f)
                val first = practice.slotOf(plan.turns.first().hostPanel)
                assertTrue("starts at an end, slot $first", first == 1 || first == 16)
                for (k in 1 until plan.turns.size) {
                    val a = practice.panels[plan.turns[k - 1].hostPanel]
                    val b = practice.panels[plan.turns[k].hostPanel]
                    assertEquals(4f, hypot((a.col - b.col).toFloat(), (a.row - b.row).toFloat()), 1e-3f)
                }
            }
        }
    }

    @Test
    fun `more players than there are roles plays as the most there are`() {
        val pairing = LinkPairer.pair(practice)
        assertEquals(LinkTeamPlanner.MAX_PLAYERS, LinkTeamPlanner.plan(practice, pairing, 9).players)
        assertEquals(1, LinkTeamPlanner.plan(practice, pairing, 0).players)
    }

    // --- Helpers ----------------------------------------------------------------------

    private fun board(random: Random, pairsCount: Int): Triple<FloatArray, FloatArray, List<IntArray>> {
        val xs = FloatArray(pairsCount * 2) { random.nextInt(0, 16).toFloat() * 4f + 1f }
        val ys = FloatArray(pairsCount * 2) { if (random.nextBoolean()) 1f else 5f }
        val pairs = (0 until pairsCount).map { intArrayOf(2 * it, 2 * it + 1) }
        return Triple(xs, ys, pairs)
    }

    private fun assertEveryPairOnce(plan: LinkTeamPlanner.Plan, pairs: List<IntArray>) {
        assertEquals(pairs.size, plan.turns.size)
        val seen = plan.turns.map { setOf(it.hostPanel, it.otherPanel) }.toSet()
        assertEquals(pairs.map { it.toSet() }.toSet(), seen)
    }

    private fun d(xs: FloatArray, ys: FloatArray, i: Int, j: Int) = hypot(xs[i] - xs[j], ys[i] - ys[j])

    private fun twoCost(xs: FloatArray, ys: FloatArray, plan: LinkTeamPlanner.Plan): Float {
        var t = 0f
        for (k in 1 until plan.turns.size) {
            val a = d(xs, ys, plan.turns[k - 1].hostPanel, plan.turns[k].hostPanel)
            val b = d(xs, ys, plan.turns[k - 1].otherPanel, plan.turns[k].otherPanel)
            t += max(a, b) + LinkTeamPlanner.TWO_TIE * (a + b)
        }
        return t
    }

    private fun hostWalk(xs: FloatArray, ys: FloatArray, plan: LinkTeamPlanner.Plan): Float {
        var t = 0f
        for (k in 1 until plan.turns.size) t += d(xs, ys, plan.turns[k - 1].hostPanel, plan.turns[k].hostPanel)
        return t
    }

    /** Every order and every split, by hand. */
    private fun bruteForceTwo(xs: FloatArray, ys: FloatArray, pairs: List<IntArray>): Float {
        var best = Float.MAX_VALUE
        fun go(used: BooleanArray, a: Int, b: Int, cost: Float, depth: Int) {
            if (depth == pairs.size) {
                best = minOf(best, cost)
                return
            }
            for (p in pairs.indices) {
                if (used[p]) continue
                used[p] = true
                for (s in 0..1) {
                    val na = pairs[p][s]
                    val nb = pairs[p][1 - s]
                    val step = if (a < 0) 0f else {
                        val da = d(xs, ys, a, na)
                        val db = d(xs, ys, b, nb)
                        max(da, db) + LinkTeamPlanner.TWO_TIE * (da + db)
                    }
                    go(used, na, nb, cost + step, depth + 1)
                }
                used[p] = false
            }
        }
        go(BooleanArray(pairs.size), -1, -1, 0f, 0)
        return best
    }

    /** The host's shortest walk over one panel of each pair, starting at an end, by hand. */
    private fun bruteForceHost(xs: FloatArray, ys: FloatArray, pairs: List<IntArray>): Float {
        val left = xs.min()
        val right = xs.max()
        var best = Float.MAX_VALUE
        fun go(used: BooleanArray, last: Int, cost: Float, depth: Int) {
            if (depth == pairs.size) {
                best = minOf(best, cost)
                return
            }
            for (p in pairs.indices) {
                if (used[p]) continue
                used[p] = true
                for (s in 0..1) {
                    val h = pairs[p][s]
                    if (last < 0 && abs(xs[h] - left) > 0.5f && abs(xs[h] - right) > 0.5f) continue
                    go(used, h, cost + if (last < 0) 0f else d(xs, ys, last, h), depth + 1)
                }
                used[p] = false
            }
        }
        go(BooleanArray(pairs.size), -1, 0f, 0)
        return best
    }

    /** The least running for [takers] taking turns, over every host walk no longer than [hostLimit]. */
    private fun bruteForceRunning(xs: FloatArray, ys: FloatArray, pairs: List<IntArray>, takers: Int, hostLimit: Float): Float {
        var best = Float.MAX_VALUE
        val hosts = IntArray(pairs.size)
        val others = IntArray(pairs.size)
        fun go(used: BooleanArray, depth: Int, hostCost: Float) {
            if (hostCost > hostLimit + 1e-3f) return
            if (depth == pairs.size) {
                val first = xs[hosts[0]]
                if (abs(first - xs.min()) > 0.5f && abs(first - xs.max()) > 0.5f) return
                var r = 0f
                for (k in takers until pairs.size) r += d(xs, ys, others[k - takers], others[k])
                best = minOf(best, r)
                return
            }
            for (p in pairs.indices) {
                if (used[p]) continue
                used[p] = true
                for (s in 0..1) {
                    hosts[depth] = pairs[p][s]
                    others[depth] = pairs[p][1 - s]
                    val step = if (depth == 0) 0f else d(xs, ys, hosts[depth - 1], hosts[depth])
                    go(used, depth + 1, hostCost + step)
                }
                used[p] = false
            }
        }
        go(BooleanArray(pairs.size), 0, 0f)
        return best
    }
}
