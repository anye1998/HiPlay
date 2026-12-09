package com.shilapi.xcertplay.hicar

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID

/**
 * Dials the RFCOMM channel the phone opened for authentication.
 *
 * This is the second half of the reverse direction. The car dialling `0xFE35` only gets a control
 * channel: on it the phone names a **new** channel for the authentication exchange (command 4 of the
 * socket layer, see [HiCarChannelNegotiator]), and that channel belongs to the phone — the car is
 * the client there, so it has to dial it.
 *
 * Two ways in, in this order, exactly like GGBondLab/OpenHC's `RfcommClient`:
 *
 * 1. by channel number, through the hidden `createInsecureRfcommSocket(int)` — the number came from
 *    the phone itself, so nothing is guessed;
 * 2. by service record, using the UUID the answer carried. Phones register the sub-channel under
 *    `0xFE36`, so this is the fallback when the hidden method is missing (it is not public API).
 *
 * Both are insecure: HiCar never bonds, so the secure call would fail with "device not paired"
 * before the phone is reached.
 */
internal object HiCarRfcommChannel {

    /**
     * Connects to [channel] on [device] and returns the open socket.
     *
     * [uuid] is the 16-byte service UUID from the phone's answer, or null when it sent none; the
     * business service is used then, which is what a phone registers the sub-channel under.
     */
    @SuppressLint("MissingPermission")
    fun dial(
        device: BluetoothDevice,
        channel: Int,
        uuid: ByteArray?,
        onLog: (String) -> Unit,
    ): BluetoothSocket {
        if (channel !in 1..30) throw IOException("phone named RFCOMM channel $channel, outside 1..30")
        val service = uuid?.let(::uuidOf) ?: HiCarCodes.SERVICE_BUSINESS
        // A running inquiry slows every connect attempt down; it is also what a head unit does all
        // day, so this is not cosmetic. `cancelDiscovery` lives on the adapter, not on the device —
        // asking the device throws NoSuchMethodException, which is how the first version of this
        // line managed to do nothing at all. Failure to cancel is not a reason to stop.
        runCatching { android.bluetooth.BluetoothAdapter.getDefaultAdapter()?.cancelDiscovery() }
        val direct = byChannel(device, channel)
        if (direct != null) {
            try {
                direct.connect()
                // "Connected", not "accepted": the socket came up, which says the phone has a
                // listener at that number — not that it will serve HiChain on it. The next log line
                // is what settles that.
                onLog("redial: auth channel $channel connected by number")
                return direct
            } catch (failure: IOException) {
                onLog(
                    "redial: auth channel $channel did not answer by number " +
                        "(${failure.javaClass.simpleName}); trying its service record",
                )
                runCatching { direct.close() }
            } catch (failure: RuntimeException) {
                // A vendor build can throw SecurityException or an IllegalStateException from a
                // closed adapter. Leaving it uncaught would leak this socket and kill the thread
                // that was about to serve it.
                onLog(
                    "redial: auth channel $channel could not be dialled by number " +
                        "(${failure.javaClass.simpleName}: ${failure.message}); trying its service record",
                )
                runCatching { direct.close() }
            }
        }
        val secureless = device.createInsecureRfcommSocketToServiceRecord(service)
        try {
            secureless.connect()
        } catch (failure: IOException) {
            runCatching { secureless.close() }
            throw failure
        } catch (failure: RuntimeException) {
            runCatching { secureless.close() }
            throw java.io.IOException("${failure.javaClass.simpleName}: ${failure.message}", failure)
        }
        onLog("redial: auth channel connected by service record ${service.toString().take(8)}")
        return secureless
    }

    /** The hidden factory, or null when this build does not expose it. */
    private fun byChannel(device: BluetoothDevice, channel: Int): BluetoothSocket? = runCatching {
        val method = device.javaClass.getMethod("createInsecureRfcommSocket", Int::class.javaPrimitiveType)
        method.invoke(device, channel) as? BluetoothSocket
    }.getOrNull()

    /** A 16-byte big-endian UUID from the phone's answer, as the socket API wants it. */
    internal fun uuidOf(bytes: ByteArray): UUID? {
        if (bytes.size != 16) return null
        val buffer = ByteBuffer.wrap(bytes)
        return UUID(buffer.long, buffer.long)
    }
}
