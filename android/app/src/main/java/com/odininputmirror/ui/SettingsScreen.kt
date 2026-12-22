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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.odininputmirror.BuildConfig
import com.odininputmirror.InputMirrorSupervisorService
import com.odininputmirror.domain.model.ComboAction
import com.odininputmirror.ui.theme.Palette
import kotlinx.coroutines.delay

/**
 * Settings: whether the app may post its status notification, the shortcut buttons, and the diagnostics
 * export.
 *
 * A whole screen, like the mapping editor, so the controller drives one thing at a time. Back (the
 * pad's B) leaves. Every control is a focusable row or button the D-pad reaches, and nothing on it is
 * ever disabled: a control that turns disabled under the focus drops it, and the pad is then left with
 * nothing to navigate from.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun SettingsScreen(viewModel: SettingsViewModel, onClose: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val capture by viewModel.combos.state.collectAsStateWithLifecycle()
    val triggers by viewModel.combos.triggers.collectAsStateWithLifecycle()
    val capturing = capture !is ComboCaptureState.Idle
    BackHandler { if (capturing) viewModel.combos.cancel() else onClose() }
    val context = LocalContext.current

    // Re-read on every resume: the answer changes behind our back whenever the user comes back from
    // the system's notification settings, which is where most of them will have just been.
    var notifications by remember { mutableStateOf(readNotificationState(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) notifications = readNotificationState(context)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var askedThisVisit by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        askedThisVisit = true
        notifications = readNotificationState(context)
    }

    // Same two halves as the other screens: the right stick scrolls this page, and the D-pad gets an
    // anchor as soon as the screen (or the window) can take one.
    val scrollState = rememberScrollState()
    val firstFocus = remember { FocusRequester() }
    val comboFocus = remember { ComboAction.entries.associateWith { FocusRequester() } }
    // The shortcut being changed: its button gets the focus back once the capture panel is gone.
    var changing by remember { mutableStateOf<ComboAction?>(null) }
    val inputModeManager = LocalInputModeManager.current
    var screenHasFocus by remember { mutableStateOf(false) }
    val anchor: () -> Unit = remember(inputModeManager, firstFocus) {
        {
            inputModeManager.requestInputMode(InputMode.Keyboard)
            runCatching { (changing?.let(comboFocus::getValue) ?: firstFocus).requestFocus() }
        }
    }
    DisposableEffect(context, scrollState, anchor) {
        val activity = context.findMainActivity()
        activity?.scrollConsumer = { delta -> scrollState.dispatchRawDelta(delta) }
        activity?.onWindowFocused = { anchor() }
        onDispose {
            activity?.scrollConsumer = null
            activity?.onWindowFocused = null
        }
    }
    // The result line sits under the buttons, below the fold on a handheld's screen. Bring it up, or
    // pressing Save looks like it did nothing.
    LaunchedEffect(state.result) {
        if (state.result != null) scrollState.animateScrollTo(scrollState.maxValue)
    }

    // On open, and again whenever the notification state changes: granting the permission swaps
    // "Allow notifications" for "Notification settings", and the button that held the focus goes
    // with it. Stops on OBSERVED focus — a request "succeeds" as soon as the node exists, which is
    // not the same as the focus having landed on it.
    LaunchedEffect(notifications, capturing) {
        // The capture panel anchors itself.
        if (capturing) return@LaunchedEffect
        // Coming back from the panel, a focus seen on the first pass may still be the panel's own.
        val returning = changing != null
        repeat(24) { attempt ->
            if (screenHasFocus && !(returning && attempt == 0)) {
                changing = null
                return@LaunchedEffect
            }
            anchor()
            delay(50)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Palette.screen)
            .onFocusChanged { screenHasFocus = it.hasFocus },
    ) {
        if (capturing) {
            ComboCapturePanel(
                state = capture,
                onSave = viewModel.combos::save,
                onRetry = viewModel.combos::retry,
                onCancel = viewModel.combos::cancel,
            )
            return@Box
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(scrollState)
                .padding(horizontal = 28.dp, vertical = 20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                SettingsButton("← Back", Palette.surface, onClose)
                Text("Settings", color = Palette.textPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            }

            Spacer(Modifier.height(20.dp))
            SettingsSection(
                title = "Notifications",
                description = "The status notification says what the mirror is doing: waiting for the dock, " +
                    "active, or failed to start. The \"activated\" and \"deactivated\" messages are shown " +
                    "either way; without this permission only the status notification is hidden.",
            ) {
                StatusLine(
                    label = when (notifications) {
                        NotificationState.Allowed -> "Allowed"
                        NotificationState.NotGranted -> "Not allowed"
                        NotificationState.TurnedOff -> "Turned off in system settings"
                    },
                    ok = notifications == NotificationState.Allowed,
                )
                if (notifications == NotificationState.NotGranted && askedThisVisit) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Android stops asking after a refusal or two. If nothing appeared, use Notification settings.",
                        color = Palette.textMuted,
                        fontSize = 12.sp,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (notifications == NotificationState.NotGranted) {
                        SettingsButton(
                            "Allow notifications",
                            Palette.accentSoft,
                            onClick = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            },
                            modifier = Modifier.focusRequester(firstFocus),
                        )
                        SettingsButton("Notification settings", Palette.surface, { openNotificationSettings(context) })
                    } else {
                        SettingsButton(
                            "Notification settings",
                            if (notifications == NotificationState.Allowed) Palette.surface else Palette.accentSoft,
                            onClick = { openNotificationSettings(context) },
                            modifier = Modifier.focusRequester(firstFocus),
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            ComboSettingsSection(
                triggers = triggers,
                focusFor = comboFocus,
                onChange = { action ->
                    changing = action
                    viewModel.combos.start(action)
                },
                onRestoreDefaults = viewModel.combos::restoreDefaults,
            )

            Spacer(Modifier.height(16.dp))
            SettingsSection(
                title = "Diagnostics",
                description = "A text report for troubleshooting: this device, every input device Android " +
                    "and the kernel see, which controllers the app picked, the mirror's own output, and " +
                    "the app's recent history. Attach it to a GitHub issue. Bluetooth addresses are masked.",
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    SettingsButton("Share report", Palette.accentSoft, {
                        viewModel.prepareShare { uri -> shareReport(context, uri) }
                    })
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        SettingsButton("Save to Downloads", Palette.surface, { viewModel.saveToDownloads() })
                    }
                    SettingsButton("Clear logs", Palette.dangerSoft, { viewModel.clearLogs() })
                    if (state.working) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), color = Palette.accent, strokeWidth = 2.dp)
                    }
                }
                state.result?.let { result ->
                    Spacer(Modifier.height(10.dp))
                    Text(
                        result,
                        color = if (state.resultIsError) Palette.danger else Palette.textSecondary,
                        fontSize = 13.sp,
                    )
                }
            }

            Spacer(Modifier.height(20.dp))
            Text(
                "Docking Enhancer ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                color = Palette.textMuted,
                fontSize = 12.sp,
            )
        }
    }
}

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

@Composable
internal fun SettingsSection(title: String, description: String, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Palette.surface)
            .border(1.dp, Palette.border, shape)
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Text(title, color = Palette.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
        Spacer(Modifier.height(4.dp))
        Text(description, color = Palette.textSecondary, fontSize = 13.sp)
        Spacer(Modifier.height(12.dp))
        content()
    }
}

@Composable
private fun StatusLine(label: String, ok: Boolean) {
    Text(
        text = label,
        color = if (ok) Palette.custom else Palette.danger,
        fontSize = 12.sp,
        fontWeight = FontWeight.ExtraBold,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (ok) Palette.customSoft else Palette.dangerSoft)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    )
}

@Composable
internal fun SettingsButton(
    text: String,
    background: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(if (focused) Palette.focusBg else background)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) Palette.focus else Palette.border,
                shape = shape,
            )
            .clickable(interactionSource = interaction, indication = null) { onClick() }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}
