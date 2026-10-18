package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.view.Choreographer
import android.view.SurfaceHolder
import android.view.SurfaceView
import io.github.bogdanr.polyorama.agent.AgentLog

/**
 * Render helper for everything that follows people (body tracking v2, 2.4): a transparent
 * [SurfaceView] drawn on its own thread, paced by that thread's [Choreographer], so drawing never
 * waits for the launcher's UI thread and every frame starts from the newest body state ([render]
 * picks it up first thing: no "frame arrived -> invalidate -> next UI frame" hop).
 *
 * - Runs only while [active]; when it turns false the layer is cleared once and the thread sleeps
 *   until [wake] (called on feed frames and setting changes; cheap when already running).
 * - Hardware canvas ([SurfaceHolder.lockHardwareCanvas]): the GPU draws, the thread only records.
 */
abstract class BodyRenderView(ctx: Context, name: String) : SurfaceView(ctx), SurfaceHolder.Callback, Choreographer.FrameCallback {
    private val thread = HandlerThread(name, Process.THREAD_PRIORITY_DISPLAY).also { it.start() }
    private val handler = Handler(thread.looper)
    private val surfaceLock = Any()
    @Volatile private var surfaceOk = false
    /** Render thread only (read anywhere as a hint). */
    @Volatile private var running = false
    private var cleared = true
    private var lastFrameNs = 0L
    @Volatile private var sw = 0
    @Volatile private var sh = 0
    private var choreo: Choreographer? = null

    /** Frames drawn per second (EMA), for the body lab. */
    @Volatile var fps = 0f; private set

    init {
        holder.setFormat(PixelFormat.TRANSLUCENT)
        setZOrderOnTop(true)
        holder.addCallback(this)
    }

    /** Whether anything should be drawn (called on the render thread every frame). */
    protected abstract fun active(): Boolean

    /**
     * Draws one frame on a cleared [c] ([w] x [h] px). [nowMs] = elapsedRealtime at the frame start,
     * [dt] = seconds since the previous frame (capped at 0.1). Render thread.
     */
    protected abstract fun render(c: Canvas, w: Int, h: Int, nowMs: Long, dt: Float)

    /** Starts the frame loop if it sleeps (any thread). */
    fun wake() { if (!running && surfaceOk) handler.post(::start) }

    /** Stops the thread for good (the owner is going away); [onRelease] runs on the render thread first. */
    fun release() { handler.post { running = false; runCatching { onRelease() }; thread.quitSafely() } }

    /** Render thread, once, from [release]: drop listeners and the like. */
    protected open fun onRelease() {}

    private fun start() {
        if (running || !surfaceOk) return
        running = true
        lastFrameNs = 0L
        (choreo ?: Choreographer.getInstance().also { choreo = it }).postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        val act = try { active() } catch (e: Exception) { false }
        if (!act && cleared) { running = false; return }
        val ok = synchronized(surfaceLock) {
            if (!surfaceOk) return@synchronized false
            val c = try { holder.lockHardwareCanvas() } catch (e: Exception) { null } ?: return@synchronized false
            try {
                c.drawColor(0, PorterDuff.Mode.CLEAR)
                if (act) {
                    val dt = if (lastFrameNs == 0L) 1f / 60 else ((frameTimeNanos - lastFrameNs) / 1e9f).coerceIn(0.001f, 0.1f)
                    fps = if (fps == 0f) 1f / dt else fps * 0.95f + (1f / dt) * 0.05f
                    render(c, sw, sh, SystemClock.elapsedRealtime(), dt)
                }
            } catch (e: Exception) {
                AgentLog.add("body render: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                try { holder.unlockCanvasAndPost(c) } catch (_: Exception) {}
            }
            true
        }
        lastFrameNs = frameTimeNanos
        cleared = !act
        if (!ok) { running = false; return }
        choreo?.postFrameCallback(this)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        synchronized(surfaceLock) { surfaceOk = true }
        cleared = false // clear the new surface once even when idle
        wake()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) { sw = width; sh = height; wake() }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        // Waits for a frame being drawn: the surface must not be used after this returns.
        synchronized(surfaceLock) { surfaceOk = false }
    }
}
