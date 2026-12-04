package com.shilapi.xcertplay.hicar

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Arrays

/**
 * The car's microphone, sent to the phone over the TCP connection the phone opens.
 *
 * This is the shape OpenHC implements and the shape this head unit's phones actually use
 * (2026-12-04): the microphone is **not** a stream we push at a UDP port. In the `mic1` exchange the
 * phone asks, we answer with a listening port, and the phone dials in; everything after that is
 * written to that socket.
 *
 * The format is the phone's, not ours: `2102` suggests 16 kHz mono PCM, and a phone that asks for
 * something else in `ParaAudio` gets that instead, including AAC-LC. Sending PCM to a phone that
 * asked for AAC is indistinguishable, from the driver's seat, from a microphone that failed.
 *
 * Capture itself is a mono `AudioRecord`; a stereo request is served by duplicating samples. Every
 * source is tried in turn, and two seconds into a capture [HiCarMicCaptureWatch] checks whether the
 * recorder is keeping up and producing anything but zeros — the two ways a head unit microphone
 * fails while looking perfectly healthy from the API.
 *
 * Off unless the caller says it is allowed: recording is a permission and a privacy decision. The
 * buffers are wiped for the same reason.
 *
 * Ported from `MicSession` / `MicPacketizer` / `MicCapture` in GGBondLab/OpenHC (GPL-3.0-only);
 * the capture verdict follows DiPlay's `MicrophoneCaptureCheck`.
 */
internal interface HiCarMicEndpoint {
    /** The listening port, or 0 before [open]. */
    val port: Int

    /** Whether this build and this switch still permit recording. */
    val allowed: Boolean

    /** Opens the port the phone is told to connect to; returns it. Throws if it cannot. */
    fun open(format: HiCarMicFormat): Int

    /** The phone restated its format mid-session: capture restarts, the connection stays. */
    fun reformat(format: HiCarMicFormat)

    /** Stops capture and releases the port; safe to call from any thread, any number of times. */
    fun stop()
}

internal class HiCarMicrophone(
    owner: String,
    sessionKey: ByteArray,
    private val active: () -> Boolean,
    private val onLog: (String) -> Unit,
    private val source: HiCarMicSource = HiCarAudioRecordSource(),
) : AutoCloseable, HiCarMicEndpoint {
    private val cipher = HiCarRecordCipher(sessionKey)
    private val ownerAddress: InetAddress = InetAddress.getByName(owner)

    @Volatile private var listener: ServerSocket? = null
    @Volatile private var socket: Socket? = null
    @Volatile private var closed = false
    @Volatile private var generation = 0
    @Volatile private var peerMicros = 0L
    @Volatile private var peerNanos = 0L

    /** What the phone last asked for; the capture loop reads it again after every restart. */
    @Volatile private var format: HiCarMicFormat = HiCarMicFormat.ANNOUNCED

    /** What the log and the diagnostics show; null while capture has not been attempted. */
    @Volatile var status: String = "麦克风待命"
        private set

    override val port: Int get() = runCatching { listener?.localPort ?: 0 }.getOrDefault(0)
    override val allowed: Boolean get() = !closed && active()

    /** The phone's clock sample, used to timestamp the uplink. */
    fun clock(high: Long, low: Long) {
        val value = ((high and 0xFFFF_FFFFL) shl 32) or (low and 0xFFFF_FFFFL)
        if (value > 0) {
            peerMicros = value
            peerNanos = System.nanoTime()
        }
    }

    /**
     * Binds the data port and waits for the phone.
     *
     * Binding is synchronous because the SETUP answer has to carry the port: a `ServerSocket` bound
     * to an ephemeral port on the address the phone is already talking to returns in microseconds,
     * and the `accept` that follows is what runs on the side thread.
     */
    override fun open(format: HiCarMicFormat): Int {
        if (!allowed) throw HiCarWireException("microphone not allowed")
        retire()
        this.format = format
        val token = generation
        val server = try {
            ServerSocket(0, 1, ownerAddress)
        } catch (failure: IOException) {
            // The address the phone was told about may not be bindable on this ROM (a cable TUN, for
            // instance); a wildcard listener still answers on it.
            onLog(
                "microphone: cannot bind ${ownerAddress.hostAddress} " +
                    "(${failure.javaClass.simpleName}); listening on every address instead",
            )
            ServerSocket(0, 1, null)
        }
        listener = server
        Thread({ accept(token) }, "hicar-microphone-listen").also {
            it.isDaemon = true
            it.start()
        }
        onLog("microphone: uplink port ${server.localPort} open at $format, waiting for the phone to connect")
        return server.localPort
    }

    /**
     * A new format for an existing connection: the capture loop notices and restarts the recorder
     * with it. Nothing is closed, because the phone is already writing to this socket.
     */
    override fun reformat(format: HiCarMicFormat) {
        if (this.format.sameAudio(format)) return
        this.format = format
        onLog("microphone: the phone restated its format as $format; capture restarts on this connection")
    }

    private fun accept(token: Int) {
        val server = listener ?: return
        try {
            val connected = server.accept()
            if (token != generation || !allowed) {
                runCatching { connected.close() }
                return
            }
            connected.tcpNoDelay = true
            socket = connected
            onLog("microphone: the phone connected to uplink port ${server.localPort}")
            capture(token, connected.getOutputStream())
        } catch (failure: IOException) {
            if (token == generation && allowed) {
                onLog("microphone: the uplink port stopped (${failure.message ?: failure.javaClass.simpleName})")
            }
        } finally {
            if (token == generation) {
                if (listener === server) listener = null
                runCatching { server.close() }
            }
        }
    }

    override fun stop() {
        retire()
    }

    override fun close() {
        if (closed) return
        closed = true
        retire()
        cipher.clear()
    }

    /** Ends the current transport and capture; the next [open] starts from a clean generation. */
    private fun retire() {
        generation++
        status = "麦克风待命"
        socket?.let { current -> runCatching { current.close() } }
        listener?.let { current -> runCatching { current.close() } }
        socket = null
        listener = null
    }

    private fun nowPeerMicros(): Long =
        if (peerMicros > 0) peerMicros + (System.nanoTime() - peerNanos) / 1_000 else System.nanoTime() / 1_000

    /** Why one recorder stopped; what the capture loop does next. */
    private enum class Outcome {
        /** The session ended: nothing more to do on this socket. */
        ENDED,

        /** This source is unusable (no data, dead recorder, slow or silent): try the next one. */
        RETRY,

        /** The phone changed the format: start again from the first source. */
        REFORMAT,
    }

    /** The RTP clock across recorder restarts: `base` is the phone's clock, `samples` the frames sent. */
    private class Clock {
        var base = 0L
        var samples = 0L
        var format: HiCarMicFormat = HiCarMicFormat.ANNOUNCED

        fun timestamp(): Long = base + samples * RTP_CLOCK / format.sampleRate

        fun advance(frames: Int) {
            samples += frames
        }

        fun start(format: HiCarMicFormat) {
            // A new format continues from the current timestamp rather than jumping: the phone's
            // jitter buffer is keyed on this clock, and a jump reads as a gap.
            if (this.format.sameAudio(format)) return
            base = timestamp()
            samples = 0
            this.format = format
        }
    }

    private fun capture(token: Int, output: OutputStream) {
        val packetizer = HiCarMicPacketizer(cipher)
        val clock = Clock()
        clock.base = nowPeerMicros() * RTP_CLOCK / 1_000_000
        clock.format = format
        var attempt = 0
        try {
            while (token == generation && allowed) {
                val wanted = format
                clock.start(wanted)
                if (attempt == 0) {
                    status = "麦克风正在采集（$wanted）"
                }
                val recorder = source.open(wanted, attempt)
                if (recorder == null) {
                    break
                }
                if (!recorder.start()) {
                    recorder.release()
                    onLog("microphone: ${recorder.source} would not start at $wanted")
                    attempt++
                    continue
                }
                onLog("microphone: capturing $wanted from ${recorder.source}")
                val outcome = stream(token, output, packetizer, recorder, wanted, clock)
                recorder.release()
                when (outcome) {
                    Outcome.ENDED -> return
                    Outcome.REFORMAT -> attempt = 0
                    Outcome.RETRY -> attempt++
                }
            }
            if (token == generation) {
                status = "麦克风打不开（音源都试过了）"
                onLog("microphone: no audio source accepted $format; the picture continues")
            }
        } catch (failure: IOException) {
            if (token == generation && allowed) {
                status = "麦克风暂不可用，请关闭后重新启用"
                onLog("microphone: uplink ended (${failure.message ?: failure.javaClass.simpleName}); the picture continues")
            }
        } finally {
            socket?.let { current -> runCatching { current.close() } }
            socket = null
        }
    }

    /**
     * One recorder's worth of streaming. Returns when the session ends, when this source should be
     * abandoned, or when the phone changed its mind about the format.
     */
    private fun stream(
        token: Int,
        output: OutputStream,
        packetizer: HiCarMicPacketizer,
        recorder: HiCarMicRecorder,
        format: HiCarMicFormat,
        clock: Clock,
    ): Outcome {
        val watch = HiCarMicCaptureWatch(format.sampleRate.toLong() * 2)
        var loudest = 0
        val mono = ByteArray(format.sampleRate / HiCarMicFormat.CHUNKS_PER_SECOND * 2)
        val block = if (format.channels == 1) mono else ByteArray(format.chunkBytes)
        var encoder: HiCarMicAacEncoder? = null
        var encoderTimestamp = 0L
        try {
            if (format.encoded) {
                encoder = try {
                    HiCarMicAacEncoder(format.sampleRate, format.channels) { frame ->
                        output.write(packetizer.aac(frame, 0, frame.size, encoderTimestamp))
                    }
                } catch (failure: RuntimeException) {
                    status = "手机要 AAC，这台车机没有编码器"
                    onLog(
                        "microphone: the phone asked for AAC and this unit has no AAC encoder " +
                            "(${failure.javaClass.simpleName}); no uplink this session",
                    )
                    return Outcome.ENDED
                }
                onLog("microphone: encoding $encoder")
            }
            while (token == generation && allowed) {
                if (!this.format.sameAudio(format)) return Outcome.REFORMAT
                val read = recorder.read(mono, mono.size)
                if (read <= 0) {
                    onLog("microphone: ${recorder.source} returned $read; trying another source")
                    return Outcome.RETRY
                }
                val usable = read - read % 2
                val data = if (format.channels == 1) mono else upmix(mono, usable, block, format.channels)
                val size = if (format.channels == 1) usable else usable * format.channels
                val timestamp = clock.timestamp()
                if (encoder != null) {
                    encoderTimestamp = timestamp
                    encoder.encode(data, size)
                } else {
                    for (frame in packetizer.pcm(data, 0, size, timestamp)) output.write(frame)
                }
                output.flush()
                clock.advance(size / format.frameBytes)

                loudest = maxOf(loudest, watch.peakOf(mono, usable))
                val verdict = watch.read(mono, usable, System.nanoTime())
                if (verdict != null && verdict.verdict != HiCarMicCaptureWatch.Verdict.OK) {
                    onLog(
                        "microphone: ${recorder.source} judged ${verdict.verdict.label} " +
                            "(peak ${verdict.peak}/32767, ${verdict.realtimePercent}% of realtime); " +
                            "trying another source",
                    )
                    return Outcome.RETRY
                }
                val sent = packetizer.packets
                if (sent == 1L || sent % LOG_EVERY == 0L) {
                    onLog(
                        "microphone: $sent packet(s), ${clock.samples * 1000 / format.sampleRate} ms of sound, " +
                            "peak $loudest/32767, source ${recorder.source}",
                    )
                }
            }
            return Outcome.ENDED
        } catch (failure: IOException) {
            if (token == generation && allowed) {
                status = "麦克风暂不可用，请关闭后重新启用"
                onLog("microphone: capture ended (${failure.message ?: failure.javaClass.simpleName}); the picture continues")
            }
            return Outcome.ENDED
        } catch (failure: RuntimeException) {
            if (token == generation && allowed) {
                status = "麦克风暂不可用，请关闭后重新启用"
                onLog("microphone: capture ended (${failure.javaClass.simpleName}); the picture continues")
            }
            return Outcome.ENDED
        } finally {
            // Flush before closing: an AAC encoder holds the last frames until it is told the stream
            // ended, and the tail of a spoken command is exactly what must not be lost.
            runCatching { encoder?.finish() }
            encoder?.close()
            Arrays.fill(mono, 0)
            if (block !== mono) Arrays.fill(block, 0)
        }
    }

    /**
     * Mono samples copied out to [channels] interleaved channels, so a stereo request still carries
     * the byte count the phone's packet layout expects.
     */
    private fun upmix(mono: ByteArray, count: Int, out: ByteArray, channels: Int): ByteArray {
        val frames = count / 2
        for (frame in 0 until frames) {
            val low = mono[frame * 2]
            val high = mono[frame * 2 + 1]
            for (channel in 0 until channels) {
                val at = (frame * channels + channel) * 2
                out[at] = low
                out[at + 1] = high
            }
        }
        return out
    }

    companion object {
        /** RTP timestamps for audio run on a 90 kHz clock. */
        const val RTP_CLOCK = 90_000L

        private const val LOG_EVERY = 500L

        /** Whether this build may record at all: a runtime permission plus the caller's own switch. */
        fun permitted(context: Context): Boolean =
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
}

/**
 * The uplink packets: PCM into RTP, each RTP packet into one encrypted frame.
 *
 * ```
 * frame = 0xAB ‖ length BE16 ‖ IV ‖ AES-128-CTR(session key, IV)(RTP)
 * RTP   = 0x80 ‖ PT ‖ sequence BE16 ‖ timestamp BE32 ‖ SSRC BE32 ‖ payload
 * ```
 *
 * The PCM payload carries a twelve-byte fragment header the phone uses to place each piece of a
 * 20 ms block: position (1 first, 2 middle, 3 last), fragment index, and the byte count. The last
 * fragment carries the marker bit. `SSRC` is stream 1100 with purpose 0, the recording stream. An
 * AAC frame is one packet on its own, payload type 96, marker set.
 *
 * Ported from `MicPacketizer` in GGBondLab/OpenHC; the same shape OpenHC sends on this unit.
 */
internal class HiCarMicPacketizer(private val cipher: HiCarRecordCipher) {
    private var sequence = 0
    private val plain = ByteArray(RTP_HEADER + PCM_HEADER + PCM_FRAGMENT)

    /** Packets written so far, for the log. */
    var packets = 0L
        private set

    /** One 20 ms block (1 … [MAX_PCM_BUFFER] bytes) as the frames to write, in order. */
    fun pcm(data: ByteArray, offset: Int, length: Int, timestamp: Long): List<ByteArray> {
        require(offset >= 0 && length in 1..MAX_PCM_BUFFER && offset <= data.size - length) {
            "microphone PCM range"
        }
        val count = (length + PCM_FRAGMENT - 1) / PCM_FRAGMENT
        val frames = ArrayList<ByteArray>(count)
        for (index in 0 until count) {
            val start = index * PCM_FRAGMENT
            val size = minOf(PCM_FRAGMENT, length - start)
            val last = index == count - 1
            writeHeader(marker = last, timestamp = timestamp)
            val at = RTP_HEADER
            Arrays.fill(plain, at, at + PCM_HEADER, 0.toByte())
            plain[at + 1] = when {
                index == 0 -> POSITION_FIRST
                last -> POSITION_LAST
                else -> POSITION_MIDDLE
            }.toByte()
            putU16(plain, at + 4, index)
            putU16(plain, at + 10, size)
            System.arraycopy(data, offset + start, plain, at + PCM_HEADER, size)
            val rtp = Arrays.copyOfRange(plain, 0, at + PCM_HEADER + size)
            frames.add(HiCarAudioMedia.record(rtp, cipher))
            packets++
        }
        return frames
    }

    /** One AAC-LC frame (already carrying its ADTS header) as one packet. */
    fun aac(data: ByteArray, offset: Int, length: Int, timestamp: Long): ByteArray {
        require(offset >= 0 && length in 1..MAX_AAC_FRAME && offset <= data.size - length) {
            "microphone AAC frame"
        }
        val rtp = ByteArray(RTP_HEADER + length)
        plain[0] = 0x80.toByte()
        plain[1] = (PT_AAC or MARKER).toByte()
        putU16(plain, 2, sequence)
        for (index in 0..3) plain[4 + index] = (timestamp ushr (24 - index * 8)).toByte()
        putU32(plain, 8, SSRC)
        sequence = (sequence + 1) and 0xFFFF
        System.arraycopy(plain, 0, rtp, 0, RTP_HEADER)
        System.arraycopy(data, offset, rtp, RTP_HEADER, length)
        packets++
        return HiCarAudioMedia.record(rtp, cipher)
    }

    private fun writeHeader(marker: Boolean, timestamp: Long) {
        plain[0] = 0x80.toByte()
        plain[1] = (PT_PCM or (if (marker) MARKER else 0)).toByte()
        putU16(plain, 2, sequence)
        for (index in 0..3) plain[4 + index] = (timestamp ushr (24 - index * 8)).toByte()
        putU32(plain, 8, SSRC)
        sequence = (sequence + 1) and 0xFFFF
    }

    companion object {
        /** The recording stream: stream number 1100 (0x44C), purpose 0. */
        const val SSRC = 0x0000_044CL

        const val PT_PCM = 0
        const val PT_AAC = 96
        const val RTP_HEADER = 12
        const val PCM_HEADER = 12
        const val PCM_FRAGMENT = 1024
        const val MAX_PCM_BUFFER = 4096

        /**
         * The largest AAC frame that fits one encrypted record. The cipher refuses a record at 1400
         * bytes and the envelope adds 16 for the IV and 3 for the header, so 1360 leaves slack.
         */
        const val MAX_AAC_FRAME = 1_360

        private const val MARKER = 0x80
        private const val POSITION_FIRST = 1
        private const val POSITION_MIDDLE = 2
        private const val POSITION_LAST = 3

        fun putU16(out: ByteArray, at: Int, value: Int) {
            out[at] = (value ushr 8).toByte()
            out[at + 1] = value.toByte()
        }

        fun putU32(out: ByteArray, at: Int, value: Long) {
            out[at] = (value ushr 24).toByte()
            out[at + 1] = (value ushr 16).toByte()
            out[at + 2] = (value ushr 8).toByte()
            out[at + 3] = value.toByte()
        }
    }
}
