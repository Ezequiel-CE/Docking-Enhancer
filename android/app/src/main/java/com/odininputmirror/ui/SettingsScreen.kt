package com.odininputmirror.ui

import android.Manifest
import android.app.NotificationManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.odininputmirror.BuildConfig
import com.odininputmirror.InputMirrorSupervisorService
import com.odininputmirror.domain.model.ButtonNames
import com.odininputmirror.domain.model.ComboAction
import com.odininputmirror.domain.model.ComboTriggers
import com.odininputmirror.domain.model.PadFamily
import com.odininputmirror.ui.theme.Palette
import kotlin.math.roundToInt

// The order they are shown in on the main screen.
private val COMBOS = listOf(ComboAction.BACK, ComboAction.KILL_APP, ComboAction.MOUSE, ComboAction.MENU)

/** What is set once and left alone: the shortcuts' buttons, how hard rumble is, notifications, reports. */
@Composable
internal fun SettingsScreen(viewModel: SettingsViewModel, family: PadFamily, onClose: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val capture by viewModel.combos.state.collectAsStateWithLifecycle()
    val triggers by viewModel.combos.triggers.collectAsStateWithLifecycle()
    val capturing = capture !is ComboCaptureState.Idle
    BackHandler { if (capturing) viewModel.combos.cancel() else onClose() }
    // Listening mutes the controller, also in the app the user just went to.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.combos.cancel() }
    // The shortcut being changed: its button gets the focus back afterwards.
    var changing by remember { mutableStateOf(COMBOS.first()) }

    if (capturing) {
        ChangeButtonsScreen(
            state = capture,
            triggers = triggers,
            onSave = viewModel.combos::save,
            onRetry = viewModel.combos::retry,
            onCancel = viewModel.combos::cancel,
        )
        return
    }

    val context = LocalContext.current
    SettingsPage(
        state = state,
        triggers = triggers,
        family = family,
        changing = changing,
        onChange = { action ->
            changing = action
            viewModel.combos.start(action)
        },
        onRestoreDefaults = viewModel.combos::restoreDefaults,
        onStrength = viewModel::setRumbleStrength,
        onTestRumble = viewModel::testRumble,
        onTouchpadMouse = viewModel::setTouchpadMouse,
        onPopups = viewModel::setPopupMessages,
        onShare = { viewModel.prepareShare { uri -> shareReport(context, uri) } },
        onSave = viewModel::saveToDownloads,
        onClearLogs = viewModel::clearLogs,
    )
}

/** Everything the screen shows, away from what it runs on. */
@Composable
internal fun SettingsPage(
    state: SettingsUiState,
    triggers: ComboTriggers,
    family: PadFamily,
    /** The shortcut whose button takes the focus on entry. */
    changing: ComboAction = COMBOS.first(),
    onChange: (ComboAction) -> Unit = {},
    onRestoreDefaults: () -> Unit = {},
    onStrength: (percent: Int, done: Boolean) -> Unit = { _, _ -> },
    onTestRumble: () -> Unit = {},
    onTouchpadMouse: (Boolean) -> Unit = {},
    onPopups: (Boolean) -> Unit = {},
    onShare: () -> Unit = {},
    onSave: () -> Unit = {},
    onClearLogs: () -> Unit = {},
) {
    val scroll = rememberScrollState()
    val focus = remember { FocusRequester() }
    // By distance alone, the D-pad goes from the last shortcut to Test or back past Restore defaults.
    val lastChange = remember { FocusRequester() }
    val restore = remember { FocusRequester() }
    val test = remember { FocusRequester() }
    FocusScreen(key = Unit, anchor = { focus.requestFocus() }, scroll = { scroll.dispatchRawDelta(it) }) {
        ScreenTitle("Settings")
        Row(
            // Everything fits (SettingsPageTest). The scroll is for a message longer than any known.
            modifier = Modifier.weight(1f).padding(top = 28.dp).verticalScroll(scroll),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // Groups, so that up and down stay in their column and only left and right change it.
            Column(Modifier.weight(1f).focusGroup(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Section("Combos", padding = 16.dp, spacing = 6.dp) {
                    COMBOS.forEach { action ->
                        SettingLine(action.title, action.gesture, height = 54.dp) {
                            KeyCaps(triggers.of(action).codes.map(ButtonNames::label))
                            AppButton(
                                "Change",
                                { onChange(action) },
                                Modifier
                                    .then(if (action == changing) Modifier.focusRequester(focus) else Modifier)
                                    .then(
                                        if (action != COMBOS.last()) Modifier
                                        else Modifier.focusRequester(lastChange).focusProperties { down = restore },
                                    ),
                            )
                        }
                    }
                    AppButton(
                        "Restore defaults",
                        onRestoreDefaults,
                        Modifier.padding(top = 6.dp).focusRequester(restore).focusProperties {
                            up = lastChange
                            down = test
                        },
                        quiet = true,
                    )
                }
                RumbleStrength(
                    percent = state.rumbleStrength,
                    problem = state.rumbleTestProblem,
                    onChange = onStrength,
                    onTest = onTestRumble,
                    testModifier = Modifier.focusRequester(test).focusProperties { up = restore },
                )
            }
            Column(Modifier.weight(1f).focusGroup(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Card(Modifier.heightIn(min = 88.dp)) {
                    SettingLine("Touchpad as mouse", "PlayStation pads: one finger points, two scroll") {
                        SwitchButton("Touchpad as mouse", state.touchpadMouse) { onTouchpadMouse(!state.touchpadMouse) }
                    }
                }
                Notifications(state.popupMessages) { onPopups(!state.popupMessages) }
                Report(state, onShare, onSave, onClearLogs)
                Text(
                    "Docking Enhancer ${BuildConfig.VERSION_NAME}",
                    modifier = Modifier.padding(horizontal = 24.dp),
                    color = Palette.textDim,
                    fontSize = 16.sp,
                )
            }
        }
        Hints(family, "Select")
    }
}

@Composable
private fun Notifications(popups: Boolean, onTogglePopups: () -> Unit) {
    val context = LocalContext.current
    // Re-read on every resume: it changes behind our back whenever the user comes back from Android's
    // own notification settings, which is where most of them will have just been.
    var notifications by remember { mutableStateOf(readNotificationState(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) notifications = readNotificationState(context)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Android stops asking after a refusal or two, so after one the button leads to its settings.
    var asked by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        asked = true
        notifications = readNotificationState(context)
    }
    val canAsk = notifications == NotificationState.NotGranted && !asked &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    Section("Notifications") {
        SettingLine(
            "Status notification",
            when (notifications) {
                NotificationState.Allowed -> "Allowed"
                NotificationState.NotGranted -> "Not allowed"
                NotificationState.TurnedOff -> "Turned off in Android"
            },
        ) {
            // One button whatever it says: swapping it for another would drop the focus.
            AppButton(if (canAsk) "Allow" else "Open Android settings", {
                if (canAsk && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    openNotificationSettings(context)
                }
            })
        }
        SettingLine("Pop-up messages", "Mirror on or off, disconnected, low battery") {
            SwitchButton("Pop-up messages", popups, onTogglePopups)
        }
    }
}

@Composable
private fun Report(state: SettingsUiState, onShare: () -> Unit, onSave: () -> Unit, onClearLogs: () -> Unit) {
    Section("Report a problem") {
        // The result takes the place of the explanation, so nothing moves and nothing is out of sight.
        Text(
            when {
                state.working -> "Working on it…"
                else -> state.result
                    ?: "A text file with your controllers and what the mirror did. Bluetooth addresses and serial numbers are hidden."
            },
            color = if (state.resultIsError && !state.working) Palette.danger else Palette.textSecondary,
            fontSize = 18.sp,
            lineHeight = 25.sp,
            minLines = 2,
        )
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AppButton("Share", onShare)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                AppButton("Save to Downloads", onSave)
            }
            AppButton("Clear logs", onClearLogs, quiet = true)
        }
    }
}

@Composable
private fun Card(
    modifier: Modifier = Modifier,
    padding: Dp = 14.dp,
    spacing: Dp = 2.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier.fillMaxWidth().clip(CardShape).background(Palette.surface)
            .padding(horizontal = 24.dp, vertical = padding),
        verticalArrangement = Arrangement.spacedBy(spacing, Alignment.CenterVertically),
        content = content,
    )
}

@Composable
private fun Section(title: String, padding: Dp = 14.dp, spacing: Dp = 2.dp, content: @Composable ColumnScope.() -> Unit) {
    Card(padding = padding, spacing = spacing) {
        Text(title, modifier = Modifier.padding(bottom = 4.dp), fontSize = 26.sp, fontWeight = FontWeight.Bold)
        content()
    }
}

@Composable
private fun SettingLine(name: String, detail: String, height: Dp = 62.dp, trailing: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = height),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(name, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(detail, color = Palette.textSecondary, fontSize = 18.sp, maxLines = 1)
        }
        trailing()
    }
}

@Composable
private fun RumbleStrength(
    percent: Int,
    /** Why Test did nothing, or null. */
    problem: String?,
    onChange: (percent: Int, done: Boolean) -> Unit,
    onTest: () -> Unit,
    testModifier: Modifier,
) {
    Column(Modifier.fillMaxWidth().clip(CardShape).background(Palette.surface).padding(12.dp)) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Rumble strength", Modifier.weight(1f), fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text("$percent%", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            AppButton("Test", onTest, testModifier)
        }
        StrengthSlider(percent, onChange)
        if (problem != null) {
            Text(problem, Modifier.padding(horizontal = 12.dp), color = Palette.textSecondary, fontSize = 18.sp)
        }
    }
}

private const val STRENGTH_STEP = 10

/**
 * How hard games shake the controller, dragged by finger or stepped with left and right. [onChange]'s
 * second argument is false while a finger is still moving it.
 */
@Composable
private fun StrengthSlider(percent: Int, onChange: (percent: Int, done: Boolean) -> Unit) {
    val current by rememberUpdatedState(percent)
    val change by rememberUpdatedState(onChange)
    var focused by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CardShape)
            .background(if (focused) Palette.focusBg else Palette.surface)
            .border(if (focused) 4.dp else 0.dp, if (focused) Palette.focus else Palette.surface, CardShape)
            .semantics {
                contentDescription = "Rumble strength"
                progressBarRangeInfo = ProgressBarRangeInfo(percent.toFloat(), 0f..100f)
                setProgress { value ->
                    change(value.roundToInt().coerceIn(0, 100), true)
                    true
                }
            }
            .onKeyEvent { event ->
                val step = when (event.key) {
                    Key.DirectionLeft -> -STRENGTH_STEP
                    Key.DirectionRight -> STRENGTH_STEP
                    else -> return@onKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown) {
                    change(((current + step) / STRENGTH_STEP * STRENGTH_STEP).coerceIn(0, 100), true)
                }
                // Also at the ends, or one press too many would throw the focus across the screen.
                true
            }
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        StrengthBar(percent, onChange)
    }
}

/** The bar itself, for a finger. The second argument is false while the finger is still moving it. */
@Composable
internal fun StrengthBar(percent: Int, onChange: (percent: Int, done: Boolean) -> Unit) {
    val current by rememberUpdatedState(percent)
    val change by rememberUpdatedState(onChange)
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(32.dp)
            .pointerInput(Unit) {
                detectTapGestures { change(percentAt(it.x, size.width, 16.dp.toPx()), true) }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragEnd = { change(current, true) },
                    onDragCancel = { change(current, true) },
                ) { pointer, _ ->
                    pointer.consume()
                    change(percentAt(pointer.position.x, size.width, 16.dp.toPx()), false)
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val at = (maxWidth - 32.dp) * (percent / 100f)
        Box(Modifier.fillMaxWidth().height(10.dp).clip(CircleShape).background(Palette.screen))
        Box(Modifier.size(width = at + 16.dp, height = 10.dp).clip(CircleShape).background(Palette.switchOn))
        Box(Modifier.offset(x = at).size(32.dp).clip(CircleShape).background(Palette.textPrimary))
    }
}

private fun percentAt(x: Float, width: Int, knob: Float): Int =
    ((x - knob) / (width - 2 * knob) * 100).roundToInt().coerceIn(0, 100)

private enum class NotificationState { Allowed, NotGranted, TurnedOff }

private fun readNotificationState(context: Context): NotificationState {
    val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    if (!granted) return NotificationState.NotGranted
    if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return NotificationState.TurnedOff
    // The app can be allowed while the one channel that matters is switched off on its own.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val channel = context.getSystemService(NotificationManager::class.java)
            ?.getNotificationChannel(InputMirrorSupervisorService.NOTIFICATION_CHANNEL_ID)
        if (channel?.importance == NotificationManager.IMPORTANCE_NONE) return NotificationState.TurnedOff
    }
    return NotificationState.Allowed
}

private fun openNotificationSettings(context: Context) {
    val appNotifications = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    // Some firmwares strip the notification page; the app's details page always exists.
    runCatching { context.startActivity(appNotifications) }
        .recoverCatching { context.startActivity(appDetails) }
}

private fun shareReport(context: Context, uri: Uri) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, "Docking Enhancer diagnostics")
        // ClipData too, or the read grant does not reach the app picked in the chooser.
        clipData = ClipData.newRawUri("", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(Intent.createChooser(send, "Share diagnostics")) }
}
