package com.shilapi.xcertplay.hud

import android.content.Context
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** Independent reader: does not drain or stop the iPhone dead-reckoning source. */
object BydClusterSpeedReader {
    /**
     * One poll of the wheel-speed channel.
     *
     * [kmh] being null used to be the whole answer, and it is not a useful one: on a head unit the
     * three ways it goes null are "adb is not authorised", "adbd is not listening on 5555" and "adb
     * works, the service answered nothing" - and a driver looking at "等待轮速" cannot tell them
     * apart. The other two fields are carried out of the poll instead of being logged once at W and
     * forgotten.
     */
    internal data class Reading(
        val kmh: Int? = null,
        /** The adb handshake of this poll; null before the first attempt finished. */
        val bus: BydAdbAccess.State? = null,
        /**
         * Set when adb is irrelevant because a saved probe snapshot says this unit has no
         * wheel-speed field. Nothing used to be reported in that case at all.
         */
        val blocked: String? = null,
    )

    internal const val BLOCKED_BY_SNAPSHOT = "the saved probe has no wheel-speed field"

    /**
     * Once a second, the same cadence as the gain curve that consumes the reading and of the "how
     * fresh is a reading" check ([HiCarSpeedMonitor]'s 4 s window).
     *
     * It used to be every 250 ms. Each poll is an adb `OPEN shell:…` stream, and adbd forks a shell
     * process per stream: four forks a second for the whole session to feed a value that is
     * consumed once. A one-second poll is a quarter of the processes, and the reading is still at
     * most one tick old when the curve is applied.
     */
    internal const val POLL_MILLIS = 1_000L

    internal fun observe(context: Context, changed: (Reading) -> Unit): () -> Unit {
        val app = context.applicationContext
        val shell = BydAdbShell("DiPlay-Cluster-Speed")
        val executor = Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "diplay-cluster-speed").apply { isDaemon = true }
        }
        val poll = executor.scheduleWithFixedDelay({
            val started = SystemClock.elapsedRealtime()
            var blocked: String? = null
            val speed = runCatching {
                blocked = reasonWhenProbeBlocks(
                    legacy = BydVehicleOptions.legacyVehicleProbe(app),
                    store = BydVehicleFieldStore.load(app),
                )
                if (blocked != null) {
                    null
                } else {
                    BydWheelSpeed.metersPerSecond(shell.run(app, BydWheelSpeed.speedCommand(app)))
                }
            }.getOrNull()
            changed(
                Reading(
                    kmh = if (SystemClock.elapsedRealtime() - started <= 2_000) kmh(speed) else null,
                    bus = shell.lastAccess?.let { BydAdbAccess.state(it) },
                    blocked = blocked,
                ),
            )
        }, 0, POLL_MILLIS, TimeUnit.MILLISECONDS)
        return {
            poll.cancel(false)
            executor.execute { shell.close() }
            executor.shutdown()
        }
    }

    /**
     * Why a saved probe snapshot silently disables this reader, or null when it does not.
     *
     * `BydVehicleOptions` answers "is the saved address map in charge", and this is the one case
     * where the map exists but carries no wheel-speed entry: the reader then has no command to run.
     * Before this it returned null without a log line, an error or any other trace, so the settings
     * page could only ever say "等待轮速".
     *
     * A missing snapshot is *not* a blocker: `BydWheelSpeed.speedCommand` falls back to the default
     * address in that case, so there is still a command worth running. The old condition treated the
     * two the same and threw away a readable speed.
     */
    internal fun reasonWhenProbeBlocks(legacy: Boolean, store: BydVehicleCapabilities?): String? =
        if (legacy && store != null && !store.supports(BydVehicleField.SPEED)) BLOCKED_BY_SNAPSHOT else null

    internal fun kmh(metersPerSecond: Double?): Int? = metersPerSecond
        ?.takeIf { it.isFinite() && it >= 0 && it * 3.6 <= 300 }
        ?.let { (it * 3.6).roundToInt() }
}
