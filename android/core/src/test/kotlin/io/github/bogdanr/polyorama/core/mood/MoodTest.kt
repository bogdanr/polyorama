package io.github.bogdanr.polyorama.core.mood

import io.github.bogdanr.polyorama.core.actions.Actions
import io.github.bogdanr.polyorama.core.catalog.Catalog
import io.github.bogdanr.polyorama.core.catalog.Mood
import io.github.bogdanr.polyorama.core.scene.Scenes
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MoodTest {
    private val manifest = """
        {
          "id": "underwater", "engine": 1, "version": "3",
          "name": {"en": "Underwater", "ro": "Sub apă"},
          "row": "calm", "fps": 20,
          "settings": [
            {"key": "fish", "label": {"en": "Fish"}, "options": ["few", "many"], "values": [12, 48], "default": "many"},
            {"key": "depth", "options": [1, 2, 3], "default": 0}
          ],
          "look": {"grade": "abyss", "bloom": 0.4, "exposure": "dim"},
          "sprites": {"count": 48, "blend": "add"},
          "credits": [{"what": "fish", "author": "me", "licence": "CC0"}]
        }
    """.trimIndent()

    private val bg = "vec3 bg(vec2 uv, vec2 p, vec2 w, float t) { return vec3(0.0, 0.05, 0.1) * uv.y; }"
    private val sprites = """
        Sprite sprite(int i, float t) { Sprite s; s.pos = vec2(0.0); s.size = 0.05; s.color = vec4(1.0); s.rot = 0.0; s.frame = 0.0; return s; }
    """.trimIndent()

    @AfterTest fun clear() = MoodRegistry.set(emptyList(), emptySet())

    @Test fun jsonRoundTripAndErrors() {
        val o = MiniJson.obj("""{"a": [1, 2.5, "x\n\u0041"], "b": {"c": null, "d": true}}""")
        assertEquals(listOf(1.0, 2.5, "x\nA"), o["a"])
        assertEquals("""{"a":[1,2.5,"x\nA"],"b":{"c":null,"d":true}}""", MiniJson.write(o))
        val e = assertFailsWith<MiniJson.Error> { MiniJson.parse("{\n  \"a\": 1,\n}") }
        assertTrue(e.message!!.startsWith("line 3"), e.message)
        assertFailsWith<MiniJson.Error> { MiniJson.parse("[1 2]") }
    }

    @Test fun manifestParses() {
        val (m, issues) = MoodManifest.parse(manifest)
        assertNotNull(m, issues.toString())
        assertTrue(issues.isEmpty(), issues.toString())
        assertEquals("Sub apă", m.title("ro"))
        assertEquals("Underwater", m.title("de"))
        assertEquals(1, m.settings[0].default)
        assertEquals(listOf("s_fish" to 48f, "s_depth" to 1f), m.uniforms(emptyList()))
        assertEquals(listOf("s_fish" to 12f, "s_depth" to 3f), m.uniforms(listOf(0, 2)))
        assertEquals("abyss", m.look.grade)
        assertEquals(0.6, m.look.exposure)
        val d = m.sceneDef()
        assertEquals("underwater", d.id)
        assertTrue(d.settings[1].numeric)
    }

    @Test fun onlyRealProblemsBlock() {
        // Unknown grade, odd fps: warnings, the mood still installs.
        val (m, w) = MoodManifest.parse("""{"id": "x-1", "fps": 90, "look": {"grade": "pink"}}""")
        assertNotNull(m)
        assertEquals(60, m.fps) // 5..60 since plan studio-inputs v1, P3 (the bench decides what the wall keeps)
        assertEquals(60, MoodManifest.parse("""{"id": "x-1", "fps": 60}""").first!!.fps)
        assertEquals(5, MoodManifest.parse("""{"id": "x-1", "fps": 1}""").first!!.fps)
        assertEquals("neutral", m.look.grade)
        assertTrue(w.all { it.level == MoodIssue.Level.WARN } && w.size >= 2, w.toString())
        // A bad id or a default that isn't an option: errors.
        assertNull(MoodManifest.parse("""{"id": "Bad Id"}""").first)
        assertNull(MoodManifest.parse("""{"id": "ok", "settings": [{"key": "a", "options": ["x", "y"], "default": "z"}]}""").first)
        assertNull(MoodManifest.parse("""{"id": "ok", "engine": 99}""").first)
    }

    @Test fun packLintIsAdvice() {
        val p = MoodPack.ofTexts(mapOf("mood.json" to manifest, "bg.glsl" to bg, "sprites.glsl" to sprites))
        assertTrue(p.ok, p.issues.toString())
        // A long loop and a while: advice, not a refusal.
        val heavy = "vec3 bg(vec2 uv, vec2 p, vec2 w, float t) { vec3 c = vec3(0.0); for (int i = 0; i < 500; i++) c += 0.001; int k = 0; while (k < 3) k++; return c; }"
        val q = MoodPack.ofTexts(mapOf("mood.json" to manifest, "bg.glsl" to heavy, "sprites.glsl" to sprites))
        assertTrue(q.ok, q.issues.toString())
        assertTrue(q.issues.count { it.level == MoodIssue.Level.WARN } >= 2, q.issues.toString())
        // No visual, or no entry point: blocks.
        assertTrue(!MoodPack.ofTexts(mapOf("mood.json" to manifest)).ok)
        assertTrue(!MoodPack.ofTexts(mapOf("mood.json" to manifest, "bg.glsl" to "vec3 other() { return vec3(0.0); }")).ok)
        // Declaring an engine uniform again won't compile: blocks, with a reason.
        val dup = MoodPack.ofTexts(mapOf("mood.json" to manifest, "bg.glsl" to "uniform float u_time;\n$bg", "sprites.glsl" to sprites))
        assertTrue(!dup.ok && dup.issues.any { "u_time" in it.message })
        // raw.glsl: a whole shader, no contract beyond main().
        val raw = MoodPack.ofTexts(mapOf("mood.json" to """{"id": "rawone"}""", "raw.glsl" to "void main() { o_frag = vec4(1.0); }"))
        assertTrue(raw.ok, raw.issues.toString())
    }

    @Test fun zipRoundTripKeepsHash() {
        val p = MoodPack.ofTexts(mapOf("mood.json" to manifest, "bg.glsl" to bg, "sprites.glsl" to sprites))
        val q = MoodPack.unzip(p.zip())
        assertEquals(p.sha, q.sha)
        assertEquals(p.files.keys, q.files.keys)
        assertFailsWith<IllegalArgumentException> { MoodPack.ofTexts(mapOf("../evil.glsl" to "")) }
        assertFailsWith<IllegalArgumentException> { MoodPack.ofTexts(mapOf("run.sh" to "")) }
    }

    @Test fun installedMoodsAppearEverywhere() {
        val before = Actions.revision
        val m = MoodManifest.parse(manifest).first!!
        val bad = MoodManifest.parse(manifest.replace("\"underwater\"", "\"ghosts\"")).first!!
        MoodRegistry.set(listOf(MoodRegistry.Entry(m, "abc"), MoodRegistry.Entry(bad, "def")), Catalog.reserved)
        assertNotNull(Scenes.byId("underwater"))
        assertEquals(Scenes.GHOSTS, Scenes.byId("ghosts"), "a pack can't replace a built-in scene")
        assertTrue(Scenes.all.any { it.id == "underwater" })
        assertNotNull(Actions.byId("scene.underwater"))
        assertTrue(before != Actions.revision, "HA must see the new catalogue")
        assertEquals(Mood.CALM, Catalog.face("underwater")?.mood)
        assertTrue("underwater" in Catalog.rows(false, emptyList())[Mood.CALM.ordinal])
        MoodRegistry.set(emptyList(), Catalog.reserved)
        assertNull(Scenes.byId("underwater"))
        assertEquals(before, Actions.revision)
        // A mood's id may have a "-" (every example has one): the catalogue of actions takes it. It did not:
        // the first one installed on the owner's home made GET /api/actions fail on every wall (2026-12-05).
        val dashed = MoodManifest.parse(manifest.replace("\"underwater\"", "\"firefly-meadow\"")).first!!
        MoodRegistry.set(listOf(MoodRegistry.Entry(dashed, "abc")), Catalog.reserved)
        try {
            assertNotNull(Actions.byId("scene.firefly-meadow"))
            assertTrue(Actions.all.any { it.id == "scene.firefly-meadow" }, "the whole catalogue builds")
            for (id in listOf("ab", "a-b", "night-sky-2", "x".repeat(32))) assertNotNull(Actions.sceneAction(dashed.sceneDef().copy(id = id)), id)
        } finally { MoodRegistry.set(emptyList(), Catalog.reserved) }
    }

    @Test fun syncPlan() {
        val wanted = mapOf("a" to "s1 u1", "b" to "s2 u2", "c" to "broken")
        val local = mapOf("a" to "s1", "b" to "old", "d" to "s4", "e" to "s5")
        // A pack that could not be fetched is asked for again, three times, further and further apart.
        assertEquals(listOf(30L, 120L, 600L, null, null), (1..5).map { MoodSync.retryInS(it) })
        assertEquals(null, MoodSync.retryInS(0))
        val p = MoodSync.plan(wanted, deleted = setOf("d"), local = local)
        assertEquals(listOf("b"), p.fetch.map { it.id })
        assertEquals("u2", p.fetch[0].source)
        assertEquals(listOf("d"), p.delete)
        assertEquals(listOf("e"), MoodSync.unannounced(wanted, setOf("d"), local))
    }
}
