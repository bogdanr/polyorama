package io.github.bogdanr.polyorama.remote.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup

/**
 * A wrapping grid: as many equal columns as fit [minCellDp] (at least [minColumns]), rows as tall
 * as their tallest child. Every child is always reachable — this replaces the fixed-width rows
 * that pushed Browse items off the right edge of the screen.
 */
class AutoGrid(
    ctx: Context,
    private val minCellDp: Float = 150f,
    private val minColumns: Int = 2,
    gapDp: Float = 12f,
) : ViewGroup(ctx) {
    private val gap = T.dp(ctx, gapDp)
    private var cols = minColumns

    /** Fixed column count instead of one computed from the width (0 = automatic). */
    var columns: Int = 0
        set(v) { field = v; requestLayout() }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val inner = w - paddingLeft - paddingRight
        cols = if (columns > 0) columns
        else maxOf(minColumns, (inner + gap) / (T.dp(context, minCellDp) + gap))
        val cell = ((inner - gap * (cols - 1)) / cols).coerceAtLeast(0)
        val cw = MeasureSpec.makeMeasureSpec(cell, MeasureSpec.EXACTLY)
        var total = 0
        var rowH = 0
        var i = 0
        for (k in 0 until childCount) {
            val c = getChildAt(k)
            if (c.visibility == View.GONE) continue
            c.measure(cw, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            rowH = maxOf(rowH, c.measuredHeight)
            if (i % cols == cols - 1) { total += rowH + gap; rowH = 0 }
            i++
        }
        if (rowH > 0) total += rowH + gap
        if (total > 0) total -= gap
        // Stretch every child of a row to the row's height, so cards line up.
        var start = 0
        val visible = (0 until childCount).map { getChildAt(it) }.filter { it.visibility != View.GONE }
        while (start < visible.size) {
            val end = minOf(start + cols, visible.size)
            val h = visible.subList(start, end).maxOf { it.measuredHeight }
            for (c in visible.subList(start, end)) if (c.measuredHeight != h) {
                c.measure(cw, MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            }
            start = end
        }
        setMeasuredDimension(w, total + paddingTop + paddingBottom)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val inner = width - paddingLeft - paddingRight
        val cell = ((inner - gap * (cols - 1)) / cols).coerceAtLeast(0)
        var x: Int
        var y = paddingTop
        var rowH = 0
        var i = 0
        for (k in 0 until childCount) {
            val c = getChildAt(k)
            if (c.visibility == View.GONE) continue
            val col = i % cols
            if (col == 0 && i > 0) { y += rowH + gap; rowH = 0 }
            x = paddingLeft + col * (cell + gap)
            c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
            rowH = maxOf(rowH, c.measuredHeight)
            i++
        }
    }
}
