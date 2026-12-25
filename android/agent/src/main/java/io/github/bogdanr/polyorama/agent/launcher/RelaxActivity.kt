package io.github.bogdanr.polyorama.agent.launcher

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.KeyBus
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.muse.MuseHub
import io.github.bogdanr.polyorama.agent.muse.RelaxSound
import io.github.bogdanr.polyorama.core.muse.FerroRing
import io.github.bogdanr.polyorama.core.muse.Fit
import io.github.bogdanr.polyorama.core.muse.Muse
import io.github.bogdanr.polyorama.core.muse.MuseProfile
import io.github.bogdanr.polyorama.core.muse.MuseProfiles
import io.github.bogdanr.polyorama.core.muse.MuseRelax
import io.github.bogdanr.polyorama.core.muse.MuseSession
import io.github.bogdanr.polyorama.core.muse.MuseSnap
import io.github.bogdanr.polyorama.core.muse.RelaxCoach
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.min
import kotlin.math.roundToInt

private fun paint(size: Float, color: Int, face: String, align: Paint.Align = Paint.Align.LEFT) =
    Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; this.color = color; typeface = Typeface.create(face, Typeface.NORMAL); textAlign = align }

/**
 * Unwind (Muse plan v3): a relaxation session with the Muse S around a ferrofluid logogram.
 *
 * Pick who is unwinding ([MuseWho]: D-pad, phone, or tilt the head and clench the jaw), let the band
 * settle, then a short "try it": clench (the liquid ring bursts into spikes) and let go (they melt), so
 * the link is plain. Then breathe with the ring ([FerroRing]): it swells in and thins out, spikes show
 * tension, a bulge runs round with each heartbeat, its gap closes when heart and breath move together,
 * and closed eyes bring droplets that merge in and write marks: the session's own logogram. Under it,
 * one sentence and three bars say where things are in words ([RelaxCoach]). The session ends by
 * itself ([MuseRelax]) and shows the finished logogram with four numbers; it is saved per profile.
 *
 * The fluid is drawn on the GPU ([FerroRenderer]); words, bars and the pick/fit screens on a Canvas
 * above it. Each frame is guarded: a bad one is recorded and skipped, repeated failures leave.
 */
class RelaxActivity : Activity() {
    private lateinit var view: RelaxView
    private lateinit var gl: GLSurfaceView
    private val ferro = FerroFrame()
    private val events = ConcurrentLinkedQueue<String>()
    private val listener = MuseHub.Listener { e -> if (e !is Muse.Event.Control) events.add(e.name) }
    private var hub: MuseHub? = null
    private val sound = RelaxSound()

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        gl = GLSurfaceView(this)
        gl.setEGLContextClientVersion(3)
        gl.preserveEGLContextOnPause = true
        gl.setRenderer(FerroRenderer(ferro) {
            AgentLog.add("relax: the ferrofluid keeps failing, back to the menu")
            runOnUiThread { finish() }
        })
        view = RelaxView(this, intent.getStringExtra(EXTRA_PROFILE))
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Design.BLACK)
            addView(gl)
            addView(view)
        })
    }

    override fun onResume() {
        super.onResume()
        KeyBus.attach(this)
        AgentService.instance?.cluster?.keysHere() // or the menu below opens this again at each OK another wall hears
        gl.onResume()
        attach()
        sound.start()
        view.postInvalidateOnAnimation()
    }

    fun attach(): MuseHub? {
        hub?.let { return it }
        val h = AgentService.instance?.muse ?: return null
        h.listen(listener)
        hub = h
        return h
    }

    override fun onPause() {
        view.leaving()
        hub?.unlisten(listener)
        hub = null
        sound.stop()
        gl.onPause()
        KeyBus.detach(this)
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (!isFinishing) finish()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (view.key(keyCode)) return true
        return super.onKeyDown(keyCode, event)
    }

    private enum class Stage { PICK, FIT, TRY, SESSION, SUMMARY }
    private enum class Try { CLENCH, RELEASE }

    private inner class RelaxView(ctx: Context, startProfile: String?) : View(ctx) {
        private val snap = MuseSnap()
        private var stage = Stage.PICK
        private var stageAt = SystemClock.elapsedRealtime()
        private var lastDraw = 0L
        private var failures = 0

        private val whoPick = MuseWho(ctx, APP, R.string.relax_pick_title, withLength = false) { _, ss ->
            if (ss.isEmpty()) ctx.getString(R.string.relax_never)
            else ctx.resources.getQuantityString(R.plurals.relax_sessions, ss.size, ss.size, day(ss.maxOf { it.startMs }))
        }
        private var who: MuseProfile = MuseWho.GUEST

        // Fit: ms of contact for TP9 and TP10.
        private val earMs = FloatArray(2)
        private val beatsAt = ArrayDeque<Long>()

        // Try it: clench, then let go; muscle on the absolute scale meanwhile.
        private var tryStep = Try.CLENCH
        private var tryAt = 0L
        private var tryHeld = 0f
        private var tryRelax = MuseRelax()
        private var tryTension = 0.0

        // Session
        private var ring = FerroRing()
        private var relax = MuseRelax()
        private val coach = RelaxCoach()
        private var startWall = 0L
        private var inhaling = false
        private var nextSound = 0L
        private var dark = 0f
        private var saved: MuseSession? = null
        private val cues = ArrayList<MuseRelax.Cue>()
        private var sayAt = 0L
        private var lastSay: String? = null
        private var recordedByUs = false

        private val pSay = paint(SAY_SIZE, Design.TEXT, "sans-serif-light", Paint.Align.CENTER)
        private val pSmall = paint(Design.BODY, Design.DIM, "sans-serif-light")
        private val pSmallR = paint(Design.BODY, Design.DIM, "sans-serif-light", Paint.Align.RIGHT)
        private val pSmallC = paint(Design.BODY, Design.DIM, "sans-serif-light", Paint.Align.CENTER)
        private val pCorner = paint(Design.LABEL, Design.DIM, "sans-serif-light")
        private val pHint = paint(Design.BODY, Design.TEXT, "sans-serif-light", Paint.Align.CENTER)
        // the settings strip, sized as the scenes' strip (SceneStripView)
        private val pBand = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(215, 0, 0, 0) }
        private val pStripTitle = paint(30f, Design.TEXT, "sans-serif-medium")
        private val pStripHint = paint(24f, Design.DIM, "sans-serif", Paint.Align.RIGHT)
        private val pStripLabel = paint(24f, Design.DIM, "sans-serif", Paint.Align.CENTER)
        private val pStripValue = paint(36f, Design.TEXT, "sans-serif-light", Paint.Align.CENTER)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = Design.STROKE
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val r = RectF()

        init {
            setBackgroundColor(Color.TRANSPARENT)
            whoPick.load()
            startProfile?.let { whoPick.select(it) }?.let { who = it; go(Stage.FIT) }
        }

        private fun day(ms: Long): String = whoPick.day(ms)

        private fun go(s: Stage) {
            stage = s; stageAt = SystemClock.elapsedRealtime()
            if (s == Stage.PICK || s == Stage.FIT) ferro.hide()
        }

        private val colour get() = if (who.id == MuseProfiles.GUEST) Design.accent(0) else Design.accent(who.accent)

        fun key(k: Int): Boolean {
            val ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER
            when (stage) {
                Stage.PICK -> if (!whoPick.key(k)) return false
                Stage.FIT -> if (k == KeyEvent.KEYCODE_BACK) { go(Stage.PICK); whoPick.load() } else return false
                // as on every other screen: OK opens the settings, OK (or Back) closes them
                Stage.TRY, Stage.SESSION -> when {
                    settingsOpen -> settingsKey(k, ok)
                    ok -> { settingsOpen = true; settingsAt = SystemClock.elapsedRealtime() }
                    k == KeyEvent.KEYCODE_BACK -> if (stage == Stage.TRY) { go(Stage.PICK); whoPick.load() } else { relax.stop(); finishSession() }
                    else -> return false
                }
                Stage.SUMMARY -> if (ok) go(Stage.FIT) else return false
            }
            invalidate()
            return true
        }

        // ---- Settings strip (OK) ---------------------------------------------------------------

        private var settingsOpen = false
        private var settingsSel = 0
        private var settingsAt = 0L

        private fun settingsKey(k: Int, ok: Boolean) {
            settingsAt = SystemClock.elapsedRealtime()
            when {
                ok || k == KeyEvent.KEYCODE_BACK -> settingsOpen = false
                k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT -> settingsSel = 1 - settingsSel
                k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN -> {
                    val d = if (k == KeyEvent.KEYCODE_DPAD_UP) -1 else 1
                    if (settingsSel == 0) {
                        val ls = FerroRing.Look.entries
                        val look = ls[Math.floorMod(ls.indexOf(who.look) + d, ls.size)]
                        who = who.copy(look = look)
                        // the same session, the same marks, in the other material
                        ring = FerroRing((System.nanoTime() and 0xFFFF).toInt(), look).also { it.restore(ring.marksList()) }
                    } else {
                        val ls = MuseRelax.Length.entries
                        val len = ls[Math.floorMod(ls.indexOf(relax.length) + d, ls.size)]
                        relax.length = len; who = who.copy(length = len)
                    }
                    if (who.id != MuseProfiles.GUEST) try {
                        AgentService.instance?.muse?.profiles?.change { MuseProfiles.update(it, who.id) { _ -> who } }
                    } catch (_: MuseProfiles.Refused) {}
                }
            }
        }

        private val clearFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR); style = Paint.Style.FILL }
        private val clearLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR); style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val ringPath = Path().apply { fillType = Path.FillType.EVEN_ODD }
        private val dropBuf = FloatArray(3 * FerroRing.MAX_DROPS)
        private val tendBuf = FloatArray(6 * FerroRing.MAX_TENDRILS)

        /** Cuts the ring's shape (as the GPU draws it now) out of the words above it. */
        private fun clearRing(c: Canvas) {
            val cx = ferro.cx; val cy = ferro.cy
            ringPath.rewind()
            for (edge in listOf(ring.outer, ring.inner)) {
                for (i in 0 until FerroRing.N step 2) {
                    val a = 2 * Math.PI * i / FerroRing.N
                    val x = cx + (edge[i] * sin(a)).toFloat(); val y = cy - (edge[i] * cos(a)).toFloat()
                    if (i == 0) ringPath.moveTo(x, y) else ringPath.lineTo(x, y)
                }
                ringPath.close()
            }
            c.drawPath(ringPath, clearFill)
            for (k in 0 until ring.dropXYR(dropBuf)) c.drawCircle(cx + dropBuf[3 * k], cy + dropBuf[3 * k + 1], dropBuf[3 * k + 2] + 1f, clearFill)
            for (k in 0 until ring.tendrilData(tendBuf)) {
                clearLine.strokeWidth = 2 * tendBuf[6 * k + 4] + 2f
                c.drawLine(cx + tendBuf[6 * k], cy + tendBuf[6 * k + 1], cx + tendBuf[6 * k + 2], cy + tendBuf[6 * k + 3], clearLine)
                c.drawCircle(cx + tendBuf[6 * k + 2], cy + tendBuf[6 * k + 3], tendBuf[6 * k + 5] + 1f, clearFill)
            }
        }

        private fun lengthText(l: MuseRelax.Length) =
            if (l == MuseRelax.Length.ADAPTIVE) context.getString(R.string.relax_len_adaptive) else context.getString(R.string.relax_length_fixed, l.minutes)

        /** The strip, as the scenes draw theirs: a dark band at the bottom, two settings. */
        private fun settingsStrip(c: Canvas, now: Long) {
            if (now - settingsAt > SETTINGS_MS) settingsOpen = false
            if (!settingsOpen) return
            r.set(Design.SAFE - 16f, 548f, Design.W - Design.SAFE + 16f, Design.H - 24f)
            c.drawRoundRect(r, 22f, 22f, pBand)
            pStripTitle.color = colour
            c.drawText(context.getString(R.string.item_relax), Design.SAFE + 8f, 592f, pStripTitle)
            c.drawText(context.getString(R.string.scene_strip_hint), Design.W - Design.SAFE - 8f, 592f, pStripHint)
            val cols = listOf(
                context.getString(R.string.relax_set_look) to context.getString(when (who.look) {
                    FerroRing.Look.INK -> R.string.relax_look_ink
                    FerroRing.Look.CHROME -> R.string.relax_look_chrome
                    FerroRing.Look.FERRO -> R.string.relax_look_ferro
                }),
                context.getString(R.string.relax_set_length) to lengthText(relax.length),
            )
            val colW = (Design.W - 2 * Design.SAFE) / cols.size
            for ((i, col) in cols.withIndex()) {
                val x = Design.SAFE + colW * (i + 0.5f)
                val sel = i == settingsSel
                pStripLabel.color = if (sel) Design.TEXT else Design.DIM
                c.drawText(col.first, x, 630f, pStripLabel)
                pStripValue.color = if (sel) colour else Design.TEXT
                c.drawText(col.second, x, 672f, pStripValue)
                if (sel) { fill.color = colour; c.drawRoundRect(x - 54f, 682f, x + 54f, 687f, 3f, 3f, fill) }
            }
        }

        fun leaving() {
            if (stage == Stage.SESSION) { relax.stop(); save() }
            if (recordedByUs) { hub?.stopRecording(); recordedByUs = false }
        }

        override fun onDraw(c: Canvas) {
            try {
                frame(c)
                failures = 0
            } catch (e: Exception) {
                CrashLog.caught("relax screen", e)
                if (++failures >= 5) { (context as? Activity)?.finish(); return }
            }
            postInvalidateOnAnimation()
        }

        private fun frame(c: Canvas) {
            val now = SystemClock.elapsedRealtime()
            val dt = if (lastDraw == 0L) 16f else min(100f, (now - lastDraw).toFloat())
            lastDraw = now
            c.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
            c.scale(width / Design.W, height / Design.H)
            val h = attach()
            h?.snapshot(snap)
            val evs = ArrayList<String>()
            while (true) evs += events.poll() ?: break
            val a = ease((now - stageAt) / Design.PAGE_MS.toFloat())
            c.saveLayerAlpha(0f, 0f, Design.W, Design.H, (255 * a).toInt())
            when (stage) {
                Stage.PICK -> { whoPick.draw(c, snap, dt, bandProblem(h)); whoPick.take()?.let { who = it; go(Stage.FIT) } }
                Stage.FIT -> fitView(c, h, now, dt, evs)
                Stage.TRY -> tryView(c, now, dt, evs)
                Stage.SESSION -> sessionView(c, now, evs)
                Stage.SUMMARY -> summaryView(c)
            }
            // the ring in front of every word: its shape is cut out of this layer, over the GPU's ring;
            // only the settings strip stays on top
            if (stage == Stage.TRY || stage == Stage.SESSION || stage == Stage.SUMMARY) {
                clearRing(c)
                settingsStrip(c, now)
            }
            c.restore()
        }

        private fun ease(t: Float): Float { val u = t.coerceIn(0f, 1f); return 1 - (1 - u) * (1 - u) * (1 - u) }

        private fun hint(c: Canvas, s: String) = c.drawText(s, Design.W / 2, Design.H - Design.SAFE + 8, pHint)

        private fun bandProblem(h: MuseHub?): String? = when {
            h == null || h.state == MuseHub.State.CONNECTING -> context.getString(R.string.muse_connecting)
            h.state == MuseHub.State.NO_HEADBAND -> context.getString(R.string.muse_no_headband)
            h.state == MuseHub.State.UNSUPPORTED -> context.getString(R.string.muse_unsupported)
            !snap.eegLive -> context.getString(R.string.muse_waiting)
            snap.upsideDown -> context.getString(R.string.muse_upside_down)
            else -> null
        }

        private fun corner(c: Canvas) {
            if (who.id == MuseProfiles.GUEST) return
            pCorner.color = colour
            c.drawText(who.name, Design.SAFE, Design.SAFE + 36f, pCorner)
        }

        // ---- Fit ------------------------------------------------------------------------------

        private fun fitView(c: Canvas, h: MuseHub?, now: Long, dt: Float, evs: List<String>) {
            val live = snap.eegLive
            for ((k, ch) in intArrayOf(0, 3).withIndex()) earMs[k] = if (live && snap.fit[ch] >= Fit.OK) min(EAR_MS, earMs[k] + dt) else maxOf(0f, earMs[k] - 2 * dt)
            val ears = earMs.all { it >= EAR_MS } && !snap.upsideDown
            val heart = snap.heartLocked
            if (ears && (heart || now - stageAt > HEART_WAIT_MS)) { startTry(now); return }
            corner(c)
            val cx = Design.W / 2; val cy = RING_Y; val rr = FerroRing.R0.toFloat()
            line.strokeWidth = Design.STROKE
            line.color = Design.FAINT
            c.drawCircle(cx, cy, rr, line)
            // the ear electrodes on the ring's sides (TP9 the wearer's left = the wall's left)
            for (k in 0..1) {
                val x = cx + (if (k == 0) -rr else rr); val prog = earMs[k] / EAR_MS
                fill.color = Color.BLACK; c.drawCircle(x, cy, 26f, fill)
                line.color = Design.FAINT; c.drawCircle(x, cy, 26f, line)
                line.color = if (prog >= 1f) Design.accent(3) else Design.TEXT
                r.set(x - 26, cy - 26, x + 26, cy + 26); c.drawArc(r, -90f, 360f * prog, false, line)
            }
            // the heart at the bottom: a dot that beats once it is found
            if (evs.contains("beat")) beatsAt.addLast(now)
            while (beatsAt.isNotEmpty() && now - beatsAt.first() > RIPPLE_MS) beatsAt.removeFirst()
            val hx = cx; val hy = cy + rr
            fill.color = Color.BLACK; c.drawCircle(hx, hy, 26f, fill)
            line.color = if (heart) Design.accent(4) else Design.FAINT; c.drawCircle(hx, hy, 26f, line)
            for (t in beatsAt) {
                val u = (now - t) / RIPPLE_MS.toFloat()
                line.color = Design.accent(4); line.alpha = (255 * (1 - u)).toInt(); line.strokeWidth = 3f
                c.drawCircle(hx, hy, 26f + 30f * ease(u), line); line.alpha = 255; line.strokeWidth = Design.STROKE
            }
            pSmallC.color = Design.DIM
            c.drawText(context.getString(R.string.relax_settle), cx, cy + 12f, pSmallC)
            hint(c, bandProblem(h) ?: context.getString(if (!ears && snap.humming) R.string.muse_humming else if (!ears) R.string.relax_fit_ears else R.string.relax_fit_heart))
        }

        // ---- Try it: clench, let go -----------------------------------------------------------

        private fun startTry(now: Long) {
            ring = FerroRing((now and 0xFFFF).toInt(), who.look)
            tryRelax = MuseRelax()
            tryStep = Try.CLENCH; tryAt = now; tryHeld = 0f
            go(Stage.TRY)
        }

        private fun tryView(c: Canvas, now: Long, dt: Float, evs: List<String>) {
            val t = now / 1000.0
            // muscle against the quietest so far (a throwaway session: its levels are not kept)
            tryRelax.tick(t, snap)
            tryTension = tryRelax.tensionShow
            if (evs.contains("beat")) ring.beat(t)
            ring.update(t, 0.5, tryTension, 1.0, false, 0.0, 0.0)
            ferro.put(ring, colour)
            when (tryStep) {
                Try.CLENCH -> {
                    tryHeld = if (tryTension > 0.7 || snap.clenching) tryHeld + dt else 0f
                    if (tryHeld > 400 || now - tryAt > TRY_MS) { tryStep = Try.RELEASE; tryAt = now; tryHeld = 0f }
                }
                Try.RELEASE -> {
                    tryHeld = if (tryTension < 0.25 && !snap.clenching) tryHeld + dt else 0f
                    if (tryHeld > 1200 || now - tryAt > TRY_MS) { startSession(); return }
                }
            }
            pSay.color = Design.TEXT; pSay.alpha = 255
            c.drawText(context.getString(if (tryStep == Try.CLENCH) R.string.relax_try_clench else R.string.relax_try_release), Design.W / 2, SAY_Y, pSay)
            if (!settingsOpen) bar(c, 1, context.getString(R.string.relax_bar_muscles), R.string.relax_tight, R.string.relax_loose, (1 - tryTension).coerceIn(0.0, 1.0), 1f)
        }

        // ---- Session --------------------------------------------------------------------------

        private fun startSession() {
            relax = MuseRelax(if (who.id == MuseProfiles.GUEST) MuseRelax.Length.ADAPTIVE else who.length)
            startWall = System.currentTimeMillis()
            saved = null; inhaling = false; dark = 0f
            go(Stage.SESSION)
            sayAt = SystemClock.elapsedRealtime(); lastSay = null
            // the raw session is kept on this projector (the newest 20) to tune Unwind from real data
            hub?.let { h -> if (!h.recording && h.state == MuseHub.State.STREAMING) { h.record(RECORD_S); recordedByUs = true } }
            publish("start")
            AgentLog.add("relax: session for ${if (who.id == MuseProfiles.GUEST) "guest" else who.id} (${relax.length.id})")
        }

        private fun sessionView(c: Canvas, now: Long, evs: List<String>) {
            val t = now / 1000.0
            for (e in evs) when (e) {
                "blink", "double_blink" -> relax.blink(t)
                "beat" -> { ring.beat(t); sound.beat() }
            }
            cues.clear()
            relax.tick(t, snap, cues)
            for (q in cues) when (q) {
                MuseRelax.Cue.BELL -> sound.bell()
                MuseRelax.Cue.EYES_CLOSED -> publish("eyes_closed")
                MuseRelax.Cue.EYES_OPENED -> publish("eyes_open")
                MuseRelax.Cue.RELAXED -> publish("relaxed")
                MuseRelax.Cue.CLOSE_EYES, MuseRelax.Cue.DONE -> {}
            }
            if (relax.phase == MuseRelax.Phase.DONE) { finishSession(); return }
            coach.update(t, relax)
            val ending = relax.phase == MuseRelax.Phase.ENDING
            val breath = relax.breathAt(t)
            val inNow = relax.inhaling(t) && !ending
            if (inNow && !inhaling) sound.inhale(relax.deep, relax.sync) else if (!inNow && inhaling) sound.exhale()
            inhaling = inNow
            val tension = if (ending) 0.0 else relax.tensionShow
            ring.update(t, if (ending) 0.5 else breath, tension, relax.sync, relax.eyesClosed, relax.deep, relax.relaxedS)
            dark += ((if (relax.eyesClosed) 1f else 0f) - dark) * (1 - exp(-16.0 / 600)).toFloat()
            ferro.put(ring, colour)   // the ring never fades: only the words do
            if (now >= nextSound) { nextSound = now + 100; sound.update(tension, breath, if (relax.eyesClosed) relax.deep else 0.0, now) }

            // words: few and small, dim once the eyes close (the sound leads); the ring never fades
            val lit = 1f - 0.75f * dark
            c.saveLayerAlpha(0f, 0f, Design.W, Design.H, (255 * lit).toInt())
            // top right, one quiet line: the time, and how much of the relaxed goal is done
            val s = relax.elapsed.toInt()
            var top = "%d:%02d".format(s / 60, s % 60)
            if (relax.length == MuseRelax.Length.ADAPTIVE && relax.elapsed >= MuseRelax.BASELINE_S) {
                val rs = relax.relaxedS.toInt().coerceAtMost(MuseRelax.RELAXED_GOAL_S.toInt())
                top = context.getString(R.string.relax_progress, "%d:%02d".format(rs / 60, rs % 60), "%d:%02d".format(MuseRelax.RELAXED_GOAL_S.toInt() / 60, 0)) + "  ·  " + top
            }
            pSmallR.color = Design.DIM
            c.drawText(top, Design.W - Design.SAFE, Design.SAFE + 28f, pSmallR)
            // top centre: the sentence, shown for a while when it changes, then gone
            val say = when {
                !snap.eegLive -> context.getString(R.string.muse_waiting)
                now - stageAt < START_HINT_MS -> context.getString(R.string.relax_hint_settings)
                else -> sayText(coach.say)
            }
            if (say != lastSay) { lastSay = say; sayAt = now }
            val age = now - sayAt
            val sa = when { age < 400 -> age / 400f; age < SAY_MS -> 1f; age < SAY_MS + 1000 -> 1f - (age - SAY_MS) / 1000f; else -> 0f }
            if (sa > 0f) { pSay.color = Design.TEXT; pSay.alpha = (255 * sa).toInt(); c.drawText(say, Design.W / 2, SAY_Y, pSay); pSay.alpha = 255 }
            // bottom: three small gauges in one line
            if (!settingsOpen) {
                bar(c, 0, context.getString(R.string.relax_bar_muscles), R.string.relax_tight, R.string.relax_loose, coach.muscles, 1f)
                bar(c, 1, context.getString(R.string.relax_bar_heart), R.string.relax_apart, R.string.relax_together, coach.heartBreath, if (relax.elapsed < 30) 0.4f else 1f)
                bar(c, 2, context.getString(R.string.relax_bar_mind), R.string.relax_busy, R.string.relax_quiet, coach.mind, if (relax.elapsed < MuseRelax.BASELINE_S) 0.4f else 1f)
            }
            c.restore()
        }

        private fun sayText(s: RelaxCoach.Say) = context.getString(when (s) {
            RelaxCoach.Say.LEARNING -> R.string.relax_say_learning
            RelaxCoach.Say.BREATHE -> R.string.relax_say_breathe
            RelaxCoach.Say.JAW -> R.string.relax_say_jaw
            RelaxCoach.Say.TOGETHER -> R.string.relax_say_together
            RelaxCoach.Say.CLOSE_EYES -> R.string.relax_close_eyes
            RelaxCoach.Say.EYES_CLOSED -> R.string.relax_say_eyes_closed
            RelaxCoach.Say.ENDING -> R.string.relax_say_ending
        })

        /**
         * Gauge [i] of three along the bottom line: its [label], a short track with a dot at [v] (0 =
         * [left] … 1 = [right]) and the word for where it is now. [alpha] < 1 while still learning.
         */
        private fun bar(c: Canvas, i: Int, label: String, left: Int, right: Int, v: Double, alpha: Float) {
            // the three gauges share the line by their real widths, the same gap between each
            val w = gaugeW(i)
            val gap = (Design.W - 2 * Design.SAFE - (0 until 3).sumOf { gaugeW(it).toDouble() }.toFloat()) / 2
            var x0 = Design.SAFE
            for (k in 0 until i) x0 += gaugeW(k) + gap
            if (w <= 0f) return
            val a = (255 * alpha).toInt()
            pSmall.color = Design.DIM; pSmall.alpha = a
            c.drawText(label, x0, BAR_Y + 10, pSmall)
            val t0 = x0 + pSmall.measureText(label) + 18; val t1 = t0 + TRACK_W
            line.strokeWidth = 3f; line.color = Design.FAINT; line.alpha = a
            c.drawLine(t0, BAR_Y, t1, BAR_Y, line)
            val x = t0 + (t1 - t0) * v.toFloat().coerceIn(0f, 1f)
            line.color = colour; line.alpha = a
            c.drawLine(t0, BAR_Y, x, BAR_Y, line)
            fill.color = Design.TEXT; fill.alpha = a
            c.drawCircle(x, BAR_Y, 6f, fill)
            fill.alpha = 255
            pSmall.color = Design.TEXT; pSmall.alpha = a
            c.drawText(context.getString(if (v < 0.5) left else right), t1 + 16, BAR_Y + 10, pSmall)
            pSmall.alpha = 255; line.alpha = 255; line.strokeWidth = Design.STROKE
        }

        private val gaugeWords = listOf(
            listOf(R.string.relax_bar_muscles, R.string.relax_tight, R.string.relax_loose),
            listOf(R.string.relax_bar_heart, R.string.relax_apart, R.string.relax_together),
            listOf(R.string.relax_bar_mind, R.string.relax_busy, R.string.relax_quiet),
        )

        /** Gauge [i]'s width: its label, the track and its longer word. */
        private fun gaugeW(i: Int): Float {
            val g = gaugeWords[i]
            return pSmall.measureText(context.getString(g[0])) + 18 + TRACK_W + 16 +
                maxOf(pSmall.measureText(context.getString(g[1])), pSmall.measureText(context.getString(g[2])))
        }

        private fun finishSession() {
            sound.exhale()
            if (recordedByUs) { hub?.stopRecording(); recordedByUs = false }
            settingsOpen = false
            save()
            ring.settle()
            ferro.put(ring, colour)
            go(Stage.SUMMARY)
        }

        private fun save() {
            if (saved != null) return
            val s = relax.summary()
            val ses = MuseSession(who.id, APP, startWall, s.durS, s.end.id, s.hrStart, s.hrEnd, s.tensionDrop, s.syncMin, s.deepMin, s.relaxedMin,
                marks = ring.marksList())
            saved = ses
            publish("end", "end" to s.end.id, "minutes" to (s.durS / 60).roundToInt())
            if (s.end == MuseRelax.End.STOPPED && s.durS < MIN_SAVE_S) return
            AgentService.instance?.muse?.profiles?.append(ses)
        }

        // ---- Summary: the finished logogram and four numbers ---------------------------------

        private fun summaryView(c: Canvas) {
            val s = saved ?: return
            corner(c)
            val d = s.durS.toInt()
            pSmallR.color = Design.DIM
            c.drawText(context.getString(R.string.relax_done, "%d:%02d".format(d / 60, d % 60)), Design.W - Design.SAFE, Design.SAFE + 28f, pSmallR)
            fun num(v: Double) = if (v.isNaN()) "–" else "%.1f".format(L10n.locale(context), v)
            // one line under the logogram: heart, tension, sync, deep
            val parts = listOf(
                (if (s.hrStart.isNaN() || s.hrEnd.isNaN()) "–" else "${s.hrStart.roundToInt()} → ${s.hrEnd.roundToInt()}") + " " + context.getString(R.string.relax_heart),
                (if (s.tensionDrop.isNaN()) "–" else "${(-100 * s.tensionDrop).roundToInt().let { if (it > 0) "+$it" else "$it" }} %") + " " + context.getString(R.string.relax_tension),
                num(s.syncMin) + " " + context.getString(R.string.relax_sync),
                num(s.deepMin) + " " + context.getString(R.string.relax_deep),
            )
            pSmallC.color = Design.TEXT
            c.drawText(parts.joinToString("   ·   "), Design.W / 2, BAR_Y + 10, pSmallC)
            pSmallC.color = Design.DIM
            c.drawText(context.getString(if (who.id == MuseProfiles.GUEST) R.string.relax_again_guest else R.string.relax_again), Design.W / 2, SAY_Y, pSmallC)
        }

        private fun publish(what: String, vararg extra: Pair<String, Any?>) =
            Events.publish("muse", Json.write(Json.obj(listOf("what" to "relax", "phase" to what) + extra.toList())))
    }

    companion object {
        const val EXTRA_PROFILE = "profile"
        const val APP = "unwind"
        private const val EAR_MS = 1500f
        private const val HEART_WAIT_MS = 30_000L
        private const val RIPPLE_MS = 700L
        private const val TRY_MS = 8000L
        private const val MIN_SAVE_S = 120.0
        private const val RING_Y = 340f
        private const val SAY_Y = 78f
        private const val SAY_SIZE = 28f
        private const val SAY_MS = 9000L
        private const val START_HINT_MS = 6000L
        private const val TRACK_W = 110f
        private const val SETTINGS_MS = 10_000L
        private const val RECORD_S = 900
        private const val BAR_Y = 680f
    }
}
