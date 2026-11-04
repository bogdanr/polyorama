package io.github.bogdanr.polyorama.core.kinect

import io.github.bogdanr.polyorama.core.kinect.BodyFrame.Staples
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt
import kotlin.test.Test

/**
 * Dev tool, not a test (skipped unless TRACK_REC is set): tracking quality of a recording (plan
 * kinect-tracking-v3 T0). Runs the unit's body records (`kreplay <file.kdr> --rec2 <out>`) through
 * [BodyTracker] and prints, per person: stature range, raw height range, point jumps, head jumps
 * onto a hand, jitter at rest (raw / smoothed / predicted ring) and lag of the smoothed point.
 * TRACK_REC_CSV=<file> also writes every frame's points. Recordings stay on the DATA partition.
 *
 *   TRACK_REC=<rec2> [TRACK_REC_CAL='<proj_cal>'] [TRACK_REC_LEAD=110] [TRACK_REC_CSV=<file>] \
 *     ./gradlew :core:test --tests '*TrackReplayTool*'
 */
class TrackReplayTool {
    private class Stat {
        var n = 0; var sx = 0.0; var sxx = 0.0
        fun add(v: Double) { n++; sx += v; sxx += v * v }
        val sd get() = if (n > 1) sqrt(((sxx - sx * sx / n) / (n - 1)).coerceAtLeast(0.0)) else Double.NaN
    }

    /** Per point: the spread of one window of samples at rest (3 axes pooled as a 3-D σ). */
    private class Rest {
        val raw = Array(3) { Stat() }; val smooth = Array(3) { Stat() }; val pred = Array(3) { Stat() }
        fun sigma(s: Array<Stat>) = sqrt(s.sumOf { val d = it.sd; if (d.isNaN()) 0.0 else d * d })
    }

    private class Person(val id: Int) {
        var frames = 0
        var statMin = Float.MAX_VALUE; var statMax = 0f
        var rawMin = Float.MAX_VALUE; var rawMax = 0f
        val jumps = IntArray(Staples.POINTS)
        var headOnHand = 0
        val prev = Array(Staples.POINTS) { FloatArray(3) }
        val had = BooleanArray(Staples.POINTS)
        val restSigma = Array(Staples.POINTS) { Stat() }   // per window: smoothed σ
        val restRaw = Array(Staples.POINTS) { Stat() }
        val restPred = Array(Staples.POINTS) { Stat() }
        var window: Array<Rest>? = null
        var windowStart = 0L
        val lag = Stat()   // |raw - smooth| while moving, m
    }

    @Test fun replay() {
        // TRACK_REC may list several recordings, ':'-separated (one report each)
        for (src in (System.getenv("TRACK_REC") ?: return).split(':').filter { it.isNotBlank() }) {
            println("== ${File(src).name}")
            replayOne(src)
        }
    }

    private fun replayOne(src: String) {
        val cal = ProjCal.decode(System.getenv("TRACK_REC_CAL"))
        val lead = System.getenv("TRACK_REC_LEAD")?.toFloat() ?: 110f
        val csv = System.getenv("TRACK_REC_CSV")?.let { File(it).printWriter() }
        csv?.println("t_ms,id,stature,raw_height,crouch," + (0 until Staples.POINTS).joinToString(",") { k ->
            val n = NAMES[k]; "${n}_vis,${n}_x,${n}_y,${n}_z,${n}_sx,${n}_sy,${n}_sz,${n}_px,${n}_py,${n}_pz"
        })
        val tracker = BodyTracker()
        val people = HashMap<Int, Person>()
        var frames = 0; var t0 = -1L; var t1 = 0L
        val ids = HashSet<Int>()
        val pr = FloatArray(3)
        DataInputStream(File(src).inputStream().buffered()).use { inp ->
            val lenB = ByteArray(4)
            while (true) {
                try { inp.readFully(lenB) } catch (e: java.io.EOFException) { break }
                val len = ByteBuffer.wrap(lenB).order(ByteOrder.LITTLE_ENDIAN).int
                val b = ByteArray(len); inp.readFully(b)
                val f = BodyFrame.decode(b, len) ?: continue
                tracker.room = RoomFrame.resolve(cal, f.mountH, pitchDeg = f.pitchDeg)
                tracker.update(f)
                val t = f.tMs
                if (t0 < 0) t0 = t
                t1 = t; frames++
                for (p in tracker.people) {
                    if (p.lastMs != t) continue
                    ids += p.id
                    val s = people.getOrPut(p.id) { Person(p.id) }
                    s.frames++
                    if (p.stature > 0f) { s.statMin = minOf(s.statMin, p.stature); s.statMax = maxOf(s.statMax, p.stature) }
                    val rh = p.raw?.height ?: -1f
                    if (rh > 0f) { s.rawMin = minOf(s.rawMin, rh); s.rawMax = maxOf(s.rawMax, rh) }
                    for (k in 0 until Staples.POINTS) {
                        val tr = p.points[k]
                        if (!tr.seen) { s.had[k] = false; continue }
                        if (s.had[k] && dist(tr.pos, s.prev[k]) > JUMP_M) s.jumps[k]++
                        s.had[k] = true; tr.pos.copyInto(s.prev[k])
                    }
                    val head = p.points[Staples.HEAD]
                    if (head.seen) for (h in intArrayOf(Staples.HAND0, Staples.HAND1)) {
                        val hand = p.points[h]
                        if (hand.seen && dist(head.pos, hand.pos) < 0.15f && hand.pos[1] > head.pos[1] - 0.05f) { s.headOnHand++; break }
                    }
                    // at rest: the pelvis moving under 0.1 m/s; 1 s windows
                    val pel = p.points[Staples.PELVIS]
                    val still = pel.seen && pel.speed < 0.1f
                    if (!still) closeWindow(s)
                    else {
                        if (s.window == null) { s.window = Array(Staples.POINTS) { Rest() }; s.windowStart = t }
                        val w = s.window!!
                        for (k in 0 until Staples.POINTS) {
                            val tr = p.points[k]
                            if (!tr.seen) continue
                            tr.predictAt(t + lead.toLong(), pr)
                            for (a in 0..2) { w[k].raw[a].add(tr.pos[a].toDouble()); w[k].smooth[a].add(tr.smooth[a].toDouble()); w[k].pred[a].add(pr[a].toDouble()) }
                        }
                        if (t - s.windowStart >= 1000) closeWindow(s)
                    }
                    for (h in intArrayOf(Staples.HAND0, Staples.HAND1)) {
                        val tr = p.points[h]
                        if (tr.seen && tr.speed > 0.8f) s.lag.add(dist(tr.pos, tr.smooth).toDouble())
                    }
                    if (csv != null) {
                        val row = StringBuilder("$t,${p.id},${"%.3f".format(p.stature)},${"%.3f".format(rh)},${p.crouching}")
                        for (k in 0 until Staples.POINTS) {
                            val tr = p.points[k]
                            tr.predictAt(t + lead.toLong(), pr)
                            row.append(",${tr.visibility.id}")
                            for (v in tr.pos) row.append(",%.3f".format(v))
                            for (v in tr.smooth) row.append(",%.3f".format(v))
                            for (v in pr) row.append(",%.3f".format(v))
                        }
                        csv.println(row)
                    }
                }
            }
        }
        csv?.close()
        println("track replay: $frames frames, %.1f s, ids %s, lead %.0f ms".format((t1 - t0) / 1000.0, ids.sorted(), lead))
        for (s in people.values.sortedByDescending { it.frames }) {
            if (s.frames < 30) continue
            closeWindow(s)
            println("  #%d %d frames  stature %.2f..%.2f  raw height %.2f..%.2f  head-on-hand %d".format(
                s.id, s.frames, s.statMin, s.statMax, s.rawMin, s.rawMax, s.headOnHand))
            println("     jumps >%.0f cm: %s".format(JUMP_M * 100, (0 until Staples.POINTS).joinToString(" ") { "${NAMES[it]} ${s.jumps[it]}" }))
            println("     rest σ cm (raw/smooth/pred, mean of 1 s windows): " + (0 until Staples.POINTS).filter { s.restSigma[it].n > 0 }
                .joinToString("  ") { k -> "%s %.1f/%.1f/%.1f".format(NAMES[k], mean(s.restRaw[k]) * 100, mean(s.restSigma[k]) * 100, mean(s.restPred[k]) * 100) })
            println("     hand |raw-smooth| moving: %.1f cm (n %d)".format(if (s.lag.n > 0) s.lag.sx / s.lag.n * 100 else Double.NaN, s.lag.n))
        }
    }

    private fun closeWindow(s: Person) {
        val w = s.window ?: return
        s.window = null
        for (k in 0 until Staples.POINTS) {
            if (w[k].raw[0].n < 10) continue
            s.restRaw[k].add(w[k].sigma(w[k].raw)); s.restSigma[k].add(w[k].sigma(w[k].smooth)); s.restPred[k].add(w[k].sigma(w[k].pred))
        }
    }

    private fun mean(s: Stat) = if (s.n > 0) s.sx / s.n else Double.NaN
    private fun dist(a: FloatArray, b: FloatArray): Float {
        val dx = a[0] - b[0]; val dy = a[1] - b[1]; val dz = a[2] - b[2]
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    companion object {
        const val JUMP_M = 0.15f
        val NAMES = arrayOf("head", "hand0", "hand1", "pelvis", "foot0", "foot1", "shoulder0", "shoulder1", "knee0", "knee1")
    }
}
