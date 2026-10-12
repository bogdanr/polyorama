package io.github.bogdanr.polyorama.core.scene

import kotlin.math.floor

/** Deterministic randomness: every wall gets the same numbers from the same inputs. */
object Rnd {
    /** splitmix64 finaliser. */
    fun mix(z0: Long): Long {
        var z = z0 + -0x61c8864680b583ebL
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        return z xor (z ushr 31)
    }

    fun hash(a: Long, b: Long, c: Long): Long = mix(mix(mix(a) + b) + c)

    /** Uniform in [0, 1). */
    fun unit(a: Long, b: Long, c: Long): Double = (hash(a, b, c) ushr 11) * (1.0 / (1L shl 53))
}

/** One occurrence of a rare event; [r1], [r2] are its own random parameters in [0, 1). */
data class SceneEvent(val slot: Long, val startS: Double, val r1: Double, val r2: Double)

/**
 * Rare events (art plan v3 1.5) as a pure function of (seed, kind, rate, time): every wall finds
 * the same events without messages. Time is cut into slots of [everyS]; each slot holds exactly
 * one event, starting somewhere in its middle 70%. So events never come in bursts, the mean
 * interval is [everyS], and two events are at least 0.3 x [everyS] apart.
 */
object Events {
    fun inSlot(seed: Long, kind: Int, everyS: Double, slot: Long): SceneEvent {
        val salt = kind.toLong() shl 40
        return SceneEvent(
            slot,
            slot * everyS + everyS * (0.15 + 0.7 * Rnd.unit(seed, salt, slot)),
            Rnd.unit(seed, salt + 1, slot),
            Rnd.unit(seed, salt + 2, slot),
        )
    }

    /** The event running at [tS] (started at most [durS] ago), if any. Needs [durS] < 0.3 x [everyS]. */
    fun active(seed: Long, kind: Int, everyS: Double, durS: Double, tS: Double): SceneEvent? {
        if (everyS <= 0) return null
        val k = floor(tS / everyS).toLong()
        for (s in k - 1..k) {
            val e = inSlot(seed, kind, everyS, s)
            if (tS >= e.startS && tS < e.startS + durS) return e
        }
        return null
    }

    /** Events starting in [fromS, toS). */
    fun between(seed: Long, kind: Int, everyS: Double, fromS: Double, toS: Double): List<SceneEvent> {
        if (everyS <= 0 || toS <= fromS) return emptyList()
        return (floor(fromS / everyS).toLong()..floor(toS / everyS).toLong())
            .map { inSlot(seed, kind, everyS, it) }
            .filter { it.startS >= fromS && it.startS < toS }
    }
}
