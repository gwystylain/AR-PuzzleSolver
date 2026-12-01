package com.puzzlesolver.app.mines

import android.util.Log
import com.puzzlesolver.core.puzzle.bombs.BombPlan
import com.puzzlesolver.core.puzzle.bombs.BudgetOutcome
import com.puzzlesolver.core.puzzle.bombs.BudgetPlanner
import com.puzzlesolver.core.puzzle.bombs.ScannedWall
import com.puzzlesolver.spell.MinesBoard
import com.puzzlesolver.spell.MinesPlan
import com.puzzlesolver.spell.client.Room
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The host's phone works out the plan for its Mines lobby, and sends it to everyone.
 *
 * One phone plans, not every phone: the search is random and runs on several threads, so two
 * phones planning the same board could each find a different plan of the same size, and the
 * team would be looking at two answers. The host has the board first, having scanned it.
 *
 * Nothing is planned until the round's budget is set -- the room gives a number of mines, and
 * what is worth knowing is how few detonations they can be spent in ([BudgetPlanner]). Every
 * correction and every change of budget makes a new revision of the lobby, and a plan says
 * which revision it answers, so the server keeps only the plan for the board as it stands;
 * here, a new revision stops the search for the old one and starts again.
 *
 * **Only the final plan is sent.** The team starts pressing buttons as soon as a plan is on
 * screen, so a plan that a better one could replace a few seconds later is worse than none:
 * the lobby says a plan is being worked out until the search has finished, and then shows
 * the one it settled on.
 */
class MinesLobbyPlanner(
    /** Sends a plan to the lobby. */
    private val publish: (MinesPlan) -> Unit,
    /** Notes a plan in the scan's own record. */
    private val record: (String) -> Unit = {},
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    /** The revision being planned for, or -1; read by the search to know when to stop. */
    @Volatile
    private var planning = -1L

    /**
     * The lobby and revision a plan was last sent for. A revision is planned once: between
     * sending its plan and the server taking it in, the lobby shows no plan, and planning
     * it again then would put a second, different plan in front of a team already pressing
     * the first (seen on the phone, 2026-12-01).
     */
    @Volatile
    private var sent: Pair<String, Long>? = null

    /** Called with the lobby whenever it changes, on the main thread. */
    fun onRoom(room: Room?) {
        val board = room?.minesBoard
        val budget = room?.budget
        val ready = room != null && room.isHost && room.seated && room.minesCurrent && board != null && budget != null
        if (!ready) {
            // Out of the lobby, no longer its host, or nothing to plan yet. A change of this
            // phone's on its way to the server is not "nothing": the revision after it comes.
            if (room == null || !room.isHost || board == null || budget == null) stop()
            return
        }
        val rev = room!!.minesRev
        val plan = room.minesPlan
        if (plan != null && plan.rev == rev) {
            // Planned already, here or by a host before this one, and a plan is final.
            if (planning == rev) stop()
            return
        }
        if (sent == room.lobby to rev) return
        if (planning == rev) return
        stop()
        planning = rev
        val lobby = room.lobby
        job = scope.launch { plan(lobby, rev, board!!, budget!!) }
    }

    fun stop() {
        planning = -1L
        job?.cancel()
        job = null
    }

    fun release() {
        stop()
        scope.cancel()
    }

    private fun plan(lobby: String, rev: Long, text: String, budget: Int) {
        val wall = ScannedWall.parse(text.replace(MinesBoard.ROW_BREAK, '\n'))
        val board = wall.toBombBoard()
        val started = System.nanoTime()
        Log.i(TAG, "planning revision $rev within $budget mines")
        val outcome = BudgetPlanner().plan(board, budget, started + PLAN_NANOS, stop = { planning != rev })
        if (planning != rev) return
        val final = toPlan(rev, outcome)
        Log.i(TAG, "revision $rev: ${final.note} (%.1fs)".format((System.nanoTime() - started) / 1e9))
        record(describe(wall, final))
        sent = lobby to rev // before it goes: the lobby changes as soon as it does
        publish(final)
        planning = -1L
    }

    private fun toPlan(rev: Long, outcome: BudgetOutcome): MinesPlan = when (outcome) {
        is BudgetOutcome.Within -> MinesPlan(rev, rounds(outcome.plan), within(outcome.plan, outcome.budget))
        is BudgetOutcome.Over -> {
            val cheapest = outcome.cheapest
            val note = if (cheapest == null) {
                "No plan: ${outcome.reason}. Check the board against the wall."
            } else {
                "No plan within ${outcome.budget} mines found. The fewest found is ${count(cheapest.totalMines, "mine")} " +
                    "in ${count(cheapest.roundCount, "detonation")}, shown here."
            }
            MinesPlan(rev, cheapest?.let { rounds(it) }.orEmpty(), note, within = false)
        }
    }

    private fun rounds(plan: BombPlan): List<List<Int>> = plan.rounds.map { round -> round.mines.sorted() }

    private fun within(plan: BombPlan, budget: Int): String =
        "${count(plan.roundCount, "detonation")}, ${plan.totalMines} of $budget mines"

    private fun count(n: Int, what: String) = "$n $what${if (n == 1) "" else "s"}"

    private fun describe(wall: ScannedWall, plan: MinesPlan): String = buildString {
        appendLine("== lobby plan, revision ${plan.rev}: ${plan.note}")
        append(wall.describe())
        plan.rounds.forEachIndexed { n, round ->
            appendLine("round ${n + 1}: " + round.joinToString { m -> "${m % wall.cols + 1},${m / wall.cols + 1}" })
        }
    }

    companion object {
        private const val TAG = "MinesLobby"

        /** How long the host's phone searches a board and budget before it settles. */
        const val PLAN_NANOS = 15_000_000_000L

        /**
         * A scanned wall as the lobby carries it: [MinesBoard]'s rows, with anything the scan
         * could not name -- never seen, or a colour the wall does not have -- as unknown.
         */
        fun boardText(wall: ScannedWall): String =
            wall.describe().trim().lines().joinToString(MinesBoard.ROW_BREAK.toString()) { row ->
                row.map { if (it in MinesBoard.CELLS) it else '#' }.joinToString("")
            }
    }
}
