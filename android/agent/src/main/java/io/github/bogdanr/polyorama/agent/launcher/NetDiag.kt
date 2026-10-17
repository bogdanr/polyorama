package io.github.bogdanr.polyorama.agent.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import io.github.bogdanr.polyorama.agent.NetMonitor
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.core.net.Cause
import io.github.bogdanr.polyorama.core.net.Incident
import io.github.bogdanr.polyorama.core.net.NetHealth
import io.github.bogdanr.polyorama.core.net.PeerState
import io.github.bogdanr.polyorama.core.net.SelfState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Words and numbers for the connection diagnosis (plan connection-diagnostics v1, phase 3), shared
 * by the corner hint, the full card, the menu's top line and the Status page.
 */
object NetText {
    /** 0:42, 12:05, 1:02:03. */
    fun dur(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        else String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }

    fun wall(ctx: Context, w: Int) = ctx.getString(R.string.net_wall, w + 1)

    fun cause(ctx: Context, c: Cause?): String? = when (c) {
        Cause.NETWORK -> ctx.getString(R.string.net_cause_network)
        Cause.REBOOT -> ctx.getString(R.string.net_cause_reboot)
        Cause.APP_RESTART -> ctx.getString(R.string.net_cause_app_restart)
        else -> null
    }

    /** The headline: (the wall it is about, drawn in its colour, or null) and the rest. */
    fun headline(ctx: Context, p: NetHealth.Problem): Pair<String?, String> = when (p.kind) {
        NetHealth.Kind.NO_WIFI -> null to ctx.getString(R.string.net_no_wifi)
        NetHealth.Kind.NO_IP -> null to ctx.getString(R.string.net_no_ip)
        NetHealth.Kind.NO_ROUTER -> null to ctx.getString(R.string.net_no_router)
        NetHealth.Kind.ISOLATED -> null to ctx.getString(R.string.net_isolated)
        NetHealth.Kind.SLOW -> null to ctx.getString(R.string.net_slow)
        NetHealth.Kind.PEER_LOST -> wall(ctx, p.wall) to " · " + ctx.getString(R.string.net_peer_lost, dur(p.forMs))
        NetHealth.Kind.PEER_SILENT -> wall(ctx, p.wall) to " · " + ctx.getString(R.string.net_peer_silent, dur(p.forMs))
        NetHealth.Kind.PEER_FROZEN -> wall(ctx, p.wall) to " · " + ctx.getString(R.string.net_peer_frozen)
        NetHealth.Kind.PEER_SLOW -> wall(ctx, p.wall) to " · " + ctx.getString(R.string.net_peer_slow)
        NetHealth.Kind.PEER_BACK -> wall(ctx, p.wall) to " · " + ctx.getString(R.string.net_back, dur(p.forMs)) +
            (cause(ctx, p.cause)?.let { " · $it" } ?: "")
    }

    fun headlineText(ctx: Context, p: NetHealth.Problem) = headline(ctx, p).let { (w, r) -> (w ?: "") + r }

    /** This wall's own link: `-67 dBm · 5 GHz` or `no Wi-Fi`. */
    fun link(ctx: Context, s: NetHealth.Snapshot): String {
        val l = s.link
        if (l == null || !l.connected || s.self == SelfState.NO_WIFI) return ctx.getString(R.string.net_n_no_wifi)
        return listOfNotNull(l.rssi?.let { "$it dBm" }, l.band).joinToString(" · ").ifEmpty { ctx.getString(R.string.net_k_wifi) }
    }

    /** `router 240 ms 15 %`, `router –` when it doesn't answer. */
    fun router(ctx: Context, s: NetHealth.Snapshot): String {
        val loss = s.gwLossPct
        val rtt = s.gwRttMs
        if (rtt == null || s.self == SelfState.NO_ROUTER || loss == 100) return ctx.getString(R.string.net_n_router_none)
        return ctx.getString(R.string.net_n_router, "$rtt ms" + (if (loss != null && loss > 0) " $loss %" else ""))
    }

    fun reached(s: NetHealth.Snapshot) = s.peers.count { it.state != PeerState.SILENT && it.state != PeerState.LOST && it.state != PeerState.UNKNOWN }

    /**
     * The numbers line, always shown with a problem (owner 2026-10-17: the remote may not work
     * then): `-67 dBm · 5 GHz · router 240 ms 15 % · walls 1/2`, plus the wall in question's own
     * numbers when they say more (commands failing, a slow link).
     */
    fun numbers(ctx: Context, s: NetHealth.Snapshot, p: NetHealth.Problem?): String {
        val parts = mutableListOf(link(ctx, s), router(ctx, s))
        if (s.peers.isNotEmpty()) parts += ctx.getString(R.string.net_n_walls, reached(s), s.peers.size)
        val pv = p?.let { q -> s.peers.firstOrNull { it.wall == q.wall } }
        if (pv != null && p.kind == NetHealth.Kind.PEER_FROZEN && pv.cmdFails > 0) parts += ctx.getString(R.string.net_n_fails, pv.cmdFails)
        if (pv != null && p.kind == NetHealth.Kind.PEER_SLOW) {
            val n = listOfNotNull(pv.rttMs?.let { "$it ms" }, pv.lossPct?.takeIf { it > 0 }?.let { "$it %" })
            if (n.isNotEmpty()) parts += "${pv.wall + 1}: " + n.joinToString(" ")
        }
        return parts.joinToString(" · ")
    }

    fun state(ctx: Context, st: PeerState): String = ctx.getString(when (st) {
        PeerState.OK -> R.string.net_st_ok
        PeerState.ASLEEP -> R.string.net_st_asleep
        PeerState.SLOW -> R.string.net_st_slow
        PeerState.FROZEN -> R.string.net_st_frozen
        PeerState.SILENT -> R.string.net_st_silent
        PeerState.LOST -> R.string.net_st_lost
        PeerState.UNKNOWN -> R.string.net_st_unknown
    })

    /** One line per peer for the Status page: `2 12 ms · 3 silent 0:42`. */
    fun links(ctx: Context, s: NetHealth.Snapshot): String = s.peers.joinToString("   ") { p ->
        "${p.wall + 1} " + when (p.state) {
            PeerState.OK -> listOfNotNull(p.rttMs?.let { "$it ms" }, p.lossPct?.takeIf { it > 0 }?.let { "$it %" }).joinToString(" ").ifEmpty { state(ctx, p.state) }
            PeerState.SILENT, PeerState.LOST -> state(ctx, p.state) + " " + dur(p.forMs)
            else -> state(ctx, p.state)
        }
    }.ifEmpty { "—" }

    /** An incident on the full card: `21:04  Wall 2  lost 1:12  rebooted`. */
    fun incident(ctx: Context, i: Incident, tz: String, nowShowMs: Long): String {
        val f = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = TimeZone.getTimeZone(tz) }
        val who = if (i.self) ctx.getString(R.string.net_full_this) else wall(ctx, i.wall)
        val what = when (i.kind) {
            SelfState.NO_WIFI.id -> ctx.getString(R.string.net_no_wifi)
            SelfState.NO_IP.id -> ctx.getString(R.string.net_no_ip)
            SelfState.NO_ROUTER.id -> ctx.getString(R.string.net_no_router)
            SelfState.ISOLATED.id -> ctx.getString(R.string.net_isolated)
            SelfState.SLOW.id -> ctx.getString(R.string.net_slow)
            else -> PeerState.values().firstOrNull { it.id == i.kind }?.let { state(ctx, it) } ?: i.kind
        }
        return listOfNotNull(f.format(Date(i.startMs)), who, "$what ${dur(i.durationMs(nowShowMs))}", cause(ctx, i.cause)).joinToString("  ·  ")
    }
}

/**
 * The connection hint and card (plan connection-diagnostics v1, 3.1-3.3), in a sub-panel window of
 * the launcher that exists only while there is something to show.
 *
 * Corner: no box. The menu's wall dots in each wall's colour (filled = fine, half and breathing =
 * slow, empty ring = gone) and two lines in the menu's type: the diagnosis, then the numbers. A
 * soft shadow under the text and an edgeless dark vignette in the corner keep it readable over a
 * bright picture; over black the vignette is black on black, i.e. invisible. Fades only.
 *
 * Full: the whole wall, for debug sessions: which wall, how long, every wall's state, this wall's
 * network, the last drops. OK hides it until the next drop.
 */
class NetDiagView(ctx: Context) : View(ctx) {
    /** What to draw; null = fade out. */
    class Model(val v: NetMonitor.View, val full: Boolean, val accentSelf: Int, val showMs: Long)

    /** Window size of the corner hint, in 1280x720 canvas px. */
    companion object {
        const val CW = 760f
        const val CH = 260f
        private const val FADE_MS = 600L
        private const val TEXT_DELAY_MS = 300L
        private const val SETTLE_MS = 120_000L
    }

    /** Called once the fade-out ended: the activity drops the window. */
    var onHidden: (() -> Unit)? = null

    private var model: Model? = null
    private var last: Model? = null
    private var shownAt = 0L
    private var hidingAt = -1L
    private var sig = ""
    private var sigAt = 0L
    private var settled = 1f

    private fun face(f: String) = Typeface.create(f, Typeface.NORMAL)
    private val shadow = Color.argb(220, 0, 0, 0)
    private val pHead = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = Design.BODY; typeface = face("sans-serif-light"); setShadowLayer(6f, 0f, 2f, shadow)
    }
    private val pNum = Paint(pHead)
    private val pDot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pVignette = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pBg = Paint()
    private val pTitle = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { textSize = Design.TITLE; typeface = face("sans-serif-light") }
    private val pK = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { textSize = Design.BODY; typeface = face("sans-serif-light"); color = Design.DIM }
    private val pV = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { textSize = Design.BODY; typeface = face("sans-serif"); color = Design.TEXT }
    private val pBig = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 96f; typeface = face("sans-serif-light"); textAlign = Paint.Align.RIGHT }
    private val pHint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = Design.BODY; typeface = face("sans-serif-light"); color = Design.DIM; textAlign = Paint.Align.CENTER }
    private var vignetteFor = ""

    val full get() = (model ?: last)?.full == true

    /** A new diagnosis (once a second). Starts the fade in or out as needed. */
    fun set(m: Model?) {
        val now = SystemClock.uptimeMillis()
        if (m == null) {
            if (model != null) { model = null; hidingAt = now; invalidate() }
            return
        }
        if (model == null) {
            // From nothing (or from a fade-out): dots first, then the text.
            if (hidingAt < 0 || last?.full != m.full) shownAt = now
            hidingAt = -1L
        }
        val s = m.v.snap
        val newSig = "${m.full}|${s.problem?.kind}|${s.problem?.wall}|" + s.peers.joinToString(",") { "${it.wall}${it.state}" } + "|${s.self}"
        if (newSig != sig) { sig = newSig; sigAt = now }
        model = m
        last = m
        invalidate()
    }

    private fun ease(t: Float) = t.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

    override fun onDraw(c: Canvas) {
        val m = model ?: last ?: return
        val now = SystemClock.uptimeMillis()
        var a = ease((now - shownAt) / FADE_MS.toFloat())
        if (hidingAt >= 0) {
            val out = 1f - ease((now - hidingAt) / FADE_MS.toFloat())
            a = minOf(a, out)
            if (out <= 0f) { last = null; hidingAt = -1L; onHidden?.invoke(); return }
        }
        val textA = ease((now - shownAt - TEXT_DELAY_MS) / FADE_MS.toFloat()).let { if (hidingAt >= 0) minOf(it, a) else it }
        // Settling (plan 3.2): no change for 2 min, the words step back; the dots stay.
        val target = if (now - sigAt > SETTLE_MS) 0.6f else 1f
        settled += (target - settled) * 0.1f
        if (Math.abs(target - settled) < 0.01f) settled = target
        val animating = a < 1f || textA < 1f || settled != target || hidingAt >= 0
        val breathing = if (m.full) drawFull(c, m, a) else drawCorner(c, m, a, textA * settled)
        if (animating) postInvalidateOnAnimation() else if (breathing) postInvalidateDelayed(80)
    }

    // ---- Corner ---------------------------------------------------------------------------------

    private fun drawCorner(c: Canvas, m: Model, a: Float, textA: Float): Boolean {
        val sx = width / CW
        c.save()
        c.scale(sx, sx)
        val right = m.v.corner.endsWith("r")
        val bottom = m.v.corner.startsWith("b")
        val w = CW
        val h = height / sx
        // Edgeless vignette from the corner, an ellipse that ends inside the window.
        val key = "$right$bottom${width}x$height"
        if (key != vignetteFor) {
            vignetteFor = key
            pVignette.shader = RadialGradient(0f, 0f, 1f,
                intArrayOf(Color.argb(115, 0, 0, 0), Color.argb(60, 0, 0, 0), Color.argb(0, 0, 0, 0)),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        }
        c.save()
        c.translate(if (right) w else 0f, if (bottom) h else 0f)
        c.scale(w * 0.96f, h * 0.96f)
        pVignette.alpha = (255 * a).toInt()
        c.drawCircle(0f, 0f, 1f, pVignette)
        c.restore()

        val s = m.v.snap
        val p = s.problem
        val dotsY = if (bottom) h - Design.SAFE - 104f else Design.SAFE + 66f
        val headY = if (bottom) h - Design.SAFE - 46f else Design.SAFE + 112f
        val numY = if (bottom) h - Design.SAFE - 8f else Design.SAFE + 150f
        val breathing = drawDots(c, s, if (right) w - Design.SAFE - 8f else Design.SAFE + 8f, dotsY, if (right) -1 else 1, a)
        if (p != null && textA > 0f) {
            val (who, rest) = NetText.headline(context, p)
            val head = Design.mix(Design.DIM, Design.TEXT, 0.4f)
            val wc = if (who != null) Design.accent(p.wall) else head
            val tw = (who?.let { pHead.measureText(it) } ?: 0f) + pHead.measureText(rest)
            var x = if (right) w - Design.SAFE - tw else Design.SAFE
            pHead.textAlign = Paint.Align.LEFT
            if (who != null) {
                pHead.color = Design.withAlpha(wc, textA)
                c.drawText(who, x, headY, pHead)
                x += pHead.measureText(who)
            }
            pHead.color = Design.withAlpha(head, textA)
            c.drawText(rest, x, headY, pHead)
            pNum.textAlign = if (right) Paint.Align.RIGHT else Paint.Align.LEFT
            pNum.color = Design.withAlpha(Design.DIM, textA)
            c.drawText(NetText.numbers(context, s, p), if (right) w - Design.SAFE else Design.SAFE, numY, pNum)
        }
        c.restore()
        return breathing
    }

    /**
     * One dot per wall, the menu's size and spacing, from [x0] in direction [dir]; returns whether
     * one breathes (needs redraws).
     */
    private fun drawDots(c: Canvas, s: NetHealth.Snapshot, x0: Float, y: Float, dir: Int, a: Float): Boolean {
        val walls = (s.peers.map { it.wall } + s.selfWall).distinct().sorted()
        if (walls.size < 2 && s.peers.isEmpty()) return false
        val order = if (dir < 0) walls.reversed() else walls
        val selfDown = s.self != SelfState.OK && s.self != SelfState.SLOW
        val breath = 0.5f + 0.5f * Math.sin(SystemClock.uptimeMillis() * 2 * Math.PI / 2400).toFloat()
        var breathing = false
        var x = x0
        for (w in order) {
            val col = Design.accent(w)
            val st = if (w == s.selfWall) null else s.peers.firstOrNull { it.wall == w }?.state
            pDot.clearShadowLayer()
            when {
                w == s.selfWall && selfDown -> ring(c, x, y, col, a)
                w == s.selfWall -> fill(c, x, y, col, 0.9f * a)
                selfDown -> ring(c, x, y, Design.FAINT, a)
                st == PeerState.SILENT || st == PeerState.LOST -> ring(c, x, y, col, a)
                st == PeerState.SLOW || st == PeerState.FROZEN -> {
                    breathing = true
                    ring(c, x, y, col, a)
                    pDot.style = Paint.Style.FILL
                    pDot.color = Design.withAlpha(col, (0.25f + 0.45f * breath) * a)
                    c.drawArc(x - 8f, y - 8f, x + 8f, y + 8f, 90f, 180f, true, pDot)
                }
                st == PeerState.ASLEEP || st == PeerState.UNKNOWN -> ring(c, x, y, Design.withAlpha(col, 0.35f), a)
                else -> fill(c, x, y, col, 0.5f * a)
            }
            x += dir * 28f
        }
        return breathing
    }

    private fun fill(c: Canvas, x: Float, y: Float, col: Int, a: Float) {
        pDot.style = Paint.Style.FILL
        pDot.color = Design.withAlpha(col, a)
        c.drawCircle(x, y, 8f, pDot)
    }

    private fun ring(c: Canvas, x: Float, y: Float, col: Int, a: Float) {
        pDot.style = Paint.Style.STROKE
        pDot.strokeWidth = 3f
        pDot.color = Design.withAlpha(col, Color.alpha(col) / 255f * a)
        c.drawCircle(x, y, 7f, pDot)
    }

    // ---- Full -----------------------------------------------------------------------------------

    private fun drawFull(c: Canvas, m: Model, a: Float): Boolean {
        c.save()
        c.scale(width / Design.W, height / Design.H)
        pBg.color = Design.withAlpha(Color.BLACK, 0.94f * a)
        c.drawRect(0f, 0f, Design.W, Design.H, pBg)
        val v = m.v
        val s = v.snap
        val p = s.problem
        val x = Design.SAFE + 40f
        val col2 = 700f
        val alpha = (255 * a).toInt()

        // Headline: which wall, what, how long.
        var tx = x
        if (p != null) {
            val (who, rest) = NetText.headline(context, p)
            if (who != null) {
                pTitle.color = Design.accent(p.wall); pTitle.alpha = alpha
                c.drawText(who, tx, 112f, pTitle)
                tx += pTitle.measureText(who)
            }
            pTitle.color = Design.TEXT; pTitle.alpha = alpha
            c.drawText(rest, tx, 112f, pTitle)
        }
        pDot.style = Paint.Style.FILL
        pDot.color = Design.withAlpha(if (p != null && p.wall != s.selfWall) Design.accent(p.wall) else m.accentSelf, a)
        c.drawRect(x, 132f, x + 56f, 136f, pDot)
        // This wall's number, as on the Status page: which card is on which wall.
        pBig.color = m.accentSelf; pBig.alpha = alpha
        c.drawText("${s.selfWall + 1}", Design.W - Design.SAFE - 40f, 128f, pBig)
        pK.alpha = alpha; pV.alpha = alpha
        if (v.preview) {
            pK.textAlign = Paint.Align.RIGHT
            c.drawText(context.getString(R.string.net_full_preview), Design.W - Design.SAFE - 40f, 166f, pK)
            pK.textAlign = Paint.Align.LEFT
        }

        // Every wall and how this wall hears it.
        c.drawText(context.getString(R.string.net_full_walls), x, 206f, pK)
        val rows = (s.peers.map { it.wall } + s.selfWall).distinct().sorted()
        val selfDown = s.self != SelfState.OK && s.self != SelfState.SLOW
        rows.forEachIndexed { i, w ->
            val y = 252f + i * 44f
            val col = Design.accent(w)
            val pv = s.peers.firstOrNull { it.wall == w }
            val name = v.names[w]?.takeIf { it.isNotEmpty() }
            val gone = (w == s.selfWall && selfDown) || pv?.state == PeerState.SILENT || pv?.state == PeerState.LOST || (w != s.selfWall && selfDown)
            if (gone) ring(c, x + 8f, y - 9f, col, a) else fill(c, x + 8f, y - 9f, col, if (w == s.selfWall) 0.9f * a else 0.6f * a)
            pV.color = Design.TEXT; pV.alpha = alpha
            c.drawText("${w + 1}" + (name?.let { "  $it" } ?: ""), x + 32f, y, pV)
            val st = when {
                w == s.selfWall -> if (s.self == SelfState.OK) context.getString(R.string.net_full_this) else NetText.headlineText(context, NetHealth.Problem(selfKind(s.self), w, "", s.selfForMs))
                pv == null -> ""
                pv.state == PeerState.SILENT || pv.state == PeerState.LOST -> NetText.state(context, pv.state) + " " + NetText.dur(pv.forMs)
                pv.state == PeerState.OK -> listOfNotNull(pv.rttMs?.let { "$it ms" }, pv.lossPct?.takeIf { it > 0 }?.let { "$it %" }).joinToString(" · ").ifEmpty { NetText.state(context, pv.state) }
                else -> NetText.state(context, pv.state) + (pv.rttMs?.let { " · $it ms" } ?: "") + (pv.lossPct?.takeIf { it > 0 }?.let { " · $it %" } ?: "")
            }
            pK.color = if (gone) col else Design.DIM; pK.alpha = alpha
            c.drawText(st, x + 300f, y, pK)
            pK.color = Design.DIM; pK.alpha = alpha
        }

        // This wall's own network.
        val l = s.link
        c.drawText(context.getString(R.string.net_full_this), col2, 206f, pK)
        val wifi = if (l == null || !l.connected) context.getString(R.string.net_n_no_wifi)
            else listOfNotNull(l.rssi?.let { "$it dBm" }, l.band, l.linkMbps?.let { "$it Mb/s" }, l.ssid).joinToString(" · ")
        val router = (l?.gateway?.let { "$it  " } ?: "") + NetText.router(context, s).removePrefix("router ").removePrefix("router")
        val lines = listOf(
            context.getString(R.string.net_k_wifi) to wifi,
            context.getString(R.string.net_k_router) to router.trim(),
            context.getString(R.string.net_k_address) to (l?.ip ?: "—"),
        )
        // Values never run past the safe area (long SSIDs, Romanian counters).
        fun fit(t: String, p: Paint, room: Float): String =
            if (p.measureText(t) <= room) t else t.take(p.breakText(t, true, room - p.measureText("…"), null)) + "…"
        val right = Design.W - Design.SAFE
        lines.forEachIndexed { i, (k, value) ->
            val y = 252f + i * 44f
            c.drawText(k, col2, y, pK)
            c.drawText(fit(value, pV, right - col2 - 130f), col2 + 130f, y, pV)
        }
        // Counters on their own line under the labels: the whole column width.
        val counts = context.getString(R.string.net_counts, s.counters.linkDrops + s.counters.peerDrops, s.counters.blips, s.counters.cmdFail)
        c.drawText(fit(counts, pK, right - col2), col2, 252f + lines.size * 44f, pK)

        // The last drops.
        c.drawText(context.getString(R.string.net_full_recent), col2, 452f, pK)
        val recent = (s.open + v.recent).take(5)
        if (recent.isEmpty()) c.drawText(context.getString(R.string.net_full_none), col2, 496f, pV)
        recent.forEachIndexed { i, inc ->
            pV.color = if (inc.open) Design.accent(if (inc.self) s.selfWall else inc.wall) else Design.TEXT; pV.alpha = alpha
            c.drawText(NetText.incident(context, inc, v.tz, m.showMs), col2, 496f + i * 40f, pV)
        }
        pV.color = Design.TEXT

        pHint.alpha = alpha
        c.drawText(context.getString(R.string.net_full_hint), Design.W / 2, Design.H - Design.SAFE + 8f, pHint)
        c.restore()
        return false
    }

    private fun selfKind(s: SelfState) = when (s) {
        SelfState.NO_WIFI -> NetHealth.Kind.NO_WIFI
        SelfState.NO_IP -> NetHealth.Kind.NO_IP
        SelfState.NO_ROUTER -> NetHealth.Kind.NO_ROUTER
        SelfState.ISOLATED -> NetHealth.Kind.ISOLATED
        else -> NetHealth.Kind.SLOW
    }
}
