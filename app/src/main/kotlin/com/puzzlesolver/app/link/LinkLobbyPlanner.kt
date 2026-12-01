package com.puzzlesolver.app.link

import android.util.Log
import com.puzzlesolver.core.puzzle.link.LinkPairer
import com.puzzlesolver.core.puzzle.link.LinkPairing
import com.puzzlesolver.core.puzzle.link.LinkTeamPlanner
import com.puzzlesolver.core.puzzle.link.LinkWall
import com.puzzlesolver.spell.LinkBoard
import com.puzzlesolver.spell.LinkPlan
import com.puzzlesolver.spell.LinkTurn
import com.puzzlesolver.spell.client.Room
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The host's phone works out who presses what for its Link lobby, and sends it to everyone.
 *
 * One phone plans, the host's: it has the board first, having scanned it, and the readings'
 * certainty with it, which pairs a misread panel better than the board's letters alone.
 * The plan depends on who is playing -- alone, two splitting every pair, or the host on the
 * easy walk and the rest taking turns ([LinkTeamPlanner]) -- so it is worked out again when
 * someone joins or leaves, until the host steps past the first pair. After that it stays as
 * it is, whoever comes or goes: the team is pressing it.
 */
class LinkLobbyPlanner(
    /** Sends a plan to the lobby. */
    private val publish: (LinkPlan) -> Unit,
    /** Notes a plan in the scan's own record. */
    private val record: (String) -> Unit = {},
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    /** What a plan is for: a board of a lobby, and the seats playing it, host first. */
    private data class Key(val lobby: String, val rev: Long, val players: List<Int>)

    @Volatile
    private var planning: Key? = null

    /** The last plan sent. Not planned again while the server takes it in. */
    @Volatile
    private var sent: Key? = null

    /**
     * The wall as this phone's scan read it, with how sure it was of each button -- used when
     * it is still the lobby's board, and kept up with the host's corrections.
     */
    @Volatile
    private var scanned: LinkWall? = null

    fun scanned(wall: LinkWall) {
        scanned = wall
    }

    /** The host has set a button by hand: their own reading changes with the lobby's board. */
    fun corrected(panel: Int, cell: Int, colour: Int) {
        val wall = scanned ?: return
        if (panel in wall.panels.indices) scanned = wall.withCell(panel, cell, colour)
    }

    /** Called with the lobby whenever it changes, on the main thread. */
    fun onRoom(room: Room?) {
        val board = room?.linkBoard
        if (room == null || !room.isHost || board == null) {
            stop()
            return
        }
        // A board of this phone's on its way: the revision it gets comes with the next state.
        if (!room.seated || !room.linkCurrent) return
        val team = teamOf(room)
        val rev = room.linkRev
        val plan = room.linkPlan
        // Planned already for this board and team -- or for this board and the team as it
        // was when the first pair was pressed.
        if (plan != null && plan.rev == rev && (plan.players == team || room.linkStep > 0)) {
            if (planning?.rev == rev) stop()
            return
        }
        val key = Key(room.lobby, rev, team)
        if (sent == key || planning == key) return
        stop()
        planning = key
        job = scope.launch { plan(key, board) }
    }

    fun stop() {
        planning = null
        job?.cancel()
        job = null
    }

    fun release() {
        stop()
        scope.cancel()
    }

    private fun plan(key: Key, text: String) {
        val started = System.nanoTime()
        val own = scanned?.takeIf { boardText(it) == text }
        val wall = own ?: try {
            LinkWall.parse(text)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "board of revision ${key.rev} does not read: ${e.message}")
            return
        }
        val pairing = LinkPairer.pair(wall)
        val team = LinkTeamPlanner.plan(wall, pairing, key.players.size)
        if (planning != key) return
        val turns = team.turns.map { LinkTurn(it.hostPanel, it.otherPanel, key.players[it.by]) }
        val note = note(key.players, team)
        val plan = LinkPlan(key.rev, key.players, turns, note.take(LinkBoard.MAX_NOTE))
        Log.i(TAG, "revision ${key.rev} for ${key.players.size}: $note (%.0f ms, %s)".format((System.nanoTime() - started) / 1e6, if (own != null) "own reading" else "board text"))
        warnings(wall, pairing).forEach { Log.w(TAG, it) }
        record(describe(wall, pairing, plan))
        sent = key // before it goes: the lobby changes as soon as it does
        publish(plan)
        planning = null
    }

    private fun note(players: List<Int>, team: LinkTeamPlanner.Plan): String =
        players.indices.joinToString(", ") { role ->
            "P${players[role]} walks %.0f".format(team.walks.getOrElse(role) { 0f })
        }

    private fun warnings(wall: LinkWall, pairing: LinkPairing): List<String> = buildList {
        if (pairing.unpaired.isNotEmpty()) {
            add("No twin for ${pairing.unpaired.joinToString { wall.label(it) }}: the panel count is odd, so a panel was missed or misread.")
        }
        val doubtful = pairing.pairs.filter { pairing.differences[it[0]] > 0 }
        if (doubtful.isNotEmpty()) {
            add("Not exact twins: " + doubtful.joinToString { "${wall.label(it[0])}/${wall.label(it[1])}" })
        }
    }

    private fun describe(wall: LinkWall, pairing: LinkPairing, plan: LinkPlan): String = buildString {
        appendLine("== lobby plan, revision ${plan.rev}, players ${plan.players.joinToString { "P$it" }}: ${plan.note}")
        append(wall.describe())
        warnings(wall, pairing).forEach { appendLine("warning: $it") }
        plan.turns.forEachIndexed { n, t ->
            appendLine("turn ${n + 1}: P${plan.players[0]} ${wall.label(t.host)}, P${t.by} ${wall.label(t.other)}")
        }
        appendLine()
    }

    companion object {
        private const val TAG = "LinkLobby"

        /** The lobby's board for a wall: [LinkWall.describe]'s rows joined by [LinkBoard.ROW_BREAK]. */
        fun boardText(wall: LinkWall): String =
            wall.describe().trim().lines().joinToString(LinkBoard.ROW_BREAK.toString())

        /** Who plays, in their roles: the host first, then everyone else by seat. */
        fun teamOf(room: Room): List<Int> {
            val others = room.players.map { it.id }.filter { it != room.host }.sorted()
            return listOf(room.host) + others
        }
    }
}
