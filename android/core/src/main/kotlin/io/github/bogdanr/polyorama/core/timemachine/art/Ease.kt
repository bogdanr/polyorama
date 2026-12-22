package io.github.bogdanr.polyorama.core.timemachine.art

/** How things in the worlds start and stop: never at once (AGENTS.md: nothing changes state in a single frame). */
object Ease {
    /** 0 at [a], 1 at [b] ([b] may be below [a]), with a soft start and a soft end. */
    fun smooth(a: Double, b: Double, x: Double): Double {
        val t = ((x - a) / (b - a)).coerceIn(0.0, 1.0)
        return t * t * (3 - 2 * t)
    }

    /** Up from [a] to [b], held, down from [c] to [d]. */
    fun pulse(x: Double, a: Double, b: Double, c: Double, d: Double): Double = smooth(a, b, x) * (1 - smooth(c, d, x))

    /** Starts fast and settles (something arriving). */
    fun out(t: Double): Double { val u = 1 - t.coerceIn(0.0, 1.0); return 1 - u * u * u }

    /** Goes past its place a little and comes back (a needle, a lever let go). */
    fun overshoot(t: Double): Double {
        val u = t.coerceIn(0.0, 1.0) - 1
        return 1 + u * u * (2.6 * u + 1.6)
    }

    /** A soft start and a soft end, flatter at both than [smooth] (a gesture: slow in, slow out). */
    fun inOut(t: Double): Double { val u = t.coerceIn(0.0, 1.0); return u * u * u * (u * (u * 6 - 15) + 10) }

    /** Starts slowly and gathers speed (something falling, a blow coming down). */
    fun into(t: Double): Double { val u = t.coerceIn(0.0, 1.0); return u * u * u }

    /** 0 → 1 → 0 over 0..1, soft at the ends and at the top. */
    fun bell(u: Double): Double { if (u <= 0.0 || u >= 1.0) return 0.0; val s = kotlin.math.sin(Math.PI * u); return s * s }

    /**
     * A move that takes a breath first: it goes [back] the other way over the first fifth, then to 1,
     * a little past it and home (anticipation and follow-through in one curve). 0 at 0, 1 at 1.
     */
    fun anticipate(t: Double, back: Double = 0.12, past: Double = 0.08): Double {
        val u = t.coerceIn(0.0, 1.0)
        return when {
            u < 0.22 -> -back * bell(u / 0.44)
            u < 0.78 -> -back * bell(0.5) * (1 - inOut((u - 0.22) / 0.25)).coerceAtLeast(0.0) + (1 + past) * inOut((u - 0.22) / 0.56)
            else -> 1 + past * (1 - inOut((u - 0.78) / 0.22))
        }
    }

    /** Arrives with a spring: past 1, back under it, home (something heavy settling: a head after a nod, a tail after a flick). */
    fun settle(t: Double): Double {
        val u = t.coerceIn(0.0, 1.0)
        val w = u * u / (u + 0.05)     // it leaves softly too (it used to start at full speed, a jerk out of every hold)
        return 1 - kotlin.math.exp(-6.0 * w) * kotlin.math.cos(w * 9.5) * (1 - u)
    }

    /**
     * A drawn curve through keys ([at] 0..1 ascending, value, at, value, …), soft in and out of every
     * key: two keys with the same value are a hold, a key a little the other way before a move is its
     * anticipation. [u] wraps (a cycle): the last key runs on into the first.
     */
    fun keys(u: Double, vararg k: Double): Double {
        val n = k.size / 2
        val x = u - Math.floor(u)
        if (x < k[0]) { val span = k[0] + 1 - k[2 * n - 2]; return k[2 * n - 1] + (k[1] - k[2 * n - 1]) * inOut((x + 1 - k[2 * n - 2]) / span) }
        for (i in 0 until n - 1) if (x < k[2 * i + 2]) return k[2 * i + 1] + (k[2 * i + 3] - k[2 * i + 1]) * inOut((x - k[2 * i]) / (k[2 * i + 2] - k[2 * i]))
        val span = k[0] + 1 - k[2 * n - 2]
        return k[2 * n - 1] + (k[1] - k[2 * n - 1]) * inOut((x - k[2 * n - 2]) / span)
    }
}
