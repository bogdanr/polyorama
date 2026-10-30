package io.github.bogdanr.polyorama.agent.kinect

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.KinectBridge
import org.json.JSONObject
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * The Kinect microphones' claps for a game screen (light painting's save): while running, opens the
 * mics if they aren't (the `:kinect` front end, plan kinect-sound v1) and polls their events every
 * [POLL_MS]. Reading keeps them open; after [stop] the `:kinect` watch closes them 30 s later unless
 * someone else reads. [live] says whether the mics stream, so the game knows whether to fall back
 * to the camera.
 */
class ClapEar(private val kb: KinectBridge) {
    /** A clap heard: when the sound started (elapsedRealtime), its direction (deg, NaN = none), speaker flag. */
    class Clap(val atMs: Long, val azDeg: Double, val fromSpeaker: Boolean)

    val claps = ConcurrentLinkedQueue<Clap>()
    @Volatile var live = false
        private set
    @Volatile private var running = false
    private var thread: Thread? = null

    @Synchronized
    fun start() {
        if (running) return
        running = true
        claps.clear()
        thread = Thread(::loop, "paint-ear").apply { isDaemon = true; start() }
    }

    @Synchronized
    fun stop() {
        running = false
        thread?.interrupt()
        thread = null
        live = false
    }

    private fun loop() {
        var since = -1L
        var openedAt = 0L
        try {
            while (running) {
                val r = kb.call("GET", "/audio/events?since=" + maxOf(since, 0L), 2000)
                val j = if (r.ok) try { JSONObject(r.text) } catch (_: Exception) { null } else null
                val open = j?.optJSONObject("front")?.optBoolean("open") == true
                if (open != live) { live = open; AgentLog.add("paint: microphones " + if (open) "on" else "off") }
                if (j != null && !open && SystemClock.elapsedRealtime() - openedAt > REOPEN_MS) {
                    openedAt = SystemClock.elapsedRealtime()
                    val o = kb.audioOpen()
                    AgentLog.add("paint: microphones open: " + o.text.trim().take(120))
                    continue
                }
                if (j != null) {
                    val last = j.optLong("last_seq")
                    // first read, or the front end restarted: only what happens from now on
                    if (since < 0 || since > last) since = last
                    else {
                        val evs = j.optJSONArray("events")
                        val now = SystemClock.elapsedRealtime()
                        for (i in 0 until (evs?.length() ?: 0)) {
                            val e = evs!!.getJSONObject(i)
                            if (e.optString("kind") != "clap") continue
                            // logged after the decay was measured: the sound began about that long before
                            val at = now - e.optLong("age_ms") - e.optLong("decay_ms", 0L)
                            claps.add(Clap(at, e.optDouble("az_deg", Double.NaN), e.optBoolean("source")))
                        }
                        since = j.optLong("seq", since)
                    }
                    while (claps.size > 16) claps.poll()
                }
                Thread.sleep(POLL_MS)
            }
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            io.github.bogdanr.polyorama.agent.CrashLog.caught("paint ear", t)
            live = false
        }
    }

    private companion object {
        const val POLL_MS = 80L
        /** Don't retry a failed mic open more often than this, ms. */
        const val REOPEN_MS = 20_000L
    }
}
