package com.odininputmirror.domain.model

data class MirrorStartRequest(
    val source: String,
    val target: String,
    val homeAsBack: Boolean,
    val comboHoldKillApp: Boolean,
    val sourceGuid: String? = null,
    val targetGuid: String? = null,
    val virtualMouse: Boolean = false,
    val touchpadMouse: Boolean = false,
    val quickMenu: Boolean = false,
    val rumble: Boolean = true,
    val rumbleStrength: Int = 100,
    val comboTriggers: ComboTriggers = ComboTriggers.DEFAULT,
    // The target is a built-in pad in a Nintendo-layout mode: the daemon swaps A/B and X/Y.
    val nintendoLayout: Boolean = false,
    // /dev/input nodes the daemon unlinks at startup (hiding them from the framework) and restores
    // on exit — the external controller's framework-visible Odin node. Empty when none was resolved.
    val hideNodes: List<String> = emptyList(),
    // The controller's captured mapping, resolved from its real identity by the caller. Empty means
    // "no correction", which is what every controller gets until someone runs the wizard.
    val mapping: ControllerMapping = ControllerMapping(),
    // Generation of the settings snapshot the options above were read from. Written into the
    // daemon's config with them, so the generation the daemon acknowledges always describes the
    // flags it actually got; a toggle saved while the launch was in flight then shows up as a newer
    // generation and is pushed on the next tick instead of being silently acknowledged.
    val configGeneration: Long = 0L,
)
