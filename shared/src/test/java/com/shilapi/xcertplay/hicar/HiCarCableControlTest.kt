package com.shilapi.xcertplay.hicar

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The cable's control channel, as OpenHC's `NearbySession` describes the USB branch: the phone's
 * first TCP connection is the nearby channel (channel 6), and it asks there for the authentication
 * socket (business 19) and then for DMSDP (business 20).
 */
class HiCarCableControlTest {
    private val identity = "A".repeat(64).toByteArray()
    private val logs = StringBuilder()
    private val sent = ArrayList<ByteArray>()
    private var key = false
    private var authPort: Int? = 41001

    private fun control(): HiCarCableControl = HiCarCableControl(
        deviceId = identity,
        bluetoothAddress = "98:BB:1E:67:87:ED",
        openAuthenticationPort = { authPort },
        entryPort = { if (key) 4006 else null },
        send = { sent.add(it) },
        onLog = { logs.append(it).append('\n') },
    )

    private fun handshake(): ByteArray = HiCarWire.encode(
        HiCarFrame(
            0,
            0,
            join(
                HiCarTlv.encode(1, byteArrayOf(5)),
                HiCarTlv.encode(3, "0123456789AB\u0000".toByteArray()),
                HiCarTlv.encode(5, byteArrayOf(1)),
                HiCarTlv.encode(16, "a&&b".toByteArray()),
                HiCarTlv.encode(18, ByteArray(0)),
            ),
        ),
    )

    private fun socketRequest(kind: Int, channel: Int, business: Int, tag: String, protocol: Int = 1): ByteArray =
        HiCarWire.encode(
            HiCarFrame(
                kind,
                0,
                HiCarTlv.encode(
                    3,
                    join(
                        HiCarVarint.encode(channel),
                        HiCarVarint.encode(business),
                        HiCarVarint.encode(tag.length),
                        tag.toByteArray(),
                        HiCarVarint.encode(protocol),
                    ),
                ),
            ),
        )

    /** status, port, then the request's own fields. */
    private fun answer(frame: ByteArray): List<Int> {
        val payload = HiCarFrameDecoder().feed(frame).single().payload
        val field = HiCarTlv.fields(payload).single()
        assertEquals(4, field.tag)
        val reader = HiCarReader(field.value)
        return listOf(reader.readVarint()!!, reader.readVarint()!!, reader.readVarint()!!, reader.readVarint()!!)
    }

    @Test
    fun greetingIsAPlaintextConnectIdFrame() {
        val frame = HiCarFrameDecoder().feed(control().greeting()).single()
        assertEquals(0, frame.kind)
        val field = HiCarTlv.fields(frame.payload).single()
        assertEquals(15, field.tag)
        val text = String(field.value, Charsets.US_ASCII)
        assertTrue(text, text.length == 6 && text.all { it.isDigit() })
    }

    @Test
    fun handshakeIsAnsweredWithTheBluetoothAnswers() {
        val control = control()
        val reply = control.feed(handshake(), handshake().size).single()
        val fields = HiCarTlv.fields(HiCarFrameDecoder().feed(reply!!).single().payload)
        assertEquals(listOf(2, 4, 6), fields.map { it.tag })
        assertArrayEquals(byteArrayOf(2), fields[0].value)
        assertArrayEquals(identity, fields[1].value)
        // Encryption is answered off, exactly as on Bluetooth where the phone accepts that.
        assertArrayEquals(byteArrayOf(0), fields[2].value)
        assertTrue(logs.contains("asked for encryption=1"))
    }

    @Test
    fun authenticationRequestIsAnsweredWithAFreshTcpPort() {
        val request = socketRequest(kind = 4, channel = 6, business = 19, tag = "hicarAuth")
        val reply = control().feed(request, request.size).single()
        assertEquals(listOf(0, 41001, 6, 19), answer(reply!!))
        assertTrue(logs.contains("authentication port 41001"))
    }

    @Test
    fun dataRequestIsHeldUntilAKeyExistsThenSentFromTheKeyThread() {
        val control = control()
        val request = socketRequest(kind = 2, channel = 6, business = 20, tag = "DMSDP")
        assertTrue(control.feed(request, request.size).isEmpty())
        assertTrue(sent.isEmpty())
        assertTrue(logs.contains("held until authentication is done"))

        key = true
        control.onSessionKey()

        assertEquals(1, sent.size)
        assertEquals(listOf(0, 4006, 6, 20), answer(sent.single()))
    }

    @Test
    fun dataRequestAfterTheKeyIsAnsweredAtOnce() {
        key = true
        val request = socketRequest(kind = 4, channel = 6, business = 20, tag = "DMSDP")
        assertEquals(listOf(0, 4006, 6, 20), answer(control().feed(request, request.size).single()!!))
    }

    @Test
    fun requestsWithoutTcpAndUnknownBusinessAreRefused() {
        val noTcp = socketRequest(kind = 4, channel = 6, business = 19, tag = "x", protocol = 0)
        assertEquals(listOf(1, 0, 6, 19), answer(control().feed(noTcp, noTcp.size).single()!!))

        val other = socketRequest(kind = 4, channel = 6, business = 77, tag = "y")
        assertEquals(listOf(1, 0, 6, 77), answer(control().feed(other, other.size).single()!!))
    }

    @Test
    fun aPortThatCannotBeOpenedIsRefusedNotInvented() {
        authPort = null
        val request = socketRequest(kind = 4, channel = 6, business = 19, tag = "hicarAuth")
        assertEquals(listOf(1, 0, 6, 19), answer(control().feed(request, request.size).single()!!))
    }

    @Test
    fun encryptedFramesAreReportedNotGuessed() {
        val encrypted = HiCarWire.encode(HiCarFrame(0, 1, ByteArray(8)))
        assertTrue(control().feed(encrypted, encrypted.size).isEmpty())
        assertTrue(logs.contains("encrypted control frame"))
    }

    @Test
    fun aNetworkFrameIsNotAnsweredOnTheCable() {
        val frame = HiCarWire.encode(HiCarFrame(33, 0, HiCarTlv.encode(1, ByteArray(0))))
        assertTrue(control().feed(frame, frame.size).isEmpty())
        assertTrue(logs.contains("is not handled on the cable"))
    }
}
