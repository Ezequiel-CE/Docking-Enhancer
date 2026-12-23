package com.odininputmirror.ui.profile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.MappingSlot
import com.odininputmirror.domain.model.PadFamily
import com.odininputmirror.domain.model.SlotIcon
import com.odininputmirror.domain.profile.Remaps
import com.odininputmirror.domain.profile.RoleTarget
import com.odininputmirror.domain.profile.StickPositions
import com.odininputmirror.domain.profile.WizardStep
import com.odininputmirror.ui.AppButton
import com.odininputmirror.ui.CardShape
import com.odininputmirror.ui.ControllerDrawing
import com.odininputmirror.ui.FocusBox
import com.odininputmirror.ui.FocusScreen
import com.odininputmirror.ui.FootNote
import com.odininputmirror.ui.Hints
import com.odininputmirror.ui.ScreenTitle
import com.odininputmirror.ui.theme.Palette
import kotlinx.coroutines.flow.StateFlow

/** Everything the mapping screens can ask for. */
class ControllerSetupActions(
    val onMapAll: () -> Unit,
    val onCancelMapping: () -> Unit,
    val onPickRow: (GamepadRole) -> Unit,
    val onPick: (RoleTarget) -> Unit,
    val onCancelPick: () -> Unit,
    val onPreset: (Remaps) -> Unit,
    val onResetToDefault: () -> Unit,
    val onClose: () -> Unit,
)

private sealed interface Step {
    data object Buttons : Step
    data object Presets : Step
    data object TryIt : Step
    data object ConfirmReset : Step
    data class ConfirmPreset(val preset: Remaps) : Step
}

/**
 * What each button of the external controller does: the controller drawn in the middle, its buttons on
 * either side, and from there one whole screen at a time to change one, use a preset, map every button
 * by pressing it, or watch the controller work.
 */
@Composable
internal fun ControllerSetupScreen(
    family: PadFamily,
    test: TestUiState,
    sticks: StateFlow<StickPositions?>,
    wizard: WizardUiState,
    remap: RemapUiState,
    /** Something the user should know about this pad's mapping, or null. */
    note: String?,
    /** The user made changes of their own, which a reset would lose. */
    customized: Boolean,
    actions: ControllerSetupActions,
) {
    var step by remember { mutableStateOf<Step>(Step.Buttons) }
    var selected by remember { mutableStateOf(SlotIcon.A) }
    // Where the presets were left for the question, to come back to if the answer is no.
    var asked by remember { mutableStateOf<Remaps?>(null) }
    val picking = remap.picking
    val toButtons = { step = Step.Buttons }
    val now = step
    when {
        wizard.open -> MapAllScreen(family, wizard, actions.onCancelMapping)
        picking != null -> PickScreen(family, picking, test.slots, remap, actions)
        now is Step.TryIt -> TryItScreen(family, test, sticks, toButtons)
        now is Step.Presets -> PresetsScreen(
            family = family,
            slots = test.slots,
            start = asked,
            onUse = { preset ->
                if (remap.remaps.isEmpty || remap.remaps == preset) {
                    actions.onPreset(preset)
                    toButtons()
                } else {
                    asked = preset
                    step = Step.ConfirmPreset(preset)
                }
            },
            onClose = {
                asked = null
                toButtons()
            },
        )
        now is Step.ConfirmPreset -> ConfirmScreen(
            family = family,
            title = "Replace your changes?",
            detail = "The preset takes the place of the buttons you changed.",
            confirm = "Use preset",
            onConfirm = {
                asked = null
                actions.onPreset(now.preset)
                toButtons()
            },
            onCancel = { step = Step.Presets },
        )
        now is Step.ConfirmReset -> ConfirmScreen(
            family = family,
            title = "Reset every button?",
            detail = "Your changes to this controller are lost.",
            confirm = "Reset",
            onConfirm = {
                actions.onResetToDefault()
                toButtons()
            },
            onCancel = toButtons,
        )
        else -> ButtonsScreen(
            family = family,
            test = test,
            remap = remap,
            note = note,
            selected = selected,
            onSelect = { selected = it },
            onOpen = { step = it },
            onReset = { if (customized) step = Step.ConfirmReset else actions.onResetToDefault() },
            actions = actions,
        )
    }
}

// The order the buttons sit in on the pad, top to bottom, on the side they are on. The sticks'
// directions are not here: a stick cannot be made to act as something else on its own.
private val LEFT_SIDE = listOf(
    SlotIcon.LEFT_TRIGGER, SlotIcon.LEFT_BUMPER, SlotIcon.LEFT_STICK_CLICK, SlotIcon.VIEW,
    SlotIcon.DPAD_UP, SlotIcon.DPAD_DOWN, SlotIcon.DPAD_LEFT, SlotIcon.DPAD_RIGHT,
)
private val RIGHT_SIDE = listOf(
    SlotIcon.RIGHT_TRIGGER, SlotIcon.RIGHT_BUMPER, SlotIcon.Y, SlotIcon.X, SlotIcon.B, SlotIcon.A,
    SlotIcon.MENU, SlotIcon.RIGHT_STICK_CLICK,
)

private val CHOICE_ORDER = listOf(
    SlotIcon.A, SlotIcon.B, SlotIcon.X, SlotIcon.Y,
    SlotIcon.LEFT_BUMPER, SlotIcon.RIGHT_BUMPER, SlotIcon.LEFT_TRIGGER, SlotIcon.RIGHT_TRIGGER,
    SlotIcon.LEFT_STICK_CLICK, SlotIcon.RIGHT_STICK_CLICK, SlotIcon.VIEW, SlotIcon.MENU,
    SlotIcon.DPAD_UP, SlotIcon.DPAD_DOWN, SlotIcon.DPAD_LEFT, SlotIcon.DPAD_RIGHT,
    SlotIcon.LEFT_STICK_UP, SlotIcon.LEFT_STICK_DOWN, SlotIcon.LEFT_STICK_LEFT, SlotIcon.LEFT_STICK_RIGHT,
    SlotIcon.RIGHT_STICK_UP, SlotIcon.RIGHT_STICK_DOWN, SlotIcon.RIGHT_STICK_LEFT, SlotIcon.RIGHT_STICK_RIGHT,
)

private fun List<MappingSlot>.iconFor(target: RoleTarget): SlotIcon? =
    firstOrNull { it.role == target.role && (target.direction == 0 || it.roleDirection == target.direction) }?.icon

@Composable
private fun ButtonsScreen(
    family: PadFamily,
    test: TestUiState,
    remap: RemapUiState,
    note: String?,
    selected: SlotIcon,
    onSelect: (SlotIcon) -> Unit,
    onOpen: (Step) -> Unit,
    onReset: () -> Unit,
    actions: ControllerSetupActions,
) {
    BackHandler(onBack = actions.onClose)
    val rowFocus = remember { FocusRequester() }
    // On a control of the list, rather than on the buttons above it.
    var onRow by remember { mutableStateOf(true) }
    val rows = remember(test.slots, remap.rows) {
        test.slots.filter { it.role in remap.rows }.map { it.icon }.toSet()
    }
    val anchored = if (selected in rows) selected else rows.firstOrNull()
    val changed = rows.filter { remap.remaps.targetOf(it.role) != RoleTarget(it.role) }.toSet()

    FocusScreen(key = rows.isEmpty(), anchor = { rowFocus.requestFocus() }) {
        ScreenTitle("Mapping") {
            val above = { onRow = false }
            AppButton("Map all buttons", actions.onMapAll, onFocus = above)
            AppButton("Presets", { onOpen(Step.Presets) }, onFocus = above)
            AppButton("Try it", { onOpen(Step.TryIt) }, onFocus = above)
            AppButton("Reset", onReset, quiet = true, onFocus = above)
        }
        Row(
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            if (rows.isEmpty()) {
                Text(
                    remap.blocker ?: test.blocker ?: "Reading the controller…",
                    modifier = Modifier.weight(1f),
                    color = Palette.textSecondary,
                    fontSize = 22.sp,
                    textAlign = TextAlign.Center,
                )
            } else {
                val side: @Composable (List<SlotIcon>) -> Unit = { icons ->
                    Column(Modifier.width(264.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        icons.filter { it in rows }.forEach { icon ->
                            ButtonRow(
                                icon = icon,
                                becomes = if (icon in changed) {
                                    test.slots.iconFor(remap.remaps.targetOf(icon.role))
                                } else {
                                    null
                                },
                                family = family,
                                modifier = if (icon == anchored) Modifier.focusRequester(rowFocus) else Modifier,
                                onFocus = {
                                    onRow = true
                                    onSelect(icon)
                                },
                                onClick = { actions.onPickRow(icon.role) },
                            )
                        }
                    }
                }
                side(LEFT_SIDE)
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    ControllerDrawing(family, setOfNotNull(anchored.takeIf { onRow }), Modifier.width(590.dp), marked = changed)
                }
                side(RIGHT_SIDE)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(32.dp)) {
            Hints(family, if (onRow) "Change what it does" else "Select")
            Text(
                test.message ?: note.orEmpty(),
                modifier = Modifier.weight(1f),
                color = Palette.textSecondary,
                fontSize = 18.sp,
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ButtonRow(
    icon: SlotIcon,
    becomes: SlotIcon?,
    family: PadFamily,
    modifier: Modifier,
    onFocus: () -> Unit,
    onClick: () -> Unit,
) {
    val name = padName(icon, family)
    FocusBox(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .height(54.dp)
            .semantics { contentDescription = if (becomes == null) name else "$name to ${padName(becomes, family)}" },
        background = Palette.surface,
        edge = if (becomes != null) BorderStroke(3.dp, Palette.custom) else BorderStroke(0.dp, Palette.surface),
        contentAlignment = Alignment.CenterStart,
        onFocus = onFocus,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ControlGlyph(icon, 40.dp, family)
            if (becomes == null) {
                Text(name, fontSize = 19.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            } else {
                Text("to", color = Palette.custom, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                ControlGlyph(becomes, 40.dp, family)
            }
        }
    }
}

/** What one button should do, drawn as the buttons themselves. */
@Composable
private fun PickScreen(
    family: PadFamily,
    role: GamepadRole,
    slots: List<MappingSlot>,
    remap: RemapUiState,
    actions: ControllerSetupActions,
) {
    BackHandler(onBack = actions.onCancelPick)
    val source = slots.firstOrNull { it.role == role }?.icon ?: return
    val current = remap.remaps.targetOf(role)
    val choices = remember(slots, remap.choices) {
        remap.choices
            .mapNotNull { choice -> slots.iconFor(choice)?.let { it to choice } }
            .sortedBy { (icon, _) -> CHOICE_ORDER.indexOf(icon) }
    }
    val anchored = choices.firstOrNull { it.second == current } ?: choices.firstOrNull()
    var looking by remember { mutableStateOf(anchored?.first ?: source) }
    val focus = remember { FocusRequester() }
    val scroll = rememberScrollState()

    FocusScreen(key = role, anchor = { focus.requestFocus() }, scroll = { scroll.dispatchRawDelta(it) }) {
        ScreenTitle("What should ${padName(source, family)} do?") {
            AppButton("Cancel", actions.onCancelPick, quiet = true)
        }
        Row(
            modifier = Modifier.fillMaxWidth().weight(1f).padding(top = 24.dp, bottom = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(52.dp),
        ) {
            Column(
                Modifier.width(500.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(22.dp),
            ) {
                ControllerDrawing(family, setOf(source), Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("You press", color = Palette.textSecondary, fontSize = 22.sp)
                    ControlGlyph(source, 44.dp, family)
                    Text("and games receive", color = Palette.textSecondary, fontSize = 22.sp)
                    ControlGlyph(looking, 44.dp, family)
                }
            }
            Column(
                Modifier.weight(1f).fillMaxHeight().verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                choices.chunked(4).forEach { line ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        line.forEach { (icon, choice) ->
                            FocusBox(
                                onClick = { actions.onPick(choice) },
                                shape = CardShape,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(112.dp)
                                    .then(if (icon == anchored?.first) Modifier.focusRequester(focus) else Modifier),
                                background = Palette.surface,
                                edge = if (choice == current && choice != RoleTarget(role)) {
                                    BorderStroke(3.dp, Palette.custom)
                                } else {
                                    BorderStroke(0.dp, Palette.surface)
                                },
                                onFocus = { looking = icon },
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    ControlGlyph(icon, 50.dp, family)
                                    Text(
                                        if (choice == RoleTarget(role)) "Normal" else padName(icon, family),
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        repeat(4 - line.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        Hints(family, "Choose")
    }
}

/** Only the controller, with the buttons each preset changes lit, and the presets' names. */
@Composable
private fun PresetsScreen(
    family: PadFamily,
    slots: List<MappingSlot>,
    start: Remaps?,
    onUse: (Remaps) -> Unit,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)
    val presets = remember(family) {
        val swap = if (family == PadFamily.PLAYSTATION) "Swap Cross/Circle and Square/Triangle" else "Swap A/B and X/Y"
        listOf(swap to Remaps.swapFaceButtons(), "D-pad as left stick" to Remaps.dpadAsLeftStick())
    }
    val first = remember { presets.map { it.second }.firstOrNull { it == start } ?: presets.first().second }
    var looking by remember { mutableStateOf(first) }
    val focus = remember { FocusRequester() }
    FocusScreen(key = Unit, anchor = { focus.requestFocus() }) {
        ScreenTitle("Presets")
        Row(
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(72.dp),
        ) {
            ControllerDrawing(
                family,
                lit = slots.filter { it.role in looking.map }.map { it.icon }.toSet(),
                modifier = Modifier.width(640.dp),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                presets.forEach { (name, preset) ->
                    FocusBox(
                        onClick = { onUse(preset) },
                        shape = CardShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(84.dp)
                            .then(if (preset == first) Modifier.focusRequester(focus) else Modifier),
                        background = Palette.surface,
                        contentAlignment = Alignment.CenterStart,
                        onFocus = { looking = preset },
                    ) {
                        Text(
                            name,
                            modifier = Modifier.padding(horizontal = 28.dp),
                            fontSize = if (name.length > 24) 22.sp else 26.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                        )
                    }
                }
            }
        }
        Hints(family, "Use it")
    }
}

@Composable
private fun ConfirmScreen(
    family: PadFamily,
    title: String,
    detail: String,
    confirm: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    BackHandler(onBack = onCancel)
    val focus = remember { FocusRequester() }
    FocusScreen(key = title, anchor = { focus.requestFocus() }) {
        ScreenTitle("Mapping")
        Message(title, detail) {
            AppButton(confirm, onConfirm)
            // The safe answer holds the focus: this is one press away from losing the user's work.
            AppButton("Cancel", onCancel, Modifier.focusRequester(focus), quiet = true)
        }
        Hints(family, "Select")
    }
}

@Composable
private fun ColumnScope.Message(title: String, detail: String, buttons: @Composable () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().weight(1f),
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, fontSize = 52.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Text(
            detail,
            modifier = Modifier.widthIn(max = 900.dp),
            color = Palette.textSecondary,
            fontSize = 22.sp,
            lineHeight = 31.sp,
            textAlign = TextAlign.Center,
        )
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) { buttons() }
    }
}

/**
 * Every button in turn, set by pressing it. The controller is being read rather than driving the app,
 * so it cannot reach Cancel: that is for touch and the console's own buttons, and every step ends alone.
 */
@Composable
private fun MapAllScreen(family: PadFamily, wizard: WizardUiState, onCancel: () -> Unit) {
    BackHandler(onBack = onCancel)
    val focus = remember { FocusRequester() }
    val step = wizard.current
    val blocker = wizard.blocker
    FocusScreen(key = Unit, anchor = { focus.requestFocus() }) {
        ScreenTitle("Map all buttons") {
            if (step != null && blocker == null) {
                Text(
                    "${wizard.wizard.index + 1} of ${wizard.steps.size}",
                    color = Palette.textSecondary,
                    fontSize = 24.sp,
                )
            }
        }
        if (blocker != null) {
            Message("The controller can't be read", blocker) {
                AppButton("Close", onCancel, Modifier.focusRequester(focus))
            }
            return@FocusScreen
        }
        Row(
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(56.dp),
        ) {
            // While the last press settles the next button is not listened for yet, so it is not lit.
            ControllerDrawing(
                family,
                lit = setOfNotNull(step?.icon.takeIf { !wizard.settling }),
                modifier = Modifier.width(551.dp),
                pulsing = true,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                val stick = step?.role?.isStick == true
                Row(
                    modifier = Modifier.height(76.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    Text(
                        when {
                            step == null -> "Saving"
                            wizard.settling && wizard.settlingSkip -> "Skipped"
                            wizard.settling -> "Got it"
                            stick -> "Push"
                            else -> "Press"
                        },
                        color = if (wizard.settling) Palette.custom else Palette.textPrimary,
                        fontSize = 52.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (step != null && !wizard.settling) ControlGlyph(step.icon, 76.dp, family)
                }
                Text(
                    when {
                        step == null -> "One moment."
                        wizard.settling -> "Let go of it."
                        stick -> "On your controller, push the stick ${step.stickWay()}. Skips in ${wizard.secondsLeft} s."
                        else -> "On your controller, press the button lit in orange. Skips in ${wizard.secondsLeft} s."
                    },
                    color = Palette.textSecondary,
                    fontSize = 22.sp,
                    lineHeight = 31.sp,
                    minLines = 2,
                )
                Box(Modifier.fillMaxWidth().height(10.dp).clip(CircleShape).background(Palette.surface)) {
                    val left = if (wizard.settling || step == null) 0f else (wizard.secondsLeft / 8f).coerceIn(0f, 1f)
                    Box(Modifier.fillMaxWidth(left).height(10.dp).clip(CircleShape).background(Palette.focus))
                }
                Text(
                    wizard.wizard.notice
                        ?: "No such button? Wait, or press one you already set. It saves by itself after the last one.",
                    color = if (wizard.wizard.notice != null) Palette.danger else Palette.textSecondary,
                    fontSize = 18.sp,
                    lineHeight = 25.sp,
                    minLines = 2,
                )
                AppButton("Cancel", onCancel, Modifier.padding(top = 8.dp).focusRequester(focus), quiet = true)
            }
        }
        FootNote("Games don't receive anything while this screen listens.")
    }
}

private fun WizardStep.stickWay(): String =
    if (role == GamepadRole.LEFTX || role == GamepadRole.RIGHTX) "right" else "down"

/**
 * The controller and nothing else, lit as the console receives each press. Every key is swallowed, so
 * testing B or the D-pad cannot leave or move anything; the way out is a chord nobody presses by
 * accident while trying buttons.
 */
@Composable
private fun TryItScreen(
    family: PadFamily,
    test: TestUiState,
    sticks: StateFlow<StickPositions?>,
    onLeave: () -> Unit,
) {
    val live = sticks.collectAsStateWithLifecycle()
    val blocker = test.blocker
    // B from the pad under test arrives as Back: it is a test press, unless there is nothing to test.
    BackHandler { if (blocker != null) onLeave() }
    LaunchedEffect(test.lit) {
        if (SlotIcon.LEFT_STICK_CLICK in test.lit && SlotIcon.RIGHT_STICK_CLICK in test.lit) onLeave()
    }
    val focus = remember { FocusRequester() }
    FocusScreen(key = blocker != null, anchor = { focus.requestFocus() }) {
        ScreenTitle("Try it")
        if (blocker != null) {
            Message("The controller can't be read", blocker) {
                AppButton("Close", onLeave, Modifier.focusRequester(focus))
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .focusRequester(focus)
                    .onPreviewKeyEvent { true }
                    .focusable()
                    // The way out for a controller whose sticks do not press in.
                    .pointerInput(Unit) { detectTapGestures { onLeave() } },
                contentAlignment = Alignment.Center,
            ) {
                ControllerDrawing(family, test.lit, Modifier.width(690.dp), light = Palette.accent, sticks = { live.value })
            }
            FootNote("Press both sticks in together to leave, or tap the screen.")
        }
    }
}
