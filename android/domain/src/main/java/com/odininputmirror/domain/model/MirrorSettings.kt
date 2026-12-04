package com.odininputmirror.domain.model

data class MirrorSettings(
    val source: String? = null,
    val target: String? = null,
    val sourceGuid: String? = null,
    val targetGuid: String? = null,
    val homeAsBack: Boolean = false,
    val comboHoldKillApp: Boolean = false,
    val virtualMouse: Boolean = false,
    val autoMirrorEnabled: Boolean = true,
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
