package com.odininputmirror.ui

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import com.odininputmirror.domain.model.ComboTriggers
import com.odininputmirror.domain.model.PadFamily
import com.odininputmirror.ui.theme.DockingEnhancerTheme
import com.odininputmirror.ui.theme.Palette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Settings is one view: whatever it is showing, nothing is left to scroll to. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// The Odin 2 Portal: 1920 x 1080 at 369 dpi.
@Config(application = android.app.Application::class, sdk = [34], qualifiers = "w833dp-h469dp-land-369dpi")
class SettingsPageTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show(state: SettingsUiState = SettingsUiState(rumbleStrength = 70), statusBar: Int = 55) {
        compose.setContent {
            DockingEnhancerTheme {
                val top = with(LocalDensity.current) { statusBar.toDp() }
                Box(Modifier.fillMaxSize().background(Palette.screen).padding(top = top)) {
                    DesignCanvas { SettingsPage(state, ComboTriggers.DEFAULT, PadFamily.XBOX) }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun assertFits(name: String) {
        picture(name)
        val scrolls = compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes()
        scrolls.forEach {
            val range = it.config[SemanticsProperties.VerticalScrollAxisRange]
            assertEquals("pixels left to scroll", 0f, range.maxValue(), 0f)
        }
        // Without a scroll, what does not fit is squeezed or cut instead.
        val texts = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            .fetchSemanticsNodes()
        // The hints: the lowest "Select", the others being keycaps.
        val footer = texts.filter { it.text() == "Select" }.maxOf { it.positionInRoot.y }
        texts.filter { it.positionInRoot.y < footer - 1 }.forEach {
            assertTrue("${it.text()} is over the footer", it.positionInRoot.y + it.size.height <= footer)
            assertEquals("${it.text()} is cut", it.size.height.toFloat(), it.boundsInRoot.height, 1f)
            assertEquals("${it.text()} is cut short", false, it.overflows())
        }
    }

    @Test
    fun `fits on the Odin`() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        show()
        assertFits("odin")
    }

    @Test
    fun `fits with a rumble problem and a saved report`() {
        show(
            SettingsUiState(
                rumbleTestProblem = "The controller did not answer. Try again.",
                result = "Saved to Downloads/DockingEnhancer/docking-enhancer-report-20261229-051001.txt",
            ),
        )
        assertFits("odin-messages")
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-xhdpi")
    fun `fits on a TV with the largest letters`() {
        RuntimeEnvironment.setFontScale(2f)
        show(statusBar = 0)
        assertFits("tv")
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `the d-pad reaches everything, in order`() {
        show()
        fun focused() = compose.onNode(isFocused()).fetchSemanticsNode().name()
        fun press(key: Key): String {
            compose.onNode(isFocused()).performKeyInput { pressKey(key) }
            compose.waitForIdle()
            return focused()
        }
        fun down(times: Int) = List(times) { press(Key.DirectionDown) }

        compose.waitUntil(3_000) { compose.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("Change", focused())
        assertEquals(listOf("Change", "Change", "Change", "Restore defaults", "Test", "Rumble strength"), down(6))
        assertEquals(
            listOf("Test", "Restore defaults", "Change", "Change", "Change", "Change"),
            List(6) { press(Key.DirectionUp) },
        )
        assertEquals("Touchpad as mouse", press(Key.DirectionRight))
        assertEquals(listOf("Allow", "Pop-up messages"), down(2))
        assertEquals("Clear logs", down(1).single())
        assertEquals(listOf("Save to Downloads", "Share"), List(2) { press(Key.DirectionLeft) })
    }

    private fun SemanticsNode.text() = config.getOrNull(SemanticsProperties.Text)?.joinToString().orEmpty()

    private fun SemanticsNode.name() =
        config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() ?: text()

    private fun SemanticsNode.overflows(): Boolean {
        val layouts = mutableListOf<TextLayoutResult>()
        config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        // Not hasVisualOverflow: it is also true for a fraction of a pixel.
        return layouts.any { text ->
            text.didOverflowHeight ||
                (0 until text.lineCount).any { text.isLineEllipsized(it) || text.getLineRight(it) > text.size.width + 1 }
        }
    }

    /** What the screen looks like, in build/screens, to compare with the design. */
    private fun picture(name: String) {
        val view = (compose.onRoot().fetchSemanticsNode().root as ViewRootForTest).view
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        val file = File("build/screens/settings-$name.png").apply { parentFile?.mkdirs() }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
