package io.github.bogdanr.polyorama.core.timemachine

import io.github.bogdanr.polyorama.core.timemachine.art.Actor
import io.github.bogdanr.polyorama.core.timemachine.art.Puppet
import io.github.bogdanr.polyorama.core.timemachine.art.Slice
import io.github.bogdanr.polyorama.core.timemachine.art.Stage
import io.github.bogdanr.polyorama.core.timemachine.art.World
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Those who come up to the room ([io.github.bogdanr.polyorama.core.timemachine.art.Visitor]): they come near, and nothing about them jumps. */
class GuestTest {
    private val total = 8 * 16.0 / 9
    private val s = Slice(0.0, total, total, 1600, 100, 7L)
    private val fps = 30
    private fun gap(a: Double, b: Double) = abs(a - b).let { minOf(it, total - it) }

    /** Frame by frame through [frames], who of the guests is there (the clearer of its two pictures while it passes the trees). */
    private fun follow(who: String, frames: Int, at: (Double) -> List<Actor>): Double {
        val pose = Puppet.Pose()
        class Was(val a: Actor, val v: Double, val parts: Map<Int, DoubleArray>)
        var was = HashMap<Any, Was>(); var biggest = 0.0
        for (f in 0 until frames) {
            val now = HashMap<Any, Was>()
            for ((role, l) in at(f / fps.toDouble()).filter { it.depth >= 0 }.groupBy { it.role }) {
                val a = l.maxBy { it.alpha }; val w = was[role]
                biggest = maxOf(biggest, a.size)
                val say = "$who ${role.puppet.name} at ${f / fps.toDouble()} s"
                if (w == null) assertTrue(a.alpha < 0.04, "$say pops up: ${a.alpha}")
                val v = if (w == null) 0.0 else gap(a.x, w.a.x)
                a.pose(pose)
                val used = HashMap<Int, Int>(); val parts = HashMap<Int, DoubleArray>()
                for (k in 0 until pose.n) {
                    if (role.puppet.parts[pose.part[k]].light) continue
                    val id = pose.part[k] * 100 + used.merge(pose.part[k], 1, Int::plus)!!
                    val o = k * 6
                    val x = pose.m[o + 4] / role.puppet.height; val y = pose.m[o + 5] / role.puppet.height
                    val q = w?.parts?.get(id)
                    val vx = if (q != null) x - q[0] else 0.0; val vy = if (q != null) y - q[1] else 0.0
                    if (q != null && q[4] > 0 && pose.k[k] > 0.3) assertTrue(hypot(vx - q[2], vy - q[3]) < 0.06, "$say: part ${pose.part[k]} jerks by ${hypot(vx - q[2], vy - q[3])}")
                    parts[id] = doubleArrayOf(x, y, vx, vy, if (q != null) 1.0 else 0.0)
                }
                if (w != null) {
                    assertTrue(abs(a.size - w.a.size) < 0.035 * a.size + 0.002, "$say changes size at once: ${w.a.size} to ${a.size}")
                    assertTrue(abs(a.y - w.a.y) < 0.03, "$say jumps: ${w.a.y} to ${a.y}")
                    assertTrue(abs(a.alpha - w.a.alpha) < 0.06, "$say blinks")
                    if (w.v > 0) assertTrue(abs(v - w.v) < 0.006, "$say changes speed at once: ${w.v} to $v")
                }
                now[role] = Was(a, v, parts)
            }
            for ((r, w) in was) if (r !in now) assertTrue(w.a.alpha < 0.04, "$who is gone at once at ${f / fps.toDouble()} s")
            was = now
        }
        return biggest
    }

    @Test fun `every world has somebody who comes close, and nothing about them jumps`() {
        for (era in TimeMachine.ERAS) {
            if (era == TimeMachine.Era.LAB) continue
            val w = World.of(era)
            assertTrue(w.visitors.isNotEmpty(), era.key)
            for (v in w.visitors) for (k in 0..1) {
                val from = v.at + k * v.every - 0.5
                val big = follow("${era.key} visit $k", ((v.lenS + 1) * fps).toInt()) { Stage.actors(w, 7L, 300 + it, s, visit = from + it) }
                assertTrue(big >= 0.2, "${era.key}: nobody came near: $big")
            }
        }
    }

    /** Two guests of a world are never there at once, nor the prowler with one of them. */
    @Test fun `one at a time`() {
        for (era in TimeMachine.ERAS) {
            val w = World.of(era)
            for (t in 0 until 3000) {
                val n = w.visitors.count { it.round(t.toDouble()) != null } + (if (era == TimeMachine.Era.DINOSAURS && Prowl.round(t.toDouble())?.let { (k, u) -> u < Prowl(7L, k).endS } == true) 1 else 0)
                assertTrue(n <= 1, "${era.key}: $n guests at $t s")
            }
        }
    }

    /** The prowler is where its steps sound: a foot comes down at each of them. */
    @Test fun `the prowler walks on the steps that are heard`() {
        val w = World.of(TimeMachine.Era.DINOSAURS)
        for (p in listOf(Prowl(7L), Prowl(11L, 1L, Prowl.LISTEN_S + 2), Prowl(5L, 0L, null, 20.0))) {
            follow("prowl", ((p.endS + 1) * fps).toInt()) { Stage.actors(w, 7L, 300 + it, s, prowl = p to it) }
            for (st in p.steps) {
                if (st.atS < Prowl.ROUND_S || st.atS > p.endS - 7) continue
                val a = Stage.actors(w, 7L, 300 + st.atS, s, prowl = p to st.atS).first { it.depth >= 0 }
                assertEquals(0.0, abs(a.phase * 2 - Math.round(a.phase * 2)), 0.03, "step at ${st.atS}: ${a.phase}")
            }
        }
    }
}
