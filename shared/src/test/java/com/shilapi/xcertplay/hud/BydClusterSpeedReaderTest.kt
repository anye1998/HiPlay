package com.shilapi.xcertplay.hud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The saved-probe snapshot used to disable the wheel-speed read in silence.
 *
 * `BydVehicleOptions` switches the reader to the addresses a probe saved, and when that map has no
 * speed entry the reader has nothing to run. That path returned null without a log line, an error or
 * anything the settings page could show, so the only symptom was "等待轮速" forever - with adb
 * perfectly fine. These cases pin the decision down now that it reports a reason.
 */
class BydClusterSpeedReaderTest {
    @Test
    fun aSnapshotWithoutSpeedIsReportedAsTheBlocker() {
        val snapshot = capabilities(speedSupported = false)

        assertEquals(
            BydClusterSpeedReader.BLOCKED_BY_SNAPSHOT,
            BydClusterSpeedReader.reasonWhenProbeBlocks(legacy = true, store = snapshot),
        )
    }

    @Test
    fun aSnapshotWithSpeedLeavesTheReadAlone() {
        assertNull(BydClusterSpeedReader.reasonWhenProbeBlocks(legacy = true, store = capabilities(true)))
    }

    @Test
    fun withoutTheLegacySwitchTheSnapshotIsNotConsulted() {
        assertNull(BydClusterSpeedReader.reasonWhenProbeBlocks(legacy = false, store = capabilities(false)))
    }

    @Test
    fun aFreshInstallHasNothingBlockingIt() {
        assertNull(BydClusterSpeedReader.reasonWhenProbeBlocks(legacy = false, store = null))
        // The legacy switch is on but no probe was ever saved: still the default path.
        assertNull(BydClusterSpeedReader.reasonWhenProbeBlocks(legacy = true, store = null))
    }

    @Test
    fun theDefaultAddressMapIsNotMistakenForANegativeProbe() {
        // `legacyVehicleProbe` returns `store != null` on an installation that never chose, so a
        // snapshot whose speed entry is supported must keep the read alive even then.
        val snapshot = capabilities(speedSupported = true)
        assertNull(BydClusterSpeedReader.reasonWhenProbeBlocks(legacy = true, store = snapshot))
    }

    private fun capabilities(speedSupported: Boolean) = BydVehicleCapabilities(
        fields = mapOf(
            BydVehicleField.SPEED to BydFieldProbeResult(
                field = BydVehicleField.SPEED,
                supported = speedSupported,
                address = if (speedSupported) {
                    BydReadAddress(device = 1013, fid = -1807745016, transaction = 7, source = BydFieldSource.KNOWN_13)
                } else {
                    null
                },
            ),
        ),
        catalogAvailable = false,
        firmwareKey = "test|test",
        detectedAtMillis = 0L,
    )
}
