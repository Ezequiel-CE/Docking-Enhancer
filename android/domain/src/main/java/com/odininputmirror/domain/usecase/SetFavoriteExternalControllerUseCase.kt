package com.odininputmirror.domain.usecase

import com.odininputmirror.domain.repository.MirrorSettingsRepository

class SetFavoriteExternalControllerUseCase(
    private val mirrorSettingsRepository: MirrorSettingsRepository,
) {
    operator fun invoke(id: String?, name: String?) {
        mirrorSettingsRepository.setFavoriteExternalController(id, name)
    }
}
