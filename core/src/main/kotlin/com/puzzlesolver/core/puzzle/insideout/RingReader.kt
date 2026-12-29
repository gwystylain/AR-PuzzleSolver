package com.puzzlesolver.core.puzzle.insideout

import com.puzzlesolver.core.image.RgbImage
import com.puzzlesolver.core.puzzle.spot.Homography
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

/** A band's colour, as the room lights it. */
enum class RingColour { BLUE, ORANGE, PINK, RED, BROWN }

/**
 * Reads one display's five bands of light off a photo of it.
 *
 * The bands are octagons -- rectangles with their corners cut off -- one inside the next, all
 * the same distance apart, broken at the bottom for the logo. That shape was measured on the
 * Spot room's photos, the same displays with every band lit: from thirteen rounds it comes out
 * the same to a third of a percent. So the reader finds the outermost lit band, and everything
 * inside follows from it:
 *
 *  1. **The display is the lit thing in the middle.** Lit pixels are joined across the gaps
 *     between bands, and of the joined pieces the one over the middle of the photo is taken.
 *  2. **Its four straight sides** are lines through the first lit pixel met coming in from
 *     outside, fitted so that something else lit beside the display is ignored.
 *  3. **Which band the outermost lit one is** is tried all five ways. The rounds do not always
 *     light every band. Each way says how far apart the bands inside should be, so where to
 *     expect light and where dark; the way the photo bears out best is kept. With only one band
 *     lit there is nothing to tell them apart, and it does not matter: the order is all that
 *     the plan needs.
 *  4. **Each band is lit or not** by whether it stands out from the dark either side of it, on
 *     most of the display's sides, and its colour is the hue of its pixels short of clipping.
 *
 * The bands' colours have not been photographed: nobody has a picture of this room in play.
 * The hues are what LEDs of those names usually give, and [colour] picks the nearest of the
 * colours in play rather than going by fixed limits, to leave the most room for being wrong.
 */
class RingReader {

    /** One band: whether it is lit, and what was measured of it. */
    class Band(val lit: Boolean, val hue: Float, val saturation: Float, val level: Float)

    class Read(
        /** Every band, inner first. */
        val bands: List<Band>,
        /** The corners the outermost lit band's sides meet at, from the top left clockwise, x then y. */
        val corners: DoubleArray,
        /** How much of the light and dark across the bands the shape accounts for, 0 to 1. */
        val fit: Double,
    ) {
        /** The bands' colours, inner first, of those in [pool]; null for a band not lit. Null if a colour cannot be told. */
        fun colours(pool: Collection<RingColour>): List<RingColour?>? {
            val brightest = bands.maxOf { if (it.lit) it.level else 0f }
            return bands.map { b -> if (!b.lit) null else colour(b, brightest, pool) ?: return null }
        }
    }

    /** What a photo gave. */
    class Result(
        val read: Read?,
        /** Whether a whole display is in the middle, read or not. */
        val inView: Boolean,
        /** Why there is no [read]; empty when there is. */
        val failure: String,
        /** How bright the bands are, or the brightest of the photo when no display was found: for the exposure. */
        val peak: Float,
    )

    fun read(image: RgbImage): Result {
        val w = image.width
        val h = image.height
        val value = ByteArray(w * h)
        val histogram = IntArray(256)
        for (i in value.indices) {
            val r = image.data[i * 3].toInt() and 0xFF
            val g = image.data[i * 3 + 1].toInt() and 0xFF
            val b = image.data[i * 3 + 2].toInt() and 0xFF
            val v = max(r, max(g, b))
            value[i] = v.toByte()
            histogram[v]++
        }
        val peak = percentile(histogram, w * h, 0.997)
        fun none(why: String, inView: Boolean = false) = Result(null, inView, why, peak.toFloat())
        if (peak < MIN_PEAK) return none("nothing lit in view")
        val level = max(MIN_LEVEL, (peak * LIT_SHARE).toInt())

        val box = display(value, w, h, level) ?: return none("no display in the middle")
        if (box[0] <= 1 || box[1] <= 1 || box[2] >= w - 2 || box[3] >= h - 2) return none(CUT_OFF)
        if (box[2] - box[0] < w * MIN_WIDTH) return none(TOO_FAR)
        val corners = corners(value, w, box, level) ?: return none("the bands' sides are not clear", inView = true)

        var best: Fit? = null
        for (outer in 0 until RINGS) {
            val fit = fit(value, w, h, corners, outer) ?: continue
            if (best == null || fit.score > best.score) best = fit
        }
        if (best == null || best.explained < MIN_FIT) return none("the bands are not clear", inView = true)
        val bands = List(RINGS) { k ->
            if (k <= best.outer && best.lit[k]) measure(image, best, k) else Band(false, 0f, 0f, 0f)
        }
        val brightest = bands.maxOf { it.level }
        return Result(Read(bands, corners, best.explained), true, "", brightest)
    }

    // --- Finding the display -----------------------------------------------

    /**
     * The box round the widest lit piece over the middle, as left, top, right, bottom; null when there
     * is none. Worked out on a grid of blocks, a block lit if any pixel in it is, each lit block
     * spread to its neighbours, which bridges the gaps between bands.
     */
    private fun display(value: ByteArray, w: Int, h: Int, level: Int): IntArray? {
        val s = max(2, w / GRID)
        val gw = w / s
        val gh = h / s
        val lit = BooleanArray(gw * gh)
        for (gy in 0 until gh) for (gx in 0 until gw) {
            var on = false
            var y = gy * s
            while (!on && y < (gy + 1) * s) {
                val row = y * w
                for (x in gx * s until (gx + 1) * s) if ((value[row + x].toInt() and 0xFF) >= level) { on = true; break }
                y++
            }
            lit[gy * gw + gx] = on
        }
        val spread = BooleanArray(gw * gh)
        for (gy in 0 until gh) for (gx in 0 until gw) if (lit[gy * gw + gx]) {
            for (y in max(0, gy - SPREAD)..min(gh - 1, gy + SPREAD)) for (x in max(0, gx - SPREAD)..min(gw - 1, gx + SPREAD)) {
                spread[y * gw + x] = true
            }
        }
        val seen = BooleanArray(gw * gh)
        val queue = IntArray(gw * gh)
        var best: IntArray? = null
        var widest = 0
        for (start in spread.indices) {
            if (!spread[start] || seen[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            seen[start] = true
            var x0 = gw; var y0 = gh; var x1 = -1; var y1 = -1
            while (head < tail) {
                val i = queue[head++]
                val x = i % gw
                val y = i / gw
                if (lit[i]) {
                    x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
                }
                if (x > 0 && spread[i - 1] && !seen[i - 1]) { seen[i - 1] = true; queue[tail++] = i - 1 }
                if (x < gw - 1 && spread[i + 1] && !seen[i + 1]) { seen[i + 1] = true; queue[tail++] = i + 1 }
                if (y > 0 && spread[i - gw] && !seen[i - gw]) { seen[i - gw] = true; queue[tail++] = i - gw }
                if (y < gh - 1 && spread[i + gw] && !seen[i + gw]) { seen[i + gw] = true; queue[tail++] = i + gw }
            }
            if (x1 < 0 || x1 - x0 < gw * MIN_WIDTH / 2) continue
            val cx = gw / 2.0
            val cy = gh / 2.0
            if (cx < x0 || cx > x1 || cy < y0 || cy > y1) continue
            // With the inner bands out, the screen is a piece of its own inside the outer ones.
            if (x1 - x0 > widest) {
                widest = x1 - x0
                best = intArrayOf(x0 * s, y0 * s, min(w - 1, (x1 + 1) * s - 1), min(h - 1, (y1 + 1) * s - 1))
                if (x0 == 0) best[0] = 0
                if (y0 == 0) best[1] = 0
                if (x1 == gw - 1) best[2] = w - 1
                if (y1 == gh - 1) best[3] = h - 1
            }
        }
        return best
    }

    /** Where the outermost lit band's four sides meet, along its outer edge; null if a side is not a line. */
    private fun corners(value: ByteArray, w: Int, box: IntArray, level: Int): DoubleArray? {
        val (x0, y0, x1, y1) = box
        val bw = x1 - x0
        val bh = y1 - y0
        val reach = max(3, bw * 16 / 1000)

        /**
         * How far in from ([x], [y]), going ([dx], [dy]), the outermost band's edge is; null if
         * nothing lit is met within [most]. The edge is where the light passes most of the
         * band's own brightness, looked for a band's width on from the first lit pixel: with
         * the light overexposed the glow beside a band is lit too, and further out.
         */
        fun edge(x: Int, y: Int, dx: Int, dy: Int, most: Int): Int? {
            fun at(i: Int) = value[(y + dy * i) * w + x + dx * i].toInt() and 0xFF
            val first = (0..most).firstOrNull { at(it) >= level } ?: return null
            val top = (first..min(most, first + reach)).maxOf { at(it) }
            return (first..most).first { at(it) >= top * EDGE_SHARE }
        }
        val left = Points()
        val right = Points()
        val top = Points()
        val bottom = Points()
        for (y in y0 + bh * 34 / 100..y0 + bh * 66 / 100 step 2) {
            edge(x0, y, 1, 0, bw / 3)?.let { left.add(x0 + it - 0.5, y.toDouble()) }
            edge(x1, y, -1, 0, bw / 3)?.let { right.add(x1 - it + 0.5, y.toDouble()) }
        }
        for (x in x0 + bw * 27 / 100..x0 + bw * 73 / 100 step 2) {
            edge(x, y0, 0, 1, bh / 3)?.let { top.add(x.toDouble(), y0 + it - 0.5) }
        }
        for (x in x0 + bw * 22 / 100..x0 + bw * 78 / 100 step 2) {
            // Broken in the middle, for the logo.
            if (x in x0 + bw * 37 / 100..x0 + bw * 63 / 100) continue
            edge(x, y1, 0, -1, bh / 3)?.let { bottom.add(x.toDouble(), y1 - it + 0.5) }
        }
        val slack = max(1.5, bw * 0.004)
        val l = left.line(slack) ?: return null
        val r = right.line(slack) ?: return null
        val t = top.line(slack) ?: return null
        val b = bottom.line(slack) ?: return null
        val out = DoubleArray(8)
        for ((i, pair) in listOf(l to t, r to t, r to b, l to b).withIndex()) {
            val (p, q) = pair
            val det = p[0] * q[1] - q[0] * p[1]
            if (abs(det) < 1e-6) return null
            out[i * 2] = (p[2] * q[1] - q[2] * p[1]) / det
            out[i * 2 + 1] = (p[0] * q[2] - q[0] * p[2]) / det
        }
        return out
    }

    /** Points along one side, and the line most of them lie on, as a, b, c with ax + by = c. */
    private class Points {
        private val xs = ArrayList<Double>()
        private val ys = ArrayList<Double>()

        fun add(x: Double, y: Double) {
            xs += x
            ys += y
        }

        fun line(slack: Double): DoubleArray? {
            if (xs.size < 12) return null
            val random = Random(1)
            var best: DoubleArray? = null
            var most = 0
            repeat(120) {
                val i = random.nextInt(xs.size)
                val j = random.nextInt(xs.size)
                val dx = xs[j] - xs[i]
                val dy = ys[j] - ys[i]
                val n = hypot(dx, dy)
                if (n < 8) return@repeat
                val a = dy / n
                val b = -dx / n
                val c = a * xs[i] + b * ys[i]
                val count = xs.indices.count { abs(a * xs[it] + b * ys[it] - c) <= slack }
                if (count > most) {
                    most = count
                    best = doubleArrayOf(a, b, c)
                }
            }
            val rough = best ?: return null
            // Under half: a band can be dark along one side of the break at the bottom.
            if (most < xs.size * 0.35) return null
            val keep = xs.indices.filter { abs(rough[0] * xs[it] + rough[1] * ys[it] - rough[2]) <= slack }
            val mx = keep.sumOf { xs[it] } / keep.size
            val my = keep.sumOf { ys[it] } / keep.size
            var sxx = 0.0; var sxy = 0.0; var syy = 0.0
            for (i in keep) {
                val dx = xs[i] - mx
                val dy = ys[i] - my
                sxx += dx * dx; sxy += dx * dy; syy += dy * dy
            }
            // The direction of most spread; the normal is square to it.
            val angle = 0.5 * kotlin.math.atan2(2 * sxy, sxx - syy)
            val a = -kotlin.math.sin(angle)
            val b = kotlin.math.cos(angle)
            return doubleArrayOf(a, b, a * mx + b * my)
        }
    }

    // --- Laying the bands over it ------------------------------------------

    private class Fit(
        val outer: Int,
        val toImage: Homography,
        val lit: BooleanArray,
        /** Each band's brightness, its middle one of the sides'. */
        val level: DoubleArray,
        val explained: Double,
        val score: Double,
    )

    /** One straight stretch of the display with [outer] outermost: where it is, [d] band spacings in from its edge. */
    private fun point(side: Int, outer: Int, d: Double, u: Double, out: DoubleArray) {
        val width = WIDTH - 2.0 * (RINGS - 1 - outer)
        val height = HEIGHT - 2.0 * (RINGS - 1 - outer)
        val cut = CUT - (2 - SQRT2) * (RINGS - 1 - outer)
        when (side) {
            0 -> { out[0] = width * (0.27 + 0.46 * u); out[1] = d }
            1 -> { out[0] = d; out[1] = height * (0.33 + 0.34 * u) }
            2 -> { out[0] = width - d; out[1] = height * (0.33 + 0.34 * u) }
            3 -> { out[0] = width * (0.22 + 0.14 * u); out[1] = height - d }
            4 -> { out[0] = width * (0.64 + 0.14 * u); out[1] = height - d }
            else -> {
                // The cut corners, at 45 degrees.
                val mid = (cut + d * SQRT2) / 2
                val along = (u - 0.5) * cut * 0.5
                val x = mid + along
                val y = mid - along
                out[0] = if (side == 5 || side == 7) x else width - x
                out[1] = if (side == 5 || side == 6) y else height - y
            }
        }
    }

    private fun fit(value: ByteArray, w: Int, h: Int, corners: DoubleArray, outer: Int): Fit? {
        val width = WIDTH - 2.0 * (RINGS - 1 - outer)
        val height = HEIGHT - 2.0 * (RINGS - 1 - outer)
        val toImage = Homography.fit(
            doubleArrayOf(0.0, 0.0, width, 0.0, width, height, 0.0, height),
            corners,
        ) ?: return null
        val steps = ((outer + 1.35) * 10).roundToInt()
        val profile = DoubleArray(steps)
        val across = DoubleArray(ACROSS)
        val p = DoubleArray(2)
        val q = DoubleArray(2)
        val votes = IntArray(outer + 1)
        val levels = Array(outer + 1) { DoubleArray(SIDES) }
        var residual = 0.0
        var total = 0.0
        val sums = DoubleArray(CELLS)
        val squares = DoubleArray(CELLS)
        val counts = IntArray(CELLS)
        for (side in 0 until SIDES) {
            for (i in 0 until steps) {
                val d = (i - 6) / 10.0
                for (k in 0 until ACROSS) {
                    point(side, outer, d, (k + 0.5) / ACROSS, p)
                    toImage.map(p[0], p[1], q)
                    across[k] = sample(value, w, h, q[0], q[1])
                }
                across.sort()
                profile[i] = across[ACROSS / 2]
            }
            // Each band and each gap is one even level: how much is left over says how badly
            // this way of laying them fits.
            sums.fill(0.0); squares.fill(0.0); counts.fill(0)
            var sum = 0.0
            var square = 0.0
            var n = 0
            for (i in 0 until steps) {
                val t = (i - 6) / 10.0 - CENTRE
                val k = Math.floor(t + 0.5).toInt()
                val off = abs(t - k)
                val cell = when {
                    k in 0..outer && off <= 0.2 -> 2 * k + 1
                    off >= 0.33 -> 2 * Math.floor(t).toInt() + 2
                    k < 0 -> 0
                    else -> continue
                }
                if (cell !in 0 until CELLS) continue
                sums[cell] += profile[i]
                squares[cell] += profile[i] * profile[i]
                counts[cell]++
                sum += profile[i]
                square += profile[i] * profile[i]
                n++
            }
            total += square - sum * sum / n
            for (c in 0 until CELLS) if (counts[c] > 0) residual += squares[c] - sums[c] * sums[c] / counts[c]
            fun mean(c: Int) = if (counts[c] > 0) sums[c] / counts[c] else 0.0
            val top = (0..outer).maxOf { mean(2 * it + 1) }
            for (k in 0..outer) {
                levels[k][side] = mean(2 * k + 1)
                val dark = max(mean(2 * k), mean(2 * k + 2))
                if (mean(2 * k + 1) - dark > max(MIN_CONTRAST, top * CONTRAST_SHARE)) votes[k]++
            }
        }
        if (total <= 0) return null
        // Depth is counted from outside; bands from inside.
        val lit = BooleanArray(outer + 1) { votes[outer - it] >= SIDES * LIT_VOTE }
        if (!lit[outer]) return null
        val explained = 1 - residual / total
        val level = DoubleArray(outer + 1) { levels[outer - it].sorted()[SIDES / 2] }
        return Fit(outer, toImage, lit, level, explained, explained + PER_BAND * lit.count { it })
    }

    private fun sample(value: ByteArray, w: Int, h: Int, x: Double, y: Double): Double {
        val x0 = Math.floor(x).toInt()
        val y0 = Math.floor(y).toInt()
        if (x0 < 0 || y0 < 0 || x0 >= w - 1 || y0 >= h - 1) return 0.0
        val fx = x - x0
        val fy = y - y0
        val i = y0 * w + x0
        fun v(j: Int) = (value[j].toInt() and 0xFF).toDouble()
        return (v(i) * (1 - fx) + v(i + 1) * fx) * (1 - fy) + (v(i + w) * (1 - fx) + v(i + w + 1) * fx) * fy
    }

    /** Band [band]'s colour, from its brightest pixels short of clipping, all the way round. */
    private fun measure(image: RgbImage, fit: Fit, band: Int): Band {
        val p = DoubleArray(2)
        val q = DoubleArray(2)
        val lightest = fit.level[band] * 0.5
        var level = 0.0
        var n = 0
        val clear = DoubleArray(4)
        val all = DoubleArray(4)
        val depth = fit.outer - band + CENTRE
        for (side in 0 until SIDES) for (k in 0 until COLOUR_SAMPLES) for (d in -2..2) {
            point(side, fit.outer, depth + d * 0.08, (k + 0.5) / COLOUR_SAMPLES, p)
            fit.toImage.map(p[0], p[1], q)
            val x = q[0].roundToInt()
            val y = q[1].roundToInt()
            if (x !in 0 until image.width || y !in 0 until image.height) continue
            val r = image.r(x, y).toDouble()
            val g = image.g(x, y).toDouble()
            val b = image.b(x, y).toDouble()
            val v = max(r, max(g, b))
            if (v < lightest) continue
            level += v
            n++
            all[0] += r; all[1] += g; all[2] += b; all[3] += 1.0
            if (v < CLIPPED) { clear[0] += r; clear[1] += g; clear[2] += b; clear[3] += 1.0 }
        }
        if (n == 0) return Band(false, 0f, 0f, 0f)
        val use = if (clear[3] >= n * 0.15) clear else all
        val r = use[0] / use[3]
        val g = use[1] / use[3]
        val b = use[2] / use[3]
        val top = max(r, max(g, b))
        val spread = top - min(r, min(g, b))
        val hue = when {
            spread <= 0 -> 0.0
            top == r -> 60 * (((g - b) / spread + 6) % 6)
            top == g -> 60 * ((b - r) / spread + 2)
            else -> 60 * ((r - g) / spread + 4)
        }
        return Band(true, hue.toFloat(), (if (top > 0) spread / top else 0.0).toFloat(), (level / n).toFloat())
    }

    private fun percentile(histogram: IntArray, count: Int, share: Double): Int {
        var left = (count * (1 - share)).toInt()
        for (v in 255 downTo 0) {
            left -= histogram[v]
            if (left < 0) return v
        }
        return 0
    }

    companion object {
        const val RINGS = InsideOutRoom.RINGS

        // Failures the player can do something about.
        const val CUT_OFF = "the display is cut off"
        const val TOO_FAR = "too far away"

        // The display's shape, in band spacings, along the outermost band's outer edge.
        internal const val WIDTH = 42.37
        internal const val HEIGHT = 28.9
        internal const val CUT = 6.95

        /** From a band's outer edge to its middle: a band is about as wide as the gap beside it. */
        internal const val CENTRE = 0.25
        private const val SQRT2 = 1.4142135623730951

        private const val GRID = 180
        private const val SPREAD = 3
        private const val MIN_WIDTH = 0.3
        private const val MIN_PEAK = 45
        private const val MIN_LEVEL = 30
        private const val LIT_SHARE = 0.3
        private const val EDGE_SHARE = 0.6

        private const val SIDES = 9
        private const val ACROSS = 15
        private const val CELLS = 2 * RINGS + 1
        private const val MIN_CONTRAST = 14.0
        private const val CONTRAST_SHARE = 0.12
        private const val LIT_VOTE = 0.66
        private const val MIN_FIT = 0.8
        /** A way of laying the bands that finds one more lit is worth this much fit. */
        private const val PER_BAND = 0.08

        private const val COLOUR_SAMPLES = 24
        private const val CLIPPED = 250.0
        private const val MIN_SATURATION = 0.2f

        private val HUES = mapOf(
            RingColour.BLUE to 215f,
            RingColour.ORANGE to 28f,
            RingColour.PINK to 318f,
            RingColour.RED to 357f,
        )

        /**
         * The colour in [pool] nearest [band]'s hue; null for a band with hardly any colour.
         * Brown is orange turned down, so it is told by being dim: well under [brightest], the
         * display's brightest band.
         */
        internal fun colour(band: Band, brightest: Float, pool: Collection<RingColour>): RingColour? {
            if (band.saturation < MIN_SATURATION) return null
            val hued = pool.filter { it != RingColour.BROWN }
            val nearest = hued.minByOrNull { c ->
                val d = abs(band.hue - HUES.getValue(c)) % 360
                min(d, 360 - d)
            } ?: return null
            val dim = band.level < brightest * 0.62f
            return if (RingColour.BROWN in pool && dim && nearest == RingColour.ORANGE) RingColour.BROWN else nearest
        }
    }
}
