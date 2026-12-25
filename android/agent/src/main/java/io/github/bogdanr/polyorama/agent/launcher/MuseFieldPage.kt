package io.github.bogdanr.polyorama.agent.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.core.muse.EegChannel
import io.github.bogdanr.polyorama.core.muse.FieldLines
import io.github.bogdanr.polyorama.core.muse.Fit
import io.github.bogdanr.polyorama.core.muse.MuseField
import io.github.bogdanr.polyorama.core.muse.MuseSnap
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Muse Live's Electric page (owner 2026-12-25): the mains field around the wearer, measured by the band
 * ([MuseField]). The head from above, in the lines of a field that bends around it: they lean as the head turns, there
 * are more of them the stronger it is, and their dashes swing to and fro as the 50 Hz do, slowed down. Below: µV, the
 * last minute, and what it means for the band. It shows the field's direction, never "the appliance is there".
 */
internal class MuseFieldPage(private val ctx: Context) {
    private fun text(size: Float, face: String, align: Paint.Align) = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; color = Design.TEXT; typeface = Typeface.create(face, Typeface.NORMAL); textAlign = align }
    private val pBig = text(Design.CLOCK, "sans-serif-thin", Paint.Align.LEFT)
    private val pBody = text(Design.BODY, "sans-serif-light", Paint.Align.LEFT)
    private val pRight = text(Design.BODY, "sans-serif-light", Paint.Align.RIGHT)
    private val pMid = text(Design.BODY, "sans-serif-light", Paint.Align.CENTER)
    private val pLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f; strokeCap = Paint.Cap.BUTT }
    private val pFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()
    private val r = RectF()

    /** One field line: its points [GRID] px apart along the field, and the step (0..3) of strength it comes in at. */
    private class Line(val pts: FloatArray, val tier: Int)
    private val lines: List<Line> = ArrayList<Line>().apply {
        for (i in -LINES..LINES) {
            val tier = when { i % 8 == 0 -> 0; i % 4 == 0 -> 1; i % 2 == 0 -> 2; else -> 3 }
            // half a step aside, so no line runs through the middle of the head
            for (p in FieldLines.line((i + 0.5) * GAP / HEAD, (REACH / HEAD).toDouble(), (GRID / HEAD).toDouble()))
                add(Line(FloatArray(p.size) { p[it] * HEAD }, tier))
        }
    }
    private val seg = FloatArray(4 * 4096)

    private var lean = 0f
    private var strength = 0f
    private var shown = 0.0
    private var openedAt = 0L

    fun opened(now: Long) { openedAt = now }

    fun draw(c: Canvas, s: MuseSnap, now: Long, dt: Float) {
        val level = s.fieldLevel
        val k = 1 - exp(-dt / 180f)
        strength += (MuseField.strength(level).toFloat() - strength) * k
        lean += (s.fieldLean.toFloat() - lean) * k
        if (!level.isNaN()) shown = if (shown == 0.0) level else shown + (level - shown) * (1 - exp(-dt / 250.0))
        field(c, now, !level.isNaN())
        head(c, s)
        if (level.isNaN()) { c.drawText(ctx.getString(R.string.muse_field_wear), Design.W / 2, 640f, pMid); return }
        val uv = if (shown < 10) "%.1f".format(shown) else "${shown.roundToInt()}"
        c.drawText(uv, Design.SAFE, 640f, pBig)
        c.drawText("µV", Design.SAFE + pBig.measureText(uv) + 12f, 640f, pBody)
        c.drawText(ctx.getString(R.string.muse_field_mains), Design.SAFE, 684f, pBody)
        val right = Design.W - Design.SAFE
        c.drawText(ctx.getString(when {
            shown > EegChannel.HUM_POOR_UV -> R.string.muse_field_strong
            shown > MuseField.CALM_UV -> R.string.muse_field_some
            shown > MuseField.QUIET_UV -> R.string.muse_field_little
            else -> R.string.muse_field_quiet
        }), right, 640f, pRight)
        if (!s.fieldLowest.isNaN()) c.drawText(ctx.getString(R.string.muse_field_lowest, minOf(s.fieldLowest, shown).roundToInt()), right, 684f, pRight)
        if (now - openedAt < HINT_MS) {
            pMid.alpha = (255 * ((HINT_MS - (now - openedAt)) / 600f).coerceIn(0f, 1f)).toInt()
            c.drawText(ctx.getString(R.string.muse_field_hint), Design.W / 2, 150f, pMid.also { back(c, it, ctx.getString(R.string.muse_field_hint), 150f) })
            pMid.alpha = 255
        }
        minute(c, s)
    }

    /** Black behind a line of text over the field. */
    private fun back(c: Canvas, p: Paint, t: String, y: Float) {
        val w = p.measureText(t) / 2 + 20f
        pFill.color = Color.BLACK; pFill.alpha = p.alpha; c.drawRect(Design.W / 2 - w, y - 34f, Design.W / 2 + w, y + 14f, pFill); pFill.alpha = 255
    }

    private fun field(c: Canvas, now: Long, on: Boolean) {
        if (!on) return
        c.save()
        c.clipRect(0f, TOP, Design.W, BOTTOM)
        c.translate(CX, CY)
        c.rotate(90f + 90f * lean)
        // the dashes swing about their place: the charges in the air go nowhere, 50 times a second (here about once)
        val shift = (sin(now % SWING_MS * 2 * PI / SWING_MS) * DASH_EVERY * 0.4).toFloat()
        val col = Design.mix(Design.accent(0), Design.accent(1), strength)
        for (tier in 0..3) {
            val a = if (tier == 0) 1f else ((strength - TIER_AT[tier]) / 0.15f).coerceIn(0f, 1f)
            if (a <= 0f) continue
            var n = 0
            pLine.color = col; pLine.alpha = (255 * a).toInt()
            for (l in lines) if (l.tier == tier) {
                val count = l.pts.size / 2
                // the piece on the far side of the head starts its dashes at the head: in step with x, not with its own start
                var x = Math.floor(((l.pts[0] - shift) / DASH_EVERY).toDouble()).toFloat() * DASH_EVERY + shift
                val end = l.pts[2 * (count - 1)]
                while (x < end) {
                    val from = maxOf(x, l.pts[0]); val to = minOf(x + DASH, end)
                    if (to > from + 1f) {
                        if (n + 4 > seg.size) { c.drawLines(seg, 0, n, pLine); n = 0 }
                        seg[n++] = from; seg[n++] = at(l.pts, count, from); seg[n++] = to; seg[n++] = at(l.pts, count, to)
                    }
                    x += DASH_EVERY
                }
            }
            if (n > 0) c.drawLines(seg, 0, n, pLine)
        }
        c.restore()
    }

    /** The line's y at [x] (its points are [GRID] apart in x). */
    private fun at(p: FloatArray, count: Int, x: Float): Float {
        val f = ((x - p[0]) / GRID).coerceIn(0f, count - 1.001f); val i = f.toInt()
        return p[2 * i + 1] + (p[2 * i + 3] - p[2 * i + 1]) * (f - i)
    }

    /** From above, nose up; each ear's dot grows with its own hum. */
    private fun head(c: Canvas, s: MuseSnap) {
        pFill.color = Color.BLACK
        c.drawCircle(CX, CY, HEAD, pFill)
        pLine.color = Design.TEXT; pLine.alpha = 255; pLine.strokeWidth = Design.STROKE
        c.drawCircle(CX, CY, HEAD, pLine)
        path.reset(); path.moveTo(CX - 18, CY - HEAD + 2); path.lineTo(CX, CY - HEAD - 24); path.lineTo(CX + 18, CY - HEAD + 2)
        pFill.color = Color.BLACK; c.drawPath(path, pFill); c.drawPath(path, pLine)
        for ((ch, side) in EARS) {
            val on = s.fit[ch] != Fit.OFF
            pFill.color = if (on) Design.mix(Design.accent(0), Design.accent(1), strength) else Design.FAINT
            c.drawCircle(CX + side * (HEAD - 8f), CY + 14f, if (on) 9f + 17f * MuseField.strength(s.hum[ch]).toFloat() else 8f, pFill)
        }
        pLine.strokeWidth = 3f
    }

    /** The last minute, on the scale of [MuseField.strength]. */
    private fun minute(c: Canvas, s: MuseSnap) {
        val left = 470f; val right = 810f; val top = 604f; val bottom = 684f
        path.reset(); var pen = false
        for (i in 0 until MuseField.HIST) {
            val v = s.fieldHist[(s.fieldHistPos + i) % MuseField.HIST]
            if (v.isNaN()) { pen = false; continue }
            val x = left + (right - left) * i / (MuseField.HIST - 1); val y = bottom - (bottom - top) * MuseField.strength(v).toFloat()
            if (pen) path.lineTo(x, y) else path.moveTo(x, y); pen = true
        }
        pLine.color = Design.mix(Design.accent(0), Design.accent(1), strength); pLine.alpha = 255
        c.drawPath(path, pLine)
    }

    private companion object {
        const val CX = Design.W / 2
        const val CY = 350f
        const val HEAD = 92f
        const val TOP = 112f
        const val BOTTOM = 586f
        const val LINES = 30
        const val GAP = 23f
        const val REACH = 700f
        const val GRID = 10f
        const val DASH = 16f
        const val DASH_EVERY = 34f
        const val SWING_MS = 1400L
        const val HINT_MS = 9000L
        val TIER_AT = floatArrayOf(0f, 0.12f, 0.38f, 0.65f)
        val EARS = listOf(0 to -1f, 3 to 1f)
    }
}
