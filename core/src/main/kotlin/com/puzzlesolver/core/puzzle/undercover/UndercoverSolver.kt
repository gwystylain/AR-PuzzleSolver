package com.puzzlesolver.core.puzzle.undercover

import com.puzzlesolver.core.puzzle.link.LinkColour
import kotlin.math.hypot

/**
 * Finds the shape by itself in the boards: every place its buttons, colour for colour, are lit
 * the same way.
 *
 * The room shows it once. A small shape can turn up again by chance -- four buttons in five
 * colours match a given place one time in 625, and six boards have some hundreds of places --
 * so every exact place is given rather than one picked and the others kept quiet.
 *
 * Looked for the way up it is shown first. Only when that finds nothing is it turned, and only
 * when that finds nothing either is a near miss offered, for what it is.
 */
object UndercoverSolver {

    enum class Fit {
        /** Every button the same, the way up it is shown. */
        EXACT,

        /** Every button the same, with the shape turned a quarter, a half or three quarters. */
        TURNED,

        /** The nearest there is, one button or more different: something was misread. */
        NEAR,
    }

    class Answer(
        /** The shape's cells on the wall. */
        val shape: List<Int>,
        /** Each place it was found, as cells on the wall, best first; all of the same [fit]. */
        val finds: List<List<Int>>,
        val fit: Fit,
        /** Buttons that differ, for [Fit.NEAR]. */
        val differences: Int,
        /** Places it fits this well in all, of which [finds] are the first few. */
        val total: Int,
    )

    /** The answer, or null when there is no shape on the wall or nothing like it in the boards. */
    fun solve(wall: UndercoverWall): Answer? {
        val shape = wall.shape
        if (shape.isEmpty()) return null
        val offsets = shape.map { Cell(it % wall.cols, it / wall.cols, it) }

        val upright = places(wall, offsets)
        exact(upright)?.let { return Answer(shape, it.take(MAX_FINDS), Fit.EXACT, 0, it.size) }

        val turned = (1..3).flatMap { quarters -> places(wall, offsets.map { it.turned(quarters) }) }
        exact(turned)?.let { return Answer(shape, it.take(MAX_FINDS), Fit.TURNED, 0, it.size) }

        val least = upright.minOfOrNull { it.differences } ?: return null
        if (least > maxOf(1, shape.size / 4)) return null
        val near = upright.filter { it.differences == least }.sortedBy { it.distance }
        return Answer(shape, near.take(MAX_NEAR).map { it.cells }, Fit.NEAR, least, near.size)
    }

    /** A button of the shape at ([x], [y]), and [source], its cell on the wall. */
    private class Cell(val x: Int, val y: Int, val source: Int) {
        fun turned(quarters: Int): Cell {
            var nx = x
            var ny = y
            repeat(quarters) { nx = -ny.also { ny = nx } }
            return Cell(nx, ny, source)
        }
    }

    private class Place(val cells: List<Int>, val differences: Int, val distance: Float)

    private fun exact(places: List<Place>): List<List<Int>>? =
        places.filter { it.differences == 0 }
            .sortedBy { it.distance }
            .map { it.cells }
            .distinctBy { it.toSet() }
            .ifEmpty { null }

    /** Every place in a board where all of the shape's buttons land on lit ones. */
    private fun places(wall: UndercoverWall, shape: List<Cell>): List<Place> {
        val minX = shape.minOf { it.x }
        val minY = shape.minOf { it.y }
        val width = shape.maxOf { it.x } - minX + 1
        val height = shape.maxOf { it.y } - minY + 1
        val out = ArrayList<Place>()
        for (board in wall.boards) {
            for (col in board.first..board.last - width + 1) {
                for (row in 0..wall.rows - height) {
                    var differences = 0
                    var distance = 0f
                    val cells = ArrayList<Int>(shape.size)
                    for (s in shape) {
                        val at = (row + s.y - minY) * wall.cols + col + s.x - minX
                        if (!wall.isLit(at)) break
                        cells.add(at)
                        val d = apart(wall, s.source, at)
                        distance += d
                        val named = wall.cells[at] != LinkColour.UNKNOWN && wall.cells[at] == wall.cells[s.source]
                        if (!named || d > SAME_NAME_APART) differences++
                    }
                    if (cells.size == shape.size) out.add(Place(cells, differences, distance / shape.size))
                }
            }
        }
        return out
    }

    /** How far apart two buttons' colours were read, on the chroma plane; 0 without a scan. */
    private fun apart(wall: UndercoverWall, a: Int, b: Int): Float {
        val c = wall.chroma ?: return 0f
        return hypot(c[a * 2] - c[b * 2], c[a * 2 + 1] - c[b * 2 + 1])
    }

    /** More places than this are not worth showing; the best are kept. */
    const val MAX_FINDS = 4

    private const val MAX_NEAR = 2

    /**
     * Two buttons given one name but read this far apart are two colours the names do not tell
     * apart. One colour's buttons spread 0.1 or so over a scan of the Link wall.
     */
    private const val SAME_NAME_APART = 0.35f
}
