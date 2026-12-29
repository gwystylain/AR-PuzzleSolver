package com.puzzlesolver.core.puzzle.undercover

import com.puzzlesolver.core.image.RgbImage
import com.puzzlesolver.core.puzzle.link.LinkPalette
import kotlin.math.hypot

/**
 * Reads an Undercover wall in one pan, frame by frame, into an [UndercoverWall].
 *
 * Every frame's lit buttons ([UndercoverFrameReader]) go on one map of the wall. Buttons are
 * all alike and one apart, so a pan that jumps half a button could be followed wrongly without
 * anything looking amiss -- but the boards are in random colours, and slid by one button a
 * board agrees with itself one time in five. So a frame is followed by where its buttons were
 * a frame ago, and then *checked* by colour against the map; when they disagree, or the pan was
 * lost, every place on the map is tried and the one that agrees is taken. A board of few
 * colours that agrees in several places is left to the following.
 *
 * Each group in the frame is placed by itself, starting from where the biggest puts it, since
 * the dark columns between two groups are only counted from their spacing.
 *
 * The scan is finished once the shape and three boards each side of it have been read, both
 * ends of the wall have been seen, and the shape has been found. The user can finish it by
 * hand before that: the answer is on the wall as soon as the shape and its board both are.
 */
class UndercoverScanner(private val log: (String) -> Unit = {}) {

    enum class Phase { WAITING, TRACKING, LOST, DONE }

    class Progress(
        val phase: Phase,
        /** Lit buttons in this frame. */
        val inView: Int,
        /** Boards on the wall so far. */
        val boards: Int,
        val shapeSeen: Boolean,
        /** The shape has been found in a board, button for button. */
        val found: Boolean,
        val message: String,
    )

    /** One button of the map: the sum of every look at it. */
    private class Spot {
        var x = 0f
        var y = 0f
        var r = 0f
        var g = 0f
        var b = 0f
        var looks = 0

        fun add(p: UndercoverFrameReader.Button) {
            x += p.chromaX
            y += p.chromaY
            r += p.r
            g += p.g
            b += p.b
            looks++
        }

        fun agrees(p: UndercoverFrameReader.Button) = hypot(x / looks - p.chromaX, y / looks - p.chromaY) < SAME_COLOUR
    }

    private class Placed(val x: Float, val y: Float, val col: Int, val row: Int)

    private val reader = UndercoverFrameReader()
    private val map = HashMap<Long, Spot>()
    private var previous: List<Placed> = emptyList()
    private var previousNanos = 0L
    private var velX = 0f
    private var velY = 0f
    private var leftSeen = 0
    private var rightSeen = 0
    private var frames = 0
    private var phase = Phase.WAITING
    private var wall: UndercoverWall? = null
    private var answer: UndercoverSolver.Answer? = null
    private var settled = 0

    fun reset() {
        map.clear()
        previous = emptyList()
        previousNanos = 0L
        velX = 0f
        velY = 0f
        leftSeen = 0
        rightSeen = 0
        frames = 0
        phase = Phase.WAITING
        wall = null
        answer = null
        settled = 0
    }

    fun offer(frame: RgbImage, timestampNanos: Long): Progress {
        frames++
        val read = reader.read(frame)
        if (phase == Phase.DONE) return progress(read)
        val stamp = "f=$frames t=${timestampNanos / 1_000_000} ${read.report}"
        if (read.buttons.isEmpty()) {
            noteUnplaced(timestampNanos)
            log("$stamp: nothing to place")
            return progress(read)
        }

        val groups = read.buttons.groupBy { it.group }.values.sortedByDescending { it.size }
        var how = "first"
        var base: IntArray? = null
        if (map.isEmpty()) {
            base = intArrayOf(0, 0)
        } else {
            val followed = byMotion(read.buttons, timestampNanos)
            if (followed != null && agreement(read.buttons, followed).holds) {
                base = followed
                how = "followed"
            } else {
                // The biggest groups are the likeliest to be told from everywhere else.
                for (g in groups) {
                    if (g.size < MIN_OVERLAP) break
                    base = byColour(g)
                    if (base != null) break
                }
                how = if (followed != null) "the pan disagreed; placed by colour" else "placed by colour"
            }
        }
        if (base == null) {
            noteUnplaced(timestampNanos)
            log("$stamp: not placed")
            return progress(read)
        }

        val placed = ArrayList<Placed>(read.buttons.size)
        var added = 0
        var nudged = 0
        val claimed = HashSet<Long>()
        for (g in groups) {
            val shift = nudge(g, base, claimed)
            if (!shift.contentEquals(base)) nudged++
            for (b in g) {
                val c = b.col + shift[0]
                val r = b.row + shift[1]
                val spot = map.getOrPut(key(c, r)) { added++; Spot() }
                // A look that says another colour is a finger, a reflection or a wrong place.
                if (spot.looks == 0 || spot.looks < 3 || spot.agrees(b)) spot.add(b)
                placed.add(Placed(b.x, b.y, c, r))
                claimed.add(key(c, r))
            }
        }
        followPan(placed, timestampNanos)
        previous = placed
        previousNanos = timestampNanos
        phase = Phase.TRACKING

        val minCol = map.keys.minOf(::colOf)
        val maxCol = map.keys.maxOf(::colOf)
        if (placed.minOf { it.col } <= minCol && read.blankLeft >= END_BLANK) leftSeen++
        if (placed.maxOf { it.col } >= maxCol && read.blankRight >= END_BLANK) rightSeen++

        if (frames % SOLVE_EVERY == 0) {
            val before = wall?.describe()
            solve()
            settled = if (wall?.describe() == before) settled + 1 else 0
            if (complete()) phase = Phase.DONE
        }
        log(
            "$stamp: $how shift=${base[0]},${base[1]} new=$added nudged=$nudged " +
                "blank=%.1f/%.1f ends=$leftSeen/$rightSeen map=${map.size} boards=${wall?.boards?.size ?: 0} ".format(read.blankLeft, read.blankRight) +
                "shape=${wall?.shape?.size ?: 0} finds=${answer?.finds?.size ?: 0}",
        )
        return progress(read)
    }

    /** The wall as read so far, or null before anything was. */
    fun result(): UndercoverWall? {
        solve()
        return wall
    }

    private fun complete(): Boolean {
        val w = wall ?: return false
        val shape = w.shapeSection ?: return false
        if (answer?.fit != UndercoverSolver.Fit.EXACT || settled < SETTLED) return false
        if (leftSeen < END_FRAMES || rightSeen < END_FRAMES) return false
        return w.boards.count { it.last < shape.first } >= BOARDS_A_SIDE &&
            w.boards.count { it.first > shape.last } >= BOARDS_A_SIDE
    }

    private fun solve() {
        wall = build()
        answer = wall?.let { UndercoverSolver.solve(it) }
    }

    /** The map as a wall: stray lights dropped, and every button named at once. */
    private fun build(): UndercoverWall? {
        if (map.isEmpty()) return null
        // A button is in view for as long as its neighbours are. One seen in a small part of
        // the frames they were is a reflection, or a frame put in the wrong place.
        val byCol = map.entries.groupBy({ colOf(it.key) }, { it.value.looks })
        val typical = byCol.mapValues { (c, _) ->
            val near = (c - 2..c + 2).flatMap { byCol[it].orEmpty() }.sorted()
            near[near.size / 2]
        }
        val kept = map.entries.filter { (k, s) -> s.looks * 5 >= typical.getValue(colOf(k)) && (s.looks >= 2 || frames < 3) }
        if (kept.isEmpty()) return null
        val c0 = kept.minOf { colOf(it.key) }
        val r0 = kept.minOf { rowOf(it.key) }
        val cols = kept.maxOf { colOf(it.key) } - c0 + 1
        val rows = kept.maxOf { rowOf(it.key) } - r0 + 1
        val names = LinkPalette.nameAlone(kept.map { (_, s) -> floatArrayOf(s.r / s.looks, s.g / s.looks, s.b / s.looks, s.looks.toFloat()) })
        val cells = IntArray(cols * rows) { UndercoverWall.DARK }
        val chroma = FloatArray(cells.size * 2)
        kept.forEachIndexed { i, (k, s) ->
            val at = (rowOf(k) - r0) * cols + colOf(k) - c0
            cells[at] = names[i]
            chroma[at * 2] = s.x / s.looks
            chroma[at * 2 + 1] = s.y / s.looks
        }
        return UndercoverWall(cols, rows, cells, chroma)
    }

    // --- Placing a frame -------------------------------------------------------------

    /** The shift most of the buttons agree on, going by where the pan should have taken them. */
    private fun byMotion(buttons: List<UndercoverFrameReader.Button>, now: Long): IntArray? {
        if (previous.isEmpty() || now - previousNanos > LOST_NANOS) return null
        val dt = (now - previousNanos) / 1e9f
        val votes = HashMap<Long, Int>()
        var matched = 0
        for (b in buttons) {
            val px = b.x - velX * dt
            val py = b.y - velY * dt
            val was = previous.minByOrNull { hypot(it.x - px, it.y - py) } ?: continue
            if (hypot(was.x - px, was.y - py) > b.pitch * MOTION_REACH) continue
            matched++
            votes.merge(key(was.col - b.col, was.row - b.row), 1, Int::plus)
        }
        val best = votes.maxByOrNull { it.value } ?: return null
        // Under half is not a majority, only the commonest: groups counted apart differently.
        if (matched < MIN_MATCHED || best.value * 2 < matched) return null
        return intArrayOf(colOf(best.key), rowOf(best.key))
    }

    private class Agreement(val agree: Int, val overlap: Int) {
        val score: Int get() = 2 * agree - overlap
        /** Nearly all the same, or too little in common to say otherwise. */
        val holds: Boolean get() = overlap < MIN_OVERLAP || agree * 10 >= overlap * 7
    }

    private fun agreement(buttons: List<UndercoverFrameReader.Button>, shift: IntArray): Agreement {
        var agree = 0
        var overlap = 0
        for (b in buttons) {
            val spot = map[key(b.col + shift[0], b.row + shift[1])] ?: continue
            overlap++
            if (spot.agrees(b)) agree++
        }
        return Agreement(agree, overlap)
    }

    /** The one place on the map a group agrees with, clearly better than any other; or null. */
    private fun byColour(group: List<UndercoverFrameReader.Button>): IntArray? {
        val cols = map.keys.minOf(::colOf) - group.maxOf { it.col }..map.keys.maxOf(::colOf) - group.minOf { it.col }
        val rows = map.keys.minOf(::rowOf) - group.maxOf { it.row }..map.keys.maxOf(::rowOf) - group.minOf { it.row }
        var best: IntArray? = null
        var bestScore = Int.MIN_VALUE
        var second = Int.MIN_VALUE
        for (dc in cols) for (dr in rows) {
            val shift = intArrayOf(dc, dr)
            val a = agreement(group, shift)
            if (a.overlap < MIN_OVERLAP || !a.holds) continue
            if (a.score > bestScore) {
                second = bestScore
                bestScore = a.score
                best = shift
            } else if (a.score > second) {
                second = a.score
            }
        }
        if (second != Int.MIN_VALUE && bestScore - second < maxOf(4, bestScore / 4)) return null
        return best
    }

    /**
     * [base], or a step from it if the group agrees better there: the dark before it miscounted.
     * Never onto or up against what this frame has already placed ([claimed]) -- a group has
     * dark all round it, and the first column of a board coming into view would otherwise be
     * taken for the like-coloured last column of the board before.
     */
    private fun nudge(group: List<UndercoverFrameReader.Button>, base: IntArray, claimed: Set<Long>): IntArray {
        var best = base
        var bestScore = agreement(group, base).score
        if (bestScore == group.size) return base
        for (dc in -NUDGE..NUDGE) for (dr in -1..1) {
            if (dc == 0 && dr == 0) continue
            val shift = intArrayOf(base[0] + dc, base[1] + dr)
            val a = agreement(group, shift)
            // A few buttons agreeing by chance is not a reason to move.
            if (a.overlap < MIN_NUDGE || a.agree * 10 < a.overlap * 8) continue
            if (a.score >= bestScore + MIN_NUDGE && group.none { touches(claimed, it.col + shift[0], it.row + shift[1]) }) {
                best = shift
                bestScore = a.score
            }
        }
        return best
    }

    private fun touches(claimed: Set<Long>, col: Int, row: Int): Boolean =
        key(col, row) in claimed || key(col - 1, row) in claimed || key(col + 1, row) in claimed ||
            key(col, row - 1) in claimed || key(col, row + 1) in claimed

    private fun followPan(placed: List<Placed>, now: Long) {
        val dt = (now - previousNanos) / 1e9f
        if (previous.isEmpty() || now - previousNanos > LOST_NANOS || dt <= 0f) {
            velX = 0f
            velY = 0f
            return
        }
        val before = previous.associateBy { key(it.col, it.row) }
        val moves = placed.mapNotNull { p -> before[key(p.col, p.row)]?.let { floatArrayOf(p.x - it.x, p.y - it.y) } }
        if (moves.isEmpty()) return
        velX = 0.5f * velX + 0.5f * (moves.map { it[0] }.average().toFloat() / dt)
        velY = 0.5f * velY + 0.5f * (moves.map { it[1] }.average().toFloat() / dt)
    }

    private fun noteUnplaced(now: Long) {
        if (map.isNotEmpty() && now - previousNanos > LOST_NANOS) phase = Phase.LOST
    }

    private fun progress(read: UndercoverFrameReader.Result): Progress {
        val boards = wall?.boards?.size ?: 0
        val shape = wall?.shape?.isNotEmpty() == true
        val found = answer?.fit == UndercoverSolver.Fit.EXACT
        val message = when (phase) {
            Phase.WAITING -> if (read.buttons.isEmpty()) "No lit buttons in view" else "${read.buttons.size} buttons in view"
            Phase.LOST -> "Lost the place: pan back over boards already read"
            Phase.DONE -> "Whole wall read"
            Phase.TRACKING -> when {
                found -> "Found it. Pan on to check the rest, or tap Done"
                shape -> "Shape read; keep panning over the rest of the boards"
                else -> "$boards board${if (boards == 1) "" else "s"} so far; keep panning"
            }
        }
        return Progress(phase, read.buttons.size, boards, shape, found, message)
    }

    companion object {
        /** The mode's id, as the landing page and the debug broadcast name it. */
        const val ID = "undercover"

        /** Past this without placing a frame, the pan says nothing about where the next one is. */
        const val LOST_NANOS = 600_000_000L

        /** How far from where the pan predicts it a button may be, in buttons: past half, its neighbour is nearer. */
        const val MOTION_REACH = 0.45f

        /** On the chroma plane, nearer than this is one colour. Neighbouring colours are 0.4 or more apart. */
        const val SAME_COLOUR = 0.25f

        /** Buttons in common before their colours say anything about a frame's place. */
        const val MIN_OVERLAP = 10

        const val MIN_MATCHED = 4

        /** Columns a group may be out from where the frame's grid puts it. */
        const val NUDGE = 2
        const val MIN_NUDGE = 3

        /** Buttons of nothing lit past the outermost one, for a frame to show an end of the wall. */
        const val END_BLANK = 1.5f
        const val END_FRAMES = 3
        const val BOARDS_A_SIDE = 3

        /** Looks at the whole wall in a row that read it the same before the scan ends itself. */
        const val SETTLED = 2
        private const val SOLVE_EVERY = 6

        private fun key(col: Int, row: Int): Long = (col.toLong() shl 32) or (row.toLong() and 0xFFFFFFFFL)
        private fun colOf(key: Long): Int = (key shr 32).toInt()
        private fun rowOf(key: Long): Int = key.toInt()
    }
}
