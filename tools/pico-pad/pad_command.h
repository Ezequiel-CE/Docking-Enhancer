// The orders the PC sends over WiFi, one per datagram: "<seq> <order>". No SDK includes.
//   state <buttons, hex> <lt> <rt> <lx> <ly> <rx> <ry>   every control at once
//         [<x1> <y1> <x2> <y2>]                        and two fingers on the touchpad, -1 -1 for none
//   battery auto | <0..10> used|charging|full          tenths; stays until changed, whatever the mode
//   unplug | plug                                        leave and rejoin the USB bus, or the air
//   mode <name>                                          which controller to pose as; see pad_mode.c
//   pair                                                 over Bluetooth: forget the host, wait for a new one
//   bootsel                                              restart ready to be flashed
//   status
// Each order says how things must be, not what to change, so a repeated datagram does no harm.
#pragma once

#include <stdbool.h>
#include <stdint.h>

#include "pad_mode.h"

enum pad_order { ORDER_STATE, ORDER_UNPLUG, ORDER_PLUG, ORDER_MODE, ORDER_PAIR, ORDER_BATTERY, ORDER_BOOTSEL, ORDER_STATUS };

struct pad_command {
    uint32_t seq;
    enum pad_order order;
    struct pad_state state;       // ORDER_STATE; ORDER_BATTERY fills in only its battery
    const struct pad_mode *mode;  // ORDER_MODE only
};

// false for anything malformed or out of range, leaving *out unspecified.
bool pad_command_parse(const char *text, struct pad_command *out);

// Whether seq comes after last, across the wrap: a datagram the network delayed must not undo a newer one.
bool pad_command_is_newer(uint32_t seq, uint32_t last);
