package com.odininputmirror

// Leave the usual five probes alone on unsupported hardware. A saved rumble route is
// evidence that the service worked before, so give it more time after a reboot.
internal fun awaitMirrorService(
    available: () -> Boolean,
    pendingRumble: () -> Boolean,
    running: () -> Boolean,
    sleep: (Long) -> Unit = Thread::sleep,
): Boolean {
    // Six seconds exceeds PServerExec's negative cache lifetime.
    repeat(5) { attempt ->
        if (!running()) return false
        if (available()) return running()
        if (attempt < 4) sleep(6_000L)
    }

    for (delay in longArrayOf(12_000L, 24_000L, 48_000L, 60_000L)) {
        if (!running() || !pendingRumble()) return false
        sleep(delay)
        if (!running()) return false
        // Still check the service if cleanup finished during the wait. The supervisor
        // also needs it for normal mirroring.
        if (available()) return running()
    }
    return false
}
