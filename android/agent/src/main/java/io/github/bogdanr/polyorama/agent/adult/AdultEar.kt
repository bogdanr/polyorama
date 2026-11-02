package io.github.bogdanr.polyorama.agent.adult

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.KinectBridge
import io.github.bogdanr.polyorama.agent.kinect.KinectLink
import io.github.bogdanr.polyorama.audiofeatures.AudioFeatures
import io.github.bogdanr.polyorama.core.adult.Rhythm
import io.github.bogdanr.polyorama.core.adult.Voice
import org.json.JSONObject
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * The Kinect microphones for the adult scenes (adult-muse plan v1, 7-9), like [io.github.bogdanr.polyorama.agent.kinect.ClapEar]:
 * while running it opens the mics if needed and polls their events (voice with level and
 * direction, the busy-direction flag), and runs aubio's tempo on the mono mix for [rhythm].
 * Everything stays in memory; nothing is recorded or sent anywhere. [live] = the mics stream.
 */
class AdultEar(private val kb: KinectBridge, private val link: KinectLink) {
    val events = ConcurrentLinkedQueue<Voice.Ev>()
    val rhythm = Rhythm()
    @Volatile var live = false; private set
    @Volatile private var running = false
    private var thread: Thread? = null
    private var pcm: AutoCloseable? = null
    private var afx: AudioFeatures? = null
    private var tempoTried = false

    @Synchronized
    fun start() {
        if (running) return
        running = true
        tempoTried = false
        events.clear()
        thread = Thread(::loop, "adult-ear").apply { isDaemon = true; start() }
    }

    /**
     * The room tempo, started only once the microphones stream: opening the audio device on a Kinect
     * whose mics cannot stream retries on the same USB bus as the depth camera and corrupted its
     * packets (p4 2026-11-02: the body tracker lost the couple each time).
     */
    @Synchronized
    private fun startTempo() {
        if (!running || tempoTried) return
        tempoTried = true
        try {
            val a = AudioFeatures(RATE, setOf(AudioFeatures.Feature.TEMPO), hop = 512, window = 1024, silenceDb = -60f)
            a.listener = AudioFeatures.Listener { e ->
                if (e is AudioFeatures.Event.Beat) rhythm.beat(SystemClock.elapsedRealtime(), e.bpm, e.confidence)
            }
            afx = a
            val buf = FloatArray(8192)
            pcm = link.streamAudio({ s, n ->
                val m = minOf(n, buf.size)
                for (i in 0 until m) buf[i] = s[i] / 32768f
                try { a.process(buf, 0, m) } catch (t: Throwable) { CrashLog.caught("adult ear tempo", t) }
            })
        } catch (t: Throwable) {
            // No tempo (aubio missing or the stream refused): voice still works.
            AgentLog.add("adult: no room tempo (${t.javaClass.simpleName}: ${t.message})")
        }
    }

    @Synchronized
    fun stop() {
        running = false
        thread?.interrupt()
        thread = null
        runCatching { pcm?.close() }
        pcm = null
        // The stream thread may still be inside process() for a moment: close after it stops.
        val a = afx; afx = null
        if (a != null) Thread({ SystemClock.sleep(500); runCatching { a.close() } }, "adult-ear-close").apply { isDaemon = true; start() }
        live = false
        events.clear()
    }

    /** Takes the events heard since the last call, oldest first. */
    fun drain(): List<Voice.Ev> {
        if (events.isEmpty()) return emptyList()
        val out = ArrayList<Voice.Ev>(events.size)
        while (true) out += events.poll() ?: break
        return out
    }

    private fun loop() {
        var since = -1L
        var openedAt = 0L
        var tries = 0
        try {
            while (running) {
                val r = kb.call("GET", "/audio/events?since=" + maxOf(since, 0L), 2000)
                val j = if (r.ok) try { JSONObject(r.text) } catch (_: Exception) { null } else null
                val open = j?.optJSONObject("front")?.optBoolean("open") == true
                if (open != live) { live = open; AgentLog.add("adult: microphones " + if (open) "on" else "off") }
                if (open) startTempo()
                // Never fight for the mics: one open per night, and none at all on a Kinect whose
                // audio chip has no firmware (it never streams; each try disturbs the depth camera).
                if (j != null && !open && tries == 0 && kb.audioFw() == "loaded" && SystemClock.elapsedRealtime() - openedAt > REOPEN_MS) {
                    openedAt = SystemClock.elapsedRealtime()
                    tries++
                    val o = kb.audioOpen()
                    AgentLog.add("adult: microphones open (once): " + o.text.trim().take(120))
                    continue
                }
                if (j != null) {
                    val last = j.optLong("last_seq")
                    if (since < 0 || since > last) since = last // first read or a restart: from now on
                    else {
                        val evs = j.optJSONArray("events")
                        val now = SystemClock.elapsedRealtime()
                        for (i in 0 until (evs?.length() ?: 0)) {
                            val e = evs!!.getJSONObject(i)
                            val kind = e.optString("kind")
                            if (kind != "voice" && kind != "voice_start") continue
                            events.add(Voice.Ev(now - e.optLong("age_ms"), kind, e.optDouble("above_floor_db", 0.0).toFloat(),
                                e.optDouble("az_deg", Double.NaN).toFloat(), e.optBoolean("source")))
                        }
                        since = j.optLong("seq", since)
                    }
                    while (events.size > 64) events.poll()
                }
                Thread.sleep(POLL_MS)
            }
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            CrashLog.caught("adult ear", t)
            live = false
        }
    }

    private companion object {
        const val RATE = 16000
        const val POLL_MS = 100L
        const val REOPEN_MS = 20_000L
    }
}
