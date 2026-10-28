package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.scene.varmints.Appearance
import io.github.bogdanr.polyorama.core.scene.varmints.Motion
import io.github.bogdanr.polyorama.core.scene.varmints.Varmints
import io.github.bogdanr.polyorama.core.scene.varmints.VarmintsSchedule
import io.github.bogdanr.polyorama.core.scene.varmints.VarmintsSprites
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Owner, 2026-10-28: "the creatures just slide across the screen, the rat even goes backwards".
 * A creature must stop and go like an animal, never jump, never pop, and face where it goes.
 */
class VarmintsMotionTest {
    private val worldW = 3 * Varmints.WALL_W

    /** Samples one species' single appearances every [dt] s for [hours] and hands each to [f]. */
    private fun sample(id: String, dt: Double, hours: Double, f: (Double, List<Appearance>) -> Unit) {
        val allowed = listOf(Varmints.byId(id)!!)
        var t = 0.0
        while (t < hours * 3600.0) {
            f(t, VarmintsSchedule.appearances(3L, t, worldW, "rare", allowed, 1.0, lampOn = false))
            t += dt
        }
    }

    @Test
    fun trapezoidStartsStillAndArrives() {
        for (ramp in doubleArrayOf(0.12, 0.15, 0.3)) {
            assertEquals(0.0, Motion.trapezoid(0.0, ramp), 1e-12)
            assertEquals(1.0, Motion.trapezoid(1.0, ramp), 1e-12)
            assertEquals(0.0, Motion.trapezoidSpeed(0.0, ramp), 1e-12)
            assertEquals(0.0, Motion.trapezoidSpeed(1.0, ramp), 1e-12)
            var prev = 0.0
            for (i in 1..1000) {
                val d = Motion.trapezoid(i / 1000.0, ramp)
                assertTrue(d >= prev - 1e-12, "trapezoid goes backwards at ${i / 1000.0}")
                assertTrue(d - prev < 0.0025, "trapezoid jumps at ${i / 1000.0}")
                prev = d
            }
        }
    }

    /** A rat stops dead and bolts again, and never moves backwards or jumps while doing it. */
    @Test
    fun ratStopsAndGoes() {
        var stopped = 0
        var running = 0
        var prev: Appearance? = null
        val dt = 0.05
        sample("rat", dt, 1.0) { _, list ->
            val a = list.singleOrNull()
            if (a == null) { prev = null; return@sample }
            if (a.move == 0.0) stopped++
            if (a.move > 0.99) running++
            val p = prev
            if (p != null && p.flip == a.flip) {
                val step = (a.x - p.x) * a.flip
                assertTrue(step >= -1e-9, "the rat stepped backwards by $step px")
                // Peak speed of the trapezoid is cruise / (1 - ramp); allow for that.
                assertTrue(step <= 1.7 * a.sp.speed * a.size / 0.85 * dt + 1e-6, "the rat jumped $step px")
            }
            prev = a
        }
        assertTrue(stopped > 100, "the rat never stopped to sniff ($stopped frames)")
        assertTrue(running > 100, "the rat never ran ($running frames)")
    }

    /** Fading is the only way in or out: no animal's alpha jumps between two frames. */
    @Test
    fun noCreaturePopsInOrOut() {
        for (id in listOf("rat", "moth", "spider", "slug")) {
            val prev = HashMap<Long, Double>()
            sample(id, 0.1, 2.0) { t, list ->
                val now = list.associate { it.key to it.alpha }
                if (t > 0.0) {
                    for (k in prev.keys + now.keys) {
                        val a = prev[k] ?: 0.0
                        val b = now[k] ?: 0.0
                        assertTrue(abs(a - b) <= 0.1 / 0.8 + 1e-6, "$id popped (alpha $a -> $b) at t=$t")
                    }
                }
                prev.clear(); prev.putAll(now)
            }
        }
    }

    /** A moth flies nose first, and once landed it settles head up. */
    @Test
    fun mothFacesWhereItFliesAndRestsHeadUp() {
        var flying = 0
        var resting = 0
        sample("moth", 0.1, 2.0) { _, list ->
            for (a in list) {
                val travel = if (a.flip > 0) 0.0 else PI
                if (a.move > 0.9) {
                    val off = abs(Motion.turn(travel, a.heading, 1.0) - travel)
                    assertTrue(off < 1.2, "flying ${a.heading} rad, travelling $travel")
                    flying++
                }
                if (a.move == 0.0 && a.stillS > 1.0) {
                    assertEquals(PI / 2, a.heading, 1e-6, "a resting moth must be head up")
                    resting++
                }
            }
        }
        assertTrue(flying > 50 && resting > 50, "flying $flying, resting $resting")
    }

    /** The shipped creatures cross three walls well inside the schedule's look-back. */
    @Test
    fun shippedRoutesFitTheLookBack() {
        for (id in listOf("rat", "moth")) {
            val first = HashMap<Long, Double>()
            val last = HashMap<Long, Double>()
            sample(id, 0.5, 4.0) { t, list ->
                for (a in list) {
                    first.putIfAbsent(a.key, t)
                    last[a.key] = t
                }
            }
            val longest = first.keys.maxOf { last.getValue(it) - first.getValue(it) }
            assertTrue(longest in 8.0..VarmintsSchedule.MAX_ROUTE_S * 0.8, "$id: longest crossing $longest s")
        }
    }

    /**
     * Owner, 2026-10-28: "they should not pause at the edge of the screen, they might appear cut".
     * Whatever stands still (a sniffing rat, a resting moth, a spider on its thread, the lamp giant)
     * stands whole on one wall, at every size, on one wall or several.
     */
    @Test
    fun nothingStopsAcrossAWallEdge() {
        var still = 0
        for (walls in intArrayOf(1, 3)) {
            val w = walls * Varmints.WALL_W
            for (sizeMul in doubleArrayOf(1.0, 2.0)) {
                for (id in listOf("rat", "moth", "spider")) {
                    val allowed = listOf(Varmints.byId(id)!!)
                    var t = 0.0
                    while (t < 3 * 3600.0) {
                        for (a in VarmintsSchedule.appearances(4L, t, w, "busy", allowed, sizeMul)) {
                            if (a.move > 0.0 || a.alpha < 0.01) continue
                            // Off-screen (the entry and exit margins) is not cut, it is unseen.
                            if (a.x + 0.5 * a.size < 0.0 || a.x - 0.5 * a.size > w) continue
                            val edge = (0..walls).minOf { abs(a.x - it * Varmints.WALL_W) }
                            assertTrue(edge >= 0.5 * a.size,
                                "$id (x$sizeMul, $walls walls) stands still ${edge.toInt()} px from an edge, " +
                                    "body ${a.size.toInt()} px, at t=$t")
                            still++
                        }
                        t += 0.25
                    }
                }
            }
        }
        assertTrue(still > 1000, "too few still frames ($still) to mean anything")
    }

    @Test
    fun facingColumnParses() {
        val bad = ArrayList<Int>()
        val s = VarmintsSprites.parse(
            """
            a rat side 8 2 4 1 0.2 0.5 0.9 a.webp CC0 1 1.0 left
            b rat side 8 2 4 1 0.2 0.5 0.9 b.webp CC0 1 1.0 right
            c rat side 8 2 4 1 0.2 0.5 0.9 c.webp CC0
            d rat side 8 2 4 1 0.2 0.5 0.9 d.webp CC0 1 1.0 up
            """.trimIndent(),
        ) { line, _ -> bad += line }
        assertEquals(listOf(-1, 1, 1), s.map { it.facing })
        assertEquals(listOf(4), bad)
    }

    /** The street_rat scan renders nose-left: without this the rat walks backwards. */
    @Test
    fun shippedRatFacesLeft() {
        val sprites = VarmintsSprites.parse(File("../agent/src/main/assets/varmints/index.txt").readText())
        assertEquals(-1, VarmintsSprites.forSpecies(sprites, "rat")!!.facing)
    }
}
