package com.shilapi.xcertplay

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * What the receiver records at each level.
 *
 * The rule exists to stop a stable build from paying for a transcript, so the test states all three
 * halves: the traffic that is dropped, the evidence that must survive at the normal level, and the
 * level that writes nothing at all — which is the one a tuned unit chooses, and the one that must not
 * quietly keep something.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
class HiCarLogPolicyTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun `state changes and errors are kept below the detailed level`() {
        val kept = listOf(
            "HiCar handshake: has_pin=false usb_connection=true version=3",
            "media lane started, AAC 48000 Hz, 2 channel(s), 自动",
            "HiCar protocol stopped: usb connection",
            "cable: permissions are missing, so the cable cannot be used yet",
            "adb: NOT_APPROVED",
        )
        for (line in kept) {
            assertTrue("normal level must keep: $line", HiCarLogPolicy.keeps(line, HiCarLogLevel.NORMAL))
            assertTrue("detailed level must keep: $line", HiCarLogPolicy.keeps(line, HiCarLogLevel.DETAILED))
        }
    }

    @Test
    fun `per-message traffic is dropped unless the detailed level is on`() {
        val chatter = listOf(
            "touch: dropped, (12,34) is outside the 1920x942 picture",
            "HiCar application frame module=4 type=14; media=1",
            "DMSDP application frame body: module 4 type 14 00 01 02",
            "HiCar clock 123456789",
        )
        for (line in chatter) {
            assertFalse("normal level must drop: $line", HiCarLogPolicy.keeps(line, HiCarLogLevel.NORMAL))
            assertTrue("detailed level must keep: $line", HiCarLogPolicy.keeps(line, HiCarLogLevel.DETAILED))
        }
    }

    @Test
    fun `a line repeated straight away is not written twice`() {
        val line = "redial: dialling 98:BB:1E:67:87:ED on 0xFE35 (not known)"
        assertFalse(HiCarLogPolicy.keeps(line, HiCarLogLevel.NORMAL, previous = line))
        // After anything else it is new again: the two occurrences are no longer adjacent.
        assertTrue(HiCarLogPolicy.keeps(line, HiCarLogLevel.NORMAL, previous = "adb: READY"))
        // The detailed level is a transcript, so it keeps even the repetition.
        assertTrue(HiCarLogPolicy.keeps(line, HiCarLogLevel.DETAILED, previous = line))
    }

    @Test
    fun `a blank previous line does not swallow the first entry`() {
        assertTrue(HiCarLogPolicy.keeps("ready: press Start to advertise", HiCarLogLevel.NORMAL, previous = null))
    }

    @Test
    fun `off keeps nothing, not even a failure`() {
        val lines = listOf(
            "HiCar handshake: has_pin=false usb_connection=true version=3",
            "HiCar protocol stopped: usb connection",
            "cable: permissions are missing, so the cable cannot be used yet",
            "touch: dropped, (12,34) is outside the 1920x942 picture",
            "--- receiver stopped 19:44:03 ---",
        )
        for (line in lines) {
            for (previous in listOf(null, "something else", line)) {
                assertFalse(
                    "off must drop: $line",
                    HiCarLogPolicy.keeps(line, HiCarLogLevel.OFF, previous),
                )
            }
        }
    }

    @Test
    fun `the chosen level is what is read back`() {
        HiCarLogSettings.saveLevel(context, HiCarLogLevel.OFF)
        assertEquals(HiCarLogLevel.OFF, HiCarLogSettings.level(context))
        HiCarLogSettings.saveLevel(context, HiCarLogLevel.DETAILED)
        assertEquals(HiCarLogLevel.DETAILED, HiCarLogSettings.level(context))
    }

    @Test
    fun `an unknown stored name falls back to the default`() {
        // A file written by an older build — or edited by hand — must not leave the receiver in an
        // unknown state.
        assertEquals(HiCarLogLevel.NORMAL, HiCarLogLevel.fromStored("verbose"))
        assertEquals(HiCarLogLevel.NORMAL, HiCarLogLevel.fromStored(null))
        assertEquals(HiCarLogLevel.OFF, HiCarLogLevel.fromStored("off"))
        for (level in HiCarLogLevel.entries) {
            assertEquals(level, HiCarLogLevel.fromStored(level.stored))
        }
    }

    @Test
    fun `an install that only knew the old switch keeps its detailed choice`() {
        // The old build stored a boolean under "detailed"; upgrading must not quietly reset it.
        RuntimeEnvironment.getApplication()
            .getSharedPreferences("hicar-log", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("detailed", true)
            .apply()
        assertEquals(HiCarLogLevel.DETAILED, HiCarLogSettings.level(context))
    }
}
