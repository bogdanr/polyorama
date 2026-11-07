package io.github.bogdanr.polyorama.core.entity

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The Deep One (Abyss, plan entity-v1 E5b): a god from the ocean of another world. A bell ~470 px
 * wide (two translucent shells, drawn by `deep.glsl`), 10 long tentacles and 4 frilled arms
 * ([Tentacles]: they lag behind every stroke), 16 lights round its rim, marine snow at three depths.
 *
 * It swims: a stroke contracts the bell fast and lets it recoil slowly, and pushes it along its axis;
 * water drag and a weak spring toward its place hold it on the wall. It strokes on its own every few
 * seconds, more often while it listens, and with its syllables while it speaks (each syllable also
 * sends a packet of light down every tentacle). It tilts its bell toward the person it attends to.
 *
 * Summon (3.0 s): it rises from below the wall on two strong strokes, lighting up as it comes: the
 * body, the comb rows, the rim lights one by one round the ring, the tentacles, the heart last.
 * Dismiss (2.6 s): it turns away and sinks, its lights going out from the rim inward.
 */
class DeepLook : AvatarLook {
    override val avatar = EntityAvatar.ABYSS
    override val shader = "deep"
    override val names = listOf("uFade", "uVeil", "uZoom", "uT", "uLight", "uRim", "uBX", "uBY", "uA", "uBh",
        "uRollC", "uRollS", "uPitchC", "uPitchS", "uGlow", "uCombs", "uCombT", "uHeart", "uCanal", "uTool")
    override val radius = 360f
    override val centreY = 320f
    override val summonS = 3.0
    override val dismissS = 2.6
    override val geometry = AvatarGeometry()

    private val long = Tentacles(LONG, LONG_NODES, 11)
    private val arms = Tentacles(ARMS, ARM_NODES, 23)
    private val ax = DoubleArray(LONG); private val ay = DoubleArray(LONG); private val az = DoubleArray(LONG)
    private val bx2 = DoubleArray(ARMS); private val by2 = DoubleArray(ARMS)

    // the body: place, velocity, the contraction of the bell
    private var bx = 0.0
    private var by = START_Y
    private var vx = 0.0
    private var vy = 0.0
    private var lastStroke = -10.0
    private var strokeGain = 1.0
    private var nextStroke = 0.0
    private var strokes = 0
    private val roll = Spring(3.0, 0.8)
    private val pitch = Spring(3.0, 0.8)
    private var combT = 0.0
    private val packets = DoubleArray(8) { -10.0 }
    private var packetAt = 0
    private var first = true
    private var heartV = 0.45

    init {
        long.setLengths(DoubleArray(LONG) { 225.0 + 75.0 * frac(it * 0.618) })
        arms.setLengths(DoubleArray(ARMS) { 160.0 + 40.0 * frac(it * 0.414 + 0.3) })
    }

    override fun step(p: EntityMotion.Pose, g: Gaze, t: Double, dt: Double, out: FloatArray) {
        val s = p.state
        val u = when (s) {
            EntityState.SUMMON -> p.age / summonS
            EntityState.DISMISS -> p.age / dismissS
            else -> 1.0
        }
        // ---- lights: which are on (the summon lights it up, the dismissal puts it out rim first)
        var glowOn = 1.0; var combsOn = 1.0; var rimOn = 1.0; var tentOn = 1.0; var heartOn = 1.0; var canalOn = 1.0
        when (s) {
            EntityState.SUMMON -> {
                glowOn = AvatarLook.smooth(0.08, 0.55, u); combsOn = AvatarLook.smooth(0.3, 0.75, u)
                rimOn = AvatarLook.lin(0.45, 0.85, u); tentOn = AvatarLook.smooth(0.55, 0.92, u)
                canalOn = AvatarLook.smooth(0.5, 0.9, u); heartOn = AvatarLook.smooth(0.7, 1.0, u)
            }
            EntityState.DISMISS -> {
                rimOn = 1 - AvatarLook.lin(0.0, 0.3, u); tentOn = 1 - AvatarLook.smooth(0.12, 0.45, u)
                combsOn = 1 - AvatarLook.smooth(0.3, 0.6, u); canalOn = 1 - AvatarLook.smooth(0.4, 0.68, u)
                heartOn = 1 - AvatarLook.smooth(0.5, 0.8, u); glowOn = 1 - AvatarLook.smooth(0.55, 0.88, u)
            }
            EntityState.HIDDEN -> { glowOn = 0.0; combsOn = 0.0; rimOn = 0.0; tentOn = 0.0; heartOn = 0.0; canalOn = 0.0 }
            else -> {}
        }

        // ---- swimming
        val homeY = when (s) { EntityState.DISMISS, EntityState.HIDDEN -> SINK_Y; else -> HOME_Y }
        // rising: critically damped (a god does not bounce into place); then a weak hold, so strokes move it
        val k = when (s) { EntityState.SUMMON -> 3.0; EntityState.DISMISS -> 3.5; else -> 2.2 }
        val drag = when (s) { EntityState.SUMMON -> 3.5; else -> 2.0 }
        // strokes: two strong ones to rise, then its own rhythm; its syllables while it speaks
        if (s == EntityState.SUMMON) {
            if (strokes == 0 && u > 0.05 || strokes == 1 && u > 0.42) stroke(t, 0.8)
        } else if (s != EntityState.DISMISS && s != EntityState.HIDDEN) {
            if (s == EntityState.SPEAK && p.beat && t - lastStroke > 0.45) stroke(t, 0.55 + 0.4 * p.said, push = 0.3)
            else if (t >= nextStroke) stroke(t, if (s == EntityState.LISTEN && p.heard > 0.05) 0.6 else 0.45)
        }
        if (s == EntityState.SPEAK && p.beat) { packets[packetAt] = t; packetAt = (packetAt + 1) % packets.size }
        val c = contraction(t - lastStroke) * strokeGain
        // its axis (the way it swims): up, tilted with its roll
        val r0 = roll.x
        val axisX = sin(r0); val axisY = -cos(r0)
        val ddt = min(dt, 0.05)
        vx += (-k * 0.5 * (bx - g.x * 70.0) - drag * vx) * ddt
        vy += (-k * (by - homeY) - drag * vy) * ddt
        bx += vx * ddt; by += vy * ddt
        // the roll follows the person; turning away on the dismissal; a little rock with each stroke
        val rollTo = when (s) { EntityState.DISMISS -> if (g.x >= 0) -0.55 else 0.55; else -> g.x * 1.6 } + 0.03 * sin(t * 0.6)
        roll.step(rollTo, dt)
        pitch.step(0.36 + g.y * 0.8 + 0.08 * c, dt)
        val rc = cos(roll.x); val rs = sin(roll.x); val pc = cos(pitch.x); val ps = sin(pitch.x)

        // the bell's size: a stroke narrows it and makes it taller
        val a = A * (1 - 0.13 * c); val b = B * (1 + 0.07 * c)

        // ---- anchors: the rim (tentacles) and under the middle (arms), into the stage's px
        for (i in 0 until LONG) {
            val phi = i * 2 * PI / LONG + 0.31 + 0.06 * sin(i * 2.7)
            val lx = a * 0.95 * cos(phi); val lz = a * 0.95 * sin(phi); val ly = 3.0
            view(lx, ly, lz, rc, rs, pc, ps).let { (x, y, z) -> ax[i] = bx + x; ay[i] = by + y; az[i] = z }
        }
        for (i in 0 until ARMS) {
            val phi = i * PI / 2 + PI / 4
            view(16.0 * cos(phi), -8.0, 16.0 * sin(phi), rc, rs, pc, ps).let { (x, y, _) -> bx2[i] = bx + x; by2[i] = by + y }
        }
        val down = view(0.0, 1.0, 0.0, rc, rs, pc, ps)
        val dl = max(hypot(down.first, down.second), 1e-3)
        val dnx = down.first / dl; val dny = down.second / dl
        if (first) { long.place(ax, ay, dnx, dny); arms.place(bx2, by2, dnx, dny); first = false }
        long.step(dt, ax, ay, dnx, dny, 1.0)
        arms.step(dt, bx2, by2, dnx, dny, 0.7)

        // ---- light levels
        val breath = 0.5 + 0.5 * sin(t * 2 * PI / 8.0)
        val glow = glowOn * (0.55 + 0.15 * breath + 0.2 * p.heard + 0.25 * p.said + 0.15 * c)
        combT += dt * (0.3 + 1.1 * p.said + 0.7 * p.think)
        val combs = combsOn * (0.55 + 0.3 * p.said + 0.2 * p.think)
        heartV = AvatarLook.ease(heartV, 0.45 + 0.45 * max(p.heard, p.said) + 0.3 * p.pulse, dt, 0.09)
        val heart = heartOn * heartV
        val canal = canalOn * (0.5 + 0.3 * c)

        // ---- geometry
        val geo = geometry
        geo.clear()
        snow(geo, t, g, glowOn)
        ribbons(geo, t, tentOn, p)
        rimLights(geo, t, p, g, a, rc, rs, pc, ps, rimOn)
        // the body's box: the bell, and the tool's ring when there is one
        if (p.tool >= 0) { geo.box[0] = -640f; geo.box[1] = -320f; geo.box[2] = 640f; geo.box[3] = 400f }
        else {
            geo.box[0] = (bx - a * 1.2).toFloat(); geo.box[2] = (bx + a * 1.2).toFloat()
            geo.box[1] = (by - b * 1.35 - a * abs(rs)).toFloat(); geo.box[3] = (by + 30 + a * (abs(ps) + abs(rs))).toFloat()
        }

        var i = 0
        fun put(v: Double) { out[i++] = v.toFloat() }
        put(p.presence.toDouble()); put(min(1.0, p.veil * VEIL / EntityMotion.VEIL)); put(1.0); put(t % 3600)
        put(glowOn); put(glowOn)
        put(bx); put(by); put(a); put(b)
        put(rc); put(rs); put(pc); put(ps)
        put(glow); put(combs); put(combT % 1000); put(heart); put(canal); put(p.tool)
    }

    /** A stroke: the bell contracts by [gain]; it pushes the body by [push] of that (a syllable
     *  barely moves it), and never higher than [CEILING] px above its place (the dome stays on the wall). */
    private fun stroke(t: Double, gain: Double, push: Double = 1.0) {
        lastStroke = t; strokeGain = gain; strokes++
        nextStroke = t + 2.4 + 1.6 * frac(t * 0.37)
        val room = AvatarLook.lin(HOME_Y - CEILING, HOME_Y - CEILING * 0.3, by)
        val r0 = roll.x
        vx += sin(r0) * THRUST * gain * push * room
        vy += -cos(r0) * THRUST * gain * push * room
    }

    /** A stroke: contracts fast (0.22 s), recoils slowly. */
    private fun contraction(u: Double): Double = when {
        u < 0.0 -> 0.0
        u < 0.22 -> sin(u / 0.22 * PI / 2)
        else -> exp(-(u - 0.22) / 0.55)
    }

    private fun snow(geo: AvatarGeometry, t: Double, g: Gaze, on: Double) {
        for (k in 0 until SNOW) {
            val layer = k % 3
            val depth = 0.35 + 0.35 * layer
            val speed = 4.0 + 6.0 * layer
            val x0 = (frac(k * 0.7548777) - 0.5) * 1280
            val y0 = frac(k * 0.5698403) * 720
            val y = ((y0 - speed * t) % 720 + 720) % 720 - 360
            val x = x0 - g.x * 90 * depth + 6 * sin(t * 0.2 + k)
            val b = on * (0.07 + 0.08 * layer) * (0.7 + 0.3 * frac(k * 0.31))
            val l = if (layer == 2) geometry.front else geometry.back
            l.point(x.toFloat(), y.toFloat(), (1.5 + 0.35 * layer).toFloat(), 0f, b.toFloat(), AvatarGeometry.SNOW)
        }
    }

    private fun ribbons(geo: AvatarGeometry, t: Double, on: Double, p: EntityMotion.Pose) {
        if (on <= 0.001) return
        for (i in 0 until LONG) {
            val l = if (az[i] > 0) geo.front else geo.back
            val depth = if (az[i] > 0) 1.0 else 0.6
            chain(l, long, i, t, on * depth, AvatarGeometry.TENTACLE) { along -> 1.9 * (1 - 0.3 * along) }
        }
        for (i in 0 until ARMS) {
            chain(geo.front, arms, i, t, on * (0.75 + 0.25 * max(p.heard, p.said)), AvatarGeometry.ARM) { along ->
                (7.0 * (1 - 0.72 * along)) * (1 + 0.35 * sin(along * 22 - t * 2.4 + i))
            }
        }
    }

    private inline fun chain(l: AvatarGeometry.Layer, c: Tentacles, i: Int, t: Double, on: Double, kind: Float, hw: (Double) -> Double) {
        val xs = c.x[i]; val ys = c.y[i]; val n = c.nodes
        l.begin()
        // drawn through a Catmull-Rom curve, two points per simulated node: no polygon corners
        val m = 2 * (n - 1) + 1
        for (j in 0 until m) {
            val a = j.toDouble() / (m - 1)
            val seg = min(n - 2, j / 2); val f = (j - 2 * seg) / 2.0
            val p0 = max(0, seg - 1); val p3 = min(n - 1, seg + 2)
            val px = cr(xs[p0], xs[seg], xs[seg + 1], xs[p3], f); val py = cr(ys[p0], ys[seg], ys[seg + 1], ys[p3], f)
            var dx = crd(xs[p0], xs[seg], xs[seg + 1], xs[p3], f); var dy = crd(ys[p0], ys[seg], ys[seg + 1], ys[p3], f)
            val d = max(hypot(dx, dy), 1e-6); dx /= d; dy /= d
            var b = on * (0.4 + 0.35 * (1 - a))
            for (pk in packets) { val x = a - (t - pk) * 0.9; b += on * 0.9 * exp(-x * x / 0.004) }
            b *= 1 - AvatarLook.smooth(0.82, 1.0, a) * 0.85
            l.node(px.toFloat(), py.toFloat(), dx.toFloat(), dy.toFloat(), max(1.5, hw(a)).toFloat(), a.toFloat(), b.toFloat(), kind)
        }
    }

    private fun rimLights(geo: AvatarGeometry, t: Double, p: EntityMotion.Pose, g: Gaze, a: Double,
                          rc: Double, rs: Double, pc: Double, ps: Double, on: Double) {
        if (on <= 0.001) return
        for (k in 0 until RIM_LIGHTS) {
            // in turn round the ring as they light
            val lit = AvatarLook.lin(k.toDouble() / RIM_LIGHTS, k.toDouble() / RIM_LIGHTS + 0.25, on * 1.25)
            if (lit <= 0) continue
            val phi = k * 2 * PI / RIM_LIGHTS
            val (x, y, z) = view(a * cos(phi), 1.0, a * sin(phi), rc, rs, pc, ps)
            val side = if (g.x == 0.0) 0.0 else x / a * Math.signum(g.x)
            var b = 0.35 + 0.15 * sin(t * 3.1 + k * 1.7)
            b += p.heard * 0.8 * AvatarLook.smooth(-0.2, 0.8, side)
            val chase = 0.5 + 0.5 * cos(2 * PI * (t * 0.8 - k.toDouble() / RIM_LIGHTS))
            b = max(b, p.think * chase * chase * chase)
            b += 0.45 * p.said + 0.35 * p.pulse
            b = min(1.0, b) * lit * (if (z > 0) 1.0 else 0.55)
            (if (z > 0) geo.front else geo.back).point((bx + x).toFloat(), (by + y).toFloat(), 3.2f, 9f, b.toFloat(), AvatarGeometry.LIGHT)
        }
    }

    /** A point of the bell (x right, y down = its axis, z toward us) seen through its roll and pitch. */
    private fun view(lx: Double, ly: Double, lz: Double, rc: Double, rs: Double, pc: Double, ps: Double): Triple<Double, Double, Double> {
        val y1 = pc * ly - ps * lz; val z1 = ps * ly + pc * lz
        return Triple(rc * lx - rs * y1, rs * lx + rc * y1, z1)
    }

    private fun frac(x: Double) = x - kotlin.math.floor(x)
    private fun cr(p0: Double, p1: Double, p2: Double, p3: Double, t: Double) =
        0.5 * (2 * p1 + (-p0 + p2) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t * t + (-p0 + 3 * p1 - 3 * p2 + p3) * t * t * t)
    private fun crd(p0: Double, p1: Double, p2: Double, p3: Double, t: Double) =
        0.5 * ((-p0 + p2) + 2 * (2 * p0 - 5 * p1 + 4 * p2 - p3) * t + 3 * (-p0 + 3 * p1 - 3 * p2 + p3) * t * t)

    companion object {
        const val A = 235.0
        const val B = 150.0
        const val HOME_Y = -80.0
        const val START_Y = 640.0
        const val SINK_Y = 760.0
        const val THRUST = 140.0
        const val CEILING = 45.0
        const val LONG = 20
        const val LONG_NODES = 28
        const val ARMS = 4
        const val ARM_NODES = 18
        const val RIM_LIGHTS = 16
        const val SNOW = 90
        const val VEIL = 0.97
    }
}
