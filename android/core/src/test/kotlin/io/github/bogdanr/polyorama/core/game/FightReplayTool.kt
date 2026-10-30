package io.github.bogdanr.polyorama.core.game

import io.github.bogdanr.polyorama.core.kinect.BodyFrame.Staples
import io.github.bogdanr.polyorama.core.kinect.BodyPerson
import io.github.bogdanr.polyorama.core.kinect.Facing
import java.awt.BasicStroke
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test

/**
 * Dev tool, not a test (skipped unless FIGHT_REPLAY is set): replays a recorded body session
 * (`body2txt.py` lines: host_t t_ms id stature facing facing_deg left_hand crouching | name vis x y z conf ...)
 * through the game's own figure code ([FightSpace], [FightMoves], [FightPose]) and draws one PNG per
 * sample into FIGHT_REPLAY_OUT (`<host ms>.png`), the stick men as the wall draws them plus the
 * tracked joints (dots: white = seen, grey = held / fading). Recordings stay on the DATA partition.
 *
 *   FIGHT_REPLAY=<file> FIGHT_REPLAY_OUT=<dir> [FIGHT_REPLAY_FROM=<host s> FIGHT_REPLAY_TO=<host s>] \
 *     ./gradlew :core:test --tests '*FightReplayTool*'
 */
class FightReplayTool {
    @Test fun replay() {
        val src = System.getenv("FIGHT_REPLAY") ?: return
        val out = File(System.getenv("FIGHT_REPLAY_OUT") ?: return).apply { mkdirs() }
        val from = System.getenv("FIGHT_REPLAY_FROM")?.toDouble() ?: 0.0
        val to = System.getenv("FIGHT_REPLAY_TO")?.toDouble() ?: Double.MAX_VALUE
        val names = listOf("head", "hand0", "hand1", "pelvis", "foot0", "foot1", "shoulder0", "shoulder1", "knee0", "knee1")
        val persons = HashMap<Int, BodyPerson>()
        val moves = HashMap<Int, FightMoves>()
        val space = FightSpace()
        var lastT = Long.MIN_VALUE
        var n = 0
        File(src).forEachLine { line ->
            val f = line.split(' ')
            val host = f[0].toDouble()
            if (host < from || host > to) return@forEachLine
            val t = f[1].toLong(); val id = f[2].toInt()
            val p = persons.getOrPut(id) { BodyPerson(id, t) }
            p.stature = f[3].toFloat()
            p.facing = Facing.values().firstOrNull { it.id == f[4] } ?: Facing.UNKNOWN
            p.facingDeg = f[5].toFloat()
            p.leftHand = if (f[6] == "hand1") Staples.HAND1 else Staples.HAND0
            val seen = HashSet<Int>()
            var i = 8
            while (i + 5 < f.size) {
                val k = names.indexOf(f[i])
                if (k >= 0 && f[i + 1] == "seen") {
                    p.points[k].update(t, f[i + 2].toFloat(), f[i + 3].toFloat(), f[i + 4].toFloat(), 0.5f, 0.5f, f[i + 5].toFloat())
                    seen += k
                }
                i += 6
            }
            for (k in names.indices) if (k !in seen) p.points[k].miss(t, false)
            val pel = p.points[Staples.PELVIS]
            if (pel.known) { p.x = pel.pos[0]; p.z = pel.pos[2] }
            p.lastMs = t
            if (t == lastT) return@forEachLine // one frame per timestamp (the first person drives it)
            lastT = t
            // seats: the nearest person on each side of the middle
            for (s in 0..1) {
                val q = persons.values.filter { t - it.lastMs < 300 && (if (s == 0) it.x < 0 else it.x >= 0) }.maxByOrNull { it.lastMs }
                val inp = space.inputs[s]
                inp.timeS = t / 1000f
                if (q != null) {
                    space.place(s, space.track(s, q, 100f, t))
                    val mv = moves.getOrPut(q.id) { FightMoves() }
                    mv.update(q, emptyList(), t)
                    inp.crouch = mv.crouch; inp.guard = mv.guard
                    inp.handLift[0] = mv.handLift[0]; inp.handLift[1] = mv.handLift[1]
                } else { space.untrack(s, t); space.home(s); inp.crouch = 0f; inp.guard = false; inp.handLift.fill(Float.NaN) }
            }
            space.separate()
            for (s in 0..1) space.steps(s, t)
            space.build()
            ImageIO.write(draw(space, persons.values.filter { t - it.lastMs < 300 }), "png", File(out, "${(host * 1000).toLong()}.png"))
            n++
        }
        println("replay: $n frames -> $out")
    }

    private fun draw(sp: FightSpace, people: List<BodyPerson>): BufferedImage {
        val w = 640; val h = 360
        val im = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = im.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        val ground = h * 0.62f; val u = h * 0.40f
        g.color = Color(80, 80, 80); g.drawLine(0, ground.toInt(), w, ground.toInt())
        g.color = Color(150, 150, 150); g.drawLine(w / 2, (ground - 10).toInt(), w / 2, (ground + 10).toInt())
        val cols = arrayOf(Color(0x4F, 0xC3, 0xF7), Color(0xFF, 0xA7, 0x26))
        for (s in 0..1) {
            val p = sp.poses[s]; val sc = sp.scale[s]; val cx = w / 2 + sp.x[s] * u
            fun X(q: FloatArray) = (cx + q[0] * sc * u).toInt()
            fun Y(q: FloatArray) = (ground - q[1] * sc * u).toInt()
            g.color = cols[s]; g.stroke = BasicStroke(4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            fun seg(a: FloatArray, b: FloatArray) = g.drawLine(X(a), Y(a), X(b), Y(b))
            seg(p.neck, p.pelvis)
            for (k in 0..1) { seg(p.shoulder, p.elbow[k]); seg(p.elbow[k], p.hand[k]); seg(p.hip, p.knee[k]); seg(p.knee[k], p.foot[k]) }
            val r = (FightPose.HEAD_R * sc * u).toInt()
            g.drawOval(X(p.head) - r, Y(p.head) - r, 2 * r, 2 * r)
            // the tracked targets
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
        g.drawString(people.joinToString("  ") { "#${it.id} x=%.2f %s %.0f° st=%.2f".format(it.x, it.facing.id, it.facingDeg, it.stature) }, 8, h - 10)
        g.dispose()
        return im
    }
}
