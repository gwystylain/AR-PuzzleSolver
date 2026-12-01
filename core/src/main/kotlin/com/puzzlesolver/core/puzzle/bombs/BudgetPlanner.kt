package com.puzzlesolver.core.puzzle.bombs

/** What [BudgetPlanner] found. */
sealed interface BudgetOutcome {
    /**
     * A plan inside the budget, in as few detonations as could be found. [fewestPossible] when
     * it is one detonation, or when fewer were searched to exhaustion on the planner's model --
     * which, the model being an under-count, is not a proof.
     */
    data class Within(val plan: BombPlan, val budget: Int, val fewestPossible: Boolean) : BudgetOutcome

    /** Nothing inside the budget was found; [cheapest] is the fewest mines that were, if any. */
    data class Over(val cheapest: BombPlan?, val budget: Int, val reason: String) : BudgetOutcome
}

/**
 * Plans a board for a number of mines the room has given: the fewest detonations that the
 * budget pays for, rather than the fewest mines.
 *
 * Mines are what the room counts, and a detonation is what costs time and risk -- each one is
 * the whole team pressing its buttons and then green -- so with mines to spare the useful
 * answer spends them to finish sooner. In order:
 *
 * 1. The fewest mines, as [BombPlanner] plans with every pass. If that fits the budget it is
 *    an answer already, in however many detonations it took, and it is reported at once.
 * 2. If it does not fit, [SimulatorSearch] looks for fewer until it does or the time is up.
 * 3. Then one detonation fewer at a time, down to one: the exact single-detonation pass for
 *    one, and for every count [SimulatorSearch.inRounds] with the whole budget to spend --
 *    spare mines make a plan easy to find -- and the mines that do nothing pruned after.
 *
 * Every plan comes out of [Detonation.settled], round by round.
 */
class BudgetPlanner(
    val maxRounds: Int = 5,
    val threads: Int = SimulatorSearch.defaultThreads(),
    /** A different random search of the same board, for measuring how often it finds a plan. */
    val salt: Long = 0,
) {
    /**
     * Plans [board] within [budget] mines before [deadlineNanos], or [stop]. Only the end of
     * the search is returned: a plan the team starts pressing must not then be bettered under
     * them, so there is no plan along the way.
     */
    fun plan(
        board: BombBoard,
        budget: Int,
        deadlineNanos: Long,
        stop: () -> Boolean = { false },
    ): BudgetOutcome {
        if (board.isCleared) {
            return BudgetOutcome.Within(BombPlan(emptyList(), provenMinimal = true), budget, fewestPossible = true)
        }
        val start = System.nanoTime()
        val span = (deadlineNanos - start).coerceAtLeast(0)
        // Held to a budget, a size that is hard to find is the one that matters, and the
        // answer is final once given: the search keeps restarting until the time is up
        // rather than deciding after a dozen failures a thread that there is no such plan.
        // (It gave up that way with half the time left on a wall where six mines do it,
        // 2026-12-01.)
        val search = SimulatorSearch(board, threads, maxFailedRestarts = Int.MAX_VALUE, salt = salt)

        // 1. The fewest mines the model's passes find, on a short slice of the time. Their
        // worth here is a plan to start from, and an answer at once on an easy board; left
        // a third of the time, they spent all of it proving the model could do no better
        // than nine on a wall the search then did in six (2026-11-30), every time.
        val first = BombPlanner(budget = board.remainingHitPoints.coerceAtLeast(1), maxRounds = 3)
            .plan(board, start + minOf(span / 10, FIRST_PASS_NANOS), stop)
        var cheapest = (first as? PlanOutcome.Found)?.plan
        if (cheapest == null) {
            val why = when (first) {
                is PlanOutcome.Impossible -> first.reason
                is PlanOutcome.Unfinished -> first.reason
                else -> "no plan"
            }
            return BudgetOutcome.Over(null, budget, why)
        }

        // 2. Fewer, until it fits.
        if (cheapest.totalMines > budget) {
            val floor = lowerBound(board)
            if (floor > budget) {
                return BudgetOutcome.Over(cheapest, budget, "the board needs at least $floor")
            }
            val fewer = search.below(cheapest.rounds, maxOf(floor, budget), maxRounds, deadlineNanos, stop)
            if (fewer != null) cheapest = BombPlan(fewer, provenMinimal = false)
            if (cheapest.totalMines > budget) {
                return BudgetOutcome.Over(cheapest, budget, "no plan within $budget mines found")
            }
        }

        // 3. Fewer detonations, the whole budget to spend.
        var best = BombPlan(search.pruned(cheapest.rounds), provenMinimal = false)
        if (best.roundCount <= 1) return BudgetOutcome.Within(best, budget, fewestPossible = true)
        var rounds = 1
        while (rounds < best.roundCount && System.nanoTime() < deadlineNanos && !stop()) {
            val found = fewerRounds(board, search, rounds, budget, deadlineNanos, stop)
            if (found != null && found.roundCount < best.roundCount) {
                best = found
                break
            }
            rounds++
        }
        return BudgetOutcome.Within(best, budget, fewestPossible = best.roundCount == 1)
    }

    /** A plan of at most [rounds] detonations within [budget] mines, or null. */
    private fun fewerRounds(
        board: BombBoard,
        search: SimulatorSearch,
        rounds: Int,
        budget: Int,
        deadlineNanos: Long,
        stop: () -> Boolean,
    ): BombPlan? {
        // The time left, shared out between this count and the larger ones still to try.
        val now = System.nanoTime()
        val slice = now + (deadlineNanos - now) / 2
        if (rounds == 1) {
            val exact = BombPlanner(budget = budget, maxRounds = 1).plan(board, minOf(slice, now + (slice - now) / 2), stop)
            val plan = (exact as? PlanOutcome.Found)?.plan
            if (plan != null && plan.roundCount == 1 && plan.totalMines <= budget) return plan
        }
        val found = search.inRounds(rounds, budget, slice, stop) ?: return null
        return BombPlan(found, provenMinimal = false).takeIf { it.totalMines <= budget }
    }

    private companion object {
        /** The most the model's passes get before the search on the real detonation. */
        const val FIRST_PASS_NANOS = 1_500_000_000L
    }

    private fun lowerBound(board: BombBoard): Int {
        var total = 0
        var worst = 0
        for (t in board.liveTargets()) {
            total += board.hp[t]
            if (board.hp[t] > worst) worst = board.hp[t]
        }
        return maxOf(worst, (total + Dir.COUNT - 1) / Dir.COUNT, 1)
    }
}
