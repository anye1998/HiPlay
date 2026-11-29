package com.shilapi.xcertplay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the receiver records at each level.
 *
 * The rule exists to stop a stable build from paying for a transcript, so the test states both
 * halves: the traffic that is dropped, and the evidence that must survive being dropped — a
 * handshake step or a failure is read far more often than the messages around it.
 */
class HiCarLogPolicyTest {
    @Test
    fun `state changes and errors are kept at both levels`() {
        val kept = listOf(
            "HiCar handshake: has_pin=false usb_connection=true version=3",
            "media lane started, AAC 48000 Hz, 2 channel(s), 自动",
            "HiCar protocol stopped: usb connection",
            "cable: permissions are missing, so the cable cannot be used yet",
            "adb: NOT_APPROVED",
        )
        for (line in kept) {
            assertTrue("normal level must keep: $line", HiCarLogPolicy.keeps(line, detailed = false))
            assertTrue("detailed level must keep: $line", HiCarLogPolicy.keeps(line, detailed = true))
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
            assertFalse("normal level must drop: $line", HiCarLogPolicy.keeps(line, detailed = false))
            assertTrue("detailed level must keep: $line", HiCarLogPolicy.keeps(line, detailed = true))
        }
    }

    @Test
    fun `a line repeated straight away is not written twice`() {
        val line = "redial: dialling 98:BB:1E:67:87:ED on 0xFE35 (not known)"
        assertFalse(HiCarLogPolicy.keeps(line, detailed = false, previous = line))
        // After anything else it is new again: the two occurrences are no longer adjacent.
        assertTrue(HiCarLogPolicy.keeps(line, detailed = false, previous = "adb: READY"))
        // The detailed level is a transcript, so it keeps even the repetition.
        assertTrue(HiCarLogPolicy.keeps(line, detailed = true, previous = line))
    }

    @Test
    fun `a blank previous line does not swallow the first entry`() {
        assertTrue(HiCarLogPolicy.keeps("ready: press Start to advertise", detailed = false, previous = null))
    }
}
