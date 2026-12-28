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
 *   a retest move them; an answer right after "Uite cum" ([Attempt.AGAIN]) and a word problem the wall
 *   partly solved ([Attempt.GUIDED]) never do. Reading and word problems are rated on accuracy only
 *   ([Skill.timed]).
 * - Mastery (plan §6): [MASTER_N] first tries over [MASTER_DAYS] days with the last [MASTER_N] at
 *   [MASTER_ACC] or better; or a test-out, [TEST_OUT] − 1 of the first [TEST_OUT] right (the child
 *   already knows it). A skill may ask for fewer ([Skill.masterN]: word problems, 7 of the last 8). Drumul
 *   also needs precision: the median error of the recent jumps at most [LineSpec.PRECISE_SHARE] (a jump
 *   within [LineSpec.NEAR_SHARE] is right, not yet precise). Once mastered a skill stays mastered; it
 *   comes back as review.
 * - Reading ([Skill.fluentGates]): mastered only once fluent too, a word read right in 13 s is still being decoded.
 * - Word problems: a whole problem missed alone sets [Skill.missedWhole]; [Fading] then brings a worked example back.
 * - Fluency (facts with [MathSkill.fluentMs]): known is not yet fast. A mastered fact skill that isn't
 *   [Skill.fluent] keeps coming back in every Alege round ([Composer]) until it is; it never holds the
 *   track back. A Kinect answer includes walking to the card: [KINECT_MOVE_MS] comes off its time.
 * - Per day: [Skill.firstOn] counts a day's first tries, so the Composer can move on after enough.
 */
class Progress(
    private val zone: ZoneId = ZoneId.systemDefault(),
    /** The starting β of an item key (the generator's estimate). */
    private val prior: (String) -> Double = Skills::prior,
    /** The number line of a Drumul item key; null for anything else. */
    private val lineOf: (String) -> LineSpec? = ::mathLine,
    /** A child's grade (the table's speeds follow age: [TablePace]). */
    private val gradeOf: (String) -> Int = { 3 },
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
        /** Drumul: the error of the last [MASTER_N] first tries, as a share of the line. */
        internal val errors = ArrayDeque<Double>()
        /** Drumul: how much of the line this child sees now ([LineSpec.Support]), and the precise jumps in a row at it. */
        var support = LineSpec.Support.NUMBERED
            internal set
        internal var supportRun = 0
        /** Facts: the times of the last [FLUENT_N] right first tries, ms (Kinect walking taken off). */
        internal val times = ArrayDeque<Long>()
        private val perDay = HashMap<Long, Int>()
        internal val def: io.github.bogdanr.polyorama.core.learn.Skill? = Skills.of(id)
        /** The speed goal (the skill's `fluentMs`); 0 = none. */
        val fluentMs: Long = def?.fluentMs ?: 0L
        val masterN: Int = def?.masterN ?: MASTER_N
        val masterAcc: Double = def?.masterAcc ?: MASTER_ACC
        val testOut: Int = def?.testOut ?: TEST_OUT
        /** Mastery waits for [fluent] too (reading). */
        val fluentGates: Boolean = def?.fluentGates == true
        /** Word problems: the last whole problem done alone was missed (a worked example comes back, [Fading]). */
        var missedWhole = false
            internal set
        /** Word problems: partly-solved problems right in a row since that miss. */
        var guidedRun = 0
            internal set
        /** Rated on speed and accuracy (maths); false = on accuracy alone. */
        val timed: Boolean = def?.timed == true

        val mastered get() = masteredMs > 0

        /** Fast enough to count as automatic (always, for a skill without a speed goal). */
        val fluent get() = fluentMs <= 0 || (times.size >= FLUENT_N && median(times.map { it.toDouble() }) <= fluentMs)

        /** The median of the recent right first tries' times, ms; null before any. */
        fun medianMs(): Long? = if (times.isEmpty()) null else median(times.map { it.toDouble() }).toLong()

        /** Drumul: the median error of the recent jumps (share of the line); null for other skills. */
        fun medianError(): Double? = if (errors.isEmpty()) null else median(errors.toList())

        /** First tries on local day [day]. */
        fun firstOn(day: Long): Int = perDay[day] ?: 0

        internal fun countDay(day: Long) { perDay[day] = firstOn(day) + 1 }

        fun recentAccuracy(): Double = if (recent.isEmpty()) Double.NaN else recent.count { it }.toDouble() / recent.size
    }

    class Day {
        var activeMs = 0L
            internal set
        /** The part of [activeMs] spent in Tastez. */
        var typingMs = 0L
            internal set
        /** Lessons alone: what their daily limit counts (owner 2026-12-24: 33 minutes of typing had closed the lessons after 9). */
        val lessonMs get() = activeMs - typingMs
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

    /**
     * One multiplication fact for one child, both orders as one ([Tables]). Quick: last answered right within the
     * child's goal. Automatic: right in a row and within the goal on two different days. A miss starts it over.
     */
    class Fact {
        /** Right counted answers in a row (first tries and retests). */
        var streak = 0
            internal set
        /** Local day → the best time of a right answer that day, since the last miss (Kinect walking taken off). */
        val bestByDay = TreeMap<Long, Long>()
        /** The last counted answer's time; -1 when it was wrong. */
        var lastMs = -1L
            internal set
        var seenMs = 0L
            internal set
        fun quick(goalMs: Long) = lastMs in 0..goalMs
        fun automatic(goalMs: Long) = streak >= 2 && bestByDay.values.count { it <= goalMs } >= 2
    }

    class Kid(val id: String) {
        val skills = LinkedHashMap<String, Skill>()
        /** Multiplication facts ("7x8", smaller first) → where the child stands ([Tables]). */
        val facts = HashMap<String, Fact>()
        /** The last counted table answers: right and quick or not ([Tables.probing]). */
        val tableRecent = ArrayDeque<Boolean>()
        /** The hands ([TablePace.motorMs]): the last right first tries on maths card questions, ms, per input. */
        val motor = HashMap<Input, ArrayDeque<Long>>()
        /** The head's pace for the table's voice ([TablePace.paceMs]), ms per unit of difficulty; NaN = not yet. */
        var pace = Double.NaN
            internal set
        /** Local epoch day → that day. */
        val days = TreeMap<Long, Day>()
        var lastFormat: Format? = null
            internal set
        var lastRoundMs = 0L
            internal set
        /** When each track's last round ended (wall clock): "Continuăm" goes to the one played least recently. */
        val trackMs = HashMap<Track, Long>()
        /**
         * Track → the local day its last round went badly (under half the points): it waits behind the others that
         * day, so a failed round is followed by a win elsewhere (both of a child's sessions
         * ended right after a failed word-problem round, and he opened word problems twice only to leave).
         */
        val poorDay = HashMap<Track, Long>()
        /** Track → the local day of its last round. */
        val trackDay = HashMap<Track, Long>()
        /** Quiet UX signals (plan §1.5): kind → count and sum of values. */
        val signals = HashMap<String, LongArray>()
        /** Tastez (plan typing-v1): keys, games, the best races. */
        val typing = io.github.bogdanr.polyorama.core.learn.typing.TypingState()

        /** The exam's topics ([io.github.bogdanr.polyorama.core.learn.exam.ExamTopic]). */
        val exam = HashMap<io.github.bogdanr.polyorama.core.learn.exam.ExamSkill, io.github.bogdanr.polyorama.core.learn.exam.ExamTopic>()

        /** The writers whose open session is Tastez. */
        internal val typingOn = HashSet<String>()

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
        apply(writer, r)
        return Added.OK
    }

    private fun apply(writer: String, r: Rec) {
        val kid = kid(r.child)
        when (r) {
            is Rec.Ans -> answer(kid, r.a)
            is Rec.Start -> {
                kid.day(dayOf(r.tMs)).sessions++
                if (r.typing) kid.typingOn += writer else kid.typingOn -= writer
            }
            is Rec.End -> kid.day(dayOf(r.tMs)).let {
                val ms = r.activeMs.coerceIn(0, 6 * 3_600_000L)
                it.activeMs += ms
                if (kid.typingOn.remove(writer)) it.typingMs += ms
            }
            is Rec.RoundEnd -> {
                // Sessions logged before [Rec.Start.TYPING]: known by their rounds.
                if (r.skill == Rec.Start.TYPING) kid.typingOn += writer
                // A round left before its end keeps its points but is not a round done.
                kid.day(dayOf(r.tMs)).apply { if (r.done) rounds++; points += r.points }
                Skills.of(r.skill)?.let {
                    kid.lastFormat = it.format
                    kid.trackMs[it.track] = max(kid.trackMs[it.track] ?: Long.MIN_VALUE, r.tMs)
                    kid.trackDay[it.track] = max(kid.trackDay[it.track] ?: Long.MIN_VALUE, dayOf(r.tMs))
                    if (r.done && r.steps > 0) {
                        if (r.points * 2 < r.steps) kid.poorDay[it.track] = dayOf(r.tMs) else kid.poorDay.remove(it.track)
                    }
                }
                kid.lastRoundMs = max(kid.lastRoundMs, r.tMs)
            }
            is Rec.Height -> Unit
            is Rec.Signal -> kid.signals.getOrPut(r.kind) { LongArray(2) }.let { it[0]++; it[1] += r.value }
            is Rec.Typed -> { kid.typingOn += writer; kid.typing.apply(r.t, dayOf(r.tMs)) }
        }
    }

    private fun answer(kid: Kid, a: Answer) {
        val s = kid.skills.getOrPut(a.skill) { Skill(a.skill) }
        if (Tables.isFact(a.skill)) Tables.family(a.item)?.let { f ->
            val st = kid.facts.getOrPut(Tables.factKey(f)) { Fact() }
            st.seenMs = max(st.seenMs, a.tMs)
            if (a.attempt == Attempt.FIRST || a.attempt == Attempt.RETEST || a.attempt == Attempt.PROMPTED) {
                val rt = (a.rtMs - if (a.input == Input.KINECT) KINECT_MOVE_MS else 0L).coerceAtLeast(0L)
                // The times as they were when the question was asked, before this answer moves them.
                val grade = gradeOf(kid.id)
                val quick = TablePace.quickMs(kid, f, grade)
                val prompted = a.attempt == Attempt.PROMPTED
                TablePace.step(kid, grade, a.ok, prompted, a.rtMs, TablePace.waitMs(kid, f, a.input, grade))
                kid.tableRecent.addLast(a.ok && !prompted && rt <= quick)
                while (kid.tableRecent.size > Tables.PROBE_N) kid.tableRecent.removeFirst()
                if (a.ok && a.attempt != Attempt.PROMPTED) {
                    st.streak++
                    st.lastMs = rt
                    val d = dayOf(a.tMs)
                    st.bestByDay[d] = minOf(st.bestByDay[d] ?: Long.MAX_VALUE, rt)
                } else { st.streak = 0; st.bestByDay.clear(); st.lastMs = -1 }
            }
        }
        // The hands: any maths question on cards, right at the first try (the web counts as no hands).
        val def = s.def
        if (a.ok && a.attempt == Attempt.FIRST && a.input != Input.WEB && def != null && def.format == Format.PICK &&
            (def is MathSkill || def is TableSkill)) {
            val q = kid.motor.getOrPut(a.input) { ArrayDeque() }
            q.addLast(a.rtMs)
            while (q.size > TablePace.MOTOR_N) q.removeFirst()
        }
        s.lastMs = max(s.lastMs, a.tMs)
        s.seenMs[a.item] = a.tMs
        if (a.attempt == Attempt.FIRST || a.attempt == Attempt.RETEST) {
            val item = items.getOrPut(a.item) { Elo.Rating(prior(a.item)) }
            Elo.update(s.theta, item, a.ok, a.rtMs, a.deadlineMs, accuracyOnly = !s.timed)
        }
        if (a.attempt != Attempt.AGAIN) {
            // A guided word problem missed is owed too: it comes back first next time.
            s.owed.remove(a.item)
            if (!a.ok || a.attempt == Attempt.PROMPTED) {
                s.owed.add(a.item)
                while (s.owed.size > OWED_MAX) s.owed.remove(s.owed.first())
            }
        }
        if (a.attempt == Attempt.GUIDED) s.guidedRun = if (a.ok) s.guidedRun + 1 else 0
        if (a.attempt == Attempt.RETEST) (s.def as? io.github.bogdanr.polyorama.core.learn.exam.ExamSkill)?.let { kid.exam[it]?.settle(a.item, a.ok) }
        if (a.attempt != Attempt.FIRST) return
        if (s.def is ProblemSkill) { s.missedWhole = !a.ok; s.guidedRun = 0 }
        s.firstTotal++
        if (a.ok) s.firstRight++
        s.recent.addLast(a.ok)
        while (s.recent.size > s.masterN) s.recent.removeFirst()
        lineOf(a.item)?.let { line ->
            val e = a.given.toIntOrNull()?.let(line::error) ?: 1.0
            s.errors.addLast(e)
            while (s.errors.size > s.masterN) s.errors.removeFirst()
            s.support.after(e, s.supportRun).let { (sup, run) -> s.support = sup; s.supportRun = run }
        }
        if (a.ok && s.fluentMs > 0) {
            s.times.addLast((a.rtMs - if (a.input == Input.KINECT) KINECT_MOVE_MS else 0L).coerceAtLeast(0L))
            while (s.times.size > FLUENT_N) s.times.removeFirst()
        }
        val d = dayOf(a.tMs)
        s.days += d
        s.countDay(d)
        kid.day(d).apply { firstTotal++; if (a.ok) firstRight++ }
        // An exam topic is known only while it is remembered.
        (s.def as? io.github.bogdanr.polyorama.core.learn.exam.ExamSkill)?.let { topic ->
            val t = kid.exam.getOrPut(topic) { io.github.bogdanr.polyorama.core.learn.exam.ExamTopic() }
            t.first(a.item, a.ok, d)
            s.masteredMs = if (!t.known) 0L else if (s.masteredMs > 0) s.masteredMs else a.tMs
            return
        }
        // A table stage: known when every one of its facts is automatic (owner: "he knows it when he is quick").
        val table = s.def as? TableSkill
        if (table != null) {
            if (!s.mastered && Tables.passed(kid, table, gradeOf(kid.id))) s.masteredMs = a.tMs
            return
        }
        if (!s.mastered) {
            val testOut = s.firstTotal == s.testOut && s.firstRight >= s.testOut - 1
            val steady = s.firstTotal >= s.masterN && s.days.size >= MASTER_DAYS && s.recentAccuracy() >= s.masterAcc
            // Drumul: precise, and on the bare line (a line with its marks drawn is not yet known).
            val precise = (s.medianError() ?: 0.0) <= LineSpec.PRECISE_SHARE && (s.errors.isEmpty() || s.support == LineSpec.Support.BARE)
            val quick = !s.fluentGates || s.fluent
            if ((testOut || steady) && precise && quick) s.masteredMs = a.tMs
        }
    }

    companion object {
        const val MASTER_N = 20
        const val MASTER_DAYS = 2
        const val MASTER_ACC = 0.9
        const val TEST_OUT = 12
        const val OWED_MAX = 20
        const val FLUENT_N = 10
        /** Walking to a card and touching it, measured on p4 (2026-11-03): ≈ 1.6 s more than the remote. */
        const val KINECT_MOVE_MS = 2000L

        /** Replay order: time, then writer, then the writer's sequence. */
        val ORDER: Comparator<Pair<String, Rec>> = compareBy({ it.second.tMs }, { it.first }, { it.second.seq })

        /** A fresh state from every (writer, record) known, in any order. */
        fun rebuild(lines: Collection<Pair<String, Rec>>, zone: ZoneId = ZoneId.systemDefault(), gradeOf: (String) -> Int = { 3 }): Progress {
            val p = Progress(zone, gradeOf = gradeOf)
            lines.sortedWith(ORDER).forEach { (w, r) -> p.add(w, r) }
            return p
        }

        /** The generator's β of a maths item key; 0 for anything else. */
        fun mathPrior(key: String): Double = MathFacts.byKey(key, Rng(0))?.beta ?: 0.0

        /** The number line of a Drumul item key ("line20:7"), null for anything else. */
        fun mathLine(key: String): LineSpec? =
            if (key.startsWith("line")) MathFacts.byKey(key, Rng(0))?.line else null

        internal fun median(xs: List<Double>): Double {
            val s = xs.sorted()
            val n = s.size
            return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2
        }
    }
}
