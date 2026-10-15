package io.github.bogdanr.polyorama.musicviz

import android.content.Context
import android.opengl.GLSurfaceView
import android.util.AttributeSet

/**
 * A GLSurfaceView that runs a [Visualizer]. Renders at [Visualizer.Quality.renderScale] of the
 * view size (SurfaceHolder.setFixedSize: the display hardware scales the picture up, so a
 * smaller render costs the GPU less and the upscale costs nothing). With [autoQuality] it
 * steps the quality down when the visualizer reports slow frames.
 */
class VisualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : GLSurfaceView(context, attrs) {

    var autoQuality = true
    lateinit var visualizer: Visualizer
        private set
    private var userListener: Visualizer.Listener? = null

    fun start(v: Visualizer, listener: Visualizer.Listener? = null) {
        visualizer = v
        userListener = listener
        v.listener = object : Visualizer.Listener {
            override fun onPresetSwitched(index: Int, path: String, hardCut: Boolean) {
                userListener?.onPresetSwitched(index, path, hardCut)
            }

            override fun onPresetFailed(path: String, message: String) {
                userListener?.onPresetFailed(path, message)
            }

            override fun onSlow(avgFrameMs: Double, budgetMs: Double, seconds: Double) {
                userListener?.onSlow(avgFrameMs, budgetMs, seconds)
                if (!autoQuality) return
                val lower = Visualizer.Quality.entries.getOrNull(v.quality.ordinal - 1) ?: return
                post { setQuality(lower) }
            }
        }
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
        preserveEGLContextOnPause = true
        setRenderer(v)
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    /** UI thread. Changes mesh/fps and the render resolution. */
    fun setQuality(q: Visualizer.Quality) {
        visualizer.setQuality(q)
        applyScale()
    }

    private fun applyScale() {
        if (width <= 0 || height <= 0) return
        val s = visualizer.quality.renderScale
        holder.setFixedSize((width * s).toInt().coerceAtLeast(16), (height * s).toInt().coerceAtLeast(16))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (::visualizer.isInitialized) applyScale()
    }

    override fun onDetachedFromWindow() {
        if (::visualizer.isInitialized) queueEvent { visualizer.release() }
        super.onDetachedFromWindow()
    }
}
