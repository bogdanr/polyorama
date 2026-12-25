package io.github.bogdanr.polyorama.agent.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.os.SystemClock
import android.view.KeyEvent
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.core.muse.FerroRing
import io.github.bogdanr.polyorama.core.muse.MuseProfile
import io.github.bogdanr.polyorama.core.muse.MuseProfiles
import io.github.bogdanr.polyorama.core.muse.MuseRelax
import io.github.bogdanr.polyorama.core.muse.MuseSession
import io.github.bogdanr.polyorama.core.muse.MuseSnap
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import kotlin.math.abs
import kotlin.math.min

/**
 * "Who is it?" for the Muse apps (Muse plan v2): the profiles across the wall (at most five in view),
 * each with its colour ring, name and one quiet line from [sub]; Guest last (never saved). Picked
 * with the D-pad or the phone (◀ ▶, OK) or hands-free ([MusePicker]: tilt the head, clench the jaw).
 * With [withLength], ▼ reaches the profile's session length (◀ ▶ change it, saved at once).
 */
class MuseWho(
    private val ctx: Context,
    val app: String,
    private val title: Int,
    private val withLength: Boolean,
    private val sub: (MuseProfile, List<MuseSession>) -> String,
) {
    var items = listOf<MuseProfile>(); private set
    private var book = MuseProfiles.Book()
    private var sessions = mapOf<String, List<MuseSession>>()
    private val picker = MusePicker(1)
    private var row = 0
    private var lengthAt = 0L
    private var lookAt = 0L
    private var picked = false
    private val qr = QrArt()
    private var urlAt = 0L
    private var url: String? = null

    private val pTitle = text(Design.TITLE, Design.TEXT)
    private val pName = text(Design.LABEL, Design.DIM)
    private val pSmall = text(Design.BODY, Design.DIM)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = Design.STROKE
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()

    val selected get() = items[picker.index.coerceIn(0, items.size - 1)]
    val hasProfiles get() = book.profiles.isNotEmpty()

    /** Sessions of [p] in this app, oldest first. */
    fun history(p: MuseProfile) = sessions[p.id].orEmpty()

    /** Reads the profiles again (the phone may have changed them); keeps the selection when it can. */
    fun load() {
        val keep = items.getOrNull(picker.index)?.id
        val store = AgentService.instance?.muse?.profiles
        book = store?.book() ?: MuseProfiles.Book()
        items = book.profiles + GUEST
        sessions = store?.sessions(app = app).orEmpty().groupBy { it.profile }
        picker.count = items.size
        picker.index = items.indexOfFirst { it.id == (keep ?: book.last) }.takeIf { it >= 0 }
            ?: items.indexOfFirst { it.id == book.last }.takeIf { it >= 0 } ?: 0
        if (selected.id == MuseProfiles.GUEST) row = 0
    }

    fun select(id: String): MuseProfile? {
        val i = items.indexOfFirst { it.id == id }
        if (i < 0) return null
        picker.index = i
        return items[i]
    }

    /** A key on the pick screen; true when used. OK picks ([take] then returns the profile). */
    fun key(k: Int): Boolean {
        when (k) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val d = if (k == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                when (row) { 0 -> picker.move(d); 1 -> cycleLength(d); else -> cycleLook() }
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> if (withLength && selected.id != MuseProfiles.GUEST) row = minOf(row + 1, 2)
            KeyEvent.KEYCODE_DPAD_UP -> row = maxOf(row - 1, 0)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> picked = true
            else -> return false
        }
        return true
    }

    /** The profile just picked (by OK or a clench), once; it becomes the last used. */
    fun take(): MuseProfile? {
        if (!picked) return null
        picked = false; row = 0
        AgentService.instance?.muse?.profiles?.used(selected.id)
        return selected
    }

    private fun cycleLength(d: Int) {
        val p = selected
        if (p.id == MuseProfiles.GUEST) return
        val ls = MuseRelax.Length.entries
        val next = ls[Math.floorMod(ls.indexOf(p.length) + d, ls.size)]
        try {
            AgentService.instance?.muse?.profiles?.change { MuseProfiles.update(it, p.id) { q -> q.copy(length = next) } }
        } catch (_: MuseProfiles.Refused) { return }
        load()
        lengthAt = SystemClock.elapsedRealtime()
    }

    private fun cycleLook() {
        val p = selected
        if (p.id == MuseProfiles.GUEST) return
        val ls = FerroRing.Look.entries
        val next = ls[(ls.indexOf(p.look) + 1) % ls.size]
        try {
            AgentService.instance?.muse?.profiles?.change { MuseProfiles.update(it, p.id) { q -> q.copy(look = next) } }
        } catch (_: MuseProfiles.Refused) { return }
        load()
        lookAt = SystemClock.elapsedRealtime()
    }

    /** One frame of the pick screen; [snap] drives the hands-free picker, [hint] is the bottom line. */
    fun draw(c: Canvas, snap: MuseSnap, dt: Float, hint: String?) {
        if (picker.update(snap, dt)) picked = true
        val now = SystemClock.elapsedRealtime()
        followBook()
        c.drawText(ctx.getString(title), Design.W / 2, 150f, pTitle)
        val n = items.size
        val shown = min(n, 5)
        val first = (picker.index - shown / 2).coerceIn(0, n - shown)
        val span = (Design.W - 2 * Design.SAFE) / shown
        for (k in 0 until shown) {
            val i = first + k
            val p = items[i]
            val x = Design.SAFE + span * (k + 0.5f)
            val sel = i == picker.index
            val col = if (p.id == MuseProfiles.GUEST) Design.TEXT else Design.accent(p.accent)
            // a small ring: the person's colour, filled by a clench building up
            line.strokeWidth = Design.STROKE
            line.color = if (sel) col else Design.FAINT
            c.drawCircle(x, 300f, 30f, line)
            if (sel && picker.press > 0f) {
                fill.color = col; fill.alpha = (255 * picker.press).toInt()
                c.drawCircle(x, 300f, 30f * picker.press, fill)
                fill.alpha = 255
            }
            // a tilt building up: the chevron on that side lights
            if (sel && picker.tilt != 0f) {
                line.color = Design.TEXT; line.alpha = (255 * abs(picker.tilt)).toInt()
                val dx = if (picker.tilt > 0) 1 else -1
                path.reset(); path.moveTo(x + dx * 52f, 284f); path.lineTo(x + dx * 66f, 300f); path.lineTo(x + dx * 52f, 316f)
                c.drawPath(path, line); line.alpha = 255
            }
            pName.color = if (sel) Design.TEXT else Design.DIM
            val name = if (p.id == MuseProfiles.GUEST) ctx.getString(R.string.relax_guest) else p.name
            c.drawText(ellipsize(name, span - 24, pName), x, 378f, pName)
            pSmall.color = Design.DIM
            val line2 = if (p.id == MuseProfiles.GUEST) ctx.getString(R.string.relax_guest_hint) else sub(p, history(p))
            c.drawText(ellipsize(line2, span - 12, pSmall), x, 420f, pSmall)
        }
        val p = selected
        if (withLength && p.id != MuseProfiles.GUEST) {
            val lit = row == 1 || now - lengthAt < 1500
            pSmall.color = if (lit) Design.TEXT else Design.DIM
            val s = lengthLabel(p.length)
            c.drawText(if (row == 1) "‹  $s  ›" else s, Design.W / 2, 540f, pSmall)
            pSmall.color = if (row == 2 || now - lookAt < 1500) Design.TEXT else Design.DIM
            val l = ctx.getString(R.string.relax_look, ctx.getString(if (p.look == FerroRing.Look.INK) R.string.relax_look_ink else R.string.relax_look_ferro))
            c.drawText(if (row == 2) "‹  $l  ›" else l, Design.W / 2, 586f, pSmall)
        }
        pSmall.color = Design.TEXT
        if (!withLength && book.profiles.size < MuseProfiles.MAX) scan(c, now)
        c.drawText(hint ?: ctx.getString(R.string.relax_pick_hint),
            Design.W / 2, Design.H - Design.SAFE + 8, pSmall)
    }

    /** A code for the phone: this projector's people page. The name shows up here as soon as it is added. */
    private fun scan(c: Canvas, now: Long) {
        if (urlAt == 0L || now - urlAt > 2_000) {
            urlAt = now
            url = AgentService.instance?.ipv4()?.let { "http://$it:${AgentService.PORT}/#/room/muse?me" } // at most 42 bytes (Qr.MAX)
        }
        val u = url ?: return
        val s = ctx.getString(R.string.relax_scan_name)
        val x = (Design.W - QR_SIZE - 28f - pSmall.measureText(s)) / 2
        qr.draw(c, u, x, 448f, QR_SIZE)
        pSmall.textAlign = Paint.Align.LEFT
        c.drawText(s, x + QR_SIZE + 28f, 448f + QR_SIZE / 2 + 9f, pSmall)
        pSmall.textAlign = Paint.Align.CENTER
    }

    /** The phone changed the people while this screen is up: read them again; somebody just added is selected. */
    private fun followBook() {
        val b = AgentService.instance?.muse?.profiles?.book() ?: return
        if (b === book) return
        val known = book.profiles.map { it.id }
        load()
        b.profiles.lastOrNull { it.id !in known }?.let { select(it.id) }
    }

    /** "today", "yesterday", a weekday this week, else "3 Nov". */
    fun day(ms: Long): String {
        val a = Calendar.getInstance().apply { timeInMillis = ms }
        val b = Calendar.getInstance()
        fun key(x: Calendar) = x.get(Calendar.YEAR) * 400 + x.get(Calendar.DAY_OF_YEAR)
        return when (key(b) - key(a)) {
            0 -> ctx.getString(R.string.relax_today)
            1 -> ctx.getString(R.string.relax_yesterday)
            in 2..6 -> SimpleDateFormat("EEEE", L10n.locale(ctx)).format(Date(ms))
            else -> SimpleDateFormat("d MMM", L10n.locale(ctx)).format(Date(ms))
        }
    }

    private fun lengthLabel(l: MuseRelax.Length) =
        if (l == MuseRelax.Length.ADAPTIVE) ctx.getString(R.string.relax_length_adaptive, (MuseRelax.CAP_S / 60).toInt())
        else ctx.getString(R.string.relax_length_fixed, l.minutes)

    private fun ellipsize(s: String, w: Float, p: Paint): String {
        if (p.measureText(s) <= w) return s
        var t = s
        while (t.length > 1 && p.measureText("$t…") > w) t = t.dropLast(1)
        return "$t…"
    }

    private fun text(size: Float, color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size; this.color = color; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); textAlign = Paint.Align.CENTER
    }

    companion object {
        private const val QR_SIZE = 184f
        val GUEST = MuseProfile(MuseProfiles.GUEST, "Guest", 0)
    }
}
