package io.github.bogdanr.polyorama.core.mood

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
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

    @Test fun customLookCompiles() {
        val look = sprites + "\nvec4 look(vec2 q, Sprite s) { float d = length(q); return vec4(s.color.rgb, smoothstep(1.0, 0.3, d)); }"
        val s = sh.source(MoodShaders.Pass.SPRITE, m, look)
        assertTrue("POLY_HAS_LOOK" in s.text)
        assertEquals("", compile(s.text, false))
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
