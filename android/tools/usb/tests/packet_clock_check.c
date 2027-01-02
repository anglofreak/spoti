/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */

/* Checks app/src/main/cpp/dac/packet_clock.h on the computer; run by tools/usb/build.sh check. */

#include <math.h>
#include <stdio.h>
#include <string.h>

#include "packet_clock.h"

static int failures;

static void check(bool ok, const char *what) {
    printf("%s  %s\n", ok ? "ok  " : "FAIL", what);
    if (!ok) failures++;
}

static uint64_t frames_in(packet_clock *clock, int packets, size_t most) {
    uint64_t sum = 0;
    for (int i = 0; i < packets; i++) sum += packet_clock_next(clock, most);
    return sum;
}

static void put(uint8_t *bytes, int size, uint32_t value) {
    for (int i = 0; i < size; i++) bytes[i] = (uint8_t) (value >> (8 * i));
}

int main(void) {
    packet_clock clock;
    uint8_t value[4];

    packet_clock_start(&clock, 44100, 1000, false);
    check(frames_in(&clock, 10000, 1000) == 441000, "44.1 kHz in packets of 1 ms is exact over 10 s");
    packet_clock_start(&clock, 192000, 125, true);
    check(packet_clock_next(&clock, 1000) == 24, "192 kHz has 24 frames in 125 us");
    packet_clock_start(&clock, 48000, 1000, false);
    check(frames_in(&clock, 1000, 48) == 48000, "a packet of exactly the nominal size is enough");

    packet_clock_start(&clock, 48000, 1000, false);
    put(value, 3, (uint32_t) (48.1 * 16384));
    check(packet_clock_feedback(&clock, value, 3) && fabs(clock.frames - 48.1) < 0.001, "full speed feedback, 10.14");
    packet_clock_start(&clock, 96000, 125, true);
    put(value, 4, (uint32_t) (12.01 * 65536));
    check(packet_clock_feedback(&clock, value, 4) && fabs(clock.frames - 12.01) < 0.001, "high speed feedback, 16.16");
    packet_clock_start(&clock, 96000, 500, true);
    check(packet_clock_feedback(&clock, value, 4) && fabs(clock.frames - 48.04) < 0.001, "feedback per microframe, packets of 500 us");
    packet_clock_start(&clock, 96000, 125, true);
    put(value, 4, (uint32_t) (12.01 * 16384));
    check(packet_clock_feedback(&clock, value, 4) && fabs(clock.frames - 12.01) < 0.001, "feedback in the other scale");
    packet_clock_start(&clock, 96000, 125, true);
    put(value, 4, 13u << 16);
    check(!packet_clock_feedback(&clock, value, 4) && clock.frames == 12, "a rate 8 % off is not used");
    memset(value, 0, 4);
    check(!packet_clock_feedback(&clock, value, 4) && !packet_clock_feedback(&clock, value, 2), "an empty answer is not used");

    packet_clock_start(&clock, 48000, 1000, false);
    put(value, 3, (uint32_t) (48.5 * 16384));
    packet_clock_feedback(&clock, value, 3);
    bool fits = true;
    for (int i = 0; i < 1000; i++) fits &= packet_clock_next(&clock, 48) <= 48;
    check(fits, "no packet is larger than the endpoint takes");
    return failures ? 1 : 0;
}
