package com.shilapi.xcertplay.hicar

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager

/**
 * "Is the car's microphone actually working?" — asked and answered without a phone.
 *
 * This is the button that turns a trip to the car into a five-second check. It opens the same recorder
 * the uplink uses, at the same format, for two seconds, and reports the two numbers that separate the
 * failure modes: the peak sample (is anything coming through at all?) and the share of real time
 * (is the recorder keeping up?). Every source is tried, so the answer also says which source worked.
 *
 * It deliberately does not need a HiCar session: the microphone is a property of the head unit, and a
 * failure here is a failure with any phone.
 */
class HiCarMicProbe internal constructor(
    private val source: HiCarMicSource,
    private val format: HiCarMicFormat,
) {
    constructor() : this(HiCarAudioRecordSource(), HiCarMicFormat.ANNOUNCED)

    class Report(val ok: Boolean, val summary: String)

    /**
     * Records for [millis] on each source until one is judged healthy, and summarises what happened.
     * Blocking: the caller runs it off the main thread.
     */
    fun run(context: Context, millis: Long = 2_000): Report {
        val granted = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        return diagnose(granted, millis)
    }

    /** The measurement itself, separated from the permission check so it can be driven by a fake. */
    internal fun diagnose(permitted: Boolean, millis: Long = 2_000): Report {
        if (!permitted) {
            return Report(false, "没有录音权限：先在「声音 › 麦克风」里打开，系统会弹一次授权")
        }
        val buffer = ByteArray(format.chunkBytes)
        val failures = ArrayList<String>()
        val traces = ArrayList<Trace>()
        for (attempt in 0..MAX_ATTEMPTS) {
            val recorder = source.open(format, attempt) ?: break
            if (!recorder.start()) {
                failures.add("${recorder.source} 打不开")
                recorder.release()
                continue
            }
            val trace = measure(recorder, buffer, millis)
            recorder.release()
            if (trace == null) {
                failures.add("${recorder.source} 没有数据")
                continue
            }
            traces.add(trace)
            if (trace.kind == Kind.OK) {
                return Report(true, "麦克风正常：${trace.describe()}；${aacCheck(format)}")
            }
            failures.add("${recorder.source}：${trace.label()}")
        }
        val best = traces.maxByOrNull { it.percent * 1000 + it.peak }
        if (best == null) {
            return Report(false, "打不开录音：${format.sampleRate / 1000} kHz 单声道被所有音源拒绝")
        }
        val summary = when {
            // One sentence when every source failed the same way: the cause is the unit, not the choice
            // of source, and saying it three times just wraps the line.
            traces.all { it.kind == Kind.SILENT } ->
                "麦克风没有声音：${traces.joinToString("、") { it.source }} 都只录到静音（峰值 0）"

            traces.all { it.kind == Kind.SLOW } ->
                "采集跟不上：最好 ${best.percent}% 实时（${best.source}），这台车机给不满 ${format.sampleRate / 1000} kHz"

            else -> "麦克风异常：${best.describe()}；${failures.joinToString("；")}"
        }
        return Report(false, summary)
    }

    /**
     * Whether this ROM can encode AAC at all.
     *
     * The uplink only needs it when a phone ignores our `2102` and insists on AAC, which is exactly the
     * case nobody can test at the desk — so the answer is worth having in advance: a missing encoder
     * here means "this phone will get no microphone", not "try again in the car".
     */
    private fun aacCheck(format: HiCarMicFormat): String = try {
        var frames = 0
        val encoder = HiCarMicAacEncoder(format.sampleRate, 1) { frames++ }
        val silence = ByteArray(format.chunkBytes)
        // Half a second, then flush: some encoders emit nothing at all until they see end-of-stream,
        // so a shorter check would call a working encoder broken.
        repeat(25) { encoder.encode(silence, silence.size) }
        encoder.finish()
        encoder.close()
        if (frames > 0) {
            "AAC 编码可用（${format.sampleRate / 1000} kHz，${frames} 帧）"
        } else {
            "AAC 编码器没有产出帧（手机若要 AAC 就用不了）"
        }
    } catch (failure: RuntimeException) {
        "AAC 编码不可用（${failure.javaClass.simpleName}），手机若要 AAC 就用不了"
    }

    private enum class Kind { OK, SLOW, SILENT }

    private class Trace(val source: String, val peak: Int, val percent: Int) {
        val kind: Kind
            get() = when {
                percent < MIN_REALTIME_PERCENT -> Kind.SLOW
                peak == 0 -> Kind.SILENT
                else -> Kind.OK
            }

        fun label(): String = when (kind) {
            Kind.SLOW -> "采集跟不上（${percent}% 实时）"
            Kind.SILENT -> "只录到静音"
            Kind.OK -> "正常"
        }

        fun describe(): String = "峰值 $peak/32767，${percent}% 实时，音源 $source"
    }

    private fun measure(recorder: HiCarMicRecorder, buffer: ByteArray, millis: Long): Trace? {
        val started = System.nanoTime()
        var bytes = 0L
        var peak = 0
        var reads = 0
        while (true) {
            val elapsed = (System.nanoTime() - started) / 1_000_000
            if (elapsed >= millis) break
            val read = recorder.read(buffer, buffer.size)
            if (read <= 0) break
            reads++
            bytes += read
            for (at in 0 until read - 1 step 2) {
                val sample = ((buffer[at].toInt() and 0xFF) or (buffer[at + 1].toInt() shl 8)).toShort().toInt()
                val magnitude = if (sample < 0) -sample else sample
                if (magnitude > peak) peak = magnitude
            }
        }
        if (reads == 0) return null
        val elapsed = ((System.nanoTime() - started) / 1_000_000).coerceAtLeast(1)
        val expected = format.sampleRate.toLong() * 2 * elapsed / 1_000
        val percent = (bytes * 100 / expected.coerceAtLeast(1)).toInt()
        return Trace(recorder.source, peak, percent)
    }

    private companion object {
        /** Voice communication, voice recognition, microphone. */
        const val MAX_ATTEMPTS = 2

        /** Below this the recorder is not keeping up with the clock. */
        const val MIN_REALTIME_PERCENT = 50
    }
}
