package io.github.bogdanr.polyorama.core.game

import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.BodyPerson
import io.github.bogdanr.polyorama.core.kinect.BodyTracker
import io.github.bogdanr.polyorama.core.kinect.ProjCal
import io.github.bogdanr.polyorama.core.kinect.RoomFrame
import java.awt.BasicStroke
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO
import kotlin.test.Test

/**
 * Dev tool, not a test (skipped unless FIGHT_REC is set): the whole chain the wall runs, from the
 * unit's own body records (`kreplay <file.kdr> --rec2 <out>`: u32 length + kb_record2 per frame)
 * through [BodyTracker] (room frame from the unit's calibration, FIGHT_REC_CAL = its `proj_cal`)
 * and the game's figure code ([FightSpace], [FightMoves], [FightPose]). Writes FIGHT_REC_OUT/`<t_ms>.png`
 * (every FIGHT_REC_EVERY-th frame) and `figure.csv` (every frame: the figure's joints and the room
 * points behind them), for side-by-side sheets with the depth. Recordings stay on the DATA partition.
 *
 *   FIGHT_REC=<rec2> FIGHT_REC_CAL='<proj_cal>' FIGHT_REC_OUT=<dir> [FIGHT_REC_EVERY=3] \
 *     ./gradlew :core:test --tests '*FightRecReplayTool*'
 */
class FightRecReplayTool {
    @Test fun replay() {
        val src = System.getenv("FIGHT_REC") ?: return
        val out = File(System.getenv("FIGHT_REC_OUT") ?: return).apply { mkdirs() }
        val cal = ProjCal.decode(System.getenv("FIGHT_REC_CAL"))
        val every = System.getenv("FIGHT_REC_EVERY")?.toInt() ?: 3
        val lead = System.getenv("FIGHT_REC_LEAD")?.toFloat() ?: 100f
        val tracker = BodyTracker()
        val space = FightSpace()
        val moves = arrayOf(FightMoves(), FightMoves())
        val seat = IntArray(2) { -1 }
        val profiles = arrayOf(FightProfile(), FightProfile())
        // FIGHT_REC_SIDE=0|1: the recorded player's side (the game's seat), whatever half they start in
        val only = System.getenv("FIGHT_REC_SIDE")?.toInt()
        val csv = File(out, "figure.csv").printWriter()
        csv.println("t_ms,side,id,facing,facing_deg,room_x,crouch,guard," +
            (0..1).joinToString(",") { k -> "fig_hand${k}_x,fig_hand${k}_y,fig_elbow${k}_x,fig_elbow${k}_y" } +
            ",fig_head_x,fig_head_y,fig_pelvis_y," +
            listOf("head", "hand0", "hand1", "pelvis", "shoulder0", "shoulder1").joinToString(",") { "${it}_vis,${it}_x,${it}_y,${it}_z" })
        val pcsv = File(out, "punches.csv").printWriter().apply { println("t_ms,side,hand,zone") }
        var n = 0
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
                // seats as the game takes them: tall enough, nearest on each side, kept while seen
                for (s in 0..1) {
                    if (seat[s] >= 0 && tracker.person(seat[s]) == null) seat[s] = -1
                    if (only != null && s != only) continue
                    if (seat[s] < 0) seat[s] = tracker.people.filter { p ->
                        val r = p.raw
                        r != null && (r.height < 0f || r.height >= FightGame_MIN_PLAYER_M) && (only != null || (if (s == 0) p.x < 0f else p.x >= 0f)) && p.id != seat[1 - s]
                    }.minByOrNull { it.raw!!.dist }?.id ?: -1
                }
                for (s in 0..1) {
                    val p = if (seat[s] >= 0) tracker.person(seat[s]) else null
                    if (p != null) profiles[s].update(p, tracker.room, f.pitchDeg, if (s == 0) 1f else -1f, t) else profiles[s].reset()
                }
                for (s in 0..1) {
                    val i = space.inputs[s]
                    i.timeS = t / 1000f
                    val p = if (seat[s] >= 0) tracker.person(seat[s]) else null
                    if (p != null) {
                        space.place(s, space.track(s, p, lead, t, if (System.getenv("FIGHT_REC_NOPROF") == null) profiles[s] else null))
                        val o = if (seat[1 - s] >= 0) tracker.person(seat[1 - s]) else null
                        moves[s].update(p, tracker.events, t, o?.x ?: Float.NaN, o?.z ?: Float.NaN)
                        for (pm in moves[s].profilePunches(profiles[s], t)) pcsv.println("$t,$s,${pm.hand},${pm.zone}")
                        i.crouch = moves[s].crouch; i.guard = moves[s].guard
                        i.handLift[0] = moves[s].handLift[0]; i.handLift[1] = moves[s].handLift[1]
                    } else {
                        space.untrack(s, t); space.home(s); space.scale[s] = 1f
                        i.crouch = 0f; i.guard = false; i.handLift.fill(Float.NaN)
                    }
                }
                space.separate()
                for (s in 0..1) space.steps(s, t)
                space.build()
                for (s in 0..1) {
                    val p = if (seat[s] >= 0) tracker.person(seat[s]) else null
                    if (p == null) continue
                    val q = space.poses[s]; val i = space.inputs[s]
                    val row = StringBuilder("$t,$s,${p.id},${p.facing.id},${"%.0f".format(p.facingDeg)},${"%.3f".format(space.roomX[s])},${"%.2f".format(i.crouch)},${i.guard}")
                    for (k in 0..1) row.append(",%.3f,%.3f,%.3f,%.3f".format(q.hand[k][0], q.hand[k][1], q.elbow[k][0], q.elbow[k][1]))
                    row.append(",%.3f,%.3f,%.3f".format(q.head[0], q.head[1], q.pelvis[1]))
                    for (k in intArrayOf(BodyFrame.Staples.HEAD, BodyFrame.Staples.HAND0, BodyFrame.Staples.HAND1, BodyFrame.Staples.PELVIS,
                            BodyFrame.Staples.SHOULDER0, BodyFrame.Staples.SHOULDER1)) {
                        val tr = p.points[k]
                        row.append(",${tr.visibility.id},%.3f,%.3f,%.3f".format(tr.pos[0], tr.pos[1], tr.pos[2]))
                    }
                    csv.println(row)
                }
                if (n % every == 0) ImageIO.write(draw(space, profiles, tracker.people.filter { it.id == seat[0] || it.id == seat[1] }, t), "png", File(out, "$t.png"))
                n++
            }
        }
        csv.close(); pcsv.close()
        println("rec replay: $n frames -> $out")
    }

    private fun draw(sp: FightSpace, pr: Array<FightProfile>, people: List<BodyPerson>, t: Long): BufferedImage {
        val w = 640; val h = 360
        val im = BufferedImage(w + 300, h, BufferedImage.TYPE_INT_RGB)
        val g = im.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        // right panel: the profile reader, forward to the right, 1 m = 150 px
        for (s in 0..1) {
            val q = pr[s]; if (q.n == 0 || q.head[0].isNaN()) continue
            val ox = w + 120f; val oy = h - 20f; val m = 150f
            fun X(a: Float) = (ox + a * m).toInt()
            fun Y(y: Float) = (oy - y * m).toInt()
            g.color = Color(110, 110, 110)
            for (j in 0 until q.n) g.fillRect(X(q.ptA[j]), Y(q.ptY[j]), 2, 2)
            g.color = Color.WHITE; g.drawOval(X(q.head[0]) - 10, Y(q.head[1]) - 10, 20, 20)
            g.color = Color(0, 220, 0); g.fillOval(X(q.neck[0]) - 4, Y(q.neck[1]) - 4, 8, 8); g.fillOval(X(q.pelvis[0]) - 4, Y(q.pelvis[1]) - 4, 8, 8)
            for (k in 0..1) {
                g.color = if (k == 0) Color(255, 70, 70) else Color(255, 170, 0)
                val r = if (q.fistSeen[k]) 7 else 4
                if (q.fistSeen[k]) g.fillOval(X(q.fist[k][0]) - r, Y(q.fist[k][1]) - r, 2 * r, 2 * r) else g.drawOval(X(q.fist[k][0]) - r, Y(q.fist[k][1]) - r, 2 * r, 2 * r)
            }
        }
        val ground = h * 0.84f; val u = h * 0.54f
        g.color = Color(80, 80, 80); g.drawLine(0, ground.toInt(), w, ground.toInt())
        g.color = Color(150, 150, 150); g.drawLine(w / 2, (ground - 10).toInt(), w / 2, (ground + 10).toInt())
        val cols = arrayOf(Color(0xA6, 0xE2, 0x2E), Color(0xAE, 0x81, 0xFF))
        for (s in 0..1) {
            val p = sp.poses[s]; val sc = sp.scale[s]; val cx = w / 2 + sp.x[s] * u
            fun X(q: FloatArray) = (cx + q[0] * sc * u).toInt()
            fun Y(q: FloatArray) = (ground - q[1] * sc * u).toInt()
            g.color = cols[s]; g.stroke = BasicStroke(4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            fun seg(a: FloatArray, b: FloatArray) = g.drawLine(X(a), Y(a), X(b), Y(b))
            seg(p.neck, p.pelvis)
            for (k in 0..1) { seg(p.hip, p.knee[k]); seg(p.knee[k], p.foot[k]) }
            // arm 0 drawn solid, arm 1 thinner: which hand is which shows when they cross
            for (k in 0..1) {
                g.stroke = BasicStroke(if (k == 0) 5f else 2.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                seg(p.shoulder, p.elbow[k]); seg(p.elbow[k], p.hand[k])
            }
            g.stroke = BasicStroke(4f)
            val r = (FightPose.HEAD_R * sc * u).toInt()
            g.drawOval(X(p.head) - r, Y(p.head) - r, 2 * r, 2 * r)
            val inp = sp.inputs[s]
            for (j in 0 until FightPose.T_N) {
                val wgt = inp.trackW[j]
                if (wgt <= 0f) continue
                val q = inp.track[j]
                val x = (cx + q[0] * inp.facing * sc * u).toInt(); val y = (ground - q[1] * sc * u).toInt()
                g.color = if (wgt >= 1f) Color.WHITE else Color(140, 140, 140)
                g.fillOval(x - 3, y - 3, 6, 6)
            }
        }
        g.color = Color(200, 200, 200)
        g.drawString("t=$t  " + people.joinToString("  ") { "#${it.id} x=%.2f %s %.0f° st=%.2f".format(it.x, it.facing.id, it.facingDeg, it.stature) }, 8, 16)
        g.dispose()
        return im
    }

    private companion object {
        /** Mirrors FightGame.MIN_PLAYER_M (agent module). */
        const val FightGame_MIN_PLAYER_M = 0.9f
    }
}
