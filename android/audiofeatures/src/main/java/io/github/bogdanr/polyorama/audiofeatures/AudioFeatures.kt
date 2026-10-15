package io.github.bogdanr.polyorama.audiofeatures

import java.io.Closeable

/**
 * Onset, beat/tempo, pitch and note tracking (aubio) on one mono stream. Feed it samples from
 * any thread (one at a time) with [process]; discrete events go to [listener] synchronously
 * with their stream position in samples, continuous values come from [state].
 *
 * Typical uses: stomp/landing timing from the Kinect microphones (ONSET), beat-synced lights
 * and visuals from a microphone or player (TEMPO), sing/whistle-to-note (NOTES, PITCH).
 * Position -> time: pos / sampleRate seconds after the first sample fed (or the last [reset]).
 */
class AudioFeatures(
    val sampleRate: Int,
    features: Set<Feature>,
    /** Analysis step: 256 at 48 kHz = 5.3 ms resolution. */
    val hop: Int = 256,
    /** Window: 1024 for onsets/tempo, 2048 for pitch/notes down to ~E2. */
    val window: Int = 1024,
    /** aubio onset method: specflux (default), hfc, complex, energy, ... */
    onsetMethod: String? = null,
    /** <= 0 keeps aubio's default threshold. */
    onsetThreshold: Float = 0f,
    /** Below this level (dB) nothing is detected. */
    silenceDb: Float = -70f,
) : Closeable {

    enum class Feature(val bit: Int) { ONSET(1), TEMPO(2), PITCH(4), NOTES(8), LEVEL(16) }

    sealed interface Event {
        val pos: Long
        data class Onset(override val pos: Long, val strength: Float) : Event
        data class Beat(override val pos: Long, val bpm: Float, val confidence: Float) : Event
        data class NoteOn(override val pos: Long, val note: Int, val velocity: Int) : Event
        data class NoteOff(override val pos: Long, val note: Int) : Event
    }

    data class State(
        val bpm: Double,
        val bpmConfidence: Double,
        val pitchHz: Double,
        val pitchConfidence: Double,
        val levelDb: Double,
        val pos: Long,
        val droppedEvents: Long,
    )

    fun interface Listener {
        fun onEvent(e: Event)
    }

    var listener: Listener? = null

    private var handle = AudioFeaturesNative.create(
        sampleRate, hop, window, features.fold(0) { acc, f -> acc or f.bit },
        onsetMethod, onsetThreshold, silenceDb,
    ).also { require(it != 0L) { "aubio setup failed (rate $sampleRate hop $hop window $window)" } }

    private val kinds = IntArray(AudioFeaturesNative.MAX_EVENTS)
    private val pos = LongArray(AudioFeaturesNative.MAX_EVENTS)
    private val va = FloatArray(AudioFeaturesNative.MAX_EVENTS)
    private val vb = FloatArray(AudioFeaturesNative.MAX_EVENTS)
    private val st = DoubleArray(7)

    /** Mono samples in -1..1. Returns the number of events delivered. */
    @Synchronized
    fun process(samples: FloatArray, off: Int = 0, n: Int = samples.size - off): Int {
        check(handle != 0L) { "closed" }
        var done = 0
        var events = 0
        // Bound each native call so one call can't produce more events than the buffers hold.
        val chunk = hop * 32
        while (done < n) {
            val k = minOf(chunk, n - done)
            val m = AudioFeaturesNative.process(handle, samples, off + done, k, kinds, pos, va, vb)
            val l = listener
            if (l != null) for (i in 0 until m) l.onEvent(toEvent(i))
            events += m
            done += k
        }
        return events
    }

    private fun toEvent(i: Int): Event = when (kinds[i]) {
        1 -> Event.Onset(pos[i], va[i])
        2 -> Event.Beat(pos[i], va[i], vb[i])
        3 -> Event.NoteOn(pos[i], Math.round(va[i]), Math.round(vb[i]))
        else -> Event.NoteOff(pos[i], Math.round(va[i]))
    }

    @Synchronized
    fun state(): State {
        check(handle != 0L) { "closed" }
        AudioFeaturesNative.state(handle, st)
        return State(st[0], st[1], st[2], st[3], st[4], st[5].toLong(), st[6].toLong())
    }

    @Synchronized
    fun reset() {
        if (handle != 0L) AudioFeaturesNative.reset(handle)
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) AudioFeaturesNative.destroy(handle)
        handle = 0L
    }
}
