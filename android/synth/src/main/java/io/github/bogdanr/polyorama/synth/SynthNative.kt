package io.github.bogdanr.polyorama.synth

/**
 * JNI of `libpolysynth.so` (src/main/cpp/pse_jni.c, a mirror of pse.h). One engine per process;
 * every call is thread-safe. Use [Synth] rather than this class.
 */
object SynthNative {
    const val OUT_NONE = 0
    const val OUT_AAUDIO = 1

    // stats() layout
    const val ST_RUNNING = 0
    const val ST_OUTPUT = 1
    const val ST_RATE = 2
    const val ST_BLOCK = 3
    const val ST_CHANNELS = 4
    const val ST_LOAD_AVG = 5
    const val ST_LOAD_MAX = 6
    const val ST_BLOCKS = 7
    const val ST_FRAMES_OUT = 8
    const val ST_QUEUE_DROPS = 9
    const val ST_QUEUE_DEFERRED = 10
    const val ST_XRUNS = 11
    const val ST_BURST = 12
    const val ST_BUFFER = 13
    const val ST_CAPACITY = 14
    const val ST_PERF_MODE = 15
    const val ST_SHARING_MODE = 16
    const val ST_LATENCY_MS = 17
    const val ST_AMY_OOM = 18
    const val ST_N = 19

    init { System.loadLibrary("polysynth") }

    /** cfg = [output, maxOscs, maxVoices, reverb, chorus, echo, defaultSynths, tapFrames, lowLatency, bufferBursts]. */
    @JvmStatic external fun start(cfg: IntArray): Int
    @JvmStatic external fun stop()
    @JvmStatic external fun lastError(): String
    @JvmStatic external fun send(wire: String): Int
    @JvmStatic external fun sendAt(atMs: Long, wire: String): Int
    @JvmStatic external fun midiIn(bytes: ByteArray, off: Int, len: Int): Int
    /** Offline mode only: render [frames] interleaved stereo frames into [out]. */
    @JvmStatic external fun render(out: ShortArray, frames: Int): Int
    @JvmStatic external fun outputMute(enabled:Boolean)
    // The room's output renders the synth (pse.h) and, on a USB card, is a native thread of its own (pse_room.h).
    @JvmStatic external fun external(on: Boolean): Int
    @JvmStatic external fun externalOn(): Boolean
    @JvmStatic external fun pull(left: FloatArray, right: FloatArray, stems: FloatArray, frames: Int): Int
    @JvmStatic external fun pulledHeardAt(ns: Long)
    @JvmStatic external fun liveOpen(node: String, channels: Int, period: Int, periods: Int, plan: ByteArray): Int
    @JvmStatic external fun liveClose()
    @JvmStatic external fun liveTid(): Int
    @JvmStatic external fun livePlan(plan: ByteArray): Int
    @JvmStatic external fun livePlace(bus: Int, gains: FloatArray?)
    @JvmStatic external fun liveVolume(v: Float)
    @JvmStatic external fun liveFeed(pcm: FloatArray, offFrames: Int, frames: Int, channels: Int): Int
    @JvmStatic external fun liveFeedOn(on: Boolean)
    @JvmStatic external fun liveFeedHeard(): Long
    @JvmStatic external fun liveStats(out: DoubleArray, reset: Boolean)
    @JvmStatic external fun liveSilent(on: Boolean)
    @JvmStatic external fun liveTee(seconds: Int): Int
    @JvmStatic external fun liveTeeDone(): Long
    @JvmStatic external fun liveTeeTake(fd: Int): Int
    @JvmStatic external fun outputMuted():Boolean
    @JvmStatic external fun clockMs(): Long
    @JvmStatic external fun msForMonotonicNs(ns: Long): Long
    @JvmStatic external fun lightSilenceMs():Long
    @JvmStatic external fun lightEnable(enabled:Boolean)
    @JvmStatic external fun lightRead(dst:FloatArray):Int
    @JvmStatic external fun tapRead(dst: FloatArray, frames: Int, endFrame: LongArray?): Int
    @JvmStatic external fun busCapture(enabled: Boolean)
    @JvmStatic external fun busRead(bus: Int, dst: FloatArray, frames: Int, cursor: LongArray): Int
    @JvmStatic external fun tapsSelect(bus: Int)
    @JvmStatic external fun tapsRead(stage: Int, dst: FloatArray, frames: Int, endFrame: LongArray?): Int
    @JvmStatic external fun sampleLoad(preset: Int, pcm: ShortArray, frames: Int, channels: Int, rate: Int, midinote: Float, loopStart: Int, loopEnd: Int): Int
    @JvmStatic external fun sampleUnload(preset: Int): Int
    @JvmStatic external fun sampleBytes(): Int
    @JvmStatic external fun stats(out: DoubleArray, reset: Boolean)
}
