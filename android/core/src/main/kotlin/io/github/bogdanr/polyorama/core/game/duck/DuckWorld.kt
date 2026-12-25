package io.github.bogdanr.polyorama.core.game.duck

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** How the duck behaves: [LOG] sits and waits, [POND] swims and dives when it sees the ball coming, [SKY] flies past. */
enum class DuckLevel(val id: String) {
    LOG("easy"), POND("medium"), SKY("hard");
    companion object { val ids = values().map { it.id }; fun of(s: String?) = values().firstOrNull { it.id == s } ?: LOG }
}

/**
 * The sly duck (plan 2026-12-24-polyorama-ball-games-v1): a real ball thrown at a duck on a pond on the wall.
 *
 * [DuckLevel.LOG] = it sits. [DuckLevel.POND] = it shows itself for a few seconds, bubbles telling where, and is gone again:
 * be ready and be quick. A slow lob it sees coming it also dodges, while it watches; a throw is on the wall 0.2-0.3 s after the
 * Kinect sees it, too soon for more than that (owner, 2026-12-25). [DuckLevel.SKY] = it flies past: throw ahead of it.
 *
 * It keeps itself at the right difficulty for whoever throws: a hit makes the duck a little smaller, a miss makes it bigger,
 * so that about six throws in ten hit ([skillAfter]); the slyer the level, the smaller it starts ([base]).
 *
 * **Points** (owner 2026-12-25): each hit [points] of the level, a little more for the head or from afar, times [mult]. The
 * multiplier grows with every hit that follows the last one before the [heat] runs out, and falls by one with a miss or when
 * it does. Ten feathers end the run: its points against this home's record for the level, and the duck becomes one level slyer.
 *
 * **Others on the pond** ([others]): the dragonfly is small and seldom still, and worth the most; the frog on its pad a little;
 * ducklings that cross in front cost points and the multiplier.
 *
 * **It is afraid of people** ([near]): whoever stands at the wall next to it makes it dive and come up elsewhere, or stay under
 * until they step back, and a throw from there is no hit.
 *
 * Metres on the wall: x from the picture's left edge, y up from its bottom edge. Not thread-safe.
 */
class DuckWorld(
    /** The picture, m. */
    val w: Double, val h: Double,
    /** The highest a ball is still seen on the wall, m above the picture's bottom (p3: the Kinect sees 2.0 m of wall). */
    val top: Double = h * 0.78,
    seed: Int = 1,
    /** The frog sits at the left: where the Kinect sees less of the right (a ball must be seen coming). */
    val frogLeft: Boolean = false,
) {
    enum class Mode { SIT, SWIM, DIVE, UNDER, RISE, FLY, TUMBLE, SLIDE, PLUNGE, SUNK, GRUMPY }
    /** How it falls when it is hit; never twice the same. */
    enum class Fall { CART, BACK, STIFF, SKIP }
    /** What it does with its head while it sits or swims. */
    enum class Mood { WATCH, AHEAD, AWAY, PREEN, DABBLE, ALARM }
    enum class Sound { QUACK, SCOLD, LAUGH, HIT, SPLASH, PLOP, SURFACE, FLAP, FEATHER, LEVEL, THUD, PEEP, CROAK, BUZZ }
    class Event(val sound: Sound, val x: Double, val strength: Double = 1.0)
    enum class Fx { SPLASH, RING, FEATHER, DROP, SPOT, POINTS }
    /** Something short-lived: [a] seconds old of [life]; [kind] picks the picture. */
    class Bit(val fx: Fx, var x: Double, var y: Double, var vx: Double, var vy: Double, val life: Double, val kind: Int, val size: Double) {
        var a = 0.0; var rot = 0.0; var vr = 0.0
        /** [Fx.POINTS]: how many, and why more. */
        var points = 0; var extra: Extra? = null
    }
    enum class Extra { HEAD, FAR, DRAGONFLY, FROG, DUCKLING }
    /** A finished run of ten feathers. */
    class Run(val level: DuckLevel, val points: Int, val seconds: Int, val record: Int, val isRecord: Boolean)
    /** What became of a throw. */
    enum class Throw { HIT, MISS, CLOSE, DRAGONFLY, FROG, DUCKLING }

    private val rnd = Random(seed)
    /** The water's surface, m above the picture's bottom. */
    val water = h * 0.21

    var level = DuckLevel.LOG
        set(v) { if (field != v) { field = v; fresh(); settle() } }
    /** Feathers won on this level, 0..[FULL]. */
    var feathers = 0; private set
    var throws = 0; private set
    var hits = 0; private set
    var streak = 0; private set
    var bestStreak = 0; private set
    /** This run's points, the multiplier (1..[MULT]) and how much of its time is left (0..1). */
    var score = 0; private set
    var mult = 1; private set
    private var heatS = 0.0
    val heat get() = if (mult > 1) (heatS / window()).coerceIn(0.0, 1.0) else 0.0
    private var runS = 0.0
    /** The best run of each level so far, by [DuckLevel.ordinal]; the game keeps them. */
    val records = IntArray(DuckLevel.values().size)
    var lastRun: Run? = null; private set
    /** Since the last hit and the last miss, s: for the ones who watch. */
    var hitAge = 99.0; private set
    var missAge = 99.0; private set
    /** The last splash: how long ago, where and how hard; what floats and stands in the water moves with it. */
    var splashAge = 99.0; private set
    var splashX = 0.0; private set
    var splashSize = 0.0; private set
    /** Since a throw from too near, s. */
    var closeAge = 99.0; private set
    /** The outline of each picture; without it an oval and a round head. */
    var shape: DuckShape? = null

    /** Somebody in the room: where along the picture and how far from the wall, m. */
    class Near(val x: Double, val off: Double)
    var people: List<Near> = emptyList(); private set
    private var scare = 0.0
    /** It would come up, but there is somebody at the wall. */
    val hiding get() = mode == Mode.UNDER && age > stay && scaredEverywhere()

    /** A new level just began: seconds since, for the screen's word. */
    var levelAge = 99.0; private set

    // the duck
    var x = w * 0.3; private set
    /** Its water line or feet; under water while diving. */
    var y = 0.0; private set
    var vx = 0.0; private set
    private var vy = 0.0
    var mode = Mode.SIT; private set
    var mood = Mood.WATCH; private set
    var fall = Fall.CART; private set
    /** Seconds in [mode] and in [mood]. */
    var age = 0.0; private set
    var moodAge = 0.0; private set
    /** 0 looks where it swims, 1 looks at you. */
    var look = 0.0; private set
    /** Facing right. */
    var right = true; private set
    var rot = 0.0; private set
    var hat = false; private set
    /** How well the throws go: under 1 = it had to become smaller. */
    var skill = 1.0; private set
    /** How big it is drawn, 1 = 57 cm. */
    val size get() = base(level) * skill
    /** Bill open (0..1): it is quacking. */
    var bill = 0.0; private set
    var beat = 0.0; private set
    private var bob = 0.0
    private var stay = 2.0
    private var target = w * 0.3
    private var slot = 0
    private var dizzy = 0.0
    private var flight = 0.0
    private var flightY = 0.0
    private var nextQuack = 3.0
    /** On the pond: how long it still shows itself, s; and whether it is under where it will come up. */
    private var show = 0.0
    private var placed = false

    /** The log's middle; it drifts to where the duck comes up next. */
    var logX = w * 0.3; private set
    private var logTo = w * 0.3
    /** A big duck has a bigger log. */
    val logSize get() = max(1.0, 0.7 * size)
    val logTop get() = water + 0.17 * logSize + 0.008 * sin(bob * 1.3)

    /** The dragonfly, the frog and the ducklings. */
    val others = DuckOthers(w, water, top, rnd, frogLeft)

    val bits = ArrayList<Bit>()
    private val events = ArrayList<Event>()

    /** The sounds since the last call. */
    fun take(): List<Event> { if (events.isEmpty()) return emptyList(); val o = ArrayList(events); events.clear(); return o }

    init { settle() }

    private fun settle() {
        hat = false; rot = 0.0; vx = 0.0; vy = 0.0
        when (level) {
            DuckLevel.LOG -> { mode(Mode.SIT); x = logX; y = logTop; mood(Mood.WATCH, 2.0) }
            DuckLevel.POND -> { mode(Mode.UNDER); stay = 0.7; mood(Mood.AHEAD, 2.0) }
            DuckLevel.SKY -> launch()
        }
    }

    private fun fresh() { feathers = 0; score = 0; mult = 1; heatS = 0.0; runS = 0.0 }

    /** Where the people are now (each Kinect frame). */
    fun near(p: List<Near>) { people = p }

    /** Somebody is so near the wall, and so near [px] along it, that one could touch the duck there. */
    private fun scared(px: Double) = people.any { it.off < CLOSE && abs(it.x - px) < BESIDE }
    private fun scaredEverywhere() = if (level == DuckLevel.SKY) people.any { it.off < CLOSE } else scared(w * 0.26) && scared(w * 0.74)

    private fun mode(m: Mode) { mode = m; age = 0.0 }
    private fun mood(m: Mood, s: Double) { mood = m; moodAge = 0.0; stay = s }
    private fun say(s: Sound, strength: Double = 1.0) { events.add(Event(s, (x / w).coerceIn(0.0, 1.0), strength)) }
    private fun quack(s: Sound = Sound.QUACK) { say(s); bill = 1.0 }

    /** It would see a ball coming now. */
    val watching get() = (mode == Mode.SIT || mode == Mode.SWIM) && look > 0.6 && dizzy <= 0
    /** It can be hit. */
    val there get() = mode != Mode.UNDER && mode != Mode.SUNK && mode != Mode.TUMBLE && mode != Mode.SLIDE && mode != Mode.PLUNGE && !(mode == Mode.DIVE && age > DIVE_OPEN)

    // ---- the ball ---------------------------------------------------------------------------------------------------

    /**
     * A ball is on its way to ([bx], [by]), there in [inS] seconds. On the pond a duck that watches dives; it needs
     * [REACT] s to notice. A ball far off it only follows with its eyes.
     */
    fun coming(bx: Double, by: Double, inS: Double) {
        if (level != DuckLevel.POND || !watching || mode != Mode.SWIM) return
        if (hypot(bx - x, by - (y + 0.2 * size)) > 0.9 || inS < REACT * 0.5) return
        dive()
    }

    /**
     * The ball touched the wall at ([bx], [by]) while the wall showed the duck of [ago] s before now, thrown by somebody [from] m
     * from the wall (null = not seen).
     */
    fun ball(bx: Double, by: Double, ago: Double = 0.0, from: Double? = null): Throw {
        throws++
        val d = away(bx, by, ago)
        if (from != null && from < CLOSE) {
            say(Sound.LAUGH); bill = 1.0; closeAge = 0.0
            if (mode == Mode.SIT || mode == Mode.SWIM || mode == Mode.GRUMPY) scare = 1.0
            return Throw.CLOSE
        }
        if (there && d <= 0.0) { hit(bx, by, ago, from); return Throw.HIT }
        others.ball(bx, by)?.let { return other(it, bx, by) }
        miss(bx, by, d)
        others.near(bx, by)
        return Throw.MISS
    }

    /** Something else than the duck was struck. */
    private fun other(e: Extra, bx: Double, by: Double): Throw {
        val at = (bx / w).coerceIn(0.0, 1.0)
        val p = when (e) { Extra.DRAGONFLY -> 30 * mult; Extra.FROG -> 5; else -> -min(15, score) }
        score += p
        bits.add(Bit(Fx.POINTS, bx, by + 0.12, 0.0, 0.32, 1.6, 0, 1.0).also { it.points = if (e == Extra.DUCKLING) -15 else p; it.extra = e })
        return when (e) {
            Extra.DRAGONFLY -> { events.add(Event(Sound.BUZZ, at)); if (mult > 1) heatS = window(); Throw.DRAGONFLY }
            Extra.FROG -> { events.add(Event(Sound.CROAK, at)); events.add(Event(Sound.PLOP, at)); splash(bx, 0.45, by); Throw.FROG }
            else -> { mult = 1; heatS = 0.0; events.add(Event(Sound.PEEP, at)); splash(bx, 0.4, by); if (there) quack(Sound.SCOLD); Throw.DUCKLING }
        }
    }

    /** How far the ball's edge passes the duck shown [ago] s ago, m; 0 or less = touched, [GRACE] for the measuring. */
    fun away(bx: Double, by: Double, ago: Double = 0.0): Double {
        val s = size; val dir = if (right) 1 else -1
        val g = BALL + GRACE + (if (level == DuckLevel.LOG) 0.02 else 0.0) + MOVING * abs(vx)
        val dx = (bx - (x - vx * ago)) * dir; val dy = by - y
        // diving, it was still whole in the picture the thrower aimed at
        shape?.away(if (mode == Mode.DIVE) "swim0" else frame, dx, if (mode == Mode.DIVE) by - water else dy, s)?.let { return it - g }
        val fly = mode == Mode.FLY
        // the body, and in flight the wings with it
        val ax = 0.20 * s + g; val ay = (if (fly) 0.14 else 0.08) * s + g
        val body = (hypot((dx + (if (fly) 0.04 else 0.07) * s) / ax, (dy - (if (fly) 0.03 else 0.065) * s) / ay) - 1) * min(ax, ay)
        val at = head ?: return body
        return min(body, hypot(dx - at[0] * s, dy - at[1] * s) - (0.055 * s + g))
    }

    /** The picture it is drawn with (tools/ducks). */
    val frame: String get() {
        val two = if ((bob * 2.6).toInt() % 2 == 0) "0" else "1"
        return when (mode) {
            Mode.FLY -> "fly" + ((beat * 8).toInt() and 7)
            Mode.TUMBLE -> when (fall) {
                Fall.CART -> "cart" + ((age / CART_S * 8).toInt() and 7)
                Fall.BACK, Fall.SKIP -> "back" + ((age * 9).toInt() and 3)
                Fall.STIFF -> "stiff" + ((age * 14).toInt() and 3)
            }
            Mode.SLIDE -> "slide" + ((age * 12).toInt() % 3)
            Mode.PLUNGE -> if (age < 0.12) "plunge0" else if (age < PLUNGE_S - 0.24) "plunge" + (1 + (age * 7).toInt() % 2) else if (age < PLUNGE_S - 0.12) "plunge3" else "plunge4"
            Mode.GRUMPY -> if (bill > 0.25) "grumpy1" else "grumpy0"
            Mode.RISE -> if (level == DuckLevel.LOG && !hat) "swim0" else "rise" + min(5, (age / RISE_S * 6).toInt())
            Mode.DIVE -> if (age < 0.05) "swim0" else "dive" + min(6, (age / DIVE_S * 7).toInt())
            Mode.UNDER, Mode.SUNK -> "swim0"
            else -> {
                val l = Math.round(look * 4).toInt()
                when {
                    mood == Mood.ALARM -> "alarm" + if ((bob * 7).toInt() % 2 == 0) "0" else "1"
                    l > 0 -> "look$l"
                    mood == Mood.PREEN -> "preen$two"
                    mood == Mood.DABBLE && mode == Mode.SWIM -> "dabble$two"
                    mood == Mood.AWAY -> "away"
                    else -> "swim0"
                }
            }
        }
    }

    /** The middle of its head in the picture shown (tools/ducks), m ahead of and above [x], [y] at size 1; null = under water. */
    private val head: DoubleArray? get() = when {
        mode == Mode.FLY -> FLYING
        mode == Mode.GRUMPY || hat -> SULKING
        mood == Mood.ALARM -> CALLING
        look > 0.1 -> doubleArrayOf(0.175 - 0.06 * look, 0.268 + 0.02 * look)
        mood == Mood.PREEN -> PREENING
        mood == Mood.DABBLE && mode == Mode.SWIM -> null
        mood == Mood.AWAY -> TURNED
        else -> AHEAD
    }

    private fun window() = 13.0 - mult

    private fun hit(bx: Double, by: Double, ago: Double, from: Double?) {
        hits++; streak++; bestStreak = max(bestStreak, streak); hitAge = 0.0
        val top = head?.let { hypot((bx - x + vx * ago) * (if (right) 1 else -1) - it[0] * size, by - y - it[1] * size) < 0.06 * size + 0.03 } == true
        if (heatS > 0) mult = min(MULT, mult + 1)
        heatS = window()
        val p = (points(level) + (if (top) 5 else 0) + if (from != null && from > FAR) 5 else 0) * mult
        score += p
        bits.add(Bit(Fx.POINTS, bx, by + 0.1, 0.0, 0.32, 1.5, 0, 1.0).also { it.points = p; it.extra = if (top) Extra.HEAD else if (from != null && from > FAR) Extra.FAR else null })
        say(Sound.HIT)
        for (k in 0 until 9) feather(bx, by, 1.0)
        if (mode == Mode.GRUMPY) {
            // it was scolding already: the hat flies off, and it goes under for shame
            if (hat) bits.add(Bit(Fx.SPOT, x, y + 0.4 * size, 0.6 * (if (bx < x) 1 else -1), 1.6, 1.6, 9, size).also { it.vr = 300.0 })
            hat = false
        }
        skill = skillAfter(skill, true)
        feathers++
        say(Sound.FEATHER, feathers.toDouble() / FULL)
        // away from the ball, but never out of the picture; another fall than the last one
        var to = if (bx < x) 1 else -1
        if (x < 0.9) to = 1 else if (x > w - 0.9) to = -1
        fall = Fall.values().filter { it != fall }.random(rnd)
        val fly = mode == Mode.FLY
        when (fall) {
            Fall.CART -> { vx = 0.6 * to; vy = if (fly) 0.9 else 2.4 }
            Fall.BACK -> { vx = 0.4 * to; vy = if (fly) 0.5 else 1.9 }
            Fall.STIFF -> { vx = 0.0; vy = if (fly) 0.0 else 1.5 }
            Fall.SKIP -> { vx = 1.25 * to; vy = if (fly) 0.2 else 1.1; right = to > 0 }
        }
        rot = 0.0
        if (!fly) y += 0.12 * size
        mode(Mode.TUMBLE)
        say(Sound.SCOLD, 0.6); bill = 1.0
    }

    private fun miss(bx: Double, by: Double, d: Double) {
        streak = 0; missAge = 0.0
        if (mult > 1) mult--
        skill = skillAfter(skill, false)
        if (by < water + 0.02) { splash(bx, 0.7); events.add(Event(Sound.SPLASH, bx / w, 0.7)) }
        else { bits.add(Bit(Fx.SPOT, bx, by, 0.0, 0.0, 0.6, 0, 1.0)); events.add(Event(Sound.THUD, bx / w)) }
        if (mode != Mode.SIT && mode != Mode.SWIM) return
        right = if (abs(bx - x) > 0.15) bx > x else right
        if (d < 0.25) { mood(Mood.ALARM, 0.9); quack(); feather(x, y + 0.25 * size, 0.4) }
        else { mood(Mood.WATCH, 2.4); say(Sound.LAUGH); bill = 1.0; nextQuack = 6.0 }
    }

    private fun feather(fx: Double, fy: Double, up: Double) {
        val a = rnd.nextDouble() * PI
        val v = up * (0.5 + rnd.nextDouble())
        bits.add(Bit(Fx.FEATHER, fx, fy, cos(a) * v, 0.4 + sin(a) * v, 6.0 + 3 * rnd.nextDouble(), rnd.nextInt(4), 0.8 + 0.5 * rnd.nextDouble())
            .also { it.rot = rnd.nextDouble() * 360; it.vr = 200 * (rnd.nextDouble() - 0.5) })
    }

    /** [s] 1 = the duck falling in; under 0.6 a small one. */
    private fun splash(sx: Double, s: Double, sy: Double = water) {
        if (splashAge > 0.5 || s >= splashSize) { splashAge = 0.0; splashX = sx; splashSize = s }
        bits.add(Bit(Fx.SPLASH, sx, min(sy, water), 0.0, 0.0, if (s > 0.6) 1.0 else 0.62, if (s > 0.6) 0 else 1, s))
        for (k in 0..2) bits.add(Bit(Fx.RING, sx, min(sy, water), 0.0, 0.0, 1.5, k, s).also { it.a = -0.22 * k })
    }

    // ---- time -------------------------------------------------------------------------------------------------------

    fun step(dt: Double) {
        if (dt <= 0) return
        val d = min(dt, 0.1)
        age += d; moodAge += d; levelAge += d; bob += d; dizzy = max(0.0, dizzy - d)
        bill = max(0.0, bill - d * 3.2); hitAge += d; missAge += d; closeAge += d; splashAge += d
        if (throws > 0 && feathers < FULL) runS += d
        if (heatS > 0) { heatS -= d; if (heatS <= 0 && mult > 1) { mult--; heatS = if (mult > 1) window() else 0.0 } }
        // somebody comes near: it does not wait for them
        if ((mode == Mode.SIT || mode == Mode.SWIM || mode == Mode.GRUMPY && age > 0.4 && feathers < FULL) && scared(x)) scare += d else scare = max(0.0, scare - 2 * d)
        if (scare > 0.15 && (mode == Mode.SIT || mode == Mode.SWIM || mode == Mode.GRUMPY)) { scare = 0.0; hat = false; leave() }
        logX += (logTo - logX) * (1 - exp(-d * 1.6))
        val it = bits.iterator()
        while (it.hasNext()) {
            val b = it.next()
            b.a += d
            if (b.a > b.life) { it.remove(); continue }
            if (b.fx == Fx.FEATHER) { // falls like one: slow, swinging, and rests on the water
                b.vx += (0.25 * sin(b.a * 5 + b.kind) - b.vx) * min(1.0, d * 3); b.vy += (-0.28 - b.vy) * min(1.0, d * 3.5)
                b.y = max(water, b.y + b.vy * d)
                if (b.y > water) { b.x += b.vx * d; b.rot += b.vr * d } else b.x += 0.02 * sin(b.a + b.kind) * d
            } else if (b.fx != Fx.RING && b.fx != Fx.SPLASH) { b.vy -= if (b.kind == 9) 5 * d else 0.0; b.x += b.vx * d; b.y += b.vy * d; b.rot += b.vr * d }
        }
        val wantLook = if (mood == Mood.WATCH || mode == Mode.GRUMPY) 1.0 else 0.0
        look += (wantLook - look).coerceIn(-d / 0.16, d / 0.16)
        when (mode) {
            Mode.SIT -> { x = logX; y = logTop; vx = 0.0; moods(d) }
            Mode.SWIM -> swim(d)
            Mode.DIVE -> {
                x += vx * d; vx *= exp(-d * 3)
                // off the log it hops down first
                y += (water + ripple() - y) * min(1.0, d * 14)
                if (age >= DIVE_S * 0.55 && age - d < DIVE_S * 0.55) splash(x + (if (right) 0.1 else -0.1) * size, 0.35)
                if (age >= DIVE_S) { mode(Mode.UNDER); stay = (0.9 + 0.9 * rnd.nextDouble()) * (if (mult > 1) 0.6 else 1.0); rot = 0.0 }
            }
            Mode.UNDER -> {
                y = water - 1
                if (level == DuckLevel.POND && !scaredEverywhere()) {
                    if (!placed || scared(x)) { x = spot(); if (scared(x)) x = safe(); placed = true }
                    // bubbles where it will come up: get ready
                    if (age % 0.3 < d) bits.add(Bit(Fx.RING, x + 0.06 * (rnd.nextDouble() - 0.5), water, 0.0, 0.0, 0.7, 0, 0.3))
                }
                if (age >= stay) {
                    if (!scaredEverywhere()) rise(false)
                    // bubbles: it is down there
                    else if (age % 0.9 < d) bits.add(Bit(Fx.RING, x.coerceIn(0.4, w - 0.4), water, 0.0, 0.0, 1.5, 0, 0.35))
                }
            }
            Mode.RISE -> {
                val log = level == DuckLevel.LOG && !hat
                val k = min(1.0, age / if (log) 0.3 else RISE_S)
                y = if (log) floor() - 0.5 * size * (1 - k) * (1 - k) else floor()
                rot = 0.0
                if (k >= 1) {
                    if (hat) { mode(Mode.GRUMPY); quack(Sound.SCOLD) }
                    else if (level == DuckLevel.LOG) { mode(Mode.SIT); mood(Mood.WATCH, 2.5) }
                    // out of breath: a moment in which it does not watch
                    else { mode(Mode.SWIM); dizzy = 0.8; show = 6.5 - 0.25 * feathers; mood(Mood.AHEAD, 1.1); target = spot() }
                }
            }
            Mode.GRUMPY -> {
                y = water + ripple()
                if (age > 0.75 && age - d <= 0.75 || age > 1.5 && age - d <= 1.5) quack(Sound.SCOLD)
                if (age > if (mult > 1) GRUMPY_S * 0.75 else GRUMPY_S) { hat = false; if (feathers >= FULL) next() else leave() }
            }
            Mode.TUMBLE -> {
                // struck stiff it hangs in the air for a moment, as they do in films, and then drops
                if (fall == Fall.STIFF && vy <= 0 && age < STIFF_S) { vy = 0.0; y += 0.01 * sin(age * 40) } else vy -= (if (fall == Fall.STIFF) 9.0 else 6.0) * d
                x = (x + vx * d).coerceIn(0.35, w - 0.35); y += vy * d
                if (fall != Fall.STIFF) rot = (if (fall == Fall.BACK) 14 else 0) * sin(age * 7)
                if (y < water && vy < 0) {
                    y = water; rot = 0.0; vy = 0.0
                    say(Sound.SPLASH)
                    if (fall == Fall.SKIP) { splash(x, 0.5); mode(Mode.SLIDE) } else { splash(x, 1.0); mode(Mode.PLUNGE) }
                }
            }
            Mode.SLIDE -> {
                x = (x + vx * d).coerceIn(0.35, w - 0.35); vx *= exp(-d * 1.5)
                // two hops, each lower
                val h = if (age < 0.36) 0.09 * sin(PI * age / 0.36) else if (age < 0.62) 0.04 * sin(PI * (age - 0.36) / 0.26) else 0.0
                y = water + h
                if (age - d < 0.36 && age >= 0.36 || age - d < 0.62 && age >= 0.62) { splash(x, 0.45); say(Sound.PLOP) }
                if (age > SLIDE_S) { splash(x, 0.55); say(Sound.PLOP); mode(Mode.PLUNGE); vx = 0.0 }
            }
            Mode.PLUNGE -> { y = water; if (age > PLUNGE_S) { mode(Mode.SUNK); y = water - 1 } }
            Mode.SUNK -> if (age % 0.25 < d && age < 0.5) bits.add(Bit(Fx.RING, x + 0.1 * (rnd.nextDouble() - 0.5), water, 0.0, 0.0, 0.7, 0, 0.3)) else if (age > 0.6) { hat = true; mode(Mode.RISE); say(Sound.SURFACE); splash(x, 0.4); right = x < w / 2 }
            Mode.FLY -> fly(d)
        }
        others.step(d, level, feathers)
    }

    private fun floor() = if (level == DuckLevel.LOG && !hat) logTop else water + ripple()
    private fun ripple() = 0.012 * sin(bob * 2.1) + 0.006 * sin(bob * 3.7)

    /** Up again from under the water; on the easy level, onto the log where it has drifted to. */
    private fun rise(wearing: Boolean) {
        hat = wearing
        if (level == DuckLevel.SKY) { launch(); return }
        if (level == DuckLevel.LOG) { if (scared(logTo)) { logTo = safe(); logX = logTo }; x = logX } else if (!placed) { x = spot(); if (scared(x)) x = safe() }
        placed = false
        right = x < w / 2
        vx = 0.0
        mode(Mode.RISE); say(Sound.SURFACE); splash(x, 0.4)
    }

    private fun dive() { mode(Mode.DIVE); vx *= 0.4; say(Sound.PLOP) }

    /** After scolding: under again, and up somewhere else, left and right in turn. */
    private fun leave() {
        slot = 1 - slot
        if (level == DuckLevel.LOG) logTo = side(slot)
        mode(Mode.DIVE); say(Sound.PLOP)
    }

    private fun next() {
        val best = records[level.ordinal]
        lastRun = Run(level, score, runS.toInt(), max(best, score), score > best)
        records[level.ordinal] = max(best, score)
        fresh(); levelAge = 0.0; say(Sound.LEVEL)
        val n = DuckLevel.values()
        if (level.ordinal < n.size - 1) level = n[level.ordinal + 1] else leave()
    }

    private fun side(s: Int) = w * (if (s == 0) 0.18 + 0.17 * rnd.nextDouble() else 0.65 + 0.17 * rnd.nextDouble())
    private fun spot(): Double { slot = 1 - slot; return side(slot) }

    /** The side with nobody at it. */
    private fun safe(): Double {
        fun room(s: Int) = people.filter { it.off < CLOSE }.minOfOrNull { abs(it.x - w * (if (s == 0) 0.26 else 0.74)) } ?: 9.0
        slot = if (room(0) > room(1)) 0 else 1
        return side(slot)
    }

    /** What the head does next, and the little noises. */
    private fun moods(d: Double) {
        nextQuack -= d
        if (nextQuack < 0) { nextQuack = 4.0 + 5 * rnd.nextDouble(); if (mood == Mood.WATCH || mood == Mood.AHEAD) quack() }
        if (moodAge < stay) return
        val sly = level == DuckLevel.POND
        if (mood == Mood.WATCH || mood == Mood.ALARM) {
            // looks elsewhere: the moment to throw
            val r = rnd.nextDouble()
            val m = when { r < 0.4 -> Mood.PREEN; r < 0.7 && mode == Mode.SWIM -> Mood.DABBLE; r < 0.75 -> Mood.AHEAD; else -> Mood.AWAY }
            mood(m, if (sly) 1.7 + 1.3 * rnd.nextDouble() else 1.5 + rnd.nextDouble())
        } else mood(Mood.WATCH, if (sly) 1.3 + 1.6 * rnd.nextDouble() else 2.0 + 1.5 * rnd.nextDouble())
    }

    private fun swim(d: Double) {
        y = water + ripple()
        moods(d)
        show -= d
        if (show <= 0) { leave(); return }
        if (abs(target - x) < 0.08) target = spot()
        // it holds still while it has its head in its feathers or under the water, slower while it watches
        val v = when (mood) { Mood.PREEN, Mood.DABBLE -> 0.03; Mood.WATCH -> 0.16; Mood.ALARM -> 0.45; else -> 0.3 }
        val want = if (target > x) v else -v
        vx += (want - vx) * min(1.0, d * 2.5)
        x = (x + vx * d).coerceIn(0.3, w - 0.3)
        if (abs(vx) > 0.05) right = vx > 0
    }

    private fun launch() {
        slot = 1 - slot
        right = slot == 0
        x = if (right) -0.4 else w + 0.4
        vx = (if (right) 1 else -1) * (0.8 + 0.35 * rnd.nextDouble())
        flightY = water + 0.45 + (top - 0.25 - water - 0.45) * rnd.nextDouble()
        y = flightY; flight = rnd.nextDouble() * 6
        hat = false; rot = 0.0; mode(Mode.FLY); mood(Mood.AHEAD, 99.0)
        quack()
    }

    private fun fly(d: Double) {
        x += vx * d; beat = (beat + d * 3.4) % 1.0
        y = flightY + 0.10 * sin(age * 1.7 + flight)
        rot = 6 * cos(age * 1.7 + flight)
        if ((age % 1.4) < d) say(Sound.FLAP, 0.6)
        if (x < -0.6 || x > w + 0.6) { mode(Mode.UNDER); stay = 0.6 + rnd.nextDouble() }
    }

    /** The wall is free, or somebody came: the duck looks up. */
    fun greet() { if (mode == Mode.SIT || mode == Mode.SWIM) { mood(Mood.WATCH, 2.2); quack() } }

    companion object {
        private val AHEAD = doubleArrayOf(0.175, 0.268)
        private val TURNED = doubleArrayOf(0.118, 0.255)
        private val PREENING = doubleArrayOf(0.07, 0.185)
        private val CALLING = doubleArrayOf(0.14, 0.339)
        private val SULKING = doubleArrayOf(0.13, 0.175)
        private val FLYING = doubleArrayOf(0.374, 0.16)
        const val FULL = 10
        const val GRUMPY_S = 2.3
        const val DIVE_S = 0.56
        /** So long into its dive a ball still counts, s (owner threw two such on 2026-12-25). */
        const val DIVE_OPEN = 0.42
        const val RISE_S = 0.55
        const val PLUNGE_S = 0.95
        const val SLIDE_S = 1.0
        const val STIFF_S = 0.55
        /** One turn head over heels, s. */
        const val CART_S = 0.62
        /** The duck's eye to its feet, s. */
        const val REACT = 0.18
        const val BALL = 0.033
        /** How wrong the measured place may be, m (1.2 to 9 cm on 2026-12-24). */
        const val GRACE = 0.05
        const val MIN = 0.6
        const val MAX = 1.8
        private const val DOWN = 0.95
        /** The multiplier's most. */
        const val MULT = 3
        /** How sure one is when the duck was where, s: what moves gets that much more room. */
        const val MOVING = 0.06
        /** Nearer to the wall than this one could touch the duck; and this near along the wall. */
        const val CLOSE = 1.9
        const val BESIDE = 1.3
        /** A throw from beyond this is from afar, m. */
        const val FAR = 2.6

        fun base(l: DuckLevel) = when (l) { DuckLevel.LOG -> 1.05; DuckLevel.POND -> 0.85; DuckLevel.SKY -> 0.8 }
        fun points(l: DuckLevel) = 10 + 5 * l.ordinal

        /** Smaller after a hit, bigger after a miss: level at six hits in ten. */
        fun skillAfter(s: Double, hit: Boolean) = (s * if (hit) DOWN else exp(-ln(DOWN) * 0.6 / 0.4)).coerceIn(MIN, MAX)
    }
}
