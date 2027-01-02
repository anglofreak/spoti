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
package com.music.spotui.recognize

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import com.music.spotui.wear.shared.RecognitionSignature

/** Sound that a [SongListener] hears: mono samples of 16 bits at [RecognitionSignature.SAMPLE_RATE]. */
internal interface SoundSource {
    /** Starts to listen. False when there is nothing to listen with. */
    fun open(): Boolean

    /** Fills [into] with the next samples, waiting for them, and returns how many there are; 0 or less when no more will come. */
    fun read(into: ShortArray): Int

    /** Whether the system hands out silence now, because the sound goes to another app or was switched off for all. */
    fun isWithheld(): Boolean = false

    /** Stops to listen. May be called more than once, and without [open]. */
    fun close()
}

/**
 * The phone's microphone. It records without a preferred device and without a change of the audio
 * mode, so where music sounds stays as it is. Nothing of the sound is stored. The permission to
 * record has to be there.
 */
internal class Microphone : SoundSource {
    private var record: AudioRecord? = null

    @SuppressLint("MissingPermission")
    override fun open(): Boolean {
        val rate = RecognitionSignature.SAMPLE_RATE
        val least = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (least <= 0) return false
        val made = runCatching {
            // Room for a second of sound, for when the phone is busy.
            AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(least, rate * 2))
        }.getOrNull() ?: return false
        record = made
        val started = made.state == AudioRecord.STATE_INITIALIZED && runCatching {
            made.startRecording()
            made.recordingState == AudioRecord.RECORDSTATE_RECORDING
        }.getOrDefault(false)
        if (!started) close()
        return started
    }

    override fun read(into: ShortArray): Int = record?.read(into, 0, into.size) ?: 0

    override fun isWithheld(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && record?.activeRecordingConfiguration?.isClientSilenced == true

    override fun close() {
        val open = record ?: return
        record = null
        runCatching { open.stop() }
        open.release()
    }
}
