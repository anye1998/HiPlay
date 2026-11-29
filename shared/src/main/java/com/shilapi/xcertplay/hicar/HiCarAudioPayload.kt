package com.shilapi.xcertplay.hicar

import kotlin.math.abs

/** What the phone actually put in an RTP payload. */
internal enum class HiCarAudioCodec { AAC, PCM }

/**
 * The 12-byte prefix some phones put in front of the audio in a payload.
 *
 * Shape: `00 0N ‖ 8 bytes ‖ BE16 length` with N in 1..3, the last two bytes being the number of
 * bytes that follow. PCM almost always carries it; some phones carry the same prefix before an ADTS
 * frame. When the phone splits the audio, a 4-byte bus number may also sit at the tail, so only
 * what the prefix declares is handed on and both ends are discarded.
 *
 * Ported from `PayloadHeader` in OpenHC (`platform/usb`… `core/dmsdp/audio/AudioDepacketizer.kt`),
 * which was measured on the same phone this receiver is being built for.
 */
internal object HiCarPayloadHeader {
    const val SIZE = 12

    /** How much more than declared may follow and still count as this phone's prefix. */
    const val MAX_TRAILER = 16

    /** Bytes of the bus number a split stream may carry at the tail. */
    const val TRAILER_BUS_BYTES = 4

    /** The length the prefix declares, or -1 when the payload does not start with one. */
    fun declaredLength(data: ByteArray, offset: Int, length: Int): Int {
        if (length <= SIZE) return -1
        if (data[offset].toInt() != 0) return -1
        val kind = data[offset + 1].toInt() and 0xFF
        if (kind !in 1..3) return -1
        val declared = ((data[offset + SIZE - 2].toInt() and 0xFF) shl 8) or
            (data[offset + SIZE - 1].toInt() and 0xFF)
        val rest = length - SIZE
        if (declared <= 0 || declared > rest || rest - declared > MAX_TRAILER) return -1
        return declared
    }

    /** A prefixed PCM payload: the declared length, when it is a whole number of 16-bit samples. */
    fun pcmLength(data: ByteArray, offset: Int, length: Int): Int {
        val declared = declaredLength(data, offset, length)
        return if (declared > 0 && declared % 2 == 0) declared else -1
    }

    /**
     * A prefixed AAC payload: the declared length, when the bytes after the prefix really are one
     * ADTS frame of exactly that length.
     *
     * Both lengths have to agree, or PCM that happens to start with `FF Fx` would be read as AAC.
     */
    fun adtsLength(data: ByteArray, offset: Int, length: Int): Int {
        val declared = declaredLength(data, offset, length)
        if (declared <= 0) return -1
        return if (HiCarAdtsHeader.frameLength(data, offset + SIZE, declared) == declared) declared else -1
    }

    /**
     * The bus number a split stream writes at the tail, or -1 when there is none.
     *
     * Only when the prefix says so: first byte 0, second 1..3, third 1 and fourth non-zero. The last
     * four bytes are then the bus as a little-endian 32-bit number, and the length the prefix
     * declares does not apply — everything between the prefix and those four bytes is data.
     */
    fun trailerBus(data: ByteArray, offset: Int, length: Int): Long {
        if (length < SIZE + TRAILER_BUS_BYTES) return -1
        if (data[offset].toInt() != 0) return -1
        if ((data[offset + 1].toInt() and 0xFF) !in 1..3) return -1
        if (data[offset + 2].toInt() != 1 || data[offset + 3].toInt() == 0) return -1
        val at = offset + length - TRAILER_BUS_BYTES
        var value = 0L
        for (index in TRAILER_BUS_BYTES - 1 downTo 0) {
            value = (value shl 8) or (data[at + index].toLong() and 0xFF)
        }
        return value
    }
}

/**
 * The loose ADTS check (`ISO/IEC 13818-7`): sync word `0xFFF`, layer 00, a sample-rate index in the
 * standard table, and a frame length that fits the data. The frame length does not have to equal the
 * data length — a few extra bytes at the tail are normal.
 */
internal object HiCarAdtsHeader {
    const val HEADER = 7
    const val HEADER_WITH_CRC = 9

    private const val MAX_RATE_INDEX = 12

    /** The frame length in the header, or -1 when this is not an ADTS header. */
    fun frameLength(data: ByteArray, offset: Int, length: Int): Int {
        if (length < HEADER) return -1
        fun u8(index: Int) = data[offset + index].toInt() and 0xFF
        if (u8(0) != 0xFF || u8(1) and 0xF6 != 0xF0) return -1
        val header = if (u8(1) and 0x01 != 0) HEADER else HEADER_WITH_CRC
        if ((u8(2) ushr 2) and 0x0F > MAX_RATE_INDEX) return -1
        val frame = ((u8(3) and 0x03) shl 11) or (u8(4) shl 3) or (u8(5) ushr 5)
        return if (frame in header..length) frame else -1
    }

    fun looksLike(data: ByteArray, offset: Int, length: Int): Boolean = frameLength(data, offset, length) >= 0
}

/**
 * Tells raw 16-bit PCM apart from a compressed payload.
 *
 * The test is the mean absolute difference between neighbouring samples of the same channel:
 * speech and music move smoothly, a compressed bitstream does not. Both byte orders are tried,
 * because which one the phone uses is not part of any header, and only the smaller of the two is
 * compared — the wrong order turns a smooth signal into a jagged one, never the other way round.
 *
 * Ported from `PcmProbe` in OpenHC.
 */
internal object HiCarPcmProbe {
    /** Fewer deltas than this and nothing is decided. */
    const val MIN_DELTAS = 64

    /** Above this the payload is noise; random data averages about 16 000. */
    const val NOISE_LEVEL = 13_000.0

    /** Mean absolute difference between neighbouring samples of one channel; NaN when too short. */
    fun meanAbsDelta(data: ByteArray, offset: Int, length: Int, channels: Int, bigEndian: Boolean): Double {
        val stride = channels.coerceIn(1, 8)
        val samples = length / 2
        if (samples - stride < MIN_DELTAS) return Double.NaN
        var sum = 0L
        for (index in stride until samples) {
            sum += abs(sample(data, offset, index, bigEndian) - sample(data, offset, index - stride, bigEndian))
        }
        return sum.toDouble() / (samples - stride)
    }

    /** Whether [length] bytes hold enough samples to judge. */
    fun canJudge(length: Int, channels: Int): Boolean =
        length / 2 - channels.coerceIn(1, 8) >= MIN_DELTAS

    /** Smooth in either byte order counts as sound; too short to judge counts as sound. */
    fun looksLike(data: ByteArray, offset: Int, length: Int, channels: Int): Boolean {
        val little = meanAbsDelta(data, offset, length, channels, bigEndian = false)
        if (little.isNaN()) return true
        val big = meanAbsDelta(data, offset, length, channels, bigEndian = true)
        return minOf(little, big) < NOISE_LEVEL
    }

    fun sample(data: ByteArray, offset: Int, index: Int, bigEndian: Boolean): Int {
        val a = data[offset + 2 * index].toInt()
        val b = data[offset + 2 * index + 1].toInt()
        return if (bigEndian) (a shl 8) or (b and 0xFF) else (b shl 8) or (a and 0xFF)
    }
}

/**
 * Which byte order the phone's PCM uses, once enough samples have arrived to tell.
 *
 * Undecided stays valid: silence looks the same in both orders, and guessing would swap a stream
 * that is already right. Playback treats undecided as little-endian, which is what every phone seen
 * so far sends.
 */
internal class HiCarPcmByteOrder(private val channels: Int) {
    enum class Order { UNDECIDED, LITTLE_ENDIAN, BIG_ENDIAN }

    var order = Order.UNDECIDED
        private set
    private var little = 0.0
    private var big = 0.0
    private var deltas = 0L

    /** Returns true when this call just decided. */
    fun offer(data: ByteArray, offset: Int, length: Int): Boolean {
        if (order != Order.UNDECIDED) return false
        val le = HiCarPcmProbe.meanAbsDelta(data, offset, length, channels, bigEndian = false)
        if (le.isNaN()) return false
        val be = HiCarPcmProbe.meanAbsDelta(data, offset, length, channels, bigEndian = true)
        val count = length / 2 - channels.coerceIn(1, 8)
        little += le * count
        big += be * count
        deltas += count
        if (deltas < MIN_DELTAS_TO_DECIDE || maxOf(little, big) == 0.0) return false
        order = when {
            little < big * RATIO -> Order.LITTLE_ENDIAN
            big < little * RATIO -> Order.BIG_ENDIAN
            else -> return false
        }
        return true
    }

    val bigEndian: Boolean get() = order == Order.BIG_ENDIAN

    private companion object {
        const val MIN_DELTAS_TO_DECIDE = 4096L

        /** The smaller side has to be under half the larger one before the call is made. */
        const val RATIO = 0.5
    }
}
