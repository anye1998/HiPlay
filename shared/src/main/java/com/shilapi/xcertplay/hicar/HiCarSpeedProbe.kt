package com.shilapi.xcertplay.hicar

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.shilapi.xcertplay.hud.BydAdbAccess
import com.shilapi.xcertplay.hud.BydClusterSpeedReader
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Reads both speed sources once, outside a session, for the settings page's "试读一次".
 *
 * The live reading only exists inside a session: [HiCarSpeedMonitor] is created with the audio path
 * because the gain it produces is written into that path. That is right for driving and useless for
 * checking, because a driver in a parked car - or anyone working out whether adb is granted properly -
 * had no way to ask "can this unit read the wheel speed at all".
 *
 * So this is a one-shot, read-only probe with no gain attached: it polls the car bus through the same
 * reader the monitor uses, subscribes to location for one fix, and reports what answered. It changes
 * no volume, writes no setting, and closes everything it opened - including on the timeout.
 */
object HiCarSpeedProbe {
    /** One probe's findings: every field is what actually happened, not what was configured. */
    data class Result(
        /** Wheel speed in km/h, or null when the bus produced nothing within the window. */
        val vehicleKmh: Int? = null,
        /** The adb handshake behind that read, or null when it was never attempted. */
        val bus: BydAdbAccess.State? = null,
        /** Set when a saved probe snapshot, not adb, is what stops the wheel-speed read. */
        val blocked: String? = null,
        /** How the location half went; [Location.STARTED] means the other two fields apply. */
        val location: Location = Location.NOT_STARTED,
        /** The first position-derived speed, or null when no fix arrived in the window. */
        val locationKmh: Double? = null,
        /** How long the probe listened, so "no fix" can be read against a real duration. */
        val millis: Long = 0,
    ) {
        /** Why location is silent, as a case the page can translate rather than an English string. */
        enum class Location { STARTED, NO_PERMISSION, NO_PROVIDER, NOT_STARTED }
    }

    /** Long enough for a cold GPS fix to arrive, short enough to press the button again. */
    const val WINDOW_MILLIS = 6_000L

    /** Starts a probe; close the handle or wait for the window, and [onResult] is called once. */
    fun run(context: Context, onResult: (Result) -> Unit): AutoCloseable {
        val app = context.applicationContext
        val handler = Handler(Looper.getMainLooper())
        val done = AtomicBoolean(false)
        val startedAt = SystemClock.elapsedRealtime()

        var vehicleKmh: Int? = null
        var bus: BydAdbAccess.State? = null
        var blocked: String? = null
        var locationKmh: Double? = null
        var location = Result.Location.NOT_STARTED

        var stopVehicle: (() -> Unit)? = null
        var locationSource: HiCarLocationSpeed? = null

        fun finish() {
            if (!done.compareAndSet(false, true)) return
            handler.removeCallbacksAndMessages(null)
            runCatching { stopVehicle?.invoke() }
            runCatching { locationSource?.close() }
            onResult(
                Result(
                    vehicleKmh = vehicleKmh,
                    bus = bus,
                    blocked = blocked,
                    location = location,
                    locationKmh = locationKmh,
                    millis = SystemClock.elapsedRealtime() - startedAt,
                ),
            )
        }

        // Both sources report through the main thread: a value arriving early enough ends the wait,
        // and the timeout ends it otherwise. One fixed window is what makes the two halves
        // comparable - "no fix in six seconds" is a finding, "no fix yet" is not.
        fun finishIfBothAnswered() {
            if (vehicleKmh != null && locationKmh != null) finish()
        }

        stopVehicle = BydClusterSpeedReader.observe(app) { reading ->
            handler.post {
                vehicleKmh = reading.kmh
                bus = reading.bus
                blocked = reading.blocked
                finishIfBothAnswered()
            }
        }
        val candidate = HiCarLocationSpeed(app) { kmh ->
            if (kmh != null) {
                locationKmh = kmh
                finishIfBothAnswered()
            }
        }
        location = when {
            !permitted(app) -> Result.Location.NO_PERMISSION
            candidate.start() -> Result.Location.STARTED
            else -> Result.Location.NO_PROVIDER
        }
        if (location == Result.Location.STARTED) {
            locationSource = candidate
        } else {
            candidate.close()
        }
        handler.postDelayed({ finish() }, WINDOW_MILLIS)

        return AutoCloseable { finish() }
    }

    private fun permitted(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
}
