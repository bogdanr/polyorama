package io.github.bogdanr.polyorama.core.sport

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** One thing to do. */
sealed class Step {
    /** Jumps: how recovered he is (an adult's first three), or a round of play. */
    data class Jumps(val n: Int, val test: Boolean) : Step()

    /**
     * A set of [ex] with [kg] added. [goal]: the repetitions asked for (0 = as many as he can); [max]: go on as far as
     * it goes, and [range] is what today should give. [side] 0/1 for one-legged work: the second leg does what the
     * first did. [index] -1: a warm-up with a lighter weight.
     */
    data class Work(val ex: Exercise, val kg: Float, val index: Int, val side: Int, val goal: Int, val max: Boolean, val range: IntRange? = null) : Step() {
        val level: Level get() = Level(ex, kg)
    }
}

/** Today's session. */
class Plan(val mode: Mode, val why: Why, val steps: List<Step>, val awayDays: Int) {
    enum class Why {
        /** The first sessions / more than four weeks away. */
        FIRST, LONG_AWAY,
        RESTED, WEEK_AWAY, AWAY,
        /** The last session was too recent / today's jumps are lower than usual. */
        TOO_SOON, TIRED,
        PLAY,
    }

    /** The exercise that goes to the max today; null = none. */
    val toMax: Exercise? get() = steps.firstNotNullOfOrNull { st -> (st as? Step.Work)?.takeIf { it.max }?.ex }

    /** The same session begun with [g] (he picked that exercise on the wall): all its sets first, the others after, in their order. */
    fun from(g: Group?): Plan {
        val (his, others) = steps.partition { it is Step.Work && it.ex.group == g }
        if (g == null || his.isEmpty()) return this
        val (jumps, rest) = others.partition { it is Step.Jumps }
        return Plan(mode, why, jumps + his + rest, awayDays)
    }

    /** A child's session begun with [e]: the turns before it are left out. */
    fun playFrom(e: Exercise): Plan {
        val at = steps.indexOfFirst { if (it is Step.Work) it.ex == e else e == Exercise.JUMP }
        return if (at <= 0) this else Plan(mode, why, steps.drop(at), awayDays)
    }

    /** About how long it takes, minutes. */
    val minutes: Int get() {
        var s = 0
        for (st in steps) s += when (st) {
            is Step.Jumps -> 40
            is Step.Work -> (if (st.goal > 0) st.goal else 12) * 4 + 10 + if (st.ex.oneSided && st.side == 0) Programme.SWITCH_S else Programme.REST_S
        }
        return (s / 60f).roundToInt().coerceAtLeast(1)
    }
}

/**
 * The muscle-growth programme (plan sport-v1; owner 2026-12-22: growth, not upkeep, fitted to his own abilities).
 *
 * What rests on studies: more weekly sets per muscle grow more, up to about ten and beyond (Schoenfeld 2017); sets must
 * come close to failure (Robinson 2024), one or two short of it is as good (Refalo 2024), and very light ones do much
 * less (Lasevicius 2018), so past [TOP] the weight changes, not the count; after sets to failure the jump needs up to three days to come back
 * (Morán-Navarro 2017), after sets that stop short a few hours.
 *
 * One at a time (owner 2026-12-23: "if I do every exercise as many as I can, I don't leave my bed for a week"): in a
 * session a single exercise has a set to the max, the one that waited longest, so each gets there about every two weeks;
 * the others stop two or three short, which grows as much (Refalo 2024) and hurts less two days later (Refalo 2023).
 * A muscle group new to this, or back after four weeks, first has [EASY] easy sessions: even light lowering work days
 * before makes the hard one hurt less (Lavender & Nosaka 2008, Chen 2012: for one to two weeks). After two weeks away
 * the first session has no set to the max either.
 *
 * A session: two pairs of exercises, one after the other within a pair, so a muscle rests while the other works and
 * the weights are changed once. Legs one day, the back of the thighs the next; push-ups and rows every time;
 * shoulders one day, biceps the next. Without weights only what the body alone can do is left.
 *
 * What is only our starting point, until the person's own log says otherwise: the exact day limits, [EASY], [WORK_SHARE],
 * [TIRED], the first weights [FIRST_KG], and the shares in [SportState].
 */
object Programme {
    /** Two days, with a few hours of slack for training a little earlier in the evening. */
    const val RECOVER_DAYS = 1.8f
    const val WEEK_AWAY_DAYS = 6f
    const val AWAY_DAYS = 14f
    const val BACK_DAYS = 28f
    /** The easy sessions of a muscle group before one to the max; their sets, and what share of the max is asked for if that is known. */
    const val EASY = 2
    const val EASY_SETS = 2
    const val EASY_SHARE = 0.6f
    /** Every so many times the set to the max comes first, fresh, to learn what the others take away from it. */
    const val FRESH_EVERY = 3
    /** Sessions in a block of six weeks. */
    const val BLOCK = 18
    /** The last set expected to give this many: a heavier weight comes, one that leaves about [AIM]; without weights, from [REPS_MAX] on a harder kind. */
    const val TOP = 15
    const val AIM = 10
    const val REPS_MAX = 20
    /** Fewer than this: a lighter one. */
    const val REPS_MIN = 5
    /** A weight never goes up by more than this at once, nor starts at more than twice [FIRST_KG]. */
    const val RAISE = 1.5f
    /** A set to the max stops here whatever happens: the exercise is too light to say more. */
    const val STOP_AT = 30
    /** The sets before the last one: this share of what the last one should give (two or three left at the end). */
    const val WORK_SHARE = 0.88f
    const val LIGHT_SHARE = 0.75f
    /** Before a set to the max with weights: this share of them at most, so many times. */
    const val WARM_SHARE = 0.65f
    const val WARM_REPS = 6
    /** Today's jumps this much under the usual: not recovered. */
    const val TIRED = 0.93f
    /** Rest between sets (the other half of the body works in between, so a muscle rests over two minutes), and between legs. */
    const val REST_S = 60
    /** ... and before another weight, which must be fetched or set, or between sets of the same exercise one after the other. */
    const val SETUP_S = 90
    const val SWITCH_S = 12
    /** Sets of each exercise in weeks 1..6 of a block: six a week per muscle, then nine, then twelve. */
    private val SETS = intArrayOf(2, 3, 3, 3, 4, 4)

    /** Light enough for almost anybody: the first set says the rest. All the kilograms together. */
    private val FIRST_KG = mapOf(
        Exercise.GOBLET to 8f, Exercise.RDL to 16f, Exercise.RDL_BAR to 25f, Exercise.ROW to 12f, Exercise.ROW_BAR to 20f,
        Exercise.PRESS to 8f, Exercise.CURL to 8f, Exercise.CURL_BAR to 10f)

    /** Repetitions in the very first sets, when nothing is known: most people can do them and have as many left. */
    private fun firstReps(ex: Exercise) = if (ex.group == Group.PUSH) 5 else 8

    /** What a new person starts with in each group, first what they have the weights for. */
    private val FIRST = mapOf(
        Group.LEGS to listOf(Exercise.SQUAT), Group.HINGE to listOf(Exercise.RDL_BAR, Exercise.RDL), Group.PUSH to listOf(Exercise.PUSH),
        Group.PULL to listOf(Exercise.ROW_BAR, Exercise.ROW, Exercise.BAND_APART), Group.PRESS to listOf(Exercise.PRESS),
        Group.CURL to listOf(Exercise.CURL, Exercise.CURL_BAR))

    /** Today's groups, in the pairs they are done in. */
    fun groups(s: SportState, gear: Gear): List<List<Group>> {
        val odd = s.trained.count { it.mode != Mode.PLAY } % 2 == 1
        fun has(g: Group) = gear.ladder(g).isNotEmpty()
        fun either(a: Group, b: Group) = listOf(a, b).let { if (odd) it.reversed() else it }.firstOrNull(::has)
        return listOf(listOfNotNull(either(Group.LEGS, Group.HINGE), Group.PUSH), listOfNotNull(Group.PULL.takeIf(::has), either(Group.PRESS, Group.CURL)))
            .filter { it.isNotEmpty() }
    }

    /** The regular sessions since the block began (a new one after [BLOCK] or a long break). */
    private fun inBlock(s: SportState): Int {
        var k = 0; var prev: Session? = null
        for (x in s.trained) {
            if (x.mode == Mode.PLAY) continue
            if (prev != null && SportState.days(prev.endMs, x.id) > BACK_DAYS) k = 0
            k = if (k == BLOCK) 1 else k + 1
            prev = x
        }
        return k % BLOCK
    }

    /** Which kind of session [nowMs] calls for; [jumpMm] = today's test jumps' mean (0 = not jumped yet). */
    fun mode(s: SportState, nowMs: Long, jumpMm: Int = 0): Pair<Mode, Plan.Why> {
        val mine = s.trained.filter { it.mode != Mode.PLAY }
        val last = mine.lastOrNull() ?: return Mode.START to Plan.Why.FIRST
        val away = SportState.days(last.endMs, nowMs)
        if (away > BACK_DAYS) return Mode.START to Plan.Why.LONG_AWAY
        // The first easy sessions may still be felt too.
        if (away < RECOVER_DAYS && (last.toTheMax || last.mode == Mode.START || away < RECOVER_DAYS / 2)) return Mode.LIGHT to Plan.Why.TOO_SOON
        val usual = s.usualJumpMm
        if (jumpMm > 0 && usual > 0 && jumpMm < TIRED * usual && usual - jumpMm > JUMP_NOISE_MM) return Mode.LIGHT to Plan.Why.TIRED
        if (away >= AWAY_DAYS) return Mode.BACK to Plan.Why.AWAY
        if (Group.entries.none { s.used(it, nowMs) >= EASY }) return Mode.START to Plan.Why.FIRST
        if (away >= WEEK_AWAY_DAYS) return Mode.SAME to Plan.Why.WEEK_AWAY
        return Mode.BEAT to Plan.Why.RESTED
    }

    /** The one group of today's that goes to the max: used to the work, and the longest since its last time; null = none today. */
    private fun turn(s: SportState, today: List<Group>, mode: Mode, nowMs: Long): Group? =
        if (mode != Mode.BEAT && mode != Mode.SAME) null else today.filter { s.used(it, nowMs) >= EASY }.minByOrNull { s.lastMaxMs(it) }

    /**
     * The exercise and weight for [g] today: where he is, up when it became too light, down when it is too heavy.
     * What he chose himself last time stays until he has done it.
     */
    fun level(s: SportState, g: Group, gear: Gear): Level {
        val ladder = gear.ladder(g)
        val at = s.rung[g]?.takeIf { it.ex in ladder }?.let { Level(it.ex, near(gear.kgs(it.ex), it.kg)) } ?: return begin(s, g, gear)
        val (r, _) = s.expected(at, false) ?: return at
        return when {
            r >= (if (at.kg > 0) TOP else REPS_MAX) -> up(s, at, r, gear) ?: at
            r < REPS_MIN -> lighter(at, gear) ?: at
            else -> at
        }
    }

    private fun near(kgs: List<Float>, kg: Float) = kgs.minBy { abs(it - kg) }

    private fun begin(s: SportState, g: Group, gear: Gear): Level {
        val ex = FIRST.getValue(g).firstOrNull { gear.kgs(it).isNotEmpty() } ?: gear.ladder(g).first()
        return Level(ex, first(s, ex, gear))
    }

    /** The first weight for an exercise never done: from what he can do in its group if that is known, never much. */
    private fun first(s: SportState, ex: Exercise, gear: Gear): Float {
        val kgs = gear.kgs(ex)
        if (kgs.first() == 0f && kgs.size == 1) return 0f
        val start = FIRST_KG[ex] ?: 0f
        val known = kgs.filter { kg -> kg <= 2 * start && (guess(s, Level(ex, kg)) ?: 0f) >= AIM }.maxOrNull()
        return known ?: kgs.filter { it <= start * 1.1f }.maxOrNull() ?: kgs.first()
    }

    /** The next weight after [at], where he does [reps]: as heavy as still leaves [AIM], at most [RAISE] times what he has; or the next exercise. */
    private fun up(s: SportState, at: Level, reps: Float, gear: Gear): Level? {
        val more = heavierOnes(at, gear)
        if (more.isEmpty()) return harder(s, at, gear)
        val one = at.moved(SportState.MASS) * (1 + reps / 30f)
        fun leaves(kg: Float) = 30f * (one / Level(at.ex, kg).moved(SportState.MASS) - 1)
        // The next one may be a big step (a vest of ten kilos): once he does many, it is time all the same.
        return more.lastOrNull { leaves(it.kg) >= AIM && (at.kg == 0f || it.kg <= at.kg * RAISE) } ?: more.first().takeIf { leaves(it.kg) >= REPS_MIN + 1 }
    }

    /** What is heavier than [at] for the same movement, light to heavy: its own weights, and after the last of them its twin's (a barbell of one weight, then the dumbbells). */
    private fun heavierOnes(at: Level, gear: Gear): List<Level> {
        fun of(e: Exercise) = gear.kgs(e).filter { it > at.kg + 0.01f }.map { Level(e, it) }
        return of(at.ex).ifEmpty { Exercise.ladder(at.ex.group).filter(at.ex::twin).flatMap(::of).sortedBy { it.kg } }
    }

    /** What ▲ gives on the wall: the next weight, or the next exercise of the group. */
    fun heavier(at: Level, gear: Gear): Level? = heavierOnes(at, gear).firstOrNull() ?: harder(null, at, gear)

    /** What ▼ gives: the weight before, or the exercise before. */
    fun lighter(at: Level, gear: Gear): Level? = gear.kgs(at.ex).lastOrNull { it < at.kg - 0.01f }?.let { Level(at.ex, it) }
        ?: gear.ladder(at.ex.group).let { l -> l.getOrNull(l.indexOf(at.ex) - 1) }?.let { e -> Level(e, gear.kgs(e).filter { Level(e, it).moved(SportState.MASS) < at.moved(SportState.MASS) }.maxOrNull() ?: gear.kgs(e).first()) }

    /** [at] became too light and there is nothing heavier for it in the house: for a vest, time to put more in it. */
    fun outgrown(s: SportState, at: Level, gear: Gear): Boolean {
        val (r, _) = s.expected(at, false) ?: return false
        return r >= (if (at.kg > 0) TOP else REPS_MAX) && up(s, at, r, gear) == null
    }

    private fun harder(s: SportState?, at: Level, gear: Gear): Level? {
        val l = gear.ladder(at.ex.group)
        val e = l.drop(l.indexOf(at.ex) + 1).firstOrNull { !it.twin(at.ex) } ?: return null
        val kgs = gear.kgs(e)
        if (s != null) return Level(e, first(s, e, gear))
        return Level(e, kgs.firstOrNull { Level(e, it).moved(SportState.MASS) > at.moved(SportState.MASS) } ?: kgs.last())
    }

    /**
     * What the set to the max may give on an exercise never done, from the one he knows best in its group: the same
     * strength against another load (Epley's line, a thirtieth a repetition). A rough start, hence the wide range.
     */
    fun guess(s: SportState, lv: Level): Float? {
        val known = Exercise.ladder(lv.ex.group).filter { (s.caps[it]?.n ?: 0) > 0 }.minByOrNull { abs(it.ordinal - lv.ex.ordinal) } ?: return null
        if (known.load == Load.BAND) return null
        return s.caps.getValue(known).reps(lv.moved(SportState.MASS)).coerceIn(3f, STOP_AT.toFloat())
    }

    /**
     * After the first set ever of an exercise, which had [total] in it: the weight for its other sets today, when this
     * one was far too light or too heavy; null = it stays.
     */
    fun refit(lv: Level, total: Float, gear: Gear): Level? {
        if (lv.kg <= 0f) return null
        val one = lv.moved(SportState.MASS) * (1 + total / 30f)
        fun leaves(kg: Float) = 30f * (one / Level(lv.ex, kg).moved(SportState.MASS) - 1)
        val kgs = gear.kgs(lv.ex)
        val to = when {
            total >= TOP + 3 -> kgs.filter { it > lv.kg && it <= lv.kg * RAISE && leaves(it) >= AIM }.maxOrNull()
            total < REPS_MIN + 1 -> kgs.filter { it < lv.kg && leaves(it) >= AIM }.maxOrNull() ?: kgs.firstOrNull { it < lv.kg }
            else -> null
        } ?: return null
        return Level(lv.ex, to)
    }

    /** The steps after [at] with [lv] in place of the weight that did not fit, for somebody whose first set had [total] in it. */
    fun refitted(steps: List<Step>, at: Int, was: Level, lv: Level, total: Float): List<Step> {
        val r = 30f * (was.moved(SportState.MASS) * (1 + total / 30f) / lv.moved(SportState.MASS) - 1)
        val easy = (r * SportState.TIRED_SHARE * LIGHT_SHARE).toInt().coerceIn(3, TOP)
        return steps.mapIndexed { i, st -> if (i > at && st is Step.Work && st.ex == was.ex) st.copy(kg = lv.kg, goal = if (st.goal > 0) easy else 0, range = null) else st }
    }

    /** Sets of each exercise today, before the mode's own cut. */
    fun sets(s: SportState): Int {
        var n = SETS[(inBlock(s) / 3).coerceIn(0, SETS.size - 1)]
        // His own word on the last two sessions: both very hard = one less, both easy = one more.
        val e = s.trained.map { it.effort }.filter { it > 0 }.takeLast(2)
        if (e.size == 2) { if (e.min() >= 9) n-- else if (e.max() <= 4) n++ }
        return n.coerceIn(2, 5)
    }

    /**
     * Today's session for a grown-up with the weights in [gear]. Made once before the jumps and again after them
     * ([jumpMm]); [chosen] = what he picked instead of what was proposed.
     */
    fun plan(s: SportState, nowMs: Long, gear: Gear = Gear(), jumpMm: Int = 0, chosen: Map<Group, Level> = emptyMap()): Plan {
        val (mode, why) = mode(s, nowMs, jumpMm)
        val away = s.last?.let { SportState.days(it.endMs, nowMs).toInt() } ?: -1
        val steps = ArrayList<Step>()
        steps += Step.Jumps(3, test = true)
        val today = groups(s, gear)
        val turn = turn(s, today.flatten(), mode, nowMs)
        for (pair in today) {
            val per = pair.map { g -> work(s, chosen[g] ?: level(s, g, gear), mode, gear, g == turn, s.used(g, nowMs)) }
            fun add(x: Step.Work) { steps += x; if (x.ex.oneSided) steps += x.copy(side = 1) }
            if (per.size == 2 && gear.clash(per[0].last().level, per[1].last().level)) per.forEach { it.forEach(::add) }
            else for (i in 0 until per.maxOf { it.size }) for (w in per) w.getOrNull(i)?.let(::add)
        }
        return Plan(mode, why, steps, away)
    }

    private fun work(s: SportState, lv: Level, mode: Mode, gear: Gear, toMax: Boolean, used: Int): List<Step.Work> {
        fun set(i: Int, goal: Int, max: Boolean, range: IntRange? = null) = Step.Work(lv.ex, lv.kg, i, 0, goal, max, range)
        val c = s.expected(lv, false)
        val n = sets(s)
        val known = c?.first ?: guess(s, lv)
        // New to it: easy, whatever kind of day it is.
        if (used < EASY || known == null && !toMax) {
            val first = firstReps(lv.ex) + 2 * minOf(used, EASY)
            return (0 until if (used < EASY) EASY_SETS else n).map { set(it, known?.let { k -> (k * EASY_SHARE).toInt().coerceIn(3, first) } ?: first, false) }
        }
        val fresh = c == null || s.maxes(lv.ex) % FRESH_EVERY == FRESH_EVERY - 1
        if (toMax && fresh) {
            val r = known?.div(s.tiredShare)?.let { range(it, if (c != null) c.second / s.tiredShare else it * 0.3f) }
            val easy = known?.let { (it * LIGHT_SHARE).toInt().coerceAtLeast(3) } ?: 8
            // Nobody goes to the max cold with a weight he knows is heavy for him.
            val warm = if (c == null) null else gear.kgs(lv.ex).lastOrNull { it > 0f && it <= WARM_SHARE * lv.kg }?.let { Step.Work(lv.ex, it, -1, 0, WARM_REPS, false) }
            return listOfNotNull(warm, set(0, 0, true, r)) + (1 until n).map { set(it, easy, false) }
        }
        val base = known!!
        if (mode == Mode.LIGHT) return (0 until (n - 1).coerceAtLeast(2)).map { set(it, (base * LIGHT_SHARE).toInt().coerceAtLeast(3), false) }
        val exp = if (mode == Mode.BACK) base * s.backShare else base
        val easy = floor(exp * WORK_SHARE).toInt().coerceIn(3, STOP_AT)
        if (!toMax) {
            // Between two times to the max it still goes up: one more every second session, never up to the end.
            val goal = if (mode != Mode.BEAT || c == null) easy else (easy + s.sinceMax(lv.ex) / 2).coerceIn(easy, maxOf(easy, ceil(exp).toInt() - 1))
            return (0 until if (mode == Mode.BACK) (n - 1).coerceAtLeast(2) else n).map { set(it, goal, false) }
        }
        val r = range(exp + if (mode == Mode.BEAT) 0.5f else 0f, c!!.second)
        val lastMax = s.lastTime(lv, 0, 0, max = true)?.reps ?: exp.roundToInt()
        val goal = (if (mode == Mode.BEAT) lastMax + 1 else lastMax).coerceIn(r.first, r.last).coerceAtLeast(1)
        return (0 until n - 1).map { set(it, easy, false) } + set(n - 1, goal, true, r)
    }

    /** The day's range: at least two days out of three should fall in it (a made-up person in ProgrammeTest: 88 %). */
    fun range(mid: Float, sd: Float): IntRange {
        val lo = ceil(mid - sd - 0.5f).toInt().coerceAtLeast(1)
        return lo..floor(mid + sd + 0.5f).toInt().coerceIn(lo + 1, maxOf(lo + 1, STOP_AT))
    }

    /** A child's session, or a guest's: jumps and a few squats, the same for everyone of that age, nothing to the max. */
    fun play(grade: Int?): Plan {
        val n = when (grade) { null -> 8; 0, 1 -> 6; 2, 3, 4 -> 8; else -> 10 }
        return Plan(Mode.PLAY, Plan.Why.PLAY, listOf(
            Step.Jumps(3, false), Step.Work(Exercise.SQUAT, 0f, 0, 0, n, false), Step.Jumps(3, false),
            Step.Work(Exercise.SQUAT, 0f, 1, 0, n, false), Step.Jumps(3, false)), -1)
    }

    /** The first day a session to the max makes sense again. */
    fun nextMs(endMs: Long, mode: Mode): Long = endMs + if (mode == Mode.LIGHT) 86_400_000L else 2 * 86_400_000L

    /** Two jumps nearer than this are the same (the owner's rule for records: over 1 cm). */
    const val JUMP_NOISE_MM = 10
}
