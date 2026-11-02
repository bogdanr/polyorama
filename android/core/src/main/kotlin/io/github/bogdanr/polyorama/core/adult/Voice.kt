package io.github.bogdanr.polyorama.core.adult

import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * The room's voice from the Kinect microphones (adult-muse plan v1, 7-8), pure so it can be tested.
 *
 * - [mic] 0..1: a leaky sum of voice events above the noise floor (rise on each event, fall over
 *   [FALL_S]); events from a busy direction (a TV or our own speaker, kaudio's `source` flag) and
 *   events right after a heartbeat note we played ([ownBeat]) don't count.
 * - Voice blooms: a voice event's direction is matched to the nearest person's horizontal angle;
 *   [blooms] counts them and [bloomId] names the person. The microphone array's sign against the
 *   body tracker's x is learned (from moments with exactly one real person in view) and kept by the
 *   caller ([sign], [signVotes]); until it is known no bloom is placed.
 */
class Voice(sign: Int = 0, votes: Int = 0) {
    class Ev(val atMs: Long, val kind: String, val aboveFloorDb: Float, val azDeg: Float, val fromSource: Boolean)

    var mic = 0f; private set
    var blooms = 0; private set
    var bloomId = -1; private set
    /** +1 / -1 once learned, 0 unknown. */
    var sign = sign; private set
    var signVotes = votes; private set
    /** Voice events accepted (for the readiness line and tests). */
    var heard = 0; private set
    private var plus = max(0, votes) * (if (sign > 0) 1 else 0)
    private var minus = max(0, votes) * (if (sign < 0) 1 else 0)
    private var lastBloomMs = -1_000_000L
    private val beats = ArrayDeque<Long>()

    /** A heartbeat note we play at [atMs] (elapsedRealtime): its echo must not count as voice. */
    fun ownBeat(atMs: Long) {
        beats.addLast(atMs)
        while (beats.size > 32) beats.removeFirst()
    }

    private fun echo(atMs: Long): Boolean = beats.any { atMs - it in -40L..OWN_GATE_MS }

    /**
     * Feeds the events since the last call ([evs], oldest first) at [nowMs] with [dtS] since then;
     * [people] = the tracked people, [real] = ids of real (not simulated) people.
     */
    fun step(nowMs: Long, dtS: Float, evs: List<Ev>, people: List<BodyFrame.Person>, real: Set<Int>) {
        mic *= exp(-dtS / FALL_S)
        for (e in evs) {
            if (e.kind != "voice" && e.kind != "voice_start") continue
            if (e.fromSource || echo(e.atMs)) continue
            val k = ((e.aboveFloorDb - FLOOR_DB) / SPAN_DB).coerceIn(0f, 1f)
            if (k <= 0f) continue
            heard++
            if (k > mic) mic += (k - mic) * 0.5f
            if (!e.azDeg.isFinite()) continue
            learn(e.azDeg, people, real)
            if (sign == 0 || e.atMs - lastBloomMs < BLOOM_GAP_MS) continue
            val who = match(e.azDeg * sign, people) ?: continue
            blooms++; bloomId = who.id; lastBloomMs = e.atMs
        }
    }

    /** One real person in view and a clear direction: a vote for the sign that points at them. */
    private fun learn(az: Float, people: List<BodyFrame.Person>, real: Set<Int>) {
        val reals = people.filter { it.id in real }
        if (reals.size != 1) return
        val a = angleOf(reals[0])
        if (abs(a) < 8f || abs(az) < 8f) return // too central to tell the sides apart
        if ((a > 0) == (az > 0)) plus++ else minus++
        val total = plus + minus
        if (total >= MIN_VOTES) {
            val s = if (plus >= minus) 1 else -1
            val agree = max(plus, minus).toFloat() / total
            if (agree >= 0.75f) { sign = s; signVotes = total }
        }
    }

    companion object {
        const val FLOOR_DB = 6f
        const val SPAN_DB = 24f
        const val FALL_S = 4f
        const val OWN_GATE_MS = 120L
        const val BLOOM_GAP_MS = 1500L
        const val MIN_VOTES = 5
        const val MATCH_DEG = 20f

        /** A person's horizontal angle from the camera axis, degrees (+ = +x). */
        fun angleOf(p: BodyFrame.Person): Float = Math.toDegrees(atan2(p.x.toDouble(), max(0.3f, p.z).toDouble())).toFloat()

        /** The person nearest [azDeg] (already in the tracker's sign), within [MATCH_DEG]. */
        fun match(azDeg: Float, people: List<BodyFrame.Person>): BodyFrame.Person? =
            people.minByOrNull { abs(angleOf(it) - azDeg) }?.takeIf { abs(angleOf(it) - azDeg) <= MATCH_DEG }
    }
}

/**
 * The room's rhythm (movement, breath) from aubio's tempo on the microphones: a tempo the pad may
 * follow when it is confident and recent, else 0. Smoothed so the music never lurches.
 */
class Rhythm {
    var bpm = 0f; private set
    private var lastMs = -1_000_000L

    fun beat(atMs: Long, tempo: Float, confidence: Float) {
        if (confidence < MIN_CONF || tempo !in 50f..160f) return
        // aubio may lock on double or half time: fold toward the current value.
        var t = tempo
        if (bpm > 0f) { while (t > bpm * 1.5f) t /= 2f; while (t < bpm / 1.5f) t *= 2f }
        bpm = if (bpm <= 0f) t else bpm + (t - bpm) * 0.15f
        lastMs = atMs
    }

    /** The tempo to follow at [nowMs], or 0 when the room has gone quiet ([STALE_MS]). */
    fun now(nowMs: Long): Float = if (nowMs - lastMs <= STALE_MS) bpm else 0f

    companion object {
        const val MIN_CONF = 0.25f
        const val STALE_MS = 6000L
    }
}
