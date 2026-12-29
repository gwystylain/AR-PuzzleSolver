package com.puzzlesolver.core.puzzle.undercover

import com.puzzlesolver.core.image.GrayImage
import com.puzzlesolver.core.image.RgbImage
import com.puzzlesolver.core.puzzle.gems.GemBlobDetector
import com.puzzlesolver.core.puzzle.link.LinkColour
import com.puzzlesolver.core.puzzle.link.LinkFrameReader
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Finds the lit buttons in one frame of the Undercover wall and gives each a place on a grid.
 *
 * The same camera and the same discs as Link ([LinkFrameReader]): at the LED-wall preset an
 * unlit button is black and a lit one a disc of its own colour. But where Link's discs come in
 * panels of nine, these come in boards of any size, so there is no pattern to fit. Instead the
 * grid is walked: discs a button apart are neighbours along a row or down a column, and a step
 * to a neighbour is one column or one row, whatever angle the curved wall is seen at there.
 *
 * Discs joined by such steps are a [Button.group] -- a board, or the shape by itself. Groups
 * have dark columns between them, counted from the spacing of the buttons either side. That
 * count can be out by one across a wide gap seen at an angle, which is why the scanner places
 * each group by itself.
 */
class UndercoverFrameReader {

    /** One lit button: where it is in the frame, on the frame's own grid, and its colour. */
    class Button(
        @JvmField val x: Float,
        @JvmField val y: Float,
        @JvmField val col: Int,
        @JvmField val row: Int,
        /** Which run of neighbours it belongs to. */
        @JvmField val group: Int,
        /** The spacing of the buttons round it, in pixels. */
        @JvmField val pitch: Float,
        /** Mean colour of its face, each channel over the brightest. */
        @JvmField val r: Float,
        @JvmField val g: Float,
        @JvmField val b: Float,
    ) {
        private val hue = LinkColour.hueOf(r, g, b)
        private val saturation = LinkColour.saturationOf(r, g, b)
        @JvmField val chromaX: Float = LinkColour.chromaX(hue, saturation)
        @JvmField val chromaY: Float = LinkColour.chromaY(hue, saturation)
    }

    class Result(
        val buttons: List<Button>,
        val groups: Int,
        val pitch: Float,
        /** Buttons of nothing lit between the outermost lit button and the frame's edge, each side. */
        val blankLeft: Float,
        val blankRight: Float,
        val report: String,
    )

    private val detector = GemBlobDetector(GemBlobDetector.Config(maxBlobs = 700))
    private var value: GrayImage? = null

    fun read(frame: RgbImage): Result {
        val w = frame.width
        val h = frame.height
        val v = value?.takeIf { it.width == w && it.height == h } ?: GrayImage(w, h).also { value = it }
        LinkFrameReader.brightest(frame, v)
        val found = detector.detect(v)
        val lit = found.filter {
            LinkFrameReader.meanAround(v, it.x, it.y, (it.radius * 0.5f).coerceAtLeast(1f)) >= LinkFrameReader.LIT_VALUE
        }
        fun nothing(why: String) = Result(emptyList(), 0, -1f, -1f, -1f, why)
        if (lit.size < MIN_DISCS) return nothing("${lit.size} lit buttons of ${found.size} discs")

        val n = lit.size
        val xs = FloatArray(n) { lit[it].x }
        val ys = FloatArray(n) { lit[it].y }
        val pitch = LinkFrameReader.medianNearest(xs, ys)
        if (pitch <= 0f) return nothing("no spacing to measure")
        val local = detector.localPitches(lit, pitch) ?: FloatArray(n) { pitch }

        // Every pair of discs about a button apart, and the frame's roll from all of them.
        val pairs = ArrayList<IntArray>()
        var c4 = 0.0
        var s4 = 0.0
        for (i in 0 until n) for (j in i + 1 until n) {
            val dx = xs[j] - xs[i]
            val dy = ys[j] - ys[i]
            val p = (local[i] + local[j]) / 2f
            val d = hypot(dx, dy)
            if (d < LinkFrameReader.MIN_STEP * p || d >= LinkFrameReader.LINK * p) continue
            pairs.add(intArrayOf(i, j))
            val a = 4 * atan2(dy.toDouble(), dx.toDouble())
            c4 += cos(a)
            s4 += sin(a)
        }
        val roll = (atan2(s4, c4) / 4).toFloat()
        val cr = cos(roll)
        val sr = sin(roll)

        // Each is a step along a row or down a column. One that could be either is a diagonal,
        // seen where the wall turns away and the columns close up, and is no step at all.
        val steps = ArrayList<Step>()
        val ux = FloatArray(n)
        val uy = FloatArray(n)
        val nu = IntArray(n)
        val vx = FloatArray(n)
        val vy = FloatArray(n)
        val nv = IntArray(n)
        for ((i, j) in pairs) {
            val dx = xs[j] - xs[i]
            val dy = ys[j] - ys[i]
            val along = dx * cr + dy * sr
            val across = -dx * sr + dy * cr
            val p = (local[i] + local[j]) / 2f
            val off = abs(hypot(dx, dy) / p - 1f)
            if (abs(across) <= abs(along) * MAX_SLANT) {
                val s = if (along > 0) 1 else -1
                steps.add(Step(i, j, s, 0, off))
                for (k in intArrayOf(i, j)) { ux[k] += dx * s; uy[k] += dy * s; nu[k]++ }
            } else if (abs(along) <= abs(across) * MAX_SLANT) {
                val s = if (across > 0) 1 else -1
                steps.add(Step(i, j, 0, s, off))
                for (k in intArrayOf(i, j)) { vx[k] += dx * s; vy[k] += dy * s; nv[k]++ }
            }
        }

        // Walk the grid out from step to step, the truest steps first.
        val col = IntArray(n)
        val row = IntArray(n)
        val group = IntArray(n) { it }
        val members = Array(n) { mutableListOf(it) }
        for (s in steps.sortedBy { it.off }) {
            val a = group[s.from]
            val b = group[s.to]
            if (a == b) continue
            // The smaller group moves on to the bigger one's grid.
            val keep = if (members[a].size >= members[b].size) a else b
            val move = if (keep == a) b else a
            var dc = col[s.from] + s.dc - col[s.to]
            var dr = row[s.from] + s.dr - row[s.to]
            if (move == a) { dc = -dc; dr = -dr }
            for (k in members[move]) {
                col[k] += dc
                row[k] += dr
                group[k] = keep
            }
            members[keep].addAll(members[move])
            members[move].clear()
        }

        bridge(members, xs, ys, col, row, group, Axes(ux, uy, nu, vx, vy, nv, pitch, cr, sr))

        // One button to a place: two discs on one are a button found twice, or a wrong step.
        val taken = HashSet<Long>()
        val ids = HashMap<Int, Int>()
        val buttons = ArrayList<Button>(n)
        for (i in (0 until n).sortedByDescending { members[group[it]].size }) {
            val r = local[i] * LinkFrameReader.FACE_FRACTION
            if (xs[i] < r || ys[i] < r || xs[i] > w - 1 - r || ys[i] > h - 1 - r) continue
            val look = LinkFrameReader.readFace(frame, xs[i], ys[i], r)
            if (!look.lit) continue
            if (!taken.add((col[i].toLong() shl 32) or (row[i].toLong() and 0xFFFFFFFFL))) continue
            val id = ids.getOrPut(group[i]) { ids.size }
            buttons.add(Button(xs[i], ys[i], col[i], row[i], id, local[i], look.r, look.g, look.b))
        }
        if (buttons.size < MIN_DISCS) return nothing("${buttons.size} lit buttons read")
        return Result(
            buttons,
            ids.size,
            pitch,
            buttons.minOf { it.x } / pitch,
            (w - buttons.maxOf { it.x }) / pitch,
            "${buttons.size} lit in ${ids.size} groups, pitch %.1f, roll %.1f".format(pitch, Math.toDegrees(roll.toDouble())),
        )
    }

    /** Disc [to] is [dc] columns and [dr] rows on from [from]; [off] is how far from a button apart they are. */
    private class Step(val from: Int, val to: Int, val dc: Int, val dr: Int, val off: Float)

    /** One column and one row, in pixels, round each disc: the sum of its steps, and how many. */
    private class Axes(
        val ux: FloatArray, val uy: FloatArray, val nu: IntArray,
        val vx: FloatArray, val vy: FloatArray, val nv: IntArray,
        pitch: Float, cr: Float, sr: Float,
    ) {
        private val frameU = mean(ux, uy, nu) ?: floatArrayOf(pitch * cr, pitch * sr)
        private val frameV = mean(vx, vy, nv) ?: floatArrayOf(-pitch * sr, pitch * cr)

        fun u(i: Int, j: Int): FloatArray = of(ux, uy, nu, i, j) ?: frameU
        fun v(i: Int, j: Int): FloatArray = of(vx, vy, nv, i, j) ?: frameV

        private fun of(x: FloatArray, y: FloatArray, n: IntArray, i: Int, j: Int): FloatArray? {
            val a = if (n[i] > 0) floatArrayOf(x[i] / n[i], y[i] / n[i]) else null
            val b = if (n[j] > 0) floatArrayOf(x[j] / n[j], y[j] / n[j]) else null
            if (a == null) return b
            if (b == null) return a
            return floatArrayOf((a[0] + b[0]) / 2f, (a[1] + b[1]) / 2f)
        }

        private fun mean(x: FloatArray, y: FloatArray, n: IntArray): FloatArray? {
            val c = n.sum()
            return if (c == 0) null else floatArrayOf(x.sum() / c, y.sum() / c)
        }
    }

    /**
     * Puts every group on the biggest one's grid, nearest group first, across the dark between
     * them: the few closest pairs of discs each say how many columns and rows apart they are,
     * and the count most of them give is taken.
     */
    private fun bridge(
        members: Array<MutableList<Int>>, xs: FloatArray, ys: FloatArray,
        col: IntArray, row: IntArray, group: IntArray, axes: Axes,
    ) {
        val placed = members.indices.maxByOrNull { members[it].size }?.let { members[it].toMutableList() } ?: return
        val waiting = members.indices.filter { members[it].isNotEmpty() && group[placed[0]] != it }.toMutableList()
        while (waiting.isNotEmpty()) {
            var next = -1
            var nearest: List<Triple<Float, Int, Int>> = emptyList()
            for (g in waiting) {
                val close = ArrayList<Triple<Float, Int, Int>>()
                for (j in members[g]) {
                    val i = placed.minByOrNull { hypot(xs[it] - xs[j], ys[it] - ys[j]) }!!
                    close.add(Triple(hypot(xs[i] - xs[j], ys[i] - ys[j]), i, j))
                }
                close.sortBy { it.first }
                if (nearest.isEmpty() || close[0].first < nearest[0].first) {
                    nearest = close.take(BRIDGES)
                    next = g
                }
            }
            val votes = HashMap<Pair<Int, Int>, Int>()
            for ((_, i, j) in nearest) {
                val u = axes.u(i, j)
                val v = axes.v(i, j)
                val det = u[0] * v[1] - v[0] * u[1]
                if (abs(det) < 1e-3f) continue
                val dx = xs[j] - xs[i]
                val dy = ys[j] - ys[i]
                val dc = ((dx * v[1] - v[0] * dy) / det).roundToInt()
                val dr = ((u[0] * dy - dx * u[1]) / det).roundToInt()
                votes.merge(Pair(col[i] + dc - col[j], row[i] + dr - row[j]), 1, Int::plus)
            }
            val shift = votes.maxByOrNull { it.value }?.key ?: Pair(0, 0)
            for (k in members[next]) {
                col[k] += shift.first
                row[k] += shift.second
            }
            placed.addAll(members[next])
            waiting.remove(next)
        }
    }

    private companion object {
        /** Fewer lit buttons than this in a frame is not the wall. */
        const val MIN_DISCS = 6

        /** How far off square a step may be, across over along: 27 degrees. A diagonal is 45. */
        const val MAX_SLANT = 0.5f

        /** Pairs of discs that vote on how far apart two groups are. */
        const val BRIDGES = 5
    }
}
