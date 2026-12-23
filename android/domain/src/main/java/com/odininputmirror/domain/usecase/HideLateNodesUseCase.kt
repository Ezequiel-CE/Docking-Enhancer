package com.odininputmirror.domain.usecase

import com.odininputmirror.domain.repository.MirrorProcessRepository
import com.odininputmirror.domain.repository.MirrorSettingsRepository

/** Hides nodes that appeared after the mirror started. False when the daemon could not be told. */
class HideLateNodesUseCase(
    private val mirrorProcessRepository: MirrorProcessRepository,
    private val mirrorSettingsRepository: MirrorSettingsRepository,
) {
    operator fun invoke(nodes: List<String>): Boolean {
        if (!mirrorProcessRepository.hideNodes(nodes)) {
            return false
        }
        mirrorSettingsRepository.addStartedHideNodes(nodes)
        return true
    }
}
