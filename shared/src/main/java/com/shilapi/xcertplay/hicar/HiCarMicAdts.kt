package com.shilapi.xcertplay.hicar

/**
 * The seven-byte ADTS header in front of every AAC frame on the uplink.
 *
 * MediaCodec hands out raw AAC-LC frames; the phone's decoder needs to know the object type, the
 * sample rate and the channel count, and ADTS is where that goes. Pure arithmetic, so the header is
 * unit-tested rather than trusted.
 *
 * ```
 * 0xFFF(12) | MPEG-4(1) | layer 00(2) | no CRC(1) | object−1(2) | rate index(4) | private 0(1)
 * | channel config(3) | 0000(4) | frame length incl. header(13) | fullness 0x7FF(11) | blocks−1 = 0(2)
 * ```
 *
 * Ported from `AdtsWriter` in GGBondLab/OpenHC (GPL-3.0-only).
 */
internal object HiCarMicAdts {
    const val HEADER_BYTES = 7

    /** The length field is 13 bits and includes the header. */
    const val MAX_FRAME_BYTES = 0x1FFF

    /** AAC-LC. */
    private const val OBJECT_TYPE_LC = 2

    /** ISO/IEC 13818-7 sample-rate table; index 15 would be "explicit", which is not used here. */
    private val RATES = intArrayOf(
        96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000,
        22_050, 16_000, 12_000, 11_025, 8_000, 7_350,
    )

    fun sampleRateIndex(sampleRate: Int): Int = RATES.indexOf(sampleRate)

    /**
     * Writes a header for [payloadLength] bytes of raw AAC into `header[at, at + 7)`.
     *
     * Returns false when the format cannot be written (rate not in the table, more than 7 channels,
     * or a frame too long for the 13-bit field) rather than throwing: this runs inside the capture
     * thread, where an exception would end the uplink for a whole session.
     */
    fun write(
        header: ByteArray,
        at: Int,
        sampleRate: Int,
        channels: Int,
        payloadLength: Int,
        objectType: Int = OBJECT_TYPE_LC,
    ): Boolean {
        val index = sampleRateIndex(sampleRate)
        val frameLength = payloadLength + HEADER_BYTES
        if (index < 0 || channels !in 1..7 || objectType !in 1..4) return false
        if (payloadLength < 0 || frameLength > MAX_FRAME_BYTES) return false
        if (at < 0 || at > header.size - HEADER_BYTES) return false
        val profile = objectType - 1
        header[at] = 0xFF.toByte()
        header[at + 1] = 0xF1.toByte()
        header[at + 2] = ((profile shl 6) or (index shl 2) or (channels shr 2)).toByte()
        header[at + 3] = (((channels and 0x03) shl 6) or (frameLength shr 11)).toByte()
        header[at + 4] = ((frameLength shr 3) and 0xFF).toByte()
        header[at + 5] = (((frameLength and 0x07) shl 5) or 0x1F).toByte()
        header[at + 6] = 0xFC.toByte()
        return true
    }
}
