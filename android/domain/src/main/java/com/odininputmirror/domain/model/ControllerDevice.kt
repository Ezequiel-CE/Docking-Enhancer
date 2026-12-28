package com.odininputmirror.domain.model

data class ControllerDevice(
    val name: String,
    val path: String,
    val guid: String,
    val controllerNumber: Int,
    val handlers: List<String> = emptyList(),
    // Effective internal flag used to pick the mirror target (signature, manual, or default).
    val isInternal: Boolean = false,
    // True only when matched by a recognised handheld signature (e.g. Odin); such a pick is
    // locked and not user-editable. Default/manual picks set isInternal but not this.
    val isKnownInternal: Boolean = false,
    // True for a built-in pad in a Nintendo-layout mode (its handheld profile says which ids), so a
    // mirrored pad gets its face buttons swapped to match. Only ever set on a recognised internal pad.
    val nintendoLayout: Boolean = false,
    // The /dev/input node the hide-external feature unlinks to remove THIS external controller from
    // the framework's device list — the Odin quirk (vendor 0x2020) node bearing this controller's
    // name. It may be a separate re-exposed twin OR the very node the mirror reads as source (when
    // the firmware exposes only the re-exposed node in /dev); either way it is the framework-visible
    // one. Null for the internal controller and when no such node exists.
    val hideNodePath: String? = null,
    // Identity of the REAL controller behind this entry, used to key a saved mapping. [guid] cannot
    // do that job for an external pad: the firmware republishes every one of them under its own
    // vendor:product, so they all share a guid. Null when no distinct real device was found — an
    // internal controller, or a pad the firmware did not republish.
    val mappingKey: MappingKey? = null,
    // What this pad's extra buttons are saved under; null when SDL does not read it. Narrower than
    // [mappingKey]: a pad passing as another model shares that one's mapping, and not its buttons.
    val extrasKey: MappingKey? = null,
    // Which physical controller this is, as precisely as the kernel lets us say: the real pad's
    // Bluetooth MAC or USB serial when it reports one, else the USB port it is plugged into, else
    // only its model and name. [guid] cannot tell two pads of the same model apart; this can, as long
    // as they report a MAC or serial, or sit in different ports. Null for the internal controller.
    val stableId: String? = null,
    val family: PadFamily = PadFamily.XBOX,
    // Null when the kernel does not say, and for the internal controller.
    val connection: PadConnection? = null,
)
