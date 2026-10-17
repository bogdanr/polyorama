package io.github.bogdanr.polyorama.musicviz

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.SystemClock
import android.util.Log
import java.io.File
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.roundToInt

/**
 * projectM as a GLSurfaceView.Renderer. Owns one projectM instance on the GL thread; everything
 * else talks to it through [post] (runs on the GL thread before the next frame) or [pushPcm]
 * (any thread). Reusable by any screen: the music player, Kinect instruments, party scenes.
 *
 * Presets: a playlist of .milk files ([addPresetDir]/[addPreset]); with an empty playlist
 * projectM shows its built-in idle preset. Nothing is shipped in git: callers point it at a
 * directory (app files, an SD card, a downloaded pack).
 *
 * Cost control (plan kinect-instruments-v5 M0.5), all on by default:
 * - Render size: presets render at [Quality.renderScale] of the surface and the final copy
 *   upscales (bilinear) into the full surface (HY300 PATCH 0002, no extra pass). The surface
 *   itself stays full size, so overlays drawn by the host stay sharp.
 * - Frame cap: at most [Config.maxFps] frames/s whatever the host's render mode
 *   ([VisualizerView] paces with Choreographer; a continuous host is held on the GL thread).
 * - Temperature: [Config.thermal] reads the CPU zone every few seconds and steps the quality
 *   (and above [Thermal.hotC] the frame rate) down, and back up once cool ([ThermalPolicy]).
 * - Slow frames: with [Config.autoQuality], frames over budget for [SLOW_SECONDS] lower the
 *   chosen quality one level ([Listener.onSlow] fires either way).
 */
class Visualizer(
    private val config: Config = Config(),
    var source: PcmSource? = null,
) : GLSurfaceView.Renderer {

    data class Config(
        /** MEDIUM: 9/10 test presets under 33 ms on p2 (M0.5); slow ones step to LOW by themselves. */
        val quality: Quality = Quality.MEDIUM,
        /** Frame-rate cap. 30 on the projector: twice the GPU time per frame, half the heat. */
        val maxFps: Int = 30,
        val autoQuality: Boolean = true,
        /** null = no temperature step-down (host tests). */
        val thermal: Thermal? = Thermal(),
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

    /** Defaults from the M0 device benches on p2 (1280x720 screen, Mali-G31). */
    data class Thermal(
        val path: String = "/sys/class/thermal/thermal_zone0/temp",
        val pollMs: Long = 5_000,
        val stepDownC: Double = 80.0,
        val hotC: Double = 86.0,
        val recoverC: Double = 72.0,
        val holdMs: Long = 30_000,
        val recoverHoldMs: Long = 60_000,
        val hotFps: Int = 20,
    )

    /**
     * renderScale is relative to the surface (1280x720 on the projector). Pipelined mean frame
     * on p2, 10 test presets, output 720p (M0.5): FULL 4/10 under 33 ms, HIGH 5/10, MEDIUM 9/10
     * (Geometric 41 ms), LOW 10/10 (worst 26 ms).
     */
    enum class Quality(val meshX: Int, val meshY: Int, val renderScale: Float) {
        LOW(32, 24, 0.375f),   // 480x270
        MEDIUM(32, 24, 0.5f),  // 640x360
        HIGH(32, 24, 0.75f),   // 960x540
        FULL(48, 32, 1f),      // 1280x720
    }

    interface Listener {
        fun onPresetSwitched(index: Int, path: String, hardCut: Boolean) {}
        fun onPresetFailed(path: String, message: String) {}
        /** Average frame time stayed above budget for [seconds]. Called on the GL thread. */
        fun onSlow(avgFrameMs: Double, budgetMs: Double, seconds: Double) {}
        /** The temperature step changed what is rendered. Called on the GL thread. */
        fun onThermal(tempC: Double, effective: Quality, fps: Int) {}
    }

    var listener: Listener? = null

    /** The quality asked for ([setQuality], or lowered by [Config.autoQuality]). */
    @Volatile var quality: Quality = config.quality
        private set
    /** What is rendered now: [quality] minus the thermal drop. */
    @Volatile var effectiveQuality: Quality = config.quality
        private set
    /** Frame-rate cap in force now ([Config.maxFps], or [Thermal.hotFps] when hot). */
    @Volatile var fpsCap: Int = config.maxFps
        private set
    /** Last CPU temperature read, NaN if unreadable or off. */
    @Volatile var temperatureC: Double = Double.NaN
        private set
    @Volatile var renderWidth = 0
        private set
    @Volatile var renderHeight = 0
        private set

    private var handle = 0L
    private val pending = ArrayDeque<(Long) -> Unit>()
    private val pendingLock = Any()
    private val pcm = FloatArray(4096)
    private var surfaceW = 0
    private var surfaceH = 0
    private var appliedQuality: Quality? = null
    private var appliedFps = 0

    private val pacer = FramePacer(config.maxFps)
    private val thermalPolicy = config.thermal?.let { ThermalPolicy(it) }
    private var thermalReadable = config.thermal != null
    private var nextThermalMs = 0L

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

    /** Any thread. The thermal step still applies on top. */
    fun setQuality(q: Quality) {
        quality = q
        post { apply(it) }
    }

    /** Effective quality/fps → native (GL thread). Cheap when nothing changed. */
    private fun apply(h: Long) {
        val drop = thermalPolicy?.drop ?: 0
        val eff = Quality.entries[(quality.ordinal - drop).coerceAtLeast(0)]
        val cap = if (thermalPolicy?.hot == true) minOf(config.maxFps, config.thermal!!.hotFps) else config.maxFps
        effectiveQuality = eff
        fpsCap = cap
        pacer.fps = cap
        if (surfaceW > 0 && eff != appliedQuality) {
            renderWidth = (surfaceW * eff.renderScale).roundToInt().coerceAtLeast(16)
            renderHeight = (surfaceH * eff.renderScale).roundToInt().coerceAtLeast(16)
            ProjectMNative.setRenderSize(h, renderWidth, renderHeight, surfaceW, surfaceH)
            ProjectMNative.setMesh(h, eff.meshX, eff.meshY)
            appliedQuality = eff
            avgFrameMs = 0.0 // judge the new size on its own frames
            slowSinceMs = 0
        }
        if (cap != appliedFps) {
            ProjectMNative.setFps(h, cap)
            appliedFps = cap
        }
    }

    private fun applyParams(h: Long) = with(config) {
        ProjectMNative.setParams(
            h, beatSensitivity, presetSeconds, softCutSeconds, hardCuts, hardCutSeconds,
            hardCutSensitivity, fpsCap,
        )
        appliedFps = fpsCap
    }

    override fun onSurfaceCreated(gl: GL10?, cfg: EGLConfig?) {
        // A new EGL context: any old instance's GL objects are gone with the old context.
        handle = 0L
        appliedQuality = null
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
        surfaceW = width
        surfaceH = height
        appliedQuality = null
        if (handle == 0L) {
            val q = effectiveQuality
            handle = ProjectMNative.create(
                width, height, q.meshX, q.meshY, fpsCap, config.textureDirs.toTypedArray(),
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
        }
        apply(handle)
        Log.i(
            TAG, "projectM ${ProjectMNative.version()} surface ${width}x$height render " +
                "${renderWidth}x$renderHeight quality $effectiveQuality cap $fpsCap fps",
        )
    }

    override fun onDrawFrame(gl: GL10?) {
        val h = handle
        if (h == 0L) {
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            return
        }
        // Frame cap: a host that calls faster than fpsCap is held here (the GL thread is ours).
        val wait = pacer.waitNs(SystemClock.elapsedRealtimeNanos())
        if (wait > 0) Thread.sleep(wait / 1_000_000L, (wait % 1_000_000L).toInt())
        val t0 = SystemClock.elapsedRealtimeNanos()
        pacer.started(t0)

        thermal(t0 / 1_000_000L, h)
        while (true) {
            val job = synchronized(pendingLock) { pending.removeFirstOrNull() } ?: break
            job(h)
        }
        source?.let { s ->
            val ch = s.channels.coerceIn(1, 2)
            val n = s.pull(pcm)
            if (n > 0) ProjectMNative.pushPcm(h, pcm, n.coerceAtMost(pcm.size / ch), ch)
        }
        ProjectMNative.render(h)
        val t1 = SystemClock.elapsedRealtimeNanos()
        renderMs = (t1 - t0) / 1e6
        if (lastFrameNs != 0L) {
            val dt = (t0 - lastFrameNs) / 1e6
            avgFrameMs = if (avgFrameMs == 0.0) dt else avgFrameMs * 0.95 + dt * 0.05
            fps = 1000.0 / avgFrameMs
            governor(t1 / 1_000_000L, h)
        }
        lastFrameNs = t0
    }

    private fun thermal(nowMs: Long, h: Long) {
        val policy = thermalPolicy ?: return
        if (!thermalReadable || nowMs < nextThermalMs) return
        val cfg = config.thermal!!
        nextThermalMs = nowMs + cfg.pollMs
        val t = readTempC(cfg.path)
        if (t == null) {
            thermalReadable = false
            Log.w(TAG, "thermal: ${cfg.path} unreadable, step-down off")
            return
        }
        temperatureC = t
        if (policy.update(nowMs, t, quality.ordinal)) {
            apply(h)
            Log.i(TAG, "thermal %.1f degC -> %s, %d fps".format(t, effectiveQuality, fpsCap))
            listener?.onThermal(t, effectiveQuality, fpsCap)
        }
    }

    private fun governor(nowMs: Long, h: Long) {
        val budget = 1000.0 / fpsCap * 1.25
        if (avgFrameMs <= budget) {
            slowSinceMs = 0
            return
        }
        if (slowSinceMs == 0L) slowSinceMs = nowMs
        val secs = (nowMs - slowSinceMs) / 1000.0
        if (secs >= SLOW_SECONDS) {
            slowSinceMs = nowMs // report again after another window, not every frame
            listener?.onSlow(avgFrameMs, budget, secs)
            if (config.autoQuality && quality.ordinal > 0) {
                quality = Quality.entries[quality.ordinal - 1]
                apply(h)
                Log.i(TAG, "slow (%.1f ms > %.1f) -> quality %s".format(avgFrameMs, budget, quality))
            }
        }
    }

    /** Frees the native instance. Call on the GL thread (e.g. queueEvent before onPause). */
    fun release() {
        if (handle != 0L) {
            ProjectMNative.destroy(handle)
            handle = 0L
        }
        appliedQuality = null
    }

    companion object {
        private const val TAG = "polyorama-viz"
        const val SLOW_SECONDS = 3.0

        /** sysfs millidegrees (or plain degrees on some kernels); null if unreadable. */
        internal fun readTempC(path: String): Double? = try {
            val v = File(path).readText().trim().toDouble()
            if (v > 1000) v / 1000.0 else v
        } catch (e: Exception) {
            null
        }
    }
}
