// The orders the PC sends over WiFi, one per datagram: "<seq> <order>". No SDK includes.
//   state <buttons, hex> <lt> <rt> <lx> <ly> <rx> <ry>   every control at once
//   unplug | plug                                        leave and rejoin the USB bus
//   status
// Each order says how things must be, not what to change, so a repeated datagram does no harm.
#pragma once

#include <stdbool.h>
#include <stdint.h>

#include "xinput_proto.h"

enum pad_order { ORDER_STATE, ORDER_UNPLUG, ORDER_PLUG, ORDER_STATUS };

struct pad_command {
    uint32_t seq;
    enum pad_order order;
    struct xinput_state state;  // ORDER_STATE only
};

// false for anything malformed or out of range, leaving *out unspecified.
bool pad_command_parse(const char *text, struct pad_command *out);

// Whether seq comes after last, across the wrap: a datagram the network delayed must not undo a newer one.
bool pad_command_is_newer(uint32_t seq, uint32_t last);
