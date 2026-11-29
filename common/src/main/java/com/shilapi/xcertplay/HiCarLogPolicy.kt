package com.shilapi.xcertplay

import android.content.Context

/**
 * How much the receiver writes into its own log.
 *
 * Two levels, because the two jobs are different. During bring-up the log is the only window into a
 * protocol that has no debugger: every message matters, and the file is read line by line. Once a
 * build is stable the log is evidence of a failure, not a transcript — and the lines that were
 * valuable while reverse-engineering are the ones that cost the most:
 *
 * - each entry goes through `Log.i`, an `ArrayList` append and a Compose snapshot write, and the
 *   snapshot write invalidates every page that reads the log;
 * - a control channel that carries a message per audio focus change, a video frame or a touch move
 *   can produce hundreds of them a second, none of which anybody reads after the first.
 *
 * So the default is [DETAILED] off: state changes, handshakes and errors stay, and the per-message
 * traffic is dropped before it reaches the list. The switch is in 设置 › 诊断, because that is the
 * page somebody opens when they are about to report a failure.
 */
object HiCarLogSettings {
    private const val PREFERENCES = "hicar-log"
    private const val KEY_DETAILED = "detailed"

    /** False unless the driver asked for it; a stable unit should not pay for a transcript. */
    fun detailed(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getBoolean(KEY_DETAILED, false)

    fun save(context: Context, detailed: Boolean) {
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_DETAILED, detailed)
            .apply()
    }
}

/**
 * Which lines survive when the detailed level is off.
 *
 * The list is by prefix and deliberately short: only lines that a healthy session emits over and
 * over. Anything that appears once per attempt — a handshake step, a lane starting, a failure — is
 * kept at both levels, because those are exactly what a report is read for.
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

    /**
     * Whether [line] is worth recording.
     *
     * At the detailed level everything is; otherwise the per-message lines are dropped and a line
     * identical to the one before it is dropped as well — a loop repeating itself says nothing that
     * its first occurrence did not.
     */
    fun keeps(line: String, detailed: Boolean, previous: String? = null): Boolean = when {
        detailed -> true
        perMessage(line) -> false
        line == previous -> false
        else -> true
    }
}
