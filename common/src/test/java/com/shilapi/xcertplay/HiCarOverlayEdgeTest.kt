package com.shilapi.xcertplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The geometry of the strip that calls a hidden overlay out.
 *
 * Two consumers depend on these numbers: the touch mapping, which must not forward the strip to the
 * phone, and the settings page, which describes it in dp. A mistake here is not a cosmetic one —
 * either the driver gets no way to reach Stop, or the phone loses the bottom of its own screen.
 */
class HiCarOverlayEdgeTest {
    @Test
    fun `the strip is 28 dp of the view, measured in its own pixels`() {
        // 288 dpi on the car: 1 dp = 1.8 px, so 28 dp is 50 px of a 941 px picture.
        assertEquals(50, HiCarOverlayEdge.stripPx(1.8f, 941))
        assertEquals(28, HiCarOverlayEdge.stripPx(1f, 941))
    }

    @Test
    fun `a short view keeps most of itself`() {
        // Never more than a quarter: on a view only 80 px tall, 50 px of strip would be most of it.
        assertEquals(20, HiCarOverlayEdge.stripPx(1.8f, 80))
        assertEquals(0, HiCarOverlayEdge.stripPx(1.8f, 0))
        assertEquals(0, HiCarOverlayEdge.stripPx(0f, 941))
    }

    @Test
    fun `the strip is the last rows of the picture and nothing above them`() {
        val height = 941
        val strip = HiCarOverlayEdge.stripPx(1.8f, height)
        assertTrue(HiCarOverlayEdge.hits(940f, height, strip))
        assertTrue(HiCarOverlayEdge.hits(891f, height, strip))
        assertFalse(HiCarOverlayEdge.hits(890f, height, strip))
        assertFalse(HiCarOverlayEdge.hits(120f, height, strip))
    }

    @Test
    fun `no strip means every touch belongs to the picture`() {
        // What the pinned overlay relies on: with no strip, the touch path is exactly the old one.
        assertFalse(HiCarOverlayEdge.hits(940f, 941, 0))
        assertFalse(HiCarOverlayEdge.hits(0f, 0, 50))
    }
}
