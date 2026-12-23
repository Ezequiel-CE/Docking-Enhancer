// WiFi: joins the network, and passes each datagram to main.c.
#pragma once

#include <stdbool.h>
#include <stddef.h>

#define PAD_NET_PORT 36028

// Loads the radio's firmware, which takes a good part of a second: call it before USB starts.
bool pad_net_init(void);

// Call it from the main loop: orders arrive inside it, never from an interrupt.
void pad_net_poll(void);

// Implemented by main.c: acts on one order and writes the answer.
void pad_net_on_order(const char *text, char *answer, size_t size);
