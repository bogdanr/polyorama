package io.github.bogdanr.polyorama.agent.launcher

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.kinect.DuckGame
import io.github.bogdanr.polyorama.core.game.duck.DuckLevel
import io.github.bogdanr.polyorama.core.game.duck.DuckOthers
import io.github.bogdanr.polyorama.core.game.duck.DuckShape
import io.github.bogdanr.polyorama.core.game.duck.DuckWorld
import io.github.bogdanr.polyorama.core.game.duck.DuckWorld.Fx
import io.github.bogdanr.polyorama.core.game.duck.DuckWorld.Mode
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/**
 * The sly duck (plan 2026-12-24-polyorama-ball-games-v1) on the Kinect's wall: full screen in front of the launcher, like
 * [FightActivity]. The game is [DuckGame] in the agent service; this screen draws it and takes the remote: OK = from the
 * start, left / right = level, Back = menu.
 */
class DuckActivity : Activity() {
    companion object {
        @Volatile var current: DuckActivity? = null
            private set
        /** A look at the pond without a Kinect's feed (`action=open&preview=1`). */
        const val EXTRA_PREVIEW = "preview"
    }

    private var game: DuckGame? = null
    private lateinit var view: DuckView

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = DuckView(this) { attach() }
        setContentView(view)
    }

    override fun onResume() {
        super.onResume()
        current = this
        attach()
    }

    /** As [FightActivity.attach]: after a crash this screen may be up before the service. */
    private fun attach(): DuckGame? {
        if (current !== this) return null
        val g = game ?: AgentService.instance?.duck ?: return null
        game = g
        g.preview = intent.getBooleanExtra(EXTRA_PREVIEW, false)
        g.start()
        return g
    }

    override fun onPause() {
        if (current === this) current = null
        game?.stop()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (!isFinishing) finish()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val g = game ?: return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> g.stepLevel(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> g.stepLevel(1)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> g.newGame()
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }
}

/** A sheet of pictures and its list (`f name u v w h pivotX pivotY headX headY`, texels; `s name texels-per-metre`; tools/ducks). */
private class DuckSheet(ctx: Context, name: String) {
    class F(val r: Rect, val px: Float, val py: Float, val hx: Float, val hy: Float) { var perM = 0f }
    val frames = HashMap<String, F>()
    var perM = 640f; private set
    var bmp: Bitmap? = null; private set

    init { if (ctx.assets.list("ducks")?.contains("$name.txt") == true) load(ctx, name) }

    private fun load(ctx: Context, name: String) {
        var file = ""
        ctx.assets.open("ducks/$name.txt").bufferedReader().useLines { ls ->
            for (l in ls) {
                val c = l.trim().split(Regex("\\s+"))
                when (c[0]) {
                    "atlas" -> file = c[1]
                    "scale" -> perM = c[1].toFloat()
                    "s" -> frames[c[1]]?.perM = c[2].toFloat()
                    "f" -> { val n = c.drop(2).map { it.toFloat() }
                        frames[c[1]] = F(Rect(n[0].toInt(), n[1].toInt(), (n[0] + n[2]).toInt(), (n[1] + n[3]).toInt()), n[4], n[5], n[6], n[7]) }
                }
            }
        }
        for (f in frames.values) if (f.perM == 0f) f.perM = perM
        bmp = ctx.assets.open("ducks/$file").use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }) }
    }

    /** The outlines, for the ball. */
    fun shape(out: DuckShape) {
        val b = bmp ?: return
        for ((n, f) in frames) {
            val k = f.perM.toDouble(); val w = f.r.width(); val h = f.r.height()
            out.add(n, -f.px / k, (w - f.px) / k, -(h - f.py) / k, f.py / k) { x, y ->
                val u = (f.px + x * k).toInt(); val v = (f.py - y * k).toInt()
                u in 0 until w && v in 0 until h && b.getPixel(f.r.left + u, f.r.top + v) ushr 24 > 127
            }
        }
    }
}

/**
 * The pond at night: the far shore and the moon, its path on the water, reeds that sway, a frog that watches, and the duck.
 * Everything is light on black; what moves is drawn, what has a shape comes from the sheets.
 */
private class DuckView(ctx: Context, private val attach: () -> DuckGame?) : View(ctx) {
    private val duck = DuckSheet(ctx, "duck")
    private val pond = DuckSheet(ctx, "pond")
    private val scene = DuckSheet(ctx, "scene")
    private val action = DuckSheet(ctx, "action")
    private val float = DuckSheet(ctx, "float")
    private val drops = DuckSheet(ctx, "water")
    private val life = DuckSheet(ctx, "life")
    private val shape = DuckShape().also { duck.shape(it); float.shape(it); action.shape(it) }
    /** The sheet with the duck's picture [n]: the ones cut and wetted at the water line first. */
    private fun sheet(n: String) = when (n) { in float.frames -> float; in action.frames -> action; else -> duck }
    private val pic = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val dim = Paint(pic)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Design.TEXT; textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) }
    private val dst = RectF()
    /** The level the screen last named, when, and the levels already explained since it opened. */
    private var named: DuckLevel? = null
    private var namedAt = 0L
    private val told = HashSet<DuckLevel>()
    private var hint = false
    private var failures = 0
    /** Picture px per metre, the size of a design px, the water line's px. */
    private var m = 510f
    private var u = 1.5f
    private var wy = 0f
    private var clock = 0.0
    private val stars = java.util.Random(7).let { r -> List(46) { floatArrayOf(r.nextFloat(), r.nextFloat() * 0.6f, 1.1f + 1.3f * r.nextFloat() * r.nextFloat(), r.nextFloat() * 6.28f) } }

    private fun s(id: Int, vararg a: Any) = context.getString(id, *a)

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.BLACK)
        u = width / Design.W
        clock = SystemClock.uptimeMillis() / 1000.0
        val save = c.save()
        try {
            val g = attach()
            if (g != null && g.shape == null) g.shape = shape
            val ok = g?.frame { draw(c, it, g) } == true
            c.restoreToCount(save)
            if (!ok) wait(c, g)
            failures = 0
        } catch (e: Exception) {
            c.restoreToCount(save)
            CrashLog.caught("duck", e)
            if (++failures > 5) { (context as? Activity)?.finish(); return }
        }
        postInvalidateOnAnimation()
    }

    private fun wait(c: Canvas, g: DuckGame?) {
        words(c, s(if (g?.trouble != null) R.string.duck_no_calibration else R.string.duck_starting), height * 0.5f, Design.LABEL)
    }

    private fun words(c: Canvas, t: String, y: Float, size: Float, x: Float = width / 2f, color: Int = Design.TEXT) { text.color = color; text.textSize = size * u; c.drawText(t, x, y, text) }

    private fun x(v: Double) = (v * m).toFloat()
    private fun y(v: Double) = height - (v * m).toFloat()

    /** Picture [n] of [sh] with its pivot at ([px], [py]); [k] its size, [rot] deg clockwise. */
    private fun put(c: Canvas, sh: DuckSheet, n: String, px: Float, py: Float, k: Float, flip: Boolean = false, rot: Float = 0f, paint: Paint = pic, up: Float = 1f) {
        val f = sh.frames[n] ?: return
        val b = sh.bmp ?: return
        val z = m / f.perM * k
        c.save()
        c.translate(px, py)
        if (rot != 0f) c.rotate(rot)
        c.scale(if (flip) -z else z, z * up)
        dst.set(-f.px, -f.py, f.r.width() - f.px, f.r.height() - f.py)
        c.drawBitmap(b, f.r, dst, paint)
        c.restore()
    }

    /** The same upside down in the water, [k] as bright. */
    private fun mirror(c: Canvas, sh: DuckSheet, n: String, px: Float, k: Float, bright: Float, flip: Boolean = false, rot: Float = 0f, above: Float = 0f) {
        dim.alpha = (255 * bright).toInt()
        put(c, sh, n, px, wy + above, k, flip, -rot, dim, -0.62f)
    }

    private var world: DuckWorld? = null
    /** The splash's wave when it gets to [at] (m along the picture): 0.. about 1, dying out. */
    private fun shake(at: Double): Float {
        val w = world ?: return 0f
        val d = abs(at - w.splashX); val t = w.splashAge - d / 1.4
        if (t < 0 || t > 3) return 0f
        return (w.splashSize * Math.exp(-t * 1.5 - d * 0.5) * sin(t * 9)).toFloat()
    }

    private fun sway(i: Int) = (1.1 * sin(clock * 0.8 + i * 1.3) + 0.5 * sin(clock * 1.9 + i * 2.1)).toFloat()
    private fun bob(i: Int) = (2.2 * sin(clock * 1.1 + i * 1.7)).toFloat() * u

    private class Reed(val n: String, val at: Double, val dy: Float, val k: Float, val flip: Boolean)
    private val edge = listOf(Reed("reed0", 0.045, 4f, 1f, false), Reed("reed1", 0.955, 6f, 1f, true))
    private val inner = listOf(Reed("reed2", 0.23, 16f, 0.9f, false), Reed("reed3", 0.52, 20f, 0.85f, false), Reed("reed4", 0.78, 16f, 0.9f, true))

    private fun reeds(c: Canvas, w: DuckWorld, l: List<Reed>, i0: Int) {
        for ((i, r) in l.withIndex()) {
            put(c, pond, r.n, x(w.w * r.at), wy + r.dy * u, r.k, r.flip, sway(i0 + i) + 3.5f * shake(w.w * r.at))
            for (k in 0..1) put(c, scene, "reedfoot" + (i0 + i + k) % 2, x(w.w * r.at + (k - 0.5) * 0.2), wy + (r.dy + 7 + 3 * k) * u, 0.9f * r.k, r.flip != (k == 1), 0.6f * sway(i0 + i + k + 3))
        }
    }

    private fun draw(c: Canvas, w: DuckWorld, g: DuckGame) {
        m = (width / w.w).toFloat()
        wy = y(w.water)
        world = w
        val mid = x(w.w * 0.5); val moonX = x(w.w * 0.80); val moonY = Design.SAFE * u + 0.24f * m
        for (p in stars) {
            val a = 0.55 + 0.45 * sin(clock * 1.3 + p[3])
            fill.color = Design.withAlpha(Color.WHITE, a.toFloat()); c.drawCircle(p[0] * width, 14 * u + p[1] * wy, p[2] * u, fill)
        }
        put(c, scene, "moon", moonX, moonY, 1f)
        val shore = wy - SHORE * m // the far edge of the water
        put(c, scene, "bank", mid, shore, 1f)
        // the shore, the reeds and the log in the water
        mirror(c, scene, "bank", mid, 1f, 0.28f, above = shore - wy)
        val pool = w.level != DuckLevel.LOG
        for ((i, r) in edge.withIndex()) mirror(c, pond, r.n, x(w.w * r.at), r.k, 0.22f, r.flip, sway(i), r.dy * u)
        if (pool) for ((i, r) in inner.withIndex()) mirror(c, pond, r.n, x(w.w * r.at), r.k * 0.8f, 0.18f, r.flip, sway(2 + i), r.dy * u)
        water(c, moonX, shore)
        reeds(c, w, edge, 0)
        val front = w.mode == Mode.FLY || w.mode == Mode.TUMBLE || w.mode == Mode.SLIDE || w.mode == Mode.PLUNGE || w.hat
        if (!front) duck(c, w)
        // the log's moss in front of its belly: it sits in it, and comes up behind it
        if (w.level == DuckLevel.LOG) put(c, pond, "log", x(w.logX), y(w.logTop), w.logSize.toFloat(), rot = (0.8 * sin(clock * 0.9)).toFloat())
        if (front) duck(c, w)
        // what it can hide behind stands in front of it
        if (pool) reeds(c, w, inner, 2)
        val fx = w.w * if (w.frogLeft) 0.88 else 0.12
        put(c, pond, "pad1", x(fx), wy + 60 * u + bob(0) - 9 * u * shake(fx), 1f, rot = 0.8f * sway(7) + 7 * shake(fx))
        put(c, pond, "pad0", x(w.w * 0.47), wy + 96 * u + bob(1) - 9 * u * shake(w.w * 0.47), 1.2f, flip = true, rot = 0.8f * sway(8) + 7 * shake(w.w * 0.47))
        lings(c, w)
        frog(c, w)
        dragonfly(c, w)
        bits(c, w)
        score(c, w, g)
    }

    /** Lens-shaped wavelets that come and go, longer and further apart the nearer they are; cream where the moon lies on them. */
    private fun water(c: Canvas, moonX: Float, shore: Float) {
        val rows = 12
        for (r in 0 until rows) {
            val f = r / (rows - 1f)
            val ry = shore + 7 * u + (height - shore - 18 * u) * f * (0.45f + 0.55f * f)
            val half = (15 + 34 * f) * u; val thick = (1.6f + 1.5f * f) * u
            val n = 13 - r / 2
            for (i in 0 until n) {
                val a = sin(clock * (0.6 + 0.13 * ((i * 7 + r * 3) % 5)) + i * 2.4 + r * 1.7)
                if (a < 0) continue
                val cx = (i + 0.5f + 0.38f * sin(i * 5.1 + r * 2.3).toFloat()) / n * width + (12 * u * sin(clock * 0.4 + r + i)).toFloat()
                wave(c, cx, ry, half * (0.4f + 0.6f * a.toFloat()), thick, Design.withAlpha(if ((i + r) % 3 == 0) DEEP else WATER, (0.25 + 0.55 * a).toFloat()))
            }
            // the moon's path: broken, wider towards us
            for (i in 0..1) {
                val a = sin(clock * (1.7 + 0.2 * i) + r * 1.9 + i * 2.6)
                if (a < -0.35) continue
                val cx = moonX + ((8 + 26 * f) * u * sin(clock * 1.1 + r * 2.2 + i * 3.0)).toFloat()
                wave(c, cx, ry + 5 * u * i, (16 + 30 * f) * u * (0.55f + 0.45f * a.toFloat()), thick * 1.25f, Design.withAlpha(MOON, (0.6 + 0.35 * a).toFloat()))
            }
        }
    }

    /** A wavelet: a very flat oval (a path of its own costs four times as much on the RK3566). */
    private fun wave(c: Canvas, cx: Float, cy: Float, half: Float, thick: Float, color: Int) {
        fill.color = color; dst.set(cx - half, cy - thick, cx + half, cy + thick); c.drawOval(dst, fill)
    }

    /**
     * A bird in the water: its picture upside down below it, broken into strips that drift apart with the waves, then the water
     * that closes round it: a dark line under the belly, foam that follows it and rings that go out from it.
     */
    private fun afloat(c: Canvas, sh: DuckSheet, n: String, px: Float, line: Float, k: Float, flip: Boolean, half: Float, bright: Float = 0.42f) {
        val f = sh.frames[n] ?: return
        val z = m / f.perM * k * 0.72f
        val tall = min((f.py) * z, height - line)
        dim.alpha = (255 * bright).toInt()
        val strips = 7
        for (i in 0 until strips) {
            val a = line + tall * i / strips; val b = line + tall * (i + 1) / strips
            c.save(); c.clipRect(0f, a, width.toFloat(), b)
            put(c, sh, n, px + (sin(clock * 2.6 + i * 1.25) * (1.0 + 1.1 * i) * u).toFloat(), line, k, flip, 0f, dim, -0.72f)
            c.restore()
        }
    }

    private fun foam(c: Canvas, px: Float, line: Float, half: Float, v: Float, right: Boolean) {
        val dir = if (right) -1 else 1
        // still water: two rings that breathe; moving: a bow wave and a wake that opens
        for (i in 0..1) {
            val t = ((clock * 0.55 + i * 0.5) % 1.0).toFloat()
            this.line.strokeWidth = 2.6f * u; this.line.color = Design.withAlpha(FOAM, 0.5f * (1 - t) * (1 - 0.6f * v))
            val rx = half * (1.0f + 0.45f * t); dst.set(px - rx, line - rx * 0.10f, px + rx, line + rx * 0.13f)
            c.drawArc(dst, 8f, 164f, false, this.line)
        }
        wave(c, px, line + 1.5f * u, half * (0.96f + 0.03f * sin(clock * 3.1).toFloat()), 2.2f * u, Design.withAlpha(FOAM, 0.85f))
        wave(c, px - dir * half * 0.86f, line + 2f * u, half * (0.20f + 0.10f * v), (2.4f + 1.6f * v) * u, Design.withAlpha(Color.WHITE, 0.5f + 0.4f * v))
        if (v > 0.15f) for (j in 0..4) {
            val back = dir * (half * 0.9f + half * (0.42f * j + 0.06f * sin(clock * 3 + j).toFloat()))
            for (side in 0..1) wave(c, px + back, line + (if (side == 0) -1.5f - 1.2f * j else 4f + 4.5f * j) * u, half * (0.20f + 0.06f * j), 1.9f * u, Design.withAlpha(FOAM, 0.75f * v * (1 - j * 0.18f)))
        }
    }

    private fun duck(c: Canvas, w: DuckWorld) {
        if (w.mode == Mode.UNDER || w.mode == Mode.SUNK) return
        val n = w.frame
        val px = x(w.x); val k = w.size.toFloat()
        val sh = sheet(n)
        // a quack goes through the whole bird
        val up = 1f + 0.07f * w.bill.toFloat()
        val air = w.mode == Mode.FLY || w.mode == Mode.TUMBLE
        val onLog = w.mode == Mode.SIT || (w.mode == Mode.RISE && w.level == DuckLevel.LOG && !w.hat)
        val wet = !air && !onLog
        val half = when (w.mode) { Mode.PLUNGE -> 0.13f; Mode.DIVE -> (0.24 - 0.10 * w.age / DuckWorld.DIVE_S).toFloat(); Mode.SLIDE -> 0.22f; else -> 0.245f } * m * k
        val mid = px - (if (w.right) 0.07f else -0.07f) * m * k * (if (w.mode == Mode.PLUNGE) 0f else 1f)
        val sits = if (w.mode == Mode.SLIDE) wy else y(w.y) // the line its body meets the water at
        if (wet) afloat(c, sh, n, px, sits, k, !w.right, half)
        c.save()
        if (onLog) c.clipRect(0f, 0f, width.toFloat(), wy + 2 * u)
        put(c, sh, n, px, y(w.y) + if (onLog) 0.02f * m else 0f, k, !w.right, w.rot.toFloat() * if (w.right) -1 else 1, up = if (wet && w.mode != Mode.SWIM && w.mode != Mode.GRUMPY) 1f else up)
        if (w.hat) sh.frames[n]?.let { f ->
            val z = m / f.perM * k
            val hx = (f.hx - f.px) * z * if (w.right) 1 else -1
            put(c, pond, "hat", px + hx, y(w.y) + (f.hy - f.py) * z * up - 0.041f * m * k, k, !w.right)
        }
        c.restore()
        if (wet) foam(c, mid, sits, half, if (w.mode == Mode.SWIM) (abs(w.vx) / 0.3).coerceAtMost(1.0).toFloat() else 0f, w.right)
        if (w.mode == Mode.SLIDE && w.y < w.water + 0.03) put(c, drops, "skim" + ((clock * 20).toInt() and 3), px + (if (w.right) 0.05f else -0.05f) * m * k, wy + 2 * u, k * (0.5f + 0.5f * min(1.0, abs(w.vx)).toFloat()), !w.right)
    }

    /** On its own pad at the right: it follows the duck, cheers at a hit, ducks when a ball comes near, and sulks when it was the one. */
    private fun frog(c: Canvas, w: DuckWorld) {
        val o = w.others
        val px = x(o.frogX); val fy = y(o.frogY) + bob(2) - 9 * u * shake(o.frogX)
        val a = o.frogAge
        put(c, pond, "pad0", px, fy, 1.1f, rot = 0.8f * sway(9) + 7 * shake(o.frogX))
        if (a > 2.0 && a < DuckOthers.FROG_S - 0.4) put(c, life, "frogwet" + (clock * 1.5).toInt() % 2, px, fy - 2 * u, 1.15f)
        if (a < 0.7) { // over the side in an arc
            val t = (a / 0.7).toFloat()
            put(c, life, "froghit" + min(2, (t * 3).toInt()), px + 0.32f * m * t, fy - (0.08f + 0.9f * t - 1.02f * t * t) * m, 1.15f)
            return
        }
        if (a < DuckOthers.FROG_S) return
        val lands = w.bits.any { it.fx == Fx.SPOT && it.kind == 0 && abs(it.x - o.frogX) < 0.5 && it.y < w.water + 0.6 }
        val t = clock % 7.3
        val n = when {
            lands -> "frogduck"
            w.hitAge < 1.5 -> if ((w.hitAge * 5).toInt() % 2 == 0) "frogcheer0" else "frogcheer1"
            w.hitAge < 2.6 || t in 4.2..5.6 -> if ((clock * 3).toInt() % 2 == 0) "frog1" else "frog0"
            t % 2.4 < 0.13 -> "frogblink"
            w.there && t < 4 -> "froglook"
            else -> "frog0"
        }
        val hop = if (w.hitAge < 1.5) abs(sin(w.hitAge * 7.8)).toFloat() * 0.07f * m else 0f
        put(c, scene, n, px, fy - 2 * u - hop, 1.15f, flip = w.x > o.frogX)
    }

    private fun dragonfly(c: Canvas, w: DuckWorld) {
        val o = w.others
        val px = x(o.flyX); val py = y(o.flyY)
        when (o.fly) {
            DuckOthers.Fly.GONE -> return
            DuckOthers.Fly.DAZED -> put(c, life, "flyhit" + ((o.flyAge * 10).toInt() and 3), px, py, 1.25f, !o.flyRight, (o.flyAge * 540).toFloat())
            else -> put(c, scene, "dragonfly" + (clock * 22).toInt() % 4, px, py, 1.25f, !o.flyRight, if (o.fly == DuckOthers.Fly.DART) (if (o.flyRight) 10f else -10f) else (4 * sin(clock * 2)).toFloat())
        }
    }

    private fun lings(c: Canvas, w: DuckWorld) {
        val o = w.others
        for ((i, l) in o.lings.withIndex()) {
            val under = l.under
            val n = when {
                l.hit < 0.9 -> "linghit" + ((l.hit * 8).toInt() and 1)
                under > DuckOthers.LING_S - 0.3 -> "lingdive" + min(2, ((DuckOthers.LING_S - under) * 10).toInt())
                under > 0.25 -> null
                (clock + i * 1.7) % 6.0 < 1.2 -> "linglook"
                else -> "ling" + ((clock * 4 + i * 0.6).toInt() and 1)
            } ?: continue
            val px = x(l.x); val line = y(o.lingY + 0.006 * sin(clock * 2.7 + i * 2)); val right = o.lingRight
            afloat(c, life, n, px, line, 1f, !right, 0.09f * m, 0.34f)
            put(c, life, n, px, line, 1f, !right)
            foam(c, px, line, 0.085f * m, if (l.hit < 0.9 || under > 0) 0f else 0.6f, right)
        }
    }

    /** When each splash picture begins, s: the moments the simulation was drawn at (PICK in tools/ducks/water.py). */
    private val BIG_AT = doubleArrayOf(0.0, .04, .08, .125, .17, .23, .29, .35, .44, .54, .67, .83)
    private val SMALL_AT = doubleArrayOf(0.0, .02, .06, .10, .17, .23, .31, .48)

    private fun bits(c: Canvas, w: DuckWorld) {
        for (b in w.bits) {
            if (b.a < 0) continue
            val k = (b.a / b.life).toFloat(); val px = x(b.x); val py = y(b.y)
            when (b.fx) {
                Fx.SPLASH -> if (b.kind == 0) put(c, drops, "big" + BIG_AT.indexOfLast { b.a >= it }, px, py + 3 * u, b.size.toFloat() * 0.6f + 0.4f)
                    else put(c, drops, "small" + SMALL_AT.indexOfLast { b.a >= it }, px, py + 3 * u, 0.6f + b.size.toFloat())
                Fx.RING -> {
                    line.strokeWidth = 3.5f * u; line.color = Design.withAlpha(FOAM, 1 - k)
                    val rx = (0.12f + 0.55f * k) * m * b.size.toFloat()
                    dst.set(px - rx, py + 6 * u - rx * 0.16f, px + rx, py + 6 * u + rx * 0.16f)
                    c.drawOval(dst, line)
                }
                Fx.FEATHER -> { dim.alpha = (255 * min(1f, (1 - k) * 4)).toInt(); put(c, pond, "feather" + b.kind, px, py, b.size.toFloat(), rot = b.rot.toFloat(), paint = dim) }
                Fx.SPOT -> if (b.kind == 9) put(c, pond, "hat", px, py, b.size.toFloat(), rot = b.rot.toFloat()) else {
                    // where the ball struck: a ring that opens and is gone
                    line.strokeWidth = 5 * u * (1 - k) + 1; line.color = Design.withAlpha(Design.accent(1), 1 - k * k)
                    c.drawCircle(px, py, (0.05f + 0.16f * k) * m, line)
                }
                Fx.DROP -> { fill.color = FOAM; c.drawCircle(px, py, 4 * u, fill) }
                Fx.POINTS -> {
                    val color = Design.withAlpha(if (b.points < 0) Design.accent(1) else MOON, min(1f, (1 - k) * 3)); val py2 = maxOf(py, 210 * u)
                    words(c, if (b.points < 0) "−${-b.points}" else "+${b.points}", py2, 60f * min(1f, 0.6f + k * 5), px.coerceIn(120 * u, width - 120 * u), color)
                    b.extra?.let { words(c, s(when (it) { DuckWorld.Extra.HEAD -> R.string.duck_head; DuckWorld.Extra.FAR -> R.string.duck_far; DuckWorld.Extra.DRAGONFLY -> R.string.duck_dragonfly; DuckWorld.Extra.FROG -> R.string.duck_frog; DuckWorld.Extra.DUCKLING -> R.string.duck_ling }), py2 + 36 * u, 30f, px.coerceIn(160 * u, width - 160 * u), color) }
                }
            }
        }
    }

    /** Ten places for ten feathers, the points with their multiplier and its time, and a line that says what to do while it is needed. */
    private fun score(c: Canvas, w: DuckWorld, g: DuckGame) {
        val y0 = Design.SAFE * u + 18 * u; val gap = 48 * u; val x0 = width / 2f - gap * 4.5f
        for (i in 0 until DuckWorld.FULL) {
            val cx = x0 + gap * i
            if (i < w.feathers) put(c, pond, "feather" + i % 4, cx, y0, (48 * u) / (0.11f * m), rot = -60f + 8 * (i % 3))
            else { fill.color = Design.DIM; c.drawCircle(cx, y0, 4 * u, fill) }
        }
        val name = s(when (w.level) { DuckLevel.LOG -> R.string.duck_level_easy; DuckLevel.POND -> R.string.duck_level_medium; DuckLevel.SKY -> R.string.duck_level_hard })
        val y1 = y0 + 78 * u; val y2 = y1 + 52 * u
        val run = w.lastRun
        if (run != null && w.levelAge < 7) {
            val pop = min(1.0, w.levelAge / 0.25).toFloat()
            if (run.isRecord) for (k in intArrayOf(-1, 1)) put(c, scene, "gold", width / 2f + k * 200 * u, y1 - 14 * u, 1.6f * pop, k < 0, k * 20f + 5 * sin(clock * 3).toFloat())
            words(c, s(R.string.duck_run, run.points, run.seconds), y1, 56f * pop, color = MOON)
            words(c, (if (run.isRecord) s(R.string.duck_record_new) else s(R.string.duck_record, run.record)) + " · " + name, y2, Design.LABEL)
            return
        }
        if (w.score > 0) {
            words(c, "${w.score}", y1, 64f)
            if (w.mult > 1) {
                val cx = width / 2f + 130 * u; val hw = 44 * u; val col = if (w.heat < 0.3) Design.accent(1) else MOON
                words(c, "×${w.mult}", y1 - 8 * u, 44f, cx, col)
                line.strokeWidth = 5 * u; line.color = Design.DIM; c.drawLine(cx - hw, y1 + 8 * u, cx + hw, y1 + 8 * u, line)
                line.color = col; c.drawLine(cx - hw, y1 + 8 * u, cx - hw + 2 * hw * w.heat.toFloat(), y1 + 8 * u, line)
            }
        }
        // the level's name for a moment, and what to do there only the first time, only to who has no record yet
        val now = SystemClock.elapsedRealtime()
        if (named != w.level) { named = w.level; namedAt = now; hint = told.add(w.level) && w.records[w.level.ordinal] == 0 }
        val t = when {
            g.trouble != null && !g.preview -> s(R.string.duck_no_calibration)
            w.hiding && w.age > 3 || w.closeAge < 2 -> s(R.string.duck_close)
            now - namedAt < 1800 -> "◀  $name  ▶"
            hint && now - namedAt < 5000 && w.hits == 0 -> s(when (w.level) { DuckLevel.LOG -> R.string.duck_how_easy; DuckLevel.POND -> R.string.duck_how_medium; DuckLevel.SKY -> R.string.duck_how_hard })
            else -> return
        }
        words(c, t, if (w.score > 0) y2 else y1, Design.LABEL)
    }

    private companion object {
        /** Water and foam: Design's cyan, a deeper one, and the same nearly white; the moon's cream. */
        /** The far shore is this much higher up the wall than the water the duck swims in, m. */
        const val SHORE = 0.18f
        val WATER = Design.accent(0)
        val DEEP = Design.mix(Design.accent(0), 0xFF3040C0.toInt(), 0.55f)
        val FOAM = Design.mix(Design.accent(0), Color.WHITE, 0.6f)
        val MOON = 0xFFFFE9B0.toInt()
    }
}
