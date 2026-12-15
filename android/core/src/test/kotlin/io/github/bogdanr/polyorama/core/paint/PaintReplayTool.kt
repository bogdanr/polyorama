package io.github.bogdanr.polyorama.core.paint

import java.io.File
import kotlin.test.Test

/**
 * Dev tool, not a test (skipped unless PAINT_REPLAY is set; plan light-painting-kids v2 PK8): paint
 * traces (`POST /api/games/paint?action=trace`) through today's [PaintStudio], next to what the wall
 * did then (the trace's `down` column). Per person: the brush's down share, strokes a minute, the
 * longest strokes, strokes over 3 s, brush points lifted on the way to the pots, painters found again.
 * Children's traces stay on the DATA partition.
 *
 *   PAINT_REPLAY=<trace.csv>[:<trace.csv>...] hy300-build -q :core:test --tests '*PaintReplayTool*' -i
 */
class PaintReplayTool {
    private class Run { var frames = 0; var down = 0; var from = 0L; var to = 0L; var downFrom = 0L; val strokes = ArrayList<Long>() }

    private fun Run.feed(t: Long, d: Boolean) {
        if (frames == 0) from = t
        to = t; frames++
        if (d) { down++; if (downFrom == 0L) downFrom = t } else if (downFrom != 0L) { strokes.add(t - downFrom); downFrom = 0L }
    }

    private fun Run.line(): String {
        if (downFrom != 0L) { strokes.add(to - downFrom); downFrom = 0L }
        val min = (to - from) / 60_000.0
        val longest = strokes.sortedDescending().take(3).joinToString("/") { "%.1f".format(it / 1000.0) }
        return "down %.2f, %4.1f strokes/min, longest %s s, %d over 3 s".format(down.toFloat() / frames, strokes.size / min, longest, strokes.count { it > 3000 })
    }

    @Test fun replay() {
        val paths = System.getenv("PAINT_REPLAY") ?: return
        for (path in paths.split(':').filter { it.isNotBlank() }) {
            val rows = File(path).readLines().drop(1).map { it.split(',') }.filter { it.size >= 16 }
            // One row per camera frame and person (the trace repeats a frame for every drawn frame).
            val frames = rows.distinctBy { it[1] + "/" + it[2] }
            val s = PaintStudio()
            val wall = HashMap<String, Run>(); val now = HashMap<Int, Run>()
            for (r in frames) {
                val h = r[14].toFloat(); val t = r[0].toLong(); val person = r[2].toInt()
                s.hand(person, 0, r[10].toFloat() / h, r[11].toFloat() / h, r[12].toFloat() / 1000f, r[15].toFloat() / 100f, r[3] == "1", t)
                s.sweep(t)
                wall.getOrPut(r[2]) { Run() }.feed(t, r[13] == "1")
                // The person may have been found again under another painter: follow the id the studio has.
                now.getOrPut(person) { Run() }.feed(t, s.hands[person * 2]?.pen?.down == true)
            }
            println("== ${File(path).name}: ${frames.size} frames; studio: ${s.strokes.size} strokes, ${s.nearRail} points lifted near the pots, ${s.restored} painters found again")
            for ((p, w) in wall) {
                val stature = frames.filter { it[2] == p }.map { it[15].toInt() }.filter { it > 0 }.sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }
                println("  #$p (${stature} cm, ${w.frames} frames)\n    wall then: ${w.line()}\n    now:       ${now[p.toInt()]!!.line()}")
            }
        }
    }
}
