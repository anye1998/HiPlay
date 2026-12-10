package com.shilapi.xcertplay.hicar

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * The device module of the DMSDP control channel: identity first, then the service catalogue.
 *
 * The phone asks who it is talking to ([COMMAND_DEVICE_INFO]), then which services this device can
 * offer ([COMMAND_SERVICE_REQUEST], a capability mask), and only after a service is announced does it
 * hand over an endpoint port for it. Each step refuses to run out of order, because answering step
 * three without step two is how a half-configured session looks to the phone.
 *
 * Ported from `DeviceBusiness` in huducat586/hicar-android-receiver (MIT), adapted from
 * Aki894/CarLink (MIT). The differences are deliberate and marked below: nothing is announced that
 * this build cannot actually serve.
 */
internal class HiCarDeviceBusiness(
    private val deviceId: String,
    private val model: String,
    private val ownerAddress: String,
    private val clientAddress: String,
    private val onLog: (String) -> Unit,
    /** True only when a decoder and a window are ready; until then the display service stays unannounced. */
    private val displayReady: () -> Boolean = { false },
    /** True when an AAC decoder and audio focus are available. */
    private val speakerReady: () -> Boolean = { false },
    /** True when the microphone may actually record (permission granted and the driver enabled it). */
    private val microphoneReady: () -> Boolean = { false },
    /** Called with the port the phone names for the video stream, before any RTSP happens. */
    private val onMediaEndpoint: (Int) -> Unit = {},
    /**
     * Called when the phone says navigation has taken the audio, and again when it lets go.
     *
     * The phone mixes guidance and music into one stream, so this flag is the only thing that tells
     * a receiver which of its two output channels the sound currently belongs on.
     */
    private val onNavFocus: (Boolean) -> Unit = {},
    /**
     * A phone audio-focus message (device module 4, types 1-5, 14, 15, 16 and 57).
     *
     * [split] marks the split-focus message (14, 16), [request] means it wants focus rather than
     * dropping it, [route] is the usage it named, and [multiPolicy] says a policy message (15) came
     * with a non-empty multi-bus policy. These four are what tell the router that the phone really
     * split guidance into its own lane — the one thing that makes the two sounds separable.
     */
    private val onAudioFocus: (split: Boolean, request: Boolean, route: HiCarAudioRoute?, multiPolicy: Boolean) -> Unit =
        { _, _, _, _ -> },
    /**
     * The canvas and density announced in the display service.
     *
     * The phone lays its whole HiCar desktop out from these two numbers, so they have to be the real
     * ones: announcing the 800×480 this build started with made it draw a 480p-era desktop into a
     * 1920×942 picture, every control about three times the size of the car's own (2026-11-28).
     */
    private val geometry: () -> HiCarDisplayGeometry = { HiCarDisplayGeometry.DEFAULT },
) {
    private var peer: String? = null
    private var exchanged = false
    private var displayAnnounced = false
    private var speakerAnnounced = false
    private var microphoneAnnounced = false

    /** True after the phone has confirmed our identity, which earlier steps require. */
    val ready: Boolean get() = exchanged

    /**
     * Forgets what a previous control connection negotiated.
     *
     * The phone keeps none of this state across a reconnect: it sends its identity again and expects
     * the services to be announced again. Sharing the flags would make the second attempt look like
     * a repeat — "device info repeated; ignoring" — and the phone would wait for an answer that this
     * side decided it had already given.
     */
    fun resetForNewSession() {
        peer = null
        exchanged = false
        displayAnnounced = false
        speakerAnnounced = false
        microphoneAnnounced = false
    }

    fun handle(module: Long, type: Long, body: ByteArray): List<ByteArray> {
        if (module == HiCarCodes.DMSDP_MODULE_MEDIA.toLong() && type == HiCarCodes.DMSDP_TYPE_WILDCARD) {
            return mediaEndpoint(body)
        }
        if (module == HiCarCodes.DMSDP_MODULE_ENTRY.toLong() && type == HiCarCodes.DMSDP_TYPE_NAV_FOCUS) {
            return navFocus(body)
        }
        if (module == MODULE_AUDIO && type in AUDIO_FOCUS_TYPES) return audioFocus(type.toInt(), body)
        if (module != HiCarCodes.DMSDP_MODULE_DEVICE.toLong() || type != HiCarCodes.DMSDP_TYPE_WILDCARD) {
            // The body is kept, in hex, for the same reason a refused request is: a message this
            // build cannot read is still the phone saying something, and 2026-12-10 22:02 lost the
            // phone's parting message this way — `module 3, type 0xFFFFFFFF, command 105, 4 bytes`
            // went into the log as "ignored" and the four bytes that may have said why never did.
            onLog(
                "DMSDP device module: module $module type ${number(type)}; no decoder in this build" +
                    hexTail(body, 0),
            )
            return emptyList()
        }
        if (body.isEmpty() || body.size > MAX_BODY_BYTES) throw HiCarWireException("device business limit")
        val reader = HiCarReader(body)
        val command = reader.readVarint() ?: throw HiCarWireException("invalid device business")
        return when (command) {
            HiCarCodes.DMSDP_COMMAND_DEVICE_INFO -> deviceInfo(body.copyOfRange(reader.position, body.size))
            HiCarCodes.DMSDP_COMMAND_SERVICE_REQUEST -> serviceRequest(body.copyOfRange(reader.position, body.size))
            else -> {
                onLog(
                    "DMSDP device command ${number(command.toLong())}, " +
                        "${body.size - reader.position} bytes; no decoder in this build" +
                        hexTail(body, reader.position),
                )
                emptyList()
            }
        }
    }

    /**
     * One phone audio-focus message, decoded to the four facts the router needs.
     *
     * Ported from `PhoneAudioFocus` in OpenHC 0.3.0:
     *
     * | type | body | meaning |
     * | --- | --- | --- |
     * | 1-4 | a decimal usage, e.g. `1` | wants focus for that usage (the type is the kind of focus) |
     * | 5 | the same | lets go of it |
     * | 14, 16 | `{"contentType":…,"focusType":…,"usage":…}` | focus for one split lane: 1-4 wants, 5 drops |
     * | 15 | `{"multiPolicy":…}` | the multi-bus policy; a non-empty policy means the phone is splitting |
     * | 57 | — | drops every focus |
     *
     * Nothing is answered: these are notifications. A body that does not parse is logged and left
     * alone, because a broken focus message must not end the session that carries the picture.
     */
    private fun audioFocus(type: Int, body: ByteArray): List<ByteArray> {
        val text = String(body, StandardCharsets.UTF_8).trim()
        val json = runCatching { JSONObject(text) }.getOrNull()
        val split = type == TYPE_SPLIT || type == TYPE_SPLIT_2
        fun intField(name: String): Int? = json?.optString(name, "")?.trim()?.toIntOrNull()
        val usage = when {
            type in 1..5 -> text.toIntOrNull()
            else -> intField("usage")
        }
        val focusType = intField("focusType")
        val request = when {
            type in 1..4 -> true
            split -> focusType != null && focusType in 1..4
            else -> false
        }
        val policy = json?.optString("multiPolicy", "").orEmpty()
        val multiPolicy = type == TYPE_POLICY && policy.isNotEmpty() && policy != "null"
        val route = usage?.let { HiCarAudioRoute.ofUsage(it) }
        val what = when {
            type == TYPE_ABANDON_ALL -> "drops every focus"
            type == TYPE_POLICY -> "policy" + (if (multiPolicy) " with multiPolicy (the phone splits)" else " without multiPolicy")
            request -> "wants focus"
            else -> "drops focus"
        }
        onLog(
            "phone audio focus: type $type" + (if (split) ", split" else "") + "; $what" +
                (usage?.let { "; usage $it" } ?: "") +
                (route?.let { " (${it.name.lowercase()})" } ?: ""),
        )
        onAudioFocus(split, request, route, multiPolicy)
        return emptyList()
    }

    /**
     * Navigation audio focus, the phone's only statement that a guidance prompt is playing.
     *
     * The frame is `{"navFocus":"HICAR","navPackageName":"com.amap…"}` while guidance owns the audio
     * and `"HICAR_STOP"` when it lets go. Everything else in this session is mixed into one RTP
     * stream, so this flag - and not a stream id - is what tells a receiver which output channel the
     * sound currently belongs on.
     *
     * Nothing is answered: the frame is a notification, and inventing a reply would be a message the
     * phone does not expect.
     */
    private fun navFocus(body: ByteArray): List<ByteArray> {
        val message = runCatching { JSONObject(String(body, StandardCharsets.UTF_8)) }.getOrNull()
        val focus = message?.optString("navFocus").orEmpty()
        val source = message?.optString("navPackageName").orEmpty()
        val active = focus.isNotEmpty() && focus != NAV_FOCUS_RELEASED
        onLog(
            "nav focus: " + (if (active) "guidance is talking" else "released") +
                (if (source.isEmpty()) "" else " ($source)") +
                "; the speaker follows",
        )
        onNavFocus(active)
        return emptyList()
    }

    /**
     * The identity exchange: the phone sends its device id and expects ours back.
     *
     * `localIp`/`remoteIp` are the addresses the phone has just been given, and `properties["2003"]`
     * is the model id — the same one the advertisement carries. `port` stays 0: this side never
     * accepts a media connection on an arbitrary port, the phone names one later.
     */
    private fun deviceInfo(json: ByteArray): List<ByteArray> {
        val incoming = try {
            val text = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(json))
                .toString()
            JSONObject(text)
        } catch (failure: JSONException) {
            throw HiCarWireException("device identity field")
        } catch (failure: CharacterCodingException) {
            throw HiCarWireException("device identity field")
        }
        val identity = incoming.optString("deviceId", "")
        if (identity.isEmpty() || identity.toByteArray(StandardCharsets.UTF_8).size > 256) {
            throw HiCarWireException("device identity field")
        }
        if (peer != null && peer != identity) throw HiCarWireException("device identity changed")
        val businessId = if (incoming.has("businessId")) incoming.optInt("businessId", -1) else 1
        if (businessId < 0) throw HiCarWireException("device business id")
        if (exchanged) {
            onLog("DMSDP device info repeated; ignoring")
            return emptyList()
        }
        val own = JSONObject()
            .put("deviceId", deviceId)
            .put("deviceName", DEVICE_NAME)
            .put("deviceType", 4)
            .put("btName", DEVICE_NAME)
            .put("localIp", ownerAddress)
            .put("remoteIp", clientAddress)
            .put("port", 0)
            .put("properties", JSONObject().put("2003", model))
            .put("businessId", businessId)
        // The geometry belongs here as well as in the display service (`DeviceMessageHandler` in
        // OpenHC sends both): 1005/1006 are the video size, 1011 the dpi, 1012/1013 the canvas. A
        // phone that reads the desktop layout from this object instead of from the service would
        // otherwise fall back to its own guess.
        own.getJSONObject("properties").apply {
            val shown = geometry()
            put("1005", shown.size.width)
            put("1006", shown.size.height)
            put("1011", shown.dpi)
            put("1012", shown.size.width)
            put("1013", shown.size.height)
        }
        // `5002` is how the reference tells the phone an uplink microphone exists; without it the
        // phone never offers `mic1` even when the mask below includes it.
        if (microphoneReady()) own.getJSONObject("properties").put("5002", true)
        val reply = packet(HiCarCodes.DMSDP_COMMAND_DEVICE_INFO, own)
        peer = identity
        exchanged = true
        onLog("DMSDP device info: answered with $DEVICE_NAME, model $model, ${ownerAddress} ↔ $clientAddress")
        return listOf(reply)
    }

    /**
     * The capability mask: bit 3 (value 8) is display, 4 is speaker, 2 is microphone.
     *
     * Only the display bit is interpreted for now, and only while [displayReady] is true. Announcing
     * a service this build cannot serve is worse than staying silent: the phone would open a video
     * connection that never produces a frame and report the whole car as broken.
     */
    private fun serviceRequest(mask: ByteArray): List<ByteArray> {
        if (!exchanged) throw HiCarWireException("service request order")
        if (mask.size != 4) throw HiCarWireException("service request order")
        var bits = 0L
        for (byte in mask) bits = (bits shl 8) or (byte.toLong() and 0xFF)
        val wanted = buildString {
            if (bits and MASK_DISPLAY != 0L) append(" display")
            if (bits and MASK_SPEAKER != 0L) append(" speaker")
            if (bits and MASK_MICROPHONE != 0L) append(" microphone")
        }.trim().ifEmpty { "none" }
        onLog(
            "DMSDP service request: mask 0x${bits.toString(16)} wants $wanted; " +
                "display ready=${displayReady()} announced=$displayAnnounced, " +
                "speaker ready=${speakerReady()} announced=$speakerAnnounced, " +
                "microphone ready=${microphoneReady()} announced=$microphoneAnnounced",
        )
        val replies = ArrayList<ByteArray>()
        if (bits and MASK_DISPLAY != 0L && !displayAnnounced && displayReady()) {
            val shown = geometry()
            replies.add(
                packet(
                    HiCarCodes.DMSDP_COMMAND_SERVICE_ANNOUNCE,
                    service(
                        DISPLAY_SERVICE_ID,
                        8,
                        JSONObject()
                            // `4001` is Android's density factor (dpi / 160), `1009`/`1010` the canvas
                            // in pixels. These three decide how large the phone draws everything it
                            // shows on this car.
                            .put("4001", shown.density)
                            .put("1009", shown.size.width)
                            .put("1010", shown.size.height),
                    ),
                ),
            )
            displayAnnounced = true
            onLog(
                "DMSDP display service announced: ${shown.size.width}×${shown.size.height} at " +
                    "${shown.dpi} dpi (density ${shown.density})",
            )
        }
        if (bits and MASK_SPEAKER != 0L && !speakerAnnounced && speakerReady()) {
            // The shape below is the one `DmsdpConfig.audioProfile` in OpenHC sends, and it is
            // verified there on real phones: `codecs`/`profiles` empty means "use the default AAC",
            // and the bus split lives in `extendInfo` under the two *named* keys. The first version
            // here put the policy in numeric fields (1000/1001/1002) that read like Huawei's guide;
            // this phone does not read them, so it kept navigation and music mixed into one stream
            // (reported 2026-11-28, "音乐跟导航没有分声道"). `currentVolume` and `soundEffect` are
            // sent as-is because the reference does, on the rule that the key set must not change.
            val capabilities = JSONObject()
                .put("codecs", JSONArray())
                .put("currentVolume", JSONObject().put("a", false))
                .put(
                    "extendInfo",
                    JSONObject()
                        .put("MultiAudioBusCap", "true")
                        .put("MultiAudioBusPolicy", "8:4096:1"),
                )
                .put("profiles", JSONArray())
                .put("soundEffect", 0)
            replies.add(
                packet(
                    HiCarCodes.DMSDP_COMMAND_SERVICE_ANNOUNCE,
                    service(
                        SPEAKER_SERVICE_ID,
                        4,
                        JSONObject()
                            // The reference sends these three empty. Ours carried sample-rate and
                            // channel lists; everything the phone acts on is in 2102, so a value here
                            // is at best ignored and at worst read as a format it cannot use.
                            .put("2003", "")
                            .put("2004", "")
                            .put("2005", "")
                            .put("2102", capabilities.toString()),
                    ),
                ),
            )
            speakerAnnounced = true
            onLog("DMSDP speaker service announced: AAC, audio capability 2102=$capabilities")
        }
        if (bits and MASK_MICROPHONE != 0L && !microphoneAnnounced && microphoneReady()) {
            // Same shape as the speaker: three empty strings, then the profile in 2102. The profile is
            // what makes the phone ask for PCM 16 kHz mono; without it the phone picks its own default
            // (AAC), which this uplink does not send. Key order matters on the wire, so it follows
            // `DmsdpConfig.Mic` in OpenHC rather than this file's taste.
            replies.add(
                packet(
                    HiCarCodes.DMSDP_COMMAND_SERVICE_ANNOUNCE,
                    service(
                        MICROPHONE_SERVICE_ID,
                        2,
                        JSONObject()
                            .put("2005", "")
                            .put("2004", "")
                            .put("2003", "")
                            .put("2102", MICROPHONE_PROFILE),
                    ),
                ),
            )
            microphoneAnnounced = true
            onLog("DMSDP microphone service announced: PCM 16 kHz mono uplink")
        }
        return replies
    }

    /** `deviceId` and `deviceName` are repeated per service; the phone matches them to the session. */
    private fun service(serviceId: String, serviceType: Int, properties: JSONObject): JSONObject = JSONObject()
        .put("deviceId", deviceId)
        .put("deviceName", DEVICE_NAME)
        .put("serviceId", serviceId)
        .put("serviceType", serviceType)
        .put("properties", properties)
        .put("status", JSONObject())

    /**
     * The phone names the port it will serve video on, then waits for this side to dial it.
     *
     * Nothing here dials yet — the RTSP/HiSight client is the next stage — but the port is reported
     * so the log proves the negotiation reached this point.
     */
    private fun mediaEndpoint(body: ByteArray): List<ByteArray> {
        val reader = HiCarReader(body)
        val command = reader.readVarint() ?: throw HiCarWireException("truncated media endpoint")
        val port = reader.readVarint() ?: throw HiCarWireException("truncated media endpoint")
        if (command != HiCarCodes.DMSDP_COMMAND_DEVICE_INFO || reader.remaining != 0) {
            throw HiCarWireException("unexpected media endpoint")
        }
        if (port !in 1..65535) throw HiCarWireException("unexpected media endpoint")
        if (!displayAnnounced) throw HiCarWireException("unexpected media endpoint")
        onLog("DMSDP media endpoint: the phone serves video on $clientAddress:$port")
        onMediaEndpoint(port)
        return emptyList()
    }

    /**
     * `$ | module 3 | type 0xFFFFFFFF | length | command | body`.
     *
     * The `$` prefix is what the control session uses to tell a binary service packet from HTTP-like
     * text; the length counts the command and body but not the eleven-byte header.
     */
    private fun packet(command: Int, json: JSONObject): ByteArray {
        val body = join(HiCarVarint.encode(command), json.toString().toByteArray(StandardCharsets.UTF_8))
        if (body.size > MAX_BODY_BYTES) throw HiCarWireException("device reply limit")
        val out = ByteArrayOutputStream(11 + body.size)
        out.write(BINARY_PREFIX.toInt())
        out.write(byteArrayOf(0, 0, 0, HiCarCodes.DMSDP_MODULE_DEVICE.toByte()))
        out.write(byteArrayOf(-1, -1, -1, -1))
        out.write(byteArrayOf(((body.size ushr 8) and 0xFF).toByte(), (body.size and 0xFF).toByte()))
        out.write(body)
        return out.toByteArray()
    }

    /**
     * A number in the form that reads best: small values as they are, large ones with their hex.
     *
     * `0xFFFFFFFF` is how the phone's wildcard is written everywhere else in this project, and
     * `4294967295` in a log line sends a reader to a calculator before it tells them anything.
     */
    private fun number(value: Long): String {
        // A varint that overflowed an Int arrives negative; the wire meant it unsigned.
        val shown = value and 0xFFFF_FFFFL
        return if (shown in 0..0xFF) "$shown" else "$shown (0x${shown.toString(16)})"
    }

    /**
     * Up to [HEX_TAIL_BYTES] bytes of [body] from [from], so an unreadable message still leaves a
     * fingerprint behind. Capped because a log line is not a packet dump.
     */
    private fun hexTail(body: ByteArray, from: Int): String {
        if (from < 0 || from >= body.size) return ""
        val end = minOf(body.size, from + HEX_TAIL_BYTES)
        val shown = (from until end).joinToString(" ") {
            (body[it].toInt() and 0xFF).toString(16).padStart(2, '0')
        }
        val rest = body.size - end
        return " [" + shown + (if (rest > 0) " … $rest more byte(s)]" else "]")
    }

    private companion object {
        /** Device messages on module 4 are the phone's audio statements. */
        const val MODULE_AUDIO = 4L
        const val TYPE_SPLIT = 14
        const val TYPE_SPLIT_2 = 16
        const val TYPE_POLICY = 15
        const val TYPE_ABANDON_ALL = 57
        val AUDIO_FOCUS_TYPES = setOf(1L, 2L, 3L, 4L, 5L, 14L, 15L, 16L, 57L)

        /** Enough of an unreadable body to identify it, not enough to make the log unreadable. */
        const val HEX_TAIL_BYTES = 16

        const val DEVICE_NAME = "HiCarLab"
        const val DISPLAY_SERVICE_ID = "display1"
        const val SPEAKER_SERVICE_ID = "speaker1"
        const val MICROPHONE_SERVICE_ID = "mic1"
        const val MAX_BODY_BYTES = 4096
        /** `navFocus` value that means guidance has let the audio go. Anything else is "talking". */
        const val NAV_FOCUS_RELEASED = "HICAR_STOP"
        const val BINARY_PREFIX = '$'.code.toByte()
        const val MASK_DISPLAY = 8L
        const val MASK_MICROPHONE = 2L
        const val MASK_SPEAKER = 4L

        /**
         * The microphone capability in `2102`: PCM only, 16 kHz, mono, 16 bit.
         *
         * `codecs` is a list of codec numbers (1 is PCM) and `channel` 16 means mono, 12 stereo. This
         * is `MicProfile.PCM_16K_MONO.json` from OpenHC, which is what the phone on this unit follows
         * when it decides what to ask for in `ParaAudio`; the uplink capture matches it exactly.
         */
        const val MICROPHONE_PROFILE =
            "{\"codecs\":[1],\"currentVolume\":{\"a\":false},\"extendInfo\":{}," +
                "\"profiles\":[{\"sampleRate\":16000,\"channel\":16,\"format\":1}],\"soundEffect\":0}"
    }
}
