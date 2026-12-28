package com.odininputmirror.ui.profile

import org.junit.Assert.assertEquals
import org.junit.Test

class ShoulderBarTest {
    private val bar = ShoulderBar()

    @Test
    fun `from the list either shoulder lands on the first option`() {
        assertEquals(0, bar.move(forward = true, size = 5))
        assertEquals(0, bar.move(forward = false, size = 5))
    }

    @Test
    fun `on the bar they walk it and stop at the ends`() {
        bar.onOption(0)
        assertEquals(0, bar.move(forward = false, size = 5))
        assertEquals(1, bar.move(forward = true, size = 5))
        bar.onOption(4)
        assertEquals(4, bar.move(forward = true, size = 5))
        assertEquals(3, bar.move(forward = false, size = 5))
    }

    @Test
    fun `back from the list it is where it was left`() {
        bar.onOption(3)
        bar.onList()
        assertEquals(3, bar.move(forward = true, size = 5))
        assertEquals(3, bar.move(forward = false, size = 5))
    }

    @Test
    fun `an option gone since is replaced by the last one`() {
        bar.onOption(4)
        bar.onList()
        assertEquals(3, bar.move(forward = true, size = 4))
    }
}
