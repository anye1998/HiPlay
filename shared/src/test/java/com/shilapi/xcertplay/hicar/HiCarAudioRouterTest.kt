package com.shilapi.xcertplay.hicar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lane numbers and the split state — the two things that decide whether a guidance prompt comes out
 * of the navigation channel or out of the music.
 *
 * The numbers are taken from the 2026-11-29 19:14 log: the phone wrote `8` and `4096` as payload
 * tails, and reading those as bus numbers directly put both streams on the media channel. The rules
 * below are the reference implementation's (`AudioBus` / `AudioRouter` in OpenHC 0.3.0).
 */
class HiCarAudioRouterTest {

    @Test
    fun `a tail of 4096 is lane 1000, which is bus 0`() {
        // The policy string's full lane number: (1000 + 4096) & 0xFFF = 1000, the split lane.
        val lane = HiCarAudioBus.laneOf(ssrc = 0x1234_5678, trailerBus = 4096)
        assertEquals(1000L, lane)
        assertEquals(HiCarAudioBus.SPLIT, HiCarAudioBus.busOfLane(lane))
    }

    @Test
    fun `a tail of 8 is lane 1008, which is bus 8`() {
        val lane = HiCarAudioBus.laneOf(ssrc = 0, trailerBus = 8)
        assertEquals(1008L, lane)
        assertEquals(HiCarAudioBus.MUSIC, HiCarAudioBus.busOfLane(lane))
    }

    @Test
    fun `with no tail the lane comes from the low twelve bits of the ssrc`() {
        // Bit 14 comes and goes for the same lane, so it is masked off.
        assertEquals(1003L, HiCarAudioBus.laneOf(ssrc = 0x0000_43EB, trailerBus = -1))
        assertEquals(1003L, HiCarAudioBus.laneOf(ssrc = 0x0000_03EB, trailerBus = -1))
    }

    @Test
    fun `before the phone splits, a bus 0 packet is still music`() {
        // The trap the receiver fell into: bus 0 exists in a mixed stream too, and moving it to the
        // navigation channel would take the music with it. Nothing says a prompt is talking here.
        val router = HiCarAudioRouter()
        assertFalse(router.splitting)
        assertEquals(HiCarAudioRoute.MEDIA, router.route(HiCarAudioBus.SPLIT, usage = 0))
    }

    @Test
    fun `a prompt that has started talking makes bus 0 guidance before the split notice arrives`() {
        // 2026-12-08, 21:26: the frame saying guidance is talking arrived 5 ms *before* the split
        // notice, and the packets in between went to the music lane — which is the first syllable of
        // the first prompt being heard on the music channel.
        val router = HiCarAudioRouter()
        assertFalse(router.splitting)
        router.onNavigationFocus(true)
        assertEquals(HiCarAudioRoute.NAVIGATION, router.route(HiCarAudioBus.SPLIT, usage = 0))
        // The music bus is untouched: only the split bus is claimed by a prompt.
        assertEquals(HiCarAudioRoute.MEDIA, router.route(HiCarAudioBus.MUSIC, usage = 0))
    }

    @Test
    fun `once the prompt stops, an unproven split goes back to music`() {
        val router = HiCarAudioRouter()
        router.onNavigationFocus(true)
        router.onNavigationFocus(false)
        assertFalse(router.navigating)
        assertEquals(HiCarAudioRoute.MEDIA, router.route(HiCarAudioBus.SPLIT, usage = 0))
    }

    @Test
    fun `a proven split keeps bus 0 on its route after the prompt stops`() {
        // The tail of a prompt can arrive after the release, and the bus stays navigation because
        // the split notice has been seen.
        val router = HiCarAudioRouter()
        router.onNavigationFocus(true)
        router.onFocus(split = true, request = true, route = HiCarAudioRoute.NAVIGATION, multiPolicy = false)
        router.onNavigationFocus(false)
        assertEquals(HiCarAudioRoute.NAVIGATION, router.route(HiCarAudioBus.SPLIT, usage = 0))
    }

    @Test
    fun `a navigation usage on any bus is navigation without any state at all`() {
        val router = HiCarAudioRouter()
        assertEquals(HiCarAudioRoute.NAVIGATION, router.route(HiCarAudioBus.SPLIT, usage = 12))
        assertEquals(HiCarAudioRoute.NAVIGATION, router.route(HiCarAudioBus.MUSIC, usage = 12))
    }

    @Test
    fun `a packet on bus 8 is what proves the phone splits`() {
        val router = HiCarAudioRouter()
        val note = router.onBus(HiCarAudioBus.MUSIC)
        assertTrue(note != null && note.contains("splits"))
        assertEquals(HiCarAudioRoute.NAVIGATION, router.route(HiCarAudioBus.SPLIT, usage = 0))
        assertEquals(HiCarAudioRoute.MEDIA, router.route(HiCarAudioBus.MUSIC, usage = 0))
    }

    /**
     * 2026-12-09: the first prompt of a re-plugged session arrived before any music packet did, so
     * bus 8 was never seen and this side still believed the phone mixed guidance into the music. The
     * music lane moved onto the navigation channel for the 250 ms grace and the music came out of the
     * guidance speaker. A packet on bus 0 proves the same thing, and it is the earlier evidence.
     */
    @Test
    fun `a packet on bus 0 proves the split too, and that is what keeps music off the nav channel`() {
        val router = HiCarAudioRouter()
        val note = router.onBus(HiCarAudioBus.SPLIT)
        assertTrue(note != null && note.contains("splits"))
        assertTrue(router.splitting)
        assertEquals(HiCarAudioRoute.NAVIGATION, router.route(HiCarAudioBus.SPLIT, usage = 0))
        assertEquals(HiCarAudioRoute.MEDIA, router.route(HiCarAudioBus.MUSIC, usage = 0))
    }

    @Test
    fun `a split focus message with the navigation usage points bus 0 at navigation`() {
        val router = HiCarAudioRouter()
        router.onFocus(split = true, request = true, route = HiCarAudioRoute.NAVIGATION, multiPolicy = false)
        assertTrue(router.splitting)
        assertEquals(HiCarAudioRoute.NAVIGATION, router.splitRoute)
        assertEquals(HiCarAudioRoute.NAVIGATION, router.route(HiCarAudioBus.SPLIT, usage = 0))
    }

    @Test
    fun `a split focus message for an assistant moves bus 0 to voice`() {
        val router = HiCarAudioRouter()
        router.onFocus(split = true, request = true, route = HiCarAudioRoute.VOICE, multiPolicy = false)
        assertEquals(HiCarAudioRoute.VOICE, router.route(HiCarAudioBus.SPLIT, usage = 0))
    }

    @Test
    fun `a media usage on the split lane does not move it`() {
        // A media-usage split message is about the music lane; moving bus 0 on it would put music on
        // the navigation channel.
        val router = HiCarAudioRouter()
        router.onBus(HiCarAudioBus.MUSIC)
        router.onFocus(split = true, request = true, route = HiCarAudioRoute.MEDIA, multiPolicy = false)
        assertEquals(HiCarAudioRoute.NAVIGATION, router.route(HiCarAudioBus.SPLIT, usage = 0))
    }

    @Test
    fun `dropping focus does not move bus 0`() {
        // The tail of a prompt can arrive after the release.
        val router = HiCarAudioRouter()
        router.onFocus(split = true, request = true, route = HiCarAudioRoute.VOICE, multiPolicy = false)
        router.onFocus(split = true, request = false, route = HiCarAudioRoute.NAVIGATION, multiPolicy = false)
        assertEquals(HiCarAudioRoute.VOICE, router.route(HiCarAudioBus.SPLIT, usage = 0))
    }

    @Test
    fun `a policy message with multiPolicy is evidence too`() {
        val router = HiCarAudioRouter()
        assertNull(router.onFocus(split = false, request = false, route = null, multiPolicy = false))
        assertFalse(router.splitting)
        assertTrue(router.onFocus(split = false, request = false, route = null, multiPolicy = true) != null)
        assertTrue(router.splitting)
    }

    @Test
    fun `call and ringtone go to their own channels whether or not there is a split`() {
        val router = HiCarAudioRouter()
        assertEquals(HiCarAudioRoute.CALL, router.route(HiCarAudioBus.MUSIC, usage = 2))
        assertEquals(HiCarAudioRoute.RINGTONE, router.route(HiCarAudioBus.MUSIC, usage = 6))
        assertEquals(HiCarAudioRoute.NAVIGATION, router.route(HiCarAudioBus.MUSIC, usage = 12))
    }

    @Test
    fun `a unit that never announced multi-bus keeps everything on media`() {
        val router = HiCarAudioRouter(multiBus = false)
        assertNull(router.onBus(HiCarAudioBus.MUSIC))
        assertEquals(HiCarAudioRoute.MEDIA, router.route(HiCarAudioBus.SPLIT, usage = 0))
        assertEquals(HiCarAudioRoute.MEDIA, router.route(HiCarAudioBus.MUSIC, usage = 12))
    }

    @Test
    fun `a new session forgets the split`() {
        val router = HiCarAudioRouter()
        router.onBus(HiCarAudioBus.MUSIC)
        router.onNavigationFocus(true)
        router.reset()
        assertFalse(router.splitting)
        assertFalse(router.navigating)
        assertEquals(HiCarAudioRoute.NAVIGATION, router.splitRoute)
        assertEquals(HiCarAudioRoute.MEDIA, router.route(HiCarAudioBus.SPLIT, usage = 0))
    }
}
