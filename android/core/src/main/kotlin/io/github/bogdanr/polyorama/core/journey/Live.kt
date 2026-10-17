package io.github.bogdanr.polyorama.core.journey

/**
 * Finds the big moment's peak in a loudness stream (life journey plan v4, S4): after
 * [Rhythm.BIG_EARLIEST] of the song, the first stretch that stays above the loudest level so far
 * for [SUSTAIN_MS]. Levels are smoothed over ~[TAU_MS]. Same code live and on remembered curves.
 */
class PeakDetector(private val songMs: Long) {
    companion object {
        const val TAU_MS = 250.0
        const val SUSTAIN_MS = 400L
        /** How much louder than the loudest so far counts as a new peak. */
        const val MARGIN = 0.03f

        /** Onset of the peak in a remembered [curve] (null: none; the big moment then waits for [Rhythm.BIG_LATEST]). */
        fun find(curve: LoudnessCurve, songMs: Long): Long? {
            val d = PeakDetector(songMs)
            var t = 0L
            while (t < minOf(songMs, curve.durationMs)) {
                d.add(t, curve.at(t))?.let { return it }
                t += 100L
            }
            return null
        }

        /** Where the big moment opens for a remembered curve: on its peak, else at [Rhythm.BIG_LATEST]. */
        fun bigAt(curve: LoudnessCurve?, songMs: Long): Long? =
            curve?.let { find(it, songMs) ?: (songMs * Rhythm.BIG_LATEST).toLong() }
    }

    private var smooth = -1f
    private var lastMs = -1L
    private var loudest = 0f
    private var runStart = -1L
    private var runMax = 0f
    /** Onset of the peak once found. */
    var peakMs: Long? = null
        private set

    /** Feeds one level (0..1) at song time [ms]; returns the peak's onset the first time it is found. */
    fun add(ms: Long, level: Float): Long? {
        val lv = level.coerceIn(0f, 1f)
        smooth = when {
            smooth < 0 -> lv
            ms <= lastMs -> smooth
            else -> smooth + (1.0 - Math.exp(-(ms - lastMs) / TAU_MS)).toFloat() * (lv - smooth)
        }
        lastMs = ms
        if (peakMs != null) return null
        if (ms < songMs * Rhythm.BIG_EARLIEST) { loudest = maxOf(loudest, smooth); return null }
        if (smooth > loudest + MARGIN) {
            if (runStart < 0) { runStart = ms; runMax = smooth } else runMax = maxOf(runMax, smooth)
            if (ms - runStart >= SUSTAIN_MS) { peakMs = runStart; return runStart }
        } else if (runStart >= 0) {
            loudest = maxOf(loudest, runMax)
            runStart = -1
        }
        return null
    }

    /** Smoothed level now (0..1, -1 before the first sample). */
    val level get() = smooth
}

/**
 * A wall instruction (S4): moment [moment] opens at song time [openMs] for [holdMs] after a flight
 * of [flightMs]. [holdMs] = 0 cancels a cue sent earlier (that moment is skipped).
 */
data class Cue(val moment: Int, val openMs: Long, val holdMs: Long, val flightMs: Long, val kind: Kind)

/**
 * The live adjuster on the hero unit (S4/1.4). It never changes *which* photos come, only *when*
 * (and, when the peak comes early, skips the few that no longer fit before it):
 *  - each slot is decided [LEAD_MS] before it opens: its hold is stretched in quiet passages and
 *    shortened when the music swells (within its kind's range), the rest of the segment re-fitted;
 *  - the big moment opens [BIG_LEAD_MS] after the loudness peak is confirmed (between 55 % and
 *    85 % of the song), or at 85 % at the latest; what no longer fits before it is skipped, what
 *    comes after is re-fitted to end with the song;
 *  - with a remembered curve the plan already has the big moment on the peak ([fixedBig]).
 * Without levels it hands out the fixed plan (big moment as planned).
 */
class LiveJourney(base: Plan, private val fixedBig: Boolean = false) {
    companion object {
        const val LEAD_MS = 1_000L
        const val BIG_LEAD_MS = 250L
        /** A photo already showing is never cut below this. */
        const val MIN_SHOWN_MS = 1_500L
    }

    val songMs = base.songMs
    private val endMs = maxOf(Rhythm.INTRO_MS + 1_000L, songMs - Rhythm.ENDING_MS)
    /** The live timeline (skipped slots are removed). */
    var slots: List<Slot> = base.slots
        private set
    private val bigMoment = base.slots.getOrNull(base.big)?.moment
    /** Last slot sent to the walls. */
    private var committed = -1
    private val detector = PeakDetector(songMs)
    private var levelSum = 0.0
    private var levelN = 0
    private var bigDone = bigMoment == null || fixedBig
    private val pending = ArrayList<Cue>()
    /** Moments skipped live (they go back to the sky as side stars). */
    val skipped = ArrayList<Int>()

    private fun bigPos() = slots.indexOfFirst { it.moment == bigMoment }

    /** True once levels arrived (the song breathes); false = fixed plan. */
    val hasLevels get() = levelN > 0

    /** Song time of the big moment's opening once decided (null while waiting for the peak). */
    val bigOpenMs: Long? get() = if (bigDone) slots.getOrNull(bigPos())?.openMs else null

    /** A loudness sample (0..1) at song time [ms] (≈ now). */
    fun level(ms: Long, level: Float) {
        levelSum += level; levelN++
        val peak = detector.add(ms, level) ?: return
        if (!bigDone) fire(ms, maxOf(ms + BIG_LEAD_MS, peak))
    }

    /**
     * Cues to send at song time [nowMs]: every slot opening within [LEAD_MS] is decided and sent
     * once; changes to sent slots (cut short, cancelled) are sent again.
     */
    fun step(nowMs: Long): List<Cue> {
        if (!bigDone) {
            val latest = (songMs * Rhythm.BIG_LATEST).toLong()
            // No levels at all: the plan's big moment stands (70 %). With levels: wait for the peak, 85 % at the latest.
            if (!hasLevels && nowMs >= (slots.getOrNull(bigPos())?.openMs ?: 0L) - LEAD_MS) bigDone = true
            else if (nowMs + BIG_LEAD_MS >= latest) fire(nowMs, maxOf(nowMs + BIG_LEAD_MS, latest))
        }
        val out = ArrayList<Cue>(pending)
        pending.clear()
        while (committed + 1 < slots.size) {
            val i = committed + 1
            var s = slots[i]
            val bp = bigPos()
            if (!bigDone && i == bp) break // waiting for the peak: the walls keep flying
            if (s.openMs - (if (s.kind == Kind.BIG) BIG_LEAD_MS else LEAD_MS) > nowMs) break
            if (hasLevels && s.kind != Kind.BIG) {
                val r = Rhythm.range(s.kind)
                val h = (s.holdMs * Rhythm.loudFactor(detector.level.coerceAtLeast(0f), (levelSum / levelN).toFloat())).toLong().coerceIn(r.first, r.last)
                if (h != s.holdMs) {
                    s = s.copy(holdMs = h)
                    slots = slots.toMutableList().also { it[i] = s }
                    absorb(i, bp)
                }
            }
            committed = i
            out += cue(slots[i])
        }
        return out
    }

    /** Slot [i] changed its hold: the rest of its segment (up to the big moment or the end) absorbs it. */
    private fun absorb(i: Int, bp: Int) {
        val s = slots[i]
        if (bp > i) {
            val b = slots[bp]
            if (bp > i + 1) {
                Rhythm.refit(slots, i + 1, bp, s.endMs, b.openMs - b.flightMs)?.let { slots = it; return }
            }
            // Last one before the big moment (or no fit): the big moment's flight takes it.
            val before = slots[bp - 1].endMs
            if (b.openMs - before >= Rhythm.FLIGHT_MIN_MS) slots = slots.toMutableList().also { it[bp] = b.copy(flightMs = b.openMs - before) }
            else slots = slots.toMutableList().also { it[i] = s.copy(holdMs = maxOf(Rhythm.range(s.kind).first, s.holdMs - (Rhythm.FLIGHT_MIN_MS - (b.openMs - before)))) }
        } else if (i + 1 < slots.size) {
            Rhythm.refit(slots, i + 1, slots.size, s.endMs, endMs)?.let { slots = it }
        }
    }

    private fun cue(s: Slot) = Cue(s.moment, s.openMs, s.holdMs, s.flightMs, s.kind)

    /** The peak: the big moment opens at [openAt0]; what doesn't fit before it is skipped. */
    private fun fire(nowMs: Long, openAt0: Long) {
        bigDone = true
        val l = slots.toMutableList()
        var bp = l.indexOfFirst { it.moment == bigMoment }
        if (bp < 0) return
        var openAt = openAt0
        // Sent but not visible yet: cancel.
        while (committed >= 0 && committed < bp && l[committed].openMs >= nowMs) {
            val c = l.removeAt(committed)
            pending += cue(c).copy(holdMs = 0)
            skipped += c.moment
            committed--; bp--
        }
        // Showing now: cut it short so the flight into the big moment fits.
        if (committed in 0 until bp) {
            val c = l[committed]
            if (c.endMs > openAt - Rhythm.FLIGHT_MIN_MS) {
                val nh = maxOf(MIN_SHOWN_MS, openAt - Rhythm.FLIGHT_MIN_MS - c.openMs)
                if (nh < c.holdMs) { l[committed] = c.copy(holdMs = nh); pending += cue(l[committed]) }
                openAt = maxOf(openAt, l[committed].endMs + Rhythm.FLIGHT_MIN_MS)
            }
        }
        val first = committed + 1
        var t = l.getOrNull(committed)?.endMs ?: Rhythm.INTRO_MS
        // Not sent yet, before the big moment: keep what still fits at its shortest, skip the rest.
        val keep = ArrayList<Slot>()
        for (k in first until bp) {
            val s = l[k]
            val need = Rhythm.FLIGHT_MIN_MS + Rhythm.range(s.kind).first
            if (t + need + Rhythm.FLIGHT_MIN_MS <= openAt) { keep += s; t += need } else skipped += s.moment
        }
        val head = l.subList(0, first).toList()
        var big = l[bp]
        val tail = l.subList(bp + 1, l.size).toList()
        val start = head.lastOrNull()?.endMs ?: Rhythm.INTRO_MS
        var mid: List<Slot> = head + keep
        if (keep.isNotEmpty()) {
            mid = Rhythm.refit(mid, first, mid.size, start, openAt - Rhythm.FLIGHT_MIN_MS) ?: mid
        }
        big = big.copy(openMs = openAt, flightMs = openAt - (mid.lastOrNull()?.endMs ?: Rhythm.INTRO_MS))
        slots = fitAfter(mid + big + tail, mid.size)
    }

    /** Fits what follows the big moment (at [bp]) to end with the song: shorter big hold, then skips. */
    private fun fitAfter(list0: List<Slot>, bp: Int): List<Slot> {
        var list = list0
        val br = Rhythm.range(Kind.BIG)
        while (true) {
            val b = list[bp]
            if (bp + 1 == list.size) {
                return list.toMutableList().also { it[bp] = b.copy(holdMs = (endMs - b.openMs).coerceIn(br.first, br.last)) }
            }
            for (hold in listOf(b.holdMs, br.first)) {
                val l = list.toMutableList().also { it[bp] = b.copy(holdMs = hold) }
                Rhythm.refit(l, bp + 1, l.size, b.openMs + hold, endMs)?.let { return it }
            }
            val order = listOf(Kind.ORDINARY, Kind.BURST, Kind.SLOW, Kind.FIRST)
            val drop = (bp + 1 until list.size).minWithOrNull(compareBy({ order.indexOf(list[it].kind) }, { it })) ?: return list
            skipped += list[drop].moment
            list = list.toMutableList().also { it.removeAt(drop) }
        }
    }

    /** Cues already sent (a wall that joins late or lost a message asks for them again). */
    fun sentCues(): List<Cue> = slots.take(committed + 1).map { cue(it) }
}
