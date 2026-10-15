package io.github.bogdanr.polyorama.audiofeatures

/** JNI of `libpolyafx.so` (src/main/cpp/afx_jni.c). Use [AudioFeatures]. */
object AudioFeaturesNative {
    const val MAX_EVENTS = 256

    init { System.loadLibrary("polyafx") }

    @JvmStatic external fun create(rate: Int, hop: Int, win: Int, features: Int, method: String?, threshold: Float, silenceDb: Float): Long
    @JvmStatic external fun destroy(h: Long)
    @JvmStatic external fun reset(h: Long)
    @JvmStatic external fun process(
        h: Long, samples: FloatArray, off: Int, n: Int,
        kinds: IntArray, pos: LongArray, a: FloatArray, b: FloatArray,
    ): Int
    /** [bpm, bpmConfidence, pitchHz, pitchConfidence, levelDb, pos, dropped] */
    @JvmStatic external fun state(h: Long, out: DoubleArray)
}
