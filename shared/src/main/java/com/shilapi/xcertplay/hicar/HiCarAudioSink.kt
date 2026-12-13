package com.shilapi.xcertplay.hicar

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Plays the phone's AAC stream, one player per purpose.
 *
 * The phone separates its sound into streams and labels each with an Android usage: music, navigation
 * guidance, an assistant, a call, a ringtone. The previous version decoded all of them into one
 * `AudioTrack`, so a guidance prompt and the music it interrupts were the same sound on the same
 * channel and fought over the same focus.
 *
 * Now each [HiCarAudioRoute] owns a lane — its own queue, decoder and track, built lazily on the
 * first frame that belongs to it. Two consequences follow, and only one of them is about routing:
 *
 * - **Routing**: a lane's track can be pinned to a head unit channel number
 *   ([HiCarAudioSettings]), which is the only way to reach a vendor's dedicated navigation speaker.
 * - **Mixing**: when a non-media lane makes a sound, the media lane is attenuated locally
 *   ([DUCK_LEVEL]) for as long as that sound lasts. This is done here rather than with a second
 *   audio-focus request because the system sees one app, not five: two requests from the same app do
 *   not duck each other, they just fight over one focus. A local gain is what a car head unit does
 *   anyway.
 *
 * Focus is still requested once, for the media lane, and still honoured: when another app takes it
 * the media lane pauses and drains — on a head unit that is the difference between "navigation
 * prompt" and "both talking at once" when the car's own radio starts.
 *
 * The last thing this class owns is the driver's output level ([HiCarAudioSettings.mediaLevel],
 * [HiCarAudioSettings.navigationLevel]). It is applied in the sample pass beside the speed curve:
 * the level only attenuates, the curve only boosts, and the sum is what the track is fed. That is
 * the whole reason it lives here rather than on a system volume — the head unit's own knob belongs
 * to the car, its lowest notch can still be too loud, and this app may only turn its own.
 *
 * Ported from `AudioSink` in huducat586/hicar-android-receiver (MIT); the lane split and the channel
 * choice follow GGBondLab/OpenHC (GPL-3.0-only), `platform/media/AudioPlayer` and
 * `AudioStreamChoice`.
 */
internal class HiCarAudioSink(
    context: Context,
    private val onLog: (String) -> Unit,
    initial: HiCarAudioSettings = HiCarAudioSettings(),
) : AutoCloseable {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(AudioManager::class.java)
    private var focusRequest: Any? = null

    @Volatile private var settings = initial
    private val lanes = LinkedHashMap<HiCarAudioRoute, Lane>()

    /**
     * Frames per RTP stream, keyed by the SSRC-derived id.
     *
     * The same diagnostic as before: it shows whether the phone is really sending a second stream
     * before anything is routed, which is the difference between "the phone mixed guidance into
     * music" and "our split is broken".
     */
    private val streamFrames = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    @Volatile private var closed = false
    @Volatile private var focused = true

    /**
     * Whether the system asked us to make room rather than to stop.
     *
     * Kept apart from [focused] because the two have different answers: a duck is played quietly and
     * recovers by itself when the other app is done, a loss is played not at all.
     */
    @Volatile private var duckedBySystem = false

    /**
     * Whether the media lane currently holds audio focus.
     *
     * The screen needs it for one decision: the media-button session exists only while we hold focus,
     * because that is what makes the whole unit's media keys ours to hand to the phone. Reported from
     * the focus listener, which Android calls on the main thread.
     */
    @Volatile var onFocusChanged: ((Boolean) -> Unit)? = null
    @Volatile private var paused = false

    /**
     * Speed-linked gain per purpose, in dB.
     *
     * Music, guidance and calls each have their own value because the driver can hand the curve to
     * one and not the others (a call already has the phone's own processing, and a unit whose
     * navigation speaker is loud enough needs no help). Prompts, ringtones and everything else stay
     * at 0 dB: they are short cues whose level the phone chose deliberately.
     */
    @Volatile private var mediaGainDb = 0.0
    @Volatile private var navigationGainDb = 0.0
    @Volatile private var callGainDb = 0.0

    /**
     * The driver's output level per purpose, in dB, always ≤ 0.
     *
     * Separate from the speed gains because they answer different questions and have different
     * signs: the curve only ever adds (it exists for road noise), while the level only ever takes
     * away — the reason it exists is a volume knob whose lowest notch is already too loud. Both are
     * applied in the same pass over the samples, so they cannot fight: the sum is the gain, and the
     * limiter only engages when that sum is positive.
     */
    @Volatile private var mediaLevelDb = 0.0
    @Volatile private var navigationLevelDb = 0.0

    /** Until this instant (nanoTime) the media lane plays attenuated. */
    private val duckedUntil = AtomicLong(0)

    /**
     * Whether the phone says guidance is talking right now.
     *
     * It decides more than the duck: when the phone mixes guidance into the music, the music lane
     * has to move to the navigation channel for the prompt to follow the navigation volume at all.
     */
    @Volatile private var navigationPrompts = false

    /** When the current prompt started, so the move can wait out [HiCarAudioSettings.PROMPT_GRACE_MILLIS]. */
    @Volatile private var promptStartedAt = 0L

    /**
     * The router's answer to "does this phone split guidance into its own lane", wired in by the
     * session.
     *
     * There used to be a copy here as well, written only from a focus message. That is not the only
     * evidence — a packet numbered on bus 0 or bus 8 proves the same thing, and it usually arrives
     * first — so the two could disagree, and on 2026-12-09 they did: the stream had already proven
     * the split while this side still believed the phone mixed guidance into the music, and the first
     * prompt of a re-plugged session moved the music onto the navigation channel for a quarter of a
     * second. Asking the router removes the copy, so there is nothing left to disagree.
     */
    @Volatile var splitEvidence: () -> Boolean = { false }

    /** True when the platform has an AAC decoder; without one, the speaker stays unannounced. */
    val ready: Boolean

    init {
        val probe = MediaFormat.createAudioFormat(MIME, 48_000, 2)
        ready = MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(probe) != null
        if (!ready) onLog("audio: no AAC decoder in this image; the speaker service will not be announced")
        // The stored levels apply from the first frame: a driver who had to turn music down keeps it
        // down when the phone reconnects, without touching anything.
        mediaLevelDb = initial.levelDbFor(HiCarAudioRoute.MEDIA)
        navigationLevelDb = initial.levelDbFor(HiCarAudioRoute.NAVIGATION)
    }

    fun start() {
        if (!ready || closed) return
        requestFocus()
    }

    fun offer(frame: HiCarAudioFrame) {
        streamFrames.merge(frame.stream, 1L, Long::plus)
        if (closed) {
            frame.wipe()
            return
        }
        if (frame.route == HiCarAudioRoute.MEDIA && (!focused || paused)) {
            frame.wipe()
            return
        }
        // The lane is looked up and created under the same lock `close()` takes, so a frame that
        // passes the `closed` check cannot create a lane after the shutdown snapshot was taken.
        val lane = synchronized(lanes) {
            if (closed) null else lanes.getOrPut(frame.route) { Lane(frame.route) }
        }
        if (lane == null) {
            frame.wipe()
            return
        }
        lane.enqueue(frame)
    }

    fun reset() {
        // `lanes` is a plain map: it is read from the focus callback's thread and written from the
        // audio receive thread, so every traversal has to be a snapshot taken under the lock.
        val snapshot = synchronized(lanes) { lanes.values.toList() }
        for (lane in snapshot) lane.reset()
    }

    /**
     * Takes new channel choices and new output levels.
     *
     * The two halves behave differently on purpose, and the settings page says so:
     *
     * - a **level** is used when the samples are written, so it takes effect on the next block — the
     *   driver drags the slider and hears it while the music keeps playing;
     * - a **channel** belongs to an `AudioTrack`, and rebuilding a playing track cuts the sound for a
     *   few hundred milliseconds. So a channel change waits for the next track (the next track that
     *   lane builds, which is the next guidance prompt for the navigation lane).
     */
    fun updateSettings(next: HiCarAudioSettings) {
        if (next == settings) return
        val before = settings
        settings = next
        mediaLevelDb = next.levelDbFor(HiCarAudioRoute.MEDIA)
        navigationLevelDb = next.levelDbFor(HiCarAudioRoute.NAVIGATION)
        if (next.mediaLevel != before.mediaLevel || next.navigationLevel != before.navigationLevel) {
            onLog(HiCarAudioText.levels(next.mediaLevel, next.navigationLevel))
        }
        if (next.mediaStream != before.mediaStream || next.navigationStream != before.navigationStream) {
            onLog(
                "audio: channels media=${HiCarAudioSettings.label(next.mediaStream)}, " +
                    "navigation=${HiCarAudioSettings.label(next.navigationStream)} (from the next track on)",
            )
        }
    }

    /**
     * Music has to make room.
     *
     * The phone tells this side when its own guidance takes over the audio focus; on a session where
     * guidance is mixed into the music stream, that message is the only evidence that a prompt is
     * talking, and ducking here is what keeps the prompt audible over the music.
     */
    fun setNavigationFocus(active: Boolean) {
        if (active) holdDuck() else releaseDuck()
        if (navigationPrompts == active) return
        navigationPrompts = active
        promptStartedAt = System.nanoTime()
        // The move itself is the playback thread's decision (it needs [HiCarAudioSettings.PROMPT_GRACE_MILLIS]
        // to tell a phone that mixes from one that splits); this line only says what was heard and
        // what will follow. `buildTrack` logs the move when it happens.
        if (active && !navigationSplit() && settings.navigationStream != HiCarAudioSettings.AUTO) {
            onLog(
                "audio: guidance is talking; the music lane moves to " +
                    "${HiCarAudioSettings.label(settings.navigationStream)} in " +
                    "${HiCarAudioSettings.PROMPT_GRACE_MILLIS} ms unless the phone splits the prompt out first",
            )
        }
    }

    /** True when guidance has a lane of its own: the router's evidence, or a navigation lane existing. */
    private fun navigationSplit(): Boolean =
        splitEvidence() || laneExists(HiCarAudioRoute.NAVIGATION)

    /** How long the current prompt has been talking, which is what the grace is measured against. */
    private fun promptAgeMillis(): Long =
        if (!navigationPrompts) 0L else (System.nanoTime() - promptStartedAt) / 1_000_000

    /**
     * Sets the gain for the three lanes the speed curve may drive, in dB.
     *
     * Values are applied at write time on each playback thread, so a speed update never races a
     * buffer. A lane whose switch is off is passed 0 dB rather than left at its previous value,
     * which is what makes "turn it off during a session" take effect on the next block.
     */
    fun setSpeedGains(mediaDb: Double, navigationDb: Double, callDb: Double) {
        mediaGainDb = sanitize(mediaDb)
        navigationGainDb = sanitize(navigationDb)
        callGainDb = sanitize(callDb)
    }

    /** Convenience for the music lane alone, used by tests and by "stop the whole feature". */
    fun setSpeedGain(mediaDb: Double) {
        mediaGainDb = sanitize(mediaDb)
    }

    private fun sanitize(db: Double): Double =
        if (db.isFinite()) db.coerceIn(0.0, HiCarSpeedGainCurve.MAX_ALLOWED_DB) else 0.0

    private fun gainFor(route: HiCarAudioRoute): Double =
        speedGainFor(route) + levelGainFor(route)

    /** The part of the gain the speed curve asks for; always ≥ 0 dB. */
    private fun speedGainFor(route: HiCarAudioRoute): Double = when (route) {
        HiCarAudioRoute.MEDIA -> mediaGainDb
        HiCarAudioRoute.NAVIGATION -> navigationGainDb
        HiCarAudioRoute.CALL -> callGainDb
        else -> 0.0
    }

    /** The part of the gain the driver's output level asks for; always ≤ 0 dB. */
    private fun levelGainFor(route: HiCarAudioRoute): Double = when (route) {
        HiCarAudioRoute.MEDIA -> mediaLevelDb
        HiCarAudioRoute.NAVIGATION -> navigationLevelDb
        else -> 0.0
    }

    /** A level in the words the log uses: a signed dB figure, or `silent` at zero. */
    private fun decibels(level: Int): String = HiCarAudioText.decibels(level)

    /** The gain currently applied to music, for the settings screen. */
    val currentSpeedGainDb: Double get() = mediaGainDb

    /** Plays a short tone on the music channel; false when there is nothing to play it through. */
    fun previewMedia(): Boolean = preview(HiCarAudioRoute.MEDIA)

    /** Plays a short tone on the navigation channel; false when there is nothing to play it through. */
    fun previewNavigation(): Boolean = preview(HiCarAudioRoute.NAVIGATION)

    /** Which channels are in force, for the settings page to describe. */
    fun describe(): String =
        "music ${HiCarAudioSettings.label(settings.mediaStream)} at ${settings.mediaLevel}%, " +
            "navigation ${HiCarAudioSettings.label(settings.navigationStream)} at ${settings.navigationLevel}%"

    override fun close() {
        if (closed) return
        closed = true
        // Snapshot under the lock, then shut the lanes down outside it: `lane()` must not be able to
        // add one behind the sweep, and closing a lane joins its thread, which must not hold a lock
        // the audio thread needs to finish.
        val snapshot = synchronized(lanes) {
            val taken = lanes.values.toList()
            lanes.clear()
            taken
        }
        for (lane in snapshot) lane.close()
        abandonFocus()
    }

    // ------------------------------------------------------------------ lanes

    /** True when a lane for this purpose already exists; the map is read under its lock. */
    private fun laneExists(route: HiCarAudioRoute): Boolean = synchronized(lanes) { lanes.containsKey(route) }

    /**
     * One purpose's player.
     *
     * Every field here used to exist once for the whole sink. Copying them per lane is what makes a
     * navigation prompt able to be on a different channel, with a different decoder, without
     * touching the music's buffer.
     */
    private inner class Lane(val route: HiCarAudioRoute) {
        private val queue = ArrayBlockingQueue<HiCarAudioFrame>(QUEUE_FRAMES)
        private var worker: Thread? = null
        private var decoder: MediaCodec? = null
        private var track: AudioTrack? = null
        private var rate = 0
        private var channels = 0
        private var encoding = AudioFormat.ENCODING_PCM_16BIT
        private var decoded = 0L
        private var appliedVolume = -1f

        /** Reused by [write]; only ever touched on this lane's playback thread. */
        private var scratch = ByteArray(0)

        /** The channel the current track was built on, and what it plays, so a change can be seen. */
        private var builtStream = Int.MIN_VALUE
        private var builtCodec = HiCarAudioCodec.AAC

        /** Blocks this lane has recovered from, so the log can be throttled without losing the count. */
        private var failures = 0L
        @Volatile private var closed = false

        fun enqueue(frame: HiCarAudioFrame) {
            synchronized(this) {
                if (closed) {
                    frame.wipe()
                    return
                }
                startWorker()
                if (!queue.offer(frame)) {
                    // Dropping the oldest keeps latency bounded: audio a second late is worse than a
                    // click, and a queue that grows without limit ends up minutes behind.
                    queue.poll()?.wipe()
                    if (!queue.offer(frame)) frame.wipe()
                }
            }
        }

        fun reset() {
            while (true) {
                val frame = queue.poll() ?: break
                frame.wipe()
            }
            val audio = track
            if (audio != null) runCatching { audio.pause(); audio.flush(); audio.play() }
        }

        fun close() {
            closed = true
            worker?.let { thread ->
                // Interrupt first: a lane waiting on `queue.poll` wakes at once, and a lane blocked in
                // `AudioTrack.write` still gets at most the short join below. `close()` runs on the
                // caller's thread (the stop path is the main thread), so the wait is bounded tightly:
                // five lanes at 300 ms each used to be a second and a half of frozen screen.
                runCatching { thread.interrupt() }
                runCatching { thread.join(CLOSE_JOIN_MILLIS) }
                worker = null
            }
            queue.forEach { it.wipe() }
            queue.clear()
            track?.let { audio ->
                runCatching { audio.pause() }
                runCatching { audio.flush() }
                runCatching { audio.release() }
            }
            track = null
            decoder?.let { codec ->
                runCatching { codec.stop() }
                runCatching { codec.release() }
            }
            decoder = null
        }

        private fun startWorker() {
            val current = worker
            if (current != null && current.isAlive) return
            // A thread that has stopped while frames keep arriving is the failure mode that made the
            // car go silent on 2026-12-08: the frame never reached the speaker again, and nothing said
            // so. Starting a new one is cheap; the log records why it was needed.
            if (current != null) onLog(HiCarAudioText.restarted(route.name.lowercase()))
            worker = Thread({ run() }, "hicar-audio-${route.name.lowercase()}").also {
                it.isDaemon = true
                it.start()
            }
        }

        private fun run() {
            var pending: HiCarAudioFrame? = null
            val info = MediaCodec.BufferInfo()
            while (!closed && !this@HiCarAudioSink.closed) {
                try {
                    pending = step(pending, info)
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                } catch (failure: IOException) {
                    pending = recover(pending, failure.message ?: "I/O failure")
                } catch (failure: RuntimeException) {
                    // Nothing a single block can do may end the lane. A format string used to be able
                    // to (`IllegalFormatConversionException` from the limiter line), which stopped
                    // playback for the rest of the session with the picture still running.
                    pending = recover(pending, failure.javaClass.simpleName)
                }
            }
            pending?.wipe()
        }

        /** One iteration of the play loop; returns the frame still waiting to be fed, if any. */
        private fun step(pendingIn: HiCarAudioFrame?, info: MediaCodec.BufferInfo): HiCarAudioFrame? {
            var pending = pendingIn
            // A prompt starting or ending can change which channel the music belongs on. The rebuild
            // happens here, on the playback thread, so it cannot race a write.
            val wantedStream = wantedStream()
            if (track != null && builtStream != wantedStream) {
                buildTrack(rate, channels, encoding, builtCodec)
            }
            if (route == HiCarAudioRoute.MEDIA && paused) {
                pending?.wipe()
                applyVolume(0f)
                Thread.sleep(20)
                return null
            }
            // An idle lane still has to notice that the duck is over, or the music would stay quiet
            // until the next track starts.
            applyVolume(targetVolume())
            if (pending == null) pending = queue.poll(IDLE_POLL_MILLIS, TimeUnit.MILLISECONDS)
            val frame = pending
            if (frame != null && frame.codec == HiCarAudioCodec.PCM) {
                // PCM needs no decoder: it is already what an AudioTrack takes. The rate and channel
                // count are the ones the phone declared, and nothing in the stream says otherwise.
                if (track == null || frame.sampleRate != rate || frame.channels != channels) {
                    rate = frame.sampleRate
                    channels = frame.channels
                    buildTrack(
                        frame.sampleRate,
                        frame.channels,
                        AudioFormat.ENCODING_PCM_16BIT,
                        HiCarAudioCodec.PCM,
                    )
                }
                writePcm(frame.data, frame.bigEndian)
                frame.wipe()
                pending = null
            } else if (frame != null) {
                if (decoder == null || frame.sampleRate != rate || frame.channels != channels) {
                    decoder?.let { old -> runCatching { old.stop() }; runCatching { old.release() } }
                    decoder = createDecoder(frame.sampleRate, frame.rateIndex, frame.channels)
                    rate = frame.sampleRate
                    channels = frame.channels
                }
                val codec = decoder ?: return pending
                val input = codec.dequeueInputBuffer(5_000)
                if (input >= 0) {
                    val buffer = codec.getInputBuffer(input) ?: throw IOException("AAC input buffer")
                    if (buffer.capacity() < frame.data.size) throw IOException("AAC input capacity")
                    buffer.clear()
                    buffer.put(frame.data)
                    codec.queueInputBuffer(input, 0, frame.data.size, 0, 0)
                    frame.wipe()
                    pending = null
                }
            }
            val codec = decoder
            val output = codec?.dequeueOutputBuffer(info, 5_000) ?: MediaCodec.INFO_TRY_AGAIN_LATER
            when {
                output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val actual = codec?.outputFormat ?: return pending
                    val sampleRate = actual.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    val channelCount = actual.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    val pcmEncoding = if (actual.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        actual.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    } else {
                        AudioFormat.ENCODING_PCM_16BIT
                    }
                    if (pcmEncoding != AudioFormat.ENCODING_PCM_16BIT || channelCount !in 1..2) {
                        throw IOException("AAC output PCM format")
                    }
                    buildTrack(sampleRate, channelCount, pcmEncoding)
                }

                output >= 0 -> {
                    try {
                        if (info.size > 0) write(codec?.getOutputBuffer(output))
                    } finally {
                        codec?.releaseOutputBuffer(output, false)
                    }
                }
            }
            return pending
        }

        /**
         * Throws away what cannot be played and builds it again on the next block.
         *
         * Called for a failed block, never for a closed lane. The decoder and the track are the two
         * things that can wedge, so both go; the frame that failed goes with them. Retries back off
         * so a format the decoders refuse cannot turn into a busy loop, and the tenth failure and
         * every twentieth after it are logged — the first three are worth a line on their own.
         */
        private fun recover(pending: HiCarAudioFrame?, reason: String): HiCarAudioFrame? {
            pending?.wipe()
            if (closed || this@HiCarAudioSink.closed) return null
            failures++
            if (failures <= 3 || failures % 20 == 0L) {
                onLog(HiCarAudioText.recovered(route.name.lowercase(), reason, failures))
            }
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            decoder = null
            runCatching { track?.pause() }
            runCatching { track?.flush() }
            runCatching { track?.release() }
            track = null
            builtStream = Int.MIN_VALUE
            appliedVolume = -1f
            rate = 0
            channels = 0
            runCatching { Thread.sleep(minOf(1_000L, 50L * failures)) }
            return null
        }

        private fun createDecoder(sampleRate: Int, rateIndex: Int, channelCount: Int): MediaCodec {
            val format = MediaFormat.createAudioFormat(MIME, sampleRate, channelCount)
            format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 8192)
            // AAC-LC, the rate table index, and the channel configuration — the three fields an
            // Android AAC decoder needs when it is fed raw access units without in-band configuration.
            val asc = (2 shl 11) or (rateIndex shl 7) or (channelCount shl 3)
            format.setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf((asc ushr 8).toByte(), asc.toByte())))
            val created = MediaCodec.createDecoderByType(MIME)
            created.configure(format, null, null, 0)
            created.start()
            return created
        }

        private fun buildTrack(
            sampleRate: Int,
            channelCount: Int,
            pcmEncoding: Int,
            codec: HiCarAudioCodec = HiCarAudioCodec.AAC,
        ) {
            val moving = track != null
            track?.let { old ->
                runCatching { old.pause() }
                runCatching { old.flush() }
                runCatching { old.release() }
            }
            encoding = pcmEncoding
            appliedVolume = -1f
            val stream = wantedStream()
            val built = makeTrack(sampleRate, channelCount, pcmEncoding, stream, route)
            track = built
            builtStream = stream
            builtCodec = codec
            built.play()
            val channel = HiCarAudioSettings.label(stream)
            if (moving) {
                onLog("audio: ${route.name.lowercase()} lane moved to $channel")
            } else {
                onLog(
                    "audio: ${route.name.lowercase()} lane started, ${codec.name} $sampleRate Hz, " +
                        "$channelCount channel(s), $channel",
                )
            }
            if (route == HiCarAudioRoute.CALL || route == HiCarAudioRoute.RINGTONE) {
                // A call the phone carries over HiCar is invisible in the protocol: it arrives as
                // usage 2 on a lane the driver never chose, and whether it is audible depends on a
                // stream this app did not pick. 2026-12-10 22:02 had such a call with nothing in the
                // log saying which stream it landed on, so the facts that decide audibility go here.
                val volume = manager?.let { audio ->
                    val current = runCatching { audio.getStreamVolume(stream) }.getOrDefault(-1)
                    val max = runCatching { audio.getStreamMaxVolume(stream) }.getOrDefault(-1)
                    if (current >= 0 && max > 0) "system volume $current/$max" else "system volume unreadable"
                } ?: "no AudioManager"
                onLog(
                    "audio: ${route.name.lowercase()} lane on $channel, $volume — the phone is sending " +
                        "this lane to this car",
                )
            }
        }

        /** The channel this lane belongs on right now; see [HiCarAudioSettings.streamForMedia]. */
        private fun wantedStream(): Int =
            if (route == HiCarAudioRoute.MEDIA) {
                settings.streamForMedia(
                    navigationPrompt = this@HiCarAudioSink.navigationPrompts,
                    navigationSplit = this@HiCarAudioSink.navigationSplit(),
                    promptAgeMillis = this@HiCarAudioSink.promptAgeMillis(),
                )
            } else {
                settings.streamFor(route)
            }

        private fun targetVolume(): Float {
            if (route != HiCarAudioRoute.MEDIA) return 1f
            if (paused || !focused) return 0f
            if (duckedBySystem) return SYSTEM_DUCK_LEVEL
            return if (System.nanoTime() < duckedUntil.get()) DUCK_LEVEL else 1f
        }

        private fun applyVolume(volume: Float) {
            if (appliedVolume == volume) return
            appliedVolume = volume
            track?.let { runCatching { it.setVolume(volume) } }
        }

        /** Decoded AAC straight from the decoder's output buffer. */
        private fun write(buffer: ByteBuffer?) {
            val pcm = buffer ?: return
            if (route == HiCarAudioRoute.MEDIA && (paused || !focused)) return
            if (!pcm.hasRemaining()) return
            // AudioTrack can only take a byte array, so the buffer has to be copied out — but not
            // allocated every block: one scratch buffer per lane, grown on demand, is enough. The
            // allocation itself used to be paid 25 times a second per lane for the whole session.
            val needed = pcm.remaining()
            if (scratch.size < needed) scratch = ByteArray(needed)
            pcm.get(scratch, 0, needed)
            writeSamples(scratch, needed)
        }

        /**
         * PCM taken straight off the wire.
         *
         * Nothing decodes it; the only work before the write is the byte swap a big-endian phone
         * needs. Everything else is already 16-bit little-endian, which is what the track takes.
         */
        private fun writePcm(data: ByteArray, bigEndian: Boolean) {
            if (route == HiCarAudioRoute.MEDIA && (paused || !focused)) return
            if (data.isEmpty()) return
            if (bigEndian) {
                var index = 0
                while (index + 1 < data.size) {
                    val first = data[index]
                    data[index] = data[index + 1]
                    data[index + 1] = first
                    index += 2
                }
            }
            writeSamples(data)
        }

        /** Applies the speed gain and the output level, then blocks until the track takes every byte. */
        private fun writeSamples(samples: ByteArray, size: Int = samples.size) {
            val audio = track ?: return
            val speedDb = speedGainFor(route)
            val levelDb = levelGainFor(route)
            val gain = speedDb + levelDb
            // A non-media lane making a sound is what the music has to make room for.
            if (route != HiCarAudioRoute.MEDIA) holdDuck()
            var written = 0
            val stats = HiCarPcmGain.applyPcm16(samples, 0, size, gain)
            if (gain != 0.0 && stats.limited > 0 && (decoded <= 3 || decoded % 400 == 0L)) {
                onLog(
                    HiCarAudioText.limiter(
                        lane = route.name.lowercase(),
                        gainDb = gain,
                        speedDb = speedDb,
                        levelDb = levelDb,
                        limited = stats.limited,
                        samples = stats.samples,
                    ),
                )
            }
            var offset = 0
            while (offset < size && !closed && !this@HiCarAudioSink.closed) {
                val count = audio.write(samples, offset, size - offset, AudioTrack.WRITE_BLOCKING)
                if (count < 0) throw IOException("audio write failed")
                if (count == 0) break
                offset += count
                written += count
            }
            if (written > 0) {
                decoded++
                if (decoded <= 3 || decoded % 400 == 0L) {
                    val lanesText = streamFrames.entries.sortedBy { it.key }
                        .joinToString(", ") { "${it.key}=${it.value}" }
                    onLog(HiCarAudioText.blocks(decoded, route.name.lowercase(), gain, lanesText))
                }
            }
        }
    }

    // ------------------------------------------------------------------ track building

    /**
     * Builds a track for one geometry on one channel.
     *
     * A channel of zero keeps the usage-based track this receiver has always used. Anything else goes
     * through the legacy constructor, which is the only way to name a channel the platform does not
     * know — and a head unit's navigation speaker is usually one of those. A ROM that refuses the
     * number gets the usage route back with a line in the log, because silently losing audio would
     * look like the phone's fault.
     */
    private fun makeTrack(
        sampleRate: Int,
        channelCount: Int,
        pcmEncoding: Int,
        streamType: Int,
        route: HiCarAudioRoute,
    ): AudioTrack {
        val channelMask = if (channelCount == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val minimum = AudioTrack.getMinBufferSize(sampleRate, channelMask, pcmEncoding)
        if (minimum < 1) throw IOException("audio buffer unavailable")
        val bytes = maxOf(minimum * 2, sampleRate * channelCount * 2 / 10)
        if (streamType != 0) {
            val pinned = runCatching {
                @Suppress("DEPRECATION")
                AudioTrack(streamType, sampleRate, channelMask, pcmEncoding, bytes, AudioTrack.MODE_STREAM)
            }.getOrNull()
            if (pinned != null && pinned.state == AudioTrack.STATE_INITIALIZED) return pinned
            pinned?.let { refused -> runCatching { refused.release() } }
            onLog("audio: channel $streamType is not usable on this ROM; ${route.name.lowercase()} uses the usage route")
        }
        val built = AudioTrack.Builder()
            .setAudioAttributes(attributesFor(route))
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(pcmEncoding)
                    .setSampleRate(sampleRate)
                    .setChannelMask(channelMask)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(bytes)
            .build()
        if (built.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { built.release() }
            throw IOException("AudioTrack state")
        }
        return built
    }

    /**
     * The usage each lane declares.
     *
     * These are what the head unit uses when no channel number is chosen, and they are also what
     * decides whether the system can duck this sound on its own. Navigation deliberately asks for
     * guidance rather than music: a unit that has a "navigation" volume knob keys off this.
     */
    private fun attributesFor(route: HiCarAudioRoute): AudioAttributes {
        val usage = when (route) {
            HiCarAudioRoute.MEDIA -> AudioAttributes.USAGE_MEDIA
            HiCarAudioRoute.NAVIGATION -> AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
            HiCarAudioRoute.VOICE -> AudioAttributes.USAGE_ASSISTANCE_SONIFICATION
            HiCarAudioRoute.CALL -> AudioAttributes.USAGE_VOICE_COMMUNICATION
            HiCarAudioRoute.RINGTONE -> AudioAttributes.USAGE_NOTIFICATION_RINGTONE
        }
        val contentType = when (route) {
            HiCarAudioRoute.MEDIA -> AudioAttributes.CONTENT_TYPE_MUSIC
            HiCarAudioRoute.NAVIGATION -> AudioAttributes.CONTENT_TYPE_SPEECH
            HiCarAudioRoute.CALL -> AudioAttributes.CONTENT_TYPE_SPEECH
            HiCarAudioRoute.RINGTONE -> AudioAttributes.CONTENT_TYPE_SONIFICATION
            HiCarAudioRoute.VOICE -> AudioAttributes.CONTENT_TYPE_SONIFICATION
        }
        return AudioAttributes.Builder().setUsage(usage).setContentType(contentType).build()
    }

    // ------------------------------------------------------------------ ducking

    private fun holdDuck() {
        duckedUntil.set(System.nanoTime() + DUCK_HOLD_NANOS)
    }

    private fun releaseDuck() {
        duckedUntil.set(0)
    }

    // ------------------------------------------------------------------ preview

    private fun preview(route: HiCarAudioRoute): Boolean {
        if (!ready) {
            onLog("audio: no decoder in this image, so nothing can be previewed")
            return false
        }
        val pcm = runCatching { HiCarPreviewTone.pcm16() }.getOrNull() ?: return false
        val streamType = settings.streamFor(route)
        val name = route.name.lowercase()
        // The tone is generated at full scale, so the output level has to be applied to it here for
        // the preview to answer the question it is asked ("is this quiet enough?"). The speed gain is
        // deliberately left out: in a parked car it is 0 dB, and a preview that was suddenly loud
        // would be measuring the wrong thing.
        val level = if (route == HiCarAudioRoute.MEDIA) settings.mediaLevel else settings.navigationLevel
        val levelDb = levelGainFor(route)
        if (level <= HiCarAudioSettings.MIN_LEVEL) {
            onLog("audio: the $name level is 0%, so its preview will be silent")
        }
        Thread({
            var audio: AudioTrack? = null
            try {
                audio = makeTrack(HiCarPreviewTone.SAMPLE_RATE, 2, AudioFormat.ENCODING_PCM_16BIT, streamType, route)
                audio.play()
                HiCarPcmGain.applyPcm16(pcm, 0, pcm.size, levelDb)
                var offset = 0
                while (offset < pcm.size) {
                    val count = audio.write(pcm, offset, pcm.size - offset, AudioTrack.WRITE_BLOCKING)
                    if (count <= 0) break
                    offset += count
                }
                // The head unit reports "write returned" long before the amplifier has finished.
                Thread.sleep(PREVIEW_TAIL_MILLIS)
            } catch (failure: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (failure: Exception) {
                onLog("audio: preview on $name failed (${failure.javaClass.simpleName})")
            } finally {
                runCatching { audio?.stop() }
                runCatching { audio?.release() }
            }
        }, "hicar-audio-preview-$name").also {
            it.isDaemon = true
            it.start()
        }
        onLog(
            "audio: preview tone on $name (${HiCarAudioSettings.label(streamType)}, " +
                "$level%, ${decibels(level)})",
        )
        return true
    }

    // ------------------------------------------------------------------ focus

    private fun requestFocus() {
        val audioManager = manager ?: return
        val change: (Int) -> Unit = { value ->
            val before = focused
            when (value) {
                // A duck is not a loss: the other app wants to be heard over us, which on a head unit
                // is a short system prompt, not a reason to stop the music and rebuild it later.
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    focused = true
                    duckedBySystem = true
                }
                AudioManager.AUDIOFOCUS_GAIN -> {
                    focused = true
                    duckedBySystem = false
                }
                else -> {
                    focused = false
                    duckedBySystem = false
                }
            }
            paused = !focused
            if (!focused) reset()
            // This used to be silent, so a session that went quiet because the car's own audio took
            // the focus looked exactly like a broken stream in the log.
            if (before != focused || value == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                onLog(
                    "audio: focus ${focusName(value)}; the music lane " +
                        if (focused) {
                            if (duckedBySystem) "ducks to ${(SYSTEM_DUCK_LEVEL * 100).toInt()}%" else "plays at its own level"
                        } else {
                            "pauses"
                        },
                )
            }
            onFocusChanged?.invoke(focused)
            Unit
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                // False on purpose: this side ducks by itself, so it wants the system's "make room"
                // callback (LOSS_TRANSIENT_CAN_DUCK) rather than a transient loss that pauses the
                // lane and rebuilds it afterwards.
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(change)
                .build()
            focusRequest = request
            focused = audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            focused = audioManager.requestAudioFocus(change, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN) ==
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
        if (!focused) onLog("audio: focus unavailable; the speaker service will stay silent until it returns")
        onFocusChanged?.invoke(focused)
    }

    private fun abandonFocus() {
        val audioManager = manager ?: return
        val request = focusRequest
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && request is android.media.AudioFocusRequest) {
            runCatching { audioManager.abandonAudioFocusRequest(request) }
        } else {
            @Suppress("DEPRECATION")
            runCatching { audioManager.abandonAudioFocus(null) }
        }
        focusRequest = null
    }

    /** The focus callback's constant as a name, so the log says which one arrived. */
    private fun focusName(value: Int): String = when (value) {
        AudioManager.AUDIOFOCUS_GAIN -> "granted"
        AudioManager.AUDIOFOCUS_LOSS -> "lost"
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> "lost for now"
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> "the system wants room"
        else -> "changed ($value)"
    }

    private companion object {
        const val MIME = "audio/mp4a-latm"
        const val QUEUE_FRAMES = 48

        /** How long an idle lane waits before it re-checks its volume. */
        const val IDLE_POLL_MILLIS = 100L

        /** The longest a stopping session waits for one playback thread; see [Lane.close]. */
        const val CLOSE_JOIN_MILLIS = 80L

        /** Music drops to about -10 dB while a prompt is talking. */
        const val DUCK_LEVEL = 0.32f

        /** And to about -14 dB when the system asks for room, which is a different thing entirely. */
        const val SYSTEM_DUCK_LEVEL = 0.20f

        /**
         * How long one prompt keeps the music down.
         *
         * The phone does not say when a prompt ends — there is no "done" message, only the next
         * stream's data. One and a half seconds covers a long turn instruction and is short enough
         * that music comes back before the driver notices.
         */
        const val DUCK_HOLD_NANOS = 1_500_000_000L

        /** Let the amplifier finish the preview tone; `write` returns when the buffer is accepted. */
        const val PREVIEW_TAIL_MILLIS = 150L
    }
}
