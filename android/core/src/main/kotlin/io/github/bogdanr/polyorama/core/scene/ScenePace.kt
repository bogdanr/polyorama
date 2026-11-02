package io.github.bogdanr.polyorama.core.scene

/**
 * A scene's travel clock (plan travellers v1, T9): how far a scene with a speed setting has
 * travelled, in "travel seconds" (show seconds at rate 1).
 *
 * Positions in such a scene are f(travel time), not f(show time): a new speed changes how fast
 * travel time runs **from now on**, so nothing jumps. That needs to know when the speed changed and
 * how far the scene had travelled by then, the same on every wall, so the anchor lives in the
 * replicated room state ([io.github.bogdanr.polyorama.core.remote.UiState.pace]).
 *
 * The new rate eases in over [EASE_MS]: nothing changes speed in a single frame.
 */
data class Pace(val key: String, val rates: List<Double>) {
    fun rate(def: SceneDef, params: List<Int>): Double {
        val i = def.settings.indexOfFirst { it.key == key }
        if (i < 0) return 1.0
        return rates.getOrElse(def.normalize(params)[i]) { 1.0 }
    }
}

/**
 * The last speed change: at shared show ms [tMs] the scene had travelled [baseMs] travel ms and
 * ran at [fromPermille] / 1000. [tMs] 0 = never changed: travel = rate x (show - scene start).
 */
data class PaceAnchor(val tMs: Long = 0, val baseMs: Long = 0, val fromPermille: Int = 0) {
    val none get() = tMs == 0L

    /** On the wire: `p:<t>:<base>:<from>`. */
    fun wire() = "p:$tMs:$baseMs:$fromPermille"

    companion object {
        const val EASE_MS = 1500.0

        fun parse(s: String): PaceAnchor? = try {
            val p = s.split(':')
            if (p.size != 4 || p[0] != "p") null else PaceAnchor(p[1].toLong(), p[2].toLong(), p[3].toInt())
        } catch (e: RuntimeException) {
            null
        }
    }

    /** Travel ms at shared show ms [showMs], for a scene started at [t0Ms] now running at [rate]. */
    fun travelMs(t0Ms: Long, showMs: Double, rate: Double): Double {
        if (none) return rate * (showMs - t0Ms)
        val r0 = fromPermille / 1000.0
        val d = showMs - tMs
        // Before the change (a trail's older samples): the old rate.
        if (d <= 0) return baseMs + r0 * d
        if (d < EASE_MS) return baseMs + r0 * d + (rate - r0) * d * d / (2 * EASE_MS)
        return baseMs + r0 * EASE_MS + (rate - r0) * EASE_MS / 2 + rate * (d - EASE_MS)
    }

    /** The rate at [showMs] (mid-ease included). */
    fun rateAt(showMs: Double, rate: Double): Double {
        if (none) return rate
        val r0 = fromPermille / 1000.0
        val d = showMs - tMs
        return if (d <= 0) r0 else if (d < EASE_MS) r0 + (rate - r0) * d / EASE_MS else rate
    }

    /** The anchor after the rate changes from [oldRate] to a new one at [nowMs]. */
    fun changed(t0Ms: Long, nowMs: Long, oldRate: Double): PaceAnchor {
        val base = travelMs(t0Ms, nowMs.toDouble(), oldRate)
        val from = rateAt(nowMs.toDouble(), oldRate)
        return PaceAnchor(maxOf(1L, nowMs), Math.round(base), Math.round(from * 1000).toInt())
    }
}
