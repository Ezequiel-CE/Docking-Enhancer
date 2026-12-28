package com.odininputmirror.domain.usecase

import com.odininputmirror.domain.repository.MirrorSettingsRepository

class SetHomeAsBackEnabledUseCase(
    private val mirrorSettingsRepository: MirrorSettingsRepository,
) {
    operator fun invoke(enabled: Boolean) = mirrorSettingsRepository.setHomeAsBackEnabled(enabled)
}

class SetComboHoldKillAppEnabledUseCase(
    private val mirrorSettingsRepository: MirrorSettingsRepository,
) {
    operator fun invoke(enabled: Boolean) = mirrorSettingsRepository.setComboHoldKillAppEnabled(enabled)
}

class SetRumbleEnabledUseCase(
    private val mirrorSettingsRepository: MirrorSettingsRepository,
) {
    operator fun invoke(enabled: Boolean) = mirrorSettingsRepository.setRumbleEnabled(enabled)
}

class SetRumbleStrengthUseCase(
    private val mirrorSettingsRepository: MirrorSettingsRepository,
) {
    operator fun invoke(percent: Int) = mirrorSettingsRepository.setRumbleStrength(percent.coerceIn(0, 100))
}

class SetTouchpadMouseEnabledUseCase(
    private val mirrorSettingsRepository: MirrorSettingsRepository,
) {
    operator fun invoke(enabled: Boolean) = mirrorSettingsRepository.setTouchpadMouseEnabled(enabled)
}

class SetVirtualMouseEnabledUseCase(
    private val mirrorSettingsRepository: MirrorSettingsRepository,
) {
    operator fun invoke(enabled: Boolean) = mirrorSettingsRepository.setVirtualMouseEnabled(enabled)
}
