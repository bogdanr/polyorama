package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.graphics.Canvas
import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.RenderNode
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
 * - GPU drawing through our own [HardwareRenderer] + [RenderNode], each frame waited for until it
 *   is presented. Not [SurfaceHolder.lockHardwareCanvas]: its frame finishes later on the shared
 *   RenderThread, and when the launcher paused (body window removed, p1 2026-10-29) that frame met
 *   an already removed surface -> `getSlotFromBufferLocked: unknown buffer` -> EGL_BAD_ALLOC ->
 *   HWUI aborted the agent on every screen opened over the body lab (Pong, Settings, Stick Fight).
 *   Now [surfaceDestroyed] takes [surfaceLock], so no frame is in flight when the surface goes.
 * - Graphics memory (p1 2026-10-19: a full-size idle layer + auto calibration = EGL_BAD_ALLOC, HWUI
 *   aborted the agent): the buffer is [BUFFER_SCALE] of the view (the compositor scales it up;
 *   [render] still gets view pixels), and while idle the view goes INVISIBLE so the surface and its
 *   buffers are freed. [wake] shows it again when [active] turns true.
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
    /** Render thread: a VISIBLE request is pending or done (surface wanted). */
    private var showing = false
    private var choreo: Choreographer? = null
    private val node = RenderNode("body-layer")
    /** Under [surfaceLock]: the renderer of the current surface, null without one. */
    private var renderer: HardwareRenderer? = null

    /** Frames drawn per second (EMA), for the body lab. */
    @Volatile var fps = 0f; private set

    init {
        holder.setFormat(PixelFormat.TRANSLUCENT)
        setZOrderOnTop(true)
        holder.addCallback(this)
        // Starts without a surface: the body window + launcher already use ~21.6 of the 24 MB
        // graphics pool (p1 CMA), so the layer allocates only once something is drawn ([wake]).
        visibility = INVISIBLE
    }

    /** Whether anything should be drawn (called on the render thread every frame). */
    protected abstract fun active(): Boolean

    /**
     * Draws one frame on a cleared [c] ([w] x [h] px). [nowMs] = elapsedRealtime at the frame start,
     * [dt] = seconds since the previous frame (capped at 0.1). Render thread.
     */
    protected abstract fun render(c: Canvas, w: Int, h: Int, nowMs: Long, dt: Float)

    /** Starts the frame loop if it sleeps (any thread). */
    fun wake() { if (!running) handler.post(::wakeOnThread) }

    private fun wakeOnThread() {
        if (running) return
        if (surfaceOk) { start(); return }
        if (showing) return
        val act = try { active() } catch (e: Exception) { false }
        if (act) { showing = true; post { visibility = VISIBLE } } // surfaceCreated -> wake -> start
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) holder.setFixedSize(maxOf(1, (w * BUFFER_SCALE).toInt()), maxOf(1, (h * BUFFER_SCALE).toInt()))
    }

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
        if (!act && cleared) {
            running = false
            // Idle: give the surface (and its graphics buffers) back until something is drawn again.
            if (showing) { showing = false; post { if (!running && !showing) visibility = INVISIBLE } }
            return
        }
        val ok = synchronized(surfaceLock) {
            val r = renderer
            if (!surfaceOk || r == null || sw <= 0 || sh <= 0) return@synchronized false
            val c = node.beginRecording(sw, sh)
            try {
                c.drawColor(0, PorterDuff.Mode.CLEAR)
                if (act) {
                    val dt = if (lastFrameNs == 0L) 1f / 60 else ((frameTimeNanos - lastFrameNs) / 1e9f).coerceIn(0.001f, 0.1f)
                    fps = if (fps == 0f) 1f / dt else fps * 0.95f + (1f / dt) * 0.05f
                    val vw = width; val vh = height
                    if (vw > 0 && vh > 0 && sw > 0 && sh > 0) {
                        c.save()
                        c.scale(sw / vw.toFloat(), sh / vh.toFloat())
                        try { render(c, vw, vh, SystemClock.elapsedRealtime(), dt) } finally { c.restore() }
                    }
                }
            } catch (e: Exception) {
                AgentLog.add("body render: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                node.endRecording()
            }
            // Waits until the frame is on screen: nothing is left in flight when the lock is let go.
            val sync = try {
                r.createRenderRequest().setVsyncTime(frameTimeNanos).setWaitForPresent(true).syncAndDraw()
            } catch (e: Exception) { HardwareRenderer.SYNC_LOST_SURFACE_REWARD_IF_FOUND }
            sync and HardwareRenderer.SYNC_LOST_SURFACE_REWARD_IF_FOUND == 0
        }
        lastFrameNs = frameTimeNanos
        cleared = !act
        if (!ok) { running = false; return }
        choreo?.postFrameCallback(this)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        synchronized(surfaceLock) {
            renderer = HardwareRenderer().apply {
                setContentRoot(node)
                isOpaque = false
                setSurface(holder.surface)
            }
            surfaceOk = true
        }
        cleared = false // clear the new surface once even when idle
        wake()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        synchronized(surfaceLock) {
            sw = width; sh = height
            node.setPosition(0, 0, width, height)
            renderer?.setSurface(holder.surface)
        }
        wake()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        // Waits for a frame being drawn: the surface must not be used after this returns.
        synchronized(surfaceLock) {
            surfaceOk = false
            renderer?.destroy()
            renderer = null
        }
    }

    companion object {
        /** Buffer size against the view: 0.5 = a quarter of the memory of a 1080p layer. */
        const val BUFFER_SCALE = 0.5f
    }
}
