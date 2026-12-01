package com.puzzlesolver.core.puzzle.link

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * Who presses which panel, and in what order, when a team plays the Link wall together.
 *
 * The game still takes presses two at a time: a panel, then its twin, then the next pair.
 * With more than one player, the two panels of a pair are pressed by two people, so the
 * question is which pair goes when, which of its two panels the host takes, and who takes
 * the other. Role 0 is the host -- the phone that scanned, and the only one with Next --
 * and roles 1, 2, ... are everyone else, in the order they sit in the lobby.
 *
 * - **One player** walks the whole thing alone: [LinkPlanner]'s shortest walk.
 * - **Two** split every pair: the host presses one panel and the other player its twin.
 *   Both walk to the next pair at once, so a pair takes as long as the longer of the two
 *   walks to it, and that is what is made as small as possible over the round; of orders
 *   that take as long, the one with less walking in all ([TWO_TIE]).
 * - **Three or more**: the host has the easy part -- one panel of every pair, along the
 *   shortest walk there is that starts at one end of the wall, where a panel is easy to find
 *   -- and the others take the twins in turn: the first player the first pair, the second
 *   the next, round and round. While one of them presses, the next can already be on the
 *   way to theirs. The host's walk is the shortest exactly; of the host walks that short,
 *   the one that leaves the others the least running ([fairestShortest]).
 *
 * Every pair has to be finished before the next starts -- the wall reads the presses in
 * twos -- so a player presses only when it is their pair, whoever reaches theirs first.
 */
object LinkTeamPlanner {

    /** More players than this and the rest have nothing to do: three takers already rotate. */
    const val MAX_PLAYERS = 5

    /**
     * Two players: the weight of the walking in all, next to the time. Small, so it only
     * chooses between orders about as quick -- but enough to take a little time for a lot
     * less walking.
     */
    const val TWO_TIE = 0.1f

    /** One pair: role 0 presses [hostPanel] and role [by] presses [otherPanel]. [by] is 0 when the host plays alone. */
    class Turn(val hostPanel: Int, val otherPanel: Int, val by: Int)

    class Plan(
        /** How many play, host included. */
        val players: Int,
        val turns: List<Turn>,
        /** How far each role walks between their panels, in buttons, host first. */
        val walks: FloatArray,
        /** Whether the order is the best there is for what is weighed, rather than the best found. */
        val optimal: Boolean,
    )

    fun plan(wall: LinkWall, pairing: LinkPairing, players: Int): Plan {
        val xs = FloatArray(wall.size) { wall.panels[it].centreX }
        val ys = FloatArray(wall.size) { wall.panels[it].centreY }
        return plan(xs, ys, pairing.pairs, players)
    }

    fun plan(xs: FloatArray, ys: FloatArray, pairs: List<IntArray>, players: Int): Plan {
        val team = players.coerceIn(1, MAX_PLAYERS)
        if (pairs.isEmpty()) return Plan(team, emptyList(), FloatArray(team), true)
        return when (team) {
            1 -> alone(xs, ys, pairs)
            2 -> split(xs, ys, pairs)
            else -> rotate(xs, ys, pairs, team - 1)
        }
    }

    private fun alone(xs: FloatArray, ys: FloatArray, pairs: List<IntArray>): Plan {
        val path = LinkPlanner.plan(xs, ys, pairs)
        return Plan(1, path.steps.map { Turn(it.first, it.second, 0) }, floatArrayOf(path.length), path.optimal)
    }

    /** Two players, every pair split between them. End e = 2p + s: the host takes pairs[p][s]. */
    private fun split(xs: FloatArray, ys: FloatArray, pairs: List<IntArray>): Plan {
        val n = pairs.size
        val m = 2 * n
        val hostOf = IntArray(m) { e -> pairs[e / 2][e % 2] }
        val otherOf = IntArray(m) { e -> pairs[e / 2][1 - e % 2] }
        fun d(i: Int, j: Int) = hypot(xs[i] - xs[j], ys[i] - ys[j])
        val hop = FloatArray(m * m)
        for (e in 0 until m) for (f in 0 until m) {
            val a = d(hostOf[e], hostOf[f])
            val b = d(otherOf[e], otherOf[f])
            hop[e * m + f] = max(a, b) + TWO_TIE * (a + b)
        }
        val optimal = n <= LinkPlanner.MAX_EXACT_PAIRS
        val init = FloatArray(m)
        val order = if (optimal) LinkPlanner.shortestOrder(n, hop, init) else LinkPlanner.searchedOrder(n, hop, init)
        val turns = order.map { Turn(hostOf[it], otherOf[it], 1) }
        return Plan(2, turns, walks(xs, ys, turns, 1), optimal)
    }

    /**
     * Three or more: the host's walk alone decides the order, starting at an end of the wall;
     * [takers] others take the twins in turn.
     */
    private fun rotate(xs: FloatArray, ys: FloatArray, pairs: List<IntArray>, takers: Int): Plan {
        val n = pairs.size
        val m = 2 * n
        val hostOf = IntArray(m) { e -> pairs[e / 2][e % 2] }
        val otherOf = IntArray(m) { e -> pairs[e / 2][1 - e % 2] }
        fun d(i: Int, j: Int) = hypot(xs[i] - xs[j], ys[i] - ys[j])
        val hop = FloatArray(m * m)
        for (e in 0 until m) for (f in 0 until m) hop[e * m + f] = d(hostOf[e], hostOf[f])
        // The host starts on a panel at one end or the other: the first or last column of
        // panels, wherever the wall's ends are.
        val left = pairs.minOf { minOf(xs[it[0]], xs[it[1]]) }
        val right = pairs.maxOf { maxOf(xs[it[0]], xs[it[1]]) }
        val init = FloatArray(m) { e ->
            val x = xs[hostOf[e]]
            if (abs(x - left) < EDGE_SLACK || abs(x - right) < EDGE_SLACK) 0f else Float.POSITIVE_INFINITY
        }
        val optimal = n <= LinkPlanner.MAX_EXACT_PAIRS
        val order = if (optimal) fairestShortest(n, hop, init, otherOf, takers, ::d) else LinkPlanner.searchedOrder(n, hop, init)
        val turns = order.mapIndexed { k, e -> Turn(hostOf[e], otherOf[e], 1 + k % takers) }
        return Plan(takers + 1, turns, walks(xs, ys, turns, takers), optimal)
    }

    /**
     * Of every order whose host walk is the shortest there is, the one that leaves the others
     * the least running between their own panels -- the host's ease first, and theirs only
     * among ties. There are many ties: a step down to the other band is as long as a step
     * along to the next slot, so the host can often take either.
     *
     * Held-Karp's table says, for every set of pairs and last end, how short a host walk
     * through them can be; walking it back from the end, every earlier end that keeps the
     * walk that short is a way the shortest walk can go. Those are tried depth first, the
     * running added up from the end (whose turn each panel is follows from its place), and a
     * branch already running more than the best found is dropped. On the practice board the
     * whole search is a few hundred thousand steps; it is capped all the same ([MAX_NODES]).
     */
    private fun fairestShortest(
        n: Int,
        hop: FloatArray,
        init: FloatArray,
        otherOf: IntArray,
        takers: Int,
        d: (Int, Int) -> Float,
    ): IntArray {
        val m = 2 * n
        val (cost, _) = LinkPlanner.heldKarp(n, hop, init)
        val full = (1 shl n) - 1
        var shortest = Float.POSITIVE_INFINITY
        for (e in 0 until m) shortest = minOf(shortest, cost[full * m + e])

        val order = IntArray(n)
        var best: IntArray? = null
        var bestRunning = Float.POSITIVE_INFINITY
        var nodes = 0
        fun tied(a: Float, b: Float) = abs(a - b) <= TIE_SLACK

        // The running a panel at place k adds: from the same player's panel before it, which
        // is [takers] places back -- already placed when walking back from the end.
        fun go(mask: Int, e: Int, k: Int, running: Float) {
            if (++nodes > MAX_NODES) return
            order[k] = e
            val r = if (k + takers < n) running + d(otherOf[e], otherOf[order[k + takers]]) else running
            if (r >= bestRunning - TIE_SLACK) return
            val here = cost[mask * m + e]
            if (k == 0) {
                if (tied(here, init[e])) {
                    best = order.copyOf()
                    bestRunning = r
                }
                return
            }
            val rest = mask and (1 shl (e / 2)).inv()
            // Every end before e on a shortest walk, the one adding least running first.
            val ends = IntArray(m)
            val adds = FloatArray(m)
            var count = 0
            for (f in 0 until m) {
                if (rest and (1 shl (f / 2)) == 0) continue
                val before = cost[rest * m + f]
                if (before == Float.POSITIVE_INFINITY || !tied(before + hop[f * m + e], here)) continue
                val add = if (k - 1 + takers < n) d(otherOf[f], otherOf[order[k - 1 + takers]]) else 0f
                var i = count++
                while (i > 0 && adds[i - 1] > add) {
                    ends[i] = ends[i - 1]
                    adds[i] = adds[i - 1]
                    i--
                }
                ends[i] = f
                adds[i] = add
            }
            for (i in 0 until count) go(rest, ends[i], k - 1, r)
        }

        for (e in 0 until m) if (tied(cost[full * m + e], shortest)) go(full, e, n - 1, 0f)
        return best ?: LinkPlanner.shortestOrder(n, hop, init)
    }

    /** Each role's walk between their own panels. */
    private fun walks(xs: FloatArray, ys: FloatArray, turns: List<Turn>, takers: Int): FloatArray {
        val out = FloatArray(takers + 1)
        val last = IntArray(takers + 1) { -1 }
        fun step(role: Int, panel: Int) {
            val from = last[role]
            if (from >= 0) out[role] += hypot(xs[panel] - xs[from], ys[panel] - ys[from])
            last[role] = panel
        }
        for (t in turns) {
            step(0, t.hostPanel)
            step(t.by, t.otherPanel)
        }
        return out
    }

    /** A panel within this many buttons of the outermost column is at the end. */
    private const val EDGE_SLACK = 0.5f

    /** Walks this close are the same walk. */
    private const val TIE_SLACK = 1e-3f

    /** Steps of the search for the fairest of the host's shortest walks before it settles for the best so far. */
    private const val MAX_NODES = 3_000_000
}
