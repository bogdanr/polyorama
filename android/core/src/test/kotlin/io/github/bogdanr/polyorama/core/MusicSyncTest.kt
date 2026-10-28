package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.scene.MusicSync
import io.github.bogdanr.polyorama.core.scene.Scenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MusicSyncTest {
    @Test
    fun theOrderDependsOnlyOnTheNames() {
        val a = MusicSync.order(listOf("b.milk", "a.milk", "c.milk", "d.milk", "e.milk"))
        val b = MusicSync.order(listOf("e.milk", "d.milk", "c.milk", "b.milk", "a.milk", "a.milk"))
        assertEquals(a, b)
        assertEquals(setOf("a.milk", "b.milk", "c.milk", "d.milk", "e.milk"), a.toSet())
        assertEquals(5, a.size)
    }

    @Test
    fun everyWallComputesTheSameVisualFromTheSharedState() {
        val p = MusicSync.periodMs("normal")
        assertEquals(30_000L, p)
        val t0 = 1_000_000L
        assertEquals(3, MusicSync.index(3, t0, t0, p, 9))
        assertEquals(3, MusicSync.index(3, t0, t0 + 29_999, p, 9))
        assertEquals(4, MusicSync.index(3, t0, t0 + 30_000, p, 9))
        assertEquals(0, MusicSync.index(8, t0, t0 + 30_000, p, 9)) // wraps
        assertEquals(t0 + 60_000, MusicSync.nextSwitchMs(t0, t0 + 31_000, p))
        assertEquals(-1, MusicSync.index(3, t0, t0, p, 0))
    }

    @Test
    fun neverHoldsTheVisual() {
        val p = MusicSync.periodMs(Scenes.MUSIC.normalize(listOf(0)))
        assertEquals(0L, p)
        assertEquals(5, MusicSync.index(5, 0, 10_000_000, p, 9))
        assertNull(MusicSync.nextSwitchMs(0, 10_000_000, p))
    }

    @Test
    fun stepsMoveFromTheVisualOnTheWallNow() {
        val p = 15_000L
        val t0 = 500L
        val now = t0 + 47_000 // slot 3
        val shown = MusicSync.index(10, t0, now, p, 9)
        val next = MusicSync.step(10, t0, now, p, +1)
        val prev = MusicSync.step(10, t0, now, p, -1)
        // A restart at `now` with the new seed starts in slot 0.
        assertEquals(Math.floorMod(shown + 1, 9), MusicSync.index(next, now, now, p, 9))
        assertEquals(Math.floorMod(shown - 1, 9), MusicSync.index(prev, now, now, p, 9))
        assertEquals(0xFFFF_FFFFL, MusicSync.step(0, 0, 0, p, -1)) // stays a valid 32-bit seed
    }

    @Test
    fun theCatalogueGivesMoodsAndTitlesAndToleratesJunk() {
        val c = MusicSync.parseCatalog("# file\tmood\ttitle\r\na.milk\tcalm\tSoft rain\nb.milk\tTECHNO\n\nc.milk\tenergetic\t\n")
        assertEquals("calm" to "Soft rain", c["a.milk"])
        assertEquals("flow", c["b.milk"]!!.first) // unknown mood
        assertEquals("energetic" to "c", c["c.milk"])
        assertEquals("Fractal tunnel", MusicSync.titleOf("sub/03_Fractal_tunnel.milk"))
        val v = MusicSync.visuals(listOf("c.milk", "a.milk", "z.milk"), c)
        assertEquals(listOf("a.milk", "c.milk", "z.milk"), v.map { it.file })
        assertEquals("flow", v[2].mood) // not in the catalogue
    }

    @Test
    fun groupsFilterThenShareOneOrderAndThePickerSeedShowsTheChosenVisual() {
        val all = MusicSync.visuals((1..9).map { "v$it.milk" }, mapOf(
            "v1.milk" to ("calm" to "1"), "v2.milk" to ("calm" to "2"), "v3.milk" to ("energetic" to "3")))
        val calm = MusicSync.groupFiles(all, "calm", emptySet())
        assertEquals(setOf("v1.milk", "v2.milk"), calm.toSet())
        assertEquals(9, MusicSync.groupFiles(all, "favs", emptySet()).size) // no favourites yet: all
        val favs = MusicSync.parseFavs(MusicSync.favsValue(listOf("v9.milk", "v4.milk", "bad|name")))
        assertEquals(setOf("v4.milk", "v9.milk"), favs)
        assertEquals(favs, MusicSync.groupFiles(all, "favs", favs).toSet())
        // A restart with the picker's seed shows that file at once, on every wall.
        val list = MusicSync.groupFiles(all, "all", favs)
        for (f in list) {
            val seed = MusicSync.seedFor(list, f)!!
            assertEquals(f, list[MusicSync.index(seed, 5_000, 5_000, MusicSync.periodMs("normal"), list.size)])
        }
        assertNull(MusicSync.seedFor(calm, "v9.milk"))
        assertEquals("all", Scenes.MUSIC.option(listOf(2), "group")) // states from M1.2 pad with the default
    }

    @Test
    fun strobesOnlyPlayInTheirOwnGroup() {
        val cat = MusicSync.parseCatalog("a.milk\tdark\tA\nb.milk\tstrobe\tB\nc.milk\tcalm\tC\n")
        val all = MusicSync.visuals(listOf("a.milk", "b.milk", "c.milk"), cat)
        assertEquals(setOf("a.milk", "c.milk"), MusicSync.groupFiles(all, "all", emptySet()).toSet())
        assertEquals(listOf("b.milk"), MusicSync.groupFiles(all, "strobe", emptySet()))
        assertEquals(listOf("a.milk"), MusicSync.groupFiles(all, "dark", emptySet()))
        assertEquals(setOf("a.milk", "c.milk"), MusicSync.groupFiles(all, "favs", emptySet()).toSet())
        assertEquals(listOf("b.milk"), MusicSync.groupFiles(all, "favs", setOf("b.milk")))
    }

    @Test
    fun moodEditsKeepTitlesAndComments() {
        val cat = "# curated 2026-10-18\na.milk\tcalm\tSlow tide\nb.milk\tflow\tB\n"
        val out = MusicSync.withMood(cat, "a.milk", "dark")
        assertEquals("# curated 2026-10-18\na.milk\tdark\tSlow tide\nb.milk\tflow\tB\n", out)
        assertEquals("dark" to "Slow tide", MusicSync.parseCatalog(out)["a.milk"])
        // A visual the catalogue doesn't know yet is added with its readable title.
        val added = MusicSync.withMood(cat, "sub/03_Fractal_tunnel.milk", "energetic")
        assertEquals("energetic" to "Fractal tunnel", MusicSync.parseCatalog(added)["sub/03_Fractal_tunnel.milk"])
        assertEquals("x.milk\tstrobe\tx\n", MusicSync.withMood(null, "x.milk", "strobe"))
        kotlin.test.assertFailsWith<IllegalArgumentException> { MusicSync.withMood(cat, "a.milk", "loud") }
    }
}
