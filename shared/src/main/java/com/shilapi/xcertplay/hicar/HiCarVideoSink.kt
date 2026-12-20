package com.shilapi.xcertplay.hicar

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import android.view.TextureView
import java.io.IOException
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.util.Arrays
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * H.264 decoder writing to a [Surface], with a window that can come and go.
 *
 * The decoder owns a detached [SurfaceTexture] rather than one created by a view. Two reasons:
 * decoding can start before the activity has a surface (the phone may begin streaming while the
 * screen is still laying out), and a head unit that closes the window should not kill the session.
 * When a [TextureView] becomes available it is pointed at this texture; when it goes away the
 * decoder keeps running and simply stops presenting.
 *
 * Ported from `VideoSink` in huducat586/hicar-android-receiver (MIT): bounded queue, drop rather
 * than block, never record.
 */
class HiCarVideoSink(
    private val onLog: (String) -> Unit,
    /**
     * The geometry offered to the phone. Only a starting point: once the decoder reports its output
     * format, [outputWidth] and [outputHeight] describe what is actually being decoded, and the
     * window and the touch mapping follow those.
     */
    private val offered: HiCarDisplaySize = HiCarDisplaySize.BASE,
) : AutoCloseable {
    private val frames = ArrayBlockingQueue<Frame>(QUEUE_FRAMES)
    private var worker: Thread? = null
    private var codec: MediaCodec? = null
    private var surface: Surface? = null
    private var texture: SurfaceTexture? = null

    /** What the picture really is, in pixels; starts at [offered] until the decoder says otherwise. */
    @Volatile var outputWidth: Int = offered.width
        private set
    @Volatile var outputHeight: Int = offered.height
        private set

    /**
     * Called when the decoded size differs from what was assumed.
     *
     * A phone may ignore the offered geometry entirely, and the window's aspect ratio and every
     * touch coordinate depend on the real one, so the screen is told rather than left to guess.
     */
    @Volatile var onDisplaySize: ((Int, Int) -> Unit)? = null

    /**
     * The texture this sink created itself, if any.
     *
     * Only this one may be released by this class. A `SurfaceTexture` handed over by a `TextureView`
     * belongs to that view: releasing it leaves the view permanently unable to produce frames, which
     * is how a second Start on the same screen ended in `CodecException` — the first teardown had
     * already released the view's own texture.
     */
    private var ownedTexture: SurfaceTexture? = null

    @Volatile private var running = false

    @Volatile var ready: Boolean = false
        private set

    @Volatile var decoded: Boolean = false
        private set

    @Volatile private var visible = false
    @Volatile private var rendered = 0L
    @Volatile private var generation = 0

    private var received = 0L
    private var dropped = 0L
    private val owner = WeakReference<TextureView>(null)

    /** True once a picture has actually reached a visible window. */
    val presenting: Boolean get() = ready && visible && rendered > 0

    val stats: String
        get() = "decoder=${if (ready) "ready" else "off"}, received=$received, dropped=$dropped, rendered=$rendered"

    private class Frame(val data: ByteArray, val ptsUs: Long)

    /**
     * Starts decoding without a window. Safe to call repeatedly; only the first call does work.
     */
    @Synchronized
    fun prepare(): Boolean {
        if (ready) return true
        surface?.let { if (it.isValid) { startDecoder(); return ready } }
        closeDecoder()
        // A previous texture of our own is finished with: prepare() is only reached when there is no
        // usable surface left, so leaving it alive would leak one texture per failed start.
        ownedTexture?.let { runCatching { it.release() } }
        ownedTexture = null
        // `SurfaceTexture(boolean)` — a texture with no GL context behind it — was added in API 26.
        // Android 7.x has no equivalent, and calling it there is a `NoSuchMethodError` at the first
        // frame rather than a picture. Such a unit keeps working without video: the display service
        // is simply not announced, and the window path in `attach` takes over on any version.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            onLog("video: this Android version has no detached texture; the display service is not announced")
            return false
        }
        return try {
            val created = SurfaceTexture(false)
            created.setDefaultBufferSize(outputWidth, outputHeight)
            ownedTexture = created
            texture = created
            surface = Surface(created)
            visible = false
            startDecoder()
            if (!ready) closeDecoder()
            ready
        } catch (failure: RuntimeException) {
            onDecoderFailure("surface", failure)
            false
        }
    }

    /** Points the current texture at a view whose surface just became available. */
    @Synchronized
    fun attach(view: TextureView, available: SurfaceTexture) {
        val existing = texture
        val current = surface
        if (existing != null && current != null && current.isValid) {
            if (view.surfaceTexture !== existing) {
                // Handing the view the decoder's texture is what makes frames visible without
                // restarting the decoder. If the platform refuses, say so: a black panel with no
                // explanation is the worst possible outcome of this call.
                val moved = runCatching { view.setSurfaceTexture(existing) }
                onLog(
                    if (moved.isSuccess) "video: window now shows the decoder's texture"
                    else "video: the window kept its own texture (${moved.exceptionOrNull()?.javaClass?.simpleName})",
                )
            }
            visible = true
            rendered = 0
            if (!ready) startDecoder()
            return
        }
        // The decoder's own texture (if any) is not the one the window just offered, and it is no
        // longer usable: release that one and adopt the view's.
        val ours = ownedTexture
        closeDecoder()
        if (ours != null && ours !== available) runCatching { ours.release() }
        ownedTexture = null
        texture = available
        available.setDefaultBufferSize(outputWidth, outputHeight)
        surface = Surface(available)
        visible = true
        startDecoder()
    }

    /** The window is gone: keep decoding, stop presenting. Returns true only for a texture we own. */
    @Synchronized
    fun detach(value: SurfaceTexture): Boolean {
        if (value !== texture) return false
        visible = false
        rendered = 0
        // `false` tells the view to release its own texture, which is what should happen to it.
        return ownedTexture === value
    }

    /**
     * Restarts the decoder on the surface it already owns, keeping the window.
     *
     * A reconnect must not cost the driver the picture window: the activity's `TextureView` still
     * points at this texture, so restarting the codec is enough. Returns false when the surface has
     * gone away, which means the caller should drop this sink instead of announcing a display that
     * can never show anything.
     */
    @Synchronized
    fun restart(): Boolean {
        val current = surface ?: return false
        if (!current.isValid) return false
        startDecoder()
        return ready
    }

    @Synchronized
    fun setVisible(value: Boolean) {
        visible = value
        if (!value) rendered = 0
    }

    /**
     * Feeds one access unit; called on the media thread.
     *
     * Takes ownership of [data]: queued, dropped, wrong kind or refused, this sink clears the array
     * before returning, and the caller must not touch it again. The queue used to keep a second copy
     * of every frame, which at 60 fps was a full access unit of memcpy plus a fresh array per frame.
     */
    fun offer(kind: Int, timestamp: Long, data: ByteArray) {
        if (kind != 96) {
            data.fill(0)
            return
        }
        if (!ready || data.isEmpty() || data.size > MAX_ACCESS_UNIT) {
            data.fill(0)
            throw IOException("video sink unavailable")
        }
        val frame = Frame(data, timestamp * 1_000_000L / 90_000L)
        if (!frames.offer(frame)) {
            frame.data.fill(0)
            dropped++
        }
        received++
        if (received <= 3 || received % 120 == 0L) {
            onLog("HiSight: $received H.264 access unit(s), $dropped dropped, ${data.size} bytes last")
        }
    }

    override fun close() {
        visible = false
        closeDecoder()
        // Only the texture this sink created may be released here; a view's texture is the view's.
        ownedTexture?.let { runCatching { it.release() } }
        ownedTexture = null
        texture = null
    }

    private fun startDecoder() {
        releaseCodec()
        val target = surface ?: return
        // Huawei's hisi OMX decoder refuses the configure outright when it is handed the
        // low-latency hint: OMX.hisi.video.decoder.avc answers OMX_ErrorUndefined while still
        // CONFIGURING, which arrives here as a CodecException and used to leave the display
        // service unannounced on the whole device. A Qualcomm head unit and the emulator's
        // software decoder both accept the hint, so the answer is not "drop it" but "step down
        // until one configure is accepted", and say which one worked in the log.
        val attempts = listOf(
            "low latency" to mediaFormat(lowLatency = true, maxInputSize = true),
            "no low latency" to mediaFormat(lowLatency = false, maxInputSize = true),
            "bare" to mediaFormat(lowLatency = false, maxInputSize = false),
        )
        var lastFailure: Exception? = null
        for ((label, format) in attempts) {
            val decoder = runCatching { MediaCodec.createDecoderByType(MIME) }.getOrElse { failure ->
                onDecoderFailure("start", failure as? Exception ?: RuntimeException(failure))
                return
            }
            try {
                decoder.configure(format, target, null, 0)
                decoder.start()
                codec = decoder
                running = true
                ready = true
                received = 0
                rendered = 0
                dropped = 0
                val token = generation
                worker = Thread({ decode(decoder, token) }, "hicar-video-decoder").also {
                    it.isDaemon = true
                    it.start()
                }
                onLog("HiSight: H.264 decoder ready (${outputWidth}×$outputHeight, $label)")
                return
            } catch (failure: Exception) {
                // A decoder that refused the configure holds no usable state; drop it before the
                // next attempt so a second create cannot land on the same rejected instance.
                lastFailure = failure
                runCatching { decoder.stop() }
                runCatching { decoder.release() }
            }
        }
        onDecoderFailure("start", lastFailure ?: IOException("no decoder accepted any format"))
    }

    /** The three shapes [startDecoder] tries, in order, from the most to the least demanding. */
    private fun mediaFormat(lowLatency: Boolean, maxInputSize: Boolean): MediaFormat {
        val format = MediaFormat.createVideoFormat(MIME, outputWidth, outputHeight)
        if (maxInputSize) format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_ACCESS_UNIT)
        if (lowLatency) format.setInteger("low-latency", 1)
        return format
    }

    private fun decode(decoder: MediaCodec, token: Int) {
        val info = MediaCodec.BufferInfo()
        var pending: Frame? = null
        try {
            while (running && generation == token) {
                if (pending == null) pending = frames.poll(5, TimeUnit.MILLISECONDS)
                val frame = pending
                if (frame != null) {
                    val input = decoder.dequeueInputBuffer(5_000)
                    if (input >= 0) {
                        val buffer = decoder.getInputBuffer(input)
                            ?: throw IOException("video input buffer")
                        if (buffer.capacity() < frame.data.size) throw IOException("video input capacity")
                        buffer.clear()
                        buffer.put(frame.data)
                        val flags = if (onlyConfig(frame.data)) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0
                        decoder.queueInputBuffer(input, 0, frame.data.size, frame.ptsUs, flags)
                        frame.data.fill(0)
                        pending = null
                    }
                }
                val output = decoder.dequeueOutputBuffer(info, 5_000)
                if (output >= 0) {
                    val configuration = info.flags and
                        (MediaCodec.BUFFER_FLAG_CODEC_CONFIG or MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    if (!configuration) decoded = true
                    val show = visible && !configuration
                    decoder.releaseOutputBuffer(output, show)
                    if (show) rendered++
                } else if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val actual = decoder.outputFormat
                    val width = actual.getInteger(MediaFormat.KEY_WIDTH)
                    val height = actual.getInteger(MediaFormat.KEY_HEIGHT)
                    onLog("HiSight: decoder output $width×$height")
                    // The phone decides the real shape; the window and every touch coordinate are
                    // derived from it, so a differ from the offer has to be propagated, not logged
                    // and forgotten.
                    if (width > 0 && height > 0 && (width != outputWidth || height != outputHeight)) {
                        outputWidth = width
                        outputHeight = height
                        runCatching { texture?.setDefaultBufferSize(width, height) }
                        onLog("HiSight: picture is $width×$height (offered ${offered.width}×${offered.height}); window and touches follow it")
                        onDisplaySize?.invoke(width, height)
                    }
                }
            }
        } catch (failure: IOException) {
            if (generation == token) onDecoderFailure("decode", failure)
        } catch (failure: RuntimeException) {
            if (generation == token) onDecoderFailure("decode", failure)
        } catch (failure: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            pending?.let { it.data.fill(0) }
        }
    }

    private fun onDecoderFailure(stage: String, failure: Throwable) {
        ready = false
        running = false
        onLog("HiSight: video $stage failed (${failure.javaClass.simpleName})")
    }

    @Synchronized
    private fun closeDecoder() {
        releaseCodec()
        runCatching { surface?.release() }
        surface = null
        // The texture is deliberately left alive and only forgotten: `ownedTexture` decides whether
        // it is ever released, and a window that is mid-reconnect keeps pointing at it.
        texture = null
    }

    private fun releaseCodec() {
        generation++
        ready = false
        running = false
        decoded = false
        worker?.let { thread ->
            runCatching { thread.interrupt() }
            runCatching { thread.join(CLOSE_JOIN_MILLIS) }
            worker = null
        }
        codec?.let { decoder ->
            runCatching { decoder.stop() }
            runCatching { decoder.release() }
            codec = null
        }
        while (true) {
            val frame = frames.poll() ?: break
            frame.data.fill(0)
        }
    }

    private companion object {
        const val MIME = "video/avc"
        const val MAX_ACCESS_UNIT = 2 * 1024 * 1024
        const val QUEUE_FRAMES = 8

        /** The longest a stopping session waits for the decode thread; see [releaseCodec]. */
        const val CLOSE_JOIN_MILLIS = 80L

        /** True when the access unit carries only SPS/PPS and should not be presented. */
        fun onlyConfig(data: ByteArray): Boolean {
            var config = false
            var index = 0
            while (index + 4 < data.size) {
                if (data[index].toInt() == 0 && data[index + 1].toInt() == 0) {
                    val long = data[index + 2].toInt() == 0
                    if (data[index + 2].toInt() == 1 || (long && data[index + 3].toInt() == 1)) {
                        val at = index + if (long) 4 else 3
                        if (at >= data.size) break
                        val type = data[at].toInt() and 31
                        if (type in 1..5) return false
                        if (type == 7 || type == 8) config = true
                    }
                }
                index++
            }
            return config
        }
    }
}
