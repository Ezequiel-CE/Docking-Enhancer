package com.odininputmirror.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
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
import com.odininputmirror.ui.theme.DockingEnhancerTheme
import com.odininputmirror.ui.theme.Palette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Every screen is one view: whatever it is showing, all of it is on the screen, with nothing to scroll. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// The Odin 2 Portal: 1920 x 1080 at 369 dpi, with a status bar of 55 px.
@Config(application = android.app.Application::class, sdk = [34], qualifiers = "w833dp-h469dp-land-369dpi")
abstract class ScreenFitsTest {
    @get:Rule
    val compose = createComposeRule()

    /** Pixels; a TV has none. */
    protected open val statusBar = 55

    /** Where the pictures of this run go. */
    protected open val device = "odin"

    /** [sheet] is off for what lays itself out, over another app. */
    protected fun show(sheet: Boolean = true, screen: @Composable () -> Unit) {
        compose.setContent {
            DockingEnhancerTheme {
                val top = with(LocalDensity.current) { statusBar.toDp() }
                Box(Modifier.fillMaxSize().background(Palette.screen).padding(top = top)) { if (sheet) DesignCanvas(screen) else screen() }
            }
        }
        compose.waitForIdle()
    }

    /** Leaves its picture in build/screens as [name], to compare with the design. */
    protected fun assertFits(name: String) {
        compose.waitForIdle()
        picture(name)
        assertEquals("things that scroll", 0, compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().size)
        val texts = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            .fetchSemanticsNodes()
        // The bottom line: what the buttons do.
        val footer = texts.maxOf { it.positionInRoot.y }
        texts.forEach {
            val text = it.text()
            if (it.positionInRoot.y < footer - 1) {
                assertTrue("$text is over the bottom line", it.positionInRoot.y + it.size.height <= footer)
            }
            assertEquals("$text is cut", it.size.height.toFloat(), it.boundsInRoot.height, 1f)
            assertEquals("$text is cut", it.size.width.toFloat(), it.boundsInRoot.width, 1f)
            assertEquals("$text is cut short", false, it.overflows())
        }
    }

    protected fun focused(): String {
        compose.waitUntil(3_000) { compose.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty() }
        return compose.onNode(isFocused()).fetchSemanticsNode().name()
    }

    @OptIn(ExperimentalTestApi::class)
    protected fun press(key: Key): String {
        focused()
        compose.onNode(isFocused()).performKeyInput { pressKey(key) }
        compose.waitForIdle()
        return focused()
    }

    /** Walks the screen with the D-pad, down from each control of its first two lines, and must land on everything. */
    protected fun assertDpadReachesAll() {
        val all = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Focused)).fetchSemanticsNodes()
            .associate { it.id to it.name() }
        focused()
        val seen = mutableSetOf<Int>()
        fun here() = compose.onNode(isFocused()).fetchSemanticsNode().id.also { seen += it }
        fun upTo(key: Key) {
            repeat(20) {
                val before = here()
                press(key)
                if (here() == before) return
            }
        }
        for (line in 0..1) for (column in 0..5) {
            upTo(Key.DirectionUp)
            upTo(Key.DirectionLeft)
            repeat(line) { press(Key.DirectionDown) }
            repeat(column) { press(Key.DirectionRight).also { here() } }
            upTo(Key.DirectionDown)
            upTo(Key.DirectionRight)
        }
        assertEquals("never reached", emptyList<String>(), all.filterKeys { it !in seen }.values.toList())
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
                (0 until text.lineCount).any { text.isLineEllipsized(it) || text.getLineRight(it) - text.getLineLeft(it) > text.size.width + 1 }
        }
    }

    private fun picture(name: String) {
        val view = (compose.onRoot().fetchSemanticsNode().root as ViewRootForTest).view
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        val file = File("build/screens/$device/$name.png").apply { parentFile?.mkdirs() }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
