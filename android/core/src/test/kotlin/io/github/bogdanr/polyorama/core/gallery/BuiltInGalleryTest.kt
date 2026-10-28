package io.github.bogdanr.polyorama.core.gallery

import io.github.bogdanr.polyorama.core.mood.MoodIssue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Art gallery plan: the collections shipped in the APK parse cleanly and sit on a1..a20. */
class BuiltInGalleryTest {
    private val dir = File("../agent/src/main/assets/gallery")

    @Test
    fun everyBuiltInCollectionParsesWithoutWarnings() {
        val files = dir.listFiles().orEmpty().filter { it.name.endsWith(".polygallery.json") }.sortedBy { it.name }
        assertTrue(files.size in 1..ArtShelf.BUILT_IN, "built-in collections in ${dir.absolutePath}: ${files.size}")
        val ids = mutableSetOf<String>()
        for ((i, f) in files.withIndex()) {
            assertTrue(f.name.startsWith("%02d-".format(i + 1)), "${f.name}: numbered for slot a${i + 1}")
            val (p, issues) = ArtPack.parse(f.readText())
            assertTrue(p != null, "${f.name}: ${issues.joinToString()}")
            assertTrue(issues.none { it.level == MoodIssue.Level.WARN }, "${f.name}: ${issues.joinToString()}")
            assertTrue(f.name.endsWith("-${p.id}.polygallery.json"), "${f.name}: id ${p.id} in the file name")
            assertTrue(ids.add(p.id))
            assertTrue(p.items.size >= 5, "${f.name}: ${p.items.size} works") // a focused series can be small
            assertTrue(p.name["en"] != null && p.name["ro"] != null, "${f.name}: EN and RO names")
            // Curatorial rule (museum v2): paintings hang in their frame, never in a passepartout.
            for (it in p.items) {
                if (it.look.medium == "painting") assertEquals(0.0, it.frame.matShown, "${f.name}: ${it.titleText("en")}: a painting in a passepartout")
                assertTrue(it.url.startsWith("https://"), "${f.name}: ${it.url}")
                assertTrue(it.titleText("en").isNotBlank() && it.credit.isNotBlank(), "${f.name}: ${it.url}")
            }
        }
    }
}
