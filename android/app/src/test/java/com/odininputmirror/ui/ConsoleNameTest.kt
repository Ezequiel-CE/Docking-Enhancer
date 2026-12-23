package com.odininputmirror.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ConsoleNameTest {
    @Test
    fun spacesOutTheNamesTheFirmwareRunsTogether() {
        assertEquals(ConsoleName("Odin 2 Portal", "the Odin"), ConsoleName.of("Odin2 Portal"))
        assertEquals(ConsoleName("Odin 2 Mini", "the Odin"), ConsoleName.of("Odin2_Mini"))
        assertEquals(ConsoleName("Retroid Pocket 5", "the Retroid"), ConsoleName.of("Retroid Pocket 5"))
    }

    @Test
    fun anUnknownModelIsStillNamed() {
        assertEquals(ConsoleName("KONKR X", "the console"), ConsoleName.of("KONKR X"))
        assertEquals(ConsoleName("This console", "the console"), ConsoleName.of(null))
        assertEquals("This console", ConsoleName.of("unknown").full)
    }
}
