package io.github.bogdanr.polyorama.core.mood

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The engine's shared GLSL (agent assets `web/engine/`) assembled for every pass, then compiled
 * as GLSL ES 3.00 with glslangValidator when the host has it: a broken prelude or pass is caught
 * before it reaches a projector or the Studio.
 */
class MoodShadersTest {
    private val engine = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "agent/src/main/assets/web/engine") }.first { it.isDirectory }
    private val sh = MoodShaders(File(engine, "prelude.glsl").readText(), File(engine, "look.glsl").readText(), File(engine, "passes.glsl").readText())
    private val examples = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "agent/src/main/assets/web/studio/examples") }.firstOrNull { it.isDirectory }

    private val glslang: String? = listOf("/usr/bin/glslangValidator", "/usr/local/bin/glslangValidator").firstOrNull { File(it).canExecute() }

    /** Compile log, or "" when it compiles (or when the host has no compiler). */
    private fun compile(src: String, vertex: Boolean): String {
        val g = glslang ?: return ""
        val f = File.createTempFile("mood", if (vertex) ".vert" else ".frag")
        try {
            f.writeText(src)
            val p = ProcessBuilder(g, f.path).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor(30, TimeUnit.SECONDS)
            return if (p.exitValue() == 0) "" else out
        } finally { f.delete() }
    }

    private val m = MoodManifest.parse("""{"id": "t-one", "settings": [{"key": "speed", "options": ["slow", "fast"], "values": [0.5, 2]}]}""").first!!
    private val bg = "vec3 bg(vec2 uv, vec2 p, vec2 w, float t) { return pal(fract(w.x * 0.1 + t * s_speed)) * fbm(w * 3.0) * frame(uv, 0.05); }"
    private val sprites = """
        Sprite sprite(int i, float t) {
            Sprite s = sprite0();
            s.pos = vec2(mix(worldLeft(), worldRight(), fract(rnd(i) + t * 0.01 * s_speed)), rnd(i + 99) - 0.5);
            s.size = 0.02 + 0.03 * rnd(i + 7);
            s.color = vec4(pal(rnd(i + 3)), 1.0);
            return s;
        }
    """.trimIndent()

    @Test fun everyPassCompiles() {
        val list = listOf(
            sh.source(MoodShaders.Pass.VS_FULL) to true,
            sh.source(MoodShaders.Pass.BG, m, bg) to false,
            sh.source(MoodShaders.Pass.VS_SPRITE, m, sprites) to true,
            sh.source(MoodShaders.Pass.SPRITE, m, sprites) to false,
            sh.source(MoodShaders.Pass.SPRITE, m, sprites, atlas = true) to false,
            sh.source(MoodShaders.Pass.RAW, m, "void main() { vec2 w = toW(v_uv); o_frag = vec4(enc(prev(v_uv) * 0.9 + vec3(vnoise(w * 9.0 + u_time)) * 0.1), 1.0); }") to false,
            sh.source(MoodShaders.Pass.COPY) to false,
            sh.source(MoodShaders.Pass.BRIGHT) to false,
            sh.source(MoodShaders.Pass.BLUR) to false,
            sh.source(MoodShaders.Pass.FINAL) to false,
        )
        for ((s, v) in list) {
            val log = compile(s.text, v)
            assertEquals("", log, "pass failed:\n$log")
        }
    }

    /** look_grade's last steps as look.glsl writes them, on the CPU. */
    private fun grade(c: FloatArray, shadow: FloatArray, high: FloatArray, sat: Float, exposure: Float, black: Float): FloatArray {
        val l = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]
        val t = (l / 0.5f).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
        return FloatArray(3) { i ->
            val s = maxOf(l + (c[i] - l) * sat, 0f)
            val tint = shadow[i] + (high[i] - shadow[i]) * t
            maxOf(s * tint * exposure - black, 0f) / (1 - black)
        }
    }

    @Test fun underTheLooksCutEveryColourEndsBlack() {
        // Every grade the engine ships, every exposure it names, and some a pack could ask for.
        val grades = io.github.bogdanr.polyorama.core.mood.MiniJson.obj(File(engine, "grades.json").readText()).filterKeys { !it.startsWith("_") }
        assertTrue(grades.size >= 5)
        val rnd = java.util.Random(7)
        var checked = 0
        for ((name, v) in grades) {
            val g = v as Map<*, *>
            fun vec(k: String) = (g[k] as List<*>).map { (it as Double).toFloat() }.toFloatArray()
            val shadow = vec("shadow"); val high = vec("high")
            val sat = (g["sat"] as Double).toFloat(); val black = (g["black"] as Double).toFloat()
            for (exposure in floatArrayOf(0.3f, 0.6f, 0.85f, 1f, 1.2f, 2f)) {
                val cut = MoodShaders.lookCut(shadow, high, sat, exposure, black)
                assertTrue(cut > 0f && cut < black * 4, "$name: cut $cut")
                repeat(4000) {
                    // Any hue with its brightest channel at or under the cut: pure primaries too.
                    val m = cut * (if (it % 5 == 0) 1f else rnd.nextFloat())
                    val c = floatArrayOf(rnd.nextFloat(), rnd.nextFloat(), rnd.nextFloat())
                    if (it % 7 == 0) { c[rnd.nextInt(3)] = 0f; c[rnd.nextInt(3)] = 0f }
                    val top = maxOf(c[0], maxOf(c[1], c[2])).takeIf { x -> x > 0f } ?: 1f
                    for (i in 0..2) c[i] = c[i] / top * m
                    val out = grade(c, shadow, high, sat, exposure, black)
                    assertTrue(out.all { x -> x == 0f }, "$name exposure $exposure: ${c.toList()} under the cut $cut came out ${out.toList()}")
                    checked++
                }
                // And it is not uselessly low: a grey just above twice the cut is lit somewhere.
                val above = grade(FloatArray(3) { cut * 2.2f * maxOf(1f, 1f / minOf(shadow.min(), high.min())) }, shadow, high, sat, exposure, black)
                assertTrue(above.any { x -> x > 0f }, "$name exposure $exposure: the cut is far lower than it needs to be")
            }
        }
        assertTrue(checked > 100_000)
        // What can't be bounded skips only true black.
        assertEquals(0f, MoodShaders.lookCut(floatArrayOf(1f, 1f, 1f), floatArrayOf(1f, 1f, 1f), 1f, 0f, 0.005f))
        assertEquals(0f, MoodShaders.lookCut(floatArrayOf(1f, 1f, 1f), floatArrayOf(1f, 1f, 1f), 1f, 1f, 0f))
        assertEquals(0f, MoodShaders.lookCut(floatArrayOf(1f, 1f, 1f), floatArrayOf(1f, 1f, 1f), -1f, 1f, 0.005f))
        assertEquals(0.005f * 0.98f, MoodShaders.lookCut(floatArrayOf(1f, 1f, 1f), floatArrayOf(1f, 1f, 1f), 1f, 1f, 0.005f), 1e-7f)
    }

    /**
     * The shader works out the saturation and the black level and reads the rest of the look from
     * a table ([MoodShaders.lookLut]). Held here to the look's definition ([MoodShaders.lookColour])
     * for every grade the engine ships, the exposures it names and some a pack could ask for, with
     * and without bloom, on the colours the buffers can hold (8-bit sqrt(linear)), most of them dark.
     */
    @Test fun theLooksTableGivesTheLook() {
        val grades = io.github.bogdanr.polyorama.core.mood.MiniJson.obj(File(engine, "grades.json").readText()).filterKeys { !it.startsWith("_") }
        val rnd = java.util.Random(11)
        var n = 0; var sum = 0.0; var worstDark = 0.0; var worstBlack = 0.0; var worstShare = 0.0
        for ((name, v) in grades) {
            val g = v as Map<*, *>
            fun vec(k: String) = (g[k] as List<*>).map { (it as Double).toFloat() }.toFloatArray()
            val shadow = vec("shadow"); val high = vec("high")
            val sat = (g["sat"] as Double).toFloat(); val black = (g["black"] as Double).toFloat()
            for (exposure in floatArrayOf(0.3f, 0.6f, 0.85f, 1f, 1.2f, 2f)) for (bloom in floatArrayOf(0f, 0.5f)) {
                val max = MoodShaders.lookMax(sat, bloom)
                val lut = MoodShaders.lookLut(shadow, high, exposure, black, max)
                assertEquals(MoodShaders.LUT_N * MoodShaders.LUT_N * MoodShaders.LUT_N * 4, lut.size)
                assertTrue(lut[0].toInt() == 0 && lut[1].toInt() == 0 && lut[2].toInt() == 0, "$name: the table's first entry is black")
                repeat(3000) {
                    val e = when (it % 4) {
                        0, 1 -> IntArray(3) { rnd.nextInt(256) }
                        2 -> rnd.nextInt(80).let { b -> IntArray(3) { (b + rnd.nextInt(25) - 12).coerceIn(0, 255) } }
                        else -> IntArray(3) { rnd.nextInt(64) }
                    }
                    if (it % 9 == 0) e[rnd.nextInt(3)] = 0
                    val c = DoubleArray(3) { q -> (e[q] / 255.0).let { x -> x * x } * (1 + bloom) }
                    val exact = MoodShaders.lookColour(c, shadow, high, sat, exposure, black)
                    val fast = MoodShaders.lookFast(c, lut, shadow, sat, exposure, black, max)
                    val top = exact.max() * 255
                    val err = (0..2).maxOf { q -> kotlin.math.abs(fast[q] - exact[q]) } * 255
                    n++; sum += err
                    // Black is black: a colour the look ends black comes out under half a step, which the panel rounds to 0.
                    if (top == 0.0) worstBlack = maxOf(worstBlack, fast.max() * 255)
                    // In the dark, where moods live and steps show: the same value to a few steps.
                    if (top < 40) worstDark = maxOf(worstDark, err)
                    // Anywhere: never off by more than a small share of the pixel's own brightness.
                    worstShare = maxOf(worstShare, err / (top + 16))
                }
            }
        }
        val mean = sum / n
        println("look table: $n colours, mean error ${"%.2f".format(mean)}/255, worst in the dark ${"%.1f".format(worstDark)}/255, worst where it should be black ${"%.2f".format(worstBlack)}/255, worst share ${"%.3f".format(worstShare)}")
        assertTrue(n > 150_000)
        assertTrue(mean < 1.0, "mean error $mean/255")
        assertTrue(worstBlack < 0.5, "black came out $worstBlack/255")
        assertTrue(worstDark < 5.0, "dark colours are off by up to $worstDark/255")
        // (The most is the weak channel of a bright, saturated colour under a grade whose bright tint is far from its shadow tint.)
        assertTrue(worstShare < 0.2, "a colour is off by ${"%.0f".format(worstShare * 100)} % of its brightness")
        // What the shader is told: black per channel is the grade's over that channel's shadow tint and the exposure.
        assertEquals(0.006f / (1.25f * 0.85f), MoodShaders.lookBlack(floatArrayOf(0.75f, 0.88f, 1.25f), 0.85f, 0.006f)[2], 1e-7f)
        assertEquals(1.5f * 1.2f, MoodShaders.lookMax(1.2f, 0.5f), 1e-6f)
        assertEquals(1f, MoodShaders.lookMax(0.75f, 0f), 1e-6f)
        val at = MoodShaders.lookAt(2f, 32)
        assertEquals(0.5f, at[0], 1e-7f); assertEquals(31f / 32f, at[1], 1e-7f); assertEquals(0.5f / 32f, at[2], 1e-7f)
    }

    @Test fun customLookCompiles() {
        val look = sprites + "\nvec4 look(vec2 q, Sprite s) { float d = length(q); return vec4(s.color.rgb, smoothstep(1.0, 0.3, d)); }"
        val s = sh.source(MoodShaders.Pass.SPRITE, m, look)
        assertTrue("POLY_HAS_LOOK" in s.text)
        assertEquals("", compile(s.text, false))
    }

    /** A sprite that shows the background through it: `behind()` is there for a sprite's look(), and only there. */
    @Test fun aSpriteCanShowWhatIsBehindIt() {
        val drop = sprites + "\nvec4 look(vec2 q, Sprite s) { float d = length(q); return vec4(behind(-q * s.size * 1.6) * 1.3, 1.0 - smoothstep(0.9, 1.0, d)); }"
        assertTrue(MoodLint.BEHIND.containsMatchIn(drop))
        assertFalse(MoodLint.BEHIND.containsMatchIn(sprites))
        assertEquals("", compile(sh.source(MoodShaders.Pass.SPRITE, m, drop).text, false))
        assertEquals("", compile(sh.source(MoodShaders.Pass.VS_SPRITE, m, drop).text, true), "the vertex half has the pack's look() too, and still compiles")
        val files = { sp: String, bg: Boolean -> buildMap<String, ByteArray> {
            put("mood.json", """{"id": "t-drop", "engine": 1, "sprites": {"count": 8, "blend": "alpha"}}""".toByteArray())
            put("sprites.glsl", sp.toByteArray())
            if (bg) put("bg.glsl", "vec3 bg(vec2 uv, vec2 p, vec2 w, float t) { return vec3(0.1); }".toByteArray())
        } }
        // Nothing behind it: said before the projector is asked.
        assertTrue(MoodLint.check(MoodPack(files(drop, false))).any { it.level == MoodIssue.Level.ERROR && "behind()" in it.message })
        assertTrue(MoodLint.check(MoodPack(files(drop, true))).none { it.level == MoodIssue.Level.ERROR })
        assertTrue(MoodLint.check(MoodPack(files(sprites, false))).none { "behind()" in it.message })
    }

    @Test fun errorsNameThePackLine() {
        val bad = "vec3 bg(vec2 uv, vec2 p, vec2 w, float t) {\n  return vec3(oops);\n}"
        val s = sh.source(MoodShaders.Pass.BG, m, bad)
        val log = compile(s.text, false)
        if (glslang == null) return
        val issues = MoodShaders.issues(log, s.packFile)
        assertTrue(issues.any { it.file == "bg.glsl" && it.line == 2 && it.level == MoodIssue.Level.ERROR }, issues.toString() + "\n" + log)
    }

    @Test fun mesaAndMaliLogsParse() {
        val i = MoodShaders.issues("ERROR: 1:12: 'foo' : undeclared identifier\nERROR: 2:40: engine thing\nWARNING: 1:3: unused", "bg.glsl")
        assertEquals(listOf("bg.glsl" to 12, "engine" to null, "bg.glsl" to 3), i.map { it.file to it.line })
        assertEquals(MoodIssue.Level.WARN, i[2].level)
    }

    /** Every example mood the Studio ships: valid pack, and every shader compiles. */
    @Test fun examplesCompile() {
        val dir = examples ?: return
        val packs = dir.listFiles().orEmpty().filter { it.isDirectory }
        for (d in packs) {
            val p = MoodPack.ofTexts(d.listFiles().orEmpty().filter { it.isFile && it.extension in setOf("json", "glsl") }.associate { it.name to it.readText() })
            assertTrue(p.ok, "${d.name}: ${p.issues}")
            val mf = p.manifest!!
            val atlas = mf.sprites?.atlas != null
            p.raw?.let { assertEquals("", compile(sh.source(MoodShaders.Pass.RAW, mf, it).text, false), d.name) }
            if (p.raw == null) p.bg?.let { assertEquals("", compile(sh.source(MoodShaders.Pass.BG, mf, it).text, false), "${d.name} bg") }
            p.sprites?.let {
                assertEquals("", compile(sh.source(MoodShaders.Pass.VS_SPRITE, mf, it, atlas).text, true), "${d.name} vs")
                assertEquals("", compile(sh.source(MoodShaders.Pass.SPRITE, mf, it, atlas).text, false), "${d.name} fs")
            }
        }
    }

    /** The Studio's index.json / files.json must list exactly the example folders and their files. */
    @Test fun exampleListingsMatchFolders() {
        val dir = examples ?: return
        val folders = dir.listFiles().orEmpty().filter { it.isDirectory }.associate { d ->
            d.name to d.listFiles().orEmpty().filter { it.isFile }.map { it.name }.sorted()
        }
        val index = MiniJson.parse(File(dir, "index.json").readText()) as List<*>
        assertEquals(folders.keys.sorted(), index.map { it as String }.sorted(), "index.json")
        val listed = MiniJson.parse(File(dir, "files.json").readText()) as Map<*, *>
        assertEquals(folders, listed.entries.associate { (k, v) -> k as String to (v as List<*>).map { it as String }.sorted() }, "files.json")
    }
}
