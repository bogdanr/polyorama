package io.github.bogdanr.polyorama.agent.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.HomeActivity
import io.github.bogdanr.polyorama.agent.Json
import kotlin.math.roundToInt

/**
 * The projector's volume (volume plan v1): Android's media stream, shown as 0-100 everywhere (web,
 * phone, Home Assistant, the `volume` setting). The remote's volume keys move the same stream, so
 * the value is always read live, never stored.
 *
 *   GET  /api/volume                       {"volume":0-100,"level":n,"max":n}
 *   POST /api/volume  volume=0-100 | step=up|down
 *
 * A change made here shows a level card on the wall when Polyorama is in front ([HomeActivity]);
 * over another app, Android's own volume bar. Every change (keys included) is published as a
 * `settings` event, so open pages and Home Assistant follow.
 */
object Volume {
    private const val STREAM = AudioManager.STREAM_MUSIC
    private val main = Handler(Looper.getMainLooper())

    private fun am(ctx: Context) = ctx.getSystemService(AudioManager::class.java)

    fun percent(ctx: Context): Int {
        val a = am(ctx)
        val max = a.getStreamMaxVolume(STREAM).coerceAtLeast(1)
        return (a.getStreamVolume(STREAM) * 100.0 / max).roundToInt()
    }

    /** Sets [pct] (0-100) and returns what the stream took. */
    fun set(ctx: Context, pct: Int, who: String): Int {
        val a = am(ctx)
        val max = a.getStreamMaxVolume(STREAM)
        val level = (pct.coerceIn(0, 100) * max / 100.0).roundToInt()
        apply(ctx, level, who)
        return percent(ctx)
    }

    /** About 5 % up or down: one level of the HY300's 20, five of the HY450's 100. */
    fun step(ctx: Context, up: Boolean, who: String): Int {
        val a = am(ctx)
        val max = a.getStreamMaxVolume(STREAM)
        val by = (max / 20).coerceAtLeast(1)
        apply(ctx, (a.getStreamVolume(STREAM) + if (up) by else -by).coerceIn(0, max), who)
        return percent(ctx)
    }

    private fun apply(ctx: Context, level: Int, who: String) {
        val home = HomeActivity.current?.takeIf { it.isFrontmost() }
        am(ctx).setStreamVolume(STREAM, level, if (home == null) AudioManager.FLAG_SHOW_UI else 0)
        AgentLog.add("volume: $level by $who")
        home?.let { h -> val p = percent(ctx); main.post { h.showVolume(p) } }
    }

    fun json(ctx: Context): Json.Obj {
        val a = am(ctx)
        return Json.obj("volume" to percent(ctx), "level" to a.getStreamVolume(STREAM), "max" to a.getStreamMaxVolume(STREAM))
    }

    fun handle(ctx: Context, method: String, q: Map<String, String>, who: String): Pair<Int, String> {
        if (method == "POST") {
            val v = q["volume"]?.toIntOrNull()
            when {
                v != null && v in 0..100 -> set(ctx, v, who)
                q["step"] == "up" || q["step"] == "down" -> step(ctx, q["step"] == "up", who)
                else -> return 400 to Json.of("error" to "volume=0-100 or step=up|down")
            }
        } else if (method != "GET") return 405 to Json.of("error" to "GET or POST")
        return 200 to Json.write(json(ctx))
    }

    /** Publishes every change of the media volume (the remote's keys too), at most a few a second. */
    fun listen(ctx: Context) {
        var last = -1
        val publish = Runnable {
            val p = percent(ctx)
            if (p != last) {
                last = p
                Events.publish("settings", Json.write(Json.obj("keys" to listOf("volume"), "scope" to "unit", "volume" to p)))
            }
        }
        ctx.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) != STREAM) return
                main.removeCallbacks(publish)
                main.postDelayed(publish, 250)
            }
        }, IntentFilter("android.media.VOLUME_CHANGED_ACTION"))
    }
}
