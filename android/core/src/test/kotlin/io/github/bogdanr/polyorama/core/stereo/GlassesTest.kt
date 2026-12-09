package io.github.bogdanr.polyorama.core.stereo

import io.github.bogdanr.polyorama.core.cluster.SettingsRegistry
import io.github.bogdanr.polyorama.core.scene.Scenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Plan 3d-glasses v1: the room's glasses as settings, the two calibrations, the ChromaDepth ramp. */
class GlassesTest {
    private val stereo = assertNotNull(Scenes.byId(Glasses.SCENE_RED_BLUE))
    private val chroma = assertNotNull(Scenes.byId(Glasses.SCENE_CHROMA))

    private fun defaults(key: String): String? = SettingsRegistry.all.firstOrNull { it.key == key }?.default

    @Test fun `every bound option is a room setting that takes each of the option's values`() {
        for (def in listOf(stereo, chroma)) {
            val bound = assertNotNull(Glasses.binding(def.id))
            for ((option, key) in bound) {
                val i = def.index(option)
                assertTrue(i >= 0, "${def.id} has no option $option")
                val s = assertNotNull(SettingsRegistry.all.firstOrNull { it.key == key }, key)
                // the pair is the room's; its light and its reach a wall may have for itself
                val scope = if (key in Glasses.PER_WALL) io.github.bogdanr.polyorama.core.cluster.SettingScope.INHERIT else io.github.bogdanr.polyorama.core.cluster.SettingScope.CLUSTER
                assertEquals(scope, s.scope, key)
                for (v in def.settings[i].options) assertEquals(v, s.normalize(v), "$key=$v")
            }
        }
        assertNull(Glasses.binding("solids"))
    }

    @Test fun `out of the box the room has a standard pair, and the calibrations start on it`() {
        val pair = Glasses.redBlue(::defaults)
        assertTrue(pair.redLeft)
        assertEquals(listOf(100, 100, 100), listOf(pair.red, pair.green, pair.blue))
        val none = Glasses.redBlue { null }
        assertTrue(none.redLeft && none.red == 100 && none.green == 100 && none.blue == 100)
        for (def in listOf(stereo, chroma)) {
            assertEquals(def.defaults(), Glasses.seeded(def, def.defaults(), ::defaults), def.id)
            assertTrue(Glasses.toSettings(def, def.defaults(), ::defaults).isEmpty(), def.id)
        }
        assertTrue(stereo.settings.size <= 7 && chroma.settings.size <= 7)
    }

    @Test fun `the strip changes the wall it is on, and each wall shows its own light and reach`() {
        // written to this wall alone: the light of each picture and the reach; to the room: the pair itself
        assertEquals("override.glasses_red", Glasses.written(Glasses.RED))
        assertEquals("override.glasses_other", Glasses.written(Glasses.OTHER))
        assertEquals("override.glasses_reach", Glasses.written(Glasses.REACH))
        assertEquals(Glasses.EYES, Glasses.written(Glasses.EYES))
        assertEquals(Glasses.COLOUR, Glasses.written(Glasses.COLOUR))
        // the strip is on a wall set to red 30, other 40, reach 70; this wall has 60, 80 and 90, and the room's pair changed since
        val strip = stereo.defaults().toMutableList()
        fun put(option: String, v: String) { strip[stereo.index(option)] = stereo.settings[stereo.index(option)].options.indexOf(v) }
        put("page", "deep"); put("eyes", "red_left"); put("colour", "blue"); put("red", "30"); put("other", "40"); put("reach", "70"); put("line", "6")
        val mine = mapOf(Glasses.EYES to "red_right", Glasses.COLOUR to "cyan", Glasses.RED to "60", Glasses.OTHER to "80", Glasses.REACH to "90")
        val shown = Glasses.forWall(stereo, strip, mine::get)
        assertEquals(listOf("60", "80", "90"), listOf("red", "other", "reach").map { stereo.option(shown, it) })
        // the page, the line and the pair are the strip's: every wall shows the same page for the same pair at once
        assertEquals(listOf("deep", "red_left", "blue", "6"), listOf("page", "eyes", "colour", "line").map { stereo.option(shown, it) })
        // a wall that has the strip's values shows the strip, and the other calibration has nothing of a wall's own
        assertEquals(strip.toList(), Glasses.forWall(stereo, strip) { k -> mapOf(Glasses.RED to "30", Glasses.OTHER to "40", Glasses.REACH to "70")[k] })
        assertEquals(chroma.defaults(), Glasses.forWall(chroma, chroma.defaults()) { "7" })
        // the remote comes to this wall: the strip turns to this wall's values, and that turn writes nothing
        for (option in listOf("red", "other", "reach"))
            assertNull(Glasses.pressed(stereo, strip, shown, stereo.index(option), mine::get), option)
        // then a press on this wall is this wall's
        val pressed = shown.toMutableList().also { it[stereo.index("reach")] = stereo.settings[stereo.index("reach")].options.indexOf("110") }
        assertEquals(Glasses.REACH to "110", Glasses.pressed(stereo, shown, pressed, stereo.index("reach"), mine::get))
        // the reach as a part of the picture's width grows with it, and an unknown one is the careful default
        assertTrue(Glasses.REACH_OPTIONS.map { Glasses.reachPart(it.toInt()) }.zipWithNext().all { (a, b) -> b > a })
        assertEquals(Glasses.REACH_DEFAULT, Glasses.redBlue { null }.reachCm)
        assertEquals(90, Glasses.redBlue(mine::get).reachCm)
        // the old `viewer` option is ignored where a preset or a call still names it
        assertTrue(stereo.dropped("viewer"))
    }

    @Test fun `a change on the strip is written to the room, and only what changed`() {
        val p = stereo.defaults().toMutableList()
        p[stereo.index("eyes")] = 1
        p[stereo.index("page")] = 3
        assertEquals(mapOf(Glasses.EYES to "red_right"), Glasses.toSettings(stereo, p, ::defaults))
        val q = chroma.defaults().toMutableList()
        q[chroma.index("left")] = chroma.settings[chroma.index("left")].options.indexOf("-7")
        assertEquals(mapOf(Chroma.LEFT to "-7"), Glasses.toSettings(chroma, q, ::defaults))
        assertTrue(Glasses.toSettings(Scenes.SOLIDS, Scenes.SOLIDS.defaults(), ::defaults).isEmpty())
    }

    @Test fun `a calibration starts from what the room knows`() {
        val room = mapOf(Glasses.EYES to "red_right", Glasses.COLOUR to "blue", Glasses.RED to "60", Glasses.OTHER to "80",
            Chroma.LEFT to "-6", Chroma.RIGHT to "0", Chroma.GREEN to "-3",
            Chroma.RED_LIGHT to "45", Chroma.GREEN_LIGHT to "70", Chroma.BLUE_LIGHT to "100")
        val p = Glasses.seeded(stereo, stereo.defaults(), room::get)
        assertEquals(listOf("red_right", "blue", "60", "80"), listOf("eyes", "colour", "red", "other").map { stereo.option(p, it) })
        assertEquals(stereo.option(stereo.defaults(), "page"), stereo.option(p, "page"))
        val q = Glasses.seeded(chroma, chroma.defaults(), room::get)
        assertEquals(listOf("-6", "0", "-3", "45", "70", "100"), listOf("left", "right", "green", "red_light", "green_light", "blue_light").map { chroma.option(q, it) })
        assertTrue(Glasses.toSettings(chroma, q, room::get).isEmpty())
        // a value typed into Settings that the strip has no step for: the nearest step
        val odd = Glasses.seeded(stereo, stereo.defaults()) { if (it == Glasses.RED) "55" else null }
        assertTrue(stereo.option(odd, "red") in listOf("50", "60"))
        val oddMm = Glasses.seeded(chroma, chroma.defaults()) { if (it == Chroma.LEFT) "-21" else null }
        assertEquals("-10", chroma.option(oddMm, "left"))
        val pair = Glasses.redBlue(room::get)
        assertTrue(!pair.redLeft && pair.red == 60 && pair.green == 0 && pair.blue == 80)
    }

    @Test fun `the anaglyph scene left the glasses to the room, and old states still load`() {
        val d = Scenes.SOLIDS
        assertEquals(listOf("shape", "depth"), d.settings.map { it.key })
        // a state from before: shape, eyes, colour, red, other. Its eyes are not read as the depth added since
        assertEquals(listOf(3, 0), d.normalize(listOf(3, 1, 1, 4, 5)))
        // states of today and of the builds between: shape and depth, shape alone
        assertEquals(listOf(3, 1), d.normalize(listOf(3, 1)))
        assertEquals(listOf(3, 0), d.normalize(listOf(3)))
        for (k in listOf("eyes", "colour", "red", "other")) assertTrue(d.dropped(k), k)
    }

    @Test fun `each kind of glasses has its own section, calibration first, explained`() {
        val S = SettingsRegistry.Section
        val room = SettingsRegistry.Category.ROOM
        val redBlue = SettingsRegistry.rows(room, S.RED_BLUE)
        val chromaRows = SettingsRegistry.rows(room, S.CHROMA)
        assertEquals("glasses_red_blue", (redBlue.first() as io.github.bogdanr.polyorama.core.cluster.ToolDef).id)
        assertEquals("glasses_chroma", (chromaRows.first() as io.github.bogdanr.polyorama.core.cluster.ToolDef).id)
        val keys = { rows: List<Any> -> rows.filterIsInstance<io.github.bogdanr.polyorama.core.cluster.SettingDef>().map { it.key }.toSet() }
        assertEquals(Glasses.binding(Glasses.SCENE_RED_BLUE)!!.values.toSet(), keys(redBlue))
        assertEquals(Glasses.binding(Glasses.SCENE_CHROMA)!!.values.toSet(), keys(chromaRows))
        for (s in listOf(S.RED_BLUE, S.CHROMA)) {
            assertTrue(!SettingsRegistry.Section.hint[s].isNullOrBlank(), s)
            assertTrue(s in SettingsRegistry.sections(room), s)
        }
        // every value says what it is
        for (k in Glasses.KEYS) assertNotNull(SettingsRegistry.all.first { it.key == k }.note, k)
    }

    @Test fun `a slider in Settings turns the calibration to the page that shows it`() {
        val p = chroma.defaults()
        assertEquals("pairs", chroma.option(p, "page"))
        assertEquals("left", chroma.option(Glasses.showing(chroma, p, Chroma.LEFT), "page"))
        val onLeft = Glasses.showing(chroma, p, Chroma.LEFT)
        assertEquals("green", chroma.option(Glasses.showing(chroma, onLeft, Chroma.GREEN), "page"))
        val edges = p.toMutableList().also { it[chroma.index("page")] = chroma.settings[chroma.index("page")].options.indexOf("edges") }
        assertEquals("right", chroma.option(Glasses.showing(chroma, edges, Chroma.RIGHT), "page"))
        assertEquals(stereo.defaults(), Glasses.showing(stereo, stereo.defaults(), Glasses.EYES))
    }

    @Test fun `new calibration pages go last so walls on an older build keep reading the page index`() {
        val pages = chroma.settings[chroma.index("page")].options
        assertEquals(listOf("pairs", "bright", "edges", "left", "right", "green"), pages.take(6))
        assertEquals(listOf("mix", "light"), pages.drop(6))
    }

    @Test fun `the light of each colour is a room setting the calibration shows on its light page`() {
        val p = chroma.defaults()
        for (k in listOf(Chroma.RED_LIGHT, Chroma.GREEN_LIGHT, Chroma.BLUE_LIGHT)) {
            assertEquals("light", chroma.option(Glasses.showing(chroma, p, k), "page"), k)
            val def = SettingsRegistry.all.first { it.key == k }
            assertEquals(Chroma.LIGHT_MIN, def.min, k)
        }
        assertEquals("60", chroma.option(Glasses.seeded(chroma, p) { if (it == Chroma.GREEN_LIGHT) "60" else null }, "green_light"))
        assertEquals("100", chroma.option(Glasses.seeded(chroma, p) { if (it == Chroma.BLUE_LIGHT) "100" else null }, "blue_light"))
        val l = Chroma.light { mapOf(Chroma.RED_LIGHT to "50", Chroma.GREEN_LIGHT to "5")[it] }
        assertEquals(0.5f, l.red)
        assertEquals(Chroma.LIGHT_MIN / 100f, l.green)
        assertEquals(Chroma.DEFAULT_BLUE_LIGHT / 100f, l.blue)
        assertEquals(0xFF80_3300.toInt(), Chroma.Light(0.5f, 0.2f, 1f).argb(0xFFFF_FF00.toInt()))
    }

    @Test fun `only a press on the strip is written to the room, never a change that came from Settings`() {
        val i = chroma.index("left")
        val opts = chroma.settings[i].options
        val before = chroma.defaults()
        val after = before.toMutableList().also { it[i] = opts.indexOf("-7") }
        // the strip on "left" moved it: written
        assertEquals(Chroma.LEFT to "-7", Glasses.pressed(chroma, before, after, i, ::defaults))
        // the same change with the strip closed or on another option: it came from Settings
        assertNull(Glasses.pressed(chroma, before, after, -1, ::defaults))
        assertNull(Glasses.pressed(chroma, before, after, chroma.index("right"), ::defaults))
        // the room already has it, or the first frame of a calibration: nothing
        assertNull(Glasses.pressed(chroma, before, after, i) { if (it == Chroma.LEFT) "-7" else null })
        assertNull(Glasses.pressed(chroma, null, after, i, ::defaults))
        // a scene that calibrates nothing
        assertNull(Glasses.pressed(Scenes.SOLIDS, Scenes.SOLIDS.defaults(), Scenes.SOLIDS.defaults(), 0, ::defaults))
    }

    @Test fun `the ramp runs blue, green, red, pure at each of them`() {
        for (g in listOf(0.3, Chroma.GREEN_PLACE, 0.7)) {
            assertEquals(listOf(0f, 0f, 1f), Chroma.rgb(0.0, g).toList())
            assertEquals(listOf(0f, 1f, 0f), Chroma.rgb(g, g).toList())
            assertEquals(listOf(1f, 0f, 0f), Chroma.rgb(1.0, g).toList())
        }
        assertEquals(0xFFFF0000.toInt(), Chroma.argb(1.0))
        assertEquals(0xFF0000FF.toInt(), Chroma.argb(-3.0))
    }

    @Test fun `equal steps along the ramp are equal steps of depth, and no colour mixes red with blue`() {
        for (g in listOf(0.25, Chroma.GREEN_PLACE, 0.8)) for (i in 0..100) {
            val t = i / 100.0
            val c = Chroma.rgb(t, g)
            assertEquals(t, Chroma.place(c, g), 1e-4, "t=$t green=$g")
            assertTrue(c[0] == 0f || c[2] == 0f, "red with blue at $t")
            assertEquals(1f, c.maxOrNull()!!, 1e-6f, "one light is at full at $t")
        }
    }

    @Test fun `the lens turns two shifts into a depth`() {
        val guess = Chroma.lens { null }
        assertEquals(0.8, guess.disparityCm, 1e-9)
        assertTrue(!guess.mainIsLeft)
        assertEquals(0.5, guess.greenPlace, 1e-9)
        // 8 mm apart on the wall from 2.5 m (the owner's pair): red about 30 cm in front of blue
        val relief = guess.reliefCm()
        assertTrue(relief > 20 && relief < 45, "relief $relief")
        // farther from the wall the same glasses show more depth
        assertTrue(guess.reliefCm(viewCm = 400.0) > relief)
        // a child's eyes are closer together: more depth from the same shift
        assertTrue(guess.reliefCm(eyesCm = Stereo.EYES_CHILD_CM) > relief)
        // glasses the wrong way round: blue comes forward
        assertTrue(Chroma.Lens(10, -10, -6).reliefCm() < 0)
        // one clear lens: everything is measured through the other
        val hd = Chroma.Lens(-20, 0, -11)
        assertTrue(hd.mainIsLeft)
        assertEquals(0.45, hd.greenPlace, 1e-9)
        assertEquals(2.0, hd.disparityCm, 1e-9)
        // nothing measured yet for either eye: green where its wavelength puts it
        assertEquals(Chroma.GREEN_PLACE, Chroma.Lens(0, 0, 0).greenPlace, 1e-9)
    }
}
