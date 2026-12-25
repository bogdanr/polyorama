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
import android.view.Choreographer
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
import io.github.bogdanr.polyorama.core.muse.LabPart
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
 * It opens on the fit view (the head from above, one ring per electrode filling as its contact settles, one hint naming
 * the worst one) and eases into the pages once all four are good: Overview (you in the middle, each sensor's wave
 * flowing out of its side), Waves (with the mains hum the filter takes out), Bands, Heart, Face, Mind; Electric
 * ([MuseFieldPage]) needs no good contact. ◀ ▶ change page. Each page offers what can be done there on its bottom row:
 * ▼ or OK steps onto it, OK starts, Back steps off. The exercises (Breath, Breath hold, Eyes, Face, Mind reader) run on this same
 * screen ([MuseLabStage]) and come back to their page. The band streams only while this screen is in front ([MuseHub.listen]).
 *
 * Colour: the waves are neutral (an oscilloscope on a black wall); colour carries meaning only:
 * the bands go violet (slow) → amber (fast), the heart is magenta. Each frame is guarded: a bad
 * one is recorded and skipped, and repeated failures leave the screen.
 */
class MuseActivity : Activity() {
    private lateinit var view: MuseView
    private val events = ConcurrentLinkedQueue<Pair<Long, String>>()
    private val listener = MuseHub.Listener { e ->
        if (e !is Muse.Event.Control) { events.add(SystemClock.elapsedRealtime() to e.name); view.heard(e.name) }
    }
    private var hub: MuseHub? = null

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        kotlin.concurrent.thread { MuseHead.warm() }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = MuseView(this)
        setContentView(view)
        asked(intent)
    }

    override fun onNewIntent(intent: android.content.Intent) { super.onNewIntent(intent); asked(intent) }

    /** The phone or the menu says who wears the band and which exercise to open. */
    private fun asked(i: android.content.Intent) = view.asked(i.getStringExtra(EXTRA_PROFILE), LabPart.of(i.getStringExtra(EXTRA_PART)))

    override fun onResume() {
        super.onResume()
        KeyBus.attach(this)
        AgentService.instance?.cluster?.keysHere() // or the menu below opens this again at each OK another wall hears
        attach()
        view.start()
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
        view.stop()
        hub?.unlisten(listener)
        hub = null
        KeyBus.detach(this)
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (!isFinishing) finish()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        return view.key(keyCode) || super.onKeyDown(keyCode, event)
    }

    private enum class Page(val title: Int) {
        OVERVIEW(R.string.muse_page_overview), WAVES(R.string.muse_page_waves), BANDS(R.string.muse_page_bands),
        HEART(R.string.muse_page_heart), FACE(R.string.muse_page_face), MIND(R.string.muse_page_mind),
        ELECTRIC(R.string.muse_page_electric);

        /** What can be done on this page: its exercises; [RECORD] = the raw signal. */
        val does: List<LabPart?> get() = when (this) {
            WAVES -> listOf(RECORD)
            HEART -> listOf(LabPart.BREATH, LabPart.HOLD)
            FACE -> listOf(LabPart.EYES, LabPart.FACE)
            MIND -> listOf(LabPart.MIND)
            else -> emptyList()
        }
    }

    private inner class MuseView(ctx: Context) : View(ctx), MuseLabStage.Host, Choreographer.FrameCallback {
        override val snap = MuseSnap()
        override val hub get() = this@MuseActivity.hub
        override val contactMs get() = goodMs
        /** elapsedRealtime (ms) of the vsync the frame being drawn belongs to: the exercises' clock. */
        override var frameMs = 0.0; private set
        /** The frame came after a skipped vsync. */
        override var frameLate = false; private set
        override var periodMs = 1000.0 / 60; private set
        private var lastFrameNs = 0L
        private var going = false
        private val lab = MuseLabStage(ctx, this)
        /** The action the remote stands on, -1 = on the pages. */
        private var action = -1
        private var actionAt = 0L
        private var page = Page.OVERVIEW
        private var pageAt = 0L
        private val field = MuseFieldPage(ctx)
        private var relief = -1

        fun start() {
            periodMs = 1000.0 / (display?.refreshRate?.takeIf { it > 1f } ?: 60f)
            going = true; lastFrameNs = 0L
            Choreographer.getInstance().postFrameCallback(this)
        }

        fun stop() { going = false; Choreographer.getInstance().removeFrameCallback(this); lab.leaving() }

        override fun doFrame(ns: Long) {
            if (!going) return
            frameMs = (ns + SystemClock.elapsedRealtimeNanos() - System.nanoTime()) / 1e6
            frameLate = lastFrameNs != 0L && (ns - lastFrameNs) / 1e6 > periodMs * 1.5
            lastFrameNs = ns
            invalidate()
            Choreographer.getInstance().postFrameCallback(this)
        }

        fun heard(name: String) = lab.heard(name)

        fun asked(profile: String?, part: LabPart?) {
            if (lab.running) return
            profile?.let { lab.wearer(it) }
            if (part != null) { go(Page.entries.first { part in it.does }); action = page.does.indexOf(part); lab.open(part) }
        }

        override fun labClosed(part: LabPart) { pageAt = SystemClock.elapsedRealtime() }

        override fun drawModel(c: Canvas, blink: Float, brows: Float, clench: Float, gaze: Float) {
            art.head.let { it.watching = false; it.blink = blink; it.clench = clench; it.brows = brows; it.gaze = gaze }
            art.draw(c, 340f, 308f, 158f) { Design.TEXT }
        }

        override fun drawContact(c: Canvas, title: String, hint: String, needed: IntArray) = contact(c, title, hint, needed)

        fun key(k: Int): Boolean {
            if (lab.isOpen) return lab.key(k)
            val does = page.does
            when (k) {
                KeyEvent.KEYCODE_DPAD_LEFT -> if (action > 0) step(action - 1) else if (action < 0) go(page.next(-1))
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (action < 0) go(page.next(1)) else if (action < does.size - 1) step(action + 1)
                KeyEvent.KEYCODE_DPAD_DOWN -> if (action < 0 && does.isNotEmpty()) step(0)
                KeyEvent.KEYCODE_DPAD_UP -> step(-1)
                KeyEvent.KEYCODE_BACK -> if (action >= 0) step(-1) else return false
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> when {
                    does.isEmpty() -> {}
                    action < 0 -> step(0)
                    does[action] == RECORD -> toggleRecording()
                    else -> lab.open(does[action]!!)
                }
                else -> return false
            }
            return true
        }

        private fun step(to: Int) { if (to != action) { action = to; actionAt = SystemClock.elapsedRealtime() } }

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
        private val pAct = paint(Design.BODY, Design.TEXT, "sans-serif-light")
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
        private val art = MuseHeadArt()
        private val aboveArt = MuseHeadArt()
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

        // Auto-scale per trace (µV for ± full lane), eased.
        private val scale = FloatArray(5) { 60f }

        init { setBackgroundColor(Color.BLACK) }

        private fun Page.next(d: Int) = Page.entries[Math.floorMod(ordinal + d, Page.entries.size)]

        private fun go(to: Page) {
            page = to; action = -1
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
        }

        private fun frame(c: Canvas) {
            val now = SystemClock.elapsedRealtime()
            val dt = if (lastDraw == 0L) 16f else min(100f, (now - lastDraw).toFloat())
            lastDraw = now
            c.drawColor(Color.BLACK)
            c.scale(width / Design.W, height / Design.H)
            val h = attach()
            if (h != null) h.snapshot(snap)
            // Fit progress: fills while ok or good, drains twice as fast otherwise.
            for (i in 0 until 4) goodMs[i] = if (snap.eegLive && snap.fit[i] >= Fit.OK) min(FIT_MS, goodMs[i] + dt) else max(0f, goodMs[i] - 2 * dt)
            while (events.size > 40) events.poll()
            if (lab.isOpen) { if (h != null && !lab.running) header(c, h, now); lab.frame(c); return }
            if (h != null) header(c, h, now)
            if (h == null) { message(c, R.string.muse_connecting, now); return }
            when (h.state) {
                MuseHub.State.NO_HEADBAND -> { message(c, R.string.muse_no_headband, now, spin = false); return }
                MuseHub.State.CONNECTING -> { message(c, R.string.muse_connecting, now); return }
                MuseHub.State.UNSUPPORTED -> { message(c, R.string.muse_unsupported, now, spin = false); return }
                else -> {}
            }
            if (!snap.eegLive) { message(c, R.string.muse_waiting, now); return }
            if (snap.upsideDown) { message(c, R.string.muse_upside_down, now, spin = false); return }
            // the laptop was put away: say how much that helped (whatever page is open)
            if (relief < 0) relief = snap.relief
            if (snap.relief != relief) { relief = snap.relief; flash(context.getString(R.string.muse_field_relief, snap.reliefFrom.roundToInt(), snap.reliefTo.roundToInt()), 6000) }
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
                Page.FACE -> facePage(c, now)
                Page.MIND -> mindPage(c)
                else -> {}
            }
            actions(c, h, now) }
            c.restore()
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

        private fun fitView(c: Canvas, now: Long) {
            val done = goodMs.count { it >= FIT_MS }
            // One hint: the worst electrode; the water tip only after 30 s of trying.
            val w = (0 until 4).filter { goodMs[it] < FIT_MS }.minByOrNull { snap.fit[it].ordinal * 10_000 + goodMs[it] }
            val hint = when {
                snap.humming -> R.string.muse_humming
                w == null -> R.string.muse_fit_hold
                now - fitSince > 30_000 && (now / 6000) % 2 == 1L -> R.string.muse_fit_wet
                else -> FIT_HINTS[w]
            }
            contact(c, context.getString(if (done == 4) R.string.muse_fit_good else R.string.muse_fit_title), context.getString(hint) + if (snap.humming) " (${humUv()} µV)" else "", ALL)
        }

        /** The head from above with a ring filling at each electrode; those not [needed] stay faint. */
        private fun contact(c: Canvas, title: String, hint: String, needed: IntArray) {
            val cx = Design.W / 2; val cy = 422f
            c.drawText(title, cx, 158f, pFitTitle)
            // the head from above, wearing the band
            aboveArt.draw(c, cx, cy, FIT_PX, fromAbove = true)
            for (i in 0 until 4) {
                val x = aboveArt.head.electrodes[2 * i]; val y = aboveArt.head.electrodes[2 * i + 1]
                val f = snap.fit[i]
                val prog = goodMs[i] / FIT_MS
                line.strokeWidth = Design.STROKE
                fill.color = Color.BLACK; c.drawCircle(x, y, 38f, fill)
                if (i !in needed) { fill.color = Design.FAINT; c.drawCircle(x, y, 8f, fill); continue }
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
                if (i == 1 || i == 2) c.drawText(MuseProtocol.EEG_NAMES[i], x, y - 54f, pBodyC)
                else c.drawText(MuseProtocol.EEG_NAMES[i], x + (if (i == 0) -60f else 60f), y + 10f, if (i == 0) pBodyR else pBody)
            }
            c.drawText(hint, cx, 672f, pHint)
        }

        /** The loudest hum of an electrode it spoils, µV. */
        private fun humUv() = (0 until 4).filter { snap.fit[it] == Fit.POOR }.maxOfOrNull { snap.hum[it] }?.roundToInt() ?: 0

        /** The page's hint, or what spoils the signal now. */
        private fun hintLine(c: Canvas, y: Float, hint: Int?) {
            if (snap.humming) { pHint.color = Design.accent(1); c.drawText(context.getString(R.string.muse_humming) + " (${humUv()} µV)", Design.W / 2, y, pHint); pHint.color = Design.TEXT }
            else if (hint != null) c.drawText(context.getString(hint), Design.W / 2, y, pBodyC)
        }

        /**
         * What can be done on this page: a row of outlined words, the one the remote stands on filled white. An exercise
         * tells how long it takes; a tick says it was recorded for this person.
         */
        private fun actions(c: Canvas, h: MuseHub, now: Long) {
            val does = page.does; if (does.isEmpty()) return
            val words = does.map { if (it == RECORD) context.getString(if (h.recording) R.string.muse_stop else R.string.muse_record) else lab.partName(it!!) }
            val more = does.map { if (it == RECORD) "" else context.getString(R.string.muse_minutes, it!!.minutes.let { m -> if (m % 1.0 == 0.0) m.toInt().toString() else m.toString() }) }
            val ticks = does.map { it != RECORD && lab.times(it!!) > 0 }
            val wide = words.indices.map { pAct.measureText(words[it]) + (if (more[it].isEmpty()) 0f else 16f + pAct.measureText(more[it])) + (if (ticks[it]) 40f else 0f) + 56f }
            var x = Design.W / 2 - (wide.sum() + 24f * (does.size - 1)) / 2
            val lit = ease((now - actionAt) / Design.FOCUS_MS.toFloat())
            for (i in does.indices) {
                r.set(x, ROW - 28f, x + wide[i], ROW + 28f)
                val on = i == action
                if (on) { fill.color = Design.withAlpha(Design.TEXT, lit); c.drawRoundRect(r, 28f, 28f, fill) }
                line.color = if (on) Design.TEXT else Design.DIM; line.strokeWidth = 3f; c.drawRoundRect(r, 28f, 28f, line)
                val ink = if (on) Design.mix(Design.TEXT, Design.BLACK, lit) else Design.TEXT
                var tx = x + 28f
                if (ticks[i]) {
                    line.color = if (on) ink else Design.accent(3); line.strokeWidth = Design.STROKE
                    c.drawLine(tx, ROW, tx + 9f, ROW + 9f, line); c.drawLine(tx + 9f, ROW + 9f, tx + 26f, ROW - 11f, line); tx += 40f
                }
                pAct.color = ink; c.drawText(words[i], tx, ROW + 10f, pAct); tx += pAct.measureText(words[i]) + 16f
                pAct.color = if (on) ink else Design.DIM; c.drawText(more[i], tx, ROW + 10f, pAct)
                x += wide[i] + 24f
            }
        }

        // ---- Header: title, pages, battery, recording -------------------------------------------

        private fun header(c: Canvas, h: MuseHub, now: Long) {
            if (now < toastUntil) {
                pHint.alpha = (255 * min(1f, (toastUntil - now) / 400f)).toInt()
                c.drawText(toast, Design.SAFE + pHint.measureText(toast) / 2, 82f, pHint)
                pHint.alpha = 255
            } else {
                // Page names, the current one lit; in an exercise only the page it came from.
                val back = lab.isOpen
                if (back) { val s = "‹  " + context.getString(page.title); pTab.color = Design.DIM; c.drawText(s, Design.SAFE + pTab.measureText(s) / 2, 82f, pTab) }
                val names = Page.entries.map { context.getString(it.title) }
                val gap = 30f
                var x = Design.SAFE
                if (!back) for ((i, n) in names.withIndex()) {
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
            lab.name?.let { pBodyR.color = lab.colour; c.drawText(it, right, 82f, pBodyR); pBodyR.color = Design.DIM; right -= pBodyR.measureText(it) + 24 }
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

        /** You, as the band sees you: each sensor's wave flows out of its own side of the head; heart, bands, calm and focus below. */
        private fun overview(c: Canvas, now: Long) {
            mirrorHead(c, Design.W / 2, 282f, 122f)
            for (i in 0 until 4) {
                val left = i < 2; val y = if (i == 1 || i == 2) 214f else 392f
                stream(c, i, if (left) 432f else Design.W - 432f, if (left) Design.SAFE else Design.W - Design.SAFE, y, now)
            }
            // below: heart, bands, calm and focus
            ring(c, 84f, 612f, 30f, 8f)
            val bpm = snap.bpm.roundToInt(); val txt = if (bpm > 0) "$bpm" else "–"
            pBig.color = if (snap.heartLocked) Design.TEXT else Design.DIM
            c.drawText(txt, 140f, 634f, pBig); c.drawText(context.getString(R.string.muse_bpm), 152f + pBig.measureText(txt), 634f, pBody)
            for (b in Band.entries) {
                val x = 500f + 70f * b.ordinal
                fill.color = bandColor[b.ordinal]
                val hgt = 6f + 74f * sqrt(snap.rel[b.ordinal].toFloat().coerceIn(0f, 1f))
                c.drawRoundRect(x - 14f, 628f - hgt, x + 14f, 628f, 6f, 6f, fill)
                pBodyC.color = bandColor[b.ordinal]; c.drawText(bandGlyph[b.ordinal], x, 664f, pBodyC)
            }
            pBodyC.color = Design.DIM
            gauge(c, R.string.muse_calm, snap.calm, 896f, 156f, 622f)
            gauge(c, R.string.muse_focus, snap.focus, 1076f, 156f, 622f)
            if (snap.humming) hintLine(c, 702f, null)
        }

        /** Electrode [i]'s last [Muse.TRACE_S] s, born at [from] beside the head and flowing out to [to]. */
        private fun stream(c: Canvas, i: Int, from: Float, to: Float, y: Float, now: Long) {
            val buf = snap.eeg[i]; val pos = snap.eegPos[i]; val size = buf.size; val f = snap.fit[i]
            scale[i] += ((3.0 * snap.spread[i]).toFloat().coerceIn(20f, 400f) - scale[i]) * 0.05f
            val k = 62f / scale[i]; val px = abs(to - from).toInt(); val d = if (to > from) 1 else -1
            path.reset()
            for (x in 0..px step 2) {
                // calm at the head, so it grows out of it
                val grow = min(1f, x / 40f)
                val yy = y - (buf[(pos + size - 1 - min(size - 1, x * size / px)) % size] * k * grow).toFloat().coerceIn(-66f, 66f)
                if (x == 0) path.moveTo(from, yy) else path.lineTo(from + d * x, yy)
            }
            line.color = when (f) { Fit.OFF -> Design.FAINT; Fit.POOR -> Design.DIM; else -> wave }; line.strokeWidth = 3f
            c.drawPath(path, line)
            fill.color = if (f >= Fit.OK) Design.TEXT else Design.DIM; c.drawCircle(from, y, 6f, fill)
            for ((t, name) in events) {
                val age = (now - t) / (Muse.TRACE_S * 1000f); if (age > 1f || i !in lanesOf(name)) continue
                fill.color = markColor(name); fill.alpha = (255 * (1 - age)).toInt()
                val x = from + d * age * px; val top = y - 88f
                path.reset(); path.moveTo(x - 9, top); path.lineTo(x + 9, top); path.lineTo(x, top + 14); path.close(); c.drawPath(path, fill)
                fill.alpha = 255
            }
        }

        private fun lanesOf(name: String) = when (name) { "blink", "double_blink", "brows", "look_left", "look_right" -> FOREHEAD; "clench" -> EARS; else -> NONE }
        private fun markColor(name: String) = when (name) { "clench" -> Design.accent(1); "brows" -> Design.accent(3); "look_left", "look_right" -> Design.accent(5); else -> Design.accent(0) }

        /** [n] traces in lanes between [top] and [bottom], with blink and clench marks; behind each, in amber, the mains hum it swims in. */
        private fun traces(c: Canvas, now: Long, n: Int, left: Float, top: Float, right: Float, bottom: Float) {
            val lane = (bottom - top) / n
            val tw = right - left - 86f
            val x0 = right - tw
            for (i in 0 until n) {
                val buf = snap.eeg[i]; val pos = snap.eegPos[i]; val size = buf.size
                val mid = top + lane * (i + 0.5f)
                val target = (3.0 * snap.spread[i]).toFloat().coerceIn(20f, 400f)
                scale[i] += (target - scale[i]) * 0.05f
                val k = lane * 0.46f / scale[i]
                val f = snap.fit[i]
                val px = tw.toInt()
                if (i < 4) {
                    // the sensor really swings this far around the wave, 50 times a second: too fast to draw, so its reach is filled
                    val hum = snap.humTrace[i]; path.reset()
                    fun edge(x: Int, up: Int): Float { val ix = (pos + x * size / px) % size; return mid - ((buf[ix] + up * SWING * hum[ix]) * k).toFloat().coerceIn(-lane * 0.46f, lane * 0.46f) }
                    for (x in 0 until px step 4) if (x == 0) path.moveTo(x0, edge(0, 1)) else path.lineTo(x0 + x, edge(x, 1))
                    for (x in (px - 1) / 4 * 4 downTo 0 step 4) path.lineTo(x0 + x, edge(x, -1))
                    path.close(); fill.color = HUM; c.drawPath(path, fill)
                }
                line.color = if (f == Fit.OFF) Design.FAINT else wave
                line.strokeWidth = 3f
                path.reset()
                for (x in 0 until px) {
                    val idx = (pos + (x * size / px)) % size
                    val y = mid - (buf[idx] * k).toFloat().coerceIn(-lane * 0.5f, lane * 0.5f)
                    if (x == 0) path.moveTo(x0 + x, y) else path.lineTo(x0 + x, y)
                }
                c.drawPath(path, line)
                pBody.color = if (f == Fit.OFF) Design.FAINT else Design.DIM
                c.drawText(MuseProtocol.EEG_NAMES[i], left, mid + 10, pBody)
                pBody.color = Design.DIM
            }
            // Marks: blinks on the forehead lanes, clenches on the ear lanes, scrolling with the waves.
            for ((t, name) in events) {
                val age = (now - t) / (Muse.TRACE_S * 1000f)
                if (age > 1f) continue
                val x = right - age * tw
                val lanes = lanesOf(name); if (lanes.isEmpty()) continue
                fill.color = markColor(name)
                fill.alpha = (255 * (1 - age)).toInt()
                for (l in lanes) if (l < n) {
                    val y = top + lane * l + 8
                    path.reset(); path.moveTo(x - 9, y); path.lineTo(x + 9, y); path.lineTo(x, y + 14); path.close()
                    c.drawPath(path, fill)
                }
                fill.alpha = 255
            }
        }

        private fun beat(): Float = if (snap.heartLocked) exp(-snap.sinceBeatS.toFloat() * 6f) else 0f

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
            gaze += ((if (snap.brows || snap.clenching) 0f else snap.gaze.toFloat()) - gaze) * (1 - exp(-dt / 80.0)).toFloat()
            val ahead = min(snap.imuAgeMs, 80L) / 1000.0
            val k = 1 - exp(-dt / 30.0)
            showPitch += (snap.pitch - levelPitch + snap.pitchRate * ahead - showPitch) * k
            showRoll += (snap.roll + snap.rollRate * ahead - showRoll) * k
            showYaw += (snap.yaw + snap.yawRate * ahead - showYaw) * k
        }

        /** The mirror head ([MuseHeadArt]): the wearer's pose, blinks, glances, brows, clenches and heartbeat; [px] a head unit. */
        private fun mirrorHead(c: Canvas, cx: Float, cy: Float, px: Float) {
            // you look at the wall: its eyes stay on you while your head turns; only a real glance takes them away
            art.head.let { it.watching = true; it.blink = blink; it.clench = clench; it.brows = brows; it.gaze = gaze }
            art.draw(c, cx, cy, px, showPitch, showRoll, showYaw, heart = if (snap.heartLocked) heart else null, beat = beat()) { e ->
                when (snap.fit[e]) { Fit.GOOD, Fit.OK -> Design.TEXT; Fit.POOR -> Design.DIM; Fit.OFF -> Design.FAINT }
            }
        }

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

        /** White: your signal. Amber: how far the mains swings the sensor around it; the filter takes that out. */
        private fun wavesPage(c: Canvas, now: Long) {
            val top = 122f; val bottom = 566f; val lane = (bottom - top) / 4; val right = Design.W - Design.SAFE
            traces(c, now, 4, Design.SAFE, top, right - 236f, bottom)
            for (i in 0 until 4) {
                val y = top + lane * (i + 0.5f); val hum = snap.hum[i]
                val times = hum / max(1.0, snap.spread[i])
                val bad = hum > EegChannel.HUM_POOR_UV
                pBodyR.color = if (bad || times >= 1) Design.accent(1) else Design.TEXT
                c.drawText(when {
                    snap.fit[i] == Fit.OFF -> context.getString(R.string.muse_wave_off)
                    bad -> context.getString(R.string.muse_wave_hidden)
                    times >= 1 -> context.getString(R.string.muse_wave_times, if (times < 9.5) "%.1f".format(times) else "${times.roundToInt()}")
                    else -> context.getString(R.string.muse_wave_clean)
                }, right, y - 6f, pBodyR)
                pBodyR.color = Design.DIM; c.drawText(context.getString(R.string.muse_wave_hum, hum.roundToInt()), right, y + 30f, pBodyR)
            }
            // the key: the two colours in words
            val a = context.getString(R.string.muse_wave_you); val b = context.getString(R.string.muse_wave_mains)
            var x = Design.W / 2 - (pBody.measureText(a) + pBody.measureText(b) + 164f) / 2
            line.color = wave; line.strokeWidth = Design.STROKE; c.drawLine(x, 594f, x + 40f, 594f, line)
            pBody.color = Design.TEXT; c.drawText(a, x + 52f, 604f, pBody); x += 112f + pBody.measureText(a)
            fill.color = HUM; c.drawRect(x, 582f, x + 40f, 606f, fill); c.drawText(b, x + 52f, 604f, pBody); pBody.color = Design.DIM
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
            ring(c, 400f, 330f, 122f, 24f)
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
            pulse(c, Design.SAFE, 530f, Design.W - Design.SAFE, 606f)
        }

        private fun facePage(c: Canvas, now: Long) {
            mirrorHead(c, 400f, 308f, 158f)
            // Nod, tilt, turn: a dial each (the needle is the angle), lit while its gesture builds,
            // full when it lands (nod, a held tilt, a shake).
            val x = 800f
            motionDial(c, x, 190f, R.string.muse_pose_nod, showPitch, abs(snap.pitchRate) / MusePose.SWING_DPS, now, "nod")
            motionDial(c, x, 300f, R.string.muse_pose_tilt, showRoll, abs(snap.roll) / MusePose.TILT_DEG, now, "tilt_left", "tilt_right")
            motionDial(c, x, 410f, R.string.muse_pose_turn, showYaw, abs(snap.yawRate) / MusePose.SWING_DPS, now, "shake")
            // what the face just did, in words: so it can be tried and checked
            val say = when {
                snap.clenching -> R.string.muse_face_clench
                snap.brows -> R.string.muse_face_brows
                else -> events.lastOrNull { it.second in FACE_WORDS && now - it.first < 1200 }?.let { FACE_WORDS[it.second] }
            }
            pTitle.color = Design.TEXT
            if (say != null) c.drawText(context.getString(say), x - 40f, 530f, pTitle)
            else for ((i, l) in context.getString(R.string.muse_face_hint).split('\n').withIndex()) c.drawText(l, x - 40f, 516f + 38f * i, pBody)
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
            dial(c, 400f, 350f, R.string.muse_calm, snap.calm, Design.accent(3))
            dial(c, 880f, 350f, R.string.muse_focus, snap.focus, Design.accent(1))
            val hint = if (snap.baselineLeftS > 0) context.getString(R.string.muse_learning, snap.baselineLeftS.roundToInt())
                else context.getString(R.string.muse_mind_hint)
            c.drawText(hint, Design.W / 2, 590f, pHint)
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

    companion object {
        const val EXTRA_PROFILE = "profile"
        const val EXTRA_PART = "part"
        /** In [Page.does]: the raw recording. */
        private val RECORD: LabPart? = null
        /** The middle of the row of actions. */
        private const val ROW = 652f
        /** The mains, behind the waves. */
        private val HUM = Color.rgb(0x9A, 0x62, 0x10)
        /** A sine's reach against its RMS. */
        private const val SWING = 1.41
        private val ALL = intArrayOf(0, 1, 2, 3); private val FOREHEAD = intArrayOf(1, 2); private val EARS = intArrayOf(0, 3); private val NONE = IntArray(0)
        private val FACE_WORDS = mapOf("blink" to R.string.muse_face_blink, "double_blink" to R.string.muse_face_blink, "look_left" to R.string.muse_face_left,
            "look_right" to R.string.muse_face_right, "nod" to R.string.muse_face_nod, "shake" to R.string.muse_face_shake)
        /** The head of the fit view, px a head unit. */
        private const val FIT_PX = 172f
        /** The oxygen trend counts as rising or falling past this (its noise on a still band is about 0.05). */
        private const val OXYGEN_STEP = 0.06
        private const val FIT_MS = MuseLabStage.FIT_MS
        private const val LEVEL_MS = 2000L
        private val FIT_HINTS = intArrayOf(R.string.muse_fit_tp9, R.string.muse_fit_af7, R.string.muse_fit_af8, R.string.muse_fit_tp10)
    }
}
