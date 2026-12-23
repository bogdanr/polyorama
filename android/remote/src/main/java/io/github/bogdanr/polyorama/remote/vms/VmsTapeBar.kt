package io.github.bogdanr.polyorama.remote.vms

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.sampler.PadMode
import io.github.bogdanr.polyorama.core.sampler.SamplerEngine.Edit
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.remote.R

/**
 * The tape machine's keys under the tape: play and stop, begin here and end here (where the head is), backwards, how it
 * plays (once, while held, round and round), the pitch, and the whole take again. The tape and its marks themselves are
 * moved with a finger on the picture.
 */
class VmsTapeBar(ctx: Context, private val vms: () -> VmsInstrument) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.2f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val word = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif", Typeface.NORMAL); textAlign = Paint.Align.CENTER }
    private val box = RectF()
    private val path = Path()
    private var down = -1
    private var turning = false
    private var tuneX = 0f
    private var tuned = false
    private var shown = ""

    private val pad get() = vms().let { it.sampler.pads[it.padCell] }

    /** Drawn again when the pad in hand, or what these keys say of it, changed. */
    fun check() {
        val p = pad
        val k = "${p.index} ${p.full} ${p.cut.mode} ${p.cut.reverse} ${Math.round(p.tune)}"
        if (k == shown) return
        if (shown.substringBefore(' ') != "${p.index}") turning = false
        shown = k; invalidate()
    }

    /** A touch on the tape itself is this key too. */
    fun play() {
        val round = pad.cut.mode != PadMode.ONCE
        if (round && turning) vms().sampleEdit(Edit.STOP) else vms().sampleEdit(Edit.PLAY, 100)
        turning = round && !turning
        invalidate()
    }

    private fun cell(i: Int) { val g = 5f * d; val w = (width - g) / KEYS; box.set(g + i * w, 4f * d, (i + 1) * w, height - 4f * d) }

    override fun onDraw(c: Canvas) {
        val p = pad
        for (i in 0 until KEYS) {
            cell(i)
            val lit = (i == REVERSE && p.cut.reverse) || (i == PLAY && turning)
            stroke.color = if (lit || i == down) Design.TEXT else Design.DIM
            if (i == down) { fill.color = Design.FAINT; c.drawRoundRect(box, 8 * d, 8 * d, fill) }
            c.drawRoundRect(box, 8 * d, 8 * d, stroke)
            val ink = if (p.full) Design.TEXT else Design.DIM
            stroke.color = ink; fill.color = ink
            val tall = box.height() > 44 * d
            // (low and wide, a phone on its side: the word stands beside the sign)
            val beside = !tall && box.width() > 84 * d
            val x = if (beside) box.left + 20f * d else box.centerX()
            val y = if (tall) box.top + box.height() * 0.38f else box.centerY(); val s = 7f * d
            when (i) {
                PLAY -> if (turning) c.drawRect(x - s, y - s, x + s, y + s, fill) else { path.rewind(); path.moveTo(x - s * 0.8f, y - s); path.lineTo(x + s, y); path.lineTo(x - s * 0.8f, y + s); path.close(); c.drawPath(path, fill) }
                // (a mark, and the side of it that stays)
                BEGIN -> { c.drawLine(x - s, y - s, x - s, y + s, stroke); arrow(c, x + s, y, x - s * 0.5f) }
                END -> { c.drawLine(x + s, y - s, x + s, y + s, stroke); arrow(c, x - s, y, x + s * 0.5f) }
                REVERSE -> { arrow(c, x + s * 1.2f, y, x - s * 1.2f) }
                MODE -> when (p.cut.mode) {
                    PadMode.ONCE -> { word.textSize = 17f * d; word.color = ink; c.drawText("1\u00d7", x, y + 6f * d, word) }
                    PadMode.HELD -> { c.drawLine(x - s * 1.2f, y + s * 0.8f, x + s * 1.2f, y + s * 0.8f, stroke); c.drawCircle(x, y - s * 0.3f, s * 0.6f, fill) }
                    PadMode.LOOP -> { c.drawArc(x - s, y - s, x + s, y + s, -50f, 290f, false, stroke); path.rewind(); path.moveTo(x - s * 0.1f, y - s * 1.5f); path.lineTo(x + s * 0.75f, y - s * 0.75f); path.lineTo(x - s * 0.15f, y - s * 0.3f); c.drawPath(path, stroke) }
                }
                TUNE -> { word.textSize = 17f * d; word.color = ink; val t = Math.round(p.tune); c.drawText(if (t > 0) "+$t" else "$t", x, y + 6f * d, word) }
                WHOLE -> { c.drawLine(x - s * 1.3f, y - s, x - s * 1.3f, y + s, stroke); c.drawLine(x + s * 1.3f, y - s, x + s * 1.3f, y + s, stroke); c.drawLine(x - s * 1.3f, y, x + s * 1.3f, y, stroke) }
            }
            if (tall || beside) {
                word.textSize = 10.5f * d; word.color = if (p.full) VmsSongsPanel.SOFT else Design.DIM
                val t = resources.getString(when (i) {
                    PLAY -> if (turning) R.string.vms_tape_stop else R.string.vms_tape_play; BEGIN -> R.string.vms_tape_begin; END -> R.string.vms_tape_end; REVERSE -> R.string.vms_tape_reverse
                    MODE -> when (p.cut.mode) { PadMode.ONCE -> R.string.vms_tape_once; PadMode.HELD -> R.string.vms_tape_held; PadMode.LOOP -> R.string.vms_tape_loop }
                    TUNE -> R.string.vms_tape_pitch; else -> R.string.vms_tape_whole
                })
                val room = if (beside) box.width() - 40 * d else box.width() - 4 * d
                val w = word.measureText(t); if (w > room) word.textSize *= room / w
                if (beside) c.drawText(t, box.left + 36f * d + room / 2, y + 4f * d, word) else c.drawText(t, x, box.bottom - 7f * d, word)
            }
        }
    }

    private fun arrow(c: Canvas, x0: Float, y: Float, x1: Float) { val s = 4.5f * d; val k = if (x1 > x0) -1 else 1; c.drawLine(x0, y, x1, y, stroke); c.drawLine(x1, y, x1 + k * s, y - s, stroke); c.drawLine(x1, y, x1 + k * s, y + s, stroke) }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val i = (e.x / width * KEYS).toInt().coerceIn(0, KEYS - 1)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { down = i; tuneX = e.x; tuned = false; if (i == PLAY && pad.full) play() }
            // the pitch goes with the finger, a semitone at a time
            MotionEvent.ACTION_MOVE -> if (down == TUNE) { val n = ((e.x - tuneX) / (14f * d)).toInt(); if (n != 0) { tuneX += n * 14f * d; tuned = true; vms().sampleEdit(Edit.TUNE, n * 100) } }
            MotionEvent.ACTION_UP -> {
                if (i == down && pad.full) when (i) {
                    BEGIN -> vms().sampleEdit(Edit.START_HERE); END -> vms().sampleEdit(Edit.END_HERE)
                    REVERSE -> vms().sampleEdit(Edit.REVERSE); MODE -> { turning = false; vms().sampleEdit(Edit.MODE) }
                    // (touched, not dragged: up on its right half, down on its left)
                    TUNE -> if (!tuned) { cell(i); vms().sampleEdit(Edit.TUNE, if (e.x >= box.centerX()) 100 else -100) }
                    WHOLE -> vms().sampleEdit(Edit.WHOLE)
                }
                down = -1
            }
            MotionEvent.ACTION_CANCEL -> down = -1
        }
        invalidate()
        return true
    }

    private companion object { const val KEYS = 7; const val PLAY = 0; const val BEGIN = 1; const val END = 2; const val REVERSE = 3; const val MODE = 4; const val TUNE = 5; const val WHOLE = 6 }
}
