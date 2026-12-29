package com.puzzlesolver.core.puzzle.undercover

import com.puzzlesolver.core.puzzle.link.LinkColour
import kotlin.math.abs

/**
 * An Undercover wall as read: a grid of buttons, each lit in one of [LinkColour]'s colours or
 * dark. The middle of the wall holds one small shape by itself, dark all round it, and either
 * side of it are boards of buttons in what look like random colours -- three a side.
 *
 * Nothing here assumes how big a board is or how many there are: a board is a stretch of
 * columns with anything lit in it, and the dark columns between are what divides the wall.
 */
class UndercoverWall(
    val cols: Int,
    val rows: Int,
    /** Row by row: a [LinkColour], [LinkColour.UNKNOWN] for lit but not named, or [DARK]. */
    val cells: IntArray,
    /**
     * Each button's mean place on the chroma plane, x then y, when it came from a scan: two
     * buttons can share a name and still plainly differ, if the room lights a colour the five
     * names do not cover.
     */
    val chroma: FloatArray? = null,
) {
    init {
        require(cells.size == cols * rows) { "${cells.size} cells for $cols by $rows" }
    }

    /** Columns [first]..[last] with something lit in every one, and nothing lit either side. */
    class Section(val first: Int, val last: Int, val lit: Int) {
        val width: Int get() = last - first + 1
        operator fun contains(col: Int): Boolean = col in first..last
    }

    fun at(col: Int, row: Int): Int = if (col in 0 until cols && row in 0 until rows) cells[row * cols + col] else DARK

    fun isLit(cell: Int): Boolean = cells[cell] != DARK

    val sections: List<Section> by lazy {
        val out = ArrayList<Section>()
        var from = -1
        var lit = 0
        for (c in 0..cols) {
            val here = if (c < cols) (0 until rows).count { at(c, it) != DARK } else 0
            if (here > 0) {
                if (from < 0) from = c
                lit += here
            } else if (from >= 0) {
                out.add(Section(from, c - 1, lit))
                from = -1
                lit = 0
            }
        }
        out
    }

    /**
     * The shape by itself, or null when there is none to be seen. It has far fewer buttons
     * than a board and a board on both sides; of several like that, the one with the boards
     * shared out most evenly round it, since it is in the middle of the wall.
     */
    val shapeSection: Section? by lazy {
        val biggest = sections.maxOfOrNull { it.lit } ?: 0
        fun isBoard(s: Section) = s.lit > MAX_SHAPE && s.lit * 3 >= biggest
        sections
            .filter { s -> s.lit in MIN_SHAPE..MAX_SHAPE && s.width <= MAX_SHAPE_WIDTH && s.lit * 3 <= biggest }
            .map { s -> Triple(s, sections.count { isBoard(it) && it.last < s.first }, sections.count { isBoard(it) && it.first > s.last }) }
            .filter { (_, left, right) -> left > 0 && right > 0 }
            .minByOrNull { (_, left, right) -> abs(left - right) }
            ?.first
    }

    /** The boards, left to right: every section but the shape's and stray lights too few to be one. */
    val boards: List<Section> by lazy {
        val biggest = sections.maxOfOrNull { it.lit } ?: 0
        sections.filter { it !== shapeSection && it.lit * 6 >= biggest }
    }

    /** The shape's cells, row by row; empty when it was not seen. */
    val shape: List<Int> by lazy {
        val s = shapeSection ?: return@lazy emptyList()
        cells.indices.filter { it % cols in s && isLit(it) }
    }

    /** Rows of letters, `.` for dark and `?` for lit but not named. */
    fun describe(): String = buildString {
        for (r in 0 until rows) {
            for (c in 0 until cols) append(letter(cells[r * cols + c]))
            append('\n')
        }
    }

    companion object {
        const val DARK = -2

        /** Buttons a shape may have. A Tetris piece is four; this leaves room either way. */
        const val MIN_SHAPE = 2
        const val MAX_SHAPE = 12
        const val MAX_SHAPE_WIDTH = 7

        fun letter(colour: Int): Char = if (colour == DARK) '.' else LinkColour.letter(colour)

        /** The wall [describe] wrote, its rows separated by line breaks or `/`. */
        fun parse(text: String): UndercoverWall {
            val lines = text.split('\n', '/').map { it.trim() }.filter { it.isNotEmpty() }
            require(lines.isNotEmpty()) { "no rows" }
            val cols = lines[0].length
            require(lines.all { it.length == cols }) { "rows of different lengths" }
            val cells = IntArray(cols * lines.size)
            for ((r, line) in lines.withIndex()) for ((c, ch) in line.withIndex()) {
                val colour = LinkColour.fromLetter(ch)
                require(ch == '.' || ch == '?' || colour >= 0) { "'$ch' is not a button" }
                cells[r * cols + c] = if (ch == '.') DARK else colour
            }
            return UndercoverWall(cols, lines.size, cells)
        }
    }
}
