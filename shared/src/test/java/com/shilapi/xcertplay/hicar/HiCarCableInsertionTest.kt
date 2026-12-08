package com.shilapi.xcertplay.hicar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When the cable may spend another car-info block.
 *
 * The report this fixes was "pull the cable out, plug it back in, nothing happens until the app is
 * killed" (2026-12-08). Both halves matter: a block must not be wasted on an insertion that already
 * had one, and a *new* insertion must never be refused — only made to wait for the phone to settle.
 */
class HiCarCableInsertionTest {
    private val first = "/dev/bus/usb/001/008"
    private val second = "/dev/bus/usb/001/009"

    @Test
    fun `the first insertion on a port sends at once`() {
        val rule = HiCarCableInsertion(5_000L)
        assertTrue(rule.check(first, now = 1_000L) is HiCarCableInsertion.Verdict.Send)
    }

    @Test
    fun `the same insertion does not send a second block`() {
        val rule = HiCarCableInsertion(5_000L)
        rule.spent(first)
        val verdict = rule.check(first, now = 9_000L)
        assertTrue(verdict.toString(), verdict is HiCarCableInsertion.Verdict.Refuse)
    }

    @Test
    fun `a re-plug inside the hold waits instead of refusing`() {
        val rule = HiCarCableInsertion(5_000L)
        rule.spent(first)
        rule.unplugged(now = 10_000L)
        val verdict = rule.check(second, now = 11_200L)
        // A new device name is a new insertion: it may go at once, hold or no hold.
        assertTrue(verdict.toString(), verdict is HiCarCableInsertion.Verdict.Send)
    }

    @Test
    fun `a reused device name inside the hold waits out the rest of it`() {
        val rule = HiCarCableInsertion(5_000L)
        rule.spent(first)
        rule.unplugged(now = 10_000L)
        val verdict = rule.check(first, now = 11_200L)
        assertTrue(verdict.toString(), verdict is HiCarCableInsertion.Verdict.Wait)
        assertEquals(3_800L, (verdict as HiCarCableInsertion.Verdict.Wait).millis)
    }

    @Test
    fun `a reused device name past the hold sends`() {
        val rule = HiCarCableInsertion(5_000L)
        rule.spent(first)
        rule.unplugged(now = 10_000L)
        assertTrue(rule.check(first, now = 15_000L) is HiCarCableInsertion.Verdict.Send)
    }

    @Test
    fun `spending a new insertion ends the hold for the next one`() {
        val rule = HiCarCableInsertion(5_000L)
        rule.spent(first)
        rule.unplugged(now = 10_000L)
        rule.spent(second)
        // The second insertion is the one that counts now, so the first name is free again.
        assertTrue(rule.check(first, now = 10_500L) is HiCarCableInsertion.Verdict.Send)
    }

    @Test
    fun `an unplug before any block was sent leaves the next check sending`() {
        val rule = HiCarCableInsertion(5_000L)
        rule.unplugged(now = 10_000L)
        assertTrue(rule.check(first, now = 10_100L) is HiCarCableInsertion.Verdict.Send)
    }

    @Test
    fun `every verdict carries a clause the log can print`() {
        val rule = HiCarCableInsertion(5_000L)
        rule.spent(first)
        assertTrue(rule.check(first, 1L).why.isNotBlank())
        rule.unplugged(now = 10_000L)
        assertTrue(rule.check(first, 10_100L).why.isNotBlank())
        assertTrue(rule.check(second, 10_100L).why.isNotBlank())
    }
}
