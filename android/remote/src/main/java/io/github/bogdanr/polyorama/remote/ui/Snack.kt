package io.github.bogdanr.polyorama.remote.ui

import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout

/**
 * Snackbars: one at a time, above the mini player, with an optional action (Undo). A new message
 * replaces the current one instead of stacking toasts.
 */
class Snack(private val host: FrameLayout) {
    private val ctx = host.context
    private var current: View? = null
    private val hide = Runnable { dismiss() }

    /** Distance from the host's bottom edge (the nav + mini player height), set by the shell. */
    var bottomOffset = 0

    fun show(msg: String, action: String? = null, alert: Boolean = false, ms: Long = 3200L, onAction: (() -> Unit)? = null) {
        current?.let { host.removeView(it) }
        host.removeCallbacks(hide)
        val bar = K.row(ctx).apply {
            background = K.surface(ctx, T.S3, 14f)
            elevation = T.dpf(ctx, 6f)
            minimumHeight = T.dp(ctx, 52f)
            setPadding(T.dp(ctx, 16f), T.dp(ctx, 8f), T.dp(ctx, 6f), T.dp(ctx, 8f))
        }
        if (alert) bar.addView(K.icon(ctx, Glyph.WARNING, T.ALERT, 18f, 2.2f), K.margins(K.wrap(), ctx, r = 10f))
        bar.addView(K.text(ctx, msg, T.BODY - 1f, T.TEXT, lines = 3), K.lp(w = 0, weight = 1f))
        if (action != null && onAction != null) {
            val a = K.text(ctx, action, T.LABEL + 1f, T.PRIMARY, T.MEDIUM).apply { K.padding(this, ctx, 12f, 10f) }
            K.pressable(a, 10f, scale = false)
            K.onTap(a) { dismiss(); onAction() }
            bar.addView(a)
        } else {
            bar.setPadding(T.dp(ctx, 16f), T.dp(ctx, 8f), T.dp(ctx, 16f), T.dp(ctx, 8f))
        }
        bar.setOnClickListener { dismiss() }
        val lp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM).apply {
            setMargins(T.dp(ctx, 12f), 0, T.dp(ctx, 12f), bottomOffset + T.dp(ctx, 10f))
        }
        host.addView(bar, lp)
        current = bar
        if (T.animate(ctx)) {
            bar.alpha = 0f
            bar.translationY = T.dpf(ctx, 24f)
            bar.animate().alpha(1f).translationY(0f).setDuration(T.MEDIUM_MS).setInterpolator(DecelerateInterpolator()).start()
        }
        host.postDelayed(hide, if (action != null) maxOf(ms, 5000L) else ms)
    }

    fun dismiss() {
        val v = current ?: return
        current = null
        host.removeCallbacks(hide)
        if (!T.animate(ctx)) { host.removeView(v); return }
        v.animate().alpha(0f).translationY(T.dpf(ctx, 16f)).setDuration(T.FAST).withEndAction { host.removeView(v) }.start()
    }
}
