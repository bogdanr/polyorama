package io.github.bogdanr.polyorama.core.sport

import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** One training session, put together from the log. */
class Session(val id: Long, var mode: Mode) {
    val sets = ArrayList<DoneSet>()
    var jumpsMm: List<Int> = emptyList()
    /** 1..10, 0 = not said. */
    var effort = 0
    var activeMs = 0L
    var endMs = id
    val picks = ArrayList<Level>()

    /** The mean of its test jumps, mm; 0 = none. */
    val jumpMm: Int get() = if (jumpsMm.size < 2) 0 else jumpsMm.average().roundToInt()
    val trained: Boolean get() = sets.any { it.ex.group != Group.JUMP && it.reps > 0 }
    val toTheMax: Boolean get() = sets.any { it.max && it.reps > 0 }
    /** Its sets of [ex], the warm-up left out. */
    fun of(ex: Exercise) = sets.filter { it.ex == ex && it.index >= 0 }
    /** The set to the max of [ex]: the first leg's (the second only does as many). */
    fun maxSet(ex: Exercise) = sets.lastOrNull { it.ex == ex && it.max && it.side == 0 && it.reps > 0 }
}

/**
 * What one person can do now, rebuilt from their own log (plan sport-v1). Everything here is learnt from the person;
 * the starting values are named where they are used and give way as soon as there is data.
 */
class SportState(val sessions: List<Session>) {
    /**
     * What the last set of a session, to the max, is expected to give for an exercise: kept as the most it could move
     * once ([one], kg, Epley's line: each repetition a thirtieth), so it holds for any weight.
     */
    class Cap {
        var one = 0f
            private set
        var n = 0
            private set
        private var miss2 = 0f
        private var misses = 0

        /** Repetitions with [moved] kg. */
        fun reps(moved: Float): Float = (30f * (one / moved - 1)).coerceIn(0f, 60f)

        /** How far a day may lie from [reps]: at first a tenth (at least one), then this person's own scatter. */
        fun sd(reps: Float): Float {
            val prior = max(1f, 0.10f * reps)
            return sqrt((PRIOR * prior * prior + miss2) / (PRIOR + misses))
        }

        /** Saw [got] with [moved] kg where [expected] was expected (the day's own factor in it); [k] = how much to believe it. */
        fun saw(moved: Float, got: Float, expected: Float, k: Float) {
            if (n > 0) { miss2 = 0.85f * miss2 + (got - expected) * (got - expected); misses = minOf(misses + 1, 7) }
            put(moved, max(0f, reps(moved) + k * (got - expected)))
            n++
        }

        fun first(moved: Float, got: Float) { put(moved, got); n = 1 }
        private fun put(moved: Float, reps: Float) { one = moved * (1 + reps / 30f) }

        private companion object { const val PRIOR = 4f }
    }

    val caps = HashMap<Exercise, Cap>()
    /** The exercise and weight the person is on, in each group. */
    val rung = HashMap<Group, Level>()
    /** The last set of a session gives this share of a fresh set to the max; learnt at each test. */
    var tiredShare = TIRED_SHARE
        private set
    /** After two to four weeks away the person does this share of what they did; learnt from their own breaks. */
    var backShare = BACK_SHARE
        private set
    val speed = SpeedModel()

    val trained: List<Session> = sessions.filter { it.trained }
    val last: Session? get() = trained.lastOrNull()

    init { for ((i, s) in sessions.withIndex()) learn(s, sessions.subList(0, i).lastOrNull { it.trained }) }

    private fun learn(s: Session, before: Session?) {
        for (p in s.picks) rung[p.ex.group] = p
        val away = before?.let { days(it.endMs, s.id) } ?: 0f
        for (ex in s.sets.filter { it.index >= 0 }.map { it.ex }.distinct()) {
            if (ex.group == Group.JUMP) continue
            if (s.mode != Mode.LIGHT && s.picks.none { it.ex.group == ex.group }) rung[ex.group] = s.of(ex).last().level
            // The set that says the most: the one to the max; else the last one, if it fell short (that was the max, too). A short one
            // before a whole one was only broken off (the owner's first squats: 2 of 8, then 8).
            val m = s.maxSet(ex) ?: s.of(ex).lastOrNull { it.side == 0 && it.reps > 0 }?.takeIf { it.goal > 0 && it.reps < it.goal } ?: continue
            val moved = m.level.moved(MASS)
            val c = caps.getOrPut(ex) { Cap() }
            // Done first and fresh, it gave more than a last set would.
            val fresh = m.max && m.index == 0
            val exp = if (c.n == 0) null else c.reps(moved) / if (fresh) tiredShare else 1f
            val got = m.worth + leftAfter(m, exp, exp?.let { c.sd(it) } ?: 0f)
            speed.saw(m)
            if (exp == null) { c.first(moved, if (fresh) got * tiredShare else got); continue }
            when {
                fresh -> {
                    // A test says how much a last set loses to tiredness. Not after a long break: he changed meanwhile.
                    if (got > 0 && away <= Programme.BACK_DAYS) tiredShare = ((tiredShare * SHARE_PRIOR + c.reps(moved) / got) / (SHARE_PRIOR + 1)).coerceIn(0.6f, 1f)
                    c.saw(moved, got * tiredShare, c.reps(moved), if (away > Programme.BACK_DAYS) 1f else 0.6f)
                }
                s.mode == Mode.BACK -> {
                    val r = c.reps(moved); val e = r * backShare
                    if (r > 0) backShare = ((backShare * SHARE_PRIOR + got / r) / (SHARE_PRIOR + 1)).coerceIn(0.5f, 1f)
                    // He comes back up in a few sessions: what he had before counts for half.
                    c.saw(moved, got, e, 0.5f)
                }
                s.mode == Mode.LIGHT -> Unit
                else -> c.saw(moved, got, c.reps(moved), if (c.n < 3) 0.6f else 0.45f)
            }
        }
    }

    /**
     * How many more he had in him after [s], from how it slowed down ([SpeedModel]). A set he ended himself when asked
     * for all he could is mostly believed: half of what the speed says was left, two at most.
     */
    fun leftAfter(s: DoneSet, expected: Float?, sd: Float): Float {
        val l = speed.estimate(s.ex, s.speeds, s.reps, if (s.speeds.size < SpeedModel.MIN) null else expected, sd)?.left ?: return if (s.cut) 1f else 0f
        return if (s.max && !s.cut) minOf(2f, l / 2) else minOf(l, 2f * s.reps)
    }

    /** What today's set to the max may give with [lv], and how far off that may be; null = never done. [fresh]: before anything else tired it. */
    fun expected(lv: Level, fresh: Boolean): Pair<Float, Float>? {
        val c = caps[lv.ex]?.takeIf { it.n > 0 } ?: return null
        val r = c.reps(lv.moved(MASS)) / if (fresh) tiredShare else 1f
        return r to c.sd(r)
    }

    /** The sessions with [g] in them since the last break of over [Programme.BACK_DAYS]: how used to it he is at [nowMs]. */
    fun used(g: Group, nowMs: Long): Int {
        var k = 0; var after = nowMs
        for (x in trained.asReversed()) {
            if (x.mode == Mode.PLAY || x.sets.none { it.ex.group == g && it.reps > 0 }) continue
            if (days(x.endMs, after) > Programme.BACK_DAYS) break
            k++; after = x.id
        }
        return k
    }

    /** How many times [ex] was done to the max. */
    fun maxes(ex: Exercise): Int = trained.count { it.maxSet(ex) != null }
    /** The sessions with [ex] since it was last done to the max (all of them when it never was). */
    fun sinceMax(ex: Exercise): Int = trained.filter { x -> x.mode != Mode.LIGHT && x.of(ex).any { it.reps > 0 } }.asReversed().takeWhile { it.maxSet(ex) == null }.size
    /** When something of [g] was last done to the max; 0 = never. */
    fun lastMaxMs(g: Group): Long = trained.lastOrNull { x -> x.sets.any { it.max && it.reps > 0 && it.ex.group == g } }?.id ?: 0L

    /** The mean of the last six sessions' jumps, mm; 0 = fewer than three yet. */
    val usualJumpMm: Int get() = sessions.map { it.jumpMm }.filter { it > 0 }.takeLast(6).let { if (it.size < 3) 0 else it.average().roundToInt() }
    val bestJumpMm: Int get() = sessions.flatMap { it.jumpsMm }.maxOrNull() ?: 0
    /** The most repetitions in one set, ever, with this weight or more. */
    fun best(lv: Level): Int = sessions.flatMap { it.of(lv.ex) }.filter { it.side == 0 && it.kg >= lv.kg - 0.01f }.maxOfOrNull { it.reps } ?: 0

    /** More than ever: more repetitions than with this weight or a heavier one, or a weight never lifted before. */
    fun record(d: DoneSet): Boolean = d.reps > 0 && sessions.any { s -> s.of(d.ex).any { it.reps > 0 } } && d.reps > best(d.level)

    /** The same set last time, with the same weight (to draw its ridge behind today's). */
    fun lastTime(lv: Level, index: Int, side: Int, max: Boolean): DoneSet? = trained.asReversed().firstNotNullOfOrNull { s ->
        val l = s.of(lv.ex).filter { it.side == side && it.reps > 0 && kotlin.math.abs(it.kg - lv.kg) < 0.01f && it.max == max }
        if (max) l.lastOrNull() else l.firstOrNull { it.index == index }
    }

    /** The weight of [ex] last time, kg; null = never done. */
    fun lastKg(ex: Exercise): Float? = trained.asReversed().firstNotNullOfOrNull { s -> s.of(ex).lastOrNull { it.reps > 0 }?.kg }

    /**
     * Where he may be with [lv] in [weeks] weeks if he goes on like the last [TREND_WEEKS], as a range for the set to
     * the max; what was done with other weights is turned into repetitions with this one. Null before it was done to the max three times over two weeks. A trend of few points is held back towards none.
     */
    fun outlook(lv: Level, weeks: Float, nowMs: Long): IntRange? {
        val c = caps[lv.ex] ?: return null
        val moved = lv.moved(MASS)
        val now = c.reps(moved)
        val p = trained.filter { days(it.id, nowMs) <= TREND_WEEKS * 7 }.mapNotNull { s -> s.maxSet(lv.ex)?.takeIf { s.mode != Mode.BACK }?.let { days(nowMs, s.id) / 7f to 30f * (it.level.moved(MASS) * (1 + it.worth / 30f) / moved - 1) } }
        if (p.size < 3 || p.last().first - p.first().first < 2f) return null
        val mx = p.map { it.first }.average(); val my = p.map { it.second }.average()
        val sxx = p.sumOf { (it.first - mx) * (it.first - mx) }
        val slope = p.sumOf { (it.first - mx) * (it.second - my) } / sxx * (p.size / (p.size + 4.0))
        val mid = now + slope.coerceIn(-1.0, 2.0) * weeks
        val e = c.sd(now) * 1.3
        return (mid - e).roundToInt().coerceAtLeast(1)..(mid + e).roundToInt().coerceAtLeast(2)
    }

    companion object {
        /** A last set after two others, about a minute's rest between the muscle groups: a starting guess, not from a study. */
        const val TIRED_SHARE = 0.85f
        /** Two to four weeks away: a starting guess (Bosquet 2013: a clear loss of repetitions only from the third week). */
        const val BACK_SHARE = 0.90f
        private const val SHARE_PRIOR = 3f
        const val TREND_WEEKS = 6

        fun days(a: Long, b: Long): Float = (b - a) / 86_400_000f

        /**
         * What an adult weighs here, kg, whoever they are: it only turns repetitions with one weight into repetitions
         * with another, where ten kilos more or less change little. Nobody is asked.
         */
        const val MASS = 75f

        /** [recs] of everyone, any order: each person's sessions, oldest first. */
        fun rebuild(recs: List<SportRec>): Map<String, SportState> {
            class Open(val who: String, val s: Session)
            val all = HashMap<Pair<String, Long>, Open>()
            val moved = HashMap<Pair<String, Long>, SportRec.Move>()
            for (r in recs.sortedWith(compareBy({ it.tMs }, { it.seq }))) {
                val key = r.who to r.session
                if (r is SportRec.Move) { moved[key] = r; continue }
                val s = all.getOrPut(key) { Open(r.who, Session(r.session, Mode.PLAY)) }.s
                s.endMs = max(s.endMs, r.tMs)
                when (r) {
                    is SportRec.Begin -> s.mode = r.mode
                    is SportRec.Jumps -> s.jumpsMm = s.jumpsMm + r.mm
                    is SportRec.Did -> s.sets += r.set
                    is SportRec.End -> { s.effort = r.effort; s.activeMs = r.activeMs }
                    is SportRec.Pick -> s.picks += r.level
                    is SportRec.Move -> Unit
                }
            }
            return all.entries.groupBy { (k, o) -> moved[k]?.to ?: o.who }.filterKeys { it != Who.GUEST }
                .mapValues { (_, l) -> SportState(l.map { it.value.s }.sortedBy { it.id }) }
        }
    }
}
