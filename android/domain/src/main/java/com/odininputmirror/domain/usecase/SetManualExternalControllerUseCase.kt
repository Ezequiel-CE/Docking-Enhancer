package com.odininputmirror.domain.usecase

import com.odininputmirror.domain.repository.MirrorSettingsRepository

class SetManualExternalControllerUseCase(
    private val mirrorSettingsRepository: MirrorSettingsRepository,
) {
    operator fun invoke(guid: String?, name: String?, id: String? = null) {
        mirrorSettingsRepository.setManualExternalController(guid, name, id)
    }
}
