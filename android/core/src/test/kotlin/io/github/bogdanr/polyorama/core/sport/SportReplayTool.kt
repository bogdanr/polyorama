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
    private var tsv: java.io.PrintWriter? = null
    @Test fun replay() {
        val ex = Exercise.of(System.getenv("SPORT_EX") ?: "squat")!!
        for (src in (System.getenv("SPORT_REC") ?: return).split(':').filter { it.isNotBlank() }) one(File(src), ex)
    }

    private fun one(f: File, ex: Exercise) {
        val cal = ProjCal.decode(null)
        val tracker = BodyTracker()
        val counters = HashMap<Int, Counter>()
        val arms = HashMap<Int, ArmSignal>()
        val jumps = HashMap<Int, JumpMeter>()
        val out = ArrayList<String>()
        // Whom Sport would have followed, chosen before anybody came (SPORT_CM: the height known then).
        val follow = Follower().also { it.choose(System.getenv("SPORT_CM")?.toFloat() ?: Float.NaN) }
        var his = -2
        // As on the wall: one counter and one jump meter, fed by the one followed.
        val wall = Counter.of(ex, STATURE)
        val wallArms = if (ex.liftsFirst) ArmSignal(ex.track, full(ex), STATURE) else null
        val wallJumps = JumpMeter(); var wallLast = 0L
        follow.low = ex.low || ex.group == Group.PULL && ex.load != Load.BAND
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
                val him = follow.move(tracker.people.filter { it.lastMs == t && it.points[Staples.HEAD].known }.map { p ->
                    val h = p.points[Staples.HEAD]; Follower.Body(p.id, h.smooth[0], h.smooth[1], h.smooth[2], p.posture == 1 && !p.cutTop && !p.cutBottom)
                }, t)?.id ?: -1
                System.getenv("SPORT_TSV")?.let { path -> tracker.people.firstOrNull { it.id == him }?.let { p ->
                    val w = tsv ?: File(path).printWriter().also { tsv = it }
                    val q = FloatArray(3)
                    val pts = p.outlineU.indices.filter { p.outlineMm[it] > 400 }.map { i ->
                        val m = io.github.bogdanr.polyorama.core.kinect.KinectCam.metres(p.outlineU[i] / 640f, p.outlineV[i] / 480f, p.outlineMm[i] / 1000f, fr.pitchDeg)
                        tracker.room.toRoom(m[0], m[1], m[2], q); "%.2f,%.2f,%.2f".format(q[0], q[1], q[2])
                    }
                    fun pt(i: Int) = p.points[i].let { if (it.seen) "%.2f,%.2f,%.2f".format(it.pos[0], it.pos[1], it.pos[2]) else "-" }
                    w.println(listOf("%.3f".format((t - t0) / 1000.0), pt(Staples.HEAD), pt(Staples.PELVIS), pt(Staples.HAND0), pt(Staples.HAND1), if (p.cutTop) "1" else "0", "${p.outlineV.minOrNull() ?: -1}", pts.joinToString(" ")).joinToString("\t")); w.flush()
                } }
                tracker.people.firstOrNull { it.id == him }?.let { p ->
                    val h = p.points[Staples.HEAD]
                    val y = wallArms?.let { -it.move(p, tracker.room, fr.pitchDeg, t) } ?: h.smooth[1]
                    if (y.isNaN()) return@let
                    if (wallLast > 0 && t - wallLast > Counter.gapMs(ex)) { wall.lost(); wallJumps.lost() }
                    wallLast = t
                    val at = "%6.2f s WALL".format((t - t0) / 1000.0)
                    val e = wall.move(h.smooth[0], y, h.smooth[2], t)
                    if (e == RepCounter.Event.REP) wall.reps.last().let { r -> out += "$at REP ${wall.reps.size}  depth %.0f cm  down %d ms  up %d ms  %.2f m/s  full ${r.full}".format(r.depthM * 100, r.downMs, r.upMs, r.upSpeed) }
                    else if (e != RepCounter.Event.NONE) out += "$at $e"
                    val j = wallJumps.move(h.pos[1], h.visibility == Visibility.SEEN && !p.cutTop, t)
                    if (j > 0f) out += "$at JUMP %.1f cm".format(j * 100)
                }
                if (him != his) { his = him; out += "%6.2f s FOLLOWS ".format((t - t0) / 1000.0) + (if (him < 0) "nobody" else "#$him") + (if (follow.stranger) " (a stranger is there)" else "") + "  known %.0f cm".format(follow.chosenCm) }
                if (System.getenv("SPORT_SEEN") != null && frames % System.getenv("SPORT_SEEN").toInt().let { if (it == 1) 15 else maxOf(1, it) } == 0) out += "%6.2f s  ".format((t - t0) / 1000.0) + tracker.people.filter { it.lastMs == t }.joinToString("  ") { p ->
                    val h = p.points[Staples.HEAD]
                    "#%d x %.2f y %.2f ~%.2f z %.2f tall %.2f%s%s".format(p.id, h.pos[0], h.pos[1], h.smooth[1], h.pos[2], p.stature, if (p.cutTop) " cutTop" else "", if (p.cutBottom) " cutBottom" else "")
                }
                for (p in tracker.people) {
                    if (p.lastMs != t) continue
                    val h = p.points[Staples.HEAD]
                    if (!h.known) continue
                    val rc = counters.getOrPut(p.id) { Counter.of(ex, STATURE) }
                    val e = if (ex.liftsFirst) {
                        val v = arms.getOrPut(p.id) { ArmSignal(ex.track, full(ex), STATURE) }.move(p, tracker.room, fr.pitchDeg, t)
                        if (v.isNaN()) continue
                        if (System.getenv("SPORT_CURVE") != null) out += "$t0 %.2f %.3f".format((t - t0) / 1000.0, v)
                        rc.move(h.smooth[0], -v, h.smooth[2], t)
                    } else rc.move(h.smooth[0], h.smooth[1], h.smooth[2], t)
                    val at = "%6.2f s #%d".format((t - t0) / 1000.0, p.id)
                    when (e) {
                        RepCounter.Event.NONE -> {}
                        RepCounter.Event.REP -> rc.reps.last().let { r -> out += "$at REP ${rc.reps.size}  depth %.0f cm  down %d ms  up %d ms  %.2f m/s  full ${r.full}".format(r.depthM * 100, r.downMs, r.upMs, r.upSpeed) }
                        else -> out += "$at $e"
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

    private fun full(ex: Exercise) = Counter.fullM(ex, STATURE)

    private companion object { const val STATURE = 1.74f }
}
