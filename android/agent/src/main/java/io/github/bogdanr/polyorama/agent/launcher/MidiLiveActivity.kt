package io.github.bogdanr.polyorama.agent.launcher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.KeyBus
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.midi.MidiHub
import io.github.bogdanr.polyorama.agent.midi.SmcPadLights
import io.github.bogdanr.polyorama.core.midi.ControllerProfile
import io.github.bogdanr.polyorama.core.midi.ControllerProfile.Kind
import io.github.bogdanr.polyorama.core.midi.LiveModel
import io.github.bogdanr.polyorama.core.midi.MidiFrames
import io.github.bogdanr.polyorama.core.midi.MidiMsg
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.synth.Synth
import java.lang.ref.WeakReference
import kotlin.math.max
import kotlin.math.min

private fun paint(size: Float, color: Int, face: String, align: Paint.Align = Paint.Align.LEFT) =
    Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; this.color = color; typeface = Typeface.create(face, Typeface.NORMAL); textAlign = align }

/**
 * Pad Live (SMC-PAD plan PD1): a MIDI controller on the wall, live — the sibling of [ControllerActivity]. The device is
 * drawn from its profile's layout: pads fill with the velocity they were hit with and fade out, knobs show their arc
 * and number, buttons light while held, PAD BANK shows the bank the pads play in. Beside it: the checklist ("14 of 29
 * tested", a dot per element that lights the first time it is tried), the pad lights' status, and the last six messages
 * decoded and in hex, the ones no element explains in ALERT with their count.
 *
 * While it is open the device's MIDI comes only here ([MidiHub.live], the hub's first place) and its notes play the
 * synth's test drums, so the pad is heard too. A device with no written profile is drawn from what it sends (a row of
 * keys, a row of knobs, growing as it plays). Leave by holding Back (1 s) or the pad's Stop (2 s), with a ring filling.
 *
 * Opened by [open]: the Bluetooth test of a MIDI device (wall, web, phone), the quick menu's Controller when no game
 * controller is on, and `POST /api/midi/live`.
 */
class MidiLiveActivity : Activity() {
    private lateinit var view: LiveView
    private lateinit var prefs: LauncherPrefs
    private val hub: MidiHub? get() = AgentService.instance?.midi

    /** The device shown; null = the first one that sends anything. */
    @Volatile private var addr: String? = null
    @Volatile private var model: LiveModel? = null
    @Volatile private var openedAt = 0L
    @Volatile private var synthHeld = false
    private val note = ByteArray(3)

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs = AgentService.instance?.cluster?.prefs ?: LauncherPrefs(this)
        view = LiveView(this)
        setContentView(view)
        show(intent.getStringExtra(EXTRA_ADDR))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val a = intent.getStringExtra(EXTRA_ADDR)
        if (a != null && a != addr) show(a)
    }

    /** Shows device [a] (null: the first that sends), its checklist from zero. */
    private fun show(a: String?) {
        val d = a?.let { hub?.device(it) } ?: if (a == null) hub?.pickLive() else null
        addr = d?.addr ?: a
        model = d?.let { LiveModel(it.profile) }
        openedAt = 0L   // the chase starts with the first frame drawn
        hub?.let { h -> h.liveAddr = addr; h.liveModel = model }
        view.reset()
    }

    override fun onResume() {
        super.onResume()
        KeyBus.attach(this)
        current = WeakReference(this)
        hub?.let { h -> h.liveAddr = addr; h.liveModel = model; h.live = take }
        // the test drums: the one AMY, held while the screen is up (opening the output can take a moment)
        resumedNow = true
        Thread({
            try { Synth.acquire(); synthHeld = true; if (isFinishing || !resumedNow) releaseSynth() } catch (e: Exception) { AgentLog.add("pad live: synth: ${e.message}") }
        }, "pad-live-synth").start()
        view.postInvalidateOnAnimation()
    }

    @Volatile private var resumedNow = false

    @Synchronized private fun releaseSynth() { if (synthHeld) { synthHeld = false; Synth.release() } }

    override fun onPause() {
        resumedNow = false
        hub?.let { h -> if (h.live === take) h.live = null; h.liveAddr = null; h.liveModel = null }
        releaseSynth()
        KeyBus.detach(this)
        if (current?.get() === this) current = null
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (!isFinishing) finish()
    }

    /**
     * The hub's first place, on the MIDI thread: the shown device's messages come here alone. Nothing here waits:
     * the model takes the message, a note goes to the synth, the view is asked to draw.
     */
    private val take: (MidiHub.Device, MidiMsg, ControllerProfile.Hit?) -> Boolean = take@{ d, m, hit ->
        if (addr == null) adopt(d)
        if (d.addr != addr) return@take false
        val mo = model ?: adopt(d)
        if (mo.profile !== d.profile) mo.rebind(d.profile)
        mo.input(m, hit, SystemClock.elapsedRealtime())
        if (m.isNote && synthHeld) {
            // pads play the test drums on channel 10, whatever channel they send on; a keyboard plays as it is
            val pad = hit?.element?.kind == Kind.PAD
            note[0] = (if (pad) (if (m.noteOn) 0x99 else 0x89) else m.status).toByte(); note[1] = m.d1.toByte(); note[2] = m.d2.toByte()
            Synth.midiIn(note, 0, 3)
        }
        view.wake()
        true
    }

    /** Waiting for any device, the first that sends is the one shown; or the model the screen had none for. */
    @Synchronized private fun adopt(d: MidiHub.Device): LiveModel {
        if (addr == null) { addr = d.addr; model = null }
        model?.let { return it }
        return LiveModel(d.profile).also { mo -> model = mo; hub?.let { it.liveAddr = d.addr; it.liveModel = mo } }
    }

    // ---- the remote: Back held leaves, the rest does nothing here --------------------------------------------------

    private var backAt = 0L
    private var backTipUntil = 0L

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (KeyLog.map(e.keyCode) == Key.BACK) {
            val now = SystemClock.elapsedRealtime()
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) backAt = now
            if (e.action == KeyEvent.ACTION_UP) {
                if (backAt != 0L && now - backAt < BACK_HOLD_MS) backTipUntil = now + 3000
                backAt = 0L
            }
            view.postInvalidateOnAnimation()
            return true
        }
        return super.dispatchKeyEvent(e)
    }

    private inner class LiveView(ctx: Context) : View(ctx) {
        private val snap = LiveModel.Snap()
        private var failures = 0

        private val accent get() = Design.wall(prefs.wall)
        private val good = Design.accent(3)

        private val pTitle = paint(Design.LABEL, Design.TEXT, "sans-serif-light")
        private val pBody = paint(Design.BODY, Design.TEXT, "sans-serif-light")
        private val pBodyR = paint(Design.BODY, Design.DIM, "sans-serif-light", Paint.Align.RIGHT)
        private val pBodyC = paint(Design.BODY, Design.TEXT, "sans-serif-light", Paint.Align.CENTER)
        private val pNum = paint(Design.BODY, Design.TEXT, "sans-serif-light", Paint.Align.CENTER)
        /** The words printed on the case under a knob: condensed, so neighbours' captions (TEMPO, LATCH) keep apart at 28 px. */
        private val pCap = paint(Design.BODY, Design.DIM, "sans-serif-condensed-light", Paint.Align.CENTER)
        /** A line too long for its column in the light face. */
        private val pCond = paint(Design.BODY, Design.TEXT, "sans-serif-condensed-light")
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = Design.STROKE
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val path = Path()
        private val seg = Path()
        private val measure = android.graphics.PathMeasure()
        private val r = RectF()
        private val box = RectF()
        private val ib = RectF()

        /**
         * What the pad does where it is (PD2: the remote's Home, arrows, OK…; later VMS-1's or the synth's): the
         * surface's view as it would be with this screen closed, asked twice a second. Labels the pads and the log.
         */
        private var surf: io.github.bogdanr.polyorama.core.midi.SurfaceView? = null
        private var surfAt = 0L
        private var surfFor: MidiHub.Device? = null

        // texts made once per change, not per frame
        private val logText = HashMap<Long, Pair<String, String>>()
        private var checkKey = -1L
        private var checkText = ""

        init { isFocusable = true; isFocusableInTouchMode = true }

        fun reset() { logText.clear(); checkKey = -1L; postInvalidateOnAnimation() }

        override fun onDraw(c: Canvas) {
            var busy = true
            try {
                busy = frame(c)
                failures = 0
            } catch (e: Exception) {
                CrashLog.caught("pad live screen", e)
                if (++failures >= 5) { finish(); return }
            }
            // draw every frame while something moves, else four times a second (the subline, a device coming)
            idle = !busy
            if (busy) postInvalidateOnAnimation() else postInvalidateDelayed(250)
        }

        /** Not drawing every frame: the next message must ask for one. */
        @Volatile private var idle = true

        /** From the MIDI thread: a frame soon, unless frames are already coming (no post, no lock, per message). */
        fun wake() { if (idle) { idle = false; postInvalidateOnAnimation() } }

        /** True while something animates. */
        private fun frame(c: Canvas): Boolean {
            val now = SystemClock.elapsedRealtime()
            if (openedAt == 0L) openedAt = now
            c.drawColor(Color.BLACK)
            c.scale(width / Design.W, height / Design.H)
            val d = addr?.let { hub?.device(it) }
            if (d == null) surf = null
            else if (now - surfAt > 500 || surfFor !== d) { surfAt = now; surfFor = d; surf = runCatching { hub?.preview(d) }.getOrNull() }
            val mo = model
            mo?.copyTo(snap)
            val p = if (mo != null) snap.profile else null
            var busy = now - openedAt < CHASE_START_MS + 16 * CHASE_STEP_MS + FILL_FADE_MS
            if (p != null && now - snap.lastMs < FILL_FADE_MS + 100) busy = true

            // a written landscape device (the SMC-PAD) large at the left, the text beside it; a row of keys drawn from what a
            // device sent, very wide, under the text; a tall device at the left
            val wide = p != null && p.width > p.height * 1.2
            val side = wide && p?.generic == false
            val colX = if (wide) Design.SAFE else COL_X
            header(c, d, p, colX)
            if (p == null) {
                pBodyC.color = Design.TEXT
                c.drawText(getString(R.string.midilive_none), Design.W / 2, Design.H / 2, pBodyC)
                return busy
            }
            // the device, from its profile's layout
            when {
                side -> box.set(Design.SAFE, 150f, SIDE_X - 48f, 636f)
                wide -> box.set(Design.SAFE, 360f, Design.W - Design.SAFE, 630f)
                else -> box.set(Design.SAFE, Design.SAFE, COL_X - 52f, Design.H - Design.SAFE)
            }
            val s = min(box.width() / p.width.toFloat(), box.height() / p.height.toFloat())
            val ox = box.left + (box.width() - p.width.toFloat() * s) / 2
            val oy = box.top + (box.height() - p.height.toFloat() * s) / 2
            if (p.elements.isEmpty()) {
                pBodyC.color = Design.DIM
                c.drawText(getString(R.string.midilive_empty), box.centerX(), box.centerY(), pBodyC)
            }
            p.body?.let { b ->
                // the case: a dark plate, its edge faint (black is no light: the wall stays dark round it)
                r.set(ox, oy, ox + p.width.toFloat() * s, oy + p.height.toFloat() * s)
                val rad = b.radius.toFloat() * s
                fill.color = PLATE
                c.drawRoundRect(r, rad, rad, fill)
                line.strokeWidth = 3f; line.color = Design.FAINT
                c.drawRoundRect(r, rad, rad, line)
            }
            for ((i, e) in p.elements.withIndex()) {
                r.set(ox + e.x.toFloat() * s, oy + e.y.toFloat() * s, ox + (e.x + e.w).toFloat() * s, oy + (e.y + e.h).toFloat() * s)
                when (e.kind) {
                    Kind.PAD, Kind.KEY -> pad(c, p, i, e, now)
                    Kind.KNOB -> knob(c, i, e, now, captionFits(p, e, s, ox, oy))
                    Kind.BUTTON -> button(c, i, e, now)
                }
            }
            leaveRingHeld(c, p, ox, oy, s, now)
            when {
                side -> {
                    val rows = checklist(c, p, SIDE_X, 196f, 232f, now)
                    val y = 232f + (rows - 1) * 30f
                    lights(c, p, SIDE_X, y + 76f)
                    log(c, p, SIDE_X, y + 150f, 5)
                }
                wide -> {
                    checklist(c, p, Design.SAFE, 176f, 212f, now)
                    log(c, p, 660f, 84f)
                }
                else -> {
                    checklist(c, p, COL_X, 196f, 230f, now)
                    lights(c, p, COL_X, 300f)
                    log(c, p, COL_X, 380f)
                }
            }
            val hintEnd = hint(c, p, if (wide) Design.SAFE else COL_X, now)
            // PD8: outside Pad Live, `<` and `>` together show what each pad does where it is; on the leave line's right, only
            // where it keeps clear of it (a long leave line in Romanian, "leaving…")
            if (side && p.role("prev") != null && p.role("next") != null) {
                val help = getString(R.string.pad_help_hint)
                if (Design.W - Design.SAFE - pBodyR.measureText(help) >= hintEnd + TEXT_GAP) {
                    pBodyR.color = Design.DIM
                    c.drawText(help, Design.W - Design.SAFE, Design.H - Design.SAFE, pBodyR)
                }
            }
            if (snap.leaveSince != 0L || backAt != 0L) busy = true
            return busy
        }

        // ---- header -------------------------------------------------------------------------------------------

        private fun header(c: Canvas, d: MidiHub.Device?, p: ControllerProfile?, x: Float) {
            val name = d?.name?.ifBlank { null } ?: p?.name?.takeIf { p.generic.not() } ?: getString(R.string.midilive_title)
            pTitle.color = Design.TEXT
            c.drawText(wholeWords(name, pTitle, Design.W - Design.SAFE - x), x, 84f, pTitle)
            if (d == null) return
            val link = getString(when (d.transport) { "ble" -> R.string.pad_link_bt; "usb" -> R.string.pad_link_usb; else -> R.string.midilive_link_test })
            val sub = StringBuilder(link)
            if (!d.connected) sub.append(" · ").append(getString(R.string.midilive_off))
            else if (p != null && p.banks.size > 1) sub.append(" · ").append(getString(R.string.midilive_bank, p.banks.getOrElse(snap.bank) { "A" }))
            pBody.color = if (d.connected) Design.DIM else Design.ALERT
            c.drawText(sub.toString(), x, 124f, pBody)
        }

        // ---- elements -----------------------------------------------------------------------------------------

        /** A pad's colour: the surface's for it, else the row's accent (pad 1-4 cyan, 5-8 amber, …); a key's: the wall's. */
        private fun colourOf(e: ControllerProfile.Element): Int {
            if (e.kind != Kind.PAD) return accent
            val sc = surf?.pads?.getOrNull(e.slot)?.color ?: 0
            return if (sc != 0) (0xFF000000.toInt() or sc) else Design.accent(e.slot / 4)
        }

        /** What pad [e] does now (a string key), or "". */
        private fun padLabel(e: ControllerProfile.Element) = if (e.kind == Kind.PAD) surf?.pads?.getOrNull(e.slot)?.label.orEmpty() else ""

        private fun word(key: String): String {
            if (key.isEmpty()) return ""
            return words.getOrPut(key) { resources.getIdentifier(key, "string", packageName).takeIf { it != 0 }?.let { getString(it) } ?: "" }
        }
        private val words = HashMap<String, String>()

        /** How lit a pad is: 1 while held, then fading out (ease-out) after its release; the opening chase too. */
        private fun litOf(i: Int, e: ControllerProfile.Element, now: Long): Float {
            val held = snap.down[i]
            val since = (now - snap.at[i]).toFloat()
            val hit = when {
                snap.at[i] == 0L -> 0f
                held -> 1f
                else -> { val t = 1f - (since / FILL_FADE_MS).coerceIn(0f, 1f); t * t }
            }
            if (e.kind != Kind.PAD) return hit
            // the chase on opening: each pad in turn, as the pad's own lights will do (PD7)
            val t = now - openedAt - CHASE_START_MS - e.slot * CHASE_STEP_MS
            val chase = if (t in 0..CHASE_FADE_MS) { val u = 1f - t.toFloat() / CHASE_FADE_MS; u * u } else 0f
            return max(hit, chase * 0.8f)
        }

        private fun pad(c: Canvas, p: ControllerProfile, i: Int, e: ControllerProfile.Element, now: Long) {
            val col = colourOf(e)
            val lit = litOf(i, e, now)
            val radius = min(r.width(), r.height()) * 0.1f
            // velocity: the fill rises to it from the bottom (the chase fills the whole pad)
            val chaseOnly = !snap.down[i] && (snap.at[i] == 0L || now - snap.at[i] > FILL_FADE_MS)
            val vel = if (chaseOnly) 127 else max(snap.velocity[i], 8)
            val top = r.bottom - r.height() * vel / 127f
            // at rest a solid square a shade above the plate, as the pad's own (unlit) pads read
            fill.color = PAD_REST
            c.drawRoundRect(r.left + 2, r.top + 2, r.right - 2, r.bottom - 2, radius, radius, fill)
            if (lit > 0.01f) {
                fill.color = col; fill.alpha = (255 * lit).toInt()
                c.save(); c.clipRect(r.left, top, r.right, r.bottom)
                c.drawRoundRect(r, radius, radius, fill)
                c.restore()
                fill.alpha = 255
            }
            line.strokeWidth = Design.STROKE
            line.color = when { snap.down[i] -> col; snap.touched[i] -> Design.LIT; else -> Design.DIM }
            c.drawRoundRect(r.left + 2, r.top + 2, r.right - 2, r.bottom - 2, radius, radius, line)

            val bank = snap.bankOf[i]
            val num = e.num(if (snap.touched[i]) bank else 0)
            val small = r.width() < 64f
            if (e.kind == Kind.KEY) {
                // a key: its name at the bottom, when it fits
                val label = MidiFrames.noteName(num)
                if (pNum.measureText(label) < r.width() - 14) textOn(c, label, r.centerX(), r.bottom - 12f, Paint.Align.CENTER, top, lit, snap.touched[i])
                return
            }
            // the note at the top-left, B at the top-right while bank B plays; below, what the pad does (PD2), or else
            // the velocity at the bottom-right (with a label the velocity is in the log)
            val pad = 10f
            textOn(c, num.toString(), r.left + pad, r.top + 34f, Paint.Align.LEFT, top, lit, snap.touched[i])
            if (snap.touched[i] && bank > 0 && p.banks.size > 1 && !small)
                textOn(c, p.banks.getOrElse(bank) { "" }, r.right - pad, r.top + 34f, Paint.Align.RIGHT, top, lit, true)
            val label = padLabel(e)
            // PD5: a pad with literal text (the synth's note names and pattern letters) shows it as the label's word
            val text = surf?.pads?.getOrNull(e.slot)?.text.orEmpty()
            if ((label.isNotEmpty() || text.isNotEmpty()) && !small) { padIcon(c, label, top, lit, snap.touched[i], text); return }
            if (!chaseOnly && snap.velocity[i] > 0 && !small)
                textOn(c, snap.velocity[i].toString(), r.right - pad, r.bottom - 12f, Paint.Align.RIGHT, top, lit, true)
        }

        /**
         * What a pad does, drawn in its lower half: an icon for the remote's keys (arrows, OK, Home, Back, Menu, quick
         * menu, mute, walls off, identify, favourites, the synth), else the label's word when it fits. Black over the
         * bright fill and white above it, split at the fill's edge like [textOn].
         */
        private fun padIcon(c: Canvas, label: String, fillTop: Float, lit: Float, tried: Boolean, text: String = "") {
            val cx = r.centerX(); val cy = r.top + r.height() * 0.66f
            val u = min(r.width(), r.height()) * 0.15f
            val over = if (tried) Design.TEXT else Design.LIT
            fun draw(ink: Int) {
                line.color = ink; fill.color = ink; line.strokeWidth = 3f
                path.reset()
                when (label) {
                    "pad_r_up" -> { path.moveTo(cx - u, cy + u * 0.5f); path.lineTo(cx, cy - u * 0.5f); path.lineTo(cx + u, cy + u * 0.5f); c.drawPath(path, line) }
                    "pad_r_down" -> { path.moveTo(cx - u, cy - u * 0.5f); path.lineTo(cx, cy + u * 0.5f); path.lineTo(cx + u, cy - u * 0.5f); c.drawPath(path, line) }
                    "pad_r_left" -> { path.moveTo(cx + u * 0.5f, cy - u); path.lineTo(cx - u * 0.5f, cy); path.lineTo(cx + u * 0.5f, cy + u); c.drawPath(path, line) }
                    "pad_r_right" -> { path.moveTo(cx - u * 0.5f, cy - u); path.lineTo(cx + u * 0.5f, cy); path.lineTo(cx - u * 0.5f, cy + u); c.drawPath(path, line) }
                    "pad_r_ok" -> c.drawCircle(cx, cy, u * 0.9f, line)
                    "pad_r_home" -> {
                        path.moveTo(cx - u * 1.1f, cy - u * 0.05f); path.lineTo(cx, cy - u * 1.05f); path.lineTo(cx + u * 1.1f, cy - u * 0.05f)
                        path.moveTo(cx - u * 0.75f, cy - u * 0.35f); path.lineTo(cx - u * 0.75f, cy + u); path.lineTo(cx + u * 0.75f, cy + u); path.lineTo(cx + u * 0.75f, cy - u * 0.35f)
                        c.drawPath(path, line)
                    }
                    "pad_r_back" -> {
                        // a U-turn: back along the top, the head on the left
                        path.moveTo(cx - u * 0.2f, cy + u); path.lineTo(cx + u * 0.3f, cy + u)
                        ib.set(cx - u * 0.4f, cy - u * 0.4f, cx + u, cy + u)
                        path.arcTo(ib, 90f, -180f, false); path.lineTo(cx - u, cy - u * 0.4f)
                        path.moveTo(cx - u * 0.45f, cy - u); path.lineTo(cx - u * 1.05f, cy - u * 0.4f); path.lineTo(cx - u * 0.45f, cy + u * 0.2f)
                        c.drawPath(path, line)
                    }
                    "pad_r_menu" -> for (k in -1..1) c.drawLine(cx - u, cy + k * u * 0.7f, cx + u, cy + k * u * 0.7f, line)
                    "pad_r_quick" -> for (a in -1..1 step 2) for (b in -1..1 step 2) c.drawCircle(cx + a * u * 0.55f, cy + b * u * 0.55f, u * 0.28f, fill)
                    "pad_r_mute" -> {
                        path.moveTo(cx - u * 1.2f, cy - u * 0.45f); path.lineTo(cx - u * 0.7f, cy - u * 0.45f); path.lineTo(cx - u * 0.05f, cy - u)
                        path.lineTo(cx - u * 0.05f, cy + u); path.lineTo(cx - u * 0.7f, cy + u * 0.45f); path.lineTo(cx - u * 1.2f, cy + u * 0.45f); path.close()
                        c.drawPath(path, line)
                        c.drawLine(cx + u * 0.4f, cy - u * 0.45f, cx + u * 1.3f, cy + u * 0.45f, line)
                        c.drawLine(cx + u * 0.4f, cy + u * 0.45f, cx + u * 1.3f, cy - u * 0.45f, line)
                    }
                    "pad_r_lamp" -> {
                        // the power sign: walls off
                        ib.set(cx - u, cy - u, cx + u, cy + u)
                        c.drawArc(ib, -60f, 300f, false, line)
                        c.drawLine(cx, cy - u * 1.25f, cx, cy - u * 0.1f, line)
                    }
                    "pad_r_identify" -> { pNum.textAlign = Paint.Align.CENTER; pNum.color = ink; c.drawText("#", cx, cy + 10f, pNum) }
                    "pad_r_fav" -> {
                        for (k in 0 until 10) {
                            val a = Math.toRadians(-90.0 + k * 36.0); val rr = if (k % 2 == 0) u * 1.1f else u * 0.45f
                            val x = cx + (rr * Math.cos(a)).toFloat(); val y = cy + (rr * Math.sin(a)).toFloat()
                            if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        path.close(); c.drawPath(path, line)
                    }
                    "pad_r_synth" -> {
                        // a sine
                        for (k in 0..16) { val x = cx - u * 1.2f + k * u * 2.4f / 16; val y = cy - (Math.sin(k / 16.0 * 2 * Math.PI) * u * 0.7).toFloat(); if (k == 0) path.moveTo(x, y) else path.lineTo(x, y) }
                        c.drawPath(path, line)
                    }
                    else -> {
                        val t = text.ifEmpty { if (label == "pad_r_vms") "VMS" else word(label) }
                        pNum.textAlign = Paint.Align.CENTER; pNum.color = ink
                        if (t.isNotEmpty() && pNum.measureText(t) < r.width() - 14) c.drawText(t, cx, cy + 10f, pNum)
                    }
                }
                line.strokeWidth = Design.STROKE
            }
            if (lit <= 0.5f || fillTop >= cy + u * 1.4f) { draw(over); return }
            c.save(); c.clipRect(r.left, r.top, r.right, fillTop); draw(over); c.restore()
            c.save(); c.clipRect(r.left, fillTop, r.right, r.bottom); draw(Color.BLACK); c.restore()
        }

        /**
         * Text on a pad: black over the bright fill and white above it, the glyphs split at the fill's edge (clipped),
         * so a number half under the fill reads in both halves; grey on a pad not tried yet.
         */
        private fun textOn(c: Canvas, t: String, x: Float, y: Float, align: Paint.Align, fillTop: Float, lit: Float, tried: Boolean) {
            pNum.textAlign = align
            val over = if (tried) Design.TEXT else Design.DIM
            if (lit <= 0.5f || fillTop >= y + 4f) { pNum.color = over; c.drawText(t, x, y, pNum); return }
            c.save(); c.clipRect(r.left, r.top, r.right, fillTop)
            pNum.color = over; c.drawText(t, x, y, pNum)
            c.restore()
            c.save(); c.clipRect(r.left, fillTop, r.right, r.bottom)
            pNum.color = Color.BLACK; c.drawText(t, x, y, pNum)
            c.restore()
        }

        /** A knob's ring as drawn: a little past the profile's box, so a three-digit value sits inside it. */
        private fun knobRadius(e: ControllerProfile.Element, s: Float) = min(e.w, e.h).toFloat() * s / 2 + 1f

        /**
         * The caption printed under knob [e] (RATE, SWING, TEMPO, LATCH) fits where it is drawn: with the caption of the knob
         * beside it in its row, both halves and [CAPTION_GAP] fit between the two centres (a pair passes or fails together, so
         * two captions never touch); it clears the ring of the knob below and stays on the case. Else it is left out (never
         * smaller than 28 px, never cut).
         */
        private fun captionFits(p: ControllerProfile, e: ControllerProfile.Element, s: Float, ox: Float, oy: Float): Boolean {
            if (e.caption.isEmpty()) return false
            val half = pCap.measureText(e.caption) / 2
            val cx = ox + (e.x + e.w / 2.0).toFloat() * s
            val cy = oy + (e.y + e.h / 2.0).toFloat() * s
            val rad = knobRadius(e, s)
            val base = cy + rad + CAPTION_DROP
            val top = base - pCap.textSize * 0.75f
            for (o in p.elements) {
                if (o === e || o.kind != Kind.KNOB) continue
                val ocx = ox + (o.x + o.w / 2.0).toFloat() * s
                val ocy = oy + (o.y + o.h / 2.0).toFloat() * s
                val orad = knobRadius(o, s) + Design.STROKE / 2
                val oHalf = if (o.caption.isEmpty()) 0f else pCap.measureText(o.caption) / 2
                if (kotlin.math.abs(ocy - cy) < rad && half + oHalf + CAPTION_GAP > kotlin.math.abs(ocx - cx)) return false
                // a knob below, under the caption: its ring must stay clear of the words
                if (ocy > cy && kotlin.math.abs(ocx - cx) < half + orad && ocy - orad < base + 4f && ocy + orad > top) return false
            }
            p.body?.let {
                val left = ox; val right = ox + p.width.toFloat() * s; val bottom = oy + p.height.toFloat() * s
                if (cx - half < left + 8f || cx + half > right - 8f || base > bottom - 6f) return false
            }
            return true
        }

        /** A knob: a dark cap in its value ring, its printed number in the cap (its value once turned), its caption under it. */
        private fun knob(c: Canvas, i: Int, e: ControllerProfile.Element, now: Long, caption: Boolean) {
            val cx = r.centerX(); val cy = r.centerY()
            val rad = min(r.width(), r.height()) / 2 + 1f
            r.set(cx - rad, cy - rad, cx + rad, cy + rad)
            // printed on the case under the knob: dim, it never changes; only where it fits ([captionFits])
            if (caption) c.drawText(e.caption, cx, r.bottom + CAPTION_DROP, pCap)
            fill.color = KNOB_CAP
            c.drawCircle(cx, cy, rad - 6f, fill)
            val moving = snap.at[i] != 0L && now - snap.at[i] < FILL_FADE_MS
            line.strokeWidth = Design.STROKE
            line.color = Design.FAINT
            c.drawArc(r, 135f, 270f, false, line)
            if (snap.touched[i]) {
                val v = snap.value[i].coerceIn(0, 127) / 127f
                line.strokeWidth = if (moving) 6f else Design.STROKE
                line.color = if (moving) accent else Design.LIT
                if (v > 0f) c.drawArc(r, 135f, 270f * v, false, line)
                // the pointer: a dot at the arc's end
                val a = Math.toRadians(135.0 + 270.0 * v)
                fill.color = if (moving) accent else Design.TEXT
                c.drawCircle(cx + (rad * Math.cos(a)).toFloat(), cy + (rad * Math.sin(a)).toFloat(), 6f, fill)
            }
            pNum.textAlign = Paint.Align.CENTER
            // a knob the surface doesn't use (PD2: K4-K8 on the remote) reads faint until it is turned
            val unused = surf?.knobs?.getOrNull(e.slot)?.label == io.github.bogdanr.polyorama.core.midi.RemoteSurfaceTarget.UNUSED
            pNum.color = when { snap.touched[i] -> Design.TEXT; unused -> Design.FAINT; else -> Design.DIM }
            val t = if (snap.touched[i]) snap.value[i].toString() else e.label.ifEmpty { "${e.slot + 1}" }
            c.drawText(t, cx, cy + 10f, pNum)
        }

        private fun button(c: Canvas, i: Int, e: ControllerProfile.Element, now: Long) {
            val testable = e.msg != ControllerProfile.Msg.NONE
            val held = snap.down[i]
            // at least [BTN_MIN] tall, so the bank's letter (28 px, capital ~20 px) sits inside the outline with room
            if (r.height() < BTN_MIN) { val g = (BTN_MIN - r.height()) / 2; r.top -= g; r.bottom += g }
            val radius = min(r.height(), r.width()) * 0.24f
            val ins = 2f
            fill.color = if (held) accent else PAD_REST
            c.drawRoundRect(r.left + ins, r.top + ins, r.right - ins, r.bottom - ins, radius, radius, fill)
            line.strokeWidth = Design.STROKE
            line.color = when { held -> accent; !testable -> Design.FAINT; snap.touched[i] -> Design.LIT; else -> Design.DIM }
            c.drawRoundRect(r.left + ins, r.top + ins, r.right - ins, r.bottom - ins, radius, radius, line)
            val ink = when { held -> Color.BLACK; !testable -> Design.DIM; snap.touched[i] -> Design.TEXT; else -> Design.DIM }
            icon(c, e, ink)
        }

        /**
         * A button's icon in [r] (the pad's printed words are too small for the wall): < >, ▶, Stop as the two bars printed on
         * it, ●, SHIFT ⇧, the Bluetooth rune, KNOB BANK a little knob, NOTE REPEAT a circling arrow; PAD BANK shows the bank's letter.
         */
        private fun icon(c: Canvas, e: ControllerProfile.Element, ink: Int) {
            val cx = r.centerX(); val cy = r.centerY()
            val u = min(r.height(), r.width()) * 0.28f
            line.color = ink; fill.color = ink
            line.strokeWidth = Design.STROKE
            path.reset()
            when (e.role) {
                "prev" -> { path.moveTo(cx + u * 0.5f, cy - u); path.lineTo(cx - u * 0.5f, cy); path.lineTo(cx + u * 0.5f, cy + u); c.drawPath(path, line) }
                "next" -> { path.moveTo(cx - u * 0.5f, cy - u); path.lineTo(cx + u * 0.5f, cy); path.lineTo(cx - u * 0.5f, cy + u); c.drawPath(path, line) }
                "play" -> { path.moveTo(cx - u * 0.7f, cy - u); path.lineTo(cx + u, cy); path.lineTo(cx - u * 0.7f, cy + u); path.close(); c.drawPath(path, fill) }
                "stop" -> {
                    c.drawRect(cx - u * 0.8f, cy - u, cx - u * 0.25f, cy + u, fill)
                    c.drawRect(cx + u * 0.25f, cy - u, cx + u * 0.8f, cy + u, fill)
                }
                "record" -> { fill.color = if (ink == Color.BLACK) ink else Design.ALERT; c.drawCircle(cx, cy, u, fill) }
                "shift" -> {
                    path.moveTo(cx, cy - u * 1.1f); path.lineTo(cx + u, cy); path.lineTo(cx + u * 0.45f, cy); path.lineTo(cx + u * 0.45f, cy + u)
                    path.lineTo(cx - u * 0.45f, cy + u); path.lineTo(cx - u * 0.45f, cy); path.lineTo(cx - u, cy); path.close()
                    line.strokeWidth = 3f; c.drawPath(path, line)
                }
                "bluetooth" -> {
                    path.moveTo(cx - u * 0.6f, cy - u * 0.5f); path.lineTo(cx + u * 0.6f, cy + u * 0.5f); path.lineTo(cx, cy + u * 1.1f)
                    path.lineTo(cx, cy - u * 1.1f); path.lineTo(cx + u * 0.6f, cy - u * 0.5f); path.lineTo(cx - u * 0.6f, cy + u * 0.5f)
                    line.strokeWidth = 3f; c.drawPath(path, line)
                }
                "knob_bank" -> {
                    // a knob, its pointer at half past (not straight up: that reads as the power sign)
                    line.strokeWidth = 3f
                    c.drawCircle(cx, cy, u * 0.95f, line)
                    c.drawLine(cx + u * 0.15f, cy - u * 0.15f, cx + u * 0.62f, cy - u * 0.62f, line)
                }
                "repeat" -> {
                    line.strokeWidth = 3f
                    ib.set(cx - u * 0.9f, cy - u * 0.9f, cx + u * 0.9f, cy + u * 0.9f)
                    c.drawArc(ib, -60f, 280f, false, line)
                    // the head at the arc's end (220°, pointing on clockwise)
                    val a = Math.toRadians(220.0); val hx = cx + (u * 0.9f * Math.cos(a)).toFloat(); val hy = cy + (u * 0.9f * Math.sin(a)).toFloat()
                    path.moveTo(hx - u * 0.55f, hy + u * 0.05f); path.lineTo(hx, hy); path.lineTo(hx + u * 0.1f, hy + u * 0.6f); c.drawPath(path, line)
                }
                "bank" -> {
                    val p = snap.profile
                    pNum.textAlign = Paint.Align.CENTER
                    pNum.color = Design.TEXT
                    c.drawText(p?.banks?.getOrElse(snap.bank) { "A" } ?: "A", cx, cy + 10f, pNum)
                }
                else -> {
                    // a button with no icon: its printed word only when the whole of it fits inside the outline; else a plain
                    // button (never a cut word: "Pl", "St" read as broken)
                    pNum.textAlign = Paint.Align.CENTER; pNum.color = ink
                    if (e.label.isNotEmpty() && pNum.measureText(e.label) <= r.width() - 16f && r.height() >= BTN_MIN)
                        c.drawText(e.label, cx, cy + 10f, pNum)
                }
            }
        }

        /** Holding the pad's `<` leaves after 2 s: a ring fills around it. */
        private fun leaveRingHeld(c: Canvas, p: ControllerProfile, ox: Float, oy: Float, s: Float, now: Long) {
            if (snap.leaveSince == 0L) return
            val held = now - snap.leaveSince
            if (held < 150) return
            val e = p.role(LiveModel.LEAVE_ROLE) ?: return
            // a ring hugging the button (as drawn: at least [BTN_MIN] tall), filling clockwise from the top
            r.set(ox + e.x.toFloat() * s, oy + e.y.toFloat() * s, ox + (e.x + e.w).toFloat() * s, oy + (e.y + e.h).toFloat() * s)
            if (r.height() < BTN_MIN) { val g = (BTN_MIN - r.height()) / 2; r.top -= g; r.bottom += g }
            r.inset(-6f, -6f)
            val rad = min(r.height(), r.width()) * 0.4f
            path.reset()
            path.moveTo(r.centerX(), r.top)
            path.lineTo(r.right - rad, r.top); path.arcTo(r.right - 2 * rad, r.top, r.right, r.top + 2 * rad, -90f, 90f, false)
            path.lineTo(r.right, r.bottom - rad); path.arcTo(r.right - 2 * rad, r.bottom - 2 * rad, r.right, r.bottom, 0f, 90f, false)
            path.lineTo(r.left + rad, r.bottom); path.arcTo(r.left, r.bottom - 2 * rad, r.left + 2 * rad, r.bottom, 90f, 90f, false)
            path.lineTo(r.left, r.top + rad); path.arcTo(r.left, r.top, r.left + 2 * rad, r.top + 2 * rad, 180f, 90f, false)
            path.close()
            line.strokeWidth = Design.STROKE
            line.color = Design.FAINT
            c.drawPath(path, line)
            measure.setPath(path, false)
            seg.reset()
            measure.getSegment(0f, measure.length * (held / LEAVE_HOLD_MS.toFloat()).coerceIn(0f, 1f), seg, true)
            line.color = Design.TEXT
            c.drawPath(seg, line)
            if (held >= LEAVE_HOLD_MS) finish()
        }

        private fun ring(c: Canvas, x: Float, y: Float, rr: Float, progress: Float) {
            line.strokeWidth = Design.STROKE
            line.color = Design.FAINT
            c.drawCircle(x, y, rr, line)
            line.color = accent
            r.set(x - rr, y - rr, x + rr, y + rr)
            c.drawArc(r, -90f, 360f * progress.coerceIn(0f, 1f), false, line)
        }

        // ---- beside it ----------------------------------------------------------------------------------------

        /** The checklist's line and its dots, wrapped at the wall's margin (a kind starts a new row rather than split); its rows of dots. */
        private fun checklist(c: Canvas, p: ControllerProfile, x: Float, yText: Float, yDots: Float, now: Long): Int {
            val key = (snap.tested.toLong() shl 32) or snap.testable.toLong() or (if (p.generic) 1L shl 62 else 0L)
            if (key != checkKey) {
                checkKey = key
                checkText = when {
                    p.generic -> getString(R.string.midilive_seen, p.elements.count { it.kind == Kind.KEY || it.kind == Kind.PAD },
                        p.elements.count { it.kind == Kind.KNOB })
                    snap.tested == snap.testable && snap.testable > 0 -> getString(R.string.midilive_all, snap.testable)
                    snap.tested == 0 -> getString(R.string.midilive_try)
                    else -> getString(R.string.midilive_tested, snap.tested, snap.testable)
                }
            }
            val all = !p.generic && snap.tested == snap.testable && snap.testable > 0
            oneLine(c, checkText, x, yText, Design.W - Design.SAFE - x, if (all) good else Design.TEXT)
            if (p.generic) return 1
            // a dot per element that sends something, knobs, then buttons, then pads, a gap between the kinds
            val right = Design.W - Design.SAFE - 7f
            var dx = x + 7f
            var dy = yDots
            var rows = 1
            var last: Kind? = null
            for ((i, e) in p.elements.withIndex()) {
                if (e.msg == ControllerProfile.Msg.NONE) continue
                if (last != null && e.kind != last) {
                    dx += 14f
                    val n = p.elements.count { it.kind == e.kind && it.msg != ControllerProfile.Msg.NONE }
                    if (dx + (n - 1) * 22f > right) { dx = x + 7f; dy += 30f; rows++ }
                }
                if (dx > right) { dx = x + 7f; dy += 30f; rows++ }
                last = e.kind
                fill.color = when {
                    snap.down[i] || (snap.at[i] != 0L && now - snap.at[i] < 200) -> accent
                    snap.touched[i] -> if (all) good else Design.TEXT
                    else -> Design.FAINT
                }
                c.drawCircle(dx, dy, 7f, fill)
                dx += 22f
            }
            return rows
        }

        /** The pad's own lights (PD7): off, connecting, on, or unavailable and why. */
        private fun lights(c: Canvas, p: ControllerProfile, x: Float, y: Float) {
            if (p.generic) return
            val d = addr?.let { hub?.device(it) }
            val st = d?.let { hub?.lights?.state(it) }
            val status = st?.status ?: SmcPadLights.Status.OFF
            val reason = st?.reason.orEmpty()
            if (status != lightsStatus || reason != lightsReason) {
                lightsStatus = status; lightsReason = reason
                val said = when (status) {
                    SmcPadLights.Status.OFF -> getString(if (reason == "setting") R.string.midilive_led_off_setting else R.string.midilive_led_off)
                    SmcPadLights.Status.CONNECTING -> getString(R.string.midilive_led_connecting)
                    SmcPadLights.Status.ON -> getString(R.string.midilive_led_on)
                    SmcPadLights.Status.UNAVAILABLE ->
                        getString(R.string.midilive_led_unavailable, word("midilive_led_reason_$reason").ifEmpty { reason })
                }
                lightsText = getString(R.string.midilive_lights, said)
                // too long for the column (a reason in Romanian): the reason goes on its own line below
                lightsReasonText = ""
                if (status == SmcPadLights.Status.UNAVAILABLE && pBody.measureText(lightsText) > Design.W - Design.SAFE - x) {
                    lightsText = getString(R.string.midilive_lights, getString(R.string.midilive_led_unavailable_short))
                    lightsReasonText = word("midilive_led_reason_$reason").ifEmpty { reason }
                }
            }
            pBody.color = when (status) {
                SmcPadLights.Status.ON -> Design.TEXT
                SmcPadLights.Status.UNAVAILABLE -> Design.ALERT
                else -> Design.DIM
            }
            oneLine(c, lightsText, x, y, Design.W - Design.SAFE - x, pBody.color)
            if (lightsReasonText.isNotEmpty()) oneLine(c, lightsReasonText, x, y + 36f, Design.W - Design.SAFE - x, Design.DIM)
        }
        private var lightsReasonText = ""
        private var lightsStatus: SmcPadLights.Status? = null
        private var lightsReason = ""
        private var lightsText = ""

        private fun log(c: Canvas, p: ControllerProfile, x: Float, y: Float, lines: Int = LiveModel.LOG) {
            val right = Design.W - Design.SAFE
            pBody.color = Design.DIM
            c.drawText(getString(R.string.midilive_messages), x, y, pBody)
            if (snap.unknown > 0) {
                pBodyR.color = Design.ALERT
                c.drawText(getString(R.string.midilive_unknown_n, snap.unknown), right, y, pBodyR)
            }
            if (logText.size > 64) logText.clear()
            for (k in 0 until min(snap.logN, lines)) {
                val e = snap.log[k] ?: continue
                val yy = y + 44f + k * 40f
                val el = if (e.pos >= 0) p.elements.getOrNull(e.pos) else null
                val (text, hx) = logText.getOrPut(e.seq) {
                    val h = MidiMsg(e.status, e.d1, e.d2).hex()
                    // the hex is a column of its own on the right; the words keep [TEXT_GAP] from it: what the element does, else
                    // without it, then without the channel. A line that still runs into it goes without the hex, and one longer
                    // than the whole column loses its last parts (whole " · " parts, never a cut word)
                    val all = right - x - 26f
                    val room = all - TEXT_GAP - pBodyR.measureText(h)
                    val tries = listOf(describe(e, el, true), describe(e, el, false), describe(e, el, false, false))
                    tries.firstOrNull { pBody.measureText(it) <= room }?.let { it to h }
                        ?: (tries.firstOrNull { pBody.measureText(it) <= all } ?: wholeParts(tries.last(), pBody, all)) to ""
                }
                fill.color = when { e.unknown -> Design.ALERT; el != null -> colourOf(el); else -> Design.DIM }
                c.drawCircle(x + 7f, yy - 10f, 7f, fill)
                pBody.color = when { e.unknown -> Design.ALERT; k == 0 -> Design.TEXT; else -> Design.DIM }
                c.drawText(text, x + 26f, yy, pBody)
                if (hx.isNotEmpty()) {
                    pBodyR.color = if (e.unknown) Design.ALERT else Design.DIM
                    c.drawText(hx, right, yy, pBodyR)
                }
            }
        }

        /**
         * [t] on one line of [w] from ([x], [y]): in the light face; else the condensed one ("Încearcă fiecare pad,
         * potențiometru și buton" ran off the wall); else condensed and narrowed. Never cut, never under 28 px.
         */
        private fun oneLine(c: Canvas, t: String, x: Float, y: Float, w: Float, color: Int) {
            val p = if (pBody.measureText(t) <= w) pBody else pCond
            p.textScaleX = 1f
            if (p === pCond) { val tw = pCond.measureText(t); if (tw > w) pCond.textScaleX = w / tw }
            p.color = color
            c.drawText(t, x, y, p)
            pCond.textScaleX = 1f
        }

        /** [t] as far as its " · " parts fit in [w] (at least the first part, whole). */
        private fun wholeParts(t: String, p: Paint, w: Float): String {
            val parts = t.split(" · ")
            var out = parts.first()
            for (k in 1 until parts.size) { val next = out + " · " + parts[k]; if (p.measureText(next) > w) break; out = next }
            return out
        }

        /** [t] in [w]: whole, else its first words that fit and an ellipsis (a word is never cut). */
        private fun wholeWords(t: String, p: Paint, w: Float): String {
            if (p.measureText(t) <= w) return t
            val words = t.split(' ')
            var out = words.first()
            for (k in 1 until words.size) { val next = out + " " + words[k]; if (p.measureText("$next…") > w) break; out = next }
            return "$out…"
        }

        /** "Pad 5 · note 40 · vel 100 · ch 10", "Knob 3 · CC 32 = 64 · ch 1", "Unknown · CC 99 = 1 · ch 1". */
        private fun describe(e: LiveModel.Entry, el: ControllerProfile.Element?, withDoes: Boolean, withCh: Boolean = true): String {
            val m = MidiMsg(e.status, e.d1, e.d2)
            val who = when {
                el == null && !e.unknown -> null   // a generic device's bend or pressure: no element drawn for it
                el == null -> getString(R.string.midilive_unknown)
                el.kind == Kind.PAD -> getString(R.string.midilive_pad, el.slot + 1)
                el.kind == Kind.KNOB -> getString(R.string.midilive_knob, el.slot + 1)
                el.kind == Kind.KEY -> MidiFrames.noteName(m.d1)
                else -> when (el.role) {
                    "prev" -> getString(R.string.midilive_b_prev); "next" -> getString(R.string.midilive_b_next)
                    "play" -> getString(R.string.midilive_b_play); "stop" -> getString(R.string.midilive_b_stop)
                    "record" -> getString(R.string.midilive_b_record)
                    else -> el.label
                }
            }
            val what = when (m.kind) {
                "note_on" -> getString(R.string.midilive_note_on, m.d1, m.d2)
                "note_off" -> getString(R.string.midilive_note_off, m.d1)
                "cc" -> getString(R.string.midilive_cc, m.d1, m.d2)
                "program" -> getString(R.string.midilive_program, m.d1)
                "bend" -> getString(R.string.midilive_bend, m.value - 8192)
                "pressure", "poly_pressure" -> getString(R.string.midilive_pressure, m.d2.takeIf { m.kind == "poly_pressure" } ?: m.d1)
                "start" -> getString(R.string.midilive_start)
                "continue" -> getString(R.string.midilive_continue)
                "stop" -> getString(R.string.midilive_stop)
                else -> m.kind
            }
            val ch = if (m.ch > 0 && withCh) " · " + getString(R.string.midilive_ch, m.ch) else ""
            // what it does where it is (PD2: "Pad 6 · OK · …", "Knob 5 · Not used · …")
            val does = if (!withDoes) "" else when (el?.kind) {
                Kind.PAD -> word(padLabel(el))
                Kind.KNOB -> word(surf?.knobs?.getOrNull(el.slot)?.label.orEmpty())
                Kind.BUTTON -> word(surf?.buttons?.get(el.role)?.label.orEmpty())
                else -> ""
            }
            val head = if (who != null && does.isNotEmpty()) "$who · $does" else who
            return if (head == null) "$what$ch" else "$head · $what$ch"
        }

        /** One line at the bottom: how to leave, or that it is leaving; a ring fills while Back is held. Where its text ends. */
        private fun hint(c: Canvas, p: ControllerProfile, x: Float, now: Long): Float {
            val y = Design.H - Design.SAFE
            val back = backAt != 0L && now - backAt > 150
            if (back) {
                ring(c, x + 18f, y - 10f, 18f, (now - backAt) / BACK_HOLD_MS.toFloat())
                if (now - backAt >= BACK_HOLD_MS) { backAt = 0L; finish() }
            }
            val stopping = snap.leaveSince != 0L && now - snap.leaveSince > 150
            val (text, color) = when {
                back -> getString(R.string.midilive_leaving_back) to Design.TEXT
                stopping -> getString(R.string.midilive_leaving_held) to Design.TEXT
                now < backTipUntil -> getString(R.string.midilive_hold_back) to Design.TEXT
                p.role(LiveModel.LEAVE_ROLE) != null -> getString(R.string.midilive_hint) to Design.DIM
                else -> getString(R.string.midilive_hint_keys) to Design.DIM
            }
            pBody.color = color
            val tx = if (back) x + 50f else x
            c.drawText(text, tx, y, pBody)
            return tx + pBody.measureText(text)
        }
    }

    companion object {
        const val EXTRA_ADDR = "addr"
        const val BACK_HOLD_MS = 1000L
        const val LEAVE_HOLD_MS = 2000L
        /** A pad's fill fades out over this after its release. */
        const val FILL_FADE_MS = 600L
        const val CHASE_START_MS = 250L
        const val CHASE_STEP_MS = 60L
        const val CHASE_FADE_MS = 420L
        /** The right column (text) on a tall device. */
        const val COL_X = 540f
        /** The right column (text) beside a written landscape device (the SMC-PAD). */
        const val SIDE_X = 776f
        /** A button is drawn at least this tall (the SMC-PAD's are 28 px at a 39 px pitch: room to grow). */
        const val BTN_MIN = 32f
        /** A knob's caption baseline, under its ring. */
        const val CAPTION_DROP = 29f
        /** The least space between two texts on the wall. */
        const val TEXT_GAP = 16f
        /** The least space between two knobs' captions (the SMC-PAD's TEMPO and LATCH keep 14.5 px, 92 px apart). */
        const val CAPTION_GAP = 12f
        /** The case, a pad or button at rest, a knob's cap: dark shades, a step apart, on the black wall. */
        val PLATE = Color.rgb(0x0E, 0x0E, 0x0E)
        val PAD_REST = Color.rgb(0x1A, 0x1A, 0x1A)
        val KNOB_CAP = Color.rgb(0x1E, 0x1E, 0x1E)

        @Volatile private var current: WeakReference<MidiLiveActivity>? = null

        /** Pad Live on this wall for the device at [addr] (null: the pad, or the first device that plays). */
        fun open(ctx: Context, addr: String?) {
            ctx.startActivity(Intent(ctx, MidiLiveActivity::class.java).putExtra(EXTRA_ADDR, addr)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }

        /** Closes it if it is open; true if it was. */
        fun close(): Boolean {
            val a = current?.get() ?: return false
            a.runOnUiThread { a.finish() }
            return true
        }
    }
}
