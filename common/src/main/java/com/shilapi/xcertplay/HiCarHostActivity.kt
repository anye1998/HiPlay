package com.shilapi.xcertplay

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnLayout
import com.shilapi.xcertplay.adb.AdbKeys
import com.shilapi.xcertplay.adb.LocalAdb
import com.shilapi.xcertplay.hicar.HiCarAdvertisementProbe
import com.shilapi.xcertplay.hicar.HiCarAudioSettings
import com.shilapi.xcertplay.hicar.HiCarAudioSettingsStore
import com.shilapi.xcertplay.hicar.HiCarBluetoothAddress
import com.shilapi.xcertplay.hicar.HiCarController
import com.shilapi.xcertplay.hicar.HiCarDisplayGeometry
import com.shilapi.xcertplay.hicar.HiCarDisplaySettings
import com.shilapi.xcertplay.hicar.HiCarDisplaySize
import com.shilapi.xcertplay.hicar.HiCarKeySettings
import com.shilapi.xcertplay.hicar.HiCarMediaKeyForwarder
import com.shilapi.xcertplay.hicar.HiCarMediaKeySession
import com.shilapi.xcertplay.hicar.HiCarMicProbe
import com.shilapi.xcertplay.hicar.HiCarPermissions
import com.shilapi.xcertplay.hicar.HiCarReconnectSettings
import com.shilapi.xcertplay.hicar.HiCarRuntimeConfig
import com.shilapi.xcertplay.hicar.HiCarScreenSpec
import com.shilapi.xcertplay.hicar.HiCarSpeedStatus
import com.shilapi.xcertplay.hicar.HiCarSpeedVolumeSettings
import com.shilapi.xcertplay.hicar.HiCarStatus
import com.shilapi.xcertplay.hicar.HiCarTouchPoint
import com.shilapi.xcertplay.hicar.HiCarVideoSettings
import com.shilapi.xcertplay.hicar.HiCarVideoSettingsStore
import com.shilapi.xcertplay.hicar.HiCarVideoSink
import com.shilapi.xcertplay.hicar.HiCarWifiSettings
import com.shilapi.xcertplay.hicar.HiCarWindowMode
import com.shilapi.xcertplay.hicar.HiCarWiredSettings
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.hud.BydAdbAccess
import com.shilapi.xcertplay.ui.ConnectionActions
import com.shilapi.xcertplay.ui.ConnectionSection
import com.shilapi.xcertplay.ui.ConnectionUiState
import com.shilapi.xcertplay.ui.DiagnosticsActions
import com.shilapi.xcertplay.ui.DiagnosticsSection
import com.shilapi.xcertplay.ui.DiagnosticsUiState
import com.shilapi.xcertplay.ui.PairingUiState
import com.shilapi.xcertplay.ui.HiCarTheme
import com.shilapi.xcertplay.ui.SessionScreen
import com.shilapi.xcertplay.ui.SessionUiState
import com.shilapi.xcertplay.ui.SetupScreen
import com.shilapi.xcertplay.ui.SetupUiState
import com.shilapi.xcertplay.ui.statusText
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The HiCar receiver: the only screen this app has.
 *
 * Three surfaces, one activity:
 *
 * - the **setup page** — the connection code, Start, and the tail of the log, for the moments before
 *   a phone is present;
 * - the **session page** — the phone's picture, fitted rather than stretched, with Stop, the two
 *   navigation keys, the microphone and a settings entry that works *while* connected;
 * - the **settings page** — a full-screen overlay over whichever of the two is behind it, so opening
 *   it never tears the session down. Connection details, display mode, speed-linked music gain and
 *   the diagnostic probes live here.
 *
 * Everything is drawn by this activity rather than by a second one: a settings activity in front
 * would pause this one, and a paused surface is where a mirrored picture goes black.
 *
 * Copy is Simplified Chinese on purpose, and lives in `res/values/strings.xml` — the default locale,
 * so a unit that boots in English still shows the Chinese labels rather than blanks. Keeping it in
 * one file is what stops a sentence from drifting away from the behaviour it describes: the wired
 * setting said "never run on a car" for two days after the cable had started working.
 *
 * The log lines stay English: they are protocol evidence, quoted verbatim in
 * `docs/HICAR_MIGRATION.md`, and read by whoever parses the exported report.
 */
class HiCarHostActivity : ComponentActivity() {
    private var status by mutableStateOf<HiCarStatus>(HiCarStatus.Idle)
    private var model by mutableStateOf("")
    private var btAddress by mutableStateOf("")

    /**
     * The picture's real aspect ratio, used to lay out its window.
     *
     * Follows the decoder's output rather than the geometry offered to the phone: a handset may
     * ignore the offer, and a window at the wrong ratio both looks wrong and puts every touch off.
     */
    private var videoAspect by mutableStateOf(16f / 9f)
    private var pin by mutableStateOf("")
    private var running by mutableStateOf(false)
    private val log = mutableStateListOf<String>()
    private var controller: HiCarController? = null

    /**
     * Whether this window is on screen, tracked here because a receiver started from the button is
     * built *after* the last `onResume` — the controller has to be told the state it missed.
     */
    private var windowVisible = false

    /** A scan that only listens, used to read a real head unit's beacon. See [sniff]. */
    private var sniffer: HiCarAdvertisementProbe? = null

    /** The window the picture lands in; kept so a restart can attach it again without recomposition. */
    private var videoView: TextureView? = null
    private var videoTexture: SurfaceTexture? = null

    /**
     * The area the picture may fill, in window pixels, as actually laid out.
     *
     * Zero until the first layout. Measured rather than computed because on this head unit the
     * arithmetic and the screen disagree: with every system bar the app can hide hidden, the window
     * is still 90 px shorter than the panel, and asking the phone for the panel's height is what put
     * black bars down both sides of the picture (2026-12-04).
     */
    private var contentWidth = 0
    private var contentHeight = 0

    /** Set once the deferred start has run, so the layout and the grace timer cannot both start it. */
    private var sessionBegan = false

    /**
     * The bar insets of the last layout, in pixels, and whether they were ever readable.
     *
     * Cached from the layout, not read where they are used: the size is resolved on the controller's
     * thread when the phone asks (see [displayGeometry]), and touching a view from there is how a
     * diagnostic turns into a crash.
     */
    private var insetHorizontal = 0
    private var insetVertical = 0
    private var insetsKnown = false

    /** Where the last [contentArea] answer came from; only the diagnostic line reads it. */
    @Volatile private var contentSource = "panel"

    /** What [beginSession] decided, so a re-measurement can be reported as a change. */
    @Volatile private var decidedDisplay: HiCarDisplayGeometry? = null

    /** Whether the car's microphone is offered; off unless the driver turns it on. */
    private var microphoneEnabled by mutableStateOf(false)

    /** Whether the settings page is drawn over the receiver; the session keeps running either way. */
    private var settingsOpen by mutableStateOf(false)

    /** The window mode in force; loaded once and re-applied whenever the settings page changes it. */
    private var windowMode by mutableStateOf(HiCarWindowMode.FULLSCREEN)

    /** The speed-volume values the settings page edits; the controller gets them on every change. */
    private var speedSettings by mutableStateOf(HiCarSpeedVolumeSettings())

    /**
     * Which speed source is answering right now.
     *
     * The setting says what is allowed; this says what is actually being used, which is the question
     * a driver asks when the music does not get louder in a tunnel. Pushed from the monitor about
     * once a second and reset when the session ends.
     */
    private var speedStatus by mutableStateOf(HiCarSpeedStatus())

    /**
     * Whether this app may use the head unit's own adbd (`127.0.0.1:5555`).
     *
     * The car-bus speed source runs `service call` through that shell, so without this the feature
     * can only fall back to GPS. Null until the first check finishes, which is what makes the row
     * say "检测中" instead of guessing.
     */
    private var adbState by mutableStateOf<BydAdbAccess.State?>(null)

    /** True while the approval handshake is in flight; the dialog can take up to a minute. */
    private var adbBusy by mutableStateOf(false)

    /** The last result, in words, for the line under the button. */
    private var adbMessage by mutableStateOf("")

    /** Whether the app has ever been told the adbd status in this run, so it is logged once. */
    private var adbLogged by mutableStateOf(false)

    /**
     * The address read off the car, in words, under the address field.
     *
     * Kept apart from [adbMessage]: the same adb channel answers both, but a driver reading one row
     * must not see it overwritten by the other.
     */
    private var btReadMessage by mutableStateOf("")

    /** True while the address is being read over adb; the two commands take a moment. */
    private var btReading by mutableStateOf(false)

    /** Whether the log already says the cable found a session running, so six re-enumerations say it once. */
    private var cableNoted = false

    /** Sharpness and frame rate: answered once per connection, so they apply to the next one. */
    private var videoSettings by mutableStateOf(HiCarVideoSettings())

    /** Which head unit channel music and guidance go to. */
    private var audioSettings by mutableStateOf(HiCarAudioSettings())

    /** Whether the cable is driven: on by default, and it wins over Wi-Fi whenever it carries. */
    private var wiredEnabled by mutableStateOf(true)

    /** Whether an inserted cable may start the app by itself, without touching the screen. */
    private var cableAutoStart by mutableStateOf(true)

    /**
     * Whether the Wi-Fi half of the session is on.
     *
     * The setup page's button toggles only this. A cable session is started by the cable, so
     * "停止" must not mean "stop the projection that is currently on screen".
     */
    private var wirelessOn by mutableStateOf(true)

    /** Whether a known phone is dialled when its Bluetooth link comes up. */
    private var redialEnabled by mutableStateOf(true)

    /** Whether the head unit's own Wi-Fi is asked back after the receiver stops. */
    private var restoreWifiEnabled by mutableStateOf(true)

    /** The session overlay's log panel starts closed: the picture is the point of that screen. */
    private var sessionLogVisible by mutableStateOf(false)

    /**
     * The pane the settings page shows.
     *
     * Held here rather than in the page because the home page has a link straight into 诊断: the log
     * is read when a connection fails, and that is exactly when the driver is on the home page.
     */
    private var settingsSection by mutableStateOf(SettingsSection.DISPLAY)

    /** The driver's "always show the overlay" preference; see [HiCarOverlaySettings]. */
    private var overlayAlwaysShow by mutableStateOf(false)

    /** Whether the bottom strip may be borrowed from the phone to call a hidden overlay out. */
    private var overlayEdge by mutableStateOf(true)

    /** True while the hidden overlay is showing because the bottom edge was tapped. */
    private var overlayPeeked by mutableStateOf(false)

    /** True while the gesture that began on the call-out strip is still going. */
    private var edgeGesture = false

    /**
     * Steering-wheel and media buttons, forwarded to the phone.
     *
     * Two entries feed the same forwarder: this window's key events (the receiver is on screen) and a
     * media-button session (it is not). Both are needed — a driver who switches to the car's own
     * screen still expects the wheel to control the phone's music.
     */
    private val mediaKeys = HiCarMediaKeyForwarder()
    private var mediaKeySession: HiCarMediaKeySession? = null

    /** Whether the phone and the input socket are both ready for a key. */
    private var keysReady by mutableStateOf(false)

    /** Whether the speaker holds media focus, which is what makes the whole unit's buttons ours. */
    private var mediaFocus by mutableStateOf(false)

    /** Whether the driver wants the wheel handed to the phone at all. */
    private var mediaKeysEnabled by mutableStateOf(true)

    /**
     * How much is recorded, including nothing at all; [HiCarLogLevel.NORMAL] unless changed.
     *
     * Read on every line, so it is a field rather than a preference lookup: at the detailed level a
     * session can produce hundreds of lines a second, and the check must not cost a disk read.
     */
    private var logLevel by mutableStateOf(HiCarLogLevel.NORMAL)

    /** The last line written, so the same line twice in a row is not recorded twice. */
    private var lastLogged: String? = null

    /** Longer than [log]: the screen keeps a readable tail, the export keeps the whole attempt. */
    private val history = ArrayList<String>()
    private var droppedFromHistory = 0
    private var exporting by mutableStateOf(false)
    private var probing by mutableStateOf(false)
    private var micTesting by mutableStateOf(false)
    private var micNotice by mutableStateOf("")
    private var exportUri by mutableStateOf<Uri?>(null)
    private var exportNotice by mutableStateOf("")

    /** Whether the receiver that follows a permission prompt should offer Wi-Fi. */
    private var pendingWireless = true

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        val refused = granted.filterValues { !it }.keys
        if (refused.isEmpty()) {
            if (running) {
                // The receiver was already up (a cable session, typically) and the driver asked for
                // the wireless half: only that half changes.
                wirelessOn = true
                controller?.setWireless(true)
                appendLog("button: wireless on; the cable is not affected")
            } else {
                startReceiver(pendingWireless)
            }
        } else {
            // Name them: the access point needs Wi-Fi Direct, which fails without these, and a bare
            // "permissions were not granted" hides which step is about to fail.
            appendLog("Permissions refused: ${refused.joinToString()}")
            if (refused.any { it == Manifest.permission.ACCESS_FINE_LOCATION }) {
                appendLog(
                    "the access point and the self-scan both need Location; until it is granted every " +
                        "connection stops after authentication with no network to hand the phone",
                )
            }
        }
    }

    /** Recording is a separate grant, asked for only when the microphone is switched on. */
    private val recordPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            microphoneEnabled = true
            rememberMicrophone(true)
            appendLog("microphone: enabled; the phone can ask for the car's voice on the next connection")
        } else {
            appendLog("microphone: permission refused; the car stays without an uplink microphone")
        }
    }

    /**
     * The system's "allow other devices to find this device" prompt.
     *
     * Kept as a manual step, deliberately not part of Start. HiCar itself does not need it: the phone
     * dials the address it reads out of the advertisement, and never runs an inquiry (see 7.10 in
     * `docs/HICAR_MIGRATION.md`). It stays because a phone that already knows this device, and anyone
     * checking with a classic scanner, do work through inquiry — and because a system activity that
     * is missing or refuses the request used to take the whole receiver down with it.
     */
    private val discoverable = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val verdict = if (result.resultCode > 0) "granted for ${result.resultCode}s" else "declined"
        appendLog("Discoverable request $verdict; press Start to advertise")
    }

    /**
     * The system's "allow a VPN connection?" prompt, raised by the cable.
     *
     * The wired path moves the phone's IP packets through a TUN, and Android only hands one out after
     * the driver answers. The answer goes straight back to the cable, which continues with the port
     * that is already open — the phone has switched by then, so restarting would cost an insertion.
     */
    private val vpnConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        controller?.onVpnConsentResult(result.resultCode == android.app.Activity.RESULT_OK)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashRecorder()
        // Shown before the first attempt so the exported report carries it even if the next run works.
        HiCarCrashRecord.take(this)?.let { trace ->
            appendLog("--- previous run ended with an uncaught exception ---")
            trace.lineSequence().filter { it.isNotBlank() }.take(40).forEach { appendLog(it) }
            appendLog("--- end of previous exception ---")
        }
        model = storedModel()
        btAddress = storedBluetoothAddress()
        pin = storedPin()
        microphoneEnabled = storedMicrophone()
        windowMode = HiCarDisplaySettings.load(this)
        mediaKeysEnabled = HiCarKeySettings.mediaKeysEnabled(this)
        videoSettings = HiCarVideoSettingsStore.load(this)
        audioSettings = HiCarAudioSettingsStore.load(this)
        wiredEnabled = HiCarWiredSettings.enabled(this)
        cableAutoStart = HiCarWiredSettings.autoStart(this)
        redialEnabled = HiCarReconnectSettings.enabled(this)
        restoreWifiEnabled = HiCarWifiSettings.restoreEnabled(this)
        speedSettings = HiCarSpeedVolumeSettings.load(this)
        logLevel = HiCarLogSettings.level(this)
        // Two independent switches, both set before the phone connects; nothing is derived from the
        // other, so the driver can end up with neither.
        overlayAlwaysShow = HiCarOverlaySettings.alwaysShow(this)
        overlayEdge = HiCarOverlaySettings.edgeEnabled(this)
        // The "HiCar 设置" launcher icon exists so the driver can change a setting without hunting
        // for the small entry on the session overlay. It is the same activity, so arriving this way
        // only means "start with the settings page open".
        if (openedFromSettingsShortcut(intent)) settingsOpen = true
        // A read-only check, without offering the key: it must never raise the car's dialog on its
        // own, and it tells the settings page whether the speed source has a shell to use.
        refreshAdbState(logResult = false)
        // Before the first frame, so the activity never appears with the wrong bars and then jumps.
        applyWindowMode()
        setContent {
            // A head unit is read at night as often as in daylight, and the session page is black
            // already: both pages follow the system setting rather than a switch of our own.
            HiCarTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Content()
                }
            }
        }
        // After the content, so the status and the log it writes have somewhere to land.
        handleCableIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        windowVisible = true
        // The cable's USB permission prompt is a system activity: asking while this window is not
        // visible is dropped on this car without a dialog and without a callback. This is the
        // "now you may ask" signal, and it also re-asks if the first prompt was lost while the
        // window was still coming up.
        controller?.setHostVisible(true)
    }

    override fun onPause() {
        windowVisible = false
        controller?.setHostVisible(false)
        super.onPause()
    }

    override fun onDestroy() {
        closeMediaKeySession("screen closed")
        sniffer?.close()
        sniffer = null
        controller?.close()
        controller = null
        super.onDestroy()
    }

    /**
     * A second launch while the receiver is already on screen.
     *
     * The activity is `singleTask`, so pressing the "HiCar 设置" icon mid-session lands here instead
     * of building a second receiver: the picture keeps running, and the settings page is drawn over
     * it. Without this override the driver would tap the icon and see nothing happen.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (openedFromSettingsShortcut(intent)) settingsOpen = true
        handleCableIntent(intent)
    }

    /**
     * Starts the receiver because a cable woke the app.
     *
     * The wireless half is deliberately left off: the cable is what the driver just plugged in, and
     * turning the access point on as well would hold the radio for a path nobody asked for. If the
     * system refused the background launch, this never runs and the notification stays tappable.
     */
    private fun handleCableIntent(intent: Intent?) {
        // Two ways in: the receiver's own action, and the USB-attach alias, which the system starts
        // with the attach intent itself when the driver has ticked 「默认使用」 for this phone.
        val action = intent?.action
        if (action != ACTION_CABLE && action != android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED) return
        HiCarUsbAttachNotifier.cancel(this)
        // Consumed: a configuration change reuses this intent, and it must not start a second run.
        intent.action = null
        appendLog("cable: the data line woke the receiver")
        if (running) {
            // A phone that switches USB mode re-enumerates several times, and each one re-delivers
            // this intent. Repeating the line six times only pushes the interesting lines out of a
            // bounded log; the state it describes has not changed.
            if (!cableNoted) {
                cableNoted = true
                appendLog("cable: a session is already running; the cable will take over by itself")
            }
            return
        }
        if (missingPermissions().isNotEmpty()) {
            appendLog("cable: permissions are missing, so the cable cannot be used yet")
            pendingWireless = false
            permissions.launch(missingPermissions())
            return
        }
        startReceiver(wireless = false)
    }

    /**
     * Whether this launch came from the `HiCar 设置` icon.
     *
     * That icon is a doorway activity ([HiCarSettingsLaunchActivity]) rather than an alias, so it
     * arrives as an action. The action is consumed here: a configuration change reuses the same
     * intent, and re-opening the settings page after the driver closed it would be a surprise.
     */
    private fun openedFromSettingsShortcut(intent: Intent?): Boolean {
        if (intent?.action != ACTION_SETTINGS) return false
        intent.action = null
        return true
    }

    /**
     * Which layout the screen shows.
     *
     * The diagnostic page is what a driver needs before a connection (the code, the start button);
     * once the phone is authenticated the picture is what they need, and a settings entry has to stay
     * reachable without stopping the session. So the two are different layouts, and the settings page
     * is an overlay on top of either.
     */
    private val inSession: Boolean
        get() = running && when (status) {
            is HiCarStatus.Authenticated,
            is HiCarStatus.ControlChannelReady,
            is HiCarStatus.Streaming,
            -> true
            else -> false
        }

    @Composable
    private fun Content() {
        // With `decorFitsSystemWindows` off, the padding that keeps content out from under a bar is
        // ours to add. It follows the mode exactly: a hidden bar must not leave a gap, and a visible
        // one must not overlap the picture.
        val insets = when {
            !windowMode.showsStatusBar && !windowMode.showsNavigationBar -> WindowInsets(0, 0, 0, 0)
            windowMode.showsNavigationBar -> WindowInsets.systemBars
            else -> WindowInsets.statusBars
        }
        // Back closes the settings page first: leaving the receiver by accident, mid-session, is the
        // more expensive mistake of the two.
        BackHandler(enabled = settingsOpen) { settingsOpen = false }
        // Both bundles are built once: none of their callbacks captures a value that changes, and a
        // fresh object per recomposition would take the whole settings page with it.
        val connectionActions = remember { connectionActions() }
        val diagnosticsActions = remember { diagnosticsActions() }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(insets)
                // Recorded, not recomposed: this is what the picture is allowed to fill, and the
                // offer to the phone is derived from it.
                .onSizeChanged { measured ->
                    contentWidth = measured.width
                    contentHeight = measured.height
                    recordBarInsets()
                }
                .background(if (inSession) Color.Black else MaterialTheme.colorScheme.background),
        ) {
            if (inSession) {
                SessionScreen(
                    state = SessionUiState(
                        status = statusLine(),
                        microphoneEnabled = microphoneEnabled,
                        logVisible = sessionLogVisible,
                        // Read only while the panel is open: the log is a snapshot list, so handing
                        // it to a page that hides it would put every appended line on the
                        // composition path of the whole session screen.
                        log = if (sessionLogVisible) log else emptyList(),
                        videoAspect = videoAspect,
                        controlsVisible = overlayAlwaysShow || overlayPeeked,
                        controlsPinned = overlayAlwaysShow,
                    ),
                    onSettings = { settingsOpen = true },
                    onStop = ::stopReceiver,
                    onBack = { sendKey(KEY_BACK, "back") },
                    onHome = { sendKey(KEY_HOME, "home") },
                    onToggleMicrophone = ::toggleMicrophone,
                    onToggleLog = { sessionLogVisible = !sessionLogVisible },
                    video = { modifier -> VideoSurface(modifier) },
                )
            } else {
                SetupScreen(
                    state = SetupUiState(
                        status = statusLine(),
                        pin = pin,
                        running = running,
                        wirelessOn = wirelessOn,
                        modelReady = model.length == 8,
                        missingPermissions = missingPermissions().toList(),
                        log = log,
                    ),
                    pairing = PairingUiState(model, btAddress, pin, pairName()),
                    onSettings = { settingsOpen = true },
                    onToggle = ::toggle,
                    onOpenPermissions = ::openAppPermissionSettings,
                    onOpenLog = {
                        settingsSection = SettingsSection.DIAGNOSTICS
                        settingsOpen = true
                    },
                )
            }
            // Drawn over the running picture rather than instead of it: the activity, its decoder
            // and the session all stay alive while the driver changes a setting.
            if (settingsOpen) {
                HiCarSettingsScreen(
                    section = settingsSection,
                    onSection = { settingsSection = it },
                    windowMode = windowMode,
                    onWindowMode = ::selectWindowMode,
                    overlay = overlayAlwaysShow,
                    onOverlay = ::applyOverlaySetting,
                    edge = overlayEdge,
                    onEdge = ::applyEdgeSetting,
                    inSession = inSession,
                    onReapplyDisplay = ::reapplyDisplay,
                    speed = speedSettings,
                    onSpeed = ::applySpeedSettings,
                    speedStatus = speedStatus,
                    mediaKeys = mediaKeysEnabled,
                    onMediaKeys = ::applyMediaKeysSetting,
                    microphone = microphoneEnabled,
                    onMicrophone = ::applyMicrophoneSetting,
                    video = videoSettings,
                    onVideo = ::applyVideoSettings,
                    audio = audioSettings,
                    onAudio = ::applyAudioSettings,
                    onPreviewMedia = { previewAudio(media = true) },
                    onPreviewNavigation = { previewAudio(media = false) },
                    onClose = { settingsOpen = false },
                    version = versionLabel(),
                    connection = { ConnectionSection(connectionUi(), connectionActions) },
                    diagnostics = { DiagnosticsSection(diagnosticsUi(), diagnosticsActions) },
                )
            }
        }
    }

    /** The name the phone shows for this unit; the model tail tells two of them apart. */
    private fun pairName(): String = "HiCar-" + model.takeLast(4)

    /**
     * The installed build as the About pane prints it.
     *
     * From the package rather than `BuildConfig`: this module is the library the APK is assembled
     * from, so its own constant would name a library version, not the one on the unit.
     */
    private fun versionLabel(): String = runCatching {
        val info = packageManager.getPackageInfo(packageName, 0)
        val name = info.versionName ?: "?"
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        "$name（$code）"
    }.getOrDefault("—")

    /**
     * The state sentence the page prints.
     *
     * Built here rather than inside the page because it needs the live permission list: a failed
     * hotspot is usually a missing grant, and the sentence says which one (see `failureText`).
     */
    private fun statusLine(): String = statusText(this, status, missingPermissions().toList())

    /** The connection block's snapshot; every value is one the block prints. */
    private fun connectionUi(): ConnectionUiState = ConnectionUiState(
        model = model,
        bluetoothAddress = btAddress,
        identity = identity(),
        bluetoothReading = btReading,
        bluetoothMessage = btReadMessage,
        wiredEnabled = wiredEnabled,
        cableAutoStart = cableAutoStart,
        redialEnabled = redialEnabled,
        restoreWifiEnabled = restoreWifiEnabled,
        adbBusy = adbBusy,
        adbState = adbStateText(adbState),
        adbMessage = adbMessage,
        ownModel = experimentalModel(),
        testModel = TEST_MODEL,
    )

    /**
     * What the connection block may do.
     *
     * The two text fields are the only place a keystroke leaves the page, and both are validated
     * and persisted here rather than there: an id that is half typed must not become the
     * advertised one.
     */
    private fun connectionActions(): ConnectionActions = ConnectionActions(
        onModel = { value ->
            model = value.uppercase().take(8)
            // Persisted as soon as it is a whole id: the value a phone accepts must survive a
            // restart, or the next run silently advertises a different device.
            if (MODEL_PATTERN.matches(model)) rememberModel(model)
        },
        onToggleModel = {
            model = if (model == TEST_MODEL) experimentalModel() else TEST_MODEL
            rememberModel(model)
        },
        onBluetoothAddress = { value ->
            btAddress = value.uppercase().take(17)
            if (BLUETOOTH_PATTERN.matches(btAddress)) rememberBluetoothAddress(btAddress)
        },
        onReadBluetooth = ::readBluetoothAddress,
        onDeriveIdentity = ::applyBluetoothIdentity,
        onResetPairing = ::resetPairing,
        onDiscoverable = ::requestDiscoverable,
        onRotateIdentity = ::rotateIdentity,
        onWired = ::applyWiredSetting,
        onCableAutoStart = ::applyCableAutoStart,
        onRedial = ::applyRedialSetting,
        onRestoreWifi = ::applyRestoreWifiSetting,
        onAccessibilitySettings = {
            openSystemSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS, getString(R.string.settings_accessibility))
        },
        onWifiSettings = {
            openSystemSettings(Settings.ACTION_WIFI_SETTINGS, getString(R.string.settings_wifi))
        },
        onRequestAdb = ::requestAdb,
        onRefreshAdb = { refreshAdbState() },
    )

    private fun diagnosticsUi(): DiagnosticsUiState = DiagnosticsUiState(
        logLevel = logLevel,
        probing = probing,
        exporting = exporting,
        canShare = exportUri != null,
        exportNotice = exportNotice,
        micTesting = micTesting,
        micNotice = micNotice,
        // Rebuilt whenever a log line arrives, which is often enough for a status the driver reads
        // at a standstill; no polling, no extra state to keep in sync.
        micStatus = controller?.microphoneStatus().orEmpty(),
        log = log,
    )

    private fun diagnosticsActions(): DiagnosticsActions = DiagnosticsActions(
        onLogLevel = { next ->
            if (next == HiCarLogLevel.OFF) {
                // Written while the old level is still in force, so the file ends with the reason it
                // stops there instead of just trailing off.
                appendLog("log: off — nothing more will be recorded")
                logLevel = next
            } else {
                logLevel = next
                appendLog(
                    "log: ${next.stored}" +
                        if (next == HiCarLogLevel.DETAILED) " (every protocol message)" else " (state changes only)",
                )
            }
            HiCarLogSettings.saveLevel(this, next)
        },
        onCryptoSelfTest = ::cryptoSelfTest,
        onDeviceAudit = ::showAudit,
        onRootProbe = ::rootProbe,
        onMicProbe = ::micProbe,
        onExport = ::exportLog,
        onShare = ::shareLog,
        onSniff = ::sniff,
        onClearLog = ::clearLog,
    )

    /** Applies a window mode to the live window, not just to preferences. */
    private fun selectWindowMode(mode: HiCarWindowMode) {
        if (windowMode == mode) return
        windowMode = mode
        HiCarDisplaySettings.save(this, mode)
        applyWindowMode()
        appendLog(
            "display: window mode ${mode.stored}; the phone's geometry was fixed at " +
                "its handshake, so this session keeps its shape and the next connection measures " +
                "the visible area again",
        )
    }

    /**
     * Reconnects so the phone encodes for the area that is visible now.
     *
     * `his_video_formats` is answered once, in the HiSight handshake, and the phone's encoder keeps
     * that geometry until the session ends. There is no message in this protocol for "encode a
     * different size now", and the video port itself is handed out per DMSDP negotiation, so the only
     * honest way to get a new shape is a new session. That is disruptive, which is why it is a button
     * with the cost written on it, not something a bar toggle does behind the driver's back.
     */
    private fun reapplyDisplay() {
        if (!running) {
            appendLog("display: not connected; the next connection already uses the current area")
            return
        }
        stopReceiver()
        // The controller releases its listeners and adapter on Stop; starting from inside Stop's own
        // call stack would race that cleanup, so the restart is a posted turn of the main thread.
        window.decorView.postDelayed({
            if (!running && missingPermissions().isEmpty()) {
                // The same half that was running before: a cable session must not come back as a
                // wireless one just because the picture needed a new geometry.
                startReceiver(wirelessOn)
                appendLog("display: reconnected on request so the phone re-encodes for the visible area")
            }
        }, RESTART_DELAY_MILLIS)
    }

    /** Persists the speed-volume values and pushes them into the audio path that is running now. */
    private fun applySpeedSettings(next: HiCarSpeedVolumeSettings) {
        speedSettings = next
        HiCarSpeedVolumeSettings.save(this, next)
        // A session may be running: the monitor is rebuilt so the new curve is in force immediately.
        controller?.refreshSpeedVolume()
        appendLog(
            "speed volume: ${if (next.enabled) "on" else "off"}, " +
                "${next.startKmh.toInt()}–${next.fullKmh.toInt()} km/h, +${next.maxGainDb.toInt()} dB, " +
                "source ${next.source.name.lowercase()}, " +
                "navigation ${if (next.navigationGain) "on" else "off"}, " +
                "call ${if (next.callGain) "on" else "off"}",
        )
    }

    /** Stores the picture settings; a running session keeps what it negotiated and says so. */
    private fun applyVideoSettings(next: HiCarVideoSettings) {
        val changed = next != videoSettings
        videoSettings = next
        HiCarVideoSettingsStore.save(this, next)
        controller?.applyVideoSettings(next)
        if (changed) {
            appendLog(
                "video: ${next.quality.stored} at ${next.frameRate.stored}; " +
                    "the phone was already told what to encode, so this lands on the next connection",
            )
        }
    }

    /** Stores the channel choices; a track that is already playing keeps its channel. */
    private fun applyAudioSettings(next: HiCarAudioSettings) {
        val changed = next != audioSettings
        audioSettings = next
        HiCarAudioSettingsStore.save(this, next)
        controller?.applyAudioSettings(next)
        if (changed) {
            appendLog(
                "audio: channels media=${next.mediaStream}, navigation=${next.navigationStream} " +
                    "(0 = by usage)",
            )
        }
    }

    /** Plays the short tone that tells the driver which speaker a channel number means. */
    private fun previewAudio(media: Boolean) {
        val active = controller
        if (active == null) {
            appendLog("audio: preview needs a running receiver (the decoder lives in it)")
            return
        }
        val played = if (media) active.previewMedia() else active.previewNavigation()
        if (!played) appendLog("audio: no decoder in this build, so the preview cannot play")
    }

    /** Turns the wired path on or off; it is picked up when the receiver next starts. */
    private fun applyWiredSetting(enabled: Boolean) {
        wiredEnabled = enabled
        HiCarWiredSettings.setEnabled(this, enabled)
        appendLog(
            "wired: ${if (enabled) "on" else "off"}; " +
                if (enabled) {
                    "the cable wins over wireless; takes effect on the next start of the receiver"
                } else {
                    "the cable is only probed for diagnosis; takes effect on the next start"
                },
        )
    }

    private fun applyCableAutoStart(enabled: Boolean) {
        cableAutoStart = enabled
        HiCarWiredSettings.setAutoStart(this, enabled)
        appendLog("cable: starting from the data line ${if (enabled) "on" else "off"}")
    }

    private fun applyRedialSetting(enabled: Boolean) {
        redialEnabled = enabled
        HiCarReconnectSettings.setEnabled(this, enabled)
        appendLog("redial: ${if (enabled) "on" else "off"}")
    }

    private fun applyRestoreWifiSetting(enabled: Boolean) {
        restoreWifiEnabled = enabled
        HiCarWifiSettings.setRestoreEnabled(this, enabled)
        appendLog("wifi: restoring the head unit's own Wi-Fi ${if (enabled) "on" else "off"}")
    }

    /** Opens the system page where the driver turns the USB assist on, or Wi-Fi back on. */
    private fun openSystemSettings(action: String, why: String) {
        val opened = runCatching { startActivity(Intent(action)) }.isSuccess
        appendLog(if (opened) "settings: opened $why" else "settings: this ROM has no screen for $why")
    }

    /**
     * The app's own permission page, for a grant that was refused before.
     *
     * `permissions.launch` stops showing a dialog once "don't ask again" is ticked — it answers
     * refused immediately — so the only way left is the system screen. Deep-linking to this app's
     * page avoids asking a driver to find it through three levels of settings while parked.
     */
    private fun openAppPermissionSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
        val opened = runCatching { startActivity(intent) }.isSuccess
        appendLog(
            if (opened) "settings: opened this app's permission screen"
            else "settings: this ROM has no app permission screen",
        )
    }

    /**
     * Reads the adbd state without offering the key.
     *
     * A check, not a request: `mayAsk = false` means the car's "allow debugging?" dialog can never
     * appear from here, which matters because this runs on start and may run while driving.
     */
    private fun refreshAdbState(logResult: Boolean = true) {
        if (adbBusy) return
        Thread({
            val state = runCatching {
                BydAdbAccess.checkState(this@HiCarHostActivity, mayAsk = false)
            }.getOrNull()
            runOnUiThread {
                adbState = state
                if (logResult || !adbLogged) {
                    adbLogged = true
                    adbMessage = adbStateText(state)
                    appendLog("adb: ${adbStateText(state)}")
                }
            }
        }, "hicar-adb-check").start()
    }

    /**
     * Offers this app's ADB key to the head unit's own adbd, in one press.
     *
     * The car bus (wheel speed) is only reachable through `adb shell` on `service call`, so the app
     * needs adbd to trust the RSA key it generated. Sent as `AUTH_PUBLIC_KEY`, which is exactly what
     * a PC does; on a secure adbd the car shows its "允许 USB 调试吗" dialog once, and the key is
     * written to `adb_keys` when the driver allows it. A unit built with `ro.adb.secure=0` accepts
     * the connection without any dialog, which is why the same button can return READY immediately.
     *
     * Run on a worker because the approval wait is up to a minute ([LocalAdb.APPROVAL_TIMEOUT_MS]);
     * the UI keeps showing "等待车机确认".
     */
    private fun requestAdb() {
        if (adbBusy) return
        adbBusy = true
        adbMessage = getString(R.string.adb_handing_over)
        appendLog("adb: offering this app's key to the local adbd at 127.0.0.1:5555")
        Thread({
            val state = runCatching {
                BydAdbAccess.checkState(this@HiCarHostActivity, mayAsk = true)
            }.getOrNull()
            // A successful handshake is proven by a command, not by the handshake alone: a shell that
            // opens but returns nothing would still leave the speed source without a reading.
            val proof = if (state == BydAdbAccess.State.READY) {
                runCatching {
                    LocalAdb(AdbKeys.load(this@HiCarHostActivity)).use { it.shell("id") }
                }.getOrNull()
            } else {
                null
            }
            runOnUiThread {
                adbBusy = false
                adbState = state
                adbMessage = when (state) {
                    BydAdbAccess.State.READY -> {
                        // `id` answers with several groups on one long line; the first token is the one
                        // that matters here and keeps the row readable.
                        val who = proof?.trim()?.substringBefore(' ')?.takeIf { it.isNotEmpty() }
                        if (who != null) getString(R.string.adb_shell_ok_with, who) else getString(R.string.adb_shell_ok)
                    }
                    BydAdbAccess.State.NOT_APPROVED -> getString(R.string.adb_not_allowed)
                    BydAdbAccess.State.ADB_OFF -> getString(R.string.adb_connect_failed)
                    BydAdbAccess.State.PAIRING_ONLY -> getString(R.string.adb_pairing_only)
                    null -> getString(R.string.adb_handshake_failed)
                }
                // English in the log: the state enum names the outcome, the sentence is for the screen.
                appendLog("adb: $state${if (proof != null) "; shell id → ${proof.trim()}" else ""}")
                if (state == BydAdbAccess.State.READY) {
                    // The monitor may be backing off from a failed channel; rebuild it so the car bus
                    // is used now rather than at the next retry.
                    controller?.refreshSpeedVolume()
                }
            }
        }, "hicar-adb-authorize").start()
    }

    private fun adbStateText(state: BydAdbAccess.State?): String = when (state) {
        null -> getString(R.string.adb_checking)
        BydAdbAccess.State.READY -> getString(R.string.adb_state_ready)
        BydAdbAccess.State.NOT_APPROVED -> getString(R.string.adb_state_not_approved)
        BydAdbAccess.State.ADB_OFF -> getString(R.string.adb_state_off)
        BydAdbAccess.State.PAIRING_ONLY -> getString(R.string.adb_state_pairing_only)
    }

    /**
     * Fills the address field from the car itself, over the same adb channel as 获取 ADB 授权.
     *
     * The platform will not answer `BluetoothAdapter.getAddress()` for an ordinary app, so the two
     * sources a PC would read are used instead: the value stored in secure settings, then the
     * Bluetooth service's own `dumpsys` line. The identity is *not* re-derived here: changing it is a
     * pairing-level event (the phone keeps the old string), so the driver keeps that second press for
     * themselves — this function only says what would follow.
     */
    private fun readBluetoothAddress() {
        if (btReading) return
        btReading = true
        btReadMessage = getString(R.string.bt_reading_adb)
        appendLog("identity: reading the car's own Bluetooth address over adb")
        Thread({
            val reading = HiCarBluetoothAddress.read(this@HiCarHostActivity) { line ->
                runOnUiThread { appendLog(line) }
            }
            runOnUiThread {
                btReading = false
                val address = reading.address
                if (address == null) {
                    btReadMessage = reading.detail
                    return@runOnUiThread
                }
                val previous = btAddress
                btAddress = address
                rememberBluetoothAddress(address)
                // Against what is *saved*, not against identity(): see storedIdentity().
                val alreadyApplied = storedIdentity() == derivedIdentityFrom(model, address)
                btReadMessage = when {
                    alreadyApplied ->
                        getString(R.string.bt_read_exact, reading.source.label, address)
                    previous.equals(address, ignoreCase = true) ->
                        getString(R.string.bt_read_mismatch, address, reading.source.label)
                    else -> {
                        val replaced = if (previous.isNotBlank()) {
                            getString(R.string.bt_read_replaced, previous)
                        } else {
                            ""
                        }
                        getString(R.string.bt_read_filled, address, reading.source.label, replaced)
                    }
                }
            }
        }, "hicar-bt-address").start()
    }

    /**
     * Turns [windowMode] into visible and hidden system bars.
     *
     * `decorFitsSystemWindows = false` in every mode, so the bars never resize the content behind our
     * back: the content's own inset padding (in [Content]) decides how much space a visible bar gets.
     * Full screen still allows a swipe to reveal the bars — a head unit without a home button must
     * never be left with no way out.
     */
    private fun applyWindowMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        val mode = windowMode
        if (mode.showsStatusBar) {
            bars.show(WindowInsetsCompat.Type.statusBars())
        } else {
            bars.hide(WindowInsetsCompat.Type.statusBars())
        }
        if (mode.showsNavigationBar) {
            bars.show(WindowInsetsCompat.Type.navigationBars())
        } else {
            bars.hide(WindowInsetsCompat.Type.navigationBars())
        }
    }

    /**
     * Listens for 0xFDEE advertisements without transmitting anything, so a real car can be read.
     *
     * Our own beacon cannot be checked against a phone that never reacts to it, but a car's can be
     * captured byte for byte — including the one field this app cannot set, its advertising address,
     * which a head unit keeps equal to its BR address. Nothing here advertises, opens an access point
     * or listens on RFCOMM, so it is harmless to run next to a working head unit.
     *
     * The permission prompt is not raised from here: its callback starts the receiver, which is not
     * what this button is for. Missing permissions are named instead, and Start grants them once.
     */
    private fun sniff() {
        val active = sniffer
        if (active != null && active.running) {
            active.close()
            sniffer = null
            appendLog("HiCar sniff stopped")
            return
        }
        if (running) {
            appendLog(
                "HiCar sniff: stop the receiver first — its advertisement and self-scan already hold " +
                    "the radio, and our own beacon is not what you are looking for",
            )
            return
        }
        val missing = missingPermissions()
        if (missing.isNotEmpty()) {
            appendLog("HiCar sniff needs: ${missing.joinToString()}; press Start once to grant them")
            return
        }
        appendLog("HiCar sniff: listening only; export the log when the 60 s are up")
        // A previous scan that already ran out its 60 s is finished, not running; closing it costs
        // nothing and makes "one scanner at a time" true without having to reason about it.
        active?.close()
        val probe = HiCarAdvertisementProbe(this) { appendLog(it) }
        sniffer = probe
        // 60 s: long enough to walk around the car while the head unit advertises.
        probe.start(null, 60_000L)
    }

    /** Prints the same device block the export carries, without leaving the screen. */
    private fun showAudit() {
        val lines = runCatching { HiCarDeviceAudit.collect(this) }.getOrElse {
            listOf("device audit failed: ${it.javaClass.simpleName}: ${it.message}")
        }
        lines.forEach(::appendLog)
    }

    /**
     * Runs the read-only root probe off the main thread.
     *
     * A separate button on purpose: this is the only code path that asks for superuser rights, and a
     * refusal has to be a visible answer of its own rather than a line buried inside a Start attempt.
     */
    private fun rootProbe() {
        if (probing) return
        probing = true
        appendLog("Root probe: asking su for a read-only look at bt_config.conf and dumpsys")
        Thread {
            val lines = runCatching { HiCarDeviceAudit.rootProbe() }.getOrElse {
                listOf("root probe failed: ${it.javaClass.simpleName}: ${it.message}")
            }
            runOnUiThread {
                lines.forEach(::appendLog)
                probing = false
            }
        }.start()
    }

    /**
     * Runs the key store's self-test and prints every line.
     *
     * It needs no phone and no radio, so it can run on the bench: a bind's exchange phase signs with
     * a long-term Ed25519 key and verifies the peer's signature, and when either of those is broken
     * the phone can only say "wrong password". This says which call returned what.
     */
    private fun cryptoSelfTest() {
        val config = HiCarRuntimeConfig(
            model = model,
            localIdentity = identity(),
            deviceName = "HiCar receiver",
            pin = pin,
        )
        appendLog("HiChain self-test: running (no phone needed)")
        Thread({
            val tester = try {
                HiCarController(
                    context = this,
                    config = config,
                    report = {},
                    onLog = { line -> runOnUiThread { appendLog(line) } },
                )
            } catch (failure: RuntimeException) {
                runOnUiThread {
                    appendLog("HiChain self-test: could not build the receiver (${failure.javaClass.simpleName})")
                }
                return@Thread
            }
            try {
                tester.cryptoSelfTest()
            } catch (failure: RuntimeException) {
                runOnUiThread {
                    appendLog(
                        "HiChain self-test: threw ${failure.javaClass.simpleName}: ${failure.message}",
                    )
                }
            } finally {
                // The instance never started, so this only releases what it allocated.
                runCatching { tester.close() }
            }
        }, "hicar-selftest").start()
    }

    /**
     * Records two seconds of the car's own microphone and reports what came back.
     *
     * Deliberately no phone: the microphone belongs to the head unit, so this is the check that can be
     * run at a standstill. Peak 0 means the microphone is muted or another recorder holds it; a low
     * real-time share means the unit hands back less audio than it should — both of which look
     * identical to "麦克风调用失败" on the phone.
     */
    private fun micProbe() {
        if (micTesting) return
        micTesting = true
        micNotice = ""
        appendLog("microphone self-test: recording two seconds (no phone needed)")
        // A session that is already capturing holds the microphone; the probe would then measure
        // contention rather than the hardware, which is worth saying before the number is read.
        if (controller?.microphoneStatus()?.startsWith("麦克风正在采集") == true) {
            appendLog("microphone self-test: the session is capturing right now; stop it for a clean result")
        }
        Thread({
            val report = try {
                HiCarMicProbe().run(this)
            } catch (failure: RuntimeException) {
                HiCarMicProbe.Report(false, "自检没能完成：${failure.javaClass.simpleName}")
            }
            runOnUiThread {
                micTesting = false
                micNotice = report.summary
                appendLog("microphone self-test: ${report.summary}")
            }
        }, "hicar-mic-probe").apply { isDaemon = true }.start()
    }

    /**
     * The one button on the setup page.
     *
     * Before a run it starts the receiver with Wi-Fi on. During a run it owns **only** the wireless
     * half: a projection that arrives over the cable is not something this button is allowed to end,
     * so "停止" parks the access point and the advertisement instead of closing the session.
     */
    private fun toggle() {
        if (!running) {
            pendingWireless = true
            val missing = missingPermissions()
            if (missing.isNotEmpty()) {
                // Say it in the log too: the dialog can be dismissed or drawn behind the receiver, and
                // then the only trace of "pressed Start, nothing happened" would be missing.
                appendLog("start: asking for ${missing.joinToString()} before opening anything")
                permissions.launch(missing)
            } else {
                startReceiver(wireless = true)
            }
            return
        }
        val next = !wirelessOn
        // Turning the wireless half back on has the same requirement as starting it: without the
        // location grant the access point never opens, and the refusal only shows up after the phone
        // has already finished HiChain. Ask here so the dialog appears before that wasted round.
        if (next) {
            val missing = missingPermissions()
            if (missing.isNotEmpty()) {
                pendingWireless = true
                appendLog("button: wireless on needs ${missing.joinToString()}; asking for it first")
                permissions.launch(missing)
                return
            }
        }
        wirelessOn = next
        controller?.setWireless(next)
        appendLog("button: wireless ${if (next) "on" else "off"}; the cable is not affected")
    }

    /**
     * Asks for discoverability and reports the outcome, without touching the receiver.
     *
     * Every failure mode is caught and logged: a missing settings activity, a permission the ROM wants
     * but the app does not hold, and whatever else the vendor stack throws. None of them should turn a
     * diagnostic step into a crash.
     */
    @Suppress("MissingPermission")
    private fun requestDiscoverable() {
        val mode = runCatching { bluetoothAdapter?.scanMode }.getOrNull()
        if (mode == BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE) {
            appendLog("Already discoverable over Bluetooth")
            return
        }
        val request = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
            .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, DISCOVERABLE_SECONDS)
        try {
            discoverable.launch(request)
        } catch (missing: ActivityNotFoundException) {
            appendLog("No activity can make this device discoverable on this ROM")
        } catch (denied: SecurityException) {
            appendLog(
                "Discoverable request was refused by the system " +
                    "(${denied.javaClass.simpleName}: ${denied.message ?: "no detail"})",
            )
        } catch (failure: RuntimeException) {
            appendLog("Discoverable request failed (${failure.javaClass.simpleName}: ${failure.message})")
        }
    }

    /**
     * Starts the receiver.
     *
     * [wireless] is false only when a cable woke the app: the Bluetooth records are opened either
     * way, because that is where the phone authenticates, but no advertisement and no access point
     * are offered until the driver turns the wireless half on.
     */
    @Suppress("MissingPermission")
    private fun startReceiver(wireless: Boolean = true) {
        if (running) return
        // Last gate before anything opens a radio. Every caller is supposed to ask first, but this
        // one path is what a cable broadcast and a restored activity also take, and a run without
        // the location grant fails a whole HiChain later with nothing to hand the phone.
        val missing = missingPermissions()
        if (missing.isNotEmpty()) {
            pendingWireless = wireless
            appendLog(
                "receiver: not starting; ${missing.joinToString()} is missing " +
                    "(the access point and the self-scan both need it)",
            )
            permissions.launch(missing)
            return
        }
        running = true
        wirelessOn = wireless
        // The screen starts empty for a new attempt, but the export keeps earlier attempts: a retry
        // usually follows a failure, and the failure is the part worth reporting.
        log.clear()
        // The code goes on the start line, not only in the report header: the header is written at
        // export time, so a reset between the attempt and the export would relabel the attempt with a
        // code that was never on screen. With this line every session says which code it offered, and
        // a "code refused" report can be checked against what the phone was actually asked for.
        appendLog(
            "--- receiver started ${SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())} " +
                "with code $pin ---",
        )
        // This ROM grants discoverability for 120 s per request, so starting in a not-discoverable
        // state wastes the whole window: the advertisement is on air but nothing can page the car.
        if (wireless && runCatching { bluetoothAdapter?.scanMode }.getOrNull() !=
            BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE
        ) {
            appendLog(
                "Not discoverable yet: the advertisement will be visible but a phone cannot reach " +
                    // The button is named in Chinese because that is the label on screen now; the
                    // rest of the line stays English like every other log line.
                    "this device over BR/EDR. Press the discoverable button first (the grant lasts 120 s).",
            )
        }
        val config = HiCarRuntimeConfig(
            model = model,
            localIdentity = identity(),
            deviceName = "HiCar receiver",
            pin = pin,
            withMicrophone = microphoneEnabled,
            bluetoothAddress = btAddress,
        )
        val next = try {
            HiCarController(
                context = this,
                config = config,
                report = { next -> runOnUiThread { status = next } },
                onLog = { line -> runOnUiThread { appendLog(line) } },
                onSpeedStatus = { next -> runOnUiThread { speedStatus = next } },
                videoSettings = videoSettings,
                onVpnConsent = { consent -> runOnUiThread { vpnConsent.launch(consent) } },
            )
        } catch (failure: RuntimeException) {
            // A constructor that refuses its configuration is a bug, not a device failure; say which
            // one instead of closing the screen.
            running = false
            appendLog("HiCar receiver could not start (${failure.javaClass.simpleName}: ${failure.message})")
            return
        }
        controller = next
        // The offer is measured from the laid-out content box, and a start woken by the cable can run
        // before this window has ever been laid out — which is how the panel's 1080 was offered to a
        // 942-tall window and the picture came back with black bars down both sides (2026-12-04).
        // Waiting one layout is free: the phone still has to connect and negotiate before any of this
        // is read. The timer is the ceiling, so a start never hangs on a window that never lays out.
        sessionBegan = false
        if (contentWidth > 0 && contentHeight > 0) {
            beginSession(next, wireless)
        } else {
            window.decorView.postDelayed(
                { beginSession(next, wireless) },
                LAYOUT_GRACE_MILLIS,
            )
            window.decorView.doOnLayout { beginSession(next, wireless) }
        }
    }

    /**
     * Hands the controller its geometry and starts it, once the content area is known.
     *
     * Called either straight away or after the first layout (see [startReceiver]); both paths can
     * arrive, so the first one wins.
     */
    private fun beginSession(next: HiCarController, wireless: Boolean) {
        if (sessionBegan || !running || controller !== next) return
        sessionBegan = true
        // Decided here so the log records what this session was planned for, even if the phone never
        // connects — and re-decided by the controller the first time the phone actually asks, which
        // is seconds later, after the frame this start may have beaten (see setDisplaySource).
        val decided = displayGeometry()
        decidedDisplay = decided
        next.setDisplaySource { currentDisplay() }
        // Until the phone's first frame arrives the window is shaped from the area itself.
        videoAspect = decided.size.aspect
        next.start(wireless)
        // A run started from the button begins while this window is already up; the cable is told so
        // once, because a USB permission prompt needs a visible caller on this car.
        next.setHostVisible(windowVisible)
        // The view already exists on this screen; attach it so the first frame has somewhere to go.
        attachVideo()
    }

    /**
     * The geometry at the moment the phone asks for it, with a line if the screen has changed.
     *
     * The screen can be re-measured between the start and the phone's request — a bar that arrived
     * late, a rotation — and a silent difference is exactly what makes a picture letterbox for no
     * apparent reason. The first decision is already in the log; this only adds the correction.
     */
    private fun currentDisplay(): HiCarDisplayGeometry {
        val now = displayGeometry()
        val before = decidedDisplay
        if (before != null && (before.size != now.size || before.dpi != now.dpi)) {
            runOnUiThread {
                appendLog(
                    "display: the screen measured ${now.size.width}×${now.size.height} by the time " +
                        "the phone asked (was ${before.size.width}×${before.size.height}); " +
                        "offering the newer one",
                )
            }
        }
        return now
    }

    /**
     * Measures the area, picks the offer and writes the one line that explains it.
     *
     * Called by the controller when the phone first needs the geometry, which can be on a worker
     * thread — hence the log going through the UI thread like every other line.
     */
    private fun displayGeometry(): HiCarDisplayGeometry {
        val screen = realScreenPixels()
        val content = contentArea()
        val requested = videoSettings.offerSize(content)
        val window = resources.displayMetrics
        // The panel and the canvas the ROM lays apps out on can disagree (1600×900 for a 1920×1080
        // screen here), and `densityDpi` belongs to that canvas, not to the panel. Both numbers go
        // into the density the phone is told, because that is what decides how large it draws
        // everything (see HiCarScreenSpec.declaredDpi).
        val spec = HiCarScreenSpec(
            panelWidth = screen[0],
            panelHeight = screen[1],
            logicalWidth = window.widthPixels,
            densityDpi = window.densityDpi,
        )
        val dpi = spec.declaredDpi(requested, videoSettings.interfaceScale)
        val line =
            "display: offering ${requested.width}×${requested.height} at $dpi dpi " +
                "(panel ${screen[0]}×${screen[1]} @ ${window.densityDpi} dpi logical " +
                "${window.widthPixels}×${window.heightPixels}, content " +
                "${content.width}×${content.height} from $contentSource, " +
                "interface ${(videoSettings.interfaceScale * 100).toInt()}%, " +
                "${requested.width * 160 / dpi}×${requested.height * 160 / dpi} dp)"
        runOnUiThread { appendLog(line) }
        return HiCarDisplayGeometry(requested, dpi)
    }

    /**
     * The panel's real pixels, not the window's.
     *
     * On this head unit the activity is laid out on a smaller logical canvas than the panel - 1600×900
     * for a 1920×1080 screen, a 1.2 compatibility scale - so `resources.displayMetrics` answers with
     * the canvas and asking the phone for that size would throw away a fifth of the panel. The
     * density is scaled with the width, so the phone's dp geometry is unchanged either way: only the
     * number of pixels behind each dp differs, which is exactly the sharpness being asked for.
     */
    private fun realScreenPixels(): IntArray {
        val metrics = DisplayMetrics()
        val manager = getSystemService(WINDOW_SERVICE) as? WindowManager
        @Suppress("DEPRECATION")
        manager?.defaultDisplay?.getRealMetrics(metrics)
        if (metrics.widthPixels > 0 && metrics.heightPixels > 0) {
            return intArrayOf(metrics.widthPixels, metrics.heightPixels)
        }
        val fallback = resources.displayMetrics
        return intArrayOf(fallback.widthPixels, fallback.heightPixels)
    }

    /**
     * Reads the insets this mode leaves visible, once per layout, on the UI thread.
     *
     * The insets come from the window, in pixels, so a landscape unit whose navigation bar sits on
     * the side is handled by adding left/right as well as top/bottom. A null answer is remembered as
     * such: it means the window has not been laid out yet, which is a different thing from "no bars".
     */
    private fun recordBarInsets() {
        val insets = runCatching { ViewCompat.getRootWindowInsets(window.decorView) }.getOrNull()
        insetsKnown = insets != null
        if (insets == null) {
            insetHorizontal = 0
            insetVertical = 0
            return
        }
        val status = if (windowMode.showsStatusBar) {
            insets.getInsets(WindowInsetsCompat.Type.statusBars())
        } else {
            null
        }
        val navigation = if (windowMode.showsNavigationBar) {
            insets.getInsets(WindowInsetsCompat.Type.navigationBars())
        } else {
            null
        }
        insetHorizontal = (status?.left ?: 0) + (status?.right ?: 0) +
            (navigation?.left ?: 0) + (navigation?.right ?: 0)
        insetVertical = (status?.top ?: 0) + (status?.bottom ?: 0) +
            (navigation?.top ?: 0) + (navigation?.bottom ?: 0)
    }

    /**
     * The rectangle the picture may occupy, in panel pixels.
     *
     * All the deciding happens in [HiCarDisplaySize.contentArea], which is pure and therefore
     * testable against the numbers this car actually reported; this only gathers the four sources it
     * needs — the panel, the ROM's canvas, the measured box, and the bar insets cached at layout.
     */
    private fun contentArea(): HiCarDisplaySize {
        val panel = realScreenPixels()
        val metrics = resources.displayMetrics
        val area = HiCarDisplaySize.contentArea(
            panel = HiCarDisplaySize(panel[0].coerceAtLeast(2), panel[1].coerceAtLeast(2)),
            canvas = HiCarDisplaySize(
                metrics.widthPixels.coerceAtLeast(2),
                metrics.heightPixels.coerceAtLeast(2),
            ),
            boxWidth = contentWidth,
            boxHeight = contentHeight,
            insetHorizontal = insetHorizontal,
            insetVertical = insetVertical,
            insetsKnown = insetsKnown,
            barsWanted = windowMode.showsStatusBar || windowMode.showsNavigationBar,
        )
        contentSource = area.source
        return area.size
    }

    /**
     * Points the decoder's texture at the on-screen window.
     *
     * Called both when the window appears and when the receiver starts, because either order can
     * happen: the picture may begin before the activity has laid out, and the activity may be
     * recreated while a session is still alive.
     */
    private fun attachVideo() {
        val view = videoView ?: return
        val texture = videoTexture ?: return
        val sink: HiCarVideoSink = controller?.videoSink() ?: return
        // The picture's real shape decides the window's shape. Without this a 1080p session would be
        // squeezed into the 5:3 box that 800×480 happened to fit, and every touch would land off.
        controller?.onPictureSize { width, height ->
            runOnUiThread {
                videoAspect = width.toFloat() / height.toFloat()
                appendLog("video: window follows the picture, ${width}×${height}")
            }
        }
        sink.attach(view, texture)
        appendLog("video: window attached to the decoder (${sink.stats})")
    }

    /**
     * Every finger on the picture, forwarded as one snapshot per event.
     *
     * The four `MotionEvent` cases do not map one-to-one onto the three UIBC actions, and the
     * difference is the whole reason a pinch works: `ACTION_POINTER_DOWN` (a second finger) and
     * `ACTION_POINTER_UP` (one of several leaving) are still the same *gesture*, so they go out as
     * moves carrying the new set — only `ACTION_DOWN` starts a gesture and only `ACTION_UP` ends it.
     * Sending a multi-finger set as a down, or an up with two contacts, is how a phone ends up with
     * a finger pressed forever.
     */
    private fun videoTouch(view: View, event: MotionEvent): Boolean {
        val active = controller ?: return false
        val width = view.width
        val height = view.height
        if (width < 1 || height < 1) return false
        // With the overlay hidden the driver has no button at all, so the bottom strip is the app's:
        // a tap there calls the overlay out instead of reaching the phone. It covers the phone's own
        // gesture area, which is precisely why it is withheld rather than passed through.
        if (overlayEdge && !overlayAlwaysShow && handleEdgeGesture(view, event, height)) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val point = touchPoint(active, event, 0, width, height) ?: return false
                active.sendTouches(HiCarController.TOUCH_DOWN, listOf(point))
            }

            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_MOVE -> {
                val points = touchSnapshot(active, event, width, height, skipIndex = -1)
                // An empty set would be read as "everything lifted", which would end the gesture the
                // driver is still making; a move with nothing to report is simply not sent.
                if (points.isEmpty()) return true
                active.sendTouches(HiCarController.TOUCH_MOVE, points)
            }

            MotionEvent.ACTION_POINTER_UP -> {
                // The finger that left is still in this event; the set the phone should now hold is
                // the other ones.
                val points = touchSnapshot(active, event, width, height, skipIndex = event.actionIndex)
                if (points.isEmpty()) return true
                active.sendTouches(HiCarController.TOUCH_MOVE, points)
            }

            MotionEvent.ACTION_UP -> {
                val point = touchPoint(active, event, 0, width, height) ?: return false
                active.sendTouches(HiCarController.TOUCH_UP, listOf(point))
            }

            MotionEvent.ACTION_CANCEL -> {
                // Whatever the window took the gesture for, the phone must not keep a finger down.
                active.cancelTouch()
            }

            else -> return false
        }
        return true
    }

    /**
     * Takes the gesture that started on the bottom strip, and nothing else.
     *
     * Returning false on every event of an ordinary gesture is what makes this invisible: touches
     * above the strip go to the phone exactly as before. A gesture that starts *on* the strip stays
     * with the strip for its whole length — forwarding its moves would put a finger on the phone
     * that never went down there.
     *
     * The strip is measured on the picture view. The picture fills the window on this unit
     * (1920x942 against 1066x523), so that edge is the window's edge; on a letterboxed window the
     * strip would sit at the picture's bottom instead, which is still where the picture ends.
     */
    private fun handleEdgeGesture(view: View, event: MotionEvent, height: Int): Boolean {
        val strip = HiCarOverlayEdge.stripPx(view.resources.displayMetrics.density, height)
        if (strip <= 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                edgeGesture = HiCarOverlayEdge.hits(event.getY(0), height, strip)
                return edgeGesture
            }

            MotionEvent.ACTION_UP -> {
                val started = edgeGesture
                edgeGesture = false
                if (!started) return false
                // A swipe that wandered off the strip is a cancelled tap, not a toggle.
                if (HiCarOverlayEdge.hits(event.getY(0), height, strip)) {
                    overlayPeeked = !overlayPeeked
                    appendLog(
                        "overlay: ${if (overlayPeeked) "called out" else "hidden again"} " +
                            "(the bottom edge was tapped)",
                    )
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                val started = edgeGesture
                edgeGesture = false
                return started
            }

            else -> return edgeGesture
        }
    }

    private fun touchPoint(
        active: HiCarController,
        event: MotionEvent,
        index: Int,
        width: Int,
        height: Int,
    ): HiCarTouchPoint? {
        if (index >= event.pointerCount) return null
        val mapped = active.mapTouch(event.getX(index), event.getY(index), width, height) ?: return null
        return HiCarTouchPoint(event.getPointerId(index), mapped[0], mapped[1])
    }

    private fun touchSnapshot(
        active: HiCarController,
        event: MotionEvent,
        width: Int,
        height: Int,
        skipIndex: Int,
    ): List<HiCarTouchPoint> {
        val points = ArrayList<HiCarTouchPoint>(event.pointerCount)
        for (index in 0 until event.pointerCount) {
            if (index == skipIndex) continue
            touchPoint(active, event, index, width, height)?.let { points.add(it) }
        }
        return points
    }

    private fun sendKey(key: Int, name: String) {
        val active = controller
        if (active == null) {
            appendLog("$name: the receiver is not running")
            return
        }
        if (!active.sendKey(key)) appendLog("$name: the phone has not offered an input channel")
    }

    private fun toggleMicrophone() = applyMicrophoneSetting(!microphoneEnabled)

    /**
     * Turns the car's microphone into a setting, not only a button on the session bar.
     *
     * The bar is hidden by default (the overlay switch), so a driver who wants voice input had no
     * way to ask for it at all. Both entry points land here; the value is persisted, and the
     * controller is told on the next start, because `withMicrophone` is part of its configuration.
     */
    private fun applyMicrophoneSetting(enabled: Boolean) {
        if (!enabled) {
            microphoneEnabled = false
            rememberMicrophone(false)
            appendLog("microphone: disabled; it stops with this connection")
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            recordPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        microphoneEnabled = true
        rememberMicrophone(true)
        appendLog("microphone: enabled; the phone can ask for the car's voice on the next connection")
    }

    private fun stopReceiver() {
        // Before the controller: a session left open would keep sending keys to a closed channel.
        closeMediaKeySession("receiver stopped")
        keysReady = false
        mediaFocus = false
        running = false
        cableNoted = false
        // A tapped-out overlay belongs to the session that was on screen; the next one starts with
        // whatever the setting says, not with the last gesture.
        overlayPeeked = false
        edgeGesture = false
        controller?.close()
        controller = null
        status = HiCarStatus.Stopped
        appendLog("--- receiver stopped ${SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())} ---")
    }

    /**
     * Steering-wheel keys, seen before dispatch.
     *
     * While the receiver is on screen this is the only entry: the key arrives here, and consuming it
     * is what stops the head unit from acting on it too — a "next" that skips both the phone's track
     * and the car's own radio is worse than either alone.
     */
    // androidx marks `dispatchKeyEvent` as restricted to its own group, but overriding it is the only
    // hook that sees a steering-wheel key before the view hierarchy — which is the whole point here.
    @Suppress("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (handleMediaKey(event, "window")) return true
        return super.dispatchKeyEvent(event)
    }

    private fun handleMediaKey(event: KeyEvent, source: String): Boolean {
        if (!mediaKeysEnabled) return false
        if (event.keyCode !in HiCarMediaKeyForwarder.KEY_CODES) return false
        // Re-checked here as well as pushed by the controller: the input socket can appear between two
        // status reports, and a key pressed in that gap must not be dropped silently.
        mediaKeys.ready = keysReady && mediaKeysEnabled
        val down = when (event.action) {
            KeyEvent.ACTION_DOWN -> true
            KeyEvent.ACTION_UP -> false
            else -> return false
        }
        val result = mediaKeys.onKey(event.keyCode, down, event.repeatCount, event.eventTime)
        if (event.repeatCount == 0) {
            appendLog(
                "keys: ${HiCarMediaKeyForwarder.label(event.keyCode)} " +
                    "${if (down) "down" else "up"} from $source; ${result.note}",
            )
        }
        deliverKeys(result)
        return result.handled
    }

    private fun deliverKeys(result: HiCarMediaKeyForwarder.Result) {
        if (result.keys.isEmpty()) return
        val active = controller
        for (key in result.keys) {
            val sent = active?.sendMediaKey(key.code, key.down) == true
            if (!sent) {
                appendLog(
                    "keys: ${HiCarMediaKeyForwarder.label(key.code)} " +
                        "${if (key.down) "down" else "up"} was not sent; no input channel this session",
                )
            }
        }
    }

    /**
     * Keeps the media-button session in step with the two things it depends on.
     *
     * It exists only while keys are usable **and** the speaker holds media focus: without focus some
     * other app owns the unit's media buttons, and a session of ours would take them from it.
     */
    private fun updateMediaKeySession() {
        val available = keysReady && mediaKeysEnabled
        mediaKeys.ready = available
        val want = available && mediaFocus
        val open = mediaKeySession
        if (want && open == null) {
            mediaKeySession = runCatching { HiCarMediaKeySession(this, KEY_SESSION_TAG, keySessionListener) }
                .onFailure {
                    appendLog(
                        "keys: no media-button session (${it.javaClass.simpleName}); " +
                            "wheel keys work only while the receiver is on screen",
                    )
                }
                .getOrNull()
            if (mediaKeySession != null) {
                appendLog("keys: media-button session open; wheel keys reach the phone in the background too")
            }
        } else if (!want && open != null) {
            closeMediaKeySession(if (!available) "keys unavailable" else "media focus released")
        }
    }

    private fun closeMediaKeySession(why: String) {
        val open = mediaKeySession
        mediaKeySession = null
        mediaKeys.ready = false
        if (open == null) return
        runCatching { open.close() }
        appendLog("keys: media-button session closed ($why); the wheel belongs to the car again")
    }

    private val keySessionListener = object : HiCarMediaKeySession.Listener {
        override fun onMediaKey(event: KeyEvent): Boolean = handleMediaKey(event, "media session")

        override fun onCommand(command: HiCarMediaKeyForwarder.Command) {
            val result = mediaKeys.onCommand(command)
            appendLog(
                "keys: ${HiCarMediaKeyForwarder.label(command.code)} command from the media session; " +
                    result.note,
            )
            deliverKeys(result)
        }
    }

    /** Persists the wheel switch and applies it immediately, session included. */
    private fun applyOverlaySetting(enabled: Boolean) {
        overlayAlwaysShow = enabled
        HiCarOverlaySettings.save(this, enabled)
        // A pinned overlay is always there, so a stale "tapped out" flag must not leave the
        // temporary reminder on a page that is no longer temporary.
        if (enabled) overlayPeeked = false
        appendLog(
            "overlay: ${if (enabled) "always shown" else "hidden; the bottom edge calls it out"}",
        )
    }

    /**
     * The strip is not tied to the overlay switch: this is a setting for a unit that has already
     * been tuned, so closing both doors has to be possible. With the overlay hidden and the strip
     * closed, the picture carries no control at all and the system Back key leaves the session.
     */
    private fun applyEdgeSetting(enabled: Boolean) {
        overlayEdge = enabled
        HiCarOverlaySettings.saveEdge(this, enabled)
        if (!enabled) overlayPeeked = false
        appendLog(
            "overlay: the bottom edge ${if (enabled) "calls the overlay out when it is hidden" else "is left to the phone"}",
        )
    }

    private fun applyMediaKeysSetting(enabled: Boolean) {
        mediaKeysEnabled = enabled
        HiCarKeySettings.setMediaKeysEnabled(this, enabled)
        appendLog("keys: steering wheel forwarding ${if (enabled) "on" else "off"}")
        updateMediaKeySession()
    }

    private fun appendLog(line: String) {
        // Dropped before it costs anything: at the normal level the per-message traffic never reaches
        // logcat, the two lists, or the snapshot that repaints a page reading them. See
        // `HiCarLogPolicy` for which lines those are and why.
        if (!HiCarLogPolicy.keeps(line, logLevel, lastLogged)) return
        lastLogged = line
        // Mirrored into logcat: on a head unit with adb, `adb logcat -s HiCar` shows the same lines
        // live, and the export file is no longer the only way to read a failed attempt. The tag is
        // short on purpose — logcat truncates tags over 23 characters on older platforms.
        Log.i(LOG_TAG, line)
        // The list is capped: a reconnect loop must not grow without bound on a head unit.
        if (log.size >= MAX_LOG_LINES) log.removeAt(0)
        log.add(line)
        // The exported history is capped separately and much higher, because the line that explains
        // a failure is often far above the last two hundred.
        if (history.size >= MAX_HISTORY_LINES) {
            history.removeAt(0)
            droppedFromHistory++
        }
        history.add(line)
    }

    private fun clearLog() {
        log.clear()
        lastLogged = null
        // An explicit clear is a request for a clean export as well; the pairing reset below only
        // clears the screen, because the earlier lines still explain the new code.
        history.clear()
        droppedFromHistory = 0
    }

    /**
     * Writes the session log to a file the driver can retrieve.
     *
     * Storage order is the app's existing diagnostic one (Downloads/HiPlay through MediaStore, then
     * the public folder, then app-specific external storage, then internal), so this screen gains no
     * new permission and no document-picker dependency.
     */
    private fun exportLog() {
        if (exporting) return
        exporting = true
        exportUri = null
        exportNotice = getString(R.string.export_saving)
        val report = buildReportText()
        val fileName = logFileName()
        val context = applicationContext
        Thread({
            val outcome = runCatching { DiagnosticExportStore.saveWithoutPicker(context, fileName, report) }
            runOnUiThread {
                exporting = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                outcome.fold(
                    onSuccess = { saved ->
                        exportUri = saved.uri
                        exportNotice = when {
                            saved.savedInApp -> getString(R.string.export_saved_private)
                            saved.savedPath != null -> getString(R.string.export_saved_path, saved.savedPath.orEmpty())
                            else -> getString(R.string.export_saved_downloads, fileName)
                        }
                        appendLog("Log exported")
                    },
                    onFailure = { failure ->
                        exportNotice = getString(R.string.export_failed, failure.javaClass.simpleName)
                        appendLog("Log export failed: ${failure.message ?: failure.javaClass.simpleName}")
                    },
                )
            }
        }, "hicar-log-export").start()
    }

    private fun shareLog() {
        val uri = exportUri ?: return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("HiCar log", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(Intent.createChooser(intent, getString(R.string.share_chooser))) }
            .onFailure {
                // Head units often have no share target; the file is already saved either way.
                exportNotice = getString(R.string.export_no_app)
            }
    }

    private fun logFileName(): String =
        "hicar-log-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.txt"

    /** Collects the device facts the exported report needs; the text itself lives in HiCarLogReport.kt. */
    private fun buildReportText(): String {
        val packageInfo = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull()
        return hicarLogReport(
            environment = HiCarLogEnvironment(
                generated = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date()),
                applicationId = packageName,
                versionName = packageInfo?.versionName ?: "?",
                // longVersionCode needs API 28 and minSdk here is 24.
                versionCode = packageInfo?.let { PackageInfoCompat.getLongVersionCode(it) } ?: 0L,
                androidRelease = Build.VERSION.RELEASE,
                sdkInt = Build.VERSION.SDK_INT,
                manufacturer = Build.MANUFACTURER,
                deviceModel = Build.MODEL,
                advertisedModel = model,
                identity = identity(),
                connectionCode = pin,
                running = running,
                status = statusLine(),
                // Collected at export time so the file always reflects the device as it is now, not
                // as it was when the screen was opened.
                audit = runCatching { HiCarDeviceAudit.collect(this) }.getOrDefault(emptyList()),
            ),
            lines = history.toList(),
            droppedLines = droppedFromHistory,
        )
    }

    /**
     * Everything the chain needs, not only Bluetooth.
     *
     * The access point is a Wi-Fi Direct group because HiCar wants 5 GHz (LocalOnlyHotspot cannot be
     * asked for a band before Android 13). Wi-Fi Direct on API 31 is gated by location access, and on
     * API 33+ by NEARBY_WIFI_DEVICES, so both cases are requested up front.
     */
    private fun requiredPermissions(): List<String> {
        // The Bluetooth half is version-dependent and lives in one place: on Android 11 and below
        // the API-31 names do not exist, and asking for them only produces a permanent DENIED.
        val needed = HiCarPermissions.runtimeRequests(Build.VERSION.SDK_INT).toMutableList()
        if (Build.VERSION.SDK_INT >= 33) {
            needed += Manifest.permission.NEARBY_WIFI_DEVICES
        }
        // Up to Android 12L the access point is gated on Location, and on 12/12L the Bluetooth
        // runtime names above do not include it — asking only for those leaves Wi-Fi Direct and
        // LocalOnlyHotspot unopenable without a dialog ever being shown for the missing grant.
        if (Build.VERSION.SDK_INT < 33) {
            needed += Manifest.permission.ACCESS_FINE_LOCATION
        }
        return needed.distinct()
    }

    /**
     * Records an uncaught exception before the process dies, once.
     *
     * A static guard keeps a second instance (or a recreated activity) from stacking handlers, which
     * would record the same crash several times.
     */
    private fun installCrashRecorder() {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, failure ->
            HiCarCrashRecord.record(
                this,
                failure,
                SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()),
            )
            previous?.uncaughtException(thread, failure)
        }
    }

    private val bluetoothAdapter: BluetoothAdapter?
        get() = getSystemService(BluetoothManager::class.java)?.adapter

    private fun missingPermissions(): Array<String> = requiredPermissions()
        .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        .toTypedArray()

    /**
     * Issues a new six-digit code and forgets the stored trust.
     *
     * The code is only meaningful together with the key material in `files/hicar-huks`: keeping the
     * old store would leave the phone paired to a code this screen no longer shows.
     */
    private fun resetPairing() {
        if (running) stopReceiver()
        val store = getDir("hicar-huks", MODE_PRIVATE)
        store.listFiles()?.forEach { file -> file.delete() }
        pin = String.format(Locale.ROOT, "%06d", java.security.SecureRandom().nextInt(1_000_000))
        getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit().putString(KEY_PIN, pin).apply()
        log.clear()
        appendLog("Pairing reset: new code $pin, stored trust removed")
    }

    private fun storedPin(): String {
        val preferences = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
        preferences.getString(KEY_PIN, null)?.takeIf { PIN_PATTERN.matches(it) }?.let { return it }
        // Locale.ROOT on purpose: a locale with its own numbering system (Arabic-Indic, for one) would
        // render the code as non-ASCII digits, and the phone compares the six ASCII digits it was sent.
        val generated = String.format(Locale.ROOT, "%06d", java.security.SecureRandom().nextInt(1_000_000))
        preferences.edit().putString(KEY_PIN, generated).apply()
        return generated
    }

    /**
     * The advertised model id, remembered across restarts.
     *
     * `00040A04` is the default rather than something to be re-entered: a Mate 80 prompts on that
     * value and stays silent on this install's own random id, so defaulting to the random one meant
     * every fresh launch advertised a device no phone has ever seen.
     */
    private fun storedMicrophone(): Boolean =
        getSharedPreferences(PREFERENCES, MODE_PRIVATE).getBoolean(KEY_MICROPHONE, false)

    private fun rememberMicrophone(enabled: Boolean) {
        getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit().putBoolean(KEY_MICROPHONE, enabled).apply()
    }

    private fun storedModel(): String {
        val preferences = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
        preferences.getString(KEY_MODEL, null)?.takeIf { MODEL_PATTERN.matches(it) }?.let { return it }
        preferences.edit().putString(KEY_MODEL, TEST_MODEL).apply()
        return TEST_MODEL
    }

    private fun rememberModel(value: String) {
        getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit().putString(KEY_MODEL, value).apply()
    }

    /**
     * The identity the phone sees; derived from this installation, not a Huawei credential.
     *
     * An override wins once [rotateIdentity] has been pressed: the peer stores its trust against
     * this string, so a car that presents a different one is a car the phone has never paired with —
     * which is the only way to get back to a first-time bind when the phone's record is stale and
     * ours is gone. See 7.34 in `docs/HICAR_MIGRATION.md`.
     */
    private fun identity(): String = storedIdentity() ?: derivedIdentity()

    /**
     * The identity this build has *written down*, or null when nothing is saved yet.
     *
     * Deliberately not [identity]: that one falls back to deriving on the fly, which looks identical
     * on screen but is not what a phone was given last time. Comparing against a live derivation
     * would call an unsaved identity "already applied" and leave the old string in the preferences.
     */
    private fun storedIdentity(): String? =
        getSharedPreferences(PREFERENCES, MODE_PRIVATE)
            .getString(KEY_IDENTITY, null)
            ?.takeIf { IDENTITY_PATTERN.matches(it) }

    /**
     * The identity a phone will key its stored trust against.
     *
     * The car id is not arbitrary: it is the same 64-character upper-case hex the head unit's own
     * SDK produces, `SHA-256(model + bluetooth address without separators)`. A phone rebuilds the
     * signed message from the car id in its own device record, so a car presenting any other shape
     * binds fine and then fails every reconnect with `HC_VERIFY_PROOF_FAILED` - the same code a
     * wrong key gives, which is why it reads as a key-store fault. See 7.48.
     *
     * The address is asked for rather than read: `BluetoothAdapter.getAddress` returns a constant
     * to apps, the per-interface files under sys/class/net are not readable from an app uid, and
     * `bluetooth_address` in secure settings needs `BLUETOOTH_PRIVILEGED`. Without it the older
     * ANDROID_ID derivation still applies, so a build never told the address keeps working.
     */
    private fun derivedIdentity(): String {
        val mac = btAddress.uppercase()
        if (BLUETOOTH_PATTERN.matches(mac)) {
            return derivedIdentityFrom(model, mac)
        }
        val seed = Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID).orEmpty()
        val digest = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray())
        return digest.copyOf(8).joinToString("") { "%02X".format(it) }
    }

    private fun derivedIdentityFrom(model: String, mac: String): String {
        val seed = model.uppercase() + mac.replace(":", "")
        val digest = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray(Charsets.US_ASCII))
        return digest.joinToString("") { "%02X".format(it) }
    }

    /**
     * Derives and stores the identity, saying what it costs.
     *
     * A new identity is a new car as far as the phone is concerned: the trust it holds is keyed
     * against the old string, so the next connection is a first-time bind (it asks for the code
     * again) and the stale record has to be deleted on the phone or it keeps answering for the id
     * this head unit no longer presents.
     */
    private fun applyBluetoothIdentity() {
        val mac = btAddress.uppercase()
        if (!BLUETOOTH_PATTERN.matches(mac)) {
            appendLog("A Bluetooth address looks like 98:BB:1E:67:87:ED - $mac does not")
            return
        }
        rememberBluetoothAddress(mac)
        val next = derivedIdentityFrom(model, mac)
        val current = getSharedPreferences(PREFERENCES, MODE_PRIVATE).getString(KEY_IDENTITY, null)
        if (next == current) {
            appendLog("Identity is already what this address derives: $next")
            return
        }
        if (running) stopReceiver()
        getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit().putString(KEY_IDENTITY, next).apply()
        appendLog("Identity from $model + $mac:")
        appendLog("  $next")
        appendLog("This car is new to the phone now: delete it in HiCar, then pair once.")
    }

    private fun storedBluetoothAddress(): String =
        getSharedPreferences(PREFERENCES, MODE_PRIVATE).getString(KEY_BLUETOOTH_ADDRESS, "").orEmpty()

    private fun rememberBluetoothAddress(value: String) {
        getSharedPreferences(PREFERENCES, MODE_PRIVATE)
            .edit().putString(KEY_BLUETOOTH_ADDRESS, value).apply()
    }

    /**
     * Presents this install as a different car.
     *
     * The phone proved it still holds trust for the identity we used before (it asked to
     * authenticate, not to bind, and rejected our proof), while Reset pairing had already wiped our
     * half. Neither side can rebuild the other's, so the cheaper way out is to stop being that peer:
     * a new identity is a car the phone has no record of, and the next attempt is a plain first-time
     * bind that asks for the code on screen.
     */
    private fun rotateIdentity() {
        if (running) stopReceiver()
        // 32 bytes, so the string has the same 64-character shape the derivation produces. A shorter
        // random id is a shape no part of this protocol uses, and a phone that binds against it will
        // answer every later authenticate with 17 - the very trap 7.48 describes.
        val next = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
            .joinToString("") { "%02X".format(it) }
        getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit().putString(KEY_IDENTITY, next).apply()
        appendLog("Identity rotated: $next (this car looks new to the phone; press Start, then pair once)")
    }

    /** Eight hexadecimal digits for the 0xFDEE payload; an experiment id, not a certified model. */
    private fun experimentalModel(): String =
        identity().take(8).uppercase().padEnd(8, '0')

    /**
     * The window the phone's picture lands in.
     *
     * `AndroidView` rather than a Compose canvas: the decoder writes into a `SurfaceTexture`, and a
     * `TextureView` is the one way to show that texture without copying frames through the GPU
     * pipeline. Touches are handled by the view itself so `MotionEvent` coordinates — not Compose
     * pointer positions — are what gets mapped into the phone's picture space, which is only correct
     * because the view is exactly the picture ([FitVideo] sizes it that way, never stretching it).
     */
    @Composable
    private fun VideoSurface(modifier: Modifier = Modifier) {
        AndroidView(
            factory = { context ->
                TextureView(context).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                            videoView = this@apply
                            videoTexture = texture
                            attachVideo()
                        }

                        override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit

                        override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                            // The decoder owns its texture: releasing it here would leave the next
                            // frame with nowhere to go. Only a texture this side never took is
                            // handed back to the view.
                            val owned = controller?.videoSink()?.detach(texture) == true
                            videoView = null
                            videoTexture = null
                            return !owned
                        }

                        override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                    }
                    setOnTouchListener { view, event -> videoTouch(view, event) }
                }.also { videoView = it }
            },
            modifier = modifier,
        )
    }

    private companion object {
        const val MAX_LOG_LINES = 200
        const val MAX_HISTORY_LINES = 5_000

        /** `adb logcat -s HiCar` on a head unit: short, and stable across sessions. */
        const val LOG_TAG = "HiCar"

        /**
         * How long a start may wait for the first layout before it goes ahead anyway.
         *
         * One frame is the normal case; this only covers a window that never lays out, where the old
         * panel-based estimate is still better than never starting.
         */
        const val LAYOUT_GRACE_MILLIS = 400L

        /**
         * How long Stop gets to release the adapter and listeners before Start runs again.
         *
         * The reference receiver's own reconnect path waits about this long; starting immediately
         * lands while the previous round's sockets are still closing.
         */
        const val RESTART_DELAY_MILLIS = 1_200L

        /**
         * The model id a real phone prompts on.
         *
         * It came from the reference receiver as a test vector, but it is no longer unverified: with
         * this value a Mate 80 Pro Max shows its HiCar prompt and dials, and with this install's own
         * random id the same phone stays silent. That is why it is the default.
         */
        const val TEST_MODEL = "00040A04"
        const val PREFERENCES = "hicar-receiver"
        const val KEY_PIN = "connection_code"
        const val KEY_MODEL = "advertised_model"
        const val KEY_MICROPHONE = "microphone_enabled"

        /** Android key codes sent over UIBC; the phone only accepts these two. */
        const val KEY_HOME = 3
        const val KEY_BACK = 4
        /** MediaSession tag; appears in `dumpsys media_session` next to the car's own players. */
        const val KEY_SESSION_TAG = "HiCar"

        const val KEY_IDENTITY = "local_identity"
        const val KEY_BLUETOOTH_ADDRESS = "bluetooth_address"
        val PIN_PATTERN = Regex("[0-9]{6}")
        val MODEL_PATTERN = Regex("[0-9A-F]{8}")

        /** Six colon-separated hex pairs, the only shape a Bluetooth address is written in. */
        val BLUETOOTH_PATTERN = Regex("[0-9A-F]{2}(:[0-9A-F]{2}){5}")

        /**
         * 16 or 64 upper-case hex characters.
         *
         * 64 is the shape the car's own HiCar SDK uses: `com.huawei.hicarsdk.DeviceId` formats
         * `byte2HexFormatted` for a 32-byte id and its `DEFAULT_DEVICE_ID` placeholder is exactly
         * 64 characters, the same length a phone reports. The 16-character form is kept because
         * every build before 7.48 advertised it.
         */
        val IDENTITY_PATTERN = Regex("[0-9a-fA-F]{16}|[0-9a-fA-F]{64}")

        /** The longest value the system accepts; bring-up sessions are short anyway. */
        const val DISCOVERABLE_SECONDS = 300

        /** Static: an activity recreated by a configuration change must not wrap the handler twice. */
        @Volatile private var crashHandlerInstalled = false
    }
}
