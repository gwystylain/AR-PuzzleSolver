package com.puzzlesolver.app

import com.puzzlesolver.app.spot.SpotLobby
import com.puzzlesolver.core.image.RgbImage
import com.puzzlesolver.core.puzzle.spot.SpotFinder
import com.puzzlesolver.spell.ClientMessage
import com.puzzlesolver.spell.Protocol
import com.puzzlesolver.spell.Rules
import com.puzzlesolver.spell.SpotBoard
import com.puzzlesolver.spell.SpotPhoto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A round compared on the host's phone, as the lobby's answer and its pictures, and back
 * again on everyone else's: one box a photo to the thousandth, where each photo's crop goes,
 * the reasons a photo was left out, the background every crop is laid over, and which
 * pictures are still to come.
 */
class SpotLobbyTest {

    private val screen = RgbImage(960, 540)

    private fun round() = SpotFinder.Result(
        listOf(
            SpotFinder.Photo(0, screen, listOf(SpotFinder.Difference(0.03381f, 0.2394f, 0.08449f, 0.36512f, 18474f))),
            SpotFinder.Photo(1, screen, listOf(SpotFinder.Difference(0.948f, 0.468f, 1.0004f, 0.505f, 203f, faint = true))),
            SpotFinder.Photo(2, screen, emptyList(), SpotFinder.NOTE_BLANK),
            SpotFinder.Photo(3, screen, emptyList(), SpotFinder.NOTE_UNLINED),
            SpotFinder.Photo(4, null, emptyList()),
            SpotFinder.Photo(5, screen, emptyList()),
            SpotFinder.Photo(6, screen, listOf(SpotFinder.Difference(0.4f, 0.4f, 0.6f, 0.6f, 50_000f))),
        ),
        "status",
        1L,
    )

    @Test
    fun `a round becomes one box a photo, to the thousandth, its crop's place, or why it was left out`() {
        val result = SpotLobby.resultOf("20261124-190926", round())
        assertEquals("20261124-190926", result.round)
        assertEquals(1.778f, result.aspect)
        assertEquals(listOf(0.034f, 0.239f, 0.084f, 0.365f), result.photos[0].box)
        // 64 px round a box this small, cut off at the screen's left edge.
        assertEquals(listOf(0f, 0.12f, 0.151f, 0.483f), result.photos[0].crop)
        assertEquals(listOf(0.948f, 0.468f, 1f, 0.505f), result.photos[1].box)
        assertTrue(result.photos[1].faint)
        assertEquals(SpotPhoto(note = SpotBoard.BLANK), result.photos[2])
        assertEquals(SpotPhoto(note = SpotBoard.UNLINED), result.photos[3])
        assertEquals(SpotPhoto(note = SpotBoard.LOST), result.photos[4])
        assertEquals(SpotPhoto(), result.photos[5])
        // A bigger box: three quarters of it again on every side.
        assertEquals(listOf(0.25f, 0.25f, 0.75f, 0.75f), result.photos[6].crop)
        for (p in result.photos) {
            val box = p.box ?: continue
            val crop = p.crop!!
            assertTrue("the crop holds the box", crop[0] <= box[0] && crop[1] <= box[1] && crop[2] >= box[2] && crop[3] >= box[3])
        }
        assertTrue(SpotBoard.isValid(result))
        val text = Protocol.encode(ClientMessage.SetSpotResult(Long.MAX_VALUE, result))
        assertTrue("${text.length} bytes", text.toByteArray().size <= Rules.MAX_FRAME_BYTES)
    }

    @Test
    fun `a crop is cut from where it says`() {
        val image = RgbImage(8, 6)
        for (y in 0 until 6) for (x in 0 until 8) image.set(x, y, x, y, x * 10 + y)
        val part = SpotLobby.crop(image, intArrayOf(2, 1, 5, 4))
        assertEquals(3, part.width)
        assertEquals(3, part.height)
        assertEquals(2, part.r(0, 0))
        assertEquals(1, part.g(0, 0))
        assertEquals(43, part.b(2, 2))
    }

    @Test
    fun `the background is the picture with none of the differences in it`() {
        fun photo(changed: Int) = RgbImage(4, 1).apply {
            for (x in 0 until 4) set(x, 0, 100, 100, 100)
            set(changed, 0, 255, 0, 0)
        }
        val background = SpotLobby.median(listOf(photo(0), photo(1), photo(2)))!!
        for (x in 0 until 4) assertEquals(listOf(100, 100, 100), listOf(background.r(x, 0), background.g(x, 0), background.b(x, 0)))
        // An even number of photos: the middle two, averaged.
        val even = SpotLobby.median(listOf(photo(0), photo(0), photo(1), photo(1)))!!
        assertEquals(177, even.r(0, 0))
        // One of another size is not one of the round's.
        assertArrayEquals(background.data, SpotLobby.median(listOf(photo(0), photo(1), photo(2), RgbImage(2, 2)))!!.data)
        assertNull(SpotLobby.median(emptyList()))
    }

    @Test
    fun `the answer comes back as the results screen draws it, crop first and the background after`() {
        val result = SpotLobby.resultOf("r", round())
        val nothing = SpotLobby.shown(result, SpotLobby.Pictures("r", List(result.photos.size) { null }))
        assertEquals(1, nothing[0].differences.size)
        assertEquals(0.034f, nothing[0].differences[0].left)
        assertFalse(nothing[0].differences[0].faint)
        assertTrue(nothing[1].differences[0].faint)
        assertEquals(SpotFinder.NOTE_BLANK, nothing[2].note)
        assertEquals(SpotFinder.NOTE_UNLINED, nothing[3].note)
        assertTrue("its picture still to come", nothing[0].coming)
        assertEquals(1.778f, nothing[0].aspect)
        assertEquals(result.photos[0].crop, nothing[0].cropRect)
        assertFalse("there is no picture of a lost screen to wait for", nothing[4].coming)
        assertFalse("nor of one left out", nothing[2].coming)
        assertNull(nothing[4].note)
        assertTrue(nothing[5].differences.isEmpty())
    }
}
