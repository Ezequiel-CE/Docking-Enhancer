package com.odininputmirror.quickmenu

import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.odininputmirror.data.AppLog
import com.odininputmirror.domain.model.PadFamily
import com.odininputmirror.ui.CardShape
import com.odininputmirror.ui.Hints
import com.odininputmirror.ui.StrengthBar
import com.odininputmirror.ui.SwitchMark
import com.odininputmirror.ui.designScale
import com.odininputmirror.ui.switchState
import com.odininputmirror.ui.theme.DockingEnhancerTheme
import com.odininputmirror.ui.theme.Palette
import kotlinx.coroutines.flow.StateFlow

/**
 * The menu over whatever is on screen. The window never takes the focus: the controller arrives through
 * the daemon, so the game below is not paused and does not know.
 */
class OverlayQuickMenu(private val context: Context, private val family: () -> PadFamily) : QuickMenuWindow {
    private var shown: Shown? = null

    private class Shown(val windows: WindowManager, val view: ComposeView, val owner: Owner)

    override fun show(
        menu: StateFlow<QuickMenuState>,
        onAction: (MenuAction) -> Unit,
        onDrag: (item: MenuItem, percent: Int) -> Unit,
        onSelect: (MenuItem) -> Unit,
    ): Boolean {
        if (shown != null) return true
        if (!Settings.canDrawOverlays(context)) return false
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY) ?: return false
        val onDisplay = context.createDisplayContext(display)
        val type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        val windowContext = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) onDisplay.createWindowContext(type, null) else onDisplay
        val windows = windowContext.getSystemService(WindowManager::class.java)
        val owner = Owner()
        val pad = family()
        val view = ComposeView(windowContext).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                val state by menu.collectAsState()
                DockingEnhancerTheme { QuickMenuPanel(state, pad, onAction, onDrag, onSelect) }
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            title = "Quick menu"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        return runCatching { windows.addView(view, params) }
            .onSuccess {
                owner.start()
                shown = Shown(windows, view, owner)
            }
            .onFailure { AppLog.w("QuickMenu", "Could not draw over the screen", it) }
            .isSuccess
    }

    override fun hide() {
        val now = shown ?: return
        shown = null
        now.owner.stop()
        runCatching { now.windows.removeViewImmediate(now.view) }
    }

    /** What an Activity gives Compose, for a window that has none. */
    private class Owner : LifecycleOwner, SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

        init {
            saved.performRestore(Bundle())
            registry.currentState = Lifecycle.State.CREATED
        }

        fun start() {
            registry.currentState = Lifecycle.State.RESUMED
        }

        fun stop() {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }
}

@Composable
internal fun QuickMenuPanel(
    state: QuickMenuState,
    family: PadFamily,
    onAction: (MenuAction) -> Unit,
    onDrag: (item: MenuItem, percent: Int) -> Unit,
    onSelect: (MenuItem) -> Unit,
) {
    // The same sheet the app is laid out on, so it reads alike on the handheld and on a TV.
    CompositionLocalProvider(LocalDensity provides Density(designScale(), 1f)) {
        Column(
            modifier = Modifier
                .padding(top = 24.dp, end = 32.dp)
                .width(432.dp)
                .clip(RoundedCornerShape(26.dp))
                .background(Palette.screen)
                .padding(start = 24.dp, end = 24.dp, top = 22.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Quick menu", fontSize = 32.sp, fontWeight = FontWeight.Bold)
            Column(Modifier.padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(state.padName, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(state.padDetail, color = Palette.textSecondary, fontSize = 18.sp, maxLines = 1)
            }
            state.items.forEach { item ->
                val selected = item == state.selected
                val level = state.levels[item]
                val on = state.switches[item]
                if (level != null) {
                    Line(selected, Modifier.height(48.dp).padding(horizontal = 18.dp)) {
                        LevelRow(item.title, level) { percent -> onDrag(item, percent) }
                    }
                } else if (on != null) {
                    Line(
                        selected,
                        Modifier
                            .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Switch) {
                                onSelect(item)
                                onAction(MenuAction.Switch(item, !on))
                            }
                            .switchState(on)
                            .height(48.dp)
                            .padding(start = 18.dp, end = 14.dp),
                    ) {
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Text(item.title, Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            SwitchMark(on)
                        }
                    }
                }
            }
            Box(Modifier.padding(top = 4.dp)) { Hints(family, "Change", "Close") }
        }
    }
}

@Composable
private fun ColumnScope.LevelRow(title: String, level: Level, onDrag: (percent: Int) -> Unit) {
    val color = if (level.blocked == null) Palette.textPrimary else Palette.textSecondary
    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.width(116.dp), color, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Box(Modifier.weight(1f)) {
            if (level.blocked == null) StrengthBar(level.percent) { percent, _ -> onDrag(percent) }
        }
        Text(
            level.blocked ?: "${level.percent}%",
            if (level.blocked == null) Modifier.width(64.dp) else Modifier,
            color,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.End,
            maxLines = 1,
        )
    }
}

@Composable
private fun Line(selected: Boolean, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CardShape)
            .background(if (selected) Palette.focusBg else Palette.surface)
            .border(if (selected) 4.dp else 0.dp, if (selected) Palette.focus else Palette.surface, CardShape)
            .then(modifier),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
}
