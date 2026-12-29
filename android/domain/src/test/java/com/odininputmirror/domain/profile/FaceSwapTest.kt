package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.GamepadRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceSwapTest {
    private val own = Remaps(mapOf(GamepadRole.LEFTSHOULDER to RoleTarget(GamepadRole.A)))

    @Test
    fun `swapping and swapping back leaves the other remaps alone`() {
        val swapped = own.withFacesSwapped(true)
        assertTrue(swapped.facesSwapped)
        assertEquals(RoleTarget(GamepadRole.B), swapped.targetOf(GamepadRole.A))
        assertEquals(RoleTarget(GamepadRole.A), swapped.targetOf(GamepadRole.LEFTSHOULDER))
        assertEquals(own, swapped.withFacesSwapped(false))
    }

    @Test
    fun `half a swap is not one`() {
        assertFalse(Remaps().facesSwapped)
        assertFalse(Remaps(Remaps.swapFaceButtons().map - GamepadRole.X).facesSwapped)
    }
}
