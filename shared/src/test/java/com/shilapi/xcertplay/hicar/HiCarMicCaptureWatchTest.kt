package com.shilapi.xcertplay.hicar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The two ways a head unit microphone fails while the API reports success: it delivers less than real
 * time, or it delivers zeros. Both are judged here so the car trip only has to confirm, not diagnose.
 */
class HiCarMicCaptureWatchTest {
    private val bytesPerSecond = 16_000L * 2
    private val nanosPerMilli = 1_000_000L

    @Test
    fun arecorderThatKeepsUpIsJudgedOk() {
        val watch = HiCarMicCaptureWatch(bytesPerSecond)
        val verdict = run(watch, intervalMillis = 20, pcm = tone())

        assertEquals(HiCarMicCaptureWatch.Verdict.OK, verdict!!.verdict)
        assertEquals("about real time", 100, verdict.realtimePercent)
        assertEquals("the tone is audible", 0x0B40, verdict.peak)
    }

    @Test
    fun oneThatDeliversASixthOfRealTimeIsJudgedSlow() {
        val watch = HiCarMicCaptureWatch(bytesPerSecond)
        val verdict = run(watch, intervalMillis = 120, pcm = tone())

        assertEquals(HiCarMicCaptureWatch.Verdict.SLOW, verdict!!.verdict)
        assertEquals(17, verdict.realtimePercent)
    }

    @Test
    fun oneThatDeliversOnlyZerosIsJudgedSilent() {
        val watch = HiCarMicCaptureWatch(bytesPerSecond)
        val verdict = run(watch, intervalMillis = 20, pcm = ByteArray(640))

        assertEquals(HiCarMicCaptureWatch.Verdict.SILENT, verdict!!.verdict)
        assertEquals(0, verdict.peak)
    }

    @Test
    fun nothingIsJudgedBeforeTheWindowCloses() {
        val watch = HiCarMicCaptureWatch(bytesPerSecond)
        val pcm = tone()
        var now = 0L
        var verdict: HiCarMicCaptureWatch.Result? = null
        repeat(40) {
            now += 20 * nanosPerMilli
            verdict = verdict ?: watch.read(pcm, pcm.size, now)
        }
        assertNull("800 ms is not enough to judge", verdict)
    }

    @Test
    fun aRestartForgetsTheVerdictAndThePeak() {
        val watch = HiCarMicCaptureWatch(bytesPerSecond)
        run(watch, intervalMillis = 20, pcm = tone())
        watch.reset()

        val verdict = run(watch, intervalMillis = 20, pcm = ByteArray(640))

        assertEquals("judged again rather than remembered", HiCarMicCaptureWatch.Verdict.SILENT, verdict!!.verdict)
    }

    private fun run(
        watch: HiCarMicCaptureWatch,
        intervalMillis: Long,
        pcm: ByteArray,
    ): HiCarMicCaptureWatch.Result? {
        var now = 0L
        repeat(120) {
            now += intervalMillis * nanosPerMilli
            watch.read(pcm, pcm.size, now)?.let { return it }
        }
        return null
    }

    /** 640 bytes of a 16-bit tone, loud enough for the peak to be non-zero. */
    private fun tone(): ByteArray = ByteArray(640) { index ->
        val sample = if (index % 2 == 0) 0x40 else 0x0B
        sample.toByte()
    }
}
