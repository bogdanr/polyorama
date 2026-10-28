package io.github.bogdanr.polyorama.agent

import io.github.bogdanr.polyorama.core.flora.FloraIndex
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Plan flora-jungle-night v3, S1.2/S1.3: the sprite library stays inside its budget and every
 * sprite carries a licence. The whole `assets/flora/` tree may grow by at most 12 MB, every single
 * file must stay under the repository's 512 KB pre-commit limit so the plants can live in git,
 * and only CC0 / CC-BY / owner-generated sources are allowed.
 */
class FloraAssetsTest {

    private val dir = File("src/main/assets/flora")

    /** Licences the plan allows (owner-generated sprites are marked `OWNER`). */
    private val allowed = setOf("CC0", "CC-BY", "CC-BY-SA", "OWNER")

    @Test fun spriteLibraryFitsTheBudget() {
        assertTrue(dir.isDirectory, "missing ${dir.absolutePath}")
        val files = dir.walkTopDown().filter { it.isFile }.toList()
        assertTrue(files.isNotEmpty(), "no sprites in ${dir.absolutePath}")
        val total = files.sumOf { it.length() }
        assertTrue(total <= 12L * 1024 * 1024, "flora assets are ${total / 1024} KB, cap is 12 MB")
        for (f in files) {
            assertTrue(f.length() <= 512L * 1024, "${f.name} is ${f.length() / 1024} KB, cap is 512 KB")
        }
    }

    @Test fun everySpriteHasALicenceAndItsFileExists() {
        val index = File(dir, "index.txt")
        assertTrue(index.isFile, "missing ${index.absolutePath}")
        val sprites = FloraIndex.parse(index.readText())
        assertTrue(sprites.isNotEmpty(), "index.txt lists no sprites")
        for (s in sprites) {
            assertTrue(s.licence in allowed, "${s.id} has licence '${s.licence}'")
            assertTrue(File(dir, s.file).isFile, "${s.id}: missing ${s.file}")
        }
        // Every image on disk is described by the index (an orphan would ship unlicensed).
        val listed = sprites.map { it.file }.toSet()
        val images = dir.listFiles()!!.filter { it.extension == "webp" }.map { it.name }
        assertTrue(images.all { it in listed }, "unlisted sprites: ${images - listed}")
    }
}
