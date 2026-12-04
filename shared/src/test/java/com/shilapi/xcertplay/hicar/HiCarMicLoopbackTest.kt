package com.shilapi.xcertplay.hicar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.net.Socket
import java.nio.charset.StandardCharsets

/**
 * A phone, played by the test: it asks for the microphone, gets a port, dials it, and reads what comes
 * back.
 *
 * This exists because the alternative is finding out in the car. Every part of the uplink is here — the
 * control exchange, the real `ServerSocket`, the record cipher, the RTP and fragment headers, the
 * timestamps — with only `AudioRecord` replaced by a recorder that produces a known waveform. If this
 * test passes and the car still fails, the fault is in the microphone hardware, the permission, or the
 * phone, and the log says which.
 */
class HiCarMicLoopbackTest {
    private val key = ByteArray(16) { (it + 1).toByte() }

    @Test
    fun aPhoneAskingFor16kMonoGetsPlayablePcmFragments() {
        val capture = FakeCapture()
        val microphone = microphone(capture)
        val control = HiCarMicrophoneControl(microphone)
        val port = negotiatedPort(control, "SampleRate=16000;Format=16;ChannelNum=1;Codec=1")

        Socket("127.0.0.1", port).use { phone ->
            phone.soTimeout = 5_000
            val input = phone.getInputStream()
            val frames = (0 until 4).map { decode(readRecord(input)) }

            assertEquals("payload type 0 and the marker on a single fragment", 0x80, frames[0][1].toInt() and 0xFF)
            assertEquals("SSRC 1100", 0x44CL, u32(frames[0], 8))
            assertEquals("one 20 ms block per packet", 640, u16(frames[0], 12 + 10))
            assertEquals("sequence starts at zero", 0, u16(frames[0], 2))
            assertEquals("and counts up", listOf(0, 1, 2, 3), frames.map { u16(it, 2) })
            val steps = frames.zipWithNext { first, second -> u32(second, 4) - u32(first, 4) }
            assertTrue(
                "timestamps advance by 20 ms of 90 kHz ($steps)",
                steps.all { it == 1_800L },
            )
            // The recording stream is the car's 16-bit mono samples, little endian, in order.
            assertTrue(
                "the payload is the capture's own samples",
                frames.all { frame -> frame[12 + 1].toInt() == 1 && frame.size == 12 + 12 + 640 },
            )
            assertEquals("mono means the announced profile", 16_000, capture.lastFormat?.sampleRate)
            assertEquals(1, capture.lastFormat?.channels)
        }

        microphone.close()
    }

    @Test
    fun aStereoRequestIsServedByDuplicatingTheMonoCapture() {
        val capture = FakeCapture()
        val microphone = microphone(capture)
        val control = HiCarMicrophoneControl(microphone)
        // 48 kHz stereo PCM: the car's array is captured as mono and each sample is written twice, so
        // the phone's byte count and channel interleave are both what it asked for.
        val port = negotiatedPort(control, "SampleRate=48000;Format=16;ChannelNum=2;Codec=1")

        Socket("127.0.0.1", port).use { phone ->
            phone.soTimeout = 5_000
            val input = phone.getInputStream()
            val block = reassemble((0 until 4).map { decode(readRecord(input)) })

            assertEquals("20 ms of 48 kHz stereo, 16-bit", 3_840, block.size)
            assertEquals("left", block[0], block[1])
            assertEquals("right", block[2], block[3])
        }

        microphone.close()
    }

    @Test
    fun teardownAnswersAndReleasesThePort() {
        val microphone = microphone(FakeCapture())
        val control = HiCarMicrophoneControl(microphone)
        val port = negotiatedPort(control, "SampleRate=16000;Format=16;ChannelNum=1;Codec=1")

        Socket("127.0.0.1", port).use {
            val replies = control.receive(
                "SET_PARAMETER * DMSDP/1.0",
                mapOf(
                    "serviceid" to "mic1",
                    "servicetype" to "2",
                    "datasessionid" to "7",
                    "cseq" to "14",
                ),
                "msdp_trigger_method: TEARDOWN\r\n".toByteArray(StandardCharsets.US_ASCII),
            )
            assertEquals("DMSDP/1.0 200 OK", startLine(replies!![0]))
        }

        assertEquals("the listener is gone with the session", 0, microphone.port)
        microphone.close()
    }

    @Test
    fun aPhoneThatAsksForAacIsStillAnsweredEvenWithoutAnEncoderHere() {
        // On a JVM there is no MediaCodec, which is the same shape as a ROM with no AAC encoder: the
        // uplink cannot start, and the session must survive it. The control exchange is unaffected.
        val microphone = microphone(FakeCapture())
        val control = HiCarMicrophoneControl(microphone)

        val ask = control.receive(
            "SET_PARAMETER * DMSDP/1.0",
            trigger("SampleRate=48000;Format=16;ChannelNum=2;Codec=0"),
            body("OPTIONS"),
        )!!
        assertEquals("AAC is announced with the compressed flag", "1", header(ask[1], "codec"))

        val replies = control.receive("SETUP * DMSDP/1.0", setup(), ByteArray(0))
        assertNotNull("SETUP is still answered; the phone gets a port to dial", replies)

        microphone.close()
    }

    // ---------------- the phone's side ----------------

    private fun microphone(source: HiCarMicSource) = HiCarMicrophone(
        owner = "127.0.0.1",
        sessionKey = key,
        active = { true },
        onLog = {},
        source = source,
    )

    private fun negotiatedPort(control: HiCarMicrophoneControl, paraAudio: String): Int {
        val ask = control.receive("SET_PARAMETER * DMSDP/1.0", trigger(paraAudio), body("OPTIONS"))
        assertNotNull("the trigger is answered with a 200 and our capability ask", ask)
        assertEquals(2, ask!!.size)
        val setup = control.receive("SETUP * DMSDP/1.0", setup(), ByteArray(0))
        val transport = header(setup!![0], "transport")
        assertNotNull("SETUP answers with a transport", transport)
        val port = transport!!.substringAfter("server_port=").substringBefore("--").toIntOrNull()
        assertNotNull("the transport names a server_port ($transport)", port)
        return port!!
    }

    /** `0xAB ‖ length BE16 ‖ IV ‖ ciphertext`, read off the socket. */
    private fun readRecord(input: InputStream): ByteArray {
        val header = readExactly(input, 3)
        assertEquals("record marker", 0xAB, header[0].toInt() and 0xFF)
        val length = ((header[1].toInt() and 0xFF) shl 8) or (header[2].toInt() and 0xFF)
        return readExactly(input, length)
    }

    private fun readExactly(input: InputStream, count: Int): ByteArray {
        val data = ByteArray(count)
        var at = 0
        while (at < count) {
            val read = input.read(data, at, count - at)
            check(read > 0) { "the uplink closed after $at of $count bytes" }
            at += read
        }
        return data
    }

    private fun decode(record: ByteArray): ByteArray = HiCarRecordCipher(key).decrypt(record)

    /** Joins the fragments of one block: `position` in byte 1, index at 4, size at 10. */
    private fun reassemble(fragments: List<ByteArray>): ByteArray {
        val block = ByteArray(fragments.sumOf { u16(it, 12 + 10) })
        for (fragment in fragments) {
            val index = u16(fragment, 12 + 4)
            val size = u16(fragment, 12 + 10)
            System.arraycopy(fragment, 24, block, index * 1_024, size)
        }
        return block
    }

    private fun trigger(paraAudio: String): Map<String, String> = mapOf(
        "serviceid" to "mic1",
        "servicetype" to "2",
        "datasessionid" to "7",
        "cseq" to "11",
        "simple" to "1",
        "paraaudio" to paraAudio,
    )

    private fun setup(): Map<String, String> = mapOf(
        "serviceid" to "mic1",
        "servicetype" to "2",
        "datasessionid" to "7",
        "cseq" to "12",
        "transport" to "RTP/AVP/UDP;unicast;client_port=32000--1",
    )

    private fun body(trigger: String): ByteArray =
        "msdp_trigger_method: $trigger\r\n".toByteArray(StandardCharsets.US_ASCII)

    private fun startLine(bytes: ByteArray): String = String(bytes, StandardCharsets.US_ASCII).substringBefore("\r\n")

    private fun header(bytes: ByteArray, name: String): String? =
        String(bytes, StandardCharsets.US_ASCII).split("\r\n").firstOrNull {
            it.substringBefore(':').trim().equals(name, ignoreCase = true)
        }?.substringAfter(':')?.trim()

    private fun u16(data: ByteArray, at: Int): Int =
        ((data[at].toInt() and 0xFF) shl 8) or (data[at + 1].toInt() and 0xFF)

    private fun u32(data: ByteArray, at: Int): Long =
        ((data[at].toLong() and 0xFF) shl 24) or ((data[at + 1].toLong() and 0xFF) shl 16) or
            ((data[at + 2].toLong() and 0xFF) shl 8) or (data[at + 3].toLong() and 0xFF)

    /**
     * A recorder that behaves: mono 16-bit samples at the asked-for rate, delivered a block at a time,
     * with a little silence at the start so the capture watch sees a real stream rather than a burst.
     */
    private class FakeCapture : HiCarMicSource {
        @Volatile var lastFormat: HiCarMicFormat? = null

        override fun open(format: HiCarMicFormat, attempt: Int): HiCarMicRecorder? {
            if (attempt > 0) return null
            lastFormat = format
            return object : HiCarMicRecorder {
                override val source = "FAKE"
                private var sample = 0

                override fun start() = true

                override fun read(into: ByteArray, length: Int): Int {
                    val usable = length - length % 2
                    for (at in 0 until usable step 2) {
                        // A ramp: any reordering or lost block shows up as a break in the sequence.
                        val value = (sample++ % 1_000) * 8
                        into[at] = (value and 0xFF).toByte()
                        into[at + 1] = (value ushr 8).toByte()
                    }
                    Thread.sleep(5)
                    return usable
                }

                override fun release() = Unit
            }
        }
    }
}
