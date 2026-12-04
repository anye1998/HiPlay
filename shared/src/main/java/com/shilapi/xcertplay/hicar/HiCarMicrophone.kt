package com.shilapi.xcertplay.hicar

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Arrays
import java.util.Locale

/**
 * The car's microphone, sent to the phone over the TCP connection the phone opens.
 *
 * This is the shape OpenHC implements and the shape this head unit's phones actually use
 * (2026-12-04): the microphone is **not** a stream we push at a UDP port. In the `mic1` exchange the
 * phone asks, we answer with a listening port, and the phone dials in; everything after that is
 * written to that socket. The earlier version here opened a `DatagramSocket` and pushed encrypted
 * datagrams at the phone's `client_port`, which nothing was ever listening on — the phone reported a
 * failed microphone and dropped the whole session.
 *
 * Capture is 16 kHz mono PCM, not AAC: the service is announced with `2102` listing PCM only, so the
 * phone asks for PCM, and 16 kHz mono is all a voice assistant needs. It also removes the AAC
 * encoder from the path, which is the piece a car ROM is most likely to be missing.
 *
 * Off unless the caller says it is allowed: recording is a permission and a privacy decision. The
 * buffers are wiped for the same reason.
 *
 * Ported from `MicSession` / `MicPacketizer` / `MicCapture` in GGBondLab/OpenHC (GPL-3.0-only).
 */
internal interface HiCarMicEndpoint {
    /** The listening port, or 0 before [open]. */
    val port: Int

    /** Whether this build and this switch still permit recording. */
    val allowed: Boolean

    /** Opens the port the phone is told to connect to; returns it. Throws if it cannot. */
    fun open(): Int

    /** Stops capture and releases the port; safe to call from any thread, any number of times. */
    fun stop()
}

internal class HiCarMicrophone(
    private val context: Context,
    owner: String,
    sessionKey: ByteArray,
    private val active: () -> Boolean,
    private val onLog: (String) -> Unit,
) : AutoCloseable, HiCarMicEndpoint {
    private val cipher = HiCarRecordCipher(sessionKey)
    private val ownerAddress: InetAddress = InetAddress.getByName(owner)

    @Volatile private var listener: ServerSocket? = null
    @Volatile private var socket: Socket? = null
    @Volatile private var closed = false
    @Volatile private var generation = 0
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var peerMicros = 0L
    @Volatile private var peerNanos = 0L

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
    override fun open(): Int {
        if (!allowed) throw HiCarWireException("microphone not allowed")
        retire()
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
        onLog("microphone: uplink port ${server.localPort} open, waiting for the phone to connect")
        return server.localPort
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
        recorder?.let { current -> runCatching { current.stop() } }
        socket?.let { current -> runCatching { current.close() } }
        listener?.let { current -> runCatching { current.close() } }
        socket = null
        listener = null
        recorder = null
    }

    private fun nowPeerMicros(): Long =
        if (peerMicros > 0) peerMicros + (System.nanoTime() - peerNanos) / 1_000 else System.nanoTime() / 1_000

    private fun capture(token: Int, output: OutputStream) {
        var record: AudioRecord? = null
        var echo: AcousticEchoCanceler? = null
        var noise: NoiseSuppressor? = null
        val packetizer = HiCarMicPacketizer(cipher)
        val chunk = ByteArray(CHUNK_BYTES)
        try {
            if (!allowed || token != generation) return
            val minimum = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minimum <= 0) throw IOException("microphone format unavailable")
            val created = openRecord(maxOf(minimum * 2, CHUNK_BYTES * 4))
                ?: throw IOException("microphone initialization")
            record = created
            recorder = created
            if (created.state != AudioRecord.STATE_INITIALIZED) throw IOException("microphone initialization")
            echo = enableEchoCanceler(created.audioSessionId)
            noise = enableNoiseSuppressor(created.audioSessionId)
            created.startRecording()
            if (created.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IOException("microphone capture refused")
            }
            status = "麦克风正在采集"
            onLog(
                "microphone: capturing ${SAMPLE_RATE} Hz mono PCM " +
                    "(echo canceller ${state(echo)}, noise suppressor ${state(noise)})",
            )
            // The phone's clock, if it has told us one: the RTP timestamp has to advance on the same
            // clock the phone uses to play the samples back.
            val base = nowPeerMicros() * RTP_CLOCK / 1_000_000
            var samples = 0L
            while (token == generation && allowed) {
                val read = created.read(chunk, 0, chunk.size)
                if (read <= 0) throw IOException("microphone read")
                val timestamp = base + samples * RTP_CLOCK / SAMPLE_RATE
                for (frame in packetizer.pcm(chunk, 0, read, timestamp)) output.write(frame)
                output.flush()
                samples += read / BYTES_PER_FRAME
                val sent = packetizer.packets
                if (sent == 1L || sent % LOG_EVERY == 0L) {
                    onLog("microphone: $sent packet(s), ${samples * 1000 / SAMPLE_RATE} ms of sound sent")
                }
            }
        } catch (failure: IOException) {
            if (token == generation && allowed) {
                status = "麦克风暂不可用，请关闭后重新启用"
                onLog("microphone: capture ended (${failure.message ?: failure.javaClass.simpleName}); the picture continues")
            }
        } catch (failure: RuntimeException) {
            if (token == generation && allowed) {
                status = "麦克风暂不可用，请关闭后重新启用"
                onLog("microphone: capture ended (${failure.javaClass.simpleName}); the picture continues")
            }
        } finally {
            Arrays.fill(chunk, 0)
            runCatching { echo?.release() }
            runCatching { noise?.release() }
            record?.let { current ->
                runCatching { current.stop() }
                runCatching { current.release() }
            }
            if (recorder === record) recorder = null
            socket?.let { current -> runCatching { current.close() } }
            socket = null
        }
    }

    /**
     * 16 kHz mono, preferring the source the system treats as a call.
     *
     * `VOICE_COMMUNICATION` is what a head unit's echo canceller is wired to; `MIC` is the fallback
     * for a ROM that refuses it. Both are tried before giving up, because a voice assistant on a
     * source with no canceller still beats no microphone at all.
     */
    private fun openRecord(bufferBytes: Int): AudioRecord? {
        for (source in SOURCES) {
            val record = runCatching {
                @Suppress("MissingPermission")
                AudioRecord(
                    source,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes,
                )
            }.getOrNull() ?: continue
            if (record.state == AudioRecord.STATE_INITIALIZED) return record
            runCatching { record.release() }
        }
        return null
    }

    private fun enableEchoCanceler(session: Int): AcousticEchoCanceler? = runCatching {
        if (!AcousticEchoCanceler.isAvailable()) return null
        AcousticEchoCanceler.create(session)?.takeIf { effect -> runCatching { effect.enabled = true }.isSuccess }
    }.getOrNull()

    private fun enableNoiseSuppressor(session: Int): NoiseSuppressor? = runCatching {
        if (!NoiseSuppressor.isAvailable()) return null
        NoiseSuppressor.create(session)?.takeIf { effect -> runCatching { effect.enabled = true }.isSuccess }
    }.getOrNull()

    /** One word for the log: an effect that is null was not offered by the ROM. */
    private fun state(effect: Any?): String = if (effect == null) "none" else "on"

    companion object {
        const val SAMPLE_RATE = 16_000

        /** RTP timestamps for audio run on a 90 kHz clock. */
        const val RTP_CLOCK = 90_000L

        private const val BYTES_PER_FRAME = 2 // mono, 16 bit
        private const val CHUNK_MILLIS = 20
        private const val CHUNK_BYTES = SAMPLE_RATE / 1000 * CHUNK_MILLIS * BYTES_PER_FRAME
        private const val LOG_EVERY = 500L

        /** `VOICE_COMMUNICATION` first: that is the path a head unit's echo canceller sits on. */
        private val SOURCES = intArrayOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.MIC,
        )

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
 * The payload is PCM with a twelve-byte fragment header the phone uses to place each piece of a
 * 20 ms block: position (1 first, 2 middle, 3 last), fragment index, and the byte count. The last
 * fragment carries the marker bit. `SSRC` is stream 1100 with purpose 0, the recording stream.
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
        const val RTP_HEADER = 12
        const val PCM_HEADER = 12
        const val PCM_FRAGMENT = 1024
        const val MAX_PCM_BUFFER = 4096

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

/**
 * The `mic1` control exchange: the phone asks, we answer with a port, the phone connects.
 *
 * The order is the one OpenHC runs and this unit's phones follow: the phone's `SET_PARAMETER` with
 * `msdp_trigger_method: OPTIONS` is answered with a `200`, and then we send our own `OPTIONS` ask
 * (`TCP: 1`, `Fillp: 0`, `Codec: 0` for PCM, `Simple: 1`). The phone answers that, sends `SETUP`
 * with its `client_port`, and we reply with the `server_port` it should dial. Capture begins when
 * that connection arrives — there is no `PLAY` step in this flow, though one is tolerated.
 *
 * **Nothing here throws.** A message this code does not understand is logged and left unanswered;
 * the earlier version treated a field it did not expect as a protocol violation, and because the
 * control channel treats that as fatal the whole session went down with the microphone. A phone
 * asking for a microphone must never cost the driver the picture.
 */
internal class HiCarMicrophoneControl(
    private val microphone: HiCarMicEndpoint,
    private val onLog: (String) -> Unit = {},
) : HiCarControlSession.TextHandler {
    private var session = -1
    private var sequence = 0
    private var opened = false
    private var remote = 0
    private val retired = ArrayDeque<Int>()

    override fun receive(startLine: String, headers: Map<String, String>, body: ByteArray): List<ByteArray>? {
        if (headers["serviceid"] != SERVICE_ID) return null
        val replies = ArrayList<ByteArray>()
        val cseq = headers["cseq"]
        val sid = headers["datasessionid"]
        if (cseq == null || !CSEQ.matches(cseq) || sid == null || !SESSION_ID.matches(sid)) {
            onLog("microphone: a control message had no usable CSeq/DataSessionID; ignored")
            return replies
        }
        val id = sid.toIntOrNull()
        if (id == null) {
            onLog("microphone: data session $sid does not fit an int; ignored")
            return replies
        }
        val trigger = trigger(body, headers)
        if (trigger != null) {
            when (trigger.uppercase(Locale.ROOT)) {
                "OPTIONS" -> onTriggerOptions(startLine, cseq, sid, id, headers, replies)
                "TEARDOWN", "CLOSE" -> {
                    replies.add(response("200 OK", cseq, id))
                    if (id == session) retire()
                }

                else -> onLog("microphone: unknown trigger '$trigger'; left unanswered")
            }
            return replies
        }
        // The phone's answer to the OPTIONS we sent: no reply is owed, and its contents are only
        // interesting when something fails later.
        if (startLine.startsWith("DMSDP/1.0 ")) {
            onLog("microphone: the phone answered the capability ask (${startLine.take(40)})")
            return replies
        }
        if (id != session) {
            onLog("microphone: ${startLine.take(24)} for session $id, which is not open; ignored")
            return replies
        }
        when {
            startLine.startsWith("TEARDOWN ") -> {
                replies.add(response("200 OK", cseq, id))
                retire()
            }

            !microphone.allowed -> {
                retire()
                replies.add(response("403 Forbidden", cseq, id))
            }

            startLine.startsWith("SETUP ") -> onSetup(cseq, id, headers["transport"], replies)
            // Capture starts when the phone's connection arrives, so a PLAY is only acknowledged.
            startLine.startsWith("PLAY ") && body.isEmpty() -> replies.add(response("200 OK", cseq, id))
            // The phone may restate the sample format at any point; 16 kHz mono PCM is what is sent,
            // and saying so is better than silently disagreeing with it.
            startLine.startsWith("SET_PARAMETER ") -> {
                val requested = headers["audioparameter"]
                if (requested != null && !requested.startsWith("SampleRate=$SAMPLE_RATE;", ignoreCase = true)) {
                    onLog("microphone: the phone asked for '$requested'; 16 kHz mono PCM is what this unit sends")
                }
                replies.add(response("200 OK", cseq, id))
            }

            startLine.startsWith("GET_PARAMETER ") && body.isEmpty() -> replies.add(response("200 OK", cseq, id))
            else -> onLog("microphone: ${startLine.take(40)} is not implemented; left unanswered")
        }
        return replies
    }

    private fun onTriggerOptions(
        startLine: String,
        cseq: String,
        sid: String,
        id: Int,
        headers: Map<String, String>,
        replies: MutableList<ByteArray>,
    ) {
        if (!startLine.startsWith("SET_PARAMETER ")) {
            onLog("microphone: a trigger arrived on ${startLine.take(24)}; ignored")
            return
        }
        if (retired.contains(id)) {
            onLog("microphone: repeated trigger for retired session $id; ignored")
            return
        }
        if (id != session) {
            if (!microphone.allowed) {
                onLog("microphone: the phone asked for the microphone and it is switched off; refused")
                replies.add(response("403 Forbidden", cseq, id))
                return
            }
            val simple = headers["simple"]
            if (simple != "1") {
                onLog("microphone: the phone asked for Simple=$simple, which this flow does not have; left unanswered")
                return
            }
            if (id == 0) {
                onLog("microphone: trigger with session 0; ignored")
                return
            }
            retire()
            session = id
            opened = false
            remote = 0
            onLog(
                "microphone: the phone wants the microphone (session $id, " +
                    "${headers["para-audio"] ?: headers["paraaudio"] ?: "no format"}); answered, asking back",
            )
        }
        // The 200 comes first: the phone waits for it before it reads our capability ask.
        replies.add(response("200 OK", cseq, id))
        replies.add(options(sid))
    }

    private fun onSetup(cseq: String, id: Int, transport: String?, replies: MutableList<ByteArray>) {
        val ports = clientPorts(transport)
        if (ports == null) {
            onLog("microphone: SETUP without a usable client_port ('${transport?.take(60)}'); left unanswered")
            return
        }
        remote = ports.first
        if (opened && microphone.port in 1..65535) {
            // A repeated SETUP is answered with the port already open rather than a second listener.
            replies.add(setupReply(cseq, id, ports.first, ports.second, microphone.port))
            return
        }
        val port = try {
            microphone.open()
        } catch (failure: IOException) {
            onLog("microphone: no data port for the phone (${failure.javaClass.simpleName}); left unanswered")
            return
        } catch (failure: RuntimeException) {
            onLog("microphone: no data port for the phone (${failure.javaClass.simpleName}); left unanswered")
            return
        }
        opened = true
        replies.add(setupReply(cseq, id, ports.first, ports.second, port))
    }

    private fun options(sid: String): ByteArray = HiCarControlSession.encodeMessage(
        "OPTIONS * DMSDP/1.0",
        listOf(
            "ServiceID" to SERVICE_ID,
            "ServiceType" to SERVICE_TYPE,
            "DataSessionID" to sid,
            "CSeq" to (++sequence).toString(),
            "CryptoVer" to "1",
            "CryptoAbility" to "222",
            "CryptoAlg" to "aes128-ctr",
            "Fillp" to "0",
            // TCP, and the phone dials us: the only shape this unit's phones stream on.
            "TCP" to "1",
            // Codec 0 is "not compressed": the payload is PCM.
            "Codec" to "0",
            "Simple" to "1",
        ),
    )

    private fun setupReply(cseq: String, id: Int, clientRtp: Int, clientRtcp: Int, port: Int): ByteArray =
        response(
            "200 OK",
            cseq,
            id,
            "Transport" to "RTP/AVP/UDP;unicast;client_port=$clientRtp-$clientRtcp;server_port=$port--1",
        )

    private fun response(result: String, cseq: String, id: Int, vararg extra: Pair<String, String>): ByteArray {
        val fields = ArrayList<Pair<String, String>>()
        fields.add("ServiceID" to SERVICE_ID)
        fields.add("ServiceType" to SERVICE_TYPE)
        fields.add("DataSessionID" to id.toString())
        fields.add("CSeq" to cseq)
        fields.addAll(extra)
        return HiCarControlSession.encodeMessage("DMSDP/1.0 $result", fields)
    }

    private fun retire() {
        microphone.stop()
        if (session > 0) {
            if (retired.size >= 16) retired.removeFirst()
            retired.addLast(session)
        }
        session = -1
        opened = false
        remote = 0
    }

    /** `msdp_trigger_method: X` from the body, or the same name as a header; case-insensitive. */
    private fun trigger(body: ByteArray, headers: Map<String, String>): String? {
        if (body.isNotEmpty()) {
            for (line in String(body, Charsets.ISO_8859_1).split('\n')) {
                val colon = line.indexOf(':')
                if (colon > 0 && line.substring(0, colon).trim().equals(TRIGGER_FIELD, ignoreCase = true)) {
                    return line.substring(colon + 1).trim().ifEmpty { null }
                }
            }
        }
        return headers[TRIGGER_FIELD]?.takeIf { it.isNotEmpty() }
    }

    /** `client_port=P-Q` out of a Transport value; Q may be negative or absent. */
    private fun clientPorts(transport: String?): Pair<Int, Int>? {
        if (transport == null) return null
        val value = transport.split(';').map { it.trim() }
            .firstOrNull { it.startsWith("client_port=", ignoreCase = true) }
            ?.substringAfter('=') ?: return null
        val dash = value.indexOf('-', startIndex = 1)
        val first = if (dash < 0) value else value.substring(0, dash)
        val rtp = first.toIntOrNull()?.takeIf { it in 1..0xFFFF } ?: return null
        if (dash < 0) return rtp to -1
        val second = value.substring(dash + 1)
        val negative = second.startsWith("-")
        val rtcp = (if (negative) second.substring(1) else second).toIntOrNull() ?: return null
        return rtp to if (negative) -rtcp else rtcp
    }

    private companion object {
        const val SERVICE_ID = "mic1"
        const val SERVICE_TYPE = "2"
        const val TRIGGER_FIELD = "msdp_trigger_method"
        const val SAMPLE_RATE = 16_000

        /** Nine digits, as the speaker exchange has always allowed. */
        val CSEQ = Regex("[0-9]{1,9}")
        val SESSION_ID = Regex("[0-9]{1,10}")
    }
}
