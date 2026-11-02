package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.actions.Actions
import io.github.bogdanr.polyorama.core.adult.AdultGate
import io.github.bogdanr.polyorama.core.adult.AdultPresence
import io.github.bogdanr.polyorama.core.adult.BodyRead
import io.github.bogdanr.polyorama.core.adult.BodyScene
import io.github.bogdanr.polyorama.core.adult.Crescendo
import io.github.bogdanr.polyorama.core.adult.CrescendoScore
import io.github.bogdanr.polyorama.core.adult.IntimacyFeed
import io.github.bogdanr.polyorama.core.adult.IntimacyState
import io.github.bogdanr.polyorama.core.adult.Phase
import io.github.bogdanr.polyorama.core.adult.SimBody
import io.github.bogdanr.polyorama.core.adult.SimDirector
import io.github.bogdanr.polyorama.core.adult.SimMode
import io.github.bogdanr.polyorama.core.adult.SimPose
import io.github.bogdanr.polyorama.core.adult.SimPosture
import io.github.bogdanr.polyorama.core.adult.SimScript
import io.github.bogdanr.polyorama.core.catalog.Catalog
import io.github.bogdanr.polyorama.core.catalog.Mood
import io.github.bogdanr.polyorama.core.cluster.SettingsRegistry
import io.github.bogdanr.polyorama.core.scene.Scenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Adult plan v2: the lock, the simulated partner, the reading of the couple, Crescendo. */
class AdultTest {
    private class Mem : AdultGate.Store {
        var v: String? = null
        override fun read() = v
        override fun write(v: String?) { this.v = v }
    }

    // ---- 1. The lock ------------------------------------------------------------------------

    @Test
    fun unlockLastsUntilTheNextBootOnly() {
        var boot = "boot-1"
        val store = Mem()
        val g = AdultGate({ boot }, store)
        val seen = ArrayList<Boolean>()
        g.onChange = { seen += it }
        assertFalse(g.isUnlocked())
        assertTrue(g.unlock())
        assertTrue(g.isUnlocked())
        // An agent restart = a new gate over the same store and boot: still open.
        assertTrue(AdultGate({ boot }, store).isUnlocked())
        boot = "boot-2" // reboot
        assertFalse(g.isUnlocked())
        assertTrue(g.unlock()); g.lock()
        assertFalse(g.isUnlocked())
        assertEquals(listOf(true, true, false), seen)
    }

    @Test
    fun anUnreadableBootIdNeverUnlocks() {
        val store = Mem().also { it.v = "" }
        val g = AdultGate({ null }, store)
        assertFalse(g.unlock())
        assertFalse(g.isUnlocked())
        assertFalse(AdultGate({ "  " }, store).isUnlocked())
    }

    @Test
    fun adultContentIsHiddenWhileLocked() {
        val locked = Catalog.rows(floor = true, apps = emptyList())
        assertTrue(locked[Mood.ADULT.ordinal].isEmpty())
        val open = Catalog.rows(floor = true, apps = emptyList(), adult = true)
        assertEquals(setOf("embers", "skin", "crescendo"), open[Mood.ADULT.ordinal].toSet())
        // Never in the public lists: scene step, actions, HA catalogue.
        for (d in Scenes.adult) {
            assertTrue(d.adult)
            assertTrue(Scenes.all.none { it.id == d.id })
            assertNull(Scenes.publicById(d.id))
            assertNotNull(Scenes.byId(d.id))
            assertTrue(Actions.all.none { it.id == "scene_${d.id}" || it.id == d.id })
        }
        // A remembered adult scene never comes back at power-on.
        for (d in Scenes.adult) assertTrue(Catalog.bootItem(d.id, 22, 22, floor = true, kinect = true) != d.id)
    }

    @Test
    fun adultActionsAreRefusedWhileLocked() {
        val id = Actions.adult.first().id
        assertTrue(Actions.isAdult(id))
        val (r, err) = Actions.resolve(id, emptyMap())
        assertNull(r)
        assertEquals(AdultGate.LOCKED, err)
        val (ok, err2) = Actions.resolve(id, emptyMap(), withAdult = true)
        assertNotNull(ok, err2)
    }

    @Test
    fun adultSettingsHaveTheirOwnGroup() {
        val keys = SettingsRegistry.all.filter { it.group == SettingsRegistry.ADULT_GROUP }.map { it.key }
        assertEquals(setOf("adult_presence", "adult_presence_min_people", "adult_presence_window", "adult_ha_unlock", "adult_tease"), keys.toSet())
        assertEquals("off", SettingsRegistry.all.first { it.key == "adult_presence" }.default)
        assertEquals("false", SettingsRegistry.all.first { it.key == "adult_ha_unlock" }.default)
    }

    // ---- 2. The simulated partner ---------------------------------------------------------------

    private fun two(gapCentres: Float, posture: SimPosture = SimPosture.STANDING): BodyScene {
        val a = SimPose(-gapCentres / 2f, 2.4f, facing = (Math.PI / 2).toFloat(), posture = posture)
        val b = SimPose(gapCentres / 2f, 2.4f, facing = (-Math.PI / 2).toFloat(), posture = posture)
        return SimBody.compose(BodyScene.empty(0L), listOf(a, b))
    }

    @Test
    fun aSimulatedBodyLandsInTheGridLikeARealOne() {
        val s = SimBody.compose(BodyScene.empty(0L), listOf(SimPose(0f, 2.5f)))
        assertEquals(1, s.people.size)
        val p = s.people[0]
        assertTrue(p.id >= SimBody.SIM_ID)
        assertTrue(p.id in s.sim)
        assertTrue(s.realPeople.isEmpty())
        val n = s.cells.count { it.toInt() != 0 }
        assertTrue(n in 80..2000, "cells $n")
        // Centred person: the box (160x120 grid, as KBF1) straddles the image centre.
        assertTrue(p.u0 < 80 && p.u1 > 80, "box ${p.u0}..${p.u1}")
        assertTrue(p.u1 < BodyScene.BOX_W && p.v1 < BodyScene.BOX_H)
        assertTrue(p.height in 1.6f..1.85f, "height ${p.height}")
        assertTrue(p.child != true)
    }

    @Test
    fun farApartGivesAGapAndCloseTogetherMerges() {
        val far = BodyRead.of(two(1.6f))
        assertFalse(far.merged)
        assertTrue(far.gapM in 0.8f..1.6f, "gap ${far.gapM}")
        assertTrue(BodyRead.tension(far.gapM) < 0.6f)
        val near = BodyRead.of(two(0.55f))
        assertFalse(near.merged)
        assertTrue(near.gapM < far.gapM)
        val touching = BodyRead.of(two(0.25f))
        assertTrue(touching.merged)
        assertEquals(0f, touching.gapM)
        assertTrue(touching.touchU >= 0f)
        // Each keeps their own glow while merged.
        assertTrue(touching.labels.any { it.toInt() == 1 } && touching.labels.any { it.toInt() == 2 })
    }

    @Test
    fun tensionPeaksJustBeforeTheTouch() {
        assertEquals(0f, BodyRead.tension(2f))
        assertTrue(BodyRead.tension(0.2f) > BodyRead.tension(0.6f))
        assertTrue(BodyRead.tension(0.6f) > BodyRead.tension(1.2f))
        assertEquals(1f, BodyRead.tension(0.2f), 1e-4f)
    }

    @Test
    fun everyScriptGivesAPartnerInTwoMode() {
        val d = SimDirector().also { it.mode = SimMode.TWO }
        for (sc in SimScript.values()) {
            d.script = sc
            for (t in listOf(0f, 5f, 33f, 300f)) {
                val s = d.apply(BodyScene.empty((t * 1000).toLong()), t)
                assertEquals(2, s.people.size, "$sc @ $t")
                assertEquals(2, s.sim.size)
            }
        }
    }

    @Test
    fun partnerModeAddsOneBesideTheRealPerson() {
        val real = SimBody.compose(BodyScene.empty(0L), listOf(SimPose(0.2f, 2.6f)))
        // Pretend that body is real: same grid and record, but not marked simulated.
        val asReal = BodyScene(real.tMs, real.pitchDeg, real.mountH, real.w, real.h, real.cells, real.people.map { SimBody.withId(it, 1) })
        val d = SimDirector().also { it.mode = SimMode.PARTNER; it.script = SimScript.STILL; it.gap = 0.4f }
        val s = d.apply(asReal, 1f)
        assertEquals(2, s.people.size)
        assertEquals(1, s.sim.size)
        assertEquals(1, s.realPeople.size)
        assertTrue(kotlin.math.abs(s.people[1].x - 0.2f) in 0.5f..1.0f, "partner x ${s.people[1].x}")
    }

    @Test
    fun teaseApproachesAndBacksOff() {
        val d = SimDirector().also { it.mode = SimMode.TWO; it.script = SimScript.TEASE; it.seed = 0 }
        val gaps = (0..28).map { t -> BodyRead.of(d.apply(BodyScene.empty(t * 1000L), t.toFloat())).gapM }
        assertTrue(gaps.min() < 0.3f, "closest ${gaps.min()}")
        assertTrue(gaps.max() > 0.45f, "farthest ${gaps.max()}")
    }

    // ---- 3. The feed, touch, Crescendo, the child rule -------------------------------------------

    @Test
    fun touchNeedsHalfASecondAndLingers() {
        val f = IntimacyFeed()
        val apart = two(1.4f); val close = two(0.25f)
        fun at(s: BodyScene, ms: Long) = BodyScene(ms, s.pitchDeg, s.mountH, s.w, s.h, s.cells, s.people, s.sim)
        assertFalse(f.step(at(apart, 0)).touch)
        assertFalse(f.step(at(close, 100)).touch)
        assertFalse(f.step(at(close, 400)).touch)
        assertTrue(f.step(at(close, 700)).touch)
        assertEquals(1, f.state.touches)
        assertTrue(f.step(at(apart, 1000)).touch) // a short break keeps it
        assertTrue(f.step(at(apart, 2000)).touch)
        assertFalse(f.step(at(apart, 2600)).touch)
    }

    @Test
    fun aSustainedHighLevelPeaksThenAfterglows() {
        val c = Crescendo()
        var t = 0f
        while (c.phase != Phase.PEAK && t < 3600f) { c.step(1f, 1f); t += 1f }
        assertEquals(Phase.PEAK, c.phase)
        assertTrue(t in 300f..1500f, "peak after $t s")
        repeat(Crescendo.PEAK_S.toInt() + 1) { c.step(1f, 1f) }
        assertEquals(Phase.AFTERGLOW, c.phase)
        repeat(120) { c.step(1f, 1f) }
        assertTrue(c.level <= Crescendo.AFTER_CAP + 0.05f, "capped ${c.level}")
        // Stillness cools down to rest.
        repeat(2000) { c.step(1f, 0f) }
        assertEquals(Phase.REST, c.phase)
    }

    @Test
    fun theTimedArcPeaksAtFourFifths() {
        val c = Crescendo()
        c.arc(60f, 20f); assertEquals(Phase.BUILD, c.phase)
        c.arc(20 * 60 * 0.77f, 20f); assertEquals(Phase.PEAK, c.phase); assertEquals(1f, c.level)
        c.arc(20 * 60 * 0.95f, 20f); assertEquals(Phase.AFTERGLOW, c.phase)
    }

    @Test
    fun aChildBlacksOutAfterASecondAndResumesThirtySecondsAfterLeaving() {
        val d = SimDirector().also { it.mode = SimMode.TWO; it.script = SimScript.KID }
        val f = IntimacyFeed()
        var on = false
        for (ms in 0L..1600L step 100L) on = f.step(d.apply(BodyScene.empty(ms), ms / 1000f)).kid
        assertTrue(on)
        d.script = SimScript.STILL
        assertTrue(f.step(d.apply(BodyScene.empty(10_000), 10f)).kid)
        assertFalse(f.step(d.apply(BodyScene.empty(42_000), 42f)).kid)
        // While blacked out the score is silent.
        val kidState = IntimacyState(level = 0.8f, kid = true)
        assertTrue(CrescendoScore.beat(0, 1000, 1000, kidState, 1f).isEmpty())
    }

    @Test
    fun stateSurvivesThePeerPush() {
        val s = IntimacyState(2, 1, 0.12f, 0.9f, true, 3.5f, 0.4f, 0.6f, 3, 0.33f, 0.71f, Phase.BUILD, false, 87f)
        assertEquals(s, IntimacyState.decode(s.encode()))
        assertNull(IntimacyState.decode("x=1"))
    }

    @Test
    fun scoreStartsAChordEveryEightBeatsAndHearsTheHeart() {
        val s = IntimacyState(level = 0.5f, phase = Phase.BUILD)
        val b0 = CrescendoScore.beat(0, 1000, 900, s, 1f)
        assertTrue(b0.any { it.second.startsWith("i${CrescendoScore.PAD}n") })
        assertTrue(b0.any { it.second.startsWith("i${CrescendoScore.HEART}n28") })
        val b1 = CrescendoScore.beat(1, 1900, 900, s, 1f)
        assertTrue(b1.none { it.second.startsWith("i${CrescendoScore.PAD}n") })
        assertEquals(b0.map { it.first }.sorted(), b0.map { it.first })
        assertTrue(CrescendoScore.beat(0, 0, 900, s, 0f).isEmpty())
        assertTrue(CrescendoScore.periodMs(100f) < CrescendoScore.periodMs(55f))
    }

    @Test
    fun presenceStartsOnlyWhenEverythingAllows() {
        assertTrue(AdultPresence.mayStart(true, "embers", 2, 2, false, "any", 3, false))
        assertFalse(AdultPresence.mayStart(false, "embers", 2, 2, false, "any", 3, false))
        assertFalse(AdultPresence.mayStart(true, "off", 2, 2, false, "any", 3, false))
        assertFalse(AdultPresence.mayStart(true, "embers", 1, 2, false, "any", 3, false))
        assertFalse(AdultPresence.mayStart(true, "embers", 2, 2, true, "any", 3, false))
        assertFalse(AdultPresence.mayStart(true, "embers", 2, 2, false, "any", 3, true))
        assertTrue(AdultPresence.inWindow("22_6", 23))
        assertTrue(AdultPresence.inWindow("22-6", 2))
        assertFalse(AdultPresence.inWindow("22_6", 12))
        assertFalse(AdultPresence.mayStart(true, "embers", 2, 2, false, "22_6", 12, false))
    }
}
