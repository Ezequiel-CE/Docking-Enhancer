package com.odininputmirror.domain.repository

import com.odininputmirror.domain.model.ControllerDevice
import com.odininputmirror.domain.model.MappingKey
import com.odininputmirror.domain.model.TargetTraits
import com.odininputmirror.domain.profile.ControllerIdentity
import com.odininputmirror.domain.profile.Layout

interface InputDeviceRepository {
    fun getConnectedControllers(): List<ControllerDevice>

    /**
     * What the mirror's target — the internal pad — declares it can receive, read from the live
     * device. Null when there is no internal pad to inspect; callers fall back to the measured Odin
     * defaults rather than to an empty editor.
     */
    fun targetTraits(): TargetTraits? = null

    /**
     * The capability bitmasks of the REAL external controller behind this mapping key. Same shape as
     * the target's traits, no labels: what matters here is which codes the pad declares, because the
     * controller database's indices only mean anything counted over exactly that set.
     */
    fun sourceTraits(key: MappingKey): TargetTraits? = null

    /**
     * The capability bitmasks of the firmware's twin of the controller behind this mapping key — the
     * node the mirror actually reads. Null when the pad has no twin (a handheld that does not
     * republish pads, a phone, a pad the firmware left on its own node).
     */
    fun twinTraits(key: MappingKey): TargetTraits? = null

    /** Bus, ids, version and name of the REAL controller behind this key, for database matching. */
    fun identity(key: MappingKey): ControllerIdentity? = null

    /** The capability sets of the node at [path] — the one the daemon reads — or null if unreadable. */
    fun readNodeLayout(path: String): Layout? = null
}
