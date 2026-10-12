package io.github.bogdanr.polyorama.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

/**
 * Show-time clock: UTC (ns) as seen through a filtered SNTP offset from the local monotonic
 * clock. Plan v3 4.1, plus the fix for what the 0.4 sync test showed (v4): single slow SNTP
 * replies moved the offset by ~25 ms in one step, and the video followed.
 *
 * Per burst (≈ 8 exchanges):
 *  1. keep the exchange with the lowest RTT (least room for path asymmetry);
 *  2. **RTT gate**: reject the burst if even its best RTT is well above the recent floor
 *     (a congested burst gives a biased offset, and we can't tell in which direction);
 *  3. **offset gate**: once tracking, an offset far from the model's prediction is a suspect;
 *     it's only believed when [confirmSuspects] bursts in a row agree (a real clock change);
 *  4. the model is offset(m) = a + f·(m − m_ref): the latest accepted points, with a weighted
 *     least-squares frequency [f] (the crystal's drift, tens of ppm) once they span long enough;
 *  5. the **published** offset never steps after acquisition (unless the error exceeds
 *     [stepAboveNs]): it slews toward the model at most [slewPpm], so playback sees a smooth
 *     clock that the speed controller can follow without seeking.
 *
 * Acquisition: the first [acquireBursts] accepted bursts (the caller polls them quickly, see
 * [acquiring]) step the clock to the lowest-RTT one, so a congested first burst can't leave a
 * bias that then takes a minute to slew away.
 *
 * Thread-safe: [addBurst] from the SNTP thread, [showNs]/[status] from anywhere.
 */
class ClockSync(
    private val slewPpm: Double = 500.0,
    private val stepAboveNs: Long = 100_000_000L,
    private val rttGateFactor: Double = 2.0,
    private val rttGateSlackNs: Long = 4_000_000L,
    private val offsetGateMinNs: Long = 15_000_000L,
    private val confirmSuspects: Int = 2,
    private val history: Int = 12,
    private val minFreqSpanNs: Long = 120_000_000_000L,
    private val maxFreqPpm: Double = 200.0,
    private val acquireBursts: Int = 4,
) {
    /** An accepted burst. */
    private data class Point(val mono: Long, val offset: Long, val rtt: Long)

    /** Published offset: continuous, piecewise linear, slewing toward the model. */
    private data class Published(val refMono: Long, val refOffset: Long, val freq: Double, val err0: Long) {
        fun at(mono: Long, slewPpm: Double): Long {
            val dt = (mono - refMono).toDouble().coerceAtLeast(0.0)
            val slew = min(abs(err0.toDouble()), slewPpm * 1e-6 * dt) * sign(err0.toDouble())
            return refOffset + (freq * dt).toLong() + slew.toLong()
        }
    }

    data class Status(
        val synced: Boolean,
        /** Published offset now (show time − monotonic), ns. */
        val offsetNs: Long,
        /** Model offset minus published offset: what's still being slewed away. */
        val pendingNs: Long,
        val freqPpm: Double,
        val lastRttNs: Long,
        val rttFloorNs: Long,
        val accepted: Int,
        val rejectedRtt: Int,
        val rejectedOffset: Int,
        val steps: Int,
        val lastEvent: String,
    )

    private val points = ArrayDeque<Point>()
    private val recentRtts = ArrayDeque<Long>() // best RTT of the last bursts, accepted or not
    private var suspects = 0
    private var freq = 0.0
    private var freqKnown = false
    private var accepted = 0
    private var rejectedRtt = 0
    private var rejectedOffset = 0
    private var steps = 0
    private var lastRtt = 0L
    private var lastEvent = "no burst yet"

    @Volatile
    private var published: Published? = null

    val synced: Boolean get() = published != null

    /** Still acquiring: poll every few seconds instead of every 30 s. */
    val acquiring: Boolean get() = accepted < acquireBursts

    /** Show time (UTC ns) for a monotonic reading, or null before the first fix. */
    fun showNs(mono: Long): Long? = published?.let { mono + it.at(mono, slewPpm) }

    fun offsetNs(mono: Long): Long? = published?.at(mono, slewPpm)

    /** Feeds one burst; [nowMono] is "now" on the same monotonic clock. Returns what happened. */
    @Synchronized
    fun addBurst(samples: List<NtpSample>, nowMono: Long): String {
        val best = samples.minByOrNull { it.rttNs } ?: return event("burst empty (no answers)")
        if (best.rttNs < 0) return event("burst rejected: negative rtt")
        lastRtt = best.rttNs
        val floor = recentRtts.minOrNull()
        recentRtts.addLast(best.rttNs)
        while (recentRtts.size > 8) recentRtts.removeFirst()

        if (floor != null && best.rttNs > floor * rttGateFactor + rttGateSlackNs) {
            rejectedRtt++
            return event("burst rejected: rtt %.1f ms > gate %.1f ms".format(
                best.rttNs / 1e6, (floor * rttGateFactor + rttGateSlackNs) / 1e6))
        }

        val pub = published
        if (pub != null && points.isNotEmpty() && !acquiring) {
            val predicted = model(best.midMono)
            val dev = best.offsetNs - predicted
            val gate = max(offsetGateMinNs, 3 * best.rttNs)
            if (abs(dev) > gate) {
                suspects++
                if (suspects < confirmSuspects) {
                    rejectedOffset++
                    return event("burst suspect: offset %+.1f ms from model (gate %.1f ms)".format(dev / 1e6, gate / 1e6))
                }
                // Several bursts agree: the clock really moved (e.g. a server change). Restart.
                points.clear()
                freq = 0.0
                freqKnown = false
            }
        }
        suspects = 0
        points.addLast(Point(best.midMono, best.offsetNs, best.rttNs))
        while (points.size > history) points.removeFirst()
        accepted++
        if (accepted <= acquireBursts) {
            // Acquisition: keep only bursts close to the best RTT seen, step to the best one.
            val minRtt = points.minOf { it.rtt }
            points.removeAll { it.rtt > minRtt * rttGateFactor + rttGateSlackNs }
            val bestPoint = points.minBy { it.rtt }
            published = Published(nowMono, bestPoint.offset, 0.0, 0)
            if (pub == null) steps++
            return event("acquire %d/%d: offset %.3f s, rtt %.1f ms (best %.1f ms)".format(
                accepted, acquireBursts, bestPoint.offset / 1e9, best.rttNs / 1e6, bestPoint.rtt / 1e6))
        }
        fit()

        val target = model(nowMono)
        if (pub == null) {
            published = Published(nowMono, target, freq, 0)
            steps++
            return event("first fix: offset %.3f s, rtt %.1f ms".format(target / 1e9, best.rttNs / 1e6))
        }
        val cur = pub.at(nowMono, slewPpm)
        val err = target - cur
        return if (abs(err) > stepAboveNs) {
            published = Published(nowMono, target, freq, 0)
            steps++
            event("step %+.1f ms (above %.0f ms)".format(err / 1e6, stepAboveNs / 1e6))
        } else {
            published = Published(nowMono, cur, freq, err)
            event("slew %+.2f ms, freq %+.2f ppm, rtt %.1f ms".format(err / 1e6, freq * 1e6, best.rttNs / 1e6))
        }
    }

    @Synchronized
    fun status(nowMono: Long): Status {
        val pub = published
        val off = pub?.at(nowMono, slewPpm) ?: 0L
        return Status(
            synced = pub != null,
            offsetNs = off,
            pendingNs = if (pub == null || points.isEmpty()) 0 else model(nowMono) - off,
            freqPpm = freq * 1e6,
            lastRttNs = lastRtt,
            rttFloorNs = recentRtts.minOrNull() ?: 0,
            accepted = accepted,
            rejectedRtt = rejectedRtt,
            rejectedOffset = rejectedOffset,
            steps = steps,
            lastEvent = lastEvent,
        )
    }

    private fun event(s: String): String { lastEvent = s; return s }

    /**
     * Model offset at [mono]: anchored on the weighted mean of the points, slope [freq]. Until
     * the frequency is known, the newest point alone: a mean over drifting points would lag.
     */
    private fun model(mono: Long): Long {
        if (!freqKnown) return points.last().offset
        val (mm, mo) = weightedMean()
        return mo + (freq * (mono - mm)).toLong()
    }

    private fun weight(p: Point) = 1.0 / (p.rtt / 1e6 + 1.0).let { it * it }

    /** Weighted mean of (mono, offset), relative to the newest point to keep doubles exact. */
    private fun weightedMean(): Pair<Long, Long> {
        val ref = points.last()
        var sw = 0.0; var sx = 0.0; var sy = 0.0
        for (p in points) {
            val w = weight(p)
            sw += w; sx += w * (p.mono - ref.mono); sy += w * (p.offset - ref.offset)
        }
        return (ref.mono + (sx / sw).toLong()) to (ref.offset + (sy / sw).toLong())
    }

    /** Frequency (slope of offset over mono), once the points span [minFreqSpanNs]. */
    private fun fit() {
        if (points.size < 3 || points.last().mono - points.first().mono < minFreqSpanNs) return
        val ref = points.last()
        var sw = 0.0; var sx = 0.0; var sy = 0.0
        for (p in points) {
            val w = weight(p)
            sw += w; sx += w * (p.mono - ref.mono); sy += w * (p.offset - ref.offset)
        }
        val mx = sx / sw; val my = sy / sw
        var sxx = 0.0; var sxy = 0.0
        for (p in points) {
            val w = weight(p)
            val dx = (p.mono - ref.mono) - mx; val dy = (p.offset - ref.offset) - my
            sxx += w * dx * dx; sxy += w * dx * dy
        }
        if (sxx > 0) {
            freq = (sxy / sxx).coerceIn(-maxFreqPpm * 1e-6, maxFreqPpm * 1e-6)
            freqKnown = true
        }
    }
}
