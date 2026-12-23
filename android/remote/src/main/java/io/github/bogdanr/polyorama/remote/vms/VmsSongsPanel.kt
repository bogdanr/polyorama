package io.github.bogdanr.polyorama.remote.vms

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.InputFilter
import android.text.TextPaint
import android.text.TextUtils
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.ScrollView
import android.widget.Toast
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.remote.R

/**
 * The Songs page of the phone's VMS-1: a tile for every song, in its family's colour, with its name and tempo. A touch
 * plays it from the next bar (and starts the beat when it stands still), the tile filling up until it comes in. A long
 * touch: a copy, its name, the lock, the bin. First of all a tile that starts from zero, last the bin and the lesson.
 */
class VmsSongsPanel(private val a: Activity, private val engine: VmsEngine, private val lesson: () -> Unit) : ScrollView(a) {
    private val density = resources.displayMetrics.density
    private val tiles = Tiles()
    private var askedAt = 0L
    private var pulledAt = 0L
    /** The last list was answered; null: not asked yet. */
    @Volatile private var answered: Boolean? = null

    init { addView(tiles); isFillViewport = true; setBackgroundColor(Design.BLACK) }

    /** Often, while the page is on show. */
    fun tick() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - askedAt > ASK_MS) { askedAt = now; engine.songs?.refresh { answered = it; tiles.postInvalidate() } }
        if (now - pulledAt > PULL_MS) { pulledAt = now; engine.pull() }
        tiles.check()
    }

    /** Another instrument is played, or the page was just opened: the list is asked for at once. */
    fun anew() { askedAt = 0; answered = null; tiles.check(); scrollTo(0, 0) }

    private fun toast(text: String) = Toast.makeText(a, text, Toast.LENGTH_SHORT).show()

    private fun act(what: String, place: Int = -1, id: Int = 0, name: String = "", on: Boolean = false) {
        val b = engine.songs ?: return
        b.act(what, place, id, name, on) { bad ->
            a.runOnUiThread { if (!a.isFinishing) { if (bad != null) toast(bad.ifEmpty { a.getString(if (engine.room) R.string.vms_songs_no_answer else R.string.vms_songs_not_done) }); tiles.check() } }
        }
    }

    private fun play(s: SongRow) {
        val v = engine.vms
        if (s.place == v.songPlace && v.songQueued < 0) { if (v.clock.playing) menu(s) else v.play(true); return }
        v.songLoad(s.place)
        // (a touch on a song is to hear it)
        if (!v.clock.playing) v.play(true)
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    private fun menu(s: SongRow) {
        val here = s.place == engine.vms.songPlace
        val rows = ArrayList<Pair<String, () -> Unit>>()
        if (!here) rows.add(a.getString(R.string.vms_songs_load) to { play(s) })
        else rows.add(a.getString(R.string.vms_songs_back) to { act("back") })
        rows.add(a.getString(R.string.vms_songs_copy) to { act("copy", s.place) })
        rows.add(a.getString(R.string.vms_songs_rename) to { rename(s) })
        rows.add(a.getString(if (s.locked) R.string.vms_songs_unlock else R.string.vms_songs_lock) to { act("lock", s.place, on = !s.locked) })
        if (!here) rows.add(a.getString(R.string.vms_songs_bin) to { act("bin", s.place) })
        AlertDialog.Builder(a).setTitle(s.name).setItems(rows.map { it.first }.toTypedArray()) { _, i -> rows[i].second() }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun rename(s: SongRow) {
        val field = EditText(a).apply { setText(s.name); setSelection(s.name.length); isSingleLine = true; filters = arrayOf(InputFilter.LengthFilter(40)) }
        AlertDialog.Builder(a).setTitle(R.string.vms_songs_rename).setView(field)
            .setPositiveButton(android.R.string.ok) { _, _ -> val name = field.text.toString().trim(); if (name.isNotEmpty() && name != s.name) act("rename", s.place, name = name) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun binned() {
        val bin = engine.songs?.bin ?: return
        AlertDialog.Builder(a).setTitle(R.string.vms_songs_bin_hint)
            .setItems(bin.map { it.name.ifEmpty { "–" } }.toTypedArray()) { _, i -> act("restore", id = bin[i].id) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private inner class Tiles : View(a) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * density }
        private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif", Typeface.NORMAL) }
        private val box = RectF()
        private var list: List<SongRow> = emptyList()
        private var binCount = 0
        private var seen = ""
        private var pressed = -1
        private val gap = 8f * density
        private val cols get() = if (width > 560 * density) 4 else 2
        private val tileH = 76f * density
        private val headH = 26f * density
        private val count get() = 1 + list.size + (if (binCount > 0) 1 else 0) + 1

        private val gestures = GestureDetector(a, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean { pressed = at(e.x, e.y); invalidate(); return true }
            override fun onSingleTapUp(e: MotionEvent): Boolean { touch(at(e.x, e.y)); return true }
            override fun onLongPress(e: MotionEvent) { songAt(at(e.x, e.y))?.let { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); menu(it) } }
        })

        /** Drawn again only when something it shows changed, or while a song waits for its bar. */
        fun check() {
            val b = engine.songs
            list = b?.songs?.sortedBy { it.place } ?: emptyList(); binCount = b?.bin?.size ?: 0
            val v = engine.vms
            val key = list.joinToString("|") { "${it.place} ${it.name} ${it.tempo} ${it.locked} ${it.colour}" } + "/$binCount ${v.songPlace} ${v.songQueued} ${v.clock.playing} $answered ${engine.room} ${engine.linked}"
            if (key != seen) { seen = key; requestLayout(); invalidate() } else if (v.songQueued >= 0) invalidate()
        }

        override fun onMeasure(w: Int, h: Int) {
            val width = MeasureSpec.getSize(w); val c = if (width > 560 * density) 4 else 2
            val rows = (count + c - 1) / c
            setMeasuredDimension(width, maxOf((headH + rows * (tileH + gap) + gap).toInt(), MeasureSpec.getSize(h).takeIf { MeasureSpec.getMode(h) == MeasureSpec.EXACTLY } ?: 0))
        }

        private fun place(i: Int) {
            val w = (width - gap * (cols + 1)) / cols
            val x = gap + (i % cols) * (w + gap); val y = headH + (i / cols) * (tileH + gap)
            box.set(x, y, x + w, y + tileH)
        }

        private fun at(x: Float, y: Float): Int { for (i in 0 until count) { place(i); if (box.contains(x, y)) return i }; return -1 }
        private fun songAt(i: Int): SongRow? = list.getOrNull(i - 1)

        private fun touch(i: Int) {
            val s = songAt(i)
            when {
                i < 0 -> Unit
                s != null -> play(s)
                i == 0 -> act("clear")
                binCount > 0 && i == list.size + 1 -> binned()
                else -> lesson()
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            gestures.onTouchEvent(e)
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) { pressed = -1; invalidate() }
            return true
        }

        private fun write(c: Canvas, text: String, x: Float, y: Float, size: Float, color: Int, most: Float) {
            ink.textSize = size * density; ink.color = color
            c.drawText(TextUtils.ellipsize(text, ink, most, TextUtils.TruncateAt.END).toString(), x, y, ink)
        }

        override fun onDraw(canvas: Canvas) {
            val v = engine.vms
            val head = when {
                answered == false -> a.getString(R.string.vms_songs_no_answer)
                engine.room -> a.getString(R.string.vms_songs_walls)
                else -> a.getString(R.string.vms_songs_phone)
            }
            write(canvas, head, gap + 4 * density, 17f * density, 13f, SOFT, width - 2 * gap)
            val r = 10f * density
            for (i in 0 until count) {
                place(i)
                val s = songAt(i)
                val inset = 12f * density; val room = box.width() - 2 * inset
                if (s == null) {
                    edge.color = if (i == 0) Design.TEXT else Design.DIM
                    if (i == pressed) { fill.color = Design.FAINT; canvas.drawRoundRect(box, r, r, fill) }
                    canvas.drawRoundRect(box, r, r, edge)
                    val text = when { i == 0 -> "+  " + a.getString(R.string.vms_songs_new); binCount > 0 && i == list.size + 1 -> a.getString(R.string.vms_songs_bin_title) + " ($binCount)"; else -> "?  " + a.getString(R.string.vms_lesson) }
                    write(canvas, text, box.left + inset, box.centerY() + 6f * density, 17f, if (i == 0) Design.TEXT else SOFT, room)
                    continue
                }
                val col = Design.accent(s.colour)
                val queued = s.place == v.songQueued
                val playing = s.place == v.songPlace && !queued
                if (playing) { fill.color = col; canvas.drawRoundRect(box, r, r, fill) }
                else if (i == pressed) { fill.color = Design.mix(Design.BLACK, col, 0.35f); canvas.drawRoundRect(box, r, r, fill) }
                if (queued) {
                    canvas.save(); canvas.clipRect(box.left, box.top, box.left + box.width() * (1f - v.barLeft().toFloat()), box.bottom)
                    fill.color = Design.mix(Design.BLACK, col, 0.55f); canvas.drawRoundRect(box, r, r, fill); canvas.restore()
                }
                edge.color = col; canvas.drawRoundRect(box, r, r, edge)
                val dark = if (playing) Design.BLACK else Design.TEXT
                write(canvas, s.name, box.left + inset, box.top + 30f * density, 19f, dark, room)
                write(canvas, "${s.tempo} bpm", box.left + inset, box.bottom - 13f * density, 14f, if (playing) Design.BLACK else SOFT, room)
                if (s.locked) lock(canvas, box.right - inset - 6f * density, box.bottom - 18f * density, if (playing) Design.BLACK else col)
            }
            if (v.songQueued >= 0) postInvalidateOnAnimation()
        }

        private fun lock(c: Canvas, x: Float, y: Float, color: Int) {
            val u = density
            fill.color = color; c.drawRoundRect(x - 6 * u, y - 1 * u, x + 6 * u, y + 8 * u, 2 * u, 2 * u, fill)
            edge.color = color; c.drawArc(x - 4 * u, y - 7 * u, x + 4 * u, y + 4 * u, 180f, 180f, false, edge)
        }
    }

    companion object {
        private const val ASK_MS = 2000L
        private const val PULL_MS = 15_000L
        /** A word that is not the main one, still easy to read in the hand. */
        val SOFT = Design.mix(Design.TEXT, Design.BLACK, 0.3f)
    }
}
