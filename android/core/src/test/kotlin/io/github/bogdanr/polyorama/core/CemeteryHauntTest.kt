package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.scene.Cemetery
import io.github.bogdanr.polyorama.core.scene.CemeterySprites
import io.github.bogdanr.polyorama.core.scene.Events
import io.github.bogdanr.polyorama.core.scene.GhostSound
import io.github.bogdanr.polyorama.core.scene.Scenes
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Cimitir v3 (plan 2026-10-29-polyorama-cemetery-v3): the haunting (ghosts, skeletons), the two
 * settings reused in place, the Fantome style carried in the seed, and the sprite library.
 */
class CemeteryHauntTest {
    private val world = 3 * Cemetery.W
    private val seed = 4242L
    private val def = Scenes.CEMETERY

    @Test
    fun stillSevenSettingsWithTheOldSlotsReusedInPlace() {
        assertEquals(7, def.settings.size)
        assertEquals(listOf("graves", "fog", "haunting", "lantern", "look", "wind", "sound"), def.settings.map { it.key })
        // Old keys from presets, the API and stored prefs.
        assertEquals(def.index("haunting"), def.index("crows"))
        assertEquals(-1, def.index("moon"))
        assertTrue(def.dropped("moon"))
        assertFalse(def.dropped("crows"))
        assertEquals("crows", def.oldKey("haunting"))
        // A state stored before v3 (moon = full, index 0) comes up in the new default look.
        val old = listOf(1, 1, 2, 1, 0, 1, 2)
        assertEquals("realistic", def.option(old, "look"))
        assertEquals("often", def.option(old, "haunting"))
        assertEquals("realistic", def.option(def.defaults(), "look"))
    }

    @Test
    fun theStyleBitNeverMovesTheCemetery() {
        val cute = Cemetery.withStyle(seed, false)
        val scary = Cemetery.withStyle(seed, true)
        assertFalse(Cemetery.scary(cute))
        assertTrue(Cemetery.scary(scary))
        assertEquals(Cemetery.layout(cute), Cemetery.layout(scary))
        assertEquals(seed, Cemetery.layout(scary))
        // Random seeds are 32 bits: the bit is free.
        assertEquals(0L, (0xFFFF_FFFFL) and Cemetery.SCARY_BIT)
    }

    @Test
    fun ghostsCrossRarelyMoreOftenAndNeverWhenOff() {
        assertTrue((0 until 3600 step 5).all { Cemetery.ghosts(seed, 0, it.toDouble(), world).isEmpty() })
        val rate = { level: Int -> (0 until 3600).count { Cemetery.ghosts(seed, level, it.toDouble(), world).isNotEmpty() } }
        val rare = rate(1)
        val often = rate(2)
        assertTrue(rare > 0, "no ghost in an hour on rare")
        assertTrue(often > rare * 3 / 2, "often ($often) not clearly more than rare ($rare)")
        // Pure function of time: every wall sees the same ghost.
        val t = (0 until 3600).first { Cemetery.ghosts(seed, 2, it.toDouble(), world).isNotEmpty() }.toDouble()
        assertEquals(Cemetery.ghosts(seed, 2, t, world), Cemetery.ghosts(seed, 2, t, world))
    }

    @Test
    fun aCrossingGhostIsHeardOnTheWallItIsOver() {
        val e = Events.inSlot(seed, Cemetery.KIND_GHOST, Cemetery.GHOST_EVERY_S[2], 3)
        val mid = e.startS + Cemetery.GHOST_S / 2
        val g = Cemetery.ghostEvents(seed, 2, mid, world).first { it.event.startS == e.startS }
        val wall = (g.pose.x / Cemetery.W).toInt()
        val here = GhostSound.cemeteryVoices(seed, 2, mid, wall, 3).first { it.startS == e.startS }
        assertTrue(here.gain > 0.3, "the ghost over wall $wall is not heard there: ${here.gain}")
        assertEquals(g.variant, here.variant)
        val other = (wall + 2) % 3
        assertEquals(0.0, GhostSound.cemeteryVoices(seed, 2, mid, other, 3).first { it.startS == e.startS }.gain, 1e-9)
        assertTrue(GhostSound.cemeteryVoices(seed, 0, mid, wall, 3).isEmpty())
        // Its mouth moves with the voice.
        val mouths = (0 until 40).map { Cemetery.ghostEvents(seed, 2, e.startS + 1.0 + it * 0.25, world).first { p -> p.event.startS == e.startS }.pose.mouth }
        assertTrue(mouths.max() - mouths.min() > 0.2, "mouth does not follow the voice: $mouths")
    }

    @Test
    fun aGhostCrossesItsWallEdgeToEdge() {
        val e = assertNotNull((0L until 400L).map { Events.inSlot(seed, Cemetery.KIND_GHOST, Cemetery.GHOST_EVERY_S[2], it) }.firstOrNull())
        // One wall: only wall 0's stream.
        val start = Cemetery.ghosts(seed, 2, e.startS + 0.01, Cemetery.W)
        val end = Cemetery.ghosts(seed, 2, e.startS + Cemetery.GHOST_S - 0.01, Cemetery.W)
        assertEquals(1, start.size)
        assertEquals(1, end.size)
        // Outside wall 0 at both ends, on opposite sides, faded in and out.
        val xs = listOf(start[0].x, end[0].x).sorted()
        assertTrue(xs[0] < 0 && xs[1] > Cemetery.W, "ghost from ${start[0].x} to ${end[0].x}")
        assertTrue(start[0].alpha < 0.05 && end[0].alpha < 0.05)
        assertTrue(start[0].size < 100, "a passing ghost is small")
    }

    @Test
    fun skeletonsRiseAtANearGraveWalkOffTheRoomAndNeverFade() {
        val graves = Cemetery.graves(seed, 2, world)
        val every = Cemetery.skeletonEvery(2, world)
        val dur = Cemetery.skeletonS(world)
        assertTrue(dur < 0.3 * every, "Events.active needs the event under 0.3 x the period")
        var checked = 0
        for (slot in 0L until 20L) {
            val e = Events.inSlot(seed, Cemetery.KIND_SKELETON, every, slot)
            val s0 = Cemetery.skeletons(seed, 2, e.startS + 0.2, world, graves).firstOrNull { it.x in 0.0..Cemetery.W } ?: continue
            assertEquals(Cemetery.Act.RISE, s0.act)
            assertTrue(s0.depth >= Cemetery.NEAR, "rises far away: $s0")
            assertEquals(s0.groundY, s0.footY, 1e-9) // the clip carries the climb
            assertTrue(s0.frame < 0, "the earth stirs before the hand comes out: $s0")
            // Never at a stone's depth on its way (it would look walked through).
            val onRoute = graves.filter { it.kind != Cemetery.Kind.TREE && (it.x - s0.x) * s0.dir > -0.3 * s0.height }
            assertTrue(onRoute.none { kotlin.math.abs(it.depth - s0.depth) < Cemetery.ROUTE_GAP - 1e-9 }, "a stone at its depth on its route: $s0")
            // The strip ends on the walk's first pose, where the walk starts: no jump.
            val up = Cemetery.skeletons(seed, 2, e.startS + Cemetery.RISE_S - 1e-3, world, graves).first { kotlin.math.abs(it.groundY - s0.groundY) < 1e-9 }
            val off = Cemetery.skeletons(seed, 2, e.startS + Cemetery.RISE_S + 1e-3, world, graves).first { kotlin.math.abs(it.groundY - s0.groundY) < 1e-9 }
            assertEquals(1.0, up.frame, 1e-3)
            assertEquals(Cemetery.Act.WALK, off.act)
            assertEquals(up.x, off.x, 0.5)
            assertEquals(s0.x, off.holeX, 1e-9)
            // Every moment it is shown it is fully opaque, and it walks to the nearer end of the room.
            var last: Cemetery.Skeleton? = null
            var t = e.startS + 0.2
            while (t < e.startS + dur) {
                val s = Cemetery.skeletons(seed, 2, t, world, graves).firstOrNull { kotlin.math.abs(it.groundY - s0.groundY) < 1e-9 }
                if (s != null) { assertEquals(1.0, s.alpha); last = s }
                t += 0.25
            }
            val end = assertNotNull(last)
            assertEquals(Cemetery.Act.WALK, end.act)
            assertTrue(end.x < 0.5 * end.height + 30 || end.x > world - 0.5 * end.height - 30, "last seen inside the room at x=${end.x}")
            assertTrue(Cemetery.skeletons(seed, 2, e.startS + dur - 0.01, world, graves).none { kotlin.math.abs(it.groundY - s0.groundY) < 1e-9 },
                "still there when the event ends")
            checked++
        }
        assertTrue(checked >= 2, "too few skeletons on wall 0 to check ($checked)")
        assertTrue(Cemetery.skeletons(seed, 0, 100.0, world, graves).isEmpty())
    }

    @Test
    fun spriteIndexParsesAndRejectsBadLines() {
        val bad = ArrayList<Int>()
        val s = CemeterySprites.parse("""
            # id kind w h anchorX anchorY frames cols file licence
            stone_a headstone 300 360 0.5 0.98 1 1 stone_a.webp CC0
            skel_r skel_rise 200 300 0.5 0.97 16 8 skel_r.webp CC-BY
            emerge skel_emerge 220 420 0.4 0.8 48 8 emerge.webp emerge_n.webp CC-BY
            plain headstone 300 360 0.5 0.98 1 1 plain.webp - CC0
            oops unicorn 1 1 0.5 0.5 1 1 x.webp CC0
            short line
        """.trimIndent()) { n, _ -> bad += n }
        assertEquals(listOf("stone_a", "skel_r", "emerge", "plain"), s.map { it.id })
        assertEquals(2, s[1].rows)
        assertEquals("emerge_n.webp", s[2].normal)
        assertEquals("CC-BY", s[2].licence)
        assertNull(s[3].normal)
        assertNull(s[0].normal)
        assertEquals(2, bad.size)
        assertEquals("stone_a", CemeterySprites.pick(s, "cross", 0.3, "headstone")?.id)
        assertNull(CemeterySprites.pick(s, "tree", 0.3))
    }

    /** The shipped library (when there is one): readable, inside the budget, every file licensed. */
    @Test
    fun shippedSpritesFitTheBudgetAndAreLicensed() {
        val dir = File("../agent/src/main/assets/cemetery")
        val index = File(dir, "index.txt")
        if (!index.isFile) return // no art yet: everything is drawn
        val bad = ArrayList<String>()
        val sprites = CemeterySprites.parse(index.readText()) { n, l -> bad += "$n: $l" }
        assertTrue(bad.isEmpty(), "unreadable lines: $bad")
        val lic = File(dir, "LICENCES.json").readText()
        var total = 0L
        for (s in sprites) {
            s.normal?.let { n -> assertTrue(File(dir, n).isFile, "missing normal atlas $n") }
            val f = File(dir, s.file)
            assertTrue(f.isFile, "missing ${s.file}")
            assertTrue(f.length() <= CemeterySprites.MAX_FILE_BYTES, "${s.file} is ${f.length()} bytes")
            assertTrue(s.kind == "ground" || (s.anchorX in 0.0..1.0 && s.anchorY in 0.05..1.0), "anchor out of range: $s")
            assertTrue(s.licence == "CC0" || s.licence == "CC-BY", "licence ${s.licence}: $s")
            val block = Regex("\"${Regex.escape(s.file)}\"\\s*:\\s*\\{([^}]*)}").find(lic)?.groupValues?.get(1)
            assertNotNull(block, "no LICENCES.json entry for ${s.file}")
            assertEquals(s.licence, Regex("\"licence\"\\s*:\\s*\"([^\"]+)\"").find(block)?.groupValues?.get(1))
            assertTrue(Regex("\"source\"\\s*:\\s*\"[^\"]+\"").containsMatchIn(block), "no source for ${s.file}")
        }
        dir.listFiles()!!.forEach { total += it.length() }
        assertTrue(total <= CemeterySprites.MAX_TOTAL_BYTES, "cemetery art is $total bytes")
    }
}
