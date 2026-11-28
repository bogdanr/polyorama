package io.github.bogdanr.polyorama.core.light

/**
 * The state of one projector used as a lamp (plan light-fixtures v3). Plain data, shared by the
 * agent (rendering), the API, the web UI and Home Assistant.
 *
 * The light is rendered through a [Mask] (never a bare rectangle): the mask is an alpha field and
 * [rgb]/[colorTempK] + [brightness] colour it at render time. [content] empty = the plain shaped
 * light; a light-capable scene id = a scene-as-light (the bridge, e.g. "sun", "planets").
 *
 * A light is *not* part of the Show: it is the projector behaving like a lamp, controlled from
 * Home Assistant (and a discreet on-wall menu). Both write this same state through one endpoint.
 */
data class LightState(
    val on: Boolean = false,
    /** 0..255, proportional to the light on the wall ([drive]). */
    val brightness: Int = 255,
    /** 0xRRGGBB, used when [colorTempK] is 0. White: every subpixel open, the most light there is. */
    val rgb: Int = 0xFFFFFF,
    /** 0 = use [rgb]; 2000..6500 K = a white point. */
    val colorTempK: Int = 0,
    val mask: String = Masks.DEFAULT,
    /** 0..[Transition.MAX_FADE_MS]. */
    val fadeMs: Int = 1200,
    val transition: Transition = Transition.FADE,
    /** "" = the plain shaped light; else a light-capable scene id. */
    val content: String = "",
) {
    /** Clamped to the ranges the renderer and the UI assume. */
    fun normalized(): LightState = copy(
        brightness = brightness.coerceIn(0, 255),
        rgb = rgb and 0xFFFFFF,
        colorTempK = colorTempK.coerceIn(0, 6500),
        mask = Masks.canonical(mask).let { if (Masks.byId(it) != null) it else Masks.DEFAULT },
        fadeMs = Transition.clamp(fadeMs),
        // A retired scene id (e.g. "planets", now the Moon) from an older peer, preset or automation.
        content = io.github.bogdanr.polyorama.core.scene.Scenes.canonical(content),
    )

    /** The effective colour: [rgb], or the blackbody colour of [colorTempK] when set. */
    fun color(): Int = if (colorTempK > 0) kelvinRgb(colorTempK) else rgb and 0xFFFFFF

    /**
     * Compact, space-free form for the cluster wire (plan light-fixtures v3): `:`-separated, ids
     * and option names carry no `:` or `,`. Unknown or short input decodes to null (older peer).
     */
    fun wire(): String = listOf(
        if (on) "1" else "0", brightness.toString(), rgb.toString(), colorTempK.toString(),
        mask.ifEmpty { "-" }, fadeMs.toString(), transition.name, content.ifEmpty { "-" },
    ).joinToString(":")

    companion object {
        fun parse(s: String): LightState? = runCatching {
            val f = s.split(':')
            // The old default lamp, never changed by anyone: an amber glow at 200 becomes today's
            // default (white flood at full). A colour or brightness someone chose is kept.
            if (f[4] == "glow" && f[1] == "200" && f[2] == OLD_RGB.toString() && f[3] == "0") {
                return@runCatching LightState(
                    on = f[0] == "1",
                    fadeMs = f[5].toInt(),
                    transition = Transition.byName(f[6]) ?: Transition.FADE,
                    content = f[7].let { if (it == "-") "" else it },
                ).normalized()
            }
            LightState(
                on = f[0] == "1",
                brightness = f[1].toInt(),
                rgb = f[2].toInt(),
                colorTempK = f[3].toInt(),
                mask = f[4].let { if (it == "-") Masks.DEFAULT else it },
                fadeMs = f[5].toInt(),
                transition = Transition.byName(f[6]) ?: Transition.FADE,
                content = f[7].let { if (it == "-") "" else it },
            ).normalized()
        }.getOrNull()

        /** The default colour before 2026-11-28 (an amber that left out most of the blue). */
        const val OLD_RGB = 0xFFB54A

        /** 0..1 brightness as a float. */
        fun level(brightness: Int): Float = brightness.coerceIn(0, 255) / 255f

        /**
         * The pixel level that puts [level] (0..1, a share of the most light) on the wall: the panel
         * turns a pixel value v into about v^2.2 of its light, so half the brightness in Home
         * Assistant is half the lumens, like a bulb, not a fifth. 1 stays 1.
         */
        fun drive(level: Float): Float = Math.pow(level.coerceIn(0f, 1f).toDouble(), 1 / GAMMA).toFloat()

        const val GAMMA = 2.2

        /**
         * A rough blackbody colour for a white point (Tanner Helland's approximation), enough to
         * tint the wall warm or cool. Returns 0xRRGGBB.
         */
        fun kelvinRgb(kelvin: Int): Int {
            val t = kelvin.coerceIn(1000, 40000) / 100.0
            val r: Double
            val g: Double
            if (t <= 66) {
                r = 255.0
                g = 99.4708025861 * Math.log(t) - 161.1195681661
            } else {
                r = 329.698727446 * Math.pow(t - 60, -0.1332047592)
                g = 288.1221695283 * Math.pow(t - 60, -0.0755148492)
            }
            val b = when {
                t >= 66 -> 255.0
                t <= 19 -> 0.0
                else -> 138.5177312231 * Math.log(t - 10) - 305.0447927307
            }
            fun c(v: Double) = v.coerceIn(0.0, 255.0).toInt()
            return (c(r) shl 16) or (c(g) shl 8) or c(b)
        }
    }
}
