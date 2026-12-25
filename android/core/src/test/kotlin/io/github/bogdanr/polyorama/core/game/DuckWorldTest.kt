package io.github.bogdanr.polyorama.core.game

import io.github.bogdanr.polyorama.core.game.duck.DuckLevel
import io.github.bogdanr.polyorama.core.game.duck.DuckOthers
import io.github.bogdanr.polyorama.core.game.duck.DuckSounds
import io.github.bogdanr.polyorama.core.game.duck.DuckWorld
import io.github.bogdanr.polyorama.core.game.duck.DuckWorld.Mode
import io.github.bogdanr.polyorama.core.game.duck.DuckWorld.Near
import io.github.bogdanr.polyorama.core.game.duck.DuckWorld.Throw
import io.github.bogdanr.polyorama.core.game.duck.DuckShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class DuckWorldTest {
    private fun world(l: DuckLevel, seed: Int = 1) = DuckWorld(3.77, 2.26, seed = seed).also { it.level = l }
    private fun DuckWorld.run(s: Double, each: () -> Unit = {}) { repeat((s * 60).toInt()) { step(1 / 60.0); each() } }
    private fun DuckWorld.until(max: Double = 30.0, ok: () -> Boolean): Boolean { repeat((max * 60).toInt()) { if (ok()) return true; step(1 / 60.0) }; return ok() }

    @Test fun aHitOnTheLogGivesAFeatherAndAScolding() {
        val d = world(DuckLevel.LOG); d.run(1.0)
        assertEquals(Mode.SIT, d.mode)
        val x0 = d.x
        assertEquals(Throw.HIT, d.ball(d.x, d.y + 0.12))
        assertEquals(1, d.feathers)
        assertEquals(Mode.TUMBLE, d.mode)
        assertTrue(d.until { d.mode == Mode.GRUMPY && d.hat })
        assertTrue(d.until { d.mode == Mode.SIT })
        assertTrue("the other side: $x0 -> ${d.x}", (d.x < 3.77 / 2) != (x0 < 3.77 / 2))
        assertFalse(d.hat)
    }

    @Test fun onThePondItDivesOnlyWhenItWatches() {
        val d = world(DuckLevel.POND)
        assertTrue(d.until { d.mode == Mode.SWIM && d.watching })
        d.coming(d.x, d.y + 0.15, 0.3); d.run(0.3)
        assertTrue(d.until(0.5) { d.mode == Mode.UNDER })
        assertEquals(Throw.MISS, d.ball(d.x, d.water + 0.15))
        assertTrue(d.until { d.mode == Mode.SWIM && !d.watching && d.mood != DuckWorld.Mood.WATCH })
        d.coming(d.x, d.y + 0.15, 0.3); d.run(0.2)
        assertEquals(Throw.HIT, d.ball(d.x, d.y + 0.12))
    }

    @Test fun onThePondItComesAndGoes() {
        for (seed in 1..20) {
            val d = world(DuckLevel.POND, seed); var there = 0; var n = 0; var shows = 0; var was = false
            d.run(120.0) { n++; if (d.there) { there++; if (!was) shows++ }; was = d.there }
            assertTrue("$seed: there ${there * 100 / n} %", there * 100 / n in 60..90)
            assertTrue("$seed: $shows times in 2 min", shows in 11..26)
        }
    }

    @Test fun itStaysInThePictureAndUnderTheTop() {
        for (l in DuckLevel.values()) for (seed in 1..10) {
            val d = world(l, seed); val r = Random(seed)
            d.run(180.0) {
                if (r.nextInt(150) == 0) d.ball(d.x + r.nextDouble(-0.4, 0.4), d.y + r.nextDouble(0.0, 0.3))
                if (d.there && d.mode != Mode.FLY) assertTrue("$l ${d.mode} ${d.x}", d.x in 0.2..3.57)
                assertTrue("$l ${d.y}", d.y < d.top + 0.9)
                assertTrue(d.bits.size < 200)
            }
            assertTrue(d.take().isNotEmpty())
        }
    }

    @Test fun tenFeathersMakeItSlyer() {
        val d = world(DuckLevel.LOG)
        repeat(10) { assertTrue(d.until { d.mode == Mode.SIT }); assertEquals(Throw.HIT, d.ball(d.x, d.y + 0.12)) }
        assertTrue(d.until { d.level == DuckLevel.POND })
        assertEquals(0, d.feathers); assertEquals(0, d.score)
        val run = d.lastRun!!
        assertTrue("${run.points} points in ${run.seconds} s", run.isRecord && run.points in 100..450 && run.seconds > 10)
        assertEquals(run.points, d.records[0])
        assertTrue(d.until { d.mode == Mode.SWIM })
    }

    /** Someone whose throws land within [sd] m (one sigma) ends near six hits in ten, a child as well as a good thrower. */
    @Test fun itSettlesAtSixInTen() {
        for (sd in listOf(0.17, 0.21, 0.26)) {
            val r = java.util.Random(5); var hits = 0; var n = 0
            val d = world(DuckLevel.LOG)
            repeat(400) { k ->
                assertTrue(d.until { d.level = DuckLevel.LOG; d.mode == Mode.SIT })
                val hit = d.ball(d.x + r.nextGaussian() * sd, d.y + 0.15 * d.size + r.nextGaussian() * sd) == Throw.HIT
                if (k >= 60) { n++; if (hit) hits++ }
                d.run(0.5)
            }
            println("sd $sd: ${hits * 100 / n} % of $n, size ${d.size}")
            assertTrue("sd $sd: ${hits * 100 / n} %", hits * 100 / n in 50..70)
        }
    }

    @Test fun quickHitsAreWorthMore() {
        val d = world(DuckLevel.LOG); d.run(1.0)
        d.ball(d.x, d.y + 0.06); assertEquals(10, d.score); assertEquals(1, d.mult)
        assertTrue(d.until { d.mode == Mode.GRUMPY && d.age > 0.1 })
        d.ball(d.x, d.y + 0.06); assertEquals(2, d.mult); assertEquals(30, d.score) // while it scolds
        assertTrue(d.until { d.mode == Mode.SIT }); d.ball(0.0, 2.0); assertEquals(1, d.mult)
        d.run(30.0); d.ball(d.x, d.y + 0.06); assertEquals("too late for more", 1, d.mult); assertEquals(40, d.score)
    }

    @Test fun itFleesFromWhoeverStandsAtTheWall() {
        for (l in listOf(DuckLevel.LOG, DuckLevel.POND)) {
            val d = world(l); assertTrue(d.until { d.mode == Mode.SIT || d.mode == Mode.SWIM })
            assertTrue(d.until { (d.mode == Mode.SIT || d.mode == Mode.SWIM) && Math.abs(d.x - 3.77 / 2) > 0.5 })
            val x0 = if (d.x < 3.77 / 2) 0.8 else 2.97 // beside it, towards the edge
            d.near(listOf(Near(x0, 1.0)))
            assertTrue(d.until(1.5) { !d.there })
            assertTrue("$l comes up elsewhere", d.until(6.0) { d.mode == Mode.SIT || d.mode == Mode.SWIM })
            assertTrue("$l $x0 -> ${d.x}", Math.abs(d.x - x0) > 0.8)
            // one on each side: it stays under until they are gone
            d.near(listOf(Near(1.0, 1.0), Near(2.7, 1.0))); assertTrue(d.until(5.0) { d.hiding })
            d.run(5.0); assertFalse(d.there)
            d.near(listOf(Near(1.0, 2.5))); assertTrue(d.until(3.0) { d.there })
            assertEquals(Throw.CLOSE, d.ball(d.x, d.y + 0.1, from = 1.6)); assertEquals(0, d.score)
        }
    }

    @Test fun aBallAsItDivesStillCounts() {
        val d = world(DuckLevel.POND, 4)
        assertTrue(d.until(30.0) { d.mode == Mode.DIVE && d.age > 0.25 })
        assertEquals(Throw.HIT, d.ball(d.x, d.water + 0.1))
        assertTrue(d.until(30.0) { d.mode == Mode.UNDER })
        assertEquals(Throw.MISS, d.ball(d.x, d.water + 0.1))
    }

    @Test fun theOthersCountToo() {
        val d = world(DuckLevel.POND, 3); val o = d.others
        assertTrue(d.until(60.0) { o.lings.isNotEmpty() && o.lings[0].x in 0.6..3.2 && Math.abs(o.lings[0].x - d.x) > 0.7 })
        assertEquals(Throw.DUCKLING, d.ball(o.lings[0].x, o.lingY + 0.06)); assertEquals("never under nothing", 0, d.score)
        assertEquals(Throw.FROG, d.ball(o.frogX, o.frogY + 0.08)); assertEquals(5, d.score)
        assertFalse(o.frogThere); d.run(6.5); assertTrue(o.frogThere)
        assertTrue(o.frogX > d.w / 2); assertTrue(DuckWorld(3.8, 2.1, frogLeft = true).others.frogX < 1.0, "where the Kinect sees less of the right, it sits at the left")
        assertTrue(d.until(60.0) { o.fly == DuckOthers.Fly.HOVER && Math.hypot(o.flyX - d.x, o.flyY - d.y) > 0.8 })
        assertEquals(Throw.DRAGONFLY, d.ball(o.flyX, o.flyY + 0.05)); assertEquals(35, d.score)
        // over the water, inside the picture, below what the Kinect sees; now and then still
        var still = 0
        d.run(240.0) { if (o.fly == DuckOthers.Fly.HOVER) { still++; assertTrue(o.flyX in 0.2..3.6 && o.flyY in d.water + 0.3..d.top) } }
        assertTrue("$still", still > 240 * 60 / 8)
    }

    @Test fun itNeverFallsTheSameWayTwice() {
        for (l in DuckLevel.values()) {
            val d = world(l, 5); val seen = ArrayList<DuckWorld.Fall>()
            repeat(9) {
                assertTrue(d.until { d.there && d.x in 0.5..3.2 && d.mode != Mode.GRUMPY && d.mode != Mode.RISE })
                assertEquals(Throw.HIT, d.ball(d.x, d.y + 0.05)); seen += d.fall
                assertTrue("$l ${d.fall}", d.until(4.0) { d.mode == Mode.GRUMPY && d.hat })
            }
            assertTrue(seen.zipWithNext().all { (a, b) -> a != b }); assertTrue(seen.toSet().size >= 3)
        }
    }

    @Test fun theBallCountsWhereTheDuckIsSeen() {
        val d = world(DuckLevel.LOG); d.run(1.0)
        // a duck that is a square of 40 cm above its feet
        d.shape = DuckShape().also { s -> for (n in listOf("swim0", "look1", "look2", "look3", "look4", "away", "preen0", "preen1")) s.add(n, -0.2, 0.2, 0.0, 0.4) { x, y -> x in -0.2..0.2 && y in 0.0..0.4 } }
        val s = d.size
        assertEquals(-0.2 * s - 0.103, d.away(d.x, d.y + 0.2 * s), 0.03)
        assertEquals(0.3 - 0.103, d.away(d.x - 0.2 * s - 0.3, d.y + 0.2 * s), 0.03)
        // swimming, it was elsewhere when the ball struck
        val p = world(DuckLevel.POND); assertTrue(p.until { p.mode == Mode.SWIM && Math.abs(p.vx) > 0.2 })
        assertEquals(p.away(p.x, p.y + 0.1), p.away(p.x - p.vx * 0.2, p.y + 0.1, ago = 0.2), 1e-9)
    }

    @Test fun theSoundsAreThere() {
        val dir = System.getProperty("duck.wav")
        for ((n, s) in listOf("quack" to DuckSounds.quack(), "scold" to DuckSounds.scold(), "laugh" to DuckSounds.laugh(), "splash" to DuckSounds.splash(),
            "plop" to DuckSounds.plop(), "surface" to DuckSounds.surface(), "hit" to DuckSounds.hit(), "thud" to DuckSounds.thud(), "flap" to DuckSounds.flap(), "peep" to DuckSounds.peep(), "croak" to DuckSounds.croak(), "buzz" to DuckSounds.buzz())) {
            assertTrue(n, s.maxOf { it.toInt() } > 10000)
            assertTrue("$n ends quietly", Math.abs(s.last().toInt()) < 2500)
        }
    }
}
