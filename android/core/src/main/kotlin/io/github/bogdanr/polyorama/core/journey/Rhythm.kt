package io.github.bogdanr.polyorama.core.journey

import io.github.bogdanr.polyorama.core.photos.PhotoSelection
import io.github.bogdanr.polyorama.core.photos.Rng

/**
 * One photo on the timeline, in song time (ms from the song's start): a flight from the previous
 * photo ends at [openMs], the photo is visible for [holdMs] (it opens from its star and closes back
 * into it within the hold).
 */
data class Slot(
    /** Index into [Journey.moments] (stable even when other slots are dropped). */
    val moment: Int,
    val kind: Kind,
    val flightMs: Long,
    val openMs: Long,
    val holdMs: Long,
) {
    val endMs get() = openMs + holdMs
}

data class Plan(
    val slots: List<Slot>,
    val songMs: Long,
    /** Position in [slots] of the big moment (-1 if none). */
    val big: Int,
    /** Moments of the journey left out because the song is too short (they become side stars). */
    val dropped: List<Int>,
) {
    /** When the ending (pull back, constellation, S6) starts. */
    val endingMs get() = slots.lastOrNull()?.endMs ?: Rhythm.INTRO_MS

    /** The slot visible (or flying in) at [ms]: the first one not yet ended. */
    fun at(ms: Long): Int = slots.indexOfFirst { it.endMs > ms }
}

/**
 * The rhythm (life journey plan v4, S3/1.3): every moment gets a hold from the range of its kind,
 * flights follow the time between photos, phrasing rules keep it alive, and the whole is fitted
 * to the song with the big moment at [BIG_AT] (or where the loudness peak is).
 */
object Rhythm {
    const val INTRO_MS = 4_000L
    const val ENDING_MS = 10_000L
    const val BIG_AT = 0.70
    const val BIG_EARLIEST = 0.55
    const val BIG_LATEST = 0.85
    /** Two holds closer than this are "equal" for the phrasing rule. */
    const val EQUAL_MS = 250L
    const val MAX_EQUAL_RUN = 3
    const val LONG_HOLD_MS = 11_000L
    /** After a long hold, at least this much flight. */
    const val FLIGHT_AFTER_LONG_MS = 1_800L
    const val FLIGHT_MIN_MS = 300L
    const val FLIGHT_MAX_MS = 9_000L
    /** The slow approach into the big moment (fixed, so the big moment opens exactly where planned). */
    const val BIG_FLIGHT_MS = 2_500L
    /** The loudness factor on holds: quiet stretches, loud shortens, within the kind's range. */
    const val LOUD_STRETCH = 0.25

    private const val DAY = 86_400_000L

    fun range(k: Kind): LongRange = when (k) {
        // Owner, 2026-10-18: the first wall test felt far too quick; everything ~1.6x longer.
        Kind.BURST -> 5_500L..6_500L
        Kind.ORDINARY -> 8_000L..10_000L
        Kind.SLOW -> 11_000L..13_000L
        Kind.FIRST -> 12_000L..15_000L
        Kind.BIG -> 16_000L..20_000L
    }

    /** The flight before a photo, from the time since the previous one (S3: months short, years long). */
    fun flightFor(gapMs: Long, sameBurst: Boolean): Long = when {
        sameBurst -> 600L
        gapMs < 7 * DAY -> 1_100L
        gapMs < 365 * DAY -> 1_400L + (gapMs / (30 * DAY)) * 90L
        else -> minOf(7_000L, 2_600L + (gapMs / (365 * DAY)) * 1_100L)
    }

    /**
     * The plan for [j] on a song of [songMs]. [bigAtMs] = where the big moment opens (the
     * loudness peak of a remembered curve), default [BIG_AT] of the song. [curve] (remembered
     * loudness) stretches holds in quiet passages and shortens them in loud ones. Same input =
     * same plan on every wall.
     */
    fun plan(j: Journey, songMs: Long, seed: Long, bigAtMs: Long? = null, curve: LoudnessCurve? = null): Plan {
        if (j.moments.isEmpty()) return Plan(emptyList(), songMs, -1, emptyList())
        val keep = j.moments.indices.toMutableList()
        val dropped = ArrayList<Int>()
        val end = maxOf(INTRO_MS + 1_000L, songMs - ENDING_MS)
        val want = bigAtMs ?: (songMs * BIG_AT).toLong()
        while (true) {
            val items = build(j, keep, seed, curve, songMs)
            val bigPos = keep.indexOf(j.big)
            fun done(): Plan { phrase(items, bigPos); return Plan(lay(items, keep), songMs, bigPos, dropped.sorted()) }
            if (bigPos <= 0) {
                if (fit(items, 0, items.size, INTRO_MS, end)) return done()
                if (!drop(j, keep, dropped, keep.indices.toList())) return done()
                continue
            }
            // The big moment's flight is fixed, so segment A ends where that flight starts.
            val bf = BIG_FLIGHT_MS
            val minA = INTRO_MS + bf + (0 until bigPos).sumOf { items[it].hlo + items[it].flo }.toLong()
            val minB = (bigPos until items.size).sumOf { items[it].hlo + (if (it == bigPos) 0.0 else items[it].flo) }.toLong()
            val bigAt = want.coerceIn(INTRO_MS + bf, end - Rhythm.range(Kind.BIG).first)
            val aOk = minA <= bigAt
            val bOk = bigAt + minB <= end
            if (aOk && bOk) {
                fit(items, 0, bigPos, INTRO_MS, bigAt - bf); fit(items, bigPos, items.size, bigAt - bf, end)
                return done()
            }
            // Too many photos for the song: drop from the segment that overflows (not musts) ...
            val segA = (0 until bigPos).toList(); val segB = (bigPos + 1 until keep.size).toList()
            if (!aOk && drop(j, keep, dropped, segA)) continue
            if (!bOk && drop(j, keep, dropped, segB)) continue
            // ... then move the big moment if the whole still fits ...
            if (minA + minB <= end) {
                val at = bigAt.coerceIn(minA, end - minB)
                fit(items, 0, bigPos, INTRO_MS, at - bf); fit(items, bigPos, items.size, at - bf, end)
                return done()
            }
            // ... then drop anywhere, musts last (a very short song), never the big moment.
            if (drop(j, keep, dropped, segA + segB) || drop(j, keep, dropped, segA + segB, musts = true)) continue
            fit(items, 0, bigPos, INTRO_MS, minA - bf); fit(items, bigPos, items.size, minA - bf, end)
            return done()
        }
    }

    /**
     * Re-fits the slots [from] until [until] (exclusive) of [slots] so the first opens after a
     * flight starting at [startMs] and the last ends at [endMs] (the live adjuster, S4). Holds stay
     * in their ranges; returns null if they can't fit even at their shortest.
     */
    fun refit(slots: List<Slot>, from: Int, until: Int, startMs: Long, endMs: Long): List<Slot>? {
        if (from >= until) return slots
        val items = slots.subList(from, until).map { s ->
            val r = range(s.kind)
            Item(s.kind, r.first.toDouble(), r.last.toDouble(), s.holdMs.toDouble().coerceIn(r.first.toDouble(), r.last.toDouble()),
                FLIGHT_MIN_MS.toDouble(), FLIGHT_MAX_MS.toDouble(), s.flightMs.toDouble().coerceIn(FLIGHT_MIN_MS.toDouble(), FLIGHT_MAX_MS.toDouble()))
        }.toMutableList()
        if (!fit(items, 0, items.size, startMs, endMs)) return null
        phrase(items, -1)
        var t = startMs
        val out = slots.toMutableList()
        for ((k, it) in items.withIndex()) {
            val s = slots[from + k]
            t += it.fr
            out[from + k] = s.copy(flightMs = it.fr, openMs = t, holdMs = it.hr)
            t += it.hr
        }
        return out
    }

    // --- internals ---

    /** One slot being planned: hold [h] in [hlo]..[hhi], the flight before it [f] in [flo]..[fhi]. */
    internal class Item(
        val kind: Kind,
        val hlo: Double, val hhi: Double, var h: Double,
        val flo: Double, val fhi: Double, var f: Double,
    ) {
        /** Rounded results. */
        var hr = 0L
        var fr = 0L
    }

    private fun build(j: Journey, keep: List<Int>, seed: Long, curve: LoudnessCurve?, songMs: Long): MutableList<Item> {
        val ms = keep.map { j.moments[it] }
        // A burst shrunk to one photo by dropping is an ordinary photo.
        val burstN = ms.filter { it.burst >= 0 }.groupingBy { it.burst }.eachCount()
        val kinds = ms.map { m -> if (m.kind == Kind.BURST && (burstN[m.burst] ?: 0) < 2) Kind.ORDINARY else m.kind }.toMutableList()
        // After a burst, a long hold.
        for (i in 1 until kinds.size) if (kinds[i] == Kind.ORDINARY && kinds[i - 1] == Kind.BURST) kinds[i] = Kind.SLOW
        val mean = curve?.let { c -> (0 until c.size).map { (c.values[it].toInt() and 0xff) / 255f }.average().toFloat() } ?: 0f
        val total = keep.size.coerceAtLeast(1)
        return ms.indices.mapTo(ArrayList()) { i ->
            val r = range(kinds[i])
            val u = 0.2 + 0.6 * (Rng(PhotoSelection.mix(seed, keep[i].toLong())).nextInt(1000) / 1000.0)
            var h = r.first + u * (r.last - r.first)
            if (curve != null && mean > 0.01f) {
                // Where this photo roughly sits in the song: proportional to its position.
                val at = INTRO_MS + (songMs - INTRO_MS - ENDING_MS) * i / total
                val lv = (0 until 6).map { curve.at(at + it * 1_000L) }.average().toFloat()
                h *= loudFactor(lv, mean)
            }
            h = h.coerceIn(r.first.toDouble(), r.last.toDouble())
            val prev = if (i == 0) null else ms[i - 1]
            val sameBurst = prev != null && prev.burst >= 0 && prev.burst == ms[i].burst && kinds[i] == Kind.BURST
            var f = if (prev == null) 1_500.0 else flightFor(ms[i].photo.timeMs - prev.photo.timeMs, sameBurst).toDouble()
            val afterLong = i > 0 && range(kinds[i - 1]).first >= LONG_HOLD_MS
            val flo = if (afterLong) FLIGHT_AFTER_LONG_MS.toDouble() else if (sameBurst) FLIGHT_MIN_MS.toDouble() else 600.0
            val fhi = if (sameBurst) 1_000.0 else FLIGHT_MAX_MS.toDouble()
            f = f.coerceIn(flo, fhi)
            if (kinds[i] == Kind.BIG && i > 0) { val bf = BIG_FLIGHT_MS.toDouble(); return@mapTo Item(kinds[i], r.first.toDouble(), r.last.toDouble(), h, bf, bf, bf) }
            Item(kinds[i], r.first.toDouble(), r.last.toDouble(), h, flo, fhi, f)
        }
    }

    /** Hold factor for a level [lv] against the song's mean [mean]: quiet > 1, loud < 1. */
    fun loudFactor(lv: Float, mean: Float): Double {
        if (mean <= 0.01f) return 1.0
        val d = ((mean - lv) / mean).toDouble().coerceIn(-1.0, 1.0)
        return (1.0 + LOUD_STRETCH * d).coerceIn(0.8, 1.25)
    }

    /**
     * Fits items [a] until [b] between [start] and [end]: one parameter t moves every hold and
     * flight from its preference toward its min (t<0) or max (t>0); found by bisection. Longer
     * than max: flights grow past their max. Returns false if the items don't fit at their min
     * (they are then left at their min, overrunning [end]).
     */
    private fun fit(items: MutableList<Item>, a: Int, b: Int, start: Long, end: Long): Boolean {
        if (a >= b) return true
        val target = (end - start).toDouble()
        fun at(t: Double, it: Item): Pair<Double, Double> {
            val h = if (t < 0) it.h + t * (it.h - it.hlo) else it.h + t * (it.hhi - it.h)
            val f = if (t < 0) it.f + t * (it.f - it.flo) else it.f + t * (it.fhi - it.f)
            return h to f
        }
        fun total(t: Double) = (a until b).sumOf { val (h, f) = at(t, items[it]); h + f }
        val lo = total(-1.0); val hi = total(1.0)
        val fits = target >= lo - 0.5
        val res = DoubleArray((b - a) * 2)
        if (!fits) {
            for (k in a until b) { res[2 * (k - a)] = items[k].hlo; res[2 * (k - a) + 1] = items[k].flo }
        } else if (target > hi) {
            // Too much time: everything at max, the extra spread over the flights (slower flight between years).
            val extra = target - hi
            val free = (a until b).filter { items[it].fhi > items[it].flo }.ifEmpty { (a until b).toList() }.toSet()
            val fsum = free.sumOf { items[it].fhi }
            for (k in a until b) { val it = items[k]; res[2 * (k - a)] = it.hhi; res[2 * (k - a) + 1] = it.fhi + if (k in free) extra * it.fhi / fsum else 0.0 }
        } else {
            var l = -1.0; var h = 1.0
            repeat(60) { val m = (l + h) / 2; if (total(m) < target) l = m else h = m }
            for (k in a until b) { val (hh, ff) = at((l + h) / 2, items[k]); res[2 * (k - a)] = hh; res[2 * (k - a) + 1] = ff }
        }
        // Round, putting the residue on the longest flight so the segment ends exactly at [end].
        var sum = 0L
        for (k in a until b) {
            val it = items[k]
            it.h = res[2 * (k - a)]; it.f = res[2 * (k - a) + 1]
            it.hr = Math.round(it.h); it.fr = Math.round(it.f)
            sum += it.hr + it.fr
        }
        val diff = (end - start) - sum
        if (fits && diff != 0L) {
            val free = (a until b).filter { items[it].fhi > items[it].flo }.ifEmpty { (a until b).toList() }
            val k = free.maxByOrNull { items[it].fr }!!
            items[k].fr += diff
        }
        return fits
    }

    /**
     * The phrasing rule: never more than [MAX_EQUAL_RUN] equal holds in a row. A hold that would
     * make a 4th equal one moves by ~0.5 s inside its range; the nearest flight that can take it
     * gives or takes the difference, without crossing the big moment (which never moves) or
     * the end, so the total stays exact.
     */
    private fun phrase(items: MutableList<Item>, bigPos: Int) {
        for (i in MAX_EQUAL_RUN until items.size) {
            val run = (i - MAX_EQUAL_RUN until i).all { Math.abs(items[it].hr - items[i].hr) < EQUAL_MS }
            if (!run || items[i].kind == Kind.BIG) continue
            val it = items[i]
            val ref = items[i - 1].hr
            val opts = listOf(it.hr - 500, it.hr + 500, it.hr - 300, it.hr + 300, it.hlo.toLong(), it.hhi.toLong())
                .filter { h -> h >= it.hlo && h <= it.hhi && Math.abs(h - ref) >= EQUAL_MS }
            // Flights in the same segment: later ones up to (and including) the big moment's, or earlier ones after it.
            val lo = if (bigPos in 1..i) bigPos + 1 else 0
            val hi = if (bigPos > i) bigPos else items.size - 1
            val near = (lo..hi).sortedBy { k -> Math.abs(k - i) * 2 + if (k < i) 1 else 0 }
            for (nh in opts) {
                val delta = nh - it.hr
                val k = near.firstOrNull { k -> items[k].fr - delta >= maxOf(FLIGHT_MIN_MS.toDouble(), if (k == bigPos) 0.0 else items[k].flo.coerceAtMost(items[k].fr.toDouble())) } ?: continue
                it.hr = nh; items[k].fr -= delta
                break
            }
        }
    }

    /** Song times from the rounded items. */
    private fun lay(items: List<Item>, keep: List<Int>): List<Slot> {
        var t = INTRO_MS
        return items.mapIndexed { i, it ->
            t += it.fr
            val s = Slot(keep[i], it.kind, it.fr, t, it.hr)
            t += it.hr
            s
        }
    }

    /**
     * Too long for the song: drops one moment among the positions [among] (indexes into [keep]):
     * the least important kind first, where photos are closest in time. Musts only when [musts]
     * (a very short song); never the big moment. False if nothing there can go.
     */
    private fun drop(j: Journey, keep: MutableList<Int>, dropped: MutableList<Int>, among: List<Int>, musts: Boolean = false): Boolean {
        val cand = among.filter { keep[it] != j.big && (musts || !j.moments[keep[it]].must) }
        if (cand.isEmpty()) return false
        dropped += keep.removeAt(pick(j, keep, cand, listOf(Kind.ORDINARY, Kind.BURST, Kind.SLOW, Kind.FIRST)))
        return true
    }

    private fun pick(j: Journey, keep: List<Int>, cand: List<Int>, order: List<Kind>): Int =
        cand.minWithOrNull(compareBy<Int>({ order.indexOf(j.moments[keep[it]].kind).let { o -> if (o < 0) 9 else o } }, { i ->
            val t = j.moments[keep[i]].photo.timeMs
            val prev = if (i > 0) t - j.moments[keep[i - 1]].photo.timeMs else Long.MAX_VALUE / 4
            val next = if (i + 1 < keep.size) j.moments[keep[i + 1]].photo.timeMs - t else Long.MAX_VALUE / 4
            minOf(prev, next)
        }, { it }))!!

}
