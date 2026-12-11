package io.github.bogdanr.polyorama.agent.brain

import android.content.Context
import android.os.Debug
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.brain.Brain
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.core.brain.BrainInput
import io.github.bogdanr.polyorama.core.brain.BrainPace
import io.github.bogdanr.polyorama.core.brain.RobustStats
import java.util.Random
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.sin

/**
 * `/api/dev/brain/loop` (dev builds only; plan muse-lab-v1 UB5b): the encoder at the real pace, to
 * measure what it costs the wall while scenes run. `POST ?size=tiny&prec=int8&threads=2&hop_ms=500&seconds=600`
 * starts a background thread that, every hop, prepares a window from 2 minutes of synthetic Muse µV
 * with core's BrainInput (filter, live RobustStats, scale) and encodes it; `GET` reports the encode
 * and preparation times, missed hops, CPU per window (cores used) and 30 s buckets (drift from heat
 * shows there); `POST ?stop=1` ends it. The thread runs at the default priority.
 *
 * Without `hop_ms` the pace is the walls' own ([BrainPace]): re-read before every window, a window every
 * 500 ms while the lamp is lit and every 1000 ms while it is off (the CPU is capped then). The
 * synthetic input stands in for a streaming headband.
 */
object BrainLoop {
    private class Bucket(val tS: Int) { val enc = ArrayList<Double>() }

    private val lock = Any()
    @Volatile private var thread: Thread? = null
    @Volatile private var stopAsked = false
    private var cfg: Map<String, Any?> = emptyMap()
    private var startedMs = 0L
    private var endedMs = 0L
    private var error: String? = null
    private val enc = ArrayList<Double>()
    private val prep = ArrayList<Double>()
    private var cpuMs = 0.0
    private var overruns = 0
    /** The hop in use now and how many windows ran at the dark pace. */
    @Volatile private var hopNow = 0
    private var darkWindows = 0
    private val buckets = ArrayList<Bucket>()

    fun handle(ctx: Context, m: String, q: Map<String, String>): Pair<Int, String> = when {
        m == "GET" -> 200 to status()
        m == "POST" && q["stop"] == "1" -> { stopAsked = true; thread?.join(5000); 200 to status() }
        m == "POST" -> start(ctx, q["size"] ?: "tiny", q["prec"] ?: "int8", q["threads"]?.toIntOrNull() ?: Brain.DEFAULT_THREADS,
            q["hop_ms"]?.toIntOrNull() ?: AUTO, q["seconds"]?.toIntOrNull() ?: 60)
        else -> 405 to Json.of("error" to "GET or POST")
    }

    private fun start(ctx: Context, size: String, prec: String, threads: Int, hopMs: Int, seconds: Int): Pair<Int, String> {
        if (size !in setOf("tiny", "small") || prec !in setOf("f32", "int8")) return 400 to Json.of("error" to "size tiny|small, prec f32|int8")
        synchronized(lock) {
            if (thread?.isAlive == true) return 409 to Json.of("error" to "already running", "status" to status())
            stopAsked = false
            error = null
            enc.clear(); prep.clear(); buckets.clear(); cpuMs = 0.0; overruns = 0; endedMs = 0; darkWindows = 0
            val hop = if (hopMs == AUTO) AUTO else hopMs.coerceIn(100, 10_000)
            val secs = seconds.coerceIn(5, 3600)
            cfg = mapOf("id" to "ubm-$size-$prec", "threads_asked" to threads, "hop_ms" to if (hop == AUTO) "auto" else hop, "seconds" to secs)
            startedMs = SystemClock.elapsedRealtime()
            thread = Thread({ loop(ctx, "ubm-$size-$prec", threads, hop, secs) }, "brain-loop").also { it.start() }
        }
        return 200 to status()
    }

    private fun loop(ctx: Context, id: String, threads: Int, hopMs: Int, seconds: Int) {
        try {
            val (file, _) = BrainBench.fetch(ctx, id)
            Brain.load(file.path, threads.coerceIn(1, 8)).use { b ->
                synchronized(lock) { cfg = cfg + ("threads" to b.threads) }
                val bi = BrainInput()
                val stats = RobustStats()
                val raw = synthetic(120)
                val out = Array(Brain.CHANNELS) { FloatArray(bi.samples) }
                val x = FloatArray(Brain.CHANNELS * bi.samples)
                val tokens = FloatArray(b.tokenCount(bi.samples) * b.dim)
                val regs = FloatArray(b.registers * b.dim)
                var end = bi.segment
                var n = 0L
                val t0 = SystemClock.elapsedRealtime()
                var next = t0
                AgentLog.add("brain loop: $id ${b.threads} threads, one window every ${if (hopMs == AUTO) "500 / 1000 (lamp)" else "$hopMs"} ms for $seconds s")
                var modelAt = 0L
                while (!stopAsked && SystemClock.elapsedRealtime() - t0 < seconds * 1000L) {
                    val lit = AgentService.instance?.lamp?.lit ?: true
                    val hop = if (hopMs == AUTO) BrainPace.hopMs(museStreaming = true, lampOn = lit)!! else hopMs
                    hopNow = hop
                    val c0 = Debug.threadCpuTimeNanos()
                    val a = System.nanoTime()
                    bi.filter(raw, out, end)
                    stats.addWindow(out, modelAt)
                    bi.scale(out, stats, x)
                    val pc = (Debug.threadCpuTimeNanos() - c0) / 1e6
                    val p = (System.nanoTime() - a) / 1e6
                    b.encode(x, bi.samples, tokens, regs)
                    val s = b.lastStats()
                    val now = SystemClock.elapsedRealtime()
                    synchronized(lock) {
                        prep += p
                        enc += s.elapsedMs
                        if (hop == BrainPace.DARK_HOP_MS && hopMs == AUTO) darkWindows++
                        cpuMs += s.cpuMs + pc
                        val tS = ((now - t0) / 30_000 * 30).toInt()
                        if (buckets.isEmpty() || buckets.last().tS != tS) buckets += Bucket(tS)
                        buckets.last().enc += s.elapsedMs
                    }
                    n++
                    end += BrainInput.RAW_HZ * hop / 1000
                    modelAt += BrainInput.MODEL_HZ * hop / 1000
                    if (end > raw[0].size) end = bi.segment
                    next += hop
                    val wait = next - SystemClock.elapsedRealtime()
                    if (wait > 0) Thread.sleep(wait) else { synchronized(lock) { overruns++ }; next = SystemClock.elapsedRealtime() }
                }
            }
        } catch (e: Throwable) {
            synchronized(lock) { error = "${e.javaClass.simpleName}: ${e.message}" }
            AgentLog.add("brain loop: $error")
        } finally {
            synchronized(lock) { endedMs = SystemClock.elapsedRealtime() }
            AgentLog.add("brain loop: ended after ${enc.size} windows")
        }
    }

    /** [s] seconds of 4-channel Muse-like µV at 256 Hz: 10 Hz alpha, noise, 50 Hz hum, an offset. */
    private fun synthetic(s: Int): Array<FloatArray> {
        val rnd = Random(7)
        val n = s * BrainInput.RAW_HZ
        return Array(Brain.CHANNELS) { c ->
            var drift = 0.0
            FloatArray(n) { i ->
                val t = i / BrainInput.RAW_HZ.toDouble()
                drift += rnd.nextGaussian() * 0.2
                (300 + drift + 20 * sin(2 * PI * 10 * t + c) + 10 * rnd.nextGaussian() + 5 * sin(2 * PI * 50 * t)).toFloat()
            }
        }
    }

    /** `hop_ms` not given: the walls' pace ([BrainPace]). */
    private const val AUTO = -1

    private fun pct(v: List<Double>, q: Double): Double {
        if (v.isEmpty()) return 0.0
        val s = v.sorted()
        return s[(ceil(q * s.size).toInt() - 1).coerceIn(0, s.size - 1)]
    }

    private fun status(): String = synchronized(lock) {
        val running = thread?.isAlive == true
        val elapsed = ((if (endedMs > 0) endedMs else SystemClock.elapsedRealtime()) - startedMs) / 1000.0
        val hop = hopNow.takeIf { it > 0 } ?: (cfg["hop_ms"] as? Int) ?: BrainPace.HOP_MS
        val perWindow = if (enc.isEmpty()) 0.0 else cpuMs / enc.size
        Json.of(
            "running" to running, "error" to error, "config" to cfg, "elapsed_s" to BrainBench.r1(elapsed),
            "windows" to enc.size, "missed_hops" to overruns, "hop_now_ms" to hopNow, "dark_windows" to darkWindows,
            "encode_ms" to mapOf("mean" to BrainBench.r1(enc.average().takeIf { !it.isNaN() } ?: 0.0), "p95" to BrainBench.r1(pct(enc, 0.95)),
                "max" to BrainBench.r1(enc.maxOrNull() ?: 0.0)),
            "prepare_ms" to mapOf("mean" to BrainBench.r1(prep.average().takeIf { !it.isNaN() } ?: 0.0), "p95" to BrainBench.r1(pct(prep, 0.95))),
            "cpu_ms_per_window" to BrainBench.r1(perWindow), "cores_used" to Math.round(perWindow / hop * 100) / 100.0,
            "buckets" to buckets.map { mapOf("t_s" to it.tS, "n" to it.enc.size, "mean" to BrainBench.r1(it.enc.average()), "p95" to BrainBench.r1(pct(it.enc, 0.95))) },
        )
    }
}
