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
