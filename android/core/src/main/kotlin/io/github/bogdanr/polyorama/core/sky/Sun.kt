package io.github.bogdanr.polyorama.core.sky

import io.github.bogdanr.polyorama.core.scene.Events
import io.github.bogdanr.polyorama.core.scene.Rnd
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** A 3-vector as plain doubles (core stays free of Android and GL types). */
data class V3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: V3) = V3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: V3) = V3(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Double) = V3(x * k, y * k, z * k)
    fun dot(o: V3) = x * o.x + y * o.y + z * o.z
    fun len() = sqrt(dot(this))
    fun unit() = len().let { if (it == 0.0) this else this * (1 / it) }

    companion object {
        /** Unit vector for longitude/latitude (radians): lon 0 faces the viewer (+z), east = +x. */
        fun ll(lon: Double, lat: Double) = V3(cos(lat) * sin(lon), sin(lat), cos(lat) * cos(lon))
    }
}

/**
 * The Sun as a rotating 3D body (plan light-fixtures v7, D6/D7): differential rotation, active
 * regions and prominences placed with the real statistics, and the eruption timeline. Pure and
 * deterministic: (seed, show time, settings) gives every wall the same Sun, no messages needed.
 *
 * Frames: *body* = fixed on the rotating Sun (y = north pole); *view* = x right, y up, z towards
 * the viewer, unit = one solar radius. view = Rx(B0) · Ry(θ(lat)) · body, where θ grows with
 * time, faster at the equator (the shader applies the inverse per pixel, the same formula).
 */
object Sun {
    /** Tilt of the north pole towards the viewer (the real B0 swings ±7.25° over a year). */
    const val B0_DEG = 6.0

    /** Rotation rate relative to the equator (Snodgrass: 14.713 − 2.396 sin²φ − 1.787 sin⁴φ °/day). */
    fun rateRatio(latRad: Double): Double {
        val s2 = sin(latRad) * sin(latRad)
        return (14.713 - 2.396 * s2 - 1.787 * s2 * s2) / 14.713
    }

    /** Rotation angle (radians) at latitude [latRad] after [tS] seconds, one equator turn per [turnS]. */
    fun angle(latRad: Double, tS: Double, turnS: Double): Double = 2 * PI * tS / turnS * rateRatio(latRad)

    /** Body → view for a point on (or above) the surface. */
    fun toView(b: V3, tS: Double, turnS: Double): V3 {
        val lat = asin((b.y / b.len()).coerceIn(-1.0, 1.0))
        return toViewAt(b, angle(lat, tS, turnS))
    }

    /**
     * Body → view turned by [a] radians. Extended features (a filament's two footpoints) use one
     * angle for both, the rate at their mean latitude: otherwise differential rotation would
     * stretch them across the disc over hours.
     */
    fun toViewAt(b: V3, a: Double): V3 {
        val c = cos(a); val s = sin(a)
        val r = V3(c * b.x + s * b.z, b.y, -s * b.x + c * b.z) // Ry(a)
        val t = B0_DEG * PI / 180
        val ct = cos(t); val st = sin(t)
        return V3(r.x, ct * r.y - st * r.z, st * r.y + ct * r.z) // north tips towards us (+z)
    }

    /** A spot (or the centre of one) in body coordinates; [radius] = angular radius in radians. */
    data class Spot(val dir: V3, val radius: Double)

    /** Prominence: a curtain of plasma standing on the surface between two footpoints. */
    data class Prominence(val a: V3, val b: V3, val height: Double)

    /**
     * Active regions for [seed] and an activity level 0..2 (calm, normal, active): bipolar spot
     * groups in the royal belts (8–32° either side of the equator, Spörer), the leader closer to
     * the equator (Joy's law), the follower smaller and more broken. At most [MAX_SPOTS].
     */
    fun spots(seed: Long, activity: Int): List<Spot> {
        val groups = intArrayOf(2, 4, 7)[activity.coerceIn(0, 2)]
        val out = ArrayList<Spot>()
        for (g in 0 until groups) {
            fun u(i: Int) = Rnd.unit(seed, 0x5307L, g * 16L + i)
            val hemi = if (u(0) < 0.5) -1.0 else 1.0
            val lat = hemi * (8.0 + 24.0 * u(1)) * PI / 180
            val lon = 2 * PI * u(2)
            val size = (0.7 + 1.6 * u(3) * u(3)) * PI / 180
            val sep = (3.0 + 5.0 * u(4)) * PI / 180
            val tilt = hemi * (0.05 + 0.5 * abs(lat)) // follower poleward
            out += Spot(V3.ll(lon + sep / 2, lat - tilt * sep / 2), size)
            if (out.size >= MAX_SPOTS) break
            out += Spot(V3.ll(lon - sep / 2, lat + tilt * sep / 2), size * (0.45 + 0.4 * u(5)))
            if (out.size >= MAX_SPOTS) break
        }
        return out
    }

    /**
     * Quiet prominences / filaments, [MAX_PROMINENCES] of them: long curtains at mid and high
     * latitudes (the polar crown) and some near the active belts. Seen at the limb they glow
     * against space; on the disc the same curtain is a dark filament (H-alpha).
     */
    fun prominences(seed: Long, activity: Int): List<Prominence> {
        val n = intArrayOf(4, 5, 6)[activity.coerceIn(0, 2)]
        return (0 until n).map { k ->
            fun u(i: Int) = Rnd.unit(seed, 0x9703L, k * 16L + i)
            val hemi = if (u(0) < 0.5) -1.0 else 1.0
            val lat = hemi * (12.0 + 45.0 * u(1)) * PI / 180
            val lon = 2 * PI * (k + u(2)) / n
            val half = (4.0 + 9.0 * u(3)) * PI / 180
            val orient = (u(4) - 0.5) * 1.2 // mostly east-west, like the real ones
            val a = V3.ll(lon - half * cos(orient), lat - half * sin(orient))
            val b = V3.ll(lon + half * cos(orient), lat + half * sin(orient))
            Prominence(a, b, 0.05 + 0.10 * u(5) * u(5) + 0.04 * u(6))
        }
    }

    const val MAX_SPOTS = 16
    const val MAX_PROMINENCES = 6

    // ---- Eruptions ("corona explosions", D6) ----------------------------------------------------

    const val KIND_ERUPTION = 7
    const val ERUPTION_S = 40.0
    const val RISE_S = 9.0
    const val FLARE_S = 9.0
    const val CME_S = 10.5
    const val SETTLE_S = 30.0

    /** Mean seconds between eruptions for the `eruptions` setting (never, rare, often). */
    fun everyS(option: String): Double = when (option) {
        "rare" -> 600.0
        "often" -> 180.0
        else -> 0.0
    }

    /**
     * One eruption at [tS] seconds into it. Screen geometry is in solar radii from the disc
     * centre (y up). [dirX]/[dirY] = where the CME goes; [halo] = launched towards the viewer
     * (an expanding ring all around the disc).
     */
    data class Eruption(
        val tS: Double,
        val dirX: Double,
        val dirY: Double,
        val halo: Boolean,
        /** The erupting filament, in view coordinates (anchored near the limb, front side). */
        val curtain: Prominence,
        /** Flare ribbons 0..1 (eased, never a strobe). */
        val flare: Double,
        /** Extra overall light 0..[MAX_GAIN], ramped over seconds (flash-safe). */
        val gain: Double,
        /** CME front: centre distance (radii) and shell radius; 0 = not launched. */
        val cmeDist: Double,
        val cmeRadius: Double,
        /** CME brightness 0..1 (fades as it expands). */
        val cmeLevel: Double,
        /** Post-flare loops 0..1. */
        val loops: Double,
    )

    /** Overall light may rise by at most this much during a flare (flash safety, D6). */
    const val MAX_GAIN = 0.12

    private fun smooth(e0: Double, e1: Double, x: Double): Double {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0.0, 1.0)
        return t * t * (3 - 2 * t)
    }

    /** The eruption running at show time [tS] (seconds since the scene started), if any. */
    fun eruption(seed: Long, everyS: Double, tS: Double): Eruption? {
        val e = Events.active(seed, KIND_ERUPTION, everyS, ERUPTION_S, tS) ?: return null
        return eruptionAt(tS - e.startS, e.r1, e.r2)
    }

    /**
     * The eruption [t] seconds after it started; [r1] picks the place on the limb, [r2] the kind.
     * Mostly sideways (the front then crosses onto the side walls), sometimes a halo CME.
     */
    fun eruptionAt(t: Double, r1: Double, r2: Double): Eruption {
        val halo = r2 < 0.2
        // Position angle: left or right half of the limb, ±50° around the horizontal.
        val side = if (r1 < 0.5) -1.0 else 1.0
        val pa = (r1 * 2 % 1.0 - 0.5) * 100.0 * PI / 180
        val dirX = side * cos(pa)
        val dirY = sin(pa)
        // The filament lies along the limb, just on the front side so its ribbons show.
        val tang = V3(-dirY, dirX, 0.0)
        val base = V3(dirX * 0.96, dirY * 0.96, 0.28).unit()
        val half = 0.16
        val rise = smooth(0.0, RISE_S, t)
        val gone = smooth(CME_S, CME_S + 3.0, t)
        val h = (0.10 + 0.55 * rise * rise) * (1 - gone)
        val a = (base - tang * half).unit()
        val b = (base + tang * half).unit()
        val flare = smooth(FLARE_S - 0.5, FLARE_S + 1.5, t) * (1 - smooth(FLARE_S + 3.0, FLARE_S + 12.0, t))
        val gain = MAX_GAIN * smooth(FLARE_S - 0.5, FLARE_S + 1.5, t) * (1 - smooth(FLARE_S + 4.0, FLARE_S + 10.0, t))
        val tc = (t - CME_S).coerceAtLeast(0.0)
        val launched = t >= CME_S
        val dist = if (!launched) 0.0 else if (halo) 0.0 else 1.25 + 0.24 * tc + 0.004 * tc * tc
        val radius = if (!launched) 0.0 else if (halo) 1.1 + 0.28 * tc else 0.25 + 0.55 * (dist - 1.0)
        val level = if (!launched) 0.0 else smooth(0.0, 1.2, tc) * (1 - smooth(14.0, ERUPTION_S - CME_S, tc))
        val loops = smooth(SETTLE_S - 6.0, SETTLE_S, t) * (1 - smooth(ERUPTION_S - 5.0, ERUPTION_S, t))
        return Eruption(t, dirX, dirY, halo, Prominence(a, b, h), flare, gain, dist, radius, level, loops)
    }

    /** Position angle (radians, 0 = right, counter-clockwise) of a view-space point. */
    fun positionAngle(v: V3): Double = atan2(v.y, v.x)
}
