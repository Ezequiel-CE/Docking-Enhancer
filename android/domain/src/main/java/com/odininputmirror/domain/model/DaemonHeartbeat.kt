package com.odininputmirror.domain.model

/** What the running daemon reports about game rumble. */
enum class RumbleState {
    /** Game vibration is going to the external controller. */
    OK,

    /** The controller cannot rumble as it is connected (no force feedback the daemon can reach). */
    NO_FF,

    /** Turned off, or it failed and the daemon gave up on it. */
    OFF,
}

/**
 * The daemon's heartbeat, past its liveness timestamp. Each field is null when the daemon did not
 * report it: an older daemon, or a line this build does not understand.
 */
data class DaemonHeartbeat(
    val generation: Long? = null,
    val rumble: RumbleState? = null,
    /** Who reads the pad: "sdl <type>" (SDL's driver, e.g. "sdl ps4") or "kernel". */
    val inputDriver: String? = null,
    /** The pad the daemon holds through SDL, in the scan's terms; null on the kernel path. */
    val openPad: SdlPad? = null,
)
