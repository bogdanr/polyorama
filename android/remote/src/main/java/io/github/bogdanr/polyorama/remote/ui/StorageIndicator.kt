package io.github.bogdanr.polyorama.remote.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.util.Locale

/** Small read-only indicator for the selected projector, never the phone's own disk. */
class StorageIndicator(ctx: Context) : LinearLayout(ctx) {
    var refresh: (() -> Unit)? = null
    private val tick = object : Runnable {
        override fun run() { if (isAttachedToWindow) { refresh?.invoke(); postDelayed(this, 15000) } }
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); post(tick) }
    override fun onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow() }
    private val caption = TextView(ctx).apply { textSize = 12f; setTextColor(0xffa4aab5.toInt()) }
    private val legend = TextView(ctx).apply { textSize = 11f; setTextColor(0xffa4aab5.toInt()) }
    private var values = emptyList<Long>()
    private var total = 0L
    private var colors = listOf(0xff63c9c2.toInt(), 0xff7899c8.toInt(), 0xff777d88.toInt(), 0xff292e38.toInt())
    private val bar = object : View(ctx) {
        private val p = Paint()
        override fun onDraw(c: Canvas) {
            var x = 0f
            values.forEachIndexed { i, n ->
                val end = x + width * n.toFloat() / total.coerceAtLeast(1)
                p.color = colors[i]; c.drawRect(x, 0f, end, height.toFloat(), p); x = end
            }
        }
    }
    private val ro = ctx.resources.configuration.locales[0].language == "ro"
    private fun size(n: Long) = if (n >= 1073741824) String.format(Locale.US, "%.1f GB", n / 1073741824.0) else "${n / 1048576} MB"
    init {
        orientation = VERTICAL
        addView(caption)
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, T.dp(ctx, 6f)).apply { topMargin = T.dp(ctx, 8f); bottomMargin = T.dp(ctx, 8f) })
        addView(legend)
        show(null)
    }
    fun show(storage: JSONObject?) {
        val b = storage?.optJSONObject("breakdown")
        val full = b?.optString("status") == "ok"
        total = if (full) b!!.optLong("total_bytes") else (storage?.optLong("total_mb") ?: 0) * 1048576
        val free = if (full) b!!.optLong("free_bytes") else (storage?.optLong("free_mb") ?: 0) * 1048576
        val labels = if (ro) listOf("Polyorama", "Alte aplicații", "Sistem și altele", "Liber") else listOf("Polyorama", "Other apps", "OS & other", "Free")
        colors = if (full) listOf(0xff63c9c2.toInt(), 0xff7899c8.toInt(), 0xff777d88.toInt(), 0xff292e38.toInt()) else listOf(0xff7899c8.toInt(), 0xff292e38.toInt())
        values = if (full) listOf(b!!.optLong("polyorama_bytes"), b.optLong("other_apps_bytes"), b.optLong("os_other_bytes"), free) else listOf(total - free, free)
        caption.text = if (total > 0) "${size(free)} ${labels[3]} / ${size(total)}" else if (ro) "Stocare indisponibilă" else "Storage unavailable"
        legend.text = if (full) values.mapIndexed { i, n -> "${labels[i]} ${size(n)}" }.joinToString(" · ") else if (ro) "Detaliere indisponibilă" else "Breakdown unavailable"
        if (full && System.currentTimeMillis() - b!!.optLong("sampled_ms") > 120000) legend.append(if (ro) " · Ultima măsurare" else " · Last known storage")
        contentDescription = "${caption.text}. ${legend.text}"
        bar.invalidate()
    }
}
