package io.github.bogdanr.polyorama.core.paint

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ArtBlurbTest {
    private val metas = (0 until 200).map { i ->
        ArtBlurb.Meta(
            name = "paint-20261103-%06d.png".format(i * 37), year = 2026,
            colors = listOf(i % 8, (i / 8) % 8).distinct().take(1 + i % 2),
            brushes = setOf("neon", "splash", "mirror", "music", "eraser").filterIndexed { k, _ -> (i shr k) and 1 == 1 }.toSet(),
            strokes = 1 + i % 60, minutes = (i % 30) * 0.7, painters = 1 + i % 3, hour = i % 24,
        )
    }

    @Test fun everyPaintingGetsATitleAndADescriptionInBothLanguages() {
        for (m in metas) {
            val l = ArtBlurb.label(m)
            for (lang in listOf("en", "ro")) {
                val t = l.title[lang]!!; val d = l.description[lang]!!
                assertTrue(t.isNotBlank() && t.length < 80, "$lang title '$t'")
                assertTrue(d.length in 40..300, "$lang description (${d.length}) '$d'")
                assertTrue(!d.contains("  ") && d.endsWith("."), "'$d'")
            }
        }
    }

    @Test fun theSamePaintingAlwaysGetsTheSameLabel() {
        for (m in metas.take(20)) assertEquals(ArtBlurb.label(m), ArtBlurb.label(m.copy()))
        // ...and the paintings don't all read alike.
        assertTrue(metas.map { ArtBlurb.label(it).description["en"] }.distinct().size > 20)
    }

    @Test fun countsReadRight() {
        val labels = (0 until 50).map { ArtBlurb.label(ArtBlurb.Meta("p$it", 2026, strokes = 1)) }
        assertTrue(labels.none { l -> "1 gestures" in l.description["en"]!! + l.title["en"] || "1 gesturi" in l.description["ro"]!! + l.title["ro"] })
        assertTrue(labels.any { "1 gesture" in it.description["en"]!! || "1 gesture" in it.title["en"]!! })
        // Saved before the making was recorded: no count at all.
        val old = (0 until 50).map { ArtBlurb.label(ArtBlurb.Meta("p$it", 2026, colors = listOf(6))) }
        assertTrue(old.none { l -> Regex("\\d+ gest").containsMatchIn(l.description["en"]!! + l.title["en"] + l.description["ro"] + l.title["ro"]) })
        val many = (0 until 50).map { ArtBlurb.label(ArtBlurb.Meta("p$it", 2026, strokes = 25)) }
        assertTrue(many.any { "25 de gesturi" in it.description["ro"]!! + it.title["ro"] } && many.none { "25 gesturi" in it.description["ro"]!! + it.title["ro"] })
    }

    @Test fun romanianMinutesAreCountedRight() {
        val m = ArtBlurb.Meta("x", 2026, strokes = 3, minutes = 25.0)
        val all = (0 until 50).map { ArtBlurb.label(m.copy(name = "p$it")).description["ro"]!! }
        assertTrue(all.any { "25 de minute" in it })
        val few = (0 until 50).map { ArtBlurb.label(m.copy(name = "p$it", minutes = 5.0)).description["ro"]!! }
        assertTrue(few.any { "5 minute" in it } && few.none { "5 de minute" in it })
    }
}
