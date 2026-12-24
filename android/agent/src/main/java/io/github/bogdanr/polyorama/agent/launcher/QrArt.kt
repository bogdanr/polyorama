package io.github.bogdanr.polyorama.agent.launcher

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import io.github.bogdanr.polyorama.core.setup.Qr

/** A projector's web address as a QR code: dark modules on a light square, what every phone camera reads. */
class QrArt {
    private var text: String? = null
    private var m: Array<BooleanArray>? = null
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    /** Draws [t] in the square at ([x], [y]), [size] wide, its quiet zone inside. */
    fun draw(c: Canvas, t: String, x: Float, y: Float, size: Float) {
        if (t != text) { text = t; m = runCatching { Qr.encode(t) }.getOrNull() }
        val q = m ?: return
        val s = size / (q.size + 8)
        fill.color = Color.WHITE
        r.set(x, y, x + size, y + size)
        c.drawRoundRect(r, 12f, 12f, fill)
        fill.color = Color.BLACK
        for (row in q.indices) {
            var a = 0
            while (a < q.size) { // runs, so no hairline of light shows between two dark modules
                if (!q[row][a]) { a++; continue }
                var b = a
                while (b < q.size && q[row][b]) b++
                c.drawRect(x + (a + 4) * s, y + (row + 4) * s, x + (b + 4) * s, y + (row + 5) * s + 0.5f, fill)
                a = b
            }
        }
    }
}
