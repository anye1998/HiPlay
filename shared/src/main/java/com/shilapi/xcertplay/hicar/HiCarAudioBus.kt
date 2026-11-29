package com.shilapi.xcertplay.hicar

/**
 * What a HiCar audio packet is *for*, read from the RTP SSRC and from the payload's tail.
 *
 * The SSRC is not a random id. In the reference implementation (`AudioBus` in OpenHC 0.3.0, measured
 * on this phone):
 *
 * ```
 *   31            16 15   14 12 11              0
 *   +---------------+-------+--------------------+
 *   |  usage (16)   |  flag |   1000 + lane      |
 *   +---------------+-------+--------------------+
 * ```
 *
 * The low **twelve** bits are `1000 + lane`; bit 14 may appear and disappear for the same lane, so
 * it is masked off. `usage` is an Android `AudioAttributes.USAGE_*` value, which is how guidance is
 * told apart from music even on one UDP port.
 *
 * When the phone splits the audio it also writes the lane number as four trailing bytes in the
 * payload — and that number is the **full** policy value, 4096 for the split lane, where the SSRC
 * has already wrapped to 1000. Both therefore go through [laneOf], which reduces a tail value the
 * same way: `(1000 + 4096) & 0xFFF = 1000`, lane 0, navigation. Reading the tail as a bus directly is
 * what put navigation on the media channel together with the music.
 */
internal object HiCarAudioBus {
    const val UNKNOWN = -1

    /** The lane music always uses when the phone splits the audio. */
    const val MUSIC = 8

    /** The lane guidance uses when it is split out; it only carries packets while a prompt talks. */
    const val SPLIT = 0

    private const val BASE = 1000L
    private const val MAX_BUS = 63
    private const val KEY_MASK = 0xFFFL

    /** The lane number a payload tail stands for, or the SSRC's own when there is no tail. */
    fun laneOf(ssrc: Long, trailerBus: Long): Long =
        if (trailerBus < 0) ssrc and KEY_MASK else (BASE + trailerBus) and KEY_MASK

    /** The bus number behind a lane, or [UNKNOWN] when it is outside the documented range. */
    fun busOfLane(lane: Long): Int = if (lane in BASE..BASE + MAX_BUS) (lane - BASE).toInt() else UNKNOWN

    /** The bus number in the low twelve bits of an SSRC. */
    fun busOf(ssrc: Long): Int = busOfLane(ssrc and KEY_MASK)

    /** The Android usage in the high half; 0 means "the phone did not say". */
    fun usageOf(ssrc: Long): Int = ((ssrc ushr 16) and 0xFFFF).toInt()

    /** How a lane is named in a log line: "第 3 路", or "源 836" when it is not one of the buses. */
    fun laneLabel(lane: Long): String =
        if (busOfLane(lane) == UNKNOWN) "源 $lane" else "第 ${lane - BASE} 路"
}

/** The playback route a packet belongs to. Each route owns one player and one audio focus. */
internal enum class HiCarAudioRoute {
    MEDIA,
    NAVIGATION,
    VOICE,
    CALL,
    RINGTONE,
    ;

    companion object {
        /**
         * The route an Android usage names, or null when it says nothing useful.
         *
         * The numbers are `AudioAttributes.USAGE_*`: 1 media, 14 game, 12 navigation, 2/3 call,
         * 6 ringtone, and the short prompts (alarm, notification, assistant, …) are [VOICE].
         */
        fun ofUsage(usage: Int): HiCarAudioRoute? = when (usage) {
            1, 14 -> MEDIA
            12 -> NAVIGATION
            2, 3 -> CALL
            6 -> RINGTONE
            4, 5, in 7..11, 13, 16, 17, 18 -> VOICE
            else -> null
        }

        /**
         * One-shot mapping, for the paths that have no router state available.
         *
         * A usage of 0 means the phone did not label the stream, so the bus decides: bus 0 is the
         * split navigation bus and everything else is treated as music.
         */
        fun of(usage: Int, bus: Int): HiCarAudioRoute =
            ofUsage(usage) ?: if (bus == HiCarAudioBus.SPLIT) NAVIGATION else MEDIA
    }
}
