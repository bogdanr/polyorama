package io.github.bogdanr.polyorama.core.sim

import io.github.bogdanr.polyorama.core.ClockSync
import io.github.bogdanr.polyorama.core.NtpCodec
import io.github.bogdanr.polyorama.core.NtpSample
import io.github.bogdanr.polyorama.core.NtpSchedule
import io.github.bogdanr.polyorama.core.SyncController
import io.github.bogdanr.polyorama.core.Timeline
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.random.Random

/**
 * N projectors on one Wi-Fi, all looping the same video against a shared [Timeline]
 * (plan v3 4.1/4.3/5.2), simulated on the host in seconds instead of hours on the units.
 *
 * What's modelled, per node:
 *  - a monotonic crystal clock with its own boot offset and drift (± [Config.maxPpm]);
 *  - SNTP bursts to one server over a path with jitter, and with probability
 *    [Config.slowReplyProb] a congested exchange that is late in one direction only — the
 *    asymmetry that moved the offset by ~25 ms in the 0.4 test;
 *  - a player whose media clock runs on the local crystal, driven by [SyncController]
 *    (speed trims, seeks with a random latency), measuring its error with frame-display noise;
 *  - the router's per-client NTP rate limit as a token bucket ([Config.rateBucket] tokens,
 *    one back every [Config.rateEveryS]; measured 2026-10-12: ~2, 8 s). Queries without a
 *    token get no answer. With [Config.ratePenalty] a refused query also restarts the refill
 *    clock, so a client that keeps asking too fast gets nothing at all: that is what p1 saw
 *    (zero answers for many minutes, while p2 and the PC were still answered).
 *
 * Polling follows [NtpSchedule], exactly like the agent. `legacy = true` replays the H1
 * schedule (bursts of 8, every 2 s while acquiring, 30 s after, no backoff) that the router
 * stopped answering on p1.
 *
 * Reported: the spread between walls in true time (what a camera would see), per-node error,
 * seeks after warm-up and the clock filter's counters. `naive = true` replays the 0.4 spike's
 * clock (latest min-RTT offset, applied as a step) for comparison.
 */
object Simulator {
    data class Config(
        val nodes: Int = 3,
        val minutes: Double = 20.0,
        val seed: Long = 1,
        val maxPpm: Double = 50.0,
        val slowReplyProb: Double = 0.1,
        /** Whole burst congested (Wi-Fi contention is bursty): every exchange late one way. */
        val slowBurstProb: Double = 0.05,
        val slowExtraMs: ClosedFloatingPointRange<Double> = 10.0..60.0,
        val baseOneWayMs: Double = 1.5,
        val jitterMeanMs: Double = 0.5,
        val legacy: Boolean = false,
        /** Router limit per client; rateBucket = 0 disables it. */
        val rateBucket: Int = 2,
        val rateEveryS: Double = 8.0,
        val ratePenalty: Boolean = true,
        val seekLatencyMs: ClosedFloatingPointRange<Double> = 150.0..450.0,
        val frameNoiseMs: Double = 4.0,
        val periodS: Double = 60.0,
        val warmupS: Double = 60.0,
        val tickMs: Long = 200,
        val naive: Boolean = false,
    )

    data class Result(
        val config: Config,
        /** Max − min of the walls' true errors, sampled every tick after warm-up. */
        val spreadP50Ms: Double,
        val spreadP95Ms: Double,
        val spreadMaxMs: Double,
        val nodeP95AbsMs: List<Double>,
        val seeksAfterWarmup: Int,
        val seeksTotal: Int,
        val clock: List<ClockSync.Status>,
        /** Per node: true seconds from its start until the clock filter finished acquiring. */
        val acquiredAfterS: List<Double?>,
        /** Per node: queries sent / answered. */
        val queries: List<Pair<Int, Int>>,
    ) {
        fun summary(): String = buildString {
            val c = config
            appendLine(String.format(Locale.US,
                "nodes=%d minutes=%.0f seed=%d ppm=±%.0f slow=%.0f%%/burst %.0f%% noise=±%.1fms clock=%s polling=%s limit=%s",
                c.nodes, c.minutes, c.seed, c.maxPpm, c.slowReplyProb * 100, c.slowBurstProb * 100, c.frameNoiseMs,
                if (c.naive) "naive(0.4 spike)" else "ClockSync",
                if (c.legacy) "legacy(8/2s/30s)" else "NtpSchedule",
                if (c.rateBucket > 0) String.format(Locale.US, "%d per %.0fs", c.rateBucket, c.rateEveryS) else "none"))
            appendLine(String.format(Locale.US,
                "wall spread after %.0fs: p50=%.2fms p95=%.2fms max=%.2fms  seeks after warm-up=%d (total %d)",
                c.warmupS, spreadP50Ms, spreadP95Ms, spreadMaxMs, seeksAfterWarmup, seeksTotal))
            nodeP95AbsMs.forEachIndexed { i, p ->
                val s = clock.getOrNull(i)
                append(String.format(Locale.US, "  node %d: p95|err|=%.2fms", i, p))
                if (s != null) append(String.format(Locale.US,
                    " freq=%+.1fppm accepted=%d rejected(rtt/offset)=%d/%d steps=%d",
                    s.freqPpm, s.accepted, s.rejectedRtt, s.rejectedOffset, s.steps))
                queries.getOrNull(i)?.let { (q, a) ->
                    append(String.format(Locale.US, " answered=%d/%d", a, q))
                }
                acquiredAfterS.getOrNull(i).let { a ->
                    if (!c.naive) append(if (a == null) " acquired=never" else String.format(Locale.US, " acquired=%.0fs", a))
                }
                appendLine()
            }
        }
    }

    private const val EPOCH_NS = 1_760_000_000_000_000_000L // ≈ 2025-10, any UTC works

    private class Node(val id: Int, val bootMono: Long, val ppm: Double, val startNs: Long, val sntpPhaseNs: Long) {
        val clock = ClockSync()
        var naiveOffset: Long? = null
        val ctl = SyncController()
        val schedule = NtpSchedule()
        var tokens = 0.0
        var tokensAt = 0L
        var sent = 0
        var answered = 0
        var acquiredAt: Long? = null
        var pos = 0L          // media position, ns
        var speed = 1.0
        var playing = false
        var seekDoneNs = -1L  // true time a pending seek lands
        var seekTarget = 0L
        var nextSntpNs = 0L
        var lastMono = 0L
        val errs = ArrayList<Double>()

        fun mono(t: Long): Long = bootMono + t + (t * ppm * 1e-6).toLong()
        fun show(t: Long, naive: Boolean): Long? = mono(t).let { m ->
            if (naive) naiveOffset?.let { m + it } else clock.showNs(m)
        }
    }

    fun run(c: Config): Result {
        val rnd = Random(c.seed)
        val period = (c.periodS * 1e9).toLong()
        val timeline = Timeline(EPOCH_NS + 10_000_000_000L, period)
        val nodes = List(c.nodes) { i ->
            Node(
                id = i,
                bootMono = rnd.nextLong(10_000_000_000L, 900_000_000_000L),
                ppm = rnd.nextDouble(-c.maxPpm, c.maxPpm),
                startNs = rnd.nextLong(0, 5_000_000_000L),
                sntpPhaseNs = rnd.nextLong(0, 1_000_000_000L),
            ).also { it.tokens = c.rateBucket.toDouble() }
        }
        /** Router side: does the query from [n] at true time [t] get a token? */
        fun admit(n: Node, t: Long): Boolean {
            if (c.rateBucket <= 0) return true
            val refilled = minOf(c.rateBucket.toDouble(), n.tokens + (t - n.tokensAt) / (c.rateEveryS * 1e9))
            if (refilled < 1.0 && c.ratePenalty) {
                n.tokensAt = t // refused: the partial refill is forfeited
                return false
            }
            n.tokens = refilled
            n.tokensAt = t
            if (n.tokens < 1.0) return false
            n.tokens -= 1.0
            return true
        }
        fun exp(mean: Double) = -mean * ln(1 - rnd.nextDouble())
        fun oneWayNs(): Long = ((c.baseOneWayMs + exp(c.jitterMeanMs)) * 1e6).toLong()

        /** One SNTP exchange starting at true time [t], through the real packet codec. */
        fun exchange(n: Node, t: Long, congestion: Long, congestUp: Boolean): NtpSample? {
            var up = oneWayNs(); var down = oneWayNs()
            if (congestUp) up += congestion else down += congestion
            if (rnd.nextDouble() < c.slowReplyProb) {
                val extra = (rnd.nextDouble(c.slowExtraMs.start, c.slowExtraMs.endInclusive) * 1e6).toLong()
                if (rnd.nextBoolean()) up += extra else down += extra
            }
            val t2 = EPOCH_NS + t + up
            val t3 = t2 + 30_000
            val reply = NtpCodec.reply(t2, t3)
            return NtpCodec.parse(reply, n.mono(t), n.mono(t + up + 30_000 + down))
        }

        val tick = c.tickMs * 1_000_000L
        val end = (c.minutes * 60e9).toLong()
        val warm = (c.warmupS * 1e9).toLong()
        val spreads = ArrayList<Double>()
        var seeksAfterWarm = 0
        nodes.forEach { it.nextSntpNs = it.startNs }

        var t = 0L
        while (t <= end) {
            for (n in nodes) {
                if (t < n.startNs) continue
                if (!n.playing && n.seekDoneNs < 0) { n.playing = true; n.lastMono = n.mono(t) }
                // SNTP
                if (t >= n.nextSntpNs) {
                    val congestion = if (rnd.nextDouble() < c.slowBurstProb)
                        (rnd.nextDouble(c.slowExtraMs.start, c.slowExtraMs.endInclusive) * 1e6).toLong() else 0L
                    val congestUp = rnd.nextBoolean()
                    val size = if (c.legacy) 8 else n.schedule.burst
                    val gap = if (c.legacy) 40_000_000L else n.schedule.gapMs * 1_000_000L
                    val samples = (0 until size).mapNotNull { k ->
                        val tq = t + k * gap
                        n.sent++
                        if (!admit(n, tq)) return@mapNotNull null
                        val jitter = if (congestion > 0) (exp(2.0) * 1e6).toLong() else 0L
                        exchange(n, tq, congestion + jitter, congestUp)
                    }
                    n.answered += samples.size
                    if (c.naive) samples.minByOrNull { it.rttNs }?.let { n.naiveOffset = it.offsetNs }
                    else n.clock.addBurst(samples, n.mono(t))
                    val acquiring = if (c.naive) n.naiveOffset == null else n.clock.acquiring
                    if (!acquiring && n.acquiredAt == null) n.acquiredAt = t
                    val waitNs = if (c.legacy) {
                        if (acquiring) 2_000_000_000L else 30_000_000_000L
                    } else n.schedule.next(samples.size, acquiring) * 1_000_000_000L
                    n.nextSntpNs = t + waitNs + n.sntpPhaseNs
                }
                // Media clock advances on the local crystal.
                val m = n.mono(t)
                if (n.playing) n.pos += ((m - n.lastMono) * n.speed).toLong()
                n.lastMono = m
                if (n.seekDoneNs in 0..t) {
                    n.pos = n.seekTarget; n.seekDoneNs = -1; n.playing = true; n.speed = 1.0
                }
                val show = n.show(t, c.naive)
                val measured = if (n.playing && show != null) {
                    timeline.errorNs(n.pos, show) / 1e6 + (rnd.nextDouble() * 2 - 1) * c.frameNoiseMs
                } else Double.NaN
                if (show == null) continue
                when (val a = n.ctl.update(measured, t / 1_000_000L)) {
                    is SyncController.Action.Speed -> n.speed = a.speed
                    is SyncController.Action.Seek -> {
                        if (t > warm) seeksAfterWarm++
                        n.seekTarget = timeline.positionNs(show + (a.leadMs * 1e6).toLong())
                        n.playing = false
                        n.seekDoneNs = t + (rnd.nextDouble(c.seekLatencyMs.start, c.seekLatencyMs.endInclusive) * 1e6).toLong()
                    }
                    SyncController.Action.None -> {}
                }
            }
            if (t > warm) {
                val trueErrs = nodes.filter { it.playing }.map { timeline.errorNs(it.pos, EPOCH_NS + t) / 1e6 }
                nodes.filter { it.playing }.forEachIndexed { i, n -> n.errs.add(trueErrs[i]) }
                if (trueErrs.size == nodes.size) spreads.add(trueErrs.max() - trueErrs.min())
            }
            t += tick
        }

        fun pct(xs: List<Double>, p: Double): Double =
            if (xs.isEmpty()) Double.NaN else xs.sorted()[((xs.size - 1) * p).toInt()]
        return Result(
            config = c,
            spreadP50Ms = pct(spreads, 0.5),
            spreadP95Ms = pct(spreads, 0.95),
            spreadMaxMs = spreads.maxOrNull() ?: Double.NaN,
            nodeP95AbsMs = nodes.map { n -> pct(n.errs.map { abs(it) }, 0.95) },
            seeksAfterWarmup = seeksAfterWarm,
            seeksTotal = nodes.sumOf { it.ctl.seeks },
            clock = if (c.naive) emptyList() else nodes.map { it.clock.status(it.mono(end)) },
            acquiredAfterS = nodes.map { n -> n.acquiredAt?.let { (it - n.startNs) / 1e9 } },
            queries = nodes.map { it.sent to it.answered },
        )
    }
}

/** `hy300-build :core:simulate -PsimArgs="--nodes 3 --minutes 20 --slow 0.1 --naive"` */
fun main(args: Array<String>) {
    var c = Simulator.Config()
    var both = false
    var i = 0
    fun next() = args.getOrNull(++i) ?: error("missing value after ${args[i - 1]}")
    while (i < args.size) {
        when (args[i]) {
            "--nodes" -> c = c.copy(nodes = next().toInt())
            "--minutes" -> c = c.copy(minutes = next().toDouble())
            "--seed" -> c = c.copy(seed = next().toLong())
            "--slow" -> c = c.copy(slowReplyProb = next().toDouble())
            "--slow-burst" -> c = c.copy(slowBurstProb = next().toDouble())
            "--ppm" -> c = c.copy(maxPpm = next().toDouble())
            "--noise" -> c = c.copy(frameNoiseMs = next().toDouble())
            "--naive" -> c = c.copy(naive = true)
            "--legacy" -> c = c.copy(legacy = true)
            "--no-limit" -> c = c.copy(rateBucket = 0)
            "--no-penalty" -> c = c.copy(ratePenalty = false)
            "--limit" -> next().split("/").let { (b, s) -> c = c.copy(rateBucket = b.toInt(), rateEveryS = s.toDouble()) }
            "--both" -> both = true
            else -> error("unknown option ${args[i]} (--nodes --minutes --seed --slow --slow-burst --ppm --noise --naive --legacy --no-limit --no-penalty --limit 2/8 --both)")
        }
        i++
    }
    if (both) print(Simulator.run(c.copy(naive = true)).summary())
    print(Simulator.run(if (both) c.copy(naive = false) else c).summary())
}
