package com.shilapi.xcertplay.hicar

/**
 * How often the car-info block may be spent on one cable insertion.
 *
 * A phone answers that block once per insertion and then resets itself; a second block in the same
 * insertion is ignored, and one sent immediately after a re-plug usually is too (both measured by
 * OpenHC). Refusing is therefore right — but "refusing" must never mean "silent", which is what the
 * 2026-12-08 report was: the driver pulled the cable out, plugged it back in, and the receiver did
 * nothing at all until the app was killed.
 *
 * Two cases look identical from the outside and need opposite answers:
 *
 * - **The same insertion**: the same device instance is still on the port and the block has already
 *   been sent. Sending again is wasted; nothing will come of it until the cable comes out.
 * - **A new insertion**: the phone was unplugged and plugged back in. That is a fresh insertion and
 *   a fresh block, so the only thing to do is to respect the phone's short settling time — *wait* for
 *   the rest of it, not give up.
 *
 * The device name is what tells them apart: the kernel hands out a new `/dev/bus/usb/00X/00Y` for a
 * re-plug, so a different name is a different insertion. The elapsed time since the unplug covers the
 * one case where the name is reused.
 *
 * Nothing here touches Android, so the rule is testable without a cable.
 */
internal class HiCarCableInsertion(private val holdMillis: Long = DEFAULT_HOLD_MILLIS) {

    /** The insertion whose block was already sent, or null when no block has been spent. */
    private var spentOn: String? = null

    /** When the cable was last pulled, or 0 when it has not been pulled since the block was spent. */
    private var unpluggedAt: Long = 0L

    /** What to do about a block for [device] at [now]. */
    fun check(device: String, now: Long): Verdict {
        val spent = spentOn ?: return Verdict.Send("no block has been sent on this port yet")
        if (spent != device) {
            return Verdict.Send("$device is a new insertion (the block went to $spent)")
        }
        if (unpluggedAt <= 0L) {
            return Verdict.Refuse("this insertion already sent car info and the phone answers once per insertion")
        }
        val waited = now - unpluggedAt
        return if (waited >= holdMillis) {
            Verdict.Send("${waited}ms out of the cable is past the phone's ${holdMillis}ms settle time")
        } else {
            Verdict.Wait(
                holdMillis - waited,
                "the cable was only out for ${waited}ms and the phone ignores a block sent that soon " +
                    "after a re-plug",
            )
        }
    }

    /** Records that [device]'s block went out, which also ends any re-plug hold. */
    fun spent(device: String) {
        spentOn = device
        unpluggedAt = 0L
    }

    /** Records that the cable came out, so the next insertion knows how long the phone has settled. */
    fun unplugged(now: Long) {
        if (spentOn != null) unpluggedAt = now
    }

    /** What the cable does on the next [check]. */
    sealed class Verdict {

        /** Why this is the verdict, in one clause the log can carry. */
        abstract val why: String

        /** Send a block now. */
        class Send(override val why: String) : Verdict()

        /** Wait [millis], then send: the phone needs its settling time after a re-plug. */
        class Wait(val millis: Long, override val why: String) : Verdict()

        /** Do not send: this insertion is already spent and the cable has not been out since. */
        class Refuse(override val why: String) : Verdict()
    }

    companion object {
        /** The phone's settling time after a re-plug; OpenHC measured "often ignored" below this. */
        const val DEFAULT_HOLD_MILLIS = 5_000L

        /** The message the driver reads when this insertion is already spent. */
        const val REFUSE_HINT = "unplug the cable, wait a moment and plug it back in"
    }
}
