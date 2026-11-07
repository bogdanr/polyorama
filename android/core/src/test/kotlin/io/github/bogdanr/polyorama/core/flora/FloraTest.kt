package io.github.bogdanr.polyorama.core.flora

import io.github.bogdanr.polyorama.core.scene.Cemetery
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.scene.Wind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Plans flora-jungle-night v3 and flora-jungle v4: the sprite index, the plants, the forest and the wall views. */
class FloraTest {

    /** A small stand-in for `tools/flora/library/index.txt` (same format and tiers as the real one). */
    private val index = """
        # polyorama flora sprite index v1
        alocasia_a alocasia hero 769 477 1.6122 1.600 0.5000 0.9900 alocasia_a.webp CC-BY
        alocasia_b alocasia hero 587 486 1.2078 1.500 0.3000 0.9900 alocasia_b.webp CC-BY
        banana_a banana hero 676 682 0.9912 2.600 0.5100 1.0000 banana_a.webp CC-BY
        fern_male_a fern_male mid 1338 664 2.0151 0.900 0.5100 0.9600 fern_male_a.webp CC-BY
        palm_a palm far 493 1060 0.4651 12.000 0.5100 0.9900 palm_a.webp CC-BY
        trunk_a trunk far 936 849 1.1025 7.000 0.5100 1.0000 trunk_a.webp CC-BY
    """.trimIndent()

    private val sprites = FloraIndex.parse(index)
    private val jungle = listOf("alocasia", "alocasia", "banana", "palm")

    @Test fun indexParsesEveryField() {
        assertEquals(6, sprites.size)
        val a = sprites.first { it.id == "alocasia_a" }
        assertEquals("alocasia", a.species)
        assertEquals("hero", a.tier)
        assertEquals(769, a.w)
        assertEquals(477, a.h)
        assertEquals(1.6122f, a.aspect, 1e-4f)
        assertEquals(1.6f, a.metres, 1e-4f)
        assertEquals(0.99f, a.baseY, 1e-4f)
        assertEquals("alocasia_a.webp", a.file)
        assertEquals("CC-BY", a.licence)
    }

    @Test fun indexSkipsBrokenLinesAndGroupsBySpecies() {
        val broken = FloraIndex.parse("garbage\n\na b c d e f g h i j k\nx y hero 1 1 1 1 0.5 1 f.webp CC0")
        assertEquals(listOf("x"), broken.map { it.id })
        val by = FloraIndex.bySpecies(sprites)
        assertEquals(listOf("alocasia_a", "alocasia_b"), by.getValue("alocasia").map { it.id })
        assertEquals(listOf("palm_a"), by.getValue("palm").map { it.id })
    }

    @Test fun plantsIsOneListOfTheMixAndEachKind() {
        assertEquals(listOf("jungle", "alocasia", "palms", "ferns", "banana", "schefflera", "forest_day"), FloraMix.OPTIONS)
        assertEquals(Scenes.JUNGLE.settings[0].options, FloraMix.OPTIONS)
        // Every kind on its own is also in the jungle mix, except the ferns (they cover its ground).
        val kinds = FloraMix.PRESETS.drop(1).filter { it.first != "forest_day" }.flatMap { it.second }.toSet()
        assertEquals(kinds - "fern_male", FloraMix.of(0).toSet())
        // An unknown index is the jungle mix, never nothing.
        assertEquals(FloraMix.of(0), FloraMix.of(99))
        assertEquals(listOf("palm"), FloraMix.of(FloraMix.OPTIONS.indexOf("palms")))
    }

    @Test fun theForestIsOneForEveryWallAndForestGrowsMoreThanFew() {
        // Every wall computes the same forest from the room's seed: nothing about it is per wall.
        val a = FloraScene.forest(sprites, 5, FloraScene.FOREST, jungle)
        assertEquals(a, FloraScene.forest(sprites, 5, FloraScene.FOREST, jungle))
        assertTrue(a.isNotEmpty())
        // Nothing grows inside the room.
        for (p in a) assertTrue(kotlin.math.hypot(p.x, p.z) >= FloraScene.GROUND_M - 0.001f, "plant in the room: $p")
        assertTrue(FloraScene.forest(sprites, 5, FloraScene.FEW, jungle).size * 2 < a.size)
    }

    @Test fun eachWallSeesAnotherPartOfTheForest() {
        for (seed in 0L until 20L) {
            val views = (0 until 3).map { FloraScene.layout(sprites, seed, FloraScene.viewDeg(it, 3), 1280, 720, FloraScene.FOREST, jungle) }
            for (v in views) assertTrue(v.isNotEmpty(), "seed $seed: an empty wall")
            // Three walls 120 degrees apart with a 56 degree view share almost nothing: only a wide
            // fern right next to the viewer may reach into two walls (as it would in the room),
            // never a main plant or a tree.
            for (i in 0 until 3) {
                val a = views[i].associateBy { it.seed }
                val shared = views[(i + 1) % 3].filter { it.seed in a }
                assertTrue(shared.size <= 3, "seed $seed: walls $i and ${(i + 1) % 3} share ${shared.size}")
                assertTrue(shared.all { it.sprite.tier == "mid" || it.sprite.tier == "filler" }, "seed $seed: shared ${shared.map { it.sprite.id }}")
            }
        }
        assertEquals(0f, FloraScene.viewDeg(0, 3))
        assertEquals(120f, FloraScene.viewDeg(1, 3))
        assertEquals(0f, FloraScene.viewDeg(0, 0))
    }

    @Test fun aPlantIsDrawnAtItsRealSizeForItsDistance() {
        val forest = FloraScene.forest(sprites, 9, FloraScene.FOREST, jungle)
        val view = FloraScene.view(forest, 0f, 1280, 720)
        val f = FloraScene.focal(1280)
        assertTrue(view.isNotEmpty())
        for (p in view) {
            val r = forest.first { it.seed == p.seed }
            // Facing 0 degrees the distance is z: height = metres x focal / distance.
            assertEquals(r.metres * f / r.z, p.height, p.height * 1e-4f)
            assertEquals(FloraScene.depthAt(r.z), p.depth, 1e-5f)
            // Further plants stand higher: the base is below the horizon by eye height / distance.
            assertEquals(720 * FloraScene.HORIZON + f * FloraScene.EYE_M / r.z, p.baseY, 0.01f)
        }
    }

    @Test fun aWallDrawsAtMostTheBudgetBackToFrontAndOnlyWhatItSees() {
        for (seed in 0L until 20L) for (w in listOf(1280, 1920)) {
            val h = w * 9 / 16
            val v = FloraScene.layout(sprites, seed, 37f, w, h, FloraScene.FOREST, jungle)
            assertTrue(v.size <= FloraScene.MAX_LIVE, "seed $seed: ${v.size} sprites")
            // Back to front: the far, dim plant is painted first.
            for (i in 1 until v.size) assertTrue(v[i].depth >= v[i - 1].depth - 1e-6f, "seed $seed: draw order")
            for (p in v) assertTrue(p.right > -p.width * FloraScene.SWAY && p.left < w + p.width * FloraScene.SWAY && p.top < h)
            // Nothing is drawn blurrier than its texture allows.
            for (p in v) {
                val max = if (p.sprite.tier == "far") FloraScene.MAX_MAG_FAR else FloraScene.MAX_MAG
                assertTrue(p.height <= p.sprite.h * max + 0.01f, "seed $seed: ${p.sprite.id} upscaled")
            }
        }
    }

    /**
     * The owner's rule for the strip (2026-11-06): no setting may do nothing. For every kind of
     * plant, every amount shows it, and each amount looks different from the others.
     */
    @Test fun everyPlantsAndAmountPairShowsOnTheWall() {
        val kinds = listOf("alocasia", "banana", "palm", "fern_male")
        for (seed in 0L until 12L) for (kind in kinds) {
            val mix = listOf(kind)
            val views = (0..2).map { a -> (0 until 3).map { FloraScene.layout(sprites, seed, FloraScene.viewDeg(it, 3), 1280, 720, a, mix) } }
            // One plant: exactly that kind, alone.
            for (v in views[FloraScene.ONE]) assertEquals(listOf(kind), v.map { it.sprite.species }, "seed $seed $kind one")
            // A few: that kind and the ferns at its foot, nothing else; a handful per wall.
            val few = views[FloraScene.FEW].flatten()
            assertTrue(few.any { it.sprite.species == kind }, "seed $seed $kind: few shows none")
            assertTrue(few.all { it.sprite.species == kind || it.sprite.tier == "mid" }, "seed $seed $kind few: ${few.map { it.sprite.id }}")
            for (v in views[FloraScene.FEW]) assertTrue(v.count { it.sprite.species == kind } <= 8, "seed $seed $kind: few is ${v.size}")
            // Forest: every main plant is that kind; the trees behind and the ferns are the forest.
            val forest = FloraScene.forest(sprites, seed, FloraScene.FOREST, mix)
            assertTrue(views[FloraScene.FOREST].flatten().any { it.sprite.species == kind }, "seed $seed $kind: forest shows none")
            val main = forest.filter { it.sprite.tier == "hero" }
            assertTrue(main.all { it.sprite.species == kind }, "seed $seed $kind forest: ${main.map { it.sprite.species }.toSet()}")
            // The three amounts are three different walls.
            val counts = views.map { a -> a.sumOf { it.size } }
            assertTrue(counts[0] < counts[1] && counts[1] < counts[2], "seed $seed $kind: amounts $counts")
        }
    }

    @Test fun palmsAreSeenWholeAsAGroveNotAsTrunksLeavingTheWall() {
        val palms = listOf("palm")
        assertTrue(FloraScene.grove(sprites, palms))
        assertTrue(!FloraScene.grove(sprites, jungle))
        for (amount in listOf(FloraScene.FEW, FloraScene.FOREST)) {
            var whole = 0
            for (seed in 0L until 10L) for (wall in 0 until 3) {
                val v = FloraScene.layout(sprites, seed, FloraScene.viewDeg(wall, 3), 1280, 720, amount, palms)
                // A palm with its crown on the wall: its top is inside the frame.
                whole += v.count { it.sprite.species == "palm" && it.top >= 0f }
                // No buttress trunk stands in front of the grove.
                assertTrue(v.none { it.sprite.species == "trunk" }, "seed $seed amount $amount: trunk in the grove")
            }
            assertTrue(whole >= 20, "amount $amount: only $whole whole palms on 30 walls")
        }
    }

    @Test fun oneShowsADifferentPlantOfTheMixOnEachWallFittedToIt() {
        var differ = 0
        for (seed in 0L until 30L) {
            val walls = (0 until 3).map { FloraScene.layout(sprites, seed, FloraScene.viewDeg(it, 3), 1280, 720, FloraScene.ONE, jungle) }
            for (v in walls) {
                assertEquals(1, v.size)
                val p = v[0]
                assertTrue(p.sprite.species in jungle)
                assertTrue(p.top >= -0.5f && p.left >= 0f && p.right <= 1280f, "seed $seed: $p")
                assertTrue(p.height >= 720 * 0.3f, "seed $seed: too small ${p.height}")
            }
            if (walls.map { it[0].sprite.id }.toSet().size > 1) differ++
        }
        assertTrue(differ > 20, "walls repeat the same plant: only $differ of 30 rooms differ")
    }

    @Test fun onePlantNeverRepeatsWhatTheWallShowedLastAndUsesEveryVersion() {
        // Consecutive scene starts (new seeds) on one wall, each avoiding the previous pick.
        for (mix in listOf(listOf("alocasia"), jungle)) {
            var last: String? = null
            val seen = HashSet<String>()
            for (k in 0 until 40) {
                val seed = 1_000_003L * k + 7
                val id = FloraScene.layout(sprites, seed, 0f, 1280, 720, FloraScene.ONE, mix, avoid = last).single().sprite.id
                assertTrue(id != last, "$mix start $k repeats $id")
                last = id
                seen += id
            }
            val versions = sprites.filter { it.species in mix }.map { it.id }.toSet()
            assertEquals(versions, seen, "$mix: never showed ${versions - seen}")
        }
        // The same scene laid out again (a surface resize) keeps its plant.
        val a = FloraScene.layout(sprites, 42, 0f, 1920, 1080, FloraScene.ONE, jungle, avoid = "banana_a").single().sprite.id
        val b = FloraScene.layout(sprites, 42, 0f, 1280, 720, FloraScene.ONE, jungle, avoid = "banana_a").single().sprite.id
        assertEquals(a, b)
    }

    /**
     * Host preview (plan flora-jungle v4, P0): with `FLORA_PREVIEW_OUT` set, writes the real index's
     * layout of three walls as text for `tools/flora/preview.py`. A no-op in a normal test run.
     * `FLORA_PREVIEW_MIX` is a Plants index, `FLORA_PREVIEW_AMOUNT` 0 one, 1 few, 2 forest.
     */
    @Test fun dumpPreviewWhenAsked() {
        val out = System.getenv("FLORA_PREVIEW_OUT") ?: return
        val real = FloraIndex.parse(java.io.File("../tools/flora/library/index.txt").readText())
        val seed = System.getenv("FLORA_PREVIEW_SEED")?.toLongOrNull() ?: 1L
        val amount = System.getenv("FLORA_PREVIEW_AMOUNT")?.toIntOrNull() ?: FloraScene.FOREST
        val mixIdx = System.getenv("FLORA_PREVIEW_MIX")?.toIntOrNull() ?: 0
        val mix = FloraMix.of(mixIdx)
        val stand = FloraMix.stand(mixIdx)
        val walls = 3
        // The header tells the preview how the wall is lit: `# day <horizon>` for the Forest by day.
        val sb = StringBuilder(if (stand.day) "# day ${stand.horizon} ${stand.fovDeg}\n" else "").append("# wall id cx baseY height mirror depth\n")
        for (wall in 0 until walls) for (p in FloraScene.layout(real, seed, FloraScene.viewDeg(wall, walls), 1280, 720, amount, mix, stand = stand)) {
            sb.append("$wall ${p.sprite.id} ${p.cx} ${p.baseY} ${p.height} ${if (p.mirror) 1 else 0} ${p.depth}\n")
        }
        java.io.File(out).writeText(sb.toString())
    }

    @Test fun storedStatesFromBeforeTheMenuChangeKeepTheirMeaning() {
        // Before `touch` went (2026-10-19): mix, density, wind, glow, touch, solo.
        assertEquals(listOf(2, 1, 2, 1), Scenes.JUNGLE.normalize(listOf(2, 1, 2, 1, 1, 4)))
        // Before `solo` went (J8): mix, density, wind, glow, solo. Wind and glow stay put.
        assertEquals(listOf(0, 1, 0, 2), Scenes.JUNGLE.normalize(listOf(0, 1, 0, 2, 3)))
        // Old density: solo -> one, few -> few, three/more/lush -> forest.
        for ((old, new) in listOf(0 to 0, 1 to 1, 2 to 2, 3 to 2, 4 to 2)) {
            assertEquals(new, Scenes.JUNGLE.normalize(listOf(0, old, 1, 0, 0))[1], "density $old")
        }
        // The old mix indices land on their nearest entry: jungle, aroids -> alocasia, palms,
        // understory -> ferns.
        val opts = Scenes.JUNGLE.settings[0].options
        assertEquals(listOf("jungle", "alocasia", "palms", "ferns"), (0..3).map { opts[Scenes.JUNGLE.normalize(listOf(it, 2, 1, 0, 0))[0]] })
        // The current layout is untouched, and a short state is padded as before.
        assertEquals(listOf(3, 0, 2, 1), Scenes.JUNGLE.normalize(listOf(3, 0, 2, 1)))
        assertEquals(Scenes.JUNGLE.defaults(), Scenes.JUNGLE.normalize(emptyList()))
        assertEquals(listOf("mix", "density", "wind", "glow"), Scenes.JUNGLE.settings.map { it.key })
    }

    /** The Forest by day's plants, in the same format (J12). */
    private val withForest = sprites + FloraIndex.parse("""
        spruce_a spruce far 424 1481 0.2863 28.000 0.5000 0.9900 spruce_a.webp CC-BY
        fir_a fir far 748 1436 0.5209 24.000 0.5100 0.9900 fir_a.webp CC-BY
        boulder_a boulder hero 1036 403 2.5707 1.600 0.4600 0.8300 boulder_a.webp CC-BY
        stone_a stone hero 696 352 1.9773 0.800 0.5000 0.9100 stone_a.webp CC-BY
        stump_a stump hero 702 335 2.0955 0.900 0.5000 0.9000 stump_a.webp CC-BY
        spruce_young_a spruce_young hero 501 1072 0.4674 3.500 0.5100 0.9900 spruce_young_a.webp CC-BY
        bracken_a bracken mid 1012 633 1.5987 1.000 0.5000 0.9600 bracken_a.webp CC-BY
        agaric_a agaric filler 285 349 0.8166 0.220 0.5000 0.9900 agaric_a.webp CC-BY
    """.trimIndent())
    private val forestDay = FloraMix.OPTIONS.indexOf("forest_day")

    /**
     * J12, owner 2026-11-06: "I want what we had before". With the forest's sprites in the index,
     * every jungle entry still lays out exactly as it did (J9), and grows none of the forest.
     */
    @Test fun theJungleIsExactlyWhatItWasWithTheForestInTheIndex() {
        for (mixIdx in 0 until forestDay) for (amount in 0..2) for (seed in 0L until 6L) for (wall in 0 until 3) {
            val mix = FloraMix.of(mixIdx)
            // (The fixture has no Umbrella tree; the real index has every kind.)
            if (mix.none { k -> sprites.any { it.species == k } }) continue
            val stand = FloraMix.stand(mixIdx)
            assertTrue(!stand.day)
            val before = FloraScene.layout(sprites, seed, FloraScene.viewDeg(wall, 3), 1280, 720, amount, mix)
            val now = FloraScene.layout(withForest, seed, FloraScene.viewDeg(wall, 3), 1280, 720, amount, mix, stand = stand)
            assertEquals(before, now, "mix $mixIdx amount $amount seed $seed wall $wall")
            val allowed = (mix + stand.trees + stand.ground).toSet()
            assertTrue(now.all { it.sprite.species in allowed }, "mix $mixIdx: ${now.map { it.sprite.species }.toSet()}")
        }
    }

    /** J12: the Forest by day is a spruce stand: its own plants only, mostly trees, by daylight. */
    @Test fun theForestByDayIsAStandOfTreesWithItsOwnFloor() {
        val stand = FloraMix.stand(forestDay)
        assertTrue(stand.day)
        val mix = FloraMix.of(forestDay)
        val allowed = (mix + stand.trees + stand.ground).toSet()
        var trees = 0
        for (seed in 0L until 8L) for (wall in 0 until 3) {
            for (amount in 0..2) {
                val v = FloraScene.layout(withForest, seed, FloraScene.viewDeg(wall, 3), 1280, 720, amount, mix, stand = stand)
                assertTrue(v.isNotEmpty(), "seed $seed wall $wall amount $amount: empty")
                assertTrue(v.all { it.sprite.species in allowed }, "seed $seed: ${v.map { it.sprite.species }.toSet()}")
                assertTrue(v.size <= stand.maxLive)
                if (amount == FloraScene.FOREST) trees += v.count { it.sprite.tier == "far" }
            }
        }
        assertTrue(trees >= 24 * 6, "only $trees trees on 24 forest walls")
        // Rocks, stumps and mushrooms never sway: they are the forest's own.
        assertTrue(FloraMix.RIGID.all { it in allowed }, "${FloraMix.RIGID - allowed}")
    }

    /** J12: every species the forest names has sprites in the shipped index. */
    @Test fun theForestsSpeciesAreInTheRealIndex() {
        val real = FloraIndex.parse(java.io.File("../tools/flora/library/index.txt").readText())
        val by = FloraIndex.bySpecies(real)
        val stand = FloraMix.stand(forestDay)
        for (k in (FloraMix.of(forestDay) + stand.trees + stand.ground).toSet()) assertTrue(by.containsKey(k), "no sprite for $k")
        for (k in FloraMix.JUNGLE.trees + FloraMix.JUNGLE.ground) assertTrue(by.containsKey(k), "no sprite for $k")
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
