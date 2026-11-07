package io.github.bogdanr.polyorama.core.entity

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
 * Summon (4.2 s): the stars come first, then it is painted in from its head down behind a crisp
 * seam of light. Dismiss (3.2 s): it unpaints from its feet up into the stars, which go out last.
 */
class EternalLook(model: GodModel) : RigLook(model, 0) {
    override val avatar = EntityAvatar.ETERNAL
    override val names = listOf("uFade", "uVeil", "uZoom", "uT", "uLight", "uRim", "uPersp", "uReveal", "uGlow", "uGlowLo",
        "uGlowHi", "uThink", "uLoY", "uHiY", "uUnlit", "uGloss")
    override val centreY = 330f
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

    init {
        // its extent over the whole loop (the arms reach high), so it is always whole on the wall
        val e = extent((0 until 12).map { it * model.duration / 12 })
        val h = e[4] - e[1]; val w = 2 * max(e[3] - (e[0] + e[3]) / 2, (e[0] + e[3]) / 2 - e[0])
        scale = min(HEIGHT / h, WIDTH / w)
        pivot = doubleArrayOf((e[0] + e[3]) / 2, (e[1] + e[4]) / 2, (e[2] + e[5]) / 2)
        loY = e[1]; hiY = e[4]
        val eyes = model.parts.indices.filter { model.parts[it].startsWith("Eye", ignoreCase = true) }
        eyeLo = eyes.minOrNull() ?: 0; eyeHi = eyes.maxOrNull() ?: -1
    }

    override fun step(pose: EntityMotion.Pose, g: Gaze, t: Double, dt: Double, out: FloatArray) {
        val s = pose.state
        val u = when (s) { EntityState.SUMMON -> pose.age / summonS; EntityState.DISMISS -> pose.age / dismissS; else -> 1.0 }

        // ---- its galaxy-building: slower as it listens, quicker as it thinks
        val speed = when (s) { EntityState.LISTEN -> 0.7; EntityState.THINK -> 1.3; EntityState.SPEAK -> 0.9 + 0.3 * pose.said; else -> 1.0 }
        animT += dt * speed
        rig.sample(animT); rig.clearTurns(); posed()

        // ---- turned a little toward the person; a slow drift, never still
        yaw.step(g.x / Gaze.MAX * 0.28, dt)
        val bob = 7 * sin(t * 0.42) + 3 * sin(t * 1.1 + 0.7)
        place(scale, yaw.x, pivot[0], pivot[1], pivot[2], 0.0, bob, 0.0)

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
            EntityState.SPEAK -> 0.35 + 0.55 * pose.said + 0.35 * pose.pulse
            EntityState.LISTEN -> 0.25 + 0.5 * pose.heard
            EntityState.THINK -> 0.3
            EntityState.HIDDEN -> 0.0
            else -> 0.18 + 0.12 * breath
        }
        glow = AvatarLook.ease(glow, glowTo, dt, 0.06)

        val geo = geometry
        geo.clear()
        for (i in 0 until model.orbs) {
            val o = i * 8
            rig.at(model.orb[o].toInt(), model.orb[o + 1], model.orb[o + 2], model.orb[o + 3], lp)
            project(lp[0], lp[1], lp[2])
            val ph = orbPhase[i]
            // a sky, not confetti: mostly faint pinpoints, a few bright ones with a tight halo
            val mag = starMag[i]
            var b = (0.18 + 0.75 * mag) * (0.85 + 0.15 * sin(t * (0.6 + ph) + ph * 6.28)) +
                0.2 * mag * pose.pulse * (if (s == EntityState.SPEAK) 1.0 else 0.0)
            // they come on one by one at the summon, go out one by one at the end
            b *= AvatarLook.smooth(ph * 0.6, ph * 0.6 + 0.4, stars)
            val r = ((0.9 + 1.6 * mag * mag) * sk).toFloat()
            geo.front.point(sx, sy, r, if (mag > 0.8) 3f else 0f, min(1.0, b).toFloat(), AvatarGeometry.STAR, sd)
        }
        geo.box[0] = -640f; geo.box[1] = -360f; geo.box[2] = 640f; geo.box[3] = 360f

        var k = 0
        fun put(v: Double) { out[k++] = v.toFloat() }
        val light = 1.0   // its own paint; the reveal and the presence bring it in and out
        put(pose.presence.toDouble()); put(min(1.0, pose.veil * VEIL / EntityMotion.VEIL)); put(1.0); put(t % 3600)
        put(light); put(1.0); put(RigLook.PERSP); put(reveal); put(glow); put(eyeLo.toDouble()); put(eyeHi.toDouble())
        put(pose.think); put(loY); put(hiY); put(1.0); put(0.0)
    }

    companion object {
        const val HEIGHT = 540.0
        const val WIDTH = 1000.0
        const val VEIL = 0.97
        const val CREDIT = "The Eternal by Meleagors, after Léa Chevret, CC BY 4.0"
        private fun frac(x: Double) = x - kotlin.math.floor(x)
    }
}
