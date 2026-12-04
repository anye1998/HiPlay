package com.shilapi.xcertplay.hicar

/**
 * Judges, about two seconds into a capture, whether the recorder is actually delivering sound.
 *
 * This is the cheapest way to answer the question that otherwise costs a trip to the car: with the
 * microphone open and nobody talking, is the car's microphone array delivering samples at all, at
 * real time? Two failure modes are common enough to be worth detecting by themselves:
 *
 * - **slow**: an MTK-class head unit that hands back roughly a sixth of real time from a
 *   `VOICE_COMMUNICATION` recorder in communication mode (measured by DiPlay on a Camry unit,
 *   `MicrophoneCaptureCheck`). The phone then receives a fifth of the audio and the far end hears
 *   broken speech.
 * - **silent**: every sample is zero — the source is muted, usually because another recorder holds
 *   the microphone or because this ROM only opens the microphone for one particular source.
 *
 * A verdict of either kind is repaired by reopening the recorder on the next source, which is why
 * this class only judges and never acts.
 */
internal class HiCarMicCaptureWatch(
    /** What a recorder that keeps up delivers: rate × channels × 2 bytes per second. */
    private val bytesPerSecond: Long,
    /** The first moments are not measured: a recorder may hand over a burst it buffered while opening. */
    private val warmUpNanos: Long = WARM_UP_NANOS,
    /** How long the measurement window is. */
    private val windowNanos: Long = WINDOW_NANOS,
) {
    enum class Verdict(val label: String) {
        OK("ok"),
        SLOW("slow-capture"),
        SILENT("silent-capture"),
    }

    class Result(val verdict: Verdict, val realtimePercent: Int, val peak: Int)

    private var firstDataNanos = NOT_STARTED
    private var measureStartNanos = NOT_STARTED
    private var measuredBytes = 0L
    private var peak = 0
    private var judged = false

    /** The loudest sample since [reset]; 0 means every byte was zero. */
    val loudest: Int get() = peak

    fun reset() {
        firstDataNanos = NOT_STARTED
        measureStartNanos = NOT_STARTED
        measuredBytes = 0
        peak = 0
        judged = false
    }

    /**
     * Call after every read that returned [count] bytes of 16-bit little-endian mono PCM, with a
     * timestamp taken after the read. Returns the verdict once, at the end of the window.
     */
    fun read(pcm: ByteArray, count: Int, nowNanos: Long): Result? {
        if (judged || count <= 0) return null
        peak = maxOf(peak, peakOf(pcm, count))
        if (firstDataNanos == NOT_STARTED) {
            firstDataNanos = nowNanos
            return null
        }
        if (measureStartNanos == NOT_STARTED) {
            // A blocking read returns what was captured while it waited, so this read's bytes belong
            // before the window rather than inside it.
            if (nowNanos - firstDataNanos >= warmUpNanos) measureStartNanos = nowNanos else return null
            return null
        }
        measuredBytes += count
        val elapsed = nowNanos - measureStartNanos
        if (elapsed < windowNanos) return null
        judged = true
        val percent = Math.round(
            measuredBytes * 100.0 * NANOS_PER_SECOND / (bytesPerSecond.toDouble() * elapsed),
        ).toInt()
        val verdict = when {
            percent < MIN_REALTIME_PERCENT -> Verdict.SLOW
            peak == 0 -> Verdict.SILENT
            else -> Verdict.OK
        }
        return Result(verdict, percent, peak)
    }

    /** The loudest absolute 16-bit sample in `pcm[0, count)`. */
    fun peakOf(pcm: ByteArray, count: Int): Int {
        var loudest = 0
        var index = 0
        val end = minOf(count, pcm.size)
        while (index + 1 < end) {
            val sample = ((pcm[index].toInt() and 0xFF) or (pcm[index + 1].toInt() shl 8)).toShort().toInt()
            val magnitude = if (sample < 0) -sample else sample
            if (magnitude > loudest) loudest = magnitude
            index += 2
        }
        return loudest
    }

    private companion object {
        const val NOT_STARTED = Long.MIN_VALUE
        const val NANOS_PER_SECOND = 1_000_000_000.0
        const val WARM_UP_NANOS = 300_000_000L
        const val WINDOW_NANOS = 1_500_000_000L

        /** Below this, the recorder is not keeping up and another source is worth trying. */
        const val MIN_REALTIME_PERCENT = 50
    }
}
