package com.shilapi.xcertplay.hicar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * The audio decisions that can be checked without a speaker: which channel a lane is pinned to, and
 * what the preview tone actually contains.
 *
 * The rest of the sink is device work — an `AudioTrack` on a head unit either makes a sound or does
 * not. What is testable is the part that silently goes wrong: a channel number stored from a build
 * that wrote something else, a lane that would be pinned to the wrong stream, a preview that is
 * silent because its amplitude came out as zero.
 */
class HiCarAudioLaneTest {
    @Test
    fun `only a number a head unit could use is kept`() {
        assertEquals(HiCarAudioSettings.AUTO, HiCarAudioSettings.normalize(0))
        assertEquals(3, HiCarAudioSettings.normalize(3))
        assertEquals(14, HiCarAudioSettings.normalize(14))
        assertEquals(HiCarAudioSettings.MAX_STREAM, HiCarAudioSettings.normalize(20))
        // A negative, a typo and a value from some future build all fall back to automatic.
        assertEquals(HiCarAudioSettings.AUTO, HiCarAudioSettings.normalize(-1))
        assertEquals(HiCarAudioSettings.AUTO, HiCarAudioSettings.normalize(21))
        assertEquals(HiCarAudioSettings.AUTO, HiCarAudioSettings.normalize(999))
    }

    @Test
    fun `each lane takes its own channel and the rest stay automatic`() {
        val settings = HiCarAudioSettings(mediaStream = 3, navigationStream = 14)
        assertEquals(3, settings.streamFor(HiCarAudioRoute.MEDIA))
        assertEquals(14, settings.streamFor(HiCarAudioRoute.NAVIGATION))
        // Prompts, calls and ringtones are too short to be worth pinning.
        assertEquals(0, settings.streamFor(HiCarAudioRoute.VOICE))
        assertEquals(0, settings.streamFor(HiCarAudioRoute.CALL))
        assertEquals(0, settings.streamFor(HiCarAudioRoute.RINGTONE))
    }

    @Test
    fun `usage decides the route before the bus does`() {
        assertEquals(HiCarAudioRoute.NAVIGATION, HiCarAudioRoute.of(12, HiCarAudioBus.MUSIC))
        assertEquals(HiCarAudioRoute.MEDIA, HiCarAudioRoute.of(1, HiCarAudioBus.SPLIT))
        assertEquals(HiCarAudioRoute.CALL, HiCarAudioRoute.of(2, 0))
        assertEquals(HiCarAudioRoute.RINGTONE, HiCarAudioRoute.of(6, 0))
        // An unlabelled stream is decided by the bus: 0 is the split navigation bus.
        assertEquals(HiCarAudioRoute.NAVIGATION, HiCarAudioRoute.of(0, HiCarAudioBus.SPLIT))
        assertEquals(HiCarAudioRoute.MEDIA, HiCarAudioRoute.of(0, HiCarAudioBus.MUSIC))
    }

    @Test
    fun `the preview tone is stereo, audible and the length it says`() {
        val pcm = HiCarPreviewTone.pcm16(millis = 200, hz = 880.0, sampleRate = 48_000)
        // 200 ms of 16-bit stereo: 9600 frames, four bytes each.
        assertEquals(38_400, pcm.size)
        var peak = 0
        var first = -1
        var last = -1
        var at = 0
        while (at + 3 < pcm.size) {
            val left = ((pcm[at].toInt() and 0xFF) or (pcm[at + 1].toInt() shl 8)).toShort().toInt()
            val right = ((pcm[at + 2].toInt() and 0xFF) or (pcm[at + 3].toInt() shl 8)).toShort().toInt()
            assertEquals("both channels carry the same sample", left, right)
            if (first < 0) first = left
            last = left
            peak = maxOf(peak, abs(left))
            at += 4
        }
        // About -14 dBFS: loud enough to hear over an idling engine, quiet enough not to startle.
        assertTrue("peak $peak", peak in 5_000..7_500)
        // The fade means the first and last sample are near silence, so no click reaches the amp.
        assertTrue(abs(first) < peak / 4)
        assertTrue(abs(last) < peak / 4)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a preview longer than the setting may hold is refused`() {
        HiCarPreviewTone.pcm16(millis = 10_000)
    }

    @Test
    fun `a channel choice survives a round trip through the store format`() {
        // What the settings page writes and reads back: only the two numbers, normalised on load.
        assertEquals(
            HiCarAudioSettings(mediaStream = 3, navigationStream = 14),
            HiCarAudioSettings(
                mediaStream = HiCarAudioSettings.normalize(3),
                navigationStream = HiCarAudioSettings.normalize(14),
            ),
        )
        assertEquals("自动", HiCarAudioSettings.label(0))
        assertEquals("声道 14", HiCarAudioSettings.label(14))
    }

    @Test
    fun `guidance moves the music lane only when the phone mixes it in`() {
        // This unit's phone mixes guidance into one stream, which is why a prompt has to move the
        // music lane to the navigation channel to follow the navigation volume at all. A phone that
        // really splits the audio needs none of that: its prompt arrives on the navigation lane, and
        // moving the music too would take the music somewhere it does not belong.
        val channels = HiCarAudioSettings(mediaStream = 3, navigationStream = 14)
        assertEquals(3, channels.streamForMedia(navigationPrompt = false, navigationSplit = false))
        assertEquals(14, channels.streamForMedia(navigationPrompt = true, navigationSplit = false))
        assertEquals(3, channels.streamForMedia(navigationPrompt = true, navigationSplit = true))
        assertEquals(3, channels.streamForMedia(navigationPrompt = false, navigationSplit = true))
    }

    @Test
    fun `a lane left on automatic stays automatic through a prompt`() {
        val channels = HiCarAudioSettings()
        assertEquals(HiCarAudioSettings.AUTO, channels.streamForMedia(navigationPrompt = true, navigationSplit = false))
    }

    @Test
    fun `the music lane waits out the grace before following a prompt`() {
        // 2026-12-08: the split notice arrived 5 ms after the prompt did, and moving inside that gap
        // built a track on the navigation channel and tore it down again — cutting the first word.
        val channels = HiCarAudioSettings(mediaStream = 3, navigationStream = 14)
        assertEquals(3, channels.streamForMedia(navigationPrompt = true, navigationSplit = false, promptAgeMillis = 0))
        assertEquals(3, channels.streamForMedia(navigationPrompt = true, navigationSplit = false, promptAgeMillis = 5))
        assertEquals(
            3,
            channels.streamForMedia(
                navigationPrompt = true,
                navigationSplit = false,
                promptAgeMillis = HiCarAudioSettings.PROMPT_GRACE_MILLIS - 1,
            ),
        )
        assertEquals(
            14,
            channels.streamForMedia(
                navigationPrompt = true,
                navigationSplit = false,
                promptAgeMillis = HiCarAudioSettings.PROMPT_GRACE_MILLIS,
            ),
        )
    }

    @Test
    fun `a phone that splits never moves the music lane, however long the prompt talks`() {
        val channels = HiCarAudioSettings(mediaStream = 3, navigationStream = 14)
        assertEquals(
            3,
            channels.streamForMedia(navigationPrompt = true, navigationSplit = true, promptAgeMillis = 60_000),
        )
    }

    @Test
    fun `the output level is a percentage of what the phone sent, never a boost`() {
        // 100 % is the phone's own level: the sink adds nothing, so an install that never touches
        // this control behaves exactly as it did before the control existed.
        assertEquals(0.0, HiCarAudioSettings.levelDb(HiCarAudioSettings.FULL_LEVEL), 1e-9)
        assertEquals(-6.0206, HiCarAudioSettings.levelDb(50), 1e-3)
        assertEquals(-20.0, HiCarAudioSettings.levelDb(10), 1e-2)
        // Zero is silence, not the -inf dB that log10(0) would produce.
        assertEquals(HiCarAudioSettings.MUTE_DB, HiCarAudioSettings.levelDb(0), 0.0)
        // Nothing a preference file could hold turns this into a boost.
        for (level in -5..105) {
            assertTrue("level $level", HiCarAudioSettings.levelDb(level) <= 0.0)
        }
    }

    @Test
    fun `each lane takes its own level and the rest stay untouched`() {
        val settings = HiCarAudioSettings(mediaLevel = 30, navigationLevel = 80)
        assertEquals(HiCarAudioSettings.levelDb(30), settings.levelDbFor(HiCarAudioRoute.MEDIA), 1e-9)
        assertEquals(HiCarAudioSettings.levelDb(80), settings.levelDbFor(HiCarAudioRoute.NAVIGATION), 1e-9)
        // Calls, ringtones and prompts are the phone's decision; the page offers no slider for them.
        assertEquals(0.0, settings.levelDbFor(HiCarAudioRoute.CALL), 0.0)
        assertEquals(0.0, settings.levelDbFor(HiCarAudioRoute.VOICE), 0.0)
    }

    @Test
    fun `the slider lands on its steps and cannot leave the range`() {
        assertEquals(95, HiCarAudioSettings.snapLevel(97.4f))
        assertEquals(100, HiCarAudioSettings.snapLevel(98f))
        assertEquals(95, HiCarAudioSettings.snapLevel(96f))
        assertEquals(0, HiCarAudioSettings.snapLevel(-3f))
        assertEquals(100, HiCarAudioSettings.snapLevel(140f))
        assertEquals(55, HiCarAudioSettings.snapLevel(52.6f))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a level outside the range is refused rather than stored`() {
        HiCarAudioSettings(mediaLevel = 120)
    }

    @Test
    fun `the level attenuates the samples it is given`() {
        // What the sink does on every block: one signed 16-bit sample, halved by -6 dB.
        val buffer = ByteArray(2 * 4)
        for (index in 0 until 4) {
            val sample = 16_000
            buffer[index * 2] = (sample and 0xFF).toByte()
            buffer[index * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
        }
        HiCarPcmGain.applyPcm16(buffer, 0, buffer.size, -6.0206)
        val after = ((buffer[1].toInt() and 0xFF) shl 8) or (buffer[0].toInt() and 0xFF)
        assertTrue("half of 16000 is about 8000, got $after", abs(after - 8_000) <= 2)
    }
}
