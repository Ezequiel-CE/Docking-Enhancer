package com.odininputmirror.domain.usecase

import com.odininputmirror.domain.model.MirrorStatus
import com.odininputmirror.domain.repository.DockStateRepository
import com.odininputmirror.domain.repository.MirrorProcessRepository
import com.odininputmirror.domain.repository.MirrorSettingsRepository

class GetMirrorStatusUseCase(
    private val mirrorProcessRepository: MirrorProcessRepository,
    private val mirrorSettingsRepository: MirrorSettingsRepository,
    private val dockStateRepository: DockStateRepository,
) {
    operator fun invoke(): MirrorStatus {
        val running = mirrorProcessRepository.isRunning()
        val settings = mirrorSettingsRepository.getSettings()
        val heartbeat = if (running) mirrorProcessRepository.readHeartbeat() else null
        return MirrorStatus(
            running = running,
            expectedRunning = settings.expectedRunning,
            source = settings.source,
            target = settings.target,
            sourceGuid = settings.sourceGuid,
            targetGuid = settings.targetGuid,
            homeAsBack = settings.homeAsBack,
            comboHoldKillApp = settings.comboHoldKillApp,
            virtualMouse = settings.virtualMouse,
            autoMirrorEnabled = settings.autoMirrorEnabled,
            docked = dockStateRepository.isDockActive(),
            manualInternalGuid = settings.manualInternalGuid,
            manualExternalGuid = settings.manualExternalGuid,
            manualExternalName = settings.manualExternalName,
            manualExternalId = settings.manualExternalId,
            favoriteExternalId = settings.favoriteExternalId,
            favoriteExternalName = settings.favoriteExternalName,
            rumble = settings.rumble,
            rumbleStrength = settings.rumbleStrength,
            touchpadMouse = settings.touchpadMouse,
            quickMenu = settings.quickMenu,
            comboTriggers = settings.comboTriggers,
            rumbleState = heartbeat?.rumble,
            battery = heartbeat?.battery,
            padExtras = heartbeat?.extras,
        )
    }
}
