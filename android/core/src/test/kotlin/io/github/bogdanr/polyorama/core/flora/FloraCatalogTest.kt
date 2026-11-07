package io.github.bogdanr.polyorama.core.flora

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** J13: the plant library comes from the bucket's `flora/catalog.json`, not from the APK. */
class FloraCatalogTest {

    private val sha = "a".repeat(64)
    private val index = """
        # id species tier w h aspect metres baseX baseY file licence
        palm_a palm far 400 800 0.5 6.0 0.5 0.99 palm_a.webp CC-BY
        palm_b palm far 400 800 0.5 6.0 0.5 0.99 palm_b.webp CC-BY
        fern_male_a fern_male mid 800 400 2.0 0.9 0.5 0.99 fern_male_a.webp CC-BY
    """.trimIndent()

    private fun catalog(packs: String) =
        """{"format":"polyorama.flora","version":1,"id":"abc123","index":${quote(index)},"packs":[$packs]}"""

    private fun quote(s: String) = "\"" + s.replace("\n", "\\n") + "\""

    private fun pack(id: String, vararg files: String) =
        """{"id":"$id","path":"packs/$id/v1/","version":"v1","files":[${files.joinToString(",") { """{"name":"$it","size":1000,"sha256":"$sha"}""" }}]}"""

    @Test fun parsesPacksAndTheIndex() {
        val c = FloraCatalog.parse(catalog(pack("palm", "palm_a.webp", "palm_b.webp") + "," + pack("fern_male", "fern_male_a.webp") + "," + pack("floor", "forest_floor.webp")))
        assertEquals("abc123", c.id)
        assertEquals(listOf("palm_a", "palm_b", "fern_male_a"), c.sprites.map { it.id })
        assertEquals(2000L, c.pack("palm")!!.bytes)
        assertEquals("packs/floor/v1/", c.pack(FloraCatalog.FLOOR)!!.path)
    }

    @Test fun aSpriteNoPackCarriesIsLeftOut() {
        val c = FloraCatalog.parse(catalog(pack("palm", "palm_a.webp")))
        assertEquals(listOf("palm_a"), c.sprites.map { it.id })
    }

    @Test fun badPacksAreDroppedNotTheCatalog() {
        val evil = """{"id":"palm","path":"../../x/","version":"v","files":[{"name":"palm_a.webp","size":1,"sha256":"$sha"}]}"""
        val badName = """{"id":"fern_male","path":"packs/f/v/","version":"v","files":[{"name":"x.sh","size":1,"sha256":"$sha"}]}"""
        val c = FloraCatalog.parse(catalog("$evil,$badName"))
        assertTrue(c.packs.isEmpty())
        assertTrue(c.sprites.isEmpty())
    }

    @Test fun aForeignOrNewerCatalogIsRefused() {
        assertFailsWith<IllegalArgumentException> { FloraCatalog.parse("""{"format":"polyorama.artefacts","version":1}""") }
        assertFailsWith<IllegalArgumentException> { FloraCatalog.parse("""{"format":"polyorama.flora","version":9}""") }
    }

    @Test fun eachEntryNeedsItsOwnPacksAndTheDayAlsoTheFloor() {
        val jungle = FloraMix.packs(0)
        assertEquals(setOf("alocasia", "banana", "schefflera", "palm", "canopy", "trunk", "fern_male"), jungle)
        val forest = FloraMix.packs(FloraMix.OPTIONS.indexOf("forest_day"))
        assertTrue(FloraCatalog.FLOOR in forest && "spruce" in forest && "palm" !in forest)
        assertTrue(FloraCatalog.FLOOR !in FloraMix.packs(FloraMix.OPTIONS.indexOf("ferns")))
    }

    @Test fun everyPackAnEntryNeedsIsInTheLibrary() {
        val species = FloraIndex.parse(File("../tools/flora/library/index.txt").readText()).map { it.species }.toSet() + FloraCatalog.FLOOR
        for (i in FloraMix.OPTIONS.indices) {
            val missing = FloraMix.packs(i) - species
            assertTrue(missing.isEmpty(), "${FloraMix.OPTIONS[i]} needs $missing, which the library lacks")
        }
    }
}
