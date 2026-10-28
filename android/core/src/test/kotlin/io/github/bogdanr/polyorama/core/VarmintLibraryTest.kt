package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.scene.Events
import io.github.bogdanr.polyorama.core.scene.varmints.Appearance
import io.github.bogdanr.polyorama.core.scene.varmints.Behaviour
import io.github.bogdanr.polyorama.core.scene.varmints.Creep
import io.github.bogdanr.polyorama.core.scene.varmints.Habitat
import io.github.bogdanr.polyorama.core.scene.varmints.Lamp
import io.github.bogdanr.polyorama.core.scene.varmints.Perturbation
import io.github.bogdanr.polyorama.core.scene.varmints.Plan
import io.github.bogdanr.polyorama.core.scene.varmints.PoseBuf
import io.github.bogdanr.polyorama.core.scene.varmints.Rig
import io.github.bogdanr.polyorama.core.scene.varmints.Secondary
import io.github.bogdanr.polyorama.core.scene.varmints.Varmints
import io.github.bogdanr.polyorama.core.scene.varmints.VarmintsSchedule
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 1.7 of the City Varmints plan: the library's invariants. Planted feet do not slide, the
 * schedule is deterministic and continuous across walls, the population and the cadence match
 * the settings, the creep/spider filters hold in both modes, and the lamp and behaviour models
 * are well behaved.
 *
 * These are the guarantees the renderer, the ambient scene and the game are built on, so they
 * are checked on the host (`:core:test`) and not on a wall.
 */
class VarmintLibraryTest {

    // --- Phase 1.2: planted feet ---------------------------------------------

    /** A planted foot must not slide: world position = distance travelled + its own offset. */
    @Test
    fun plantedFeetDoNotSlideForEveryGait() {
        for (stride in doubleArrayOf(0.26, 0.45, 0.80)) {
            for (stance in doubleArrayOf(0.50, 0.55, 0.60, 0.62, 0.70)) {
                val amp = stride * stance * 0.5
                var prev = Double.NaN
                for (i in 0..40) {
                    val c = (stance * 0.98) * i / 40.0 // inside the stance phase
                    val off = Rig.gait(c, stance, amp)[0]
                    val world = c * stride + off
                    if (!prev.isNaN()) {
                        assertTrue(abs(world - prev) < 1e-9,
                            "foot slid by ${world - prev} (stride $stride, stance $stance, cycle $c)")
                    }
                    prev = world
                }
                // and it does move during the swing
                val a = Rig.gait(stance + 0.05, stance, amp)[0]
                val b = Rig.gait(stance + 0.95 * (1.0 - stance), stance, amp)[0]
                assertTrue(b > a, "the swing must carry the foot forward (stance $stance)")
            }
        }
    }

    /** A foot is only ever lifted during the swing, never while it is planted. */
    @Test
    fun feetLiftOnlyDuringSwing() {
        val stance = 0.6
        val amp = 0.15
        for (i in 0..200) {
            val c = i / 200.0
            val lift = Rig.gait(c, stance, amp)[1]
            if (c < stance) assertEquals(0.0, lift, 1e-12, "planted foot lifted at $c")
            else assertTrue(lift >= 0.0 && lift <= 1.0, "lift $lift out of range at $c")
        }
    }

    // --- Phase 1.5: the schedule ---------------------------------------------

    @Test
    fun scheduleIsDeterministicAcrossWalls() {
        val allowed = Varmints.allowed(Creep.NIGHTMARE, spiders = true)
        for (t in doubleArrayOf(0.0, 37.5, 1234.5, 9999.25)) {
            val a = VarmintsSchedule.appearances(42L, t, 3840.0, "busy", allowed, 1.0)
            val b = VarmintsSchedule.appearances(42L, t, 3840.0, "busy", allowed, 1.0)
            assertEquals(a.size, b.size, "t=$t")
            for (i in a.indices) {
                assertEquals(a[i].sp.id, b[i].sp.id)
                assertEquals(a[i].x, b[i].x, 1e-12)
                assertEquals(a[i].y, b[i].y, 1e-12)
                assertEquals(a[i].size, b[i].size, 1e-12)
                assertEquals(a[i].alpha, b[i].alpha, 1e-12)
                assertEquals(a[i].thread, b[i].thread, 1e-12)
            }
        }
    }

    /**
     * Multi-wall: a creature that crosses a wall boundary (x = one wall width) moves by no more
     * than a creature length between two frames, so no wall sees a seam.
     *
     * One species at a time and the "rare" density, so at most one creature is on the strip and
     * the match between two samples is unambiguous (a swarm would put several of the same
     * species on the strip and the nearest match would be a different animal).
     */
    @Test
    fun creaturesCrossWallBoundariesWithoutSeam() {
        val worldW = 3 * Varmints.WALL_W
        val dt = 0.25
        // mouse/rat: floor walkers; spider: a wall crawler (neither is in the swarm pool, so at
        // most one is on the strip; the lamp event is off, it would add a second spider)
        for (id in listOf("mouse", "rat", "spider")) {
            val allowed = listOf(Varmints.byId(id)!!)
            var crossings = 0
            var t = 0.0
            while (t < 7200.0) {
                val a = VarmintsSchedule.appearances(11L, t, worldW, "rare", allowed, 1.0,
                    lampOn = false)
                val b = VarmintsSchedule.appearances(11L, t + dt, worldW, "rare", allowed, 1.0,
                    lampOn = false)
                for (p in a) {
                    // A stop-and-go crossing is long enough that two of one species can share
                    // the strip: follow the same animal by its key.
                    val q = b.firstOrNull { it.key == p.key }
                    if (q != null) {
                        val boundary = Varmints.WALL_W
                        if ((p.x - boundary) * (q.x - boundary) > 0.0) continue
                        val jump = abs(q.x - p.x)
                        assertTrue(jump <= 2.0 * max(p.size, q.size) + 1.0,
                            "$id jumped $jump px across the wall edge at t=$t")
                        crossings++
                    }
                }
                t += dt
            }
            assertTrue(crossings > 0, "$id never crossed a wall boundary in 2 hours")
        }
    }

    /** The population is stable: never a wall-filling swarm, and never an empty hour. */
    @Test
    fun populationStaysStable() {
        val allowed = Varmints.allowed(Creep.NIGHTMARE, spiders = true)
        var maxAtOnce = 0
        var frames = 0
        var total = 0
        var t = 0.0
        while (t < 7200.0) {
            val n = VarmintsSchedule.appearances(5L, t, 3 * Varmints.WALL_W, "occasional",
                allowed, 1.0).size
            maxAtOnce = max(maxAtOnce, n)
            total += n
            frames++
            t += 0.5
        }
        assertTrue(maxAtOnce <= 20, "up to $maxAtOnce creatures at once")
        val mean = total.toDouble() / frames
        assertTrue(mean in 0.05..4.0, "mean population $mean is not stable")
    }

    /** The mean gap between single appearances matches the density setting. */
    @Test
    fun cadenceMeansMatchTheSetting() {
        for (density in listOf("rare", "occasional", "busy")) {
            val every = VarmintsSchedule.everyS(density)
            val evs = Events.between(3L, VarmintsSchedule.KIND_SINGLE, every, 0.0, 86400.0)
            assertTrue(evs.size > 10, "$density: only ${evs.size} events in a day")
            val mean = 86400.0 / evs.size
            assertTrue(abs(mean - every) / every < 0.05,
                "$density: mean gap $mean s, expected $every s")
        }
    }

    /** Creep and spider filters hold in the ambient schedule and in the game pools. */
    @Test
    fun filtersRespectedInBothModes() {
        for (creepKey in Varmints.CREEP_LEVELS) {
            val cap = Varmints.creepCap(creepKey)
            for (spiders in booleanArrayOf(true, false)) {
                val allowed = Varmints.allowed(cap, spiders)
                assertTrue(allowed.all { it.creep.ordinal <= cap.ordinal },
                    "$creepKey: a species above the creep cap is allowed")
                if (!spiders) {
                    assertTrue(allowed.none { it.plan == Plan.OCTOPOD },
                        "$creepKey: spiders=off still allows an octopod")
                }
                var t = 0.0
                while (t < 3600.0) {
                    for (ap in VarmintsSchedule.appearances(9L, t, 3 * Varmints.WALL_W, "busy",
                        allowed, 1.0)) {
                        assertTrue(ap.sp in allowed,
                            "$creepKey/spiders=$spiders: ${ap.sp.id} appeared but is not allowed")
                    }
                    t += 0.5
                }
                // the game pools obey the same cap
                assertTrue(Varmints.huntable(cap, spiders).none { it.friendly })
                assertTrue(Varmints.friendlies(cap).all { it.friendly })
                if (!spiders) {
                    assertTrue(Varmints.huntable(cap, spiders).none { it.plan == Plan.OCTOPOD })
                }
            }
        }
        // Kids difficulty: never a nightmare-tier species
        val kids = Varmints.huntable(Varmints.creepCap("mild"), spiders = true)
        assertTrue(kids.none { it.creep == Creep.NIGHTMARE })
    }

    /** A spider that takes the thread entrance has silk above it and does not walk. */
    @Test
    fun threadDescentHasSilkAndNoGait() {
        val allowed = listOfNotNull(Varmints.byId("spider"))
        var found = 0
        var t = 0.0
        while (t < 3600.0 && found == 0) {
            for (ap in VarmintsSchedule.appearances(17L, t, 3 * Varmints.WALL_W, "busy",
                allowed, 1.0)) {
                if (ap.thread > 0.0) {
                    assertEquals(0.0, ap.dist, 1e-12, "a thread descent must not walk")
                    assertTrue(ap.thread > 0.0)
                    found++
                }
            }
            t += 0.25
        }
        assertTrue(found > 0, "no spider ever used the thread entrance in an hour")
    }

    // --- Phase 1.6: the lamp ------------------------------------------------

    @Test
    fun lampModelIsMonotonicAndBounded() {
        assertEquals(1.0, Lamp.scale(0.0), 1e-12)
        assertEquals(0.0, Lamp.penumbraPx(0.0, 110.0), 1e-12)
        assertEquals(0.0, Lamp.softness(0.0), 1e-12)
        assertEquals(1.0, Lamp.alpha(0.0), 1e-12)
        var prevScale = 0.0
        var prevPen = 0.0
        var prevAlpha = 1.1
        for (i in 0..100) {
            val d = i / 100.0
            val s = Lamp.scale(d)
            val p = Lamp.penumbraPx(d, 110.0)
            val a = Lamp.alpha(d)
            assertTrue(s >= prevScale, "scale is not monotonic at $d")
            assertTrue(p >= prevPen, "penumbra is not monotonic at $d")
            assertTrue(a <= prevAlpha, "alpha is not monotonic at $d")
            prevScale = s
            prevPen = p
            prevAlpha = a
        }
        // a giant at the lamp is big but dim, and never fills the wall
        assertTrue(Lamp.scale(1.0) in 3.0..3.5, "lamp magnification ${Lamp.scale(1.0)}")
        assertTrue(Lamp.alpha(1.0) in 0.5..0.6, "lamp alpha ${Lamp.alpha(1.0)}")
        assertTrue(Lamp.penumbraPx(1.0, 110.0) in 15.0..30.0,
            "lamp penumbra ${Lamp.penumbraPx(1.0, 110.0)} px")
        // depth <-> distance round trip, for the lab slider
        assertEquals(0.5, Lamp.depthFrom(Lamp.distanceFrom(0.5, 2.0), 2.0), 1e-12)
    }

    // --- Phase 1.4: behaviours ----------------------------------------------

    @Test
    fun perturbationDecaysBackOntoTheScriptedPath() {
        val p = Perturbation()
        p.clear()
        assertTrue(p.idle)
        p.push(px = 0.0, py = 0.0, tx = 0.2, ty = 0.0, radius = 1.0, strength = 0.5)
        assertTrue(p.dx < 0.0, "a threat on the right must push left")
        assertEquals(0.0, p.dy, 1e-12)
        p.freeze(1.0)
        assertEquals(0.0, p.speedMul, 1e-12)
        assertTrue(!p.idle)
        // ten half-lives: back on the path
        for (i in 0 until 20) p.decay(Behaviour.REACTION_HALF_LIFE_S)
        assertTrue(p.idle, "reaction did not decay: dx=${p.dx} speedMul=${p.speedMul}")
    }

    @Test
    fun behaviourPrimitivesAreBounded() {
        for (i in 0..200) {
            val t = i * 0.37
            assertTrue(abs(Behaviour.wander(4L, t, 0.35)) <= 0.35 + 1e-9, "wander out of range")
            val d = Behaviour.dart(4L, t, pauseS = 2.0, dartS = 1.0)
            assertTrue(d in 0.0..1.0, "dart $d out of range")
            val e = Behaviour.ease(t / 74.0)
            assertTrue(e in 0.0..1.0, "ease $e out of range")
        }
        assertEquals(0.0, Behaviour.ease(0.0), 1e-12)
        assertEquals(1.0, Behaviour.ease(1.0), 1e-12)
        // pause-and-dart actually pauses and actually darts
        var paused = 0
        var moving = 0
        for (i in 0..2000) {
            if (Behaviour.dart(4L, i * 0.01, 2.0, 1.0) == 0.0) paused++ else moving++
        }
        assertTrue(paused > 200 && moving > 200, "dart paused $paused / moving $moving")
        // a thread descent is monotonic and ends where asked
        var prev = -1.0
        for (i in 0..100) {
            val y = Behaviour.threadY(i / 100.0, 40.0, 400.0)
            assertTrue(y >= prev, "thread descent went back up")
            prev = y
        }
        assertEquals(400.0, Behaviour.threadY(1.0, 40.0, 400.0), 1e-9)
        // a floor walker never sinks through the skirting board
        assertEquals(100.0, Behaviour.floorY(120.0, halfH = 20.0, floorY = 120.0), 1e-12)
        assertEquals(80.0, Behaviour.floorY(80.0, halfH = 20.0, floorY = 120.0), 1e-12)
    }

    // --- Phase 1.3: secondary motion ----------------------------------------

    @Test
    fun secondaryMotionIsBounded() {
        for (i in 0..100) {
            val t = i * 0.13
            assertTrue(abs(Secondary.sweep(t, 1.7, 0.06)) <= 0.06 + 1e-12)
            assertTrue(Secondary.blur(t, 40.0) in 0.0..1.0)
            assertTrue(Secondary.flap(t, 9.0) in 0.0..1.0)
            assertEquals(0.0, Secondary.threadSway(0.0, t), 1e-12, "the thread anchor must not move")
            assertTrue(abs(Secondary.threadSway(1.0, t)) <= 0.020 + 1e-12)
        }
        // the slime trail fades to nothing
        assertEquals(0.020, Secondary.slimeRadius(0.0), 1e-12)
        assertEquals(0.0, Secondary.slimeRadius(1.0), 1e-12)
        var prev = Double.MAX_VALUE
        for (i in 0..100) {
            val r = Secondary.slimeRadius(i / 100.0)
            assertTrue(r <= prev, "the slime trail is not fading")
            prev = r
        }
        // the tail tip stays finite and whips more when the creature runs
        for (i in 0..50) {
            val tip = Secondary.tailTip(0.8, -1.0, i * 0.1, speed = 1.8)
            assertTrue(tip[0].isFinite() && tip[1].isFinite())
            assertTrue(abs(tip[0] + 0.8) < 1e-12, "the tail tip must sit behind the body")
        }
        val slow = Secondary.tailTip(0.8, -1.0, 0.3, speed = 0.1)[1]
        val fast = Secondary.tailTip(0.8, -1.0, 0.3, speed = 2.0)[1]
        assertTrue(abs(fast) >= abs(slow), "a running tail must whip at least as far as a resting one")
    }

    /** Every rig still produces finite geometry with a thread attached. */
    @Test
    fun everySpeciesDrawsWithAThread() {
        val buf = PoseBuf()
        for (sp in Varmints.SPECIES) {
            Rig.pose(sp, 0.31, 2.2, buf, thread = 3.0)
            assertTrue(buf.white > 0, "${sp.id}: no white parts")
            for (i in 0 until buf.white) {
                for (k in 0 until 6) {
                    assertTrue(buf.pW[i * 6 + k].isFinite(), "${sp.id}: white $i/$k is not finite")
                }
            }
            for (i in 0 until buf.dark) {
                for (k in 0 until 6) {
                    assertTrue(buf.pD[i * 6 + k].isFinite(), "${sp.id}: dark $i/$k is not finite")
                }
            }
        }
    }

    /** The roster is what the plan's body-plan table promises. */
    @Test
    fun rosterCoversEveryBodyPlan() {
        val plans = Varmints.SPECIES.map { it.plan }.toSet()
        for (p in Plan.values()) {
            assertTrue(p in plans, "no species uses body plan $p")
        }
        val habitats = Varmints.SPECIES.map { it.habitat }.toSet()
        assertTrue(Habitat.WALL in habitats && Habitat.FLOOR in habitats && Habitat.AIR in habitats)
        assertTrue(Varmints.SPECIES.all { it.id == it.id.lowercase() }, "ids must be lowercase")
        assertEquals(Varmints.SPECIES.size, Varmints.SPECIES.map { it.id }.toSet().size,
            "duplicate species id")
    }

    /** An appearance is always drawable: positive size, alpha in range, finite position. */
    @Test
    fun appearancesAreAlwaysDrawable() {
        val allowed = Varmints.allowed(Creep.NIGHTMARE, spiders = true)
        var t = 0.0
        while (t < 600.0) {
            for (ap: Appearance in VarmintsSchedule.appearances(21L, t, 3 * Varmints.WALL_W,
                "busy", allowed, 2.0)) {
                assertTrue(ap.size > 0.0 && ap.size.isFinite())
                assertTrue(ap.alpha in 0.0..1.0, "alpha ${ap.alpha}")
                assertTrue(ap.x.isFinite() && ap.y.isFinite())
                assertTrue(ap.lamp in 0.0..1.0)
                assertTrue(ap.dist >= 0.0 && ap.dist.isFinite())
                assertTrue(ap.thread >= 0.0 && ap.thread.isFinite())
            }
            t += 0.25
        }
    }
}
