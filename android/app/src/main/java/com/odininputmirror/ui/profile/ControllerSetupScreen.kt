package com.odininputmirror.ui.profile

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.MappingSlot
import com.odininputmirror.domain.model.SlotIcon
import com.odininputmirror.domain.profile.Remaps
import com.odininputmirror.domain.profile.RoleTarget
import com.odininputmirror.domain.profile.describeChoice
import com.odininputmirror.domain.profile.roleLabel
import com.odininputmirror.ui.theme.Palette

/** What the side panel is showing when no mapping and no choice list owns it. */
private enum class Panel { CONTROLS, ACTIONS, PRESETS, PROFILE }

/** Everything the setup screen can ask for. */
class ControllerSetupActions(
    val onMapAll: () -> Unit,
    val onMapOne: (GamepadRole) -> Unit,
    val onSkip: () -> Unit,
    val onBack: () -> Unit,
    val onFinishMapping: () -> Unit,
    val onCancelMapping: () -> Unit,
    val onPickRow: (GamepadRole) -> Unit,
    val onPick: (RoleTarget) -> Unit,
    val onCancelPick: () -> Unit,
    val onClearRemap: (GamepadRole) -> Unit,
    val onPreset: (Remaps) -> Unit,
    val onResetRemaps: () -> Unit,
    val onCopy: () -> Unit,
    val onPaste: () -> Unit,
    val onForget: () -> Unit,
    val onClose: () -> Unit,
)

/**
 * One place for everything about the external controller: the pad drawn live (what the console
 * receives lights up), and beside it a panel for whichever control is selected — what it acts as,
 * change that, or map it — plus guided mapping of every control, presets, and the profile itself.
 *
 * Mapping runs on this same screen: the drawn pad points at the control to press, so the user never
 * loses sight of the pad they are setting up.
 */
@Composable
fun ControllerSetupScreen(
    test: TestUiState,
    wizard: WizardUiState,
    remap: RemapUiState,
    profileStatus: String?,
    actions: ControllerSetupActions,
) {
    var panel by remember { mutableStateOf(Panel.CONTROLS) }
    var selected by remember { mutableStateOf(SlotIcon.A) }
    val panelFocus = remember { FocusRequester() }

    val mapping = wizard.open
    val picking = remap.picking
    BackHandler {
        when {
            mapping -> actions.onCancelMapping()
            picking != null -> actions.onCancelPick()
            panel == Panel.ACTIONS -> panel = Panel.CONTROLS
            panel != Panel.CONTROLS -> panel = Panel.CONTROLS
            // Nothing else: while the pad is live its own B arrives here as Back, and testing B must
            // not close the screen. Close is one press up.
        }
    }

    // Every mode of the panel puts the D-pad on its first entry; the list comes back to the control
    // that was open, so backing out of its actions does not lose the user's place.
    val panelMode = when {
        mapping -> "map:${wizard.single}:${wizard.blocker != null}"
        picking != null -> "pick:$picking"
        else -> panel.name
    }
    AnchorFocus(panelFocus, panelMode to test.slots.size, enabled = test.slots.isNotEmpty() || mapping)

    val step = wizard.current
    val promptIcons: Set<SlotIcon> = if (mapping && step != null) {
        test.slots.filter { it.role == step.role }.map { it.icon }.toSet()
    } else {
        emptySet()
    }
    val capturedIcons: Set<SlotIcon> = if (mapping) {
        test.slots.filter { it.role in wizard.wizard.captured }.map { it.icon }.toSet()
    } else {
        emptySet()
    }
    val remappedIcons = test.slots.filter { remap.remaps.targetOf(it.role) != RoleTarget(it.role) }.map { it.icon }.toSet()

    Box(modifier = Modifier.fillMaxSize().background(Palette.screen)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 28.dp, vertical = 18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        test.controllerName,
                        color = Palette.textPrimary,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (profileStatus != null) {
                        Text(profileStatus, color = Palette.textMuted, fontSize = 13.sp, maxLines = 2)
                    }
                }
                if (!mapping) ProfileButton("Close", Palette.surface, actions.onClose)
            }
            Spacer(Modifier.height(12.dp))

            Row(modifier = Modifier.fillMaxWidth().weight(1f)) {
                Box(
                    modifier = Modifier.weight(0.63f).fillMaxHeight(),
                    contentAlignment = Alignment.Center,
                ) {
                    if (test.slots.isEmpty()) {
                        Text(test.blocker ?: "Reading the controller…", color = Palette.textSecondary, fontSize = 15.sp)
                    } else {
                        PadDiagram(
                            icons = test.slots.map { it.icon },
                            stateOf = { icon ->
                                when {
                                    icon in promptIcons -> SpotState.PROMPT
                                    mapping -> SpotState.DIMMED
                                    icon in test.lit -> SpotState.LIT
                                    else -> SpotState.IDLE
                                }
                            },
                            marked = if (mapping) capturedIcons else remappedIcons,
                            selected = if (mapping || panel == Panel.PRESETS || panel == Panel.PROFILE) null else selected,
                        )
                    }
                }
                Spacer(Modifier.width(24.dp))
                // Scrolls rather than cuts: the handheld's screen is short, and a button pushed below
                // the edge is a button the user never finds.
                Column(
                    modifier = Modifier
                        .weight(0.37f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(18.dp))
                        .background(Palette.surface)
                        .verticalScroll(rememberScrollState())
                        .padding(20.dp),
                ) {
                    when {
                        mapping -> MappingPanel(wizard, test.slots, actions, panelFocus)
                        picking != null -> ChoicePanel(picking, remap, actions, panelFocus)
                        panel == Panel.PRESETS -> PresetsPanel(actions, panelFocus) { panel = Panel.CONTROLS }
                        panel == Panel.PROFILE -> ProfilePanel(test.message, actions, panelFocus) { panel = Panel.CONTROLS }
                        panel == Panel.ACTIONS -> ActionsPanel(test, remap, selected, actions, panelFocus) { panel = Panel.CONTROLS }
                        else -> ControlList(test, remap, selected, panelFocus, onSelect = { selected = it }) {
                            selected = it
                            panel = Panel.ACTIONS
                        }
                    }
                }
            }

            if (!mapping) {
                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ProfileButton("Map all buttons", Palette.surface, actions.onMapAll)
                    ProfileButton("Presets", Palette.surface, { panel = Panel.PRESETS })
                    ProfileButton("Profile", Palette.surface, { panel = Panel.PROFILE })
                }
            }
        }
    }
}

/**
 * Every control, as a list the D-pad walks top to bottom. The drawn pad rings whichever row has
 * focus, so moving through the list shows where each control is.
 */
@Composable
private fun ControlList(
    test: TestUiState,
    remap: RemapUiState,
    selected: SlotIcon,
    focus: FocusRequester,
    onSelect: (SlotIcon) -> Unit,
    onOpen: (SlotIcon) -> Unit,
) {
    if (test.slots.isEmpty()) {
        PanelNote(test.blocker ?: "Reading the controller…")
        return
    }
    PanelNote(
        test.blocker ?: test.message
            ?: "Press anything on your controller to see it light up. Pick a control below to change it.",
    )
    Spacer(Modifier.height(12.dp))
    val anchor = if (test.slots.any { it.icon == selected }) selected else test.slots.first().icon
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        test.slots.forEach { slot ->
            val target = remap.remaps.targetOf(slot.role)
            val remapped = target != RoleTarget(slot.role)
            ControlRow(
                slot = slot,
                detail = if (remapped) "Acts as ${describeChoice(target)}" else null,
                onFocus = { onSelect(slot.icon) },
                onClick = { onOpen(slot.icon) },
                modifier = if (slot.icon == anchor) Modifier.anchoredBy(focus) else Modifier,
            )
        }
    }
}

@Composable
private fun ControlRow(
    slot: MappingSlot,
    detail: String?,
    onFocus: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    LaunchedEffect(focused) { if (focused) onFocus() }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) Palette.focusBg else Color.Transparent)
            .border(
                width = if (focused) 2.dp else 0.dp,
                color = if (focused) Palette.focus else Color.Transparent,
                shape = RoundedCornerShape(10.dp),
            )
            .clickable(interactionSource = interaction, indication = null) { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ControlGlyph(slot.icon, size = 30.dp, fontSize = 24.sp)
        Spacer(Modifier.width(12.dp))
        Text(slot.label, color = Palette.textPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f))
        if (detail != null) {
            Text(detail, color = Palette.custom, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** One control, opened: what it acts as, and the ways to change it. */
@Composable
private fun ActionsPanel(
    test: TestUiState,
    remap: RemapUiState,
    selected: SlotIcon,
    actions: ControllerSetupActions,
    focus: FocusRequester,
    onDone: () -> Unit,
) {
    val slot = test.slots.firstOrNull { it.icon == selected } ?: return
    val role = slot.role
    val target = remap.remaps.targetOf(role)
    val remapped = target != RoleTarget(role)

    Row(verticalAlignment = Alignment.CenterVertically) {
        ControlGlyph(slot.icon, size = 56.dp, fontSize = 46.sp)
        Spacer(Modifier.width(14.dp))
        Column {
            Text(slot.label, color = Palette.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text(
                if (remapped) "Acts as ${describeChoice(target)}" else "Acts as itself",
                color = if (remapped) Palette.custom else Palette.textMuted,
                fontSize = 14.sp,
            )
        }
    }
    Spacer(Modifier.height(18.dp))
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        var first = true
        fun firstOne(): Modifier = if (first) { first = false; Modifier.anchoredBy(focus) } else Modifier
        if (!role.isStick && remap.rows.contains(role)) {
            ProfileButton("Change what it does", Palette.screen, { actions.onPickRow(role) }, firstOne().fillMaxWidth())
        }
        if (test.blocker == null) {
            ProfileButton("Map this control", Palette.screen, { actions.onMapOne(role) }, firstOne().fillMaxWidth())
        }
        if (remapped) {
            ProfileButton("Make it act as itself", Palette.screen, { actions.onClearRemap(role) }, firstOne().fillMaxWidth())
        }
        ProfileButton("Back", Palette.screen, onDone, firstOne().fillMaxWidth())
    }
    if (role.isStick) {
        Spacer(Modifier.height(10.dp))
        Text("Sticks swap places with a preset.", color = Palette.textMuted, fontSize = 13.sp)
    }
    test.message?.let {
        Spacer(Modifier.height(12.dp))
        PanelNote(it)
    }
}

/** Mapping in progress: the control to press, and how to move through the list. */
@Composable
private fun MappingPanel(
    wizard: WizardUiState,
    slots: List<MappingSlot>,
    actions: ControllerSetupActions,
    focus: FocusRequester,
) {
    val blocker = wizard.blocker
    val step = wizard.current
    if (blocker != null) {
        PanelNote(blocker)
        Spacer(Modifier.height(18.dp))
        ProfileButton("Close", Palette.screen, actions.onCancelMapping, Modifier.fillMaxWidth().anchoredBy(focus))
        return
    }
    if (step == null) {
        PanelNote("Saving…")
        return
    }
    val label = slots.firstOrNull { it.icon == step.icon }?.label ?: roleLabel(step.role)
    Text(
        if (wizard.single) "Map $label" else "Map all buttons",
        color = Palette.textPrimary,
        fontSize = 18.sp,
        fontWeight = FontWeight.SemiBold,
    )
    if (!wizard.single) {
        Spacer(Modifier.height(4.dp))
        Text(
            "Press each button as it is asked for. Anything left alone keeps working as now.",
            color = Palette.textMuted,
            fontSize = 13.sp,
        )
        Spacer(Modifier.height(8.dp))
        Text("${wizard.wizard.index + 1} of ${wizard.steps.size}", color = Palette.textMuted, fontSize = 13.sp)
        Spacer(Modifier.height(6.dp))
        LinearProgressIndicator(
            progress = { wizard.wizard.index.toFloat() / wizard.steps.size.coerceAtLeast(1) },
            modifier = Modifier.fillMaxWidth(),
            color = Palette.accent,
            trackColor = Palette.screen,
        )
    }
    Spacer(Modifier.height(18.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        ControlGlyph(step.icon, size = 56.dp, fontSize = 46.sp)
        Spacer(Modifier.width(14.dp))
        Text("${step.prompt} on your controller", color = Palette.textPrimary, fontSize = 17.sp)
    }
    Spacer(Modifier.height(8.dp))
    Text(
        when {
            wizard.single -> "The first press is saved. Stops in ${wizard.secondsLeft} s if nothing is pressed."
            step.role in wizard.wizard.captured ->
                "Set. Press another control to change it. Moves on in ${wizard.secondsLeft} s and keeps it."
            else -> "Not set yet. Moves on in ${wizard.secondsLeft} s if nothing is pressed."
        },
        color = Palette.textMuted,
        fontSize = 13.sp,
    )
    wizard.wizard.notice?.let {
        Spacer(Modifier.height(8.dp))
        Text(it, color = Palette.danger, fontSize = 14.sp)
    }
    Spacer(Modifier.height(18.dp))
    // These answer to the handheld's own pad: the external one is busy answering the prompt.
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (wizard.single) {
            ProfileButton("Cancel", Palette.dangerSoft, actions.onCancelMapping, Modifier.fillMaxWidth().anchoredBy(focus))
        } else {
            ProfileButton("Skip", Palette.screen, actions.onSkip, Modifier.fillMaxWidth().anchoredBy(focus))
            ProfileButton("Back", Palette.screen, actions.onBack, Modifier.fillMaxWidth())
            ProfileButton("Save and finish", Palette.accentSoft, actions.onFinishMapping, Modifier.fillMaxWidth())
            ProfileButton("Cancel", Palette.dangerSoft, actions.onCancelMapping, Modifier.fillMaxWidth())
        }
    }
}

/** What a control can act as. */
@Composable
private fun ChoicePanel(
    role: GamepadRole,
    remap: RemapUiState,
    actions: ControllerSetupActions,
    focus: FocusRequester,
) {
    Text("${roleLabel(role)} acts as", color = Palette.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(12.dp))
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val current = remap.remaps.targetOf(role)
        remap.choices.forEachIndexed { index, choice ->
            ProfileButton(
                describeChoice(choice),
                if (choice == current) Palette.accentSoft else Palette.screen,
                { actions.onPick(choice) },
                (if (index == 0) Modifier.anchoredBy(focus) else Modifier).fillMaxWidth(),
            )
        }
    }
    Spacer(Modifier.height(10.dp))
    ProfileButton("Cancel", Palette.screen, actions.onCancelPick, Modifier.fillMaxWidth())
}

@Composable
private fun PresetsPanel(actions: ControllerSetupActions, focus: FocusRequester, onDone: () -> Unit) {
    Text("Presets", color = Palette.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(4.dp))
    Text("Each one replaces your remaps.", color = Palette.textMuted, fontSize = 13.sp)
    Spacer(Modifier.height(14.dp))
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ProfileButton(
            "Swap A/B and X/Y",
            Palette.screen,
            { actions.onPreset(Remaps.swapFaceButtons()); onDone() },
            Modifier.fillMaxWidth().anchoredBy(focus),
        )
        ProfileButton(
            "D-pad as left stick",
            Palette.screen,
            { actions.onPreset(Remaps.dpadAsLeftStick()); onDone() },
            Modifier.fillMaxWidth(),
        )
        ProfileButton("Clear all remaps", Palette.dangerSoft, { actions.onResetRemaps(); onDone() }, Modifier.fillMaxWidth())
    }
    Spacer(Modifier.height(18.dp))
    ProfileButton("Back", Palette.screen, onDone, Modifier.fillMaxWidth())
}

@Composable
private fun ProfilePanel(
    message: String?,
    actions: ControllerSetupActions,
    focus: FocusRequester,
    onDone: () -> Unit,
) {
    Text("Profile", color = Palette.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(4.dp))
    Text(
        "Share it as a GameControllerDB line, use one someone shared, or go back to the database's.",
        color = Palette.textMuted,
        fontSize = 13.sp,
    )
    Spacer(Modifier.height(14.dp))
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ProfileButton("Copy profile", Palette.screen, actions.onCopy, Modifier.fillMaxWidth().anchoredBy(focus))
        ProfileButton("Paste profile", Palette.screen, actions.onPaste, Modifier.fillMaxWidth())
        ProfileButton("Forget my profile", Palette.dangerSoft, actions.onForget, Modifier.fillMaxWidth())
    }
    Spacer(Modifier.height(18.dp))
    message?.let {
        PanelNote(it)
        Spacer(Modifier.height(10.dp))
    }
    ProfileButton("Back", Palette.screen, onDone, Modifier.fillMaxWidth())
}

@Composable
private fun PanelNote(text: String) {
    Text(text, color = Palette.textSecondary, fontSize = 13.sp, lineHeight = 18.sp)
}
