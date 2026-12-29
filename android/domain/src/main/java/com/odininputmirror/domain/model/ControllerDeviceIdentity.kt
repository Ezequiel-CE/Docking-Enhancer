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
    // The pad the mirror last started on (path and guid together: a path alone may have been reused
    // by another device). With no pick it stays the choice while it is connected, so a pad arriving
    // that happens to sort first does not take the mirror over.
    currentPath: String? = null,
    currentGuid: String? = null,
): ControllerDevice? {
    val candidates = filter { device ->
        !device.isInternal &&
            device.path != local?.path &&
            !(local != null && device.isSamePhysicalControllerAs(local))
    }
    if (!favoriteId.isNullOrBlank()) {
        return candidates.firstOrNull { it.isFavorite(favoriteId) } ?: candidates.movedFavorite(favoriteId)
    }
    if (manualGuid.isNullOrBlank()) {
        return candidates.firstOrNull { it.path == currentPath && it.guid == currentGuid } ?: candidates.firstOrNull()
    }
    if (!manualId.isNullOrBlank()) {
        candidates.firstOrNull { it.isFavorite(manualId) }?.let { return it }
    }
    return candidates.firstOrNull { it.matchesManualPick(manualGuid, manualName) }
}

/**
 * Whether this is the favourite saved as [favoriteId].
 *
 * A MAC or serial is compared on its own, ignoring any model in front of it and how it is written:
 * favourites saved before the model was dropped from those ids read "vendor:product/uniq/…", the
 * model is exactly what a pad's mode switch changes, and the kernel writes a MAC "8c:41:…" where SDL
 * reports "8C-41-…". Without one, the model and USB port are compared: the kernel's list saved
 * "vendor:product/usb/<port>", SDL's saves "vendor:product/port/<port>:<interface>[#slot]".
 */
fun ControllerDevice.isFavorite(favoriteId: String?): Boolean =
    !favoriteId.isNullOrBlank() && !stableId.isNullOrBlank() && isSamePad(stableId, favoriteId)

/** Whether two [ControllerDevice.stableId]s name one pad, compared as [isFavorite] says. */
fun isSamePad(id: String, other: String): Boolean {
    if (id == other) {
        return true
    }
    val serial = serialOf(id)
    if (serial != null || serialOf(other) != null) {
        return serial != null && serial == serialOf(other)
    }
    val port = portOf(id)
    return port != null && id.substringBefore('/') == other.substringBefore('/') && port == portOf(other)
}

/**
 * A favourite known only by its USB port, moved to another port: the one connected pad of its model
 * (vendor:product) that reports no serial either. Two such pads and neither on the saved port: no guess.
 */
private fun List<ControllerDevice>.movedFavorite(favoriteId: String): ControllerDevice? {
    if (serialOf(favoriteId) != null || portOf(favoriteId) == null) {
        return null
    }
    val model = favoriteId.substringBefore('/')
    if (!Regex("[0-9a-f]{4}:[0-9a-f]{4}").matches(model)) {
        return null
    }
    return filter { device ->
        val id = device.stableId
        id != null && id.substringBefore('/') == model && serialOf(id) == null && portOf(id) != null
    }.singleOrNull()
}

private fun serialOf(id: String): String? {
    val raw = when {
        id.contains("uniq/") -> id.substringAfter("uniq/")
        id.contains("/sn/") -> id.substringAfter("/sn/")
        else -> return null
    }
    return raw.lowercase().filter { it.isLetterOrDigit() }.takeIf { it.isNotEmpty() }
}

// "1-1.2.1" from ".../usb/1-1.2.1" and ".../port/1-1.2.1:1.0"; a GameCube slot keeps its "#n".
private fun portOf(id: String): String? {
    val raw = when {
        id.contains("/usb/") -> id.substringAfter("/usb/")
        id.contains("/port/") -> id.substringAfter("/port/")
        else -> return null
    }
    val slot = raw.substringAfter('#', "")
    val port = raw.substringBefore('#').substringBefore(':')
    return when {
        port.isEmpty() -> null
        slot.isEmpty() || slot == "0" -> port
        else -> "$port#$slot"
    }
}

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
