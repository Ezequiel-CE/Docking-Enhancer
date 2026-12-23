// TinyUSB class driver for the Xbox 360 vendor interface; TinyUSB has none of its own.
#pragma once

#include <stdbool.h>
#include <stdint.h>

#include "xinput_proto.h"

// Queues a report. false while the last one is in flight or the pad is not configured.
bool xinput_send(const struct xinput_state *s);

// Implemented by main.c; called from tud_task().
void xinput_on_rumble(uint8_t strong, uint8_t weak);
