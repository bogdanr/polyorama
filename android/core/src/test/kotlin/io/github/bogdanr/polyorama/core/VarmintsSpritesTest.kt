package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.scene.varmints.Varmints
import io.github.bogdanr.polyorama.core.scene.varmints.VarmintsSprites
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * City Varmints v2, V1.1/V1.2: the sprite index parses, the shipped library fits the APK budget,
 * every sprite names a licence, and the gait frame picker stays inside the strip.
 */
class VarmintsSpritesTest {

    /** The agent's assets, read from this module's working directory (android/core). */
    private val assets = File("../agent/src/main/assets/varmints")

    private fun indexText(): String {
        val f = File(assets, "index.txt")
        assertTrue(f.isFile, "missing ${f.path}")
        return f.readText()
    }

    @Test
    fun parsesTheShippedIndex() {
        val bad = ArrayList<String>()
        val sprites = VarmintsSprites.parse(indexText()) { line, text -> bad += "$line: $text" }
        assertTrue(bad.isEmpty(), "unreadable lines: $bad")
        assertTrue(sprites.isNotEmpty(), "the index has no sprites")
        for (s in sprites) {
            assertTrue(s.id.isNotBlank() && s.species.isNotBlank(), "id/species blank: $s")
            assertTrue(s.w > 0 && s.h > 0, "bad pixel size: $s")
            assertTrue(s.widthM > 0 && s.heightM > 0, "bad real size: $s")
            assertTrue(s.anchorX in 0.0..1.0 && s.anchorY in 0.0..1.0, "anchor out of range: $s")
            assertTrue(s.frames >= 1, "frames < 1: $s")
            assertTrue(s.licence.isNotBlank(), "no licence: $s")
            assertTrue(File(assets, s.file).isFile, "missing sprite file ${s.file}")
        }
        assertNotNull(VarmintsSprites.forSpecies(sprites, "rat"), "no rat sprite")
    }

    @Test
    fun shippedLibraryFitsTheBudget() {
        val sprites = VarmintsSprites.parse(indexText())
        val err = VarmintsSprites.budgetError(sprites) { File(assets, it).length() }
        assertNull(err, "budget: $err")
    }

    @Test
    fun rejectsMalformedLinesAndReadsTheOptionalColumns() {
        val bad = ArrayList<Int>()
        val text = """
            # id species view w h aspect width_m height_m ax ay file licence [frames cycle]
            rat_a rat side 768 185 4.15 0.148 0.034 0.5 0.98 rat_a.webp CC0
            broken line
            moth_a moth side 512 256 2.0 0.06 0.03 0.5 0.9 moth_a.webp CC0 8 0.6
        """.trimIndent()
        val sprites = VarmintsSprites.parse(text) { line, _ -> bad += line }
        assertEquals(listOf(3), bad)
        assertEquals(2, sprites.size)
        assertEquals(1, sprites[0].frames)
        assertEquals(8, sprites[1].frames)
        assertEquals(0.6, sprites[1].cycle, 1e-9)
    }

    @Test
    fun framePickerStaysInsideTheStrip() {
        val s = VarmintsSprites.parse("m moth side 8 8 1 1 1 0.5 0.5 m.webp CC0 8 1.0").single()
        assertEquals(0, s.frameAt(0.0))
        assertEquals(4, s.frameAt(0.5))
        assertEquals(0, s.frameAt(1.0))
        assertEquals(7, s.frameAt(0.99))
        // Negative distance (a creature mirrored by the schedule) still yields a valid frame.
        assertTrue(s.frameAt(-0.3) in 0 until 8)
    }

    /**
     * CC-BY needs a visible credit: every sprite that is not CC0 names a real author (not the
     * model's file name, which is what the harness falls back to) and is listed in CREDITS.md.
     */
    @Test
    fun attributionSpritesAreCredited() {
        val json = File(assets, "LICENCES.json").readText()
        val credits = File(assets, "CREDITS.md").let { assertTrue(it.isFile, "missing ${it.path}"); it.readText() }
        for (s in VarmintsSprites.parse(indexText())) {
            if (s.licence == "CC0") continue
            val block = Regex("\"${Regex.escape(s.id)}\"\\s*:\\s*\\{([^}]*)}").find(json)!!.groupValues[1]
            val author = Regex("\"author\"\\s*:\\s*\"([^\"]*)\"").find(block)?.groupValues?.get(1).orEmpty()
            assertTrue(author.isNotBlank() && !Regex("\\.(glb|gltf|blend|fbx)$").containsMatchIn(author),
                "${s.id} (${s.licence}): author '$author' is not a person; pass --author")
            assertTrue(credits.contains("`${s.id}`") && credits.contains(author),
                "${s.id} (${s.licence}) is not credited in CREDITS.md")
        }
    }

    @Test
    fun budgetFlagsAnOversizeFile() {
        val s = VarmintsSprites.parse("a rat side 1 1 1 1 1 0 0 a.webp CC0").single()
        assertNotNull(VarmintsSprites.budgetError(listOf(s)) { VarmintsSprites.MAX_FILE_BYTES + 1 })
        assertNull(VarmintsSprites.budgetError(listOf(s)) { 1024 })
    }

    /**
     * Every shipped sprite must be traceable: an entry in `LICENCES.json` naming the source and a
     * licence, and the index line must agree with it. Nothing enters the APK without provenance.
     */
    @Test
    fun everySpriteHasALicenceManifestEntry() {
        val manifest = File(assets, "LICENCES.json")
        assertTrue(manifest.isFile, "missing ${manifest.path}")
        val json = manifest.readText()
        val sprites = VarmintsSprites.parse(indexText())
        val problems = ArrayList<String>()
        for (s in sprites) {
            val block = Regex("\"${Regex.escape(s.id)}\"\\s*:\\s*\\{([^}]*)}").find(json)?.groupValues?.get(1)
            if (block == null) { problems += "${s.id}: no LICENCES.json entry"; continue }
            val licence = Regex("\"licence\"\\s*:\\s*\"([^\"]+)\"").find(block)?.groupValues?.get(1)
            val source = Regex("\"source\"\\s*:\\s*\"([^\"]+)\"").find(block)?.groupValues?.get(1)
            if (licence.isNullOrBlank()) problems += "${s.id}: manifest has no licence"
            else if (licence != s.licence) problems += "${s.id}: index says ${s.licence}, manifest says $licence"
            if (source.isNullOrBlank()) problems += "${s.id}: manifest has no source"
        }
        assertTrue(problems.isEmpty(), "licence manifest: $problems")
    }

    @Test
    fun onlySpeciesWithArtAreDrawn() {
        val sprites = VarmintsSprites.parse(indexText())
        val allowed = Varmints.allowed(Varmints.creepCap("nightmare"), spiders = true)
        val drawn = VarmintsSprites.withArt(allowed, sprites)
        assertTrue(drawn.isNotEmpty(), "no allowed species has art")
        assertTrue(drawn.all { s -> sprites.any { it.species == s.id } }, "a species without art survived")
        assertEquals(sprites.map { it.species }.toSet(), drawn.map { it.id }.toSet())
        // Nothing to show: an empty library draws nothing rather than an invisible slot.
        assertTrue(VarmintsSprites.withArt(allowed, emptyList()).isEmpty())
    }
}
