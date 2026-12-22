package io.github.bogdanr.polyorama.agent.windows

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.core.windows.Resolve
import io.github.bogdanr.polyorama.core.windows.Source
import io.github.bogdanr.polyorama.core.windows.Windows
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * One live camera playing into a surface (plan camera-windows v1): Media3's player for RTSP (the NVR's go2rtc,
 * over TCP) and HLS (webcams), video into the scene's texture or the overlay's view, sound at the volume asked.
 *
 * Every player call happens on one thread of its own ([looper]); the address is looked up (a source's [Source.steps])
 * off it. A stream that fails or ends is opened again after a pause that grows to a minute: a camera that went away
 * comes back by itself, and an address that changed is looked up again.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class LiveFeed(
    private val ctx: Context,
    val source: Source,
    /** The source's main stream instead of its small one. */
    val main: Boolean,
    private val looper: Looper = sharedLooper(),
    /**
     * A window's picture may be a few seconds old, so it keeps [WINDOW_MS] of it in hand: the network's hiccups do not show.
     * The overlay (somebody rings) and the stills want it at once.
     */
    private val patient: Boolean = false,
) {
    companion object {
        const val UA = "Mozilla/5.0 (Linux; Android 11) Polyorama"
        private val thread by lazy { HandlerThread("windows-play").apply { start() } }
        fun sharedLooper(): Looper = thread.looper
        private val lookup = Executors.newCachedThreadPool { r -> Thread(r, "windows-lookup").apply { isDaemon = true } }
        /** The token of a pending reopen (a pause cancels it). */
        private val RETRY = Any()
        private const val RETRY_MIN_MS = 1_000L
        private const val RETRY_MAX_MS = 60_000L
        private const val WINDOW_MS = 2_500
        /** Played this long: what failed before is over. */
        private const val WELL_MS = 30_000L

        /**
         * go2rtc takes `<stream>?video` when asked what is in it, but not `<stream>/trackID=0?video`, which is how Media3
         * then asks for the track: its query goes from that one request.
         */
        private object TrackSockets : javax.net.SocketFactory() {
            private val SETUP = Regex("^(SETUP \\S+/trackID=\\d+)\\?video ")
            private class S : java.net.Socket() {
                override fun getOutputStream(): java.io.OutputStream = object : java.io.FilterOutputStream(super.getOutputStream()) {
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        if (len < 6 || b[off] != 'S'.code.toByte()) { out.write(b, off, len); return }
                        out.write(SETUP.replace(String(b, off, len, Charsets.UTF_8), "$1 ").toByteArray())
                    }
                }
            }
            override fun createSocket(host: String, port: Int): java.net.Socket = S().apply { connect(java.net.InetSocketAddress(host, port), 10_000) }
            override fun createSocket(host: String, port: Int, l: java.net.InetAddress?, lp: Int) = createSocket(host, port)
            override fun createSocket(host: java.net.InetAddress, port: Int) = createSocket(host.hostAddress.orEmpty(), port)
            override fun createSocket(host: java.net.InetAddress, port: Int, l: java.net.InetAddress?, lp: Int) = createSocket(host, port)
        }

        /**
         * The H713's hardware H.265 decoder writes its pictures packed in a way only the screen can unpack: in a texture
         * they are stripes (p5, the cat feeder, 2026-12-23). There only the software one is offered.
         */
        private val DECODERS = androidx.media3.exoplayer.mediacodec.MediaCodecSelector { mime, secure, tunneling ->
            val all = androidx.media3.exoplayer.mediacodec.MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
            if (mime == androidx.media3.common.MimeTypes.VIDEO_H265 && android.os.Build.HARDWARE == "sun50iw12p1") 
                // by name: this Android says of none that it is software
                all.filter { it.name.startsWith("OMX.google.") || it.name.startsWith("c2.android.") }.ifEmpty { all } else all
        }

        /** GET [url] as text (a session API's JSON). */
        fun get(url: String, timeoutMs: Int = 8000): String {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = timeoutMs; c.readTimeout = timeoutMs
            c.setRequestProperty("User-Agent", UA)
            c.instanceFollowRedirects = true
            try {
                if (c.responseCode !in 200..299) throw IllegalStateException("HTTP ${c.responseCode}")
                return c.inputStream.use { i -> io.github.bogdanr.polyorama.agent.update.Updater.readUpTo(i, 256 * 1024) }.toString(Charsets.UTF_8)
            } finally { c.disconnect() }
        }
    }

    private val h = Handler(looper)
    private var player: ExoPlayer? = null
    @Volatile private var closed = false
    private var retryMs = RETRY_MIN_MS
    private var surface: Surface? = null
    private var textureView: TextureView? = null
    private var volume = 0f
    /**
     * Only its picture is asked for (go2rtc's `?video`): the stream has a track the player cannot even read the name of
     * (the cat feeder's G.726 sound comes as "m= 0 RTP/AVP 97"), which made it refuse the picture too.
     */
    private var pictureOnly = false
    /** When the stream last fell behind its live window (once in 30 s is caught up in place, more is a failure). */
    private var behindAt = 0L

    @Volatile var state = "connecting"; private set
    @Volatile var error = ""; private set
    @Volatile var videoW = 0; private set
    @Volatile var videoH = 0; private set
    /** A picture has been shown since the stream was (re)opened. */
    @Volatile var showing = false; private set
    /** When the first picture came (elapsed ms), for the scene's fade; 0 = none yet. */
    @Volatile var firstFrameMs = 0L; private set
    @Volatile var failures = 0; private set
    /** The video decoder in use (`c2.android.avc.decoder` = the software one) and the frames it dropped: how many windows a wall takes. */
    @Volatile var decoder = ""; private set
    @Volatile var dropped = 0L; private set
    /** Written by the scene: how often and how long its window had no picture, and since when it has none (elapsed ms, 0 = it has). */
    @Volatile var gaps = 0
    @Volatile var gapMs = 0L
    @Volatile var lostAt = 0L
    /** The address actually played, for the logs (redacted). */
    @Volatile var playing = ""; private set
    /** Called on the player thread when the first picture arrives (the overlay hides its still). */
    var onFirstFrame: (() -> Unit)? = null
    /** Called on the player thread with the picture's size. */
    var onSize: ((Int, Int) -> Unit)? = null
    /** Called on the player thread when sound starts or stops playing (a stream with an audio track, volume above 0). */
    var onAudio: ((Boolean) -> Unit)? = null

    /** Plays into [s] (the scene's SurfaceTexture). */
    fun start(s: Surface) { surface = s; h.post { open() } }

    /** Plays into [v] (the overlay); call on [looper]'s thread or any thread. */
    fun start(v: TextureView) { textureView = v; h.post { open() } }

    /** 0..1; 0 also stops decoding the sound. */
    fun volume(v: Float) {
        if (v == volume) return
        volume = v
        h.post { player?.let { applyVolume(it) } }
    }

    /** Paused: nothing draws it (the wall's dark pause, the menu over it); the stream is let go until [resume]. */
    @Volatile var paused = false; private set

    fun pause() {
        if (paused || closed) return
        paused = true
        h.post { try { player?.stop() } catch (e: Exception) {}; h.removeCallbacksAndMessages(RETRY); state = "paused"; showing = false }
    }

    fun resume() {
        if (!paused || closed) return
        paused = false
        h.post { open() }
    }

    /** It says it plays but no picture comes ([ms] now): opened again. (RTSP over TCP can stay silent for good.) */
    fun stalled(ms: Long) { h.post { if (showing && !paused) failed("no new picture for ${ms / 1000} s") } }

    fun close() {
        closed = true
        h.removeCallbacksAndMessages(null)
        h.post {
            player?.let { p -> try { p.clearVideoSurface(); p.release() } catch (e: Exception) {} }
            player = null
            state = "closed"
        }
    }

    private fun address(): String = if (main && source.main.isNotEmpty()) source.main else source.url

    private fun open() {
        if (closed) return
        state = "connecting"; showing = false
        if (source.steps.isEmpty() || main) { play(address()); return }
        lookup.execute {
            val u = try { Resolve.run(source.steps, { get(it) }) } catch (e: Exception) {
                h.post { failed("lookup: ${e.javaClass.simpleName}: ${e.message}") }
                return@execute
            }
            h.post { play(u) }
        }
    }

    private fun mediaSource(u: String): MediaSource {
        val scheme = u.substringBefore("://").lowercase()
        val item = MediaItem.fromUri(if (pictureOnly && scheme.startsWith("rtsp") && '?' !in u) "$u?video" else u)
        if (scheme == "rtsp" || scheme == "rtsps") {
            return RtspMediaSource.Factory().setForceUseRtpTcp(true).setTimeoutMs(10_000).setUserAgent(UA)
                .apply { if (pictureOnly) setSocketFactory(TrackSockets) }.createMediaSource(item)
        }
        val http = DefaultHttpDataSource.Factory().setUserAgent(UA).setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000).setReadTimeoutMs(15_000)
        val path = u.substringBefore('?').lowercase()
        return if (path.endsWith(".mp4") || path.endsWith(".ts") && !path.contains("m3u8")) ProgressiveMediaSource.Factory(http).createMediaSource(item)
        else HlsMediaSource.Factory(http).createMediaSource(item)
    }

    private fun play(u: String) {
        if (closed) return
        playing = Windows.redact(u)
        val p = player ?: build().also { player = it }
        try {
            p.setMediaSource(mediaSource(u))
            p.prepare()
            p.playWhenReady = true
        } catch (e: Exception) {
            failed("${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun build(): ExoPlayer {
        // A camera is live: start after half a second of it, keep a few seconds at most (a window that lags is no window).
        val load = DefaultLoadControl.Builder().apply {
            if (patient) setBufferDurationsMs(8_000, 15_000, WINDOW_MS, WINDOW_MS) else setBufferDurationsMs(1_500, 6_000, 500, 1_000)
        }.build()
        // When the hardware decoders run out (several windows), the next decoder (software) takes the stream.
        val renderers = DefaultRenderersFactory(ctx).setEnableDecoderFallback(true).setMediaCodecSelector(DECODERS)
        val p = ExoPlayer.Builder(ctx, renderers).setLooper(looper).setLoadControl(load).build()
        p.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), false)
        textureView?.let { p.setVideoTextureView(it) } ?: surface?.let { p.setVideoSurface(it) }
        applyVolume(p)
        p.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onVideoDecoderInitialized(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, name: String, initializedMs: Long, tookMs: Long) { decoder = name }
            override fun onDroppedVideoFrames(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, count: Int, elapsedMs: Long) { dropped += count }
        })
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(st: Int) {
                when (st) {
                    Player.STATE_READY -> { state = "playing"; retryMs = RETRY_MIN_MS }
                    Player.STATE_BUFFERING -> if (state != "playing") state = "connecting"
                    Player.STATE_ENDED -> failed("the stream ended")
                    else -> {}
                }
            }
            override fun onPlayerError(e: PlaybackException) {
                // A live HLS stream whose oldest segments went before the player got to them: back to the live edge, at once.
                val now = SystemClock.elapsedRealtime()
                if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW && now - behindAt > 30_000L) {
                    behindAt = now
                    try { p.seekToDefaultPosition(); p.prepare(); return } catch (x: Exception) {}
                }
                if (!pictureOnly && generateSequence<Throwable>(e) { it.cause }.take(8).any { it.message?.contains("Malformed SDP") == true }) {
                    pictureOnly = true
                    AgentLog.add("windows: ${source.id}: its sound cannot be read; only the picture")
                    h.post { open() }
                    return
                }
                failed("${e.errorCodeName}: ${e.message}")
            }
            override fun onVideoSizeChanged(v: VideoSize) {
                if (v.width > 0 && v.height > 0) {
                    // Anamorphic streams (rare on cameras) keep their shape.
                    videoW = (v.width * (if (v.pixelWidthHeightRatio > 0f) v.pixelWidthHeightRatio else 1f)).toInt(); videoH = v.height
                    onSize?.invoke(videoW, videoH)
                }
            }
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                onAudio?.invoke(tracks.isTypeSelected(C.TRACK_TYPE_AUDIO))
            }
            override fun onRenderedFirstFrame() {
                if (!showing) { showing = true; firstFrameMs = SystemClock.elapsedRealtime() }
                onFirstFrame?.invoke()
            }
        })
        return p
    }

    private fun applyVolume(p: ExoPlayer) {
        p.volume = volume
        val off = volume <= 0f
        if (p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO) != off)
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, off).build()
    }

    private fun failed(why: String) {
        if (closed) return
        if (showing && SystemClock.elapsedRealtime() - firstFrameMs > WELL_MS) { failures = 0; retryMs = RETRY_MIN_MS }
        failures++
        error = why.take(200)
        state = "retrying"
        showing = false
        if (failures == 1 || failures % 10 == 0) AgentLog.add("windows: ${source.id}${if (main) " (main)" else ""}: $error; again in ${retryMs / 1000} s")
        try { player?.stop() } catch (e: Exception) {}
        h.postAtTime({ if (!paused) open() }, RETRY, SystemClock.uptimeMillis() + retryMs)
        retryMs = minOf(retryMs * 2, RETRY_MAX_MS)
    }
}
