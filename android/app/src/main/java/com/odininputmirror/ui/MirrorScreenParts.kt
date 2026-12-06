package com.odininputmirror.ui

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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.odininputmirror.domain.model.ControllerDevice
import com.odininputmirror.ui.theme.Palette

// The pieces MirrorScreen lays out: status furniture, the two controller cards, a settings row,
// and the one button that starts or stops everything.

@Composable
internal fun Header(enabled: Boolean, docked: Boolean, loading: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Docking Enhancer", color = Palette.textPrimary, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            if (loading) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), color = Palette.accent, strokeWidth = 2.dp)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            StatusPill(if (enabled) "ACTIVE" else "INACTIVE", enabled)
            StatusPill(if (docked) "DOCKED" else "UNDOCKED", docked)
        }
    }
}

// The way into Settings. Focusable like every other control, so Up from the cards reaches it.
@Composable
internal fun SettingsGear(onClick: () -> Unit, focusRequester: FocusRequester) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Box(
        modifier = Modifier
            .size(40.dp)
            .focusRequester(focusRequester)
            .clip(CircleShape)
            .background(if (focused) Palette.focusBg else Palette.surface)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) Palette.focus else Palette.border,
                shape = CircleShape,
            )
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .semantics { contentDescription = "Settings" },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Filled.Settings,
            contentDescription = null,
            tint = if (focused) Palette.focus else Palette.textSecondary,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
internal fun StatusPill(text: String, on: Boolean) {
    Text(
        text = text,
        color = if (on) Palette.accent else Palette.danger,
        fontSize = 12.sp,
        fontWeight = FontWeight.ExtraBold,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (on) Palette.accentSoft else Palette.dangerSoft)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

@Composable
internal fun DeviceCard(
    modifier: Modifier,
    title: String,
    device: ControllerDevice?,
    hint: String,
    enabled: Boolean,
    onClick: (() -> Unit)?,
    // True when the user has captured a mapping for THIS controller. Drives the green outline and
    // the badge — the card says so at a glance instead of spelling it out in a line of text.
    hasCustomMapping: Boolean = false,
    // True when the controller carries an untouched database default instead: badge only, no green.
    hasSeededMapping: Boolean = false,
    // Where the controller's profile came from ("Database: …", "Your profile"…); null hides the line.
    profileStatus: String? = null,
    onEditMapping: (() -> Unit)? = null,
    // Opens the live test view; null hides the button (no mirror running to test through).
    onTest: (() -> Unit)? = null,
    // This card's controller is the pinned favourite: gold outline, and the star filled in.
    favorite: Boolean = false,
    // Null hides the star (the local card, or an external card with nothing to pin).
    onToggleFavorite: (() -> Unit)? = null,
) {
    val selected = device != null
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(14.dp)
    val showMapping = onEditMapping != null && selected
    val hasActions = showMapping || onToggleFavorite != null
    // The buttons sit INSIDE the card, and the D-pad's geometric search only looks past the focused
    // node's edges — so from the card, Down skipped straight over them to the row below. Wire the
    // way in and back out by hand.
    val cardFocus = remember { FocusRequester() }
    val firstActionFocus = remember { FocusRequester() }
    // Box only so the badge can sit over the corner; the card itself is still the Column below.
    Box(modifier = modifier) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight()
            .heightIn(min = 164.dp)
            .clip(shape)
            .background(
                when {
                    // Only the border turns gold on a focused favourite; a gold fill read as too much.
                    focused -> Palette.focusBg
                    selected -> Palette.surfaceRaised
                    else -> Palette.surface
                },
            )
            .border(
                // Focus still wins: it is transient and tells you where you are, while the favourite
                // and mapping outlines are standing properties of the controller. Favourite outranks
                // mapping because it changes what gets mirrored at all; the badge still says "mapped".
                width = if (focused || favorite || hasCustomMapping) 2.dp else 1.dp,
                color = when {
                    focused && favorite -> Palette.favoriteFocus
                    focused -> Palette.focus
                    favorite -> Palette.favorite
                    hasCustomMapping -> Palette.custom
                    selected -> Palette.borderStrong
                    else -> Palette.border
                },
                shape = shape,
            )
            .focusRequester(cardFocus)
            .focusProperties { if (hasActions) down = firstActionFocus }
            // Always present: adding and removing it changes the focus tree, and doing that under a
            // focused child crashes Compose. A card with buttons inside must keep a constant onClick
            // and [enabled] for the same reason.
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled && onClick != null,
            ) { onClick?.invoke() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("🎮", fontSize = 36.sp)
        Spacer(Modifier.height(14.dp))
        Text(title, color = Color(0xFFC8DCFA), fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(hint, color = Palette.textMuted, fontSize = 11.sp)
        Spacer(Modifier.height(12.dp))
        Text(
            text = device?.name ?: "No device",
            color = if (selected) Palette.textPrimary else Palette.textMuted,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (profileStatus != null && selected) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = profileStatus,
                color = Palette.textMuted,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (hasActions) {
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (showMapping) {
                    // The only way into the wizard, so the D-pad has to be able to land on it.
                    CardAction(
                        text = if (hasCustomMapping) "Edit mapping" else "Map controls",
                        ink = Palette.custom,
                        fill = Palette.customSoft,
                        active = hasCustomMapping,
                        onClick = { onEditMapping?.invoke() },
                        focusRequester = firstActionFocus,
                        // Up returns to the card only when it can take focus (a pinned card can't).
                        up = if (onClick != null) cardFocus else FocusRequester.Default,
                    )
                }
                if (showMapping && onTest != null) {
                    CardAction(
                        text = "Test & remap",
                        ink = Palette.accent,
                        fill = Palette.accentSoft,
                        active = false,
                        onClick = onTest,
                        up = if (onClick != null) cardFocus else FocusRequester.Default,
                    )
                }
                if (onToggleFavorite != null) {
                    CardAction(
                        text = if (favorite) "★ Favorite" else "☆ Favorite",
                        ink = Palette.favorite,
                        fill = Palette.favoriteSoft,
                        active = favorite,
                        onClick = onToggleFavorite,
                        focusInk = if (favorite) Palette.favoriteFocus else Palette.focus,
                        focusFill = if (favorite) Palette.favoriteFocusBg else Palette.focusBg,
                        focusRequester = if (showMapping) null else firstActionFocus,
                        up = if (onClick != null) cardFocus else FocusRequester.Default,
                    )
                }
            }
        }
    }

        // Mutually exclusive by construction: seeded means untouched, and the first edit converts it
        // to custom. Green says "yours", the accent blue says "came with the controller".
        when {
            hasCustomMapping ->
                MappingBadge("CUSTOM MAPPING", Palette.custom, Palette.customSoft, Modifier.align(Alignment.TopEnd))
            hasSeededMapping ->
                MappingBadge("DEFAULT", Palette.accent, Palette.accentSoft, Modifier.align(Alignment.TopEnd))
        }
    }
}

// A small button inside a card, with its own focus source separate from the card's so the D-pad can
// land on it and show that it has. [ink]/[fill] colour it while [active].
@Composable
private fun CardAction(
    text: String,
    ink: Color,
    fill: Color,
    active: Boolean,
    onClick: () -> Unit,
    focusRequester: FocusRequester? = null,
    up: FocusRequester = FocusRequester.Default,
    focusInk: Color = Palette.focus,
    focusFill: Color = Palette.focusBg,
) {
    val ownFocus = remember { FocusRequester() }
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier = Modifier
            // Same chain shape every time, for the reason the card's clickable is never removed.
            .focusRequester(focusRequester ?: ownFocus)
            .focusProperties { this.up = up }
            .clip(shape)
            .background(
                when {
                    focused -> focusFill
                    active -> fill
                    else -> Palette.surface
                },
            )
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = when {
                    focused -> focusInk
                    active -> ink
                    else -> Palette.border
                },
                shape = shape,
            )
            .clickable(interactionSource = interaction, indication = null) { onClick() }
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            text = text,
            color = if (active && !focused) ink else Palette.textPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

// Floats over the card's top-right corner rather than sitting in its flow, so a controller that
// carries a custom mapping is legible before reading a word of the card — and so the badge costs the
// card no height. Inset from the corner rather than flush against it: a pill hard up against a
// rounded border reads as a rendering mistake.
@Composable
internal fun MappingBadge(text: String, ink: Color, fill: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .padding(10.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(fill)
            .border(1.dp, ink, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            text,
            color = ink,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
internal fun SettingRow(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 74.dp)
            .clip(shape)
            .background(if (focused) Palette.focusBg else Palette.surface)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) Palette.focus else Palette.border,
                shape = shape,
            )
            .clickable(interactionSource = interaction, indication = null, enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, color = Palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(4.dp))
            Text(description, color = Palette.textSecondary, fontSize = 12.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFFD7F1FF),
                checkedTrackColor = Color(0xFF1585C3),
                uncheckedThumbColor = Color(0xFF7E8494),
                uncheckedTrackColor = Color(0xFF2B2D38),
            ),
        )
    }
}

@Composable
internal fun PrimaryButton(
    text: String,
    stop: Boolean,
    focusRequester: FocusRequester,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .focusRequester(focusRequester)
            .clip(shape)
            .background(if (stop) Color(0xFF56232B) else Color(0xFF11486A))
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = when {
                    focused -> Palette.focus
                    stop -> Color(0xFF8F3F4A)
                    else -> Palette.borderStrong
                },
                shape = shape,
            )
            .clickable(interactionSource = interaction, indication = null) { onClick() }
            .padding(vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Palette.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
    }
}
