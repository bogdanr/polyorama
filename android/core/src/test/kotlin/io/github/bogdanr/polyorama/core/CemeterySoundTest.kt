package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.scene.Cemetery
import io.github.bogdanr.polyorama.core.scene.CemeterySound
import io.github.bogdanr.polyorama.core.scene.Events
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Plan cimitir-trees-sound v2, S1.2. */
class CemeterySoundTest {
    private val seed = 4242L
    private val walls = 3
    private val worldW = walls * Cemetery.W

    private fun mix(wall: Int, t: Double, sound: Int = 2, crows: Int = 2, wind: Int = 2) =
        CemeterySound.mix(seed, sound, crows, wind, true, wall, walls, t)

    /** Start times of the first flocks after 0 (crows often). */
    private fun flocks(n: Int) = Events.between(seed, Cemetery.KIND_CROWS, Cemetery.CROWS_EVERY_S[2], 0.0, 1e5).take(n)

    @Test fun sameInputsSameOutput() {
        for (t in listOf(0.0, 12.3, 777.7, 4000.25)) for (w in 0 until walls) assertEquals(mix(w, t), mix(w, t))
    }

    @Test fun soundOffGivesNothing() {
        for (t in generateSequence(0.0) { it + 3.7 }.take(500)) for (w in 0 until walls) {
            val m = mix(w, t, sound = 0)
            assertEquals(0.0, m.level); assertTrue(m.shots.isEmpty()); assertEquals(0.0, m.lantern)
        }
    }

    @Test fun sharesOfNeighboursAddUp() {
        var x = -500.0
        while (x < worldW + 500) {
            val sum = (0 until walls).sumOf { CemeterySound.wallShare(x, it, walls, 40.0) }
            assertEquals(1.0, sum, 1e-9, "x=$x")
            x += 3.3
        }
    }

    @Test fun cawPlaysOnTheWallUnderItsCrow() {
        var seen = 0
        for (e in flocks(6)) {
            var t = e.startS
            while (t < e.startS + Cemetery.CROWS_S) {
                val flock = Cemetery.crows(seed, 2, t, worldW)
                for (w in 0 until walls) for (s in mix(w, t).shots.filter { it.kind == CemeterySound.Kind.CAW }) {
                    val caw = CemeterySound.caws(seed, e, flock.size)[(s.id - e.slot * 16).toInt()]
                    val x = flock[caw.crow].x
                    val band = CemeterySound.crowBand(worldW)
                    val left = w * Cemetery.W - band / 2
                    val right = (w + 1) * Cemetery.W + band / 2
                    val inside = (w == 0 || x >= left) && (w == walls - 1 || x <= right)
                    assertTrue(inside, "caw on wall $w, crow at $x")
                    seen++
                }
                t += 0.01
            }
        }
        assertTrue(seen > 100, "caws heard: $seen")
    }

    @Test fun hopsAreShort() {
        for (e in flocks(8)) {
            val ids = HashMap<Long, Int>() // caw id -> 10 ms steps heard on two walls
            var t = e.startS
            while (t < e.startS + Cemetery.CROWS_S) {
                val on = HashMap<Long, Int>()
                for (w in 0 until walls) for (s in mix(w, t).shots) if (s.kind == CemeterySound.Kind.CAW) on.merge(s.id, 1, Int::plus)
                for ((id, n) in on) if (n >= 2) ids.merge(id, 1, Int::plus)
                t += 0.01
            }
            for ((id, steps) in ids) assertTrue(steps * 0.01 <= 0.1 + 1e-9, "caw $id on two walls for ${steps * 10} ms")
        }
    }

    @Test fun bellOnlyFromItsWall() {
        val bw = CemeterySound.bellWall(seed, walls)
        var rung = 0
        var t = 0.0
        while (t < 3000) {
            for (w in 0 until walls) {
                val bells = mix(w, t).shots.count { it.kind == CemeterySound.Kind.BELL }
                if (w != bw) assertEquals(0, bells, "bell on wall $w at $t")
                else rung += bells
            }
            t += 0.5
        }
        assertTrue(rung > 0)
    }

    @Test fun windBedsFollowTheWindAndDifferPerWall() {
        val tones = (0 until walls).map { CemeterySound.bedTone(seed, it) }
        assertEquals(walls, tones.distinct().size)
        var t = 0.0
        var differ = 0
        while (t < 600) {
            val beds = (0 until walls).map { w ->
                val m = mix(w, t)
                val wind = Cemetery.wind(seed, 2, t, (w + 0.5) * Cemetery.W, worldW)
                assertEquals(CemeterySound.bed(wind, 2), m.wind, 1e-12)
                assertEquals(wind, m.bright, 1e-12)
                m.wind
            }
            if (abs(beds[0] - beds[walls - 1]) > 0.05) differ++
            t += 1.0
        }
        assertTrue(differ > 0, "a gust should reach the walls at different times")
    }

    /** Owner, 2026-10-13: calm means no wind sound at all (the fans are noise enough). */
    @Test fun calmHasNoWindBed() {
        var t = 0.0
        while (t < 2000) {
            for (w in 0 until walls) for (s in 1..3) assertEquals(0.0, mix(w, t, sound = s, wind = 0).wind, "t=$t")
            assertTrue(mix(0, t, wind = 1).wind > 0.0)
            t += 0.7
        }
    }
}
