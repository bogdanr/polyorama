package io.github.bogdanr.polyorama.core.light

/**
 * How a light (or a scene) comes in and goes out (plan light-fixtures v3). The duration is the
 * light's own `fade_ms` (0..[MAX_FADE_MS]); 0 = instant. Named transitions wrap light on/off and
 * scene switching, so the "entrance animation" (fade in, light sweeping across the room) is a
 * property of switching, not a separate menu.
 */
enum class Transition {
    /** Cross-fade through black. */
    FADE,

    /**
     * The light sweeps in across the whole room, wall after wall, from the first picture of the
     * room's strip to the last (owner 2026-11-28: 'sweep should sweep the room, not a wall').
     */
    SWEEP;

    companion object {
        /** Longest fade the UI offers (0-5 s, owner 2026-10-12). */
        const val MAX_FADE_MS = 5000

        fun byName(s: String?): Transition? =
            values().firstOrNull { it.name.equals(RETIRED[s?.lowercase()] ?: s, ignoreCase = true) }

        /** Retired names still sent by older peers, presets and automations (owner 2026-11-28: 'Wave sucks'). */
        private val RETIRED = mapOf("wave" to "sweep")

        /** Clamped to the range the UI and the renderer assume. */
        fun clamp(ms: Int): Int = ms.coerceIn(0, MAX_FADE_MS)

        /**
         * The lamp's envelope 0..1 [sinceS] seconds after its `lightT0` (plan light-fixtures v7,
         * 5.1/5.2). On: ramps up over [fadeMs] (smoothstep: no visible kink at the ends). Off:
         * ramps down over [fadeMs] from the moment it was switched off; `lightT0` 0 while off =
         * gone at once (a key press wants the menu now).
         */
        fun envelope(on: Boolean, fadeMs: Int, lightT0: Long, sinceS: Double): Double {
            if (!on && lightT0 == 0L) return 0.0
            val x = if (fadeMs <= 0) 1.0 else (sinceS * 1000.0 / fadeMs).coerceIn(0.0, 1.0)
            val e = x * x * (3 - 2 * x)
            return if (on) e else 1 - e
        }

        /** A switched-off lamp still fading out at [nowMs]: the wall keeps drawing it over the menu. */
        fun fadingOut(on: Boolean, fadeMs: Int, lightT0: Long, nowMs: Long): Boolean =
            !on && lightT0 > 0 && fadeMs > 0 && nowMs - lightT0 in 0 until fadeMs
    }
}
