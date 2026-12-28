package com.odininputmirror.domain.model

data class MirrorSettings(
    val source: String? = null,
    val target: String? = null,
    val sourceGuid: String? = null,
    val targetGuid: String? = null,
    val homeAsBack: Boolean = false,
    val comboHoldKillApp: Boolean = false,
    val virtualMouse: Boolean = false,
    // The pad's own touchpad moves the pointer while the rest of it keeps playing.
    val touchpadMouse: Boolean = false,
    // The quick menu's combo is on. A button given the menu opens it either way.
    val quickMenu: Boolean = false,
    // Game vibration goes to the external controller instead of the handheld.
    val rumble: Boolean = true,
    // How hard it plays there, 0 to 100 percent of what the game asked for.
    val rumbleStrength: Int = 100,
    // Which buttons fire each shortcut.
    val comboTriggers: ComboTriggers = ComboTriggers.DEFAULT,
    val autoMirrorEnabled: Boolean = true,
    // Short messages on screen: mirror on or off, controller gone, battery low.
    val popupMessages: Boolean = true,
    val expectedRunning: Boolean = false,
    val startedAt: Long = 0L,
    val manualInternalGuid: String? = null,
    // The external controller the user picked. Null means "first other controller".
    val manualExternalGuid: String? = null,
    // The picked controller's name. The guid is only vendor:product, and some handhelds publish a
    // device of their own on the same id as a republished pad (the RP5's virtual mouse shares
    // 2022:3001 with every external pad's twin), so the name is what tells them apart. Null for a
    // pick saved before names were recorded: it then matches on the guid alone.
    val manualExternalName: String? = null,
    // The picked controller's [ControllerDevice.stableId], when it had one. Neither guid nor name
    // survives the firmware twinning or untwinning a pad (its guid flips between the twin's 2020:0111
    // and the pad's own vendor:product), and two pads of one model share both; this does survive and
    // does tell them apart, so it is matched first. Null for a pick saved before it was recorded.
    val manualExternalId: String? = null,
    // Advances every time a live option changes. The running daemon echoes the generation it has
    // actually adopted in its heartbeat, so comparing the two says whether a toggle has taken
    // effect — which is what lets a settings change reach the daemon without restarting it.
    val configGeneration: Long = 0L,
    // The favourite external controller's [ControllerDevice.stableId]. While set, it is the only pad
    // ever mirrored: absent, the mirror waits for it rather than taking another. Null: no favourite.
    val favoriteExternalId: String? = null,
    // Its name, so the card can still say which pad it is waiting for while that pad is away.
    val favoriteExternalName: String? = null,
    // The nodes the running mirror was told to hide. A mirror on the right pad but hiding the wrong
    // set (the firmware twinned or untwinned it meanwhile) still has to be restarted.
    val startedHideNodes: List<String> = emptyList(),
)
