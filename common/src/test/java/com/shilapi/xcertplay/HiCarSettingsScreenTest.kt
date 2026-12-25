package com.shilapi.xcertplay

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import com.shilapi.xcertplay.hicar.HiCarAudioSettings
import com.shilapi.xcertplay.hicar.HiCarSpeedProbe
import com.shilapi.xcertplay.hicar.HiCarSpeedStatus
import com.shilapi.xcertplay.hicar.HiCarSpeedVolumeSettings
import com.shilapi.xcertplay.hicar.HiCarVideoSettings
import com.shilapi.xcertplay.hicar.HiCarWindowMode
import com.shilapi.xcertplay.hud.BydAdbAccess
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * The settings sheet has to compose with every value it formats.
 *
 * After the copy moved into `strings.xml`, each of those sentences is a resource with positional
 * arguments, and a wrong specifier (`%1$d` handed a `Double`, a missing argument) only fails when
 * the sheet is actually drawn — which on a head unit means it fails in front of the driver. This
 * test draws the whole sheet in both speed-volume states, so every format string is executed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
class HiCarSettingsScreenTest {
    @Test
    fun everyPaneDrawsWithTheCurveOnAndOff() {
        for (enabled in listOf(true, false)) {
            for (section in SettingsSection.entries) {
                assertTrue(
                    "the ${section.name} pane must compose with the curve " +
                        if (enabled) "on" else "off",
                    draws(enabled, section),
                )
            }
        }
    }

    private fun draws(enabled: Boolean, section: SettingsSection): Boolean {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) { Sheet(enabled, section) }
        }
        ShadowLooper.idleMainLooper()
        return true
    }

    /**
     * The sound overview draws the same two silences as the detail page.
     *
     * The summary line under the card kept printing `0 km/h，来源 无` out of a session after the
     * detail card had stopped, which is the reading this whole change was about. Draw every
     * combination of running / in-session so both sentences are formatted at least once.
     */
    @Test
    fun theSoundOverviewDrawsBothSilencesAndTheLiveLine() {
        for (running in listOf(true, false)) {
            for (inSession in listOf(true, false)) {
                val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
                activity.setContent {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        Sheet(
                            curveEnabled = running,
                            section = SettingsSection.AUDIO,
                            running = running,
                            inSession = inSession,
                        )
                    }
                }
                ShadowLooper.idleMainLooper()
            }
        }
    }

    /**
     * The detail page draws in both states, and with the curve off it is not reduced to a summary.
     *
     * That reduction was the bug this test exists for: with the master switch off (its default) the
     * page showed one sentence and nothing else, so "there is no guidance option here" was the only
     * reading a driver could get. The lanes are a page of their own now; this only proves the pane
     * still composes when the curve is off, which is the state it was never drawn in before.
     */
    @Test
    fun theSpeedDetailPageDrawsWithTheCurveOff() {
        for (enabled in listOf(true, false)) {
            // Both silences have their own sentence now: out of a session the reading does not exist
            // at all, in one it means the master switch or the audio path. Each has to compose.
            for (inSession in listOf(true, false)) {
                val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
                activity.setContent {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        SpeedDetailPane(
                            speed = HiCarSpeedVolumeSettings(enabled = enabled),
                            status = HiCarSpeedStatus(
                                running = enabled,
                                source = HiCarSpeedStatus.Source.NONE,
                                speedKmh = 0.0,
                                gainDb = 0.0,
                            ),
                            inSession = inSession,
                            onChange = {},
                            onBack = {},
                        )
                    }
                }
                ShadowLooper.idleMainLooper()
            }
        }
    }

    /**
     * Every answer the one-shot probe can give has to draw.
     *
     * The probe's result is rendered by [SpeedProbeLines], and its sentences are resources with
     * `%1$d`, `%1$.0f` and two arguments in one string. A wrong specifier only fails when the line
     * is drawn, which on the car is in front of the driver, so each branch is drawn here.
     */
    @Test
    fun everyProbeAnswerDraws() {
        val answers = listOf(
            HiCarSpeedProbe.Result(
                vehicleKmh = 62,
                bus = BydAdbAccess.State.READY,
                location = HiCarSpeedProbe.Result.Location.STARTED,
                locationKmh = 61.4,
                millis = 1_200,
            ),
            HiCarSpeedProbe.Result(
                vehicleKmh = null,
                bus = BydAdbAccess.State.NOT_APPROVED,
                location = HiCarSpeedProbe.Result.Location.STARTED,
                locationKmh = null,
                millis = 6_000,
            ),
            HiCarSpeedProbe.Result(
                bus = BydAdbAccess.State.ADB_OFF,
                blocked = "the saved probe has no wheel-speed field",
                location = HiCarSpeedProbe.Result.Location.NO_PERMISSION,
            ),
            HiCarSpeedProbe.Result(location = HiCarSpeedProbe.Result.Location.NO_PROVIDER),
            HiCarSpeedProbe.Result(),
        )
        for (answer in answers) {
            val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
            activity.setContent {
                MaterialTheme(colorScheme = darkColorScheme()) { SpeedProbeLines(answer) }
            }
            ShadowLooper.idleMainLooper()
        }
    }

    @Composable
    private fun Sheet(
        curveEnabled: Boolean,
        section: SettingsSection,
        running: Boolean = true,
        inSession: Boolean = true,
    ) {
        HiCarSettingsScreen(
            // The loop above draws all seven panes, so one missing format string fails here rather
            // than on the car.
            section = section,
            onSection = {},
            windowMode = HiCarWindowMode.FULLSCREEN,
            onWindowMode = {},
            overlay = curveEnabled,
            onOverlay = {},
            edge = !curveEnabled,
            onEdge = {},
            inSession = inSession,
            onReapplyDisplay = {},
            speed = HiCarSpeedVolumeSettings(enabled = curveEnabled),
            onSpeed = {},
            speedStatus = HiCarSpeedStatus(
                running = running,
                source = if (running) HiCarSpeedStatus.Source.VEHICLE else HiCarSpeedStatus.Source.NONE,
                speedKmh = 82.4,
                gainDb = 5.4,
                vehicleAvailable = true,
            ),
            mediaKeys = true,
            onMediaKeys = {},
            microphone = true,
            onMicrophone = {},
            video = HiCarVideoSettings(),
            onVideo = {},
            audio = HiCarAudioSettings(),
            onAudio = {},
            onPreviewMedia = {},
            onPreviewNavigation = {},
            onClose = {},
            version = "0.2.39（58）",
            connection = {},
            diagnostics = {},
        )
    }
}
