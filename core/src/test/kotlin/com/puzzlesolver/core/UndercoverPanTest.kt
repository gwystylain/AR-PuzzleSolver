package com.puzzlesolver.core

import com.puzzlesolver.core.image.RgbImage
import com.puzzlesolver.core.puzzle.undercover.UndercoverScanner
import com.puzzlesolver.core.puzzle.undercover.UndercoverSolver
import com.puzzlesolver.core.puzzle.undercover.UndercoverWall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Whole pans of a rendered Undercover wall through the scanner: three boards of random colours,
 * the shape, three more boards, on the room's seven rows of sixty-odd buttons.
 *
 * Rendered as [LinkPanTest] renders the Link wall, because nobody has pointed the phone at this
 * one yet. What stands in for the room is [UndercoverReplay], which reads the Link wall's own
 * scans; what is only guessed at here is the layout.
 */
class UndercoverPanTest {

    /** LED faces at the preset, as the gem and mines walls measured them. */
    private val room = mapOf(
        'R' to intArrayOf(240, 28, 60), 'Y' to intArrayOf(235, 215, 50), 'G' to intArrayOf(40, 232, 110),
        'B' to intArrayOf(40, 160, 245), 'P' to intArrayOf(175, 45, 235),
    )

    /** 2026-11-24's white balance, which put yellow on top of green. */
    private val tinted = mapOf(
        'R' to intArrayOf(205, 30, 45), 'Y' to intArrayOf(176, 235, 212), 'G' to intArrayOf(35, 232, 222),
        'B' to intArrayOf(40, 150, 250), 'P' to intArrayOf(165, 60, 235),
    )

    private val pieces = listOf(
        listOf(0 to 0, 0 to 1, 0 to 2, 1 to 2), // L
        listOf(0 to 0, 1 to 0, 2 to 0, 1 to 1), // T
        listOf(1 to 0, 2 to 0, 0 to 1, 1 to 1), // S
        listOf(0 to 0, 1 to 0, 0 to 1, 1 to 1), // O
        listOf(0 to 0, 1 to 0, 2 to 0, 3 to 0), // I
    )

    private class Made(val rows: List<String>, val hidden: Set<Int>)

    /**
     * A wall whose shape is copied out of one of its boards, so it is hidden at least there.
     * [gap] dark columns between boards, [clear] either side of the shape.
     */
    private fun make(seed: Int, colours: String = "RYGBP", width: Int = 9, gap: Int = 1, clear: Int = 2): Made {
        val random = Random(seed)
        val piece = pieces[seed.mod(pieces.size)]
        val across = piece.maxOf { it.first } + 1
        val down = piece.maxOf { it.second } + 1
        val starts = ArrayList<Int>()
        var x = 0
        for (b in 0 until 6) {
            starts.add(x)
            x += width + if (b == 2) clear * 2 + across else if (b == 5) 0 else gap
        }
        val grid = Array(ROWS) { CharArray(x) { '.' } }
        for (s in starts) for (r in 0 until ROWS) for (c in s until s + width) grid[r][c] = colours[random.nextInt(colours.length)]
        val fromCol = starts[random.nextInt(6)] + random.nextInt(width - across + 1)
        val fromRow = random.nextInt(ROWS - down + 1)
        val toCol = starts[2] + width + clear
        val hidden = HashSet<Int>()
        for ((dx, dy) in piece) {
            grid[2 + dy][toCol + dx] = grid[fromRow + dy][fromCol + dx]
            hidden.add((fromRow + dy) * x + fromCol + dx)
        }
        return Made(grid.map { String(it) }, hidden)
    }

    private class Camera(val pitch: Float = 50f, val roll: Float = 0.05f, val bow: Float = 0.6f, val perspective: Float = 0.12f)

    private fun render(rows: List<String>, colours: Map<Char, IntArray>, camera: Camera, camX: Float, camY: Float, random: Random, into: RgbImage, dark: Boolean) {
        val w = into.width
        val h = into.height
        val acc = FloatArray(w * h * 3)
        if (!dark) for ((by, line) in rows.withIndex()) for ((bx, ch) in line.withIndex()) {
            val c = colours[ch] ?: continue
            var u = (bx - camX) * camera.pitch
            var v = (by - camY) * camera.pitch
            val s = 1f + camera.perspective * u / w
            u *= s
            v = v * s + camera.bow * camera.pitch * (u / (w / 2f)) * (u / (w / 2f))
            val x = w / 2f + u * cos(camera.roll) - v * sin(camera.roll)
            val y = h / 2f + u * sin(camera.roll) + v * cos(camera.roll)
            val p = camera.pitch * s
            if (x < -p || y < -p || x > w + p || y > h + p) continue
            val face = p * 0.26f
            for (yy in (y - p * 0.6f).toInt().coerceAtLeast(0)..(y + p * 0.6f).toInt().coerceAtMost(h - 1)) {
                for (xx in (x - p * 0.6f).toInt().coerceAtLeast(0)..(x + p * 0.6f).toInt().coerceAtMost(w - 1)) {
                    val d = hypot(xx - x, yy - y)
                    val a = if (d <= face) 1f else 0.22f * exp(-((d - face) / (p * 0.12f)).let { it * it })
                    if (a < 0.01f) continue
                    for (k in 0..2) acc[(yy * w + xx) * 3 + k] += c[k] * a
                }
            }
        }
        for (i in acc.indices) into.data[i] = (4f + acc[i] + random.nextInt(-4, 5)).roundToInt().coerceIn(0, 255).toByte()
    }

    /** Pans the wall end to end, at a varying speed, and checks all of it was read and the shape found. */
    private fun reads(
        made: Made, colours: Map<Char, IntArray> = room, camera: Camera = Camera(), speed: Float = 0.3f,
        blackout: ClosedFloatingPointRange<Float>? = null, leftwards: Boolean = false, unique: Boolean = true,
    ) {
        val random = Random(made.rows.hashCode())
        val scanner = UndercoverScanner()
        val frame = RgbImage(960, 540)
        val length = made.rows[0].length
        var along = -3f
        var t = 0L
        var foundAt = Float.NaN
        var progress: UndercoverScanner.Progress? = null
        while (along < length + 3f && progress?.phase != UndercoverScanner.Phase.DONE) {
            val camX = if (leftwards) length - along else along
            val dark = blackout != null && along in blackout
            render(made.rows, colours, camera, camX, ROWS / 2f - 0.5f + 0.3f * sin(t / 4e8f), random, frame, dark)
            progress = scanner.offer(frame, t)
            if (progress.found && foundAt.isNaN()) foundAt = along
            along += speed * (0.6f + 0.8f * random.nextFloat())
            t += 33_000_000L
        }
        val wall = scanner.result()!!
        println("${progress!!.message}; found with the camera at column %.0f of $length".format(foundAt))
        assertEquals(made.rows.joinToString("\n"), wall.describe().trim())
        assertEquals(UndercoverScanner.Phase.DONE, progress.phase)
        assertEquals(6, wall.boards.size)
        val answer = UndercoverSolver.solve(wall)!!
        assertEquals(UndercoverSolver.Fit.EXACT, answer.fit)
        // In one or two colours the shape is all over the boards, and only a few are listed.
        if (unique) assertTrue("hidden at ${made.hidden}, found at ${answer.finds}", answer.finds.any { it.toSet() == made.hidden })
    }

    @Test
    fun `every piece is found, panning either way`() {
        (0 until 6).toList().parallelStream().forEach { reads(make(it), leftwards = it % 2 == 1) }
    }

    @Test
    fun `other layouts read as well, none of them being known`() {
        listOf(
            { reads(make(11, width = 8, gap = 2, clear = 3)) },
            { reads(make(12, width = 7, gap = 1, clear = 1)) },
            { reads(make(13, width = 10, gap = 1, clear = 4)) },
        ).parallelStream().forEach { it() }
    }

    @Test
    fun `a tinted white balance, a strong roll and bow, and a fast pan`() {
        listOf(
            { reads(make(21), colours = tinted) },
            { reads(make(22), camera = Camera(pitch = 46f, roll = -0.12f, bow = 1.1f, perspective = 0.2f)) },
            { reads(make(23), speed = 0.7f) },
        ).parallelStream().forEach { it() }
    }

    @Test
    fun `losing the picture mid-pan is found again by the colours`() {
        reads(make(31), blackout = 14f..20f)
    }

    @Test
    fun `two colours only, where a board slid along itself half agrees`() {
        reads(make(41, colours = "RB"), unique = false)
    }

    @Test
    fun `boards of one colour are followed by the pan alone`() {
        reads(make(42, colours = "RRRRRRRRB"), unique = false)
    }

    private companion object {
        const val ROWS = 7
    }
}
