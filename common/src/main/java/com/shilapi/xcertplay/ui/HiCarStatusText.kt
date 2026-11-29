package com.shilapi.xcertplay.ui

import android.content.Context
import com.shilapi.xcertplay.hicar.HiCarStatus
import com.shilapi.xcertplay.host.R

/**
 * The one sentence a driver reads about the receiver's state.
 *
 * It lives here rather than on the activity so the same sentence is used by the two pages that show
 * it *and* by the exported report, and so a test can ask for it without a receiver, a controller or
 * a phone. [status] carries the values the sentence interpolates — the SSID a phone should join, the
 * address it dials — because a status the driver cannot act on is not worth showing.
 */
fun statusText(context: Context, status: HiCarStatus): String = when (status) {
    is HiCarStatus.Idle -> context.getString(R.string.status_idle)
    is HiCarStatus.PreparingNetwork -> context.getString(R.string.status_preparing)
    is HiCarStatus.NetworkReady ->
        context.getString(R.string.status_network_ready, status.ssid, status.address, status.backend)
    is HiCarStatus.Advertising -> context.getString(R.string.status_advertising)
    is HiCarStatus.WaitingForPhone -> context.getString(R.string.status_waiting)
    is HiCarStatus.ChannelNegotiated -> context.getString(R.string.status_channel)
    is HiCarStatus.Authenticating -> context.getString(R.string.status_authenticating)
    is HiCarStatus.Authenticated -> context.getString(R.string.status_authenticated)
    is HiCarStatus.ControlChannelReady -> context.getString(R.string.status_control_ready)
    is HiCarStatus.Streaming -> context.getString(R.string.status_streaming)
    is HiCarStatus.Wired -> context.getString(R.string.status_wired, status.address)
    is HiCarStatus.Blocked -> context.getString(R.string.status_blocked, status.blocker.message)
    is HiCarStatus.Failed -> failureText(context, status.reason, missingPermissions = emptyList())
    is HiCarStatus.Stopped -> context.getString(R.string.status_stopped)
}

/**
 * A failure the driver can act on, not a protocol token.
 *
 * "hotspot" is nearly always the location grant: Wi-Fi Direct and LocalOnlyHotspot both refuse
 * without it, and the refusal only surfaces after the phone has finished HiChain — which reads
 * like an authentication fault even though the handshake succeeded. Naming the permission here is
 * the difference between a driver who fixes it in ten seconds and one who reports a protocol bug.
 *
 * [missingPermissions] are the platform names of the grants this build needs and does not have;
 * the caller passes the list it is about to ask for, so the sentence can name them.
 */
fun failureText(context: Context, reason: String, missingPermissions: List<String>): String = when {
    reason.startsWith("hotspot") && missingPermissions.isNotEmpty() ->
        context.getString(
            R.string.fail_no_permission,
            missingPermissions.joinToString { it.substringAfterLast('.') },
        )
    reason.startsWith("hotspot") -> context.getString(R.string.fail_no_hotspot, reason)
    else -> context.getString(R.string.fail_generic, reason)
}

/** [statusText] with the live permission list, which is what the setup page shows. */
fun statusText(context: Context, status: HiCarStatus, missingPermissions: List<String>): String = when (status) {
    is HiCarStatus.Failed -> failureText(context, status.reason, missingPermissions)
    else -> statusText(context, status)
}
