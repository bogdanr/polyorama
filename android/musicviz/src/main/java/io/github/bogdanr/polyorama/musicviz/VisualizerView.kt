package io.github.bogdanr.polyorama.musicviz

import android.content.Context
import android.opengl.GLSurfaceView
import android.util.AttributeSet
import android.view.Choreographer

/**
 * A GLSurfaceView that runs a [Visualizer] at its frame cap: RENDERMODE_WHEN_DIRTY plus a
 * Choreographer callback that asks for a frame only every [Visualizer.fpsCap]-th of a second
 * (every 2nd vsync at 30 fps on a 60 Hz display), so the GL thread and the compositor idle in
 * between instead of rendering at 60 Hz. The render size, frame cap, temperature step-down and
 * slow-frame step-down live in [Visualizer]; the surface stays at the view size (the upscale
 * happens in projectM's final copy).
 *
 * Hosts call [onResume]/[onPause] as for any GLSurfaceView.
 */
class VisualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : GLSurfaceView(context, attrs) {

    lateinit var visualizer: Visualizer
        private set
    private var pacing = false
    private var lastRequestNs = 0L

    private val tick = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!pacing) return
            val period = 1_000_000_000L / visualizer.fpsCap.coerceAtLeast(1)
            // Half a 60 Hz vsync of slack, so a 33.3 ms period lands on every 2nd vsync.
            if (frameTimeNanos - lastRequestNs >= period - VSYNC_SLACK_NS) {
                lastRequestNs = frameTimeNanos
                requestRender()
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun start(v: Visualizer, listener: Visualizer.Listener? = null) {
        visualizer = v
        if (listener != null) v.listener = listener
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
        preserveEGLContextOnPause = true
        setRenderer(v)
        renderMode = RENDERMODE_WHEN_DIRTY
        if (isAttachedToWindow) startPacing()
    }

    /** UI or any thread. The thermal step still applies on top. */
    fun setQuality(q: Visualizer.Quality) = visualizer.setQuality(q)

    private fun startPacing() {
        if (pacing || !::visualizer.isInitialized) return
        pacing = true
        lastRequestNs = 0L
        Choreographer.getInstance().postFrameCallback(tick)
    }

    private fun stopPacing() {
        pacing = false
        Choreographer.getInstance().removeFrameCallback(tick)
    }

    override fun onResume() {
        super.onResume()
        startPacing()
    }

    override fun onPause() {
        stopPacing()
        super.onPause()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startPacing()
    }

    override fun onDetachedFromWindow() {
        stopPacing()
        if (::visualizer.isInitialized) queueEvent { visualizer.release() }
        super.onDetachedFromWindow()
    }

    private companion object {
        const val VSYNC_SLACK_NS = 8_000_000L
    }
}
