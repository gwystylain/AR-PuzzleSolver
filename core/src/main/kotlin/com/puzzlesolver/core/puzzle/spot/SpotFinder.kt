package com.puzzlesolver.core.puzzle.spot

import com.puzzlesolver.core.image.GrayImage
import com.puzzlesolver.core.image.RgbImage
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Spot the difference, across a run of photos of the same screen.
 *
 * The room shows one picture after another, each the same scene with one thing changed --
 * something added, taken away or recoloured -- and a different thing in each. Photograph
 * them all and every pixel of the scene is the original in all but at most one photo. So
 * the per-pixel **median** of the photos is the original picture, without anyone having
 * to photograph it, and what each photo has that the median does not is its difference.
 * That holds from three photos up, and for a photo that turns out to be the original
 * itself, which simply has nothing to box.
 *
 * Everything else here is getting the photos to agree about where each pixel is and how
 * bright it is, because a median of misaligned photos is a blur and every edge in the
 * scene would come up as a difference:
 *
 *  1. **Find the screen** in each photo ([ScreenLocator]) and straighten it to a common
 *     rectangle. Only a rough start, and treated as one: the bezel stands proud of the
 *     screen, so its edge slides against the picture from one viewpoint to the next, and
 *     on the phone the outline can come back round the neon instead of the screen.
 *  2. **Line the pictures up on their content.** A coarse search over scale and shift
 *     first, then a grid of patches found by normalised cross-correlation at three
 *     resolutions, each correction the homography most patches agree on. The rectangle is
 *     then the median of every photo's outline, so a wrong one is outvoted, and the
 *     patches are matched once more against the median of all the photos. See [align].
 *  3. **Even out the exposure**, per colour channel, as a gain and offset fitted to the
 *     median with outliers trimmed. The camera's exposure can move between photos and
 *     the photos are taken a few seconds apart by someone who has just pressed a button.
 *  4. **Find where the bezel starts** in each photo ([ScreenEdges]), which is a different
 *     place in each, so that every photo is compared everywhere it shows the picture.
 *  5. **Compare**: each photo against the median of those that show each pixel, taking
 *     the best match within two pixels so that what alignment left behind is forgiven --
 *     both ways round, so that a small thing taken away is not forgiven with it.
 *  6. **Box** what is left: everything well above the photo's own noise, pieces within a
 *     few pixels of each other merged, and the strongest kept.
 *
 * Measured on eleven rounds, nearly all shot in the room: every photo comes back with
 * exactly one box, on the thing that changed wherever that could be told by eye, down to
 * a lamp stand's foot four pixels tall. See docs/SPOT_PUZZLE.md.
 */
class SpotFinder(
    private val locator: ScreenLocator = ScreenLocator(),
    /** One line per step of the alignment, for the app's log and the replay tool. */
    private val log: (String) -> Unit = {},
    /**
     * Handed each compared photo as it was compared -- straightened, evened out and blurred,
     * as three planes -- with its difference map and the mask it was compared in. For the
     * replay tool, so a round can be looked at the way the finder saw it.
     */
    private val inspect: ((photo: Int, planes: Array<FloatArray>, diff: FloatArray, mask: BooleanArray, w: Int, h: Int) -> Unit)? = null,
) {

    /** One thing that differs, as fractions of the straightened screen, left to right and top to bottom. */
    class Difference(
        @JvmField val left: Float,
        @JvmField val top: Float,
        @JvmField val right: Float,
        @JvmField val bottom: Float,
        /** How much it differs, summed over its area; only meaningful against another's. */
        @JvmField val score: Float,
        /**
         * Whether it barely stands out: the best there was, but weak enough that it should
         * be checked by eye. Every picture has a difference, so a photo always gets one box,
         * and this is how the box says it is a guess.
         */
        @JvmField val faint: Boolean = false,
    )

    class Photo(
        /** Position in the list handed to [find]. */
        @JvmField val index: Int,
        /** The screen, straightened. Null when it could not be found in this photo. */
        @JvmField val screen: RgbImage?,
        /** Strongest first. Empty when this photo is the original picture, or was not used. */
        @JvmField val differences: List<Difference>,
        /** Why this photo was left out of the comparison, when it was; null when it was not. */
        @JvmField val note: String? = null,
    )

    class Result(
        @JvmField val photos: List<Photo>,
        /** One line on what happened, for the screen and the log. */
        @JvmField val status: String,
        @JvmField val millis: Long,
    )

    /**
     * @param screens the screen in each photo when the caller already found it, as the
     *        app does at the moment a photo is taken so that a bad one can be retaken
     *        there and then; null entries, or a null list, are located here.
     */
    fun find(photos: List<RgbImage>, screens: List<ScreenLocator.Screen?>? = null): Result {
        val started = System.nanoTime()
        val count = photos.size
        val lumas = photos.map { it.luma() }
        val located = Array(count) { k -> screens?.getOrNull(k) ?: locator.locate(lumas[k]) }
        val used = (0 until count).filter { located[it] != null }
        for (k in 0 until count) {
            val screen = located[k]
            log(
                "photo ${k + 1}: " + if (screen == null) "no screen" else {
                    "screen at " + screen.corners.joinToString(" ") { "%.0f".format(it) } +
                        ", detail %.1f".format(detail(photos[k], screen))
                }
            )
        }

        val aspect = used.map { located[it]!!.aspect }.sorted()
            .let { if (it.isEmpty()) DEFAULT_ASPECT else it[it.size / 2] }
            .coerceIn(MIN_ASPECT, MAX_ASPECT)
        val w = ANALYSIS_WIDTH
        val h0 = (w / aspect).roundToInt()
        val homs = arrayOfNulls<Homography>(count)
        val canon = rectangle(w, h0)
        for (k in used) {
            val c = located[k]!!.corners
            homs[k] = Homography.fit(canon, DoubleArray(8) { c[it].toDouble() })
        }
        // A screen with no picture on it is not a photo of the picture. The room shows a
        // plain green screen between pictures, and on 2026-10-31 one went into a round as
        // its biggest screen -- which made it the reference everything else was lined up
        // against, and there was nothing on it to line up with.
        val blank = used.filter { k -> homs[k] != null && !hasPicture(photos[k], located[k]!!) }
        for (k in blank) log("photo ${k + 1}: no picture on the screen (detail %.1f)".format(detail(photos[k], located[k]!!)))
        val candidates = used.filter { homs[it] != null && it !in blank }

        if (candidates.size < MIN_PHOTOS) {
            return Result(
                photos = (0 until count).map { k ->
                    when {
                        k in blank -> Photo(k, straighten(photos[k], located[k]!!, DISPLAY_WIDTH), emptyList(), NOTE_BLANK)
                        else -> Photo(k, homs[k]?.let { display(photos[k], it, w, h0) }, emptyList())
                    }
                },
                status = "Need at least $MIN_PHOTOS photos of the picture to compare them" +
                    leftOut(count, homs, blank, emptyList()),
                millis = (System.nanoTime() - started) / 1_000_000,
            )
        }

        // The rectangle the photos are compared in is settled by alignment, by majority: it
        // can come back a different shape from the one the outlines first suggested.
        val alignment = align(candidates, lumas, located, homs, w, h0)
        val h = alignment.height
        // A photo that would not line up is left out rather than compared: misaligned, every
        // edge in it is a difference, and it drags the median for the rest. Only while
        // enough are left to compare; past that it is better to try than to refuse.
        val lined = candidates.filter { (alignment.agreed[it] ?: 0) >= MIN_LINED_UP }
        val aligned = if (lined.size >= MIN_PHOTOS) lined else candidates
        val unlined = candidates - aligned.toSet()
        for (k in unlined) log("photo ${k + 1}: would not line up (${alignment.agreed[k] ?: 0} patches agree); left out")

        // Final images, evened out over what the outlines agree is well inside the screen.
        val n = w * h
        val planes = HashMap<Int, Array<FloatArray>>()
        val outlined = aligned.map { k ->
            planes[k] = warpRgb(photos[k], homs[k]!!, w, h)
            val own = BooleanArray(n) { true }
            andScreenMask(own, located[k]!!, homs[k]!!, w, h)
            own
        }
        val inside = BooleanArray(n) { p -> outlined.all { it[p] } }
        erode(inside, w, h, (w * INSIDE_FRACTION).roundToInt())
        val stacks = aligned.map { planes.getValue(it) }
        val median0 = Array(3) { c -> medianOf(stacks.map { it[c] }, n, outlined) }
        for (p in stacks) for (c in 0 until 3) normalise(p[c], median0[c], inside, w, h)
        for (p in stacks) for (c in 0 until 3) boxBlur(p[c], w, h)

        // For each photo, the part of the rectangle it is compared in: what is screen in it,
        // wherever enough of the others show screen too. Not what is screen in all of them:
        // the bezel stands proud and hides a different sliver of the picture from each
        // place, and one photo's sliver used to take that part from every photo.
        val diffs = Array(aligned.size) { FloatArray(n) }
        val edges = ScreenEdges(w, h)
        val visible = Array(aligned.size) { BooleanArray(0) }
        val fullest = Spread(brightest(stacks, n), w, h)
        inParallel(aligned.size) { i ->
            difference(Spread(stacks[i], w, h), fullest, edges.band, w, h, diffs[i])
            visible[i] = edges.fit(stacks[i], diffs[i])
        }
        val shared = BooleanArray(n) { p -> visible.count { it[p] } >= MIN_PHOTOS }
        val masks = visible.map { own -> BooleanArray(n) { own[it] && shared[it] } }
        if (masks.any { mask -> mask.count { it } < n * MIN_MASK_FRACTION }) {
            return Result(
                photos = (0 until count).map { k ->
                    when {
                        k in blank -> Photo(k, straighten(photos[k], located[k]!!, DISPLAY_WIDTH), emptyList(), NOTE_BLANK)
                        else -> Photo(k, homs[k]?.let { display(photos[k], it, w, h) }, emptyList())
                    }
                },
                status = "The photos do not show enough of the same screen to compare",
                millis = (System.nanoTime() - started) / 1_000_000,
            )
        }

        val median = Array(3) { c -> medianOf(stacks.map { it[c] }, n, masks) }

        // Every photo's difference from the median first: each is then measured against
        // what the others show at the same place. See [uniqueness].
        val original = Spread(median, w, h)
        inParallel(aligned.size) { i -> difference(Spread(stacks[i], w, h), original, masks[i], w, h, diffs[i]) }
        val differences = HashMap<Int, List<Difference>>()
        val unique = FloatArray(n)
        for ((i, k) in aligned.withIndex()) {
            inspect?.invoke(k, stacks[i], diffs[i], masks[i], w, h)
            uniqueness(diffs, i, masks, unique)
            val best = strongest(unique, stacks[i], median, masks[i], w, h)
            if (best != null) {
                log("photo ${k + 1}: [%.3f,%.3f - %.3f,%.3f] %.0f%s".format(
                    best.left, best.top, best.right, best.bottom, best.score, if (best.faint) " faint" else ""))
            }
            differences[k] = listOfNotNull(best)
        }

        val found = differences.values.count { it.isNotEmpty() }
        val status = "${aligned.size} photos compared; a difference in $found" + leftOut(count, homs, blank, unlined)
        return Result(
            photos = (0 until count).map { k ->
                when {
                    k in blank -> Photo(k, straighten(photos[k], located[k]!!, DISPLAY_WIDTH), emptyList(), NOTE_BLANK)
                    k in unlined -> Photo(k, display(photos[k], homs[k]!!, w, h), emptyList(), NOTE_UNLINED)
                    else -> Photo(k, homs[k]?.let { display(photos[k], it, w, h) }, differences[k] ?: emptyList())
                }
            },
            status = status,
            millis = (System.nanoTime() - started) / 1_000_000,
        )
    }

    /** The tail of the status line: which photos were left out, and why. */
    private fun leftOut(count: Int, homs: Array<Homography?>, blank: List<Int>, unlined: List<Int>): String = buildString {
        fun names(ks: List<Int>) = (if (ks.size == 1) "photo " else "photos ") + ks.joinToString { "${it + 1}" }
        if (blank.isNotEmpty()) append("; no picture on the screen in ${names(blank)}")
        if (unlined.isNotEmpty()) append("; could not line up ${names(unlined)}")
        val missing = (0 until count).filter { homs[it] == null }
        if (missing.isNotEmpty()) append("; screen not found in ${names(missing)}")
    }

    /**
     * How much picture there is on a located screen: the mean step in brightness between
     * neighbouring pixels across the middle of the screen, straightened to a fixed width so
     * the number does not depend on how close the photo was taken.
     *
     * Every picture in the rounds so far measures 7 or more -- the softest are photos of
     * the pictures off a monitor -- and the plain green screen the room shows between
     * pictures measures 1.5.
     */
    fun detail(photo: RgbImage, screen: ScreenLocator.Screen): Float {
        val straight = straighten(photo, screen, DETAIL_WIDTH).luma()
        val w = straight.width
        val h = straight.height
        var sum = 0L
        var n = 0
        for (y in h / 10 until h - h / 10) {
            for (x in w / 10 until w - w / 10 - 1) {
                sum += abs(straight[x + 1, y] - straight[x, y])
                n++
            }
        }
        return if (n == 0) 0f else sum.toFloat() / n
    }

    /** Whether there is a picture on the screen at all, rather than a plain one between pictures. */
    fun hasPicture(photo: RgbImage, screen: ScreenLocator.Screen): Boolean = detail(photo, screen) >= MIN_DETAIL

    /**
     * Straightens one photo's screen on its outline alone, for a thumbnail taken before
     * the rest of the set exists to line it up against.
     */
    fun straighten(photo: RgbImage, screen: ScreenLocator.Screen, width: Int): RgbImage {
        val height = (width / screen.aspect.coerceIn(MIN_ASPECT, MAX_ASPECT)).roundToInt()
        val c = screen.corners
        val canon = doubleArrayOf(0.0, 0.0, width.toDouble(), 0.0, width.toDouble(), height.toDouble(), 0.0, height.toDouble())
        val hom = Homography.fit(canon, DoubleArray(8) { c[it].toDouble() }) ?: Homography.IDENTITY
        return warpRgbImage(photo, hom, width, height)
    }

    // --- Alignment -------------------------------------------------------

    /**
     * Lines every photo up with the others, in place in [homs], and returns the height of
     * the rectangle they are now all mapped to.
     *
     * Built for outlines that are wrong, because on the phone they were: the first round
     * taken with the app put two of six outlines round the neon instead of the screen, and
     * a third out by twenty pixels on one side. So no photo's outline is trusted beyond
     * getting it roughly the right way up:
     *
     *  1. Each photo is first found in the reference by a coarse search over scale and
     *     shift, at an eighth of the resolution, which is what brings an outline a third too
     *     big back into range.
     *  2. Then by patches, at a quarter, half and full resolution, with each correction the
     *     homography that the most patches agree on (RANSAC). Not a least-squares fit with
     *     the worst trimmed: when one side of a photo is out and the rest is not, the
     *     patches on that side are a minority, and trimming throws away exactly the ones
     *     that would have fixed it.
     *  3. With every photo in the reference's frame, each one's outline is carried into it,
     *     and the rectangle used from then on is the median of them, corner by corner. A
     *     wrong outline is outvoted, including the reference's own.
     *  4. Once more by patches, against the median of all the photos.
     *
     * The reference is the photo the others agree with best, by a quick version of the
     * coarse search between every pair. It used to be the photo with the biggest screen,
     * and on 2026-10-31 that was twice the wrong one: a plain green screen between
     * pictures, and an outline drawn round the neon. Neither agrees with anything.
     */
    private fun align(
        aligned: List<Int>,
        lumas: List<GrayImage>,
        located: Array<ScreenLocator.Screen?>,
        homs: Array<Homography?>,
        w: Int,
        h0: Int,
    ): Alignment {
        var h = h0
        var mask = BooleanArray(w * h) { true }
        for (k in aligned) andScreenMask(mask, located[k]!!, homs[k]!!, w, h)

        val pyramids = aligned.associateWith { Pyramid(warpLuma(lumas[it], homs[it]!!, w, h), mask, w, h) }
        val coarse = pyramids.getValue(aligned[0]).at(GLOBAL_FACTOR)
        val agreement = aligned.associateWith { r ->
            val others = aligned.filter { it != r }
            others.sumOf { k ->
                val p = pyramids.getValue(k)
                coarseSearch(pyramids.getValue(r), p.images[coarse], p.widths[coarse], p.heights[coarse], AGREEMENT_SCALE_STRIDE, AGREEMENT_SHIFT_STRIDE).score
            } / others.size.coerceAtLeast(1)
        }
        val reference = aligned.maxBy { agreement.getValue(it) }
        log("reference photo ${reference + 1}; agreement " + aligned.joinToString(" ") { "${it + 1}:%.2f".format(agreement.getValue(it)) })

        val firstPyramid = pyramids.getValue(reference)
        for (k in aligned) {
            if (k == reference) continue
            var hom = homs[k]!!
            globalSimilarity(firstPyramid, warpLuma(lumas[k], hom, w, h), w, h, k)?.let { hom = hom * it }
            homs[k] = refine(lumas[k], hom, firstPyramid, w, h, "photo ${k + 1} to photo ${reference + 1}").hom
        }

        // The rectangle, by majority.
        val xs = Array(8) { DoubleArray(aligned.size) }
        val p = DoubleArray(2)
        for ((i, k) in aligned.withIndex()) {
            val back = Homography.invert(homs[k]!!) ?: continue
            val c = located[k]!!.corners
            for (j in 0 until 4) {
                back.map(c[j * 2].toDouble(), c[j * 2 + 1].toDouble(), p)
                xs[j * 2][i] = p[0]
                xs[j * 2 + 1][i] = p[1]
            }
        }
        val consensus = DoubleArray(8) { j -> median(xs[j]) }
        fun side(a: Int, b: Int) = kotlin.math.hypot(consensus[a * 2] - consensus[b * 2], consensus[a * 2 + 1] - consensus[b * 2 + 1])
        val aspect = ((side(0, 1) + side(3, 2)) / (side(0, 3) + side(1, 2))).coerceIn(MIN_ASPECT, MAX_ASPECT)
        val reframe = Homography.fit(rectangle(w, (w / aspect).roundToInt()), consensus)
        if (reframe != null) {
            h = (w / aspect).roundToInt()
            for (k in aligned) homs[k] = homs[k]!! * reframe
            mask = BooleanArray(w * h) { true }
            for (k in aligned) andScreenMask(mask, located[k]!!, homs[k]!!, w, h)
        }

        val median = Pyramid(medianOf(aligned.map { warpLuma(lumas[it], homs[it]!!, w, h) }, w * h), mask, w, h)
        log("rectangle by majority: " + consensus.joinToString(" ") { "%.1f".format(it) } + " -> ${w}x$h")
        val agreed = HashMap<Int, Int>()
        for (k in aligned) {
            val refined = refine(lumas[k], homs[k]!!, median, w, h, "photo ${k + 1} to the median")
            homs[k] = refined.hom
            agreed[k] = refined.agreed
        }
        return Alignment(h, agreed)
    }

    /**
     * Where alignment left the photos: the height of the rectangle they are mapped to, and
     * for each how many patches agreed at full resolution against the median of them all.
     */
    private class Alignment(val height: Int, val agreed: Map<Int, Int>)

    private class Refined(val hom: Homography, val agreed: Int)

    /** A reference image and its mask at full, half, quarter and eighth resolution. */
    private inner class Pyramid(full: FloatArray, mask: BooleanArray, w: Int, h: Int) {
        val images = ArrayList<FloatArray>()
        val masks = ArrayList<BooleanArray>()
        val widths = ArrayList<Int>()
        val heights = ArrayList<Int>()

        init {
            var image = full
            var m = mask
            var iw = w
            var ih = h
            for (level in 0 until 4) {
                images.add(image); masks.add(m); widths.add(iw); heights.add(ih)
                image = decimate(image, iw, ih)
                m = decimateMask(m, iw, ih)
                iw /= 2
                ih /= 2
            }
        }

        /** Index of the level at [factor] times smaller: 1, 2, 4 or 8. */
        fun at(factor: Int) = Integer.numberOfTrailingZeros(factor)
    }

    /**
     * Patch corrections at a quarter, half and full resolution, in that order, and how many
     * patches agreed at full resolution.
     */
    private fun refine(luma: GrayImage, start: Homography, ref: Pyramid, w: Int, h: Int, label: String): Refined {
        var hom = start
        var agreed = 0
        val matches = Matches(GRID_X * GRID_Y)
        for (level in LEVELS) {
            val i = ref.at(level.factor)
            var mov = warpLuma(luma, hom, w, h)
            var mw = w
            var mh = h
            repeat(i) {
                mov = decimate(mov, mw, mh)
                mw /= 2
                mh /= 2
            }
            matchPatches(ref.images[i], mov, mw, mh, ref.masks[i], level.patch, level.search, level.factor, matches)
            val correction = fitMatches(matches, w, h, MATCH_TOLERANCE * level.factor)
            log("$label at 1/${level.factor}: ${matches.count} matches, ${lastAgreed} agree" + if (correction == null) ", no correction" else "")
            if (correction != null) hom = hom * correction
            if (level.factor == 1) agreed = if (correction != null) lastAgreed else 0
        }
        return Refined(hom, agreed)
    }

    /**
     * The scale about the centre and the shift that best put the middle of [ref] onto
     * [mov], searched exhaustively at an eighth of the resolution: scale from 0.7 to 1/0.7
     * and shift up to 15% of the width either way. Null when nothing correlates well.
     *
     * As a map from the reference's rectangle into the photo's, so it composes onto the
     * photo's homography like any other correction.
     */
    private fun globalSimilarity(ref: Pyramid, movFull: FloatArray, w: Int, h: Int, k: Int): Homography? {
        val i = ref.at(GLOBAL_FACTOR)
        var mov = movFull
        var mw = w
        var mh = h
        repeat(i) {
            mov = decimate(mov, mw, mh)
            mw /= 2
            mh /= 2
        }
        val found = coarseSearch(ref, mov, mw, mh, 1, 1)
        log("photo ${k + 1}: coarse search %.3f at scale %.3f, shift %d,%d".format(found.score, found.scale, found.dx, found.dy))
        if (found.score < GLOBAL_MIN_CORRELATION) return null
        // In the decimated frame a reference point p lands at c + s * (p + d - c); scaled up,
        // c and p by the factor, and d with them.
        val f = GLOBAL_FACTOR.toDouble()
        val c0 = ref.widths[i] / 2.0 * f
        val c1 = ref.heights[i] / 2.0 * f
        val s = found.scale
        return Homography(
            doubleArrayOf(
                s, 0.0, c0 - s * c0 + s * found.dx * f,
                0.0, s, c1 - s * c1 + s * found.dy * f,
                0.0, 0.0, 1.0,
            )
        )
    }

    private class Coarse(val score: Double, val scale: Double, val dx: Int, val dy: Int)

    /**
     * The exhaustive search behind [globalSimilarity], on a photo already at the coarse
     * level. Every [scaleStride]th scale and [shiftStride]th shift, so that the quick
     * version choosing the reference can afford to run it between every pair of photos.
     */
    private fun coarseSearch(ref: Pyramid, mov: FloatArray, mw: Int, mh: Int, scaleStride: Int, shiftStride: Int): Coarse {
        val i = ref.at(GLOBAL_FACTOR)
        val r = ref.images[i]
        val mask = ref.masks[i]
        val dw = ref.widths[i]
        val dh = ref.heights[i]
        // The template: the middle half of the reference each way, screen pixels only,
        // zero-mean. Half, not more, so that it stays inside the photo across the whole
        // search: at 1.4 times and shifted 15%, a template reaching past the middle half
        // runs off the edge, and every candidate near the right answer is skipped. That
        // is exactly the case the search is for -- one outline round the neon, the other
        // round the screen, a scale of 1.27 between them.
        val x0 = (dw * (0.5 - GLOBAL_TEMPLATE / 2)).toInt()
        val x1 = (dw * (0.5 + GLOBAL_TEMPLATE / 2)).toInt()
        val y0 = (dh * (0.5 - GLOBAL_TEMPLATE / 2)).toInt()
        val y1 = (dh * (0.5 + GLOBAL_TEMPLATE / 2)).toInt()
        val tx = ArrayList<Int>()
        val ty = ArrayList<Int>()
        for (y in y0 until y1) for (x in x0 until x1) if (mask[y * dw + x]) { tx.add(x); ty.add(y) }
        val m = tx.size
        val none = Coarse(-2.0, 1.0, 0, 0)
        if (m < 48) return none
        val a = DoubleArray(m) { r[ty[it] * dw + tx[it]].toDouble() }
        val mean = a.average()
        var na = 0.0
        for (j in 0 until m) { a[j] -= mean; na += a[j] * a[j] }
        na = sqrt(na)
        if (na < 1e-6) return none

        val shift = (dw * GLOBAL_SHIFT).roundToInt()
        val gw = x1 - x0 + 2 * shift
        val gh = y1 - y0 + 2 * shift
        val grid = FloatArray(gw * gh)
        val cx = dw / 2.0
        val cy = dh / 2.0
        var best = -2.0
        var bestScale = 1.0
        var bestDx = 0
        var bestDy = 0
        for (step in 0 until GLOBAL_SCALES step scaleStride) {
            val s = Math.pow(GLOBAL_MIN_SCALE, 1.0 - 2.0 * step / (GLOBAL_SCALES - 1))
            // The photo resampled at this scale over the template's area and every shift.
            for (gy in 0 until gh) {
                for (gx in 0 until gw) {
                    val u = cx + s * (x0 - shift + gx + 0.5 - cx) - 0.5
                    val v = cy + s * (y0 - shift + gy + 0.5 - cy) - 0.5
                    grid[gy * gw + gx] = if (u < 0 || v < 0 || u > mw - 1.001 || v > mh - 1.001) {
                        Float.NaN
                    } else {
                        val ix = u.toInt()
                        val iy = v.toInt()
                        val fx = (u - ix).toFloat()
                        val fy = (v - iy).toFloat()
                        val q = iy * mw + ix
                        (mov[q] * (1 - fx) + mov[q + 1] * fx) * (1 - fy) + (mov[q + mw] * (1 - fx) + mov[q + mw + 1] * fx) * fy
                    }
                }
            }
            for (dy in -shift..shift step shiftStride) {
                for (dx in -shift..shift step shiftStride) {
                    var sb = 0.0
                    var sbb = 0.0
                    var sab = 0.0
                    var outside = false
                    for (j in 0 until m) {
                        val b = grid[(ty[j] - y0 + shift + dy) * gw + (tx[j] - x0 + shift + dx)]
                        if (b.isNaN()) { outside = true; break }
                        sb += b; sbb += b * b; sab += a[j] * b
                    }
                    if (outside) continue
                    val varB = sbb - sb * sb / m
                    if (varB <= 1e-6) continue
                    val score = sab / (na * sqrt(varB))
                    if (score > best) {
                        best = score
                        bestScale = s
                        bestDx = dx
                        bestDy = dy
                    }
                }
            }
        }
        return Coarse(best, bestScale, bestDx, bestDy)
    }

    private fun median(values: DoubleArray): Double {
        val sorted = values.copyOf()
        sorted.sort()
        val n = sorted.size
        return if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2
    }

    private fun rectangle(w: Int, h: Int) =
        doubleArrayOf(0.0, 0.0, w.toDouble(), 0.0, w.toDouble(), h.toDouble(), 0.0, h.toDouble())

    private class Matches(capacity: Int) {
        val src = DoubleArray(capacity * 2)
        val dst = DoubleArray(capacity * 2)
        var count = 0
    }

    /**
     * Finds a grid of [patch]-square patches of [ref] in [mov], each within [search]
     * pixels of where it started, by zero-mean normalised cross-correlation -- which does
     * not care that one photo is brighter than the other. Matches are recorded at
     * [scale] times their coordinates, i.e. in full analysis pixels.
     */
    private fun matchPatches(
        ref: FloatArray,
        mov: FloatArray,
        w: Int,
        h: Int,
        mask: BooleanArray,
        patch: Int,
        search: Int,
        scale: Int,
        out: Matches,
    ) {
        out.count = 0
        val span = 2 * search + 1
        val scores = DoubleArray(span * span)
        val a0 = DoubleArray(patch * patch)
        val area = (patch * patch).toDouble()
        for (j in 0 until GRID_Y) {
            for (i in 0 until GRID_X) {
                val cx = ((i + 0.5) * w / GRID_X).toInt()
                val cy = ((j + 0.5) * h / GRID_Y).toInt()
                val x0 = cx - patch / 2
                val y0 = cy - patch / 2
                if (x0 - search < 0 || y0 - search < 0 || x0 + patch + search > w || y0 + patch + search > h) continue
                if (!allTrue(mask, w, x0, y0, patch)) continue
                var mean = 0.0
                for (py in 0 until patch) for (px in 0 until patch) mean += ref[(y0 + py) * w + x0 + px]
                mean /= area
                var na = 0.0
                for (py in 0 until patch) {
                    for (px in 0 until patch) {
                        val v = ref[(y0 + py) * w + x0 + px] - mean
                        a0[py * patch + px] = v
                        na += v * v
                    }
                }
                na = sqrt(na)
                // A patch of flat sky matches anywhere equally well, so it says nothing.
                if (na / patch < MIN_TEXTURE) continue
                var best = -2.0
                var bx = 0
                var by = 0
                for (sy in -search..search) {
                    for (sx in -search..search) {
                        var sb = 0.0
                        var sbb = 0.0
                        var sab = 0.0
                        for (py in 0 until patch) {
                            var m = (y0 + py + sy) * w + x0 + sx
                            var a = py * patch
                            for (px in 0 until patch) {
                                val b = mov[m].toDouble()
                                sb += b
                                sbb += b * b
                                sab += a0[a] * b
                                m++
                                a++
                            }
                        }
                        val varB = sbb - sb * sb / area
                        val score = if (varB <= 1e-6) -2.0 else sab / (na * sqrt(varB))
                        scores[(sy + search) * span + sx + search] = score
                        if (score > best) {
                            best = score
                            bx = sx
                            by = sy
                        }
                    }
                }
                if (best < MIN_CORRELATION) continue
                val fx = bx + parabolicPeak(scores, span, bx + search, by + search, 1)
                val fy = by + parabolicPeak(scores, span, bx + search, by + search, span)
                out.src[out.count * 2] = cx.toDouble() * scale
                out.src[out.count * 2 + 1] = cy.toDouble() * scale
                out.dst[out.count * 2] = (cx + fx) * scale
                out.dst[out.count * 2 + 1] = (cy + fy) * scale
                out.count++
            }
        }
    }

    private fun allTrue(mask: BooleanArray, w: Int, x0: Int, y0: Int, size: Int): Boolean {
        for (y in y0 until y0 + size) for (x in x0 until x0 + size) if (!mask[y * w + x]) return false
        return true
    }

    /** Sub-sample offset of a peak from its neighbours [stride] apart either side. */
    private fun parabolicPeak(scores: DoubleArray, span: Int, ix: Int, iy: Int, stride: Int): Double {
        val along = if (stride == 1) ix else iy
        if (along <= 0 || along >= span - 1) return 0.0
        val c = iy * span + ix
        val l = scores[c - stride]
        val m = scores[c]
        val r = scores[c + stride]
        val d = l - 2 * m + r
        return if (d < 0) (0.5 * (l - r) / d).coerceIn(-0.5, 0.5) else 0.0
    }

    /**
     * The homography from reference to photo that the most matches agree on, to within
     * [tolerance] pixels: RANSAC over four-match samples, then refitted on everything that
     * agreed. Null when too few agree, or when what they agree on is too large a move to be
     * a correction rather than a mistake.
     *
     * The sampling is seeded, so the same photos always give the same answer.
     */
    /** How many matches agreed with the last [fitMatches], for the log. */
    private var lastAgreed = 0

    private fun fitMatches(matches: Matches, w: Int, h: Int, tolerance: Double): Homography? {
        val total = matches.count
        lastAgreed = 0
        if (total < MIN_MATCHES) return null
        val random = java.util.Random(RANSAC_SEED)
        val src = DoubleArray(8)
        val dst = DoubleArray(8)
        val pick = IntArray(4)
        val p = DoubleArray(2)
        var bestCount = 0
        var best = BooleanArray(total)
        val agree = BooleanArray(total)
        fun inliers(hom: Homography, out: BooleanArray): Int {
            var n = 0
            for (i in 0 until total) {
                hom.map(matches.src[i * 2], matches.src[i * 2 + 1], p)
                val dx = p[0] - matches.dst[i * 2]
                val dy = p[1] - matches.dst[i * 2 + 1]
                out[i] = dx * dx + dy * dy <= tolerance * tolerance
                if (out[i]) n++
            }
            return n
        }
        repeat(RANSAC_ITERATIONS) {
            for (j in 0 until 4) {
                var i: Int
                do { i = random.nextInt(total) } while ((0 until j).any { pick[it] == i })
                pick[j] = i
                src[j * 2] = matches.src[i * 2]; src[j * 2 + 1] = matches.src[i * 2 + 1]
                dst[j * 2] = matches.dst[i * 2]; dst[j * 2 + 1] = matches.dst[i * 2 + 1]
            }
            val hom = Homography.fit(src, dst, 4) ?: return@repeat
            val n = inliers(hom, agree)
            if (n > bestCount) {
                bestCount = n
                best = agree.copyOf()
            }
        }
        if (bestCount < MIN_MATCHES) return null
        var fitted: Homography? = null
        repeat(2) {
            val kept = best.count { it }
            if (kept < MIN_MATCHES) return null
            val ks = DoubleArray(kept * 2)
            val kd = DoubleArray(kept * 2)
            var j = 0
            for (i in 0 until total) {
                if (!best[i]) continue
                ks[j * 2] = matches.src[i * 2]; ks[j * 2 + 1] = matches.src[i * 2 + 1]
                kd[j * 2] = matches.dst[i * 2]; kd[j * 2 + 1] = matches.dst[i * 2 + 1]
                j++
            }
            val hom = Homography.fit(ks, kd, kept) ?: return null
            fitted = hom
            lastAgreed = inliers(hom, best)
        }
        val hom = fitted ?: return null
        // A correction, not a new answer: no corner of the rectangle may move further
        // than this, or the matches have locked onto something else.
        val limit = w * MAX_CORRECTION
        for (corner in 0 until 4) {
            val x = if (corner == 1 || corner == 2) w.toDouble() else 0.0
            val y = if (corner >= 2) h.toDouble() else 0.0
            hom.map(x, y, p)
            if (abs(p[0] - x) > limit || abs(p[1] - y) > limit) return null
        }
        return hom
    }

    // --- Comparison ------------------------------------------------------

    /**
     * Scales [channel] onto [target] as a gain and an offset, fitted on a sparse lattice of
     * screen pixels, refitted three times without the pixels furthest off -- which is
     * where this photo's difference is, and exactly what must not drag the fit.
     */
    private fun normalise(channel: FloatArray, target: FloatArray, mask: BooleanArray, w: Int, h: Int) {
        val xs = ArrayList<Float>()
        val ts = ArrayList<Float>()
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val i = y * w + x
                if (mask[i]) {
                    xs.add(channel[i])
                    ts.add(target[i])
                }
                x += NORMALISE_STRIDE
            }
            y += NORMALISE_STRIDE
        }
        val m = xs.size
        if (m < 16) return
        val keep = BooleanArray(m) { true }
        val residual = FloatArray(m)
        var gain = 1.0
        var offset = 0.0
        repeat(3) {
            var sn = 0.0; var sx = 0.0; var st = 0.0; var sxx = 0.0; var sxt = 0.0
            for (i in 0 until m) {
                if (!keep[i]) continue
                val x = xs[i].toDouble()
                val t = ts[i].toDouble()
                sn++; sx += x; st += t; sxx += x * x; sxt += x * t
            }
            val den = sn * sxx - sx * sx
            if (sn < 16 || abs(den) < 1e-9) return@repeat
            gain = (sn * sxt - sx * st) / den
            offset = (st - gain * sx) / sn
            for (i in 0 until m) residual[i] = abs((gain * xs[i] + offset - ts[i]).toFloat())
            val sorted = residual.copyOf()
            sorted.sort()
            val limit = max(3f * sorted[m / 2], 2f)
            for (i in 0 until m) keep[i] = residual[i] < limit
        }
        val g = gain.toFloat()
        val o = offset.toFloat()
        for (i in channel.indices) channel[i] = g * channel[i] + o
    }

    /**
     * How far each pixel of [photo] is from the median, as the summed absolute difference
     * of its three channels, forgiving misalignment of up to [SHIFT_TOLERANCE] pixels --
     * both ways round. Zero off the mask.
     *
     * Both ways, because one way only forgives in one direction. Matching each photo pixel
     * to the best median pixel near it catches anything the photo has that the median
     * does not, but a small thing the photo has *lost* disappears: the photo's plain wall
     * finds plain wall in the median a pixel or two from the missing detail. That is how
     * a row of five windows, each three pixels wide, went missing from a castle and the
     * photo came back as unchanged -- in all three rounds that had it. Matching each median
     * pixel to the best photo pixel near it catches exactly that, so the difference at a
     * pixel is the larger of the two. An edge both have is still forgiven either way.
     *
     * A pixel nearby counts as every value between it and half way to the next one. Shifts
     * of whole pixels are not enough on their own: where black meets white one pixel to the
     * next is 60 levels in each channel, so two photos half a pixel apart differ there by
     * 100 at every shift. On 2026-12-22 the side of a picture frame, half a pixel out, scored
     * more than the foot missing from a lamp stand.
     */
    private fun difference(
        photo: Spread,
        median: Spread,
        mask: BooleanArray,
        w: Int,
        h: Int,
        out: FloatArray,
    ) {
        val back = FloatArray(out.size)
        java.util.Arrays.fill(out, Float.MAX_VALUE)
        java.util.Arrays.fill(back, Float.MAX_VALUE)
        val (pr, pg, pb) = photo.planes
        val (mr, mg, mb) = median.planes
        val (prLow, pgLow, pbLow) = photo.low
        val (prHigh, pgHigh, pbHigh) = photo.high
        val (mrLow, mgLow, mbLow) = median.low
        val (mrHigh, mgHigh, mbHigh) = median.high
        for (dy in -SHIFT_TOLERANCE..SHIFT_TOLERANCE) {
            for (dx in -SHIFT_TOLERANCE..SHIFT_TOLERANCE) {
                for (y in 0 until h) {
                    val sy = (y + dy).coerceIn(0, h - 1)
                    for (x in 0 until w) {
                        val i = y * w + x
                        if (!mask[i]) continue
                        val j = sy * w + (x + dx).coerceIn(0, w - 1)
                        // The photo pixel against a median pixel nearby, and the median
                        // pixel against a photo pixel nearby.
                        val d = beyond(pr[i], mrLow[j], mrHigh[j]) + beyond(pg[i], mgLow[j], mgHigh[j]) + beyond(pb[i], mbLow[j], mbHigh[j])
                        if (d < out[i]) out[i] = d
                        val e = beyond(mr[i], prLow[j], prHigh[j]) + beyond(mg[i], pgLow[j], pgHigh[j]) + beyond(mb[i], pbLow[j], pbHigh[j])
                        if (e < back[i]) back[i] = e
                    }
                }
            }
        }
        for (i in out.indices) out[i] = if (mask[i]) max(out[i], back[i]) else 0f
    }

    /** An image as red, green and blue, with the least and greatest of each half a pixel round every pixel. */
    private inner class Spread(val planes: Array<FloatArray>, w: Int, h: Int) {
        val low = Array(3) { reach(planes[it], w, h, -1f) }
        val high = Array(3) { reach(planes[it], w, h, 1f) }
    }

    /**
     * Runs [work] for 0 until [count], [WORKERS] at a time, and returns when all are done.
     * Not all at once: each photo compared takes some seven planes while it is, and a round
     * taken with the phone on its side has planes three times the size.
     */
    private fun inParallel(count: Int, work: (Int) -> Unit) {
        val next = java.util.concurrent.atomic.AtomicInteger()
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable>()
        val workers = List(min(WORKERS, count)) {
            kotlin.concurrent.thread(name = "spot-compare") {
                try {
                    while (failure.get() == null) {
                        val i = next.getAndIncrement()
                        if (i >= count) break
                        work(i)
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                }
            }
        }
        workers.forEach { it.join() }
        failure.get()?.let { throw it }
    }

    /** How far [v] is outside [low]..[high]. */
    private fun beyond(v: Float, low: Float, high: Float): Float = if (v < low) low - v else if (v > high) v - high else 0f

    /**
     * The least ([sign] -1) or greatest (1) value [plane] takes between each pixel and half
     * way to its four neighbours.
     */
    private fun reach(plane: FloatArray, w: Int, h: Int, sign: Float): FloatArray {
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                val v = plane[i]
                var most = 0f
                if (x > 0) most = max(most, sign * (plane[i - 1] - v))
                if (x < w - 1) most = max(most, sign * (plane[i + 1] - v))
                if (y > 0) most = max(most, sign * (plane[i - w] - v))
                if (y < h - 1) most = max(most, sign * (plane[i + w] - v))
                out[i] = v + sign * most / 2
            }
        }
        return out
    }

    /**
     * How far photo [index] stands out at each pixel beyond the typical other photo there:
     * its difference from the median less the median of everyone else's, never below zero.
     * Everyone else who can see that pixel, that is.
     *
     * A difference is in one photo and nowhere else. What several photos differ at -- the
     * edges alignment leaves a pixel out, glare on part of the screen, a stretch of sky the
     * camera clips -- is not, and subtracting what the others show there takes it away.
     * That matters most for a photo taken at a different exposure from the rest: on
     * 2026-11-19 one came back with three boxes in a clipped sky and none on the sailboat
     * that had been added to the shelf, which measured this way is its strongest thing.
     */
    private fun uniqueness(diffs: Array<FloatArray>, index: Int, masks: List<BooleanArray>, out: FloatArray) {
        val mask = masks[index]
        val others = FloatArray(diffs.size - 1)
        for (p in out.indices) {
            if (!mask[p]) {
                out[p] = 0f
                continue
            }
            var j = 0
            for (q in diffs.indices) if (q != index && masks[q][p]) others[j++] = diffs[q][p]
            // Insertion sort; a handful of values.
            val m = j
            for (a in 1 until m) {
                val v = others[a]
                var b = a - 1
                while (b >= 0 && others[b] > v) {
                    others[b + 1] = others[b]
                    b--
                }
                others[b + 1] = v
            }
            val typical = if (m % 2 == 1) others[m / 2] else (others[m / 2 - 1] + others[m / 2]) * 0.5f
            out[p] = max(0f, diffs[index][p] - typical)
        }
    }

    /**
     * The one difference in a photo: the strongest compact thing in its [uniqueness] map.
     *
     * Every picture the room shows has exactly one difference, so a photo always gets a
     * box. The threshold is the photo's own noise -- the median plus twenty median absolute
     * deviations -- but never under [ABSOLUTE_THRESHOLD]; when nothing compact clears it the
     * threshold is halved, twice, and what is found then is marked [Difference.faint].
     * Before 2026-11-19 a photo with nothing over the threshold was reported as the
     * original picture, and in the room that was five photos with a real difference in.
     *
     * Not every blob is a candidate:
     *
     *  - A strip of bezel that [ScreenEdges] left in: touching the edge of the compared area,
     *    darker than the picture there, and running along the edge -- or not reaching far in
     *    from it and as dark as the bezel. How it lies to the edge is what counts, not that
     *    it is thin: the rule used to take anything thin near the edge, and on 2026-12-22
     *    took the cord missing from a lamp, which runs straight in from it.
     *  - A blob covering more than [MAX_AREA_FRACTION] of the screen is the whole photo
     *    being lit differently, not a thing in it.
     */
    private fun strongest(
        map: FloatArray,
        photo: Array<FloatArray>,
        median: Array<FloatArray>,
        mask: BooleanArray,
        w: Int,
        h: Int,
    ): Difference? {
        val n = w * h
        val histogram = IntArray(HISTOGRAM_BINS)
        var total = 0
        for (i in 0 until n) {
            if (!mask[i]) continue
            histogram[map[i].toInt().coerceIn(0, HISTOGRAM_BINS - 1)]++
            total++
        }
        if (total == 0) return null
        val med = percentile(histogram, total, 0.5f)
        val deviation = IntArray(HISTOGRAM_BINS)
        for (i in 0 until n) {
            if (!mask[i]) continue
            deviation[abs(map[i].toInt() - med).coerceIn(0, HISTOGRAM_BINS - 1)]++
        }
        val mad = percentile(deviation, total, 0.5f)
        val threshold = max(ABSOLUTE_THRESHOLD, med + NOISE_DEVIATIONS * mad).toFloat()

        // How far in from the edge of the compared area each pixel is, for telling a
        // difference from the bezel sliding over the picture.
        val depth = depths(mask, w, h)
        val maxArea = total * MAX_AREA_FRACTION

        var t = threshold
        for (attempt in 0 until THRESHOLD_HALVINGS + 1) {
            val all = candidates(map, photo, median, mask, depth, w, h, t)
            val best = all.filter { !it.strip && it.area <= maxArea }.maxByOrNull { it.score }
            if (best != null) return best.toDifference(w, h, faint = attempt > 0 || best.score < FAINT_SCORE)
            if (attempt == THRESHOLD_HALVINGS) {
                // Nothing compact anywhere: the strongest of whatever there was.
                return all.maxByOrNull { it.score }?.toDifference(w, h, faint = true)
            }
            t /= 2
        }
        return null
    }

    private class Candidate(
        val score: Float,
        val area: Int,
        val strip: Boolean,
        val x0: Int,
        val y0: Int,
        val x1: Int,
        val y1: Int,
    ) {
        fun toDifference(w: Int, h: Int, faint: Boolean) = Difference(
            left = x0.toFloat() / w,
            top = y0.toFloat() / h,
            right = (x1 + 1).toFloat() / w,
            bottom = (y1 + 1).toFloat() / h,
            score = score,
            faint = faint,
        )
    }

    /** Everything over [threshold], pieces within a few pixels of each other merged. */
    private fun candidates(
        map: FloatArray,
        photo: Array<FloatArray>,
        median: Array<FloatArray>,
        mask: BooleanArray,
        depth: IntArray,
        w: Int,
        h: Int,
        threshold: Float,
    ): List<Candidate> {
        val n = w * h
        val core = BooleanArray(n) { mask[it] && map[it] > threshold }
        // Pieces of one thing -- a crescent and its star, the two halves of a sail either
        // side of the mast -- are merged by growing each piece a little before labelling.
        val grown = core.copyOf()
        erodeOrDilate(grown, w, h, MERGE_DISTANCE, dilate = true)

        val label = BooleanArray(n)
        val queue = IntArray(n)
        val found = ArrayList<Candidate>()
        for (start in 0 until n) {
            if (!grown[start] || label[start]) continue
            var head = 0
            var tail = 0
            label[start] = true
            queue[tail++] = start
            var score = 0.0
            var area = 0
            var nearEdge = 0
            var shallowest = Int.MAX_VALUE
            var deepest = 0
            var photoLight = 0.0
            var medianLight = 0.0
            var x0 = w
            var y0 = h
            var x1 = -1
            var y1 = -1
            while (head < tail) {
                val i = queue[head++]
                val x = i % w
                val y = i / w
                if (core[i]) {
                    score += map[i] - threshold
                    area++
                    if (depth[i] <= EDGE_BAND) nearEdge++
                    shallowest = min(shallowest, depth[i])
                    deepest = max(deepest, depth[i])
                    photoLight += photo[0][i] + photo[1][i] + photo[2][i]
                    medianLight += median[0][i] + median[1][i] + median[2][i]
                    if (x < x0) x0 = x
                    if (x > x1) x1 = x
                    if (y < y0) y0 = y
                    if (y > y1) y1 = y
                }
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny < 0 || ny >= h) continue
                    for (dx in -1..1) {
                        val nx = x + dx
                        if (nx < 0 || nx >= w) continue
                        val j = ny * w + nx
                        if (grown[j] && !label[j]) {
                            label[j] = true
                            queue[tail++] = j
                        }
                    }
                }
            }
            if (x1 < 0) continue
            // How far it reaches in from the edge, and how far it runs along it.
            val across = deepest - shallowest + 1
            val along = area.toFloat() / across
            val strip = nearEdge > area * EDGE_FRACTION &&
                shallowest <= EDGE_TOUCHING &&
                photoLight < medianLight &&
                (along >= across * EDGE_STRIP_ASPECT || (across <= EDGE_STRIP_WIDTH && photoLight / (3 * area) < BEZEL_LIGHT))
            found.add(Candidate(score.toFloat(), area, strip, x0, y0, x1, y1))
        }
        return found
    }

    /** For each pixel of [mask], how many steps it is in from the nearest pixel that is not; zero off it. */
    private fun depths(mask: BooleanArray, w: Int, h: Int): IntArray {
        val out = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                if (!mask[i]) continue
                val left = if (x > 0) out[i - 1] else 0
                val up = if (y > 0) out[i - w] else 0
                out[i] = min(left, up) + 1
            }
        }
        for (y in h - 1 downTo 0) {
            for (x in w - 1 downTo 0) {
                val i = y * w + x
                if (!mask[i]) continue
                val right = if (x < w - 1) out[i + 1] else 0
                val down = if (y < h - 1) out[i + w] else 0
                out[i] = min(out[i], min(right, down) + 1)
            }
        }
        return out
    }

    private fun percentile(histogram: IntArray, total: Int, fraction: Float): Int {
        val rank = (total * fraction).toInt()
        var acc = 0
        for (v in histogram.indices) {
            acc += histogram[v]
            if (acc > rank) return v
        }
        return histogram.size - 1
    }

    // --- Image plumbing --------------------------------------------------

    /** The straightened screen at [DISPLAY_WIDTH], for showing. */
    private fun display(photo: RgbImage, hom: Homography, w: Int, h: Int): RgbImage {
        val dh = (DISPLAY_WIDTH.toDouble() * h / w).roundToInt()
        return warpRgbImage(photo, hom * Homography.scale(w.toDouble() / DISPLAY_WIDTH, h.toDouble() / dh), DISPLAY_WIDTH, dh)
    }

    /** Clears every [mask] pixel that does not land on [screen]'s own pixels through [hom]. */
    private fun andScreenMask(mask: BooleanArray, screen: ScreenLocator.Screen, hom: Homography, w: Int, h: Int) {
        val p = DoubleArray(2)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                if (!mask[i]) continue
                hom.map(x + 0.5, y + 0.5, p)
                if (!screen.contains(p[0], p[1])) mask[i] = false
            }
        }
    }

    private fun warpLuma(src: GrayImage, hom: Homography, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        val p = DoubleArray(2)
        val sw = src.width
        val sh = src.height
        for (y in 0 until h) {
            for (x in 0 until w) {
                hom.map(x + 0.5, y + 0.5, p)
                val u = (p[0] - 0.5).coerceIn(0.0, sw - 1.001)
                val v = (p[1] - 0.5).coerceIn(0.0, sh - 1.001)
                val ix = u.toInt()
                val iy = v.toInt()
                val fx = (u - ix).toFloat()
                val fy = (v - iy).toFloat()
                val i = iy * sw + ix
                val a = (src.data[i].toInt() and 0xFF) * (1 - fx) + (src.data[i + 1].toInt() and 0xFF) * fx
                val b = (src.data[i + sw].toInt() and 0xFF) * (1 - fx) + (src.data[i + sw + 1].toInt() and 0xFF) * fx
                out[y * w + x] = a * (1 - fy) + b * fy
            }
        }
        return out
    }

    private fun warpRgb(src: RgbImage, hom: Homography, w: Int, h: Int): Array<FloatArray> {
        val planes = Array(3) { FloatArray(w * h) }
        sampleRgb(src, hom, w, h) { i, r, g, b ->
            planes[0][i] = r
            planes[1][i] = g
            planes[2][i] = b
        }
        return planes
    }

    private fun warpRgbImage(src: RgbImage, hom: Homography, w: Int, h: Int): RgbImage {
        val out = RgbImage(w, h)
        sampleRgb(src, hom, w, h) { i, r, g, b ->
            out.data[i * 3] = (r + 0.5f).toInt().coerceIn(0, 255).toByte()
            out.data[i * 3 + 1] = (g + 0.5f).toInt().coerceIn(0, 255).toByte()
            out.data[i * 3 + 2] = (b + 0.5f).toInt().coerceIn(0, 255).toByte()
        }
        return out
    }

    private inline fun sampleRgb(src: RgbImage, hom: Homography, w: Int, h: Int, sink: (Int, Float, Float, Float) -> Unit) {
        val p = DoubleArray(2)
        val sw = src.width
        val sh = src.height
        val d = src.data
        for (y in 0 until h) {
            for (x in 0 until w) {
                hom.map(x + 0.5, y + 0.5, p)
                val u = (p[0] - 0.5).coerceIn(0.0, sw - 1.001)
                val v = (p[1] - 0.5).coerceIn(0.0, sh - 1.001)
                val ix = u.toInt()
                val iy = v.toInt()
                val fx = (u - ix).toFloat()
                val fy = (v - iy).toFloat()
                val i00 = (iy * sw + ix) * 3
                val i01 = i00 + 3
                val i10 = i00 + sw * 3
                val i11 = i10 + 3
                val w00 = (1 - fx) * (1 - fy)
                val w01 = fx * (1 - fy)
                val w10 = (1 - fx) * fy
                val w11 = fx * fy
                val r = (d[i00].toInt() and 0xFF) * w00 + (d[i01].toInt() and 0xFF) * w01 +
                    (d[i10].toInt() and 0xFF) * w10 + (d[i11].toInt() and 0xFF) * w11
                val g = (d[i00 + 1].toInt() and 0xFF) * w00 + (d[i01 + 1].toInt() and 0xFF) * w01 +
                    (d[i10 + 1].toInt() and 0xFF) * w10 + (d[i11 + 1].toInt() and 0xFF) * w11
                val b = (d[i00 + 2].toInt() and 0xFF) * w00 + (d[i01 + 2].toInt() and 0xFF) * w01 +
                    (d[i10 + 2].toInt() and 0xFF) * w10 + (d[i11 + 2].toInt() and 0xFF) * w11
                sink(y * w + x, r, g, b)
            }
        }
    }

    /**
     * Per-pixel median of equally sized planes; the mean of the middle two for an even count.
     * With [masks], of the planes whose mask is set at that pixel, or of all of them where
     * none is.
     */
    private fun medianOf(planes: List<FloatArray>, n: Int, masks: List<BooleanArray>? = null): FloatArray {
        val out = FloatArray(n)
        val v = FloatArray(planes.size)
        for (i in 0 until n) {
            val some = masks != null && masks.any { it[i] }
            var k = 0
            for (j in planes.indices) {
                if (some && !masks!![j][i]) continue
                // Insertion sort; k is a handful.
                val x = planes[j][i]
                var p = k++ - 1
                while (p >= 0 && v[p] > x) {
                    v[p + 1] = v[p]
                    p--
                }
                v[p + 1] = x
            }
            out[i] = if (k % 2 == 1) v[k / 2] else (v[k / 2 - 1] + v[k / 2]) * 0.5f
        }
        return out
    }

    /**
     * Each pixel from whichever photo is brightest there: round the edge, the one that shows
     * picture if any does, since the bezel is as dark as anything in it. The median is bezel
     * wherever most of the photos have bezel.
     */
    private fun brightest(stacks: List<Array<FloatArray>>, n: Int): Array<FloatArray> {
        val out = Array(3) { FloatArray(n) }
        for (i in 0 until n) {
            val from = stacks.maxBy { it[0][i] + it[1][i] + it[2][i] }
            for (c in 0 until 3) out[c][i] = from[c][i]
        }
        return out
    }

    /** Halves a plane by averaging each 2x2 block. */
    private fun decimate(src: FloatArray, w: Int, h: Int): FloatArray {
        val hw = w / 2
        val hh = h / 2
        val out = FloatArray(hw * hh)
        for (y in 0 until hh) {
            for (x in 0 until hw) {
                val i = 2 * y * w + 2 * x
                out[y * hw + x] = (src[i] + src[i + 1] + src[i + w] + src[i + w + 1]) * 0.25f
            }
        }
        return out
    }

    /** Halves a mask, keeping a block only when all four of its pixels are set. */
    private fun decimateMask(src: BooleanArray, w: Int, h: Int): BooleanArray {
        val hw = w / 2
        val hh = h / 2
        return BooleanArray(hw * hh) { j ->
            val i = 2 * (j / hw) * w + 2 * (j % hw)
            src[i] && src[i + 1] && src[i + w] && src[i + w + 1]
        }
    }

    /** Box blur of radius one, in place, edges clamped. */
    private fun boxBlur(plane: FloatArray, w: Int, h: Int) {
        val tmp = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val l = plane[row + max(0, x - 1)]
                val r = plane[row + min(w - 1, x + 1)]
                tmp[row + x] = (l + plane[row + x] + r) / 3f
            }
        }
        for (y in 0 until h) {
            val up = max(0, y - 1) * w
            val down = min(h - 1, y + 1) * w
            val row = y * w
            for (x in 0 until w) plane[row + x] = (tmp[up + x] + tmp[row + x] + tmp[down + x]) / 3f
        }
    }

    private fun erode(mask: BooleanArray, w: Int, h: Int, times: Int) = erodeOrDilate(mask, w, h, times, dilate = false)

    /**
     * Four-neighbour erosion or dilation, [times] over. Outside the rectangle counts as
     * unset: its edges are the screen's sides, and the margin has to come in from them too.
     */
    private fun erodeOrDilate(mask: BooleanArray, w: Int, h: Int, times: Int, dilate: Boolean) {
        val tmp = BooleanArray(w * h)
        repeat(times) {
            System.arraycopy(mask, 0, tmp, 0, w * h)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val i = y * w + x
                    val l = x > 0 && tmp[i - 1]
                    val r = x < w - 1 && tmp[i + 1]
                    val u = y > 0 && tmp[i - w]
                    val d = y < h - 1 && tmp[i + w]
                    mask[i] = if (dilate) tmp[i] || l || r || u || d else tmp[i] && l && r && u && d
                }
            }
        }
    }

    companion object {
        /** The mode's id on the landing page and in the pipeline. */
        const val ID = "spot"

        /** Photos the room shows, and the app takes, per round. */
        const val PHOTOS = 7

        /** Fewest photos a median can name the original from. */
        const val MIN_PHOTOS = 3

        /**
         * Width of the straightened screen everything is compared at. About the screen's
         * own width in a 1080p frame held at arm's length, so nothing is invented by
         * upsampling and little thrown away.
         */
        const val ANALYSIS_WIDTH = 640

        /** Width of the straightened screen handed back for showing. */
        const val DISPLAY_WIDTH = 960

        private const val DEFAULT_ASPECT = 1.75
        private const val MIN_ASPECT = 0.5
        private const val MAX_ASPECT = 4.0

        /** Patches matched, across and down. */
        private const val GRID_X = 12
        private const val GRID_Y = 8

        private class Level(val factor: Int, val patch: Int, val search: Int)

        /**
         * Patch size and search radius at a quarter, a half and full resolution. The
         * quarter's eight pixels reach 32 at full size, which is what a side the outline put
         * twenty pixels out needs.
         */
        private val LEVELS = listOf(Level(4, 16, 8), Level(2, 24, 6), Level(1, 40, 3))

        /** A patch must vary at least this much, as a standard deviation in luma, to be matched. */
        private const val MIN_TEXTURE = 12.0

        /** Correlation a match must reach to be believed. */
        private const val MIN_CORRELATION = 0.8

        private const val MIN_MATCHES = 6

        /** How far off a match may be and still agree with a correction, in pixels at full resolution, per level factor. */
        private const val MATCH_TOLERANCE = 1.5

        private const val RANSAC_ITERATIONS = 400
        private const val RANSAC_SEED = 20261023L

        /** Largest move of a rectangle corner a correction may make, as a fraction of the width. */
        private const val MAX_CORRECTION = 0.15

        /** The coarse search: at an eighth of the resolution, over these scales and shifts. */
        private const val GLOBAL_FACTOR = 8
        private const val GLOBAL_MIN_SCALE = 0.7
        private const val GLOBAL_SCALES = 31
        private const val GLOBAL_SHIFT = 0.15
        private const val GLOBAL_MIN_CORRELATION = 0.5
        private const val GLOBAL_TEMPLATE = 0.5

        /** The quick coarse search between every pair, for the reference: every third scale, every other shift. */
        private const val AGREEMENT_SCALE_STRIDE = 3
        private const val AGREEMENT_SHIFT_STRIDE = 2

        /**
         * Patches that must agree at full resolution against the median for a photo to be
         * compared. Every photo that lined up in the rounds so far had 40 or more.
         */
        private const val MIN_LINED_UP = 12

        /** Width a screen is straightened to for [detail], and the least detail that is a picture. */
        private const val DETAIL_WIDTH = 320
        private const val MIN_DETAIL = 4f

        const val NOTE_BLANK = "no picture on the screen"
        const val NOTE_UNLINED = "could not line this one up with the others"

        /** How far in from the outlines the photos are evened out, as a fraction of the width. */
        private const val INSIDE_FRACTION = 0.03

        /** The common screen must be at least this much of the rectangle. */
        private const val MIN_MASK_FRACTION = 0.3

        private const val NORMALISE_STRIDE = 3

        /** Misalignment forgiven when comparing, in pixels either way. */
        private const val SHIFT_TOLERANCE = 2

        /** Photos compared at once. */
        private const val WORKERS = 3

        /** Summed over three channels, so 0..765. */
        private const val HISTOGRAM_BINS = 766
        /**
         * On the [uniqueness] map, which is a photo's difference less the typical other
         * photo's at the same place, so lower than the plain difference's 80 it replaced.
         */
        private const val ABSOLUTE_THRESHOLD = 40
        private const val NOISE_DEVIATIONS = 20

        /** Times the threshold is halved looking for something compact, before giving up. */
        private const val THRESHOLD_HALVINGS = 2

        /** A blob bigger than this share of the screen is the photo's lighting, not a thing in it. */
        private const val MAX_AREA_FRACTION = 0.06f

        /**
         * An edge blob no thicker than this, in pixels, or this many times as long as it is
         * thick, is the bezel's parallax. The moon and the candle that the edge used to hide
         * are both about as tall as they are wide.
         */
        private const val EDGE_STRIP_WIDTH = 8
        private const val EDGE_STRIP_ASPECT = 3

        /** Width of the band along the compared area's edge, in pixels, and how much of a difference may lie in it. */
        private const val EDGE_BAND = 10
        private const val EDGE_FRACTION = 0.6

        /** The bezel comes in from the edge, so a strip of it starts within this many pixels of it. */
        private const val EDGE_TOUCHING = 2

        /** Mean of the three channels under which a pixel can be bezel; the darkest art is about as dark. */
        private const val BEZEL_LIGHT = 50f

        /** Pieces closer than about twice this, in pixels, are one difference. */
        private const val MERGE_DISTANCE = 3

        /**
         * Under this a difference is marked faint. The faintest real ones in the rounds so
         * far -- a rock at the bottom edge, a thin cloud, castle windows three pixels wide --
         * score 600 to 2,300; the strongest stray beside nothing, about 700.
         */
        private const val FAINT_SCORE = 2500f
    }
}
