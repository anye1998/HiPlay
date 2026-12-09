package com.shilapi.xcertplay.hicar

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When this side is allowed to dial the phone.
 *
 * A redial that fires at the wrong moment is worse than none: it opens a Bluetooth connection the
 * driver did not ask for, on a radio that may be carrying a call. Every rule here is one of the
 * reasons not to — and the trigger tells the log which of them let a dial through.
 */
class HiCarReconnectTriggerTest {
    private val phone = "02:66:77:88:99:AA"

    private fun decide(
        trigger: HiCarReconnectTrigger.Trigger = HiCarReconnectTrigger.Trigger.LINK_UP,
        address: String = phone,
        known: Set<String> = setOf(phone),
        running: Boolean = true,
        enabled: Boolean = true,
        lastAttempt: Long = 0L,
        now: Long = 100_000L,
        busy: Boolean = false,
    ) = HiCarReconnectTrigger.decide(trigger, address, known, running, enabled, lastAttempt, now, busy)

    @Test
    fun `a known phone with the link up is dialled`() {
        val verdict = decide()
        assertTrue(verdict.reason, verdict.dial)
    }

    @Test
    fun `a disconnect, a stopped receiver or the switch off all stay quiet`() {
        assertFalse(decide(trigger = HiCarReconnectTrigger.Trigger.LINK_GONE).dial)
        assertFalse(decide(running = false).dial)
        assertFalse(decide(enabled = false).dial)
    }

    @Test
    fun `an unknown phone is never dialled`() {
        val verdict = decide(known = emptySet())
        assertFalse(verdict.dial)
        // The reason has to point at the first connection, or the driver reads it as a failure.
        assertTrue(verdict.reason.contains("dial once"))
    }

    @Test
    fun `the address comparison is case insensitive`() {
        assertTrue(decide(address = phone.lowercase()).dial)
    }

    @Test
    fun `the cooldown stops a phone that bounces its link from becoming a dial loop`() {
        val first = decide(lastAttempt = 0L, now = 100_000L)
        assertTrue(first.dial)
        // 5 s later: still cooling down.
        val second = decide(lastAttempt = 100_000L, now = 105_000L)
        assertFalse(second.dial)
        assertTrue(second.reason.contains("5s"))
        // After the cooldown it is allowed again.
        assertTrue(decide(lastAttempt = 100_000L, now = 100_000L + HiCarReconnectTrigger.COOLDOWN_MILLIS).dial)
    }

    @Test
    fun `an empty address is refused before it reaches the stack`() {
        assertFalse(decide(address = "  ").dial)
    }

    /**
     * The startup and advertising triggers exist because the link-up broadcast is not enough: it does
     * not fire for a phone whose link was already up, and on 2026-12-09 the receiver sat with
     * `no phone is connected on the hands-free, media or LE profile yet` while the phone advertised
     * HiCar 41 times.
     */
    @Test
    fun `a known phone this car has dialled before is dialled at startup and while advertising`() {
        for (trigger in listOf(HiCarReconnectTrigger.Trigger.STARTUP, HiCarReconnectTrigger.Trigger.ADVERTISING)) {
            val verdict = decide(trigger = trigger)
            assertTrue("$trigger: ${verdict.reason}", verdict.dial)
            // The log line has to say why, or a dial out of nowhere reads like a bug.
            assertTrue("$trigger: ${verdict.reason}", verdict.reason.isNotBlank())
        }
    }

    @Test
    fun `the cooldown applies to the new triggers too`() {
        // A phone that advertises continuously must not be dialled on every advertisement.
        val second = decide(
            trigger = HiCarReconnectTrigger.Trigger.ADVERTISING,
            lastAttempt = 100_000L,
            now = 101_000L,
        )
        assertFalse(second.dial)
    }

    /**
     * A dial while a session carries would open a second control channel on the same round: the phone
     * answers, the socket is adopted, and two sessions are served at once. The triggers can fire then —
     * `ACTION_ACL_CONNECTED` when the phone reconnects for a call, or a round restart while the cable
     * is carrying.
     */
    @Test
    fun `nothing is dialled while a session is already carrying`() {
        val verdict = decide(busy = true)
        assertFalse(verdict.dial)
        // Not "not started": that would be a false explanation in the line the driver reads.
        assertTrue(verdict.reason.contains("already carrying"))
    }
}
