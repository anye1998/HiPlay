package com.shilapi.xcertplay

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
 * The two overlay switches are independent, and both are remembered.
 *
 * They describe a unit, not a session: a driver sets them before the phone connects, and a driver
 * who has finished tuning may want neither. That only holds if turning one off leaves the other
 * exactly as it was — which is what this pins, after an earlier build tied them together and forced
 * the overlay back on when the strip was closed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
class HiCarOverlaySettingsTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun `a fresh unit draws no chrome and keeps the bottom edge`() {
        assertFalse(HiCarOverlaySettings.alwaysShow(context))
        assertTrue(HiCarOverlaySettings.edgeEnabled(context))
    }

    @Test
    fun `closing the bottom edge does not turn the overlay on`() {
        HiCarOverlaySettings.saveEdge(context, false)
        assertFalse(HiCarOverlaySettings.alwaysShow(context))
        assertFalse(HiCarOverlaySettings.edgeEnabled(context))
    }

    @Test
    fun `showing the overlay does not reopen the bottom edge`() {
        HiCarOverlaySettings.saveEdge(context, false)
        HiCarOverlaySettings.save(context, true)
        assertTrue(HiCarOverlaySettings.alwaysShow(context))
        assertFalse("the strip is its own switch", HiCarOverlaySettings.edgeEnabled(context))
    }

    @Test
    fun `both can be closed, which is the tuned state`() {
        HiCarOverlaySettings.save(context, false)
        HiCarOverlaySettings.saveEdge(context, false)
        assertFalse(HiCarOverlaySettings.alwaysShow(context))
        assertFalse(HiCarOverlaySettings.edgeEnabled(context))
    }

    @Test
    fun `each switch keeps its own value across a reload`() {
        HiCarOverlaySettings.save(context, true)
        HiCarOverlaySettings.saveEdge(context, false)
        // Read through a fresh lookup, as the next launch does.
        assertEquals(true, HiCarOverlaySettings.alwaysShow(context))
        assertEquals(false, HiCarOverlaySettings.edgeEnabled(context))
    }
}
