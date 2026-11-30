package com.shilapi.xcertplay

import android.content.Context

/**
 * How much the receiver writes into its own log.
 *
 * Three levels, because there are three jobs. During bring-up the log is the only window into a
 * protocol that has no debugger: every message matters and the file is read line by line. Once a
 * build is stable the log is evidence of a failure, not a transcript — and the lines that were
 * valuable while reverse-engineering are the ones that cost the most:
 *
 * - each entry goes through `Log.i`, an `ArrayList` append and a Compose snapshot write, and the
 *   snapshot write invalidates every page that reads the log;
 * - a control channel that carries a message per audio focus change, a video frame or a touch move
 *   can produce hundreds of them a second, none of which anybody reads after the first.
 *
 * So [NORMAL] is the default. [OFF] exists because a tuned unit may want none of it: no line
 * reaches logcat, the panel or the export file, and the cost per session is zero. The price is that
 * a failure cannot be reported afterwards, which is why it is not the default and why the page that
 * offers it says so.
 */
enum class HiCarLogLevel {
    /** Nothing at all. */
    OFF,

    /** State changes, handshakes and errors — what a report is read for. */
    NORMAL,

    /** Everything, including one line per protocol message. */
    DETAILED,
    ;

    /** The value stored in preferences; stable across renames of the enum constants. */
    val stored: String
        get() = when (this) {
            OFF -> "off"
            NORMAL -> "normal"
            DETAILED -> "detailed"
        }

    companion object {
        fun fromStored(value: String?): HiCarLogLevel =
            entries.firstOrNull { it.stored == value } ?: NORMAL
    }
}

object HiCarLogSettings {
    private const val PREFERENCES = "hicar-log"
    private const val KEY_LEVEL = "level"

    /** The key used before the level existed: `true` meant [HiCarLogLevel.DETAILED]. */
    private const val KEY_LEGACY_DETAILED = "detailed"

    fun level(context: Context): HiCarLogLevel {
        val preferences = context.applicationContext
            .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val stored = preferences.getString(KEY_LEVEL, null)
        if (stored != null) return HiCarLogLevel.fromStored(stored)
        // An install that predates the level keeps the choice it already made, rather than being
        // pushed back to the default behind the driver's back.
        return if (preferences.getBoolean(KEY_LEGACY_DETAILED, false)) {
            HiCarLogLevel.DETAILED
        } else {
            HiCarLogLevel.NORMAL
        }
    }

    fun saveLevel(context: Context, level: HiCarLogLevel) {
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LEVEL, level.stored)
            .remove(KEY_LEGACY_DETAILED)
            .apply()
    }
}

/**
 * Which lines survive at each level.
 *
 * [HiCarLogLevel.OFF] drops everything, before the line costs anything.
 *
 * At [HiCarLogLevel.NORMAL] the list by prefix is deliberately short: only lines that a healthy
 * session emits over and over are dropped. Anything that appears once per attempt — a handshake
 * step, a lane starting, a failure — is kept, because those are exactly what a report is read for.
 * A line repeated straight after itself is dropped too: a loop repeating itself says nothing its
 * first occurrence did not.
 *
 * Pure Kotlin so the rule can be tested without a device: see `HiCarLogPolicyTest`.
 */
object HiCarLogPolicy {
    /**
     * Per-message lines, by the prefix the receiver writes.
     *
     * - `touch:` is one line per rejected touch, which a finger sliding along an edge produces in
     *   bursts;
     * - `HiCar application frame` / `DMSDP application frame` are one line per control message the
     *   phone sends — the audio-focus stream alone produces several per second;
     * - `HiCar clock` is the clock sync that runs on every HiChain exchange.
     */
    private val PER_MESSAGE = listOf(
        "touch: ",
        "HiCar application frame",
        "DMSDP application frame",
        "HiCar clock",
    )

    /** Whether [line] is the kind only the detailed level records. */
    fun perMessage(line: String): Boolean = PER_MESSAGE.any { line.startsWith(it) }

    /** Whether [line] is worth recording at [level]. */
    fun keeps(line: String, level: HiCarLogLevel, previous: String? = null): Boolean = when (level) {
        HiCarLogLevel.OFF -> false
        HiCarLogLevel.DETAILED -> true
        HiCarLogLevel.NORMAL -> !perMessage(line) && line != previous
    }
}
