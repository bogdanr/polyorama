package io.github.bogdanr.polyorama.musicviz

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.SystemClock
import android.util.Log
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * projectM as a GLSurfaceView.Renderer. Owns one projectM instance on the GL thread; everything
 * else talks to it through [post] (runs on the GL thread before the next frame) or [pushPcm]
 * (any thread). Reusable by any screen: the music player, Kinect instruments, party scenes.
 *
 * Presets: a playlist of .milk files ([addPresetDir]/[addPreset]); with an empty playlist
 * projectM shows its built-in idle preset. Nothing is shipped in git: callers point it at a
 * directory (app files, an SD card, a downloaded pack).
 *
 * Quality: [Quality] picks mesh size and target fps; the render resolution is set by the view
 * ([VisualizerView] uses SurfaceHolder.setFixedSize, so the display hardware upscales for free).
 * [onSlow] fires when frames stay over budget, so the owner can step the quality down.
 */
class Visualizer(
    private val config: Config = Config(),
    var source: PcmSource? = null,
) : GLSurfaceView.Renderer {

    data class Config(
        val quality: Quality = Quality.MEDIUM,
        val beatSensitivity: Float = 1f,
        val presetSeconds: Double = 30.0,
        val softCutSeconds: Double = 3.0,
        /** Hard cuts flash the whole screen on a beat: off by default on a projector. */
        val hardCuts: Boolean = false,
        val hardCutSeconds: Double = 20.0,
        val hardCutSensitivity: Float = 2f,
        val shuffle: Boolean = true,
        val textureDirs: List<String> = emptyList(),
    )

    enum class Quality(val meshX: Int, val meshY: Int, val fps: Int, val renderScale: Float) {
        LOW(32, 24, 30, 0.375f),
        MEDIUM(48, 32, 30, 0.5f),
        HIGH(64, 48, 60, 0.75f),
        FULL(96, 72, 60, 1f),
    }

    interface Listener {
        fun onPresetSwitched(index: Int, path: String, hardCut: Boolean) {}
        fun onPresetFailed(path: String, message: String) {}
        /** Average frame time stayed above budget for [seconds]. Called on the GL thread. */
        fun onSlow(avgFrameMs: Double, budgetMs: Double, seconds: Double) {}
    }

    var listener: Listener? = null

    @Volatile var quality: Quality = config.quality
        private set

    private var handle = 0L
    private val pending = ArrayDeque<(Long) -> Unit>()
    private val pendingLock = Any()
    private val pcm = FloatArray(4096)

    // Frame stats (GL thread).
    private var lastFrameNs = 0L
    private var avgFrameMs = 0.0
    private var slowSinceMs = 0L
    @Volatile var fps = 0.0
        private set
    @Volatile var renderMs = 0.0
        private set

    /** Runs [block] with the native handle on the GL thread, before the next frame. */
    fun post(block: (Long) -> Unit) {
        synchronized(pendingLock) { pending.addLast(block) }
    }

    /** Any thread: audio from a source with its own thread (interleaved, 1 or 2 channels). */
    fun pushPcm(samples: FloatArray, frames: Int, channels: Int) {
        val h = handle
        if (h != 0L) ProjectMNative.pushPcm(h, samples, frames, channels)
    }

    fun addPresetDir(path: String, recurse: Boolean = true) = post { ProjectMNative.playlistAddPath(it, path, recurse) }
    fun addPreset(path: String) = post { ProjectMNative.playlistAdd(it, path) }
    fun clearPresets() = post { ProjectMNative.playlistClear(it) }
    fun next(hardCut: Boolean = false) = post { ProjectMNative.playlistGo(it, 1, 0, hardCut) }
    fun previous(hardCut: Boolean = false) = post { ProjectMNative.playlistGo(it, -1, 0, hardCut) }
    fun select(index: Int, hardCut: Boolean = false) = post { ProjectMNative.playlistGo(it, 0, index, hardCut) }
    fun lock(locked: Boolean) = post { ProjectMNative.setLocked(it, locked) }
    /** A preset from text (e.g. our own presets that live in assets). */
    fun loadPresetText(text: String, smooth: Boolean = true) = post { ProjectMNative.loadPresetData(it, text, smooth) }
    fun idle() = post { ProjectMNative.loadPresetFile(it, "idle://", false) }

    fun setQuality(q: Quality) {
        quality = q
        post {
            ProjectMNative.setMesh(it, q.meshX, q.meshY)
            applyParams(it)
        }
    }

    private fun applyParams(h: Long) = with(config) {
        ProjectMNative.setParams(
            h, beatSensitivity, presetSeconds, softCutSeconds, hardCuts, hardCutSeconds,
            hardCutSensitivity, quality.fps,
        )
    }

    override fun onSurfaceCreated(gl: GL10?, cfg: EGLConfig?) {
        // A new EGL context: any old instance's GL objects are gone with the old context.
        handle = 0L
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
        if (handle == 0L) {
            val q = quality
            handle = ProjectMNative.create(
                width, height, q.meshX, q.meshY, q.fps, config.textureDirs.toTypedArray(),
                object : ProjectMNative.Listener {
                    override fun onPresetSwitched(index: Int, path: String, hardCut: Boolean) {
                        listener?.onPresetSwitched(index, path, hardCut)
                    }

                    override fun onPresetFailed(path: String, message: String) {
                        listener?.onPresetFailed(path, message)
                    }
                },
            )
            if (handle == 0L) {
                Log.w(TAG, "projectM create failed")
                return
            }
            applyParams(handle)
            ProjectMNative.playlistShuffle(handle, config.shuffle)
            Log.i(TAG, "projectM ${ProjectMNative.version()} ${width}x$height quality $q")
        } else {
            ProjectMNative.setSize(handle, width, height)
        }
    }

    override fun onDrawFrame(gl: GL10?) {
        val h = handle
        if (h == 0L) {
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            return
        }
        while (true) {
            val job = synchronized(pendingLock) { pending.removeFirstOrNull() } ?: break
            job(h)
        }
        source?.let { s ->
            val ch = s.channels.coerceIn(1, 2)
            val n = s.pull(pcm)
            if (n > 0) ProjectMNative.pushPcm(h, pcm, n.coerceAtMost(pcm.size / ch), ch)
        }
        val t0 = SystemClock.elapsedRealtimeNanos()
        ProjectMNative.render(h)
        val t1 = SystemClock.elapsedRealtimeNanos()
        renderMs = (t1 - t0) / 1e6
        if (lastFrameNs != 0L) {
            val dt = (t1 - lastFrameNs) / 1e6
            avgFrameMs = if (avgFrameMs == 0.0) dt else avgFrameMs * 0.95 + dt * 0.05
            fps = 1000.0 / avgFrameMs
            governor(t1 / 1_000_000L)
        }
        lastFrameNs = t1
    }

    private fun governor(nowMs: Long) {
        val budget = 1000.0 / quality.fps * 1.25
        if (avgFrameMs <= budget) {
            slowSinceMs = 0
            return
        }
        if (slowSinceMs == 0L) slowSinceMs = nowMs
        val secs = (nowMs - slowSinceMs) / 1000.0
        if (secs >= SLOW_SECONDS) {
            slowSinceMs = nowMs // report again after another window, not every frame
            listener?.onSlow(avgFrameMs, budget, secs)
        }
    }

    /** Frees the native instance. Call on the GL thread (e.g. queueEvent before onPause). */
    fun release() {
        if (handle != 0L) {
            ProjectMNative.destroy(handle)
            handle = 0L
        }
    }

    companion object {
        private const val TAG = "polyorama-viz"
        const val SLOW_SECONDS = 3.0
    }
}
