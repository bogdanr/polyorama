package io.github.bogdanr.polyorama.remote.ui

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * A modal bottom sheet: slides up from the bottom, a drag handle, swipe down or tap outside to
 * close. [content] is the caller's column; the sheet scrolls when it is taller than ~85 % of the
 * screen. Built on a plain [Dialog], so no Material library.
 */
class Sheet(private val ctx: Context, title: String? = null, subtitle: String? = null) {
    private val dialog = Dialog(ctx, android.R.style.Theme_DeviceDefault_NoActionBar)
    val content: LinearLayout = K.col(ctx)
    /**
     * Pinned under the scrolling [content]: the sheet's main actions stay on screen however many
     * settings sit above them (phone UI plan v5: the play button is never below the fold).
     */
    val footer: LinearLayout = K.col(ctx)
    private val panel = K.col(ctx)
    private val titleRow = K.row(ctx)
    var onDismiss: (() -> Unit)? = null

    init {
        val handle = View(ctx).apply { background = K.surface(ctx, T.TEXT3, 100f) }
        panel.apply {
            background = GradientDrawable().apply {
                val r = T.dpf(ctx, T.R_LARGE)
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setColor(T.S1)
            }
            setPadding(T.dp(ctx, 20f), T.dp(ctx, 10f), T.dp(ctx, 20f), T.dp(ctx, 20f))
            addView(handle, LinearLayout.LayoutParams(T.dp(ctx, 36f), T.dp(ctx, 4f)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = T.dp(ctx, 14f)
            })
            if (title != null) addView(titleRow.apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(K.text(ctx, title, T.TITLE, T.TEXT, T.MEDIUM, lines = 2), K.lp(w = 0, weight = 1f))
            })
            if (subtitle != null) addView(K.text(ctx, subtitle, T.BODY - 1f, T.TEXT2), K.margins(K.lp(), ctx, t = 6f))
            if (title != null || subtitle != null) addView(K.spacer(ctx, 14f))
            val sv = ScrollView(ctx).apply {
                isVerticalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                addView(content)
            }
            // Weighted, so a sheet taller than the screen shrinks the scroller, never the footer.
            addView(sv, K.lp(weight = 1f))
            addView(footer, K.lp())
        }
        val maxH = (ctx.resources.displayMetrics.heightPixels * 0.85f).toInt()
        val scrim = object : FrameLayout(ctx) {
            override fun onMeasure(w: Int, h: Int) {
                super.onMeasure(w, h)
                if (panel.measuredHeight > maxH) {
                    panel.measure(MeasureSpec.makeMeasureSpec(panel.measuredWidth, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.EXACTLY))
                }
            }
        }.apply {
            setBackgroundColor(T.alpha(Color.BLACK, 0.6f))
            setOnClickListener { dismiss() }
            addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        }
        panel.isClickable = true   // taps inside the panel don't reach the scrim
        dragToDismiss(handle)
        dragToDismiss(panel)
        dialog.setContentView(scrim)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            statusBarColor = Color.TRANSPARENT
            navigationBarColor = T.S1
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.setOnDismissListener { onDismiss?.invoke() }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun dragToDismiss(v: View) {
        var y0 = 0f
        var dragging = false
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { y0 = e.rawY; dragging = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dy = e.rawY - y0
                    if (dy > T.dp(ctx, 8f)) dragging = true
                    if (dragging) panel.translationY = dy.coerceAtLeast(0f)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (panel.translationY > panel.height * 0.25f) dismiss()
                    else panel.animate().translationY(0f).setDuration(T.FAST).start()
                    true
                }
                else -> false
            }
        }
    }

    /** A small action beside the title (the favourite star), right-aligned. */
    fun headerAction(v: View) {
        titleRow.addView(v, K.margins(K.wrap(), ctx, l = 8f))
    }

    fun show(): Sheet {
        dialog.show()
        if (T.animate(ctx)) {
            panel.post {
                panel.translationY = panel.height.toFloat()
                panel.animate().translationY(0f).setDuration(T.SLOW).setInterpolator(DecelerateInterpolator(2f)).start()
            }
        }
        return this
    }

    fun dismiss() {
        if (!dialog.isShowing) return
        if (!T.animate(ctx)) { dialog.dismiss(); return }
        panel.animate().translationY(panel.height.toFloat()).setDuration(T.MEDIUM_MS)
            .withEndAction { try { dialog.dismiss() } catch (e: Exception) {} }.start()
    }

    companion object {
        /** A searchable single-choice list (time zones, long enums). */
        fun pick(ctx: Context, title: String, options: List<Pair<String, String>>, selected: String?, onPick: (String) -> Unit) {
            val s = Sheet(ctx, title)
            val list = K.col(ctx)
            fun fill(q: String) {
                list.removeAllViews()
                val shown = options.filter { q.isEmpty() || it.second.contains(q, ignoreCase = true) || it.first.contains(q, ignoreCase = true) }
                    .sortedByDescending { it.first == selected }.take(300)
                for ((id, label) in shown) {
                    val on = id == selected
                    list.addView(K.listRow(ctx, label, trailing = if (on) "Current" else null) {
                        s.dismiss(); onPick(id)
                    })
                }
                if (shown.isEmpty()) list.addView(K.text(ctx, "Nothing matches \"$q\"", T.BODY, T.TEXT2).apply { K.padding(this, ctx, 16f) })
            }
            if (options.size > 8) {
                val (box, _) = K.searchField(ctx, "Search") { fill(it) }
                s.content.addView(box, K.margins(K.lp(), ctx, b = 8f))
            }
            s.content.addView(list)
            fill("")
            s.show()
        }
    }
}
