package io.github.bogdanr.polyorama.core.kinect

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * What flies like a thrown ball among the ball-sized things of each frame ([BodyFrame.balls], found by kball.c), and
 * where and when it hits the wall (plan 2026-12-24-polyorama-ball-games-v1).
 *
 * The picture is ~110 ms behind the feed ([io.github.bogdanr.polyorama.core.kinect.BodyTracker]'s lead), so a hit is
 * said **before** it happens: from [MIN_POINTS] sightings on, a straight line sideways and forward and a falling curve
 * downwards give the moment of contact, and the hit comes out once that is at most [LEAD_MS] away. A ball too fast to be
 * seen on its way (above ~8 m/s it leaves no depth) is still seen coming back: that hit comes out [Hit.late], traced
 * back to the wall.
 *
 * Measured on p3 on 2026-12-24 (the recordings in core/src/test/resources/kinect): see BallTrackerTest.
 *
 * Camera metres as [BodyFrame] ([KinectCam.metres]). Not thread-safe.
 */
class BallTracker {
    /** The play wall: unit normal towards the Kinect and distance, camera metres. */
    class Wall(val nx: Double, val ny: Double, val nz: Double, val dist: Double) {
        /** How far in front of the wall a point is, m. */
        fun off(x: Double, y: Double, z: Double) = nx * x + ny * y + nz * z + dist

        companion object {
            /** From the fingerprint kept with the calibration, for points levelled with [pitchDeg]. */
            fun of(f: RoomSurfaces.Fingerprint, pitchDeg: Float): Wall {
                val yaw = Math.toRadians(f.yawDeg); val tilt = Math.toRadians(f.tiltDeg - pitchDeg)
                return Wall(sin(yaw) * cos(tilt), sin(tilt), -cos(yaw) * cos(tilt), f.dist)
            }
        }
    }

    class Hit(
        val id: Int,
        /** Moment of contact, the feed's clock (elapsedRealtime); in the future unless [late]. */
        val tMs: Long,
        /** The ball at contact, camera metres. */
        val x: Float, val y: Float, val z: Float,
        /** Speed into the wall, m/s. */
        val speed: Float,
        /** Seen only on its way back. */
        val late: Boolean,
    )

    class Pt(val t: Long, val x: Double, val y: Double, val z: Double)

    private class Track(val id: Int) {
        val p = ArrayList<Pt>()
        var seen = 0
        var fired = false
        var rms = 0.0
        val last get() = p[p.size - 1]
        fun add(q: Pt) { p.add(q); seen++; if (p.size > KEEP) p.removeAt(0) }
    }

    /** Null = no wall known: tracks only, no hits. */
    var wall: Wall? = null
    /** The floor, camera metres (minus the Kinect's height); a flight that would end below it bounces first. */
    var floorY = -99.0
    private val tracks = ArrayList<Track>()
    private val old = ArrayList<List<Pt>>()
    private var nextId = 1
    private var lastHitT = Long.MIN_VALUE / 2

    /** The ball now: the best live track's newest point, or null (for scenes that react to a ball in the air). */
    fun flying(now: Long): Pt? = tracks.filter { it.seen >= MIN_POINTS && now - it.last.t < 120 }.maxByOrNull { it.seen }?.last

    /**
     * The ball coming at the wall: seconds to contact from [now] and its place there, as soon as three sightings agree,
     * for a target that may dodge. Null = none.
     */
    fun coming(now: Long): Hit? {
        val w = wall ?: return null
        return tracks.filter { it.seen >= 3 && now - it.last.t < 150 }.mapNotNull { contact(it, w) }
            .filter { it.speed > MIN_SPEED && it.tMs > now && it.tMs - now < 700 }.minByOrNull { it.tMs }
    }

    fun reset() { tracks.clear(); old.clear(); lastHitT = Long.MIN_VALUE / 2 }

    /** One frame; the hits it settles (usually none). */
    fun step(f: BodyFrame, pitchDeg: Float = f.pitchDeg): List<Hit> = step(f.tMs, f.balls.map {
        val m = KinectCam.metres(it.u, it.v, it.d, pitchDeg)
        Pt(f.tMs, m[0].toDouble(), m[1].toDouble(), m[2].toDouble())
    })

    fun step(t: Long, seen: List<Pt>): List<Hit> {
        for (tr in tracks) {
            val dt = t - tr.last.t
            if (dt <= 0) continue
            val tol = (if (tr.seen < 4) 0.30 else 0.18) * (1 + (dt - 34).coerceAtLeast(0) / 66.0)
            var best: Pt? = null; var bd = tol
            val e = at(tr, t)
            for (q in seen) { val d = dist(e, q); if (d < bd) { bd = d; best = q } }
            best?.let { tr.add(it); fitRms(tr) }
        }
        // new ones: any two sightings one or two frames apart with a throw's speed between them
        for (k in old.indices) for (a in old[k]) for (q in seen) {
            val dt = (q.t - a.t) / 1000.0
            if (dt <= 0 || dt > 0.12) continue
            val v = dist(a, q) / dt
            if (v < 1.5 || v > 25) continue
            if (tracks.any { it.last === q && it.p.size > 2 && it.p.any { p -> p === a } }) continue
            tracks.add(Track(nextId++).also { it.add(a); it.add(q) })
        }
        // several stories about the same sighting: the two best told stay
        tracks.sortWith(compareByDescending<Track> { it.seen }.thenBy { it.rms })
        val out = ArrayList<Track>()
        for (tr in tracks) {
            if (t - tr.last.t > LOST_MS) continue
            // it no longer flies as it did: it bounced, and what comes now is a new flight
            if (tr.seen > 3 && tr.rms > BROKEN_RMS) continue
            if (out.count { it.last === tr.last } >= 2 || out.size >= 40) continue
            out.add(tr)
        }
        tracks.clear(); tracks.addAll(out)
        old.add(0, seen); while (old.size > 3) old.removeAt(old.size - 1)
        return hits(t)
    }

    private fun hits(now: Long): List<Hit> {
        val w = wall ?: return emptyList()
        var out: ArrayList<Hit>? = null
        for (tr in tracks) {
            if (tr.fired || tr.seen < 3 || tr.rms > MAX_RMS) continue
            val h = contact(tr, w) ?: continue
            val ahead = h.tMs - now
            val ok = if (h.late) {
                val first = tr.p[0]
                w.off(first.x, first.y, first.z) < 0.8 && first.t - h.tMs in 0..130 && ahead >= -LATE_MS && h.speed > 1.0
            } else tr.seen >= MIN_POINTS && h.speed > MIN_SPEED && ahead in -40..LEAD_MS
            if (!ok || h.y < floorY + 0.1) continue
            tr.fired = true
            // one ball, one hit: the way back, or a second story about the same flight, adds none
            if (abs(h.tMs - lastHitT) < SAME_MS) continue
            lastHitT = h.tMs
            (out ?: ArrayList<Hit>().also { out = it }).add(h)
        }
        return out ?: emptyList()
    }

    /** Where the track meets the wall: ahead of it when it flies there, behind it when it comes back. */
    private fun contact(tr: Track, w: Wall): Hit? {
        val p = if (tr.p.size > FIT) tr.p.subList(tr.p.size - FIT, tr.p.size) else tr.p
        val t0 = p[0].t
        line(p, t0) { w.off(it.x, it.y, it.z) }
        val s0 = a; val vs = b
        if (abs(vs) < 0.5) return null
        val tc = (RADIUS - s0) / vs
        line(p, t0) { it.x }; val x = a + b * tc
        line(p, t0) { it.z }; val z = a + b * tc
        line(p, t0) { it.y + G / 2 * sec(it.t, t0) * sec(it.t, t0) }; val y = a + b * tc - G / 2 * tc * tc
        return Hit(tr.id, t0 + Math.round(tc * 1000), x.toFloat(), y.toFloat(), z.toFloat(), abs(vs).toFloat(), late = vs > 0)
    }

    private fun at(tr: Track, t: Long): Pt {
        val p = if (tr.p.size > FIT) tr.p.subList(tr.p.size - FIT, tr.p.size) else tr.p
        val t0 = p[0].t; val s = sec(t, t0)
        line(p, t0) { it.x }; val x = a + b * s
        line(p, t0) { it.z }; val z = a + b * s
        line(p, t0) { it.y + G / 2 * sec(it.t, t0) * sec(it.t, t0) }
        return Pt(t, x, a + b * s - G / 2 * s * s, z)
    }

    private fun fitRms(tr: Track) {
        var e = 0.0
        val n = minOf(tr.p.size, FIT)
        for (i in tr.p.size - n until tr.p.size) { val q = tr.p[i]; val d = dist(at(tr, q.t), q); e += d * d }
        tr.rms = sqrt(e / n)
    }

    private var a = 0.0
    private var b = 0.0

    /** Least squares line a + b s through [f] of the points. */
    private inline fun line(p: List<Pt>, t0: Long, f: (Pt) -> Double) {
        var mt = 0.0; var my = 0.0
        for (q in p) { mt += sec(q.t, t0); my += f(q) }
        mt /= p.size; my /= p.size
        var xx = 0.0; var xy = 0.0
        for (q in p) { val d = sec(q.t, t0) - mt; xx += d * d; xy += d * (f(q) - my) }
        b = if (xx > 1e-9) xy / xx else 0.0
        a = my - b * mt
    }

    private fun sec(t: Long, t0: Long) = (t - t0) / 1000.0
    private fun dist(p: Pt, q: Pt) = sqrt((p.x - q.x) * (p.x - q.x) + (p.y - q.y) * (p.y - q.y) + (p.z - q.z) * (p.z - q.z))

    companion object {
        const val MIN_POINTS = 4
        /** A hit comes out when it is this near, ms: the picture's delay and a little. */
        const val LEAD_MS = 130L
        /** Slower than this into the wall is a hand, a bounce on the floor, a ball put down. */
        const val MIN_SPEED = 2.5f
        /** A ball coming back is believed this long after it was at the wall. */
        const val LATE_MS = 180L
        /** Two hits closer than this are one ball. */
        const val SAME_MS = 400L
        private const val LOST_MS = 140L
        private const val KEEP = 10
        private const val FIT = 8
        private const val MAX_RMS = 0.08
        private const val BROKEN_RMS = 0.10
        private const val RADIUS = 0.033
        private const val G = 9.81
    }
}
