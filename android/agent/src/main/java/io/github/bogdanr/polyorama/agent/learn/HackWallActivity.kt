package io.github.bogdanr.polyorama.agent.learn

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.HomeActivity
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.launcher.L10n
import io.github.bogdanr.polyorama.agent.launcher.Lang
import io.github.bogdanr.polyorama.agent.photos.ImmichService.Out
import io.github.bogdanr.polyorama.core.learn.hack.HackWire
import kotlin.math.sin
import kotlin.random.Random

/**
 * Agentul T (plan hacker v1) on a wall that is not the mission's: Umbra's red static and message, then what the agent
 * does to this wall (its name lit when listed, a ping arriving with its real time, the agent's shell, ACCES PERMIS in
 * the agent's colour). Driven by the mission's wall ([HackRoom], `POST /api/learn/hack/wall`); lets go by itself when
 * not held for [HackWire.LEASE_MS]. Keys: any key here (Back) closes it on this wall only.
 * Polyorama look: crisp light on black, Umbra in [Design.ALERT], the agent in their accent; nothing full-screen flashes.
 */
class HackWallActivity : Activity() {
    lateinit var view: HackWallView

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base, Lang.RO))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = HackWallView(this, intent.getStringExtra(EXTRA_FROM).orEmpty(), intent.getIntExtra(EXTRA_ACCENT, 0)) { finish() }
        setContentView(view)
        current = this
    }

    // Umbra's picture holds the lamp: the room's scene may have none for this surface (it went dark 20 s in, 2026-12-12).
    override fun onResume() {
        super.onResume()
        AgentService.instance?.lamp?.holdPicture(true)
    }

    override fun onPause() {
        AgentService.instance?.lamp?.holdPicture(false)
        super.onPause()
    }

    override fun onDestroy() {
        if (current === this) current = null
        // Lit for the mission and untouched since: dark again, as it was.
        val s = AgentService.instance
        if (litForMission && current == null && s != null) {
            litForMission = false
            if (s.lamp.reason == "on: $LIT_FOR") AgentLog.add("hack: back to dark: ${s.lamp.off("Agentul T let go", manual = false)}")
        }
        super.onDestroy()
    }

    override fun onStop() {
        super.onStop()
        if (!isFinishing) finish()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) { finish(); return true }
        return super.onKeyDown(keyCode, event)
    }

    companion object {
        const val EXTRA_FROM = "from"
        const val EXTRA_ACCENT = "accent"

        @Volatile var current: HackWallActivity? = null
            private set

        /** The lamp's reason when the mission lit this wall: still that at the end = nobody used it, it goes dark again. */
        private const val LIT_FOR = "Agentul T"
        @Volatile private var litForMission = false

        /**
         * `POST /api/learn/hack/wall?do=<HackWire>&from=<unit>[&accent=&ms=&text=&name=]` from the mission's wall.
         * `open` asks first whether this wall is free (awake, nobody typing or learning here, and lit with its launcher
         * or a scene in front): else `busy`, and the mission goes on without it. A wall that is only dark (lamp off,
         * Android awake) is lit for the mission and goes dark again when Umbra lets go (owner 2026-12-12: "poate să-i
         * aprindă pe toți pe care ai ceva ce să afișezi"); nobody was watching it, so whatever is under its black screen waits.
         */
        fun handle(svc: AgentService, word: HackWire?, sender: String?, q: Map<String, String>): Out {
            val w = word ?: return Out(400, Json.of("error" to "do=" + HackWire.entries.joinToString("|") { it.word }))
            val from = sender?.takeIf { it.isNotEmpty() } ?: return Out(400, Json.of("error" to "from="))
            val cur = current
            if (w == HackWire.OPEN) {
                val accent = q["accent"]?.toIntOrNull()?.coerceIn(0, 5) ?: 0
                if (cur != null) { cur.runOnUiThread { cur.view.reset(from, accent) }; return Out(200, Json.of("ok" to true)) }
                val dark = svc.lamp.off
                val why = when {
                    !svc.power.interactive -> "standby"
                    TypingActivity.current != null || LearnActivity.current != null -> "someone is learning here"
                    !dark && HomeActivity.current == null -> "an app is in front"
                    else -> null
                }
                if (why != null) return Out(200, Json.of("ok" to false, "result" to "busy: $why"))
                if (dark) {
                    AgentLog.add("hack: this dark wall lights for the mission: ${svc.lamp.on(LIT_FOR)}")
                    litForMission = true
                }
                return try {
                    svc.startActivity(Intent(svc, HackWallActivity::class.java).putExtra(EXTRA_FROM, from).putExtra(EXTRA_ACCENT, accent)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    AgentLog.add("hack: Umbra holds this wall (mission on ${from.take(8)})")
                    Out(200, Json.of("ok" to true))
                } catch (e: Exception) {
                    Out(200, Json.of("ok" to false, "result" to "busy: ${e.javaClass.simpleName}"))
                }
            }
            // Every other word only for the mission that holds this wall.
            if (cur == null || cur.view.from != from) return Out(200, Json.of("ok" to false, "result" to "not held by $from"))
            cur.runOnUiThread { if (w == HackWire.END) cur.finish() else cur.view.event(w, q) }
            return Out(200, Json.of("ok" to true))
        }
    }
}

@SuppressLint("ViewConstructor")
class HackWallView(private val act: Context, var from: String, private var accentIdx: Int, private val close: () -> Unit) : View(act) {
    private val kit = WallKit()
    private val mono = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE; textSize = 40f }
    private val rnd = Random(SystemClock.elapsedRealtime())
    private var failures = 0

    private val accent get() = Design.accent(accentIdx)
    private val red = Design.ALERT
    private val myName = "perete-${(AgentService.instance?.cluster?.prefs?.wall ?: 0) + 1}"

    internal var openAt = SystemClock.elapsedRealtime()
    private var heldAt = openAt
    internal var nameAt = 0L
    internal var pulseAt = 0L
    internal var pulseMs = 0L
    internal var shell: List<String> = emptyList()
    private var shellAt = 0L
    internal var freedAt = 0L
    internal var agent = ""

    /** Umbra's glyph rain: columns of red characters falling slowly (crisp, sparse). */
    private class Drop(var x: Float, var y: Float, val speed: Float, val len: Int, val chars: CharArray)
    private val drops = List(26) { newDrop(true) }

    init { setBackgroundColor(Color.BLACK) }

    private fun newDrop(anywhere: Boolean): Drop {
        val n = 4 + rnd.nextInt(7)
        return Drop(Design.SAFE + rnd.nextFloat() * (Design.W - 2 * Design.SAFE), if (anywhere) rnd.nextFloat() * Design.H else -n * 34f,
            40f + rnd.nextFloat() * 80f, n, CharArray(n) { GLYPHS[rnd.nextInt(GLYPHS.length)] })
    }

    fun reset(f: String, a: Int) { from = f; accentIdx = a; openAt = SystemClock.elapsedRealtime(); heldAt = openAt; freedAt = 0; shell = emptyList(); nameAt = 0; pulseAt = 0 }

    fun event(w: HackWire, q: Map<String, String>) {
        val now = SystemClock.elapsedRealtime()
        heldAt = now
        when (w) {
            HackWire.NAME -> nameAt = now
            HackWire.PULSE -> { pulseAt = now; pulseMs = q["ms"]?.toLongOrNull() ?: 0 }
            HackWire.SHELL -> { shell = q["text"].orEmpty().split('\n').takeLast(6); shellAt = now }
            HackWire.FREED -> { freedAt = now; agent = q["name"].orEmpty() }
            else -> {}
        }
    }

    override fun onDraw(c: Canvas) {
        try {
            frame(c)
            failures = 0
        } catch (e: Exception) {
            CrashLog.caught("hack wall", e)
            if (++failures >= 5) { close(); return }
        }
        postInvalidateOnAnimation()
    }

    internal var lastT = 0L

    internal fun frame(c: Canvas) {
        val now = SystemClock.elapsedRealtime()
        if (now - heldAt > HackWire.LEASE_MS) { AgentLog.add("hack: not held, this wall lets go"); close(); return }
        val dt = if (lastT == 0L) 0f else ((now - lastT).coerceAtMost(100)) / 1000f
        lastT = now
        c.save()
        c.scale(width / Design.W, height / Design.H)
        c.drawColor(Color.BLACK)
        val freed = freedAt > 0
        val f = if (freed) WallKit.ease((now - freedAt) / 900f) else 0f
        // Umbra's rain, fading out once freed.
        if (f < 1f) rain(c, dt, (if (shell.isNotEmpty()) 0.35f else 1f) * (1 - f))
        // The name or a ping takes the middle for a moment: Umbra's message steps aside.
        val busy = (nameAt > 0 && now - nameAt < NAME_MS) || (pulseAt > 0 && now - pulseAt < PULSE_MS)
        when {
            freed -> freedScreen(c, now)
            shell.isNotEmpty() -> shellScreen(c, now)
            busy -> label(c, "$myName · " + act.getString(R.string.hack_locked), red)
            else -> umbraScreen(c, now)
        }
        if (nameAt > 0 && now - nameAt < NAME_MS) nameFlash(c, now)
        if (pulseAt > 0 && now - pulseAt < PULSE_MS) pulse(c, now)
        c.restore()
    }

    private fun rain(c: Canvas, dt: Float, a: Float) {
        mono.textSize = 30f
        mono.textAlign = Paint.Align.CENTER
        for ((i, d) in drops.withIndex()) {
            d.y += d.speed * dt
            if (d.y - d.len * 34f > Design.H) drops[i].let { nd -> val n = newDrop(false); nd.x = n.x; nd.y = n.y }
            for (k in 0 until d.len) {
                val y = d.y - k * 34f
                if (y < 0 || y > Design.H) continue
                mono.color = Design.withAlpha(if (k == 0) Color.WHITE else red, a * (if (k == 0) 0.9f else 0.75f * (1 - k.toFloat() / d.len)))
                if (rnd.nextInt(40) == 0) d.chars[k] = GLYPHS[rnd.nextInt(GLYPHS.length)]
                c.drawText(d.chars[k].toString(), d.x, y, mono)
            }
        }
    }

    /** Umbra's message, typed in, and the wall's state. */
    private fun umbraScreen(c: Canvas, now: Long) {
        val msg = act.getString(R.string.hack_umbra_holds)
        val n = ((now - openAt) / 70).toInt().coerceIn(0, msg.length)
        // a black plate behind the text so it reads over the rain
        kit.fill.color = Color.BLACK
        c.drawRect(Design.SAFE, 250f, Design.W - Design.SAFE, 470f, kit.fill)
        mono.textAlign = Paint.Align.CENTER
        mono.textSize = 52f
        mono.color = red
        c.drawText(msg.substring(0, n) + if ((now / 450) % 2 == 0L) "▌" else " ", Design.W / 2, 340f, mono)
        if (n == msg.length) {
            mono.textSize = 36f
            c.drawText("— Umbra", Design.W / 2, 410f, mono)
        }
        label(c, "$myName · " + act.getString(R.string.hack_locked), red)
    }

    /** The agent is in: their session, large, on this wall. */
    private fun shellScreen(c: Canvas, now: Long) {
        kit.fill.color = Color.BLACK
        c.drawRect(Design.SAFE - 16f, 150f, Design.W - Design.SAFE + 16f, 560f, kit.fill)
        kit.line.strokeWidth = 3f; kit.line.color = accent
        c.drawRoundRect(Design.SAFE - 16f, 150f, Design.W - Design.SAFE + 16f, 560f, 18f, 18f, kit.line)
        mono.textAlign = Paint.Align.LEFT
        mono.textSize = 40f
        var y = 220f
        for ((i, l) in shell.withIndex()) {
            mono.color = if (i == shell.size - 1) Color.WHITE else Design.LIT
            c.drawText(l, Design.SAFE + 10f, y, mono)
            y += 62f
        }
        label(c, "$myName · " + act.getString(R.string.hack_agent_here), accent)
    }

    /** ACCES PERMIS: a scan line, the brackets, the words; then the wall stays the agent's. */
    private fun freedScreen(c: Canvas, now: Long) {
        val t = now - freedAt
        val scanY = Design.H * (t / 700f)
        if (t < 900) {
            kit.line.strokeWidth = Design.STROKE; kit.line.color = accent
            c.drawLine(0f, scanY, Design.W, scanY, kit.line)
            for (k in 1..4) { kit.line.strokeWidth = 3f; kit.line.color = Design.withAlpha(accent, 0.5f - k * 0.1f); c.drawLine(0f, scanY - k * 12f, Design.W, scanY - k * 12f, kit.line) }
        }
        val a = WallKit.ease((t - 300) / 500f)
        if (a <= 0f) return
        brackets(c, 300f, 180f, 980f, 540f, Design.withAlpha(accent, a))
        kit.title.color = Design.withAlpha(Color.WHITE, a)
        kit.title.textSize = 92f
        kit.title.letterSpacing = 0.08f
        c.drawText(act.getString(R.string.hack_access), Design.W / 2, 360f, kit.title)
        kit.title.letterSpacing = 0f
        kit.title.textSize = Design.TITLE
        kit.line.strokeWidth = Design.STROKE; kit.line.color = Design.withAlpha(accent, a)
        c.drawLine(420f, 400f, 860f, 400f, kit.line)
        kit.msg.color = Design.withAlpha(accent, a)
        c.drawText(if (agent.isNotEmpty()) act.getString(R.string.hack_freed_by, agent) else act.getString(R.string.hack_freed), Design.W / 2, 470f, kit.msg)
        label(c, myName, Design.withAlpha(accent, a))
    }

    /** The wall's name, big, for a moment (it was just listed). */
    private fun nameFlash(c: Canvas, now: Long) {
        val t = (now - nameAt).toFloat() / NAME_MS
        val a = if (t < 0.15f) t / 0.15f else 1 - ((t - 0.15f) / 0.85f).coerceIn(0f, 1f)
        kit.fill.color = Design.withAlpha(Color.BLACK, 0.85f * a)
        c.drawRect(340f, 230f, 940f, 500f, kit.fill)
        kit.line.strokeWidth = Design.STROKE; kit.line.color = Design.withAlpha(Color.WHITE, a)
        c.drawRoundRect(340f, 230f, 940f, 500f, 24f, 24f, kit.line)
        mono.textAlign = Paint.Align.CENTER
        mono.textSize = 96f
        mono.color = Design.withAlpha(Color.WHITE, a)
        c.drawText(myName, Design.W / 2, 400f, mono)
    }

    /** A ping arriving: a dot flies in from the side, a ring bursts, the real time shows. */
    private fun pulse(c: Canvas, now: Long) {
        val t = (now - pulseAt).toFloat()
        val cx = Design.W / 2; val cy = Design.H / 2
        if (t < 500) {
            val e = WallKit.ease(t / 500f)
            kit.fill.color = accent
            c.drawCircle(-20f + (cx + 20f) * e, cy, 14f, kit.fill)
            kit.line.strokeWidth = 3f; kit.line.color = Design.withAlpha(accent, 0.6f)
            c.drawLine(0f, cy, -20f + (cx + 20f) * e, cy, kit.line)
        } else {
            val k = ((t - 500) / 900f).coerceIn(0f, 1f)
            for (r in 0..2) {
                val kk = (k - r * 0.15f).coerceIn(0f, 1f)
                if (kk <= 0f) continue
                kit.line.strokeWidth = Design.STROKE; kit.line.color = Design.withAlpha(accent, 1 - kk)
                c.drawCircle(cx, cy, 20f + 260f * WallKit.ease(kk), kit.line)
            }
            kit.fill.color = accent
            c.drawCircle(cx, cy, 14f, kit.fill)
            mono.textAlign = Paint.Align.CENTER; mono.textSize = 44f
            val ms = act.getString(R.string.hack_ping_answer, pulseMs)
            plate(c, ms, cx, cy + 110f)
            mono.color = Color.WHITE
            c.drawText(ms, cx, cy + 110f, mono)
        }
    }

    private fun label(c: Canvas, s: String, color: Int) {
        mono.textAlign = Paint.Align.LEFT; mono.textSize = 32f
        plate(c, s, Design.SAFE, Design.H - Design.SAFE)
        mono.color = color
        c.drawText(s, Design.SAFE, Design.H - Design.SAFE, mono)
    }

    /** A black plate behind [s] as [mono] will draw it at ([x], [y]): words read over the rain (seen on p4 2026-12-12). */
    private fun plate(c: Canvas, s: String, x: Float, y: Float) {
        val w = mono.measureText(s)
        val l = when (mono.textAlign) { Paint.Align.CENTER -> x - w / 2; Paint.Align.RIGHT -> x - w; else -> x }
        val fm = mono.fontMetrics
        kit.fill.color = Color.BLACK
        c.drawRect(l - 16f, y + fm.ascent - 10f, l + w + 16f, y + fm.descent + 10f, kit.fill)
    }

    private fun brackets(c: Canvas, l: Float, t: Float, r: Float, b: Float, color: Int) {
        kit.line.strokeWidth = Design.STROKE; kit.line.color = color
        val n = 46f
        c.drawLine(l, t, l + n, t, kit.line); c.drawLine(l, t, l, t + n, kit.line)
        c.drawLine(r, t, r - n, t, kit.line); c.drawLine(r, t, r, t + n, kit.line)
        c.drawLine(l, b, l + n, b, kit.line); c.drawLine(l, b, l, b - n, kit.line)
        c.drawLine(r, b, r - n, b, kit.line); c.drawLine(r, b, r, b - n, kit.line)
    }

    companion object {
        const val NAME_MS = 1800L
        const val PULSE_MS = 2600L
        const val GLYPHS = "0123456789ABCDEF<>/#{}=*+"

        /**
         * `GET /api/learn/hack/preview?state=umbra|name|pulse|shell|freed[&accent=]`: this wall's screen in that state, as a
         * PNG, drawn off screen (nothing shows, the lamp is not touched): to look at the design with every lamp off.
         */
        fun preview(ctx: Context, state: String, accent: Int): ByteArray {
            val v = HackWallView(ctx, "preview", accent) {}
            val now = SystemClock.elapsedRealtime()
            v.openAt = now - 10_000
            when (state) {
                "name" -> v.nameAt = now - 400
                "pulse" -> { v.pulseAt = now - 900; v.pulseMs = 4 }
                "shell" -> { v.shell = listOf("perete-5: ssh perete-1", "parola pentru perete-1: •••••"); v.shellAt = now }
                "freed" -> { v.freedAt = now - 1500; v.agent = "Ana" }
            }
            val bmp = android.graphics.Bitmap.createBitmap(1280, 720, android.graphics.Bitmap.Config.ARGB_8888)
            v.layout(0, 0, 1280, 720)
            // A few frames so the rain has moved.
            repeat(3) { v.lastT = now - 60; v.frame(Canvas(bmp)) }
            val out = java.io.ByteArrayOutputStream()
            bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            return out.toByteArray()
        }
    }
}
