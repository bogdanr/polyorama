package io.github.bogdanr.polyorama.synth

import java.util.Locale

/**
 * The process-wide synth engine (AMY + AAudio). Several users (an ambient scene, a Kinect
 * instrument, the Synth Lab, the music player) share one engine: each [acquire]s it and
 * [release]s it; the engine stops when the last user leaves. The first user's [Config] wins.
 *
 * Messages are AMY wire strings (https://github.com/shorepine/amy, docs/api.md), e.g.
 * `i1iv8K256Z` (synth 1 = 8-voice piano) and `i1n60l0.8Z` (note 60, velocity 0.8).
 * Scheduling: [nowMs] is the engine clock (rendered samples); [msAtNanoTime] maps a
 * System.nanoTime() moment (e.g. a Kinect impact time) to the engine time heard then.
 */
object Synth {
    data class Config(
        val output: Int = SynthNative.OUT_AAUDIO,
        val maxOscs: Int = 512,
        val maxVoices: Int = 64,
        val reverb: Boolean = true,
        val chorus: Boolean = true,
        val echo: Boolean = true,
        /** AMY's MIDI-ready synths: Juno ch 1, DX7 ch 2, drums ch 10, ... */
        val defaultSynths: Boolean = true,
        val tapFrames: Int = 8192,
        val lowLatency: Boolean = true,
        /** AAudio buffer in bursts; 0 = auto: one burst, one more per underrun (lowest that doesn't crackle). */
        val bufferBursts: Int = 0,
    ) {
        internal fun toArray() = intArrayOf(
            output, maxOscs, maxVoices, b(reverb), b(chorus), b(echo), b(defaultSynths),
            tapFrames, b(lowLatency), bufferBursts,
        )

        private fun b(v: Boolean) = if (v) 1 else 0
    }

    data class Stats(
        val running: Boolean,
        val sampleRate: Int,
        val blockFrames: Int,
        val loadAvg: Double,
        val loadMax: Double,
        val blocks: Long,
        val queueDrops: Long,
        val queueDeferred: Long,
        val xruns: Int,
        val burstFrames: Int,
        val bufferFrames: Int,
        val bufferCapacity: Int,
        val lowLatency: Boolean,
        val exclusive: Boolean,
        val latencyMs: Double,
        val amyOom: Long,
    )

    /** AMY's piano (additive, University of Iowa analysis) and other built-in patch numbers. */
    const val PATCH_JUNO_FIRST = 0
    const val PATCH_DX7_FIRST = 128
    const val PATCH_PIANO = 256

    private val lock = Any()
    private var users = 0

    /** Starts the engine if needed. Throws if the output can't be opened. */
    fun acquire(config: Config = Config()) {
        val started = synchronized(lock) {
            val first = users == 0
            if (first) {
                runCatching { beforeStart?.invoke() }
                val r = SynthNative.start(config.toArray())
                if (r != 0) throw IllegalStateException("synth start failed ($r): ${SynthNative.lastError()}")
            }
            users++
            first
        }
        if (started) runCatching { onRunning?.invoke(true) }
    }

    fun release() {
        val stopped = synchronized(lock) {
            if (users == 0) return
            if (--users == 0) { SynthNative.stop(); true } else false
        }
        if (stopped) runCatching { onRunning?.invoke(false) }
    }

    /**
     * Asked just before the engine starts: the room's output says here that it will render it ([redirectToRoom]), so the
     * synth does not first open a stream of its own (on the very card the room's output is about to take). Quick, and
     * under the lock: no call back into this object but that one.
     */
    @Volatile var beforeStart: (() -> Unit)? = null

    /** Told when the engine starts and when it stops (the room's mixer opens its output for it). Never under the lock. */
    @Volatile var onRunning: ((Boolean) -> Unit)? = null

    /**
     * The room's speakers: while on, the synth has no output of its own, and the room's output renders it, a block at
     * a time ([pull], or [Live] by itself). So there is one clock, the room's card, and no gap between the synth and
     * it. Off: the synth opens its own output again where its clock stands. May take a moment (a stream opens or
     * closes). Only the room's output turns it on, and only while it runs: a synth nobody pulls stands still.
     */
    fun redirectToRoom(enabled: Boolean) { SynthNative.external(enabled) }
    val redirectedToRoom: Boolean get() = SynthNative.externalOn()

    /**
     * The next [frames] (at most 1920) of the synth: its stereo mix, and in [stems] the captured buses 4..7 one after
     * the other. Returns a bit per bus that has sound of its own in [stems] (the others there are untouched), or -1:
     * the engine is off, nothing was written. Then say when the last of it will be heard ([pulledHeardAt]).
     */
    fun pull(left: FloatArray, right: FloatArray, stems: FloatArray, frames: Int): Int = SynthNative.pull(left, right, stems, frames)
    fun pulledHeardAt(ns: Long) = SynthNative.pulledHeardAt(ns)

    /**
     * The room's live output: a native real-time thread that renders the synth, places its buses between the speakers
     * and writes the USB card itself (`pse_room.h`). Everything else the room plays is fed to it, finished ([feed]).
     */
    object Live {
        class Stats(v: DoubleArray) {
            /** 0 closed, 1 playing, 2 failed ([error], an errno). */
            val state = v[0].toInt(); val error = v[1].toInt()
            val period = v[2].toInt(); val periods = v[3].toInt()
            val xruns = v[4].toInt(); val feedShort = v[5].toInt(); val feedWaiting = v[6].toInt()
            /** What is written now is heard this much later. */
            val delayMs = v[7]
            val blockMaxMs = v[8] / 1000; val lateMaxMs = v[9] / 1000; val cpuPct = v[10]; val limiter = v[11]
            val frames = v[12].toLong()
        }
        /** 0, or -errno: -16 Android has the card open, -13 the node is not ours to open. [plan]: core's ReceiverPlan. */
        fun open(node: String, channels: Int, period: Int, periods: Int, plan: ByteArray) = SynthNative.liveOpen(node, channels, period, periods, plan)
        fun close() = SynthNative.liveClose()
        val tid: Int get() = SynthNative.liveTid()
        fun plan(plan: ByteArray) = SynthNative.livePlan(plan)
        /** Where bus 4..7 is heard, a gain per speaker (FL FR C LFE RL RR); null = not played here. */
        fun place(bus: Int, gains: FloatArray?) = SynthNative.livePlace(bus, gains)
        fun volume(v: Float) = SynthNative.liveVolume(v)
        /** Frames taken (what fits), or -1: closed. */
        fun feed(pcm: FloatArray, offFrames: Int, frames: Int, channels: Int) = SynthNative.liveFeed(pcm, offFrames, frames, channels)
        fun feedOn(on: Boolean) = SynthNative.liveFeedOn(on)
        /** When the next frame fed is heard (System.nanoTime); 0 while its cushion fills: feed silence until it is known. */
        fun feedHeardNs(): Long = SynthNative.liveFeedHeard()
        fun stats(reset: Boolean = false) = Stats(DoubleArray(13).also { SynthNative.liveStats(it, reset) })
        fun silent(on: Boolean) = SynthNative.liveSilent(on)
        fun tee(seconds: Int) = SynthNative.liveTee(seconds) == 0
        /** 0 no recording, 1 running, else done: when its first frame was heard (System.nanoTime). */
        fun teeDone(): Long = SynthNative.liveTeeDone()
        fun teeTake(fd: Int): Int = SynthNative.liveTeeTake(fd)
    }

    val running: Boolean get() = synchronized(lock) { users > 0 }

    // ---- samples (the sampler) -------------------------------------------------------------------------------
    /** The first PCM preset number a loaded sample may take; the engine's built-in drum samples are below it. */
    const val SAMPLE_FIRST = 1000
    private var samplePreset = SAMPLE_FIRST

    /**
     * Puts a recording into the engine's memory (mono or interleaved stereo, any rate) and returns the PCM preset
     * it can be played as (an oscillator "w7p<preset>"), or -1 (engine not running, no memory). Every load gets a
     * number of its own, so one that still sounds is never replaced under its oscillator: point the oscillator at
     * the new number, then [unloadSample] the old. The sound goes round from [loopEnd] back to [loopStart] for as
     * long as its note is held; [loopEnd] 0 = the whole sample, -1 = it never goes round.
     * An engine that stops forgets its samples ([onRunning]): load them again.
     */
    fun loadSample(pcm: ShortArray, frames: Int, channels: Int, rate: Int, loopStart: Int = 0, loopEnd: Int = -1): Int {
        val preset = synchronized(lock) {
            if (users == 0) return -1
            if (samplePreset >= 0xFFFE) samplePreset = SAMPLE_FIRST
            samplePreset++
        }
        return if (SynthNative.sampleLoad(preset, pcm, frames, channels, rate, 60f, loopStart, loopEnd) == 0) preset else -1
    }

    /** Frees a loaded sample at the engine's next block; whatever still plays it is stopped. */
    fun unloadSample(preset: Int) { if (preset >= SAMPLE_FIRST) SynthNative.sampleUnload(preset) }

    /** The memory loaded samples hold, in bytes. */
    val sampleBytes: Int get() = SynthNative.sampleBytes()

    /** Plays the wire message as soon as possible (next block, ~2.7 ms). False if the queue is full. */
    fun send(wire: String): Boolean = SynthNative.send(wire) == 0

    /** Plays the wire message at engine time [atMs] (past times play at once). */
    fun sendAt(atMs: Long, wire: String): Boolean = SynthNative.sendAt(atMs, wire) == 0

    fun midiIn(bytes: ByteArray, off: Int = 0, len: Int = bytes.size): Boolean =
        SynthNative.midiIn(bytes, off, len) == 0

    fun nowMs(): Long = SynthNative.clockMs()

    /** Engine time heard at System.nanoTime() [ns], or -1 before the output reported timing. */
    fun msAtNanoTime(ns: Long): Long = SynthNative.msForMonotonicNs(ns)

    // --- convenience wrappers around common wire messages ---------------------------------------

    fun loadPatch(synth: Int, patch: Int, voices: Int) = send("i${synth}iv${voices}K${patch}Z")

    fun noteOn(synth: Int, note: Int, velocity: Float, atMs: Long = -1) =
        wire(atMs, "i${synth}n${note}l${f(velocity.coerceIn(0.001f, 1f))}Z")

    fun noteOff(synth: Int, note: Int, atMs: Long = -1) = wire(atMs, "i${synth}n${note}l0Z")

    /** Drops pending events and releases every sounding note (AMY RESET_EVENTS | RESET_ALL_NOTES). */
    fun panic() = send("S${65536 or 131072}Z")

    private fun wire(atMs: Long, m: String) = if (atMs < 0) send(m) else sendAt(atMs, m)

    private fun f(v: Float) = String.format(Locale.ROOT, "%.3f", v)

    // --- analysis and health --------------------------------------------------------------------

    /**
     * Newest [frames] samples of the mono mix (oldest first) into [dst]; returns the count.
     * [endFrame], if given, receives the output frame index just after the last sample.
     */
    /** Observation only: does not redirect/mute any bus or create another audio engine. */
    /** Silent diagnostics: mute final output/stems while retaining real render work and taps. */
    fun muteOutputForDiagnostics(enabled:Boolean)=SynthNative.outputMute(enabled)
    val outputMutedForDiagnostics:Boolean get()=SynthNative.outputMuted()
    fun observeLight(enabled:Boolean) = SynthNative.lightEnable(enabled)
    fun readLight(dst:FloatArray):Int = SynthNative.lightRead(dst)
    fun lightSilenceMs():Long = SynthNative.lightSilenceMs()

    fun tap(dst: FloatArray, frames: Int = dst.size, endFrame: LongArray? = null): Int =
        SynthNative.tapRead(dst, frames, endFrame)

    /** Post-effects stems for room routing; only the instrument's buses are redirected. */
    fun captureInstrumentBuses(enabled: Boolean) = SynthNative.busCapture(enabled)
    fun readInstrumentBus(bus: Int, dst: FloatArray, cursor: LongArray): Int =
        SynthNative.busRead(bus, dst, dst.size, cursor)

    /**
     * VMS-1 taps (plan VMS-1 v1, 6.4): which bus to watch (4..11; -1 = none). Passive: the sound is unchanged.
     */
    fun tapsSelect(bus: Int) = SynthNative.tapsSelect(bus)

    /**
     * The last [frames] mono samples of the watched bus at [stage]: [TAP_OSC] the oscillators before the
     * envelope, [TAP_ENV] after it, [TAP_FILTER] after envelope and filter, [TAP_DRIVE], [TAP_ECHO], [TAP_REVERB]. Reads of
     * different stages that return the same [endFrame] cover the same moment.
     */
    fun tapsRead(stage: Int, dst: FloatArray, frames: Int = dst.size, endFrame: LongArray? = null): Int =
        SynthNative.tapsRead(stage, dst, frames, endFrame)

    const val TAP_OSC = 0
    const val TAP_FILTER = 1
    const val TAP_DRIVE = 2
    const val TAP_ECHO = 3
    const val TAP_REVERB = 4
    /** After the envelope, before the filter. */
    const val TAP_ENV = 5

    fun stats(reset: Boolean = false): Stats {
        val v = DoubleArray(SynthNative.ST_N)
        SynthNative.stats(v, reset)
        return Stats(
            running = v[SynthNative.ST_RUNNING] != 0.0,
            sampleRate = v[SynthNative.ST_RATE].toInt(),
            blockFrames = v[SynthNative.ST_BLOCK].toInt(),
            loadAvg = v[SynthNative.ST_LOAD_AVG],
            loadMax = v[SynthNative.ST_LOAD_MAX],
            blocks = v[SynthNative.ST_BLOCKS].toLong(),
            queueDrops = v[SynthNative.ST_QUEUE_DROPS].toLong(),
            queueDeferred = v[SynthNative.ST_QUEUE_DEFERRED].toLong(),
            xruns = v[SynthNative.ST_XRUNS].toInt(),
            burstFrames = v[SynthNative.ST_BURST].toInt(),
            bufferFrames = v[SynthNative.ST_BUFFER].toInt(),
            bufferCapacity = v[SynthNative.ST_CAPACITY].toInt(),
            lowLatency = v[SynthNative.ST_PERF_MODE].toInt() == 12, // AAUDIO_PERFORMANCE_MODE_LOW_LATENCY
            exclusive = v[SynthNative.ST_SHARING_MODE].toInt() == 0, // AAUDIO_SHARING_MODE_EXCLUSIVE
            latencyMs = v[SynthNative.ST_LATENCY_MS],
            amyOom = v[SynthNative.ST_AMY_OOM].toLong(),
        )
    }
}
