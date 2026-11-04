package io.github.bogdanr.polyorama.core.paint

import java.io.File
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * How far the paint trails the hand and how much it shakes (LP3, owner 2026-11-03: "the brush
 * doesn't follow the hand closely"). A hand path with the camera's shake goes through the studio;
 * the lag is the time shift that best lines the painted point up with the hand, the shake the
 * painted point's spread while the hand holds still.
 *
 * With `PAINT_TRACE=<paint-trace.csv>` (from `POST /api/games/paint?action=trace` on a unit) it also
 * prints the same numbers for a real session: raw -> predicted (the feed) and raw -> painted.
 */
class PaintTraceTest {
    private val adult = 1.75f
    private val arm = PenPlane.armOf(adult)
    private val frameMs = 16L

    /** The best shift, frames, of [b] behind [a] (x, y pairs per frame), up to [max]. */
    private fun lag(ax: FloatArray, ay: FloatArray, bx: FloatArray, by: FloatArray, max: Int): Int {
        var best = 0; var bestErr = Double.MAX_VALUE
        for (sh in 0..max) {
            var e = 0.0; var n = 0
            for (i in max until ax.size) { val j = i - sh; e += hypot(bx[i] - ax[j], by[i] - ay[j]).let { it * it }; n++ }
            if (e / n < bestErr) { bestErr = e / n; best = sh }
        }
        return best
    }

    private fun spread(xs: FloatArray, ys: FloatArray, from: Int, to: Int): Float {
        val mx = xs.copyOfRange(from, to).average().toFloat(); val my = ys.copyOfRange(from, to).average().toFloat()
        var s = 0f
        for (i in from until to) s += (xs[i] - mx).let { it * it } + (ys[i] - my).let { it * it }
        return sqrt(s / (to - from))
    }

    @Test fun thePaintKeepsUpAndHoldsStill() {
        val s = PaintStudio()
        val rnd = Random(7)
        val shake = 0.003f            // ~2 px on 720 p, what the tracker's own filter leaves
        val circle = 90; val hold = 60
        val n = circle + hold
        val hx = FloatArray(n); val hy = FloatArray(n); val px = FloatArray(n); val py = FloatArray(n)
        var t = 100_000L
        for (i in 0 until n) {
            // a circle in 1.5 s (a quick, big gesture), then the hand held still where it ended
            val a = minOf(i, circle) / circle.toFloat() * 6.2831855f
            hx[i] = 0.7f + 0.2f * cos(a); hy[i] = 0.5f + 0.2f * sin(a)
            s.hand(1, 0, hx[i] + (rnd.nextFloat() - 0.5f) * 2 * shake, hy[i] + (rnd.nextFloat() - 0.5f) * 2 * shake, arm * 0.5f, adult, true, t)
            val h = s.hands[2]!!
            px[i] = h.x; py[i] = h.y
            t += frameMs
        }
        val lagMs = lag(hx.copyOf(circle), hy.copyOf(circle), px.copyOf(circle), py.copyOf(circle), 12) * frameMs
        val still = spread(px, py, circle + 20, n) * 720f
        val st = s.strokes.single()
        println("paint trace (synthetic): lag $lagMs ms, still spread ${"%.2f".format(still)} px, ${st.n} curve points")
        assertTrue(lagMs <= 50, "the paint trails the hand by $lagMs ms")
        assertTrue(still < 1.5f, "a still hand shakes the paint by $still px")
        // The held hand adds (almost) nothing to the line.
        val before = st.n
        for (i in 0 until 60) { s.hand(1, 0, hx[n - 1] + (rnd.nextFloat() - 0.5f) * 2 * shake, hy[n - 1], arm * 0.5f, adult, true, t); t += frameMs }
        assertTrue(st.n - before <= 6, "a still hand drew ${st.n - before} more points")
    }

    @Test fun aRecordedSession() {
        val path = System.getenv("PAINT_TRACE") ?: return
        val rows = File(path).readLines().drop(1).map { it.split(',') }.filter { it.size >= 15 && it[13] == "1" }
        if (rows.size < 30) { println("paint trace: only ${rows.size} painting frames in $path"); return }
        // One person, consecutive painting frames (the longest run).
        fun col(k: Int) = FloatArray(rows.size) { rows[it][k].toFloat() }
        val rx = col(4); val ry = col(5); val sx = col(6); val sy = col(7)
        val qx = col(8); val qy = col(9); val px = col(10); val py = col(11)
        val ms = rows.map { it[0].toLong() }
        val frame = ((ms.last() - ms.first()).toFloat() / (rows.size - 1)).coerceAtLeast(1f)
        val lagSmooth = lag(rx, ry, sx, sy, 15) * frame
        val lagPred = lag(rx, ry, qx, qy, 15) * frame
        val lagPaint = lag(rx, ry, px, py, 15) * frame
        // Shake: the painted point's frame-to-frame second difference (a smooth path has ~0).
        var j = 0.0
        for (i in 2 until rows.size) j += hypot(px[i] - 2 * px[i - 1] + px[i - 2], py[i] - 2 * py[i - 1] + py[i - 2]).toDouble()
        println("paint trace ($path, ${rows.size} painting frames, ${"%.1f".format(frame)} ms each): " +
            "raw->smooth ${lagSmooth.toInt()} ms, raw->pred ${lagPred.toInt()} ms, raw->paint ${lagPaint.toInt()} ms, " +
            "paint jerk ${"%.2f".format(j / (rows.size - 2))} px/frame²")
        replay(File(path).readLines().drop(1).map { it.split(',') }.filter { it.size >= 15 })
    }

    /**
     * The session's frames again through today's studio (LP5 tuning): how often the plausibility
     * gate held a point back and how many of those were real jumps, how often the brush parked,
     * and how many lines it made. Each held point is listed with how far it was off, so a held
     * real move (it must not happen) shows up.
     */
    private fun replay(all: List<List<String>>) {
        val s = PaintStudio()
        val byPerson = all.groupBy { it[2] }
        for ((person, rows) in byPerson) {
            var parks = 0; var wasParked = false
            for (r in rows) {
                val h = r[14].toFloat()
                val stature = if (r.size > 15) r[15].toFloat() / 100f else adult
                val t = r[0].toLong()
                val hd = s.hands[person.toInt() * 2]
                val before = s.gated
                s.hand(person.toInt(), 0, r[8].toFloat() / h, r[9].toFloat() / h, r[12].toFloat() / 1000f, stature, r[3] == "1", t)
                s.sweep(t)
                if (s.gated != before) println("  held back at $t: raw (${r[4]}, ${r[5]}), fed (${r[8]}, ${r[9]})" + (hd?.let { ", hand at (${Math.round(it.x * h)}, ${Math.round(it.y * h)})" } ?: ""))
                val parked = s.hands[person.toInt() * 2]?.parkedAt?.let { it != 0L } == true
                if (parked && !wasParked) parks++
                wasParked = parked
            }
            println("paint replay, person $person: ${rows.size} frames, ${s.strokes.count { it.painter == person.toInt() }} lines, " +
                "${s.gated} held back (${s.jumps} real jumps), $parks parks")
        }
    }
}
