package com.odininputmirror.ui.profile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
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
import com.odininputmirror.ui.SavedProfilesUi
import com.odininputmirror.ui.theme.Palette

/** What the side panel is showing when no mapping and no choice list owns it. */
private enum class Panel { CONTROLS, ACTIONS, PRESETS, PROFILE, NAMING }

/** Everything the setup screen can ask for. */
class ControllerSetupActions(
    val onMapAll: () -> Unit,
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
    val onUseProfile: (String?) -> Unit,
    val onSaveProfileAs: (String) -> Unit,
    val onDeleteProfile: (String) -> Unit,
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
    profiles: SavedProfilesUi,
    profileStatus: String?,
    actions: ControllerSetupActions,
) {
    var panel by remember { mutableStateOf(Panel.CONTROLS) }
    var selected by remember { mutableStateOf(SlotIcon.A) }
    var testing by remember { mutableStateOf(false) }
    val panelFocus = remember { FocusRequester() }

    if (testing) {
        PadTestView(test, onLeave = { testing = false })
        return
    }

    val mapping = wizard.open
    val picking = remap.picking
    BackHandler {
        when {
            mapping -> actions.onCancelMapping()
            picking != null -> actions.onCancelPick()
            panel == Panel.ACTIONS -> panel = Panel.CONTROLS
            panel == Panel.NAMING -> panel = Panel.PROFILE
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
    AnchorFocus(panelFocus, Triple(panelMode, test.slots.size, testing), enabled = test.slots.isNotEmpty() || mapping)

    val step = wizard.current
    // While the last press settles the next control is not listened for yet, so it is not offered.
    val promptIcons: Set<SlotIcon> = if (mapping && step != null && !wizard.settling) {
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
                        fontSize = 20.sp,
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
                    modifier = Modifier.weight(0.58f).fillMaxHeight(),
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
                                    else -> SpotState.IDLE
                                }
                            },
                            marked = if (mapping) capturedIcons else remappedIcons,
                            selected = if (mapping || panel == Panel.PRESETS || panel == Panel.PROFILE || panel == Panel.NAMING) null else selected,
                        )
                    }
                }
                Spacer(Modifier.width(24.dp))
                // Scrolls rather than cuts: the handheld's screen is short, and a button pushed below
                // the edge is a button the user never finds. The card hugs its content instead of
                // stretching to full height and leaving empty space under short panels; it still
                // scrolls when taller.
                Box(
                    modifier = Modifier.weight(0.42f).fillMaxHeight(),
                    contentAlignment = Alignment.TopStart,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .wrapContentHeight()
                            .clip(RoundedCornerShape(18.dp))
                            .background(Palette.surface)
                            .verticalScroll(rememberScrollState())
                            .padding(20.dp),
                    ) {
                        when {
                            mapping -> MappingPanel(wizard, test.slots, actions, panelFocus)
                            picking != null -> ChoicePanel(picking, remap, test.slots, actions, panelFocus)
                            panel == Panel.PRESETS -> PresetsPanel(actions, panelFocus) { panel = Panel.CONTROLS }
                            panel == Panel.PROFILE -> ProfilePanel(
                                profiles,
                                test.message,
                                actions,
                                panelFocus,
                                onSaveNew = { panel = Panel.NAMING },
                            ) { panel = Panel.CONTROLS }
                            panel == Panel.NAMING -> NamingPanel(profiles, panelFocus, onPick = { name ->
                                actions.onSaveProfileAs(name)
                                panel = Panel.PROFILE
                            }) { panel = Panel.PROFILE }
                            panel == Panel.ACTIONS -> ActionsPanel(test, remap, selected, actions, panelFocus) { panel = Panel.CONTROLS }
                            else -> ControlList(test, remap, selected, panelFocus, onSelect = { selected = it }) {
                                selected = it
                                panel = Panel.ACTIONS
                            }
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
                    ProfileButton("Test", Palette.surface, { testing = true })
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
            ?: "Pick a control to change it. Use Test to try the controller.",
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

/** A button for [ButtonGrid]. */
private class GridButton(val text: String, val fill: Color, val onClick: () -> Unit)

/**
 * Panel actions two to a row. Stacked one per line they ran off the bottom of the handheld's short
 * screen; side by side every panel fits without scrolling.
 */
@Composable
private fun ButtonGrid(buttons: List<GridButton>, focus: FocusRequester) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        buttons.chunked(2).forEachIndexed { row, pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEachIndexed { column, button ->
                    val first = row == 0 && column == 0
                    ProfileButton(
                        button.text,
                        button.fill,
                        button.onClick,
                        (if (first) Modifier.anchoredBy(focus) else Modifier).weight(1f),
                    )
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun PanelTitle(text: String) {
    Text(text, color = Palette.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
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
        ControlGlyph(slot.icon, size = 48.dp, fontSize = 40.sp)
        Spacer(Modifier.width(12.dp))
        Column {
            PanelTitle(slot.label)
            Text(
                if (remapped) "Acts as ${describeChoice(target)}" else "Acts as itself",
                color = if (remapped) Palette.custom else Palette.textMuted,
                fontSize = 14.sp,
            )
        }
    }
    Spacer(Modifier.height(16.dp))
    ButtonGrid(
        buttons = buildList {
            if (!role.isStick && remap.rows.contains(role)) add(GridButton("Change", Palette.screen) { actions.onPickRow(role) })
            if (remapped) add(GridButton("Reset", Palette.screen) { actions.onClearRemap(role) })
            add(GridButton("Back", Palette.screen, onDone))
        },
        focus = focus,
    )
    if (role.isStick) {
        Spacer(Modifier.height(10.dp))
        PanelNote("Sticks swap with a preset.")
    }
    test.message?.let {
        Spacer(Modifier.height(10.dp))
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
        Spacer(Modifier.height(16.dp))
        ButtonGrid(listOf(GridButton("Close", Palette.screen, actions.onCancelMapping)), focus)
        return
    }
    if (step == null) {
        PanelNote("Saving…")
        return
    }
    val label = slots.firstOrNull { it.icon == step.icon }?.label ?: roleLabel(step.role)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { PanelTitle(if (wizard.single) "Map $label" else "Map all buttons") }
        if (!wizard.single) {
            Text("${wizard.wizard.index + 1} / ${wizard.steps.size}", color = Palette.textMuted, fontSize = 13.sp)
        }
    }
    if (!wizard.single) {
        Spacer(Modifier.height(8.dp))
        // A plain bar: Material's version draws a stop dot at the far end that read as a second marker.
        val progress = (wizard.wizard.index.toFloat() / wizard.steps.size.coerceAtLeast(1)).coerceIn(0f, 1f)
        Box(
            Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Palette.screen),
        ) {
            Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(Palette.accent))
        }
    }
    Spacer(Modifier.height(16.dp))
    // While the last press settles, the whole row says so and nothing of the next control shows:
    // showing it read as "let go of THAT one", the control not yet mapped.
    if (wizard.settling) {
        Row(modifier = Modifier.height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier.size(56.dp).clip(RoundedCornerShape(50)).background(Palette.customSoft),
                contentAlignment = Alignment.Center,
            ) {
                Text("✓", color = Palette.custom, fontSize = 30.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(14.dp))
            Text(
                if (wizard.settlingSkip) "Skipped. Let go…" else "Got it. Let go…",
                color = Palette.custom,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ControlGlyph(step.icon, size = 56.dp, fontSize = 46.sp)
            Spacer(Modifier.width(14.dp))
            Column {
                Text(step.prompt, color = Palette.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    when {
                        step.role in wizard.wizard.captured -> "Set. Next in ${wizard.secondsLeft} s"
                        wizard.single -> "Stops in ${wizard.secondsLeft} s"
                        else -> "Skips in ${wizard.secondsLeft} s"
                    },
                    color = Palette.textMuted,
                    fontSize = 13.sp,
                )
            }
        }
    }
    wizard.wizard.notice?.let {
        Spacer(Modifier.height(8.dp))
        Text(it, color = Palette.danger, fontSize = 13.sp, maxLines = 2)
    }
    Spacer(Modifier.height(16.dp))
    if (wizard.single) {
        ButtonGrid(listOf(GridButton("Cancel", Palette.dangerSoft, actions.onCancelMapping)), focus)
    } else {
        // No buttons here: while mapping, every press on the controller is an answer, so it could
        // never reach one. The controller drives it instead, and it saves on its own at the end.
        Text(
            "To skip, press a button you already set, or wait. Saves by itself after the last one.",
            color = Palette.textMuted,
            fontSize = 13.sp,
            lineHeight = 17.sp,
        )
    }
}

/**
 * What a control can act as, drawn as the controls themselves: as words, twenty-odd choices took
 * several screens; as glyphs they fit in a few rows.
 */
@Composable
private fun ChoicePanel(
    role: GamepadRole,
    remap: RemapUiState,
    slots: List<MappingSlot>,
    actions: ControllerSetupActions,
    focus: FocusRequester,
) {
    val current = remap.remaps.targetOf(role)
    // Cancel sits beside the title: below the grid it fell off the bottom of the screen.
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            PanelTitle("${roleLabel(role)} acts as")
            Text(describeChoice(current), color = Palette.custom, fontSize = 13.sp, maxLines = 1)
        }
        ProfileButton("Cancel", Palette.screen, actions.onCancelPick)
    }
    Spacer(Modifier.height(10.dp))
    val choices = remap.choices.mapNotNull { choice ->
        val icon = slots.firstOrNull {
            it.role == choice.role && (choice.direction == 0 || it.roleDirection == choice.direction)
        }?.icon
        icon?.let { choice to it }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        choices.chunked(6).forEachIndexed { row, line ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                line.forEachIndexed { column, (choice, icon) ->
                    ChoiceChip(
                        icon = icon,
                        chosen = choice == current,
                        onClick = { actions.onPick(choice) },
                        modifier = (if (row == 0 && column == 0) Modifier.anchoredBy(focus) else Modifier).weight(1f),
                    )
                }
                repeat(6 - line.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun ChoiceChip(icon: SlotIcon, chosen: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Box(
        modifier = modifier
            .height(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(
                when {
                    focused -> Palette.focusBg
                    chosen -> Palette.customSoft
                    else -> Palette.screen
                },
            )
            .border(
                width = if (focused || chosen) 2.dp else 1.dp,
                color = when {
                    focused -> Palette.focus
                    chosen -> Palette.custom
                    else -> Palette.border
                },
                shape = RoundedCornerShape(10.dp),
            )
            .clickable(interactionSource = interaction, indication = null) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        ControlGlyph(icon, size = 32.dp, fontSize = 26.sp)
    }
}

@Composable
private fun PresetsPanel(actions: ControllerSetupActions, focus: FocusRequester, onDone: () -> Unit) {
    PanelTitle("Presets")
    Spacer(Modifier.height(4.dp))
    PanelNote("Each one replaces your remaps.")
    Spacer(Modifier.height(14.dp))
    ButtonGrid(
        buttons = listOf(
            GridButton("Swap A/B, X/Y", Palette.screen) { actions.onPreset(Remaps.swapFaceButtons()); onDone() },
            GridButton("D-pad as stick", Palette.screen) { actions.onPreset(Remaps.dpadAsLeftStick()); onDone() },
            GridButton("Clear all", Palette.dangerSoft) { actions.onResetRemaps(); onDone() },
            GridButton("Back", Palette.screen, onDone),
        ),
        focus = focus,
    )
}

/** Names to pick from: typing a name with a controller is a chore nobody needs. */
private val PROFILE_NAMES = listOf(
    "GameCube", "Wii", "N64", "SNES", "PlayStation", "Xbox",
    "Arcade", "Fighting", "Racing", "Custom 1", "Custom 2", "Custom 3",
)

/**
 * The controller's profiles: Default (as the console detects it) and the ones the user saved. The
 * one in force is marked; picking another puts it in force, and any change made while a saved one is
 * in force is kept in it.
 */
@Composable
private fun ProfilePanel(
    profiles: SavedProfilesUi,
    message: String?,
    actions: ControllerSetupActions,
    focus: FocusRequester,
    onSaveNew: () -> Unit,
    onDone: () -> Unit,
) {
    PanelTitle("Profiles")
    Spacer(Modifier.height(10.dp))
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        (listOf<String?>(null) + profiles.names).forEachIndexed { index, name ->
            ProfileRow(
                name = name ?: "Default",
                inUse = name == profiles.active,
                onClick = { actions.onUseProfile(name) },
                modifier = if (index == 0) Modifier.anchoredBy(focus) else Modifier,
            )
        }
    }
    Spacer(Modifier.height(12.dp))
    ButtonGrid(
        buttons = buildList {
            if (profiles.names.size < PROFILE_NAMES.size) add(GridButton("Save as new", Palette.screen, onSaveNew))
            profiles.active?.let { active -> add(GridButton("Delete $active", Palette.dangerSoft) { actions.onDeleteProfile(active) }) }
            add(GridButton("Back", Palette.screen, onDone))
        },
        focus = remember { FocusRequester() },
    )
    message?.let {
        Spacer(Modifier.height(10.dp))
        PanelNote(it)
    }
}

@Composable
private fun ProfileRow(name: String, inUse: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) Palette.focusBg else Palette.screen)
            .border(
                width = if (focused || inUse) 2.dp else 1.dp,
                color = when {
                    focused -> Palette.focus
                    inUse -> Palette.custom
                    else -> Palette.border
                },
                shape = RoundedCornerShape(10.dp),
            )
            .clickable(interactionSource = interaction, indication = null) { onClick() }
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, color = Palette.textPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f))
        if (inUse) Text("In use", color = Palette.custom, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Pick a name for a new profile from the ones not taken yet. */
@Composable
private fun NamingPanel(
    profiles: SavedProfilesUi,
    focus: FocusRequester,
    onPick: (String) -> Unit,
    onCancel: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { PanelTitle("Save as") }
        ProfileButton("Cancel", Palette.screen, onCancel)
    }
    Spacer(Modifier.height(4.dp))
    PanelNote("Saves the buttons as they are now.")
    Spacer(Modifier.height(12.dp))
    ButtonGrid(
        buttons = PROFILE_NAMES.filter { it !in profiles.names }.map { name -> GridButton(name, Palette.screen) { onPick(name) } },
        focus = focus,
    )
}

@Composable
private fun PanelNote(text: String) {
    Text(text, color = Palette.textSecondary, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 3)
}


/**
 * The controller and nothing else, lit as the console receives each press. Every key is swallowed
 * here, so testing B or the D-pad cannot leave or move anything; the way out is a chord nobody
 * presses by accident while trying buttons: both stick clicks at once.
 */
@Composable
private fun PadTestView(test: TestUiState, onLeave: () -> Unit) {
    val focus = remember { FocusRequester() }
    AnchorFocus(focus, Unit)
    BackHandler { /* B from the pad under test arrives as Back: it is a test press, not a request to leave. */ }
    LaunchedEffect(test.lit) {
        if (SlotIcon.LEFT_STICK_CLICK in test.lit && SlotIcon.RIGHT_STICK_CLICK in test.lit) onLeave()
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Palette.screen)
            .focusRequester(focus)
            .onPreviewKeyEvent { true }
            .focusable(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 28.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "Press L3 and R3 together to leave",
                color = Palette.textSecondary,
                fontSize = 15.sp,
            )
            Spacer(Modifier.height(12.dp))
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                val blocker = test.blocker
                if (blocker != null || test.slots.isEmpty()) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        PanelNote(blocker ?: "Reading the controller…")
                        Spacer(Modifier.height(12.dp))
                        // Nothing lights without the mirror, so the chord can't be seen either.
                        ProfileButton("Close", Palette.surface, onLeave)
                    }
                } else {
                    PadDiagram(
                        icons = test.slots.map { it.icon },
                        stateOf = { icon -> if (icon in test.lit) SpotState.LIT else SpotState.IDLE },
                        marked = emptySet(),
                        selected = null,
                    )
                }
            }
        }
    }
}
