package com.shilapi.xcertplay

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import com.shilapi.xcertplay.hicar.HiCarAudioSettings
import com.shilapi.xcertplay.hicar.HiCarSpeedStatus
import com.shilapi.xcertplay.hicar.HiCarSpeedVolumeSettings
import com.shilapi.xcertplay.hicar.HiCarVideoSettings
import com.shilapi.xcertplay.hicar.HiCarWindowMode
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
    fun theSheetDrawsWithTheCurveOnAndOffAndTheOverlayEitherWay() {
        for (enabled in listOf(true, false)) {
            for (overlay in listOf(false, true)) {
                assertTrue(
                    "the sheet must compose with the curve ${if (enabled) "on" else "off"} " +
                        "and the overlay ${if (overlay) "pinned" else "hidden"}",
                    draws(enabled, overlay),
                )
            }
        }
    }

    private fun draws(enabled: Boolean, overlay: Boolean): Boolean {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) { Sheet(enabled, overlay) }
        }
        ShadowLooper.idleMainLooper()
        return true
    }

    @Composable
    private fun Sheet(curveEnabled: Boolean, overlay: Boolean) {
        HiCarSettingsScreen(
            windowMode = HiCarWindowMode.FULLSCREEN,
            onWindowMode = {},
            overlay = overlay,
            onOverlay = {},
            edge = !overlay,
            onEdge = {},
            inSession = true,
            onReapplyDisplay = {},
            speed = HiCarSpeedVolumeSettings(enabled = curveEnabled),
            onSpeed = {},
            speedStatus = HiCarSpeedStatus(
                running = true,
                source = HiCarSpeedStatus.Source.VEHICLE,
                speedKmh = 82.4,
                gainDb = 5.4,
                vehicleAvailable = true,
            ),
            mediaKeys = true,
            onMediaKeys = {},
            video = HiCarVideoSettings(),
            onVideo = {},
            audio = HiCarAudioSettings(),
            onAudio = {},
            onPreviewMedia = {},
            onPreviewNavigation = {},
            onClose = {},
            connection = {},
            diagnostics = {},
        )
    }
}
