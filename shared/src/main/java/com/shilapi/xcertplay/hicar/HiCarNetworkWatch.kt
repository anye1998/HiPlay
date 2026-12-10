package com.shilapi.xcertplay.hicar

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build

/**
 * Records the moments the car's own network changes.
 *
 * On 2026-12-10 22:02 a cable session ended on its own and the first question afterwards was "was
 * the phone's hotspot just connected?". Neither the log nor the app could answer: nothing here
 * watched `ConnectivityManager`, so a default-network switch was invisible. That is the same shape
 * as every other bug this project has fixed — an event that leaves no trace cannot be ruled out,
 * and an event that cannot be ruled out gets blamed.
 *
 * It changes no behaviour: the tunnel routes only `192.168.66.0/24` and does not care which network
 * the car prefers. This is here to make the next such question answerable in one line.
 */
internal class HiCarNetworkWatch(private val onLog: (String) -> Unit) {

    private var manager: ConnectivityManager? = null
    private var callback: ConnectivityManager.NetworkCallback? = null

    fun start(context: Context) {
        if (callback != null) return
        val cm = runCatching {
            context.applicationContext.getSystemService(ConnectivityManager::class.java)
        }.getOrNull() ?: run {
            onLog("net: no ConnectivityManager on this ROM; network changes stay invisible")
            return
        }
        val watch = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                onLog("net: the default network is now ${describe(cm, network)}")
            }

            override fun onLost(network: Network) {
                onLog("net: the default network went away (${describe(cm, network)})")
            }
        }
        val registered = runCatching { cm.registerDefaultNetworkCallback(watch) }.isSuccess
        if (!registered) {
            onLog("net: this ROM refused the default-network callback; network changes stay invisible")
            return
        }
        manager = cm
        callback = watch
        onLog("net: watching the default network; a Wi-Fi join or drop will show up here")
    }

    fun stop() {
        val cm = manager ?: return
        val watch = callback ?: return
        manager = null
        callback = null
        runCatching { cm.unregisterNetworkCallback(watch) }
    }

    private fun describe(cm: ConnectivityManager, network: Network): String {
        val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
            ?: return "a network this ROM will not describe"
        val names = ArrayList<String>(4)
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) names += "Wi-Fi"
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) names += "mobile data"
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) names += "ethernet"
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) names += "bluetooth"
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) names += "vpn"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            caps.hasTransport(NetworkCapabilities.TRANSPORT_USB)
        ) {
            names += "usb"
        }
        val transport = if (names.isEmpty()) "unknown transport" else names.joinToString("+")
        val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        // Neither state is a judgement about the network: a phone's hotspot is usually validated, a
        // car's own Wi-Fi Direct group is not, and both are normal here.
        return transport + if (validated) " (validated)" else " (not validated)"
    }
}
