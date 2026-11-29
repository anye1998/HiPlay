package com.shilapi.xcertplay.hicar

import android.content.Context
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The channel a guidance prompt comes out of, checked without a head unit.
 *
 * This is the regression that made navigation and music inseparable again: the sink used to switch
 * its track to the unit's navigation channel while a prompt talked, and the OpenHC port reduced that
 * to ducking the music. Restoring it is only worth something if the branch is really taken, so this
 * test drives the playback thread the way the session does — a PCM frame in, a prompt on, a frame
 * in again — and reads the channel out of the log the sink writes.
 *
 * Robolectric has no audio hardware: what an `AudioTrack` sounds like cannot be checked here. What
 * can be checked is which channel it was built on, which is the part that was wrong.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
class HiCarAudioChannelSwitchTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun aPromptMovesTheMusicLaneAndItsEndPutsItBack() {
        val messages = CopyOnWriteArrayList<String>()
        val sink = HiCarAudioSink(
            context,
            { message -> messages += message },
            HiCarAudioSettings(mediaStream = 3, navigationStream = 14),
        )
        try {
            sink.offer(frame())
            awaitLane(messages, "lane started")
            assertTrue(
                "the music lane has to start on the media channel: $messages",
                messages.any { it.contains("lane started") && it.contains("声道 3") },
            )
            // PCM goes to the track without a decoder, so this is the whole playback path a real
            // PCM stream takes: frame in, bytes written. Sound itself needs a head unit.
            awaitLane(messages, "PCM block(s)")

            sink.setNavigationFocus(true)
            sink.offer(frame())
            awaitLane(messages, "moved to 声道 14")
            // The channel has to be one the legacy track constructor accepted: a fall back to the
            // usage route would sound correct in this test and wrong in the car.
            assertTrue(
                "channel 14 was refused instead of being built: $messages",
                messages.none { it.contains("is not usable") },
            )

            sink.setNavigationFocus(false)
            sink.offer(frame())
            awaitLane(messages, "moved to 声道 3")
        } finally {
            sink.close()
        }
    }

    @Test
    fun aPhoneThatSplitsItsAudioKeepsTheMusicWhereItIs() {
        val messages = CopyOnWriteArrayList<String>()
        val sink = HiCarAudioSink(
            context,
            { message -> messages += message },
            HiCarAudioSettings(mediaStream = 3, navigationStream = 14),
        )
        try {
            // A real navigation lane means the phone really split the audio, and the prompt arrives
            // there. Moving the music as well would take it somewhere it does not belong.
            sink.offer(frame(route = HiCarAudioRoute.NAVIGATION))
            sink.offer(frame(route = HiCarAudioRoute.MEDIA))
            awaitLane(messages, "navigation lane started")

            sink.setNavigationFocus(true)
            sink.offer(frame())
            // Nothing to wait for: the absence of a move is the assertion, so give the thread the
            // same chance to make the mistake.
            Thread.sleep(150)
            assertTrue(
                "the music lane must not move when guidance has a lane of its own: $messages",
                messages.none { it.contains("lane moved") },
            )
        } finally {
            sink.close()
        }
    }

    /** A quarter of a second of 48 kHz stereo silence, which is a whole number of frames. */
    private fun frame(route: HiCarAudioRoute = HiCarAudioRoute.MEDIA): HiCarAudioFrame = HiCarAudioFrame(
        data = ByteArray(48_000 / 4 * 2 * 2),
        sampleRate = 48_000,
        rateIndex = 3,
        channels = 2,
        samples = 48_000 / 4,
        stream = 1003,
        route = route,
        codec = HiCarAudioCodec.PCM,
    )

    private fun awaitLane(messages: List<String>, needle: String) {
        val deadline = System.nanoTime() + 3_000_000_000L
        while (System.nanoTime() < deadline) {
            if (messages.any { it.contains(needle) }) return
            Thread.sleep(10)
        }
        throw AssertionError("no \"$needle\" in $messages")
    }
}
