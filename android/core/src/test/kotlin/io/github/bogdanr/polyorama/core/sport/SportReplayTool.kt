package io.github.bogdanr.polyorama.core.sport

import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.BodyFrame.Staples
import io.github.bogdanr.polyorama.core.kinect.BodyTracker
import io.github.bogdanr.polyorama.core.kinect.ProjCal
import io.github.bogdanr.polyorama.core.kinect.RoomFrame
import io.github.bogdanr.polyorama.core.kinect.Visibility
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test

/**
 * Dev tool, not a test (skipped unless SPORT_REC is set): what the counter and the jump meter make of a recording's
 * body records (`kreplay <file.kdr> --rec2 <out>`; ':'-separated list). SPORT_EX picks the exercise (squat).
 */
class SportReplayTool {
    @Test fun replay() {
        val ex = Exercise.of(System.getenv("SPORT_EX") ?: "squat")!!
        for (src in (System.getenv("SPORT_REC") ?: return).split(':').filter { it.isNotBlank() }) one(File(src), ex)
    }

    private fun one(f: File, ex: Exercise) {
        val cal = ProjCal.decode(null)
        val tracker = BodyTracker()
        val counters = HashMap<Int, RepCounter>()
        val arms = HashMap<Int, ArmSignal>()
        val jumps = HashMap<Int, JumpMeter>()
        val out = ArrayList<String>()
        var t0 = -1L; var t1 = 0L; var frames = 0
        DataInputStream(f.inputStream().buffered()).use { inp ->
            val lenB = ByteArray(4)
            while (true) {
                try { inp.readFully(lenB) } catch (e: java.io.EOFException) { break }
                val len = ByteBuffer.wrap(lenB).order(ByteOrder.LITTLE_ENDIAN).int
                val b = ByteArray(len); inp.readFully(b)
                val fr = BodyFrame.decode(b, len) ?: continue
                tracker.room = RoomFrame.resolve(cal, fr.mountH, pitchDeg = fr.pitchDeg)
                tracker.update(fr)
                val t = fr.tMs
                if (t0 < 0) t0 = t
                t1 = t; frames++
                for (p in tracker.people) {
                    if (p.lastMs != t) continue
                    val h = p.points[Staples.HEAD]
                    if (!h.known) continue
                    val rc = counters.getOrPut(p.id) { RepCounter(full(ex), liftsFirst = ex.liftsFirst, stillM = if (ex.liftsFirst) 0.06f else 0.025f) }
                    val e = if (ex.liftsFirst) {
                        val v = arms.getOrPut(p.id) { ArmSignal(ex.track, full(ex)) }.move(p, t)
                        if (v.isNaN()) continue
                        if (System.getenv("SPORT_CURVE") != null) out += "$t0 %.2f %.3f".format((t - t0) / 1000.0, v)
                        rc.move(h.smooth[0], -v, h.smooth[2], t)
                    } else rc.move(h.smooth[0], h.smooth[1], h.smooth[2], t)
                    val at = "%6.2f s #%d".format((t - t0) / 1000.0, p.id)
                    when (e) {
                        RepCounter.Event.NONE -> {}
                        RepCounter.Event.REP -> rc.reps.last().let { r -> out += "$at REP ${rc.reps.size}  depth %.0f cm  down %d ms  up %d ms  %.2f m/s  full ${r.full}".format(r.depthM * 100, r.downMs, r.upMs, r.upSpeed) }
                        else -> out += "$at $e  base %.2f".format(rc.base)
                    }
                    val jm = jumps.getOrPut(p.id) { JumpMeter() }
                    val j = jm.move(h.pos[1], h.visibility == Visibility.SEEN && !p.cutTop, t)
                    if (j > 0f) out += "$at JUMP %.1f cm  rms %.1f mm".format(j * 100, jm.rms * 1000)
                }
            }
        }
        println("== ${f.name}: ${ex.id}, full %.0f cm, $frames frames, %.1f s".format(full(ex) * 100, (t1 - t0) / 1000.0))
        out.forEach { println("   $it") }
    }

    private fun full(ex: Exercise) = CoachFigure.travel(ex) * STATURE * if (ex.liftsFirst) ArmSignal.SEEN_SHARE else 1f

    private companion object { const val STATURE = 1.74f }
}
