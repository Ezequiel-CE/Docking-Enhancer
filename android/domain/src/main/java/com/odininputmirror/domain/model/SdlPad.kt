package com.odininputmirror.domain.model

/**
 * A pad SDL can drive, as `input_mirror --scan` lists it (or the running daemon reports the one it
 * holds). [source] is what the daemon is started with: `sdl:<path>#<n>`.
 */
data class SdlPad(
    val source: String,
    /** `vvvv:pppp`, lower-case hex. */
    val vendorProduct: String,
    val guid: String,
    /** Empty when the pad reports none. */
    val serial: String,
    /** SDL's name for the pad type: `ps4`, `xbox360`, `gamecube`, ... */
    val driver: String,
    val canRumble: Boolean,
    /** The HID/USB parent's sysfs path, which the kernel's own entries for the pad lie under. */
    val syspath: String,
    val name: String,
)
