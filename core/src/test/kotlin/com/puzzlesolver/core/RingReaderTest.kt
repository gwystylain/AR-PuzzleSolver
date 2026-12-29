package com.puzzlesolver.core

import com.puzzlesolver.core.image.RgbImage
import com.puzzlesolver.core.puzzle.insideout.RingColour
import com.puzzlesolver.core.puzzle.insideout.RingColour.BLUE
import com.puzzlesolver.core.puzzle.insideout.RingColour.BROWN
import com.puzzlesolver.core.puzzle.insideout.RingColour.ORANGE
import com.puzzlesolver.core.puzzle.insideout.RingColour.PINK
import com.puzzlesolver.core.puzzle.insideout.RingColour.RED
import com.puzzlesolver.core.puzzle.insideout.RingReader
import com.puzzlesolver.core.puzzle.insideout.RoomScan
import com.puzzlesolver.core.puzzle.spot.Homography
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * The band reader on the Spot room's photos: the same displays, every band lit one colour.
 * There is no photo of an Inside Out round, so the rounds here are those photos with their
 * bands recoloured, or put out, one by one. That tests the finding of the bands on real
 * light; the colours are guesses until the room has been photographed in play.
 */
class RingReaderTest {

    private val reader = RingReader()

    private val names = listOf(
        "neon/coast-1", "neon/coast-3", "neon/round2-1", "neon/round4-1",
        "set6/1", "set7/1", "set8/1", "set10/1", "set11/2",
    )

    /** All but the one whose bands Spot's countdown has begun to put out. */
    private val whole = names - "neon/coast-3"

    @Test
    fun `every band is found on real photos of the displays`() {
        var read = 0
        for (name in names) {
            val image = load(name)
            val t0 = System.nanoTime()
            val result = reader.read(image)
            val ms = (System.nanoTime() - t0) / 1_000_000
            val bands = result.read?.bands
            println("rings: $name ${image.width}x${image.height} $ms ms ${result.failure} fit ${result.read?.fit} lit ${bands?.map { it.lit }} hue ${bands?.map { it.hue.roundToInt() }} at ${result.read?.corners?.map { it.roundToInt() }}")
            if (bands != null && bands.all { it.lit }) read++
        }
        assertEquals("photos read whole", names.size, read)
    }

    @Test
    fun `each band's colour is read, with every band lit`() {
        val random = Random(4)
        for (name in whole) for (players in 2..4) {
            val pool = POOL.take(players)
            val want = List(5) { pool[random.nextInt(players)] }
            check("$name $want", load(name), want, pool)
        }
    }

    @Test
    fun `bands put out are left out, and the rest keep their order`() {
        val pool = POOL.take(3)
        var placed = 0
        var rounds = 0
        val wrong = ArrayList<String>()
        for (name in whole) for (lit in listOf(listOf(0, 1), listOf(3, 4), listOf(0, 4), listOf(1, 3), listOf(0, 2, 3), listOf(2))) {
            val want = List(5) { if (it in lit) pool[(it + lit.size) % 3] else null }
            val result = reader.read(recolour(load(name), want))
            val got = result.read?.colours(pool)
            // Which of the five a lone pair is cannot always be told; its order always can.
            if (want.filterNotNull() != got?.filterNotNull()) wrong += "$name $lit: $got ${result.failure} ${result.read?.fit}"
            rounds++
            if (got == want) placed++
        }
        println("rings: $placed of $rounds part-lit displays placed exactly")
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
        assertTrue(placed >= rounds * 0.6)
    }

    @Test
    fun `brown is told from orange by being dim`() {
        for (name in whole) check(name, load(name), listOf(BROWN, ORANGE, BLUE, BROWN, RED), POOL)
    }

    @Test
    fun `read at an angle, and turned a little`() {
        val pool = POOL.take(4)
        val want = listOf(BLUE, PINK, ORANGE, ORANGE, RED)
        for (name in listOf("neon/coast-1", "set7/1", "set10/1")) {
            val flat = recolour(load(name), want)
            val w = flat.width.toDouble()
            val h = flat.height.toDouble()
            for (seen in listOf(
                // The right-hand side further off; the left; tilted by about five degrees.
                doubleArrayOf(0.0, 0.0, w * 0.86, h * 0.10, w * 0.86, h * 0.90, 0.0, h),
                doubleArrayOf(w * 0.14, h * 0.10, w, 0.0, w, h, w * 0.14, h * 0.90),
                doubleArrayOf(w * 0.10, 0.0, w, h * 0.05, w * 0.90, h, 0.0, h * 0.95),
            )) {
                val back = Homography.fit(seen, doubleArrayOf(0.0, 0.0, w, 0.0, w, h, 0.0, h))!!
                val image = RgbImage(flat.width, flat.height)
                val p = DoubleArray(2)
                for (y in 0 until image.height) for (x in 0 until image.width) {
                    back.map(x.toDouble(), y.toDouble(), p)
                    val sx = p[0].roundToInt()
                    val sy = p[1].roundToInt()
                    if (sx in 0 until image.width && sy in 0 until image.height) {
                        image.set(x, y, flat.r(sx, sy), flat.g(sx, sy), flat.b(sx, sy))
                    }
                }
                assertEquals(name, want, reader.read(image).read?.colours(pool))
            }
        }
    }

    @Test
    fun `nothing is read off a dark wall, noise, or a display cut off`() {
        val dark = reader.read(RgbImage(540, 960))
        assertNull(dark.read)
        assertFalse(dark.inView)
        val random = Random(1)
        assertNull(reader.read(RgbImage(540, 960, ByteArray(540 * 960 * 3).also { random.nextBytes(it) })).read)
        for (name in listOf("set6/4", "set7/5", "set8/3")) assertFalse(name, reader.read(load(name)).inView)
        val photo = load("set7/1")
        val half = RgbImage(photo.width, photo.height)
        val shift = photo.width / 3
        for (y in 0 until photo.height) for (x in shift until photo.width) {
            half.set(x - shift, y, photo.r(x, y), photo.g(x, y), photo.b(x, y))
        }
        val cut = reader.read(half)
        assertNull(cut.read)
        assertFalse(cut.inView)
    }

    @Test
    fun `a scan goes round the room once, a display at a time`() {
        val scan = RoomScan(3)
        val a = listOf(BLUE, null, null, null, null)
        val b = listOf(ORANGE, BLUE, null, null, null)
        repeat(RoomScan.AGREE - 1) { assertNull(scan.onPhoto(a, true)) }
        assertEquals(0, scan.onPhoto(a, true))
        // Still pointing at it: not the next display, however long.
        repeat(50) { assertNull(scan.onPhoto(a, true)) }
        assertNull(scan.taken(1))
        repeat(RoomScan.GONE) { assertNull(scan.onPhoto(null, false)) }
        // A photo that disagrees starts the count again; one that fails does not.
        repeat(RoomScan.AGREE - 1) { assertNull(scan.onPhoto(b, true)) }
        assertNull(scan.onPhoto(a, true))
        repeat(RoomScan.AGREE - 1) { assertNull(scan.onPhoto(b, true)) }
        assertNull(scan.onPhoto(null, true))
        assertEquals(1, scan.onPhoto(b, true))
        assertEquals(2, scan.current)
        // Back to the first, then on to the one still to do.
        scan.aim(0)
        repeat(RoomScan.AGREE - 1) { assertNull(scan.onPhoto(b, true)) }
        assertEquals(0, scan.onPhoto(b, true))
        assertEquals(2, scan.current)
        repeat(RoomScan.GONE) { scan.onPhoto(null, false) }
        repeat(RoomScan.AGREE - 1) { scan.onPhoto(a, true) }
        assertEquals(2, scan.onPhoto(a, true))
        assertNull(scan.current)
        assertEquals(listOf(b, b, a), List(3) { scan.taken(it) })
    }

    // --- Helpers -----------------------------------------------------------

    private fun check(label: String, photo: RgbImage, want: List<RingColour?>, pool: List<RingColour>) {
        val result = reader.read(recolour(photo, want))
        assertEquals("$label ${result.failure} ${result.read?.bands?.map { "${it.lit} ${it.hue} ${it.level}" }}", want, result.read?.colours(pool))
    }

    /** [photo], its bands -- all lit -- made [want], inner first; null puts one out. */
    private fun recolour(photo: RgbImage, want: List<RingColour?>): RgbImage {
        val read = reader.read(photo).read!!
        val toShape = Homography.fit(
            read.corners,
            doubleArrayOf(0.0, 0.0, RingReader.WIDTH, 0.0, RingReader.WIDTH, RingReader.HEIGHT, 0.0, RingReader.HEIGHT),
        )!!
        val out = RgbImage(photo.width, photo.height, photo.data.copyOf())
        val p = DoubleArray(2)
        for (y in 0 until photo.height) for (x in 0 until photo.width) {
            toShape.map(x.toDouble(), y.toDouble(), p)
            val dx = min(p[0], RingReader.WIDTH - p[0])
            val dy = min(p[1], RingReader.HEIGHT - p[1])
            val depth = min(min(dx, dy), (dx + dy - RingReader.CUT) / sqrt(2.0)) - RingReader.CENTRE
            if (depth < -0.5 || depth >= 4.5) continue
            val band = 4 - (depth + 0.5).toInt()
            val v = max(photo.r(x, y), max(photo.g(x, y), photo.b(x, y))) / 255.0
            val c = want[band]?.let { LIGHT.getValue(it) } ?: intArrayOf(12, 12, 14)
            out.set(x, y, (c[0] * v).toInt(), (c[1] * v).toInt(), (c[2] * v).toInt())
        }
        return out
    }

    private fun load(name: String): RgbImage {
        val image = javaClass.getResourceAsStream("/spot/$name.jpg").use { ImageIO.read(it) }
        val out = RgbImage(image.width, image.height)
        for (y in 0 until image.height) for (x in 0 until image.width) {
            val rgb = image.getRGB(x, y)
            out.set(x, y, rgb shr 16 and 0xFF, rgb shr 8 and 0xFF, rgb and 0xFF)
        }
        return out
    }

    private companion object {
        val POOL = listOf(BLUE, ORANGE, PINK, RED, BROWN)

        /** What each colour might come out as: not the hues the reader aims at, but near. */
        val LIGHT = mapOf(
            BLUE to intArrayOf(10, 130, 240),
            ORANGE to intArrayOf(240, 90, 10),
            PINK to intArrayOf(240, 40, 150),
            RED to intArrayOf(240, 20, 15),
            BROWN to intArrayOf(110, 55, 15),
        )
    }
}
