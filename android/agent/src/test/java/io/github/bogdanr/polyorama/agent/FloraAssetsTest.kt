package io.github.bogdanr.polyorama.agent

import io.github.bogdanr.polyorama.core.flora.FloraIndex
import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The Jungle's plant library (plan flora-jungle-night v3 S1.2/S1.3, flora-jungle v4 J13).
 *
 * The sprites are packs on the Polyorama bucket, not in the APK (`tools/flora/publish.py`); git
 * keeps their index and credits. Every sprite carries an allowed licence and is credited, the APK
 * carries no plant images, and on the dev host (the library on DATA) every listed image exists
 * and stays within the library's budget.
 */
class FloraAssetsTest {

    private val library = File("../tools/flora/library")
    private val images = File("/mnt/nvme0n1p6/hy300/flora/library")
    private val PANO = listOf("forest_pano.webp", "forest_sway.webp")

    /** Licences the plan allows (owner-generated sprites are marked `OWNER`). */
    private val allowed = setOf("CC0", "CC-BY", "CC-BY-SA", "OWNER")

    @Test fun everySpriteHasALicenceAndCredits() {
        val index = File(library, "index.txt")
        assertTrue(index.isFile, "missing ${index.absolutePath}")
        val sprites = FloraIndex.parse(index.readText())
        assertTrue(sprites.isNotEmpty(), "index.txt lists no sprites")
        for (s in sprites) assertTrue(s.licence in allowed, "${s.id} has licence '${s.licence}'")
        val credits = File(library, "CREDITS.md")
        assertTrue(credits.isFile && listOf("forest_floor.webp", "forest_pano.webp", "forest_sway.webp").all { credits.readText().contains(it) },
            "CREDITS.md must credit the plants and every surface texture")
    }

    @Test fun theApkCarriesNoPlantImages() {
        for (d in listOf("src/main/assets/flora", "src/main/assets/flora_ground")) {
            assertFalse(File(d).exists(), "$d is back in the APK; publish it with tools/flora/publish.py instead")
        }
    }

    @Test fun theLibraryOnTheDevHostIsCompleteAndInBudget() {
        if (!images.isDirectory) return // CI: the images live on the dev host's DATA disk
        val sprites = FloraIndex.parse(File(library, "index.txt").readText())
        for (s in sprites) assertTrue(File(images, s.file).isFile, "${s.id}: missing ${s.file} in $images")
        val surfaces = listOf("forest_floor.webp")
        for (f in surfaces + PANO) assertTrue(File(images, f).isFile, "missing $f in $images")
        val listed = sprites.map { it.file }.toSet() + surfaces
        val total = images.listFiles()!!.filter { it.name in listed }.sumOf { it.length() }
        assertTrue(total <= 12L * 1024 * 1024, "the plant library is ${total / 1024} KB, cap is 12 MB")
        // The Forest by day's panorama: each wall downloads it whole and decodes only its window.
        val pano = PANO.sumOf { File(images, it).length() }
        assertTrue(pano <= 16L * 1024 * 1024, "the forest panorama is ${pano / 1024} KB, cap is 16 MB")
    }
}
