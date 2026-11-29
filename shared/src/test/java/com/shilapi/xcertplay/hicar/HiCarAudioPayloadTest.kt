package com.shilapi.xcertplay.hicar

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the phone actually put in an audio payload.
 *
 * Every case here is one shape a real phone has been seen sending, taken from the reference
 * implementation's packet dumps. The receiver used to assume ADTS everywhere and threw every other
 * shape away, which is silence and nothing else — no error, no line in the log worth reading.
 */
class HiCarAudioPayloadTest {

    @Test
    fun `pcm behind the twelve byte prefix is played as pcm`() {
        val samples = ramp(600)
        val payload = prefix(samples.size) + samples
        val media = HiCarAudioMedia()
        media.declareFormat(48_000, 2)

        val frames = media.receive(rtp(payload, sequence = 1, ssrc = 1100))

        assertEquals(1, frames.size)
        val frame = frames.single()
        assertEquals(HiCarAudioCodec.PCM, frame.codec)
        assertEquals(48_000, frame.sampleRate)
        assertEquals(2, frame.channels)
        assertEquals(600 / 4, frame.samples)
        assertArrayEquals(samples, frame.data)
    }

    @Test
    fun `pcm with no prefix at all is still pcm`() {
        val samples = ramp(600)
        val media = HiCarAudioMedia()
        media.declareFormat(48_000, 2)

        val frame = media.receive(rtp(samples, sequence = 1, ssrc = 1100)).single()

        assertEquals(HiCarAudioCodec.PCM, frame.codec)
        assertArrayEquals(samples, frame.data)
    }

    @Test
    fun `an adts frame behind the prefix is still an aac access unit`() {
        val aac = byteArrayOf(0x21, 0x10, 0x05, 0x60, 0x11, 0x22)
        val frame = adts(aac)
        val payload = prefix(frame.size) + frame
        val media = HiCarAudioMedia()

        val parsed = media.receive(rtp(payload, sequence = 1, ssrc = 1100)).single()

        assertEquals(HiCarAudioCodec.AAC, parsed.codec)
        assertArrayEquals(aac, parsed.data)
    }

    @Test
    fun `a payload that reads as neither is handed over as one aac unit`() {
        // This is what a bare AAC access unit looks like to a noise test: no ADTS header, and no
        // 16-bit smoothness either. It has to reach the decoder rather than be thrown away.
        val compressed = noise(600)
        val media = HiCarAudioMedia()
        media.declareFormat(48_000, 2)

        val frame = media.receive(rtp(compressed, sequence = 1, ssrc = 1100)).single()

        assertEquals(HiCarAudioCodec.AAC, frame.codec)
        assertArrayEquals(compressed, frame.data)
    }

    @Test
    fun `a bus tail names the stream and does not change what is played`() {
        // The 2026-11-29 19:14 log: music carries tail 8, the split guidance lane carries 4096 - the
        // full policy lane number, which is (1000 + 4096) & 0xFFF = 1000, bus 0. Reading those as bus
        // numbers directly put both streams on the media channel, which is why guidance came out of
        // the same speaker as the music.
        val aac = byteArrayOf(0x21, 0x10, 0x05, 0x60, 0x11, 0x22, 0x33)
        val frame = adts(aac)
        val media = HiCarAudioMedia()
        media.declareFormat(48_000, 2)

        val music = media.receive(
            rtp(prefix(frame.size + 4, tail = true) + frame + busyTail(8), sequence = 1, ssrc = 1100),
        ).single()
        assertEquals(HiCarAudioCodec.AAC, music.codec)
        assertEquals(HiCarAudioRoute.MEDIA, music.route)
        assertEquals(1008, music.stream)
        assertArrayEquals(aac, music.data)

        // The music packet above is the evidence that the phone splits, so the next lane goes to
        // navigation on its own - no focus message needed for the test.
        val prompt = media.receive(
            rtp(prefix(frame.size + 4, tail = true) + frame + busyTail(4096), sequence = 2, ssrc = 1100),
        ).single()
        assertEquals(HiCarAudioCodec.AAC, prompt.codec)
        assertEquals(HiCarAudioRoute.NAVIGATION, prompt.route)
        assertEquals(1000, prompt.stream)
        assertArrayEquals(aac, prompt.data)
    }

    @Test
    fun `big endian pcm is recognised and flagged`() {
        val samples = ramp(2_400, bigEndian = true)
        val media = HiCarAudioMedia()
        media.declareFormat(48_000, 2)

        // The detector waits for 4096 sample deltas before it calls the order, so a few packets are
        // needed — a real stream settles this within the first tenth of a second.
        val frames = (1..8).flatMap { sequence ->
            media.receive(rtp(prefix(samples.size) + samples, sequence = sequence, ssrc = 1100))
        }

        assertTrue(frames.isNotEmpty())
        assertTrue(frames.all { it.codec == HiCarAudioCodec.PCM })
        assertTrue("a big-endian stream has to be flagged for the swap", frames.last().bigEndian)
    }

    @Test
    fun `silence does not decide the byte order`() {
        val order = HiCarPcmByteOrder(2)
        assertFalse(order.offer(ByteArray(4_000), 0, 4_000))
        assertEquals(HiCarPcmByteOrder.Order.UNDECIDED, order.order)
    }

    @Test
    fun `the prefix is only believed when its length fits the payload`() {
        val samples = ramp(600)
        // Declares more than follows by a wide margin: this is not one of these prefixes.
        val bogus = prefix(samples.size + 400) + samples
        assertEquals(-1, HiCarPayloadHeader.declaredLength(bogus, 0, bogus.size))

        val real = prefix(samples.size) + samples
        assertEquals(samples.size, HiCarPayloadHeader.declaredLength(real, 0, real.size))
        assertEquals(samples.size, HiCarPayloadHeader.pcmLength(real, 0, real.size))
    }

    // ------------------------------------------------------------------ helpers

    /** The 12-byte prefix: `00 01`, eight unread bytes, then the length big-endian. */
    private fun prefix(declared: Int, kind: Int = 1, tail: Boolean = false): ByteArray =
        ByteArray(HiCarPayloadHeader.SIZE).also {
            it[0] = 0
            it[1] = kind.toByte()
            if (tail) {
                it[2] = 1
                it[3] = 1
            }
            it[10] = (declared ushr 8).toByte()
            it[11] = declared.toByte()
        }

    /** Four trailing bytes holding the lane number, little-endian. */
    private fun busyTail(lane: Int): ByteArray = byteArrayOf(
        (lane and 0xFF).toByte(),
        ((lane ushr 8) and 0xFF).toByte(),
        ((lane ushr 16) and 0xFF).toByte(),
        ((lane ushr 24) and 0xFF).toByte(),
    )

    /** A smooth signal: adjacent samples differ by a constant, far below the noise level. */
    private fun ramp(bytes: Int, bigEndian: Boolean = false): ByteArray {
        val out = ByteArray(bytes)
        for (sample in 0 until bytes / 2) {
            val value = sample * 40 and 0xFFFF
            val low = (value and 0xFF).toByte()
            val high = ((value ushr 8) and 0xFF).toByte()
            out[2 * sample] = if (bigEndian) high else low
            out[2 * sample + 1] = if (bigEndian) low else high
        }
        return out
    }

    /** Compressed-looking data: adjacent samples jump all over the place. */
    private fun noise(bytes: Int): ByteArray {
        val out = ByteArray(bytes)
        var state = 0x1234_5678
        for (index in out.indices) {
            state = state * 1_103_515_245 + 12_345
            out[index] = ((state ushr 16) and 0xFF).toByte()
        }
        return out
    }

    private fun adts(aac: ByteArray): ByteArray {
        val length = aac.size + 7
        val frame = ByteArray(length)
        frame[0] = 0xFF.toByte()
        frame[1] = 0xF1.toByte()
        frame[2] = ((1 shl 6) or (3 shl 2)).toByte()
        frame[3] = ((2 shl 6) or ((length ushr 11) and 3)).toByte()
        frame[4] = ((length ushr 3) and 0xFF).toByte()
        frame[5] = (((length and 7) shl 5) or 0x1F).toByte()
        frame[6] = 0xFC.toByte()
        aac.copyInto(frame, 7)
        return frame
    }

    private fun rtp(payload: ByteArray, sequence: Int, ssrc: Int): ByteArray {
        val header = ByteArray(12)
        header[0] = 0x80.toByte()
        header[1] = 96
        header[2] = (sequence ushr 8).toByte()
        header[3] = sequence.toByte()
        header[10] = ((ssrc ushr 8) and 0x0F).toByte()
        header[11] = (ssrc and 0xFF).toByte()
        return header + payload
    }
}
