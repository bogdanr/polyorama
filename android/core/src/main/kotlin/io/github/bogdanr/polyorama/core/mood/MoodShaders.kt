package io.github.bogdanr.polyorama.core.mood

/**
 * Builds the engine's GLSL for a mood (content packs v5) from the shared asset files
 * (`web/engine/prelude.glsl`, `look.glsl`, `passes.glsl`) and the pack's own files. The Studio
 * (`web/studio/engine.js`) does exactly the same steps, so a shader that compiles there compiles
 * here (both are GLSL ES 3.00).
 *
 * Errors name the pack's own lines: `#line 1 1` before its file (source string 1 = the pack).
 */
class MoodShaders(private val prelude: String, private val look: String, private val passes: String) {
    enum class Pass(val define: String, val vertex: Boolean = false) {
        VS_FULL("POLY_VS_FULL", true),
        BG("POLY_BG"),
        RAW("POLY_RAW"),
        VS_SPRITE("POLY_VS_SPRITE", true),
        SPRITE("POLY_SPRITE"),
        COPY("POLY_COPY"),
        BRIGHT("POLY_BRIGHT"),
        BLUR("POLY_BLUR"),
        FINAL("POLY_FINAL"),
    }

    /** One shader's text and where the pack's file starts (for mapping error lines). */
    class Source(val text: String, val packFile: String?)

    /**
     * The text for [pass]; [pack] is the pack's file it wraps (`bg.glsl`, `raw.glsl`,
     * `sprites.glsl`), [m] its manifest (settings become uniforms `s_<key>`).
     */
    fun source(pass: Pass, m: MoodManifest? = null, pack: String? = null, atlas: Boolean = false): Source {
        val b = StringBuilder()
        b.append("#version 300 es\nprecision highp float;\nprecision highp int;\n")
        b.append("#define ").append(pass.define).append('\n')
        if (atlas) b.append("#define POLY_ATLAS\n")
        if (pass == Pass.SPRITE && pack != null && MoodLint.LOOK_ENTRY.containsMatchIn(pack)) b.append("#define POLY_HAS_LOOK\n")
        // Fragment passes: the full-screen ones get v_uv; sprites have their own inputs.
        if (!pass.vertex) b.append(if (pass == Pass.SPRITE) "out vec4 o_frag;\n" else "in vec2 v_uv;\nout vec4 o_frag;\n")
        b.append(prelude).append('\n')
        b.append(look).append('\n')
        m?.settings?.forEach { b.append("uniform float s_").append(it.key).append(";\n") }
        if (pack != null) {
            b.append("#line 1 1\n").append(ascii(pack)).append("\n#line 1 2\n")
        }
        b.append(passes).append('\n')
        return Source(b.toString(), pack?.let { packFileOf(pass) })
    }

    companion object {
        fun packFileOf(pass: Pass) = when (pass) {
            Pass.BG -> MoodPack.BG
            Pass.RAW -> MoodPack.RAW
            Pass.VS_SPRITE, Pass.SPRITE -> MoodPack.SPRITES
            else -> null
        }

        /**
         * The level under which a colour ends black in `look_grade` whatever its hue (the look's
         * `u_look_cut`): the grade takes [black] off after it has, at most, raised a colour by its
         * saturation, the larger of its tints and its exposure, so a colour whose brightest
         * channel is at or under black / that product is 0 afterwards. `look_finish` answers such
         * a pixel at once. Proof of the bound, for a colour with channels in 0..M and luminance l
         * (a weighted mean of them, so l <= M): the saturation mix l + sat (c - l) is at most M
         * for sat <= 1 and at most sat M above it; a tint is a mix of [shadow] and [high], so at
         * most their largest component; the exposure multiplies. A little under the exact value
         * ([SAFETY]) so rounding on a GPU can only make the look do the work, never skip it wrongly.
         * 0 (only true black is skipped) when the grade can't be bounded.
         */
        fun lookCut(shadow: FloatArray, high: FloatArray, sat: Float, exposure: Float, black: Float): Float {
            val tint = (shadow.asList() + high.asList()).maxOrNull() ?: return 0f
            val grow = maxOf(1f, sat) * tint * exposure
            if (!(grow > 0f) || !(black > 0f) || sat < 0f || grow.isInfinite()) return 0f
            return black / grow * SAFETY
        }

        const val SAFETY = 0.98f

        /** Entries along each side of the look's table ([lookLut]). */
        const val LUT_N = 32

        /**
         * The look for one linear colour [c] (r, g, b): grade, true black, shoulder, gamma; the
         * panel's value, 0..1. This is the look's definition (look.glsl says it in words). The
         * shader works out the saturation and the black level and reads the rest from [lookLut];
         * [lookFast] is that, on the CPU.
         */
        fun lookColour(c: DoubleArray, shadow: FloatArray, high: FloatArray, sat: Float, exposure: Float, black: Float): DoubleArray {
            val l = 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2]
            val t = (l / 0.5).coerceIn(0.0, 1.0).let { it * it * (3 - 2 * it) }
            return DoubleArray(3) { i ->
                val x = maxOf(l + (c[i] - l) * sat, 0.0) * (shadow[i] + (high[i] - shadow[i]) * t) * exposure
                panel(maxOf(x - black, 0.0) / (1.0 - black))
            }
        }

        /** Shoulder and gamma: a graded linear value -> the panel's, 0..1. */
        private fun panel(v: Double): Double {
            val x = if (v >= 0.7) 0.7 + 0.3 * (1.0 - kotlin.math.exp(-(v - 0.7) / 0.3)) else v
            return Math.pow(x, 1.0 / 2.2).coerceIn(0.0, 1.0)
        }

        /**
         * The black level where each channel meets it (the shader's `u_look_black.rgb`): the grade
         * takes [black] off after the tint and the exposure, and where it is dark the tint is
         * [shadow], so a channel is black up to black / (its shadow tint * exposure).
         */
        fun lookBlack(shadow: FloatArray, exposure: Float, black: Float): FloatArray =
            FloatArray(3) { val k = shadow[it] * exposure; if (k > 0f && black > 0f) black / k else 0f }

        /**
         * The most a colour can be when it reaches the table: the buffers hold up to 1, bloom
         * ([bloom] = its strength, 0 without) adds its light, and a saturation over 1 pushes a
         * channel further from the grey.
         */
        fun lookMax(sat: Float, bloom: Float): Float = (1f + maxOf(0f, bloom)) * maxOf(1f, sat)

        /**
         * The smooth part of the look as a table for the GPU: [n]^3 RGBA8 entries, red fastest,
         * then green, then blue. Entry (i, j, k) is the panel's value for the colour, past its
         * saturation and black level ([lookBlack]), ((i, j, k) / (n - 1))^2 * [max]. A channel at
         * 0 there is black, whatever the others are.
         */
        fun lookLut(shadow: FloatArray, high: FloatArray, exposure: Float, black: Float, max: Float, n: Int = LUT_N): ByteArray {
            val out = ByteArray(n * n * n * 4)
            val lin = DoubleArray(n) { val u = it.toDouble() / (n - 1); u * u * max }
            val b = lookBlack(shadow, exposure, black)
            val c = DoubleArray(3)
            var o = 0
            for (k in 0 until n) for (j in 0 until n) for (i in 0 until n) {
                c[0] = lin[i]; c[1] = lin[j]; c[2] = lin[k]
                // The luminance the tint goes by is the colour's before its black level came off.
                val l = 0.2126 * (c[0] + b[0]) + 0.7152 * (c[1] + b[1]) + 0.0722 * (c[2] + b[2])
                val t = (l / 0.5).coerceIn(0.0, 1.0).let { it * it * (3 - 2 * it) }
                for (q in 0..2) {
                    val tint = shadow[q] + (high[q] - shadow[q]) * t
                    // Graded, it is (c + b) * tint * exposure - black: b was worked out for the shadow tint, the rest is here.
                    val x = if (c[q] <= 0.0) 0.0 else maxOf(c[q] * tint * exposure + (if (shadow[q] > 0f) black * (tint / shadow[q] - 1.0) else 0.0), 0.0) / (1.0 - black)
                    out[o++] = Math.round(panel(x) * 255).toInt().toByte()
                }
                out[o++] = -1
            }
            return out
        }

        /** The shader's `u_look_at` for a table of [n] entries over colours up to [max]. */
        fun lookAt(max: Float, n: Int = LUT_N): FloatArray = floatArrayOf(1f / max, (n - 1f) / n, 0.5f / n)

        /**
         * What the shader gives for the linear colour [c] with the table [lut] ([lookLut] for the
         * same grade): the saturation and black level worked out, the table read with linear
         * filtering. 0..1, before the dither. For the tests that hold it to [lookColour].
         */
        fun lookFast(c: DoubleArray, lut: ByteArray, shadow: FloatArray, sat: Float, exposure: Float, black: Float, max: Float, n: Int = LUT_N): DoubleArray {
            val l = 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2]
            val b = lookBlack(shadow, exposure, black)
            val x = DoubleArray(3) { kotlin.math.sqrt(maxOf(l + (c[it] - l) * sat - b[it], 0.0) / max).coerceIn(0.0, 1.0) * (n - 1) }
            val i0 = IntArray(3) { minOf(x[it].toInt(), n - 2) }
            val f = DoubleArray(3) { x[it] - i0[it] }
            val out = DoubleArray(3)
            for (dz in 0..1) for (dy in 0..1) for (dx in 0..1) {
                val w = (if (dx == 1) f[0] else 1 - f[0]) * (if (dy == 1) f[1] else 1 - f[1]) * (if (dz == 1) f[2] else 1 - f[2])
                val o = (((i0[2] + dz) * n + i0[1] + dy) * n + i0[0] + dx) * 4
                for (q in 0..2) out[q] += w * (lut[o + q].toInt() and 0xFF) / 255.0
            }
            return out
        }

        /** GLSL ES allows ASCII only (even in comments on some drivers): the rest becomes spaces. */
        fun ascii(s: String) = buildString(s.length) { for (c in s) append(if (c == '\n' || c == '\t' || c.code in 32..126) c else ' ') }

        private val LOG_LINE = Regex("""(?:ERROR|WARNING):\s*(\d+):(\d+):\s*(.*)""")

        /**
         * Compiler log -> findings on the pack's lines. Source string 1 = the pack's file (line
         * numbers are its own); anything else is the engine's text (reported as such).
         */
        fun issues(log: String, packFile: String?): List<MoodIssue> = log.lineSequence().mapNotNull { l ->
            val mm = LOG_LINE.find(l) ?: return@mapNotNull if (l.isBlank()) null else MoodIssue.error(packFile ?: "engine", l.trim())
            val src = mm.groupValues[1].toInt()
            val line = mm.groupValues[2].toInt()
            val msg = mm.groupValues[3].trim()
            val warn = l.contains("WARNING")
            val file = if (src == 1 && packFile != null) packFile else "engine"
            val at = if (src == 1) line else null
            if (warn) MoodIssue.warn(file, msg, at) else MoodIssue.error(file, msg, at)
        }.toList()
    }
}
