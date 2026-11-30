package com.shilapi.xcertplay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two overlay switches cannot be chosen independently.
 *
 * The bottom strip is the only way to reach Stop and 设置 once the overlay is hidden, so "hidden
 * overlay, edge belonging to the phone" is a state with a running session and no controls at all.
 * The rule lives in one function and is pinned here, because the activity, the settings page and a
 * preference file written by an older build all have to agree on it.
 */
class HiCarOverlayPolicyTest {
    @Test
    fun `the shipped defaults hide the overlay and keep the way back`() {
        // What a fresh install gets: no chrome, bottom edge calls it out.
        assertFalse(HiCarOverlayPolicy.pinned(alwaysShow = false, edgeEnabled = true))
    }

    @Test
    fun `asking for the overlay always shows it`() {
        assertTrue(HiCarOverlayPolicy.pinned(alwaysShow = true, edgeEnabled = true))
    }

    @Test
    fun `closing the edge pins the overlay, because nothing else could reach it`() {
        assertTrue(HiCarOverlayPolicy.pinned(alwaysShow = false, edgeEnabled = false))
        assertTrue(HiCarOverlayPolicy.pinned(alwaysShow = true, edgeEnabled = false))
    }

    @Test
    fun `every combination leaves the driver a way to stop`() {
        for (alwaysShow in listOf(false, true)) {
            for (edge in listOf(false, true)) {
                val hidden = !HiCarOverlayPolicy.pinned(alwaysShow, edge)
                assertFalse(
                    "hidden without an edge (alwaysShow=$alwaysShow edge=$edge) leaves no controls",
                    hidden && !edge,
                )
            }
        }
    }
}
