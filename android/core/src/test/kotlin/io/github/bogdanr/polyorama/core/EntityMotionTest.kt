package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.entity.EntityMotion
import io.github.bogdanr.polyorama.core.entity.EntityState
import io.github.bogdanr.polyorama.core.muse.FerroRing
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EntityMotionTest {
    private fun run(m: EntityMotion, from: Double, to: Double, each: (Double, EntityMotion.Pose) -> Unit = { _, _ -> }): EntityMotion.Pose {
        var t = from; var p = m.step(t); each(t, p)
        while (t < to) { t += 1.0 / 60; p = m.step(t); each(t, p) }
        return p
    }

    @Test fun summonFadesInThenListens() {
        val m = EntityMotion()
        m.step(0.0)
        m.set(EntityState.SUMMON, 0.0)
        var maxJump = 0f; var last = 0f; var sprays = 0
        run(m, 0.0, 2.0) { _, p -> maxJump = maxOf(maxJump, p.presence - last); last = p.presence; sprays += p.spray }
        assertEquals(EntityState.LISTEN, m.state)
        assertTrue(last > 0.98f, "fully in after 2 s: $last")
        assertTrue(maxJump < 0.1f, "no pop in one frame: $maxJump")
        assertEquals(8, sprays, "the birth sprays once")
    }

    @Test fun listeningFollowsTheVoiceQuickly() {
        val m = EntityMotion(); m.set(EntityState.SUMMON, 0.0); run(m, 0.0, 2.0)
        var t = 2.0; var p = m.step(t)
        val quiet = p.breath
        repeat(6) { t += 1.0 / 60; m.hear(0.9, -Math.PI / 2, t); p = m.step(t) }   // 100 ms of voice
        assertTrue(p.breath - quiet > 0.35, "a visible swell within 0.1 s: ${p.breath - quiet}")
        repeat(120) { t += 1.0 / 60; m.hear(0.9, -Math.PI / 2, t); p = m.step(t) }
        assertTrue(p.lean > 0.8 && Math.abs(EntityMotion.wrap(p.leanAt + Math.PI / 2)) < 0.05, "leans toward the voice: ${p.leanAt} ${p.lean}")
        // the stream stops: it settles back
        p = run(m, t, t + 2.0)
        assertTrue(p.breath < 0.2, "settles when the voice stops: ${p.breath}")
    }

    @Test fun speakingBeatsOnSyllablesOnly() {
        val m = EntityMotion(); m.set(EntityState.SUMMON, 0.0); run(m, 0.0, 2.0)
        m.syllable(); assertTrue(!m.step(2.02).beat, "listening ignores syllables")
        m.set(EntityState.SPEAK, 2.02)
        m.syllable(); assertTrue(m.step(2.04).beat)
        assertTrue(!m.step(2.06).beat)
    }

    @Test fun theWallIsFullyBlackBehindIt() {
        val m = EntityMotion(); m.set(EntityState.SUMMON, 0.0)
        assertEquals(1f, run(m, 0.0, 2.0).veil)
        m.set(EntityState.LISTEN, 2.0); assertEquals(1f, run(m, 2.0, 3.0).veil)
        m.set(EntityState.SPEAK, 3.0); assertEquals(1f, run(m, 3.0, 4.0).veil)
    }

    @Test fun dismissEndsHiddenAndSummonWorksAgain() {
        val m = EntityMotion(); m.set(EntityState.SUMMON, 0.0); run(m, 0.0, 2.0)
        m.set(EntityState.DISMISS, 2.0)
        val p = run(m, 2.0, 3.5)
        assertEquals(EntityState.HIDDEN, m.state)
        assertEquals(0f, p.presence); assertEquals(0f, p.veil)
        m.set(EntityState.SUMMON, 3.5); assertEquals(EntityState.SUMMON, m.state)
    }

    @Test fun ringStaysSmoothWithoutMarks() {
        val r = FerroRing(3, FerroRing.Look.CHROME, marking = false)
        r.spray(8, 120.0, 260.0)
        var t = 0.0
        while (t < 3.0) { t += 1.0 / 60; r.update(t, 0.3, 0.0, 1.0, false, 0.0, 0.0) }
        assertTrue(r.drops.isEmpty(), "the spray has merged")
        assertTrue(r.marks.isEmpty())
    }

    /** The drawn avatars' inputs (E5): it rises in slower than it fades, a beat pulses and decays, a tool runs 0..1. */
    @Test fun drawnAvatarInputs() {
        val m = EntityMotion(); m.set(EntityState.SUMMON, 0.0)
        var halfFade = -1.0; var halfArrive = -1.0
        var p = run(m, 0.0, 2.0) { t, q -> if (halfFade < 0 && q.presence > 0.5f) halfFade = t; if (halfArrive < 0 && q.arrive > 0.5) halfArrive = t }
        assertTrue(halfArrive > halfFade, "rises in after it shows: $halfArrive vs $halfFade")
        assertTrue(p.arrive > 0.95 && p.tool < 0, "arrived, no tool: ${p.arrive} ${p.tool}")
        m.set(EntityState.SPEAK, 2.0); m.syllable()
        p = m.step(2.02)
        assertTrue(p.beat && p.pulse == 1.0, "a syllable beats at once")
        p = run(m, 2.02, 2.6)
        assertTrue(p.pulse < 0.1, "and decays: ${p.pulse}")
        m.tool(2.6)
        val tools = ArrayList<Double>()
        run(m, 2.6, 4.5) { _, q -> tools += q.tool }
        assertTrue(tools.first() in 0.0..0.05 && tools.filter { it >= 0 }.zipWithNext().all { (a, b) -> b >= a }, "the ripple runs forward")
        assertEquals(-1.0, tools.last(), "and ends")
        m.set(EntityState.THINK, 4.5); p = run(m, 4.5, 6.0)
        assertTrue(p.think > 0.95, "thinking: ${p.think}")
        m.set(EntityState.DISMISS, 6.0); p = run(m, 6.0, 6.6)
        assertTrue(p.arrive < 0.3 && p.think < 0.2, "sinks away: ${p.arrive}")
    }
}
