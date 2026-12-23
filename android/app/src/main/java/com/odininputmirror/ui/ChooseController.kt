package com.odininputmirror.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.odininputmirror.domain.model.ControllerDevice
import com.odininputmirror.domain.model.PadConnection
import com.odininputmirror.domain.model.PadFamily
import com.odininputmirror.domain.model.selectExternalController
import com.odininputmirror.ui.theme.Palette

internal val ControllerDevice.connectionName: String
    get() = when (connection) {
        PadConnection.USB -> "USB"
        PadConnection.BLUETOOTH -> "Bluetooth"
        null -> if (isInternal) "Built-in" else "Connected"
    }

/** Which controller plays: the first to connect, or one of those connected. */
@Composable
internal fun ChoosePadScreen(state: MirrorUiState, onChoose: (ControllerDevice?) -> Unit, onClose: () -> Unit) {
    // The same rule the mirror uses, so the mark is on the pad actually mirrored: by stable id first,
    // guid and name only when no listed pad carries that id. A guid alone is only vendor:product, which
    // two devices can share.
    val devices = state.devices.filter { !it.isInternal && it.path != state.localDevice?.path }
    val picked = state.manualExternalGuid?.let {
        devices.selectExternalController(null, it, state.manualExternalName, manualId = state.manualExternalId)
    }
    ChooseScreen(
        title = "Choose controller",
        automatic = "Uses the first controller that connects",
        devices = devices,
        picked = picked,
        anyPicked = state.manualExternalGuid != null,
        awayName = state.manualExternalName,
        customized = { it.mappingKey in state.customizedKeys },
        note = if (devices.isEmpty()) {
            "No controller is connected. Turn yours on and it appears here."
        } else {
            "To always use the same one, choose it and make it your favorite."
        },
        family = state.externalDevice?.family ?: PadFamily.XBOX,
        onChoose = onChoose,
        onClose = onClose,
    )
}

/** Which device is the console's own controls, for when the app picked wrong or found none. */
@Composable
internal fun ChooseConsoleScreen(state: MirrorUiState, onChoose: (ControllerDevice?) -> Unit, onClose: () -> Unit) {
    // Without the pad being played with: it is never what is built into the console. By path, so a pad
    // only remembered from last time hides nothing.
    val devices = state.devices.filter { it.path != state.externalDevice?.path || it.isInternal }
    ChooseScreen(
        title = "Choose the console's controls",
        automatic = "Finds the built-in controls by itself",
        devices = devices,
        picked = state.manualInternalGuid?.let { guid -> devices.firstOrNull { it.guid == guid } },
        anyPicked = state.manualInternalGuid != null,
        awayName = null,
        customized = { false },
        note = if (devices.isEmpty()) "Nothing that looks like a controller was found on this console." else null,
        family = state.externalDevice?.family ?: PadFamily.XBOX,
        onChoose = onChoose,
        onClose = onClose,
    )
}

@Composable
private fun ChooseScreen(
    title: String,
    automatic: String,
    devices: List<ControllerDevice>,
    picked: ControllerDevice?,
    anyPicked: Boolean,
    /** What to call the pick when it is not connected. */
    awayName: String?,
    customized: (ControllerDevice) -> Boolean,
    note: String?,
    family: PadFamily,
    onChoose: (ControllerDevice?) -> Unit,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)
    val current = remember { FocusRequester() }
    val here = Modifier.focusRequester(current)
    val scroll = rememberScrollState()
    FocusScreen(key = title, anchor = { current.requestFocus() }, scroll = { scroll.dispatchRawDelta(it) }) {
        ScreenTitle(title)
        Column(
            modifier = Modifier.weight(1f).padding(vertical = 28.dp).verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Option(
                name = "Automatic",
                detail = automatic,
                selected = !anyPicked,
                custom = false,
                modifier = if (anyPicked) Modifier else here,
            ) { onChoose(null) }
            devices.forEach { device ->
                Option(
                    name = device.name,
                    detail = device.connectionName,
                    selected = device == picked,
                    custom = customized(device),
                    modifier = if (device == picked) here else Modifier,
                    // One without a guid cannot be saved as a pick.
                ) { if (device.guid.isNotEmpty()) onChoose(device) }
            }
            // The pick stays in force while it is away, so the list has to keep showing it.
            if (anyPicked && picked == null) {
                Option(awayName ?: "Your last choice", "Not connected", selected = true, custom = false, modifier = here, onClick = onClose)
            }
            if (note != null) Text(note, color = Palette.textSecondary, fontSize = 18.sp)
        }
        Hints(family.confirmKey to "Use this one", family.backKey to "Back")
    }
}

@Composable
private fun Option(
    name: String,
    detail: String,
    selected: Boolean,
    custom: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    FocusBox(
        onClick = onClick,
        shape = CardShape,
        modifier = modifier.fillMaxWidth().height(88.dp).semantics { this.selected = selected },
        background = Palette.surface,
        role = Role.RadioButton,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 28.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Box(
                Modifier
                    .size(26.dp)
                    .border(if (selected) 8.dp else 2.dp, if (selected) Palette.accent else Palette.borderStrong, CircleShape),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(detail, color = Palette.textSecondary, fontSize = 18.sp, maxLines = 1)
            }
            if (custom) CustomMappingTag()
        }
    }
}
