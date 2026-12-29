package com.puzzlesolver.core.puzzle.insideout

import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * The Inside Out room: eight displays round the walls, each framed by bands of light, every
 * band one player's colour. Hitting a display clears its outermost band still lit, and only
 * the player of that band's colour may: a display whose outer band is blue waits for the blue
 * player, however many red bands lie inside it. (The user's correction, 2026-12-29: it was
 * first taken to be the other way about.)
 *
 * The walls, as the user described them on 2026-12-07: one display on the north wall, two on
 * the east, three on the south, two on the west. They are numbered clockwise from the north
 * one: 1 north; 2 and 3 east, north to south; 4, 5 and 6 south, east to west; 7 and 8 west,
 * south to north. So neighbours in number are neighbours in the room, and 8 is beside 1.
 */
object InsideOutRoom {
    const val DISPLAYS = 8

    /** Bands round each display, as the Spot photos of the same displays show. */
    const val RINGS = 5

    enum class Wall { NORTH, EAST, SOUTH, WEST }

    /** Each display's wall, by number from 0. */
    val WALLS: List<Wall> = listOf(
        Wall.NORTH,
        Wall.EAST, Wall.EAST,
        Wall.SOUTH, Wall.SOUTH, Wall.SOUTH,
        Wall.WEST, Wall.WEST,
    )

    /**
     * Where each display is on its wall, as a fraction of the room from its south-west corner:
     * x east, y north. Spread evenly along each wall. The room is taken to be square; nobody
     * has measured it.
     */
    val PLACES: List<Place> = listOf(
        Place(0.5, 1.0),
        Place(1.0, 2.0 / 3), Place(1.0, 1.0 / 3),
        Place(0.75, 0.0), Place(0.5, 0.0), Place(0.25, 0.0),
        Place(0.0, 1.0 / 3), Place(0.0, 2.0 / 3),
    )

    /** A spot in the room, as a fraction of its side from the south-west corner. */
    data class Place(val x: Double, val y: Double)
}

/**
 * How long things take in the room, which is what the plan makes short: a hit, and the walk
 * between two displays. Guesses until someone times the room -- the room's size above all;
 * every time is in tenths of a second so the planner works in whole numbers.
 */
data class InsideOutTiming(
    /** The side of the (square) room. */
    val roomMetres: Double = 5.0,
    /** A brisk walk; nobody runs into a wall of lights twice. */
    val walkMetresPerSecond: Double = 1.5,
    /** One hit, and the band going dark before the next. */
    val hitSeconds: Double = 1.0,
    /** How far in front of its wall a player stands to hit a display. */
    val standOffMetres: Double = 0.5,
) {
    /** One hit, in tenths of a second. */
    val hit: Int get() = (hitSeconds * 10).roundToInt().coerceAtLeast(1)

    /** The walk from each display to each other, in tenths of a second, between where a player stands at each. */
    fun walks(places: List<InsideOutRoom.Place> = InsideOutRoom.PLACES): Array<IntArray> {
        val off = standOffMetres / roomMetres
        val stands = places.map { p ->
            InsideOutRoom.Place(
                x = when { p.x <= 0.0 -> off; p.x >= 1.0 -> 1.0 - off; else -> p.x },
                y = when { p.y <= 0.0 -> off; p.y >= 1.0 -> 1.0 - off; else -> p.y },
            )
        }
        return Array(stands.size) { a ->
            IntArray(stands.size) { b ->
                val metres = hypot(stands[a].x - stands[b].x, stands[a].y - stands[b].y) * roomMetres
                (metres / walkMetresPerSecond * 10).roundToInt()
            }
        }
    }
}
