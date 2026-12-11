package io.github.bogdanr.polyorama.brain

/** JNI of `libpolybrain.so` (src/main/cpp/ubm_jni.c). Use [Brain]. */
object BrainNative {
    init { System.loadLibrary("polybrain") }

    /** Handle of a loaded model; throws IOException with the loader's reason. */
    @JvmStatic external fun load(path: String): Long
    @JvmStatic external fun free(h: Long)
    /** [dim, depth, heads, registers, patch, maxSamples, int8] into [out] (7 ints). */
    @JvmStatic external fun info(h: Long, out: IntArray)
    @JvmStatic external fun header(h: Long): String
    @JvmStatic external fun musePositions(h: Long, out: FloatArray): Boolean
    /** Threads per encode, the caller included; returns the number in effect. */
    @JvmStatic external fun setThreads(h: Long, n: Int): Int
    @JvmStatic external fun neon(): Boolean
    /** Of the last encode: [elapsed ms, CPU ms of all its threads, stage ms...] (2 + STAGES doubles). */
    @JvmStatic external fun stats(h: Long, out: DoubleArray)
    @JvmStatic external fun stageName(i: Int): String
    @JvmStatic external fun encode(h: Long, x: FloatArray, nsamples: Int, pos: FloatArray, tokens: FloatArray?, registers: FloatArray?): Int

    /** UBM_STAGES of ubm.h. */
    const val STAGES = 7
}
