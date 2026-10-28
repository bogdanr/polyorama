package io.github.bogdanr.polyorama.core.light

/**
 * The contract of an animated light shape (plan light-shapes v2, S1). A shape is a fragment of
 * GLSL ES 3.00 that defines exactly one entry point:
 *
 * ```
 * vec3 shape(vec2 uv, vec2 p, vec2 w, float t)
 * ```
 *
 *  - `uv`: this wall, 0..1, origin bottom-left. `p`: centred on this wall, aspect-corrected
 *    (`y` in -0.5..0.5). `w`: the same across *all* walls of the cluster (0 = the middle of the
 *    whole picture), so a shape can flow from one wall onto the next. `t`: shared show time in
 *    seconds (every wall the same; wraps every few hours).
 *  - Returns the light per channel, 0..1 (clamped): the lamp's colour and brightness multiply it.
 *    A monochrome shape returns `vec3(m)`; a tinted one (fire) stays tinted *in* the lamp colour.
 *  - The renderer supplies the read-only `u_res` (offscreen size, px), `u_time` (= `t`),
 *    `u_wall` (x: this wall's index, y: number of walls), `PI`, `TAU` and the helpers
 *    `hash1`, `hash2`, `vnoise`, `fbm` (0..1, 4 octaves), `rot`, `sat`, `frame` (soft border).
 *    `vnoise`/`fbm` read a noise texture (one fetch per octave) and `rnd4(cell)` gives four random
 *    0..1 values for an integer cell in one fetch: on the G31 those are far cheaper than ALU
 *    hashes, `sin`/`exp` and long loops (measured on p3: a 5-fbm ALU shape cost ~35 ms a frame).
 *
 * The dialect is small on purpose, because shapes may be written by language models and run on
 * a Mali-G31 (a heavy or looping shader stalls the whole wall): no preprocessor, no uniforms or
 * textures of its own, no `while`/`do`, every `for` a counted int loop with a literal bound.
 */
object ShapeLint {
    const val MAX_BYTES = 8 * 1024
    const val MAX_LOOP = 64
    const val MAX_LOOPS = 8
    /** Iterations of all loops nested together (the fragment's worst case). */
    const val MAX_NESTED = 256

    private val FORBIDDEN = listOf(
        "while", "do", "uniform", "sampler2D", "sampler3D", "samplerCube", "texture", "texelFetch",
        "discard", "main", "layout", "precision", "gl_FragColor", "gl_FragData", "gl_FragDepth", "goto",
        "v_uv", "o_frag",
    )
    private val FOR = Regex("""\bfor\s*\(""")
    private val COUNTED = Regex(
        """^\s*for\s*\(\s*int\s+(\w+)\s*=\s*(-?\d+)\s*;\s*(\w+)\s*(<|<=)\s*(\d+)\s*;\s*(?:(\w+)\s*\+\+|\+\+\s*(\w+)|(\w+)\s*\+=\s*1)\s*\)"""
    )
    private val ENTRY = Regex("""\bvec3\s+shape\s*\(\s*vec2\s+\w+\s*,\s*vec2\s+\w+\s*,\s*vec2\s+\w+\s*,\s*float\s+\w+\s*\)""")

    /** Comments removed, line breaks kept (so error lines still match the source). */
    fun stripComments(src: String): String {
        val out = StringBuilder(src.length)
        var i = 0
        while (i < src.length) {
            val c = src[i]
            if (c == '/' && i + 1 < src.length && src[i + 1] == '/') {
                while (i < src.length && src[i] != '\n') i++
            } else if (c == '/' && i + 1 < src.length && src[i + 1] == '*') {
                i += 2
                while (i < src.length && !(src[i] == '*' && i + 1 < src.length && src[i + 1] == '/')) {
                    if (src[i] == '\n') out.append('\n')
                    i++
                }
                i += 2
            } else {
                out.append(c); i++
            }
        }
        return out.toString()
    }

    /** Problems with [src], empty when it follows the contract. */
    fun check(src: String): List<String> {
        val bad = mutableListOf<String>()
        val bytes = src.toByteArray(Charsets.UTF_8).size
        if (bytes > MAX_BYTES) bad += "larger than $MAX_BYTES bytes ($bytes)"
        if (src.any { it.code > 126 || (it.code < 32 && it != '\n' && it != '\r' && it != '\t') }) bad += "non-ASCII characters"
        val code = stripComments(src)
        if ('#' in code) bad += "no preprocessor directives (#)"
        for (w in FORBIDDEN) if (Regex("""\b$w\b""").containsMatchIn(code)) bad += "'$w' is not allowed"
        val entries = ENTRY.findAll(code).count()
        if (entries != 1) bad += "define exactly one 'vec3 shape(vec2 uv, vec2 p, vec2 w, float t)' (found $entries)"
        bad += loops(code)
        var depth = 0
        for (ch in code) {
            if (ch == '{') depth++ else if (ch == '}') depth--
            if (depth < 0) break
        }
        if (depth != 0) bad += "unbalanced braces"
        return bad
    }

    /** Every `for` counted, bounded, and the nesting product within [MAX_NESTED]. Also used as advice for moods. */
    fun loops(code: String): List<String> {
        val bad = mutableListOf<String>()
        val found = FOR.findAll(code).toList()
        if (found.size > MAX_LOOPS) bad += "more than $MAX_LOOPS loops (${found.size})"
        // Brace depth at each loop and its iteration count, to bound nested loops.
        val open = mutableListOf<Pair<Int, Int>>() // (brace depth of the loop body, iterations)
        var worst = 1
        var depth = 0
        var i = 0
        val starts = found.map { it.range.first }.toSet()
        while (i < code.length) {
            if (i in starts) {
                val m = COUNTED.find(code.substring(i))
                if (m == null || m.range.first != 0) {
                    bad += "line ${line(code, i)}: only 'for (int i = A; i < N; i++)' loops"
                } else {
                    val v = m.groupValues[1]
                    val incr = m.groupValues[6].ifEmpty { m.groupValues[7] }.ifEmpty { m.groupValues[8] }
                    val from = m.groupValues[2].toInt()
                    val to = m.groupValues[5].toInt() + if (m.groupValues[4] == "<=") 1 else 0
                    val n = to - from
                    if (m.groupValues[3] != v || incr != v) bad += "line ${line(code, i)}: loop must count its own variable"
                    else if (n > MAX_LOOP) bad += "line ${line(code, i)}: loop of $n iterations (max $MAX_LOOP)"
                    while (open.isNotEmpty() && open.last().first > depth) open.removeAt(open.size - 1)
                    open += (depth + 1) to maxOf(n, 1)
                    worst = maxOf(worst, open.fold(1) { a, b -> a * b.second })
                }
            }
            when (code[i]) {
                '{' -> depth++
                '}' -> { depth--; while (open.isNotEmpty() && open.last().first > depth) open.removeAt(open.size - 1) }
            }
            i++
        }
        if (worst > MAX_NESTED) bad += "nested loops run $worst iterations (max $MAX_NESTED)"
        return bad
    }

    private fun line(code: String, at: Int) = code.substring(0, at).count { it == '\n' } + 1
}
