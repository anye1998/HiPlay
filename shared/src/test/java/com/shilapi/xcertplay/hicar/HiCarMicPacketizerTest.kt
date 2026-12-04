package com.shilapi.xcertplay.hicar

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What actually goes on the wire for the uplink: the RTP header, the twelve-byte fragment header, and
 * the marker on the last fragment. A phone that cannot place the fragments hears chopped audio, so the
 * positions and the byte counts are asserted rather than assumed.
 */
class HiCarMicPacketizerTest {
    private val key = ByteArray(16) { (it + 1).toByte() }

    @Test
    fun oneBlockBecomesOneMarkedPacket() {
        val packetizer = HiCarMicPacketizer(HiCarRecordCipher(key))
        val pcm = ByteArray(640) { (it % 100).toByte() }

        val frames = packetizer.pcm(pcm, 0, pcm.size, timestamp = 9_000L)

        assertEquals(1, frames.size)
        val rtp = open(frames[0])
        assertEquals("RTP version 2", 0x80, rtp[0].toInt() and 0xFF)
        assertEquals("PCM payload type 0, marker set on the only fragment", 0x80, rtp[1].toInt() and 0xFF)
        assertEquals("sequence", 0, u16(rtp, 2))
        assertEquals("timestamp", 9_000L, u32(rtp, 4))
        assertEquals("SSRC is stream 1100", 0x44CL, u32(rtp, 8))
        assertEquals("first fragment position", 1, rtp[12 + 1].toInt())
        assertEquals("fragment index", 0, u16(rtp, 12 + 4))
        assertEquals("bytes in this fragment", 640, u16(rtp, 12 + 10))
        assertArrayEquals(pcm, rtp.copyOfRange(24, 24 + 640))
    }

    @Test
    fun aLongBlockSplitsIntoOrderedFragmentsWithTheMarkerOnTheLast() {
        val packetizer = HiCarMicPacketizer(HiCarRecordCipher(key))
        val pcm = ByteArray(2_048) { (it % 120).toByte() }

        val frames = packetizer.pcm(pcm, 0, pcm.size, timestamp = 100L)

        assertEquals(2, frames.size)
        val first = open(frames[0])
        val second = open(frames[1])
        assertEquals("no marker on the first", 0, first[1].toInt() and 0x80)
        assertEquals(1, first[12 + 1].toInt())
        assertEquals(0, u16(first, 12 + 4))
        assertEquals(1_024, u16(first, 12 + 10))
        assertEquals("marker on the last", 0x80, second[1].toInt() and 0x80)
        assertEquals(3, second[12 + 1].toInt())
        assertEquals(1, u16(second, 12 + 4))
        assertEquals(1_024, u16(second, 12 + 10))
        assertEquals("both fragments carry the block's timestamp", u32(first, 4), u32(second, 4))
        assertEquals("sequences are consecutive", 1, u16(second, 2) - u16(first, 2))
    }

    @Test
    fun theSequenceRunsAcrossBlocksAndWrapsWithoutBreakingTheFrame() {
        val packetizer = HiCarMicPacketizer(HiCarRecordCipher(key))
        var last = -1
        repeat(3) { block ->
            val frames = packetizer.pcm(ByteArray(640), 0, 640, timestamp = block * 1_800L)
            last = u16(open(frames[0]), 2)
        }
        assertEquals(2, last)
        assertEquals(3L, packetizer.packets)
    }

    @Test
    fun anAacFrameBecomesOnePacketOfType96() {
        val packetizer = HiCarMicPacketizer(HiCarRecordCipher(key))
        val frame = ByteArray(120) { (it + 7).toByte() }

        val sealed = packetizer.aac(frame, 0, frame.size, timestamp = 1_234L)

        val rtp = open(sealed)
        assertEquals("AAC payload type 96 with marker", 0x80 or 96, rtp[1].toInt() and 0xFF)
        assertEquals(0, u16(rtp, 2))
        assertEquals(1_234L, u32(rtp, 4))
        assertEquals(0x44CL, u32(rtp, 8))
        assertArrayEquals(frame, rtp.copyOfRange(12, 12 + frame.size))
        assertTrue("no PCM fragment header on AAC", rtp.size == 12 + frame.size)
    }

    /** Strips the record envelope: `0xAB ‖ length BE16 ‖ IV ‖ ciphertext`. */
    private fun open(sealed: ByteArray): ByteArray {
        assertEquals("record marker", 0xAB, sealed[0].toInt() and 0xFF)
        val length = ((sealed[1].toInt() and 0xFF) shl 8) or (sealed[2].toInt() and 0xFF)
        assertEquals("declared length matches the record", sealed.size - 3, length)
        return HiCarRecordCipher(key).decrypt(sealed.copyOfRange(3, sealed.size))
    }

    private fun u16(data: ByteArray, at: Int): Int =
        ((data[at].toInt() and 0xFF) shl 8) or (data[at + 1].toInt() and 0xFF)

    private fun u32(data: ByteArray, at: Int): Long =
        ((data[at].toLong() and 0xFF) shl 24) or ((data[at + 1].toLong() and 0xFF) shl 16) or
            ((data[at + 2].toLong() and 0xFF) shl 8) or (data[at + 3].toLong() and 0xFF)
}
