package com.odininputmirror.domain.model

fun List<ControllerDevice>.findSavedControllerDevice(
    path: String?,
    guid: String?,
): ControllerDevice? {
    if (!guid.isNullOrBlank()) {
        find { it.guid == guid }?.let { return it }
    }

    if (!path.isNullOrBlank()) {
        find { it.path == path }?.let { return it }
    }

    return null
}

/**
 * The controller the mirror reads from, given which one is [local] (the built-in pad).
 *
 * Without a manual pick it is the first other controller. With one, it is that controller or
 * nothing: while the picked pad is absent the mirror waits rather than falling back. Falling back is
 * exactly how a firmware's own gamepad-shaped device (the Retroid Pocket's virtual mouse) ends up
 * grabbed and mirrored, which is what the manual pick exists to prevent.
 *
 * The pick is matched on [manualName] as well as [manualGuid] whenever a name was saved: the guid is
 * only vendor:product, and on the RP5 the virtual mouse carries the very id every republished pad
 * does. Matching the guid alone would hand the mouse back to a user who picked their pad.
 *
 * When the pick recorded the pad's [ControllerDevice.stableId] ([manualId]), a pad carrying that id
 * wins outright. Guid and name are not enough on their own: every pad the firmware republishes
 * shares the twin's guid, two pads of one model share a name, and the same pad's guid changes when
 * the firmware twins or untwins it mid-session — so the pick would follow the wrong pad, or lose its
 * own. Guid and name remain the fallback for picks saved before the id was, and for a pad whose id
 * itself moved (one that reports no serial, replugged into another port).
 */
fun List<ControllerDevice>.selectExternalController(
    local: ControllerDevice?,
    manualGuid: String?,
    manualName: String? = null,
    // A favourite outranks the manual pick, and like it never falls back: while the favourite is
    // away nothing is mirrored, even with another pad connected — that is the point of having one.
    favoriteId: String? = null,
    manualId: String? = null,
): ControllerDevice? {
    val candidates = filter { device ->
        !device.isInternal &&
            device.path != local?.path &&
            !(local != null && device.isSamePhysicalControllerAs(local))
    }
    if (!favoriteId.isNullOrBlank()) {
        return candidates.firstOrNull { it.isFavorite(favoriteId) }
    }
    if (manualGuid.isNullOrBlank()) {
        return candidates.firstOrNull()
    }
    if (!manualId.isNullOrBlank()) {
        candidates.firstOrNull { it.isFavorite(manualId) }?.let { return it }
    }
    return candidates.firstOrNull { it.matchesManualPick(manualGuid, manualName) }
}

/**
 * Whether this is the favourite saved as [favoriteId].
 *
 * A MAC or serial is compared on its own, ignoring any model in front of it: favourites saved before
 * the model was dropped from those ids read "vendor:product/uniq/…", and the model is exactly what a
 * pad's mode switch changes.
 */
fun ControllerDevice.isFavorite(favoriteId: String?): Boolean {
    val id = stableId
    if (favoriteId.isNullOrBlank() || id.isNullOrBlank()) {
        return false
    }
    return id == favoriteId || (serialOf(id) != null && serialOf(id) == serialOf(favoriteId))
}

private fun serialOf(id: String): String? =
    id.substringAfter("uniq/", missingDelimiterValue = "").takeIf { it.isNotEmpty() }

/** Whether this is the controller a manual pick of [guid] and [name] refers to. */
fun ControllerDevice.matchesManualPick(guid: String?, name: String?): Boolean {
    if (guid.isNullOrBlank() || this.guid != guid) {
        return false
    }
    return name.isNullOrBlank() || this.name.equals(name, ignoreCase = true)
}

private fun ControllerDevice.isSamePhysicalControllerAs(other: ControllerDevice): Boolean {
    return controllerNumber > 0 && controllerNumber == other.controllerNumber
}
