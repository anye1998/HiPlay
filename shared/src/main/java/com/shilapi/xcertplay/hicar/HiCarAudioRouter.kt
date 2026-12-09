package com.shilapi.xcertplay.hicar

/**
 * Which output each audio packet belongs on, as a session-long decision rather than a per-packet map.
 *
 * This is the piece the receiver never had, and it is the whole of "navigation and music used to be
 * separable". A one-shot mapping from `(usage, bus)` cannot work, because the phone sends **one**
 * stream until it decides to split, and the two situations look identical per packet:
 *
 * - before splitting, guidance is mixed into music on bus 8, and the only honest route is media;
 * - after splitting, bus 8 is music and bus 0 is guidance, and bus 0 must go to the navigation
 *   channel — even though its packets carry no usage at all.
 *
 * So splitting is a state, entered on evidence and never left within a session:
 *
 * | evidence | where from |
 * | --- | --- |
 * | a split-focus message (device 4, type 14 or 16) | the phone, right before a prompt |
 * | a policy message (type 15) carrying a non-empty `multiPolicy` | the phone, when it starts splitting |
 * | a packet on bus 8 | the stream itself |
 *
 * After that, bus 8 is media, bus 0 goes where the most recent *request* focus message pointed
 * (navigation by default), and any other bus is media — the last rule on purpose: putting music on
 * the navigation channel is worse than not splitting at all.
 *
 * Ported from `AudioRouter` in OpenHC 0.3.0 (GPL-3.0), whose rules were measured on this phone.
 * Pure logic: no Android, no threads, so every rule has a test.
 */
internal class HiCarAudioRouter(private val multiBus: Boolean = true) {

    /**
     * True once the phone has shown it splits guidance into its own lane.
     *
     * Volatile because the two readers are on different threads: the UDP thread sets it from a
     * packet, and a lane's playback thread asks whether it may move the music onto the navigation
     * channel. Without it, a phone whose split is proven by the stream could still be treated as
     * "mixed" by the lane for a while — which is exactly how the music ended up on the guidance
     * channel on 2026-12-09.
     */
    @Volatile var splitting = false
        private set

    /** Where bus 0 goes; navigation until a split focus message says otherwise. */
    var splitRoute = HiCarAudioRoute.NAVIGATION
        private set

    /**
     * Whether the phone last said a guidance prompt is talking.
     *
     * It is a third piece of evidence, and the earliest one: the "guidance is talking" frame arrives
     * *before* the split notice, so the first packet of the first prompt used to be routed as music
     * and heard on the music channel. On 2026-12-08 the split message came 5 ms after the prompt did,
     * which is exactly one packet's worth.
     */
    var navigating = false
        private set

    /** A new speaker session starts: forget what the previous one split. */
    fun reset() {
        splitting = false
        splitRoute = HiCarAudioRoute.NAVIGATION
        navigating = false
    }

    /**
     * The phone's navigation-focus frame: guidance has started talking, or has stopped.
     *
     * Nothing is logged here; the receiver prints that frame. The only thing this adds is that a
     * packet on the split bus arriving between this frame and the split notice is guidance, not music.
     */
    fun onNavigationFocus(active: Boolean) {
        if (multiBus) navigating = active
    }

    /**
     * A focus message from the phone.
     *
     * Returns a line for the log when the state changed, null when it did not. [split] is the
     * split-focus message (type 14/16), [request] means it is asking for focus rather than dropping
     * it, [route] is the usage it named, [multiPolicy] is a policy message with a non-empty policy.
     */
    fun onFocus(
        split: Boolean,
        request: Boolean,
        route: HiCarAudioRoute?,
        multiPolicy: Boolean,
    ): String? {
        if (!multiBus) return null
        val notes = ArrayList<String>(2)
        val evidence = split || (multiPolicy && !splitting)
        if (evidence && !splitting) {
            splitting = true
            notes += "the phone splits its audio (${if (split) "split focus message" else "policy with multiPolicy"}): " +
                "bus ${HiCarAudioBus.MUSIC} is music, bus ${HiCarAudioBus.SPLIT} is its own lane"
        }
        // A release must not move bus 0: the tail of a prompt can arrive after the release.
        if (split && request && route != null && route != HiCarAudioRoute.MEDIA && route != splitRoute) {
            splitRoute = route
            notes += "bus ${HiCarAudioBus.SPLIT} now goes to ${route.name.lowercase()}"
        }
        return if (notes.isEmpty()) null else notes.joinToString("; ")
    }

    /**
     * A packet on [bus] arrived. Returns a line for the log when it changed the state.
     *
     * Either bus is proof, and the earlier of the two is the one that matters: a phone that splits
     * numbers guidance on bus 0, and it numbers music on bus 8 — but a prompt can arrive before any
     * music does, and then bus 0 is the first evidence there is. Accepting only bus 8 left a session
     * believing the phone mixes everything until the split-focus message turned up, and on
     * 2026-12-09 that message came more than the 250 ms grace after the prompt: the music lane moved
     * onto the navigation channel and the music played out of the guidance speaker.
     */
    fun onBus(bus: Int): String? {
        if (!multiBus || splitting) return null
        if (bus != HiCarAudioBus.MUSIC && bus != HiCarAudioBus.SPLIT) return null
        splitting = true
        return if (bus == HiCarAudioBus.MUSIC) {
            "a packet arrived on bus ${HiCarAudioBus.MUSIC}, so the phone splits its audio: " +
                "bus ${HiCarAudioBus.MUSIC} is music, bus ${HiCarAudioBus.SPLIT} is its own lane"
        } else {
            "a packet arrived on bus ${HiCarAudioBus.SPLIT}, so the phone splits its audio: " +
                "bus ${HiCarAudioBus.MUSIC} is music, bus ${HiCarAudioBus.SPLIT} is its own lane"
        }
    }

    /** Where this packet belongs. */
    fun route(bus: Int, usage: Int): HiCarAudioRoute {
        when (val byUsage = HiCarAudioRoute.ofUsage(usage)) {
            HiCarAudioRoute.CALL, HiCarAudioRoute.RINGTONE -> return byUsage
            HiCarAudioRoute.NAVIGATION, HiCarAudioRoute.VOICE -> if (multiBus) return byUsage
            HiCarAudioRoute.MEDIA, null -> Unit
        }
        return when {
            !multiBus -> HiCarAudioRoute.MEDIA
            // A packet numbered on the split bus is guidance: the phone only numbers a lane 0 when it
            // has split guidance out. Waiting for `splitting` to be proven as well costs the first
            // packet — the prompt's first syllable — and plays it on the music channel.
            bus == HiCarAudioBus.SPLIT && (splitting || navigating) -> splitRoute
            else -> HiCarAudioRoute.MEDIA
        }
    }
}
