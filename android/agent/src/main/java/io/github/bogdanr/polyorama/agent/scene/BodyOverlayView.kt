package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.kinect.KinectFx
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.Costume
import io.github.bogdanr.polyorama.core.kinect.InteractiveMode
import io.github.bogdanr.polyorama.core.kinect.Mirror
import io.github.bogdanr.polyorama.core.kinect.Pong
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * The body layer (plan kinect-interactive 3.1, 4-6): a transparent sub-panel window over the wall,
 * drawn with Canvas from [KinectFx] only while an interactive mode (or a peer's pong, or an engaged
 * gesture) wants it. Everything is code-drawn (plan D7: no licensed images) and mirrored ([Mirror]).
 *
 * - debug: silhouette cells, head and hands, track ids;
 * - costumes: angel (halo + wings that open with the arms) or devil (horns + tail), per person;
 * - mirror: the silhouette sheds sparks, more with motion energy;
 * - pong: paddles, ball and score on this wall's slice of the shared court.
 */
class BodyOverlayView(ctx: Context, private val fx: KinectFx, private val wall: () -> Int) : View(ctx) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER }
    private val path = Path()
    private val rect = RectF()
    private val rnd = Random(7)

    // Mirror sparks: x, y, vx, vy, life (s), hue.
    private val sparks = FloatArray(MAX_SPARKS * 6)
    private var nSparks = 0
    private var lastDraw = 0L

    /** Animation while something moves (sparks, pong ball): ~30 fps; else redraw only on feed frames. */
    private val tick = object : Runnable {
        override fun run() { invalidate() }
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.elapsedRealtime()
        val dt = if (lastDraw == 0L) 0.033f else min(0.1f, (now - lastDraw) / 1000f)
        lastDraw = now
        val w = width; val h = height
        val f = fx.frame?.takeIf { now - fx.frameAt < 1500 }
        if (f != null) {
            val lag = (now - f.tMs).toDouble()
            fx.drawLagMs = if (fx.drawLagMs == 0.0) lag else fx.drawLagMs * 0.9 + lag * 0.1
        }
        var animate = false
        val pong = fx.pongView()
        when {
            pong != null -> { drawPong(c, pong, w, h); f?.let { silhouette(c, it, w, h, 0x30FFFFFF) }; animate = true }
            fx.mode == InteractiveMode.DEBUG -> f?.let { debug(c, it, w, h) }
            fx.mode == InteractiveMode.COSTUMES -> f?.let { costumes(c, it, w, h) }
            fx.mode == InteractiveMode.MIRROR -> { f?.let { emit(it, w, h, dt) }; animate = drawSparks(c, dt) || f != null }
        }
        if (fx.engaged >= 0) { engagedMark(c, w, h, now); animate = true }
        removeCallbacks(tick)
        if (animate) postDelayed(tick, 33)
    }

    // ---- shared --------------------------------------------------------------------------------

    private fun wx(u: Float, w: Int, h: Int) = Mirror.toWall(u, 0f, w, h)[0]
    private fun wy(v: Float, w: Int, h: Int) = h - Mirror.toWall(0f, v, w, h)[1]

    /** Silhouette cells (80x60 mask) as soft squares. */
    private fun silhouette(c: Canvas, f: BodyFrame, w: Int, h: Int, color: Int) {
        if (f.mask == null) return
        val fr = Mirror.frame(w, h)
        val cw = fr[2] / f.maskW; val ch = fr[3] / f.maskH
        fill.color = color
        for (y in 0 until f.maskH) for (x in 0 until f.maskW) {
            if (!f.maskAt(x, y)) continue
            val u = (x + 0.5f) / f.maskW; val v = (y + 0.5f) / f.maskH
            val px = wx(u, w, h); val py = wy(v, w, h)
            c.drawRect(px - cw / 2, py - ch / 2, px + cw / 2, py + ch / 2, fill)
        }
    }

    /** Wall px per metre at depth d (the mirrored image: 57° wide over the frame width). */
    private fun pxPerM(d: Float, w: Int, h: Int) = Mirror.frame(w, h)[2] / (max(d, 0.5f) * 1.0858f)

    // ---- debug (3.1) ---------------------------------------------------------------------------

    private fun debug(c: Canvas, f: BodyFrame, w: Int, h: Int) {
        silhouette(c, f, w, h, 0x5533AAFF)
        text.textSize = 28f
        for (p in f.people) {
            if (p.hasHead) { fill.color = Color.YELLOW; c.drawCircle(wx(p.head.u, w, h), wy(p.head.v, w, h), 18f, fill) }
            for (i in 0..1) if (p.hasHand(i)) {
                fill.color = if (i == 0) Color.GREEN else Color.MAGENTA
                c.drawCircle(wx(p.hands[i].u, w, h), wy(p.hands[i].v, w, h), 14f, fill)
            }
            val tx = wx((p.u0 + p.u1) / 320f, w, h); val ty = wy(p.v0 / 120f, w, h) - 30f
            c.drawText("#${p.id} ${p.postureName} ${"%.1f".format(p.dist)} m${if (p.child == true) " child" else ""}", tx, ty, text)
        }
        text.textSize = 22f
        c.drawText("feed ${"%.0f".format(fx.feedLagMs)} ms · draw ${"%.0f".format(fx.drawLagMs)} ms · ${f.people.size} people", w / 2f, 40f, text)
    }

    // ---- costumes (4.1-4.4) --------------------------------------------------------------------

    private fun costumes(c: Canvas, f: BodyFrame, w: Int, h: Int) {
        val map = fx.costumeMap
        val t = SystemClock.elapsedRealtime() / 1000.0
        for (p in f.people) {
            val k = map[p.id] ?: continue
            if (!p.hasHead) continue
            val hx = wx(p.head.u, w, h); val hy = wy(p.head.v, w, h)
            val m = pxPerM(p.head.d, w, h)
            val headR = 0.11f * m
            // Shoulders ~0.25 m below the head top, wings open with the higher hand.
            val sy = hy + 0.28f * m
            val lift = p.hands.indices.filter { p.hasHand(it) }.maxOfOrNull { p.hands[it].y - (p.head.y - 0.3f) }?.coerceIn(-0.6f, 0.4f) ?: 0f
            val open = (0.5f + lift).coerceIn(0.1f, 1f)
            when (k) {
                Costume.ANGEL -> {
                    wings(c, hx, sy, m, open, t)
                    // halo
                    stroke.color = 0xFFFFE27A.toInt(); stroke.strokeWidth = 0.025f * m
                    rect.set(hx - headR * 1.1f, hy - headR * 1.6f, hx + headR * 1.1f, hy - headR * 1.0f)
                    glow(c, 0x55FFE27A) { c.drawOval(rect, stroke) }
                    c.drawOval(rect, stroke)
                }
                Costume.DEVIL -> {
                    horns(c, hx, hy + headR * 0.6f, headR)
                    tail(c, p, w, h, m, t)
                }
            }
        }
    }

    private inline fun glow(c: Canvas, color: Int, draw: () -> Unit) {
        val sw = stroke.strokeWidth; val col = stroke.color
        stroke.color = color; stroke.strokeWidth = sw * 3f
        draw()
        stroke.color = col; stroke.strokeWidth = sw
    }

    private fun wings(c: Canvas, x: Float, y: Float, m: Float, open: Float, t: Double) {
        val flap = (sin(t * 3.0) * 0.08).toFloat()
        for (side in intArrayOf(-1, 1)) {
            val span = 0.75f * m
            val a = (-0.35f - open * 0.9f + flap).toDouble() // angle above horizontal (rad, up = negative y)
            val tipX = x + side * (span * cos(a)).toFloat()
            val tipY = y + (span * sin(a)).toFloat()
            path.reset()
            path.moveTo(x + side * 0.05f * m, y)
            path.cubicTo(x + side * 0.3f * m, y - 0.35f * m * open, tipX - side * 0.1f * m, tipY - 0.1f * m, tipX, tipY)
            // lower edge in feathered scallops back to the body
            val n = 5
            for (i in 1..n) {
                val k = i / n.toFloat()
                val ex = tipX + (x + side * 0.05f * m - tipX) * k
                val ey = tipY + (y + 0.35f * m - tipY) * k
                path.quadTo(ex + side * 0.04f * m, ey + 0.12f * m, ex, ey)
            }
            path.close()
            fill.color = 0x66FFFFFF
            c.drawPath(path, fill)
            stroke.color = 0xCCFFFFFF.toInt(); stroke.strokeWidth = 0.012f * m
            c.drawPath(path, stroke)
        }
    }

    private fun horns(c: Canvas, x: Float, y: Float, r: Float) {
        fill.color = 0xFFE0281E.toInt()
        for (side in intArrayOf(-1, 1)) {
            path.reset()
            val bx = x + side * r * 0.55f; val by = y - r * 1.35f
            path.moveTo(bx - side * r * 0.25f, by)
            path.quadTo(bx + side * r * 0.35f, by - r * 0.4f, bx + side * r * 0.45f, by - r * 1.1f)
            path.quadTo(bx + side * r * 0.05f, by - r * 0.5f, bx + side * r * 0.2f, by + r * 0.05f)
            path.close()
            c.drawPath(path, fill)
        }
    }

    private fun tail(c: Canvas, p: BodyFrame.Person, w: Int, h: Int, m: Float, t: Double) {
        // From the hips (~45 % down the box), swinging out to the side away from the wall centre.
        val cx = wx((p.u0 + p.u1) / 320f, w, h)
        val hy = wy((p.v0 + (p.v1 - p.v0) * 0.55f) / 120f, w, h)
        val side = if (cx < w / 2f) -1 else 1
        val sw = sin(t * 2.2).toFloat()
        val ex = cx + side * (0.55f + 0.1f * sw) * m; val ey = hy + (0.25f - 0.15f * sw) * m
        path.reset()
        path.moveTo(cx, hy)
        path.cubicTo(cx + side * 0.25f * m, hy + 0.45f * m, ex - side * 0.2f * m, ey + 0.2f * m, ex, ey)
        stroke.color = 0xFFE0281E.toInt(); stroke.strokeWidth = 0.03f * m
        c.drawPath(path, stroke)
        // spade tip
        path.reset()
        val s = 0.07f * m
        path.moveTo(ex, ey - s); path.lineTo(ex + s * 0.8f, ey + s * 0.3f); path.lineTo(ex, ey + s * 0.1f); path.lineTo(ex - s * 0.8f, ey + s * 0.3f); path.close()
        fill.color = 0xFFE0281E.toInt(); c.drawPath(path, fill)
    }

    // ---- magic mirror (5.1) ---------------------------------------------------------------------

    private fun emit(f: BodyFrame, w: Int, h: Int, dt: Float) {
        if (f.mask == null) return
        val energy = f.people.maxOfOrNull { it.energy } ?: 0f
        // edge cells: in the mask with an empty neighbour
        val rate = (60 + energy * 900).coerceAtMost(900f) // sparks per second
        var budget = (rate * dt).toInt() + if (rnd.nextFloat() < (rate * dt) % 1) 1 else 0
        var tries = 0
        while (budget > 0 && tries < 400 && nSparks < MAX_SPARKS) {
            tries++
            val x = rnd.nextInt(1, f.maskW - 1); val y = rnd.nextInt(1, f.maskH - 1)
            if (!f.maskAt(x, y)) continue
            if (f.maskAt(x - 1, y) && f.maskAt(x + 1, y) && f.maskAt(x, y - 1) && f.maskAt(x, y + 1)) continue
            val i = nSparks++ * 6
            sparks[i] = wx((x + 0.5f) / f.maskW, w, h); sparks[i + 1] = wy((y + 0.5f) / f.maskH, w, h)
            sparks[i + 2] = (rnd.nextFloat() - 0.5f) * 80f; sparks[i + 3] = -40f - rnd.nextFloat() * 120f * (1 + energy * 4)
            sparks[i + 4] = 1.2f + rnd.nextFloat(); sparks[i + 5] = rnd.nextFloat()
            budget--
        }
    }

    private fun drawSparks(c: Canvas, dt: Float): Boolean {
        var j = 0
        val acc = Design.accent(wall())
        for (k in 0 until nSparks) {
            val i = k * 6
            val life = sparks[i + 4] - dt
            if (life <= 0) continue
            val o = j * 6
            sparks[o] = sparks[i] + sparks[i + 2] * dt; sparks[o + 1] = sparks[i + 1] + sparks[i + 3] * dt
            sparks[o + 2] = sparks[i + 2] * 0.98f; sparks[o + 3] = sparks[i + 3] * 0.99f - 6f * dt
            sparks[o + 4] = life; sparks[o + 5] = sparks[i + 5]
            val a = (min(1f, life) * 255).toInt()
            fill.color = if (sparks[o + 5] < 0.5f) Color.argb(a, 255, 240, 200) else (acc and 0x00FFFFFF) or (a shl 24)
            c.drawCircle(sparks[o], sparks[o + 1], 2f + 3f * min(1f, life), fill)
            j++
        }
        nSparks = j
        return nSparks > 0
    }

    // ---- pong (6.1-6.3) -------------------------------------------------------------------------

    private fun drawPong(c: Canvas, p: Pong, w: Int, h: Int) {
        val svc = AgentService.instance ?: return
        val now = svc.showMs()
        val me = wall()
        val x0 = me * 16.0 / 9.0
        val scale = h.toFloat() // 1 world unit = wall height
        fun sx(x: Double) = ((x - x0) * scale).toFloat()
        fun sy(y: Double) = (h - y * scale).toFloat()
        // court edges and the centre line (if on this wall)
        stroke.color = 0x55FFFFFF; stroke.strokeWidth = 4f
        c.drawLine(0f, sy(1.0) + 2, w.toFloat(), sy(1.0) + 2, stroke)
        c.drawLine(0f, sy(0.0) - 2, w.toFloat(), sy(0.0) - 2, stroke)
        val mid = sx(p.worldW / 2)
        if (mid in 0f..w.toFloat()) {
            stroke.pathEffect = android.graphics.DashPathEffect(floatArrayOf(18f, 18f), 0f)
            c.drawLine(mid, 0f, mid, h.toFloat(), stroke)
            stroke.pathEffect = null
            text.textSize = 96f; text.color = 0x99FFFFFF.toInt()
            c.drawText("${p.scoreL}", mid - 120f, 130f, text)
            c.drawText("${p.scoreR}", mid + 120f, 130f, text)
            text.color = Color.WHITE
        }
        fill.color = Design.accent(0)
        for ((x, pad) in listOf(p.xL to p.padL, p.xR to p.padR)) {
            val px = sx(x)
            if (px < -40 || px > w + 40) continue
            c.drawRoundRect(px - 10f, sy(pad + Pong.HALF), px + 10f, sy(pad - Pong.HALF), 10f, 10f, fill)
        }
        val b = fx.ballAt(now)
        val bx = sx(b[0])
        if (bx > -50 && bx < w + 50) {
            fill.color = Color.WHITE
            c.drawCircle(bx, sy(b[1]), (Pong.R * scale).toFloat(), fill)
        }
    }

    // ---- gestures (8.2) --------------------------------------------------------------------------

    private fun engagedMark(c: Canvas, w: Int, h: Int, now: Long) {
        // A hand mark top right; the last gesture's name for a moment.
        val x = w - 80f; val y = 80f
        fill.color = 0xAA000000.toInt(); c.drawCircle(x, y, 44f, fill)
        stroke.color = Design.accent(wall()); stroke.strokeWidth = 6f
        val pulse = (sin(now / 300.0 * PI) * 4).toFloat()
        c.drawCircle(x, y, 36f + pulse, stroke)
        text.textSize = 40f; c.drawText("✋", x, y + 14f, text)
        if (now - fx.lastGestureAt < 1200 && fx.lastGesture.isNotEmpty()) {
            text.textSize = 26f
            c.drawText(fx.lastGesture.replace('_', ' '), x - 10f, y + 84f, text)
        }
    }

    companion object {
        const val MAX_SPARKS = 900
    }
}
