package io.github.bogdanr.polyorama.agent.adult

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.adult.NightLog
import io.github.bogdanr.polyorama.core.adult.Phase

/**
 * The night's picture (adult-muse plan v1, 12): crisp light on black, no text. Time runs left to
 * right; the Crescendo level is a ribbon coloured by phase (build amber, peak magenta, afterglow
 * violet, rest blue); her heart rate a thin line (only when the band was there); touches dots on a
 * base line; the voice a faint band along the bottom; each peak one solid disc with a ring.
 */
object AfterglowArt {
    private fun phaseColor(p: Phase) = when (p) {
        Phase.BUILD -> Design.accent(1)
        Phase.PEAK -> Design.accent(2)
        Phase.AFTERGLOW -> Design.accent(4)
        Phase.REST -> Design.accent(5)
    }

    fun render(samples: List<NightLog.Sample>, withBand: Boolean, w: Int = Design.W.toInt(), h: Int = Design.H.toInt()): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Design.BLACK)
        if (samples.size < 2) return bmp
        val k = w / Design.W
        val m = Design.SAFE * k
        val left = m; val right = w - m
        val voiceH = 40f * k
        val baseY = h - m - voiceH - 24f * k // the touch line
        val top = m
        val levelBottom = baseY - 24f * k
        val n = samples.size
        fun x(i: Int) = left + (right - left) * i / (n - 1).toFloat()
        fun ly(v: Float) = levelBottom - (levelBottom - top) * v.coerceIn(0f, 1f)

        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        // Voice: thin bars along the bottom.
        fill.color = Design.FAINT
        val step = maxOf(1, n / 320)
        for (i in 0 until n step step) {
            var v = 0f
            for (j in i until minOf(n, i + step)) v = maxOf(v, samples[j].voice)
            if (v < 0.03f) continue
            val bx = x(i)
            c.drawRect(bx, h - m - voiceH * v, bx + maxOf(2f * k, (right - left) / n * step - 1f), h - m, fill)
        }

        // The touch line and its dots.
        p.color = Design.FAINT; p.strokeWidth = Design.STROKE * k
        c.drawLine(left, baseY, right, baseY, p)
        fill.color = Design.accent(0)
        var was = false
        for (i in 0 until n) {
            val t = samples[i].touch
            if (t && !was) c.drawCircle(x(i), baseY, 7f * k, fill)
            was = t
        }

        // Her heart rate, scaled to the night's own range.
        if (withBand) {
            val rates = samples.map { it.bpm }.filter { it.isFinite() }
            if (rates.size >= 2) {
                val lo = rates.min() - 5f; val hi = rates.max() + 5f
                val path = Path(); var open = false
                for (i in 0 until n) {
                    val b = samples[i].bpm
                    if (!b.isFinite()) { open = false; continue }
                    val y = levelBottom - (levelBottom - top) * (b - lo) / (hi - lo)
                    if (!open) { path.moveTo(x(i), y); open = true } else path.lineTo(x(i), y)
                }
                p.color = Design.DIM; p.strokeWidth = 3f * k
                c.drawPath(path, p)
            }
        }

        // The level ribbon, one run per phase.
        p.strokeWidth = 8f * k
        var i0 = 0
        while (i0 < n - 1) {
            val ph = samples[i0].phase
            var i1 = i0
            while (i1 < n - 1 && samples[i1 + 1].phase == ph) i1++
            val path = Path()
            path.moveTo(x(i0), ly(samples[i0].level))
            for (i in i0 + 1..minOf(n - 1, i1 + 1)) path.lineTo(x(i), ly(samples[i].level))
            p.color = phaseColor(ph)
            c.drawPath(path, p)
            i0 = i1 + 1
        }

        // Each peak: a solid disc and a ring where it began.
        var prev = Phase.REST
        for (i in 0 until n) {
            val ph = samples[i].phase
            if (ph == Phase.PEAK && prev != Phase.PEAK) {
                fill.color = Design.accent(2)
                c.drawCircle(x(i), ly(samples[i].level), 18f * k, fill)
                p.color = Design.accent(2); p.strokeWidth = Design.STROKE * k
                c.drawCircle(x(i), ly(samples[i].level), 34f * k, p)
            }
            prev = ph
        }
        return bmp
    }
}
