package com.odininputmirror

/**
 * Reads the controllers together with whether the mirror runs, as of the same moment.
 *
 * Listing takes over a second when SDL scans, and the list includes the pad the mirror holds. When that
 * pad left meanwhile (unplugged, or switching mode), the list still names it although the mirror is
 * gone, and a start on it fails and holds up the pad that came in its place. So the list is read again.
 */
internal fun <T> readWithMirrorState(
    isRunning: () -> Boolean,
    healOrphans: () -> Unit,
    read: () -> T,
): Pair<T, Boolean> {
    val before = isRunning()
    // Recover before discovery, including the first tick after boot. A failing scan must
    // not keep the handheld vibrating through an orphaned external route.
    if (!before) healOrphans()
    val first = read()
    val after = isRunning()
    if (before && !after) {
        healOrphans()
        return read() to false
    }
    return first to after
}
