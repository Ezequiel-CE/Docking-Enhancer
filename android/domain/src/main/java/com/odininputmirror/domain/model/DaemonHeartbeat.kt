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

/** The external controller's battery. A full one still on its cable counts as charging. */
data class PadBattery(val percent: Int, val charging: Boolean)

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
    /** Alive but still opening its pad, which can yet fail. An older daemon never says so. */
    val opening: Boolean = false,
    /** Null too when the pad does not say. */
    val battery: PadBattery? = null,
    /** The extra buttons SDL says the pad has, by code; null when nothing is known about them. */
    val extras: Set<Int>? = null,
)
