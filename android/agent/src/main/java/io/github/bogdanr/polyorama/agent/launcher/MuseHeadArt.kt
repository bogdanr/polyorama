package io.github.bogdanr.polyorama.agent.launcher

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import io.github.bogdanr.polyorama.core.muse.MuseHead

/** Puts [MuseHead] on a canvas: the one head of every Muse screen. Worked out again only when it moved. */
internal class MuseHeadArt {
    val head = MuseHead()
    private var drawnAt = 0L
    private val ink = Path(); private val band = Path(); private val muscle = Path(); private val body = Path()
    private val opening = Array(2) { Path() }; private val iris = Array(2) { Path() }; private val pupil = Array(2) { Path() }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    /** See [MuseHead.draw]; [beat] 0..1 lights the pulse sensor in [heart] (null = no pulse found), [electrode] colours each dot (null = the reader draws it). */
    fun draw(c: Canvas, x: Float, y: Float, px: Float, pitch: Double = 0.0, roll: Double = 0.0, yaw: Double = 0.0, fromAbove: Boolean = false,
             heart: Int? = null, beat: Float = 0f, electrode: ((Int) -> Int)? = null) {
        val h = head
        val now = android.os.SystemClock.uptimeMillis(); h.frameMs = (now - drawnAt).coerceAtMost(1000).toFloat(); drawnAt = now
        if (h.draw(x, y, px, pitch, roll, yaw, fromAbove)) {
            ink.of(h.ink); band.of(h.band); band.more(h.pod); muscle.of(h.muscle); body.of(h.body)
            for (e in 0..1) if (h.eyeOpen[e]) { opening[e].of(h.opening[e]); iris[e].of(h.iris[e]); pupil[e].of(h.pupil[e]) }
        }
        fill.color = Design.TEXT; c.drawPath(ink, fill)
        if (fromAbove) { fill.color = Color.BLACK; c.drawPath(body, fill) }
        for (e in 0..1) if (h.eyeOpen[e]) {
            c.save(); c.clipPath(opening[e])
            fill.color = Design.TEXT; c.drawPath(iris[e], fill); fill.color = Color.BLACK; c.drawPath(pupil[e], fill)
            c.restore()
        }
        fill.color = Design.accent(5); c.drawPath(band, fill)
        val work = maxOf(h.clench, h.brows) // the muscles at work light up: jaw or forehead
        if (work > 0.05f) { fill.color = Design.withAlpha(Design.accent(1), work); c.drawPath(muscle, fill) }
        if (heart != null && h.podSeen) { fill.color = heart; c.drawCircle(h.podX, h.podY, h.electrodeR * (0.6f + 0.9f * beat), fill) }
        if (electrode != null) for (e in 0..3) if (h.electrodeSeen[e]) { fill.color = electrode(e); c.drawCircle(h.electrodes[2 * e], h.electrodes[2 * e + 1], h.electrodeR, fill) }
    }

    private fun Path.of(s: MuseHead.Shape) { rewind(); more(s) }

    private fun Path.more(s: MuseHead.Shape) {
        var i = 0
        for (k in 0 until s.pieces) {
            moveTo(s.xy[2 * i], s.xy[2 * i + 1]); i++
            while (i < s.ends[k]) { lineTo(s.xy[2 * i], s.xy[2 * i + 1]); i++ }
            close()
        }
    }
}
