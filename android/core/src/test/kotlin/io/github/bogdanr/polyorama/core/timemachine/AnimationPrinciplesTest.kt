package io.github.bogdanr.polyorama.core.timemachine

import io.github.bogdanr.polyorama.core.timemachine.art.Actor
import io.github.bogdanr.polyorama.core.timemachine.art.Puppet
import io.github.bogdanr.polyorama.core.timemachine.art.Slice
import io.github.bogdanr.polyorama.core.timemachine.art.Stage
import io.github.bogdanr.polyorama.core.timemachine.art.World
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * What of the animators' twelve principles can be measured, on every walker of every world (owner
 * 2026-12-22: "să verifici dacă le respectăm prin scene"). Before it, nothing in any world ever stopped.
 */
class AnimationPrinciplesTest {
    private val total = 16.0
    private val s = Slice(0.0, total, total, 1600, 100, 7L)
    private val fps = 30

    /** Everyone of [w] over [seconds], frame by frame: cast index → (frame, actor). */
    private fun film(w: World, from: Double, seconds: Int): Map<Int, List<Pair<Int, Actor>>> {
        val index = w.cast.withIndex().associate { (i, r) -> r to i }
        val out = HashMap<Int, ArrayList<Pair<Int, Actor>>>()
        for (f in 0 until seconds * fps) for (a in Stage.actors(w, 7L, from + f / fps.toDouble(), s)) out.getOrPut(index.getValue(a.role)) { ArrayList() } += f to a
        return out
    }
    private fun step(a: Actor, b: Actor): Double { val d = abs(b.x - a.x); return minOf(d, total - d) }

    /** Slow in and slow out, anticipation: every walker comes to a stand now and then, by degrees, its eyes before its feet. */
    @Test fun walkersStopAndSetOffByDegrees() {
        for (era in TimeMachine.ERAS) {
            val w = World.of(era)
            for ((i, l) in film(w, 100.0, 220)) {
                val r = w.cast[i]
                if (r.puppet.stride <= 0 || r.speed == 0.0 || r.halt == 0.0 || r.every > 0) continue
                val who = "${era.key} ${r.puppet.name} ($i)"
                val top = abs(r.speed) / fps
                var stood = 0; var last = -1.0; var eyes = false
                for (k in 1 until l.size) {
                    val v = step(l[k - 1].second, l[k].second)
                    assertTrue(v <= top * 1.02, "$who hurries: $v of $top")
                    if (last >= 0) assertTrue(abs(v - last) < top * 0.09, "$who changes speed at once at ${l[k].first / fps} s: $last to $v of $top")
                    last = v
                    val h = l[k].second.how!!
                    if (v < top * 0.01) stood++
                    if (h.look > 0.05 && h.stand == 0.0 && h.push == 0.0) eyes = true
                }
                assertTrue(stood > 2 * fps, "$who never stands")
                assertTrue(eyes, "$who stops before it looks")
            }
        }
    }

    /** A herd is a herd after a night of it: those who go at one speed never drift apart. */
    @Test fun thoseWhoGoTogetherStayTogether() {
        for (era in TimeMachine.ERAS) {
            val w = World.of(era)
            for (group in w.cast.filter { it.puppet.stride > 0 && it.speed != 0.0 && it.halt != 0.0 && it.every <= 0 }.groupBy { it.speed }.values) for (t in listOf(500.0, 40_000.0)) {
                val a = Stage.actors(w, 7L, t, s).filter { it.role in group }
                val far = a.maxOf { it.how!!.walked } - a.minOf { it.how!!.walked }
                assertTrue(far <= abs(group[0].speed) * 9.0 + 0.02, "${era.key} ${group[0].puppet.name}: $far apart at $t s")
            }
        }
    }

    /** Nothing changes state in a single frame: whoever only passes comes out of the dusk and goes back into it. */
    @Test fun passersNeverPopIn() {
        for (era in TimeMachine.ERAS) {
            val w = World.of(era)
            for ((i, l) in film(w, 0.0, 900)) {
                if (w.cast[i].every <= 0) continue
                var f0 = -9; var a0 = 0.0
                for ((f, a) in l) { val before = if (f == f0 + 1) a0 else 0.0; assertTrue(f == 0 || abs(a.alpha - before) < 0.03, "${era.key} ${w.cast[i].puppet.name} pops at ${f / fps} s: $before to ${a.alpha}"); f0 = f; a0 = a.alpha }
            }
        }
    }

    /** Follow through, arcs: no joint of a walker or a sitter jerks. Biggest change of speed of a point on any part, in its own heights a frame. */
    @Test fun noJointSnaps() {
        // a foot that strikes the ground, a hand that strikes a stone, a wag, a wing's beat: quick on purpose; sparks and electrons are not limbs
        val quick = mapOf("knapper" to 0.40, "wolf" to 0.09, "night-walk" to 0.09, "resting-wolf" to 0.09, "hoop-boy" to 0.06, "jogger" to 0.06, "dog-walker" to 0.05)
        val limit = 0.036
        val pose = Puppet.Pose()
        for (era in TimeMachine.ERAS) {
            val w = World.of(era)
            for ((i, l) in film(w, 100.0, 120)) {
                val r = w.cast[i]; val p = r.puppet
                if (r.prop || p.stride <= 0 && p.name !in setOf("storyteller", "listener", "listener2", "rock-painter", "torch-child", "knapper", "resting-wolf")) continue
                val prev = HashMap<Int, DoubleArray>(); var worst = 0.0; var say = ""
                for ((f, a) in l) {
                    a.pose(pose)
                    val used = HashMap<Int, Int>()
                    for (k in 0 until pose.n) {
                        val id = pose.part[k] * 100 + used.merge(pose.part[k], 1, Int::plus)!!
                        val o = k * 6; val q = prev[id]
                        val x = pose.m[o + 4] / p.height + pose.m[o] * 0.1; val y = pose.m[o + 5] / p.height + pose.m[o + 1] * 0.1
                        val follows = q != null && q[4] == f - 1.0
                        val vx = if (follows) x - q!![0] else 0.0; val vy = if (follows) y - q!![1] else 0.0
                        if (follows && q!![5] > 0 && pose.k[k] * a.alpha > 0.3) { val d = hypot(vx - q[2], vy - q[3]); if (d > worst) { worst = d; say = "part ${pose.part[k]} at ${f / fps.toDouble()} s" } }
                        prev[id] = doubleArrayOf(x, y, vx, vy, f.toDouble(), if (follows) 1.0 else 0.0)
                    }
                }
                assertTrue(worst <= (quick[p.name] ?: limit), "${era.key} ${p.name}: $worst, $say")
            }
        }
    }
}
