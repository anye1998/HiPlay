package com.shilapi.xcertplay.hicar

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The words the log uses for a phone's USB interface set.
 *
 * The 2026-12-10 22:02 log called `06/01/01` + `08/06/50` "vendor-specific". It was a phone in its
 * ordinary file-transfer mode, and the word sent the reader looking for a protocol it never spoke.
 */
class HiCarPortLayoutTest {

    @Test
    fun ncmIsNamedByItsControlInterface() {
        assertEquals(
            "CDC-NCM",
            HiCarPortLayout.describe(listOf(2 to 13, 10 to 0, 10 to 0)),
        )
    }

    @Test
    fun rndisIsNamedSoTheNextReaderDoesNotThinkTheSwitchFailed() {
        val text = HiCarPortLayout.describe(listOf(0xE0 to 1, 10 to 0))
        assertEquals("RNDIS (wireless-controller class), which this driver cannot carry", text)
    }

    @Test
    fun cdcWithoutTheNcmSubclassIsSaidToBeCdc() {
        assertEquals(
            "CDC but not NCM (no subclass 0x0d interface)",
            HiCarPortLayout.describe(listOf(2 to 2, 10 to 0)),
        )
    }

    @Test
    fun cdcDataWithoutAControlInterfaceIsSaidToBeThat() {
        assertEquals(
            "CDC data only, no control interface",
            HiCarPortLayout.describe(listOf(10 to 0)),
        )
    }

    @Test
    fun thePhonesOrdinaryUsbModeIsNamedAsWhatItIs() {
        // 06/01/01 is PTP, 08/06/50 is mass storage: the phone in its normal mode, not switched.
        assertEquals(
            "PTP and mass storage (the phone's normal USB mode, not switched)",
            HiCarPortLayout.describe(listOf(6 to 1, 8 to 6)),
        )
    }

    @Test
    fun ptpAloneAndMassStorageAloneAreSaidSeparately() {
        assertEquals("PTP only (camera or file transfer)", HiCarPortLayout.describe(listOf(6 to 1)))
        assertEquals("mass storage only", HiCarPortLayout.describe(listOf(8 to 6)))
    }

    @Test
    fun aVendorClassIsTheOnlyThingCalledVendorSpecific() {
        assertEquals("vendor-specific", HiCarPortLayout.describe(listOf(0xFF to 0x42)))
    }

    @Test
    fun anEmptyInterfaceListIsNotCalledVendorSpecific() {
        assertEquals("no interfaces", HiCarPortLayout.describe(emptyList()))
    }

    @Test
    fun anUnknownClassIsPrintedAsNumbersRatherThanGuessed() {
        assertEquals("classes 5/1", HiCarPortLayout.describe(listOf(5 to 1)))
    }
}
