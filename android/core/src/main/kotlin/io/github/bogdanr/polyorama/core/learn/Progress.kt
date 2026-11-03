package io.github.bogdanr.polyorama.core.learn

import io.github.bogdanr.polyorama.core.photos.Rng
import java.time.Instant
import java.time.ZoneId
import java.util.BitSet
import java.util.TreeMap
import java.util.TreeSet
import kotlin.math.max

/**
 * Everything the log says, rebuilt by replaying it (plan §6): per child, per skill and per day. The
 * sky, the Composer and the parent pages read it; it is only ever a cache of the log.
 *
 * - Deterministic: records apply in (time, writer, sequence) order ([ORDER]) and a (writer, sequence)
 *   seen twice applies once, so the same lines give the same state whatever order they came in.
 * - [add] applies a newer record in place; one older than the last applied answers [Added.OLDER] and
 *   the caller rebuilds from the files ([rebuild]).
 * - Ratings: θ per child and skill, β per item shared by all children (Math Garden). A first try and
 *   a retest move them; an answer right after "Uite cum" ([Attempt.AGAIN]) never does.
 * - Mastery (plan §6): [MASTER_N] first tries over [MASTER_DAYS] days with the last [MASTER_N] at
 *   [MASTER_ACC] or better; or a test-out, [TEST_OUT] − 1 of the first [TEST_OUT] right (the child
 *   already knows it). Once mastered a skill stays mastered; it comes back as review.
 */
class Progress(
    private val zone: ZoneId = ZoneId.systemDefault(),
    /** The starting β of an item key (the generator's estimate). */
    private val prior: (String) -> Double = ::mathPrior,
) {
    enum class Added { OK, DUP, OLDER }

    class Skill(val id: String) {
        val theta = Elo.Rating(Elo.TARGET_DELTA)
        var firstTotal = 0
            internal set
        var firstRight = 0
            internal set
        /** The last [MASTER_N] first tries, oldest first. */
        internal val recent = ArrayDeque<Boolean>()
        /** Local days with first tries. */
        val days = TreeSet<Long>()
        var lastMs = 0L
            internal set
        /** When it was mastered; 0 = not yet. */
        var masteredMs = 0L
            internal set
        /** Items missed and not answered right since (a first try or a retest): they come first next time. */
        val owed = LinkedHashSet<String>()
        /** Item key → when it was last asked. */
        val seenMs = HashMap<String, Long>()

        val mastered get() = masteredMs > 0

        fun recentAccuracy(): Double = if (recent.isEmpty()) Double.NaN else recent.count { it }.toDouble() / recent.size
    }

    class Day {
        var activeMs = 0L
            internal set
        var sessions = 0
            internal set
        var rounds = 0
            internal set
        var points = 0
            internal set
        var firstTotal = 0
            internal set
        var firstRight = 0
            internal set
    }

    class Kid(val id: String) {
        val skills = LinkedHashMap<String, Skill>()
        /** Local epoch day → that day. */
        val days = TreeMap<Long, Day>()
        var lastFormat: Format? = null
            internal set
        var lastRoundMs = 0L
            internal set
        /** Quiet UX signals (plan §1.5): kind → count and sum of values. */
        val signals = HashMap<String, LongArray>()

        fun skill(id: String) = skills[id]
        internal fun day(d: Long) = days.getOrPut(d) { Day() }
    }

    val kids = HashMap<String, Kid>()
    /** Item key → β. */
    val items = HashMap<String, Elo.Rating>()

    private val applied = HashMap<String, BitSet>()
    private var lastT = Long.MIN_VALUE
    private var lastW = ""
    private var lastS = Long.MIN_VALUE

    fun kid(id: String) = kids.getOrPut(id) { Kid(id) }

    fun dayOf(tMs: Long): Long = Instant.ofEpochMilli(tMs).atZone(zone).toLocalDate().toEpochDay()

    /** β of [key] now (its prior until someone answers it). */
    fun beta(key: String, fallback: Double): Double = items[key]?.value ?: fallback

    fun add(writer: String, r: Rec): Added {
        val bits = applied.getOrPut(writer) { BitSet() }
        val idx = r.seq.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        if (bits[idx]) return Added.DUP
        val c = compareValuesBy(Triple(r.tMs, writer, r.seq), Triple(lastT, lastW, lastS), { it.first }, { it.second }, { it.third })
        if (c < 0) return Added.OLDER
        bits.set(idx)
        lastT = r.tMs; lastW = writer; lastS = r.seq
        apply(r)
        return Added.OK
    }

    private fun apply(r: Rec) {
        val kid = kid(r.child)
        when (r) {
            is Rec.Ans -> answer(kid, r.a)
            is Rec.Start -> kid.day(dayOf(r.tMs)).sessions++
            is Rec.End -> kid.day(dayOf(r.tMs)).activeMs += r.activeMs.coerceIn(0, 6 * 3_600_000L)
            is Rec.RoundEnd -> {
                // A round left before its end keeps its points but is not a round done.
                kid.day(dayOf(r.tMs)).apply { if (r.done) rounds++; points += r.points }
                MathSkill.of(r.skill)?.let { kid.lastFormat = it.format }
                kid.lastRoundMs = max(kid.lastRoundMs, r.tMs)
            }
            is Rec.Height -> Unit
            is Rec.Signal -> kid.signals.getOrPut(r.kind) { LongArray(2) }.let { it[0]++; it[1] += r.value }
        }
    }

    private fun answer(kid: Kid, a: Answer) {
        val s = kid.skills.getOrPut(a.skill) { Skill(a.skill) }
        s.lastMs = max(s.lastMs, a.tMs)
        s.seenMs[a.item] = a.tMs
        if (a.attempt != Attempt.AGAIN) {
            val item = items.getOrPut(a.item) { Elo.Rating(prior(a.item)) }
            Elo.update(s.theta, item, a.ok, a.rtMs, a.deadlineMs, accuracyOnly = MathSkill.of(a.skill) == null)
            s.owed.remove(a.item)
            if (!a.ok) {
                s.owed.add(a.item)
                while (s.owed.size > OWED_MAX) s.owed.remove(s.owed.first())
            }
        }
        if (a.attempt != Attempt.FIRST) return
        s.firstTotal++
        if (a.ok) s.firstRight++
        s.recent.addLast(a.ok)
        while (s.recent.size > MASTER_N) s.recent.removeFirst()
        val d = dayOf(a.tMs)
        s.days += d
        kid.day(d).apply { firstTotal++; if (a.ok) firstRight++ }
        if (!s.mastered) {
            val testOut = s.firstTotal == TEST_OUT && s.firstRight >= TEST_OUT - 1
            val steady = s.firstTotal >= MASTER_N && s.days.size >= MASTER_DAYS && s.recentAccuracy() >= MASTER_ACC
            if (testOut || steady) s.masteredMs = a.tMs
        }
    }

    companion object {
        const val MASTER_N = 20
        const val MASTER_DAYS = 2
        const val MASTER_ACC = 0.9
        const val TEST_OUT = 12
        const val OWED_MAX = 20

        /** Replay order: time, then writer, then the writer's sequence. */
        val ORDER: Comparator<Pair<String, Rec>> = compareBy({ it.second.tMs }, { it.first }, { it.second.seq })

        /** A fresh state from every (writer, record) known, in any order. */
        fun rebuild(lines: Collection<Pair<String, Rec>>, zone: ZoneId = ZoneId.systemDefault()): Progress {
            val p = Progress(zone)
            lines.sortedWith(ORDER).forEach { (w, r) -> p.add(w, r) }
            return p
        }

        /** The generator's β of a maths item key; 0 for anything else. */
        fun mathPrior(key: String): Double = MathFacts.byKey(key, Rng(0))?.beta ?: 0.0
    }
}
