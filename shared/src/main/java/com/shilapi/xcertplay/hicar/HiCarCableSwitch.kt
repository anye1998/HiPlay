package com.shilapi.xcertplay.hicar

/**
 * One look at the USB bus during the wait for the phone's NCM layout.
 *
 * The wait used to ask a single question — "is there an NCM device that was not there before?" — and
 * that question cannot tell a phone that is still switching from a phone that has already gone. On
 * 2026-12-10 22:02 the phone left its NCM layout by itself, the cable was never touched, and the
 * whole fifteen-second wait was spent looking for a device that had disappeared four seconds in.
 * Meanwhile the phone re-enumerated twice, and the car-info block that would have brought it back
 * sat in the queue behind the dead wait.
 *
 * Deliberately pure. The clock, the sleep and the open device live in `HiCarWiredLink`; this only
 * decides what one snapshot means, so the decision can be tested without a USB manager.
 */
internal object HiCarCableSwitch {

    /** One device, as the wait needs to see it. */
    data class Device(val name: String, val ncm: Boolean, val phone: Boolean)

    sealed interface Verdict {

        /** The phone is back in the NCM layout under this name. */
        data class Found(val name: String) : Verdict

        /**
         * The device the block went to is gone.
         *
         * [name] is what replaced it, when anything has — the caller sends the block to that one
         * instead of waiting out a timer that belongs to a device which no longer exists.
         */
        data class Moved(val name: String?) : Verdict

        /** Nothing has changed: the device is still there and still not in the NCM layout. */
        object Waiting : Verdict
    }

    /**
     * @param source the device the car-info block was just sent to
     * @param stale devices that were already in the NCM layout before that block went out, so the
     *   phone's new device cannot be confused with one of those
     * @param present every device on the bus now
     */
    fun look(source: String, stale: Set<String>, present: List<Device>): Verdict {
        // Both facts are required: a device this side cannot recognise as the phone is not the answer,
        // whatever layout it happens to be in.
        present.firstOrNull { it.phone && it.ncm && it.name !in stale }
            ?.let { return Verdict.Found(it.name) }
        // A source that is still on the bus is the one to wait for, even when another device has
        // appeared: two phones on one port must not make this side abandon the one it is talking to.
        if (present.any { it.name == source }) return Verdict.Waiting
        val replacement = present.firstOrNull { it.name !in stale && it.phone }
        return Verdict.Moved(replacement?.name)
    }
}
