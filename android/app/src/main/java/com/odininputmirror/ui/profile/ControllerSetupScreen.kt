package com.odininputmirror.ui.profile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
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
private enum class Panel { CONTROL, PRESETS, PROFILE }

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
    var panel by remember { mutableStateOf(Panel.CONTROL) }
    var selected by remember { mutableStateOf(SlotIcon.A) }
    val padFocus = remember { FocusRequester() }
    val panelFocus = remember { FocusRequester() }

    val mapping = wizard.open
    val picking = remap.picking
    BackHandler {
        when {
            mapping -> actions.onCancelMapping()
            picking != null -> actions.onCancelPick()
            panel != Panel.CONTROL -> panel = Panel.CONTROL
            // Nothing else: while the pad is live its own B arrives here as Back, and testing B must
            // not close the screen. Close is one press up.
        }
    }

    val panelMode = when {
        mapping -> "map:${wizard.single}:${wizard.blocker != null}"
        picking != null -> "pick:$picking"
        panel != Panel.CONTROL -> panel.name
        else -> null
    }
    AnchorFocus(panelFocus, panelMode, enabled = panelMode != null)
    AnchorFocus(padFocus, test.slots.size, enabled = panelMode == null && test.slots.isNotEmpty())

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
                            onFocus = { selected = it },
                            firstFocus = padFocus,
                        )
                    }
                }
                Spacer(Modifier.width(24.dp))
                Column(
                    modifier = Modifier
                        .weight(0.37f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(18.dp))
                        .background(Palette.surface)
                        .padding(20.dp),
                ) {
                    when {
                        mapping -> MappingPanel(wizard, test.slots, actions, panelFocus)
                        picking != null -> ChoicePanel(picking, remap, actions, panelFocus)
                        panel == Panel.PRESETS -> PresetsPanel(actions, panelFocus) { panel = Panel.CONTROL }
                        panel == Panel.PROFILE -> ProfilePanel(test.message, actions, panelFocus) { panel = Panel.CONTROL }
                        else -> ControlPanel(test, remap, selected, actions)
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
                    ProfileButton("Map all controls", Palette.accentSoft, actions.onMapAll)
                    ProfileButton("Presets", Palette.surface, { panel = Panel.PRESETS })
                    ProfileButton("Profile", Palette.surface, { panel = Panel.PROFILE })
                }
            }
        }
    }
}

/** The selected control: what it acts as, and the two ways to change it. */
@Composable
private fun ColumnScope.ControlPanel(
    test: TestUiState,
    remap: RemapUiState,
    selected: SlotIcon,
    actions: ControllerSetupActions,
) {
    val slot: MappingSlot? = test.slots.firstOrNull { it.icon == selected }
    if (slot == null) {
        PanelNote(test.blocker ?: "Choose a control on the pad.")
        return
    }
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
        if (!role.isStick && remap.rows.contains(role)) {
            ProfileButton("Change what it does", Palette.screen, { actions.onPickRow(role) }, Modifier.fillMaxWidth())
        }
        if (test.blocker == null) {
            ProfileButton("Map this control", Palette.screen, { actions.onMapOne(role) }, Modifier.fillMaxWidth())
        }
        if (remapped) {
            ProfileButton("Make it act as itself", Palette.screen, { actions.onClearRemap(role) }, Modifier.fillMaxWidth())
        }
    }
    if (role.isStick) {
        Spacer(Modifier.height(10.dp))
        Text("Sticks swap places with a preset.", color = Palette.textMuted, fontSize = 13.sp)
    }
    Spacer(Modifier.weight(1f))
    PanelNote(
        test.blocker ?: test.message
            ?: "Press anything on your controller: it lights up as the console receives it. Move over a control to change it.",
    )
}

/** Mapping in progress: the control to press, and how to move through the list. */
@Composable
private fun ColumnScope.MappingPanel(
    wizard: WizardUiState,
    slots: List<MappingSlot>,
    actions: ControllerSetupActions,
    focus: FocusRequester,
) {
    val blocker = wizard.blocker
    val step = wizard.current
    if (blocker != null) {
        PanelNote(blocker)
        Spacer(Modifier.weight(1f))
        ProfileButton("Close", Palette.screen, actions.onCancelMapping, Modifier.fillMaxWidth().anchoredBy(focus))
        return
    }
    if (step == null) {
        PanelNote("Saving…")
        return
    }
    val label = slots.firstOrNull { it.icon == step.icon }?.label ?: roleLabel(step.role)
    Text(
        if (wizard.single) "Map $label" else "Map all controls",
        color = Palette.textPrimary,
        fontSize = 18.sp,
        fontWeight = FontWeight.SemiBold,
    )
    if (!wizard.single) {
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
            wizard.single -> "The first press is saved."
            step.role in wizard.wizard.captured -> "Set. Press another control to change it, or skip to keep it."
            else -> "Not set yet."
        },
        color = Palette.textMuted,
        fontSize = 13.sp,
    )
    wizard.wizard.notice?.let {
        Spacer(Modifier.height(8.dp))
        Text(it, color = Palette.danger, fontSize = 14.sp)
    }
    Spacer(Modifier.weight(1f))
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
private fun ColumnScope.ChoicePanel(
    role: GamepadRole,
    remap: RemapUiState,
    actions: ControllerSetupActions,
    focus: FocusRequester,
) {
    Text("${roleLabel(role)} acts as", color = Palette.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(12.dp))
    Column(
        modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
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
private fun ColumnScope.PresetsPanel(actions: ControllerSetupActions, focus: FocusRequester, onDone: () -> Unit) {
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
    Spacer(Modifier.weight(1f))
    ProfileButton("Back", Palette.screen, onDone, Modifier.fillMaxWidth())
}

@Composable
private fun ColumnScope.ProfilePanel(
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
    Spacer(Modifier.weight(1f))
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
