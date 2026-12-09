package com.shilapi.xcertplay.hicar

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock
import java.io.IOException

/**
 * Dials a phone that is already in the car.
 *
 * `ACTION_ACL_CONNECTED` is the moment the phone's classic Bluetooth link comes up — which on a head
 * unit means the phone is connected for calls and media, well before anyone thinks about HiCar.
 * That is exactly when the reverse direction of the protocol is worth using: the car dials the
 * phone's `0xFE35` service instead of waiting to be dialled. GGBondLab/OpenHC does this and it is
 * what makes a session start with nobody touching the screen.
 *
 * The dial only happens for a phone this receiver has completed a session with
 * ([HiCarPhoneRegistry]); the first connection must still come from the phone, because that is when
 * the driver types the PIN.
 *
 * `ACL_CONNECTED` is a protected broadcast: it cannot be declared in the manifest, so this only
 * works while the receiver is running — which is the only time it matters.
 */
internal class HiCarAutoReconnect(
    context: Context,
    private val onLog: (String) -> Unit,
    /** Whether the receiver is accepting connections at all. */
    private val running: () -> Boolean,
    /**
     * Hands a connected socket to the session that would have served an incoming one.
     *
     * False means the round ended in between; the socket is closed here so a half-call does not keep
     * a Bluetooth link busy.
     */
    private val onSocket: (BluetoothSocket) -> Boolean,
) : AutoCloseable {

    private val appContext = context.applicationContext

    /** Monotonic, so a wall-clock change cannot make the cooldown negative or infinite. */
    @Volatile private var lastAttemptMillis = 0L
    @Volatile private var closed = false
    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action != BluetoothDevice.ACTION_ACL_CONNECTED && action != BluetoothDevice.ACTION_ACL_DISCONNECTED) {
                return
            }
            @Suppress("DEPRECATION")
            val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE) as? BluetoothDevice ?: return
            val address = runCatching { device.address }.getOrNull()?.uppercase() ?: return
            val appeared = action == BluetoothDevice.ACTION_ACL_CONNECTED
            attempt(
                device = device,
                address = address,
                trigger = if (appeared) HiCarReconnectTrigger.Trigger.LINK_UP else HiCarReconnectTrigger.Trigger.LINK_GONE,
                known = HiCarPhoneRegistry.known(appContext),
                quiet = !appeared,
            )
        }
    }

    /**
     * Dials a known phone that is **already** in the car when this run starts.
     *
     * `ACTION_ACL_CONNECTED` is the only trigger the receiver had, and it never fires for a phone
     * whose link was up before the app started — the ordinary case: the phone connects for calls as
     * the driver gets in, and Start is pressed afterwards. On 2026-12-08 the log showed the receiver
     * watching for a broadcast that had already happened, the phone waiting for a tap, and the
     * session only starting after it. This is the missing half of the same idea: ask the system which
     * phones are connected now, and dial the ones this car already knows.
     *
     * Asking is not enough on its own. On 2026-12-09 the answer was "nothing connected" on all three
     * attempts — including the one where the phone dialled in seconds later — because a phone that is
     * simply switched on and bonded is on no profile at all. So when the profiles have nothing, the
     * phone this car last finished a session with is dialled blind: it is the phone the driver just
     * got out of, and a refused connect costs nothing but a log line.
     *
     * Runs off the caller's thread: a profile proxy is asynchronous and must not block a start.
     */
    fun dialKnownNow() {
        if (closed || !running()) return
        val known = HiCarPhoneRegistry.known(appContext)
        if (known.isEmpty()) {
            onLog("redial: no phone has finished a session with this car yet, so there is none to dial")
            return
        }
        if (!HiCarReconnectSettings.enabled(appContext)) {
            onLog("redial: ${known.size} known phone(s), but dialling them is switched off")
            return
        }
        onLog("redial: this car may dial ${known.joinToString(", ")}")
        Thread({
            val connected = runCatching { HiCarConnectedPhones.addresses(appContext) }
                .getOrDefault(emptySet())
                .filter { it.uppercase() in known }
            if (connected.isNotEmpty()) {
                val adapter = adapter() ?: return@Thread
                for (address in connected) {
                    if (closed || !running()) return@Thread
                    val device = runCatching { adapter.getRemoteDevice(address) }.getOrNull() ?: continue
                    attempt(
                        device = device,
                        address = address,
                        trigger = HiCarReconnectTrigger.Trigger.STARTUP,
                        known = known,
                        quiet = false,
                    )
                }
                return@Thread
            }
            val latest = HiCarPhoneRegistry.latest(appContext) ?: run {
                onLog(
                    "redial: no phone is connected on the hands-free, media or LE profile yet, and " +
                        "this car has not recorded which phone it talked to last; the phone has to dial",
                )
                return@Thread
            }
            onLog(
                "redial: no phone shows as connected (that is normal — a bonded phone on no profile " +
                    "looks the same), so the last known one is tried blind",
            )
            val adapter = adapter() ?: return@Thread
            val device = runCatching { adapter.getRemoteDevice(latest) }.getOrNull() ?: return@Thread
            attempt(
                device = device,
                address = latest,
                trigger = HiCarReconnectTrigger.Trigger.STARTUP,
                known = known,
                quiet = false,
            )
        }, "hicar-redial-start").apply { isDaemon = true }.start()
    }

    /**
     * Dials a known phone that is advertising HiCar at this moment.
     *
     * Only the phone advertises the service while its HiCar app is looking for a car, so this is the
     * one signal that answers "the driver wants to connect now". It is also the case with no other
     * answer: on 2026-12-09 the phone advertised 41 times in 20 s and still put nothing on screen,
     * because what it shows is its own decision, not ours.
     *
     * Called from a BLE scan callback, so everything but the cheapest check happens off that thread:
     * the registry and the switch are preference reads, and the dial blocks.
     */
    fun dialAdvertising(address: String) {
        if (closed || !running()) return
        val normalised = address.trim().uppercase()
        Thread({
            val known = HiCarPhoneRegistry.known(appContext)
            if (normalised !in known) {
                onLog("redial: $normalised is advertising HiCar but this car has never finished a session with it")
                return@Thread
            }
            val adapter = adapter() ?: return@Thread
            val device = runCatching { adapter.getRemoteDevice(normalised) }.getOrNull() ?: return@Thread
            attempt(
                device = device,
                address = normalised,
                trigger = HiCarReconnectTrigger.Trigger.ADVERTISING,
                known = known,
                quiet = false,
            )
        }, "hicar-redial-advert").apply { isDaemon = true }.start()
    }

    private fun adapter() = runCatching {
        appContext.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
    }.getOrNull()

    /**
     * Applies [HiCarReconnectTrigger]'s rules and dials when they allow it.
     *
     * @param quiet true for an event that explains itself (a disconnect) — only a refusal worth
     *   reading is logged, so a phone bouncing its link does not fill the report.
     */
    private fun attempt(
        device: BluetoothDevice,
        address: String,
        trigger: HiCarReconnectTrigger.Trigger,
        known: Set<String>,
        quiet: Boolean,
    ) {
        val verdict = HiCarReconnectTrigger.decide(
            trigger = trigger,
            address = address,
            known = known,
            running = running(),
            enabled = HiCarReconnectSettings.enabled(appContext),
            lastAttemptMillis = lastAttemptMillis,
            nowMillis = SystemClock.elapsedRealtime(),
        )
        if (!verdict.dial) {
            if (!quiet) onLog("redial: $address is not dialled (${verdict.reason})")
            return
        }
        lastAttemptMillis = SystemClock.elapsedRealtime()
        onLog("redial: dialling $address on 0xFE35 — ${verdict.reason}")
        Thread({ dial(device, address) }, "hicar-redial").apply { isDaemon = true }.start()
    }

    fun start() {
        if (registered || closed) return
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        // Explicitly not exported: this is our own receiver, and on Android 13+ an implicit one
        // would be refused at registration.
        val ok = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                appContext.registerReceiver(receiver, filter)
            }
        }.isSuccess
        registered = ok
        onLog(
            if (ok) "redial: watching for the phone's Bluetooth link"
            else "redial: this build cannot watch Bluetooth links; the phone has to dial",
        )
    }

    override fun close() {
        if (closed) return
        closed = true
        if (registered) {
            runCatching { appContext.unregisterReceiver(receiver) }
            registered = false
        }
    }

    /**
     * Builds and connects the socket, then hands it over.
     *
     * `createInsecureRfcommSocketToServiceRecord` rather than the bonded variant: HiCar does not
     * bond, and the secure call would fail with "device not paired" before the phone is ever reached.
     * A refused connect is logged with the exception class — "connection refused" and "service not
     * found" look identical on the car otherwise, and they mean different things (the phone is not
     * in HiCar mode vs this side asked for the wrong service).
     */
    @SuppressLint("MissingPermission")
    private fun dial(device: BluetoothDevice, address: String) {
        // Two tries: the first one often arrives while the phone's HiCar service is still waking up,
        // and a refused connect then looks exactly like a phone that is not in HiCar mode at all.
        for (attempt in 1..DIAL_ATTEMPTS) {
            var socket: BluetoothSocket? = null
            try {
                socket = device.createInsecureRfcommSocketToServiceRecord(HiCarCodes.SERVICE_CONTROL)
                socket.connect()
            } catch (failure: IOException) {
                onLog(
                    "redial: $address did not answer" +
                        (if (attempt < DIAL_ATTEMPTS) " (attempt $attempt/$DIAL_ATTEMPTS)" else "") +
                        " (${failure.javaClass.simpleName}: ${failure.message})",
                )
                runCatching { socket?.close() }
                if (attempt < DIAL_ATTEMPTS) Thread.sleep(DIAL_RETRY_MILLIS)
                continue
            } catch (failure: SecurityException) {
                onLog("redial: needs the nearby-devices permission")
                runCatching { socket?.close() }
                return
            }
            val handed = socket?.let { onSocket(it) } == true
            if (!handed) {
                runCatching { socket?.close() }
                onLog("redial: $address answered after the round ended; closed it")
                return
            }
            onLog("redial: $address connected on the control channel; the phone should dial the business one next")
            return
        }
    }

    private companion object {
        /** A phone whose HiCar service is still waking up refuses the first dial; one retry covers it. */
        const val DIAL_ATTEMPTS = 2
        const val DIAL_RETRY_MILLIS = 2_000L
    }
}
