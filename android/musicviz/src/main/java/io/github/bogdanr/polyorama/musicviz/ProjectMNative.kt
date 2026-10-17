package io.github.bogdanr.polyorama.musicviz

/**
 * JNI of `libpolyviz.so` (src/main/cpp/pmv_jni.cpp): projectM 4 + its playlist. Every call
 * except [pushPcm] must run on the GL thread that created the handle. Use [Visualizer].
 */
object ProjectMNative {
    interface Listener {
        fun onPresetSwitched(index: Int, path: String, hardCut: Boolean)
        fun onPresetFailed(path: String, message: String)
    }

    init { System.loadLibrary("polyviz") }

    @JvmStatic external fun create(w: Int, h: Int, meshX: Int, meshY: Int, fps: Int, textureDirs: Array<String>?, listener: Listener?): Long
    @JvmStatic external fun destroy(h: Long)
    @JvmStatic external fun setSize(h: Long, w: Int, hh: Int)
    /** Presets render at [rw]x[rh], the final copy upscales into the surface's [ow]x[oh]. */
    @JvmStatic external fun setRenderSize(h: Long, rw: Int, rh: Int, ow: Int, oh: Int)
    @JvmStatic external fun setFps(h: Long, fps: Int)
    @JvmStatic external fun render(h: Long)
    /** Any thread. [interleaved] holds frames*channels samples in -1..1; channels 1 or 2. */
    @JvmStatic external fun pushPcm(h: Long, interleaved: FloatArray, frames: Int, channels: Int)
    @JvmStatic external fun setParams(
        h: Long, beatSensitivity: Float, presetSeconds: Double, softCutSeconds: Double,
        hardCuts: Boolean, hardCutSeconds: Double, hardCutSensitivity: Float, fps: Int,
    )
    @JvmStatic external fun setMesh(h: Long, x: Int, y: Int)
    @JvmStatic external fun setLocked(h: Long, locked: Boolean)
    @JvmStatic external fun loadPresetFile(h: Long, path: String, smooth: Boolean)
    @JvmStatic external fun loadPresetData(h: Long, data: String, smooth: Boolean)
    @JvmStatic external fun playlistAddPath(h: Long, path: String, recurse: Boolean): Int
    @JvmStatic external fun playlistAdd(h: Long, path: String): Boolean
    @JvmStatic external fun playlistClear(h: Long)
    @JvmStatic external fun playlistSize(h: Long): Int
    @JvmStatic external fun playlistShuffle(h: Long, on: Boolean)
    @JvmStatic external fun playlistGo(h: Long, dir: Int, pos: Int, hard: Boolean): Int
    @JvmStatic external fun current(h: Long): String
    @JvmStatic external fun version(): String
}
