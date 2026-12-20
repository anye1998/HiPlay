package com.shilapi.xcertplay.hicar

import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.Locale

/**
 * Receives the phone's audio on UDP and hands AAC frames to [HiCarAudioSink].
 *
 * The socket is opened when the DMSDP control connection is accepted and its port is what this side
 * advertises in the speaker `SETUP`, so it has to exist before the phone asks. Packets are accepted
 * only from the address and port the negotiation named: anything else on the access point is
 * another client, not this session.
 *
 * Ported from `AudioReceiver` in huducat586/hicar-android-receiver (MIT).
 */
internal class HiCarAudioReceiver(
    owner: String,
    private val peer: String,
    sessionKey: ByteArray,
    private val sink: HiCarAudioSink,
    private val active: () -> Boolean,
    private val onLog: (String) -> Unit,
) : Closeable {
    private val cipher = HiCarRecordCipher(sessionKey, MAX_DATAGRAM)
    private val media = HiCarAudioMedia(onLog)
    private val socket = DatagramSocket(InetSocketAddress(owner, 0))
    private val stateLock = Any()

    @Volatile private var closed = false
    @Volatile private var streaming = false
    @Volatile private var remotePort = 0
    private var epoch = 0
    private var received = 0L
    private var rejected = 0L
    private var wrongPeer = 0

    val port: Int get() = socket.localPort
    val ready: Boolean get() = !closed && sink.ready

    /**
     * True once the phone has named the port it sends from.
     *
     * Reported in the heartbeat because "the phone never opened the speaker at all" and "the speaker
     * opened but nothing arrives" look identical from the driver's seat, and the two have nothing in
     * common to investigate.
     */
    val streamingNow: Boolean get() = !closed && streaming

    /**
     * A focus message from the phone, handed to the router that decides each lane's channel.
     *
     * The router's answer is what makes bus 0 arrive on the navigation lane instead of in the music,
     * so its note goes to the session log. Nothing is pushed to the sink: it reads the router through
     * [HiCarAudioSink.splitEvidence], so there is one answer, not two that can disagree.
     */
    fun onPhoneAudioFocus(split: Boolean, request: Boolean, route: HiCarAudioRoute?, multiPolicy: Boolean) {
        media.router.onFocus(split, request, route, multiPolicy)?.let(onLog)
    }

    /**
     * The phone's navigation-focus frame, which arrives *before* the split notice does.
     *
     * Handing it to the router is what keeps the first packet of the first prompt out of the music
     * lane: a packet numbered on the split bus belongs to the prompt, and this is the earliest
     * evidence that a prompt is the thing that is talking.
     */
    fun onPhoneNavFocus(active: Boolean) = media.router.onNavigationFocus(active)

    init {
        socket.soTimeout = RECEIVE_TIMEOUT_MILLIS
        // The router sees every piece of evidence (bus 0 or 8 packets, split focus messages, the
        // multi-bus policy); the sink only needs the verdict, so it asks instead of keeping a copy.
        // A copy is what let the two disagree on 2026-12-09: the stream had already proven the split
        // while the sink still believed guidance was mixed into the music.
        sink.splitEvidence = { media.router.splitting }
        Thread({ receive() }, "hicar-audio-udp").also {
            it.isDaemon = true
            it.start()
        }
    }

    /** A new speaker session starts: drop the old UDP state, keep the socket. */
    fun begin() {
        synchronized(stateLock) {
            streaming = false
            remotePort = 0
            epoch++
            media.reset()
            sink.reset()
        }
    }

    /** The phone's `server_port`: from here on datagrams are expected from it. */
    fun startStreaming(target: Int) {
        synchronized(stateLock) {
            remotePort = target
            streaming = true
        }
        onLog("audio: UDP stream expected from $peer:$target")
    }

    /**
     * The format the phone declared in `SET_PARAMETER`, for payloads that carry no ADTS header.
     *
     * Without it a headerless access unit has no sample rate or channel count anywhere, and the
     * decoder would have to guess — which is how a stream that arrives perfectly can play nothing.
     */
    fun declareFormat(sampleRate: Int, channels: Int) = media.declareFormat(sampleRate, channels)

    fun stopStreaming() {
        synchronized(stateLock) {
            streaming = false
            epoch++
            media.reset()
            sink.reset()
        }
    }

    private fun receive() {
        val buffer = ByteArray(MAX_DATAGRAM)
        // One packet and one buffer for the lifetime of the thread: `receive` overwrites the
        // address, port and length every time, and decrypting by offset means a datagram no longer
        // needs a fresh array of its own. Before this each of the ~50 packets a second allocated a
        // DatagramPacket and a truncated copy of the buffer.
        val datagram = DatagramPacket(buffer, buffer.size)
        try {
            while (!closed && active()) {
                datagram.length = buffer.size
                try {
                    socket.receive(datagram)
                } catch (timeout: SocketTimeoutException) {
                    continue
                }
                if (!streaming) continue
                if (peer != datagram.address.hostAddress || datagram.port != remotePort) {
                    if (++wrongPeer <= 3) onLog("audio: datagram from an endpoint this session did not name; ignored")
                    continue
                }
                val acceptedEpoch = epoch
                received++
                var plain: ByteArray? = null
                try {
                    plain = HiCarAudioMedia.decrypt(buffer, cipher, 0, datagram.length)
                    synchronized(stateLock) {
                        if (!streaming || epoch != acceptedEpoch) return@synchronized
                        for (frame in media.receive(plain)) sink.offer(frame)
                    }
                    if (received <= 3 || received % 500 == 0L) {
                        val ids = media.streamIds()
                        onLog(
                            "audio: $received datagram(s), ${media.frames} AAC frame(s), " +
                                "${media.lost} lost, ${media.duplicates} duplicate, " +
                                "${ids.size} stream(s) [${ids.joinToString(",")}]",
                        )
                    }
                } catch (failure: IOException) {
                    if (++rejected <= 3) onLog("audio: datagram rejected (${failure.message ?: "format"}); contents not logged")
                } catch (failure: RuntimeException) {
                    if (++rejected <= 3) onLog("audio: datagram rejected (${failure.javaClass.simpleName})")
                } finally {
                    plain?.fill(0)
                }
            }
        } catch (failure: IOException) {
            if (!closed && active()) onLog("audio: receiver ended (${failure.javaClass.simpleName})")
        } finally {
            close()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        streaming = false
        synchronized(stateLock) {
            epoch++
            media.reset()
        }
        runCatching { socket.close() }
        cipher.clear()
        sink.close()
    }

    private companion object {
        const val MAX_DATAGRAM = 65_536
        const val RECEIVE_TIMEOUT_MILLIS = 500
    }
}

/**
 * The `speaker1` text handler on the DMSDP control channel.
 *
 * A small RTSP-shaped exchange, distinct from HiSight: the phone triggers `OPTIONS`, this side
 * answers with `SETUP` naming the UDP port it listens on, the phone's `200` carries the port it will
 * send from, and a later `SET_PARAMETER` states the audio format. Every field is validated against
 * the shape the phone actually sends, and a mismatch ends the audio session rather than the whole
 * control channel — a broken speaker must not take the picture down with it.
 *
 * Ported from `SpeakerControl` (Aki894/CarLink `audio_wire.py`, MIT).
 */
internal class HiCarSpeakerControl(
    private val receiver: HiCarAudioReceiver,
    private val onLog: (String) -> Unit,
) : HiCarControlSession.TextHandler {
    private var session = -1
    private var sequence = 0
    private var setupSequence = 0

    override fun receive(startLine: String, headers: Map<String, String>, body: ByteArray): List<ByteArray>? {
        if (HiCarDebug.enabled("debug.hicar.frames")) {
            // Names only. A field this code does not read is exactly what would carry an audio
            // purpose, and it cannot be discovered from a filtered view of the message.
            onLog("speaker: request ${startLine.substringBefore(' ')} headers=[${headers.keys.sorted().joinToString(",")}]")
            // `audioparameter` is the only header whose value this code parses at all, and it is
            // also the only place a per-session stream type could hide. Printing it costs one line
            // and removes the need to guess whether the phone ever re-declares the audio purpose.
            headers["audioparameter"]?.let { onLog("speaker: audioparameter=$it") }
        }
        if (headers["serviceid"] != SERVICE_ID) return null
        val cseq = headers["cseq"]
        val sid = headers["datasessionid"]
        if (headers["servicetype"] != "3" || cseq == null || !CSEQ.matches(cseq) ||
            sid == null || !SESSION_ID.matches(sid) || sid.toLong() > Int.MAX_VALUE
        ) {
            throw HiCarWireException("speaker control fields")
        }
        val id = sid.toInt()
        val replies = ArrayList<ByteArray>()
        val text = String(body, Charsets.US_ASCII)
        val trigger = TRIGGER.find(text)
        if (trigger != null && trigger.range.first == 0 && trigger.range.last == text.length - 1) {
            if (!startLine.startsWith("SET_PARAMETER ")) throw HiCarWireException("speaker trigger state")
            when (trigger.groupValues[1]) {
                "OPTIONS" -> {
                    if (receiver.port !in 1..65535 || headers["simple"] != "1" || id == 0) {
                        throw HiCarWireException("speaker simple mode")
                    }
                    if (id == session) return replies
                    // The 200 comes first: it is the phone's trigger being acknowledged, and the
                    // reference implementation does it in this order. The SETUP then arrives as a
                    // separate request of this side's own, which is why the phone answers it by CSeq.
                    replies.add(ack(cseq, id))
                    receiver.begin()
                    session = id
                    replies.add(
                        request(
                            "SETUP",
                            // The header order is part of the wire format in the reference
                            // implementation, which sends these in exactly this sequence.
                            "Simple" to "1",
                            "CryptoVer" to "1",
                            "CryptoAbility" to "222",
                            "CryptoAlg" to "aes128-ctr",
                            "Fillp" to "0",
                            // 1 is AAC (0 is PCM), matching what 2102 announced. What the phone really
                            // sends is settled from the payload, never from this header.
                            "Codec" to "1",
                            // RTCP is refused with `--1`: the phone checks it is negative before it
                            // builds a sender, and any other value fails the setup outright. UDP sends
                            // no `TCP` header at all; only a TCP setup carries `TCP: 1`.
                            "Transport" to "RTP/AVP/UDP;unicast;client_port=${receiver.port}--1",
                        ),
                    )
                    setupSequence = sequence
                    onLog("speaker: SETUP sent (AAC over UDP, encrypted, RTCP off); no audio yet")
                }

                "TEARDOWN", "CLOSE" -> {
                    if (id == session) {
                        if (trigger.groupValues[1] == "TEARDOWN") replies.add(request("TEARDOWN"))
                        session = -1
                        receiver.stopStreaming()
                        onLog("speaker: the phone ended the audio session")
                    }
                }

                else -> throw HiCarWireException("speaker trigger")
            }
            return replies
        }
        if (startLine.startsWith("DMSDP/1.0 ")) {
            if (id != session || cseq.toIntOrNull() != setupSequence) return replies
            if (!startLine.startsWith("DMSDP/1.0 200 ")) throw HiCarWireException("speaker setup refused")
            val transport = headers["transport"] ?: ""
            val match = TRANSPORT.find(transport) ?: throw HiCarWireException("speaker transport")
            if (match.groupValues[1].toIntOrNull() != receiver.port) throw HiCarWireException("speaker transport")
            val port = match.groupValues[2].toIntOrNull() ?: throw HiCarWireException("speaker remote port")
            if (port !in 1..65535) throw HiCarWireException("speaker remote port")
            receiver.startStreaming(port)
            onLog("speaker: UDP transport negotiated")
            return replies
        }
        if (id != session) throw HiCarWireException("speaker session mismatch")
        when {
            startLine.startsWith("SET_PARAMETER ") -> {
                val parameters = headers["audioparameter"] ?: throw HiCarWireException("speaker audio format")
                replies.add(ack(cseq, id))
                val values = audioParameters(parameters)
                val rate = values["samplerate"]?.toIntOrNull()?.takeIf { it in 8_000..192_000 }
                val channels = values["channelnum"]?.toIntOrNull()?.takeIf { it in 1..8 }
                // The declared rate and channel count are the only description a headerless payload
                // will ever have, so they are handed to the parser as soon as the phone states them,
                // not when the first packet arrives. Nothing is refused here: a value this build
                // cannot read is worth a line in the log, not the end of the audio session.
                if (rate != null && channels != null) receiver.declareFormat(rate, channels)
                onLog(
                    "speaker: phone declares ${rate ?: "no"} Hz, ${channels ?: "no"} channel(s), " +
                        "codec ${values["codec"] ?: "unstated"}; ParaAudio=$parameters",
                )
            }

            startLine.startsWith("TEARDOWN ") -> {
                replies.add(ack(cseq, id))
                session = -1
                receiver.stopStreaming()
            }

            startLine.startsWith("GET_PARAMETER ") && body.isEmpty() -> replies.add(ack(cseq, id))
            else -> throw HiCarWireException("speaker request")
        }
        return replies
    }

    private fun request(method: String, vararg extra: Pair<String, String>): ByteArray {
        val fields = ArrayList<Pair<String, String>>()
        fields.add("ServiceID" to SERVICE_ID)
        fields.add("ServiceType" to "3")
        fields.add("DataSessionID" to session.toString())
        fields.add("CSeq" to (++sequence).toString())
        fields.addAll(extra)
        return HiCarControlSession.encodeMessage("$method * DMSDP/1.0", fields)
    }

    private fun ack(cseq: String, id: Int): ByteArray = HiCarControlSession.encodeMessage(
        "DMSDP/1.0 200 OK",
        listOf(
            "ServiceID" to SERVICE_ID,
            "ServiceType" to "3",
            "DataSessionID" to id.toString(),
            "CSeq" to cseq,
        ),
    )

    private companion object {
        const val SERVICE_ID = "speaker1"
        val CSEQ = Regex("[0-9]{1,9}")
        val SESSION_ID = Regex("[0-9]{1,10}")
        val TRIGGER = Regex("msdp_trigger_method:\\s*([A-Z]+)\\s*")
        val TRANSPORT = Regex("client_port=([0-9]+)--1;server_port=([0-9]+)--1")
        val PARAMETER = Regex("([A-Za-z]+)=([^;,]*)")

        /**
         * `ParaAudio` as name/value pairs, e.g. `SampleRate=48000;Format=16;ChannelNum=2;Codec=0`.
         *
         * Read as a map rather than a fixed pattern: which names a phone sends, and in which order,
         * is not part of any document, and a pattern that insists on one order refused a session the
         * phone considered fine.
         */
        fun audioParameters(text: String): Map<String, String> {
            val values = LinkedHashMap<String, String>()
            for (match in PARAMETER.findAll(text)) {
                values[match.groupValues[1].lowercase()] = match.groupValues[2].trim()
            }
            return values
        }
    }
}
