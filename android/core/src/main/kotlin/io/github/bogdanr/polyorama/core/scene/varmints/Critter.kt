package io.github.bogdanr.polyorama.core.scene.varmints

import io.github.bogdanr.polyorama.core.scene.Rnd
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** What the room does to the creatures near it, in world px (y down): hands and heads, and whoever steers one. */
class Stimuli {
    var n = 0
        private set
    val x = DoubleArray(MAX); val y = DoubleArray(MAX)
    /** How fast it moves, m/s. */
    val speed = DoubleArray(MAX)
    /** How far round it they mind it: 1 a hand, less for the rest of a body. */
    val reach = DoubleArray(MAX)
    fun clear() { n = 0 }
    fun add(px: Double, py: Double, mps: Double, far: Double = 1.0) { if (n < MAX) { x[n] = px; y[n] = py; speed[n] = mps; reach[n] = far; n++ } }

    private companion object { const val MAX = 48 }
}

/**
 * One creature with a will of its own. [step] moves it on by one tick; it draws every choice from its own random numbers
 * ([key] and the scene's seed), so each wall of the room comes to the same creature at the same place with no message.
 * When something touches it ([sense], [steer]) it is [owned] by that wall, which tells the others (see VarmintLink).
 *
 * World px, y down; [h] is where it heads, radians, y up.
 *
 * Keys of the rig (`k`), metres and seconds: `cruise`, `sprint`, `dash0`..`dash1` (how far it goes at once), `rest0`..`rest1`
 * (how long it stops), `wander` (radians its way sways), `turn` (radians a second), `shy` (how near a moving hand may
 * come), `climbs` 1 = comes up over the lower edge of a wall and goes down there (one too slow to cross the room), `bouts` (how often it stops before it leaves), `leap0`..`leap1` (frog).
 */
class Critter(val key: Long, val sp: Species, val rig: Rig, seed: Long, val worldW: Double, size: Double = 1.0) {
    enum class Mode { GO, STOP, LEAVE, FLEE, FREEZE, PILOT, GONE }

    var x = 0.0; var y = 0.0
    var h = 0.0
    /** Speed along [h], px/s. */
    var v = 0.0
    /** 0 on the wall .. 1 in the air. */
    var air = 0.0
    /** A leap's progress 0..1 (0 = none), and how low it crouches before it. */
    var leap = 0.0
    var crouch = 0.0
    var mode = Mode.GO
        private set
    /** Seconds since it last moved. */
    var still = 0.0
        private set
    var age = 0.0
        private set
    /** Turned round in profile: -1 left .. 1 right. */
    var face = 1.0
    /** Someone here had to do with it: this wall says where it is from now on. */
    var owned = false
    /** Another wall says where it is. */
    var foreign = false
    var foreignAt = 0.0
    /** Goes up each time another wall or hand takes it: the latest has the say. */
    var claim = 0
    /** Goes up each time it calls (a chirp, a croak), for the sound. */
    var calls = 0
        private set

    val gone get() = mode == Mode.GONE
    val floor get() = sp.move == Move.FLOOR
    val flies get() = sp.move == Move.FLUTTER || sp.move == Move.HOVER || sp.move == Move.SWOOP

    private var rng = Rnd.mix(key xor Rnd.mix(seed))
    private fun r(): Double { rng = Rnd.mix(rng); return (rng ushr 11) * (1.0 / (1L shl 53)) }
    private fun r(a: Double, b: Double) = a + (b - a) * r()

    private val m = Varmints.PX_PER_M * size
    private val d = Defaults.of(sp.move)
    private val cruise = rig.k("cruise", d.cruise) * m
    private val sprint = rig.k("sprint", d.cruise * 3) * m
    private val dash0 = rig.k("dash0", d.dash0) * m
    private val dash1 = rig.k("dash1", d.dash1) * m
    private val rest0 = rig.k("rest0", d.rest0)
    private val rest1 = rig.k("rest1", d.rest1)
    private val wander = rig.k("wander", d.wander)
    private val turn = rig.k("turn", d.turn)
    private val shy = rig.k("shy", d.shy) * m
    private val leap0 = rig.k("leap0", 0.12) * m
    private val leap1 = rig.k("leap1", 0.35) * m
    /** Room it needs to stand whole on one picture. */
    private val clear = min(rig.reach * m + EDGE, 0.45 * Varmints.WALL_H)

    /** After this long it goes, whatever it was doing: a slow one early enough to be away by [LIFE_S]. */
    private val goesAt = min(MAX_AGE_S, max(12.0, LIFE_S - 8 - 1.25 * (Varmints.WALL_H / 2 + 2.4 * clear) / cruise))

    private var bouts = (rig.k("bouts", d.bouts) * r(0.7, 1.4)).toInt().coerceAtLeast(1)
    private var gx = 0.0; private var gy = 0.0
    private var left = 0.0
    private var timer = 0.0
    private var leapS = 0.0; private var leapD = 0.0; private var leaps = 0
    private var p1 = r() * TAU; private var p2 = r() * TAU
    private var restH = PI / 2
    private var pilotX = 0.0; private var pilotY = 0.0; private var pilotIdle = 0.0
    private var calm = 0.0
    private var spin = 0.0
    private val climbs = floor && rig.k("climbs", 0.0) > 0
    private val tall = rig.parts.maxOf { it.py.max() } * m + 12
    /** 0 = still below the lower edge .. 1 = up on it. */
    private var up = 1.0
    /** How quickly it gets going and stops: a crow is no cockroach. */
    private val quick = if (floor) (1 / (0.35 + 2.2 * rig.length)).coerceIn(0.6, 1.0) else 1.0

    /** Comes onto wall [wall] from just behind one of its edges. */
    fun enter(wall: Int) {
        val out = clear + 10
        if (floor) {
            // Along the bottom edge from an end of the room, or from between two pictures.
            val dir = if (r() < 0.5) 1.0 else -1.0
            x = if (dir > 0) -out else worldW + out
            y = Varmints.WALL_H; face = dir; h = if (dir > 0) 0.0 else PI
            left = max(r(dash0, dash1), out + clear)
            if (climbs) { x = (wall + r(0.25, 0.75)) * Varmints.WALL_W; left = r(dash0, dash1); below() }
        } else {
            val x0 = wall * Varmints.WALL_W
            val top = r() < 0.5
            x = x0 + r(0.15, 0.85) * Varmints.WALL_W
            y = if (top) -out else Varmints.WALL_H + out
            if (sp.move == Move.SWOOP) { x = if (r() < 0.5) -out else worldW + out; y = r(0.15, 0.6) * Varmints.WALL_H }
            goal(wall)
            h = bearing()
            left = out + clear + r(dash0, dash1)
            if (flies) air = 1.0
        }
        mode = Mode.GO
    }

    /** Put down at ([px],[py]) by whoever steers it when there is nothing to steer. */
    fun place(px: Double, py: Double, heading: Double) { x = px; y = if (floor) Varmints.WALL_H else py; h = heading; face = if (cos(heading) < 0) -1.0 else 1.0 }

    /** It starts out of sight under the wall, if it is one that climbs up. */
    fun below() { if (climbs) { up = 0.0; y = Varmints.WALL_H + tall } }

    private fun wall() = floor(x / Varmints.WALL_W).toInt().coerceIn(0, walls() - 1)
    private fun walls() = max(1, floor(worldW / Varmints.WALL_W + 1e-6).toInt())

    private fun goal(w: Int) {
        val c = min(clear, 0.4 * Varmints.WALL_H)
        gx = w * Varmints.WALL_W + r(c, Varmints.WALL_W - c)
        gy = if (floor) Varmints.WALL_H else r(c, Varmints.WALL_H - c)
    }

    /** Mostly on the way it is going already: of three places the one that takes the least turning. */
    private fun nextGoal() {
        val w = wall()
        val n = when { r() > 0.25 -> w; r() < 0.5 -> w - 1; else -> w + 1 }
        var bx = 0.0; var by = 0.0; var best = 1e9
        repeat(3) {
            goal(if (n in 0 until walls()) n else w)
            val off = abs(wrap(bearing() - h)) + (if (hypot(gx - x, gy - y) < 120) 2.0 else 0.0)
            if (off < best) { best = off; bx = gx; by = gy }
        }
        gx = bx; gy = by
    }

    private fun bearing() = atan2(-(gy - y), gx - x)

    /** It stands whole on one picture, not cut by an edge or by the dark between two. */
    fun whole(): Boolean {
        val u = x - wall() * Varmints.WALL_W
        return u in clear..Varmints.WALL_W - clear && (floor || y in clear * 0.8..Varmints.WALL_H - clear * 0.8)
    }

    private fun stop(s: Double) { mode = Mode.STOP; timer = s; restH = PI / 2 + r(-0.5, 0.5); if (r() < 0.3) calls++ }

    private fun rest(): Double { val u = r(); return rest0 + (rest1 - rest0) * u * u }

    private fun go() {
        if (--bouts <= 0) { leave(); return }
        mode = Mode.GO
        left = r(dash0, dash1)
        if (floor) { if (r() < 0.22 && whole()) { h = if (cos(h) > 0) PI else 0.0 } } else nextGoal()
        // A tree frog climbs about hand over hand; now and then it leaps instead.
        if (sp.move == Move.HOP) leaps = if (r() < 0.35) 1 + (r() * 1.4).toInt() else 0
    }

    private fun leave() {
        mode = Mode.LEAVE
        val out = clear * 1.3 + 40
        if (floor) { gx = if (cos(h) > 0) worldW + out else -out; gy = y }
        else if (sp.move == Move.SWOOP) { gx = if (cos(h) > 0) worldW + out else -out; gy = y - r(0.0, 200.0) }
        else { gx = x + r(-150.0, 150.0); gy = if (y < Varmints.WALL_H / 2) -out else Varmints.WALL_H + out }
        leaps = if (r() < 0.5) 2 else 0
    }

    private fun outside(): Boolean {
        val out = clear + 5
        return x < -out || x > worldW + out || (!floor && (y < -out || y > Varmints.WALL_H + out))
    }

    private fun wave(rate: Double) = 0.6 * sin(age * rate + p1) + 0.4 * sin(age * rate * 2.3 + p2)

    /**
     * Hands and heads near it. One that moves nearby makes it hold still; one that comes close makes it run; one that keeps
     * still is part of the room.
     */
    fun sense(s: Stimuli) {
        if (foreign || mode == Mode.GONE || s.n == 0) { calm += 1; return }
        var best = 1e9; var bx = 0.0; var by = 0.0; var fast = 0.0
        for (i in 0 until s.n) {
            if (s.speed[i] < SEEN_MPS) continue
            val dd = hypot(s.x[i] - x, s.y[i] - y) / s.reach[i]
            if (dd < best) { best = dd; bx = s.x[i]; by = s.y[i]; fast = s.speed[i] }
        }
        val fright = shy * (0.7 + 0.5 * min(1.0, fast))
        if (best < fright) {
            owned = true
            if (mode != Mode.FLEE) { calls++; leaps = 2 }
            mode = Mode.FLEE; timer = 0.9
            var away = atan2(-(y - by), x - bx)
            // Not into the edge it stands at: along it.
            if (!floor) {
                val u = x - wall() * Varmints.WALL_W
                if ((y < clear && sin(away) > 0) || (y > Varmints.WALL_H - clear && sin(away) < 0)) away = if (cos(away) >= 0) 0.0 else PI
                if ((u < clear * 0.5 && cos(away) < 0 && x < clear) || (x > worldW - clear * 0.5 && cos(away) > 0)) away = if (sin(away) >= 0) PI / 2 else -PI / 2
            } else away = if (x >= bx) 0.0 else PI
            gx = x + cos(away) * m; gy = y - sin(away) * m
        } else if (best < 2.2 * shy && !flies && (mode == Mode.GO || mode == Mode.STOP || mode == Mode.FREEZE)) {
            if (mode != Mode.FREEZE) timer = 0.0
            owned = true
            mode = Mode.FREEZE; calm = 0.0
        }
    }

    /** Steered: ([dx],[dy]) is where to, right and up, 0..1 long (1 = as fast as it can). */
    fun steer(dx: Double, dy: Double, dt: Double) {
        if (hypot(dx, dy) > 0.12) { foreign = false; pilotX = dx; pilotY = dy; pilotIdle = 0.0; owned = true; mode = Mode.PILOT }
        else { pilotX = 0.0; pilotY = 0.0; pilotIdle += dt }
    }

    fun step(dt: Double) {
        if (mode == Mode.GONE) return
        age += dt
        val x0 = x; val y0 = y
        when {
            foreign -> {}
            sp.move == Move.HOP -> hop(dt)
            floor -> run(dt)
            flies -> fly(dt)
            else -> crawl(dt)
        }
        if (foreign) { x += cos(h) * v * dt; if (!floor) y -= sin(h) * v * dt }
        still = if (abs(v) < 2.0 && leap == 0.0 && air < 0.5) still + dt else 0.0
        if (floor) face += ((if (cos(h) >= 0) 1.0 else -1.0) - face).coerceIn(-dt / 0.11, dt / 0.11)
        if (mode == Mode.PILOT) {
            val c = clear * 0.7
            // It stays in the room; one just coming in is not pulled in at once.
            x = x.coerceIn(min(c, x0), max(worldW - c, x0)); if (!floor) y = y.coerceIn(min(c, y0), max(Varmints.WALL_H - c, y0))
            // Pushed against the edge of the room it stands: the other walls would else see it run on.
            if (leap == 0.0 && v > 0) v = min(v, hypot(x - x0, y - y0) / dt)
            if (pilotIdle > 4.0) { bouts = 3; stop(rest()) }
        } else if ((mode == Mode.LEAVE || mode == Mode.FLEE) && outside()) mode = Mode.GONE
        if (age > goesAt && mode != Mode.LEAVE && mode != Mode.PILOT && mode != Mode.FLEE) { bouts = 0; if (mode == Mode.GO || mode == Mode.STOP) leave() }
    }

    private fun pace(want: Double, dt: Double, quick: Double = 7.0) { v += (want - v) * (1 - exp(-quick * dt)); if (want == 0.0 && v < 1.0) v = 0.0 }

    /** Turns toward [to], at most [rate] radians a second; returns how far off it still is. */
    private fun turnTo(to: Double, rate: Double, dt: Double): Double {
        // Into the turn and out of it, not at full rate at once.
        val want = (wrap(to - h) * 6).coerceIn(-rate, rate)
        spin += (want - spin) * (1 - exp(-(if (air > 0.5) 9.0 else 14.0) * dt))
        h = wrap(h + spin * dt)
        return abs(wrap(to - h))
    }

    private fun crawl(dt: Double) {
        when (mode) {
            Mode.STOP -> { pace(0.0, dt, 14.0); timer -= dt; if (timer <= 0) go() }
            Mode.FREEZE -> { pace(0.0, dt, 25.0); timer += dt; calm += dt; if (calm > 1.5) stop(0.5) }
            Mode.PILOT -> {
                val p = min(1.0, hypot(pilotX, pilotY))
                if (p > 0) {
                    val off = turnTo(atan2(pilotY, pilotX), turn * 2.2, dt)
                    pace(steered(p) * (1 - 0.7 * min(1.0, off / 1.6)), dt, 10.0)
                } else pace(0.0, dt, 12.0)
            }
            else -> {
                val flee = mode == Mode.FLEE
                val sway = if (flee) 0.25 * wave(5.0) else wander * wave(1.3)
                val off = turnTo(bearing() + sway, if (flee) turn * 3 else turn, dt)
                pace((if (flee) sprint else cruise) * (1 - 0.85 * min(1.0, off / 1.2)), dt, if (flee) 14.0 else 7.0)
                val near = hypot(gx - x, gy - y)
                if (flee) { timer -= dt; if (timer <= 0) { if (r() < 0.55) leave() else { stop(1.0 + rest()) } } }
                else if (mode == Mode.GO) { left -= v * dt; if (near < 30) nextGoal(); if (left <= 0 && whole()) stop(rest()) }
            }
        }
        x += cos(h) * v * dt; y -= sin(h) * v * dt
    }

    /** The speed for a stick pushed [p] of the way: a walk for most of it, a run at the end. */
    private fun steered(p: Double) = if (p < 0.7) cruise * 1.3 * p / 0.7 else cruise * 1.3 + (max(sprint, cruise * 1.5) - cruise * 1.3) * (p - 0.7) / 0.3

    private fun run(dt: Double) {
        if (climbs) {
            up = (up + (if (mode == Mode.LEAVE) -dt else dt) / CLIMB_S).coerceIn(0.0, 1.0)
            if (up <= 0 && mode == Mode.LEAVE) { mode = Mode.GONE; return }
        }
        y = Varmints.WALL_H + tall * (1 - up * up * (3 - 2 * up))
        when (mode) {
            Mode.STOP -> { pace(0.0, dt, 11.0 * quick); timer -= dt; if (timer <= 0) go() }
            Mode.FREEZE -> { pace(0.0, dt, 25.0); calm += dt; if (calm > 1.5) stop(0.6) }
            Mode.PILOT -> { val p = min(1.0, abs(pilotX)); if (p > 0.1) { h = if (pilotX > 0) 0.0 else PI; pace(steered(p), dt, 9.0 * quick) } else pace(0.0, dt, 11.0 * quick) }
            Mode.FLEE -> { h = if (gx > x) 0.0 else PI; pace(sprint, dt, 14.0); timer -= dt; if (timer <= 0) { if (r() < 0.55) leave() else if (whole()) stop(1.0 + rest()) } }
            Mode.LEAVE -> pace(cruise, dt, 7.0 * quick)
            else -> { pace(cruise, dt, 7.0 * quick); left -= v * dt; if (outside() && (cos(h) > 0) == (x > 0)) { leave() } else if (left <= 0 && whole()) stop(rest()) }
        }
        x += (if (cos(h) >= 0) 1 else -1) * v * dt * (if (abs(face) < 0.9) 0.2 else 1.0)
    }

    private fun hop(dt: Double) {
        if (leap > 0) {
            val t0 = leap
            leap = min(1.0, leap + dt / leapS)
            // It gathers way while its legs still push, and loses it as it lands.
            val d = leapD * (0.55 * (leap - t0) + 0.45 * (soft(leap) - soft(t0)))
            v = d / dt
            x += cos(h) * d; y -= sin(h) * d
            crouch = max(0.0, crouch - 7 * dt)
            if (leap >= 1) {
                leap = 0.0; v = 0.0; crouch = 0.7; timer = if (mode == Mode.PILOT) 0.12 else if (mode == Mode.FLEE) 0.10 else 0.5
                if (leaps > 0) leaps--
                if (leaps == 0 && mode == Mode.GO) stop(rest())
            }
            return
        }
        val hard = mode == Mode.PILOT && hypot(pilotX, pilotY) > 0.7
        if (mode == Mode.FREEZE || mode == Mode.STOP) leaps = 0
        if (!hard && leaps == 0 || mode == Mode.PILOT && !hard) { crouch += ((if (mode == Mode.FREEZE) 0.6 else 0.0) - crouch) * min(1.0, 6 * dt); crawl(dt); return }
        // Gets ready: turns that way, draws itself together, and off.
        pace(0.0, dt, 14.0)
        x += cos(h) * v * dt; y -= sin(h) * v * dt
        val flee = mode == Mode.FLEE
        val off = turnTo(if (hard) atan2(pilotY, pilotX) else bearing(), if (flee || hard) 8.0 else 2.6, dt)
        timer -= dt
        if (timer > 0 || off > 0.3) return
        crouch += dt / (if (flee || hard) 0.12 else 0.30)
        if (crouch < 1) return
        crouch = 1.0
        val far = if (hard) leap0 + (leap1 - leap0) * min(1.0, hypot(pilotX, pilotY)) else if (mode != Mode.GO) leap1
            else min(r(leap0, leap1), max(leap0, hypot(gx - x, gy - y)))
        if (mode == Mode.GO && leaps == 1) {
            // Never comes to sit across an edge: it climbs there instead.
            val ex = x + cos(h) * far; val ey = y - sin(h) * far; val u = ex - floor(ex / Varmints.WALL_W) * Varmints.WALL_W
            if (u !in clear..Varmints.WALL_W - clear || ey !in clear * 0.8..Varmints.WALL_H - clear * 0.8) { leaps = 0; return }
        }
        jump(far)
        if (flee && leaps == 1) timer = 0.0
    }
    private fun soft(t: Double) = t * t * (3 - 2 * t)

    private fun jump(dist: Double) { leapD = dist; leapS = 0.30 + 0.12 * dist / leap1; leap = 1e-6; still = 0.0 }

    private fun fly(dt: Double) {
        val hang = sp.move == Move.HOVER
        when (mode) {
            Mode.STOP -> {
                timer -= dt
                val lands = !hang || timer > 0 && landing
                if (hang && !landing) {
                    pace(0.0, dt, 6.0)
                    turnTo(bearing() + 0.7 * sin(age * 0.8 + p1), 3.0, dt)
                    if (timer <= 0) go()
                } else {
                    pace(0.0, dt, 7.0)
                    turnTo(restH, 4.0, dt)
                    air = max(0.0, air - dt / 0.45)
                    if (timer <= 0) go()
                }
                if (!lands) landing = false
            }
            Mode.PILOT -> {
                val p = min(1.0, hypot(pilotX, pilotY))
                if (p > 0) { air = min(1.0, air + dt / 0.2); turnTo(atan2(pilotY, pilotX), turn * 1.6, dt); pace(max(cruise * 0.6, steered(p)), dt, 5.0) }
                else { pace(0.0, dt, 4.0); if (sp.move == Move.FLUTTER && pilotIdle > 1.2) { air = max(0.0, air - dt / 0.45); turnTo(PI / 2, 3.0, dt) } }
                if (sp.move == Move.SWOOP && p == 0.0) { turnTo(h + 1.0, 2.2, dt); pace(cruise * 0.6, dt) }
            }
            else -> {
                air = min(1.0, air + dt / 0.2)
                val flee = mode == Mode.FLEE
                val near = hypot(gx - x, gy - y)
                // It cannot turn tighter than this at its speed: nearer than that it would only circle.
                val round = max(34.0, 0.9 * v / turn)
                val sway = wander * (if (sp.move == Move.FLUTTER) wave(4.1) else wave(1.7)) * min(1.0, near / 90)
                turnTo(bearing() + sway, if (flee) turn * 1.6 else turn, dt)
                val slow = if (mode == Mode.GO && sp.move != Move.SWOOP) (near / 130).coerceIn(0.35, 1.0) else 1.0
                pace((if (flee) sprint else cruise) * slow, dt, if (hang) 9.0 else 5.0)
                if (flee) { timer -= dt; if (timer <= 0) { if (r() < 0.4) leave() else { mode = Mode.GO; goal(wall()) } } }
                else if (mode == Mode.GO && near < round) {
                    if (sp.move == Move.SWOOP) { if (--bouts <= 0) leave() else nextGoal() }
                    else {
                        val again = hang && r() > 0.3
                        landing = !again
                        stop(if (again) r(0.6, 2.0) else rest())
                        if (hang) { val kx = gx; val ky = gy; nextGoal(); if (landing) { gx = kx; gy = ky } }
                    }
                }
            }
        }
        x += cos(h) * v * dt; y -= sin(h) * v * dt
    }
    private var landing = false

    /** What another wall says of it. */
    fun take(px: Double, py: Double, ph: Double, pv: Double, pair: Double, pleap: Double, pcrouch: Double, nowS: Double) {
        if (!foreign) { foreign = true; owned = false; if (mode == Mode.GONE) mode = Mode.GO }
        // Glides to where it is told, so a late packet is no jump; from far off it is put there.
        val far = hypot(px - x, py - y) > 260
        val k = if (far) 1.0 else 0.35
        x += (px - x) * k; y += (py - y) * k; h = wrap(h + wrap(ph - h) * (if (far) 1.0 else 0.5))
        v = pv; air = pair; leap = pleap; crouch = pcrouch; foreignAt = nowS
    }

    /** The wall that had it is silent: it goes on by itself, and away. */
    fun orphan() { foreign = false; leave() }
    fun end() { mode = Mode.GONE }

    private class Defaults(val cruise: Double, val dash0: Double, val dash1: Double, val rest0: Double, val rest1: Double,
        val wander: Double, val turn: Double, val shy: Double, val bouts: Double) {
        companion object {
            private val all = mapOf(
                Move.CRAWL to Defaults(0.16, 0.12, 0.55, 0.6, 4.0, 0.55, 3.0, 0.22, 9.0),
                Move.HOP to Defaults(0.07, 0.06, 0.28, 2.5, 9.0, 0.3, 1.8, 0.22, 6.0),
                Move.FLUTTER to Defaults(0.55, 0.5, 1.5, 3.0, 11.0, 1.1, 5.5, 0.20, 5.0),
                Move.HOVER to Defaults(0.75, 0.3, 0.9, 2.5, 7.0, 0.35, 9.0, 0.20, 9.0),
                Move.SWOOP to Defaults(1.3, 0.5, 1.5, 0.0, 0.0, 0.5, 3.4, 0.30, 5.0),
                Move.FLOOR to Defaults(0.45, 0.25, 0.9, 0.5, 4.0, 0.0, 0.0, 0.35, 9.0),
            )
            fun of(k: Move) = all.getValue(k)
        }
    }

    companion object {
        const val TAU = 2 * PI
        /** Slower than this a hand is only there. */
        const val SEEN_MPS = 0.22
        /** The longest one stays before it goes. */
        const val MAX_AGE_S = 55.0
        /** Nothing is still about after this long: how far back a wall that starts late has to look. */
        const val LIFE_S = 150.0
        private const val EDGE = 14.0
        private const val CLIMB_S = 3.0

        fun wrap(a: Double): Double { var d = a % TAU; if (d > PI) d -= TAU; if (d < -PI) d += TAU; return d }
    }
}
