package com.puzzlesolver.core.puzzle.spot

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Where the bezel starts in one photo, once the photos are lined up on the picture.
 *
 * The bezel stands proud of the screen, so from each place the photos are taken it hides a
 * different sliver of the picture: up to 4% of the width down one side or across one cut
 * corner, and none of the other. [ScreenLocator] cannot say how much, because dark art
 * against the edge looks just like bezel to it. But with the photos lined up, what the picture
 * looks like there is known -- it is in the others -- so the question is easier: at each of
 * the screen's eight edges, where does this photo stop matching the picture and go dark?
 *
 * Each edge is a line, moved in from the outermost place the edge could be and free to tilt.
 * Every pixel outside it costs what it is brighter than the bezel, which the corners outside
 * the screen show, neon's glow and all; every pixel inside costs what it differs from the
 * picture; and the cheapest line is the edge. Where the art is as
 * dark as the bezel either will do, and nothing is lost by it, since dark art taken for
 * screen differs from nothing. A real difference touching the edge costs a few pixels, not a
 * whole edge of them, so it does not move the line.
 */
internal class ScreenEdges(private val w: Int, private val h: Int) {

    private val reach = (max(w, h) * REACH).roundToInt()

    /** The octagon as large as it could be, x and y pairs clockwise from the top left. */
    private val outer: DoubleArray = run {
        // Photos taken with the phone on its side have the screen on its side too.
        val cx = w * if (w >= h) CUT_LONG else CUT_SHORT
        val cy = h * if (w >= h) CUT_SHORT else CUT_LONG
        val x = w.toDouble()
        val y = h.toDouble()
        doubleArrayOf(cx, 0.0, x - cx, 0.0, x, cy, x, y - cy, x - cx, y, cx, y, 0.0, y - cy, 0.0, cy)
    }

    /** Everything [fit] looks at: what is within reach of an edge. */
    val band: BooleanArray = BooleanArray(w * h).also { out ->
        for (e in 0 until 8) along(e) { _, _, i -> out[i] = true }
    }

    /**
     * What is screen in a photo, a little in from its edge.
     *
     * @param planes the photo as red, green and blue, straightened and evened out to the picture
     * @param difference how far it is from the picture at each pixel of [band]
     */
    fun fit(planes: Array<FloatArray>, difference: FloatArray): BooleanArray {
        val dark = bezelLight(planes) + GLOW
        // a, b, c of each edge as a * x + b * y >= c inside it.
        val lines = DoubleArray(24)
        for (e in 0 until 8) fitEdge(e, planes, difference, dark, lines)
        return BooleanArray(w * h) { i ->
            val x = i % w + 0.5
            val y = i / w + 0.5
            (0 until 8).all { e -> lines[e * 3] * x + lines[e * 3 + 1] * y >= lines[e * 3 + 2] }
        }
    }

    /**
     * How bright the bezel is in a photo, three channels summed: from the four corners of the
     * rectangle, which are bezel nearest the screen and neon beyond.
     */
    private fun bezelLight(planes: Array<FloatArray>): Float {
        val light = FloatArray(w * h)
        var n = 0
        for (y in 0 until h) {
            val down = min(y, h - 1 - y) / outer[15]
            for (x in 0 until w) {
                if (min(x, w - 1 - x) / outer[0] + down >= 1) continue
                val i = y * w + x
                light[n++] = planes[0][i] + planes[1][i] + planes[2][i]
            }
        }
        if (n == 0) return 0f
        java.util.Arrays.sort(light, 0, n)
        return light[(n * BEZEL_SHARE).toInt()]
    }

    private fun fitEdge(e: Int, planes: Array<FloatArray>, difference: FloatArray, dark: Float, lines: DoubleArray) {
        val (ax, ay, dx, dy, length) = edge(e)
        val steps = length.toInt()
        // For each place along the edge, what it costs to put the bezel's end at each depth:
        // the bezel's cost up to there and the picture's from there on.
        val bezel = Array(steps) { FloatArray(reach) }
        val picture = Array(steps) { FloatArray(reach) }
        along(e) { u, t, i ->
            val light = planes[0][i] + planes[1][i] + planes[2][i]
            bezel[u][t] = min(MOST, max(0f, light - dark)) + INWARD
            picture[u][t] = min(MOST, difference[i])
        }
        val cost = Array(steps) { u ->
            val out = FloatArray(reach + 1)
            for (t in 0 until reach) out[0] += picture[u][t]
            for (t in 0 until reach) out[t + 1] = out[t] + bezel[u][t] - picture[u][t]
            out
        }
        // The ends are left out: the bezel there may be the next edge's.
        val first = (steps * ENDS).toInt()
        val last = steps - first
        var best = Float.MAX_VALUE
        var from = 0
        var to = 0
        for (a in 0..reach) {
            for (b in max(0, a - MOST_TILT)..min(reach, a + MOST_TILT)) {
                var sum = 0f
                for (u in first until last) sum += cost[u][a + (b - a) * u / steps]
                if (sum < best) {
                    best = sum
                    from = a
                    to = b
                }
            }
        }
        // Moved in by the margin: the bezel's edge is blurred over a few pixels.
        val a = from + MARGIN
        val b = to + MARGIN
        val px = ax - dy * a
        val py = ay + dx * a
        val qx = ax + dx * length - dy * b
        val qy = ay + dy * length + dx * b
        lines[e * 3] = -(qy - py)
        lines[e * 3 + 1] = qx - px
        lines[e * 3 + 2] = -(qy - py) * px + (qx - px) * py
    }

    /** Edge [e]'s start, its direction and its length; the screen is on its right, which is (-dy, dx). */
    private fun edge(e: Int): DoubleArray {
        val f = (e + 1) % 8
        val x = outer[f * 2] - outer[e * 2]
        val y = outer[f * 2 + 1] - outer[e * 2 + 1]
        val length = sqrt(x * x + y * y)
        return doubleArrayOf(outer[e * 2], outer[e * 2 + 1], x / length, y / length, length)
    }

    /** Each pixel within reach of edge [e]: how far along, how far in, and its index. */
    private inline fun along(e: Int, sink: (u: Int, t: Int, i: Int) -> Unit) {
        val (ax, ay, dx, dy, length) = edge(e)
        for (u in 0 until length.toInt()) {
            for (t in 0 until reach) {
                val x = (ax + dx * (u + 0.5) - dy * (t + 0.5)).toInt()
                val y = (ay + dy * (u + 0.5) + dx * (t + 0.5)).toInt()
                if (x < 0 || y < 0 || x >= w || y >= h) continue
                sink(u, t, y * w + x)
            }
        }
    }

    private companion object {
        /**
         * How much of the long and short sides the cut corners take where they take least. The
         * screen's own cuts are 11 to 14% and 17 to 21%, and the bezel only adds to them.
         */
        const val CUT_LONG = 0.10
        const val CUT_SHORT = 0.15

        /** How far in the bezel may come, as a fraction of the longer side. */
        const val REACH = 0.065

        /** How much further in, in pixels, an edge may be at one end than at the other. */
        const val MOST_TILT = 16

        /** How far up the corners' pixels, darkest first, the bezel's own brightness is read. */
        const val BEZEL_SHARE = 0.4f

        /** How much brighter than that, three channels summed, a pixel may be and still be bezel. */
        const val GLOW = 45f

        /** The most one pixel may count for either way, three channels summed. */
        const val MOST = 150f

        /** The cost of every pixel given to the bezel, so that art as dark as it stays screen. */
        const val INWARD = 4f

        const val ENDS = 0.08

        /**
         * Pixels left off inside the edge found, for its blur. No more than that: at three, the
         * bar taken off a stool in the bottom corner on 2026-12-22 is out of the comparison.
         */
        const val MARGIN = 2
    }
}
