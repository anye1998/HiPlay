package com.shilapi.xcertplay.hicar

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import java.io.Closeable

/**
 * AAC-LC for the uplink, used only when the phone asked for it.
 *
 * A phone that ignores our `2102` and asks for `Codec=0` (AAC) cannot play a PCM stream, so this has
 * to exist for the "microphone works with any phone" case. It is synchronous on the capture thread:
 * one `encode` per 20 ms block, drain what is ready, hand each ADTS-wrapped frame to [sink].
 *
 * If the ROM has no AAC encoder the constructor throws, and the caller reports a microphone that
 * cannot open — never a session that dies.
 *
 * Ported from `MicAacEncoder` in GGBondLab/OpenHC (GPL-3.0-only).
 */
internal class HiCarMicAacEncoder(
    private val sampleRate: Int,
    private val channels: Int,
    /**
     * The largest frame that still fits one encrypted record, ADTS header included. The record
     * envelope is `0xAB ‖ length ‖ IV16 ‖ ciphertext` and the cipher refuses a record at 1400 bytes,
     * so the RTP packet has to stay under 1372; a frame over this is dropped rather than thrown,
     * because throwing here would end the uplink for the whole session.
     */
    private val maxFrameBytes: Int = 1_360,
    private val sink: (ByteArray) -> Unit,
) : Closeable {
    private val codec: MediaCodec = MediaCodec.createEncoderByType(MIME)
    private val info = MediaCodec.BufferInfo()
    private var presentationUs = 0L

    @Volatile private var closed = false

    /** Input blocks taken, blocks dropped because the queue was full, and frames handed out. */
    var chunks = 0L
        private set
    var dropped = 0L
        private set
    var frames = 0L
        private set

    /** 32 kbps per channel up to 16 kHz, 64 kbps above it: what a voice link needs, no more. */
    val bitrate: Int = channels * (if (sampleRate <= LOW_RATE_LIMIT) LOW_BITRATE else HIGH_BITRATE)

    init {
        try {
            val format = MediaFormat.createAudioFormat(MIME, sampleRate, channels)
            format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_INPUT_BYTES)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        } catch (failure: RuntimeException) {
            runCatching { codec.release() }
            throw failure
        }
    }

    /** Takes one block of 16-bit little-endian interleaved PCM and emits whatever frames are ready. */
    fun encode(pcm: ByteArray, length: Int) {
        if (closed) return
        val index = codec.dequeueInputBuffer(INPUT_TIMEOUT_US)
        if (index >= 0) {
            val buffer = codec.getInputBuffer(index)
            if (buffer == null) {
                dropped++
            } else {
                buffer.clear()
                val usable = minOf(length, buffer.remaining())
                buffer.put(pcm, 0, usable)
                codec.queueInputBuffer(index, 0, usable, presentationUs, 0)
                presentationUs += usable.toLong() / (channels * 2) * 1_000_000L / sampleRate
                chunks++
            }
        } else {
            dropped++
        }
        drain()
    }

    /**
     * Flushes the encoder at the end of a capture: one empty input marked end-of-stream, then drain
     * until the codec reports it too.
     *
     * Without this the last frames stay inside MediaCodec, and — worth knowing — an encoder that
     * primes its look-ahead emits **nothing at all** until it sees end-of-stream, which is how a
     * perfectly working AAC path can look broken in a three-block test.
     */
    fun finish() {
        if (closed) return
        val index = codec.dequeueInputBuffer(INPUT_TIMEOUT_US)
        if (index >= 0) {
            codec.queueInputBuffer(index, 0, 0, presentationUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        }
        var guard = 0
        while (guard++ < MAX_FLUSH_STEPS) {
            val ready = codec.dequeueOutputBuffer(info, INPUT_TIMEOUT_US)
            if (ready == MediaCodec.INFO_TRY_AGAIN_LATER) continue
            if (ready < 0) continue
            emit(ready)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
        }
    }

    private fun drain() {
        while (true) {
            val index = codec.dequeueOutputBuffer(info, 0)
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) return
            // Format-change and buffer-change notices carry no samples.
            if (index < 0) continue
            emit(index)
        }
    }

    /** Wraps one encoded output in ADTS and hands it to the sink. */
    private fun emit(index: Int) {
        val buffer = codec.getOutputBuffer(index)
        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
        if (buffer != null && !config && info.size > 0) {
            val total = HiCarMicAdts.HEADER_BYTES + info.size
            if (total > maxFrameBytes) {
                dropped++
            } else {
                val frame = ByteArray(total)
                if (HiCarMicAdts.write(frame, 0, sampleRate, channels, info.size)) {
                    buffer.position(info.offset)
                    buffer.get(frame, HiCarMicAdts.HEADER_BYTES, info.size)
                    frames++
                    sink(frame)
                } else {
                    dropped++
                }
            }
        }
        codec.releaseOutputBuffer(index, false)
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }

    override fun toString(): String = "AAC-LC $sampleRate Hz ${if (channels == 1) "mono" else "$channels ch"}, ${bitrate / 1000} kbps"

    private companion object {
        const val MIME = MediaFormat.MIMETYPE_AUDIO_AAC
        const val INPUT_TIMEOUT_US = 10_000L
        const val MAX_INPUT_BYTES = 16_384

        /** Bounds the flush loop: an encoder that never reports end-of-stream must not hang teardown. */
        const val MAX_FLUSH_STEPS = 64
        const val LOW_RATE_LIMIT = 16_000
        const val LOW_BITRATE = 32_000
        const val HIGH_BITRATE = 64_000
    }
}
