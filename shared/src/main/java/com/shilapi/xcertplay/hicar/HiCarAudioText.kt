package com.shilapi.xcertplay.hicar

import java.util.Locale

/**
 * The log lines the audio sink writes, as pure functions.
 *
 * They live here rather than inline in [HiCarAudioSink] for one reason: on 2026-12-08 a lane died
 * because of a format string. The limiter line had grown to
 *
 * ```kotlin
 * "audio: … gain %+.1f dB (speed %+.1f, level %+.1f), " +
 *     "limiter engaged on %d of %d samples".format(gain, speedDb, levelDb, limited, samples)
 * ```
 *
 * and `.format` binds to the **second** literal only, so `%d` received a `Double` and threw
 * `IllegalFormatConversionException` — which the lane caught as a playback failure and stopped for
 * good. Every line whose arguments and placeholders can drift is now built by a function with typed
 * parameters, and `HiCarAudioTextTest` formats each one, so a mismatch fails a unit test instead of
 * silencing a car six minutes into a drive.
 */
internal object HiCarAudioText {
    /** The limiter engaged while boosting: one line, and the one that used to crash the lane. */
    fun limiter(
        lane: String,
        gainDb: Double,
        speedDb: Double,
        levelDb: Double,
        limited: Int,
        samples: Int,
    ): String =
        "audio: $lane gain %+.1f dB (speed %+.1f, level %+.1f), limiter engaged on %d of %d samples"
            .format(Locale.ROOT, gainDb, speedDb, levelDb, limited, samples)

    /** The periodic "still writing" line, which also carries the per-stream frame counts. */
    fun blocks(count: Long, lane: String, gainDb: Double, streams: String): String =
        "audio: $count PCM block(s) on $lane" +
            (if (gainDb != 0.0) " (%+.1f dB)".format(Locale.ROOT, gainDb) else "") +
            "; frames by stream: $streams"

    /** The settings change: two percentages and what they mean in dB. */
    fun levels(media: Int, navigation: Int): String =
        "audio: levels music $media% (${decibels(media)}), " +
            "navigation $navigation% (${decibels(navigation)}); applied from the next block on"

    /** A level in the words the log uses: a signed dB figure, or `silent` at zero. */
    fun decibels(level: Int): String = if (level <= HiCarAudioSettings.MIN_LEVEL) {
        "silent"
    } else {
        "%+.1f dB".format(Locale.ROOT, HiCarAudioSettings.levelDb(level))
    }

    /** The lane recovered from a failed block instead of stopping. */
    fun recovered(lane: String, reason: String, total: Long): String =
        "audio: $lane recovered from $reason ($total so far): decoder and track rebuilt"

    /** A play thread that had stopped is being started again because frames are still arriving. */
    fun restarted(lane: String): String =
        "audio: $lane play thread had stopped; started again because frames are still arriving"
}
