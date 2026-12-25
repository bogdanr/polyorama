package io.github.bogdanr.polyorama.core.game.hoops

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.TreeMap

/** What [HoopsSense] makes of a kept track (`GET /api/games/hoops?seen=1`): HOOPS_SEEN=<file>, played at the drills it was played at. */
class HoopsReplay {
    @Test fun replay() {
        val f = System.getenv("HOOPS_SEEN"); assumeTrue(f != null)
        val w = HoopsWorld(HoopsDiary()); val s = HoopsSense(w); var last = 0L; var first = 0L; var key = ""; var jumps = 0; var passes = 0; var travels = 0; val best = LinkedHashMap<String, Int>(); val tally = LinkedHashMap<String, TreeMap<String, Int>>(); val turns = IntArray(3); var jerks = 0; var turnWas = 0f; var figure = FloatArray(9); val shakes = IntArray(9); var frames = 0; val aloud = TreeMap<String, Int>()
        for (l in File(f!!).readLines()) {
            val a = l.split('|'); if (a.size < 4) continue
            val t = a[0].toLong(); if (first == 0L) first = t
            fun nums(x: String) = x.split(',').map { it.toFloatOrNull() ?: 0f }
            val balls = a[1].split(' ').filter { it.isNotEmpty() }.map { nums(it).let { v -> HoopsSense.Ball(v[0] / 100, v[1] / 100, v[2] / 100) } }
            val people = a[2].split(' ').filter { it.isNotEmpty() }.map { nums(it).let { v -> HoopsSense.Body(v[0].toInt(), v[1] / 100, v[2] / 100, v[3] / 100, v[4] / 100, a[2].split(' ').first { q -> q.startsWith("${v[0].toInt()},") }.split(',').getOrNull(5)?.toFloatOrNull(), v.takeIf { q -> q.size >= 18 }?.let { q -> val raw = it.split(','); FloatArray(12) { i -> raw[6 + i].toFloatOrNull()?.div(100) ?: Float.NaN } }) } }
            // the wall's own drills, and what it made of each bounce then beside what is made of it now
            val g = a[4].split(','); val forced = System.getenv("HOOPS_FREE") == null && g.size > 5
            if (forced) w.at(HoopsWorld.Drill.entries[g[3].substring(1).toInt(36)], HoopsWorld.Phase.entries[g[3][0] - '0'], g[4].toIntOrNull()?.let { HoopsWorld.Want.entries[it] })
            val n0 = s.bounces; val score0 = w.score; val p0 = s.pivots
            if (last > 0) w.step(((t - last) / 1000f).coerceAtMost(0.1f)); last = t
            s.step(t, people, balls)
            if (s.bounces > n0 && w.phase == HoopsWorld.Phase.PLAY) { val q = "${w.drill.id} ${w.want}"; tally.getOrPut(q) { TreeMap() }.merge((if (w.hand > 0) "R" else "L") + (if (w.lastLow) "low" else "") + (if (w.good) "" else " wrong") + (if (w.drill.ordinal < 2 && "clear=true" in s.said) " clear" else ""), 1, Int::plus) }
            if (w.phase == HoopsWorld.Phase.PLAY) { turns[if (kotlin.math.abs(s.turn) < 60) 0 else if (kotlin.math.abs(s.turn) <= 109) 1 else 2]++; if (kotlin.math.abs(s.turn - turnWas) > 40f) jerks++; turnWas = s.turn }
            if (s.bounces > n0 && w.phase == HoopsWorld.Phase.PLAY && !w.good && w.drill.ordinal < 2) println("shapes= ${(t - first) / 1000f}s wrong ${w.drill.id} ${s.said}")
            // how far the figure's parts jump from one picture to the next, share of the height
            val l = w.live; val nowAt = floatArrayOf(l.headF, l.headR, l.footF[0], l.footF[1], l.footR[0], l.footR[1], l.footY[0], l.footY[1], l.head)
            if (w.phase == HoopsWorld.Phase.PLAY) { frames++; for (k in nowAt.indices) if (kotlin.math.abs(nowAt[k] - figure[k]) > 0.06f) shakes[k]++ }
            figure = nowAt
            if (s.pivots != p0) println("shapes= ${(t - first) / 1000f}s pivot ${s.pivots}")
            w.spoken().forEach { l -> aloud.merge(l.name, 1, Int::plus); if (l == HoopsWorld.Line.FOOT || l == HoopsWorld.Line.OTHER_FOOT) println("shapes= ${(t - first) / 1000f}s said $l") }
            val k = "${w.drill.id}:${w.phase}"; if (k != key) { println("shapes= ${(t - first) / 1000}s $k score=${w.score} bounces=${s.bounces} lefts=${s.lefts} jumps=${s.jumps} react=${w.react}"); key = k }
            if (s.passes != passes) { passes = s.passes; println("shapes= ${(t - first) / 1000f}s pass ${if (w.hand > 0) "R" else "L"} $k ${w.score}") }
            if (s.travels != travels) { travels = s.travels; println("shapes= ${(t - first) / 1000f}s walked $k x=${people.firstOrNull()?.x}") }
            if (s.jumps != jumps) { jumps = s.jumps; println("shapes= ${(t - first) / 1000f}s jump ${w.lastJump}") }
        }
        println("shapes= voice run: ${aloud.values.sum()} said $aloud")
        for ((k, v) in tally) println("shapes= tally $k $v"); println("shapes= shakes ${shakes.toList()} of $frames"); println("shapes= turns ${turns.toList()} jerks $jerks")
        println("shapes= end travels=${s.travels} pivots=${s.pivots} swaps=${s.swaps} mate=${w.mateHere} team=${w.team} bounces=${s.bounces} lefts=${s.lefts} jumps=${s.jumps} now=${w.now.joinToString()}")
    }
}
