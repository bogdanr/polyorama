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
import io.github.bogdanr.polyorama.agent.kinect.AutoCal
import io.github.bogdanr.polyorama.agent.kinect.KinectFx
import io.github.bogdanr.polyorama.agent.kinect.QuickCheck
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.kinect.AutoCalFit
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.Costume
import io.github.bogdanr.polyorama.core.kinect.InteractiveMode
import io.github.bogdanr.polyorama.core.kinect.KinectCam
import io.github.bogdanr.polyorama.core.kinect.Mirror
import io.github.bogdanr.polyorama.core.kinect.ProjCal
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * The body layer (plan kinect-interactive 3.1, 4-6): a transparent sub-panel window over the wall,
 * drawn with Canvas from [KinectFx] only while an interactive mode (or an engaged
 * gesture) wants it. Everything is code-drawn (plan D7: no licensed images) and mirrored ([Mirror]).
 *
 * - debug: moved to the body lab ([BodyLayer], body tracking v2), drawn on its own render thread;
 * - costumes: angel (halo + wings that open with the arms) or devil (horns + tail), per person;
 * - mirror: the silhouette sheds sparks, more with motion energy;
 * - calibration: the screens and stripes of the automatic Kinect -> projector calibration ([AutoCal]).
 *
 * Body points go through this unit's [ProjCal] when it has one (metres through the projector, so the
 * drawing lands on the body anywhere in the picture); without one, the plain [Mirror] picture.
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

    /** Animation while something moves (sparks): ~30 fps; else redraw only on feed frames. */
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
        cal = fx.cal
        pitch = f?.pitchDeg ?: 0f
        flip = fx.room.wallU(0f) != Mirror.wallU(0f)
        val auto = fx.auto
        val quick = fx.quick?.takeIf { it.show != QuickCheck.Show.NONE && it.show != QuickCheck.Show.PRIME }
        when {
            quick != null -> { drawQuick(c, quick, w, h); return }
            auto != null && (!auto.finished || now < fx.calibShownUntil) -> { drawAuto(c, auto, f, w, h, now); animate = !auto.scanning }
            // DEBUG (the body lab) and the v2 demos are drawn by [BodyLayer] on its render thread.
            fx.mode == InteractiveMode.COSTUMES -> f?.let { costumes(c, it, w, h) }
            fx.mode == InteractiveMode.MIRROR -> { f?.let { emit(it, w, h, dt) }; animate = drawSparks(c, dt) || f != null }
        }
        if (fx.engaged >= 0) { engagedMark(c, w, h, now); animate = true }
        if (now < fx.noticeUntil && !fx.calibrating) { staleNotice(c, w, h, now); animate = true }
        fx.quick?.takeIf { it.show == QuickCheck.Show.PRIME }?.let { primeQuick(c, it, w) }
        removeCallbacks(tick)
        if (animate) postDelayed(tick, 33)
    }

    // ---- shared --------------------------------------------------------------------------------

    /** This frame's calibration (null = plain mirror) and Kinect pitch. */
    private var cal: ProjCal? = null
    private var pitch = 0f
    private var flip = false
    private val pt = FloatArray(2)
    /** Kinect metres (level frame) of the last [place]d point, for the scale at that point. */
    private var pm: FloatArray? = null

    /**
     * Screen px of image point ([u], [v], 0..1) at depth [d] (m) into [pt]; false = not drawable
     * (behind the projector). Calibrated: Kinect metres through the projector; else the [Mirror] picture.
     */
    private fun place(u: Float, v: Float, d: Float, w: Int, h: Int): Boolean {
        val k = cal
        if (k != null && d > 0f) {
            val m = KinectCam.metres(u, v, d, k.levelPitch(pitch))
            val q = k.toPicture(m[0], m[1], m[2]) ?: return false
            pt[0] = q[0] * w; pt[1] = q[1] * h
            pm = m
        } else {
            pm = null
            val g = Mirror.toWall(u, v, w, h)
            // Kinect behind the players looking at the wall: its image is not a mirror (1.3).
            pt[0] = if (flip) w - g[0] else g[0]; pt[1] = h - g[1]
        }
        return true
    }

    private fun place(p: BodyFrame.Point, w: Int, h: Int) = place(p.u, p.v, p.d, w, h)

    /** Depth (m) of mask cell ([u], [v]): the person whose box holds it, else the nearest one; 0 = none. */
    private fun cellDepth(f: BodyFrame, u: Float, v: Float): Float {
        val gu = u * 160f; val gv = v * 120f
        var best = 0f
        for (p in f.people) {
            if (gu >= p.u0 && gu <= p.u1 + 1 && gv >= p.v0 && gv <= p.v1 + 1) return p.dist
            if (best == 0f || p.dist < best) best = p.dist
        }
        return best
    }

    /** Silhouette cells (80x60 mask) as soft squares. */
    private fun silhouette(c: Canvas, f: BodyFrame, w: Int, h: Int, color: Int) {
        if (f.mask == null) return
        val fr = Mirror.frame(w, h)
        fill.color = color
        for (y in 0 until f.maskH) for (x in 0 until f.maskW) {
            if (!f.maskAt(x, y)) continue
            val u = (x + 0.5f) / f.maskW; val v = (y + 0.5f) / f.maskH
            val d = cellDepth(f, u, v)
            if (!place(u, v, d, w, h)) continue
            // Cell size: the cell's metres (d * 1.0858 / maskW) at that depth, or the plain picture's cell.
            val cw: Float; val ch: Float
            if (pm != null) { cw = scale(d, w, h) * d * 1.0858f / f.maskW; ch = cw }
            else { cw = fr[2] / f.maskW; ch = fr[3] / f.maskH }
            c.drawRect(pt[0] - cw / 2, pt[1] - ch / 2, pt[0] + cw / 2, pt[1] + ch / 2, fill)
        }
    }

    /**
     * Wall px per body metre at the last [place]d point (calibrated: through the projector at its level
     * metres); else at depth [d] in the plain picture (57° over the frame).
     */
    private fun scale(d: Float, w: Int, h: Int): Float {
        val k = cal; val m = pm
        return if (k != null && m != null) k.pxPerM(m[0], m[1], m[2], w, h)
        else Mirror.frame(w, h)[2] / (max(d, 0.5f) * 1.0858f)
    }

    // ---- quick alignment check (QuickCheck) and its notice ---------------------------------------

    /**
     * The ~0.5 s the quick check is visible: the dots on black, then black alone (the camera
     * subtracts the two). Nothing else: any glow would be found as a dot. [QuickCheck.patches] =
     * black only behind the dots.
     */
    private fun drawQuick(c: Canvas, q: QuickCheck, w: Int, h: Int) {
        val id = q.showId
        val dots = q.show == QuickCheck.Show.DOTS
        val k = QuickCheck
        val r = k.DOT_R * w
        fill.color = Color.BLACK
        if (!q.patches) c.drawColor(Color.BLACK)
        else for (d in AutoCalFit.QUICK_DOTS) {
            val s = k.PATCH * h / 2
            c.drawRect(d[0].toFloat() * w - s, d[1].toFloat() * h - s, d[0].toFloat() * w + s, d[1].toFloat() * h + s, fill)
        }
        if (dots) {
            fill.color = Color.rgb(k.DOT_GREY, k.DOT_GREY, k.DOT_GREY)
            for (d in AutoCalFit.QUICK_DOTS) c.drawCircle(d[0].toFloat() * w, d[1].toFloat() * h, r, fill)
        }
        q.onDrawn(id)
    }

    /**
     * Over the normal picture, invisible (alpha 1/255): the dots once, so the GPU has the circle
     * shader before the check (the first one, compiled mid-check, delayed the dots past the camera's
     * frames: after every start round 1 saw only the launcher).
     */
    private fun primeQuick(c: Canvas, q: QuickCheck, w: Int) {
        val id = q.showId
        fill.color = Color.argb(1, 255, 255, 255)
        for (d in AutoCalFit.QUICK_DOTS) c.drawCircle(d[0].toFloat() * w, d[1].toFloat() * height, QuickCheck.DOT_R * w, fill)
        q.onDrawn(id)
    }

    /** The calibration is off (quick check): a calm banner at the bottom while an effect starts. */
    private fun staleNotice(c: Canvas, w: Int, h: Int, now: Long) {
        val left = (fx.noticeUntil - now) / 1000f
        val a = min(1f, min(left, (KinectFx.NOTICE_MS / 1000f - left)) / 0.6f).coerceIn(0f, 1f)
        val title = context.getString(R.string.kinect_calib_stale_notice)
        val hint = context.getString(R.string.kinect_calib_stale_hint)
        val bw = min(w * 0.8f, 1100f); val bh = 112f
        val y0 = h - bh - 48f
        rect.set((w - bw) / 2, y0, (w + bw) / 2, y0 + bh)
        fill.color = withAlpha(0xFF101418.toInt(), (215 * a).toInt())
        c.drawRoundRect(rect, 22f, 22f, fill)
        stroke.color = withAlpha(Design.wall(wall()), (255 * a).toInt()); stroke.strokeWidth = 4f
        c.drawRoundRect(rect, 22f, 22f, stroke)
        text.color = Color.WHITE; text.alpha = (255 * a).toInt()
        text.textSize = 34f; c.drawText(title, w / 2f, y0 + 46f, text)
        text.textSize = 24f; text.alpha = (200 * a).toInt(); c.drawText(hint, w / 2f, y0 + 86f, text)
        text.alpha = 255
    }

    // ---- automatic calibration (structured light) ----------------------------------------------

    private fun drawAuto(c: Canvas, a: AutoCal, f: BodyFrame?, w: Int, h: Int, now: Long) {
        a.drawnAt = now
        val pat = a.pattern
        if (a.scanning && pat != null) {
            // Nothing but the pattern: any text or glow would be decoded as stripes.
            drawPattern(c, pat, w, h)
            a.onDrawn(pat.id)
            return
        }
        val acc = Design.wall(wall())
        val age = (now - a.phaseAt) / 1000f
        c.drawColor(Color.BLACK)
        text.color = Color.WHITE
        when (a.phase) {
            AutoCal.Phase.INTRO -> {
                // A slowly breathing ring of light that "opens" the wall, with the title fading in.
                val k = min(1f, age / 1.2f)
                val r = min(w, h) * (0.18f + 0.04f * sin(now / 600.0).toFloat())
                for (i in 0 until 48) {
                    val ang = i / 48.0 * 2 * PI + now / 2500.0
                    val rr = r * (1f + 0.08f * sin(now / 400.0 + i).toFloat())
                    fill.color = withAlpha(acc, (90 + 120 * k).toInt())
                    c.drawCircle(w / 2f + (cos(ang) * rr).toFloat(), h / 2f + (sin(ang) * rr).toFloat(), 4f + 3f * k, fill)
                }
                text.alpha = (255 * k).toInt()
                text.textSize = 54f; c.drawText("Aligning with the room", w / 2f, h / 2f - 8f, text)
                text.textSize = 28f; c.drawText(if (a.wallOnly) "Keep out of the picture" else "Step out of the picture for a few seconds", w / 2f, h / 2f + 36f, text)
                if (a.warmLeftS > 0) c.drawText("The Kinect is warming up: ${a.warmLeftS} s", w / 2f, h / 2f + 76f, text)
                text.alpha = 255
            }
            AutoCal.Phase.PLACE, AutoCal.Phase.HOLD -> {
                // A soft figure outline in the middle: "stand here".
                val cx = w / 2f; val top = h * 0.18f; val bot = h * 0.92f
                val hold = a.phase == AutoCal.Phase.HOLD
                val glow = if (hold) 1f else 0.55f + 0.25f * sin(now / 500.0).toFloat()
                stroke.color = withAlpha(acc, (255 * glow).toInt()); stroke.strokeWidth = 6f
                val headR = (bot - top) * 0.085f
                c.drawCircle(cx, top + headR, headR, stroke)
                path.reset()
                val sh = top + headR * 2.4f; val sw = (bot - top) * 0.16f
                path.moveTo(cx - sw, sh + headR); path.quadTo(cx - sw, sh, cx, sh); path.quadTo(cx + sw, sh, cx + sw, sh + headR)
                path.lineTo(cx + sw * 0.8f, bot); path.lineTo(cx - sw * 0.8f, bot); path.close()
                c.drawPath(path, stroke)
                // the person, live (where the Kinect sees them, through the old mapping: just a hint)
                f?.let { silhouette(c, it, w, h, 0x40FFFFFF) }
                text.textSize = 40f
                if (hold) {
                    val left = ((a.holdUntil - now).coerceAtLeast(0) / 1000f)
                    c.drawText("Perfect. Keep still…", cx, h * 0.1f, text)
                    stroke.color = Color.WHITE; stroke.strokeWidth = 10f
                    val rr = min(w, h) * 0.07f
                    rect.set(cx - rr, h / 2f - rr, cx + rr, h / 2f + rr)
                    c.drawArc(rect, -90f, 360f * (1f - left / (AutoCal.HOLD_MS / 1000f)), false, stroke)
                    text.textSize = 44f; c.drawText("%.0f".format(kotlin.math.ceil(left.toDouble())), cx, h / 2f + 16f, text)
                } else {
                    c.drawText("Now stand here, about a metre from the wall", cx, h * 0.1f, text)
                    text.textSize = 26f
                    val d = a.personM
                    val wall = a.wallM
                    val hint = when {
                        d < 0 -> "Facing the wall, arms by your sides"
                        wall > 0 && wall - d < 0.6f -> "A little farther from the wall"
                        else -> "Good · %.1f m from the wall · keep still".format(wall - d)
                    }
                    c.drawText(hint, cx, h * 0.1f + 40f, text)
                    // nobody has to come: the wall alone is kept when the time runs out
                    val left = ((a.placeUntil - now).coerceAtLeast(0) + 999) / 1000
                    if (d < 0 && left in 1..30) c.drawText("Nobody? In $left s the wall alone is kept", cx, h * 0.92f + 30f, text)
                }
            }
            AutoCal.Phase.SCAN_WALL, AutoCal.Phase.SCAN_NEAR -> { // between patterns: plain black
                c.drawColor(Color.BLACK)
            }
            AutoCal.Phase.SOLVING -> {
                text.textSize = 36f; c.drawText("Solving…", w / 2f, h / 2f + 12f, text)
                stroke.color = acc; stroke.strokeWidth = 8f
                val rr = 70f
                rect.set(w / 2f - rr, h / 2f - rr, w / 2f + rr, h / 2f + rr)
                c.drawArc(rect, (now / 3 % 360).toFloat(), 90f, false, stroke)
            }
            AutoCal.Phase.DONE -> {
                // The points the fit used, appearing as a constellation (near ones warm, wall ones cool).
                val pts = a.shown
                if (pts != null) {
                    val n = pts.size / 3
                    val vis = min(n, (n * min(1f, age / 1.5f)).toInt())
                    for (i in 0 until vis) {
                        val d = pts[3 * i + 2]
                        fill.color = blend(0xFF4FC3F7.toInt(), 0xFFFFB74D.toInt(), d)
                        c.drawCircle(pts[3 * i] * w, pts[3 * i + 1] * h, 3.5f, fill)
                    }
                }
                text.textSize = 56f
                val (title, sub) = when (a.outcome) {
                    AutoCal.Outcome.STILL_ALIGNED -> "Still aligned" to "about %.1f cm · %d points on the wall".format(a.errorM * 100, a.wallPoints)
                    AutoCal.Outcome.REFRESHED -> "Re-aligned from the wall" to
                        "about %.1f cm on the wall · calibrate from the menu for the best fit".format(a.errorM * 100)
                    AutoCal.Outcome.PARTIAL -> "Partly aligned" to (if (a.nearPoints > 0)
                        "right on the wall, %d points on you · calibrate again for the best fit".format(a.nearPoints)
                        else "right on the wall · calibrate again with someone in front for the best fit")
                    else -> "Aligned" to "about %.1f cm · %d points on the wall, %d on you".format(a.errorM * 100, a.wallPoints, a.nearPoints)
                }
                c.drawText(title, w / 2f, h / 2f - 10f, text)
                text.textSize = 28f
                c.drawText(sub, w / 2f, h / 2f + 36f, text)
            }
            AutoCal.Phase.FAILED -> {
                text.textSize = 48f; c.drawText("Couldn't align", w / 2f, h / 2f - 10f, text)
                text.textSize = 26f; c.drawText(a.error.orEmpty().take(110), w / 2f, h / 2f + 34f, text)
            }
        }
    }

    /** Full-picture Gray-code stripes (or solid white / black) of [AutoCal]; the grid matches `kcal.c`. */
    private fun drawPattern(c: Canvas, p: AutoCal.Pattern, w: Int, h: Int) {
        if (p.axis < 0) { c.drawColor(if (p.inverse) Color.BLACK else Color.WHITE); return }
        c.drawColor(Color.BLACK)
        fill.color = Color.WHITE
        val n = if (p.axis == 0) AutoCal.NX else AutoCal.NY
        val size = if (p.axis == 0) w else h
        var i = 0
        while (i < n) {
            val lit = ((i xor (i shr 1)) shr p.bit and 1 == 1) != p.inverse
            var j = i
            while (j + 1 < n && (((j + 1) xor ((j + 1) shr 1)) shr p.bit and 1 == 1) != p.inverse == lit) j++
            if (lit) {
                // exact integer edges, so neighbouring cells meet without seams
                val a0 = (i.toLong() * size / n).toFloat(); val a1 = ((j + 1).toLong() * size / n).toFloat()
                if (p.axis == 0) c.drawRect(a0, 0f, a1, h.toFloat(), fill) else c.drawRect(0f, a0, w.toFloat(), a1, fill)
            }
            i = j + 1
        }
    }

    private fun withAlpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)

    private fun blend(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        fun ch(s: Int) = (((a shr s) and 255) * (1 - k) + ((b shr s) and 255) * k).toInt() shl s
        return (0xFF shl 24) or ch(16) or ch(8) or ch(0)
    }

    // ---- costumes (4.1-4.4) --------------------------------------------------------------------

    private fun costumes(c: Canvas, f: BodyFrame, w: Int, h: Int) {
        val map = fx.costumeMap
        val t = SystemClock.elapsedRealtime() / 1000.0
        for (p in f.people) {
            val k = map[p.id] ?: continue
            if (!p.hasHead || !place(p.head, w, h)) continue
            val hx = pt[0]; val hy = pt[1]
            val m = scale(p.head.d, w, h)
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
        if (!place((p.u0 + p.u1) / 320f, (p.v0 + (p.v1 - p.v0) * 0.55f) / 120f, p.dist, w, h)) return
        val cx = pt[0]
        val hy = pt[1]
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
            val u = (x + 0.5f) / f.maskW; val v = (y + 0.5f) / f.maskH
            if (!place(u, v, cellDepth(f, u, v), w, h)) continue
            val i = nSparks++ * 6
            sparks[i] = pt[0]; sparks[i + 1] = pt[1]
            sparks[i + 2] = (rnd.nextFloat() - 0.5f) * 80f; sparks[i + 3] = -40f - rnd.nextFloat() * 120f * (1 + energy * 4)
            sparks[i + 4] = 1.2f + rnd.nextFloat(); sparks[i + 5] = rnd.nextFloat()
            budget--
        }
    }

    private fun drawSparks(c: Canvas, dt: Float): Boolean {
        var j = 0
        val acc = Design.wall(wall())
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

    // ---- gestures (8.2) --------------------------------------------------------------------------

    private fun engagedMark(c: Canvas, w: Int, h: Int, now: Long) {
        // A hand mark top right; the last gesture's name for a moment.
        val x = w - 80f; val y = 80f
        fill.color = 0xAA000000.toInt(); c.drawCircle(x, y, 44f, fill)
        stroke.color = Design.wall(wall()); stroke.strokeWidth = 6f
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
