package com.shilapi.xcertplay.hicar

/**
 * Turns the video socket's RTP packets back into H.264 access units.
 *
 * The stream is one H.264 elementary stream cut into PES packets, cut again into RTP packets, with
 * the PES payload encrypted and the RTP header left in the clear. So the path is: strip the RTP
 * header, collect the payload until the marker bit, validate the PES header, decrypt the body, and
 * hand the result to MediaCodec as one access unit.
 *
 * A sequence or timestamp break throws the partial access unit away: feeding half an access unit
 * into the decoder produces a picture that is wrong in a way nobody can diagnose from the screen.
 *
 * Ported from `HiSightMedia` in huducat586/hicar-android-receiver (MIT), from Aki894/CarLink
 * `hisight_media.py` (MIT).
 */
internal class HiCarHiSightMedia(sessionKey: ByteArray) : AutoCloseable {
    private val cipher = HiCarRecordCipher(sessionKey, LIMIT)

    /**
     * The partial access unit, in one growable buffer reused across frames.
     *
     * It used to be a `ByteArrayOutputStream` whose `toByteArray()` copied the whole unit out every
     * frame, which the cipher then copied twice more and the sink copied once again for the queue.
     * Accumulating with offsets and decrypting straight out of this buffer leaves exactly one copy
     * per access unit: the decrypted plaintext the decoder is handed.
     */
    private var parts = ByteArray(0)
    private var partBytes = 0
    private var sequence = -1
    private var timestamp = -1L

    /** Set when a packet was dropped; the decoder is fed the next keyframe normally. */
    var discontinuities: Long = 0
        private set

    /**
     * [onFrame] receives `(payloadType, rtpTimestamp, accessUnit)`.
     *
     * The array is the decrypted access unit itself, not a copy: the callback takes ownership of it
     * and must clear it (the video sink wipes it once the decoder has taken it, or drops it). If
     * the callback throws, this class still owns the array, clears it and rethrows.
     *
     * [length] bounds the bytes of [packet] that belong to this record, so the receive loop can
     * reuse one read buffer for records of any size.
     */
    fun packet(packet: ByteArray, length: Int = packet.size, onFrame: (Int, Long, ByteArray) -> Unit) {
        if (length < RTP_HEADER_BYTES || length > packet.size || (packet[0].toInt() and 0xFF) ushr 6 != 2) {
            throw HiCarWireException("media RTP header")
        }
        if (packet[0].toInt() and 0x20 != 0) throw HiCarWireException("media RTP header")
        val kind = packet[1].toInt() and 0x7F
        if (kind !in 96..98) throw HiCarWireException("media RTP kind")
        val seq = ((packet[2].toInt() and 0xFF) shl 8) or (packet[3].toInt() and 0xFF)
        var stamp = 0L
        for (index in 4..7) stamp = (stamp shl 8) or (packet[index].toLong() and 0xFF)
        if ((sequence >= 0 && seq != (sequence + 1) and 0xFFFF) || (timestamp >= 0 && timestamp != stamp)) {
            // The partial unit is thrown away, and its bytes do not outlive the decision.
            parts.fill(0, 0, partBytes)
            partBytes = 0
            discontinuities++
        }
        sequence = seq
        timestamp = stamp
        var offset = RTP_HEADER_BYTES + (packet[0].toInt() and 0x0F) * 4
        if (packet[0].toInt() and 0x10 != 0) {
            if (kind == 96) {
                if (offset + 4 > length) throw HiCarWireException("media extension")
                offset += 4 + ((packet[offset + 2].toInt() and 0xFF) shl 8) + (packet[offset + 3].toInt() and 0xFF)
            } else {
                offset++
            }
        }
        if (offset >= length || partBytes + length - offset > LIMIT) {
            throw HiCarWireException("media payload limit")
        }
        append(packet, offset, length - offset)
        if (packet[1].toInt() and 0x80 == 0) return
        try {
            if (partBytes < PES_HEADER_BYTES || parts[0].toInt() != 0 || parts[1].toInt() != 0 || parts[2].toInt() != 1) {
                throw HiCarWireException("media PES header")
            }
            if (parts[6].toInt() and 0xFF != 0x84) throw HiCarWireException("media PES header")
            val size = ((parts[4].toInt() and 0xFF) shl 8) or (parts[5].toInt() and 0xFF)
            if (size != 0 && size + 6 != partBytes) throw HiCarWireException("media PES length")
            var start = PES_HEADER_BYTES
            if (parts[7].toInt() and 1 != 0 && parts[8].toInt() != 0) start += (parts[8].toInt() and 0xFF) + 1
            if (start + 16 >= partBytes) throw HiCarWireException("media encrypted payload")
            val data = cipher.decrypt(parts, start, partBytes - start)
            try {
                onFrame(kind, stamp, data)
            } catch (failure: Throwable) {
                // Not taken: the plaintext is still ours to clear.
                data.fill(0)
                throw failure
            }
        } finally {
            // Cleared rather than only logically emptied: the buffer outlives the frame, and the
            // throwaway copy that used to be wiped here no longer exists.
            parts.fill(0, 0, partBytes)
            partBytes = 0
        }
    }

    private fun append(data: ByteArray, offset: Int, count: Int) {
        val needed = partBytes + count
        if (parts.size < needed) {
            var grown = maxOf(needed, parts.size * 2, INITIAL_PARTS)
            if (grown > LIMIT) grown = LIMIT
            parts = parts.copyOf(grown)
        }
        data.copyInto(parts, partBytes, offset, offset + count)
        partBytes = needed
    }

    override fun close() {
        cipher.clear()
        parts.fill(0)
        parts = ByteArray(0)
        partBytes = 0
    }

    private companion object {
        const val LIMIT = 2 * 1024 * 1024
        const val INITIAL_PARTS = 32 * 1024
        const val RTP_HEADER_BYTES = 12
        const val PES_HEADER_BYTES = 14
    }
}
