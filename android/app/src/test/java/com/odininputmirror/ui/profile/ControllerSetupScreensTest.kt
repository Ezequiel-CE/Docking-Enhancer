package com.odininputmirror.ui.profile

import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.odininputmirror.domain.model.ControlRef
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.MappingSlot
import com.odininputmirror.domain.model.PadFamily
import com.odininputmirror.domain.model.SlotIcon
import com.odininputmirror.domain.profile.Extras
import com.odininputmirror.domain.profile.RoleTarget
import com.odininputmirror.domain.profile.Shortcut
import com.odininputmirror.domain.profile.SideButton
import com.odininputmirror.domain.profile.StickPositions
import com.odininputmirror.domain.profile.remapChoices
import com.odininputmirror.domain.profile.remapRows
import com.odininputmirror.domain.profile.wizardSteps
import com.odininputmirror.ui.ScreenFitsTest
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Test

open class ControllerSetupScreensTest : ScreenFitsTest() {
    private val slots = SlotIcon.entries.mapIndexed { index, icon ->
        MappingSlot(icon.name, "", ControlRef.button(0x130 + index), icon)
    }
    private val remap = RemapUiState(
        open = true,
        rows = remapRows(slots),
        choices = remapChoices(slots),
        sides = SideButton.entries,
    )
    private val nothing = ControllerSetupActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})

    private fun setup(
        remap: RemapUiState = this.remap,
        extras: ExtrasUiState = ExtrasUiState(),
        wizard: WizardUiState = WizardUiState(),
        family: PadFamily = PadFamily.XBOX,
        note: String? = null,
    ) = show {
        ControllerSetupScreen(
            family, TestUiState(open = true, slots = slots), MutableStateFlow<StickPositions?>(null), wizard, remap, extras,
            note, customized = true, nothing,
        )
    }

    /** [count] extra buttons, half of them known to be there and doing something. */
    private fun extras(count: Int): ExtrasUiState {
        val rows = List(count) { 0x2c0 + it }
        val known = rows.filterIndexed { index, _ -> index % 2 == 1 }
        val uses = listOf(Shortcut.QUICK_MENU, RoleTarget(GamepadRole.A), SideButton.L4, Shortcut.RECENTS)
        return ExtrasUiState(
            available = true,
            rows = rows,
            extras = Extras(known.mapIndexed { index, code -> code to uses[index % uses.size] }.toMap(), known.toSet()),
            names = rows.associateWith { listOf("L4", "R4", "L5", "R5", "Touchpad", "Star")[it % 6] },
        )
    }

    @Test
    fun `the buttons fit`() {
        setup(extras = extras(2), note = "The mapping comes from the database.")
        assertFits("mapping")
    }

    @Test
    fun `everything a button can do fits`() {
        setup(remap.copy(picking = GamepadRole.A))
        assertFits("pick")
        assertDpadReachesAll()
    }

    @Test
    fun `everything a button can do fits with PlayStation names`() {
        setup(remap.copy(picking = GamepadRole.RIGHTSTICK), family = PadFamily.PLAYSTATION)
        assertFits("pick-ps")
    }

    @Test
    fun `everything an extra button can do fits`() {
        setup(extras = extras(2).copy(picking = 0x2c0))
        assertFits("pick-extra")
        assertDpadReachesAll()
    }

    @Test
    fun `everything an extra button can do fits when it moves a stick`() {
        val moves = extras(2).copy(picking = 0x2c0)
        setup(extras = moves.copy(extras = moves.extras.with(0x2c0, RoleTarget(GamepadRole.LEFTX, -1))))
        assertFits("pick-extra-stick")
        assertDpadReachesAll()
    }

    @Test
    fun `two extra buttons fit, as designed`() {
        setup(extras = extras(2))
        compose.onNodeWithText("Extra buttons").performClick()
        assertFits("extras-2")
        assertDpadReachesAll()
    }

    @Test
    fun `eight extra buttons fit, with all there is to say`() {
        setup(extras = extras(8).copy(lost = true, hasTouchpad = true))
        compose.onNodeWithText("Extra buttons").performClick()
        assertFits("extras-8")
        assertDpadReachesAll()
    }

    @Test
    fun `fourteen extra buttons fit`() {
        setup(extras = extras(14))
        compose.onNodeWithText("Extra buttons").performClick()
        assertFits("extras-14")
        assertDpadReachesAll()
    }

    @Test
    fun `finding a button fits`() {
        setup(extras = extras(2).copy(finding = Finding.Listening(5_000, 10_000)))
        assertFits("find")
    }

    @Test
    fun `presets fit`() {
        setup(family = PadFamily.PLAYSTATION)
        compose.onNodeWithText("Presets").performClick()
        assertFits("presets")
        assertDpadReachesAll()
    }

    @Test
    fun `trying it fits`() {
        setup()
        compose.onNodeWithText("Try it").performClick()
        assertFits("try-it")
    }

    @Test
    fun `mapping everything fits`() {
        setup(wizard = WizardUiState(open = true, steps = wizardSteps(slots), secondsLeft = 5))
        assertFits("map-all")
    }
}
