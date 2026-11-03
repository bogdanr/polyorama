package io.github.bogdanr.polyorama.agent.launcher

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader

/**
 * The launcher card's body (menu plan v6, launcher plan L1): at rest a faint outline; focused, the
 * accent fill with its halo on the wall, film grain and a sheen along the top edge. Shared by the menu
 * and Learn (plan learn-v1 §1.2), so a card looks and moves the same everywhere; what sits on the card
 * (icon, number, word) is the caller's.
 */
class CardLook {
    private val pHalo = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pGrain = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = Design.grain }
    private val pLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    /** Card [r] (design px) in [accent], focus [p] 0..1; [fade] dims the lit fill (an item that is off). */
    fun draw(c: Canvas, r: RectF, accent: Int, p: Float, fade: Float = 1f) {
        if (p <= 0.01f) {
            // At rest: a faint outline, so a row of cards reads as things to pick.
            pLine.strokeWidth = 2f
            pLine.color = Design.FAINT
            c.drawRoundRect(r, Design.CARD_RADIUS, Design.CARD_RADIUS, pLine)
            return
        }
        val cx = r.centerX()
        val cy = r.centerY()
        val half = r.width() / 2
        // Halo: light spilling on the wall around the card.
        pHalo.shader = RadialGradient(cx, cy + 6f, half * 2.1f,
            intArrayOf(Design.withAlpha(accent, 0.42f * p), Design.withAlpha(accent, 0.10f * p), Color.TRANSPARENT),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy + 6f, half * 2.1f, pHalo)
        // Fill: accent → deep accent, diagonal.
        pFill.shader = LinearGradient(r.left, r.top, r.right, r.bottom, accent, Design.deep(accent), Shader.TileMode.CLAMP)
        pFill.alpha = (255 * p * fade).toInt()
        c.drawRoundRect(r, Design.CARD_RADIUS, Design.CARD_RADIUS, pFill)
        pFill.shader = null
        // Grain: printed, physical texture.
        pGrain.color = Color.BLACK
        pGrain.alpha = (46 * p).toInt()
        c.drawRoundRect(r, Design.CARD_RADIUS, Design.CARD_RADIUS, pGrain)
        // Sheen along the top edge.
        pLine.strokeWidth = 2.5f
        pLine.color = Design.withAlpha(Color.WHITE, 0.45f * p)
        c.drawLine(r.left + Design.CARD_RADIUS, r.top + 2f, r.right - Design.CARD_RADIUS, r.top + 2f, pLine)
    }

    companion object {
        /** What sits on a lit card: near-black, so it reads on any accent. */
        val ON_LIT = Color.rgb(0x0C, 0x0C, 0x0C)
    }
}
