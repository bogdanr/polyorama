package io.github.bogdanr.polyorama.agent.mood

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.HandlerThread
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.scene.ScenePreview
import io.github.bogdanr.polyorama.agent.scene.SceneView
import io.github.bogdanr.polyorama.agent.scene.SceneSnap
import io.github.bogdanr.polyorama.core.mood.MoodPack
import io.github.bogdanr.polyorama.core.mood.MoodRegistry
import java.io.File

/**
 * A mood's sound loop (`"audio": {"loop": "rain.ogg", "volume": 0.6, "spread": "all|center"}`):
 * hardware-decoded by [MediaPlayer] (no CPU synth), started at the shared show time modulo its
 * length so every wall plays the same moment, faded in and out over [FADE_MS]. `center` plays it
 * only on the wall holding the middle of the room (one source, no echo between speakers).
 */
object MoodSound {
    private val th = HandlerThread("mood-sound").apply { start() }
    private val h = Handler(th.looper)
    private var player: MediaPlayer? = null
    private var key: String? = null
    private var gain = 0f
    private var target = 0f
    private var volume = 1f
    private var t0Ms = 0L
    /** Paused by the dark pause (lamp off, Android awake), resumed in place. */
    private var paused = false

    init { io.github.bogdanr.polyorama.agent.Dark.listen { level -> h.post { dark(level > 0) } } }

    /** Called with every snap the wall plays (and null when it stops or covers). */
    fun play(s: SceneSnap?) = h.post { apply(s) }

    private fun apply(s: SceneSnap?) {
        val id = s?.def?.id
        val draft = id?.let { ScenePreview.draft(it) }
        val m = draft?.manifest ?: id?.let { MoodRegistry.get(it)?.manifest }
        val a = m?.audio?.takeIf { it.loop.isNotEmpty() }
        val awake = runCatching { AgentService.instance?.power?.interactive }.getOrNull() ?: true
        val here = a != null && s != null && s.light == null && awake &&
            (a.spread != "center" || (s.x0 <= s.total / 2 && s.total / 2 < s.x0 + s.span))
        val k = if (here) "${draft?.sha ?: MoodRegistry.get(id!!)?.sha}/${a!!.loop}" else null
        if (k == key) return
        // Another sound (or none): fade the old one out, then start the new one.
        fadeTo(0f) {
            release()
            if (k != null && s != null) start(k, a!!.loop, a.volume.toFloat(), draft, id!!, s.t0Ms)
        }
        key = k
    }

    private fun start(k: String, name: String, vol: Float, draft: MoodPack?, id: String, sceneT0: Long) {
        try {
            val f = if (draft != null) {
                val bytes = draft.files[name] ?: return
                File(AgentService.instance?.cacheDir ?: return, "mood-sound.${name.substringAfterLast('.')}").apply { writeBytes(bytes) }
            } else AgentService.instance?.moods?.file(id, name) ?: return
            val mp = MediaPlayer()
            mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            mp.setDataSource(f.absolutePath)
            mp.isLooping = true
            mp.setVolume(0f, 0f)
            mp.prepare()
            val len = mp.duration.takeIf { it > 0 } ?: 1
            val now = AgentService.instance?.showMs() ?: System.currentTimeMillis()
            mp.seekTo(((now - sceneT0).coerceAtLeast(0) % len).toInt())
            mp.start()
            player = mp; volume = vol; t0Ms = sceneT0; gain = 0f
            fadeTo(1f) {}
            if (io.github.bogdanr.polyorama.agent.Dark.on) dark(true)
        } catch (e: Exception) {
            AgentLog.add("moods: sound $k: ${e.javaClass.simpleName}: ${e.message}")
            release()
        }
    }

    private fun fadeTo(g: Float, then: () -> Unit) {
        target = g
        h.removeCallbacksAndMessages(FADE)
        val step = object : Runnable {
            override fun run() {
                val mp = player
                if (mp == null) { gain = target; then(); return }
                val d = STEP_MS.toFloat() / FADE_MS
                gain = if (gain < target) minOf(target, gain + d) else maxOf(target, gain - d)
                val v = gain * gain * volume
                runCatching { mp.setVolume(v, v) }
                if (gain == target) then() else h.postAtTime(this, FADE, android.os.SystemClock.uptimeMillis() + STEP_MS)
            }
        }
        step.run()
    }

    /** Pause in place; back on the shared show time, so every wall still plays the same moment. */
    private fun dark(on: Boolean) {
        val mp = player ?: return
        if (on && !paused) {
            runCatching { mp.pause() }
            paused = true
        } else if (!on && paused) {
            paused = false
            runCatching {
                val len = mp.duration.takeIf { it > 0 } ?: 1
                val now = AgentService.instance?.showMs() ?: System.currentTimeMillis()
                mp.seekTo(((now - t0Ms).coerceAtLeast(0) % len).toInt())
                mp.start()
            }
        }
    }

    private fun release() {
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        paused = false
    }

    private val FADE = Any()
    private const val FADE_MS = 1500L
    private const val STEP_MS = 50L
}
