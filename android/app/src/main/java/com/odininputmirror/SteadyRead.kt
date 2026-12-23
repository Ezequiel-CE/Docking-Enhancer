package com.odininputmirror

/**
 * Reads the controllers together with whether the mirror runs, as of the same moment.
 *
 * Listing takes over a second when SDL scans, and the list includes the pad the mirror holds. When that
 * pad left meanwhile (unplugged, or switching mode), the list still names it although the mirror is
 * gone, and a start on it fails and holds up the pad that came in its place. So the list is read again.
 */
internal fun <T> readWithMirrorState(isRunning: () -> Boolean, read: () -> T): Pair<T, Boolean> {
    val before = isRunning()
    val first = read()
    val after = isRunning()
    return (if (before && !after) read() else first) to after
}
