package com.puzzlesolver.core.puzzle.bombs

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.exp
import kotlin.random.Random

/**
 * Looks for a plan with fewer mines than one already in hand, by firing candidate plans
 * through the real detonation rather than reasoning about them.
 *
 * The planner's exact pass works on [RoundModel], which credits each ray to the first
 * button in its path. Under the practice game's rules that is an under-count: a button
 * that goes down mid-detonation stops blocking at once, and a ray reaching it a step
 * later carries on to whatever is behind it. Plans built on that -- one mine knocking
 * a white down so that a mine further back on the same line reaches the next one, and
 * spreading a board over two or three detonations so lines open for the later ones --
 * are outside what the exact pass enumerates. On the room's boards of 2026-11-30 they
 * were the difference: one the exact pass proved needed nine mines in a single
 * detonation of its model cleared with six over three; another went from seven to six.
 *
 * So this anneals. A plan is a few sets of cells, one per detonation; its cost is the
 * hit points it leaves standing, with anything that loses the room or puts a mine where
 * none can go priced far above that; a move puts one mine somewhere else -- in sight of
 * some button, or a cell or two along, which is how the timing of a ray let through is
 * tuned. Some restarts begin from the plan in hand less a mine. Every plan it returns has
 * been through [Detonation.settled] round by round -- nothing on a red, and the same
 * outcome however the room breaks a same-step tie -- and clears the board.
 *
 * The restarts are independent, so they run on several threads at once, each with its
 * own [Detonation]: the first to find a plan of the size being tried stops the rest, and
 * the search goes on to one mine fewer until the time runs out or no restart finds one.
 */
internal class SimulatorSearch(
    private val board: BombBoard,
    private val threads: Int = defaultThreads(),
    /**
     * Restarts a thread gives one plan size before deciding there is none. Looking for the
     * fewest mines, that frees the time for a size that can be found; held to a budget,
     * there is nothing else to spend it on.
     */
    private val maxFailedRestarts: Int = MAX_FAILED_RESTARTS,
    /** Mixed into every restart's random numbers: a different search of the same board. */
    private val salt: Long = 0,
) {
    /** Cells a first-round mine is worth trying on: free, and in sight of some button. */
    private val firstRoundCells: IntArray
    /** Cells a later round may use: those, and every button, which a round may have cleared. */
    private val laterRoundCells: IntArray
    /** For each live target, the free cells in sight of it. */
    private val sightOf: Array<IntArray>

    init {
        val los = LineOfSight(board)
        firstRoundCells = (0 until board.cellCount)
            .filter { board.isPlaceable(it) && los.reachFrom(it).isNotEmpty() }
            .toIntArray()
        val targets = board.liveTargets()
        val targetSet = targets.toSet()
        laterRoundCells = (0 until board.cellCount)
            .filter { (board.isPlaceable(it) && los.reachFrom(it).isNotEmpty()) || it in targetSet }
            .toIntArray()
        sightOf = Array(targets.size) { los.candidatesFor(targets[it]) }.filter { it.isNotEmpty() }.toTypedArray()
    }

    /**
     * A plan of fewer mines than [incumbent] in at most [maxRounds] detonations, the
     * fewest found before [deadlineNanos] or [stop], or null if none was found.
     */
    fun below(
        incumbent: List<PlannedRound>,
        floor: Int,
        maxRounds: Int,
        deadlineNanos: Long,
        stop: () -> Boolean,
    ): List<PlannedRound>? {
        if (firstRoundCells.isEmpty()) return null
        var best: List<PlannedRound>? = null
        var seed = incumbent
        var target = incumbent.sumOf { it.mines.size } - 1
        while (target >= floor && System.nanoTime() < deadlineNanos && !stop()) {
            val total = target
            val found = search(total, seed, deadlineNanos, stop) { n, rng -> mixedSplit(total, maxRounds, n, rng) }
                ?: break
            best = found
            seed = found
            target = found.sumOf { it.mines.size } - 1
        }
        return best
    }

    /**
     * A plan of exactly [rounds] detonations -- or fewer, once mines that do nothing are
     * dropped -- using at most [mines] mines, found before [deadlineNanos] or [stop]; null if
     * none was. For a budget: the room gives a number of mines, and the fewer detonations
     * they are spent in, the better.
     */
    fun inRounds(rounds: Int, mines: Int, deadlineNanos: Long, stop: () -> Boolean): List<PlannedRound>? {
        if (firstRoundCells.isEmpty() || rounds < 1 || mines < rounds) return null
        val found = search(mines, null, deadlineNanos, stop) { _, rng -> composition(mines, rounds, rng) } ?: return null
        return pruned(found)
    }

    /**
     * [plan] less every mine it does not need, one at a time while the rest still clears the
     * board safely: an annealed plan of a fixed size can carry mines whose rays only land
     * where others already do. A round left empty goes, which is one detonation fewer.
     */
    fun pruned(plan: List<PlannedRound>): List<PlannedRound> {
        val sim = Detonation()
        var rounds = plan.map { it.mines.toMutableList() }
        var r = 0
        while (r < rounds.size) {
            var i = 0
            while (i < rounds[r].size) {
                val trial = rounds.mapIndexed { k, mines -> if (k == r) mines.filterIndexed { j, _ -> j != i } else mines }
                    .filter { it.isNotEmpty() }
                if (verify(sim, trial.map { it.toIntArray() }) != null) {
                    rounds = trial.map { it.toMutableList() }.toMutableList()
                    if (r >= rounds.size) break
                    continue
                }
                i++
            }
            r++
        }
        return verify(sim, rounds.map { it.toIntArray() }) ?: plan
    }

    /** Some plan of exactly [total] mines, across the restarts of every thread. */
    private fun search(
        total: Int,
        seed: List<PlannedRound>?,
        deadlineNanos: Long,
        stop: () -> Boolean,
        split: (n: Int, rng: Random) -> IntArray,
    ): List<PlannedRound>? {
        val found = AtomicReference<List<PlannedRound>?>(null)
        val done = AtomicBoolean(false)
        val pool = Executors.newFixedThreadPool(threads) { r -> Thread(r, "mines-search").apply { isDaemon = true } }
        try {
            repeat(threads) { worker ->
                pool.execute {
                    val walker = Walker(Detonation(), Random(total * 7919L + worker * 104729L + salt * 1_000_003L))
                    var attempt = 0
                    var failures = 0
                    while (!done.get() && System.nanoTime() < deadlineNanos && !stop()) {
                        val n = attempt++ * threads + worker
                        // One restart going wrong is no reason to lose the thread.
                        val plan = try {
                            walker.anneal(split(n, walker.rng), seed?.takeIf { n % 2 == 1 }, deadlineNanos, done, stop)
                        } catch (e: RuntimeException) {
                            null
                        }
                        if (plan != null) {
                            if (found.compareAndSet(null, plan)) done.set(true)
                            break
                        }
                        // Enough restarts at this size have failed: very likely there is
                        // no such plan, and the time is better left unspent.
                        if (++failures >= maxFailedRestarts) break
                    }
                }
            }
            pool.shutdown()
            val wait = (deadlineNanos - System.nanoTime()).coerceAtLeast(0) + 1_000_000_000L
            pool.awaitTermination(wait, TimeUnit.NANOSECONDS)
        } finally {
            done.set(true)
            pool.shutdownNow()
        }
        return found.get()
    }

    /** One thread's restarts: its own simulator, random numbers and scratch. */
    private inner class Walker(private val sim: Detonation, val rng: Random) {
        // The board going into each detonation of the current plan, and the penalty
        // run up before it; entry r is what round r starts from.
        private var before = arrayOfNulls<BombBoard>(0)
        private var penaltyBefore = IntArray(0)
        private var trialBefore = arrayOfNulls<BombBoard>(0)
        private var trialPenalty = IntArray(0)

        fun anneal(
            split: IntArray,
            seed: List<PlannedRound>?,
            deadlineNanos: Long,
            done: AtomicBoolean,
            stop: () -> Boolean,
        ): List<PlannedRound>? {
            val rounds = start(split, seed)
            val count = rounds.size
            before = arrayOfNulls(count + 1)
            penaltyBefore = IntArray(count + 1)
            trialBefore = arrayOfNulls(count + 1)
            trialPenalty = IntArray(count + 1)
            before[0] = board
            var current = evaluate(rounds, 0, before, penaltyBefore)
            for (i in 0 until ITERATIONS) {
                if (current == 0) return verified(rounds)
                if (i % 512 == 0 && (done.get() || stop() || System.nanoTime() > deadlineNanos)) return null
                val temperature = START_TEMPERATURE * (1.0 - i.toDouble() / ITERATIONS) + END_TEMPERATURE
                val r = rng.nextInt(count)
                val m = rng.nextInt(rounds[r].size)
                val old = rounds[r][m]
                rounds[r][m] = propose(old, r)
                for (k in 0..r) {
                    trialBefore[k] = before[k]
                    trialPenalty[k] = penaltyBefore[k]
                }
                val next = evaluate(rounds, r, trialBefore, trialPenalty)
                if (next <= current || rng.nextDouble() < exp((current - next) / temperature)) {
                    current = next
                    val swapB = before
                    before = trialBefore
                    trialBefore = swapB
                    val swapP = penaltyBefore
                    penaltyBefore = trialPenalty
                    trialPenalty = swapP
                } else {
                    rounds[r][m] = old
                }
            }
            return if (current == 0) verified(rounds) else null
        }

        /**
         * A first plan of [split] mines a round: from [seed]'s own mines, round for round,
         * where there is a seed and it has them, the rest at random.
         */
        private fun start(split: IntArray, seed: List<PlannedRound>?): Array<IntArray> =
            Array(split.size) { r ->
                val cells = if (r == 0) firstRoundCells else laterRoundCells
                val own = seed?.getOrNull(r)?.mines?.toMutableList()?.apply { shuffle(rng) }
                IntArray(split[r]) { i -> own?.getOrNull(i) ?: cells[rng.nextInt(cells.size)] }
            }

        /** Somewhere else for a mine of round [r] now on [cell]. */
        private fun propose(cell: Int, r: Int): Int {
            val roll = rng.nextDouble()
            if (roll < AIMED_MOVES && sightOf.isNotEmpty()) {
                val sight = sightOf[rng.nextInt(sightOf.size)]
                return sight[rng.nextInt(sight.size)]
            }
            if (roll < AIMED_MOVES + NEAR_MOVES) {
                val col = (board.colOf(cell) + rng.nextInt(-2, 3)).coerceIn(0, board.cols - 1)
                val row = (board.rowOf(cell) + rng.nextInt(-1, 2)).coerceIn(0, board.rows - 1)
                return board.index(col, row)
            }
            val cells = if (r == 0) firstRoundCells else laterRoundCells
            return cells[rng.nextInt(cells.size)]
        }

        /**
         * Hit points left standing at the end, plus penalties: a red hit or a mine where
         * none can go priced above any amount of progress, a same-step tie a little above
         * none. Fires from round [from] on; [boards] and [penalties] already hold what
         * every earlier round leaves, and are filled in for the rest.
         */
        private fun evaluate(rounds: Array<IntArray>, from: Int, boards: Array<BombBoard?>, penalties: IntArray): Int {
            // Every round is carried through, whatever is wrong with an earlier one, so
            // the boards each round starts from are always there for the next move.
            for (r in from until rounds.size) {
                val b = boards[r]!!
                val mines = rounds[r]
                var penalty = penalties[r]
                var bad = hasDuplicates(mines)
                for (m in mines) if (!b.isPlaceable(m)) bad = true
                if (bad) {
                    boards[r + 1] = b
                    penalties[r + 1] = penalty + BAD_CELL
                    continue
                }
                val result = sim.fire(b, mines)
                if (result.losesGame) penalty += HAZARD
                if (result.contested > 0) penalty += TIE
                boards[r + 1] = b.afterDetonation(result.damage, mines)
                penalties[r + 1] = penalty
            }
            return boards[rounds.size]!!.remainingHitPoints + penalties[rounds.size]
        }

        private fun verified(rounds: Array<IntArray>): List<PlannedRound>? = verify(sim, rounds.toList())
    }

    /** The plan as rounds, if every round is settled and the board ends clear; null if not. */
    private fun verify(sim: Detonation, rounds: List<IntArray>): List<PlannedRound>? {
        var b = board
        val out = ArrayList<PlannedRound>()
        for (mines in rounds) {
            if (mines.isEmpty()) continue
            if (mines.any { !b.isPlaceable(it) } || hasDuplicates(mines)) return null
            val sorted = mines.sortedArray()
            val result = sim.settled(b, sorted) ?: return null
            val cleared = b.liveTargets().filter { result.damage[it] >= b.hp[it] }.toIntArray()
            out.add(PlannedRound(sorted, result.damage.copyOf(), cleared))
            b = b.afterDetonation(result.damage, sorted)
        }
        return if (b.isCleared) out else null
    }

    /** One detonation for every third restart, otherwise two -- or three, where allowed. */
    private fun mixedSplit(total: Int, maxRounds: Int, n: Int, rng: Random): IntArray = when {
        maxRounds <= 1 || total < 2 || n % 3 == 0 -> intArrayOf(total)
        maxRounds >= 3 && total >= 3 && n % 3 == 2 -> composition(total, 3, rng)
        else -> composition(total, 2, rng)
    }

    /** [total] mines over [parts] rounds, each at least one, split at random. */
    private fun composition(total: Int, parts: Int, rng: Random): IntArray {
        val cuts = (1 until total).shuffled(rng).take(parts - 1).sorted()
        val bounds = listOf(0) + cuts + total
        return IntArray(parts) { bounds[it + 1] - bounds[it] }
    }

    private fun hasDuplicates(mines: IntArray): Boolean {
        for (i in mines.indices) for (j in i + 1 until mines.size) if (mines[i] == mines[j]) return true
        return false
    }

    companion object {
        /** All but one core, for the screen, and no more than six. */
        fun defaultThreads(): Int = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 6)

        /** Moves per restart. */
        const val ITERATIONS = 40_000
        const val START_TEMPERATURE = 3.0
        const val END_TEMPERATURE = 0.05

        /** Shares of moves aimed at a cell in sight of some button, and a cell or two along. */
        const val AIMED_MOVES = 0.4
        const val NEAR_MOVES = 0.3

        /** Restarts a thread gives one plan size before deciding there is none. */
        const val MAX_FAILED_RESTARTS = 12

        const val BAD_CELL = 1000
        const val HAZARD = 500
        const val TIE = 5
    }
}
