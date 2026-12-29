package com.puzzlesolver.core.puzzle.insideout

import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * Who hits which display, and when, so that the room's last band goes dark as soon as it can.
 *
 * Every player is one colour, and every band of that colour is theirs to clear -- but only once
 * every band outside it is gone. So a display is a stack, outermost band on top, and the room is
 * a set of stacks the players unpick together: red cannot touch a display whose outer band
 * is blue until blue has been, and blue should go there first if red is waiting on it.
 *
 * A player's bands of one colour that lie next to each other on a display are hit together,
 * one after the other, as one [Visit]: walking away between them only delays the bands
 * inside. (Dark bands -- [OFF] -- are skipped, so two of a colour either side of one are next
 * to each other too.) Then a plan is, for each player, the order of their visits; each visit
 * starts as soon as its player has walked there and the band outside it has gone. The plan
 * makes the time until the last visit ends as short as possible -- the room is cleared when
 * every band is -- and, of plans as quick, the one with the least walking in all.
 *
 * First a good plan by simulated annealing over the order visits are taken in, then branch
 * and bound to beat it. The search tries visits in the order they would start, earliest first,
 * which lists each plan exactly once (two visits starting together, by display); a branch is
 * dropped when a bound it cannot beat -- every display's remaining bands in turn, each waiting
 * for its player to walk there at the earliest; every player's remaining hits plus the
 * shortest walk that reaches every display they still have bands on -- is no better than the
 * best plan found. Players start wherever suits them. Both are held to a fixed number of
 * steps ([annealSteps], [nodeBudget]) and use no floating point, so the same rings give the
 * same plan on every phone, however fast; a plan the search finished on is
 * [InsideOutPlan.optimal]. On a full room the search rarely finishes in its budget: on 24
 * random rooms of 2 to 5 players the plan was on average a tenth of a second, and at most
 * 0.7 s, slower than the best a search forty times as long found.
 *
 * Every time is in tenths of a second: [walk] from display to display, and [hit].
 */
class InsideOutPlanner(
    private val walk: Array<IntArray>,
    private val hit: Int,
    private val nodeBudget: Long = NODE_BUDGET,
    private val annealSteps: Int = ANNEAL_STEPS,
) {
    constructor(timing: InsideOutTiming = InsideOutTiming()) : this(timing.walks(), timing.hit)

    init {
        require(hit > 0) { "a hit takes time" }
        require(walk.all { it.size == walk.size }) { "walks must be square" }
    }

    /**
     * The shortest walk from each display -- or from anywhere, at index 0 -- that reaches every
     * display of a set (a bit each), at least once: by `tours[from + 1][set]`. The bound on a
     * player's walking still to come, worked out once (Held-Karp, over the walks' shortest
     * paths, so a walk rounded to the tenth can never make it too high). Null for more
     * displays than it is worth tabling, where the bound falls back to the cheapest way into
     * each display.
     */
    private val tours: Array<IntArray>? = if (walk.size > MAX_TABLED) null else tabulateTours()

    private fun tabulateTours(): Array<IntArray> {
        val n = walk.size
        val near = Array(n) { a -> IntArray(n) { b -> walk[a][b] } }
        for (k in 0 until n) for (a in 0 until n) for (b in 0 until n) {
            if (near[a][k] + near[k][b] < near[a][b]) near[a][b] = near[a][k] + near[k][b]
        }
        val full = 1 shl n
        val tours = Array(n + 1) { IntArray(full) }
        val best = Array(full) { IntArray(n) }
        for (s in 0 until n) {
            for (row in best) row.fill(Int.MAX_VALUE)
            for (v in 0 until n) if (v != s) best[1 shl v][v] = near[s][v]
            for (mask in 1 until full) {
                if (mask and (1 shl s) != 0) continue
                var shortest = Int.MAX_VALUE
                for (last in 0 until n) {
                    val here = best[mask][last]
                    if (here == Int.MAX_VALUE) continue
                    shortest = min(shortest, here)
                    for (v in 0 until n) {
                        if (v == s || mask and (1 shl v) != 0) continue
                        val m = mask or (1 shl v)
                        val length = here + near[last][v]
                        if (length < best[m][v]) best[m][v] = length
                    }
                }
                tours[s + 1][mask] = shortest
                tours[s + 1][mask or (1 shl s)] = shortest
            }
        }
        for (mask in 1 until full) {
            var shortest = Int.MAX_VALUE
            for (s in 0 until n) if (mask and (1 shl s) != 0) shortest = min(shortest, tours[s + 1][mask])
            tours[0][mask] = shortest
        }
        return tours
    }

    /**
     * The plan for [rings]: for each display, its bands' colours inner first, each a player's
     * colour `0 until colours` or [OFF] for a band not lit.
     */
    fun plan(rings: List<List<Int>>, colours: Int): InsideOutPlan {
        require(rings.size <= walk.size) { "more displays than walks" }
        require(colours in 1..MAX_COLOURS) { "1-$MAX_COLOURS colours" }
        val chains = rings.mapIndexed { d, bands ->
            val jobs = ArrayList<Job>()
            var run = ArrayList<Int>()
            var colour = OFF
            for (i in bands.indices.reversed()) {
                val c = bands[i]
                require(c == OFF || c in 0 until colours) { "display $d band $i is colour $c" }
                if (c == OFF) continue
                if (c != colour && run.isNotEmpty()) {
                    jobs += Job(d, colour, run.toIntArray())
                    run = ArrayList()
                }
                colour = c
                run += i
            }
            if (run.isNotEmpty()) jobs += Job(d, colour, run.toIntArray())
            jobs.toTypedArray()
        }.toTypedArray()
        return Search(chains, colours).run()
    }

    private class Job(val display: Int, val colour: Int, val rings: IntArray)

    private inner class Search(private val chains: Array<Array<Job>>, private val colours: Int) {
        private val displays = chains.size
        private val total = chains.sumOf { it.size }

        private val next = IntArray(displays)
        private val avail = IntArray(displays)
        private val pos = IntArray(colours) { -1 }
        private val free = IntArray(colours)
        private val remHits = IntArray(colours)
        private val remAt = Array(colours) { IntArray(displays) }

        /** Each player's displays with bands still to clear, a bit each. */
        private val remMask = IntArray(colours)
        private var walked = 0
        private var end = 0
        private var lastStart = 0
        private var lastDisplay = -1

        /** The visit taken at each depth: its display, and when its player arrived and began. */
        private val pathDisplay = IntArray(total)
        private val pathArrive = IntArray(total)
        private val pathStart = IntArray(total)

        private var bestEnd = Int.MAX_VALUE
        private var bestWalk = Int.MAX_VALUE
        private var bestDisplay = IntArray(0)
        private var bestArrive = IntArray(0)
        private var bestStart = IntArray(0)

        private var nodes = 0L
        private var exhausted = false

        /** Candidates at each depth, so nothing is allocated per step. */
        private val candDisplay = Array(total + 1) { IntArray(displays) }
        private val candStart = Array(total + 1) { IntArray(displays) }

        init {
            for (chain in chains) for (job in chain) {
                remHits[job.colour] += job.rings.size * hit
                remAt[job.colour][job.display]++
                remMask[job.colour] = remMask[job.colour] or (1 shl job.display)
            }
        }

        fun run(): InsideOutPlan {
            if (total > 0) anneal()
            search(0)
            return replay()
        }

        // --- A first plan, by annealing --------------------------------------

        /** Every visit, and where it sits in its display's chain. */
        private val jobs: Array<Job> = chains.flatMap { it.asList() }.toTypedArray()
        private val jobIndex = IntArray(jobs.size).also { index ->
            var k = 0
            for (chain in chains) for (i in chain.indices) index[k++] = i
        }

        private val decodeNext = IntArray(displays)
        private val decodeAvail = IntArray(displays)
        private val decodePos = IntArray(colours)
        private val decodeFree = IntArray(colours)
        private val decodeRank = IntArray(jobs.size)

        /** Each display's first visit among [jobs]. */
        private val firstJob = IntArray(displays).also { first ->
            var k = 0
            for (d in 0 until displays) {
                first[d] = k
                k += chains[d].size
            }
        }
        private val decodeStart = IntArray(jobs.size)
        private val decodeArrive = IntArray(jobs.size)

        /**
         * The plan a priority order of the visits gives: over and over, the first visit in
         * [order] whose band's outside has gone -- one of each display's outermost -- is taken,
         * starting as soon as its player has walked there. Every plan the search lists is some
         * order's. Returns the round's end and the walking in all, packed; each visit's times
         * are left in [decodeStart] and [decodeArrive].
         */
        private fun decode(order: IntArray): Long {
            decodeNext.fill(0)
            decodeAvail.fill(0)
            decodePos.fill(-1)
            decodeFree.fill(0)
            for (k in order.indices) decodeRank[order[k]] = k
            var finish = 0
            var walking = 0
            repeat(order.size) {
                // Only each display's outermost visit left can go: the one of those first in the order.
                var j = -1
                for (d in 0 until displays) {
                    if (decodeNext[d] == chains[d].size) continue
                    val top = firstJob[d] + decodeNext[d]
                    if (j < 0 || decodeRank[top] < decodeRank[j]) j = top
                }
                val job = jobs[j]
                val d = job.display
                val c = job.colour
                val step = if (decodePos[c] < 0) 0 else walk[decodePos[c]][d]
                val arrive = if (decodePos[c] < 0) 0 else decodeFree[c] + step
                val start = max(arrive, decodeAvail[d])
                val done = start + job.rings.size * hit
                decodeNext[d]++
                decodeAvail[d] = done
                decodePos[c] = d
                decodeFree[c] = done
                decodeStart[j] = start
                decodeArrive[j] = arrive
                walking += step
                finish = max(finish, done)
            }
            return (finish.toLong() shl 32) or walking.toLong()
        }

        /**
         * Simulated annealing over priority orders ([decode]), moving one visit at a time, from
         * the bands taken outside first. Seeded, and with no floating point that could round
         * differently on another phone, so every phone anneals to the same plan. The best
         * order found becomes the plan the search has to beat.
         */
        private fun anneal() {
            val random = Random(ANNEAL_SEED)
            val order = jobs.indices.sortedWith(compareBy({ jobIndex[it] }, { jobs[it].display })).toIntArray()
            val trial = order.copyOf()
            var current = decode(order)
            keep(order, current)
            for (round in 0 until annealSteps) {
                if (order.size < 2) break
                val from = random.nextInt(order.size)
                var to = random.nextInt(order.size - 1)
                if (to >= from) to++
                System.arraycopy(order, 0, trial, 0, order.size)
                val moved = trial[from]
                if (from < to) System.arraycopy(trial, from + 1, trial, from, to - from) else System.arraycopy(trial, to, trial, to + 1, from - to)
                trial[to] = moved
                val tried = decode(trial)
                // The cost weighs a tenth of a second of the round against 1.6 s of walking.
                val worse = (cost(tried) - cost(current)).toInt()
                // Worse by w is taken with odds 2^(-w / t), t falling from a second to 0.05 s:
                // a coin per halving, so no floating point.
                val warmth = ANNEAL_HOT - (ANNEAL_HOT - ANNEAL_COLD) * round / annealSteps
                if (worse <= 0 || accepts(random, worse, warmth)) {
                    System.arraycopy(trial, 0, order, 0, order.size)
                    current = tried
                    if (better(tried)) keep(order, tried)
                }
            }
        }

        /** In sixteenths of a tenth of a second: the round's end, plus a sixteenth of the walking. */
        private fun cost(packed: Long): Long = (packed ushr 32) * 16 + (packed and 0xFFFFFFFFL)

        private fun better(packed: Long): Boolean {
            val finish = (packed ushr 32).toInt()
            val walking = (packed and 0xFFFFFFFFL).toInt()
            return finish < bestEnd || (finish == bestEnd && walking < bestWalk)
        }

        /** Whether a step [worse] sixteenths worse is taken at [warmth] sixteenths: about 2^(-worse / warmth). */
        private fun accepts(random: Random, worse: Int, warmth: Int): Boolean {
            var left = worse
            while (left >= warmth) {
                if (random.nextBoolean()) return false
                left -= warmth
            }
            return random.nextInt(warmth) >= left
        }

        /** Makes [order]'s plan, [packed], the best so far, as the search lists plans. */
        private fun keep(order: IntArray, packed: Long) {
            decode(order)
            bestEnd = (packed ushr 32).toInt()
            bestWalk = (packed and 0xFFFFFFFFL).toInt()
            val listed = jobs.indices.sortedWith(compareBy({ decodeStart[it] }, { jobs[it].display }))
            bestDisplay = IntArray(listed.size) { jobs[listed[it]].display }
            bestArrive = IntArray(listed.size) { decodeArrive[listed[it]] }
            bestStart = IntArray(listed.size) { decodeStart[listed[it]] }
        }

        // --- The exact search ------------------------------------------------

        private fun search(depth: Int) {
            if (depth == total) {
                if (end < bestEnd || (end == bestEnd && walked < bestWalk)) {
                    bestEnd = end
                    bestWalk = walked
                    bestDisplay = pathDisplay.copyOf()
                    bestArrive = pathArrive.copyOf()
                    bestStart = pathStart.copyOf()
                }
                return
            }
            if (++nodes > nodeBudget) {
                exhausted = true
                return
            }
            if (!promising()) return

            // Every display's next visit that may start now or later than the last one did,
            // earliest first: the order plans are listed in, and a greedy first dive.
            val ds = candDisplay[depth]
            val ss = candStart[depth]
            var n = 0
            for (d in 0 until displays) {
                if (next[d] == chains[d].size) continue
                val job = chains[d][next[d]]
                val c = job.colour
                val arrive = if (pos[c] < 0) 0 else free[c] + walk[pos[c]][d]
                val start = max(arrive, avail[d])
                if (start < lastStart || (start == lastStart && d < lastDisplay)) continue
                var i = n++
                while (i > 0 && ss[i - 1] > start) {
                    ds[i] = ds[i - 1]
                    ss[i] = ss[i - 1]
                    i--
                }
                ds[i] = d
                ss[i] = start
            }
            for (k in 0 until n) {
                take(depth, ds[k])
                if (exhausted) return
            }
        }

        /** Takes display [d]'s next visit at [depth], searches on, and puts everything back. */
        private fun take(depth: Int, d: Int) {
            val job = chains[d][next[d]]
            val c = job.colour
            val step = if (pos[c] < 0) 0 else walk[pos[c]][d]
            val arrive = if (pos[c] < 0) 0 else free[c] + step
            val start = max(arrive, avail[d])
            val finish = start + job.rings.size * hit

            val oldAvail = avail[d]
            val oldPos = pos[c]
            val oldFree = free[c]
            val oldWalked = walked
            val oldEnd = end
            val oldLastStart = lastStart
            val oldLastDisplay = lastDisplay

            next[d]++
            avail[d] = finish
            pos[c] = d
            free[c] = finish
            remHits[c] -= job.rings.size * hit
            if (--remAt[c][d] == 0) remMask[c] = remMask[c] and (1 shl d).inv()
            walked += step
            end = max(end, finish)
            lastStart = start
            lastDisplay = d
            pathDisplay[depth] = d
            pathArrive[depth] = arrive
            pathStart[depth] = start

            search(depth + 1)

            next[d]--
            avail[d] = oldAvail
            pos[c] = oldPos
            free[c] = oldFree
            remHits[c] += job.rings.size * hit
            if (remAt[c][d]++ == 0) remMask[c] = remMask[c] or (1 shl d)
            walked = oldWalked
            end = oldEnd
            lastStart = oldLastStart
            lastDisplay = oldLastDisplay
        }

        /** Whether this branch could still beat the best plan found: see the class's account of the bound. */
        private fun promising(): Boolean {
            var lb = end
            for (d in 0 until displays) {
                if (next[d] == chains[d].size) continue
                var t = max(avail[d], lastStart)
                for (i in next[d] until chains[d].size) {
                    val job = chains[d][i]
                    val c = job.colour
                    val ready = if (pos[c] < 0) 0 else free[c] + walk[pos[c]][d]
                    t = max(t, ready) + job.rings.size * hit
                }
                lb = max(lb, t)
            }
            if (lb > bestEnd) return false
            var walkLb = walked
            val tours = tours
            for (c in 0 until colours) {
                if (remHits[c] == 0) continue
                val travel = if (tours != null) tours[pos[c] + 1][remMask[c]] else entries(c)
                walkLb += travel
                lb = max(lb, max(free[c] + travel, lastStart) + remHits[c])
            }
            return lb < bestEnd || (lb == bestEnd && walkLb < bestWalk)
        }

        /**
         * The walking bound without [tours]: every display [c] still has bands on, but the one
         * they stand at, is walked into at least once, from somewhere among the others or from
         * here. Not yet started, they may begin at any one of them for nothing.
         */
        private fun entries(c: Int): Int {
            val at = pos[c]
            var sum = 0
            var most = 0
            val left = remAt[c]
            for (s in 0 until displays) {
                if (left[s] == 0 || s == at) continue
                var m = if (at >= 0) walk[at][s] else Int.MAX_VALUE
                for (u in 0 until displays) if (u != s && left[u] > 0 && walk[u][s] < m) m = walk[u][s]
                if (m == Int.MAX_VALUE) m = 0
                sum += m
                most = max(most, m)
            }
            return if (at < 0) sum - most else sum
        }

        /** The best plan found, as visits. */
        private fun replay(): InsideOutPlan {
            val taken = IntArray(displays)
            val visits = ArrayList<Visit>(total)
            for (k in bestDisplay.indices) {
                val d = bestDisplay[k]
                val i = taken[d]++
                val job = chains[d][i]
                visits += Visit(
                    display = d,
                    colour = job.colour,
                    rings = job.rings.toList(),
                    arrive = bestArrive[k],
                    start = bestStart[k],
                    end = bestStart[k] + job.rings.size * hit,
                    after = if (i > 0) chains[d][i - 1].colour else null,
                )
            }
            return InsideOutPlan(
                visits = visits,
                finish = if (total == 0) 0 else bestEnd,
                walking = if (total == 0) 0 else bestWalk,
                optimal = !exhausted,
                nodes = nodes,
            )
        }
    }

    companion object {
        /** A band that is not lit: nobody hits it, and the bands either side of it are next to each other. */
        const val OFF = -1

        /** The room's players: five at most. */
        const val MAX_COLOURS = 5

        /**
         * Steps the search may take after annealing: with it, about 0.35 s on a desktop for a
         * full room, so about a second on a phone.
         */
        const val NODE_BUDGET = 1_500_000L

        /**
         * Annealing: the orders tried, the seed, and the warmth it starts and ends at
         * (sixteenths of a tenth of a second). One long run settled better than two or three
         * shorter ones of the same length in all, on 24 random rooms of 2 to 5 players.
         */
        const val ANNEAL_STEPS = 600_000
        private const val ANNEAL_SEED = 2026_12_07
        private const val ANNEAL_HOT = 160
        private const val ANNEAL_COLD = 8

        /** Displays up to which every walk through a set of them is tabled: 2^n sets from each. */
        private const val MAX_TABLED = 12
    }
}

/**
 * One player's turn at one display: they walk there, arriving at [arrive], wait if the band
 * outside theirs -- [after]'s -- is still lit, and from [start] hit it [hits] times, clearing
 * [rings] (outer first), until [end]. Times in tenths of a second from the start of the round.
 */
data class Visit(
    val display: Int,
    val colour: Int,
    val rings: List<Int>,
    val arrive: Int,
    val start: Int,
    val end: Int,
    /**
     * The colour of the band just outside the first of [rings], another player's, which has to
     * go first; null for the outermost band.
     */
    val after: Int?,
) {
    val hits: Int get() = rings.size

    /** How long the plan has this player standing at the display before they can hit it. */
    val wait: Int get() = start - arrive
}

/**
 * A round's plan: every [visits] in the order they start, the round over at [finish], with
 * [walking] walked by everyone together (tenths of a second each).
 */
class InsideOutPlan(
    val visits: List<Visit>,
    val finish: Int,
    val walking: Int,
    /** Whether no plan is quicker (or as quick with less walking), rather than the best found in the search's budget. */
    val optimal: Boolean,
    val nodes: Long = 0,
) {
    /** One player's visits, in order. */
    fun path(colour: Int): List<Visit> = visits.filter { it.colour == colour }

    /** When [colour]'s last hit ends; 0 for a colour with no bands. */
    fun done(colour: Int): Int = path(colour).maxOfOrNull { it.end } ?: 0
}
