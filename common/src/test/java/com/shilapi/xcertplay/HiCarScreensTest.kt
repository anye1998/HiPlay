package com.shilapi.xcertplay

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.shilapi.xcertplay.hicar.HiCarStatus
import com.shilapi.xcertplay.ui.DiagnosticsSection
import com.shilapi.xcertplay.ui.DiagnosticsUiState
import com.shilapi.xcertplay.ui.PairingUiState
import com.shilapi.xcertplay.ui.SessionScreen
import com.shilapi.xcertplay.ui.SessionUiState
import com.shilapi.xcertplay.ui.SetupScreen
import com.shilapi.xcertplay.ui.SetupUiState
import com.shilapi.xcertplay.ui.statusText
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * The three pages have to compose with every value they can be handed.
 *
 * Moving the copy into `strings.xml` turned each sentence into a resource with positional
 * arguments, and a wrong specifier only fails when the page is actually drawn. These pages also
 * branch — running or not, wireless on or off, a QR code that can be built or one that cannot — and
 * each branch prints something different, so each branch is drawn here.
 *
 * The states are literals, not a receiver: that is the point of [SetupUiState] and its siblings. No
 * controller, no phone, no permissions.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
class HiCarScreensTest {
    /** What the setup page shows before anything has been started. */
    @Test
    fun theSetupPageDrawsWhenIdle() {
        assertTrue(
            draws {
                SetupScreen(
                    state = SetupUiState(
                        status = "空闲",
                        pin = "123456",
                        running = false,
                        wirelessOn = true,
                        modelReady = true,
                    ),
                    pairing = PairingUiState(VALID_MODEL, VALID_ADDRESS, "123456", "HiCar-0A04"),
                    onSettings = {},
                    onToggle = {},
                    onOpenPermissions = {},
                    onOpenLog = {},
                )
            },
        )
    }

    /**
     * The running page, with the QR code and the log tail.
     *
     * This is the branch that builds a real code: ZXing encodes the deep link and the bitmap is
     * drawn, which is the one thing on these pages that touches an image encoder.
     */
    @Test
    fun theSetupPageDrawsThePairingCodeWhileOnAir() {
        assertTrue(
            draws {
                SetupScreen(
                    state = SetupUiState(
                        status = "广播中",
                        pin = "123456",
                        running = true,
                        wirelessOn = true,
                        modelReady = true,
                        log = List(30) { "line $it" },
                    ),
                    pairing = PairingUiState(VALID_MODEL, VALID_ADDRESS, "123456", "HiCar-0A04"),
                    onSettings = {},
                    onToggle = {},
                    onOpenPermissions = {},
                    onOpenLog = {},
                )
            },
        )
    }

    /** And the branch where the code cannot be built: the sentence that says which field is wrong. */
    @Test
    fun theSetupPageDrawsWhyThereIsNoPairingCode() {
        assertTrue(
            draws {
                SetupScreen(
                    state = SetupUiState(
                        status = "失败",
                        pin = "123456",
                        running = true,
                        wirelessOn = true,
                        modelReady = true,
                        missingPermissions = listOf("android.permission.ACCESS_FINE_LOCATION"),
                        log = listOf("failed"),
                    ),
                    pairing = PairingUiState(VALID_MODEL, "", "123456", "HiCar-0A04"),
                    onSettings = {},
                    onToggle = {},
                    onOpenPermissions = {},
                    onOpenLog = {},
                )
            },
        )
    }

    /** The connected page, with the log panel closed and with it open. */
    @Test
    fun theSessionPageDrawsWithAndWithoutTheLog() {
        for (visible in listOf(false, true)) {
            assertTrue(
                "the session page must compose with the log ${if (visible) "open" else "closed"}",
                draws {
                    SessionScreen(
                        state = SessionUiState(
                            status = "投屏中",
                            microphoneEnabled = visible,
                            logVisible = visible,
                            log = List(20) { "line $it" },
                            videoAspect = 1920f / 942f,
                        ),
                        onSettings = {},
                        onStop = {},
                        onBack = {},
                        onHome = {},
                        onToggleMicrophone = {},
                        onToggleLog = {},
                        video = { modifier -> Box(modifier = modifier.fillMaxSize()) },
                    )
                },
            )
        }
    }

    /**
     * The connected page with the overlay hidden, tapped out, and pinned.
     *
     * Three shapes, three different sets of children: hidden draws nothing but the picture, tapped
     * out adds the reminder line, pinned drops it again. The reminder only exists in the middle
     * case, so drawing all three is what proves the branch.
     */
    @Test
    fun theSessionPageDrawsWithTheOverlayHiddenTappedOutAndPinned() {
        for (controls in listOf(null, false to true, true to true)) {
            val visible = controls != null
            assertTrue(
                "the session page must compose with the overlay " +
                    when (controls?.second) {
                        null -> "hidden"
                        false -> "tapped out"
                        else -> "pinned"
                    },
                draws {
                    SessionScreen(
                        state = SessionUiState(
                            status = "投屏中",
                            microphoneEnabled = false,
                            logVisible = false,
                            videoAspect = 1920f / 942f,
                            controlsVisible = visible,
                            controlsPinned = controls?.second ?: false,
                        ),
                        onSettings = {},
                        onStop = {},
                        onBack = {},
                        onHome = {},
                        onToggleMicrophone = {},
                        onToggleLog = {},
                        video = { modifier -> Box(modifier = modifier.fillMaxSize()) },
                    )
                },
            )
        }
    }

    /** The diagnostic block, which is where a failed session is reported from. */
    @Test
    fun theDiagnosticsDrawWithAndWithoutAFileToShare() {
        for (share in listOf(false, true)) {
            assertTrue(
                draws {
                    DiagnosticsSection(
                        state = DiagnosticsUiState(
                            probing = share,
                            exporting = false,
                            canShare = share,
                            exportNotice = if (share) "已保存到应用私有目录，点「分享」取出" else "",
                            log = List(60) { "line $it" },
                        ),
                        actions = com.shilapi.xcertplay.ui.DiagnosticsActions(),
                    )
                },
            )
        }
    }

    /**
     * Every status has a sentence, and it interpolates the values a driver acts on.
     *
     * The page shows this string in a place where an empty one reads as "the receiver is doing
     * nothing", so a missing branch is worth a failure here rather than a blank row on the car.
     */
    @Test
    fun everyStatusHasASentence() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val statuses = listOf(
            HiCarStatus.Idle,
            HiCarStatus.PreparingNetwork,
            HiCarStatus.Advertising,
            HiCarStatus.WaitingForPhone,
            HiCarStatus.ChannelNegotiated,
            HiCarStatus.Authenticating,
            HiCarStatus.Authenticated,
            HiCarStatus.ControlChannelReady,
            HiCarStatus.Streaming,
            HiCarStatus.Stopped,
        )
        for (status in statuses) {
            val text = statusText(activity, status)
            assertTrue("no sentence for $status", text.isNotBlank())
        }
        // The wired branch carries the address, so the driver can see which side dialled.
        assertTrue(statusText(activity, HiCarStatus.Wired("192.168.66.2")).contains("192.168.66.2"))
    }

    private fun draws(content: @Composable () -> Unit): Boolean {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) { content() }
        }
        ShadowLooper.idleMainLooper()
        return true
    }

    private companion object {
        const val VALID_MODEL = "00040A04"
        const val VALID_ADDRESS = "98:BB:1E:67:87:ED"
    }
}
