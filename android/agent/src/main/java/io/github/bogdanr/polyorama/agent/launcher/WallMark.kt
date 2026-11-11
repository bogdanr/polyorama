package io.github.bogdanr.polyorama.agent.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View

/**
 * The remote's wall (owner 2026-11-11): on several walls, the one the remote commands shows its
 * projector number, small, in its accent, in the top-left corner, while the menu is closed (the
 * menu's top line already shows it). Left/Right move it from wall to wall; it fades, never jumps.
 *
 * Its own small window over the launcher (the scene surface covers the launcher's views).
 */
class WallMarkView(ctx: Context) : View(ctx) {
    var number = 0
        set(v) { if (v != field) { field = v; invalidate() } }
    var color = Design.accent(0)
        set(v) { if (v != field) { field = v; invalidate() } }

    private val pNum = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = Design.LABEL
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    }

    init { alpha = 0f }

    /** Fade to shown or hidden; [done] runs once hidden. */
    fun fade(show: Boolean, done: (() -> Unit)? = null) {
        animate().cancel()
        animate().alpha(if (show) 1f else 0f).setDuration(Design.FOCUS_MS)
            .withEndAction { if (!show) done?.invoke() }.start()
    }

    override fun onDraw(c: Canvas) {
        c.scale(width / CW, height / CH)
        pNum.color = color
        c.drawText("$number", Design.SAFE, Design.SAFE + Design.LABEL, pNum)
    }

    companion object {
        /** Window size, in 1280x720 canvas px (from the top-left corner). */
        const val CW = 160f
        const val CH = 120f
    }
}
