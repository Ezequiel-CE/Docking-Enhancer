package com.odininputmirror.domain.model

data class MirrorStatus(
    val running: Boolean,
    val expectedRunning: Boolean,
    val source: String?,
    val target: String?,
    val sourceGuid: String?,
    val targetGuid: String?,
    val homeAsBack: Boolean,
    val comboHoldKillApp: Boolean,
    val virtualMouse: Boolean,
    val autoMirrorEnabled: Boolean,
    val docked: Boolean,
    val manualInternalGuid: String?,
    val manualExternalGuid: String? = null,
    val manualExternalName: String? = null,
    val manualExternalId: String? = null,
    val favoriteExternalId: String? = null,
    val favoriteExternalName: String? = null,
    val rumble: Boolean = true,
    val rumbleStrength: Int = 100,
    val touchpadMouse: Boolean = false,
    val quickMenu: Boolean = false,
    val comboTriggers: ComboTriggers = ComboTriggers.DEFAULT,
    // What the running daemon reports about rumble; null when it is not running or did not say.
    val rumbleState: RumbleState? = null,
    // The mirrored pad's battery, as the running daemon reports it; null when it does not.
    val battery: PadBattery? = null,
    // The extra buttons the running daemon says the pad has; null when it does not say.
    val padExtras: Set<Int>? = null,
    val console: ConsoleOptions = ConsoleOptions(),
)
