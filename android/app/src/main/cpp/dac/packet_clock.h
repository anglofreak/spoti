/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors.
 *
 * Adapted from BitChord (app/src/main/cpp/bitperfect/iso_packet_policy.h), Copyright (C) 2026 BitChord Project,
 * whose version is adapted from Mornye (https://github.com/mornyeapp/Mornye),
 * rust_backend/crates/mobile/src/usb_audio/descriptors.rs, Copyright 2026 zarzet.
 *
 * SPDX-License-Identifier: LGPL-3.0-only
 */

/*
 * How many frames go into each isochronous packet, free of libusb so that a test on any computer
 * can check it (tools/usb/tests/packet_clock_check.c).
 */
#ifndef SPOTISHIT_PACKET_CLOCK_H
#define SPOTISHIT_PACKET_CLOCK_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

/*
 * Frames per packet at the nominal rate, or at the rate the DAC's feedback endpoint asks for.
 * A rate that does not divide evenly (44.1 kHz in packets of 1 ms) leaves a remainder that is
 * carried on, so the count over any length of time is exact.
 */
typedef struct {
    double nominal;
    double frames;
    double remainder;
    uint32_t microframes;
} packet_clock;

static inline void packet_clock_start(packet_clock *clock, uint32_t rate, uint32_t period_us, bool high_speed) {
    clock->nominal = (double) rate * period_us / 1000000.0;
    clock->frames = clock->nominal;
    clock->remainder = 0;
    clock->microframes = period_us / (high_speed ? 125u : 1000u);
}

/*
 * Takes a value of the feedback endpoint: frames per (micro)frame, three bytes with 14 bits after
 * the point at full speed and four bytes with 16 at high speed. Some DACs use the other scale, so
 * the value is first moved by powers of two to where the nominal rate lies, as Linux does. A value
 * more than 2 % from nominal is not used; the rate then stays as it is.
 */
static inline bool packet_clock_feedback(packet_clock *clock, const uint8_t *bytes, size_t size) {
    uint32_t raw;
    if (size == 3) raw = bytes[0] | (uint32_t) bytes[1] << 8 | (uint32_t) bytes[2] << 16;
    else if (size == 4) raw = bytes[0] | (uint32_t) bytes[1] << 8 | (uint32_t) bytes[2] << 16 | (uint32_t) bytes[3] << 24;
    else return false;
    if (raw == 0) return false;
    double frames = raw / 65536.0 * clock->microframes;
    while (frames < clock->nominal * 0.75) frames *= 2;
    while (frames >= clock->nominal * 1.5) frames /= 2;
    double difference = frames - clock->nominal;
    if (difference < 0) difference = -difference;
    if (difference > clock->nominal * 0.02) return false;
    clock->frames = frames;
    return true;
}

/* The frames of the next packet, at most [most]. What does not fit goes into the packets after it. */
static inline size_t packet_clock_next(packet_clock *clock, size_t most) {
    clock->remainder += clock->frames;
    size_t frames = (size_t) clock->remainder;
    if (frames > most) frames = most;
    clock->remainder -= (double) frames;
    return frames;
}

#endif
