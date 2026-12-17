package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.ControlRef
import com.odininputmirror.domain.model.GamepadRole

/**
 * What the daemon writes for a pad SDL reads (`sdl_map.c`): one fixed layout whatever the pad, with
 * each standard role on its own code. It is the layout a profile for an SDL pad is written against.
 */
val SDL_LAYOUT = Layout(
    keys = setOf(
        0x130, 0x131, 0x133, 0x134, // south, east, north, west
        0x136, 0x137, // shoulders
        0x13a, 0x13b, 0x13c, // back, start, guide
        0x13d, 0x13e, // stick clicks
        0xa7, // misc1: capture
    ),
    axes = setOf(0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x10, 0x11),
)

/** Where each role arrives on [SDL_LAYOUT]: SDL's own layout, the profile an SDL pad starts from. */
val SDL_SOURCES: Map<GamepadRole, ControlRef> = mapOf(
    GamepadRole.A to ControlRef.button(0x130),
    GamepadRole.B to ControlRef.button(0x131),
    GamepadRole.X to ControlRef.button(0x133),
    GamepadRole.Y to ControlRef.button(0x134),
    GamepadRole.BACK to ControlRef.button(0x13a),
    GamepadRole.START to ControlRef.button(0x13b),
    GamepadRole.LEFTSTICK to ControlRef.button(0x13d),
    GamepadRole.RIGHTSTICK to ControlRef.button(0x13e),
    GamepadRole.LEFTSHOULDER to ControlRef.button(0x136),
    GamepadRole.RIGHTSHOULDER to ControlRef.button(0x137),
    GamepadRole.DPUP to ControlRef.half(0x11, -1),
    GamepadRole.DPDOWN to ControlRef.half(0x11, 1),
    GamepadRole.DPLEFT to ControlRef.half(0x10, -1),
    GamepadRole.DPRIGHT to ControlRef.half(0x10, 1),
    GamepadRole.LEFTX to ControlRef.axis(0x00),
    GamepadRole.LEFTY to ControlRef.axis(0x01),
    GamepadRole.RIGHTX to ControlRef.axis(0x03),
    GamepadRole.RIGHTY to ControlRef.axis(0x04),
    GamepadRole.LEFTTRIGGER to ControlRef.half(0x02, 1),
    GamepadRole.RIGHTTRIGGER to ControlRef.half(0x05, 1),
)
