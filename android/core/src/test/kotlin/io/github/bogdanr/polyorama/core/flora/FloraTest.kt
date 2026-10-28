package io.github.bogdanr.polyorama.core.flora

import io.github.bogdanr.polyorama.core.scene.Cemetery
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.scene.Wind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Plan flora-jungle-night v3: the sprite index, the mixes and the wall layout. */
class FloraTest {

    /** A small stand-in for `assets/flora/index.txt` (same format the exporter writes). */
    private val index = """
        # polyorama flora sprite index v1
        anthurium_a anthurium hero 512 640 0.8000 0.850 0.5000 0.9900 anthurium_a.webp CC0
        anthurium_b anthurium hero 500 700 0.7143 0.900 0.4800 0.9950 anthurium_b.webp CC0
        calathea_a calathea hero 640 512 1.2500 0.600 0.5000 0.9800 calathea_a.webp CC0
        fern_a fern mid 900 400 2.2500 0.450 0.5000 0.9700 fern_a.webp CC0
        pachira_a pachira hero 500 900 0.5556 1.900 0.5000 0.9900 pachira_a.webp CC0
    """.trimIndent()

    private val sprites = FloraIndex.parse(index)

    @Test fun indexParsesEveryField() {
        assertEquals(5, sprites.size)
        val a = sprites.first { it.id == "anthurium_a" }
        assertEquals("anthurium", a.species)
        assertEquals("hero", a.tier)
        assertEquals(512, a.w)
        assertEquals(640, a.h)
        assertEquals(0.8f, a.aspect, 1e-4f)
        assertEquals(0.85f, a.metres, 1e-4f)
        assertEquals(0.99f, a.baseY, 1e-4f)
        assertEquals("anthurium_a.webp", a.file)
        assertEquals("CC0", a.licence)
    }

    @Test fun indexSkipsBrokenLinesAndGroupsBySpecies() {
        val broken = FloraIndex.parse("garbage\n\na b c d e f g h i j k\nx y hero 1 1 1 1 0.5 1 f.webp CC0")
        assertEquals(listOf("x"), broken.map { it.id })
        val by = FloraIndex.bySpecies(sprites)
        assertEquals(listOf("anthurium_a", "anthurium_b"), by.getValue("anthurium").map { it.id })
        assertEquals(listOf("calathea_a"), by.getValue("calathea").map { it.id })
    }

    @Test fun mixPresetsCoverTheShippedSpeciesAndParseCounts() {
        // Every shipped species is reachable from at least one preset.
        val inPresets = FloraMix.PRESETS.flatMap { it.second }.toSet()
        assertTrue(inPresets.containsAll(FloraMix.SHIPPED), "presets miss ${FloraMix.SHIPPED - inPresets}")
        // The setting's option order is the preset order, and custom is last.
        assertEquals(FloraMix.PRESETS.map { it.first }, FloraMix.OPTIONS)
        assertEquals(FloraMix.OPTIONS.last(), "custom")
        // Custom has no fixed list: the caller substitutes the cluster setting.
        assertEquals(null, FloraMix.of(FloraMix.CUSTOM))
        assertEquals(listOf("fern", "calathea"), FloraMix.of(FloraMix.PRESETS.indexOfFirst { it.first == "understory" }))
        // An out-of-range index falls back to the first preset, never to nothing.
        assertEquals(FloraMix.of(0), FloraMix.of(99))
        assertEquals(listOf("anthurium", "anthurium", "calathea"), FloraMix.parse("anthurium:2, calathea"))
        assertEquals(emptyList(), FloraMix.parse(null))
        assertEquals(emptyList(), FloraMix.parse("  "))
        assertEquals(8, FloraMix.parse("fern:99").size)
    }

    @Test fun layoutNeverCutsAPlantAndStaysInsideTheWall() {
        var n = 0
        for (seed in 0L until 60L) for (density in 1..5) for (w in listOf(1280, 1920, 960)) {
            val h = (w * 9) / 16
            val placed = FloraScene.layout(sprites, seed, 0, w, h, density, null)
            assertTrue(placed.isNotEmpty(), "seed $seed density $density empty")
            for (p in placed) {
                val sway = p.width * FloraScene.SWAY
                assertTrue(p.left - sway >= -0.001f, "seed $seed: left ${p.left} sway $sway")
                assertTrue(p.right + sway <= w + 0.001f, "seed $seed: right ${p.right} sway $sway")
                assertTrue(p.top >= -0.001f, "seed $seed: top ${p.top}")
                assertTrue(p.baseY <= h + 0.001f, "seed $seed: base ${p.baseY}")
                n++
            }
            // The margin rule: no sprite reaches the outer 3.5% of the wall.
            val m = w * FloraScene.MARGIN
            for (p in placed) {
                assertTrue(p.left >= m - 0.001f || p.cx - p.width / 2f >= m - 0.001f, "margin left")
            }
        }
        assertTrue(n > 1000, "too few placements checked: $n")
    }

    @Test fun densitySetsHowManyHeroesAndTheirSize() {
        for (density in 1..5) {
            val placed = FloraScene.layout(sprites, 7, 0, 1280, 720, density, null)
            val heroes = placed.filter { it.depth >= 0.3f }
            assertEquals(density, heroes.size, "density $density")
            // Fewer plants are bigger: the tallest hero shrinks as density grows.
            val tallest = heroes.maxOf { it.height }
            if (density > 1) {
                val prev = FloraScene.layout(sprites, 7, 0, 1280, 720, density - 1, null)
                    .filter { it.depth >= 0.3f }.maxOf { it.height }
                assertTrue(tallest <= prev + 0.001f, "density $density taller than ${density - 1}")
            }
        }
    }

    @Test fun layoutIsDeterministicAndPerWall() {
        val a = FloraScene.layout(sprites, 5, 0, 1280, 720, 3, null)
        val b = FloraScene.layout(sprites, 5, 0, 1280, 720, 3, null)
        assertEquals(a.map { it.cx to it.height }, b.map { it.cx to it.height })
        // Another wall of the same room is not a copy (the room shows the whole list).
        val c = FloraScene.layout(sprites, 5, 1, 1280, 720, 3, null)
        assertTrue(a.map { it.cx } != c.map { it.cx }, "two walls should not be copies")
        // Draw order: back to front by depth (the far, dim plant is painted first). Sorting on
        // the base line instead drew a near plant behind a farther one whose base sat lower.
        assertEquals(a.map { it.depth }.sorted(), a.map { it.depth })
    }

    @Test fun aMixRestrictsTheSpeciesAndMissingOnesAreSkipped() {
        val placed = FloraScene.layout(sprites, 3, 0, 1280, 720, 3, listOf("calathea", "nope"))
        val heroes = placed.filter { it.depth >= 0.3f }
        assertEquals(3, heroes.size)
        assertTrue(heroes.all { it.sprite.species == "calathea" }, heroes.map { it.sprite.species }.toString())
    }

    @Test fun aRemovedSettingKeepsTheStoredValuesAfterIt() {
        // A state saved before `touch` was dropped: mix, density, wind, glow, touch=rustle, solo.
        val old = listOf(2, 3, 2, 1, 1, 4)
        assertEquals(listOf(2, 3, 2, 1, 4), Scenes.JUNGLE.normalize(old))
        // The current layout is untouched, and a short state is padded as before.
        assertEquals(listOf(2, 3, 2, 1, 4), Scenes.JUNGLE.normalize(listOf(2, 3, 2, 1, 4)))
        assertEquals(Scenes.JUNGLE.defaults(), Scenes.JUNGLE.normalize(emptyList()))
    }

    @Test fun cemeteryWindIsTheSharedWind() {
        val worldW = 3 * 1280.0
        for (level in 0..2) for (k in 0 until 200) {
            val t = k * 3.7
            val x = (k * 97 % 3840).toDouble()
            assertEquals(Wind.wind(11, level, t, x, worldW), Cemetery.wind(11, level, t, x, worldW))
            assertEquals(Wind.gust(11, level, t, x, worldW), Cemetery.gust(11, level, t, x, worldW))
        }
    }
}
