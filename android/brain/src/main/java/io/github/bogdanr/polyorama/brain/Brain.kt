package io.github.bogdanr.polyorama.brain

import java.io.Closeable

/**
 * The Universal Brain Model's EEG encoder (Meta FAIR, weights CC BY-NC 4.0) on one `.ubm` pack
 * (ubm-tiny-f32, ubm-tiny-int8, ubm-small-f32, ubm-small-int8; plan muse-lab-v1 UB3, UB5b).
 *
 * Input: a window prepared by core's BrainInput (4 channels TP9, AF7, AF8, TP10 at 200 Hz, robust
 * scaled, clamped to ±20), [nsamples] a multiple of [patch] up to [maxSamples] (8 s), channel rows
 * one after the other. Output: 4 * nsamples / patch data tokens, channel-major (row c * T + t), and
 * [registers] register tokens, [dim] floats each. One encode at a time per instance (calls are
 * serialised); an encode allocates nothing. It runs on [threads] threads (the caller and persistent
 * workers that inherit the priority of the thread that set the count); the results do not depend on
 * the count.
 */
class Brain private constructor(private var handle: Long) : Closeable {
    val dim: Int
    val depth: Int
    val heads: Int
    val registers: Int
    val patch: Int
    val maxSamples: Int
    val int8: Boolean

    init {
        val i = IntArray(7)
        BrainNative.info(handle, i)
        dim = i[0]; depth = i[1]; heads = i[2]; registers = i[3]; patch = i[4]; maxSamples = i[5]; int8 = i[6] != 0
    }

    /** Threads per encode (1..8). The walls default to 2: the scenes need the other cores. */
    var threads: Int = 1
        set(n) { synchronized(this) { field = BrainNative.setThreads(live(), n) } }

    /** The pack's JSON header: dimensions, licence, credit, hub commit, tensor table. */
    val header: String by lazy { synchronized(this) { BrainNative.header(live()) } }

    /** Positions (x y z per channel, MNI metres) the model saw for the Muse in pretraining. */
    val musePositions: FloatArray by lazy {
        FloatArray(CHANNELS * 3).also { synchronized(this) { check(BrainNative.musePositions(live(), it)) { "no Muse positions in the pack" } } }
    }

    fun tokenCount(nsamples: Int) = CHANNELS * nsamples / patch

    /**
     * Encodes [x] (4 x [nsamples]); [tokens] needs tokenCount(nsamples) * dim floats, [registersOut]
     * registers * dim (either may be null). [positions] defaults to [musePositions].
     */
    fun encode(x: FloatArray, nsamples: Int, tokens: FloatArray?, registersOut: FloatArray?, positions: FloatArray = musePositions) {
        require(nsamples in patch..maxSamples && nsamples % patch == 0) { "nsamples $nsamples: a multiple of $patch up to $maxSamples" }
        require(x.size >= CHANNELS * nsamples) { "x holds ${x.size} floats, needs ${CHANNELS * nsamples}" }
        require(positions.size >= CHANNELS * 3)
        require(tokens == null || tokens.size >= tokenCount(nsamples) * dim)
        require(registersOut == null || registersOut.size >= registers * dim)
        synchronized(this) {
            check(BrainNative.encode(live(), x, nsamples, positions, tokens, registersOut) == 0) { "encode failed" }
        }
    }

    /** The last encode: elapsed ms, CPU ms of all its threads, and ms per stage ([STAGE_NAMES]). */
    class Stats(val elapsedMs: Double, val cpuMs: Double, val stageMs: DoubleArray)

    fun lastStats(): Stats {
        val v = DoubleArray(2 + BrainNative.STAGES)
        synchronized(this) { BrainNative.stats(live(), v) }
        return Stats(v[0], v[1], v.copyOfRange(2, v.size))
    }

    private fun live(): Long = handle.also { check(it != 0L) { "Brain closed" } }

    override fun close() {
        synchronized(this) {
            if (handle != 0L) BrainNative.free(handle)
            handle = 0L
        }
    }

    companion object {
        const val CHANNELS = 4
        const val DEFAULT_THREADS = 2
        val CHANNEL_NAMES = listOf("TP9", "AF7", "AF8", "TP10")
        val STAGE_NAMES: List<String> by lazy { List(BrainNative.STAGES) { BrainNative.stageName(it) } }
        /** Built with the NEON kernels (every wall build). */
        val neon: Boolean get() = BrainNative.neon()

        /** Loads (maps) a `.ubm` file; throws IOException when it is missing or not a valid pack. */
        fun load(path: String, threads: Int = DEFAULT_THREADS): Brain = Brain(BrainNative.load(path)).also { it.threads = threads }
    }
}
