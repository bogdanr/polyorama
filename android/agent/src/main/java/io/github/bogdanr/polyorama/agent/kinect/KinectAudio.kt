package io.github.bogdanr.polyorama.agent.kinect

import android.os.SystemClock
import android.util.Log
import io.github.bogdanr.polyorama.audiofeatures.AudioFeatures
import io.github.bogdanr.polyorama.kinect.KinectNative
import org.json.JSONArray
import org.json.JSONObject

/**
 * Kinect sound front end (plan `2026-10-14-polyorama-kinect-sound-v1`, D1/1.4), `:kinect` process.
 * kaudio.c (native) keeps the noise floor, voice activity, clap shape and direction; aubio
 * (`:audiofeatures`, AGENTS.md "Media engines") finds the onsets on the mono mix. This thread pulls the
 * mix, runs aubio, hands each onset back to kaudio and collects the resulting events in a short log.
 * Only events and levels leave the app. The one exception is [tap]: the mono mix for the app's own
 * music visuals (`STREAM /audio`, uid-checked local socket, never stored, never on the network).
 */
object KinectAudio {
    private const val TAG = "polyorama-kinect"
    const val RATE = 16000

    class Ev(val seq: Long, val atMs: Long, val kind: String, val v: DoubleArray)

    private val log = ArrayDeque<Ev>()
    private var seq = 0L
    @Volatile private var thread: Thread? = null
    @Volatile private var running = false
    @Volatile var loopMs = 0.0; private set
    @Volatile var aubioMs = 0.0; private set
    @Volatile var counts = IntArray(6); private set

    /** Live consumers of the mono mix ([RATE] Hz), called on the front-end thread: must not block. */
    fun interface Tap { fun pcm(mono: FloatArray, n: Int) }
    private val taps = java.util.concurrent.CopyOnWriteArrayList<Tap>()
    fun tap(t: Tap) { taps.add(t) }
    fun untap(t: Tap) { taps.remove(t) }

    fun start() {
        if (thread?.isAlive == true) return
        running = true
        thread = Thread(::loop, "kinect-audio-front").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        thread?.interrupt()
        thread = null
    }

    private fun kindName(k: Int) = when (k) {
        1 -> "onset"; 2 -> "clap"; 3 -> "voice_start"; 4 -> "voice"; 5 -> "voice_end"; else -> "?"
    }

    private fun loop() {
        val mono = FloatArray(4096)
        val start = LongArray(1)
        val evs = DoubleArray(64 * KinectNative.AUDIO_EV_FIELDS)
        var afx: AudioFeatures? = null
        var expect = -1L
        try {
            afx = AudioFeatures(RATE, setOf(AudioFeatures.Feature.ONSET), hop = 256, window = 1024, silenceDb = -70f)
            var base = 0L // stream position of aubio's sample 0
            afx.listener = AudioFeatures.Listener { e ->
                if (e is AudioFeatures.Event.Onset) KinectNative.nativeAudioOnset(base + e.pos, e.strength)
            }
            Log.i(TAG, "audio front end up (aubio onsets, kaudio)")
            while (running) {
                val t0 = SystemClock.elapsedRealtimeNanos()
                if (KinectNative.nativeAudioFrontState()[0] != 1.0) { expect = -1; Thread.sleep(200); continue }
                var any = false
                while (true) {
                    val n = KinectNative.nativeAudioPull(mono, start)
                    if (n <= 0) break
                    any = true
                    // stream restarted or the reader fell behind: restart aubio at the new position
                    if (expect < 0 || start[0] != expect) {
                        afx.reset() // aubio's position back to 0
                        base = start[0]
                    }
                    val a0 = SystemClock.elapsedRealtimeNanos()
                    afx.process(mono, 0, n)
                    val am = (SystemClock.elapsedRealtimeNanos() - a0) / 1e6
                    aubioMs = aubioMs * 0.95 + am * 0.05
                    for (t in taps) t.pcm(mono, n)
                    expect = start[0] + n
                }
                val ne = KinectNative.nativeAudioEvents(evs)
                if (ne > 0) {
                    val now = SystemClock.elapsedRealtime()
                    val c = counts.copyOf()
                    synchronized(log) {
                        for (i in 0 until ne) {
                            val v = evs.copyOfRange(i * KinectNative.AUDIO_EV_FIELDS, (i + 1) * KinectNative.AUDIO_EV_FIELDS)
                            val k = v[0].toInt()
                            if (k in 1..5) c[k]++
                            log.addLast(Ev(++seq, now, kindName(k), v))
                            while (log.size > 200) log.removeFirst()
                        }
                    }
                    counts = c
                }
                val ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
                loopMs = loopMs * 0.95 + ms * 0.05
                Thread.sleep(if (any) 8 else 16)
            }
        } catch (_: InterruptedException) {
        } catch (e: Throwable) {
            Log.w(TAG, "audio front end: $e")
        } finally {
            afx?.close()
            Log.i(TAG, "audio front end down")
        }
    }

    private fun r1(v: Double) = if (v.isNaN()) null else Math.round(v * 10) / 10.0

    /** Events after [since] (sequence number), oldest first. */
    fun eventsJson(since: Long): JSONObject {
        val out = JSONArray()
        var last = since
        val newest: Long
        synchronized(log) {
            newest = seq
            for (e in log) if (e.seq > since) {
                val v = e.v
                out.put(JSONObject().apply {
                    put("seq", e.seq); put("age_ms", SystemClock.elapsedRealtime() - e.atMs); put("kind", e.kind)
                    put("pos", v[1].toLong()); put("level_db", r1(v[2])); put("peak_dbfs", r1(v[3]))
                    put("above_floor_db", r1(v[4]))
                    r1(v[5])?.let { put("az_deg", it) }
                    put("coherence", Math.round(v[6] * 100) / 100.0); put("score", Math.round(v[7] * 100) / 100.0)
                    put("attack_ms", r1(v[8])); put("decay_ms", r1(v[9])); put("flatness", Math.round(v[10] * 100) / 100.0)
                    val f = v[11].toInt()
                    if (f and 1 != 0) put("clipped", true)
                    if (f and 2 != 0) put("no_dir", true)
                    if (f and 4 != 0) put("source", true) // busy direction: probably a TV/music speaker
                })
                last = e.seq
            }
        }
        // last_seq lets a client notice a restart (its `since` is then ahead of every event)
        return JSONObject().put("seq", last).put("last_seq", newest).put("events", out).put("front", frontJson())
    }

    fun frontJson(): JSONObject {
        val s = KinectNative.nativeAudioFrontState()
        return JSONObject().apply {
            put("open", s[0] == 1.0)
            put("running", thread?.isAlive == true)
            put("level_db", r1(s[1])); put("floor_db", r1(s[2])); put("band_db", r1(s[3]))
            put("flatness", Math.round(s[4] * 100) / 100.0); put("voice", s[5] == 1.0)
            put("pos", s[6].toLong()); put("onsets_in", s[7].toLong()); put("onsets_rejected", s[8].toLong())
            put("dropped", s[9].toLong()); put("kaudio_busy_ms", r1(s[10]))
            put("loop_ms", Math.round(loopMs * 100) / 100.0); put("aubio_ms", Math.round(aubioMs * 100) / 100.0)
            val c = counts
            put("counts", JSONObject().put("onset", c[1]).put("clap", c[2]).put("voice_start", c[3]).put("voice", c[4]).put("voice_end", c[5]))
        }
    }
}
