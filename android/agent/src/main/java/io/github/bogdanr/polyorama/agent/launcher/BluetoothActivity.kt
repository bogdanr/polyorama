package io.github.bogdanr.polyorama.agent.launcher

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.KeyEvent
import android.view.View
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.KeyBus
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.bluetooth.Bt
import io.github.bogdanr.polyorama.core.bluetooth.BtKind
import io.github.bogdanr.polyorama.core.remote.Key

private fun paint(size: Float, color: Int, face: String, align: Paint.Align = Paint.Align.LEFT) =
    Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = size; this.color = color; textAlign = align
        typeface = Typeface.create(face, Typeface.NORMAL)
    }

/**
 * Settings › Bluetooth on the wall (Bluetooth devices plan v1, BT3), with the remote alone: this
 * projector's devices, and the same four steps as the web UI (what it is, find it, pair, try it).
 * The phone or the web is the easier way (they see every projector); this one pairs to this wall.
 * A game pad drives it too ([KeyLog.map]); its "try it" is Controller Live ([ControllerActivity]).
 */
class BluetoothActivity : Activity() {
    private enum class Mode { LIST, ACTIONS, KIND, FIND, PAIR, TRY }

    private val bt: Bt? get() = AgentService.instance?.bluetooth
    private lateinit var prefs: LauncherPrefs
    private lateinit var view: BtView
    private val handler = Handler(Looper.getMainLooper())

    private var mode = Mode.LIST
    private var sel = 0
    private var kind = BtKind.SPEAKER
    private var target: Bt.Dev? = null           // ACTIONS: the device; PAIR/TRY: what is pairing
    private var pairName = ""
    private var pairState = "starting"
    private var startedMs = 0L

    private val kinds = listOf(BtKind.SPEAKER, BtKind.GAMEPAD, BtKind.MIDI, BtKind.HEADBAND, BtKind.KEYBOARD, BtKind.OTHER)  // SPEAKER = audio: headphones too

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = AgentService.instance?.cluster?.prefs ?: LauncherPrefs(this)
        view = BtView(this)
        setContentView(view)
    }

    // Redraw twice a second: scan results, pairing progress and MIDI keys come from other threads.
    private val tick = object : Runnable {
        override fun run() {
            if (mode == Mode.PAIR) target?.let { t ->
                val st = bt?.stateOf(t.addr)
                val d = bt?.devices()?.firstOrNull { it.addr == t.addr }
                pairState = when {
                    d?.connected == true && st?.startsWith("failed") != true -> "connected"
                    st != null -> st
                    else -> pairState
                }
                if (pairState == "connected" && System.currentTimeMillis() - startedMs > 1200) toTry()
            }
            // Keep listening while "find it" is open (a scan stops by itself after 40 s).
            if (mode == Mode.FIND && bt?.scanning == false) bt?.startScan(ble = kind.scansLe)
            view.invalidate()
            handler.postDelayed(this, 500)
        }
    }

    override fun onResume() {
        super.onResume()
        KeyBus.attach(this)
        handler.post(tick)
        if (mode == Mode.FIND) bt?.startScan(ble = kind.scansLe)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        bt?.endScan()
        KeyBus.detach(this)
        super.onPause()
    }

    private fun go(m: Mode) {
        if (mode == Mode.FIND && m != Mode.FIND) bt?.endScan()
        mode = m; sel = 0
        if (m == Mode.FIND) bt?.startScan(ble = kind.scansLe)
        view.invalidate()
    }

    private fun toTry() {
        val t = target ?: return
        if (t.kind == BtKind.MIDI) {
            // a keyboard or pad shows itself too: Pad Live (SMC-PAD plan PD1)
            mode = Mode.LIST; sel = 0
            MidiLiveActivity.open(this, t.addr)
            return
        }
        if (t.kind == BtKind.GAMEPAD) {
            // the pad shows itself: Controller Live; back here it is in the list
            mode = Mode.LIST; sel = 0
            startActivity(android.content.Intent(this, ControllerActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
            return
        }
        mode = Mode.TRY
        if (t.kind in setOf(BtKind.SPEAKER, BtKind.HEADPHONES)) bt?.testDevice(t.addr)
        startedMs = System.currentTimeMillis()
    }

    /**
     * The home's devices that are on another projector and unknown to this one (a controller, a
     * keyboard): listed so the device is found here too (owner 2026-12-03), changed on its own
     * projector. A room device (speaker, headband) is already in this projector's list, with "Use here".
     */
    /** The projector a room device is used on, as its number and name: two walls may share a name. */
    private fun onWhere(d: Bt.Dev): String {
        val c = AgentService.instance?.connections ?: return d.onName.orEmpty()
        val unit = c.devices().firstOrNull { it.addr == d.addr }?.unit
        return c.projectors()[unit]?.let { "${it.first + 1} ${it.second}" } ?: d.onName.orEmpty()
    }

    private fun elsewhere(): List<io.github.bogdanr.polyorama.core.connections.Connections.Device> {
        val svc = AgentService.instance ?: return emptyList()
        val mine = bt?.devices()?.map { it.addr }?.toSet() ?: emptySet()
        return svc.connections.devices().filter { it.unit != svc.store.unitId && it.addr !in mine }
    }

    private fun count(): Int = when (mode) {
        Mode.LIST -> 1 + (bt?.devices()?.size ?: 0) + elsewhere().size
        Mode.ACTIONS -> actions().size
        Mode.KIND -> kinds.size
        Mode.FIND -> found().size
        else -> 1
    }

    private fun actions(): List<Int> {
        val d = target ?: return emptyList()
        val out = mutableListOf<Int>()
        // Muse plan v1: a headband opens Muse Live (it also says when the band is off).
        if (d.onName != null) out += R.string.bt_use_here
        if (d.kind == BtKind.HEADBAND) out += R.string.muse_open
        if (d.connected && d.kind in setOf(BtKind.SPEAKER, BtKind.HEADPHONES, BtKind.MIDI, BtKind.GAMEPAD)) out += R.string.bt_test
        if (!d.protected) out += R.string.bt_forget
        out += R.string.bt_back
        return out
    }

    private fun found(): List<Bt.Seen> {
        val all = bt?.foundList().orEmpty()
        return if (kind == BtKind.OTHER) all else all.filter {
            it.kind == kind || (kind == BtKind.SPEAKER && it.kind == BtKind.HEADPHONES) ||
                (kind == BtKind.HEADPHONES && it.kind == BtKind.SPEAKER)
        }
    }

    private fun ok() {
        when (mode) {
            Mode.LIST -> if (sel == 0) go(Mode.KIND) else bt?.devices()?.getOrNull(sel - 1)?.let { target = it; go(Mode.ACTIONS) }
            Mode.ACTIONS -> when (actions().getOrNull(sel)) {
                R.string.bt_test -> { pairName = target?.name.orEmpty(); toTry() }
                R.string.bt_use_here -> { target?.let { bt?.useHere(it.addr) }; go(Mode.LIST) }
                R.string.muse_open -> startActivity(android.content.Intent(this, MuseActivity::class.java))
                R.string.bt_forget -> { target?.let { bt?.forgetDevice(it.addr) }; go(Mode.LIST) }
                else -> go(Mode.LIST)
            }
            Mode.KIND -> { kind = kinds[sel]; go(Mode.FIND) }
            Mode.FIND -> found().getOrNull(sel)?.let { s ->
                val k = if (s.kind == BtKind.OTHER) kind else s.kind
                target = Bt.Dev(s.addr, s.name, k, false, false, null)
                pairName = s.name; pairState = "starting"; startedMs = System.currentTimeMillis()
                bt?.startPair(s.addr, k)
                go(Mode.PAIR)
            }
            Mode.PAIR -> if (pairState.startsWith("failed") || pairState == "paired") go(Mode.FIND)
            Mode.TRY -> go(Mode.LIST)
        }
    }

    private fun back() {
        when (mode) {
            Mode.LIST -> finish()
            Mode.ACTIONS, Mode.KIND, Mode.TRY -> go(Mode.LIST)
            Mode.FIND -> go(Mode.KIND)
            Mode.PAIR -> go(Mode.FIND)
        }
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val key = KeyLog.map(e.keyCode) ?: return super.dispatchKeyEvent(e)
        if (e.action != KeyEvent.ACTION_DOWN) return true
        val n = count()
        val horizontal = mode == Mode.KIND
        when (key) {
            Key.UP -> if (!horizontal) sel = (sel - 1).coerceAtLeast(0)
            Key.DOWN -> if (!horizontal) sel = (sel + 1).coerceAtMost((n - 1).coerceAtLeast(0))
            Key.LEFT -> if (horizontal) sel = (sel - 1).coerceAtLeast(0)
                else if (mode == Mode.TRY) target?.let { bt?.testDevice(it.addr) } // ◀ plays the chime again
            Key.RIGHT -> if (horizontal) sel = (sel + 1).coerceAtMost(n - 1)
            Key.OK -> ok()
            Key.BACK -> back()
            else -> return super.dispatchKeyEvent(e)
        }
        view.invalidate()
        return true
    }

    private fun iconOf(k: BtKind) = when (k) {
        BtKind.SPEAKER -> Icon.SPEAKER
        BtKind.HEADPHONES -> Icon.HEADPHONES
        BtKind.GAMEPAD -> Icon.GAMEPAD
        BtKind.MIDI -> Icon.KEYS
        BtKind.HEADBAND -> Icon.HEADBAND
        BtKind.KEYBOARD -> Icon.KEYBOARD
        BtKind.REMOTE -> Icon.REMOTE
        BtKind.OTHER -> Icon.BT
    }

    private fun str(name: String): String {
        val id = resources.getIdentifier(name, "string", packageName)
        return if (id == 0) name else getString(id)
    }

    private inner class BtView(ctx: Context) : View(ctx) {
        private val accent get() = Design.wall(prefs.wall)
        private val good = Design.accent(3)
        private val warn = Design.accent(1)
        private val left = Design.SAFE + 40f
        private val right = Design.W - Design.SAFE - 40f
        private val pTitle = paint(Design.TITLE, Design.TEXT, "sans-serif-light")
        private val pSub = paint(Design.BODY, Design.DIM, "sans-serif-light")
        private val pLabel = paint(Design.LABEL, Design.DIM, "sans-serif-light")
        private val pRight = paint(Design.BODY, Design.DIM, "sans-serif-light", Paint.Align.RIGHT)
        private val pCenter = paint(Design.LABEL, Design.TEXT, "sans-serif-light", Paint.Align.CENTER)
        private val pBig = paint(110f, Design.TEXT, "sans-serif-thin", Paint.Align.CENTER)
        private val pHint = paint(Design.BODY, Design.DIM, "sans-serif-light", Paint.Align.CENTER)
        private val pText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = Design.LABEL; color = Design.TEXT; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        private val pBar = Paint(Paint.ANTI_ALIAS_FLAG)
        private val pIcon = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = Design.STROKE
        }
        private val r = RectF()

        init { setBackgroundColor(Color.BLACK) }

        override fun onDraw(c: Canvas) {
            c.scale(width / Design.W, height / Design.H)
            val b = bt
            c.drawText(context.getString(R.string.bt_title), left, 112f, pTitle)
            pBar.color = accent
            c.drawRect(left, 132f, left + 56f, 136f, pBar)
            if (b == null) { c.drawText(context.getString(R.string.bt_prob_no_adapter), left, 200f, pSub); return }
            when (mode) {
                Mode.LIST -> list(c, b)
                Mode.ACTIONS -> actionsView(c)
                Mode.KIND -> kindView(c)
                Mode.FIND -> findView(c, b)
                Mode.PAIR -> pairView(c)
                Mode.TRY -> tryView(c, b)
            }
        }

        private fun icon(c: Canvas, i: Icon, cx: Float, cy: Float, size: Float, color: Int) {
            pIcon.color = color
            i.draw(c, RectF(cx - size / 2, cy - size / 2, cx + size / 2, cy + size / 2), pIcon)
        }

        private fun row(c: Canvas, y: Float, on: Boolean) {
            if (!on) return
            r.set(left - 20f, y - 40f, right + 20f, y + 18f)
            pBar.color = Design.withAlpha(accent, 0.14f)
            c.drawRoundRect(r, 14f, 14f, pBar)
        }

        private fun hint(c: Canvas, res: Int) = c.drawText(context.getString(res), Design.W / 2, Design.H - Design.SAFE + 8f, pHint)

        private fun wrapped(c: Canvas, text: String, x: Float, y: Float, w: Float, size: Float, color: Int, center: Boolean = false) {
            pText.textSize = size; pText.color = color
            val l = StaticLayout.Builder.obtain(text, 0, text.length, pText, w.toInt())
                .setAlignment(if (center) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL).build()
            c.save(); c.translate(x, y); l.draw(c); c.restore()
        }

        private fun list(c: Canvas, b: Bt) {
            val out = context.getString(if (b.toSpeaker) R.string.bt_out_bt else R.string.bt_out_builtin)
            c.drawText("${context.getString(R.string.bt_sound_out)}: $out", left, 178f, pSub)
            val devs = b.devices()
            val probs = b.problems().map { it.substringBefore(':') }
            var y = 250f
            row(c, y, sel == 0)
            icon(c, Icon.BT, left + 22f, y - 12f, 44f, if (sel == 0) accent else Design.DIM)
            pLabel.color = if (sel == 0) Design.TEXT else Design.DIM
            c.drawText(context.getString(R.string.bt_add), left + 66f, y, pLabel)
            if (probs.isNotEmpty()) { pRight.color = warn; c.drawText(str("bt_prob_" + probs[0]).take(60), right, y, pRight) }
            val visible = 6
            val first = (sel - 1 - visible / 2).coerceIn(0, (devs.size + elsewhere().size - visible).coerceAtLeast(0))
            for ((i, d) in devs.withIndex().drop(first).take(visible)) {
                y = 250f + (i - first + 1) * 64f
                val on = sel == i + 1
                row(c, y, on)
                icon(c, iconOf(d.kind), left + 22f, y - 12f, 44f, if (d.connected) accent else Design.DIM)
                pLabel.color = if (on) Design.TEXT else Design.DIM
                c.drawText(d.name.take(36), left + 66f, y, pLabel)
                pRight.color = when { d.connected -> good; d.state?.startsWith("failed") == true -> Design.ALERT; else -> Design.DIM }
                c.drawText((when {
                    d.state == "waiting" -> R.string.bt_st_waiting
                    d.state == "bonding" || d.state?.startsWith("code:") == true -> R.string.bt_st_pairing
                    d.state == "connecting" -> R.string.bt_st_connecting
                    d.connected -> R.string.bt_st_connected
                    d.state?.startsWith("failed") == true -> R.string.conn_st_failed
                    d.onName != null -> 0
                    else -> R.string.bt_st_away
                }.let { if (it == 0) context.getString(R.string.bt_on_unit, onWhere(d)) else context.getString(it) }) + if (d.protected) " · " + context.getString(R.string.bt_protected) else "", right, y, pRight)
            }
            // The other projectors' devices, after this one's: name, state, and which projector.
            val others = elsewhere()
            val names = AgentService.instance?.connections?.projectors().orEmpty()
            for ((k, d) in others.withIndex()) {
                val i = devs.size + k
                if (i < first || i >= first + visible) continue
                y = 250f + (i - first + 1) * 64f
                val on = sel == i + 1
                row(c, y, on)
                icon(c, BtKind.of(d.kind)?.let { iconOf(it) } ?: Icon.BT, left + 22f, y - 12f, 44f, Design.DIM)
                pLabel.color = if (on) Design.TEXT else Design.DIM
                c.drawText(d.name.take(36), left + 66f, y, pLabel)
                val at = names[d.unit]
                pRight.color = at?.let { Design.wall(it.first) } ?: Design.DIM
                c.drawText(str(when (d.state.id) { "off" -> "bt_st_paired_off"; "failed" -> "conn_st_failed"; else -> "bt_st_" + d.state.id }) + "  ·  " +
                    (at?.let { "${it.first + 1} ${it.second}" } ?: d.unit), right, y, pRight)
            }
            if (devs.isEmpty() && others.isEmpty()) c.drawText(context.getString(R.string.bt_none), left + 66f, 314f, pSub)
            hint(c, R.string.bt_wall_hint_list)
        }

        private fun actionsView(c: Canvas) {
            val d = target ?: return
            c.drawText(d.name, left, 178f, pSub)
            for ((i, res) in actions().withIndex()) {
                val y = 260f + i * 64f
                row(c, y, sel == i)
                pLabel.color = if (sel == i) (if (res == R.string.bt_forget) Design.ALERT else Design.TEXT) else Design.DIM
                c.drawText(context.getString(res), left + 20f, y, pLabel)
            }
            hint(c, R.string.bt_wall_hint_list)
        }

        private fun kindView(c: Canvas) {
            c.drawText(context.getString(R.string.bt_what_sub), left, 178f, pSub)
            val w = 164f
            val gap = 22f
            val x0 = (Design.W - (kinds.size * w + (kinds.size - 1) * gap)) / 2
            for ((i, k) in kinds.withIndex()) {
                val x = x0 + i * (w + gap)
                val on = sel == i
                r.set(x, 270f, x + w, 270f + w)
                pBar.color = if (on) Design.withAlpha(accent, 0.16f) else Design.withAlpha(Design.TEXT, 0.04f)
                c.drawRoundRect(r, Design.CARD_RADIUS, Design.CARD_RADIUS, pBar)
                if (on) { pIcon.color = accent; c.drawRoundRect(r, Design.CARD_RADIUS, Design.CARD_RADIUS, pIcon) }
                icon(c, iconOf(k), x + w / 2, 270f + w / 2, 72f, if (on) accent else Design.DIM)
                pHint.color = if (on) Design.TEXT else Design.DIM
                c.drawText(context.getString(resources.getIdentifier("bt_kind_${k.id}", "string", packageName)), x + w / 2, 270f + w + 46f, pHint)
            }
            pHint.color = Design.DIM
            hint(c, R.string.bt_wall_hint_kind)
        }

        private fun findView(c: Canvas, b: Bt) {
            icon(c, iconOf(kind), left + 48f, 230f, 84f, accent)
            wrapped(c, str(kind.hintKey), left + 120f, 186f, right - left - 120f, Design.BODY + 2f, Design.TEXT)
            val list = found()
            if (sel >= list.size) sel = (list.size - 1).coerceAtLeast(0)
            val scanning = b.scanning
            var y = 360f
            if (list.isEmpty()) {
                val pulse = 0.5f + 0.5f * kotlin.math.sin(System.currentTimeMillis() / 300.0).toFloat()
                pBar.color = Design.withAlpha(accent, if (scanning) pulse else 0.2f)
                c.drawCircle(left + 16f, y - 12f, 10f, pBar)
                c.drawText(context.getString(R.string.bt_wall_listening), left + 46f, y, pSub)
            }
            for ((i, s) in list.withIndex().take(5)) {
                val on = sel == i
                row(c, y, on)
                icon(c, iconOf(s.kind), left + 22f, y - 12f, 44f, if (on) accent else Design.DIM)
                pLabel.color = if (on) Design.TEXT else Design.DIM
                c.drawText(s.name.take(34), left + 66f, y, pLabel)
                if (s.known) c.drawText(context.getString(R.string.bt_known), right - (if (s.rssi > -99) 70f else 0f), y, pRight)
                if (s.rssi > -99) {
                    val bars = if (s.rssi >= -60) 3 else if (s.rssi >= -75) 2 else 1
                    for (k in 1..3) {
                        pBar.color = if (k <= bars) good else Design.FAINT
                        c.drawRect(right - 60f + k * 14f, y - 4f * k - 8f, right - 52f + k * 14f, y, pBar)
                    }
                }
                y += 64f
            }
            hint(c, R.string.bt_wall_hint_find)
        }

        private fun pairView(c: Canvas) {
            val failed = pairState.startsWith("failed")
            val col = when { failed -> Design.ALERT; pairState == "connected" -> good; else -> accent }
            val cx = Design.W / 2
            icon(c, iconOf(target?.kind ?: kind), cx, 250f, 120f, col)
            c.drawText(pairName, cx, 370f, pCenter)
            val steps = listOf(R.string.bt_st_pairing, R.string.bt_st_connecting, R.string.bt_st_connected)
            val at = when (pairState) { "connected" -> 3; "connecting", "paired" -> 2; else -> 1 }
            // While a keyboard's code is up, the code takes the steps' place (the safe margin ends at 672).
            if (!pairState.startsWith("code:")) for ((i, res) in steps.withIndex()) {
                val y = 430f + i * 46f
                val done = i + 1 < at || at == 3
                val now = i + 1 == at && !failed && at < 3
                pBar.color = when { done -> good; now -> accent; else -> Design.FAINT }
                c.drawCircle(cx - 120f, y - 10f, 8f, pBar)
                pLabel.color = if (done || now) Design.TEXT else Design.DIM
                c.drawText(context.getString(res), cx - 96f, y, pLabel)
            }
            when {
                failed -> {
                    wrapped(c, pairState.removePrefix("failed:").trim(), Design.SAFE + 100f, 570f, Design.W - 2 * (Design.SAFE + 100f), Design.BODY, Design.ALERT, center = true)
                    hint(c, R.string.bt_wall_hint_retry)
                }
                // A keyboard's pairing code (keyboard plan KB1), typed on the keyboard, then Enter.
                pairState.startsWith("code:") -> {
                    val code = pairState.removePrefix("code:")
                    wrapped(c, context.getString(R.string.bt_wall_type_code), Design.SAFE + 100f, 410f, Design.W - 2 * (Design.SAFE + 100f), Design.BODY, Design.TEXT, center = true)
                    pBig.color = accent
                    c.drawText(code.toCharArray().joinToString(" "), cx, 590f, pBig)
                }
                pairState == "paired" -> {
                    val words = if ((target?.kind ?: kind) == BtKind.KEYBOARD) R.string.bt_paired_key else R.string.bt_paired_cycle
                    wrapped(c, context.getString(words), Design.SAFE + 100f, 570f, Design.W - 2 * (Design.SAFE + 100f), Design.BODY, warn, center = true)
                    hint(c, R.string.bt_wall_hint_retry)
                }
            }
        }

        private fun tryView(c: Canvas, b: Bt) {
            val t = target ?: return
            val cx = Design.W / 2
            icon(c, iconOf(t.kind), cx, 230f, 110f, good)
            c.drawText(context.getString(R.string.bt_ready, t.name), cx, 340f, pCenter)
            val (msg, big) = when (t.kind) {
                BtKind.SPEAKER, BtKind.HEADPHONES -> R.string.bt_try_speaker to ""
                BtKind.MIDI -> R.string.bt_try_midi to (b.lastNote?.takeIf { it.first == t.addr && b.lastNoteMs > startedMs }?.second?.let { noteName(it) } ?: "–")
                BtKind.HEADBAND -> R.string.bt_try_headband to ""
                else -> R.string.bt_try_other to ""
            }
            wrapped(c, context.getString(msg), Design.SAFE + 100f, 372f, Design.W - 2 * (Design.SAFE + 100f), Design.BODY + 2f, Design.TEXT, center = true)
            if (big.isNotEmpty()) { pBig.color = accent; c.drawText(big, cx, 560f, pBig) }
            hint(c, if (t.kind == BtKind.SPEAKER || t.kind == BtKind.HEADPHONES) R.string.bt_wall_hint_speaker else R.string.bt_wall_hint_done)
        }

        private fun noteName(n: Int) = listOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")[n % 12] + (n / 12 - 1)
    }
}
