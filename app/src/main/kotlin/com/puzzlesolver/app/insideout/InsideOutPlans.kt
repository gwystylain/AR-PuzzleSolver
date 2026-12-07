package com.puzzlesolver.app.insideout

import com.puzzlesolver.core.puzzle.insideout.InsideOutPlan
import com.puzzlesolver.core.puzzle.insideout.InsideOutPlanner
import com.puzzlesolver.core.puzzle.insideout.InsideOutRoom
import com.puzzlesolver.core.puzzle.insideout.InsideOutTiming
import com.puzzlesolver.spell.InsideOutBoard

/**
 * Inside Out's lobby board, as the planner takes it, and the plan for it.
 *
 * Every phone in the lobby plans for itself from the board it has -- the planner gives the
 * same plan for the same board on any phone -- so nothing but the board is sent. A colour is
 * a player: the first [InsideOutBoard.pool] colour is player 0, and so on.
 */
object InsideOutPlans {
    private val planner by lazy { InsideOutPlanner(InsideOutTiming()) }

    /** The room's walls, a name each display is called by: N, E1, E2, S1, S2, S3, W1, W2, clockwise. */
    val NAMES: List<String> = run {
        val seen = HashMap<InsideOutRoom.Wall, Int>()
        val counts = InsideOutRoom.WALLS.groupingBy { it }.eachCount()
        InsideOutRoom.WALLS.map { wall ->
            val n = seen.merge(wall, 1, Int::plus)!!
            val letter = wall.name.first().toString()
            if (counts.getValue(wall) == 1) letter else "$letter$n"
        }
    }

    /** Where each display is, in words, for a player standing in the room. */
    val WHERE: List<String> = listOf(
        "North wall",
        "East wall, north end",
        "East wall, south end",
        "South wall, east end",
        "South wall, middle",
        "South wall, west end",
        "West wall, south end",
        "West wall, north end",
    )

    init {
        check(InsideOutRoom.DISPLAYS == InsideOutBoard.DISPLAYS && InsideOutRoom.RINGS == InsideOutBoard.RINGS)
        check(WHERE.size == InsideOutRoom.DISPLAYS)
    }

    /**
     * [board]'s bands as the planner takes them, with [players] playing: each display's bands
     * inner first, a player for each colour, [InsideOutPlanner.OFF] for a dark band or one left
     * unset -- a band the round does not use. Null while any display is not set at all, or a
     * band is a colour not in play.
     */
    fun rings(board: List<String>, players: Int): List<List<Int>>? {
        if (!InsideOutBoard.complete(board)) return null
        val pool = InsideOutBoard.pool(players)
        return board.map { display ->
            display.map { band ->
                when (band) {
                    InsideOutBoard.OFF, InsideOutBoard.UNSET -> InsideOutPlanner.OFF
                    else -> pool.indexOf(band).takeIf { it >= 0 } ?: return null
                }
            }
        }
    }

    /**
     * The plan for [board], or null until every display is set. Under a second's work on a
     * phone: 0.4-0.7 s on the test phone.
     */
    fun plan(board: List<String>, players: Int): InsideOutPlan? {
        val rings = rings(board, players) ?: return null
        return planner.plan(rings, InsideOutBoard.pool(players).length)
    }
}
