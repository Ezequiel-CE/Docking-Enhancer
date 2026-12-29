package com.odininputmirror.ui.profile

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.odininputmirror.domain.model.ButtonNames
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.MappingSlot
import com.odininputmirror.domain.model.PadFamily
import com.odininputmirror.domain.model.SlotIcon
import com.odininputmirror.domain.profile.Arrival
import com.odininputmirror.domain.profile.ExtraUse
import com.odininputmirror.domain.profile.Remaps
import com.odininputmirror.domain.profile.RoleTarget
import com.odininputmirror.domain.profile.Shortcut
import com.odininputmirror.domain.profile.SideButton
import com.odininputmirror.domain.profile.StickPositions
import com.odininputmirror.domain.profile.WizardStep
import com.odininputmirror.domain.profile.describeChoice
import com.odininputmirror.ui.AppButton
import com.odininputmirror.ui.CardShape
import com.odininputmirror.ui.ControllerDrawing
import com.odininputmirror.ui.ExtraLook
import com.odininputmirror.ui.ExtraSpot
import com.odininputmirror.ui.FitGrid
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
    val onPickExtraRow: (Int) -> Unit,
    /** Null for nothing. */
    val onPickExtra: (ExtraUse?) -> Unit,
    val onCancelExtra: () -> Unit,
    /** Listen for the button given, or for any when null. */
    val onFindButton: (Int?) -> Unit,
    /** Take the one that was listened for off the list. */
    val onHideButton: () -> Unit,
    val onCancelFind: () -> Unit,
    val onClose: () -> Unit,
)

private sealed interface Step {
    data object Buttons : Step
    data object Presets : Step
    data object Extras : Step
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
    extras: ExtrasUiState,
    /** Something the user should know about this pad's mapping, or null. */
    note: String?,
    /** The user made changes of their own, which a reset would lose. */
    customized: Boolean,
    actions: ControllerSetupActions,
) {
    var step by remember { mutableStateOf<Step>(Step.Buttons) }
    var selected by remember { mutableStateOf(SlotIcon.A) }
    val bar = remember { ShoulderBar() }
    // Where the presets were left for the question, to come back to if the answer is no.
    var asked by remember { mutableStateOf<Remaps?>(null) }
    val picking = remap.picking
    val toButtons = { step = Step.Buttons }
    val now = step
    when {
        wizard.open -> MapAllScreen(family, wizard, actions.onCancelMapping)
        picking != null -> {
            val source = test.slots.firstOrNull { it.role == picking }?.icon ?: return
            PickScreen(
                family = family,
                name = padName(source, family),
                source = source,
                own = RoleTarget(picking),
                current = remap.remaps.targetOf(picking),
                slots = test.slots,
                choices = remap.choices,
                onPick = { (it as? RoleTarget)?.let(actions.onPick) },
                onCancel = actions.onCancelPick,
            )
        }
        extras.finding != null -> FindButtonScreen(family, test.slots, extras, extras.finding, actions)
        extras.picking != null -> PickScreen(
            family = family,
            name = extras.nameOf(extras.picking),
            source = null,
            own = null,
            current = extras.extras.targetOf(extras.picking),
            slots = test.slots,
            choices = remap.choices,
            sides = remap.sides,
            extras = extras,
            onPick = actions.onPickExtra,
            onCancel = actions.onCancelExtra,
        )
        now is Step.Extras -> ExtrasScreen(family, test.slots, extras, actions, toButtons)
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
            hasExtras = extras.available,
            note = note,
            selected = selected,
            bar = bar,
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
    hasExtras: Boolean,
    note: String?,
    selected: SlotIcon,
    bar: ShoulderBar,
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

    val options = listOfNotNull<Pair<String, () -> Unit>>(
        "Map all buttons" to actions.onMapAll,
        "Presets" to { onOpen(Step.Presets) },
        if (hasExtras) "Extra buttons" to { onOpen(Step.Extras) } else null,
        "Try it" to { onOpen(Step.TryIt) },
        "Reset" to onReset,
    )
    val optionFocus = remember(options.size) { options.map { FocusRequester() } }
    // The shoulders walk the bar from anywhere on the screen, and down goes back to the button of the
    // list it was left on, not to whichever is under the option.
    val keys = Modifier.onPreviewKeyEvent { event ->
        val forward = event.key == Key.ButtonR1
        when {
            forward || event.key == Key.ButtonL1 -> {
                if (event.type == KeyEventType.KeyDown) {
                    runCatching { optionFocus[bar.move(forward, options.size)].requestFocus() }
                }
                true
            }
            event.key == Key.DirectionDown && !onRow && rows.isNotEmpty() -> {
                if (event.type == KeyEventType.KeyDown) runCatching { rowFocus.requestFocus() }
                true
            }
            else -> false
        }
    }

    FocusScreen(key = rows.isEmpty(), anchor = { rowFocus.requestFocus() }, modifier = keys) {
        ScreenTitle("Mapping") {
            ControlGlyph(SlotIcon.LEFT_BUMPER, 36.dp, family)
            options.forEachIndexed { index, (name, does) ->
                AppButton(
                    name,
                    does,
                    modifier = Modifier.focusRequester(optionFocus[index]),
                    quiet = name == "Reset",
                    onFocus = {
                        onRow = false
                        bar.onOption(index)
                    },
                )
            }
            ControlGlyph(SlotIcon.RIGHT_BUMPER, 36.dp, family)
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
                                    bar.onList()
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

/** One thing a button can be made to do; [use] is null for nothing. */
private data class Choice(val use: ExtraUse?, val icon: SlotIcon? = null)

/** What one button should do, drawn as the buttons themselves. */
@Composable
private fun PickScreen(
    family: PadFamily,
    name: String,
    /** The button on the drawing; null for an extra one. */
    source: SlotIcon?,
    /** What it does untouched; null for nothing, which is then one of the choices. */
    own: RoleTarget?,
    current: ExtraUse?,
    slots: List<MappingSlot>,
    choices: List<RoleTarget>,
    onPick: (ExtraUse?) -> Unit,
    onCancel: () -> Unit,
    sides: List<SideButton> = emptyList(),
    /** For an extra button: where it is on the pad. */
    extras: ExtrasUiState? = null,
) {
    BackHandler(onBack = onCancel)
    val cards = remember(slots, choices, own, sides) {
        val controls = choices
            .mapNotNull { choice -> slots.iconFor(choice)?.let { Choice(choice, it) } }
            // The sticks' directions are too many to go with everything an extra button can do.
            .filter { extras == null || !it.icon!!.isStickDirection || it.use == current }
            .sortedBy { CHOICE_ORDER.indexOf(it.icon) }
        (if (own == null) listOf(Choice(null)) else emptyList()) + controls + sides.map { Choice(it) }
    }
    val anchored = if (current is Shortcut) Choice(current) else cards.firstOrNull { it.use == current } ?: cards.firstOrNull()
    var looking by remember { mutableStateOf(anchored) }
    val focus = remember { FocusRequester() }
    val columns = if (extras == null) 4 else 5

    FocusScreen(key = name, anchor = { focus.requestFocus() }) {
        ScreenTitle("What should $name do?") {
            AppButton("Cancel", onCancel, quiet = true)
        }
        Row(
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(52.dp),
        ) {
            Column(
                Modifier.width(if (extras == null) 500.dp else 442.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (extras == null) 22.dp else 16.dp),
            ) {
                ControllerDrawing(
                    family,
                    setOfNotNull(source ?: looking?.icon.takeIf { extras == null }),
                    Modifier.fillMaxWidth(),
                    extras = extras?.drawn(selected = extras.picking),
                )
                Outcome(looking, source, family)
                if (sides.isNotEmpty()) {
                    Text(
                        "L4 and R4 only work in apps that know them.",
                        color = Palette.textSecondary,
                        fontSize = 18.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                cards.chunked(columns).forEach { line ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        line.forEach { choice ->
                            ChoiceCard(
                                choice = choice,
                                own = own,
                                family = family,
                                chosen = choice.use == current && choice.use != own,
                                modifier = Modifier
                                    .weight(1f)
                                    .then(if (choice == anchored) Modifier.focusRequester(focus) else Modifier),
                                onFocus = { looking = choice },
                                onClick = { onPick(choice.use) },
                            )
                        }
                        repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                if (extras != null) {
                    Text(
                        "Shortcuts",
                        modifier = Modifier.padding(top = 4.dp),
                        color = Palette.textSecondary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Shortcut.entries.chunked(3).forEach { line ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            line.forEach { shortcut ->
                                ShortcutCard(
                                    shortcut = shortcut,
                                    chosen = shortcut == current,
                                    modifier = Modifier
                                        .weight(1f)
                                        .then(if (shortcut == current) Modifier.focusRequester(focus) else Modifier),
                                    onFocus = { looking = Choice(shortcut) },
                                    onClick = { onPick(shortcut) },
                                )
                            }
                        }
                    }
                }
            }
        }
        Hints(family, "Choose")
    }
}

/** What a press will do, in words, under the drawing. */
@Composable
private fun Outcome(looking: Choice?, source: SlotIcon?, family: PadFamily) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val use = looking?.use
        if (use is Shortcut) {
            Said("${if (use == Shortcut.CLOSE_APP) "Hold it" else "Press it"}: ${use.title}. Games receive nothing.")
            return@Row
        }
        Said("You press")
        if (source != null) ControlGlyph(source, 44.dp, family) else Said("it")
        Said(if (use == null) "and games receive nothing" else "and games receive")
        when {
            use is SideButton -> SideGlyph(use, 30.dp)
            looking?.icon != null -> ControlGlyph(looking.icon, 44.dp, family)
        }
    }
}

@Composable
private fun Said(text: String) = Text(text, color = Palette.textSecondary, fontSize = 22.sp)

@Composable
private fun ChoiceCard(
    choice: Choice,
    own: RoleTarget?,
    family: PadFamily,
    chosen: Boolean,
    modifier: Modifier,
    onFocus: () -> Unit,
    onClick: () -> Unit,
) {
    FocusBox(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.height(80.dp),
        background = Palette.surface,
        edge = if (chosen) BorderStroke(3.dp, Palette.custom) else BorderStroke(0.dp, Palette.surface),
        onFocus = onFocus,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            when {
                choice.use is SideButton -> SideGlyph(choice.use, 34.dp)
                choice.icon != null -> ControlGlyph(choice.icon, 38.dp, family)
            }
            Text(
                when {
                    choice.use == null -> "Nothing"
                    choice.use == own -> "Normal"
                    choice.use is SideButton -> choice.use.name
                    else -> padName(choice.icon ?: return@Column, family)
                },
                fontSize = 17.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun ShortcutCard(shortcut: Shortcut, chosen: Boolean, modifier: Modifier, onFocus: () -> Unit, onClick: () -> Unit) {
    FocusBox(
        onClick = onClick,
        shape = CardShape,
        modifier = modifier.height(50.dp),
        background = Palette.surface,
        edge = if (chosen) BorderStroke(3.dp, Palette.custom) else BorderStroke(0.dp, Palette.surface),
        onFocus = onFocus,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(shortcut.title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(shortcut.how, color = Palette.textSecondary, fontSize = 16.sp, maxLines = 1)
        }
    }
}

/** The buttons this pad has and others do not, what each does, and the way to add one that is missing. */
@Composable
private fun ExtrasScreen(
    family: PadFamily,
    slots: List<MappingSlot>,
    extras: ExtrasUiState,
    actions: ControllerSetupActions,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)
    val focus = remember { FocusRequester() }
    if (extras.rows.isEmpty()) {
        FocusScreen(key = Unit, anchor = { focus.requestFocus() }) {
            ScreenTitle("Extra buttons")
            Message(
                "None known on this controller",
                listOfNotNull(
                    "If it has one, find it by pressing it.",
                    LOST.takeIf { extras.lost },
                    TOUCHPAD_IS_MOUSE.takeIf { extras.hasTouchpad },
                ).joinToString("\n"),
            ) {
                AppButton("Find a button", { actions.onFindButton(null) }, Modifier.focusRequester(focus))
            }
            Hints(family, "Select")
        }
        return
    }
    // Hiding one leaves the selection on what took its place.
    var selected by remember { mutableStateOf<Int?>(extras.rows.first()) }
    LaunchedEffect(extras.rows) { if (selected != null && selected !in extras.rows) selected = extras.rows.first() }
    FocusScreen(key = extras.rows, anchor = { focus.requestFocus() }) {
        ScreenTitle("Extra buttons") {
            AppButton("Find a button", { actions.onFindButton(null) }, onFocus = { selected = null })
        }
        Row(
            modifier = Modifier.fillMaxWidth().weight(1f).padding(vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(56.dp),
        ) {
            ControllerDrawing(family, emptySet(), Modifier.width(551.dp), extras = extras.drawn(selected))
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                FitGrid(extras.rows, tallest = 80.dp, roomy = 52.dp, tight = 48.dp, modifier = Modifier.weight(1f, fill = false)) { code, shape, place ->
                    ExtraRow(
                        name = extras.nameOf(code),
                        use = extras.extras.targetOf(code),
                        confirmed = extras.isConfirmed(code),
                        slots = slots,
                        family = family,
                        narrow = shape.columns > 1,
                        modifier = place.height(shape.rowHeight)
                            .then(if (code == extras.rows.first()) Modifier.focusRequester(focus) else Modifier),
                        onFocus = { selected = code },
                        onClick = {
                            if (extras.isConfirmed(code)) actions.onPickExtraRow(code) else actions.onFindButton(code)
                        },
                    )
                }
                // Its place is kept while it has nothing to say, or the rows would move under the focus.
                extras.rows.filterNot(extras::isConfirmed).let { unsure ->
                    val asked = unsure.firstOrNull { it == selected }
                    (asked ?: unsure.firstOrNull())?.let {
                        SmallPrint(
                            "Select ${extras.nameOf(it)} and press it once, to check that this controller has it.",
                            if (asked == null) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier,
                        )
                    }
                }
                if (extras.lost) SmallPrint(LOST)
                if (extras.hasTouchpad) SmallPrint(TOUCHPAD_IS_MOUSE)
            }
        }
        Hints(family, "Select")
    }
}

@Composable
private fun SmallPrint(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, color = Palette.textSecondary, fontSize = 18.sp, lineHeight = 25.sp)

@Composable
private fun ExtraRow(
    name: String,
    use: ExtraUse?,
    confirmed: Boolean,
    slots: List<MappingSlot>,
    family: PadFamily,
    /** One of several columns. */
    narrow: Boolean,
    modifier: Modifier,
    onFocus: () -> Unit,
    onClick: () -> Unit,
) {
    FocusBox(
        onClick = onClick,
        shape = CardShape,
        modifier = modifier,
        background = Palette.surface,
        edge = if (use != null) BorderStroke(3.dp, Palette.custom) else BorderStroke(0.dp, Palette.surface),
        contentAlignment = Alignment.CenterStart,
        onFocus = onFocus,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = if (narrow) 14.dp else 24.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(name, Modifier.weight(1f), fontSize = if (narrow) 20.sp else 24.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            if (!confirmed) NotConfirmed(narrow)
            when (use) {
                null -> if (confirmed) {
                    Text("Nothing", color = Palette.textSecondary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                }
                is Shortcut -> Text(use.title, color = Palette.custom, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                else -> {
                    Text("to", color = Palette.custom, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    if (use is SideButton) SideGlyph(use, 34.dp)
                    (use as? RoleTarget)?.let(slots::iconFor)?.let { ControlGlyph(it, 40.dp, family) }
                }
            }
        }
    }
}

@Composable
private fun NotConfirmed(narrow: Boolean) {
    val edge = Palette.borderStrong
    Box(
        Modifier
            .height(36.dp)
            .drawBehind {
                drawRoundRect(
                    edge,
                    cornerRadius = CornerRadius(size.height / 2),
                    style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))),
                )
            }
            .padding(horizontal = if (narrow) 10.dp else 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text("Not confirmed", color = Palette.textSecondary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** The listed buttons the drawing has a place for, with [selected] lit. */
private fun ExtrasUiState.drawn(selected: Int?): Map<ExtraSpot, ExtraLook> = buildMap {
    // The selected one last: two codes can go by one name.
    (rows - setOfNotNull(selected) + listOfNotNull(selected)).forEach { code ->
        val spot = ExtraSpot.of(nameOf(code)) ?: return@forEach
        put(
            spot,
            when {
                code == selected -> ExtraLook.SELECTED
                extras.targetOf(code) != null -> ExtraLook.ASSIGNED
                else -> ExtraLook.IDLE
            },
        )
    }
}

/**
 * Press a button, and read what it is. The controller is being read rather than driving the app, so it
 * cannot reach Cancel: the search ends by itself, and by the answer it drives the app again.
 */
@Composable
private fun FindButtonScreen(
    family: PadFamily,
    slots: List<MappingSlot>,
    extras: ExtrasUiState,
    finding: Finding,
    actions: ControllerSetupActions,
) {
    BackHandler(onBack = actions.onCancelFind)
    val listening = finding is Finding.Listening
    val focus = remember { FocusRequester() }
    val asked = extras.checking?.let(extras::nameOf)
    val (title, detail) = when (finding) {
        is Finding.Listening ->
            if (asked != null) {
                "Press $asked" to "On your controller, once. Stops in ${finding.secondsLeft} s."
            } else {
                "Press the button" to "The one missing from the list, once. Stops in ${finding.secondsLeft} s."
            }
        is Finding.Arrived -> {
            val name = finding.what.nameOn(family, slots)
            "It arrives as $name" to
                "The controller itself copies $name, so it can't be changed here. " +
                "Another mode of the controller may send it on its own."
        }
        Finding.Nothing ->
            "Nothing arrived" to "This controller doesn't send that button in this mode, or doesn't have it. " +
                "Another mode of the controller may send it."
        Finding.NoMirror -> "The controller can't be read" to "The mirror isn't running. Dock with the controller connected."
    }
    FocusScreen(key = listening, anchor = { focus.requestFocus() }) {
        ScreenTitle(asked ?: "Find a button")
        Message(
            title,
            if (asked == null && extras.touchpadIsMouse) "$detail\n$TOUCHPAD_IS_MOUSE" else detail,
            progress = (finding as? Finding.Listening)?.let { it.leftMs.toFloat() / it.ofMs },
        ) {
            if (listening) {
                AppButton("Cancel", actions.onCancelFind, Modifier.focusRequester(focus), quiet = true)
            } else {
                AppButton("Try again", { actions.onFindButton(extras.checking) }, Modifier.focusRequester(focus))
                if (asked != null && finding !is Finding.NoMirror) {
                    AppButton("Hide it", actions.onHideButton, quiet = true)
                } else {
                    AppButton("Back", actions.onCancelFind, quiet = true)
                }
            }
        }
        if (listening) FootNote("Games don't receive anything while this screen listens.") else Hints(family, "Select")
    }
}

private const val LOST = "Some of this controller's extra buttons don't reach the console in this mode."
private const val TOUCHPAD_IS_MOUSE = "When Touchpad as mouse is on, a press clicks and this can't be changed."

private fun Arrival.nameOn(family: PadFamily, slots: List<MappingSlot>): String = when (this) {
    is Arrival.Copy -> slots.iconFor(of)?.let { padName(it, family) } ?: describeChoice(of)
    is Arrival.Extra -> ButtonNames.label(code)
    is Arrival.Other -> name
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
private fun ColumnScope.Message(
    title: String,
    detail: String,
    /** How much is left, from 1 down to 0; null for no bar. */
    progress: Float? = null,
    buttons: @Composable () -> Unit,
) {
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
        if (progress != null) {
            val shown by animateFloatAsState(progress, tween(120, easing = LinearEasing), label = "time left")
            Box(Modifier.width(420.dp).height(8.dp).clip(CircleShape).background(Palette.surface)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(shown).background(Palette.accent, CircleShape))
            }
        }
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
