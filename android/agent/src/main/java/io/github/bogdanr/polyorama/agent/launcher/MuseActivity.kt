package io.github.bogdanr.polyorama.agent.launcher

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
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
import io.github.bogdanr.polyorama.agent.KeyBus
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.muse.MuseHub
import io.github.bogdanr.polyorama.core.muse.Band
import io.github.bogdanr.polyorama.core.muse.EegChannel
import io.github.bogdanr.polyorama.core.muse.Fit
import io.github.bogdanr.polyorama.core.muse.Muse
import io.github.bogdanr.polyorama.core.muse.MuseHead
import io.github.bogdanr.polyorama.core.muse.MusePose
import io.github.bogdanr.polyorama.core.muse.MuseProtocol
import io.github.bogdanr.polyorama.core.muse.MuseSnap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private fun paint(size: Float, color: Int, face: String, align: Paint.Align = Paint.Align.LEFT) =
    Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; this.color = color; typeface = Typeface.create(face, Typeface.NORMAL); textAlign = align }

/**
 * Muse Live (Muse plan v1, MU2): everything the Muse S headband sends, on the wall.
 *
 * It opens on the fit view (a head from above, one ring per electrode filling as its contact
 * settles, one hint naming the worst one) and eases into the pages once all four are good:
 * Overview, Waves, Bands, Heart, Motion, Mind. Two more need no good contact: Electric ([MuseFieldPage],
 * the mains field that spoils it) and Lab, where OK opens the Muse lab ([MuseLabActivity]). ◀ ▶ change page, OK starts
 * or stops a raw recording, Back leaves. The band streams only while this screen is in front ([MuseHub.listen]).
 *
 * Colour: the waves are neutral (an oscilloscope on a black wall); colour carries meaning only:
 * the bands go violet (slow) → amber (fast), the heart is magenta. Each frame is guarded: a bad
 * one is recorded and skipped, and repeated failures leave the screen.
 */
class MuseActivity : Activity() {
    private lateinit var view: MuseView
    private val events = ConcurrentLinkedQueue<Pair<Long, String>>()
    private val listener = MuseHub.Listener { e ->
        if (e !is Muse.Event.Control) events.add(SystemClock.elapsedRealtime() to e.name)
    }
    private var hub: MuseHub? = null
    /** The lab opened from here: Back in it returns to this screen. */
    private var toLab = false

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = MuseView(this)
        setContentView(view)
    }

    override fun onResume() {
        super.onResume()
        toLab = false
        KeyBus.attach(this)
        AgentService.instance?.cluster?.keysHere() // or the menu below opens this again at each OK another wall hears
        attach()
        view.postInvalidateOnAnimation()
    }

    /** The hub from the agent service (after a crash restart this screen can come up first). */
    fun attach(): MuseHub? {
        hub?.let { return it }
        val h = AgentService.instance?.muse ?: return null
        h.listen(listener)
        hub = h
        return h
    }

    override fun onPause() {
        hub?.unlisten(listener)
        hub = null
        KeyBus.detach(this)
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (!isFinishing && !toLab) finish()
    }

    private fun openLab() {
        if (toLab) return
        toLab = true
        startActivity(android.content.Intent(this, MuseLabActivity::class.java))
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> view.page(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> view.page(1)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> if (view.onLab) openLab() else view.toggleRecording()
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    private enum class Page(val title: Int) {
        OVERVIEW(R.string.muse_page_overview), WAVES(R.string.muse_page_waves), BANDS(R.string.muse_page_bands),
        HEART(R.string.muse_page_heart), MOTION(R.string.muse_page_motion), MIND(R.string.muse_page_mind),
        ELECTRIC(R.string.muse_page_electric), LAB(R.string.muse_page_lab);

        /** Shown whatever the electrodes' contact. */
        val free get() = this == ELECTRIC || this == LAB
    }

    private inner class MuseView(ctx: Context) : View(ctx) {
        private val snap = MuseSnap()
        private var page = Page.OVERVIEW
        private var pageAt = 0L
        private val field = MuseFieldPage(ctx)
        private var relief = -1
        val onLab get() = page == Page.LAB

        // Fit: ms of good contact per electrode (full at FIT_MS), when the fit view started, live view fade.
        private val goodMs = FloatArray(4)
        private var fitting = true
        private var fitSince = 0L
        private var liveAt = 0L
        private var badSince = 0L
        private var lastDraw = 0L
        private var failures = 0

        private var toast = ""
        private var toastUntil = 0L

        private val wave = Color.rgb(0xD9, 0xD9, 0xD9)
        /** Bands, slow to fast: violet, blue, cyan, lime, amber. */
        private val bandColor = intArrayOf(Design.accent(4), Design.accent(5), Design.accent(0), Design.accent(3), Design.accent(1))
        private val heart = Design.accent(2)
        private val bandGlyph = arrayOf("δ", "θ", "α", "β", "γ")

        private val pTitle = paint(Design.LABEL, Design.TEXT, "sans-serif-light")
        private val pTab = paint(Design.BODY, Design.FAINT, "sans-serif-light", Paint.Align.CENTER)
        private val pBody = paint(Design.BODY, Design.DIM, "sans-serif-light")
        private val pBodyR = paint(Design.BODY, Design.DIM, "sans-serif-light", Paint.Align.RIGHT)
        private val pBodyC = paint(Design.BODY, Design.DIM, "sans-serif-light", Paint.Align.CENTER)
        private val pHint = paint(Design.BODY, Design.TEXT, "sans-serif-light", Paint.Align.CENTER)
        private val pBig = paint(Design.CLOCK, Design.TEXT, "sans-serif-thin")
        private val pHuge = paint(Design.CLOCK_IDLE, Design.TEXT, "sans-serif-thin")
        private val pHugeC = paint(120f, Design.TEXT, "sans-serif-thin", Paint.Align.CENTER)
        private val pFitTitle = paint(Design.TITLE, Design.TEXT, "sans-serif-light", Paint.Align.CENTER)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = Design.STROKE
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val path = Path()
        private val r = RectF()

        // Spectrogram: one column per 250 ms, one row per Hz (1..44), drawn without filtering (crisp cells).
        private val specCols = 296
        private val specRows = 44
        private val spec = Bitmap.createBitmap(specCols, specRows, Bitmap.Config.ARGB_8888)
        private val specPx = IntArray(specCols * specRows)
        private var specAt = 0L
        private val specSrc = Rect(0, 0, specCols, specRows)
        private val pSpec = Paint().apply { isFilterBitmap = false }

        // The mirror head and the pose it shows: drawn ahead to the frame time with the gyro, then
        // eased over ~30 ms, so it moves at the frame rate, not in the band's 58 ms packet steps.
        private val head = MuseHead()
        private val headPath = Path()
        private val pt = FloatArray(2)
        private val neckPt = FloatArray(3)
        private var showPitch = 0.0
        private var showRoll = 0.0
        private var showYaw = 0.0
        // The band sits at its own angle on the forehead: "level" is how the head was held in the
        // first 2 s of motion on this screen (looking at the wall).
        private var levelPitch = 0.0
        private var levelN = 0
        private var levelSince = 0L
        // The face plays back what the band hears: a blink closes the lids, a clench presses the
        // mouth shut and lights the jaw muscles, raised eyebrows lift the brows, a glance moves the
        // eyes (Muse lab plan, MS5).
        private var blink = 0f
        private var clench = 0f
        private var brows = 0f
        private var gaze = 0f
        private val lidNow = Array(2) { MuseHead.Curve(MuseHead.Kind.EYE, FloatArray(head.lidOpen[it]!!.pts.size)) }
        private val mouthNow = MuseHead.Curve(MuseHead.Kind.MOUTH, FloatArray(head.mouthRest.pts.size))

        // Auto-scale per trace (µV for ± full lane), eased.
        private val scale = FloatArray(5) { 60f }

        init { setBackgroundColor(Color.BLACK) }

        fun page(d: Int) {
            page = Page.entries[Math.floorMod(page.ordinal + d, Page.entries.size)]
            pageAt = SystemClock.elapsedRealtime()
            if (page == Page.ELECTRIC) field.opened(pageAt)
            invalidate()
        }

        fun toggleRecording() {
            val h = hub ?: return
            if (h.recording) {
                h.stopRecording()
                flash(context.getString(R.string.muse_rec_saved))
            } else if (h.state == MuseHub.State.STREAMING) {
                h.record(600)
                flash(context.getString(R.string.muse_rec_started))
            }
        }

        private fun flash(s: String, ms: Long = 3000) { toast = s; toastUntil = SystemClock.elapsedRealtime() + ms }

        override fun onDraw(c: Canvas) {
            try {
                frame(c)
                failures = 0
            } catch (e: Exception) {
                CrashLog.caught("muse screen", e)
                if (++failures >= 5) { (context as? Activity)?.finish(); return }
            }
            postInvalidateOnAnimation()
        }

        private fun frame(c: Canvas) {
            val now = SystemClock.elapsedRealtime()
            val dt = if (lastDraw == 0L) 16f else min(100f, (now - lastDraw).toFloat())
            lastDraw = now
            c.drawColor(Color.BLACK)
            c.scale(width / Design.W, height / Design.H)
            val h = attach()
            if (h != null) header(c, h, now)
            if (page == Page.LAB) { faded(c, now) { labPage(c) }; return }
            if (h == null) { message(c, R.string.muse_connecting, now); return }
            when (h.state) {
                MuseHub.State.NO_HEADBAND -> { message(c, R.string.muse_no_headband, now, spin = false); return }
                MuseHub.State.CONNECTING -> { message(c, R.string.muse_connecting, now); return }
                MuseHub.State.UNSUPPORTED -> { message(c, R.string.muse_unsupported, now, spin = false); return }
                else -> {}
            }
            h.snapshot(snap)
            if (!snap.eegLive) { message(c, R.string.muse_waiting, now); return }
            if (snap.upsideDown) { message(c, R.string.muse_upside_down, now, spin = false); return }
            // the laptop was put away: say how much that helped (whatever page is open)
            if (relief < 0) relief = snap.relief
            if (snap.relief != relief) { relief = snap.relief; flash(context.getString(R.string.muse_field_relief, snap.reliefFrom.roundToInt(), snap.reliefTo.roundToInt()), 6000) }
            // Fit progress: fills while ok or good, drains twice as fast otherwise.
            for (i in 0 until 4) goodMs[i] = if (snap.fit[i] >= Fit.OK) min(FIT_MS, goodMs[i] + dt) else max(0f, goodMs[i] - 2 * dt)
            val allFull = goodMs.all { it >= FIT_MS }
            if (fitting && allFull) { fitting = false; liveAt = now }
            // Back to the fit view when the band came off (two or more electrodes off for 10 s; a head
            // movement spikes them for a second or two).
            val off = (0 until 4).count { snap.fit[it] == Fit.OFF }
            if (!fitting) {
                if (off >= 2) { if (badSince == 0L) badSince = now } else badSince = 0L
                if (badSince != 0L && now - badSince > 10_000) { fitting = true; fitSince = now; badSince = 0L }
            } else if (fitSince == 0L) fitSince = now
            spectrogram(now)  // every page: the Bands page opens on the last 74 s, not on black
            poseTick(now, dt)
            if (page == Page.ELECTRIC) { faded(c, now) { field.draw(c, snap, now, dt) }; return }
            if (fitting) { fitView(c, now); return }
            val a = ease((now - liveAt) / Design.PAGE_MS.toFloat())
            c.saveLayerAlpha(0f, 0f, Design.W, Design.H, (255 * a).toInt())
            faded(c, now) { when (page) {
                Page.OVERVIEW -> overview(c, now)
                Page.WAVES -> wavesPage(c, now)
                Page.BANDS -> bandsPage(c)
                Page.HEART -> heartPage(c)
                Page.MOTION -> motionPage(c, now)
                Page.MIND -> mindPage(c)
                else -> {}
            } }
            c.restore()
            while (events.size > 40) events.poll()
        }

        private inline fun faded(c: Canvas, now: Long, draw: () -> Unit) {
            c.saveLayerAlpha(0f, 0f, Design.W, Design.H, (255 * ease((now - pageAt) / Design.PAGE_MS.toFloat())).toInt())
            draw()
            c.restore()
        }

        private fun ease(t: Float): Float { val u = t.coerceIn(0f, 1f); return 1 - (1 - u) * (1 - u) * (1 - u) }

        // ---- Not streaming yet ----------------------------------------------------------------

        private fun message(c: Canvas, text: Int, now: Long, spin: Boolean = true) {
            line.color = Design.DIM; line.strokeWidth = Design.STROKE
            r.set(Design.W / 2 - 70, 220f, Design.W / 2 + 70, 360f)
            Icon.HEADBAND.draw(c, r, line)
            if (spin) {
                line.color = Design.TEXT
                r.set(Design.W / 2 - 110, 180f, Design.W / 2 + 110, 400f)
                c.drawArc(r, (now % 1600) / 1600f * 360f, 60f, false, line)
            }
            c.drawText(context.getString(text), Design.W / 2, 480f, pHint)
        }

        // ---- Fit ------------------------------------------------------------------------------

        /** Electrode positions on the head seen from above, nose up (unit circle; TP9, AF7, AF8, TP10). */
        private val elX = floatArrayOf(-0.97f, -0.45f, 0.45f, 0.97f)
        private val elY = floatArrayOf(0.22f, -0.80f, -0.80f, 0.22f)

        private fun fitView(c: Canvas, now: Long) {
            val cx = Design.W / 2; val cy = 410f; val rr = 175f
            val done = goodMs.count { it >= FIT_MS }
            c.drawText(context.getString(if (done == 4) R.string.muse_fit_good else R.string.muse_fit_title), cx, 158f, pFitTitle)
            // The head: outline, nose, ears.
            line.color = Design.DIM; line.strokeWidth = Design.STROKE
            c.drawCircle(cx, cy, rr, line)
            path.reset(); path.moveTo(cx - 22, cy - rr + 3); path.lineTo(cx, cy - rr - 30); path.lineTo(cx + 22, cy - rr + 3)
            c.drawPath(path, line)
            // ears just in front of the ear electrodes (which sit behind them)
            r.set(cx - rr - 26, cy - 110, cx - rr + 10, cy - 30); c.drawArc(r, 90f, 180f, false, line)
            r.set(cx + rr - 10, cy - 110, cx + rr + 26, cy - 30); c.drawArc(r, -90f, 180f, false, line)
            // The band itself: an arc over the forehead to behind the ears.
            line.color = Design.FAINT; line.strokeWidth = 10f
            r.set(cx - rr * 0.98f, cy - rr * 0.98f, cx + rr * 0.98f, cy + rr * 0.98f)
            c.drawArc(r, 187f, 166f, false, line)
            for (i in 0 until 4) {
                val x = cx + elX[i] * rr; val y = cy + elY[i] * rr
                val f = snap.fit[i]
                val prog = goodMs[i] / FIT_MS
                line.strokeWidth = Design.STROKE
                line.color = Design.FAINT
                c.drawCircle(x, y, 34f, line)
                line.color = if (prog >= 1f) Design.accent(3) else Design.TEXT
                r.set(x - 34, y - 34, x + 34, y + 34)
                c.drawArc(r, -90f, 360f * prog, false, line)
                fill.color = when (f) {
                    Fit.GOOD -> if (prog >= 1f) Design.accent(3) else Design.TEXT
                    Fit.OK -> Design.TEXT
                    Fit.POOR -> if (snap.hum[i] > EegChannel.HUM_POOR_UV) Design.accent(1) else Design.DIM
                    Fit.OFF -> Design.FAINT
                }
                c.drawCircle(x, y, if (f == Fit.OFF) 8f else 14f, fill)
                // labels outside the head: above the forehead pair, beside the ear pair
                if (elY[i] < 0) c.drawText(MuseProtocol.EEG_NAMES[i], x, y - 54f, pBodyC)
                else c.drawText(MuseProtocol.EEG_NAMES[i], x + (if (elX[i] < 0) -60f else 60f), y + 10f, if (elX[i] < 0) pBodyR else pBody)
            }
            // One hint: the worst electrode; the water tip only after 30 s of trying.
            val w = (0 until 4).filter { goodMs[it] < FIT_MS }.minByOrNull { snap.fit[it].ordinal * 10_000 + goodMs[it] }
            val hint = when {
                snap.humming -> R.string.muse_humming
                w == null -> R.string.muse_fit_hold
                now - fitSince > 30_000 && (now / 6000) % 2 == 1L -> R.string.muse_fit_wet
                else -> FIT_HINTS[w]
            }
            c.drawText(context.getString(hint) + if (snap.humming) " (${humUv()} µV)" else "", cx, 672f, pHint)
        }

        /** The loudest hum of an electrode it spoils, µV. */
        private fun humUv() = (0 until 4).filter { snap.fit[it] == Fit.POOR }.maxOfOrNull { snap.hum[it] }?.roundToInt() ?: 0

        /** The page's hint, or what spoils the signal now. */
        private fun hintLine(c: Canvas, y: Float, hint: Int?) {
            if (snap.humming) { pHint.color = Design.accent(1); c.drawText(context.getString(R.string.muse_humming) + " (${humUv()} µV)", Design.W / 2, y, pHint); pHint.color = Design.TEXT }
            else if (hint != null) c.drawText(context.getString(hint), Design.W / 2, y, pBodyC)
        }

        private fun labPage(c: Canvas) {
            line.color = Design.TEXT; line.strokeWidth = Design.STROKE
            r.set(Design.W / 2 - 60, 200f, Design.W / 2 + 60, 320f)
            Icon.HEADBAND.draw(c, r, line)
            c.drawText(context.getString(R.string.item_muse_lab), Design.W / 2, 420f, pFitTitle)
            c.drawText(context.getString(R.string.item_muse_lab_hint), Design.W / 2, 480f, pHint)
            c.drawText(context.getString(R.string.muse_lab_open), Design.W / 2, 640f, pHint)
        }

        // ---- Header: title, pages, battery, recording -------------------------------------------

        private fun header(c: Canvas, h: MuseHub, now: Long) {
            if (now < toastUntil) {
                pHint.alpha = (255 * min(1f, (toastUntil - now) / 400f)).toInt()
                c.drawText(toast, Design.SAFE + pHint.measureText(toast) / 2, 82f, pHint)
                pHint.alpha = 255
            } else {
                // Page names, the current one lit.
                val names = Page.entries.map { context.getString(it.title) }
                val gap = 30f
                var x = Design.SAFE
                for ((i, n) in names.withIndex()) {
                    val wd = pTab.measureText(n)
                    pTab.color = if (i == page.ordinal) Design.TEXT else Design.DIM
                    c.drawText(n, x + wd / 2, 82f, pTab)
                    if (i == page.ordinal) { fill.color = Design.TEXT; c.drawRect(x, 96f, x + wd, 99f, fill) }
                    x += wd + gap
                }
            }
            var right = Design.W - Design.SAFE
            if (snap.batteryPct >= 0) {
                val pct = snap.batteryPct.roundToInt().coerceIn(0, 100)
                // battery outline with its level
                line.strokeWidth = 3f; line.color = Design.DIM
                r.set(right - 44, 60f, right - 4, 82f); c.drawRect(r, line)
                fill.color = if (pct <= 15) Design.ALERT else Design.DIM
                c.drawRect(right, 66f, right + 3, 76f, fill)
                c.drawRect(right - 40, 64f, right - 40 + 32 * pct / 100f, 78f, fill)
                right -= 56
                c.drawText("$pct%", right, 82f, pBodyR)
                right -= pBodyR.measureText("$pct%") + 24
            }
            if (h.recording) {
                // a red dot and the time only: the page names need the room
                val s = (now - h.recStartMs) / 1000
                val label = "%d:%02d".format(s / 60, s % 60)
                c.drawText(label, right, 82f, pBodyR)
                fill.color = Design.ALERT
                fill.alpha = (160 + 95 * sin(now / 300.0)).toInt().coerceIn(0, 255)
                c.drawCircle(right - pBodyR.measureText(label) - 18, 72f, 8f, fill)
                fill.alpha = 255
            }
        }

        // ---- Overview -------------------------------------------------------------------------

        private fun overview(c: Canvas, now: Long) {
            traces(c, now, 4, Design.SAFE, 128f, 760f, 560f, labels = true)
            flower(c, 1016f, 300f, 150f)
            heartSmall(c)
            mirrorHead(c, 96f, 624f, 30f, detail = false)
            gauge(c, R.string.muse_calm, snap.calm, 170f, 300f, 632f)
            gauge(c, R.string.muse_focus, snap.focus, 470f, 300f, 632f)
            hintLine(c, 702f, null)
        }

        /** [n] traces in lanes between [top] and [bottom], with blink and clench marks. */
        private fun traces(c: Canvas, now: Long, n: Int, left: Float, top: Float, right: Float, bottom: Float, labels: Boolean) {
            val lane = (bottom - top) / n
            val tw = right - left - (if (labels) 70f else 0f)
            val x0 = right - tw
            for (i in 0 until n) {
                val buf = snap.eeg[i]; val pos = snap.eegPos[i]; val size = buf.size
                val mid = top + lane * (i + 0.5f)
                val target = (3.0 * snap.spread[i]).toFloat().coerceIn(20f, 400f)
                scale[i] += (target - scale[i]) * 0.05f
                val k = lane * 0.46f / scale[i]
                val f = snap.fit[i]
                line.color = when (f) { Fit.OFF -> Design.FAINT; Fit.POOR -> Design.DIM; else -> wave }
                line.strokeWidth = 3f
                path.reset()
                val px = tw.toInt()
                for (x in 0 until px) {
                    val idx = (pos + (x * size / px)) % size
                    val y = mid - (buf[idx] * k).toFloat().coerceIn(-lane * 0.5f, lane * 0.5f)
                    if (x == 0) path.moveTo(x0 + x, y) else path.lineTo(x0 + x, y)
                }
                c.drawPath(path, line)
                if (labels) {
                    pBody.color = if (f == Fit.OFF) Design.FAINT else Design.DIM
                    c.drawText(MuseProtocol.EEG_NAMES[i], left, mid + 10, pBody)
                    pBody.color = Design.DIM
                }
            }
            // Marks: blinks on the forehead lanes, clenches on the ear lanes, scrolling with the waves.
            for ((t, name) in events) {
                val age = (now - t) / (Muse.TRACE_S * 1000f)
                if (age > 1f) continue
                val x = right - age * tw
                val lanes = when (name) {
                    "blink", "double_blink", "brows", "look_left", "look_right" -> intArrayOf(1, 2); "clench" -> intArrayOf(0, 3); else -> continue
                }
                fill.color = when (name) { "clench" -> Design.accent(1); "brows" -> Design.accent(3); "look_left", "look_right" -> Design.accent(5); else -> Design.accent(0) }
                fill.alpha = (255 * (1 - age)).toInt()
                for (l in lanes) if (l < n) {
                    val y = top + lane * l + 8
                    path.reset(); path.moveTo(x - 9, y); path.lineTo(x + 9, y); path.lineTo(x, y + 14); path.close()
                    c.drawPath(path, fill)
                }
                fill.alpha = 255
            }
        }

        /** Five petals, one per band, length from its share (sqrt so small bands still show). */
        private fun flower(c: Canvas, cx: Float, cy: Float, rMax: Float) {
            for (b in Band.entries) {
                val ang = -PI / 2 + b.ordinal * 2 * PI / 5
                val len = 26f + (rMax - 26f) * sqrt(snap.rel[b.ordinal].toFloat().coerceIn(0f, 1f))
                val wdt = 0.30
                val tipX = cx + (cos(ang) * len).toFloat(); val tipY = cy + (sin(ang) * len).toFloat()
                val lx = cx + (cos(ang - wdt) * len * 0.55f).toFloat(); val ly = cy + (sin(ang - wdt) * len * 0.55f).toFloat()
                val rx = cx + (cos(ang + wdt) * len * 0.55f).toFloat(); val ry = cy + (sin(ang + wdt) * len * 0.55f).toFloat()
                path.reset(); path.moveTo(cx, cy); path.quadTo(lx, ly, tipX, tipY); path.quadTo(rx, ry, cx, cy); path.close()
                fill.color = Design.withAlpha(bandColor[b.ordinal], 0.22f); c.drawPath(path, fill)
                line.color = bandColor[b.ordinal]; line.strokeWidth = 3f; c.drawPath(path, line)
                val lr = rMax + 26f
                pBodyC.color = bandColor[b.ordinal]
                c.drawText(bandGlyph[b.ordinal], cx + (cos(ang) * lr).toFloat(), cy + (sin(ang) * lr).toFloat() + 10, pBodyC)
            }
            pBodyC.color = Design.DIM
            fill.color = Design.TEXT; c.drawCircle(cx, cy, 5f, fill)
        }

        private fun beat(): Float = if (snap.heartLocked) exp(-snap.sinceBeatS.toFloat() * 6f) else 0f

        private fun heartSmall(c: Canvas) {
            val cx = 850f; val cy = 594f
            ring(c, cx, cy, 40f, 10f)
            val bpm = snap.bpm.roundToInt()
            pBig.color = if (snap.heartLocked) Design.TEXT else Design.FAINT
            val txt = if (bpm > 0) "$bpm" else "–"
            c.drawText(txt, 910f, 618f, pBig)
            c.drawText(context.getString(R.string.muse_bpm), 918f + pBig.measureText(txt), 618f, pBody)
            if (snap.heartLocked && snap.rmssd > 0) c.drawText(context.getString(R.string.muse_hrv, snap.rmssd.roundToInt()), 910f, 664f, pBody)
            pulse(c, 1080f, 560f, Design.W - Design.SAFE, 640f)
        }

        private fun ring(c: Canvas, cx: Float, cy: Float, rr: Float, grow: Float) {
            val b = beat()
            line.color = if (snap.heartLocked) heart else Design.FAINT
            line.strokeWidth = Design.STROKE + 4 * b
            c.drawCircle(cx, cy, rr + grow * b, line)
            if (snap.heartLocked) { fill.color = Design.withAlpha(heart, 0.18f + 0.5f * b); c.drawCircle(cx, cy, (rr + grow * b) * 0.55f, fill) }
        }

        private fun pulse(c: Canvas, left: Float, top: Float, right: Float, bottom: Float) {
            val buf = snap.pulse; val pos = snap.pulsePos; val n = buf.size
            var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
            for (v in buf) { if (v < lo) lo = v; if (v > hi) hi = v }
            if (hi - lo < 1e-6) return
            path.reset()
            val w = right - left
            for (i in 0 until n) {
                val v = buf[(pos + i) % n]
                val x = left + w * i / (n - 1)
                val y = bottom - ((v - lo) / (hi - lo)).toFloat() * (bottom - top)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            line.color = if (snap.heartLocked) heart else Design.DIM
            line.strokeWidth = 3f
            c.drawPath(path, line)
        }

        private fun poseTick(now: Long, dt: Float) {
            if (!snap.imuLive) { levelSince = 0L; return }
            if (levelSince == 0L) { levelSince = now; levelN = 0; levelPitch = 0.0 }
            if (now - levelSince < LEVEL_MS) { levelN++; levelPitch += (snap.pitch - levelPitch) / levelN }
            // blink: shut in 70 ms, held 60 ms, open again over 170 ms (a real blink's rhythm)
            val since = events.lastOrNull { it.second == "blink" || it.second == "double_blink" }?.let { now - it.first } ?: Long.MAX_VALUE
            blink = when {
                since < 70 -> since / 70f
                since < 130 -> 1f
                since < 300 -> 1f - (since - 130) / 170f
                else -> 0f
            }
            clench += ((if (snap.clenching) 1f else 0f) - clench) * (1 - exp(-dt / 90.0)).toFloat()
            brows += ((if (snap.brows) 1f else 0f) - brows) * (1 - exp(-dt / 90.0)).toFloat()
            gaze += (snap.gaze.toFloat() - gaze) * (1 - exp(-dt / 80.0)).toFloat()
            val ahead = min(snap.imuAgeMs, 80L) / 1000.0
            val k = 1 - exp(-dt / 30.0)
            showPitch += (snap.pitch - levelPitch + snap.pitchRate * ahead - showPitch) * k
            showRoll += (snap.roll + snap.rollRate * ahead - showRoll) * k
            showYaw += (snap.yaw + snap.yawRate * ahead - showYaw) * k
        }

        /**
         * The mirror head ([MuseHead]) at [cx], [cy] (its eye line), [s] px per head unit. [detail]
         * adds the shoulders and the face; the small one on the overview is outline, ears and band.
         */
        private fun mirrorHead(c: Canvas, cx: Float, cy: Float, s: Float, detail: Boolean) {
            head.pose(showPitch, showRoll, showYaw)
            val stroke = if (detail) Design.STROKE else 3f
            line.strokeWidth = stroke
            // shoulders and neck first: the head is filled black over them
            line.color = Design.DIM
            if (detail) for (sh in head.shoulders) {
                path.reset()
                for (i in 0 until sh.size / 2) {
                    val x = cx + sh[2 * i] * s; val y = cy - sh[2 * i + 1] * s
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                c.drawPath(path, line)
            }
            for (side in 0..1) {
                for (a in 0..2) neckPt[a] = head.neckTop[3 * side + a]
                head.place(neckPt, 0, pt, 0)
                val by = if (detail) head.neckBase[2 * side + 1] else -1.30f
                c.drawLine(cx + pt[0] * s, cy - pt[1] * s, cx + head.neckBase[2 * side] * s, cy - by * s, line)
            }
            // outline: a closed Catmull-Rom through the hull
            val n = head.hullN; val h = head.hull
            headPath.reset()
            fun hx(k: Int) = cx + h[2 * Math.floorMod(k, n)] * s
            fun hy(k: Int) = cy - h[2 * Math.floorMod(k, n) + 1] * s
            headPath.moveTo(hx(0), hy(0))
            for (k in 0 until n) headPath.cubicTo(
                hx(k) + (hx(k + 1) - hx(k - 1)) / 6, hy(k) + (hy(k + 1) - hy(k - 1)) / 6,
                hx(k + 1) - (hx(k + 2) - hx(k)) / 6, hy(k + 1) - (hy(k + 2) - hy(k)) / 6,
                hx(k + 1), hy(k + 1))
            headPath.close()
            // the far ear goes behind the head (the black fill hides it where the face is), the ear
            // turned toward the viewer is drawn on top; everything else is clipped to the outline
            if (detail) for (cv in head.curves) if (cv.kind == MuseHead.Kind.EAR && !nearEar(cv)) ear(c, cv, cx, cy, s, stroke)
            fill.color = Color.BLACK; c.drawPath(headPath, fill)
            if (detail) for (cv in head.curves) if (cv.kind == MuseHead.Kind.EAR && nearEar(cv)) ear(c, cv, cx, cy, s, stroke)
            line.color = Design.TEXT; line.strokeWidth = stroke
            c.drawPath(headPath, line)
            c.save()
            c.clipPath(headPath)
            for (cv in head.curves) {
                when (cv.kind) {
                    MuseHead.Kind.EAR -> continue
                    MuseHead.Kind.BAND -> { line.color = Design.accent(5); line.strokeWidth = if (detail) 8f else 5f }
                    MuseHead.Kind.BROW -> {
                        if (!detail) continue
                        line.color = if (brows > 0.5f) Design.TEXT else Design.DIM; line.strokeWidth = 3f
                        if (brows > 0.01f) { c.save(); c.translate(0f, -BROW_LIFT_PX * brows); curveOn(c, cv, cx, cy, s); c.restore(); continue }
                    }
                    MuseHead.Kind.NOSE -> { if (!detail) continue; line.color = Design.TEXT; line.strokeWidth = 3f }
                    else -> { if (!detail) continue; line.color = Design.TEXT; line.strokeWidth = 3f }
                }
                curveOn(c, cv, cx, cy, s)
            }
            if (detail) face(c, cx, cy, s)
            c.restore()
            // electrodes: lit while their contact is good or ok
            for (e in 0..3) {
                if (head.facing(head.electrodes, 3 * e) <= MuseHead.VISIBLE) continue
                head.place(head.electrodes, 3 * e, pt, 0)
                fill.color = when (snap.fit[e]) { Fit.GOOD, Fit.OK -> Design.TEXT; Fit.POOR -> Design.DIM; Fit.OFF -> Design.FAINT }
                c.drawCircle(cx + pt[0] * s, cy - pt[1] * s, if (detail) 9f else 4f, fill)
            }
        }

        /** Facing the viewer at least as much as from the front (0.6): it is on the near side. */
        private fun nearEar(cv: MuseHead.Curve) = head.facing(cv.pts, 0, MuseHead.Kind.EAR) > 0.45f

        private fun ear(c: Canvas, cv: MuseHead.Curve, cx: Float, cy: Float, s: Float, stroke: Float) {
            line.color = Design.DIM; line.strokeWidth = stroke
            curveOn(c, cv, cx, cy, s)
        }

        /** The moving parts: lids (open, blinking), pupils, mouth, jaw muscles. */
        private fun face(c: Canvas, cx: Float, cy: Float, s: Float) {
            line.color = Design.TEXT; line.strokeWidth = 3f
            for (e in 0..1) {
                blend(head.lidOpen[e]!!, head.lidShut[e]!!, blink, lidNow[e])
                curveOn(c, lidNow[e], cx, cy, s)
                if (blink < 0.5f && head.facing(head.pupils, 3 * e) > MuseHead.VISIBLE) {
                    head.place(head.pupils, 3 * e, pt, 0)
                    fill.color = Design.TEXT
                    // a mirror: looking to your left moves the eyes to the screen's left
                    c.drawCircle(cx + pt[0] * s + GAZE_PX * gaze, cy - pt[1] * s, 7f, fill)
                }
            }
            blend(head.mouthRest, head.mouthPressed, clench, mouthNow)
            curveOn(c, mouthNow, cx, cy, s)
            if (clench > 0.05f) {
                line.color = Design.accent(1); line.alpha = (255 * clench).toInt()
                for (m in head.masseters) curveOn(c, m, cx, cy, s)
                line.alpha = 255
            }
        }

        private fun blend(a: MuseHead.Curve, b: MuseHead.Curve, t: Float, into: MuseHead.Curve) {
            for (i in into.pts.indices) into.pts[i] = a.pts[i] + (b.pts[i] - a.pts[i]) * t
        }

        /** One curve of the head, the parts that face the viewer. */
        private fun curveOn(c: Canvas, cv: MuseHead.Curve, cx: Float, cy: Float, s: Float) {
            path.reset()
            var open = false
            for (k in 0 until cv.n) {
                if (head.facing(cv.pts, 3 * k, cv.kind) <= MuseHead.VISIBLE) { open = false; continue }
                head.place(cv.pts, 3 * k, pt, 0)
                val x = cx + pt[0] * s; val y = cy - pt[1] * s
                if (open) path.lineTo(x, y) else path.moveTo(x, y)
                open = true
            }
            c.drawPath(path, line)
        }

        /** A thin 0..1 bar with its label; quiet while the baseline is still being learned. */
        private fun gauge(c: Canvas, label: Int, v: Double, x: Float, w: Float, y: Float) {
            val learning = snap.baselineLeftS > 0
            pBody.color = Design.DIM
            c.drawText(context.getString(label), x, y - 8, pBody)
            fill.color = Design.FAINT
            c.drawRect(x, y + 10, x + w, y + 14, fill)
            if (learning) {
                fill.color = Design.DIM
                c.drawRect(x, y + 8, x + w * (1 - (snap.baselineLeftS / 30.0).toFloat()), y + 16, fill)
            } else {
                fill.color = Design.TEXT
                c.drawRect(x, y + 8, x + w * v.toFloat(), y + 16, fill)
            }
        }

        // ---- Pages ----------------------------------------------------------------------------

        private fun wavesPage(c: Canvas, now: Long) {
            traces(c, now, 5, Design.SAFE, 128f, Design.W - Design.SAFE - 190f, 640f, labels = true)
            for (i in 0 until 5) {
                pBodyR.color = Design.DIM
                val y = 128f + (640f - 128f) / 5 * i + 30
                c.drawText("±${scale[i].roundToInt()} µV", Design.W - Design.SAFE, y, pBodyR)
                // the mains hum the filter takes out of this wave
                if (i < 4) {
                    if (snap.hum[i] > EegChannel.HUM_POOR_UV) pBodyR.color = Design.accent(1)
                    c.drawText("50 Hz  ${snap.hum[i].roundToInt()} µV", Design.W - Design.SAFE, y + 36f, pBodyR)
                }
            }
            pBodyR.color = Design.DIM
            hintLine(c, 690f, R.string.muse_waves_hint)
        }

        /** Shifts one column in every 250 ms; each cell = the mean of the four spectra at that Hz. */
        private fun spectrogram(now: Long) {
            if (now - specAt >= 250) {
                specAt = now
                for (y in 0 until specRows) System.arraycopy(specPx, y * specCols + 1, specPx, y * specCols, specCols - 1)
                for (hz in 1..specRows) {
                    var s = 0.0; var n = 0
                    for (ch in 0 until 4) if (snap.fit[ch] != Fit.OFF) { s += snap.spectrum[ch][hz]; n++ }
                    val db = if (n == 0) -10.0 else 10 * kotlin.math.log10(s / n + 1e-6)
                    // -10..+25 dB µV²/Hz -> 0..1
                    val t = ((db + 10) / 35).coerceIn(0.0, 1.0).toFloat()
                    val band = Band.entries.firstOrNull { hz >= it.lo && hz < it.hi } ?: Band.GAMMA
                    val col = Design.mix(Color.BLACK, bandColor[band.ordinal], t * t)
                    specPx[(specRows - hz) * specCols + specCols - 1] = col
                }
                spec.setPixels(specPx, 0, specCols, 0, 0, specCols, specRows)
            }
        }

        private fun bandsPage(c: Canvas) {
            val left = Design.SAFE + 60; val right = Design.W - Design.SAFE; val top = 128f; val bottom = 560f
            r.set(left, top, right, bottom)
            c.drawBitmap(spec, specSrc, r, pSpec)
            // Band edges and names on the left; alpha outlined.
            fun yHz(hz: Double) = (bottom - (hz - 0.5) / specRows * (bottom - top)).toFloat()
            for (b in Band.entries) {
                val y0 = yHz(b.lo); val y1 = yHz(min(b.hi, specRows + 0.5))
                pBody.color = bandColor[b.ordinal]
                c.drawText(bandGlyph[b.ordinal], Design.SAFE + 10, (y0 + y1) / 2 + 10, pBody)
            }
            line.color = Design.TEXT; line.strokeWidth = 3f
            c.drawRect(left, yHz(Band.ALPHA.hi), right, yHz(Band.ALPHA.lo), line)
            pBody.color = Design.DIM
            // Shares below: δ 32 %  θ 18 % …
            val step = (right - left) / 5
            for (b in Band.entries) {
                val x = left + step * b.ordinal
                pBody.color = bandColor[b.ordinal]
                c.drawText("${bandGlyph[b.ordinal]}  ${(snap.rel[b.ordinal] * 100).roundToInt()}%", x, 620f, pBody)
                fill.color = bandColor[b.ordinal]
                c.drawRect(x, 640f, x + (step - 40) * snap.rel[b.ordinal].toFloat(), 646f, fill)
            }
            pBody.color = Design.DIM
        }

        private fun heartPage(c: Canvas) {
            ring(c, 400f, 360f, 130f, 26f)
            val bpm = snap.bpm.roundToInt()
            pHuge.color = if (snap.heartLocked) Design.TEXT else Design.FAINT
            val txt = if (bpm > 0) "$bpm" else "–"
            c.drawText(txt, 660f, 420f, pHuge)
            c.drawText(context.getString(R.string.muse_bpm), 680f + pHuge.measureText(txt), 420f, pTitle)
            if (snap.heartLocked && snap.rmssd > 0) c.drawText(context.getString(R.string.muse_hrv, snap.rmssd.roundToInt()), 664f, 480f, pBody)
            if (!snap.heartLocked) c.drawText(context.getString(if (snap.ppgLive) R.string.muse_heart_finding else R.string.muse_heart_none), 664f, 480f, pBody)
            // Muse lab plan MS5: breathing, the pulse against the start, the oxygen's direction (never a %)
            if (snap.ppgLive) {
                c.drawText(if (snap.breathRate.isNaN()) context.getString(R.string.muse_breath_finding)
                    else context.getString(R.string.muse_breath, snap.breathRate.roundToInt()), 664f, 200f, pBody)
                val o = snap.oxygenTrend
                val oxygen = context.getString(when {
                    o.isNaN() -> R.string.muse_oxygen_learning
                    o > OXYGEN_STEP -> R.string.muse_oxygen_up
                    o < -OXYGEN_STEP -> R.string.muse_oxygen_down
                    else -> R.string.muse_oxygen_steady
                })
                val pulse = if (snap.pulseRel.isNaN()) "" else context.getString(R.string.muse_pulse_rel, (snap.pulseRel * 100).roundToInt()) + "  ·  "
                c.drawText(pulse + oxygen, 664f, 246f, pBody)
            }
            pulse(c, Design.SAFE, 560f, Design.W - Design.SAFE, 660f)
        }

        private fun motionPage(c: Canvas, now: Long) {
            mirrorHead(c, 400f, 330f, 140f, detail = true)
            // Nod, tilt, turn: a dial each (the needle is the angle), lit while its gesture builds,
            // full when it lands (nod, a held tilt, a shake).
            val x = 800f
            motionDial(c, x, 222f, R.string.muse_pose_nod, showPitch, abs(snap.pitchRate) / MusePose.SWING_DPS, now, "nod")
            motionDial(c, x, 352f, R.string.muse_pose_tilt, showRoll, abs(snap.roll) / MusePose.TILT_DEG, now, "tilt_left", "tilt_right")
            motionDial(c, x, 482f, R.string.muse_pose_turn, showYaw, abs(snap.yawRate) / MusePose.SWING_DPS, now, "shake")
            // How much the head moves (gyro, °/s), quiet until it does.
            val left = 760f; val right = Design.W - Design.SAFE; val top = 576f; val bottom = 636f
            val n = snap.imu[3].size
            path.reset()
            var peak = 0.0
            for (i in 0 until n) {
                val ix = (snap.imuPos + i) % n
                val v = sqrt(snap.imu[3][ix].let { it * it } + snap.imu[4][ix].let { it * it } + snap.imu[5][ix].let { it * it })
                if (i > n - 26) peak = max(peak, v)
                val px = left + (right - left) * i / (n - 1)
                val py = bottom - (v / 200.0 * (bottom - top)).toFloat().coerceIn(0f, bottom - top)
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            line.color = if (peak > 20) Design.DIM else Design.FAINT; line.strokeWidth = 3f
            c.drawPath(path, line)
            c.drawText(context.getString(R.string.muse_motion_hint), (left + right) / 2, 690f, pBodyC)
        }

        private fun motionDial(c: Canvas, x: Float, y: Float, label: Int, deg: Double, build: Double, now: Long, vararg gestures: String) {
            val rr = 40f
            val landed = events.lastOrNull { it.second in gestures }?.let { now - it.first }?.takeIf { it < 1200 }
            val glow = if (landed != null) 1f - landed / 1200f else 0f
            // the ring: faint, brightening as the gesture builds, full accent when it lands
            line.strokeWidth = 3f; line.color = Design.FAINT
            c.drawCircle(x, y, rr, line)
            val b = build.toFloat().coerceIn(0f, 1f)
            if (b > 0.15f && glow == 0f) {
                line.color = Design.DIM
                r.set(x - rr, y - rr, x + rr, y + rr)
                c.drawArc(r, -90f, 360f * b, false, line)
            }
            if (glow > 0f) {
                line.color = Design.accent(5); line.alpha = (255 * glow).toInt(); line.strokeWidth = Design.STROKE
                c.drawCircle(x, y, rr, line)
                line.alpha = 255
            }
            // the needle: straight up at 0°, leaning with the angle
            val a = Math.toRadians(deg.coerceIn(-90.0, 90.0))
            line.color = Design.TEXT; line.strokeWidth = Design.STROKE
            c.drawLine(x, y, x + (sin(a) * (rr - 8)).toFloat(), y - (cos(a) * (rr - 8)).toFloat(), line)
            fill.color = Design.TEXT; c.drawCircle(x, y, 5f, fill)
            pBody.color = if (glow > 0f) Design.TEXT else Design.DIM
            c.drawText(context.getString(label, deg.roundToInt()), x + rr + 28, y + 10, pBody)
            pBody.color = Design.DIM
        }

        private fun mindPage(c: Canvas) {
            dial(c, 400f, 380f, R.string.muse_calm, snap.calm, Design.accent(3))
            dial(c, 880f, 380f, R.string.muse_focus, snap.focus, Design.accent(1))
            val hint = if (snap.baselineLeftS > 0) context.getString(R.string.muse_learning, snap.baselineLeftS.roundToInt())
                else context.getString(R.string.muse_mind_hint)
            c.drawText(hint, Design.W / 2, 660f, pHint)
        }

        private fun dial(c: Canvas, cx: Float, cy: Float, label: Int, v: Double, color: Int) {
            val rr = 170f
            r.set(cx - rr, cy - rr, cx + rr, cy + rr)
            line.strokeWidth = 8f; line.color = Design.FAINT
            c.drawArc(r, 135f, 270f, false, line)
            val learning = snap.baselineLeftS > 0
            line.color = if (learning) Design.DIM else color
            val frac = if (learning) (1 - snap.baselineLeftS / 30.0).toFloat() else v.toFloat()
            c.drawArc(r, 135f, 270f * frac.coerceIn(0f, 1f), false, line)
            pHugeC.color = if (learning) Design.FAINT else Design.TEXT
            c.drawText(if (learning) "…" else "${(v * 100).roundToInt()}", cx, cy + 40, pHugeC)
            pBodyC.color = Design.DIM
            c.drawText(context.getString(label), cx, cy + rr - 10, pBodyC)
        }
    }

    private companion object {
        /** How far the brows lift and the eyes move on the Motion page's head, px. */
        const val BROW_LIFT_PX = 10f
        const val GAZE_PX = 9f
        /** The oxygen trend counts as rising or falling past this (its noise on a still band is about 0.05). */
        const val OXYGEN_STEP = 0.06
        const val FIT_MS = 2000f
        const val LEVEL_MS = 2000L
        val FIT_HINTS = intArrayOf(R.string.muse_fit_tp9, R.string.muse_fit_af7, R.string.muse_fit_af8, R.string.muse_fit_tp10)
    }
}
