package com.shilapi.xcertplay.hicar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

/**
 * The `mic1` exchange, driven message by message.
 *
 * This is the code that took the whole session down when a phone used its voice assistant
 * (2026-12-04): every field it did not expect was thrown as a protocol violation, and the control
 * channel treats that as fatal. So the tests are mostly about what must **not** happen — no throw,
 * no silence where an answer is owed, and the picture surviving a microphone that cannot open.
 *
 * The exchange itself is OpenHC's, which is the one this unit's phones follow: answer the trigger
 * with a `200`, ask back for TCP, then tell the phone which port to dial.
 */
class HiCarMicrophoneControlTest {
    @Test
    fun aTriggerIsAnsweredBeforeTheCapabilityAsk() {
        val mic = FakeMic()
        val control = HiCarMicrophoneControl(mic)

        val replies = control.receive("SET_PARAMETER * DMSDP/1.0", trigger(), body("OPTIONS"))

        assertEquals("the trigger and our OPTIONS ask", 2, replies!!.size)
        val ack = message(replies[0])
        assertEquals("DMSDP/1.0 200 OK", ack.startLine)
        assertEquals("11", ack["cseq"])
        assertEquals("mic1", ack["serviceid"])
        assertEquals("2", ack["servicetype"])
        assertEquals("7", ack["datasessionid"])

        val ask = message(replies[1])
        assertEquals("OPTIONS * DMSDP/1.0", ask.startLine)
        assertEquals("the phone must dial us, not the other way round", "1", ask["tcp"])
        assertEquals("PCM", "0", ask["codec"])
        assertEquals("1", ask["simple"])
        assertEquals("0", ask["fillp"])
        assertEquals("aes128-ctr", ask["cryptoalg"])
    }

    @Test
    fun setupIsAnsweredWithThePortThePhoneShouldDial() {
        val mic = FakeMic()
        val control = HiCarMicrophoneControl(mic)
        control.receive("SET_PARAMETER * DMSDP/1.0", trigger(), body("OPTIONS"))

        val replies = control.receive(
            "SETUP * DMSDP/1.0",
            mapOf(
                "serviceid" to "mic1",
                "servicetype" to "2",
                "datasessionid" to "7",
                "cseq" to "12",
                "transport" to "RTP/AVP/UDP;unicast;client_port=32000--1",
            ),
            ByteArray(0),
        )

        assertEquals(1, replies!!.size)
        val answer = message(replies[0])
        assertEquals("DMSDP/1.0 200 OK", answer.startLine)
        assertEquals("12", answer["cseq"])
        assertEquals(
            "RTP/AVP/UDP;unicast;client_port=32000--1;server_port=45678--1",
            answer["transport"],
        )
        assertEquals("one listener per session", 1, mic.opened)
    }

    @Test
    fun aRepeatedSetupReusesTheOpenPort() {
        val mic = FakeMic()
        val control = HiCarMicrophoneControl(mic)
        control.receive("SET_PARAMETER * DMSDP/1.0", trigger(), body("OPTIONS"))
        val setup = mapOf(
            "serviceid" to "mic1",
            "servicetype" to "2",
            "datasessionid" to "7",
            "cseq" to "12",
            "transport" to "RTP/AVP/UDP;unicast;client_port=32000--1",
        )
        control.receive("SETUP * DMSDP/1.0", setup, ByteArray(0))

        val again = control.receive("SETUP * DMSDP/1.0", setup + ("cseq" to "13"), ByteArray(0))

        assertEquals(1, mic.opened)
        assertEquals("13", message(again!![0])["cseq"])
        assertEquals(
            "RTP/AVP/UDP;unicast;client_port=32000--1;server_port=45678--1",
            message(again[0])["transport"],
        )
    }

    @Test
    fun messagesThisBuildDoesNotKnowAreLeftAloneInsteadOfThrown() {
        val mic = FakeMic()
        val control = HiCarMicrophoneControl(mic)
        control.receive("SET_PARAMETER * DMSDP/1.0", trigger(), body("OPTIONS"))

        // Every one of these used to be a `HiCarWireException`, which closed the control channel and
        // with it the picture.
        for ((startLine, headers) in listOf(
            "SET_PARAMETER * DMSDP/1.0" to trigger() + ("cseq" to "not a number"),
            "SET_PARAMETER * DMSDP/1.0" to trigger() + ("datasessionid" to "-"),
            "SETUP * DMSDP/1.0" to trigger() + ("transport" to "no ports here"),
            "SETUP * DMSDP/1.0" to trigger() + ("transport" to "RTP/AVP/UDP;unicast;client_port=0-0"),
            "ANNOUNCE * DMSDP/1.0" to trigger(),
        )) {
            val replies = control.receive(startLine, headers, ByteArray(0))
            assertNotNull("$startLine must be answered with a list, not null", replies)
            assertTrue("$startLine must not be answered with a refusal", replies!!.isEmpty())
        }
    }

    @Test
    fun aMicrophoneThatIsSwitchedOffIsRefusedAndChangesNothing() {
        val mic = FakeMic(allow = false)
        val control = HiCarMicrophoneControl(mic)

        val replies = control.receive("SET_PARAMETER * DMSDP/1.0", trigger(), body("OPTIONS"))

        assertEquals(1, replies!!.size)
        assertEquals("DMSDP/1.0 403 Forbidden", message(replies[0]).startLine)
        assertEquals(0, mic.opened)
    }

    @Test
    fun teardownReleasesThePort() {
        val mic = FakeMic()
        val control = HiCarMicrophoneControl(mic)
        control.receive("SET_PARAMETER * DMSDP/1.0", trigger(), body("OPTIONS"))
        control.receive(
            "SETUP * DMSDP/1.0",
            mapOf(
                "serviceid" to "mic1",
                "servicetype" to "2",
                "datasessionid" to "7",
                "cseq" to "12",
                "transport" to "RTP/AVP/UDP;unicast;client_port=32000--1",
            ),
            ByteArray(0),
        )

        val replies = control.receive("SET_PARAMETER * DMSDP/1.0", trigger(cseq = "14"), body("TEARDOWN"))

        assertEquals("DMSDP/1.0 200 OK", message(replies!![0]).startLine)
        assertEquals("the listener and the capture stop with the session", 0, mic.port)
        assertTrue("stop is called, and calling it more than once is harmless", mic.stopped >= 1)
    }

    @Test
    fun aPlayIsOnlyAcknowledged() {
        // This flow starts capture when the phone connects; a phone that still sends PLAY must not
        // be left waiting for an answer.
        val mic = FakeMic()
        val control = HiCarMicrophoneControl(mic)
        control.receive("SET_PARAMETER * DMSDP/1.0", trigger(), body("OPTIONS"))

        val replies = control.receive("PLAY * DMSDP/1.0", trigger(), ByteArray(0))

        assertEquals("DMSDP/1.0 200 OK", message(replies!![0]).startLine)
    }

    private fun trigger(cseq: String = "11", simple: String = "1"): Map<String, String> = mapOf(
        "serviceid" to "mic1",
        "servicetype" to "2",
        "datasessionid" to "7",
        "cseq" to cseq,
        "simple" to simple,
        "paraaudio" to "SampleRate=16000;Format=16;ChannelNum=1;Codec=1",
    )

    private fun body(trigger: String): ByteArray =
        "msdp_trigger_method: $trigger\r\n".toByteArray(StandardCharsets.US_ASCII)

    private class FakeMic(var allow: Boolean = true) : HiCarMicEndpoint {
        var opened = 0
        var stopped = 0
        private var bound = 0
        override val port: Int get() = bound
        override val allowed: Boolean get() = allow
        override fun open(): Int {
            opened++
            bound = 45678
            return bound
        }

        override fun stop() {
            stopped++
            bound = 0
        }
    }

    private class Message(val startLine: String, private val headers: Map<String, String>) {
        operator fun get(name: String): String? = headers[name]
    }

    private fun message(bytes: ByteArray): Message {
        val text = String(bytes, StandardCharsets.US_ASCII)
        val rows = text.split("\r\n").filter { it.isNotEmpty() }
        val headers = rows.drop(1).mapNotNull { row ->
            val colon = row.indexOf(':')
            if (colon < 1) null else row.substring(0, colon).lowercase() to row.substring(colon + 1).trim()
        }.toMap()
        return Message(rows.first(), headers)
    }
}
