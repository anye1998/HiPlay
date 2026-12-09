package com.shilapi.xcertplay.hicar

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import kotlin.random.Random

/**
 * The nearby handshake on the cable's control channel.
 *
 * On the cable the port named in the car-info block is **not** a DMSDP port. It is the control channel
 * (channel 6), and the whole nearby handshake that Bluetooth carries in a wireless session runs over
 * this one TCP connection instead (`ControlLink` in OpenHC: "有线：控制监听开在 carInfo 里的端口，
 * 手机在控制通道上请求业务 19 做认证"). The sequence, taken from `NearbySession` (USB branch) in
 * GGBondLab/OpenHC (GPL-3.0-only):
 *
 * ```
 * car  → 7F | kind 0 | TLV 15 connectId                 (sent first, plaintext)
 * phone → kind 0 | TLV 1 version, TLV 3 summary, TLV 5 encryption, TLV 16, TLV 18
 * car  → kind 0 | TLV 2 version=2, TLV 4 own deviceId, TLV 6 encryption switch
 * phone → kind 2 or 4 | TLV 3 create socket, business 19 "hicarAuth", protocol TCP
 * car  → same kind | TLV 4 status 0, port of a fresh TCP listener, request echoed
 * phone connects to that port; HiChain runs over it (no nearby frame on it)
 * phone → kind 2 or 4 | TLV 3 create socket, business 20 "DMSDP"
 * car  → TLV 4 status 0, entry port   (held until authentication has produced a key)
 * ```
 *
 * The frame format, the varints and the CRC are the ones the Bluetooth control channel already uses
 * (`HiCarWire`), which is why the parameter negotiation is delegated to [HiCarChannelNegotiator] —
 * the answers that work on Bluetooth (version 2, own identity, encryption off) are the same ones here.
 *
 * No I/O: the caller writes what [feed] returns. Not thread-safe except [onSessionKey], which may
 * arrive from the authentication socket's thread.
 */
internal class HiCarCableControl(
    /** The identity the summary answer carries: 64 upper-case hex digits, US-ASCII. */
    deviceId: ByteArray,
    /** The car's own Bluetooth address as text, for TLV 7/8; empty when there is none. */
    private val bluetoothAddress: String,
    /**
     * Opens a fresh TCP listener for the authentication socket and returns its port, or null with a
     * line in the log. Called for business 19.
     */
    private val openAuthenticationPort: () -> Int?,
    /** The DMSDP entry port once authentication has produced a key, or null before that. Business 20. */
    private val entryPort: () -> Int?,
    /**
     * Writes one frame to the control connection.
     *
     * [onSessionKey] runs on the authentication socket's thread, while the reader is blocked waiting
     * for the phone — which is waiting for exactly that answer. So the held reply is written from
     * here rather than handed to the reader. The caller serialises writes.
     */
    private val send: (ByteArray) -> Unit,
    private val onLog: (String) -> Unit,
    /**
     * Something worth remembering about the phone, once the cable session has a key.
     *
     * The phone announces its own Bluetooth address on this channel (TLV 8), and that address is the
     * one the wireless side would have to dial. A cable session therefore teaches the car which phone
     * it has been paired with, which is what makes the next wireless start possible without a tap.
     */
    private val onPhoneAddress: (String) -> Unit = {},
) {
    private val negotiator = HiCarChannelNegotiator(summary = deviceId, businessChannel = { 0 })
    private val decoder = HiCarFrameDecoder()
    private val lock = Any()

    /** The business-20 request that arrived before a key existed, with the kind it came in. */
    private var heldDataRequest: Pair<Int, ByteArray>? = null

    /** The phone's own Bluetooth address, as announced on this channel; null when it never said. */
    @Volatile private var phoneAddress: String? = null

    /** The one frame the responder sends before anything is asked for. */
    fun greeting(): ByteArray = HiCarWire.encode(
        HiCarFrame(KIND_PARAMETERS, 0, HiCarTlv.encode(TAG_CONNECT_ID, connectId())),
    )

    /** Feeds bytes read from the control connection; returns the frames to write back, in order. */
    fun feed(buffer: ByteArray, count: Int): List<ByteArray> {
        val out = ArrayList<ByteArray>(2)
        for (frame in decoder.feed(buffer, count)) {
            if (frame.encrypted) {
                onLog(
                    "cable: an encrypted control frame arrived (kind ${frame.kind}, ${frame.payload.size} " +
                        "bytes); this build answers the encryption switch with off, as it does on " +
                        "Bluetooth, so it cannot read that frame",
                )
                continue
            }
            var summary = "kind=${frame.kind}, ${frame.payload.size} bytes"
            when (frame.kind) {
                KIND_PARAMETERS -> {
                    for (field in HiCarTlv.fields(frame.payload)) {
                        when (field.tag) {
                            TAG_ENCRYPTION_REQUEST -> onLog(
                                "cable: the phone asked for encryption=" +
                                    (field.value.firstOrNull()?.toInt()?.and(0xFF) ?: -1) +
                                    "; answered off",
                            )

                            TAG_BLUETOOTH_REQUEST -> {
                                onLog("cable: the phone asked for this car's Bluetooth address")
                                if (bluetoothAddress.isNotEmpty()) {
                                    out.add(
                                        HiCarWire.encode(
                                            HiCarFrame(
                                                KIND_PARAMETERS,
                                                0,
                                                HiCarTlv.encode(
                                                    TAG_BLUETOOTH_RESPONSE,
                                                    bluetoothAddress.toByteArray(StandardCharsets.US_ASCII),
                                                ),
                                            ),
                                        ),
                                    )
                                }
                            }

                            TAG_BLUETOOTH_RESPONSE -> {
                                val phone = String(field.value, StandardCharsets.US_ASCII).trim()
                                phoneAddress = phone
                                onLog("cable: the phone's Bluetooth address is $phone")
                            }

                            else -> Unit
                        }
                    }
                    negotiator.respond(frame)?.let(out::add)
                    if (negotiator.complete) onLog("cable: the nearby handshake is complete")
                }

                KIND_MESSAGE, KIND_RESOURCE -> {
                    handleSocketLayer(frame)?.let(out::add)
                }

                else -> onLog("cable: control frame $summary is not handled on the cable")
            }
        }
        return out
    }

    /**
     * A session key exists now. Answers the business-20 request that had to be held: the DMSDP
     * listener is not opened before authentication, so the port did not exist yet.
     */
    fun onSessionKey() {
        // The phone got through the handshake, so it is a phone this car has really talked to: that
        // is the condition for dialling it later. Remembered before the early return below, because
        // a phone that joined the DMSDP side is exactly as real as one that asked for it first.
        phoneAddress?.takeIf { it.isNotEmpty() }?.let(onPhoneAddress)
        val (heldKind, heldValue) = synchronized(lock) {
            heldDataRequest.also { heldDataRequest = null }
        } ?: return
        val port = entryPort() ?: return
        onLog("cable: authentication is done; the held DMSDP request is answered with port $port")
        // Built exactly as a fresh answer would be, with the request's own fields echoed.
        send(accept(heldKind, heldValue, port))
    }

    private fun handleSocketLayer(frame: HiCarFrame): ByteArray? {
        var reply: ByteArray? = null
        for (field in HiCarTlv.fields(frame.payload)) {
            if (field.tag != CMD_CREATE_REQUEST) {
                onLog("cable: socket-layer tag ${field.tag} is not handled on the cable")
                continue
            }
            val request = HiCarReader(field.value)
            val channel = request.readVarint() ?: return null
            val business = request.readVarint() ?: return null
            val size = request.readVarint() ?: return null
            if (size > MAX_TAG_BYTES) return null
            val tag = request.readBytes(size) ?: return null
            val protocol = request.readVarint() ?: return null
            val name = String(tag, StandardCharsets.UTF_8)
            val text = "cable: the phone asked for a socket (channel $channel, business $business " +
                "\"$name\", protocol $protocol)"
            val port: Int
            when {
                protocol and PROTOCOL_TCP == 0 -> {
                    onLog("$text; refused, it does not include TCP")
                    port = -1
                }

                business == BUSINESS_AUTH -> {
                    port = openAuthenticationPort() ?: -1
                    onLog(if (port > 0) "$text; authentication port $port" else "$text; refused, no port could be opened")
                }

                business == BUSINESS_DMSDP -> {
                    val ready = entryPort()
                    if (ready == null) {
                        // OpenHC holds this event until the key exists; answering with a port whose
                        // listener refuses unauthenticated peers is what the 21:23 log showed.
                        synchronized(lock) { heldDataRequest = frame.kind to field.value }
                        onLog("$text; held until authentication is done")
                        continue
                    }
                    port = ready
                    onLog("$text; entry port $port")
                }

                else -> {
                    onLog("$text; refused, unknown business")
                    port = -1
                }
            }
            reply = if (port > 0) {
                accept(frame.kind, field.value, port)
            } else {
                HiCarWire.encode(
                    HiCarFrame(
                        frame.kind,
                        0,
                        HiCarTlv.encode(
                            CMD_CREATE_RESPONSE,
                            join(
                                HiCarVarint.encode(STATUS_REJECTED),
                                HiCarVarint.encode(0),
                                HiCarVarint.encode(channel),
                                HiCarVarint.encode(business),
                                HiCarVarint.encode(tag.size),
                                tag,
                                HiCarVarint.encode(0),
                            ),
                        ),
                    ),
                )
            }
        }
        return reply
    }

    /** Status 0, the port, then the request's own channel/business/tag/protocol, as OpenHC answers. */
    private fun accept(kind: Int, requestValue: ByteArray, port: Int): ByteArray = HiCarWire.encode(
        HiCarFrame(kind, 0, HiCarTlv.encode(CMD_CREATE_RESPONSE, join(HiCarVarint.encode(0), HiCarVarint.encode(port), requestValue))),
    )

    private companion object {
        /** Channel management: the first kind both sides speak. */
        const val KIND_PARAMETERS = 0
        const val KIND_MESSAGE = 2
        const val KIND_RESOURCE = 4

        const val TAG_ENCRYPTION_REQUEST = 5
        const val TAG_BLUETOOTH_REQUEST = 7
        const val TAG_BLUETOOTH_RESPONSE = 8
        const val TAG_CONNECT_ID = 15

        const val CMD_CREATE_REQUEST = 3
        const val CMD_CREATE_RESPONSE = 4

        const val STATUS_REJECTED = 1
        const val PROTOCOL_TCP = 1
        const val BUSINESS_AUTH = HiCarCodes.BUSINESS_KIND_CONTROL
        const val BUSINESS_DMSDP = HiCarCodes.DATA_BUSINESS

        const val MAX_TAG_BYTES = 128

        /** connectId: six decimal digits, as the tag carries it as text. */
        fun connectId(): ByteArray = Random.nextInt(100_000, 1_000_000).toString()
            .toByteArray(StandardCharsets.US_ASCII)
    }
}
