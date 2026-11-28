package com.shilapi.xcertplay.hicar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The density announced to the phone.
 *
 * The numbers below are the head unit this went wrong on: a 12.8-inch 1080p panel whose ROM lays
 * apps out on a 1600-wide canvas at 240 dpi and scales the result up 1.2×. The old rule declared
 * 160 × width / 800, which pinned the layout to 800 dp and made every control about three times the
 * size of the car's own (2026-11-28, on the cable).
 */
class HiCarDisplayGeometryTest {

    private val thisCar = HiCarScreenSpec(
        panelWidth = 1920,
        panelHeight = 1080,
        logicalWidth = 1600,
        densityDpi = 240,
    )

    @Test
    fun theSizeMatchesTheCarsOwnMenus() {
        // 240 dpi on a canvas that is scaled up 1.2× is 288 dpi on the panel; the canvas here is the
        // whole panel wide, so nothing else is corrected. 1920 / 1.8 = 1066 dp, exactly what the
        // car's own 1600 px / 240 dpi layout occupies.
        val dpi = thisCar.declaredDpi(HiCarDisplaySize(1920, 942))
        assertEquals(288, dpi)
        assertEquals(1066, 1920 * 160 / dpi)
    }

    @Test
    fun aSmallerCanvasKeepsTheSameApparentSize() {
        // Half the pixels, half the density: the phone draws the same 1066 dp and the car scales the
        // picture up to the panel. This is what makes the "流畅" step a sharpness choice only.
        val dpi = thisCar.declaredDpi(HiCarDisplaySize(1280, 628))
        assertEquals(192, dpi)
        assertEquals(1066, 1280 * 160 / dpi)
    }

    @Test
    fun theDriversScaleChangesTheLayoutNotThePicture() {
        val standard = thisCar.declaredDpi(HiCarDisplaySize(1920, 942))
        val smaller = thisCar.declaredDpi(HiCarDisplaySize(1920, 942), scale = 0.8f)
        assertTrue("a smaller interface means a higher dpi", smaller > standard)
        assertEquals(360, smaller)
        assertEquals(853, 1920 * 160 / smaller)
    }

    @Test
    fun aScreenThatReportsNothingFallsBackToTheOldRule() {
        val broken = HiCarScreenSpec(0, 0, 0, 0)
        assertEquals(384, broken.declaredDpi(HiCarDisplaySize(1920, 942)))
    }

    @Test
    fun absurdInputsStillProduceADensityAPhoneWillBelieve() {
        val tiny = HiCarScreenSpec(1920, 1080, 1600, 240)
            .declaredDpi(HiCarDisplaySize(1920, 942), scale = 0.65f)
            .also { assertTrue("clamped low enough to stay usable", it <= 640) }
        assertTrue(tiny >= 120)

        val huge = HiCarScreenSpec(1920, 1080, 480, 240)
            .declaredDpi(HiCarDisplaySize(1920, 942), scale = 1.3f)
        assertTrue("clamped to a size a phone can still lay out", huge <= 640)
        assertTrue(huge >= 120)
    }

    @Test
    fun theGeometryCarriesTheDensityFactorThePhoneReads() {
        val geometry = HiCarDisplayGeometry(HiCarDisplaySize(1920, 942), 288)
        assertEquals(1.8, geometry.density, 0.0001)
        assertEquals(288, geometry.dpi)
        assertEquals(HiCarDisplaySize(1920, 942), geometry.size)
    }
}
