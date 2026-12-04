package com.shilapi.xcertplay.ui

import com.shilapi.xcertplay.HiCarLogLevel

/**
 * What a page draws, and what pressing something there means.
 *
 * The three pages used to be methods on [com.shilapi.xcertplay.HiCarHostActivity], which meant a
 * page could read `status`, write `settingsOpen` and call `startReceiver` — the whole receiver was
 * one namespace. A screen now receives a state object and a set of callbacks, so:
 *
 * - a page cannot change anything the receiver owns without going through a named callback;
 * - every sentence a page shows is a plain `String` already resolved by the activity, which is why
 *   a screen file contains no branch on `HiCarStatus`;
 * - a page can be drawn by a test with literals, without an activity, a controller or a phone.
 *
 * The state is a snapshot, not a live object: the activity rebuilds it on each recomposition. Fields
 * are the values the page actually prints, never sources of truth — nothing here is persisted.
 */

/** The page a driver sees before connecting. */
data class SetupUiState(
    val status: String,
    val pin: String,
    val running: Boolean,
    /** Whether the wireless half is on air; the button's label and the QR code both depend on it. */
    val wirelessOn: Boolean,
    /** False until the advertised model is a whole eight-digit id, which is what Start needs. */
    val modelReady: Boolean,
    /** Platform names, e.g. `ACCESS_FINE_LOCATION`, of the grants this build cannot run without. */
    val missingPermissions: List<String> = emptyList(),
    val log: List<String> = emptyList(),
) {
    /** The code is offered only while the radio is actually on air, see `SetupScreen`. */
    val offersPairingCode: Boolean get() = running && wirelessOn
}

/**
 * The inputs of the QR code.
 *
 * Passed as data rather than read from preferences, so a code can never disagree with the address
 * printed next to it: both come from the same snapshot of the activity's fields.
 */
data class PairingUiState(
    val model: String,
    val bluetoothAddress: String,
    val pin: String,
    val deviceName: String,
)

/** The connected page. */
data class SessionUiState(
    val status: String,
    val microphoneEnabled: Boolean,
    val logVisible: Boolean,
    val log: List<String> = emptyList(),
    /** The decoder's own aspect ratio; the picture keeps it instead of being stretched. */
    val videoAspect: Float = 16f / 9f,
    /**
     * Whether the status pill, the settings/stop buttons and the control bar are drawn.
     *
     * Off by default: the picture fills the window, so the overlay always covers phone content.
     * The strip that calls it back is part of the touch mapping, not of this page, so hiding the
     * overlay here still leaves the driver a way in — see [HiCarOverlayEdge] in the host.
     */
    val controlsVisible: Boolean = true,
    /**
     * Whether the overlay was asked for in the settings, or is only showing because the driver
     * tapped the bottom edge. Only the temporary case gets the reminder line.
     */
    val controlsPinned: Boolean = true,
)

/** The connection block of the settings page: everything a phone keys its trust against. */
data class ConnectionUiState(
    val model: String,
    val bluetoothAddress: String,
    val identity: String,
    val bluetoothReading: Boolean = false,
    /** The last answer to "read the address off the car", in words; empty when there is none. */
    val bluetoothMessage: String = "",
    val wiredEnabled: Boolean = true,
    val cableAutoStart: Boolean = true,
    val redialEnabled: Boolean = true,
    val restoreWifiEnabled: Boolean = true,
    val adbBusy: Boolean = false,
    /** Already localised: `已授权` / `未授权` / `检测中` / … */
    val adbState: String = "",
    val adbMessage: String = "",
    /** The id this install would advertise if the test id were turned off. */
    val ownModel: String = "",
    val testModel: String = "",
)

/**
 * What the connection block can ask the receiver to do.
 *
 * Defaults are no-ops so a test can build only the callbacks it follows; the activity supplies all
 * of them.
 */
class ConnectionActions(
    val onModel: (String) -> Unit = {},
    val onToggleModel: () -> Unit = {},
    val onBluetoothAddress: (String) -> Unit = {},
    val onReadBluetooth: () -> Unit = {},
    val onDeriveIdentity: () -> Unit = {},
    val onResetPairing: () -> Unit = {},
    val onDiscoverable: () -> Unit = {},
    val onRotateIdentity: () -> Unit = {},
    val onWired: (Boolean) -> Unit = {},
    val onCableAutoStart: (Boolean) -> Unit = {},
    val onRedial: (Boolean) -> Unit = {},
    val onRestoreWifi: (Boolean) -> Unit = {},
    val onAccessibilitySettings: () -> Unit = {},
    val onWifiSettings: () -> Unit = {},
    val onRequestAdb: () -> Unit = {},
    val onRefreshAdb: () -> Unit = {},
)

/** The probes and the log, which is what a driver is asked for when a connection fails. */
data class DiagnosticsUiState(
    /** How much is recorded, including not at all; see `HiCarLogPolicy`. */
    val logLevel: HiCarLogLevel = HiCarLogLevel.NORMAL,
    val probing: Boolean = false,
    val exporting: Boolean = false,
    /** Share is offered only once there is a file; a permanently grey button reads as broken. */
    val canShare: Boolean = false,
    val exportNotice: String = "",
    /** Whether the microphone probe is recording right now. */
    val micTesting: Boolean = false,
    /** The probe's one-line verdict, empty until it has run. */
    val micNotice: String = "",
    /** What the running session's microphone is doing; empty when there is no session. */
    val micStatus: String = "",
    val log: List<String> = emptyList(),
)

class DiagnosticsActions(
    val onLogLevel: (HiCarLogLevel) -> Unit = {},
    val onCryptoSelfTest: () -> Unit = {},
    val onDeviceAudit: () -> Unit = {},
    val onRootProbe: () -> Unit = {},
    val onMicProbe: () -> Unit = {},
    val onExport: () -> Unit = {},
    val onShare: () -> Unit = {},
    val onSniff: () -> Unit = {},
    val onClearLog: () -> Unit = {},
)

/**
 * How much of the log each surface shows.
 *
 * Named here rather than inside the activity because the page that draws the tail is the one that
 * decides how much of it fits; the full attempt is what `导出日志` writes.
 */
internal object UiLogTail {
    const val SETUP = 12
    const val SESSION = 6
    const val SETTINGS = 40
}
