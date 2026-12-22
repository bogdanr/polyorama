package io.github.bogdanr.polyorama.agent.windows

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.core.windows.WindowPlaces
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * What a place sounds like (owner 2026-12-22: nearly every webcam is mute): a seamless loop of a real recording, played by
 * every wall that shows the place. Fetched once from the content bucket and kept on the wall. A camera with real sound of
 * its own on this wall plays instead of it ([WindowsDraw] decides); a shut window muffles it as it muffles a camera.
 */
object WindowsAmbience {
    private const val BASE = "https://polyorama.vpn.cafe/windows/ambience/"
    private const val MAX_BYTES = 4 * 1024 * 1024
    private const val RETRY_MS = 60_000L
    /** From silence to full, ms. */
    private const val FADE_MS = 2500f
    private const val TICK_MS = 50L

    private val h = Handler(LiveFeed.sharedLooper())
    private val loader = Executors.newSingleThreadExecutor { r -> Thread(r, "windows-ambience").apply { isDaemon = true } }
    @Volatile private var app: Context? = null
    private var player: ExoPlayer? = null
    private var playing = ""
    private var level = 0f
    private var ticking = false
    private var fetching = ""
    private var failedAt = -RETRY_MS
    @Volatile private var want = ""
    @Volatile private var volume = 0f
    /** For `GET /api/windows`. */
    @Volatile var state = ""; private set

    /** This frame's sound: [id] ("" = none) at [vol] 0..1. Cheap: the GL thread calls it every frame. */
    fun set(ctx: Context, id: String, vol: Float) {
        val v = if (id.isEmpty()) 0f else vol
        if (id == want && abs(v - volume) < 0.005f) return
        want = id; volume = v
        val c = ctx.applicationContext
        app = c
        h.post { if (!ticking) { ticking = true; tick(c) } }
    }

    fun stop() { set(app ?: return, "", 0f) }

    private fun tick(ctx: Context) {
        val target = if (want == playing) volume else 0f
        val step = TICK_MS / FADE_MS
        level = if (level < target) minOf(target, level + step) else maxOf(target, level - step)
        player?.volume = level
        if (level <= 0f && want != playing) { release(); if (want.isNotEmpty() && volume > 0f) open(ctx, want) }
        val done = abs(level - volume) < 0.001f && (want == playing || volume <= 0f)
        if (done && level <= 0f) release()
        // While a file is on its way (or failed) look again, slowly.
        if (done) ticking = false else h.postDelayed({ tick(ctx) }, if (playing.isEmpty() && want.isNotEmpty()) 500L else TICK_MS)
    }

    private fun open(ctx: Context, id: String) {
        if (WindowPlaces.validSound(id).isEmpty()) return
        val f = File(File(ctx.filesDir, "windows/ambience").apply { mkdirs() }, "$id.ogg")
        if (!f.isFile) { fetch(id, f); return }
        val p = ExoPlayer.Builder(ctx).setLooper(LiveFeed.sharedLooper()).build()
        p.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), false)
        p.repeatMode = Player.REPEAT_MODE_ONE
        p.volume = 0f
        p.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(f)))
        // Each wall somewhere else in the loop: walls in step would sound like one speaker.
        p.seekTo((SystemClock.elapsedRealtimeNanos() / 1000 % 40_000))
        p.prepare(); p.play()
        p.addListener(object : Player.Listener {
            override fun onPlayerError(e: androidx.media3.common.PlaybackException) {
                AgentLog.add("windows: ambience $id: ${e.errorCodeName}"); f.delete(); failedAt = SystemClock.elapsedRealtime()
                state = "error: ${e.errorCodeName}"
            }
        })
        player = p; playing = id; level = 0f; state = "playing $id"
    }

    private fun fetch(id: String, to: File) {
        if (fetching == id || SystemClock.elapsedRealtime() - failedAt < RETRY_MS) return
        fetching = id; state = "fetching $id"
        loader.execute {
            val tmp = File(to.path + ".part")
            try {
                val c = URL("$BASE$id.ogg").openConnection() as HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 15_000; c.setRequestProperty("User-Agent", LiveFeed.UA)
                try {
                    if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
                    val b = c.inputStream.use { io.github.bogdanr.polyorama.agent.update.Updater.readUpTo(it, MAX_BYTES) }
                    if (b.size < 4 || String(b, 0, 4, Charsets.ISO_8859_1) != "OggS") throw IllegalStateException("not an Ogg file")
                    tmp.writeBytes(b)
                    if (!tmp.renameTo(to)) throw IllegalStateException("could not keep it")
                } finally { c.disconnect() }
            } catch (e: Exception) {
                tmp.delete()
                AgentLog.add("windows: ambience $id did not come (${e.message})")
                state = "error: ${e.message}"
                h.post { failedAt = SystemClock.elapsedRealtime() }
            }
            h.post { fetching = "" }
        }
    }

    private fun release() {
        player?.let { try { it.release() } catch (e: Exception) { /* gone */ } }
        player = null; playing = ""; level = 0f
        if (state.startsWith("playing")) state = ""
    }
}
