package io.github.bogdanr.polyorama.probe

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Plan 0.3 benchmark sketch: N glowing agents drifting through a time-varying flow field, with
 * fading trails, at 1280x720. `assets/sketch.html` implements exactly the same algorithm and
 * constants in JS, so the native and WebView runs are comparable.
 */
class Sketch(val n: Int) {
    val x = FloatArray(n)
    val y = FloatArray(n)
    private val vx = FloatArray(n)
    private val vy = FloatArray(n)
    val hue = IntArray(n)

    init {
        var s = 12345L
        fun rnd(): Float {
            // LCG, same as the JS version.
            s = (s * 1103515245L + 12345L) and 0x7fffffffL
            return s / 2147483648f
        }
        for (i in 0 until n) {
            x[i] = rnd() * W
            y[i] = rnd() * H
            hue[i] = (rnd() * HUES.size).toInt().coerceAtMost(HUES.size - 1)
        }
    }

    /** [t] is seconds since start, kept in Double: a growing Float loses precision after hours. */
    fun step(dt: Float, t: Double) {
        val k = 1f - DAMP * dt
        for (i in 0 until n) {
            val px = x[i].toDouble()
            val py = y[i].toDouble()
            val a = (sin(px * 0.0041 + t * 0.31) + cos(py * 0.0053 - t * 0.23) +
                sin((px + py) * 0.0021 + t * 0.17)) * PI
            var nvx = (vx[i] + cos(a).toFloat() * ACC * dt) * k
            var nvy = (vy[i] + sin(a).toFloat() * ACC * dt) * k
            val sp = sqrt(nvx * nvx + nvy * nvy)
            if (sp > MAX_SPEED) {
                nvx *= MAX_SPEED / sp
                nvy *= MAX_SPEED / sp
            }
            vx[i] = nvx
            vy[i] = nvy
            var nx = x[i] + nvx * dt
            var ny = y[i] + nvy * dt
            if (nx < 0f) nx += W else if (nx >= W) nx -= W
            if (ny < 0f) ny += H else if (ny >= H) ny -= H
            x[i] = nx
            y[i] = ny
        }
    }

    companion object {
        const val W = 1280f
        const val H = 720f
        const val ACC = 120f
        const val DAMP = 0.9f
        const val MAX_SPEED = 140f

        /** Sprite diameter in pixels and trail fade per frame. */
        const val SPRITE = 48f
        const val FADE = 0.08f

        /** 12 hues, RGB 0..1. Same table in sketch.html. */
        val HUES = arrayOf(
            floatArrayOf(1.00f, 0.35f, 0.20f), floatArrayOf(1.00f, 0.60f, 0.15f),
            floatArrayOf(0.95f, 0.85f, 0.25f), floatArrayOf(0.55f, 0.95f, 0.30f),
            floatArrayOf(0.25f, 0.95f, 0.55f), floatArrayOf(0.20f, 0.90f, 0.90f),
            floatArrayOf(0.25f, 0.65f, 1.00f), floatArrayOf(0.35f, 0.40f, 1.00f),
            floatArrayOf(0.60f, 0.35f, 1.00f), floatArrayOf(0.90f, 0.35f, 1.00f),
            floatArrayOf(1.00f, 0.35f, 0.75f), floatArrayOf(1.00f, 0.45f, 0.45f),
        ).map { c -> FloatArray(3) { c[it] * 0.35f } } // dim: additive overlap brightens
    }
}

/**
 * Collects frame intervals and reports 10 s windows to [RenderStats]. The JS side has the same
 * logic and calls [RenderStats.addWindow] through the bridge.
 *
 * - dropped = vsyncs in the window minus frames drawn (what the viewer loses);
 * - jank = callbacks that came more than 1.5 vsync after the previous one. GLSurfaceView's
 *   buffer queue makes callback times jittery even when presentation is smooth, so jank is
 *   noisier than dropped for `gl`;
 * - work = CPU time per frame spent by the sketch itself (simulation + vertex fill for `gl`,
 *   the whole JS callback for WebView). Waiting for the GPU or a free buffer isn't included.
 */
class FrameMeter(refreshHz: Float, private val windowS: Double = 10.0) {
    private val vsyncMs = 1000.0 / refreshHz
    private var last = 0L
    private var winStart = 0L
    private var frames = 0
    private var jank = 0
    private var maxMs = 0.0
    private var workMs = 0.0

    /** Call at the start of each frame; returns the interval in seconds (0 on the first). */
    fun frameStart(now: Long): Float {
        if (last == 0L) {
            last = now
            winStart = now
            return 0f
        }
        val ms = (now - last) / 1e6
        last = now
        frames++
        if (ms > maxMs) maxMs = ms
        if (ms > 1.5 * vsyncMs) jank++
        val winMs = (now - winStart) / 1e6
        if (winMs >= windowS * 1000) {
            val dropped = (Math.round(winMs / vsyncMs).toInt() - frames).coerceAtLeast(0)
            RenderStats.addWindow(frames, dropped, jank, maxMs, workMs / frames, winMs / 1000)
            winStart = now
            frames = 0; jank = 0; maxMs = 0.0; workMs = 0.0
        }
        return (ms / 1000.0).toFloat()
    }

    fun frameEnd(now: Long, startedAt: Long) {
        workMs += (now - startedAt) / 1e6
    }
}
