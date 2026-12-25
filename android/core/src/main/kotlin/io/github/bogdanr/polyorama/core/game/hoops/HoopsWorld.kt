package io.github.bogdanr.polyorama.core.game.hoops

import io.github.bogdanr.polyorama.core.game.hoops.HoopsDiary.Stat
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The basketball coach (plan 2026-12-24-polyorama-ball-games-v1; owner 2026-12-25: "gândește-te cum ar fi un antrenor
 * profesionist de baschet care să fie mega fan"). One training is eight short drills. In each the coach shows the move and says
 * one thing, counts to three, and the player does it with him: only what he asked for counts, he says at once what was wrong,
 * and the number races the player's own record. After them the player picks one more, and a match ([HoopsMatch]) mixes it
 * all. Two who pass the ball to one another are a team: turns by halves, one count. Then a card with what was measured, one thing that went well and one to work on.
 *
 * The camera sees which side of the body the ball is on, how high and how often it bounces; not whether it went between the
 * legs: there the coach shows, and the changes of hand are counted.
 *
 * [bounce], [jump], [wall], [body] come from the Kinect; the screen calls [step] and draws the fields. Not thread-safe.
 */
class HoopsWorld(val diary: HoopsDiary, seed: Int = 1, val day: Int = 0) {
    /** [secs] long; [goal] is raced while there is no record yet. */
    enum class Drill(val id: String, val secs: Float, val goal: Int, val stat: Stat?) {
        RIGHT("right", 20f, 18, Stat.RIGHT), LEFT("left", 20f, 14, Stat.LEFT), HEIGHT("height", 30f, 24, Stat.HEIGHT), CHANGE("changes", 30f, 12, Stat.CHANGE),
        LEGS("legs", 30f, 8, Stat.LEGS), EYES("eyes", 34f, 6, null), JUMP("jump", 24f, 20, Stat.JUMP), MATCH("match", 60f, 6, Stat.MATCH),
        DRIVE("drive", 30f, 7, Stat.DRIVE), PIVOT("pivot", 26f, 9, Stat.PIVOT), SHIELD("shield", 28f, 20, Stat.SHIELD), STOP("stop", 34f, 7, Stat.STOP)
    }
    enum class Phase { WAIT, SHOW, COUNT, PLAY, DONE, CARD, PICK }
    enum class Want { RIGHT, LEFT, LOW, HIGH, CHANGE, LEGS, JUMP }
    enum class Sound { GOOD, WRONG, TEN, COUNT, GO, END, RECORD, SIGNAL, CATCH, MISS, WALL, JUMP, HELLO, BELL, WHISTLE }
    class Say(val sound: Sound, val k: Int = 0)
    /** What the coach says; the order is that of the strings `hoops_lines`. */
    enum class Line {
        COME, S_RIGHT, S_LEFT, S_HEIGHT, S_CHANGE, S_LEGS, S_EYES, S_JUMP, W_RIGHT, W_LEFT, W_LOW, W_HIGH, W_CHANGE, W_STILL, W_JUMP,
        D_LOW, D_HIGH, P1, P2, P3, P4, TEN, TWENTY, THIRTY, FORTY, RECORD, GOAL, NEARLY, MISSED, CAUGHT, WALL, AGAIN,
        B_RIGHT, B_LEFT, B_HEIGHT, B_CHANGE, B_LEGS, B_REACT, B_JUMP, B_RHYTHM, N_RIGHT, N_LEFT, N_HEIGHT, N_CHANGE, N_LEGS, N_REACT, N_JUMP, N_RHYTHM,
        AIM, MORE, LOW_TOO, LEVEL, JUMPED, MISSED_LOW, MISSED_HIGH,
        PICK, S_MATCH, SHOOT, BASKET, THREE, STOLEN, LAST, WIN, DRAW, LOST, TWO, TEAM, PASS, SWAP, BIGGER,
        S_DRIVE, S_PIVOT, W_DRIVE, W_PIVOT, TRAVEL, FOOT, OTHER_FOOT, L1, L2, L3, L4, M_CHANGE, M_LOW, B_DRIVE, B_PIVOT, N_DRIVE, N_PIVOT,
        S_SHIELD, S_STOP, W_SHIELD, W_STOP, FROM_LEFT, FROM_RIGHT, STOP, TURN, GO_ON, B_SHIELD, B_STOP, N_SHIELD, N_STOP
    }

    /** Somebody who trains: alone, or one of the two of a team (owner 2026-12-25: "doi jucători în echipă, cu scor comun"). */
    class Mate {
        var who = -1; var stature = 0f
        /** This training's numbers; -1 = not done. */
        val now = IntArray(Stat.entries.size) { -1 }
        var played = 0f; var bounces = 0; var steadySum = 0f; var steadyN = 0
        /** Their part of this drill: what they made, and in how many seconds. */
        var got = 0; var secs = 0f
        val reacts = ArrayList<Float>()
        fun fresh() { now.fill(-1); played = 0f; bounces = 0; steadySum = 0f; steadyN = 0; reacts.clear(); got = 0; secs = 0f }
    }
    val mates = arrayOf(Mate(), Mate())
    /** Whose turn it is. */
    var at = 0; private set
    var team = false; private set
    private val m get() = mates[at]
    private val all get() = if (team) mates.toList() else listOf(m)
    /** The other one: seen, and where along the wall. */
    var mateHere = false; private set
    var mateX = 0f; private set
    private var mateSince = 0f
    /** The ball is to go to the other one now; the clock waits. [swapAsked] = no ball in this drill, the turn just changes. */
    var passing = false; private set
    var swapAsked = false; private set
    private var passAge = 0f; private var halved = false; private var invited = false
    val match = HoopsMatch(this)
    /** The three to choose from, the one the player stands at, how sure 0..1. */
    val options = arrayOf(Drill.LEFT, Drill.CHANGE, Drill.JUMP)
    var option = 1; private set
    var picked = 0f; private set
    private var ax = 0f; private var ax0 = 0f
    /** How far they have stepped to the right since they were asked, m. */
    val stepped get() = ax - ax0
    /** The drills of this training: one of [PLANS], by turns for each player, or it would be too long. */
    var seq = PLANS[0]; private set
    private fun plan() {
        val e = diary.entries.lastOrNull { it.who == who }
        // what the last one had most of; the one chosen may be of the other
        fun had(k: Int) = PLANS[k].count { it !in PLANS[1 - k] && e != null && e.v[it.stat!!.ordinal] >= 0 }
        seq = PLANS[if (had(0) > had(1)) 1 else 0]
    }
    /**
     * Between the legs, for who cannot do it yet (owner 2026-12-25: "n-am nici cea mai vagă idee cum să fac asta"): the coach comes
     * up close and does it in four slow parts, [lessonStep] 0..3: how to stand, the push, the catch, and back again.
     */
    var lesson = false; private set
    var lessonStep = 0; private set
    var lessonAge = 0f; private set
    /** Driving the ball from cone to cone: where the player is between them, -1..1, and which one is next. */
    val driveX get() = ((ax - driveC) / DRIVE_M).coerceIn(-1.25f, 1.25f)
    private var driveC = 0f
    var cone = 1; private set
    private var coneBounces = 0; private var walked = false
    /** Which foot is the fixed one: 0, 1 = the first, the other. */
    var pivotPart = 0; private set
    val pivoting get() = phase == Phase.PLAY && !passing && (drill == Drill.PIVOT || drill == Drill.STOP && halt == Halt.TURN)
    /** The stop: they drive the ball, he calls, they hold it and stand; then one step round, and on. */
    enum class Halt { RUN, STOP, TURN }
    var halt = Halt.RUN; private set
    var haltAge = 0f; private set
    private var haltAt = 2f; private var ranFrom = 0f; private var ran = 0f; private var stillX = 0f; private var stillAt = 0f
    /** Who wants the ball comes from this side: -1 the left, 1 the right. The hand asked for is the other one. */
    val foeSide get() = if (want == Want.RIGHT) -1 else 1
    /** Another one plays now, and from another place. */
    private var moved = false
    private var homeX = 0f; private var fetching = 0f; private var travelAt = -99f
    /** Where in the training we are: the drills of [seq], then the one chosen, then the match. */
    private var part = 0
    /** The bell over the player's head, cm of a jump; when it last rang. It climbs with every touch. */
    var bell = 0; private set
    var rungAt = -9f; private set
    /** How big the place is, 0..4 ([HoopsDiary.place]). */
    var place = 0; private set

    var phase = Phase.WAIT; private set
    var t = 0f; private set
    var age = 0f; private set
    var drill = Drill.RIGHT; private set
    /** What is asked now; null = nothing (between two signs). */
    var want: Want? = null; private set
    var wantAge = 0f; private set
    /** Seconds of the drill left, how many the showing lasts. */
    var left = 0f; private set
    var showFor = 5f; private set
    /** What counts in this drill, and the number it races: a step from what this player does lately; the best so far. */
    val score get() = if (drill == Drill.MATCH) match.us else if (team) mates[0].got + mates[1].got else m.got
    var goal = 0; private set
    var bestYet = 0; private set
    /** 1..5: how hard this drill is for this player ([HoopsDiary.level]); what they did last time, -1 = never done. */
    var level = 1; private set
    var lastTime = -1; private set
    private var reached = false; private var aimed = false
    /** The hand asked for, and low as well: from level 3. */
    var lowToo = false; private set
    private var lowAt = 0f; private var lowOff = false
    /** How the player stands now, for the figure. */
    val live = HoopsLive()
    var record = false; private set
    var hasRecord = false; private set
    /** Good ones one after another. */
    var run = 0; private set

    // the player
    var here = false; private set
    var x = 0f; private set
    var low = 0f; private set
    val stature get() = m.stature
    /** 0 = the taller child, 1 = the smaller, 2.. = grown-ups; -1 = not known yet. */
    val who get() = m.who
    /** -1 = the left hand, 1 = the right. */
    var hand = 1; private set
    var lastLow = false; private set
    var changedAt = -9f; private set
    /** Feet off the floor, m, and the best of this drill. */
    var up = 0f; private set
    private var vy = 0f

    /** When the last bounce was, whether it was a good one, seconds a bounce, how steady 0..1. */
    var bounceAt = -9f; private set
    var good = true; private set
    var beat = 0.7f; private set
    var steady = 0f; private set
    /** The coach's own bounces: whole numbers are the floor. */
    var pos = 0f; private set
    var coachBeat = 0.7f; private set
    /** 0..1: how loud the crowd is. */
    var hype = 0f; private set
    /** The coach is glad / shakes his head: 1 fades to 0. */
    var glad = 0f; private set
    var no = 0f; private set
    var wallHit = 0f; private set

    // signs
    var signs = 0; private set
    private var nextSign = 0f
    val react get() = m.reacts.let { if (it.isEmpty()) 0f else it.average().toFloat() }

    var line: Line? = null; private set
    var lineAge = 0f; private set
    private var lineFor = 0f
    val now get() = m.now
    /** The best before this training, for the marks on the card. */
    val before = arrayOfNulls<Int>(Stat.entries.size)
    var total = -1; private set
    var bounces = 0; private set
    var trainings = 0; private set
    private var again = 0
    private var away = 0f
    /** No ball and no jump for this long of the drills' time: whoever is there is not training. He waits then for a ball, quietly. */
    private var idle = 0f; private var asleep = false
    private var wrongs = 0; private var saidAt = -9f; private var praised = 0
    private var inWant = 0; private var sinceChange = 0

    private val said = ArrayList<Say>(); private val lines = ArrayList<Line>()
    private var s = seed.coerceAtLeast(1)
    internal fun rnd(): Float { s = s xor (s shl 13); s = s xor (s ushr 17); s = s xor (s shl 5); return (s ushr 1) / 2147483648f }
    /** How long a line takes to say, s (the screen knows the words). */
    var lasts: (Line) -> Float = { 3f }

    fun sounds(): List<Say> { if (said.isEmpty()) return emptyList(); val o = said.toList(); said.clear(); return o }
    /** What the coach should say aloud now. */
    fun spoken(): List<Line> { if (lines.isEmpty()) return emptyList(); val o = lines.toList(); lines.clear(); return o }

    private fun sound(x: Sound, k: Int = 0) { if (said.size < 40) said += Say(x, k) }
    /** How many ways there are to say a line (the screen knows the words); which one it is said in now. */
    var ways: (Line) -> Int = { 1 }
    private val way = IntArray(Line.entries.size) { -1 }
    fun way(l: Line) = max(0, way[l.ordinal])
    /** How often a line was heard in this drill, and when last. */
    private val heard = IntArray(Line.entries.size); private val heardAt = FloatArray(Line.entries.size) { -99f }
    private var toldAt = -9f
    private fun tell(l: Line, aloud: Boolean = true) {
        val k = l.ordinal; val n = ways(l)
        if (n > 1 && (aloud || way[k] < 0)) way[k] = if (way[k] < 0) (rnd() * n).toInt().coerceIn(0, n - 1) else (way[k] + 1) % n
        line = l; lineAge = 0f; lineFor = lasts(l) + 0.8f; toldAt = t
        if (aloud) { lines += l; saidAt = t; heard[k]++; heardAt[k] = t }
    }
    /** Heard the first [first] times in a drill, later on not sooner than after [again] s: in between it is only written, and the sound tells. */
    private fun remind(l: Line, first: Int, again: Float = 12f) = tell(l, heard[l.ordinal] < first || t - heardAt[l.ordinal] > again)
    /** A word during the drill: never over the one before, never a stream of them. */
    private fun call(l: Line, every: Float = 3.5f) {
        if (t - saidAt <= every) return
        // the same once more: each time after a longer while
        val n = heard[l.ordinal]; tell(l, n == 0 || t - heardAt[l.ordinal] > QUIET[min(n, QUIET.size) - 1])
    }

    // ---- what the Kinect saw ----------------------------------------------------------------------------------------

    fun body(here: Boolean, x: Float = 0f, low: Float = 0f, stature: Float = 0f, sure: Boolean = true, ax: Float = x) {
        this.here = here
        if (!here) return
        this.ax = ax
        if (moved) { moved = false; homeX = ax; driveC = ax.coerceIn(-0.4f, 0.4f); ranFrom = ax }
        if (abs(ax - stillX) > 0.12f) { stillX = ax; stillAt = t }
        this.x = x.coerceIn(-0.7f, 0.7f); this.low = low
        if (stature > 0.9f) m.stature = max(m.stature, stature)
        if (sure && !team && m.stature > 0f) { val k = diary.who(m.stature); if (k != who) { m.who = k; if (phase == Phase.SHOW || phase == Phase.COUNT) race(); if (part < 2) plan(); home() } }
    }

    /** Somebody else stands before the camera, and not as a mate: their height is not the other's. */
    fun newcomer() { if (!team) { m.who = -1; m.stature = 0f } }

    /** The other one before the camera. */
    fun mate(here: Boolean, x: Float = 0f) { if (here && !mateHere) mateSince = t; mateHere = here; if (here) mateX = x.coerceIn(-0.8f, 0.8f) }

    /**
     * The ball went to the other one, [st] tall. Whoever has it plays: a pass makes a team of the two, and what each does is
     * added up. Who is who goes by height, for the tracker may take one for the other.
     */
    fun hold(st: Float) {
        swapAsked = false; passing = false; moved = true; if (drill == Drill.STOP) to(Halt.RUN)
        // the one who stands somewhere else now chooses from where they stand
        if (phase == Phase.PICK) { age = 0f; option = 1; picked = 0f }
        if (!team) {
            if (phase == Phase.WAIT || phase == Phase.CARD) { m.who = -1; m.stature = st; return }
            val o = mates[1 - at]; o.fresh(); o.stature = st; o.who = -1; team = true
            val tall = if (mates[0].stature >= mates[1].stature) 0 else 1
            for (k in intArrayOf(tall, 1 - tall)) mates[k].who = diary.who(mates[k].stature)
            if (mates[0].who == mates[1].who) {
                if (mates[0].who < HoopsDiary.GROWN) { mates[tall].who = 0; mates[1 - tall].who = 1 }
                else mates[1 - at].who = (HoopsDiary.GROWN until HoopsDiary.PLAYERS).first { it != mates[at].who }
            }
            at = 1 - at; race(); home(); tell(Line.TEAM)
        } else at = if (abs(mates[0].stature - mates[1].stature) > 0.07f) (if (abs(mates[0].stature - st) < abs(mates[1].stature - st)) 0 else 1) else 1 - at
        level = if (who < 0) 1 else diary.level(who, drill.stat ?: Stat.REACT)
        lowToo = false; lowOff = false; sinceChange = 0; wrongs = 0; changedAt = t
        if (drill == Drill.JUMP) hang()
        if (phase == Phase.PLAY) { sound(Sound.GO); line = null }
    }

    /** Asks for the ball to go over; false = there is nobody to pass to. */
    internal fun askPass(): Boolean {
        if (!team || !mateHere) return false
        passing = true; passAge = 0f; swapAsked = drill == Drill.JUMP
        if (drill == Drill.EYES) { want = null; wantAge = 0f }
        sound(Sound.SIGNAL); tell(if (swapAsked) Line.SWAP else Line.PASS); lineFor = 8f
        return true
    }

    // ---- what the match does with the training ----
    internal fun ask(k: Want?) { want = k; wantAge = 0f }
    internal fun say(l: Line) = tell(l)
    internal fun snd(x: Sound) = sound(x)
    internal fun hint(l: Line, aloud: Boolean) { tell(l, aloud); lineFor = 9f }
    internal fun cheer(x: Sound) { sound(x, 3); glad = 1f; hype = (hype + 0.22f).coerceAtMost(1f); if (line != null && x == Sound.CATCH) line = null }
    internal fun miss(l: Line) { good = false; no = 1f; hype *= 0.8f; sound(Sound.MISS); tell(l) }
    internal fun scored(p: Int) { m.got += p }
    internal fun matchOver() = done()
    /** From here a basket is worth three, cm: near the best this player does. */
    internal fun far(): Int { val b = max(now[Stat.JUMP.ordinal], if (who >= 0) diary.last(who, Stat.JUMP) ?: 0 else 0); return if (b < 8) 999 else (b * 0.85f).toInt() }

    private fun home() { place = all.maxOf { if (it.who < 0) 0 else diary.place(it.who) } }
    /** Within reach at first: the first touches come early, and it climbs from there. */
    private fun hang() { bell = max(8, Math.round(((if (who >= 0) diary.aim(who, Stat.JUMP) else null) ?: Math.round(drill.goal * share(who))) * 0.8f)) }
    private fun share(who: Int) = when (who) { 0 -> 0.85f; 1 -> 0.7f; else -> 1f }

    /** Low = under the knee: by the height it was seen at and by the time it took, for a hand often hides the ball's top. */
    private fun height(top: Float, gap: Float): Float {
        val st = if (stature > 0.9f) stature else 1.4f
        // after a long gap one bounce was missed: the time says nothing
        val a = if (top > 0.12f) top / st / LOW else -1f; val b = if (gap in 0.15f..0.85f) gap / (LOW_GAP * sqrt(st / 1.74f)) else -1f
        return when { a > 0 && b > 0 -> (a + b) / 2; a > 0 -> a; b > 0 -> b; else -> 2f }
    }
    /** How high the last bounce was; 1 = the knee. */
    private var high = 2f

    /**
     * The ball hit the floor, from the [hand] (-1 left, 1 right); [top] = how high it was before, m; [gap] s after the last (0 = a new
     * start). Not [sure] = straight before them, either hand may have done it: then it was the one he asked for.
     */
    fun bounce(hand: Int, top: Float, gap: Float, sure: Boolean = true) {
        val a = want; val h = if (sure || phase != Phase.PLAY || drill == Drill.EYES || a != Want.RIGHT && a != Want.LEFT) hand else if (a == Want.RIGHT) 1 else -1
        struck(h, top, gap)
    }
    private fun struck(hand: Int, top: Float, gap: Float) {
        val changed = hand != this.hand && gap > 0f
        this.hand = hand; if (changed) changedAt = t
        high = height(top, gap); lastLow = high < 1f; bounceAt = t; bounces++; m.bounces++
        if (gap > 0.2f) {
            val even = abs(gap - beat) / beat < 0.16f
            steady += ((if (even) 1f else 0f) - steady) * 0.15f
            if (phase == Phase.PLAY && drill != Drill.EYES && drill != Drill.HEIGHT) { m.steadyN++; if (even) m.steadySum++ }
            beat += (gap.coerceIn(0.28f, 1.1f) - beat) * 0.35f
        }
        idle = 0f
        if (phase == Phase.CARD && age > 5f && ++again >= 4) { start(); return }
        if (phase == Phase.WAIT && asleep && ++again >= 2) { start(); return }
        good = true
        if (phase == Phase.PLAY && !passing) judge(changed) else sound(Sound.GOOD, 0)
        // the coach falls in with the player's rhythm, as a drummer does
        if (phase == Phase.PLAY) { coachBeat = beat; pos += (Math.round(pos) - pos) * 0.6f }
    }

    /** The ball came out on the [side], and nobody saw it bounce: it changed hands, and that is a good one where it was asked. */
    fun crossed(side: Int) {
        if (side == hand || t - changedAt < 0.35f) return
        hand = side; changedAt = t
        if (phase == Phase.PLAY && drill == Drill.LEGS && !passing) { bounceAt = t; bounces++; m.bounces++; good = true; lastLow = true; judge(true) }
    }

    /** The ball was seen going over to the [side]. Twice the same way: it came back in between, behind the body. */
    fun passed(side: Int) {
        val ago = t - changedAt; val again = side == hand
        if (ago < 0.35f || again && ago < 0.9f) return
        hand = side; changedAt = t
        if (phase != Phase.PLAY || passing) return
        if (drill == Drill.MATCH) match.bounce(side, false)
        else if (drill == Drill.CHANGE || drill == Drill.LEGS) { good = true; judge(true); if (again && phase == Phase.PLAY) judge(true) }
        else if (drill == Drill.EYES && (want == Want.RIGHT || want == Want.LEFT)) judge(true)
    }

    private fun judge(changed: Boolean) {
        val a = want
        when (drill) {
            Drill.RIGHT, Drill.LEFT -> if ((hand > 0) != (a == Want.RIGHT)) wrong(if (a == Want.RIGHT) Line.W_RIGHT else Line.W_LEFT)
                else if (tooHigh()) wrong(Line.W_LOW) else yes()
            Drill.HEIGHT -> {
                // near the line he takes what he asked for
                if (if (a == Want.LOW) high < 1.2f else high > 0.92f) { yes(); if (++inWant >= 7 - level) turn() }
                // the first two after he changes are the way there
                else if (wantAge > 1.8f) wrong(if (a == Want.LOW) Line.W_LOW else Line.W_HIGH) else sound(Sound.GOOD, 0)
            }
            Drill.CHANGE, Drill.LEGS -> if (changed) { if (tooHigh()) wrong(Line.W_LOW) else yes(); sinceChange = 0 } else { sound(Sound.GOOD, 0); if (++sinceChange >= 5) { sinceChange = 0; run = 0; call(Line.W_CHANGE) } }
            Drill.EYES -> {
                val hit = when (a) { Want.RIGHT -> hand > 0; Want.LEFT -> hand < 0; Want.LOW -> high < 1.15f; Want.HIGH -> high > 0.95f; else -> false }
                if (a != null && hit && wantAge > 0.15f) {
                    if (!told) m.reacts += wantAge
                    if (hinted) line = null
                    m.got++; run++; hype = (hype + 0.25f).coerceAtMost(1f); glad = 1f
                    sound(Sound.CATCH, score); if (score == goal) reached = true; if (run == 3) tell(Line.CAUGHT); rest()
                } else sound(Sound.GOOD, 0)
            }
            Drill.JUMP, Drill.PIVOT -> sound(Sound.GOOD, 0)
            Drill.DRIVE, Drill.STOP -> { coneBounces++; walked = false; sound(Sound.GOOD, 0) }
            Drill.SHIELD -> if ((hand > 0) == (a == Want.RIGHT)) { yes(); if (++inWant >= 9 - level) flank() }
                // he has just come round: there is time to change hands
                else if (wantAge > 1.7f) wrong(Line.W_SHIELD) else sound(Sound.GOOD, 0)
            Drill.MATCH -> { sound(Sound.GOOD, 0); match.bounce(hand, high < 1.22f) }
        }
    }

    /** Low is asked as well, and it was not. Six times in a row is too hard today: he lets it go. */
    private fun tooHigh(): Boolean {
        if (!lowToo || t - lowAt < 1.8f || high < 1.2f) return false
        if (wrongs >= 5) { lowToo = false; lowOff = true; return false }
        return true
    }

    private fun yes() {
        m.got++; run++; wrongs = 0; good = true
        if (lesson && score == 1) { glad = 1f; tell(Line.P1) }
        hype = (hype + 0.045f).coerceAtMost(1f)
        sound(Sound.GOOD, run)
        if (hasRecord && score == bestYet + 1) { sound(Sound.RECORD); hype = 1f; glad = 1f }
        // there already: a new one, so that the last seconds count as the first did
        if (score == goal && left > 4f && drill != Drill.EYES) { reached = true; goal += max(2, goal / 5); glad = 1f; hype = 1f; sound(Sound.TEN, 3); remind(Line.MORE, 1); return }
        if (score % 10 == 0) {
            sound(Sound.TEN, score / 10); glad = 1f; hype = (hype + 0.3f).coerceAtMost(1f)
            when (score) { 10 -> call(Line.TEN, 1.5f); 20 -> call(Line.TWENTY, 1.5f); 30 -> call(Line.THIRTY, 1.5f); 40 -> call(Line.FORTY, 1.5f) }
        } else if (run > 0 && run % 7 == 0) call(PRAISE[praised++ % PRAISE.size], 5f)
    }

    private fun wrong(l: Line) {
        good = false; run = 0; wrongs++; no = 1f; hype *= 0.85f
        sound(Sound.WRONG)
        call(l, if (wrongs == 1) 1.2f else 3.5f)
    }

    /** They walk with the ball in their hands, and it does not bounce: the referee whistles. */
    fun travel() {
        if (phase != Phase.PLAY || passing) return
        if (drill == Drill.DRIVE || drill == Drill.STOP && halt == Halt.RUN) { walked = true; coneBounces = 0; wrong(Line.TRAVEL); sound(Sound.WHISTLE) }
        else if (drill == Drill.MATCH && (want == Want.CHANGE || want == Want.LOW) && t - travelAt > 8f) { travelAt = t; remind(Line.TRAVEL, 1); sound(Sound.WHISTLE) }
    }
    /** A step round the fixed foot. */
    fun pivoted() { if (pivoting) { idle = 0f; wantAge = 0f; yes(); if (drill == Drill.STOP) to(Halt.RUN, Line.GO_ON) } }
    /** The fixed foot was not fixed. */
    fun pivotLost() { if (pivoting) { idle = 0f; wantAge = 0f; wrong(Line.FOOT); sound(Sound.WHISTLE); if (drill == Drill.STOP) to(Halt.RUN) } }

    private fun driving() {
        if (driveX * cone < 0.8f) return
        // there: with the ball on the floor on the way, or it does not count
        if (coneBounces > 0 && !walked) yes() else if (!walked) wrong(Line.W_DRIVE)
        cone = -cone; coneBounces = 0; walked = false
    }

    private fun to(h: Halt, l: Line? = null) {
        halt = h; haltAge = 0f
        if (h == Halt.RUN) { haltAt = 2.6f - 0.2f * level + 2f * rnd(); ranFrom = ax; ran = 0f; coneBounces = 0 }
        // one thing at a time: not over what was said just now
        if (l != null && toldAt != t) remind(l, 2)
    }
    private fun halting(dt: Float) {
        haltAge += dt
        when (halt) {
            Halt.RUN -> {
                if (driveX * cone > 0.8f) cone = -cone
                ran = max(ran, abs(ax - ranFrom))
                // only who really drives the ball can be stopped
                if (haltAge > haltAt && coneBounces >= 2 && t - bounceAt < 0.9f && ran > 0.35f && left > 3f) { to(Halt.STOP); sound(Sound.BELL); tell(Line.STOP); lineFor = 3.5f }
                else if (haltAge > 7f && ran < 0.35f && t - bounceAt < 1.5f) call(Line.W_DRIVE, 5f)
            }
            // no bounce, and no step more
            Halt.STOP -> if (haltAge > 0.6f && t - bounceAt > max(0.8f, 1.3f * beat) && t - stillAt > 0.45f) { idle = 0f; yes(); glad = 1f; sound(Sound.CATCH); to(Halt.TURN, Line.TURN) }
                else if (haltAge > 3.8f) { wrong(Line.W_STOP); to(Halt.RUN) }
            Halt.TURN -> if (haltAge > 5f) to(Halt.RUN, Line.GO_ON)
        }
    }

    /** He comes round to the other side. */
    private fun flank() {
        want = if (want == Want.RIGHT) Want.LEFT else Want.RIGHT; wantAge = 0f; inWant = 0; sound(Sound.SIGNAL)
        val l = if (foeSide < 0) Line.FROM_LEFT else Line.FROM_RIGHT
        // later on he is only seen coming
        if (toldAt != t && level < 4) remind(l, 2)
    }

    private fun turn() {
        want = if (want == Want.LOW) Want.HIGH else Want.LOW; wantAge = 0f; inWant = 0
        remind(if (want == Want.LOW) Line.D_LOW else Line.D_HIGH, 2, 11f); sound(Sound.SIGNAL)
    }

    /** No sign for a moment. */
    private fun rest() { want = null; wantAge = 0f; nextSign = 1.5f - 0.12f * level + 1.6f * rnd() }

    /** In EYES the coach does something else without a word: what he does now. */
    var showSide = 1; private set
    var showLow = false; private set
    private fun does(a: Want?) { when (a) { Want.RIGHT -> showSide = 1; Want.LEFT -> showSide = -1; Want.LOW -> showLow = true; Want.HIGH -> showLow = false; else -> {} } }

    /** Something the player does not already do. */
    private fun sign() {
        val side = if (hand > 0) Want.LEFT else Want.RIGHT
        want = if (rnd() < 0.55f) side else if (lastLow) Want.HIGH else Want.LOW
        showSide = hand; showLow = lastLow; does(want)
        wantAge = 0f; signs++; sound(Sound.SIGNAL)
        // what to watch for (owner 2026-12-25): the first two he says, after that it only stands written beside him; later on from
        // level 3, so that the move is read before the word
        told = signs <= 2; hinted = false
        if (told || level < 3) hint(told)
    }
    private var told = false; private var hinted = false
    private fun hint(aloud: Boolean) {
        hinted = true
        tell(when (want) { Want.LOW -> Line.D_LOW; Want.HIGH -> Line.D_HIGH; else -> Line.W_CHANGE }, aloud); lineFor = 9f
    }

    /** They leave the floor for about [rise] m: the picture jumps along. */
    fun takeoff(rise: Float) { if (phase == Phase.PLAY && drill == Drill.MATCH && !passing) match.takeoff(); if (up <= 0f && (drill == Drill.JUMP || drill == Drill.MATCH && want == Want.JUMP || phase == Phase.CARD || phase == Phase.DONE)) { vy = sqrt(2 * G * rise.coerceIn(0.05f, 0.7f)); sound(Sound.JUMP) } }

    fun jump(rise: Float) {
        idle = 0f
        if (up <= 0f) takeoff(rise)
        if (phase != Phase.PLAY || passing || rise !in 0.04f..0.85f) return
        val cm = Math.round(rise * 100); if (drill == Drill.MATCH) { match.jump(cm); return }
        if (drill != Drill.JUMP) return
        lastJump = cm; hype = (hype + 0.3f).coerceAtMost(1f); glad = 1f
        // every one is said, not only the best (owner 2026-12-25)
        tell(Line.JUMPED)
        if (cm >= bell) { rungAt = t; sound(Sound.BELL); bell = max(bell + 2, cm + 1) } else sound(Sound.CATCH, 1)
        if (cm > m.got) { val was = score; m.got = cm; if (score >= goal) reached = true; if (hasRecord && was <= bestYet && score > bestYet) { sound(Sound.RECORD); hype = 1f } }
    }
    var lastJump = 0; private set

    /** The ball touched the wall: never funny, said once. */
    fun wall() { wallHit = 1f; run = 0; hype = 0f; sound(Sound.WALL); if (phase == Phase.PLAY) call(Line.WALL, 1f) }

    // ---- the training -----------------------------------------------------------------------------------------------

    private fun go(p: Phase) {
        // who has to leave keeps what they did (the owner's fourth training was forgotten)
        if (p == Phase.WAIT && phase != Phase.CARD && phase != Phase.WAIT) entries().let { if (it.isNotEmpty()) unfinished = it }
        phase = p; age = 0f
    }
    private var unfinished: List<Pair<HoopsDiary.Entry, Float>>? = null
    /** A training left before its end, once. */
    fun left(): List<Pair<HoopsDiary.Entry, Float>>? = unfinished.also { unfinished = null }

    private fun begin() {
        go(Phase.PLAY); sound(Sound.GO); wantAge = 0f; pos = 0f; coachBeat = 0.7f; bounceAt = t; line = null; if (drill == Drill.EYES) rest(); if (drill == Drill.MATCH) match.begin(level); homeX = ax; driveC = ax.coerceIn(-0.4f, 0.4f); if (drill == Drill.STOP) to(Halt.RUN)
    }
    /** For a kept track: at the drill, the phase and the wish it was played at. */
    internal fun at(d: Drill, p: Phase, a: Want?) {
        if (d != drill || p == Phase.SHOW && phase != Phase.SHOW) show(d)
        if (p == Phase.PLAY && phase != Phase.PLAY) begin() else if (p != phase) go(p)
        if (p == Phase.PLAY) { if (want != a) { want = a; wantAge = 0f }; left = max(left, 0.5f); idle = 0f }
    }

    /** From the first drill. */
    fun start() {
        if (!mateHere) solo()
        for (x in mates) x.fresh()
        total = -1; idle = 0f; asleep = false; again = 0; invited = false; passing = false; swapAsked = false
        for (k in Stat.entries) before[k.ordinal] = null
        trainedFrom = bounces; plan(); home(); sound(Sound.HELLO); goTo(0)
    }
    /** One player again: whoever has the ball. */
    private fun solo() { if (team) { team = false; passing = false; swapAsked = false } }

    private var trainedFrom = 0

    /** What [x] is asked for in this drill: a step over what they do lately. */
    private fun aim(x: Mate, s: Stat) = (if (x.who >= 0) diary.aim(x.who, s) else null) ?: Math.round(drill.goal * share(x.who))

    private fun race() {
        val s = drill.stat; val q = s ?: Stat.REACT; val done = if (s != null && s != Stat.MATCH) now[s.ordinal] else -1
        val b = if (who < 0 || s == null || team && s != Stat.MATCH) null else diary.best(who, s)
        hasRecord = b != null && b > 0; bestYet = max(b ?: 0, done)
        level = if (who < 0) 1 else diary.level(who, q)
        lastTime = if (who < 0 || s == null || team) -1 else if (done > 0) done else diary.last(who, s) ?: -1
        goal = when {
            s == null -> 4 + level
            // the one chosen is done for the second time today
            team -> if (s == Stat.JUMP) mates.sumOf { aim(it, s) } else if (s == Stat.MATCH) mates.maxOf { aim(it, s) } else (mates.sumOf { aim(it, s) } + 1) / 2
            done > 0 -> done + max(1, done / 12)
            else -> aim(m, s)
        }
        if (drill == Drill.JUMP) hang()
    }

    private fun show(d: Drill) {
        heard.fill(0); drill = d; for (x in mates) { x.got = 0; x.secs = 0f }; passing = false; swapAsked = false; halved = false; lesson = false; pivotPart = 0; cone = 1; coneBounces = 0; walked = false; fetching = 0f; halt = Halt.RUN; haltAge = 0f; run = 0; wrongs = 0; record = false; reached = false; aimed = false; lowToo = false; lowOff = false; inWant = 0; sinceChange = 0; signs = 0; showSide = 1; showLow = false; lastJump = 0; left = d.secs; pos = 0f
        race()
        want = when (d) { Drill.RIGHT -> Want.RIGHT; Drill.LEFT -> Want.LEFT; Drill.HEIGHT -> Want.LOW; Drill.CHANGE -> Want.CHANGE; Drill.LEGS -> Want.LEGS; Drill.EYES -> Want.RIGHT; Drill.JUMP -> Want.JUMP; Drill.SHIELD -> Want.RIGHT; Drill.MATCH, Drill.DRIVE, Drill.PIVOT, Drill.STOP -> null }
        wantAge = 0f; coachBeat = 0.7f
        val l = when (d) { Drill.MATCH -> Line.S_MATCH; Drill.DRIVE -> Line.S_DRIVE; Drill.PIVOT -> Line.S_PIVOT; Drill.SHIELD -> Line.S_SHIELD; Drill.STOP -> Line.S_STOP; else -> Line.entries[Line.S_RIGHT.ordinal + d.ordinal] }
        if (d == Drill.LEGS && level <= 1) { lesson = true; aimed = true; part(0); go(Phase.SHOW); return }
        // who has done it a few times is not told again how: only what is wanted today
        val known = who >= 0 && lastTime >= 0 && diary.of(who, d.stat!!).size >= 2 && d != Drill.MATCH
        if (known) { aimed = true; tell(Line.AIM); showFor = max(4.5f, lasts(Line.AIM) + 0.6f) } else { tell(l); showFor = max(4.5f, lasts(l) + 0.6f) }
        go(Phase.SHOW)
    }

    private fun part(k: Int) { lessonStep = k; lessonAge = 0f; tell(LESSON[k]); lineFor = 30f; showFor = 99f }
    /** One foot well before the other. */
    private val astride get() = t - live.at < 0.5f && abs(live.footF[0] - live.footF[1]) > 0.13f
    private var stoodAt = 0f
    /** The next part when he has said this one, and for the first when they stand like him (or do not manage to). */
    private fun lesson(dt: Float) {
        val was = lessonAge; lessonAge += dt
        val said = lasts(LESSON[lessonStep]) + 0.8f
        if (lessonStep == 0) {
            if (!astride) stoodAt = 0f else stoodAt += dt
            if (lessonAge < said || stoodAt < 0.4f && lessonAge < said + 5f) return
            if (stoodAt >= 0.4f) { sound(Sound.CATCH); glad = 1f }
            part(1)
        } else if (lessonAge > max(said, 4.4f) && was <= lessonAge) { if (lessonStep < 3) part(lessonStep + 1) else showFor = 0f }
    }

    private fun goTo(k: Int) {
        part = k.coerceAtLeast(0)
        when { part < seq.size -> show(seq[part]); part == seq.size -> pick(); part == seq.size + 1 -> show(Drill.MATCH); else -> card() }
    }

    /** The next drill ([d] = 1) or the one before; from the last one to the card. */
    fun skip(d: Int) {
        if (phase == Phase.WAIT || phase == Phase.CARD) { start(); return }
        if (phase == Phase.PICK && d > 0) { take(); return }
        goTo(part + d)
    }

    /** One more, and the player says which (owner 2026-12-25): what went least well, what went best, and another. */
    private fun pick() {
        val r = SEQ.filter { it.stat != null && now[it.stat.ordinal] >= 0 }.sortedBy { it.stat!!.rate(now[it.stat.ordinal]) }
        val l = LinkedHashSet<Drill>(); r.firstOrNull()?.let { l += it }; r.lastOrNull()?.let { l += it }
        // the one that had no turn today, else any
        SEQ.firstOrNull { it !in seq && it !in l }?.let { l += it }
        val rest = (SEQ - l).toMutableList(); while (l.size < 3) l += rest.removeAt((rnd() * rest.size).toInt().coerceIn(0, rest.size - 1))
        for ((i, d) in SEQ.filter { it in l }.withIndex()) options[i] = d
        option = 1; picked = 0f; want = null; passing = false; ax0 = ax; tell(Line.PICK); go(Phase.PICK)
    }
    private fun take() { sound(Sound.TEN, 2); show(options[option]) }

    /** They stand before the one they want: a step to the left or to the right. Who does not move gets the middle one. */
    private fun picking(dt: Float) {
        if (age < 0.4f) ax0 = ax
        val d = ax - ax0; val in1 = if (option == 1) 0.28f else 0.20f
        val o = if (d < -in1) 0 else if (d > in1) 2 else 1
        if (o != option) { option = o; picked = 0f; sound(Sound.COUNT) }
        if (age > (if (o == 1) 4.5f else 1.5f) && here) picked += dt / (if (o == 1) 3f else 1.6f)
        if (picked >= 1f) take() else if (away > 25f) go(Phase.WAIT)
    }

    /** A count made in a part of the drill's time, as if for all of it: so that a half of a team's drill can be told beside a whole one. */
    private fun whole(x: Mate, d: Drill) = if (d == Drill.JUMP || !team || x.got == 0) x.got else Math.round(x.got * d.secs / x.secs.coerceIn(0.4f * d.secs, d.secs))

    private fun done() {
        val s = drill.stat
        if (drill == Drill.MATCH) for (x in all) x.now[s!!.ordinal] = match.us
        else if (s != null) for (x in all) whole(x, drill).let { if (it > x.now[s.ordinal] && it > 0) x.now[s.ordinal] = it }
        if (drill == Drill.EYES) for (x in all) if (x.reacts.isNotEmpty()) x.now[Stat.REACT.ordinal] = Math.round(x.reacts.average() * 1000).toInt()
        record = hasRecord && score > bestYet
        want = null; sound(if (record) Sound.RECORD else Sound.END); passing = false; swapAsked = false
        val won = drill == Drill.MATCH && match.us > match.them
        hype = if (record || reached || won || score >= goal) 1f else 0.6f; glad = 1f
        tell(if (drill == Drill.MATCH) (if (won) Line.WIN else if (match.us == match.them) Line.DRAW else Line.LOST) else if (record) Line.RECORD else if (reached || score >= goal) Line.GOAL else Line.NEARLY)
        go(Phase.DONE)
    }

    private fun card() {
        for (x in all) if (x.steadyN > 15) x.now[Stat.RHYTHM.ordinal] = Math.round(100 * x.steadySum / x.steadyN)
        fun rates(x: Mate) = Stat.entries.filter { it != Stat.MATCH }.map { it to it.rate(x.now[it.ordinal]) }.filter { it.second >= 0 }
        val r = rates(m); val every = all.flatMap { rates(it) }
        total = if (every.isEmpty()) -1 else every.sumOf { it.second } / every.size
        if (who >= 0) for (k in Stat.entries) before[k.ordinal] = diary.best(who, k)
        val top = r.maxByOrNull { it.second }; val weak = r.filter { it.first != top?.first }.minByOrNull { it.second }
        best = top?.first; next = if (team) null else weak?.first
        up1 = !team && who >= 0 && Stat.entries.any { val v = now[it.ordinal]; v >= 0 && diary.last(who, it) != null && diary.level(who, it, v) > diary.level(who, it) }
        go(Phase.CARD); cardStep = 0; trainings++; again = 0; want = null
        if (team) tell(Line.GOAL) else best?.let { tell(when (it) { Stat.DRIVE -> Line.B_DRIVE; Stat.PIVOT -> Line.B_PIVOT; Stat.SHIELD -> Line.B_SHIELD; Stat.STOP -> Line.B_STOP; else -> Line.entries[Line.B_RIGHT.ordinal + it.ordinal] }) }
        hype = 1f; sound(Sound.RECORD)
    }
    var best: Stat? = null; private set
    var next: Stat? = null; private set
    private var cardStep = 0
    /** Somewhere the next training is a level harder. */
    var up1 = false; private set
    private var bigger = false

    /** What this training was, for the diary: one for each who trained; null = nothing measured. */
    fun entry(): HoopsDiary.Entry? = entry(m)
    private fun entry(x: Mate) = if (x.who < 0 || x.now.all { it < 0 }) null else HoopsDiary.Entry(x.who, day, x.played.toInt(), x.bounces, x.now.copyOf())
    fun entries(): List<Pair<HoopsDiary.Entry, Float>> = all.mapNotNull { x -> entry(x)?.let { it to x.stature } }

    fun step(dt: Float) {
        t += dt; age += dt; wantAge += dt; lineAge += dt
        hype *= exp(-dt * 0.10f); glad *= exp(-dt * 2.2f); no *= exp(-dt * 3f); wallHit *= exp(-dt * 2f)
        if (vy != 0f || up > 0f) { up += vy * dt; vy -= G * dt; if (up <= 0f) { up = 0f; vy = 0f } }
        if (line != null && lineAge > lineFor && phase != Phase.CARD) line = null
        if (t - bounceAt > 1.3f) { steady *= exp(-dt); if (phase == Phase.PLAY && drill != Drill.JUMP) coachBeat += (0.7f - coachBeat) * dt }
        val slow = when { phase == Phase.SHOW && drill == Drill.HEIGHT -> if (want == Want.LOW) 0.42f else 0.72f; phase == Phase.SHOW -> 0.7f; else -> coachBeat }
        pos += dt / slow
        away = if (here) 0f else away + dt
        when (phase) {
            Phase.WAIT -> if (here && !asleep && age > 0.8f && stature > 0.9f && low < 0.4f) start() else if (age > 2.5f && line == null) { if (age < 4f && !asleep) tell(Line.COME) else { line = Line.COME; lineAge = 0f; lineFor = 5f } }
            Phase.SHOW -> {
                if (lesson) lesson(dt)
                if (!aimed && lastTime >= 0 && who >= 0 && age > showFor - 0.4f) { aimed = true; tell(Line.AIM); showFor = age + lasts(Line.AIM) + 0.5f }
                if (part == 0 && !team && !invited && mateHere && t - mateSince > 2f && age > showFor - 0.4f) { invited = true; tell(Line.TWO); showFor = age + lasts(Line.TWO) + 1.2f }
                if (drill == Drill.HEIGHT && wantAge > 2.1f) { want = if (want == Want.LOW) Want.HIGH else Want.LOW; wantAge = 0f }
                if (drill == Drill.SHIELD && wantAge > 2.4f) { want = if (want == Want.LEFT) Want.RIGHT else Want.LEFT; wantAge = 0f }
                if (drill == Drill.EYES && wantAge > 1.4f) { want = SIGNS[(SIGNS.indexOf(want) + 1) % SIGNS.size]; does(want); wantAge = 0f }
                if (age > showFor) { if (drill == Drill.HEIGHT) want = Want.LOW; if (drill == Drill.SHIELD) want = Want.RIGHT; if (drill == Drill.EYES) want = null; go(Phase.COUNT); counted = 0 }
            }
            Phase.COUNT -> {
                val n = (age / 0.7f).toInt() + 1
                if (n > counted && n <= 3) { counted = n; sound(Sound.COUNT, n) }
                if (age > 2.1f) begin()
            }
            Phase.PLAY -> {
                // the ball ran away: the clock waits while they fetch it
                val gone = drill != Drill.DRIVE && drill != Drill.STOP && drill != Drill.MATCH && abs(ax - homeX) > 0.8f && t - bounceAt > 0.8f && fetching < 15f
                if (gone) { fetching += dt; idle = 0f }
                if (gone) { } else if (passing) {
                    passAge += dt; idle = 0f; bounceAt = max(bounceAt, t - 1f)
                    // it did not go over: whoever has it goes on
                    if (passAge > 8f || passAge > 1f && !mateHere) { passing = false; swapAsked = false; line = null; wantAge = 0f }
                } else if (away < 1f) { left -= dt; m.played += dt; m.secs += dt; idle += dt }
                if (lesson) lessonAge += dt
                if (drill == Drill.DRIVE && !passing) driving()
                if (drill == Drill.STOP && !passing) halting(dt)
                if (drill == Drill.PIVOT && !team && pivotPart == 0 && left < drill.secs / 2) { pivotPart = 1; sound(Sound.SIGNAL); tell(Line.OTHER_FOOT); wantAge = 0f }
                if (drill == Drill.MATCH) { if (left < 0f) left = 0f; if (away < 1f) match.step(dt) }
                else if (team && !halved && !passing && left < drill.secs / 2) { halved = true; askPass() }
                if (idle > (if (bounces > trainedFrom) 40f else 16f)) { asleep = true; again = 0; want = null; line = null; go(Phase.WAIT) }
                if (!lowToo && !lowOff && level >= 3 && (drill == Drill.RIGHT || drill == Drill.LEFT || drill == Drill.CHANGE) && left < drill.secs * LOW_FROM[level - 3]) { lowToo = true; lowAt = t; tell(Line.LOW_TOO) }
                if (drill == Drill.EYES && !passing) {
                    if (want == null) { if (wantAge > nextSign && t - bounceAt < 1.6f && left > 2.5f) sign() }
                    else if (wantAge > 4.8f - 0.55f * level) { run = 0; no = 1f; good = false; sound(Sound.MISS); remind(when (want) { Want.LOW -> Line.MISSED_LOW; Want.HIGH -> Line.MISSED_HIGH; else -> Line.MISSED }, 1); rest() }
                    else if (!hinted && wantAge > 1.3f) hint(false)
                } else if (drill == Drill.HEIGHT && wantAge > 9f && !passing) turn() else if (drill == Drill.SHIELD && wantAge > 10f && !passing) flank()
                if (drill == Drill.JUMP) { if (wantAge > 5f && score == 0) { wantAge = 0f; call(Line.W_JUMP) } }
                else if (drill == Drill.PIVOT) { if (wantAge > 5f) { wantAge = 0f; call(Line.W_PIVOT) } }
                else if (t - bounceAt > (if (lesson) 7f else 2.6f) && here && !passing && !gone && drill != Drill.MATCH && halt == Halt.RUN) call(Line.W_STILL, 5f)
                if (phase == Phase.PLAY && left <= 0f && drill != Drill.MATCH) { left = 0f; done() } else if (away > 25f) go(Phase.WAIT)
            }
            Phase.DONE -> if (age > max(3.4f, lasts(line ?: Line.GOAL) + 0.8f)) goTo(part + 1)
            Phase.CARD -> {
                val n = next
                if (cardStep == 0 && age > 4f && n != null) { cardStep = 1; tell(when (n) { Stat.DRIVE -> Line.N_DRIVE; Stat.PIVOT -> Line.N_PIVOT; Stat.SHIELD -> Line.N_SHIELD; Stat.STOP -> Line.N_STOP; else -> Line.entries[Line.N_RIGHT.ordinal + n.ordinal] }) }
                if ((cardStep == 1 || cardStep == 0 && n == null) && age > 8.5f) { cardStep = 2; bigger = all.any { it.who >= 0 && diary.place(it.who) > place }; if (bigger) tell(Line.BIGGER) else if (up1) tell(Line.LEVEL) }
                if (cardStep <= 2 && age > (if (up1 || bigger) 13f else 9f)) { cardStep = 3; tell(Line.AGAIN) }
                if (away > 60f) { go(Phase.WAIT); solo(); newcomer(); line = null }
            }
            Phase.PICK -> picking(dt)
        }
        if (phase != Phase.CARD && phase != Phase.WAIT && phase != Phase.PLAY && phase != Phase.PICK && away > 25f) go(Phase.WAIT)
        if (phase == Phase.WAIT && away > 6f) { solo(); newcomer(); asleep = false }
    }
    private var counted = 0

    companion object {
        const val G = 9.81f
        /**
         * The knee, share of the height; and the time a ball that stays under it takes, s, for a grown-up. A little over the real one:
         * the hand on the ball is seen as a part of it, and the owner's "under the knee" was 62..72 cm in 0.40..0.53 s.
         */
        const val LOW = 0.33f
        const val LOW_GAP = 0.535f
        /** The weak hand first: children who began with it learned more, with both (Stöckel, Weigelt, Krug 2011). */
        val SEQ = listOf(Drill.LEFT, Drill.RIGHT, Drill.HEIGHT, Drill.CHANGE, Drill.DRIVE, Drill.LEGS, Drill.PIVOT, Drill.SHIELD, Drill.STOP, Drill.EYES, Drill.JUMP)
        /** One training and the next: the second builds on the first (driving, then keeping it from somebody; the pivot, then a stop with it). */
        val PLANS = listOf(SEQ - setOf(Drill.CHANGE, Drill.SHIELD, Drill.STOP), listOf(Drill.LEFT, Drill.RIGHT, Drill.CHANGE, Drill.SHIELD, Drill.LEGS, Drill.STOP, Drill.EYES, Drill.JUMP))
        private val LESSON = arrayOf(Line.L1, Line.L2, Line.L3, Line.L4)
        /** The cones are this far to each side of where they stand, m. */
        const val DRIVE_M = 0.6f
        /** At levels 3, 4, 5: low too from this part of the drill on. */
        private val LOW_FROM = floatArrayOf(0.5f, 0.67f, 0.92f)
        val SIGNS = listOf(Want.RIGHT, Want.LEFT, Want.LOW, Want.HIGH)
        /** A correction heard once, twice, three times in a drill: so long until it is heard again, s. */
        private val QUIET = floatArrayOf(8f, 14f, 22f)
        private val PRAISE = arrayOf(Line.P1, Line.P2, Line.P3, Line.P4)
    }
}
