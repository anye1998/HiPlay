package com.shilapi.xcertplay.hicar

import android.content.Context

/**
 * When this side may dial the phone instead of waiting to be dialled.
 *
 * HiCar normally has the phone dial the car: the advertisement says which car is present and the
 * phone opens the two RFCOMM channels. That leaves one failure with no local answer — the phone
 * decides the car is already "known", shows nothing, and never dials, while the car waits forever
 * with its listeners open.
 *
 * The way out is the reverse direction, which the protocol also allows: when the phone's classic
 * Bluetooth link comes up (the phone is in the car, connected for calls or media), the car dials the
 * phone's 0xFE35 service. GGBondLab/OpenHC does exactly this and it is what makes a session start
 * without anyone pressing anything.
 *
 * The rules below are deliberately conservative, because a wrong dial is noisy: it starts a
 * connection attempt the driver did not ask for, on a radio that may be busy with a call.
 */
internal object HiCarReconnectTrigger {

    /**
     * How long after a failed attempt this side stays quiet.
     *
     * Short enough that walking back to the car with the phone in a pocket still connects, long
     * enough that a phone bouncing its Bluetooth link cannot turn into a dial loop.
     */
    const val COOLDOWN_MILLIS = 20_000L

    /**
     * What makes this side think the phone is in the car right now.
     *
     * The distinction matters because the first version only had [LINK_UP], and that broadcast does
     * not fire when the phone's link came up before the app started — the ordinary case on a head
     * unit. On 2026-12-09 the receiver logged `redial: no phone is connected on the hands-free,
     * media or LE profile yet` three times while the phone sat in the car and a session later
     * proved it was reachable; asking the system for connected profiles is not a reliable answer
     * either, because a phone that is merely switched on and bonded shows up on none of them.
     *
     * So the triggers are, in the order they tend to happen:
     */
    enum class Trigger {
        /** `ACTION_ACL_CONNECTED`: the phone's classic link just came up. */
        LINK_UP,

        /** `ACTION_ACL_DISCONNECTED`: nothing to dial, and nothing to say about it. */
        LINK_GONE,

        /** The receiver just started, and this car has dialled this phone before. */
        STARTUP,

        /**
         * The phone is advertising the HiCar service itself.
         *
         * It means the phone's HiCar service is up, which is the moment a reverse dial has the best
         * chance — and on 2026-12-09 it was the only evidence there was. It is **not** proof the
         * phone is waiting for a car: on 2026-12-10 the connected phone kept advertising inside the
         * same self-scan window. The dial this allows is still checked against `busy`.
         */
        ADVERTISING,
    }

    data class Verdict(val dial: Boolean, val reason: String)

    /**
     * @param trigger what this side noticed
     * @param address the phone's Bluetooth address, already normalised to upper case
     * @param known addresses this receiver has completed a session with
     * @param running whether the receiver is accepting connections at all
     * @param enabled the driver's switch
     * @param lastAttemptMillis when this side last dialled, monotonic; 0 for never
     * @param busy whether an authenticated session is already carrying
     */
    fun decide(
        trigger: Trigger,
        address: String,
        known: Set<String>,
        running: Boolean,
        enabled: Boolean,
        lastAttemptMillis: Long,
        nowMillis: Long,
        busy: Boolean = false,
    ): Verdict {
        if (trigger == Trigger.LINK_GONE) return Verdict(false, "the phone's Bluetooth link went away")
        if (!running) return Verdict(false, "the receiver is not started")
        // A dial while a session carries would put a second control channel on the same round, so
        // this is refused with its own reason rather than folded into "not started" — that would be
        // a false explanation in the one line somebody reads to find out why nothing happened.
        if (busy) return Verdict(false, "a session is already carrying")
        if (!enabled) return Verdict(false, "automatic redial is switched off")
        if (address.isBlank()) return Verdict(false, "the phone has no readable address")
        if (address.uppercase() !in known) {
            // Never dialled before: this side has nothing to authenticate against, and the first
            // connection has to come from the phone so the PIN can be typed.
            return Verdict(false, "first connection with this phone: it has to dial once")
        }
        if (lastAttemptMillis != 0L && nowMillis - lastAttemptMillis in 0 until COOLDOWN_MILLIS) {
            return Verdict(false, "redialled ${(nowMillis - lastAttemptMillis) / 1000}s ago")
        }
        return Verdict(true, why(trigger))
    }

    private fun why(trigger: Trigger): String = when (trigger) {
        Trigger.LINK_UP -> "the phone's Bluetooth link is up and this car knows it"
        Trigger.STARTUP -> "this car has finished a session with it before"
        Trigger.ADVERTISING -> "its HiCar service is up and advertising"
        Trigger.LINK_GONE -> "the phone's Bluetooth link went away"
    }
}

/** Which phones this receiver may dial without asking. */
object HiCarPhoneRegistry {
    private const val PREFERENCES = "hicar-phones"

    /** Older builds kept a StringSet here; still read so an update does not forget the phones. */
    private const val KEY_ADDRESSES = "addresses"

    /**
     * Comma separated, oldest first — the newest phone is last.
     *
     * This exists because a `StringSet` has no order, and the eviction below drops the oldest. With
     * the set there was no "oldest": `removeAt(0)` took an arbitrary phone, so the one just used
     * could be the one forgotten. Four entries makes it rare and silent, which is the worst pair.
     */
    private const val KEY_ORDER = "addresses_in_order"
    private const val KEY_LATEST = "latest"

    /** At most this many; a car that has been paired with a fleet does not need more. */
    private const val MAX_PHONES = 4

    fun known(context: Context): Set<String> = ordered(context).map { it.uppercase() }.toSet()

    /**
     * The phone this car talked to most recently, or null.
     *
     * It is the one address worth dialling blind: a driver who has just got in is in the car with
     * that phone, and dialling it is what 2026-12-09 showed was missing while the phone waited for
     * a tap.
     */
    fun latest(context: Context): String? =
        preferences(context).getString(KEY_LATEST, null)?.takeIf { it.count { c -> c == ':' } == 5 }

    /**
     * Remembers a phone that completed a session.
     *
     * Only a completed authentication is worth remembering: an address seen on a failed attempt may
     * belong to a phone that never got through, and dialling it later would be a call into nothing.
     */
    fun remember(context: Context, address: String) {
        val normalised = address.trim().uppercase()
        if (normalised.count { it == ':' } != 5) return
        val current = ordered(context).toMutableList()
        // Move it to the end so the phone dropped by the limit is the one not used for longest.
        current.remove(normalised)
        current.add(normalised)
        while (current.size > MAX_PHONES) current.removeAt(0)
        preferences(context).edit()
            .putString(KEY_ORDER, current.joinToString(","))
            .putString(KEY_LATEST, normalised)
            .apply()
    }

    fun forget(context: Context) {
        preferences(context).edit()
            .remove(KEY_ADDRESSES)
            .remove(KEY_ORDER)
            .remove(KEY_LATEST)
            .apply()
    }

    /** Oldest first. Falls back to the unordered set a pre-[KEY_ORDER] build left behind. */
    private fun ordered(context: Context): List<String> {
        preferences(context).getString(KEY_ORDER, null)?.let { raw ->
            return raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        }
        return preferences(context).getStringSet(KEY_ADDRESSES, emptySet()).orEmpty()
            .filter { it.isNotBlank() }
    }

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
}

/**
 * Which phones are connected to this head unit *right now*.
 *
 * [HiCarAutoReconnect] is driven by `ACTION_ACL_CONNECTED`, and that broadcast never arrives for a
 * link that came up before the receiver started — which on a head unit is the normal case: the
 * driver gets in, the phone connects for calls, and only then does the app start. On 2026-12-08 the
 * log showed exactly that: `redial: watching for the phone's Bluetooth link`, then no event at all,
 * and the session only began after a tap on the phone.
 *
 * The public way to ask is a profile proxy — `connectedDevices` on the hands-free and media profiles,
 * plus GATT for a phone connected only over LE — but what it answers is narrower than "the phone is
 * in the car". A phone that is merely switched on and bonded, with no call and no music playing,
 * appears on none of the three; on 2026-12-09 all three attempts came back empty while the phone
 * dialled in seconds later. So an empty answer here means "no such profile is up", never "no phone
 * is here", and the callers must have a second source ([HiCarPhoneRegistry.latest]).
 */
internal object HiCarConnectedPhones {

    fun addresses(context: Context, timeoutMillis: Long = 1_500L): Set<String> {
        val app = context.applicationContext
        val found = LinkedHashSet<String>()
        found.addAll(profileAddresses(app, android.bluetooth.BluetoothProfile.HEADSET, timeoutMillis))
        found.addAll(profileAddresses(app, android.bluetooth.BluetoothProfile.A2DP, timeoutMillis))
        found.addAll(gattAddresses(app))
        return found.map { it.uppercase() }.toSet()
    }

    /** The caller is the receiver, which has already asked for the nearby-devices permission. */
    @android.annotation.SuppressLint("MissingPermission")
    private fun profileAddresses(context: Context, profile: Int, timeoutMillis: Long): List<String> {
        val adapter = runCatching {
            context.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
        }.getOrNull() ?: return emptyList()
        val connected = java.util.concurrent.CountDownLatch(1)
        val proxy = java.util.concurrent.atomic.AtomicReference<android.bluetooth.BluetoothProfile?>(null)
        val listener = object : android.bluetooth.BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profileId: Int, service: android.bluetooth.BluetoothProfile) {
                proxy.set(service)
                connected.countDown()
            }

            override fun onServiceDisconnected(profileId: Int) {
                connected.countDown()
            }
        }
        return try {
            if (!runCatching { adapter.getProfileProxy(context, listener, profile) }.getOrDefault(false)) {
                return emptyList()
            }
            if (!connected.await(timeoutMillis, java.util.concurrent.TimeUnit.MILLISECONDS)) return emptyList()
            val service = proxy.get() ?: return emptyList()
            runCatching { service.connectedDevices }.getOrNull().orEmpty().mapNotNull { device ->
                runCatching { device.address }.getOrNull()
            }
        } catch (failure: InterruptedException) {
            Thread.currentThread().interrupt()
            emptyList()
        } finally {
            proxy.get()?.let { service -> runCatching { adapter.closeProfileProxy(profile, service) } }
        }
    }

    /** Devices with a live LE link: a phone connected only over BLE never shows on the two profiles. */
    @android.annotation.SuppressLint("MissingPermission")
    private fun gattAddresses(context: Context): List<String> = runCatching {
        context.getSystemService(android.bluetooth.BluetoothManager::class.java)
            ?.getConnectedDevices(android.bluetooth.BluetoothProfile.GATT)
            .orEmpty()
            .mapNotNull { runCatching { it.address }.getOrNull() }
    }.getOrElse { emptyList() }
}

/** Whether the driver wants this side to dial a known phone when it appears. */
object HiCarReconnectSettings {
    private const val PREFERENCES = "hicar-reconnect"
    private const val KEY_ENABLED = "redial_on_bluetooth"

    /**
     * On by default.
     *
     * The failure it prevents is the one that looks like the app is broken: the phone is in the car,
     * Bluetooth is connected, and the receiver just sits there. The dial only happens for a phone
     * that has completed a session before.
     */
    fun enabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
    }
}
