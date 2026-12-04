package com.shilapi.xcertplay.hicar

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor

/**
 * Where the samples come from, kept behind an interface for one reason: the uplink has to be testable
 * without a phone and without a microphone.
 *
 * Everything above this line — negotiation, fragmenting, encryption, timestamps — is exercised by a
 * headless test through a fake recorder, which is how a whole class of "only fails in the car"
 * defects gets caught at the desk instead.
 */
internal interface HiCarMicRecorder {
    /** The audio source's name, for the log. */
    val source: String

    /** Starts recording; false when the ROM refuses. */
    fun start(): Boolean

    /** One blocking read of mono 16-bit PCM; bytes read, or a negative value on failure. */
    fun read(into: ByteArray, length: Int): Int

    /** Stops and frees the recorder and any effects. Safe to call twice. */
    fun release()
}

/** Opens the [attempt]-th source for [format]; null when this ROM has no more sources to offer. */
internal fun interface HiCarMicSource {
    fun open(format: HiCarMicFormat, attempt: Int): HiCarMicRecorder?
}

/**
 * `AudioRecord`, in the order that makes sense on a head unit.
 *
 * - `VOICE_COMMUNICATION` first: it is the path a head unit's echo canceller is wired to, which
 *   matters when the phone is playing music through the same speakers while the driver talks.
 * - `VOICE_RECOGNITION` second: it bypasses the call processing (no AGC, no noise gate), which is
 *   what a speech recogniser wants; DiPlay uses it for Siri on these units, and on some ROMs it is
 *   the only source that is not muted while the car is in its phone state.
 * - `MIC` last: universally present, but on some units it is muted in the car's phone state.
 *
 * Capture is always mono. Some units only expose the array as mono at 48 kHz, and a stereo request
 * is served by duplicating the samples, which keeps the byte count the phone expects.
 */
internal class HiCarAudioRecordSource : HiCarMicSource {
    override fun open(format: HiCarMicFormat, attempt: Int): HiCarMicRecorder? {
        val (source, name) = SOURCES.getOrNull(attempt) ?: return null
        val minimum = AudioRecord.getMinBufferSize(
            format.sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minimum <= 0) return null
        val bufferBytes = maxOf(minimum * 2, format.chunkBytes * 4)
        val record = runCatching {
            @Suppress("MissingPermission")
            AudioRecord(
                source,
                format.sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes,
            )
        }.getOrNull() ?: return null
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record.release() }
            return null
        }
        val echo = if (source == MediaRecorder.AudioSource.VOICE_COMMUNICATION) echoCanceler(record.audioSessionId) else null
        val noise = if (source == MediaRecorder.AudioSource.VOICE_COMMUNICATION) noiseSuppressor(record.audioSessionId) else null
        return AudioRecordRecorder(record, name, echo, noise)
    }

    private class AudioRecordRecorder(
        private val record: AudioRecord,
        override val source: String,
        private val echo: AcousticEchoCanceler?,
        private val noise: NoiseSuppressor?,
    ) : HiCarMicRecorder {
        private var released = false

        override fun start(): Boolean {
            runCatching { record.startRecording() }.onFailure { return false }
            return record.recordingState == AudioRecord.RECORDSTATE_RECORDING
        }

        override fun read(into: ByteArray, length: Int): Int =
            runCatching { record.read(into, 0, length) }.getOrDefault(-1)

        override fun release() {
            if (released) return
            released = true
            runCatching { record.stop() }
            runCatching { echo?.release() }
            runCatching { noise?.release() }
            runCatching { record.release() }
        }
    }

    private companion object {
        /** Echo cancel and noise suppression, for the log: null means the ROM did not offer it. */
        fun echoCanceler(session: Int): AcousticEchoCanceler? = runCatching {
            if (!AcousticEchoCanceler.isAvailable()) return null
            AcousticEchoCanceler.create(session)?.takeIf { effect -> runCatching { effect.enabled = true }.isSuccess }
        }.getOrNull()

        fun noiseSuppressor(session: Int): NoiseSuppressor? = runCatching {
            if (!NoiseSuppressor.isAvailable()) return null
            NoiseSuppressor.create(session)?.takeIf { effect -> runCatching { effect.enabled = true }.isSuccess }
        }.getOrNull()

        val SOURCES = listOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION to "VOICE_COMMUNICATION",
            MediaRecorder.AudioSource.VOICE_RECOGNITION to "VOICE_RECOGNITION",
            MediaRecorder.AudioSource.MIC to "MIC",
        )
    }
}
