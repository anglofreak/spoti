/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors.
 *
 * Adapted from BitChord (app/src/main/cpp/bitperfect/usb_transport.cpp),
 * Copyright (C) 2026 BitChord Project, whose version is adapted from Mornye
 * (https://github.com/mornyeapp/Mornye), rust_backend/crates/mobile/src/usb_audio/transport.rs,
 * Copyright 2026 zarzet.
 *
 * SPDX-License-Identifier: LGPL-3.0-only
 */

/*
 * Sound straight to a USB DAC, without Android's mixer.
 *
 * Android gives the permission and opens the device. One worker thread here owns libusb, the
 * claimed interfaces, the isochronous transfers that carry the sound and the transfer that asks the
 * DAC for its exact rate. Samples are neither resampled nor scaled below the queue. Requests to the
 * DAC's own controls (its volume) go through the same worker.
 *
 * Which alternate setting fits a song is decided in Kotlin (UsbDescriptors). This side is given the
 * candidates in their order and opens the first one that the device accepts.
 */

#include <jni.h>
#include <libusb.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/resource.h>
#include <time.h>

#include "packet_clock.h"

/* Eight transfers of 4 ms: the worker may be held up for 30 ms before the DAC runs dry. */
#define SLOTS 8
#define TRANSFER_US 4000
#define MOST_PACKETS 32
#define FEEDBACK_US 8000
#define FEEDBACK_PACKETS 8
/* How long nothing but failed packets, or no usable feedback, is accepted. */
#define PATIENCE_MS 2000
#define QUEUE_MS 200
#define CONTROL_TIMEOUT_MS 500

/* The values of one candidate as UsbDescriptors.encode writes them. */
enum {
    CONTROL_INTERFACE, STREAM_INTERFACE, ALTERNATE, IS_UAC2, CLOCK,
    DATA_ADDRESS, DATA_PACKET, DATA_INTERVAL, DATA_RATE_CONTROL,
    FEEDBACK_ADDRESS, FEEDBACK_PACKET, FEEDBACK_INTERVAL,
    RATE, CHANNELS, SUBSLOT, CANDIDATE_VALUES
};

typedef struct {
    struct libusb_transfer *transfer;
    uint8_t *bytes;
    bool pending;    /* libusb has it */
    bool submitted;  /* libusb had it, and what became of it was not looked at yet */
    uint64_t music;  /* frames of the song in it; the rest is silence */
} slot;

enum { REQUEST_NONE, REQUEST_WAITS, REQUEST_RUNS, REQUEST_DONE };

typedef struct output {
    struct output *next;
    int references;

    /* Used by the worker only. */
    libusb_context *context;
    libusb_device_handle *handle;
    int claimed[2];
    int claims;
    bool high_speed;
    uint32_t period_us;
    int packets;
    slot slots[SLOTS];
    slot feedback;
    int feedback_packets;

    /* Fixed once the device is open. */
    jint chosen[CANDIDATE_VALUES];
    int chosen_index;
    size_t frame_bytes;
    pthread_t worker;

    pthread_mutex_t mutex;
    pthread_cond_t changed;
    int fd;
    jint *candidates;
    int candidate_count;
    bool opened;
    bool ended;
    uint8_t *queue;
    size_t queue_size, queue_start, queue_used;
    bool playing;
    bool closed;
    uint64_t frames;
    uint32_t flush_wanted, flush_done;
    char error[160];

    pthread_mutex_t control_turn;
    int request_state;
    bool request_input;
    uint8_t request_code;
    uint16_t request_value, request_index;
    uint8_t request_data[1024];
    uint16_t request_size;
    char request_error[96];
} output;

static int64_t now_ms(void) {
    struct timespec time;
    clock_gettime(CLOCK_MONOTONIC, &time);
    return (int64_t) time.tv_sec * 1000 + time.tv_nsec / 1000000;
}

/* Every function below that can fail returns NULL, or the reason in words. */

static const char *usb_error(int code) {
    return code < 0 ? libusb_error_name(code) : NULL;
}

static const char *control(output *o, bool input, uint8_t request, uint16_t value, uint16_t index, uint8_t *data, uint16_t size, bool endpoint) {
    uint8_t type = (uint8_t) ((input ? LIBUSB_ENDPOINT_IN : LIBUSB_ENDPOINT_OUT) | LIBUSB_REQUEST_TYPE_CLASS |
        (endpoint ? LIBUSB_RECIPIENT_ENDPOINT : LIBUSB_RECIPIENT_INTERFACE));
    int count = libusb_control_transfer(o->handle, type, request, value, index, data, size, CONTROL_TIMEOUT_MS);
    if (count < 0) return usb_error(count);
    return count == size ? NULL : "short answer";
}

static uint32_t little_endian(const uint8_t *bytes, int size) {
    uint32_t value = 0;
    for (int i = 0; i < size; i++) value |= (uint32_t) bytes[i] << (8 * i);
    return value;
}

static void put_little_endian(uint8_t *bytes, int size, uint32_t value) {
    for (int i = 0; i < size; i++) bytes[i] = (uint8_t) (value >> (8 * i));
}

/* Sets the clock source of a USB Audio 2 device. A clock that runs at the rate already is left alone. */
static const char *set_clock(output *o, const jint *c) {
    uint16_t index = (uint16_t) (c[CLOCK] << 8 | c[CONTROL_INTERFACE]);
    uint8_t rate[4];
    if (!control(o, true, 1, 0x100, index, rate, 4, false) && little_endian(rate, 4) == (uint32_t) c[RATE]) return NULL;
    put_little_endian(rate, 4, (uint32_t) c[RATE]);
    const char *error = control(o, false, 1, 0x100, index, rate, 4, false);
    if (error) return error;
    /* A clock that has to lock first answers with the old rate for a moment. */
    for (int attempt = 0; attempt < 6; attempt++) {
        if (attempt) nanosleep(&(struct timespec) { 0, 10000000 }, NULL);
        error = control(o, true, 1, 0x100, index, rate, 4, false);
        if (!error && little_endian(rate, 4) == (uint32_t) c[RATE]) return NULL;
    }
    return error ? error : "the clock keeps another rate";
}

/* Sets the rate of a USB Audio 1 endpoint. Devices that cannot be asked for it are believed. */
static const char *set_endpoint_rate(output *o, const jint *c) {
    uint8_t rate[3];
    put_little_endian(rate, 3, (uint32_t) c[RATE]);
    const char *error = control(o, false, 1, 0x100, (uint16_t) c[DATA_ADDRESS], rate, 3, true);
    if (error) return error;
    if (control(o, true, 0x81, 0x100, (uint16_t) c[DATA_ADDRESS], rate, 3, true)) return NULL;
    return little_endian(rate, 3) == (uint32_t) c[RATE] ? NULL : "the endpoint keeps another rate";
}

static const char *configure(output *o, const jint *c) {
    int interval = c[DATA_INTERVAL];
    if (interval < 1 || interval > 4 || c[DATA_PACKET] <= 0 || c[DATA_PACKET] > 3072) return "unsupported endpoint";
    uint32_t period = (o->high_speed ? 125u : 1000u) << (interval - 1);
    uint64_t most_frames = ((uint64_t) c[RATE] * period + 999999) / 1000000;
    if (most_frames * (uint64_t) (c[CHANNELS] * c[SUBSLOT]) > (uint64_t) c[DATA_PACKET]) return "endpoint too small";
    const int interfaces[2] = { c[CONTROL_INTERFACE], c[STREAM_INTERFACE] };
    for (int i = 0; i < 2; i++) {
        bool held = false;
        for (int j = 0; j < o->claims; j++) held |= o->claimed[j] == interfaces[i];
        if (held) continue;
        const char *error = usb_error(libusb_claim_interface(o->handle, interfaces[i]));
        if (error) return error;
        o->claimed[o->claims++] = interfaces[i];
    }
    memcpy(o->chosen, c, sizeof(o->chosen));
    const char *error = usb_error(libusb_set_interface_alt_setting(o->handle, c[STREAM_INTERFACE], 0));
    if (!error && c[IS_UAC2]) error = set_clock(o, c);
    if (!error) error = usb_error(libusb_set_interface_alt_setting(o->handle, c[STREAM_INTERFACE], c[ALTERNATE]));
    if (!error && !c[IS_UAC2] && c[DATA_RATE_CONTROL]) error = set_endpoint_rate(o, c);
    o->period_us = period;
    return error;
}

/* Gives the interfaces back; Android's own USB audio driver takes them again. */
static void let_go(output *o) {
    if (o->claims == 2 && o->chosen[ALTERNATE] > 0) {
        libusb_set_interface_alt_setting(o->handle, o->chosen[STREAM_INTERFACE], 0);
    }
    while (o->claims > 0) libusb_release_interface(o->handle, o->claimed[--o->claims]);
}

static void LIBUSB_CALL transferred(struct libusb_transfer *transfer) {
    ((slot *) transfer->user_data)->pending = false;
}

static bool make_slot(slot *s, int packets, int packet_bytes) {
    s->transfer = libusb_alloc_transfer(packets);
    s->bytes = calloc((size_t) packets, (size_t) packet_bytes);
    return s->transfer && s->bytes;
}

static void free_slot(slot *s) {
    if (s->transfer) libusb_free_transfer(s->transfer);
    free(s->bytes);
    memset(s, 0, sizeof(*s));
}

static const char *submit(output *o, slot *s, int address, const size_t *lengths, int packets) {
    size_t total = 0;
    for (int i = 0; i < packets; i++) total += lengths[i];
    libusb_fill_iso_transfer(s->transfer, o->handle, (unsigned char) address, s->bytes, (int) total, packets, transferred, s, 0);
    for (int i = 0; i < packets; i++) s->transfer->iso_packet_desc[i].length = (unsigned) lengths[i];
    const char *error = usb_error(libusb_submit_transfer(s->transfer));
    if (error) return error;
    s->pending = s->submitted = true;
    return NULL;
}

static const char *open_device(output *o) {
    /* On Android the permission is the file descriptor; the device tree cannot be searched. */
    struct libusb_init_option option = { .option = LIBUSB_OPTION_NO_DEVICE_DISCOVERY };
    const char *error = usb_error(libusb_init_context(&o->context, &option, 1));
    if (!error) error = usb_error(libusb_wrap_sys_device(o->context, (intptr_t) o->fd, &o->handle));
    if (error) return error;
    o->high_speed = libusb_get_device_speed(libusb_get_device(o->handle)) >= LIBUSB_SPEED_HIGH;
    /* Android's driver is detached from an interface while it is claimed here. */
    libusb_set_auto_detach_kernel_driver(o->handle, 1);
    error = "no candidate";
    for (int i = 0; i < o->candidate_count; i++) {
        error = configure(o, o->candidates + i * CANDIDATE_VALUES);
        if (!error) {
            o->chosen_index = i;
            break;
        }
        let_go(o);
    }
    if (error) return error;
    int packets = (int) (TRANSFER_US / o->period_us);
    o->packets = packets < 1 ? 1 : packets > MOST_PACKETS ? MOST_PACKETS : packets;
    for (int i = 0; i < SLOTS; i++) if (!make_slot(&o->slots[i], o->packets, o->chosen[DATA_PACKET])) return "no memory";
    if (o->chosen[FEEDBACK_ADDRESS] >= 0) {
        int interval = o->chosen[FEEDBACK_INTERVAL];
        interval = interval < 1 ? 1 : interval > 16 ? 16 : interval;
        /* Several answers in one transfer, so the worker is not woken for each of them. */
        uint32_t period = (o->high_speed ? 125u : 1000u) << (interval - 1);
        int count = (int) (FEEDBACK_US / period);
        o->feedback_packets = count < 1 ? 1 : count > FEEDBACK_PACKETS ? FEEDBACK_PACKETS : count;
        if (!make_slot(&o->feedback, o->feedback_packets, o->chosen[FEEDBACK_PACKET])) return "no memory";
    }
    return NULL;
}

static bool any_pending(const output *o) {
    for (int i = 0; i < SLOTS; i++) if (o->slots[i].pending) return true;
    return o->feedback.pending;
}

static const char *events(output *o) {
    struct timeval timeout = { 0, 8000 };
    return usb_error(libusb_handle_events_timeout(o->context, &timeout));
}

/* A cancelled transfer keeps its memory until libusb says that it is over, also after a detach. */
static void drain(output *o) {
    for (int i = 0; i < SLOTS; i++) if (o->slots[i].pending) libusb_cancel_transfer(o->slots[i].transfer);
    if (o->feedback.pending) libusb_cancel_transfer(o->feedback.transfer);
    while (any_pending(o)) events(o);
}

static void close_device(output *o) {
    if (o->context && o->handle) {
        drain(o);
        let_go(o);
        for (int i = 0; i < SLOTS; i++) free_slot(&o->slots[i]);
        free_slot(&o->feedback);
        libusb_close(o->handle);
    }
    if (o->context) libusb_exit(o->context);
    o->handle = NULL;
    o->context = NULL;
}

/* Runs the request that waits, if there is one. Called with the lock held. */
static void serve(output *o) {
    if (o->request_state != REQUEST_WAITS) return;
    o->request_state = REQUEST_RUNS;
    pthread_mutex_unlock(&o->mutex);
    const char *error = control(o, o->request_input, o->request_code, o->request_value, o->request_index, o->request_data, o->request_size, false);
    pthread_mutex_lock(&o->mutex);
    snprintf(o->request_error, sizeof(o->request_error), "%s", error ? error : "");
    o->request_state = REQUEST_DONE;
    pthread_cond_broadcast(&o->changed);
}

/* What became of a transfer that is over: false while not one of its packets was sent. */
static bool sent(const slot *s) {
    if (s->transfer->status != LIBUSB_TRANSFER_COMPLETED) return false;
    for (int i = 0; i < s->transfer->num_iso_packets; i++) {
        if (s->transfer->iso_packet_desc[i].status == LIBUSB_TRANSFER_COMPLETED) return true;
    }
    return false;
}

static void read_feedback(output *o, packet_clock *clock, int64_t *heard_at) {
    const struct libusb_transfer *t = o->feedback.transfer;
    if (t->status != LIBUSB_TRANSFER_COMPLETED) return;
    for (int i = t->num_iso_packets - 1; i >= 0; i--) {
        const struct libusb_iso_packet_descriptor *packet = &t->iso_packet_desc[i];
        if (packet->status != LIBUSB_TRANSFER_COMPLETED || packet->actual_length < 3) continue;
        if (packet_clock_feedback(clock, o->feedback.bytes + i * o->chosen[FEEDBACK_PACKET], packet->actual_length)) {
            *heard_at = now_ms();
            return;
        }
    }
}

/* Takes up to [size] bytes from the queue, whole frames only. Called with the lock held. */
static size_t take(output *o, uint8_t *to, size_t size) {
    size_t count = size < o->queue_used ? size : o->queue_used;
    count -= count % o->frame_bytes;
    size_t first = o->queue_size - o->queue_start;
    if (first > count) first = count;
    memcpy(to, o->queue + o->queue_start, first);
    memcpy(to + first, o->queue, count - first);
    o->queue_start = (o->queue_start + count) % o->queue_size;
    o->queue_used -= count;
    return count;
}

/* Plays until the output is closed. Called with the lock held, and returns with it held. */
static const char *play(output *o) {
    const jint *c = o->chosen;
    packet_clock clock;
    packet_clock_start(&clock, (uint32_t) c[RATE], o->period_us, o->high_speed);
    size_t most_frames = (size_t) c[DATA_PACKET] / o->frame_bytes;
    int64_t sent_at = 0, heard_at = 0;
    bool started = false;
    while (!o->closed) {
        serve(o);
        if (o->flush_wanted != o->flush_done) {
            pthread_mutex_unlock(&o->mutex);
            drain(o);
            pthread_mutex_lock(&o->mutex);
            for (int i = 0; i < SLOTS; i++) o->slots[i].submitted = false;
            o->feedback.submitted = false;
            o->queue_start = o->queue_used = 0;
            o->frames = 0;
            o->flush_done = o->flush_wanted;
            clock.remainder = 0;
            started = false;
            pthread_cond_broadcast(&o->changed);
        }
        int64_t now = now_ms();
        for (int i = 0; i < SLOTS; i++) {
            slot *s = &o->slots[i];
            if (s->pending || !s->submitted) continue;
            s->submitted = false;
            if (s->transfer->status == LIBUSB_TRANSFER_NO_DEVICE) return "USB disconnected";
            /* A packet that was lost is a moment of silence, not the end of the route. */
            if (sent(s)) sent_at = now;
            o->frames += s->music;
        }
        if (o->feedback.submitted && !o->feedback.pending) {
            o->feedback.submitted = false;
            read_feedback(o, &clock, &heard_at);
        }
        if (o->playing) {
            if (!started) sent_at = heard_at = now;
            started = true;
            if (now - sent_at > PATIENCE_MS) return "USB transfers fail";
            if (o->feedback.transfer) {
                if (now - heard_at > PATIENCE_MS) return "no USB feedback";
                if (!o->feedback.pending) {
                    size_t lengths[FEEDBACK_PACKETS];
                    for (int i = 0; i < o->feedback_packets; i++) lengths[i] = (size_t) c[FEEDBACK_PACKET];
                    const char *error = submit(o, &o->feedback, c[FEEDBACK_ADDRESS], lengths, o->feedback_packets);
                    if (error) return error;
                }
            }
            for (int i = 0; i < SLOTS; i++) {
                slot *s = &o->slots[i];
                if (s->pending) continue;
                size_t lengths[MOST_PACKETS], total = 0;
                for (int p = 0; p < o->packets; p++) {
                    lengths[p] = packet_clock_next(&clock, most_frames) * o->frame_bytes;
                    total += lengths[p];
                }
                size_t music = take(o, s->bytes, total);
                memset(s->bytes + music, 0, total - music);
                s->music = music / o->frame_bytes;
                const char *error = submit(o, s, c[DATA_ADDRESS], lengths, o->packets);
                if (error) return error;
            }
        } else {
            started = false;
        }
        if (any_pending(o)) {
            pthread_mutex_unlock(&o->mutex);
            const char *error = events(o);
            pthread_mutex_lock(&o->mutex);
            if (error && strcmp(error, "LIBUSB_ERROR_INTERRUPTED")) return error;
        } else if (!o->playing && !o->closed && o->request_state != REQUEST_WAITS && o->flush_wanted == o->flush_done) {
            /* Paused: nothing wakes the worker until something is wanted of it. */
            pthread_cond_wait(&o->changed, &o->mutex);
        }
    }
    return NULL;
}

static void *work(void *argument) {
    output *o = argument;
    pthread_setname_np(pthread_self(), "Spotishit-DAC");
    /* The priority of Android's own audio threads. Without it, playback only has less reserve. */
    setpriority(PRIO_PROCESS, 0, -16);
    const char *error = open_device(o);
    pthread_mutex_lock(&o->mutex);
    if (!error) {
        o->frame_bytes = (size_t) (o->chosen[SUBSLOT] * o->chosen[CHANNELS]);
        o->queue_size = (size_t) o->chosen[RATE] * QUEUE_MS / 1000 * o->frame_bytes;
        o->queue = malloc(o->queue_size);
        if (!o->queue) error = "no memory";
    }
    if (!error) {
        o->opened = true;
        pthread_cond_broadcast(&o->changed);
        error = play(o);
    }
    if (error) snprintf(o->error, sizeof(o->error), "%s", error);
    o->playing = false;
    pthread_mutex_unlock(&o->mutex);
    close_device(o);
    pthread_mutex_lock(&o->mutex);
    o->ended = true;
    if (o->request_state == REQUEST_WAITS) {
        snprintf(o->request_error, sizeof(o->request_error), "output closed");
        o->request_state = REQUEST_DONE;
    }
    pthread_cond_broadcast(&o->changed);
    pthread_mutex_unlock(&o->mutex);
    return NULL;
}

/* The open outputs. A number that is no longer in the list reaches nothing. */
static pthread_mutex_t outputs_lock = PTHREAD_MUTEX_INITIALIZER;
static output *outputs;

static void fail(JNIEnv *env, const char *format, ...) __attribute__((format(printf, 2, 3)));
static void fail(JNIEnv *env, const char *format, ...) {
    char text[200];
    va_list values;
    va_start(values, format);
    vsnprintf(text, sizeof(text), format, values);
    va_end(values);
    (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/IllegalStateException"), text);
}

static void destroy(output *o) {
    pthread_mutex_destroy(&o->mutex);
    pthread_mutex_destroy(&o->control_turn);
    pthread_cond_destroy(&o->changed);
    free(o->candidates);
    free(o->queue);
    free(o);
}

static void done(output *o) {
    pthread_mutex_lock(&outputs_lock);
    bool last = --o->references == 0;
    pthread_mutex_unlock(&outputs_lock);
    if (last) destroy(o);
}

static output *find(JNIEnv *env, jlong handle) {
    pthread_mutex_lock(&outputs_lock);
    output *o = outputs;
    while (o && (jlong) (intptr_t) o != handle) o = o->next;
    if (o) o->references++;
    pthread_mutex_unlock(&outputs_lock);
    if (!o) fail(env, "USB output closed");
    return o;
}

/* Called with the lock held: whether the worker still plays; otherwise the reason is thrown. */
static bool alive(JNIEnv *env, output *o) {
    if (!o->error[0] && !o->ended && !o->closed) return true;
    fail(env, "%s", o->error[0] ? o->error : "USB output closed");
    return false;
}

#define NATIVE(type, name) JNIEXPORT type JNICALL Java_com_music_spotui_audio_dac_usb_UsbNative_##name

NATIVE(jlong, open)(JNIEnv *env, jobject self, jint fd, jintArray candidates) {
    jsize length = candidates ? (*env)->GetArrayLength(env, candidates) : 0;
    if (length == 0 || length % CANDIDATE_VALUES) {
        fail(env, "no candidate");
        return 0;
    }
    output *o = calloc(1, sizeof(output));
    jint *values = malloc((size_t) length * sizeof(jint));
    if (!o || !values) {
        free(o);
        free(values);
        fail(env, "no memory");
        return 0;
    }
    (*env)->GetIntArrayRegion(env, candidates, 0, length, values);
    o->fd = fd;
    o->candidates = values;
    o->candidate_count = length / CANDIDATE_VALUES;
    o->references = 1;
    pthread_mutex_init(&o->mutex, NULL);
    pthread_mutex_init(&o->control_turn, NULL);
    pthread_cond_init(&o->changed, NULL);
    if (pthread_create(&o->worker, NULL, work, o)) {
        destroy(o);
        fail(env, "no thread");
        return 0;
    }
    pthread_mutex_lock(&o->mutex);
    while (!o->opened && !o->ended) pthread_cond_wait(&o->changed, &o->mutex);
    bool opened = o->opened;
    pthread_mutex_unlock(&o->mutex);
    if (!opened) {
        pthread_join(o->worker, NULL);
        fail(env, "%s", o->error);
        destroy(o);
        return 0;
    }
    pthread_mutex_lock(&outputs_lock);
    o->next = outputs;
    outputs = o;
    pthread_mutex_unlock(&outputs_lock);
    return (jlong) (intptr_t) o;
}

/* Which of the candidates the device took. */
NATIVE(jint, chosen)(JNIEnv *env, jobject self, jlong handle) {
    output *o = find(env, handle);
    if (!o) return -1;
    int index = o->chosen_index;
    done(o);
    return index;
}

/* The frames that the queue holds. */
NATIVE(jint, capacity)(JNIEnv *env, jobject self, jlong handle) {
    output *o = find(env, handle);
    if (!o) return 0;
    jint frames = (jint) (o->queue_size / o->frame_bytes);
    done(o);
    return frames;
}

/* Copies what fits into the queue and returns its bytes, without waiting for room. */
NATIVE(jint, write)(JNIEnv *env, jobject self, jlong handle, jobject buffer, jint offset, jint count) {
    const uint8_t *data = (*env)->GetDirectBufferAddress(env, buffer);
    if (!data || offset < 0 || count < 0 || (jlong) offset + count > (*env)->GetDirectBufferCapacity(env, buffer)) {
        fail(env, "invalid buffer");
        return 0;
    }
    output *o = find(env, handle);
    if (!o) return 0;
    size_t taken = 0;
    pthread_mutex_lock(&o->mutex);
    if (alive(env, o)) {
        size_t room = o->queue_size - o->queue_used;
        taken = (size_t) count < room ? (size_t) count : room;
        taken -= taken % o->frame_bytes;
        size_t end = (o->queue_start + o->queue_used) % o->queue_size;
        size_t first = o->queue_size - end;
        if (first > taken) first = taken;
        memcpy(o->queue + end, data + offset, first);
        memcpy(o->queue, data + offset + first, taken - first);
        o->queue_used += taken;
    }
    pthread_mutex_unlock(&o->mutex);
    done(o);
    return (jint) taken;
}

NATIVE(void, setPlaying)(JNIEnv *env, jobject self, jlong handle, jboolean playing) {
    output *o = find(env, handle);
    if (!o) return;
    pthread_mutex_lock(&o->mutex);
    if (alive(env, o)) {
        o->playing = playing;
        pthread_cond_broadcast(&o->changed);
    }
    pthread_mutex_unlock(&o->mutex);
    done(o);
}

/* Stops, drops what is queued or on its way and starts to count the frames again. */
NATIVE(void, flush)(JNIEnv *env, jobject self, jlong handle) {
    output *o = find(env, handle);
    if (!o) return;
    pthread_mutex_lock(&o->mutex);
    o->playing = false;
    uint32_t wanted = ++o->flush_wanted;
    pthread_cond_broadcast(&o->changed);
    while (o->flush_done != wanted && !o->error[0] && !o->ended && !o->closed) pthread_cond_wait(&o->changed, &o->mutex);
    alive(env, o);
    pthread_mutex_unlock(&o->mutex);
    done(o);
}

/* The frames of the song that the DAC was sent since the last flush, without added silence. */
NATIVE(jlong, frames)(JNIEnv *env, jobject self, jlong handle) {
    output *o = find(env, handle);
    if (!o) return 0;
    pthread_mutex_lock(&o->mutex);
    jlong frames = (jlong) o->frames;
    if (o->error[0]) fail(env, "%s", o->error);
    pthread_mutex_unlock(&o->mutex);
    done(o);
    return frames;
}

/* A class request to the control interface; returns the answer, or what was sent. */
NATIVE(jbyteArray, control)(JNIEnv *env, jobject self, jlong handle, jboolean input, jint request, jint value, jint index, jbyteArray data) {
    jsize size = data ? (*env)->GetArrayLength(env, data) : 0;
    if (size < 1 || size > (jsize) sizeof(((output *) 0)->request_data)) {
        fail(env, "invalid request");
        return NULL;
    }
    output *o = find(env, handle);
    if (!o) return NULL;
    jbyteArray answer = NULL;
    pthread_mutex_lock(&o->control_turn);
    pthread_mutex_lock(&o->mutex);
    if (alive(env, o)) {
        o->request_input = input;
        o->request_code = (uint8_t) request;
        o->request_value = (uint16_t) value;
        o->request_index = (uint16_t) index;
        o->request_size = (uint16_t) size;
        (*env)->GetByteArrayRegion(env, data, 0, size, (jbyte *) o->request_data);
        o->request_state = REQUEST_WAITS;
        pthread_cond_broadcast(&o->changed);
        /* The worker answers every request, also when it ends; a transfer has its own time limit. */
        while (o->request_state != REQUEST_DONE) pthread_cond_wait(&o->changed, &o->mutex);
        o->request_state = REQUEST_NONE;
        if (o->request_error[0]) {
            fail(env, "%s", o->request_error);
        } else {
            answer = (*env)->NewByteArray(env, size);
            if (answer) (*env)->SetByteArrayRegion(env, answer, 0, size, (const jbyte *) o->request_data);
        }
    }
    pthread_mutex_unlock(&o->mutex);
    pthread_mutex_unlock(&o->control_turn);
    done(o);
    return answer;
}

/* Returns after the device was given back, so that Android may close its descriptor. */
NATIVE(void, close)(JNIEnv *env, jobject self, jlong handle) {
    pthread_mutex_lock(&outputs_lock);
    output **link = &outputs;
    while (*link && (jlong) (intptr_t) *link != handle) link = &(*link)->next;
    output *o = *link;
    if (o) *link = o->next;
    pthread_mutex_unlock(&outputs_lock);
    if (!o) return;
    pthread_mutex_lock(&o->mutex);
    o->closed = true;
    pthread_cond_broadcast(&o->changed);
    pthread_mutex_unlock(&o->mutex);
    pthread_join(o->worker, NULL);
    done(o);
}
