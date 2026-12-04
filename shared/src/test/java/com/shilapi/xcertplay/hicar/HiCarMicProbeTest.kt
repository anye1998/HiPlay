package com.shilapi.xcertplay.hicar

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The self-test's verdicts. Each case stands for a real way a head unit microphone fails: muted, too
 * slow, or (the good case) fine. The wording matters as much as the verdict — this line is what the
 * driver reads at a standstill, and it is what decides whether a drive is needed at all.
 */
class HiCarMicProbeTest {
    private val format = HiCarMicFormat.ANNOUNCED

    @Test
    fun withoutThePermissionItSaysWhereToGrantIt() {
        val report = probe(0).diagnose(permitted = false, millis = 100)
        assertFalse(report.ok)
        assertTrue(report.summary, report.summary.contains("没有录音权限"))
    }

    @Test
    fun aSourceThatOnlyDeliversZerosIsReportedAsSilenceOnEverySource() {
        val report = probe(3, silent = true).diagnose(permitted = true, millis = 200)
        assertFalse(report.ok)
        assertTrue(report.summary, report.summary.contains("麦克风没有声音"))
        assertTrue("it names all three sources", report.summary.contains("VOICE_COMMUNICATION、VOICE_RECOGNITION、MIC"))
    }

    @Test
    fun aSourceThatDeliversAQuarterOfRealTimeIsReportedAsSlow() {
        val report = probe(3, fraction = 4).diagnose(permitted = true, millis = 300)
        assertFalse(report.ok)
        assertTrue(report.summary, report.summary.contains("采集跟不上"))
    }

    @Test
    fun aHealthySourceIsAcceptedAtTheFirstAttempt() {
        val source = FakeSource(sources = 3)
        val report = HiCarMicProbe(source, format).diagnose(permitted = true, millis = 200)
        assertTrue(report.summary, report.ok)
        assertTrue(report.summary, report.summary.contains("麦克风正常"))
        assertTrue("it says which source worked", report.summary.contains("VOICE_COMMUNICATION"))
        assertTrue("and stops there", source.opened == 1)
    }

    @Test
    fun noSourceAtAllIsItsOwnAnswer() {
        val report = probe(0).diagnose(permitted = true, millis = 100)
        assertFalse(report.ok)
        assertTrue(report.summary, report.summary.contains("打不开录音"))
    }

    private fun probe(sources: Int, silent: Boolean = false, fraction: Int = 1) =
        HiCarMicProbe(FakeSource(sources, silent, fraction), format)

    /** Produces [fraction]-th of a block every 20 ms, so real time is 100 / fraction percent. */
    private class FakeSource(
        private val sources: Int,
        private val silent: Boolean = false,
        private val fraction: Int = 1,
    ) : HiCarMicSource {
        var opened = 0

        override fun open(format: HiCarMicFormat, attempt: Int): HiCarMicRecorder? {
            if (attempt >= sources) return null
            opened++
            return object : HiCarMicRecorder {
                override val source = NAMES.getOrElse(attempt) { "SOURCE_$attempt" }

                override fun start() = true

                override fun read(into: ByteArray, length: Int): Int {
                    val usable = (length / fraction) - (length / fraction) % 2
                    java.util.Arrays.fill(into, 0, usable, 0)
                    if (!silent) {
                        into[0] = 0x40
                        into[1] = 0x1F
                    }
                    Thread.sleep(20)
                    return usable
                }

                override fun release() = Unit
            }
        }

        private companion object {
            val NAMES = listOf("VOICE_COMMUNICATION", "VOICE_RECOGNITION", "MIC")
        }
    }
}
