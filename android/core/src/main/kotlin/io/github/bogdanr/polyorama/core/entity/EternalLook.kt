package io.github.bogdanr.polyorama.core.entity

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The Eternal (plan entity-v1, E5b; owner 2026-11-07): "The Eternal - Stylized Animated model" by
 * Meleagors after Léa Chevret's artwork, CC BY 4.0 (credit shown). A four-armed being of painted
 * light building a galaxy in its hands, its own 10 s loop; nine eyes down its chest; stars around it.
 *
 * It stands whole on the wall, facing us, turned a little toward the person it attends to. Its nine
 * eyes are its voice: they brighten on each syllable; they glimmer as it hears; a slow light runs
 * down them while it thinks. Its galaxy-building slows as it listens, quickens as it thinks.
 *
 * It is a god, so it moves like one (owner 2026-11-07: "it behaves like a sick creature with
 * Parkinson's; it must be a presence, with smooth animation"): its own loop runs slow and steady, it
 * floats on a long figure of eight, and nothing on its body follows single syllables (only its light
 * does). When it speaks it holds the floor ([Delivery]): it rises and comes forward over the room
 * and leans toward the person; each phrase brings a slow, wide gesture of its raised arms (both
 * opened to the room, or one swept out toward the person) and sends a ring of light out through its
 * stars; the worlds of its galaxy speed up in their orbits with its voice; its nine eyes burn with its
 * syllables and a seam of light runs down its body at each phrase.
 *
 * Summon (4.2 s): the stars come first, then it is painted in from its head down behind a crisp
 * seam of light. Dismiss (3.2 s): it unpaints from its feet up into the stars, which go out last.
 */
class EternalLook(model: GodModel) : RigLook(model, 0) {
    override val avatar = EntityAvatar.ETERNAL
    override val names = listOf("uFade", "uVeil", "uZoom", "uT", "uLight", "uRim", "uPersp", "uReveal", "uGlow", "uGlowLo",
        "uGlowHi", "uThink", "uLoY", "uHiY", "uUnlit", "uGloss", "uEyeGlow", "uWave")
    override val centreY = 356f
    override val summonS = 4.2
    override val dismissS = 3.2
    override val credit get() = CREDIT
    override val defines = listOf("REVEAL", "UNLIT")

    private val scale: Double
    private val pivot: DoubleArray
    private val loY: Double
    private val hiY: Double
    private val eyeLo: Int
    private val eyeHi: Int
    private val orbPhase = DoubleArray(model.orbs) { frac(it * 0.6180339) }
    /** Each star's magnitude 0..1: most faint, few bright (a steep power law, as a real sky). */
    private val starMag = DoubleArray(model.orbs) { Math.pow(frac(it * 0.7548777 + 0.31), 3.0) }
    private val lp = FloatArray(3)
    private var animT = 0.0
    private val yaw = Spring(1.8, 0.9)
    private var glow = 0.0
    private val delivery = Delivery()
    private val root = model.node("_rootJoint").let { if (it >= 0) it else model.node("rig") }
    private val headN = model.node("Head_1")
    private val crown = model.node("Head_3").let { if (it >= 0) it else headN }
    private val sun = model.node("Sun")
    /** Turning about model x by +: the body leans toward us (+1) or away. */
    private var leanSign = 1f
    /** Rings of light through the stars, one per phrase (start times). */
    private val rings = DoubleArray(3) { -100.0 }
    private var ringAt = 0
    private var phrases = 0
    private var speed = 0.8
    /** Its two raised arms (the pair that builds the galaxy; the other pair holds the worlds on strings and stays). */
    private val raisedL: Limb
    private val raisedR: Limb
    private val cp = FloatArray(3)
    /** The galaxy's orbits (Ring_1..5 turn in the plane facing us about its centre): extra angle each. */
    private val orbits = (1..5).map { model.node("Ring_$it") }.filter { it >= 0 }.toIntArray()
    private val spin = DoubleArray(orbits.size)

    init {
        // its extent over the whole loop (the arms reach high), so it is always whole on the wall
        val e = extent((0 until 12).map { it * model.duration / 12 })
        val h = e[4] - e[1]; val w = 2 * max(e[3] - (e[0] + e[3]) / 2, (e[0] + e[3]) / 2 - e[0])
        scale = min(HEIGHT / h, WIDTH / w)
        pivot = doubleArrayOf((e[0] + e[3]) / 2, (e[1] + e[4]) / 2, (e[2] + e[5]) / 2)
        loY = e[1]; hiY = e[4]
        // which way the turns go on this rig (measured): a nod moves the crown forward (+z), so does a lean
        if (crown >= 0) {
            val p0 = FloatArray(3); val p1 = FloatArray(3)
            fun at(out: FloatArray, turns: () -> Unit) { rig.sample(0.0); rig.clearTurns(); turns(); rig.solve(); rig.at(crown, 0f, 0f, 0f, out) }
            at(p0) {}
            if (root >= 0) { at(p1) { rig.turn(root, 1f, 0f, 0f, 0.2f) }; leanSign = if (p1[2] > p0[2]) 1f else -1f }
        }
        // which pair is raised: the one whose hands are higher
        val a = Limb("DEF-upper_arm.L", "DEF-forearm.L", "DEF-hand.L"); val b = Limb("DEF-upper_arm.L.002", "DEF-forearm.L.002", "DEF-hand.L.001")
        val c = Limb("DEF-upper_arm.R", "DEF-forearm.R", "DEF-hand.R"); val e2 = Limb("DEF-upper_arm.R.002", "DEF-forearm.R.002", "DEF-hand.R.001")
        val up = { l: Limb -> if (l.hand < 0) -1e9 else { rig.sample(0.0); rig.clearTurns(); rig.solve(); val q = FloatArray(3); rig.at(l.hand, 0f, 0f, 0f, q); q[1].toDouble() } }
        raisedL = if (up(a) >= up(b)) a else b
        raisedR = if (up(c) >= up(e2)) c else e2
        raisedL.calibrate(pivot[0]); raisedR.calibrate(pivot[0])
        val eyes = model.parts.indices.filter { model.parts[it].startsWith("Eye", ignoreCase = true) }
        eyeLo = eyes.minOrNull() ?: 0; eyeHi = eyes.maxOrNull() ?: -1
    }

    override fun step(pose: EntityMotion.Pose, g: Gaze, t: Double, dt: Double, out: FloatArray) {
        val s = pose.state
        val u = when (s) { EntityState.SUMMON -> pose.age / summonS; EntityState.DISMISS -> pose.age / dismissS; else -> 1.0 }

        // ---- its galaxy-building: its own loop, slow and steady; a little slower as it listens
        delivery.step(pose, dt, 3)
        val d = delivery
        speed = AvatarLook.ease(speed, when (s) { EntityState.LISTEN -> 0.62; EntityState.THINK -> 0.85; EntityState.SPEAK -> 0.78; else -> 0.72 }, dt, 1.5)
        animT += dt * speed
        rig.sample(animT); rig.clearTurns()
        // it leans toward the person while it holds the floor, further into each phrase
        rig.turn(root, 1f, 0f, 0f, (leanSign * (0.05 * d.rise + 0.035 * d.phrase)).toFloat())
        // a gesture per phrase with its raised arms: 0 both opened wide to the room; 1, 2 one swept
        // out toward the person (the right, the left); while it speaks its arms stand a little open
        val w0 = d.weight(0); val w1 = d.weight(1); val w2 = d.weight(2)
        val open = 0.1 * d.rise
        raisedR.pose(0.22 * w1 + 0.08 * w0, open + 0.5 * w0 + 0.42 * w1, 0.25 * w0 + 0.2 * w1)
        raisedL.pose(0.22 * w2 + 0.08 * w0, open + 0.5 * w0 + 0.42 * w2, 0.25 * w0 + 0.2 * w2)
        // its words drive its worlds: the inner orbits fastest (Kepler), smoothly with its voice
        for (i in orbits.indices) {
            spin[i] = (spin[i] + dt * 1.5 * d.swell / (1 + 0.45 * i)) % (2 * Math.PI)
            rig.turn(orbits[i], 0f, 0f, 1f, spin[i].toFloat())
        }
        posed()

        // ---- turned toward the person (more as it speaks to them); it floats on a slow figure of
        // eight; it rises and comes forward while it speaks (a perspective push in)
        yaw.step(g.x / Gaze.MAX * (0.24 + 0.12 * d.rise), dt)
        val fx = 9 * sin(t * 2 * Math.PI / 13.0)
        val fy = 8 * sin(t * 2 * Math.PI / 6.5 + 0.6) + 4 * sin(t * 2 * Math.PI / 9.7)
        val loom = LOOM * d.rise + 30 * d.swell
        place(scale, yaw.x, pivot[0], pivot[1], pivot[2], fx, fy - LIFT * d.rise, loom)
        if (s == EntityState.SPEAK && d.phrases != phrases) { rings[ringAt] = t; ringAt = (ringAt + 1) % rings.size }
        phrases = d.phrases
        // the galaxy in its hands, on the wall: where the rings start
        var gx = 0f; var gy = 0f
        if (sun >= 0) { rig.at(sun, 0f, 0f, 0f, cp); project(cp[0], cp[1], cp[2]); gx = sx; gy = sy }

        // ---- the ritual: stars, then painted in from the head down; out from the feet up
        val reveal = when (s) {
            EntityState.SUMMON -> AvatarLook.smooth(0.22, 0.88, u)
            EntityState.DISMISS -> 1 - AvatarLook.smooth(0.05, 0.72, u)
            EntityState.HIDDEN -> 0.0
            else -> 1.0
        }
        val stars = when (s) {
            EntityState.SUMMON -> AvatarLook.smooth(0.0, 0.3, u)
            EntityState.DISMISS -> 1 - AvatarLook.smooth(0.65, 1.0, u)
            EntityState.HIDDEN -> 0.0
            else -> 1.0
        }
        // ---- its eyes are its voice
        val breath = 0.5 + 0.5 * sin(t * 2 * Math.PI / 6.5)
        val glowTo = when (s) {
            EntityState.SPEAK -> 0.45 + 0.8 * d.energy + 0.5 * d.accent
            EntityState.LISTEN -> 0.25 + 0.5 * pose.heard
            EntityState.THINK -> 0.3
            EntityState.HIDDEN -> 0.0
            else -> 0.18 + 0.12 * breath
        }
        // fast, but never a cut: at most a fifth of the way per frame
        glow += (AvatarLook.ease(glow, min(1.5, glowTo), dt, 0.06) - glow).coerceIn(-0.17, 0.17)

        val geo = geometry
        geo.clear()
        for (i in 0 until model.orbs) {
            val o = i * 8
            rig.at(model.orb[o].toInt(), model.orb[o + 1], model.orb[o + 2], model.orb[o + 3], lp)
            project(lp[0], lp[1], lp[2])
            val ph = orbPhase[i]
            // a sky, not confetti: mostly faint pinpoints, a few bright ones with a tight halo
            val mag = starMag[i]
            var b = (0.18 + 0.75 * mag) * (0.85 + 0.15 * sin(t * (0.6 + ph) + ph * 6.28)) * (1 + 0.25 * d.rise + 0.25 * d.swell)
            // a ring of light out from the galaxy through the stars at each phrase
            val dist = kotlin.math.hypot((sx - gx).toDouble(), (sy - gy).toDouble())
            for (r0 in rings) {
                val a = t - r0
                if (a < 0 || a > RING_S) continue
                val x = (dist - a * RING_PX) / 46
                val e = a / RING_S
                b += 1.0 * kotlin.math.exp(-x * x) * (1 - e) * (1 - e)
            }
            // they come on one by one at the summon, go out one by one at the end
            b *= AvatarLook.smooth(ph * 0.6, ph * 0.6 + 0.4, stars)
            val r = ((0.9 + 1.6 * mag * mag) * sk).toFloat()
            geo.front.point(sx, sy, r, if (mag > 0.8) 3f else 0f, min(1.0, b).toFloat(), AvatarGeometry.STAR, sd)
        }
        geo.box[0] = -640f; geo.box[1] = -360f; geo.box[2] = 640f; geo.box[3] = 360f

        var k = 0
        fun put(v: Double) { out[k++] = v.toFloat() }
        // its own paint (the reveal and the presence bring it in and out), brighter as it speaks
        val light = 1.0 + 0.15 * d.rise + 0.08 * d.swell
        // a band of light down its body at the start of each phrase
        val wave = if (s == EntityState.SPEAK && d.rise > 0.05 && d.phraseT < WAVE_S) d.phraseT / WAVE_S else -1.0
        put(pose.presence.toDouble()); put(min(1.0, pose.veil * VEIL / EntityMotion.VEIL)); put(1.0); put(t % 3600)
        put(light); put(1.0); put(RigLook.PERSP); put(reveal); put(glow); put(eyeLo.toDouble()); put(eyeHi.toDouble())
        put(max(pose.think, 0.9 * d.rise)); put(loY); put(hiY); put(1.0); put(0.0); put(0.0); put(wave)
    }

    /**
     * One arm's chain (upper arm, forearm, hand: DEF bones, so the skin follows) and which way its
     * turns go on this rig, measured: [fwd] brings the hand toward us, [out] takes it away from the
     * body's middle.
     */
    private inner class Limb(u: String, f: String, h: String) {
        val upper = model.node(u); val fore = model.node(f); val hand = model.node(h)
        var fwd = 1f; var out = 1f
        fun calibrate(midX: Double) {
            if (upper < 0 || hand < 0) return
            val p0 = FloatArray(3); val p1 = FloatArray(3)
            fun at(o: FloatArray, turns: () -> Unit) { rig.sample(0.0); rig.clearTurns(); turns(); rig.solve(); rig.at(hand, 0f, 0f, 0f, o) }
            at(p0) {}
            at(p1) { rig.turn(upper, 1f, 0f, 0f, 0.4f) }; fwd = if (p1[2] > p0[2]) 1f else -1f
            at(p1) { rig.turn(upper, 0f, 0f, 1f, 0.4f) }; out = if (abs(p1[0] - midX) > abs(p0[0] - midX)) 1f else -1f
        }
        /** Upper arm forward [f] and out [o], forearm out [fo] (rad, before the signs). */
        fun pose(f: Double, o: Double, fo: Double) {
            if (upper < 0) return
            rig.turn(upper, 0f, 0f, 1f, (o * out).toFloat())
            rig.turn(upper, 1f, 0f, 0f, (f * fwd).toFloat())
            if (fore >= 0) rig.turn(fore, 0f, 0f, 1f, (fo * out).toFloat())
        }
    }

    companion object {
        const val HEIGHT = 535.0
        /** How far it comes forward while it speaks, px (it grows about 9 %), and rises. */
        const val LOOM = 160.0
        const val LIFT = 14.0
        const val RING_S = 2.6
        const val RING_PX = 330.0
        const val WAVE_S = 1.3
        const val WIDTH = 1000.0
        const val VEIL = 0.97
        const val CREDIT = "The Eternal by Meleagors, after Léa Chevret, CC BY 4.0"
        private fun frac(x: Double) = x - kotlin.math.floor(x)
    }
}
