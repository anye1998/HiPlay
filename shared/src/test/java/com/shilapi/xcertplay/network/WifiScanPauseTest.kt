package com.shilapi.xcertplay.network

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Who is allowed to stop the head unit's own network search, and how the lease behaves.
 *
 * The HiCar receiver takes a lease while a Wi-Fi Direct group is up (a BYD unit whose client is not
 * joined anywhere scans every ten seconds and takes the single radio off the group's channel). The
 * rules that matter can be checked without a car: only Wi-Fi Direct, only on 7.1 and later, and one
 * acquire per object however often it is asked — the release turns the framework's auto-join back on,
 * so releasing more than once, or acquiring after close, would be a real defect on the car.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class WifiScanPauseTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    private class FakeControl : WifiScanPauseControl {
        var acquired = 0
        var released = 0

        override fun acquire(app: Context, owner: Any, current: () -> Boolean, log: (String) -> Unit) {
            acquired++
        }

        override fun release(app: Context, owner: Any, log: (String) -> Unit) {
            released++
        }
    }

    @Test
    fun `only a Wi-Fi Direct group on 7_1 or later takes a lease`() {
        assertTrue(WifiScanPause.eligible(WirelessHotspotBackend.WIFI_P2P, 25))
        assertTrue(WifiScanPause.eligible(WirelessHotspotBackend.WIFI_P2P, 29))
        assertFalse(WifiScanPause.eligible(WirelessHotspotBackend.WIFI_P2P, 24))
        // A local-only hotspot takes the unit's client down altogether: there is nothing to pause.
        assertFalse(WifiScanPause.eligible(WirelessHotspotBackend.LOCAL_ONLY_HOTSPOT, 29))
        assertFalse(WifiScanPause.eligible(WirelessHotspotBackend.MANUAL_HOTSPOT, 29))
        assertFalse(WifiScanPause.eligible(WirelessHotspotBackend.EXISTING_WIFI, 29))
    }

    @Test
    fun `the lease is taken once and released once`() {
        val control = FakeControl()
        val pause = WifiScanPause(context, {}, control)
        pause.pause()
        pause.pause()
        assertEquals("a second pause must not stack another lease", 1, control.acquired)
        assertEquals(0, control.released)

        pause.close()
        pause.close()
        assertEquals(1, control.released)
        assertEquals("closing is not a new acquire", 1, control.acquired)

        pause.pause()
        assertEquals("a closed pause must stay closed", 1, control.acquired)
    }
}
