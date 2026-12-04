package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.remote.Layout
import io.github.bogdanr.polyorama.core.remote.Msg
import io.github.bogdanr.polyorama.core.remote.MsgCodec
import io.github.bogdanr.polyorama.core.remote.Nav
import io.github.bogdanr.polyorama.core.remote.Overlay
import io.github.bogdanr.polyorama.core.remote.Press
import io.github.bogdanr.polyorama.core.remote.RemoteNode
import io.github.bogdanr.polyorama.core.remote.UiState
import io.github.bogdanr.polyorama.core.remote.Effect
import io.github.bogdanr.polyorama.core.scene.Cemetery
import io.github.bogdanr.polyorama.core.scene.DeadTree
import io.github.bogdanr.polyorama.core.scene.Events
import io.github.bogdanr.polyorama.core.scene.Ghosts
import io.github.bogdanr.polyorama.core.scene.Scenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SceneEventsTest {
    @Test
    fun eventsAreDeterministicOnePerSlotAndNeverBunched() {
        val a = Events.between(42, 1, 50.0, 0.0, 3600.0)
        assertEquals(a, Events.between(42, 1, 50.0, 0.0, 3600.0))
        assertEquals(72, a.size)
        a.zipWithNext().forEach { (x, y) -> assertTrue(y.startS - x.startS >= 0.3 * 50.0 - 1e-9) }
        assertTrue(Events.between(43, 1, 50.0, 0.0, 3600.0) != a) // another seed, other times
        assertTrue(Events.between(42, 1, 0.0, 0.0, 3600.0).isEmpty()) // "never"
    }

    @Test
    fun activeFindsTheRunningEventOnEveryWallAlike() {
        val e = Events.between(7, 1, 150.0, 0.0, 1000.0).first()
        assertEquals(e, Events.active(7, 1, 150.0, 12.0, e.startS + 0.01))
        assertEquals(e, Events.active(7, 1, 150.0, 12.0, e.startS + 11.9))
        assertNull(Events.active(7, 1, 150.0, 12.0, e.startS + 12.1))
        assertNull(Events.active(7, 1, 150.0, 12.0, e.startS - 0.01))
    }
}

class GhostsTest {
    private val world = 3 * Ghosts.WALL_W

    @Test
    fun raisingTheCountKeepsTheGhostsAlreadyThere() {
        for (t in listOf(0.0, 17.3, 600.0, 86_400.5)) {
            val two = Ghosts.poses(99, 2, t, world, 0.0, passes = 0)
            val five = Ghosts.poses(99, 5, t, world, 0.0, passes = 0)
            assertEquals(Ghosts.population(2, world), two.size)
            assertEquals(Ghosts.population(5, world), five.size)
            assertEquals(two, five.take(two.size))
        }
    }

    /** The count is per wall: one wall shows about that many, whatever the number of walls. */
    @Test
    fun countIsGhostsPerWall() {
        for (walls in 1..5) {
            val w = walls * Ghosts.WALL_W
            assertTrue(Ghosts.population(5, w) <= Ghosts.MAX_POPULATION)
            for (count in 1..Ghosts.MAX) {
                var seen = 0.0
                var n = 0
                var t = 0.0
                while (t < 7200) {
                    for (g in Ghosts.poses(11, count, t, w, 0.5, passes = 0)) if (g.alpha > 0.3 && g.x >= 0 && g.x < Ghosts.WALL_W) seen++
                    n++
                    t += 2.0
                }
                val mean = seen / n
                assertTrue(mean > 0.6 * count && mean < 1.4 * count, "walls=$walls count=$count: $mean per wall")
            }
        }
    }

    @Test
    fun ghostsDriftAcrossEveryWallAndStayInTheWorld() {
        val walls = BooleanArray(3)
        var t = 0.0
        while (t < 3600) {
            for (g in Ghosts.poses(5, 5, t, world, 1.0, passes = 0)) {
                assertTrue(g.x > -Ghosts.MARGIN - 100 && g.x < world + Ghosts.MARGIN + 100, "x=${g.x}")
                assertTrue(g.y > 0 && g.y < Ghosts.WALL_H, "y=${g.y}")
                assertTrue(g.alpha in 0.0..1.0)
                if (g.alpha > 0.3 && g.x in 0.0..world - 1) walls[(g.x / Ghosts.WALL_W).toInt()] = true
            }
            t += 1.0
        }
        assertTrue(walls.all { it }, "every wall sees a ghost within an hour")
    }

    @Test
    fun aPassCrossesTheWholeRoomOnlyWhenEnabled() {
        val e = Events.between(3, Ghosts.KIND_PASS, Ghosts.PASS_EVERY_S[2], 0.0, 600.0).first()
        val start = Ghosts.pass(3, 2, e.startS + 0.01, world)!!
        val end = Ghosts.pass(3, 2, e.startS + Ghosts.PASS_S - 0.01, world)!!
        assertTrue(minOf(start.x, end.x) < 0 && maxOf(start.x, end.x) > world)
        assertNull(Ghosts.pass(3, 0, e.startS + 1, world))
        assertEquals(Ghosts.population(2, world) + 1, Ghosts.poses(3, 2, e.startS + 1, world, 0.0, passes = 2).size)
    }
}

class SceneStateTest {
    private val layout = Layout.of(apps = listOf("system"))
    private val g = Scenes.GHOSTS
    private var t = 1000L
    private fun press(s: UiState, key: Key, repeat: Int = 0) = Nav.reduce(s, Press(0, 0, key, repeat, ++t), layout, 0, listOf(0))
    private val running = Nav.startScene(UiState().sanitized(layout), 0, g, emptyList(), seed = 77, t0Ms = 500)

    @Test
    fun startUsesDefaultsAndNormalizesStoredValues() {
        assertEquals(Overlay.SCENE, running.overlay)
        assertEquals(g.defaults(), running.params)
        assertEquals(listOf(1, 1, 0, 1, 1, 2), g.normalize(listOf(9, 1)))
        assertEquals("cute", g.option(running.params, "style"))
        assertEquals("2", g.option(running.params, "count"))
    }

    @Test
    fun theStripChangesSettingsOneStepPerPress() {
        // Strip closed: Up/Down are the scene's, never another mood's item (owner 2026-12-04).
        assertFalse(press(running, Key.UP).changed)
        assertNull(press(running, Key.DOWN).effect)
        var s = press(running, Key.OK).state
        assertEquals(0, s.strip)
        s = press(s, Key.UP).state
        assertEquals("scary", g.option(s.params, "style"))
        s = press(s, Key.RIGHT).state
        s = press(s, Key.UP).state
        assertEquals("3", g.option(s.params, "count"))
        assertFalse(press(s, Key.UP, repeat = 1).changed) // held key: no run-through
        s = press(s, Key.RIGHT).state
        s = press(s, Key.UP).state
        assertEquals("curious", g.option(s.params, "boldness"))
        assertFalse(press(s, Key.UP).changed) // clamped at the last option
        s = press(s, Key.BACK).state
        assertEquals(-1 to Overlay.SCENE, s.strip to s.overlay) // Back closes the strip first
        s = press(s, Key.BACK).state
        assertEquals(Overlay.SCENE to true, s.overlay to s.menu) // the menu opens over the running scene
        assertEquals("ghosts" to 77L, s.scene to s.seed)
        assertTrue(press(running, Key.HOME).state.menu)
        assertEquals(Overlay.MENU, press(running.copy(scene = "gone"), Key.OK).state.overlay)
    }

    @Test
    fun codecCarriesTheSceneAndReadsTheOldFormat() {
        val s = running.copy(rev = 4, writer = 1, params = listOf(1, 3, 1, 2, 0), strip = 2)
        assertEquals(Msg.StateMsg(1, s), MsgCodec.decode(MsgCodec.encode(Msg.StateMsg(1, s))))
        // A peer on the previous build: no scene fields.
        val old = MsgCodec.decode("HY3 S 2 5 2 1 0,0,0 MENU 0 - 0 1 0 -1")
        assertNotNull(old)
        assertEquals("" to -1, (old as Msg.StateMsg).state.scene to old.state.strip)
    }

    @Test
    fun anyWallCanStartAScenAndEveryWallConverges() {
        val nodes = (0..2).map { RemoteNode(it, layout) }
        var now = 10_000L
        repeat(2) { for (a in nodes) for (m in a.tick(now).send) for (b in nodes) b.receive(m, now) }
        // Wall 2 is not the active wall (the centre is): the API starts the scene there.
        assertFalse(nodes[2].isActive(now))
        val out = nodes[2].startScene(g, listOf(1, 4), seed = 5, nowMs = now)
        for (m in out.send) for (b in nodes) b.receive(m, now)
        for (n in nodes) assertEquals(Triple(Overlay.SCENE, "ghosts", listOf(1, 4, 0, 1, 1, 2)), Triple(n.state.overlay, n.state.scene, n.state.params))
        now += 100
        val set = nodes[0].setSceneParams(g, listOf(0, 0, 1, 2, 2), 1_000L)
        for (m in set.send) for (b in nodes) b.receive(m, now)
        assertTrue(nodes.all { it.state.params == listOf(0, 0, 1, 2, 2, 2) })
        val stop = nodes[1].stopScene()
        for (m in stop.send) for (b in nodes) b.receive(m, now)
        assertTrue(nodes.all { it.state.overlay == Overlay.MENU })
    }

    @Test
    fun leftRightWithTheStripClosedNeverSwitchScenes() {
        // Owner 2026-11-11: the scene changes only from the menu; alone, the arrows do nothing.
        val r = press(running, Key.RIGHT)
        assertNull(r.effect)
        assertFalse(r.changed)
        assertEquals(Scenes.CEMETERY, Scenes.step("ghosts", 1))
        assertEquals(Scenes.all.last(), Scenes.step("ghosts", -1)) // wraps past the end
        assertEquals(Scenes.GHOSTS, Scenes.step("gone", 1))
        val open = press(running, Key.OK).state
        assertNull(press(open, Key.RIGHT).effect) // strip open: arrows pick a setting
    }
}

class CemeteryTest {
    private val world = 3 * Cemetery.W

    @Test
    fun moreGravesAddGravesAndNeverMoveTheOthers() {
        val few = Cemetery.graves(9, 0, world).toSet()
        val normal = Cemetery.graves(9, 1, world).toSet()
        val many = Cemetery.graves(9, 2, world).toSet()
        assertTrue(normal.containsAll(few) && many.containsAll(normal))
        assertTrue(few.size < normal.size && normal.size < many.size)
        val graves = many.filter { it.kind != Cemetery.Kind.TREE }
        for (w in 0 until 3) assertTrue(graves.count { it.x >= w * Cemetery.W && it.x < (w + 1) * Cemetery.W } >= 8, "wall $w")
        for (g in many) {
            assertTrue(g.y > Cemetery.crest(9, g.x) && g.y <= Cemetery.H, "on the ground: $g")
            assertTrue(g.x in 0.0..world)
        }
        assertEquals(Cemetery.graves(9, 1, world), Cemetery.graves(9, 1, world)) // every wall computes the same room
    }

    @Test
    fun theLanternWalksTheWholeRoomOnTheGround() {
        val xs = (0 until 2000).map { Cemetery.lantern(4, it * 0.5, world) }
        assertTrue(xs.minOf { it.x } < Cemetery.W && xs.maxOf { it.x } > 2 * Cemetery.W)
        for (l in xs) {
            assertTrue(l.y > Cemetery.crest(4, l.x) - 60 && l.y < Cemetery.H, "$l")
            assertTrue(l.light in 0.3..1.0)
        }
        // Smooth: never more than a few px per frame at 20 fps.
        for (i in 1 until xs.size) assertTrue(kotlin.math.abs(xs[i].x - xs[i - 1].x) < 40.0)
    }

    @Test
    fun crowsCrossTheRoomRarelyAndOftenMoreOften() {
        assertTrue(Cemetery.crows(1, 0, 100.0, world).isEmpty())
        val rate = { level: Int -> (0 until 3600).count { Cemetery.crows(1, level, it.toDouble(), world).isNotEmpty() } }
        val rare = rate(1)
        val often = rate(2)
        assertTrue(rare in 200..800 && often > 2 * rare, "rare $rare often $often")
        // A flock flies in from beyond one end and leaves beyond the other.
        val e = Events.between(1, Cemetery.KIND_CROWS, Cemetery.CROWS_EVERY_S[1], 0.0, 3600.0).first()
        val start = Cemetery.crows(1, 1, e.startS + 0.01, world)
        val end = Cemetery.crows(1, 1, e.startS + Cemetery.CROWS_S - 0.01, world)
        assertTrue(start.all { it.x < 0 || it.x > world } && end.all { it.x < 0 || it.x > world })
    }

    @Test
    fun starsStayInTheirWallAndClearOfTheMoon() {
        val (mx, my, mr) = Cemetery.moon(world)
        for (w in 0 until 3) for ((x, y, b) in Cemetery.stars(5, w, world)) {
            assertTrue(x >= w * Cemetery.W && x < (w + 1) * Cemetery.W && y < Cemetery.H * 0.5 && b in 0.0..1.0)
            assertTrue((x - mx) * (x - mx) + (y - my) * (y - my) > mr * mr * 9)
        }
    }
}

class WindTest {
    private val world = 3 * Cemetery.W

    @Test
    fun calmIsStillAndWindIsDeterministicBoundedAndSmooth() {
        for (t in 0 until 600) assertEquals(0.0, Cemetery.wind(3, 0, t.toDouble(), 500.0, world))
        for (level in 1..2) {
            var prev = Cemetery.wind(3, level, 0.0, 700.0, world)
            for (i in 1..20000) {
                val t = i * 0.05 // 20 fps for 1000 s
                val w = Cemetery.wind(3, level, t, 700.0, world)
                assertEquals(w, Cemetery.wind(3, level, t, 700.0, world))
                assertTrue(w in 0.0..1.0)
                assertTrue(kotlin.math.abs(w - prev) < 0.05, "jump at $t: $prev -> $w")
                prev = w
            }
            // Continuous across a wall seam too (both walls compute the same value there).
            assertTrue(kotlin.math.abs(Cemetery.wind(3, level, 50.0, Cemetery.W - 0.5, world) - Cemetery.wind(3, level, 50.0, Cemetery.W + 0.5, world)) < 1e-3)
        }
    }

    @Test
    fun aGustTravelsDownwindFromWallToWall() {
        val seed = 11L
        val dir = Cemetery.windDir(seed)
        val up = if (dir > 0) 1.0 else world - 1.0
        val down = if (dir > 0) world - 1.0 else 1.0
        val e = Events.between(seed, Cemetery.KIND_GUST, Cemetery.GUST_EVERY_S[2], 0.0, 3600.0).first()
        fun peak(x: Double): Double {
            var best = -1.0; var at = 0.0
            var t = e.startS
            while (t < e.startS + Cemetery.GUST_S + world / Cemetery.GUST_SPEED + 1) {
                val g = Cemetery.gust(seed, 2, t, x, world)
                if (g > best) { best = g; at = t }
                t += 0.02
            }
            assertTrue(best > 0.3, "a real gust at $x")
            return at
        }
        val lag = peak(down) - peak(up)
        assertEquals((world - 2) / Cemetery.GUST_SPEED, lag, 0.3)
        // Gusty blows more often than breeze; calm never.
        val count = { level: Int -> (0 until 3600).count { Cemetery.gust(seed, level, it.toDouble(), 640.0, world) > 0 } }
        assertEquals(0, count(0))
        assertTrue(count(2) > 2 * count(1) && count(1) > 0, "breeze ${count(1)} gusty ${count(2)}")
    }

    @Test
    fun gustActiveAgreesWithTheGustItself() {
        for (wall in 0 until 3) {
            val x0 = wall * Cemetery.W
            val x1 = x0 + Cemetery.W
            for (i in 0 until 3600) {
                val t = i * 1.0
                val blowing = (0..16).any { k -> Cemetery.gust(5, 2, t, x0 + k * Cemetery.W / 16, world) > 0 }
                if (blowing) assertTrue(Cemetery.gustActive(5, 2, t, x0, x1, world), "wall $wall t $t")
            }
        }
        assertFalse(Cemetery.gustActive(5, 0, 100.0, 0.0, world, world))
    }
}

class DeadTreeTest {
    private val variants = (0 until 30).map { (it + 0.5) / 30 }

    @Test
    fun theSameVariantIsTheSameTreeAndVariantsDiffer() {
        val a = variants.map { DeadTree.grow(it) }
        assertEquals(a, variants.map { DeadTree.grow(it) })
        assertEquals(a.size, a.map { it.segs }.toSet().size)
        assertEquals(DeadTree.Type.values().toSet(), a.map { it.type }.toSet())
    }

    @Test
    fun everyTreeStaysInItsBoundsAndBudget() {
        for (v in variants) {
            val t = DeadTree.grow(v)
            assertTrue(t.segs.size in 40..DeadTree.MAX_SEGS, "$v: ${t.segs.size} pieces")
            for (s in t.segs) {
                for ((x, y, r) in listOf(Triple(s.ax, s.ay, s.ra), Triple(s.bx, s.by, s.rb))) {
                    assertTrue(kotlin.math.abs(x) + r <= DeadTree.HALF_W + 1e-9, "$v x: $s")
                    assertTrue(y + r <= DeadTree.TOP + 1e-9 && y >= DeadTree.BOTTOM - 1e-9, "$v y: $s")
                }
            }
        }
    }

    @Test
    fun treesTaperRootsSinkAndOnlyTheCrownSways() {
        for (v in variants) {
            val t = DeadTree.grow(v)
            val trunkR = t.segs.filter { it.level == 0 }.maxOf { it.ra }
            assertTrue(t.segs.all { it.ra <= trunkR + 1e-12 }, "$v: the trunk is the thickest")
            for (s in t.segs) {
                assertTrue(s.rb <= s.ra + 1e-12, "$v: pieces never thicken: $s")
                assertTrue(s.wb >= s.wa - 1e-12 && s.wa in 0.0..1.0 && s.wb in 0.0..1.0, "$v: bend grows outwards: $s")
            }
            val roots = t.segs.filter { it.level < 0 }
            assertTrue(roots.isNotEmpty() && roots.all { it.wa == 0.0 && it.wb == 0.0 }, "$v: roots never sway")
            // Every root's last piece ends below the base (in the hill).
            assertTrue(roots.count { it.by < 0 } >= 3, "$v: roots grip the ground")
            // Base still, tips free.
            assertEquals(0.0, t.segs.first().wa)
            assertTrue(t.segs.maxOf { it.wb } > 0.99)
            // Crooked, not sticks: limbs change direction along their length.
            val angles = t.segs.filter { it.level >= 1 }.map { kotlin.math.atan2(it.bx - it.ax, it.by - it.ay) }
            assertTrue(angles.zipWithNext().count { (a, b) -> kotlin.math.abs(a - b) > 0.05 } > angles.size / 3, "$v: crooked")
        }
    }
}
