package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import io.github.bogdanr.polyorama.agent.kinect.BodyHub
import io.github.bogdanr.polyorama.agent.kinect.KinectFx
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.kinect.BodyEvent
import io.github.bogdanr.polyorama.core.kinect.BodyFrame.Staples
import io.github.bogdanr.polyorama.core.kinect.BodySnap
import io.github.bogdanr.polyorama.core.kinect.RoomFrame
import io.github.bogdanr.polyorama.core.kinect.InteractiveMode
import io.github.bogdanr.polyorama.core.kinect.PlayArea
import io.github.bogdanr.polyorama.core.kinect.Visibility
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * The fast body layer (body tracking v2, 5.2 / 5.3) on the [BodyRenderView] thread, fed by the
 * [BodyHub]: every frame starts from a fresh [BodySnap] predicted for the moment the light reaches
 * the wall ([BodyHub.displayLeadMs]).
 *
 * - **Body lab** ([InteractiveMode.DEBUG], replaces the old debug skeleton): raw (grey dot), smoothed
 *   (colour) and predicted (ring + lead line) points, a bright outline, per-person labels,
 *   event labels where they happen, live latency.
 * - **Fire in the hand** ([InteractiveMode.FIRE]): flames on each predicted hand.
 * - **Snowballs** ([InteractiveMode.SNOW]): a snowball in each hand; a throw flies it from the release
 *   point with the release velocity, then it splats on the wall.
 * - **Jump meter** ([InteractiveMode.JUMP]): each jump's height in cm over the jumper, and their best.
 */
class BodyLayer(ctx: Context, private val fx: KinectFx, private val hub: BodyHub, private val wall: () -> Int) :
    BodyRenderView(ctx, "body-render") {

    private val snap = BodySnap()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER }
    private val path = Path()
    private val rnd = Random(11)
    private val q = FloatArray(3)
    /** Picture px (x, y, px per metre) of each point's smoothed / predicted / raw position, per person. */
    private val px = Array(BodySnap.MAX) { FloatArray(Staples.POINTS * 3) }
    private val pxOk = Array(BodySnap.MAX) { BooleanArray(Staples.POINTS) }
    private val rawPx = FloatArray(Staples.POINTS * 3)
    /** The person's outline on the wall, shared with the adult Skin light ([WallOutline]). */
    private val outline = WallOutline()
    /** Lowest picture y of the last drawn outline, px (the picture can cut the legs while the sensor still sees the feet). */
    private var outlineBottom = 0f

    private val evBuf = ArrayList<BodyEvent>()
    private var lastEvMs = 0L
    /** On-wall event labels: x, y, born (ms), text. */
    private class Label(val x: Float, val y: Float, val at: Long, val text: String, val color: Int)
    private val labels = ArrayList<Label>()

    private var mode = InteractiveMode.OFF
    private var wasMode = InteractiveMode.OFF
    /** Hub listener that only keeps it active while this layer wants it. */
    private val keep = BodyHub.Listener { _, _ -> wakeOnFeed() }
    private var listening = false

    override fun active(): Boolean {
        mode = fx.mode
        // A calibration draws its patterns on the body window: no layer then (graphics memory).
        val want = mode.fast && !fx.calibrating
        if (want != listening) {
            if (want) hub.listen(keep) else hub.unlisten(keep)
            listening = want
        }
        return want
    }

    private fun wakeOnFeed() = wake()

    override fun onRelease() { if (listening) { hub.unlisten(keep); listening = false } }

    override fun render(c: Canvas, w: Int, h: Int, nowMs: Long, dt: Float) {
        if (mode != wasMode) { resetDemos(); wasMode = mode }
        val lead = hub.displayLeadMs
        val have = hub.snapshot(snap, nowMs + lead)
        if (have) fx.drawLagMs = (nowMs - snap.frameMs).toDouble().let { if (fx.drawLagMs == 0.0) it else fx.drawLagMs * 0.9 + it * 0.1 }
        evBuf.clear()
        hub.eventsSince(lastEvMs, evBuf)
        for (e in evBuf) if (e.tMs > lastEvMs) lastEvMs = e.tMs
        if (have) project(w, h)
        when (mode) {
            InteractiveMode.DEBUG -> lab(c, w, h, nowMs, have)
            InteractiveMode.FIRE -> fire(c, dt, have)
            InteractiveMode.SNOW -> snow(c, w, h, nowMs, dt, have)
            InteractiveMode.JUMP -> jump(c, nowMs, have)
            InteractiveMode.AREA -> area(c, w, h, have)
            else -> {}
        }
    }

    /** Maps every known point of every person to picture px (smoothed + predicted). */
    private fun project(w: Int, h: Int) {
        val r = snap.room
        for (i in 0 until snap.n) {
            val p = snap.people[i]
            for (k in 0 until Staples.POINTS) {
                val o = k * 3
                pxOk[i][k] = p.known(k) && r.toWallPx(p.pred[o], p.pred[o + 1], p.pred[o + 2], snap.pitchDeg, w, h, q)
                if (pxOk[i][k]) { px[i][o] = q[0]; px[i][o + 1] = q[1]; px[i][o + 2] = q[2] }
            }
        }
    }

    private fun resetDemos() {
        labels.clear(); nFlames = 0; balls.clear(); splats.clear(); best.clear(); popups.clear()
    }

    // ------------------------------------------------------------------ body lab (5.2)

    private fun lab(c: Canvas, w: Int, h: Int, now: Long, have: Boolean) {
        val r = snap.room
        outlineBottom = 0f
        if (have) for (i in 0 until snap.n) {
            val p = snap.people[i]
            val col = PERSON_COLORS[p.id % PERSON_COLORS.size]
            // outline (160x120 cells, depth mm), moved with the body's prediction ([WallOutline])
            if (outline.build(p, r, snap.pitchDeg, w, h)) {
                outlineBottom = max(outlineBottom, outline.bottom)
                outline.path(path)
                // Bright and thick so it shows in a lit room (owner 2026-10-19): opaque person colour
                // with a white core. The stick figure is gone: the outline already shows the body.
                stroke.color = col; stroke.strokeWidth = 10f
                c.drawPath(path, stroke)
                stroke.color = Color.WHITE; stroke.strokeWidth = 3f
                c.drawPath(path, stroke)
            }
            // raw / smoothed / predicted per point
            for (k in 0 until Staples.POINTS) {
                if (!p.known(k)) continue
                val o = k * 3
                val dim = p.vis[k] == Visibility.HIDDEN
                // Predicted point (where effects draw) = big hollow ring, so the raw (white) and
                // smoothed (colour) dots stay visible inside it (owner 2026-10-19).
                if (p.seen(k) && r.toWallPx(p.raw[o], p.raw[o + 1], p.raw[o + 2], snap.pitchDeg, w, h, q)) {
                    fill.color = Color.WHITE; c.drawCircle(q[0], q[1], 7f, fill)
                }
                if (r.toWallPx(p.smooth[o], p.smooth[o + 1], p.smooth[o + 2], snap.pitchDeg, w, h, q)) {
                    fill.color = if (dim) withAlpha(POINT_COLORS[k], 120) else POINT_COLORS[k]
                    c.drawCircle(q[0], q[1], 10f, fill)
                }
                if (pxOk[i][k]) {
                    val rad = when (k) {
                        Staples.HEAD -> 30f
                        Staples.SHOULDER0, Staples.SHOULDER1, Staples.KNEE0, Staples.KNEE1 -> 18f
                        else -> 24f
                    }
                    stroke.color = Color.BLACK; stroke.strokeWidth = 9f
                    c.drawCircle(px[i][o], px[i][o + 1], rad, stroke)
                    stroke.color = if (dim) withAlpha(POINT_COLORS[k], 120) else POINT_COLORS[k]; stroke.strokeWidth = 5f
                    c.drawCircle(px[i][o], px[i][o + 1], rad, stroke)
                }
            }
            // label over the head (or the pelvis)
            val at = if (pxOk[i][Staples.HEAD]) Staples.HEAD else if (pxOk[i][Staples.PELVIS]) Staples.PELVIS else -1
            if (at >= 0) {
                text.textSize = 26f; text.color = Color.WHITE
                val who = when (p.kid) { true -> "kid"; false -> "adult"; null -> "?" }
                val state = buildString {
                    append(p.facing.id)
                    if (p.crouching) append(" · crouch")
                    if (p.inAir) append(" · in air")
                    if (p.cutTop) append(" · head cut")
                    if (p.cutBottom) append(" · feet cut")
                }
                val y0 = px[i][at * 3 + 1] - 50f
                c.drawText(String.format(Locale.US, "#%d %s %.2f m", p.id, who, p.stature), px[i][at * 3], y0 - 30f, text)
                text.textSize = 22f
                c.drawText(state, px[i][at * 3], y0, text)
            }
        }
        // event labels where they happened
        for (e in evBuf) {
            val pos = e.pos
            val ok = pos != null && r.toWallPx(pos[0], pos[1], pos[2], snap.pitchDeg, w, h, q)
            val x = if (ok) q[0] else w / 2f; val y = if (ok) q[1] else h * 0.2f
            labels.add(Label(x, y, now, e.toString().substringBefore(" conf").let { s ->
                // The library's names are internal: "flick" is a fast hand (a punch, a swipe, a bat
                // swing), "kick" a fast foot. Say what it is, so the lab needs no glossary.
                when (e.kind) {
                    BodyEvent.Kind.JUMP -> String.format(Locale.US, "jump %.0f cm", e.value * 100)
                    BodyEvent.Kind.FLICK -> String.format(Locale.US, "hand fast %.1f m/s%s", e.speed, if (e.high) " high" else "")
                    BodyEvent.Kind.KICK -> String.format(Locale.US, "foot fast %.1f m/s", e.speed)
                    BodyEvent.Kind.THROW -> String.format(Locale.US, "throw %.1f m/s", e.speed)
                    else -> s
                }
            }, EVENT_COLORS[e.kind.ordinal % EVENT_COLORS.size]))
            if (labels.size > 24) labels.removeAt(0)
        }
        labels.removeAll { now - it.at > 1500 }
        for (l in labels) {
            val a = 1f - (now - l.at) / 1500f
            text.textSize = 30f; text.color = withAlpha(l.color, (255 * a).toInt())
            c.drawText(l.text, l.x, l.y - 40f * (1 - a), text)
        }
        // status line: latency
        text.textSize = 22f; text.color = Color.WHITE
        val feed = hub.feedLagMs
        val step = hub.stepMs
        c.drawText(String.format(Locale.US,
            "body lab · feed %.0f ms (step %.1f) · drawn %.0f ms after the frame · lead %d ms · %.0f fps · %d people · room %s%s",
            feed, step, fx.drawLagMs, hub.displayLeadMs, fps, if (have) snap.n else 0, r.source.id,
            if (r.facesWall) " (facing the wall)" else ""), w / 2f, 36f, text)
        text.textSize = 18f; text.color = 0xAAFFFFFF.toInt()
        c.drawText("ring = predicted for the wall · colour dot = smoothed · white dot = raw", w / 2f, 62f, text)
        // Cut off: by the Kinect (it can't see that part: a step helps, which way is the play-area
        // advice, as in the "where to stand" map) or only by the picture's edge (the Kinect still sees
        // it, there is just no picture there: no step brings the feet in; p1 2026-10-29, the picture
        // ends ~60 cm up at 1 m from the wall and "step back" made it worse).
        if (have) {
            var cutTop = false; var cutBottom = false; var move = PlayArea.Move.OK
            for (i in 0 until snap.n) {
                val p = snap.people[i]
                if (!p.cutTop && !p.cutBottom) continue
                cutTop = cutTop || p.cutTop; cutBottom = cutBottom || p.cutBottom
                val k = if (p.known(Staples.PELVIS)) Staples.PELVIS else if (p.known(Staples.HEAD)) Staples.HEAD else continue
                r.toCamera(p.smooth[k * 3], p.smooth[k * 3 + 1], p.smooth[k * 3 + 2], camTmp)
                val m = PlayArea.toRoom(PlayArea.advise(null, camTmp[2], camTmp[0], p.cutTop, p.cutBottom, snap.pitchDeg), r)
                if (move == PlayArea.Move.OK) move = m
            }
            val part = when {
                cutTop && cutBottom -> "head and feet"
                cutTop -> "head"
                cutBottom -> "feet"
                else -> null
            }
            val hint = when {
                part != null && move != PlayArea.Move.OK -> "the Kinect can't see your $part — ${MOVE_TEXT.getValue(move).lowercase(Locale.US)}"
                part != null -> "the Kinect can't see your $part"
                outlineBottom >= h - 6f -> "your legs go below the picture (feet still tracked)"
                else -> null
            }
            if (hint != null) {
                text.textSize = 30f; text.color = 0xFFFFCC55.toInt()
                c.drawText(hint, w / 2f, h - 34f, text)
            }
        }
    }

    // ------------------------------------------------------------------ fire in the hand (5.3)

    /** Flame particles: x, y, vx, vy (px/s), life (s), size (px). */
    private val flames = FloatArray(MAX_FLAMES * 6)
    private var nFlames = 0

    private fun fire(c: Canvas, dt: Float, have: Boolean) {
        if (have) for (i in 0 until snap.n) {
            val p = snap.people[i]
            for (k in intArrayOf(Staples.HAND0, Staples.HAND1)) {
                if (!pxOk[i][k] || !p.seen(k)) continue
                val o = k * 3
                val x = px[i][o]; val y = px[i][o + 1]; val m = px[i][o + 2]
                val fast = p.speed[k]
                // a steady core on the hand, so it never looks detached
                fill.color = 0xCCFFD27A.toInt(); c.drawCircle(x, y, 0.045f * m, fill)
                var n = (dt * (160 + 220 * min(fast, 3f))).toInt() + 1
                while (n-- > 0 && nFlames < MAX_FLAMES) {
                    val j = nFlames++ * 6
                    flames[j] = x + (rnd.nextFloat() - 0.5f) * 0.06f * m
                    flames[j + 1] = y + (rnd.nextFloat() - 0.5f) * 0.04f * m
                    flames[j + 2] = (rnd.nextFloat() - 0.5f) * 0.25f * m
                    flames[j + 3] = -(0.5f + rnd.nextFloat() * 0.6f) * m
                    flames[j + 4] = 0.35f + rnd.nextFloat() * 0.35f
                    flames[j + 5] = (0.05f + rnd.nextFloat() * 0.04f) * m
                }
            }
        }
        var j = 0
        for (k in 0 until nFlames) {
            val i = k * 6
            val life = flames[i + 4] - dt
            if (life <= 0f) continue
            val o = j * 6
            flames[o] = flames[i] + flames[i + 2] * dt
            flames[o + 1] = flames[i + 1] + flames[i + 3] * dt
            flames[o + 2] = flames[i + 2] * 0.96f
            flames[o + 3] = flames[i + 3] * 0.98f
            flames[o + 4] = life
            flames[o + 5] = flames[i + 5] * (1f - dt * 1.2f)
            // white-yellow core -> orange -> deep red as it rises and fades
            val t = (life / 0.7f).coerceIn(0f, 1f)
            val g = (60 + 190 * t).toInt(); val b = (40 * t * t).toInt()
            fill.color = Color.argb((60 + 180 * t).toInt(), 255, g, b)
            c.drawCircle(flames[o], flames[o + 1], flames[o + 5] * (0.4f + 0.6f * t), fill)
            j++
        }
        nFlames = j
    }

    // ------------------------------------------------------------------ snowballs (5.3)

    /** A flying ball in room metres. */
    private class Ball(val p: FloatArray, val v: FloatArray, var age: Float)
    private class Splat(val x: Float, val y: Float, val r: Float, val at: Long, val seed: Int)
    private val balls = ArrayList<Ball>()
    private val splats = ArrayList<Splat>()

    private fun snow(c: Canvas, w: Int, h: Int, now: Long, dt: Float, have: Boolean) {
        val r = snap.room
        for (e in evBuf) if (e.kind == BodyEvent.Kind.THROW) {
            val pos = e.pos ?: continue; val v = e.vec ?: continue
            if (balls.size < 12) balls.add(Ball(pos.copyOf(), v.copyOf(), 0f))
        }
        // splats first (behind)
        splats.removeAll { now - it.at > SPLAT_MS }
        for (s in splats) {
            val a = 1f - (now - s.at).toFloat() / SPLAT_MS
            val rr = Random(s.seed)
            fill.color = Color.argb((235 * min(1f, a * 1.5f)).toInt(), 245, 250, 255)
            c.drawCircle(s.x, s.y, s.r, fill)
            for (k in 0 until 9) {
                val ang = rr.nextFloat() * 6.283f; val d = s.r * (1.1f + rr.nextFloat() * 0.9f)
                c.drawCircle(s.x + kotlin.math.cos(ang) * d, s.y + sin(ang) * d, s.r * (0.18f + rr.nextFloat() * 0.25f), fill)
            }
        }
        // flying balls: ballistic in room metres; they hit the wall after ~0.45 s (or the floor)
        val it = balls.iterator()
        while (it.hasNext()) {
            val b = it.next()
            b.age += dt
            b.v[1] -= 9.81f * dt
            for (k in 0..2) b.p[k] += b.v[k] * dt
            val ok = r.toWallPx(b.p[0], b.p[1], b.p[2], snap.pitchDeg, w, h, q)
            val hitFloor = r.mountH > 0f && b.p[1] < 0.05f
            if (!ok || b.age > BALL_FLIGHT_S || hitFloor) {
                if (ok) splats.add(Splat(q[0], q[1], 0.16f * q[2], now, rnd.nextInt()))
                it.remove()
                continue
            }
            // it shrinks as it goes towards the wall (away from the light's origin)
            val rad = 0.07f * q[2] * (1f - 0.4f * b.age / BALL_FLIGHT_S)
            fill.color = 0xFFF5FAFF.toInt(); c.drawCircle(q[0], q[1], rad, fill)
            stroke.color = 0x66AACCFF; stroke.strokeWidth = 2f; c.drawCircle(q[0], q[1], rad, stroke)
        }
        // a snowball ready in each seen hand
        if (have) for (i in 0 until snap.n) {
            val p = snap.people[i]
            for (k in intArrayOf(Staples.HAND0, Staples.HAND1)) {
                if (!pxOk[i][k] || !p.seen(k)) continue
                val o = k * 3
                fill.color = 0xE6F5FAFF.toInt(); c.drawCircle(px[i][o], px[i][o + 1], 0.06f * px[i][o + 2], fill)
            }
        }
        if (splats.isEmpty() && balls.isEmpty()) hint(c, w, h, "Throw a snowball at the wall!")
    }

    // ------------------------------------------------------------------ jump meter (5.3)

    private val best = HashMap<Int, Float>()
    private class Popup(val id: Int, val cm: Int, val at: Long, val record: Boolean)
    private val popups = ArrayList<Popup>()

    private fun jump(c: Canvas, now: Long, have: Boolean) {
        for (e in evBuf) if (e.kind == BodyEvent.Kind.JUMP && e.value > 0.02f) {
            val cm = Math.round(e.value * 100)
            val rec = cm > (best[e.personId]?.let { Math.round(it * 100) } ?: 0)
            if (rec) best[e.personId] = e.value
            popups.add(Popup(e.personId, cm, now, rec))
        }
        popups.removeAll { now - it.at > 2500 }
        val acc = Design.accent(wall())
        if (have) for (i in 0 until snap.n) {
            val p = snap.people[i]
            val at = if (pxOk[i][Staples.HEAD]) Staples.HEAD else if (pxOk[i][Staples.PELVIS]) Staples.PELVIS else continue
            val x = px[i][at * 3]; val y = px[i][at * 3 + 1] - 0.35f * px[i][at * 3 + 2]
            // feet: green on the floor, orange in the air
            for (k in intArrayOf(Staples.FOOT0, Staples.FOOT1)) if (pxOk[i][k]) {
                fill.color = if (p.inAir) 0xFFFF9800.toInt() else 0xFF66BB6A.toInt()
                c.drawCircle(px[i][k * 3], px[i][k * 3 + 1], 14f, fill)
            }
            best[p.id]?.let { b ->
                text.textSize = 26f; text.color = withAlpha(acc, 230)
                c.drawText(String.format(Locale.US, "best %d cm", Math.round(b * 100)), x, y - 8f, text)
            }
            val pop = popups.lastOrNull { it.id == p.id } ?: continue
            val age = (now - pop.at) / 2500f
            val s = 1f + 0.4f * max(0f, 1f - age * 6f)
            text.textSize = 84f * s; text.color = withAlpha(if (pop.record) 0xFFFFD54F.toInt() else Color.WHITE, (255 * (1f - age)).toInt())
            c.drawText("${pop.cm} cm", x, y - 50f - 60f * age, text)
            if (pop.record) { text.textSize = 30f; c.drawText("new best!", x, y - 50f - 60f * age + 40f, text) }
        }
        if (best.isEmpty() && popups.isEmpty()) hint(c, width, height, "Jump as high as you can!")
    }

    // ------------------------------------------------------------------ play-area check (1.4)

    private val camTmp = FloatArray(3)
    private var areaKey = Float.NaN
    private var areaAdult: PlayArea? = null
    private var areaKid: PlayArea? = null

    /**
     * Where to stand: a top-down map (wall at the top) with the band where a whole adult (and a kid)
     * is in view, everyone's spot on it, and the advice over each person on the wall.
     */
    private fun area(c: Canvas, w: Int, h: Int, have: Boolean) {
        val r = snap.room
        val pitch = snap.pitchDeg
        val key = r.mountH * 1000f + Math.round(pitch).toFloat()
        if (key != areaKey) {
            areaKey = key
            areaAdult = PlayArea.of(r.mountH, pitch, 1.8f)
            areaKid = PlayArea.of(r.mountH, pitch, 1.2f)
        }
        val adult = areaAdult
        // map box: bottom middle of the picture; metres -> px
        val mw = w * 0.36f; val mh = h * 0.42f
        val left = (w - mw) / 2f; val top = h - mh - h * 0.04f
        val reach = PlayArea.FAR_LIMIT + 0.3f
        val s = min(mh / reach, mw / (2f * reach * 0.6f))
        val cxm = left + mw / 2f
        // camera spot: at the bottom looking up when it faces the wall, at the top otherwise
        val camY = if (r.facesWall) top + mh else top
        val dir = if (r.facesWall) -1f else 1f
        fun mx(camX: Float) = cxm + r.sx * camX * s
        fun my(f: Float) = camY + dir * f * s
        fill.color = 0xB0101418.toInt(); c.drawRect(left - 12f, top - 48f, left + mw + 12f, top + mh + 12f, fill)
        // the wall line
        stroke.color = 0x88FFFFFF.toInt(); stroke.strokeWidth = 4f
        c.drawLine(left, top - 30f, left + mw, top - 30f, stroke)
        text.textSize = 20f; text.color = 0xAAFFFFFF.toInt()
        c.drawText("wall", cxm, top - 36f, text)
        // full view wedge
        val wedgeF = reach
        val wedgeHalf = adult?.halfWidth(wedgeF) ?: (wedgeF * 0.543f)
        path.reset(); path.moveTo(mx(0f), my(0f)); path.lineTo(mx(-wedgeHalf), my(wedgeF)); path.lineTo(mx(wedgeHalf), my(wedgeF)); path.close()
        fill.color = 0x22FFFFFF; c.drawPath(path, fill)
        // bands: kid (pale), adult (green)
        for ((a, col) in listOf(areaKid to 0x3366BB6A, adult to 0x8866BB6A.toInt())) {
            a ?: continue
            path.reset()
            path.moveTo(mx(-a.halfWidth(a.zNear) + PlayArea.SIDE_MARGIN), my(a.zNear))
            path.lineTo(mx(a.halfWidth(a.zNear) - PlayArea.SIDE_MARGIN), my(a.zNear))
            path.lineTo(mx(a.halfWidth(a.zFar) - PlayArea.SIDE_MARGIN), my(a.zFar))
            path.lineTo(mx(-a.halfWidth(a.zFar) + PlayArea.SIDE_MARGIN), my(a.zFar))
            path.close()
            fill.color = col; c.drawPath(path, fill)
        }
        // the Kinect
        fill.color = Color.WHITE; c.drawCircle(mx(0f), my(0f), 10f, fill)
        // people
        var allOk = have && snap.n > 0
        if (have) for (i in 0 until snap.n) {
            val p = snap.people[i]
            val k = if (p.known(Staples.PELVIS)) Staples.PELVIS else if (p.known(Staples.HEAD)) Staples.HEAD else continue
            val o = k * 3
            r.toCamera(p.smooth[o], p.smooth[o + 1], p.smooth[o + 2], camTmp)
            val f = camTmp[2]; val x = camTmp[0]
            val band = if (p.kid == true) areaKid else adult
            val adv = PlayArea.advise(band, f, x, p.cutTop, p.cutBottom, pitch)
            val move = PlayArea.toRoom(adv, r)
            if (move != PlayArea.Move.OK) allOk = false
            val col = if (move == PlayArea.Move.OK) 0xFF66BB6A.toInt() else 0xFFFFA726.toInt()
            fill.color = col; c.drawCircle(mx(x), my(f), 16f, fill)
            text.textSize = 18f; text.color = Color.WHITE
            c.drawText("#${p.id}", mx(x), my(f) + 6f, text)
            // advice over the person on the wall
            val at = if (pxOk[i][Staples.HEAD]) Staples.HEAD else if (pxOk[i][Staples.PELVIS]) Staples.PELVIS else -1
            if (at >= 0) {
                text.textSize = 46f; text.color = col
                c.drawText(MOVE_TEXT.getValue(move), px[i][at * 3], px[i][at * 3 + 1] - 0.3f * px[i][at * 3 + 2], text)
            }
        }
        // headline
        text.textSize = 40f; text.color = Color.WHITE
        val head = when {
            r.mountH <= 0f -> "Kinect height unknown: advice from what it sees only"
            adult == null -> "No spot shows a whole adult: tilt the Kinect up (about 30° down)"
            !have || snap.n == 0 -> String.format(Locale.US, "Stand %.1f–%.1f m from the Kinect", adult.zNear, adult.zFar)
            allOk -> "Everyone is in view!"
            else -> "Not quite: follow the hint over your head"
        }
        c.drawText(head, w / 2f, h * 0.1f, text)
        text.textSize = 22f; text.color = 0xAAFFFFFF.toInt()
        c.drawText(String.format(Locale.US, "Kinect %.2f m high, tilt %.0f° · green = whole adult in view, pale = kids · room %s",
            r.mountH, pitch, r.source.id), w / 2f, h * 0.1f + 34f, text)
    }

    private fun hint(c: Canvas, w: Int, h: Int, s: String) {
        text.textSize = 40f; text.color = withAlpha(Color.WHITE, (160 + 60 * sin(System.currentTimeMillis() / 500.0)).toInt())
        c.drawText(s, w / 2f, h * 0.12f, text)
    }

    private fun withAlpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)

    companion object {
        private const val MAX_FLAMES = 700
        private const val BALL_FLIGHT_S = 0.45f
        private const val SPLAT_MS = 4000L
        private val MOVE_TEXT = mapOf(
            PlayArea.Move.OK to "Good spot!",
            PlayArea.Move.TOWARDS_WALL to "Step towards the wall",
            PlayArea.Move.AWAY_FROM_WALL to "Step back from the wall",
            PlayArea.Move.LEFT to "Step left",
            PlayArea.Move.RIGHT to "Step right",
        )
        private val PERSON_COLORS = intArrayOf(0xFF4FC3F7.toInt(), 0xFFFFB74D.toInt(), 0xFFAED581.toInt(), 0xFFF06292.toInt(), 0xFFBA68C8.toInt(), 0xFFFFF176.toInt())
        /** head, hand0, hand1, pelvis, foot0, foot1, shoulder0, shoulder1, knee0, knee1 */
        private val POINT_COLORS = intArrayOf(Color.YELLOW, Color.GREEN, Color.MAGENTA, 0xFF29B6F6.toInt(), 0xFFFF7043.toInt(), 0xFFFFA726.toInt(),
            Color.CYAN, Color.CYAN, 0xFFE040FB.toInt(), 0xFFE040FB.toInt())
        private val EVENT_COLORS = intArrayOf(Color.WHITE, Color.GRAY, 0xFFFFEB3B.toInt(), 0xFF80DEEA.toInt(), 0xFFFF8A65.toInt(),
            0xFFAED581.toInt(), 0xFF66BB6A.toInt(), 0xFFCE93D8.toInt(), 0xFFB39DDB.toInt(), 0xFF90CAF9.toInt(), 0xFFFFF59D.toInt(), 0xFFFFCC80.toInt())
    }
}
