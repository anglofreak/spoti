/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors.
 *
 * Adapted from BitChord (app/src/main/cpp/bitperfect/exclusive_output.cpp),
 * Copyright (C) 2026 BitChord Project, whose version is adapted from Mornye
 * (https://github.com/mornyeapp/Mornye), android/app/src/main/cpp/native_audio.cpp,
 * Copyright 2026 zarzet.
 *
 * SPDX-License-Identifier: LGPL-3.0-only
 */

/*
 * Sound through an exclusive AAudio stream, for players with a DAC of their own. Exclusive is only
 * a request: Android may answer with a shared stream, which is mixed. A stream is kept only when
 * the sharing mode, rate, channels, format and device are exactly those that were asked for.
 */

#include <aaudio/AAudio.h>
#include <dlfcn.h>
#include <jni.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

/* Names of later API levels than the oldest Android the app runs on. */
#define FORMAT_I16 1
#define FORMAT_FLOAT 2
#define FORMAT_I24 3
#define FORMAT_I32 4
#define USAGE_MEDIA 1
#define CONTENT_MUSIC 2

#define WAIT_NS 2000000000LL

typedef struct output {
    struct output *next;
    int references;
    AAudioStream *stream;
    int bits, frame_bytes;
    bool is_float;
    /* One writer, the playback thread, and one reader, the callback of the stream. */
    uint8_t *ring;
    uint64_t size;
    _Atomic uint64_t read, written, music;
    /* Where the stream was when the last frame of the song went into it. */
    _Atomic int64_t music_end;
    int64_t asked, base;
    atomic_bool lost;
} output;

static aaudio_data_callback_result_t fill(AAudioStream *stream, void *data, void *audio, int32_t frames) {
    output *o = data;
    uint64_t read = atomic_load_explicit(&o->read, memory_order_relaxed);
    uint64_t wanted = (uint64_t) frames * o->frame_bytes;
    uint64_t count = atomic_load_explicit(&o->written, memory_order_acquire) - read;
    if (count > wanted) count = wanted;
    uint64_t start = read % o->size, first = o->size - start;
    if (first > count) first = count;
    memcpy(audio, o->ring + start, first);
    memcpy((uint8_t *) audio + first, o->ring, count - first);
    memset((uint8_t *) audio + count, 0, wanted - count);
    atomic_store_explicit(&o->read, read + count, memory_order_release);
    if (count) {
        atomic_fetch_add_explicit(&o->music, count / o->frame_bytes, memory_order_relaxed);
        atomic_store_explicit(&o->music_end, o->base + o->asked + (int64_t) (count / o->frame_bytes), memory_order_release);
    }
    o->asked += frames;
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

static void broken(AAudioStream *stream, void *data, aaudio_result_t error) {
    atomic_store(&((output *) data)->lost, true);
}

static bool open_as(output *o, int rate, int channels, int device, int format) {
    AAudioStreamBuilder *builder;
    if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK) return false;
    AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
    AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_EXCLUSIVE);
    AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setSampleRate(builder, rate);
    AAudioStreamBuilder_setChannelCount(builder, channels);
    AAudioStreamBuilder_setFormat(builder, format);
    AAudioStreamBuilder_setDeviceId(builder, device);
    AAudioStreamBuilder_setDataCallback(builder, fill, o);
    AAudioStreamBuilder_setErrorCallback(builder, broken, o);
    void (*set)(AAudioStreamBuilder *, int32_t) = (void (*)(AAudioStreamBuilder *, int32_t)) dlsym(RTLD_DEFAULT, "AAudioStreamBuilder_setUsage");
    if (set) set(builder, USAGE_MEDIA);
    set = (void (*)(AAudioStreamBuilder *, int32_t)) dlsym(RTLD_DEFAULT, "AAudioStreamBuilder_setContentType");
    if (set) set(builder, CONTENT_MUSIC);
    aaudio_result_t result = AAudioStreamBuilder_openStream(builder, &o->stream);
    AAudioStreamBuilder_delete(builder);
    if (result != AAUDIO_OK) {
        o->stream = NULL;
        return false;
    }
    if (AAudioStream_getSharingMode(o->stream) == AAUDIO_SHARING_MODE_EXCLUSIVE &&
        AAudioStream_getSampleRate(o->stream) == rate && AAudioStream_getChannelCount(o->stream) == channels &&
        AAudioStream_getFormat(o->stream) == format && AAudioStream_getDeviceId(o->stream) == device) {
        return true;
    }
    AAudioStream_close(o->stream);
    o->stream = NULL;
    return false;
}

static pthread_mutex_t outputs_lock = PTHREAD_MUTEX_INITIALIZER;
static output *outputs;

static void fail(JNIEnv *env, const char *text) {
    (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/IllegalStateException"), text);
}

static void done(output *o) {
    pthread_mutex_lock(&outputs_lock);
    bool last = --o->references == 0;
    pthread_mutex_unlock(&outputs_lock);
    if (!last) return;
    /* The callback has returned for the last time once the stream is closed. */
    if (o->stream) AAudioStream_close(o->stream);
    free(o->ring);
    free(o);
}

/* The output of [handle], if it still plays; otherwise the reason is thrown. */
static output *find(JNIEnv *env, jlong handle) {
    pthread_mutex_lock(&outputs_lock);
    output *o = outputs;
    while (o && (jlong) (intptr_t) o != handle) o = o->next;
    if (o) o->references++;
    pthread_mutex_unlock(&outputs_lock);
    if (!o) {
        fail(env, "output closed");
        return NULL;
    }
    if (atomic_load(&o->lost) || AAudioStream_getState(o->stream) == AAUDIO_STREAM_STATE_DISCONNECTED) {
        done(o);
        fail(env, "output disconnected");
        return NULL;
    }
    return o;
}

/* Waits until the stream has left the state [from]. */
static bool leave(output *o, aaudio_stream_state_t from) {
    aaudio_stream_state_t next = from;
    return AAudioStream_waitForStateChange(o->stream, from, &next, WAIT_NS) == AAUDIO_OK;
}

static bool pause_stream(output *o) {
    aaudio_stream_state_t state = AAudioStream_getState(o->stream);
    if (state != AAUDIO_STREAM_STATE_STARTED && state != AAUDIO_STREAM_STATE_STARTING) return true;
    return AAudioStream_requestPause(o->stream) == AAUDIO_OK && leave(o, AAUDIO_STREAM_STATE_PAUSING);
}

#define NATIVE(type, name) JNIEXPORT type JNICALL Java_com_music_spotui_audio_dac_BuiltInNative_##name

NATIVE(jlong, open)(JNIEnv *env, jobject self, jint rate, jint channels, jint bits, jint device) {
    output *o = calloc(1, sizeof(output));
    if (!o) {
        fail(env, "no memory");
        return 0;
    }
    /* The narrowest format that holds the song. A float holds 24 bits exactly. */
    static const int formats[] = { FORMAT_I16, FORMAT_I24, FORMAT_I32, FORMAT_FLOAT };
    static const int holds[] = { 16, 24, 32, 24 }, stored[] = { 16, 24, 32, 32 };
    for (int i = 0; i < 4 && !o->stream; i++) {
        if (holds[i] < bits) continue;
        o->bits = stored[i];
        o->is_float = formats[i] == FORMAT_FLOAT;
        o->frame_bytes = channels * stored[i] / 8;
        o->size = (uint64_t) (rate / 4) * o->frame_bytes;
        free(o->ring);
        o->ring = malloc(o->size);
        if (o->ring) open_as(o, rate, channels, device, formats[i]);
    }
    o->references = 1;
    if (!o->stream) {
        done(o);
        fail(env, "no exclusive stream");
        return 0;
    }
    pthread_mutex_lock(&outputs_lock);
    o->next = outputs;
    outputs = o;
    pthread_mutex_unlock(&outputs_lock);
    return (jlong) (intptr_t) o;
}

NATIVE(jint, bits)(JNIEnv *env, jobject self, jlong handle) {
    output *o = find(env, handle);
    if (!o) return 0;
    int bits = o->bits;
    done(o);
    return bits;
}

NATIVE(jint, capacity)(JNIEnv *env, jobject self, jlong handle) {
    output *o = find(env, handle);
    if (!o) return 0;
    jint frames = (jint) (o->size / o->frame_bytes);
    done(o);
    return frames;
}

/* Copies what fits and returns its bytes, without waiting for room. */
NATIVE(jint, write)(JNIEnv *env, jobject self, jlong handle, jobject buffer, jint offset, jint count) {
    const uint8_t *data = (*env)->GetDirectBufferAddress(env, buffer);
    if (!data || offset < 0 || count < 0 || (jlong) offset + count > (*env)->GetDirectBufferCapacity(env, buffer)) {
        fail(env, "invalid buffer");
        return 0;
    }
    output *o = find(env, handle);
    if (!o) return 0;
    uint64_t written = atomic_load_explicit(&o->written, memory_order_relaxed);
    uint64_t room = o->size - (written - atomic_load_explicit(&o->read, memory_order_acquire));
    uint64_t taken = (uint64_t) count < room ? (uint64_t) count : room;
    taken -= taken % o->frame_bytes;
    for (uint64_t at = 0; at < taken;) {
        uint64_t to = (written + at) % o->size, run = taken - at;
        if (run > o->size - to) run = o->size - to;
        if (o->is_float) {
            /* Left-aligned samples of at most 24 bits, which a float holds without rounding. */
            for (uint64_t i = 0; i < run; i += 4) {
                int32_t sample;
                memcpy(&sample, data + offset + at + i, 4);
                float value = (float) sample * (1.0f / 2147483648.0f);
                memcpy(o->ring + to + i, &value, 4);
            }
        } else {
            memcpy(o->ring + to, data + offset + at, run);
        }
        at += run;
    }
    atomic_store_explicit(&o->written, written + taken, memory_order_release);
    done(o);
    return (jint) taken;
}

NATIVE(void, start)(JNIEnv *env, jobject self, jlong handle) {
    output *o = find(env, handle);
    if (!o) return;
    if (AAudioStream_requestStart(o->stream) != AAUDIO_OK) fail(env, "output did not start");
    done(o);
}

/* Keeps what is queued; start goes on from there. */
NATIVE(void, pause)(JNIEnv *env, jobject self, jlong handle) {
    output *o = find(env, handle);
    if (!o) return;
    if (!pause_stream(o)) fail(env, "output did not pause");
    done(o);
}

NATIVE(void, flush)(JNIEnv *env, jobject self, jlong handle) {
    output *o = find(env, handle);
    if (!o) return;
    /* The callback has to be over before its ring and its counts are emptied. */
    bool ok = pause_stream(o);
    if (ok && AAudioStream_getState(o->stream) == AAUDIO_STREAM_STATE_PAUSED) {
        ok = AAudioStream_requestFlush(o->stream) == AAUDIO_OK && leave(o, AAUDIO_STREAM_STATE_FLUSHING);
    }
    if (ok) {
        atomic_store(&o->read, 0);
        atomic_store(&o->written, 0);
        atomic_store(&o->music, 0);
        o->base = AAudioStream_getFramesWritten(o->stream);
        o->asked = 0;
        atomic_store(&o->music_end, o->base);
    } else {
        fail(env, "output did not stop");
    }
    done(o);
}

/* The frames of the song that were heard since the last flush, without added silence. */
NATIVE(jlong, frames)(JNIEnv *env, jobject self, jlong handle) {
    output *o = find(env, handle);
    if (!o) return 0;
    int64_t presented = 0, time = 0, heard = 0;
    /* There is no time stamp before the first burst has been played. */
    if (AAudioStream_getTimestamp(o->stream, CLOCK_MONOTONIC, &presented, &time) == AAUDIO_OK) {
        int64_t waiting = atomic_load(&o->music_end) - presented;
        heard = (int64_t) atomic_load(&o->music) - (waiting > 0 ? waiting : 0);
    }
    done(o);
    return heard > 0 ? heard : 0;
}

NATIVE(void, close)(JNIEnv *env, jobject self, jlong handle) {
    pthread_mutex_lock(&outputs_lock);
    output **link = &outputs;
    while (*link && (jlong) (intptr_t) *link != handle) link = &(*link)->next;
    output *o = *link;
    if (o) *link = o->next;
    pthread_mutex_unlock(&outputs_lock);
    if (o) done(o);
}
