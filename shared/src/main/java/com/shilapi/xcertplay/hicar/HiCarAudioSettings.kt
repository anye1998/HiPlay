package com.shilapi.xcertplay.hicar

import android.content.Context
import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * Which of the head unit's output channels each of the two important sounds goes to, and how loud
 * the receiver makes each of them.
 *
 * Android has two ways to name an output: `AudioAttributes` (usage) and the legacy stream type
 * number. A car unit's own satnav usually lives on a stream type the platform does not know — 11 and
 * up are vendor additions on most Chinese head units — and only the legacy constructor can name it.
 * So the value is kept as a bare number and `0` means "let the system choose by usage", which is
 * what this receiver did before and what works on a unit with no special channels.
 *
 * Media and navigation are the only two that may be chosen: prompts, calls and ringtones are too
 * short to be worth pinning, and pinning a call to the wrong channel is worse than leaving it.
 *
 * [mediaLevel] and [navigationLevel] are the other half of the same card: a percentage of the level
 * the phone sent. They exist because on this head unit the volume knob's lowest notch is already too
 * loud for the room the receiver plays into — the knob is a coarse, shared control, and the only
 * volume this app may turn is its own. A percentage is used rather than dB because that is the word
 * a driver reads off the screen; [levelDb] turns it into the multiplier the samples are scaled by.
 */
data class HiCarAudioSettings(
    val mediaStream: Int = AUTO,
    val navigationStream: Int = AUTO,
    /** Music output level, percent of what the phone sent. */
    val mediaLevel: Int = FULL_LEVEL,
    /** Guidance output level, percent; independent of the music's for the same reason. */
    val navigationLevel: Int = FULL_LEVEL,
) {
    init {
        require(normalize(mediaStream) == mediaStream) { "media stream" }
        require(normalize(navigationStream) == navigationStream) { "navigation stream" }
        require(clampLevel(mediaLevel) == mediaLevel) { "media level" }
        require(clampLevel(navigationLevel) == navigationLevel) { "navigation level" }
    }

    internal fun streamFor(route: HiCarAudioRoute): Int = when (route) {
        HiCarAudioRoute.MEDIA -> mediaStream
        HiCarAudioRoute.NAVIGATION -> navigationStream
        else -> AUTO
    }

    /** The output level this lane plays at, in dB relative to the phone's own level. */
    internal fun levelDbFor(route: HiCarAudioRoute): Double = when (route) {
        HiCarAudioRoute.MEDIA -> levelDb(mediaLevel)
        HiCarAudioRoute.NAVIGATION -> levelDb(navigationLevel)
        else -> 0.0
    }

    /**
     * Which channel the music lane should be on right now.
     *
     * Two different situations, and only one of them needs moving:
     *
     * - the phone splits guidance into its own stream, so the navigation lane already carries it and
     *   music stays where it is;
     * - the phone mixes guidance into the music, which is what this unit's phone does. Then the only
     *   way a prompt can follow the navigation volume — instead of being played at the music's level
     *   and ducked with it — is to move this stream to the navigation channel while it talks.
     *
     * [promptAgeMillis] exists because the two situations are told apart by a message that can arrive
     * a few milliseconds *after* the one saying guidance has started: on 2026-12-08 the split notice
     * came 5 ms after the prompt did, and moving at once meant building a track on the navigation
     * channel and tearing it down again inside that window — which cut the first word of the prompt.
     * So the move waits [PROMPT_GRACE_MILLIS]; a phone that splits never gets moved at all.
     */
    fun streamForMedia(
        navigationPrompt: Boolean,
        navigationSplit: Boolean,
        promptAgeMillis: Long = Long.MAX_VALUE,
    ): Int =
        if (navigationPrompt && !navigationSplit && promptAgeMillis >= PROMPT_GRACE_MILLIS) {
            streamFor(HiCarAudioRoute.NAVIGATION)
        } else {
            streamFor(HiCarAudioRoute.MEDIA)
        }

    companion object {
        const val AUTO = 0
        const val MIN_STREAM = 1

        /** A level of 100 % is exactly what the phone sent; the app adds nothing and takes nothing. */
        const val FULL_LEVEL = 100

        /** Zero is silence, not "a very small multiply": [MUTE_DB] is the floor of the PCM gain. */
        const val MIN_LEVEL = 0

        /** The step the settings page offers: fine enough for a quiet cabin, coarse enough to log. */
        const val LEVEL_STEP = 5

        /** The level at which [levelDb] returns silence; `HiCarPcmGain` already clamps to -60 dB. */
        const val MUTE_DB = -60.0

        /**
         * How long the music lane waits before following a prompt onto the navigation channel.
         *
         * The phone announces "guidance is talking" before it says whether it split the prompt into
         * its own lane, and the second message can be milliseconds behind the first. Long enough to
         * catch that pair, short enough that a phone which really mixes guidance into the music has
         * moved by the time the prompt's first syllable is out.
         */
        const val PROMPT_GRACE_MILLIS = 250L

        /**
         * The highest number a head unit might use for its own channels.
         *
         * The legacy API takes any int, but the platform's own stream types stop at 10 and a vendor
         * channel is a small addition on top; accepting 999 would just mean a typo silently builds
         * an `AudioTrack` that never makes a sound.
         */
        const val MAX_STREAM = 20

        /** Anything outside the range (a stored value from another build, a typo) is automatic. */
        fun normalize(value: Int): Int = if (value in MIN_STREAM..MAX_STREAM) value else AUTO

        /** Anything outside 0…100 % (a hand-edited preference) is the nearest legal level. */
        fun clampLevel(value: Int): Int = value.coerceIn(MIN_LEVEL, FULL_LEVEL)

        /** A slider position in 0…100 rounded to the steps the page offers. */
        fun snapLevel(position: Float): Int =
            if (!position.isFinite()) FULL_LEVEL else clampLevel((position / LEVEL_STEP).roundToInt() * LEVEL_STEP)

        /**
         * A percentage of the phone's level, as a gain in dB.
         *
         * Amplitude, not loudness: 50 % is about -6 dB, which is the honest half of what the phone
         * sent. The curve is only ever ≤ 0 dB — this control attenuates, and the speed curve one card
         * above is the only thing that adds. Zero is silence rather than the -inf dB that log10(0)
         * would produce, so a muted lane still has a number to log.
         */
        fun levelDb(level: Int): Double {
            val clamped = clampLevel(level)
            return if (clamped <= MIN_LEVEL) MUTE_DB else 20.0 * log10(clamped / FULL_LEVEL.toDouble())
        }

        fun label(value: Int): String = if (value == AUTO) "自动" else "声道 $value"
    }
}

/** Persists [HiCarAudioSettings]; same shape as the display and video settings. */
object HiCarAudioSettingsStore {
    const val PREFERENCES = "hicar-audio"
    private const val KEY_MEDIA_STREAM = "media_stream"
    private const val KEY_NAVIGATION_STREAM = "navigation_stream"
    private const val KEY_MEDIA_LEVEL = "media_level"
    private const val KEY_NAVIGATION_LEVEL = "navigation_level"

    fun load(context: Context): HiCarAudioSettings {
        val preferences = preferences(context)
        return HiCarAudioSettings(
            mediaStream = HiCarAudioSettings.normalize(preferences.getInt(KEY_MEDIA_STREAM, 0)),
            navigationStream = HiCarAudioSettings.normalize(preferences.getInt(KEY_NAVIGATION_STREAM, 0)),
            // An install that predates the level control gets 100 %, which is the behaviour it had:
            // a new volume feature must not quietly make existing units quieter.
            mediaLevel = HiCarAudioSettings.clampLevel(
                preferences.getInt(KEY_MEDIA_LEVEL, HiCarAudioSettings.FULL_LEVEL),
            ),
            navigationLevel = HiCarAudioSettings.clampLevel(
                preferences.getInt(KEY_NAVIGATION_LEVEL, HiCarAudioSettings.FULL_LEVEL),
            ),
        )
    }

    fun save(context: Context, settings: HiCarAudioSettings) {
        preferences(context).edit()
            .putInt(KEY_MEDIA_STREAM, settings.mediaStream)
            .putInt(KEY_NAVIGATION_STREAM, settings.navigationStream)
            .putInt(KEY_MEDIA_LEVEL, settings.mediaLevel)
            .putInt(KEY_NAVIGATION_LEVEL, settings.navigationLevel)
            .apply()
    }

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
}
