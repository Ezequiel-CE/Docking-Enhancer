package com.odininputmirror.ui

import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.odininputmirror.MainActivity
import com.odininputmirror.domain.model.ButtonNames
import com.odininputmirror.domain.model.ComboTrigger
import com.odininputmirror.domain.model.PadBattery
import com.odininputmirror.domain.model.PadFamily
import com.odininputmirror.domain.profile.ProfileSource
import com.odininputmirror.ui.profile.ControllerSetupActions
import com.odininputmirror.ui.profile.ControllerSetupScreen
import com.odininputmirror.ui.theme.Palette

internal fun Context.findMainActivity(): MainActivity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is MainActivity) return current
        current = current.baseContext
    }
    return null
}

private enum class Page { MAIN, SETTINGS, CHOOSE_PAD, CHOOSE_CONSOLE }

/** What on the main screen opened another one, and gets the focus back when that one closes. */
private enum class Door { GEAR, MAPPING, PAD, CONSOLE }

/** The app: the main screen, or whichever whole screen was opened from it. */
@Composable
fun MirrorScreen(viewModel: MirrorViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val wizardState by viewModel.mappingWizard.state.collectAsStateWithLifecycle()
    val testState by viewModel.controllerTest.state.collectAsStateWithLifecycle()
    val remapState by viewModel.remapEditor.state.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf(Page.MAIN) }
    var door by remember { mutableStateOf<Door?>(null) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> viewModel.controllerSetup.onShown()
                Lifecycle.Event.ON_RESUME -> viewModel.onResume()
                Lifecycle.Event.ON_STOP -> viewModel.controllerSetup.onHidden()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // The console's controls are not changed under a running mirror, even one that just started.
    LaunchedEffect(state.enabled) {
        if (state.enabled && page == Page.CHOOSE_CONSOLE) page = Page.MAIN
    }
    val open: (Page, Door) -> Unit = { to, from ->
        door = from
        page = to
    }
    val toMain = { page = Page.MAIN }

    DesignCanvas {
        when {
            state.unsupported -> UnsupportedScreen(state.serviceUnresponsive)
            // A whole screen, not an overlay: the controller answers it rather than driving what is behind.
            testState.open -> {
                // A saved mapping goes straight back to the pad: trying it is the obvious next thing.
                LaunchedEffect(wizardState.saved) {
                    if (wizardState.saved) viewModel.controllerSetup.mappingSaved()
                }
                ControllerSetupScreen(
                    family = state.externalDevice?.family ?: PadFamily.XBOX,
                    test = testState,
                    sticks = viewModel.controllerTest.sticks,
                    wizard = wizardState,
                    remap = remapState,
                    note = mappingNote(state.profileSource, state.migrationLost),
                    customized = state.hasCustomizations,
                    actions = remember(viewModel) {
                        ControllerSetupActions(
                            onMapAll = { viewModel.controllerSetup.map() },
                            onCancelMapping = { viewModel.controllerSetup.cancelMapping() },
                            onPickRow = { viewModel.remapEditor.startPicking(it) },
                            onPick = { viewModel.remapEditor.pick(it) },
                            onCancelPick = { viewModel.remapEditor.cancelPicking() },
                            onPreset = { viewModel.remapEditor.applyPreset(it) },
                            onResetToDefault = { viewModel.controllerSetup.resetToDefault() },
                            onClose = { viewModel.controllerSetup.close() },
                        )
                    },
                )
            }
            page == Page.SETTINGS -> SettingsScreen(
                viewModel = viewModel<SettingsViewModel>(factory = SettingsViewModel.factory(LocalContext.current)),
                family = state.externalDevice?.family ?: PadFamily.XBOX,
                onClose = toMain,
            )
            page == Page.CHOOSE_PAD -> ChoosePadScreen(
                state,
                onChoose = {
                    toMain()
                    viewModel.selectExternalController(it)
                },
                onClose = toMain,
            )
            page == Page.CHOOSE_CONSOLE -> ChooseConsoleScreen(
                state,
                onChoose = {
                    toMain()
                    viewModel.selectInternalController(it?.guid)
                },
                onClose = toMain,
            )
            else -> HomeScreen(
                state = state,
                viewModel = viewModel,
                cameFrom = door,
                onReturned = { door = null },
                onSettings = { open(Page.SETTINGS, Door.GEAR) },
                onMapping = {
                    door = Door.MAPPING
                    viewModel.openControllerSetup()
                },
                onChoosePad = { open(Page.CHOOSE_PAD, Door.PAD) },
                onChooseConsole = { open(Page.CHOOSE_CONSOLE, Door.CONSOLE) },
            )
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class) // FocusRequester.Cancel
@Composable
private fun HomeScreen(
    state: MirrorUiState,
    viewModel: MirrorViewModel,
    cameFrom: Door?,
    onReturned: () -> Unit,
    onSettings: () -> Unit,
    onMapping: () -> Unit,
    onChoosePad: () -> Unit,
    onChooseConsole: () -> Unit,
) {
    val console = remember { ConsoleName.of(Build.MODEL) }
    val doors = remember { Door.entries.associateWith { FocusRequester() } }
    val tiles = remember { FocusRequester() }
    val mirrorSwitch = remember { FocusRequester() }
    var hint by remember { mutableStateOf(Hint.SWITCH) }
    // Kept until the focus has landed: every retry must aim at the same place.
    var returning by remember { mutableStateOf(cameFrom) }

    FocusScreen(
        key = Unit,
        anchor = anchor@{ attempt ->
            // What is asked of the user is only known once the controllers are.
            if (state.loading && returning == null && attempt < 10) return@anchor
            // What the user most likely wants: back where they came from, else the one thing asked of
            // them, else the options.
            val wanted = listOfNotNull(
                returning.takeIf { attempt < 10 }?.let(doors::getValue),
                mirrorSwitch.takeIf { !state.loading && !state.autoMirrorEnabled },
                doors.getValue(Door.CONSOLE).takeIf { !state.loading && !state.consoleFound },
                doors.getValue(Door.PAD).takeIf { !state.padConnected && !state.hasFavoriteExternal },
                tiles,
            )
            wanted.any { runCatching { it.requestFocus() }.isSuccess }
        },
    ) {
        val landed: (Hint) -> Unit = {
            hint = it
            returning = null
            onReturned()
        }
        // While a mirror runs there is no button under these two, and down would jump over the
        // controller's own to the options.
        val belowHeader = doors.getValue(Door.MAPPING)
            .takeIf { state.enabled && state.padConnected && state.externalDevice?.mappingKey != null }
            ?: FocusRequester.Default
        Row(
            modifier = Modifier.fillMaxWidth().height(52.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Text("Docking Enhancer", modifier = Modifier.weight(1f), fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
            FocusBox(
                // The ViewModel ignores presses while busy; disabling it would drop the focus.
                onClick = { viewModel.toggleAutoMirrorEnabled(!state.autoMirrorEnabled) },
                shape = CircleShape,
                modifier = Modifier
                    .height(52.dp)
                    .focusRequester(mirrorSwitch)
                    .focusProperties {
                        down = belowHeader
                        left = FocusRequester.Cancel
                    }
                    .switchState(state.autoMirrorEnabled),
                edge = BorderStroke(2.dp, Palette.border),
                role = Role.Switch,
                onFocus = { landed(Hint.SWITCH) },
            ) {
                Row(
                    modifier = Modifier.padding(start = 22.dp, end = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text("Automatic mirror", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    SwitchMark(state.autoMirrorEnabled)
                }
            }
            GearButton(
                onSettings,
                Modifier.focusRequester(doors.getValue(Door.GEAR)).focusProperties { down = belowHeader },
                onFocus = { landed(Hint.SELECT) },
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(22.dp)) {
            val headline = headline(state, console)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(headline.title, fontSize = 52.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    state.error ?: headline.detail,
                    color = if (state.error != null) Palette.danger else Palette.textSecondary,
                    fontSize = 22.sp,
                    lineHeight = 29.sp,
                    // The advice for a controller that cannot rumble takes two.
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().height(134.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(28.dp),
            ) {
                PadSide(state, viewModel, doors, landed, onMapping, onChoosePad)
                Link(state.enabled, Modifier.weight(1f))
                Side(
                    icon = { ConsoleIcon(if (state.consoleFound) Palette.accent else Palette.borderStrong) },
                    name = { SideName(if (state.consoleFound || state.loading) console.full else "Controls not found") },
                    detail = { SideDetail(if (state.consoleFound || state.loading) "Built-in controls" else console.full) },
                ) {
                    // Never while a mirror runs on them.
                    if (!state.enabled && !state.loading) {
                        AppButton(
                            if (state.consoleFound) "Change" else "Choose controls",
                            onChooseConsole,
                            Modifier.focusRequester(doors.getValue(Door.CONSOLE)),
                            quiet = state.consoleFound,
                            onFocus = { landed(Hint.SELECT) },
                        )
                    }
                }
            }
        }

        Options(state, viewModel, console, tiles) { landed(Hint.SWITCH) }

        val family = state.externalDevice?.family ?: PadFamily.XBOX
        Hints(
            family,
            confirm = when (hint) {
                Hint.SWITCH -> "Turn on or off"
                Hint.SELECT -> "Select"
                Hint.FAVORITE -> if (state.hasFavoriteExternal) "Remove favorite" else "Make favorite"
            },
            back = "Exit",
        )
    }
}

/** How the pad is connected and, when it says, how much battery it has left. */
internal fun padDetail(connection: String, battery: PadBattery?): String =
    if (battery == null) connection else "$connection · ${battery.percent}%"

/** Only what calls for the user to do something; a mapping that simply works says nothing. */
private fun mappingNote(source: ProfileSource?, migrationLost: Int): String? = when {
    migrationLost > 0 -> "Part of your old mapping couldn't be kept. Map all buttons to fix it."
    source == ProfileSource.StaleUser -> "This controller changed mode. Map all buttons again."
    source == ProfileSource.UnrecognisedLayout || source == ProfileSource.Unknown ->
        "This controller isn't known yet. If a button is wrong, map all buttons."
    else -> null
}

/** What the confirm button does on the focused control. */
private enum class Hint { SWITCH, SELECT, FAVORITE }

private class Headline(val title: String, val detail: String)

/** The one thing worth knowing now: it works, or what is missing for it to. */
private fun headline(state: MirrorUiState, console: ConsoleName): Headline = when {
    state.enabled -> Headline(
        "Your controller is playing as ${console.inSentence}",
        state.rumbleHint
            ?: if (state.hasFavoriteExternal) {
                "Docked. Only your favorite is used, even if other controllers connect."
            } else {
                "Docked. Games see one controller, player 1."
            },
    )
    state.loading -> Headline("Looking for controllers", "This takes a moment.")
    !state.autoMirrorEnabled -> Headline(
        "Automatic mirror is off",
        "Turn it on and your controller plays as ${console.inSentence} whenever it is docked.",
    )
    !state.consoleFound -> Headline(
        "Choose the console's controls",
        "They were not found automatically. The mirror needs them to start.",
    )
    !state.padConnected && state.hasFavoriteExternal -> Headline(
        "Turn on your favorite controller",
        "Other controllers are ignored until you remove the favorite.",
    )
    !state.padConnected -> Headline(
        "Turn on your controller",
        if (state.docked) {
            "Docked and ready. The mirror starts by itself when a controller connects."
        } else {
            "Then dock the console. The mirror starts by itself."
        },
    )
    !state.docked -> Headline("Dock the console to play", "Your controller is ready. The mirror starts by itself.")
    else -> Headline("Starting the mirror", "Your controller is connected. This takes a moment.")
}

@OptIn(ExperimentalComposeUiApi::class) // FocusRequester.Cancel
@Composable
private fun PadSide(
    state: MirrorUiState,
    viewModel: MirrorViewModel,
    doors: Map<Door, FocusRequester>,
    landed: (Hint) -> Unit,
    onMapping: () -> Unit,
    onChoosePad: () -> Unit,
) {
    val device = state.externalDevice?.takeIf { state.padConnected || state.hasFavoriteExternal }
    Side(
        icon = {
            ControllerIcon(
                device?.family ?: PadFamily.XBOX,
                if (state.padConnected) Palette.accent else Palette.borderStrong,
            )
        },
        name = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.height(44.dp),
            ) {
                SideName(device?.name ?: "No controller yet")
                // Letting go is always offered; making a favorite needs a pad that can be told apart.
                if (state.hasFavoriteExternal || (state.padConnected && device?.stableId != null)) {
                    FavoriteStar(
                        on = state.hasFavoriteExternal,
                        onClick = { viewModel.toggleFavoriteExternal() },
                        onFocus = { landed(Hint.FAVORITE) },
                    )
                }
            }
        },
        detail = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.height(32.dp),
            ) {
                SideDetail(
                    when {
                        device == null -> "Bluetooth or USB"
                        !state.padConnected -> "Not connected"
                        else -> padDetail(device.connectionName, state.battery)
                    },
                )
                if (device != null && state.hasCustomizations) CustomMappingTag()
            }
        },
    ) {
        if (state.padConnected && device?.mappingKey != null) {
            AppButton(
                "Mapping",
                onMapping,
                Modifier.focusRequester(doors.getValue(Door.MAPPING)),
                onFocus = { landed(Hint.SELECT) },
            )
        }
        // A favorite is a lock: the way to another controller is to remove it first.
        if (!state.hasFavoriteExternal && !state.loading) {
            AppButton(
                if (state.padConnected) "Change" else "Choose controller",
                onChoosePad,
                Modifier.focusRequester(doors.getValue(Door.PAD)).focusProperties {
                    // Nothing further along this row while a mirror runs.
                    if (state.enabled) right = FocusRequester.Cancel
                },
                quiet = state.padConnected,
                onFocus = { landed(Hint.SELECT) },
            )
        }
    }
}

@Composable
private fun Side(
    icon: @Composable () -> Unit,
    name: @Composable () -> Unit,
    detail: @Composable () -> Unit,
    buttons: @Composable () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(22.dp)) {
        icon()
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            name()
            detail()
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) { buttons() }
        }
    }
}

@Composable
private fun SideName(text: String) {
    Text(
        text,
        modifier = Modifier.widthIn(max = 300.dp),
        fontSize = 24.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun SideDetail(text: String) {
    Text(text, color = Palette.textSecondary, fontSize = 18.sp, maxLines = 1)
}

/** The line between the controller and the console: solid while one plays as the other. */
@Composable
private fun Link(on: Boolean, modifier: Modifier) {
    Canvas(modifier.height(40.dp)) {
        val inset = 4.dp.toPx()
        drawLine(
            color = if (on) Palette.accent else Palette.borderStrong,
            start = Offset(inset, center.y),
            end = Offset(size.width - inset, center.y),
            strokeWidth = (if (on) 8.dp else 4.dp).toPx(),
            cap = StrokeCap.Round,
            pathEffect = if (on) null else PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 18.dp.toPx())),
        )
    }
}

@Composable
private fun Options(
    state: MirrorUiState,
    viewModel: MirrorViewModel,
    console: ConsoleName,
    firstFocus: FocusRequester,
    onFocus: () -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Group("While mirroring", Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val dim = !state.enabled
                val tile = Modifier.weight(1f)
                Tile("Back", "Tap to go back", state.homeAsBack, dim, tile.focusRequester(firstFocus), state.comboTriggers.back, onFocus) {
                    viewModel.toggleHomeAsBack(!state.homeAsBack)
                }
                Tile("Close app", "Hold for 3 seconds", state.comboHoldKillApp, dim, tile, state.comboTriggers.killApp, onFocus) {
                    viewModel.toggleComboHoldKillApp(!state.comboHoldKillApp)
                }
                Tile("Mouse mode", "Hold for half a second", state.virtualMouse, dim, tile, state.comboTriggers.mouse, onFocus) {
                    viewModel.toggleVirtualMouse(!state.virtualMouse)
                }
                Tile("Rumble", "Games shake this controller", state.rumble, dim, tile, null, onFocus) {
                    viewModel.toggleRumble(!state.rumble)
                }
            }
        }
        if (!state.console.isEmpty) {
            Group("When docked", Modifier.width(300.dp)) {
                state.console.screenOff?.let { on ->
                    val name = console.inSentence.removePrefix("the ").replaceFirstChar(Char::uppercase)
                    DockRow("Screen off", "$name screen goes dark", on, onFocus) { viewModel.toggleScreenOff(!on) }
                }
                state.console.chargingSeparation?.let { on ->
                    DockRow("Charging separation", "Skips the battery", on, onFocus) {
                        viewModel.toggleChargingSeparation(!on)
                    }
                }
            }
        }
    }
}

@Composable
private fun Group(title: String, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, color = Palette.textSecondary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        content()
    }
}

/** One of the mirror's options. [dim] while no mirror runs: it can still be set, for when one does. */
@Composable
private fun Tile(
    name: String,
    does: String,
    on: Boolean,
    dim: Boolean,
    modifier: Modifier,
    trigger: ComboTrigger?,
    onFocus: () -> Unit,
    onToggle: () -> Unit,
) {
    val ink = if (dim) Palette.textDim else Palette.textPrimary
    FocusBox(
        onClick = onToggle,
        shape = CardShape,
        modifier = modifier.height(164.dp).switchState(on),
        background = if (dim) Color.Transparent else Palette.surface,
        edge = BorderStroke(if (dim) 4.dp else 0.dp, Palette.surface),
        role = Role.Switch,
        onFocus = onFocus,
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f), color = ink, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                SwitchMark(on, dim)
            }
            Text(does, color = if (dim) Palette.textDim else Palette.textSecondary, fontSize = 18.sp, lineHeight = 22.sp, maxLines = 2)
            Box(Modifier.height(36.dp)) {
                if (trigger != null) KeyCaps(trigger.codes.map(ButtonNames::label), dim)
            }
        }
    }
}

/** One of the console's own options: they work with or without a mirror, so they are never dimmed. */
@Composable
private fun DockRow(name: String, does: String, on: Boolean, onFocus: () -> Unit, onToggle: () -> Unit) {
    FocusBox(
        onClick = onToggle,
        shape = CardShape,
        modifier = Modifier.fillMaxWidth().height(76.dp).switchState(on),
        background = Palette.surface,
        role = Role.Switch,
        onFocus = onFocus,
    ) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(does, color = Palette.textSecondary, fontSize = 17.sp, maxLines = 1)
            }
            SwitchMark(on)
        }
    }
}

/** A dead end: nothing in this app can work here, so there is nothing to focus or dismiss. */
@Composable
private fun UnsupportedScreen(serviceUnresponsive: Boolean) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 48.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Text("This console isn't supported", fontSize = 52.sp, fontWeight = FontWeight.Bold)
        Text(
            if (serviceUnresponsive) {
                // Some firmware publishes the service while the process behind it is dead. Saying the
                // console doesn't have it would be plainly wrong on hardware that ships it.
                "It has the PServer service the mirror needs, but the service isn't responding. " +
                    "This can happen on some firmware versions."
            } else {
                "The mirror needs the PServer service that ships on handhelds like the AYN Odin 2 family, " +
                    "and this console doesn't have it."
            },
            modifier = Modifier.widthIn(max = 900.dp),
            color = Palette.textSecondary,
            fontSize = 22.sp,
            lineHeight = 31.sp,
        )
    }
}
