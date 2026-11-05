package io.github.bogdanr.polyorama.agent.camkey

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Choreographer
import android.view.View
import android.view.WindowManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A full-panel window over everything that shows one test pattern 1:1 (no scaling, no filtering)
 * for the projector camera (plan camera-keystone-focus CK6). Panel pixels, through the projector's
 * own keystone, not through our alignment mesh: the camera measures what the keystone makes of
 * the panel. Swapped in place; [show] returns once the frame is on the panel.
 */
object PatternOverlay {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var view: PatternView? = null

    private class PatternView(ctx: Context) : View(ctx) {
        var bmp: Bitmap? = null
        private val p = Paint().apply { isFilterBitmap = false; isAntiAlias = false; isDither = false }
        override fun onDraw(c: Canvas) { c.drawColor(android.graphics.Color.BLACK); bmp?.let { c.drawBitmap(it, 0f, 0f, p) } }
    }

    /** Panel size (real display pixels). */
    fun panel(ctx: Context): Pair<Int, Int> {
        val m = android.util.DisplayMetrics()
        @Suppress("DEPRECATION") ctx.getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(m)
        return maxOf(m.widthPixels, m.heightPixels) to minOf(m.widthPixels, m.heightPixels)
    }

    /** Luma (row-major) → an opaque grey bitmap. */
    fun bitmap(luma: ByteArray, w: Int, h: Int): Bitmap {
        val px = IntArray(w * h) { val v = luma[it].toInt() and 255; (0xff shl 24) or (v shl 16) or (v shl 8) or v }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    /**
     * Shows [bmp] and waits until it has been drawn and the next vsync passed (it is on the panel).
     * Returns ms from the call to then, or null when the overlay is not allowed / timed out.
     */
    fun show(ctx: Context, bmp: Bitmap, timeoutMs: Long = 2000): Long? {
        if (!Settings.canDrawOverlays(ctx)) return null
        val t = SystemClock.elapsedRealtime()
        val done = CountDownLatch(1)
        main.post {
            val v = view ?: attach(ctx.applicationContext) ?: run { done.countDown(); return@post }
            v.bmp = bmp
            v.invalidate()
            // onDraw runs in the next traversal; the frame after it is the one being scanned out.
            Choreographer.getInstance().postFrameCallback { Choreographer.getInstance().postFrameCallback { done.countDown() } }
        }
        if (!done.await(timeoutMs, TimeUnit.MILLISECONDS) || view == null) return null
        return SystemClock.elapsedRealtime() - t
    }

    fun hide() = main.post {
        val v = view ?: return@post
        view = null
        runCatching { v.context.getSystemService(WindowManager::class.java).removeView(v) }
    }

    private fun attach(ctx: Context): PatternView? {
        val v = PatternView(ctx)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Not FLAG_NOT_TOUCHABLE: Android 12+ caps an untrusted pass-through overlay at 80 % opacity,
            // and 20 % of the menu showed through every pattern (black read 83 inside the picture, 2.7:1).
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.OPAQUE,
        ).apply { x = 0; y = 0; gravity = android.view.Gravity.TOP or android.view.Gravity.START; title = "Polyorama camera pattern" }
        return try { ctx.getSystemService(WindowManager::class.java).addView(v, lp); view = v; v } catch (e: Exception) { null }
    }
}
