package com.shilapi.xcertplay.hicar

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The reverse direction: a car that dialled the phone is the one that speaks first, then asks the
 * phone to open a channel for authentication (GGBondLab/OpenHC, `NearbySession(initiator = true)`).
 *
 * On 2026-12-10 the car reached the phone on `0xFE35` and the phone closed the channel at once: this
 * side had been waiting for a first frame on a channel where it is the initiator.
 */
class HiCarInitiatorTest {
    private val summary = "0123456789ABCDEF".toByteArray()
    private val tag = "anye的Mate 80 Pro Max".toByteArray()

    private fun negotiator(channel: Int = 9) = HiCarChannelNegotiator(
        summary = summary,
        initiator = true,
        authTag = tag,
        connectId = 219996,
        businessChannel = { channel },
    )

    @Test
    fun theCarOpensWithAConnectIdAndTheThreeRequests() {
        val frames = HiCarFrameDecoder().feed(negotiator().opening())
        assertEquals(2, frames.size)

        val connectId = HiCarTlv.fields(frames[0].payload).single()
        assertEquals(15, connectId.tag)
        assertArrayEquals("219996".toByteArray(), connectId.value)

        val fields = HiCarTlv.fields(frames[1].payload)
        assertEquals(listOf(1, 3, 5), fields.map { it.tag })
        assertArrayEquals(byteArrayOf(2), fields[0].value)
        assertArrayEquals(summary, fields[1].value)
        // Tag 5 is the encryption switch. This build answers "no encryption" and has to ask for the
        // same, or the phone would encrypt frames this side cannot read.
        assertArrayEquals(byteArrayOf(0), fields[2].value)
    }

    @Test
    fun theOrdinaryDirectionSaysNothingFirst() {
        val passive = HiCarChannelNegotiator(summary = summary, businessChannel = { 9 })
        assertEquals(0, passive.opening().size)
    }

    @Test
    fun thePhonesAnswersCompleteTheHandshake() {
        val negotiator = negotiator()
        for (kind in listOf(2, 4, 6)) negotiator.respond(answers(kind))
        assertTrue(negotiator.complete)
    }

    @Test
    fun completionAsksThePhoneForAnAuthChannelExactlyOnce() {
        val negotiator = negotiator()
        for (kind in listOf(2, 4, 6)) negotiator.respond(answers(kind))
        val pending = negotiator.takePending()
        assertEquals(1, pending.size)
        assertEquals(0, negotiator.takePending().size)

        val frame = HiCarFrameDecoder().feed(pending.single()).single()
        assertEquals(2, frame.kind)
        val field = HiCarTlv.fields(frame.payload).single()
        assertEquals(3, field.tag)
        val reader = HiCarReader(field.value)
        assertEquals(2, reader.readVarint())                       // Bluetooth channel
        assertEquals(HiCarCodes.BUSINESS_KIND_CONTROL, reader.readVarint())
        assertEquals(tag.size, reader.readVarint())
        assertArrayEquals(tag, reader.readBytes(tag.size))
        assertEquals(0, reader.readVarint())                       // RFCOMM, not TCP
        assertEquals(0, reader.remaining)
    }

    @Test
    fun noChannelIsRequestedInTheOrdinaryDirection() {
        val passive = HiCarChannelNegotiator(summary = summary, businessChannel = { 9 })
        for (kind in listOf(1, 3, 5)) passive.respond(request(kind))
        assertTrue(passive.complete)
        assertTrue(passive.takePending().isEmpty())
    }

    @Test
    fun thePhonesAnswerNamesTheChannelAndItsServiceRecord() {
        val negotiator = negotiator()
        for (kind in listOf(2, 4, 6)) negotiator.respond(answers(kind))
        val uuid = ByteArray(16) { (0xA0 + it).toByte() }
        negotiator.respond(channelReply(port = 7, uuid = uuid))
        assertEquals(7, negotiator.authChannel)
        assertArrayEquals(uuid, negotiator.authUuid)
        assertNull(negotiator.authRefused)
    }

    @Test
    fun aRefusedChannelIsRecordedInsteadOfDialled() {
        val negotiator = negotiator()
        for (kind in listOf(2, 4, 6)) negotiator.respond(answers(kind))
        negotiator.respond(channelReply(port = 0, status = 1))
        assertNull(negotiator.authChannel)
        assertEquals(1, negotiator.authRefused)
    }

    @Test
    fun aReplyCarryingSomebodyElsesTagIsIgnored() {
        val negotiator = negotiator()
        for (kind in listOf(2, 4, 6)) negotiator.respond(answers(kind))
        negotiator.respond(channelReply(port = 7, tag = "another phone".toByteArray()))
        assertNull(negotiator.authChannel)
        assertNull(negotiator.authRefused)
    }

    @Test
    fun anAnswerWithoutAServiceRecordStillNamesTheChannel() {
        val negotiator = negotiator()
        for (kind in listOf(2, 4, 6)) negotiator.respond(answers(kind))
        negotiator.respond(channelReply(port = 7, uuid = ByteArray(0)))
        assertEquals(7, negotiator.authChannel)
        assertEquals(0, negotiator.authUuid?.size)
    }

    @Test
    fun aCommandFourIsIgnoredWhenThisCarDidNotDial() {
        val passive = HiCarChannelNegotiator(summary = summary, businessChannel = { 9 })
        passive.respond(channelReply(port = 7))
        assertNull(passive.authChannel)
        assertNull(passive.authRefused)
    }

    @Test
    fun aSixteenByteAnswerIsAServiceRecordAndNothingElseIs() {
        val uuid = ByteArray(16) { it.toByte() }
        assertNotNull(HiCarRfcommChannel.uuidOf(uuid))
        assertNull(HiCarRfcommChannel.uuidOf(ByteArray(15)))
        assertNull(HiCarRfcommChannel.uuidOf(ByteArray(17)))
    }

    @Test
    fun anAcceptedChannelNumberOutsideTheRangeIsRecordedAsUnusable() {
        val negotiator = negotiator()
        for (kind in listOf(2, 4, 6)) negotiator.respond(answers(kind))
        negotiator.respond(channelReply(port = 31))
        assertNull("a number this side cannot dial must not become the channel", negotiator.authChannel)
        assertNull("the phone did not refuse, so nothing may be reported as a refusal", negotiator.authRefused)
        assertTrue(
            "the reason has to name the number the phone gave",
            negotiator.authProblem?.contains("31") == true,
        )
    }

    @Test
    fun anEncryptedAnswerIsRecordedSoTheFailureCanBeNamed() {
        val negotiator = negotiator()
        negotiator.respond(answers(2))
        negotiator.respond(answers(4))
        negotiator.respond(HiCarFrame(0, 0, HiCarTlv.encode(6, byteArrayOf(1))))
        // The switch itself is not an error: the next frame is what this build cannot read. Keeping
        // the value lets the caller say why instead of leaving "encrypted before authentication"
        // as the only trace.
        assertEquals(1, negotiator.peerFraming)
        assertTrue(negotiator.complete)
    }

    @Test
    fun aPlaintextAnswerIsRecordedAsZeroNotAsUnanswered() {
        val negotiator = negotiator()
        for (kind in listOf(2, 4, 6)) negotiator.respond(answers(kind))
        assertEquals(0, negotiator.peerFraming)
    }

    /** The phone's answer to the three parameters: tags 2, 4 and 6. */
    private fun answers(kind: Int): HiCarFrame {
        val field = when (kind) {
            2 -> HiCarTlv.encode(2, byteArrayOf(2))
            4 -> HiCarTlv.encode(4, "phone".toByteArray())
            else -> HiCarTlv.encode(6, byteArrayOf(0))
        }
        return HiCarFrame(0, 0, field)
    }

    /** The phone's own requests, for the ordinary direction. */
    private fun request(kind: Int): HiCarFrame {
        val field = when (kind) {
            1 -> HiCarTlv.encode(1, byteArrayOf(2))
            3 -> HiCarTlv.encode(3, "peer".toByteArray())
            else -> HiCarTlv.encode(5, byteArrayOf(0))
        }
        return HiCarFrame(0, 0, field)
    }

    /** Command 4: status, port, channel, business, tag, protocol and (RFCOMM only) the UUID. */
    private fun channelReply(
        port: Int,
        status: Int = 0,
        tag: ByteArray = this.tag,
        uuid: ByteArray? = null,
    ): HiCarFrame {
        val parts = arrayListOf(
            HiCarVarint.encode(status),
            HiCarVarint.encode(port),
            HiCarVarint.encode(2),
            HiCarVarint.encode(HiCarCodes.BUSINESS_KIND_CONTROL),
            HiCarVarint.encode(tag.size),
            tag,
            HiCarVarint.encode(0),
        )
        if (uuid != null) {
            parts.add(HiCarVarint.encode(uuid.size))
            parts.add(uuid)
        }
        return HiCarFrame(2, 0, HiCarTlv.encode(4, join(*parts.toTypedArray())))
    }
}
