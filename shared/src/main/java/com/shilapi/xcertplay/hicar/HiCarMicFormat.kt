package com.shilapi.xcertplay.hicar

/**
 * The format the phone asked the microphone for, taken from `ParaAudio` / `AudioParameter`.
 *
 * This matters more than it looks. The `2102` capability we announce suggests 16 kHz mono PCM, but
 * that is a **suggestion**: a phone may ignore it, and one that asks for 48 kHz stereo AAC and gets a
 * 16 kHz mono PCM stream hears nothing it can play — which the driver sees as "麦克风调用失败".
 * OpenHC parses this header and captures whatever the phone asked for; so does this.
 *
 * Note the two different `Codec` numbers on the wire, which are easy to mix up:
 *
 * | place | field | PCM | AAC |
 * | --- | --- | --- | --- |
 * | `ParaAudio` / `AudioParameter` | `Codec` | **1** | **0** |
 * | our `OPTIONS` | `Codec` | **0** | **1** (compressed flag) |
 *
 * Ported from `MicSession.parseParameters` / `MicCodec` in GGBondLab/OpenHC (GPL-3.0-only).
 */
internal enum class HiCarMicCodec(val paraValue: Int, val compressedFlag: Int, val label: String) {
    /** `Codec=0` in the phone's request; `Codec=1` in our OPTIONS. */
    AAC(0, 1, "AAC"),

    /** `Codec=1` in the phone's request; `Codec=0` in our OPTIONS. */
    PCM(1, 0, "PCM"),
    ;

    companion object {
        fun fromPara(value: Int): HiCarMicCodec? = entries.firstOrNull { it.paraValue == value }
    }
}

/**
 * One microphone format: how many samples a second, how many channels, and whether they travel as
 * PCM or as AAC-LC frames.
 *
 * Only 16-bit samples are supported, because that is what `AudioRecord` gives us and what both
 * codecs carry here.
 */
internal data class HiCarMicFormat(
    val sampleRate: Int,
    val channels: Int,
    val bits: Int,
    val codec: HiCarMicCodec,
    /** The phone's own text, for the log; empty when the phone did not say. */
    val requested: String = "",
) {
    /** Bytes of one sample frame across all channels. */
    val frameBytes: Int get() = channels * bits / 8

    /** Bytes of 20 ms: one write to the socket, one timestamp step. */
    val chunkBytes: Int get() = sampleRate / CHUNKS_PER_SECOND * frameBytes

    /** True when the phone wants something other than plain 16-bit PCM. */
    val encoded: Boolean get() = codec != HiCarMicCodec.PCM

    fun sameAudio(other: HiCarMicFormat): Boolean =
        sampleRate == other.sampleRate && channels == other.channels && bits == other.bits && codec == other.codec

    override fun toString(): String =
        "$sampleRate Hz ${if (channels == 1) "mono" else "$channels ch"} ${bits}-bit ${codec.label}"

    companion object {
        const val CHUNKS_PER_SECOND = 50

        /**
         * What `2102` announces, and what we fall back to when the phone says nothing at all.
         *
         * Chosen to match the announcement: a phone that reads it lands here anyway, and a phone that
         * stays silent gets the format we promised rather than one we would have to guess.
         */
        val ANNOUNCED = HiCarMicFormat(16_000, 1, 16, HiCarMicCodec.PCM)

        /** Above this many bits per second the phone itself would have picked AAC. */
        private const val PCM_BITRATE_LIMIT = 520_000L

        /**
         * `SampleRate=..;Format=..;ChannelNum=..;Codec=..`, separated by `;` or `,`, names case-folded.
         *
         * Returns null when the phone asked for something this unit cannot record (not 16-bit, more
         * than two channels, outside 8–48 kHz, or an unknown codec number). A blank or absent value
         * is [ANNOUNCED] rather than null: silence is not a request for anything else.
         */
        fun parse(text: String?): HiCarMicFormat? {
            val raw = text?.trim().orEmpty()
            if (raw.isEmpty()) return ANNOUNCED
            val values = HashMap<String, String>()
            for (part in raw.split(';', ',')) {
                val equals = part.indexOf('=')
                if (equals > 0) values[part.substring(0, equals).trim().lowercase()] = part.substring(equals + 1).trim()
            }
            fun number(name: String): Int? =
                values[name]?.takeIf { it.length in 1..6 && it.all { char -> char in '0'..'9' } }?.toInt()

            // A field that is present but unreadable is not the same as a field that is absent: the
            // phone meant something, and guessing at it is how a stream ends up in a format nobody
            // asked for. -1 marks "there but unreadable"; the request is then rejected outright.
            fun stated(name: String): Int? =
                if (values.containsKey(name)) number(name) ?: -1 else null

            val requestedRate = stated("samplerate")
            val requestedChannels = stated("channelnum")
            val requestedBits = stated("format")
            if (requestedRate == -1 || requestedChannels == -1 || requestedBits == -1) return null

            val sampleRate = requestedRate ?: DEFAULT_SAMPLE_RATE
            val channels = requestedChannels ?: DEFAULT_CHANNELS
            val bits = requestedBits ?: DEFAULT_BITS
            if (sampleRate !in 8_000..48_000 || channels !in 1..2 || bits != DEFAULT_BITS) return null
            val codec = if (values.containsKey("codec")) {
                val number = number("codec") ?: return null
                HiCarMicCodec.fromPara(number) ?: return null
            } else if (sampleRate.toLong() * channels * bits <= PCM_BITRATE_LIMIT) {
                HiCarMicCodec.PCM
            } else {
                HiCarMicCodec.AAC
            }
            return HiCarMicFormat(sampleRate, channels, bits, codec, raw.take(MAX_TEXT))
        }

        private const val DEFAULT_SAMPLE_RATE = 48_000
        private const val DEFAULT_CHANNELS = 2
        private const val DEFAULT_BITS = 16
        private const val MAX_TEXT = 200
    }
}
