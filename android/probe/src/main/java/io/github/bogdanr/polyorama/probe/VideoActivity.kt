package io.github.bogdanr.polyorama.probe

import android.app.Activity
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import java.io.File
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Plan 0.4 video spike. Loops one clip with Media3 and measures, per 5 s window: frames shown,
 * frames dropped, the on-screen interval of each frame in vsyncs (30 fps on 60 Hz should be
 * all 2s), and, in sync mode, the error between the frame actually on screen and the frame
 * the shared timeline wants: target = (show_time - t0) mod period, show time from SNTP.
 *
 *   am start -n io.github.bogdanr.polyorama.probe/.VideoActivity --es file avc-720.mp4
 *       [--es mode free|speed|sync] [--ef speed 1.01] [--el t0 <unix ms>] [--el period_us N]
 *       [--ef maxdev 0.01] [--es ntp 192.168.0.1]
 *
 * Files are read from the app's external files dir (adb push to
 * /sdcard/Android/data/io.github.bogdanr.polyorama.probe/files/). Live control over HTTP: GET /video,
 * POST /video/speed?x=1.01 (fixed speed), POST /video/sync (back to the sync controller).
 * Keeps the screen on, like RenderActivity.
 */
@OptIn(UnstableApi::class)
class VideoActivity : Activity() {
    companion object {
        private const val WINDOW_MS = 5000L
        private const val TICK_MS = 200L
        private const val SEEK_ABOVE_MS = 200.0
        private const val TAU_MS = 3000.0

        @Volatile
        private var current: VideoActivity? = null
        private val lock = Any()
        private val notes = ArrayList<String>()
        private val windows = ArrayList<String>()
        private var startMs = 0L

        fun note(msg: String) = synchronized(lock) {
            notes.add(String.format(Locale.US, "%.1fs %s", (SystemClock.elapsedRealtime() - startMs) / 1000.0, msg))
            if (notes.size > 200) notes.removeAt(0)
        }

        fun report(): String = synchronized(lock) {
            val a = current
            buildString {
                append("# video ${a?.status() ?: "not running"}\n")
                notes.forEach { append("# note ").append(it).append('\n') }
                append("t_s,mode,speed,frames,dropped,iv1,iv2,iv3,iv4p,err_med_ms,err_p95abs_ms,err_min_ms,err_max_ms,seeks,rtt_ms\n")
                windows.forEach { append(it).append('\n') }
            }
        }

        fun setSpeed(x: Float): String {
            val a = current ?: return "VideoActivity not running\n"
            a.handler.post { a.mode = "speed"; a.applySpeed(x) }
            return "mode=speed speed=$x\n"
        }

        fun setSync(): String {
            val a = current ?: return "VideoActivity not running\n"
            if (a.t0Ms == 0L) return "no t0 (start with --el t0 <unix ms>)\n"
            a.handler.post { a.mode = "sync" }
            return "mode=sync\n"
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null
    private lateinit var player: ExoPlayer
    private var file = ""
    @Volatile private var mode = "free"
    private var speed = 1f
    private var t0Ms = 0L
    @Volatile private var periodUs = 0L // loop length; from the intent, else the player's duration
    private var maxDev = 0.01
    private var ntpHost = "192.168.0.1"
    private var vsyncNs = 16_666_667L
    private var decoder = "?"
    private var format = "?"

    // SNTP state, written by the sntp thread.
    @Volatile private var offsetNs = Long.MIN_VALUE
    @Volatile private var rttMs = -1.0
    @Volatile private var running = true

    // Frame state, written on the playback thread; guarded by `frameLock`.
    private val frameLock = Any()
    private var lastReleaseNs = 0L
    private val iv = IntArray(5)
    private var frames = 0
    private var dropped = 0
    private val errs = ArrayList<Double>()
    private var lastErrMs = Double.NaN
    private var lastErrAtNs = 0L

    private var seeks = 0
    private var lastSeekMs = 0L
    private var seekLeadMs = 300.0
    private var pendingSeekCheck = false
    private var windowStartMs = 0L

    private fun status() = "file=$file mode=$mode speed=$speed decoder=$decoder format=$format t0=$t0Ms " +
        "period_us=$periodUs maxdev=$maxDev ntp=$ntpHost offset_ms=${if (offsetNs == Long.MIN_VALUE) "?" else "%.1f".format(Locale.US, (offsetNs - (System.currentTimeMillis() * 1_000_000L - System.nanoTime())) / 1e6)} " +
        "rtt_ms=$rttMs seek_lead_ms=${seekLeadMs.roundToInt()} seeks=$seeks"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        ProbeService.start(this)

        file = intent.getStringExtra("file") ?: "avc-720.mp4"
        mode = intent.getStringExtra("mode") ?: "free"
        speed = intent.getFloatExtra("speed", 1f)
        t0Ms = intent.getLongExtra("t0", 0L)
        periodUs = intent.getLongExtra("period_us", 0L)
        maxDev = intent.getFloatExtra("maxdev", 0.01f).toDouble()
        ntpHost = intent.getStringExtra("ntp") ?: ntpHost
        @Suppress("DEPRECATION")
        val hz = windowManager.defaultDisplay.refreshRate
        vsyncNs = (1e9 / hz).toLong()

        synchronized(lock) { notes.clear(); windows.clear(); startMs = SystemClock.elapsedRealtime() }
        current = this
        note("display ${hz}Hz")
        decoderCaps().forEach { note(it) }

        val f = listOf(getExternalFilesDir(null)?.let { File(it, file) }, File("/data/local/tmp/hy300video", file))
            .firstOrNull { it != null && it.canRead() }
        if (f == null) {
            note("ERROR file not found: $file")
            setContentView(View(this).apply { setBackgroundColor(0xff000000.toInt()) })
            return
        }
        note("file ${f.path} ${f.length()} bytes")

        val surface = SurfaceView(this)
        setContentView(surface)
        player = ExoPlayer.Builder(this).build().apply {
            setVideoSurfaceView(surface)
            repeatMode = Player.REPEAT_MODE_ONE
            volume = 0f
            setVideoFrameMetadataListener(frameListener)
            addAnalyticsListener(analytics)
            setMediaItem(MediaItem.fromUri(Uri.fromFile(f)))
            prepare()
            playWhenReady = true
        }
        if (mode == "speed") applySpeed(speed)
        if (mode == "sync" && t0Ms == 0L) { note("sync without t0, using free"); mode = "free" }

        // v3 4.1: Wi-Fi power save adds 100s of ms to SNTP round trips.
        @Suppress("DEPRECATION")
        wifiLock = (applicationContext.getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager)
            .createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "hy300:video").apply { acquire() }
        thread(name = "sntp", isDaemon = true) { if (ntpHost == "agent") agentClockLoop() else sntpLoop() }
        windowStartMs = SystemClock.elapsedRealtime()
        handler.postDelayed(tick, TICK_MS)
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        if (::player.isInitialized) player.release()
        wifiLock?.let { if (it.isHeld) it.release() }
        if (current === this) current = null
        note("end")
        super.onDestroy()
    }

    private fun decoderCaps(): List<String> =
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }.flatMap { ci ->
            ci.supportedTypes.filter { it == MediaFormat.MIMETYPE_VIDEO_AVC || it == MediaFormat.MIMETYPE_VIDEO_HEVC }.map { t ->
                val c = ci.getCapabilitiesForType(t)
                val profiles = c.profileLevels.map { it.profile }.distinct().sorted()
                val main10 = t == MediaFormat.MIMETYPE_VIDEO_HEVC &&
                    MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 in profiles
                "codec ${ci.name} $t hw=${ci.isHardwareAccelerated} profiles=$profiles" +
                    (if (t == MediaFormat.MIMETYPE_VIDEO_HEVC) " main10=$main10" else "") +
                    " max=${c.videoCapabilities?.supportedWidths?.upper}x${c.videoCapabilities?.supportedHeights?.upper}"
            }
        }

    /**
     * `--es ntp agent`: take the show clock from the agent on this unit (GET 127.0.0.1:8400/api/clock)
     * instead of querying the router. The router answers ~1 NTP query per 8 s per client, so the probe's
     * own bursts and the agent's would starve each other. Both processes share CLOCK_MONOTONIC, so the
     * agent's mono->show offset applies here unchanged (no request latency in it).
     */
    private fun agentClockLoop() {
        var prev = Long.MIN_VALUE
        var fails = 0
        while (running) {
            try {
                val body = java.net.Socket("127.0.0.1", 8400).use { s ->
                    s.soTimeout = 2000
                    s.getOutputStream().write("GET /api/clock HTTP/1.0\r\n\r\n".toByteArray())
                    s.getInputStream().readBytes().toString(Charsets.UTF_8).substringAfter("\r\n\r\n")
                }
                val has = body.contains("\"has_time\":true")
                val off = Regex("\"mono_to_show_ns\":(-?\\d+)").find(body)?.groupValues?.get(1)?.toLong()
                if (!has || off == null) {
                    if (fails++ % 30 == 0) note("agent clock: no time yet ($body)")
                } else {
                    if (prev == Long.MIN_VALUE) note("agent clock: ${if (body.contains("\"synced\":true")) "synced" else "NOT synced"}, system clock off by %.1f ms".format(
                        Locale.US, (System.currentTimeMillis() * 1e6 - System.nanoTime() - off) / 1e6))
                    else if (abs(off - prev) > 2_000_000) note("agent clock step %.1f ms".format(Locale.US, (off - prev) / 1e6))
                    prev = off
                    offsetNs = off
                    rttMs = 0.0
                    fails = 0
                }
            } catch (e: Exception) {
                if (fails++ % 30 == 0) note("agent clock: ${e.javaClass.simpleName}: ${e.message}")
            }
            for (i in 0 until 10) { if (!running) return; Thread.sleep(100) } // every 1 s
        }
    }

    private fun sntpLoop() {
        var prev = Long.MIN_VALUE
        while (running) {
            val r = Sntp.best(ntpHost)
            if (r == null) {
                note("sntp $ntpHost: no answer")
            } else {
                rttMs = r.rttNs / 1e6
                if (prev != Long.MIN_VALUE) {
                    val jump = (r.offsetNs - prev) / 1e6
                    if (abs(jump) > 2) note("sntp offset step %.1f ms (rtt %.1f ms)".format(Locale.US, jump, rttMs))
                } else {
                    note("sntp $ntpHost stratum ${r.stratum} rtt %.1f ms, system clock off by %.1f ms".format(
                        Locale.US, rttMs, (System.currentTimeMillis() * 1e6 - System.nanoTime() - r.offsetNs) / 1e6))
                }
                prev = r.offsetNs
                offsetNs = r.offsetNs
            }
            for (i in 0 until 300) { if (!running) return; Thread.sleep(100) } // every 30 s
        }
    }

    /** Sync error of a frame: + means the wall is ahead of the timeline. */
    private fun errMs(ptsUs: Long, releaseNs: Long): Double {
        val off = offsetNs
        val period = periodUs
        if (off == Long.MIN_VALUE || t0Ms == 0L || period <= 0) return Double.NaN
        val showUs = (releaseNs + off) / 1000
        val target = Math.floorMod(showUs - t0Ms * 1000, period)
        var e = Math.floorMod(ptsUs, period) - target
        if (e > period / 2) e -= period
        if (e < -period / 2) e += period
        return e / 1000.0
    }

    private val frameListener = VideoFrameMetadataListener { ptsUs, releaseNs, _, _ ->
        val e = errMs(ptsUs, releaseNs)
        synchronized(frameLock) {
            if (lastReleaseNs != 0L) {
                val v = ((releaseNs - lastReleaseNs).toDouble() / vsyncNs).roundToInt().coerceIn(0, 4)
                if (v >= 1) iv[v]++ // 0 = same vsync, i.e. a frame replaced before it was shown
            }
            lastReleaseNs = releaseNs
            frames++
            if (!e.isNaN()) { errs.add(e); lastErrMs = e; lastErrAtNs = System.nanoTime() }
        }
    }

    private val analytics = object : AnalyticsListener {
        override fun onVideoDecoderInitialized(t: AnalyticsListener.EventTime, name: String, initMs: Long, durMs: Long) {
            decoder = name; note("decoder $name init ${durMs}ms")
        }

        override fun onVideoInputFormatChanged(t: AnalyticsListener.EventTime, f: Format, r: DecoderReuseEvaluation?) {
            // Called again on every loop (REPEAT_MODE_ONE starts a new period); note changes only.
            val s = "${f.sampleMimeType} ${f.codecs} ${f.width}x${f.height} ${f.frameRate}fps"
            if (s != format) note("format $s color=${f.colorInfo}")
            format = s
        }

        override fun onDroppedVideoFrames(t: AnalyticsListener.EventTime, n: Int, elapsedMs: Long) {
            synchronized(frameLock) { dropped += n }
        }

        override fun onPlayerError(t: AnalyticsListener.EventTime, error: PlaybackException) {
            note("ERROR ${error.errorCodeName}: ${error.message} / ${error.cause}")
        }
    }

    private fun applySpeed(x: Float) {
        if (x == speed && player.playbackParameters.speed == x) return
        speed = x
        player.playbackParameters = PlaybackParameters(x)
    }

    private val tick = object : Runnable {
        override fun run() {
            control()
            val now = SystemClock.elapsedRealtime()
            if (now - windowStartMs >= WINDOW_MS) { closeWindow(now); windowStartMs = now }
            handler.postDelayed(this, TICK_MS)
        }
    }

    private fun control() {
        if (periodUs <= 0 && player.duration > 0) { periodUs = player.duration * 1000; note("period from player ${periodUs}us") }
        if (mode != "sync") return
        val (e, ageNs) = synchronized(frameLock) { lastErrMs to (System.nanoTime() - lastErrAtNs) }
        val nowMs = SystemClock.elapsedRealtime()
        if (offsetNs == Long.MIN_VALUE || player.duration <= 0) return
        if (e.isNaN() || ageNs > 1_000_000_000L) {
            // Nothing on screen yet (or stalled): jump straight to the timeline.
            if (nowMs - lastSeekMs > 3000) seekToTimeline(nowMs)
            return
        }
        if (nowMs - lastSeekMs < 1000) return // let the seek settle
        if (pendingSeekCheck) {
            // Learn how long a seek takes: an early landing (e<0) means the lead was too short.
            seekLeadMs = (seekLeadMs - e).coerceIn(0.0, 3000.0)
            pendingSeekCheck = false
            note("after seek err %.1f ms, lead now %.0f ms".format(Locale.US, e, seekLeadMs))
        }
        if (abs(e) > SEEK_ABOVE_MS) {
            seekToTimeline(nowMs)
            return
        }
        val target = if (abs(e) < 2.0) 1.0 else 1.0 - (e / TAU_MS).coerceIn(-maxDev, maxDev)
        applySpeed(((target * 2000).roundToInt() / 2000.0).toFloat()) // 0.05 % steps
    }

    private fun seekToTimeline(nowMs: Long) {
        val off = offsetNs
        val period = periodUs
        val showUs = (System.nanoTime() + off) / 1000 + (seekLeadMs * 1000).toLong()
        val pos = Math.floorMod(showUs - t0Ms * 1000, period)
        player.seekTo(pos / 1000)
        applySpeed(1f)
        seeks++
        lastSeekMs = nowMs
        pendingSeekCheck = true
        synchronized(frameLock) { lastErrMs = Double.NaN }
    }

    private fun closeWindow(now: Long) {
        val line: String
        synchronized(frameLock) {
            val s = errs.sorted()
            fun f(x: Double) = if (x.isNaN()) "" else "%.2f".format(Locale.US, x)
            val med = if (s.isEmpty()) Double.NaN else s[s.size / 2]
            val p95 = if (s.isEmpty()) Double.NaN else s.map { abs(it) }.sorted()[((s.size - 1) * 0.95).toInt()]
            line = listOf(
                "%.1f".format(Locale.US, (now - startMs) / 1000.0), mode, "%.4f".format(Locale.US, speed),
                frames, dropped, iv[1], iv[2], iv[3], iv[4], f(med), f(p95),
                f(s.firstOrNull() ?: Double.NaN), f(s.lastOrNull() ?: Double.NaN), seeks, "%.1f".format(Locale.US, rttMs),
            ).joinToString(",")
            frames = 0; dropped = 0; iv.fill(0); errs.clear()
        }
        synchronized(lock) { windows.add(line); if (windows.size > 2000) windows.removeAt(0) }
    }
}
