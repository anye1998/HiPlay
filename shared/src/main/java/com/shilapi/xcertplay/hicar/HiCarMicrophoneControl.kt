package com.shilapi.xcertplay.hicar

import java.io.IOException
import java.util.Locale

/**
 * The `mic1` control exchange: the phone asks, we answer with a port, the phone connects.
 *
 * The order is the one OpenHC runs and this unit's phones follow: the phone's `SET_PARAMETER` with
 * `msdp_trigger_method: OPTIONS` is answered with a `200`, and then we send our own `OPTIONS` ask
 * (`TCP: 1`, `Fillp: 0`, `Codec` from the format, `Simple: 1`). The phone answers that, sends `SETUP`
 * with its `client_port`, and we reply with the `server_port` it should dial. Capture begins when
 * that connection arrives — there is no `PLAY` step in this flow, though one is tolerated.
 *
 * The format comes from the phone's own `ParaAudio` (or a later `AudioParameter`), not from what we
 * wish it had asked for. `2102` suggests 16 kHz mono PCM; a phone that ignores the suggestion and
 * asks for 48 kHz stereo AAC is served that, because the alternative is a stream it cannot decode.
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
    private var format = HiCarMicFormat.ANNOUNCED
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
        // A format restated on its own. Phones do this both after SETUP and, to correct what they
        // asked for, before it — so this is handled before the "is this session open" gate, and it is
        // always answered: an unanswered request is what makes a phone give up on the microphone.
        if (startLine.startsWith("SET_PARAMETER ")) {
            val requested = headers[PARA_AUDIO] ?: headers[AUDIO_PARAMETER]
            val updated = HiCarMicFormat.parse(requested)
            when {
                id != session ->
                    onLog("microphone: format '${requested ?: "none"}' for session $id, which is not open; acknowledged")

                !microphone.allowed ->
                    onLog("microphone: format '${requested ?: "none"}' restated while the microphone is off; acknowledged")

                requested == null -> onLog("microphone: SET_PARAMETER without a format; acknowledged as-is")
                updated == null ->
                    onLog("microphone: the phone restated '$requested', which this unit cannot record; kept $format")

                !updated.sameAudio(format) -> {
                    format = updated
                    microphone.reformat(updated)
                }

                else -> onLog("microphone: the phone restated the same format; nothing to change")
            }
            replies.add(response("200 OK", cseq, id))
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
            startLine.startsWith("GET_PARAMETER ") && body.isEmpty() -> replies.add(response("200 OK", cseq, id))
            // Deliberately silent, and said so: OpenHC — verified on this car — answers neither
            // RESETUP nor any other method outside the profile below, and a phone that wants the
            // stream again starts from the trigger with a new session. Answering invented replies is
            // how a working handshake gets broken; the 2026-12-04 car log shows a RESETUP followed by
            // a fresh trigger two lines later, and the stream ran.
            else -> onLog(
                "microphone: ${startLine.take(40)} is outside the profile and left unanswered" +
                    " (the phone starts a new session when it wants the stream)",
            )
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
                onLog(
                    "microphone: the phone asked for the microphone and it is switched off; refused — " +
                        "the handset will report a microphone failure",
                )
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
            val requested = headers[PARA_AUDIO]
            val parsed = HiCarMicFormat.parse(requested)
            format = when {
                requested == null -> HiCarMicFormat.ANNOUNCED
                parsed == null -> {
                    onLog(
                        "microphone: the phone asked for '$requested', which this unit cannot record; " +
                            "offering ${HiCarMicFormat.ANNOUNCED}",
                    )
                    HiCarMicFormat.ANNOUNCED
                }

                else -> parsed
            }
            retire()
            session = id
            opened = false
            onLog(
                "microphone: the phone wants the microphone (session $id, ${requested ?: "no format"}); " +
                    "answering, then capturing $format",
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
        if (opened && microphone.port in 1..65535) {
            // A repeated SETUP is answered with the port already open rather than a second listener.
            replies.add(setupReply(cseq, id, ports.first, ports.second, microphone.port))
            return
        }
        val port = try {
            microphone.open(format)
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
            // The compressed flag: 0 for PCM, 1 for AAC. Note that ParaAudio's Codec number is the
            // other way round, which is exactly the sort of thing that makes a phone hear garbage.
            "Codec" to format.codec.compressedFlag.toString(),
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

        /** Header names arrive lower-cased from the control session. */
        const val PARA_AUDIO = "paraaudio"
        const val AUDIO_PARAMETER = "audioparameter"

        /** Nine digits, as the speaker exchange has always allowed. */
        val CSEQ = Regex("[0-9]{1,9}")
        val SESSION_ID = Regex("[0-9]{1,10}")
    }
}
