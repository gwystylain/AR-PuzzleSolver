package com.puzzlesolver.core.puzzle.insideout

/**
 * A scan of the room, display by display, clockwise from the north wall.
 *
 * Nothing in a photo says which display it is of, so the order is the scan's: each display is
 * taken once [AGREE] photos in a row read it the same, and the next is not looked for until
 * that one has gone from view -- the camera turned away -- so no display is taken twice. A
 * display taken wrongly can be aimed at again with [aim].
 */
class RoomScan(private val displays: Int = InsideOutRoom.DISPLAYS) {

    private val taken = arrayOfNulls<List<RingColour?>>(displays)
    private var last: List<RingColour?>? = null
    private var same = 0
    private var gone = 0

    /** The display to look at now; null once every one has been taken. */
    var current: Int? = 0
        private set

    /** Whether the display just taken is still in view, so nothing is read until it is not. */
    var leaving = false
        private set

    fun taken(display: Int): List<RingColour?>? = taken[display]

    val count: Int get() = taken.count { it != null }

    /**
     * One photo's outcome: the bands read, if any, and whether a whole display is in the
     * middle of it. Returns the display this photo settled, if it did.
     */
    fun onPhoto(colours: List<RingColour?>?, inView: Boolean): Int? {
        val at = current ?: return null
        if (leaving) {
            gone = if (inView) 0 else gone + 1
            if (gone >= GONE) {
                leaving = false
                forget()
            }
            return null
        }
        if (colours == null) {
            // One bad photo among good ones is a blink, not a different display.
            if (!inView) forget()
            return null
        }
        if (colours == last) same++ else {
            last = colours
            same = 1
        }
        if (same < AGREE) return null
        taken[at] = colours
        forget()
        leaving = true
        gone = 0
        // On round the room, past any already taken: aiming again at one leaves the rest alone.
        current = (1 until displays).map { (at + it) % displays }.firstOrNull { taken[it] == null }
        return at
    }

    /** Looks at [display] next, whatever it held before; it may be the one in view now. */
    fun aim(display: Int) {
        require(display in 0 until displays)
        taken[display] = null
        current = display
        leaving = false
        forget()
    }

    private fun forget() {
        last = null
        same = 0
    }

    companion object {
        /** Photos in a row that must read a display the same: about half a second. */
        const val AGREE = 5

        /** Photos without a whole display in the middle before the last one counts as gone. */
        const val GONE = 3
    }
}
