package io.github.bogdanr.polyorama.core.timemachine.art

import io.github.bogdanr.polyorama.core.scene.Events
import io.github.bogdanr.polyorama.core.scene.Rnd
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * What is in a world's air (owner 2026-12-01: "ca și cum ar fi o scenă făcută de Disney"): snow
 * coming down, sparks going up from a fire, fireflies over a meadow, dust in a lamp's light, a
 * shooting star now and then. Small crisp points of light, added to the picture (light on a black
 * wall), each where f(seed, show time) puts it, so a flake that leaves one wall comes onto the next.
 *
 * A [Swarm] is one kind of them in one part of a world; [Air.motes] gives those near one wall.
 */
class Swarm(
    val kind: Kind,
    /** How many: per height of the room's strip for those that are everywhere, in all for those with a [source]. */
    val count: Double,
    /** Their light (ARGB). */
    val color: Int,
    /** How big across, in heights of the wall (0.004 = 3 px on a 720 px wall). */
    val size: Double,
    /** The heights they live between (snow falls from [y1] to [y0], sparks rise from [y0] to [y1]). */
    val y0: Double, val y1: Double,
    /** Where round the room they come from (0..1, like a landmark) plus [shift] heights; null = everywhere. */
    val source: Double? = null, val shift: Double = 0.0,
    /** How far to each side of the source they reach (heights). */
    val spread: Double = 0.3,
    /** In front of everything painted (the flakes nearest the room); else between the grove and the foreground. */
    val front: Boolean = false,
    /** How near they are, as a layer's depth: they move with the view like one. */
    val depth: Double = 0.6,
    /** How fast, against the kind's own pace. */
    val speed: Double = 1.0,
    /** METEOR: about one every this many seconds. */
    val every: Double = 0.0,
    /** A source whose place depends on the room: from the strip's length (heights) to where it is (heights along it). */
    val where: ((totalH: Double) -> Double)? = null,
) {
    enum class Kind {
        /** Falls, swaying, at its own pace; the nearest are biggest. */
        SNOW,
        /** Rises from a fire, winding, and goes out. */
        EMBER,
        /** Wanders round its own spot and lights up slowly now and then. */
        FIREFLY,
        /** Hangs in the air and drifts: dust in lamp light, pollen, ash. */
        DRIFT,
        /** A shooting star: a short streak across the sky, once in a while. */
        METEOR,
    }
}

/** The motes near one wall at one moment: x (heights along the room), y, size (heights), then the light (r, g, b, 0..1). */
class Motes(val max: Int = 320) {
    val v = FloatArray(max * 6)
    var n = 0
    fun clear() { n = 0 }
    fun add(x: Double, y: Double, size: Double, color: Int, k: Double) {
        if (n >= max || k <= 0.004) return
        val o = n * 6
        v[o] = x.toFloat(); v[o + 1] = y.toFloat(); v[o + 2] = size.toFloat()
        val kk = k.coerceIn(0.0, 1.0).toFloat()
        v[o + 3] = ((color ushr 16) and 255) / 255f * kk; v[o + 4] = ((color ushr 8) and 255) / 255f * kk; v[o + 5] = (color and 255) / 255f * kk
        n++
    }
}

object Air {
    private fun frac(x: Double) = x - floor(x)
    private fun rnd(seed: Long, salt: Long, i: Long) = Rnd.unit(seed, salt, i)

    /**
     * Adds to [out] the motes of [world]'s swarms of the [front] or the back that are within
     * [reach] heights of the stretch [s] covers. x is given near that stretch (the room is a ring).
     */
    fun motes(world: World, seed: Long, t: Double, s: Slice, front: Boolean, out: Motes, reach: Double = 0.1) {
        for ((k, sw) in world.air.withIndex()) {
            if (sw.front != front) continue
            val salt = 9000L + k * 16
            when (sw.kind) {
                Swarm.Kind.METEOR -> meteor(sw, seed, salt, t, s, out)
                else -> if (sw.source == null && sw.where == null) spread(sw, salt, t, s, out, reach) else fromSource(sw, salt, t, s, out, reach)
            }
        }
    }

    /** Motes that are everywhere round the room: each has its own column, so the room's count never changes. */
    private fun spread(sw: Swarm, salt: Long, t: Double, s: Slice, out: Motes, reach: Double) {
        val count = maxOf(1, (s.totalH * sw.count).roundToInt())
        val cell = s.totalH / count
        val wander = if (sw.kind == Swarm.Kind.SNOW) 0.25 else 0.35
        val first = floor((s.x0 - reach - wander) / cell).toInt()
        val last = floor((s.x1 + reach + wander) / cell).toInt()
        for (j in first..last) {
            val i = Math.floorMod(j, count).toLong()
            one(sw, salt, i, t, j * cell + rnd(s.seed, salt, i) * cell, 0.0, out)
        }
    }

    /** Motes that come from one place (a fire's sparks, the fireflies of one meadow). */
    private fun fromSource(sw: Swarm, salt: Long, t: Double, s: Slice, out: Motes, reach: Double) {
        var home = sw.where?.invoke(s.totalH) ?: (sw.source!! * s.totalH + sw.shift)
        val mid = s.x0 + s.w / 2
        home += s.totalH * Math.round((mid - home) / s.totalH)
        if (abs(home - mid) > s.w / 2 + sw.spread + reach + 0.4) return
        val n = sw.count.roundToInt()
        for (i in 0 until n) one(sw, salt, i.toLong(), t, home, (rnd(s.seed, salt, i.toLong()) * 2 - 1) * sw.spread, out)
    }

    /** One mote: [home] is its place along the room, [off] how far from it it strays at most (those of a source). */
    private fun one(sw: Swarm, salt: Long, i: Long, t: Double, home: Double, off: Double, out: Motes) {
        val seed = 77L
        val x = home + off
        val a = rnd(seed, salt + 1, i); val b = rnd(seed, salt + 2, i); val c = rnd(seed, salt + 3, i)
        val h = sw.y1 - sw.y0
        when (sw.kind) {
            Swarm.Kind.SNOW -> {
                // the big ones are near: they fall faster and sway wider
                val near = 0.45 + 0.55 * b
                val u = frac(a + t * sw.speed * 0.045 * (0.6 + 0.9 * near))
                val y = sw.y1 - u * h
                val dx = 0.05 * near * sin(t * (0.5 + 0.5 * c) + a * 40) + 0.02 * sin(t * 1.7 + c * 30) + 0.10 * u
                // it comes out of the dark at the top and melts into the ground's
                val k = Ease.smooth(0.0, 0.08, u) * Ease.smooth(1.0, 0.90, u) * (0.45 + 0.55 * near)
                out.add(x + dx, y, sw.size * (0.5 + 0.9 * near), sw.color, k)
            }
            Swarm.Kind.EMBER -> {
                val life = 2.6 + 2.4 * b
                val u = frac(a + t * sw.speed / life)
                val y = sw.y0 + h * (1 - (1 - u) * (1 - u))
                // out from the fire's middle, winding as it cools
                val xx = home + off * (0.25 + 0.75 * u)
                val wind = 0.035 * u * sin(t * (1.3 + c) + a * 20) + 0.05 * u * u * sin(t * 0.31 + c * 9)
                val k = Ease.smooth(0.0, 0.06, u) * (1 - u) * (1 - u) * (0.6 + 0.4 * sin(t * 9 + a * 50))
                out.add(xx + wind, y, sw.size * (1.1 - 0.6 * u), Hue.mix(sw.color, 0xFFFF5A18.toInt(), u), k)
            }
            Swarm.Kind.FIREFLY -> {
                val y = sw.y0 + h * b + 0.035 * sin(t * sw.speed * (0.23 + 0.2 * c) + a * 30)
                val dx = 0.07 * sin(t * sw.speed * (0.17 + 0.15 * a) + c * 20) + 0.03 * sin(t * sw.speed * 0.61 + b * 12)
                // lit for a couple of seconds, dark for a few: never all at once
                val beat = frac(a * 7 + t / (4.5 + 3.5 * c))
                val k = Ease.smooth(0.0, 0.12, beat) * Ease.smooth(0.50, 0.30, beat)
                out.add(x + dx, y, sw.size, sw.color, k)
            }
            Swarm.Kind.DRIFT -> {
                val y = sw.y0 + h * frac(b + t * sw.speed * 0.006 * (c - 0.35)) + 0.012 * sin(t * 0.4 + a * 30)
                val dx = 0.05 * sin(t * sw.speed * (0.07 + 0.08 * a) + c * 20) + t * sw.speed * 0.004 * (a - 0.5)
                val k = 0.35 + 0.65 * (0.5 + 0.5 * sin(t * (0.25 + 0.3 * b) + c * 40))
                val edge = Ease.smooth(0.0, 0.1, frac(b + t * sw.speed * 0.006 * (c - 0.35))) * Ease.smooth(1.0, 0.9, frac(b + t * sw.speed * 0.006 * (c - 0.35)))
                out.add(x + dx, y, sw.size * (0.6 + 0.8 * a), sw.color, k * edge)
            }
            Swarm.Kind.METEOR -> {}
        }
    }

    /** A shooting star: its head and a tail of fading points, for a second and a bit, somewhere over this world. */
    private fun meteor(sw: Swarm, seed: Long, salt: Long, t: Double, s: Slice, out: Motes) {
        val dur = 1.3
        val e = Events.active(seed, 700 + (salt % 97).toInt(), sw.every, dur, t) ?: return
        val u = (t - e.startS) / dur
        var x0 = e.r1 * s.totalH
        val mid = s.x0 + s.w / 2
        x0 += s.totalH * Math.round((mid - x0) / s.totalH)
        val dir = if (e.r2 < 0.5) -1.0 else 1.0
        val y0 = sw.y0 + (sw.y1 - sw.y0) * (0.5 + 0.5 * frac(e.r2 * 7.31))
        val len = 0.55
        val fade = Ease.smooth(0.0, 0.15, u) * Ease.smooth(1.0, 0.55, u)
        for (j in 0 until 14) {
            val q = u - j * 0.012
            if (q < 0) continue
            val x = x0 + dir * len * q
            val y = y0 - 0.42 * len * q
            out.add(x, y, sw.size * (1.0 - j * 0.055), sw.color, fade * (1.0 - j / 14.0) * (1.0 - j / 14.0))
        }
    }
}
