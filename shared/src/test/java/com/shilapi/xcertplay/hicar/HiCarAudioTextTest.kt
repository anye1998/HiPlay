package com.shilapi.xcertplay.hicar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every audio log line, formatted.
 *
 * This file exists because of one exception: on 2026-12-08 the media lane stopped for the rest of a
 * six-minute drive with
 *
 * ```
 * audio: media playback stopped (IllegalFormatConversionException)
 * ```
 *
 * The limiter line had been written as two concatenated literals with `.format` applied to the second
 * one only, so `%d of %d samples` was handed `gain`, `speedDb` and `levelDb` first — three doubles
 * where two integers were expected. Formatting each line here is what turns that class of mistake
 * into a red test instead of a silent car.
 */
class HiCarAudioTextTest {

    @Test
    fun `the limiter line takes three decibels and two counts`() {
        val line = HiCarAudioText.limiter(
            lane = "media",
            gainDb = 4.7,
            speedDb = 4.7,
            levelDb = 0.0,
            limited = 1234,
            samples = 4096,
        )
        assertEquals(
            "audio: media gain +4.7 dB (speed +4.7, level +0.0), limiter engaged on 1234 of 4096 samples",
            line,
        )
    }

    @Test
    fun `the limiter line keeps the negative level it was given`() {
        // The shape that broke it: a level below full scale is negative, and it must not be read as a
        // count or the format throw comes back.
        val line = HiCarAudioText.limiter(
            lane = "navigation",
            gainDb = -9.1,
            speedDb = 0.0,
            levelDb = -9.1,
            limited = 7,
            samples = 21,
        )
        assertTrue(line, line.contains("gain -9.1 dB (speed +0.0, level -9.1)"))
        assertTrue(line, line.contains("7 of 21 samples"))
    }

    @Test
    fun `the periodic block line names the gain only when there is one`() {
        assertEquals(
            "audio: 400 PCM block(s) on media; frames by stream: 1000=404, 1008=167",
            HiCarAudioText.blocks(400, "media", 0.0, "1000=404, 1008=167"),
        )
        assertEquals(
            "audio: 7200 PCM block(s) on media (+4.7 dB); frames by stream: 1008=6972",
            HiCarAudioText.blocks(7200, "media", 4.7, "1008=6972"),
        )
    }

    @Test
    fun `the level line prints both percentages and their decibels`() {
        assertEquals(
            "audio: levels music 35% (-9.1 dB), navigation 100% (+0.0 dB); applied from the next block on",
            HiCarAudioText.levels(media = 35, navigation = 100),
        )
        assertEquals(
            "audio: levels music 0% (silent), navigation 50% (-6.0 dB); applied from the next block on",
            HiCarAudioText.levels(media = 0, navigation = 50),
        )
    }

    @Test
    fun `a recovery names the reason and the count`() {
        assertEquals(
            "audio: media recovered from IllegalFormatConversionException (3 so far): decoder and track rebuilt",
            HiCarAudioText.recovered("media", "IllegalFormatConversionException", 3),
        )
    }
}
