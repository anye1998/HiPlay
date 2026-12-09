package com.shilapi.xcertplay.hicar

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.random.Random

/**
 * Answers the parameter negotiation and the RFCOMM business-channel request on the 0xFE35 channel.
 *
 * The phone first asks for the cipher version, a device summary and the framing style (kind 0);
 * only after all three answers does it ask where the business channel lives (kind 2). The car may
 * not answer with a guessed port: the reply carries the port the system actually assigned to the
 * 0xFE36 server socket, so a missing port is a hard failure instead of a fixed channel number.
 *
 * ## When the car dialled (initiator)
 *
 * A channel this side opened is not the same conversation. The phone accepted the socket and then
 * waits for the car to speak, so a car that only answers is hung up on within milliseconds — that is
 * what `HiCar channel closed: IOException` right after `redial: … connected on the control channel`
 * was on 2026-12-10. On such a channel the car is the initiator and the flow is GGBondLab/OpenHC's
 * (`NearbySession(initiator = true)`):
 *
 * 1. [opening] — a connect-id frame followed by the plaintext version/summary/encryption request;
 * 2. the phone answers those three (tags 2, 4, 6) instead of asking them, which is what completes
 *    [complete] here;
 * 3. the car then asks the phone to open a **new** RFCOMM channel for authentication —
 *    command 3, business 19, protocol 0 — and the phone answers command 4 with its channel number
 *    ([authChannel]) and, usually, the service UUID it registered for it.
 *
 * The encryption request is sent as 0 on purpose: this build answers "no encryption" when the phone
 * asks (see the tag 5 branch), the phone has accepted that in every session so far, and a channel
 * that expects encrypted frames would fail here rather than negotiate something this build cannot
 * read.
 */
internal class HiCarChannelNegotiator(
    private val summary: ByteArray,
    /** True when this car dialled the phone, so the car speaks first and asks for the auth channel. */
    private val initiator: Boolean = false,
    /** Business tag the phone echoes back in its answer; the phone's device name in practice. */
    private val authTag: ByteArray = ByteArray(0),
    /** Six-digit identifier sent as the connect id; fixed in tests, random on a device. */
    private val connectId: Int = Random.nextInt(CONNECT_ID_MIN, CONNECT_ID_MAX + 1),
    /**
     * Kept last on purpose: it is the only lambda, so a trailing-lambda call binds to it. Putting a
     * new parameter after it silently re-binds `HiCarChannelNegotiator(x) { 0 }` — which is how the
     * cable control lost its business channel while this file was being edited.
     */
    private val businessChannel: () -> Int,
) {
    var seenMask: Int = 0
        private set

    var businessAnnounced: Boolean = false
        private set

    val complete: Boolean get() = seenMask == ALL_SEEN

    /** The RFCOMM channel the phone opened for authentication; null until it answers command 3. */
    var authChannel: Int? = null
        private set

    /** The UUID the phone registered for that channel, when it sent one. */
    var authUuid: ByteArray? = null
        private set

    /** The phone's refusal status for command 3, when it refused. */
    var authRefused: Int? = null
        private set

    /**
     * Why an accepted-looking answer to command 3 still cannot be used, in words.
     *
     * Kept apart from [authRefused] because the phone did **not** refuse: it said yes and named
     * something this side cannot dial. Folding the two together would report a refusal that never
     * happened, which is worse than saying nothing.
     */
    var authProblem: String? = null
        private set

    /**
     * The encryption switch the phone sent in tag 6, or null when it has not answered yet.
     *
     * This side asks for plaintext ([opening] sends [PLAINTEXT]) and this build only reads
     * plaintext, so a 1 here is the one answer that cannot be served. It is kept as a field rather
     * than thrown at once so the caller can say *why* the channel is about to stop, instead of
     * leaving "encrypted before authentication" as the only trace.
     */
    var peerFraming: Int? = null
        private set

    /** Frames this class wants written after the current reply; flushed by the caller. */
    private val pending = ArrayList<ByteArray>(1)
    private var askedForAuth = false

    init {
        require(!initiator || authTag.isNotEmpty()) { "an initiator needs a business tag" }
        require(!initiator || connectId in CONNECT_ID_MIN..CONNECT_ID_MAX) { "connect id" }
    }

    /**
     * The frames a car that dialled the phone must write before it reads anything.
     *
     * Empty for the ordinary direction, where the phone is the one that starts talking.
     */
    fun opening(): ByteArray {
        if (!initiator) return ByteArray(0)
        val connect = HiCarWire.encode(
            HiCarFrame(
                KIND_PARAMETERS,
                0,
                HiCarTlv.encode(TAG_CONNECT_ID, connectId.toString().toByteArray(Charsets.US_ASCII)),
            ),
        )
        // Tag 5 is the encryption switch, not "framing": the value here is the same 0 this side
        // answers with, so the channel stays plaintext in both directions.
        val request = HiCarWire.encode(
            HiCarFrame(
                KIND_PARAMETERS,
                0,
                join(
                    HiCarTlv.encode(TAG_VERSION, byteArrayOf(SUPPORTED_CCMP_VERSION.toByte())),
                    HiCarTlv.encode(TAG_SUMMARY, summary),
                    HiCarTlv.encode(TAG_ENCRYPTION, byteArrayOf(PLAINTEXT.toByte())),
                ),
            ),
        )
        return join(connect, request)
    }

    /** Frames queued by the last [respond]: the auth-channel request, once the handshake is done. */
    fun takePending(): List<ByteArray> {
        if (pending.isEmpty()) return emptyList()
        val out = ArrayList<ByteArray>(pending)
        pending.clear()
        return out
    }

    fun respond(frame: HiCarFrame): ByteArray? {
        if (frame.encrypted) throw HiCarWireException("encrypted before authentication")
        val replies = ByteArrayOutputStream()
        for (field in HiCarTlv.fields(frame.payload)) {
            val reply = when {
                frame.kind == KIND_PARAMETERS && field.tag in TAG_VERSION..TAG_ENCRYPTION + 1 ->
                    parameter(field)

                frame.kind == KIND_BUSINESS && field.tag == TAG_CREATE_REQUEST -> businessRequest(field)

                // The phone's answer to command 3, only ever on a channel this car opened.
                frame.kind == KIND_BUSINESS && field.tag == TAG_CREATE_RESPONSE && initiator ->
                    readAuthChannel(field.value)

                else -> null
            }
            if (reply != null) replies.write(reply, 0, reply.size)
        }
        if (initiator && complete) askForAuthChannel()
        return if (replies.size() == 0) null else HiCarWire.encode(HiCarFrame(frame.kind, 0, replies.toByteArray()))
    }

    /**
     * Queues command 3 exactly once, after the three answers arrived.
     *
     * Nothing is thrown when it cannot be sent: a phone that will not open a channel is a session
     * that ends with a log line, not a protocol violation that kills the control channel.
     */
    private fun askForAuthChannel() {
        if (askedForAuth) return
        askedForAuth = true
        val request = join(
            HiCarVarint.encode(BLUETOOTH_CHANNEL),
            HiCarVarint.encode(HiCarCodes.BUSINESS_KIND_CONTROL),
            HiCarVarint.encode(authTag.size),
            authTag,
            HiCarVarint.encode(PROTOCOL_RFCOMM),
        )
        pending.add(
            HiCarWire.encode(
                HiCarFrame(KIND_BUSINESS, 0, HiCarTlv.encode(TAG_CREATE_REQUEST, request)),
            ),
        )
    }

    /** Command 4: status, port, channel, business, tag, protocol and (for RFCOMM) the UUID. */
    private fun readAuthChannel(value: ByteArray): ByteArray? {
        val reader = HiCarReader(value)
        val status = reader.readVarint() ?: throw HiCarWireException("auth channel reply")
        val port = reader.readVarint() ?: throw HiCarWireException("auth channel reply")
        reader.readVarint() ?: throw HiCarWireException("auth channel reply")
        val business = reader.readVarint() ?: throw HiCarWireException("auth channel reply")
        val tagLength = reader.readVarint() ?: throw HiCarWireException("auth channel reply")
        if (tagLength > MAX_BUSINESS_TAG) throw HiCarWireException("auth channel reply")
        val tag = reader.readBytes(tagLength) ?: throw HiCarWireException("auth channel reply")
        val protocol = reader.readVarint() ?: throw HiCarWireException("auth channel reply")
        val uuidLength = if (reader.remaining > 0) reader.readVarint() else null
        val uuid = uuidLength?.let { length ->
            // Zero is legal and means "no UUID": the phone still registered the channel under the
            // business service, which is what the dial falls back to.
            if (length > 64) throw HiCarWireException("auth channel reply")
            reader.readBytes(length) ?: throw HiCarWireException("auth channel reply")
        }
        if (tag.contentEquals(authTag) && business == HiCarCodes.BUSINESS_KIND_CONTROL &&
            protocol == PROTOCOL_RFCOMM && status == STATUS_ACCEPTED
        ) {
            if (port !in MIN_RFCOMM_CHANNEL..MAX_RFCOMM_CHANNEL) {
                // Accepted, but with a channel number this side cannot dial. GGBondLab/OpenHC
                // reports this as a refusal; here it gets its own sentence, because the driver
                // reading the log needs to know the phone said yes to a channel that is not a
                // channel rather than that it said no.
                authProblem = "it accepted, but named RFCOMM channel $port, outside " +
                    "$MIN_RFCOMM_CHANNEL..$MAX_RFCOMM_CHANNEL"
                return null
            }
            authChannel = port
            authUuid = uuid
            // The last answer wins: a repeat that finally names a usable channel should not leave
            // an older complaint standing.
            authProblem = null
            authRefused = null
        } else if (tag.contentEquals(authTag) && status != STATUS_ACCEPTED) {
            // Refused: worth a line of its own, because the phone can be asked again next round.
            authRefused = status
            authProblem = null
        }
        return null
    }

    /**
     * One parameter field: tags 1/3/5 are the phone's requests in the ordinary direction and tags
     * 2/4/6 are its answers on a channel this car opened. Both count towards [complete], because
     * either pair is the same fact learned in a different direction.
     */
    private fun parameter(field: HiCarField): ByteArray? {
        val request = field.tag % 2 == 1
        return when (field.tag) {
            TAG_VERSION, TAG_VERSION + 1 -> {
                if (field.value.isEmpty() || field.value.size > 4) throw HiCarWireException("CCMP version")
                if (request) {
                    val version = field.value[0].toInt() and 0xFF
                    if (version < MIN_CCMP_VERSION) throw HiCarWireException("CCMP version")
                }
                seenMask = seenMask or SEEN_VERSION
                if (request) HiCarTlv.encode(TAG_VERSION + 1, byteArrayOf(SUPPORTED_CCMP_VERSION.toByte())) else null
            }

            TAG_SUMMARY, TAG_SUMMARY + 1 -> {
                if (field.value.isEmpty() || field.value.size > 256) throw HiCarWireException("summary")
                seenMask = seenMask or SEEN_SUMMARY
                if (request) HiCarTlv.encode(TAG_SUMMARY + 1, summary) else null
            }

            else -> {
                val framing = field.value.singleOrNull()?.toInt()?.and(0xFF)
                    ?: throw HiCarWireException("framing")
                // Only a request is a capability this side must be able to meet. An answer of 1 means
                // the phone wants encrypted frames, which this build does not read; that is recorded
                // in [peerFraming] so the caller can name the reason, and the next frame then fails
                // with "encrypted before authentication" instead of being misparsed.
                if (request && framing > MAX_FRAMING) throw HiCarWireException("framing")
                seenMask = seenMask or SEEN_ENCRYPTION
                if (!request) peerFraming = framing
                if (request) HiCarTlv.encode(TAG_ENCRYPTION + 1, byteArrayOf(PLAINTEXT.toByte())) else null
            }
        }
    }

    /** Command 3 from the phone: it asks which channel our business (authentication) listener is on. */
    private fun businessRequest(field: HiCarField): ByteArray? {
        if (!complete) throw HiCarWireException("business channel unavailable")
        val channel = businessChannel()
        if (channel !in MIN_RFCOMM_CHANNEL..MAX_RFCOMM_CHANNEL) {
            throw HiCarWireException("business channel unavailable")
        }
        val request = HiCarReader(field.value)
        val transport = request.readVarint() ?: throw HiCarWireException("business tag")
        val business = request.readVarint() ?: throw HiCarWireException("business tag")
        val tagLength = request.readVarint() ?: throw HiCarWireException("business tag")
        if (tagLength > MAX_BUSINESS_TAG) throw HiCarWireException("business tag")
        request.readBytes(tagLength) ?: throw HiCarWireException("business tag")
        val protocol = request.readVarint() ?: throw HiCarWireException("business tag")
        if (transport != HiCarCodes.BUSINESS_TRANSPORT_RFCOMM ||
            business != HiCarCodes.BUSINESS_KIND_CONTROL ||
            protocol != 0 ||
            request.remaining != 0
        ) {
            throw HiCarWireException("unsupported business")
        }
        businessAnnounced = true
        return HiCarTlv.encode(
            TAG_CREATE_RESPONSE,
            join(
                HiCarVarint.encode(STATUS_ACCEPTED),
                HiCarVarint.encode(channel),
                field.value,
                HiCarVarint.encode(16),
                uuidBytes(HiCarCodes.SERVICE_BUSINESS),
            ),
        )
    }

    private companion object {
        const val KIND_PARAMETERS = 0
        const val KIND_BUSINESS = 2
        const val TAG_VERSION = 1
        const val TAG_SUMMARY = 3
        const val TAG_ENCRYPTION = 5
        const val TAG_CONNECT_ID = 15
        const val TAG_CREATE_REQUEST = 3
        const val TAG_CREATE_RESPONSE = 4
        const val MIN_CCMP_VERSION = 2
        const val SUPPORTED_CCMP_VERSION = 2
        const val MAX_FRAMING = 2
        const val PLAINTEXT = 0
        const val MIN_RFCOMM_CHANNEL = 1
        const val MAX_RFCOMM_CHANNEL = 30
        const val MAX_BUSINESS_TAG = 128
        const val ALL_SEEN = 1 or 2 or 4
        const val SEEN_VERSION = 1
        const val SEEN_SUMMARY = 2
        const val SEEN_ENCRYPTION = 4
        const val BLUETOOTH_CHANNEL = 2
        const val PROTOCOL_RFCOMM = 0
        const val STATUS_ACCEPTED = 0
        const val CONNECT_ID_MIN = 100_000
        const val CONNECT_ID_MAX = 999_999
    }
}

/** 16-byte big-endian form of a Bluetooth base UUID, as the business-channel reply carries it. */
internal fun uuidBytes(uuid: UUID): ByteArray {
    val buffer = ByteBuffer.allocate(16)
    buffer.putLong(uuid.mostSignificantBits)
    buffer.putLong(uuid.leastSignificantBits)
    return buffer.array()
}
