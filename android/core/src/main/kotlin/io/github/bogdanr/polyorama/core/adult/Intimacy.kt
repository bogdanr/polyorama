package io.github.bogdanr.polyorama.core.adult

import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.KinectCam
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * One frame's reading of the couple (adult plan v2, 3.1), before any smoothing:
 * - [labels]: per cell 0 = empty, 1 = person A, 2 = person B, 3 = anyone else (a merged blob
 *   is split between A and B by the nearer box centre, so both keep their own glow while touching);
 * - [a]/[b]: the two people closest to each other (null when fewer are in view);
 * - [gapM]: the outline gap between A and B in metres (0 when their outlines merge);
 * - [nearA]/[nearB]: the closest cells of the two outlines (the thread's ends), x/y in cells;
 * - [touchU]/[touchV]: where they meet (cells), or -1.
 */
class BodyRead(
    val w: Int, val h: Int,
    val labels: ByteArray,
    val a: BodyFrame.Person?, val b: BodyFrame.Person?,
    val merged: Boolean,
    val gapM: Float,
    val nearA: IntArray?, val nearB: IntArray?,
    val touchU: Float, val touchV: Float,
) {
    companion object {
        /** Gap reported when fewer than two people are in view. */
        const val FAR = 9f

        /** Work arrays of [of], reused per thread (the hub reads ~15 frames a second; fresh
         *  full-grid arrays each time kept the GC busy on the projector). */
        private class Scratch(n: Int) {
            val comp = IntArray(n); val stack = IntArray(n); val members = IntArray(n)
            val inA = IntArray(n); val inB = IntArray(n)
            val dist = IntArray(n); val from = IntArray(n); val q = IntArray(n)
        }
        private val scratch = ThreadLocal<Scratch>()
        private fun scratch(n: Int): Scratch =
            scratch.get()?.takeIf { it.comp.size == n } ?: Scratch(n).also { scratch.set(it) }

        /** Reads [s] (see the class doc). Pure function of the grid and the records. */
        fun of(s: BodyScene): BodyRead {
            val w = s.w; val h = s.h
            val labels = ByteArray(w * h)
            for (i in labels.indices) if (s.cells[i].toInt() != 0) labels[i] = 3
            val people = s.people
            // The pair standing closest to each other.
            var a: BodyFrame.Person? = null; var b: BodyFrame.Person? = null
            var best = Float.MAX_VALUE
            for (i in people.indices) for (j in i + 1 until people.size) {
                val d = hypot(people[i].x - people[j].x, people[i].z - people[j].z)
                if (d < best) { best = d; a = people[i]; b = people[j] }
            }
            if (a == null || b == null) {
                // One person (or none): everybody is "A" so they still glow.
                for (i in labels.indices) if (labels[i].toInt() == 3) labels[i] = 1
                return BodyRead(w, h, labels, people.firstOrNull(), null, false, FAR, null, null, -1f, -1f)
            }
            // Image-left one is A, so the hues stay put while they turn around each other.
            if ((a.u0 + a.u1) > (b.u0 + b.u1)) { val t = a; a = b; b = t }
            val kx = s.kx; val ky = s.ky
            val sc = scratch(w * h)
            val comp = sc.comp; java.util.Arrays.fill(comp, -1)
            val stack = sc.stack
            var nComp = 0
            // Plain int lists (boxed ArrayList<Int> cost the hub thread and the GC most of its time).
            val inA = sc.inA; var nA = 0
            val inB = sc.inB; var nB = 0
            val members = sc.members
            for (start in 0 until w * h) {
                if (labels[start].toInt() == 0 || comp[start] >= 0) continue
                var sp = 0; stack[sp++] = start; comp[start] = nComp
                var na = 0; var nb = 0; var n = 0
                while (sp > 0) {
                    val c = stack[--sp]; members[n++] = c
                    val x = c % w; val y = c / w
                    if (inBox(a, x, y, kx, ky)) na++
                    if (inBox(b, x, y, kx, ky)) nb++
                    if (x > 0) { val q = c - 1; if (labels[q].toInt() != 0 && comp[q] < 0) { comp[q] = nComp; stack[sp++] = q } }
                    if (x < w - 1) { val q = c + 1; if (labels[q].toInt() != 0 && comp[q] < 0) { comp[q] = nComp; stack[sp++] = q } }
                    if (y > 0) { val q = c - w; if (labels[q].toInt() != 0 && comp[q] < 0) { comp[q] = nComp; stack[sp++] = q } }
                    if (y < h - 1) { val q = c + w; if (labels[q].toInt() != 0 && comp[q] < 0) { comp[q] = nComp; stack[sp++] = q } }
                }
                nComp++
                if (n < 3) continue // speckle
                val shareA = na.toFloat() / n; val shareB = nb.toFloat() / n
                when {
                    shareA >= 0.15f && shareB >= 0.15f -> { // one blob over both: merged
                        for (k in 0 until n) {
                            val c = members[k]
                            if (nearerA(a, b, (c % w + 0.5f) * kx, (c / w + 0.5f) * ky)) inA[nA++] = c else inB[nB++] = c
                        }
                    }
                    shareA > shareB && shareA > 0.3f -> { System.arraycopy(members, 0, inA, nA, n); nA += n }
                    shareB > 0.3f -> { System.arraycopy(members, 0, inB, nB, n); nB += n }
                }
            }
            for (k in 0 until nA) labels[inA[k]] = 1
            for (k in 0 until nB) labels[inB[k]] = 2
            // A merged blob: a component holding cells of both.
            val compsA = BooleanArray(nComp)
            for (k in 0 until nA) compsA[comp[inA[k]]] = true
            var merged = false
            for (k in 0 until nB) if (compsA[comp[inB[k]]]) { merged = true; break }
            // Outline gap: chessboard BFS from A's cells, read at B's.
            val dist = sc.dist; java.util.Arrays.fill(dist, Int.MAX_VALUE)
            val from = sc.from; java.util.Arrays.fill(from, -1)
            val q = sc.q; var qh = 0; var qt = 0
            for (k in 0 until nA) { val c = inA[k]; dist[c] = 0; from[c] = c; q[qt++] = c }
            while (qh < qt) {
                val c = q[qh++]; val x = c % w; val y = c / w
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx; val ny = y + dy
                    if (nx !in 0 until w || ny !in 0 until h) continue
                    val n = ny * w + nx
                    if (dist[n] == Int.MAX_VALUE) { dist[n] = dist[c] + 1; from[n] = from[c]; q[qt++] = n }
                }
            }
            var bestB = -1
            for (k in 0 until nB) { val c = inB[k]; if (bestB < 0 || dist[c] < dist[bestB]) bestB = c }
            if (bestB < 0 || dist[bestB] == Int.MAX_VALUE) {
                return BodyRead(w, h, labels, a, b, false, FAR, null, null, -1f, -1f)
            }
            val ca = from[bestB]
            val nearA = intArrayOf(ca % w, ca / w); val nearB = intArrayOf(bestB % w, bestB / w)
            val depth = max(0.5f, (a.dist + b.dist) / 2f)
            val cellsGap = if (merged) 0 else max(0, dist[bestB] - 1)
            val gap = cellsGap * depth / KinectCam.focalCells(w)
            // Where they meet: the mean of the cells on the A/B seam (merged), else the gap's middle.
            var tu = -1f; var tv = -1f
            if (merged) {
                var su = 0f; var sv = 0f; var n = 0
                for (k in 0 until nA) {
                    val c = inA[k]
                    val x = c % w; val y = c / w
                    val seam = (x > 0 && labels[c - 1].toInt() == 2) || (x < w - 1 && labels[c + 1].toInt() == 2) ||
                        (y > 0 && labels[c - w].toInt() == 2) || (y < h - 1 && labels[c + w].toInt() == 2)
                    if (seam) { su += x + 0.5f; sv += y + 0.5f; n++ }
                }
                if (n > 0) { tu = su / n; tv = sv / n }
            }
            if (tu < 0f) { tu = (nearA[0] + nearB[0] + 1) / 2f; tv = (nearA[1] + nearB[1] + 1) / 2f }
            return BodyRead(w, h, labels, a, b, merged, gap, nearA, nearB, tu, tv)
        }

        /** Mask cell ([x], [y]) lies in [p]'s box (box grid: [kx]/[ky] units per cell). */
        private fun inBox(p: BodyFrame.Person, x: Int, y: Int, kx: Float, ky: Float): Boolean {
            val gu = (x + 0.5f) * kx; val gv = (y + 0.5f) * ky
            return gu >= p.u0 && gu <= p.u1 + 1 && gv >= p.v0 && gv <= p.v1 + 1
        }
        /** Box-grid point ([x], [y]) is nearer A's box centre than B's. */
        private fun nearerA(a: BodyFrame.Person, b: BodyFrame.Person, x: Float, y: Float): Boolean {
            val ax = (a.u0 + a.u1) / 2f; val ay = (a.v0 + a.v1) / 2f
            val bx = (b.u0 + b.u1) / 2f; val by = (b.v0 + b.v1) / 2f
            return hypot(x - ax, y - ay) <= hypot(x - bx, y - by)
        }

        /**
         * Tension 0..1 from the outline gap (art direction 2): nothing beyond 1.5 m, rising as they
         * close in, the peak at a 10-30 cm gap (the most charged state), still high just before
         * the touch.
         */
        fun tension(gapM: Float): Float = when {
            gapM >= 1.5f -> 0f
            gapM > 0.3f -> { val k = (1.5f - gapM) / 1.2f; 0.85f * k * k * (3f - 2f * k) }
            gapM >= 0.1f -> 1f - abs(gapM - 0.2f) * 1.5f
            else -> 0.9f
        }
    }
}

/** Crescendo phases (adult plan v2, 3.2). */
enum class Phase(val id: String) { REST("rest"), BUILD("build"), PEAK("peak"), AFTERGLOW("afterglow") }

/**
 * The night's level (adult plan v2, 3.2): a slow integrator of motion energy, closeness and time in
 * touch (rise ~2-5 min, fall ~1-3 min), a peak detector (a sustained high level -> [Phase.PEAK],
 * then a refractory [Phase.AFTERGLOW] of several minutes), or a timed arc without a camera.
 * Deterministic from its inputs; [step] with the frame interval.
 */
class Crescendo {
    var level = 0f; private set
    var phase = Phase.REST; private set
    /** Seconds in the current phase. */
    var phaseS = 0f; private set
    private var highS = 0f

    /** gentle 0.6, hot 1, wild 1.7: how fast the level climbs. */
    var pace = 1f

    /** Afterglow cool-down time factor (1 = as before; < 1 settles faster). Set by her calm. */
    var afterK = 1f

    /** A peak from her pulse (rose high, then fell): straight to [Phase.PEAK] while building. */
    fun peakNow() { if (phase == Phase.BUILD) { highS = 0f; to(Phase.PEAK) } }

    fun reset() { level = 0f; phase = Phase.REST; phaseS = 0f; highS = 0f }

    /** The drive the level follows (0..1). */
    fun drive(energy: Float, tension: Float, touch: Boolean, touchS: Float, mic: Float = 0f): Float {
        val held = if (touch) 0.35f + 0.25f * min(1f, touchS / 60f) else 0f
        return (0.45f * energy + 0.25f * tension + held + 0.2f * mic).coerceIn(0f, 1f)
    }

    fun step(dtS: Float, drive: Float) {
        phaseS += dtS
        when (phase) {
            Phase.PEAK -> {
                level += (1f - level) * (1f - exp(-dtS / 4f))
                if (phaseS >= PEAK_S) to(Phase.AFTERGLOW)
                return
            }
            Phase.AFTERGLOW -> {
                // Refractory: cools toward a warm ember and can't climb past it.
                val target = min(AFTER_CAP, max(0.25f, drive * AFTER_CAP))
                level += (target - level) * (1f - exp(-dtS / (50f * afterK)))
                if (phaseS >= AFTER_S) to(if (level > 0.15f) Phase.BUILD else Phase.REST)
                return
            }
            else -> {}
        }
        val tau = if (drive > level) RISE_S / pace else FALL_S
        level += (drive - level) * (1f - exp(-dtS / tau))
        level = level.coerceIn(0f, 1f)
        highS = if (level >= PEAK_AT) highS + dtS else 0f
        if (highS >= PEAK_HOLD_S) { highS = 0f; to(Phase.PEAK); return }
        val p = if (level >= 0.12f) Phase.BUILD else Phase.REST
        if (p != phase) to(p)
    }

    /**
     * The timed arc (no camera): [lengthMin] minutes of build (with slow swells), the peak at 80 %,
     * then afterglow; [tS] since the scene started. Sets [level] and [phase].
     */
    fun arc(tS: Float, lengthMin: Float) {
        val len = lengthMin * 60f
        val k = (tS / len).coerceAtLeast(0f)
        val swell = 0.06f * sin(2f * PI.toFloat() * tS / 90f)
        val (l, p) = when {
            k < 0.75f -> (0.08f + 0.80f * (k / 0.75f) * (k / 0.75f) + swell).coerceIn(0f, 0.95f) to Phase.BUILD
            k < 0.80f -> 1f to Phase.PEAK
            else -> (0.25f + 0.6f * exp(-(k - 0.8f) * len / 60f)).coerceIn(0.2f, 0.9f) to Phase.AFTERGLOW
        }
        if (p != phase) { phase = p; phaseS = 0f }
        level = l
    }

    private fun to(p: Phase) { phase = p; phaseS = 0f }

    companion object {
        const val RISE_S = 180f
        const val FALL_S = 100f
        const val PEAK_AT = 0.85f
        const val PEAK_HOLD_S = 20f
        const val PEAK_S = 45f
        const val AFTER_S = 240f
        const val AFTER_CAP = 0.5f
    }
}

/**
 * What every wall needs of the couple (adult plan v2, 3.3), small enough to send 4 times a second:
 * no grid, no images. [kid] = the child-safety black-out is on.
 */
data class IntimacyState(
    val people: Int = 0,
    val sim: Int = 0,
    val distance: Float = BodyRead.FAR,
    val tension: Float = 0f,
    val touch: Boolean = false,
    val touchAgeS: Float = 0f,
    /** Where they touch (or last touched), 0..1 of the Kinect image; -1 = never. */
    val touchU: Float = -1f,
    val touchV: Float = -1f,
    /** Touches started in the last 10 minutes (side walls: the room gets hotter). */
    val touches: Int = 0,
    val energy: Float = 0f,
    val level: Float = 0f,
    val phase: Phase = Phase.REST,
    val kid: Boolean = false,
    /** Heartbeat for visuals and sound, beats per minute (55 at rest, ~100 at the peak). */
    val bpm: Float = 55f,
    /** Headband weight 0..1 (0 = no band or no trustworthy pulse: everything as without it). */
    val bio: Float = 0f,
    /** Her pulse rise over her resting rate 0..1 (times [bio]). */
    val rise: Float = 0f,
    /** Her real beat phase 0..1 at this reading, -1 = none (use [bpm] alone). */
    val beatPhase: Float = -1f,
    /** Clench sparks so far (a renderer blooms on each increase). */
    val sparks: Int = 0,
    /** Who wears the band: 0 unknown, 1 = person A, 2 = person B (of [BodyRead]). */
    val wearer: Int = 0,
    /** Voice blooms so far, and where the last one was: 0 unknown, 1 = A, 2 = B. */
    val voiceBlooms: Int = 0,
    val voiceSide: Int = 0,
    /** Tease: how close she is to the threshold 0..1, and how much the room is held back 0..1. */
    val teaseNear: Float = 0f,
    val teaseHold: Float = 0f,
) {
    /** `k=v&...`, for the peer push. */
    fun encode(): String = listOf(
        "p" to people, "s" to sim, "d" to f3(distance), "t" to f3(tension), "to" to (if (touch) 1 else 0),
        "ta" to f3(touchAgeS), "tu" to f3(touchU), "tv" to f3(touchV), "n" to touches, "e" to f3(energy),
        "l" to f3(level), "ph" to phase.id, "k" to (if (kid) 1 else 0), "b" to f3(bpm),
    ).let { base ->
        // The headband/voice fields only when present, so a reading without them is unchanged.
        val extra = ArrayList<Pair<String, Any>>()
        if (bio > 0f) { extra += "q" to f3(bio); extra += "r" to f3(rise); extra += "w" to wearer }
        if (beatPhase >= 0f) extra += "bp" to f3(beatPhase)
        if (sparks > 0) extra += "sp" to sparks
        if (voiceBlooms > 0) { extra += "vb" to voiceBlooms; extra += "vs" to voiceSide }
        if (teaseNear > 0f || teaseHold > 0f) { extra += "tn" to f3(teaseNear); extra += "th" to f3(teaseHold) }
        base + extra
    }.joinToString("&") { (k, v) -> "$k=$v" }

    companion object {
        private fun f3(v: Float) = String.format(java.util.Locale.US, "%.3f", v)

        fun decode(s: String): IntimacyState? {
            val m = s.split('&').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
            fun f(k: String, d: Float) = m[k]?.toFloatOrNull()?.takeIf { it.isFinite() } ?: d
            if (m["l"] == null) return null
            return IntimacyState(
                m["p"]?.toIntOrNull() ?: 0, m["s"]?.toIntOrNull() ?: 0, f("d", BodyRead.FAR), f("t", 0f), m["to"] == "1",
                f("ta", 0f), f("tu", -1f), f("tv", -1f), m["n"]?.toIntOrNull() ?: 0, f("e", 0f),
                f("l", 0f).coerceIn(0f, 1f), Phase.values().firstOrNull { it.id == m["ph"] } ?: Phase.REST,
                m["k"] == "1", f("b", 55f),
                bio = f("q", 0f).coerceIn(0f, 1f), rise = f("r", 0f).coerceIn(0f, 1f), beatPhase = f("bp", -1f),
                sparks = m["sp"]?.toIntOrNull() ?: 0, wearer = m["w"]?.toIntOrNull() ?: 0,
                voiceBlooms = m["vb"]?.toIntOrNull() ?: 0, voiceSide = m["vs"]?.toIntOrNull() ?: 0,
                teaseNear = f("tn", 0f), teaseHold = f("th", 0f),
            )
        }

        fun bpm(level: Float, tension: Float) = 55f + 45f * level + 8f * tension * (1f - level)
    }
}

/**
 * The smoothing and rules on top of [BodyRead] (adult plan v2, 3.1-3.2): touch hysteresis
 * (on after 0.5 s, off after 1.5 s), a smoothed energy, the touch count, the Crescendo level and
 * the child-safety rule (a child-sized person in view > 1 s blacks out until 30 s after they left;
 * simulated children count too, so the rule can be tested; it errs on the safe side).
 */
class IntimacyFeed(baselineBpm: Float = Float.NaN, baselineConf: Float = 0f) {
    val crescendo = Crescendo()
    /** Her resting rate (adult-muse plan v1); the hub stores it between nights. */
    var baseline = HeartBaseline(baselineBpm, baselineConf); private set
    var rise = HeartRise(); private set
    var sparks = Sparks(); private set
    var wearer = Wearer(); private set
    var tease = Tease(); private set

    /** A new night: the band's pieces start over, the baseline from the last night's [storedBpm]. */
    fun newNight(storedBpm: Float, storedConf: Float) {
        baseline = HeartBaseline(storedBpm, storedConf)
        rise = HeartRise(); sparks = Sparks(); wearer = Wearer(); tease = Tease()
        bioFade.reset(); eegFade.reset(); lastBpm = Float.NaN; heads.clear()
    }
    private val bioFade = Fade()
    private val eegFade = Fade(3f, 3f)
    private var lastBpm = Float.NaN
    private val heads = HashMap<Int, FloatArray>()
    var last: BodyRead? = null; private set
    var state = IntimacyState(); private set

    private var tMs = -1L
    private var rawSince = -1L
    private var rawOffSince = -1L
    private var touch = false
    private var touchOnMs = 0L
    private var touchU = -1f
    private var touchV = -1f
    private val touchTimes = ArrayDeque<Long>()
    private var energy = 0f
    private var kidSince = -1L
    private var kidGoneSince = -1L
    private var kidOn = false

    /**
     * One step at [s].tMs. [arcMin] > 0 = timed arc (Crescendo without a camera; [startMs] = the
     * scene's start). [linked] = false: the level follows the moment (tension, touch) instead of
     * integrating the night.
     */
    /**
     * [bio]: the headband's reading (null = no band); [teaseOn]: the owner's Tease toggle;
     * [voiceBlooms]/[voiceBloomId]: the hub's [Voice] count and who the last bloom was for.
     */
    fun step(
        s: BodyScene, arcMin: Float = 0f, startMs: Long = 0L, linked: Boolean = true, mic: Float = 0f,
        bio: Bio? = null, teaseOn: Boolean = false, voiceBlooms: Int = 0, voiceBloomId: Int = -1,
    ): IntimacyState {
        val now = s.tMs
        val dt = if (tMs < 0) 0.033f else ((now - tMs) / 1000f).coerceIn(0f, 1f)
        tMs = now
        val r = BodyRead.of(s)
        last = r
        val raw = r.merged || r.gapM <= 0.04f
        if (raw) { rawOffSince = -1L; if (rawSince < 0) rawSince = now } else { rawSince = -1L; if (rawOffSince < 0) rawOffSince = now }
        if (!touch && raw && now - rawSince >= TOUCH_ON_MS) {
            touch = true; touchOnMs = now; touchTimes.addLast(now)
        }
        if (touch && !raw && now - rawOffSince >= TOUCH_OFF_MS) touch = false
        while (touchTimes.isNotEmpty() && now - touchTimes.first() > 600_000L) touchTimes.removeFirst()
        if (r.touchU >= 0f && (raw || touch)) { touchU = r.touchU / r.w; touchV = r.touchV / r.h }
        // Energy: the two people's mean, smoothed over about a second.
        val es = listOfNotNull(r.a, r.b).map { it.energy }
        val e = if (es.isEmpty()) 0f else es.average().toFloat()
        energy += (e - energy) * (1f - exp(-dt / 1f))
        val tension = if (touch) 0.5f else BodyRead.tension(r.gapM)
        val touchS = if (touch) (now - touchOnMs) / 1000f else 0f
        // Child-safety rule (1.7).
        val kidNow = s.people.any { isKid(it) }
        if (kidNow) { kidGoneSince = -1L; if (kidSince < 0) kidSince = now } else { kidSince = -1L; if (kidGoneSince < 0) kidGoneSince = now }
        if (!kidOn && kidNow && now - kidSince >= AdultGate.KID_HOLD_MS) kidOn = true
        if (kidOn && !kidNow && now - kidGoneSince >= AdultGate.KID_RESUME_MS) kidOn = false
        // The headband (adult-muse plan v1): a weight that fades in and out with the pulse's quality.
        val good = bio?.ok == true
        val q = bioFade.step(good, dt)
        if (good) lastBpm = bio!!.bpm
        baseline.step(dt, bio, crescendo.level, crescendo.phase, crescendo.phaseS)
        val cue = rise.step(dt, bio, baseline.bpm)
        sparks.step(dt, bio, q)
        val eq = eegFade.step(good && bio!!.eegOk && bio.motion < 0.03f, dt)
        crescendo.afterK = 1f + eq * ((1.4f - 0.8f * (bio?.calm ?: 0.5f).coerceIn(0f, 1f)) - 1f)
        wearer.step(if (good) bio!!.headRate else null, headSpeeds(s, dt))
        if (teaseOn && q > 0f) tease.step(dt, rise.rise, q) else tease.step(dt, 0f, 0f)
        val hold = if (teaseOn) tease.hold else 0f
        when {
            arcMin > 0f -> crescendo.arc((now - startMs) / 1000f, arcMin)
            linked -> {
                val d0 = crescendo.drive(energy, tension, touch, touchS, mic)
                // Without the band (q = 0, no tease) this is exactly the camera-only drive.
                val d = if (q <= 0f && hold <= 0f) d0
                    else ((d0 + q * (BIO_DRIVE * rise.rise + BACK_DRIVE * sparks.back)) * (1f - TEASE_DAMP * hold)).coerceIn(0f, 1f)
                crescendo.step(dt, d)
                if (cue && q > 0.5f && crescendo.level >= 0.55f) crescendo.peakNow()
            }
            else -> crescendo.step(dt * 8f, (0.6f * tension + if (touch) 0.4f else 0f).coerceIn(0f, 1f))
        }
        val synth = IntimacyState.bpm(crescendo.level, tension)
        val bpm = if (q > 0f && lastBpm.isFinite()) synth + (lastBpm - synth) * q else synth
        fun side(id: Int) = when (id) { -1 -> 0; r.a?.id -> 1; r.b?.id -> 2; else -> 0 }
        state = IntimacyState(
            people = s.people.size, sim = s.sim.size, distance = r.gapM, tension = tension, touch = touch,
            touchAgeS = touchS, touchU = touchU, touchV = touchV, touches = touchTimes.size, energy = energy,
            level = crescendo.level, phase = crescendo.phase, kid = kidOn,
            bpm = bpm,
            bio = q, rise = rise.rise * q,
            beatPhase = if (good && q > 0.5f) bio!!.beatPhase.coerceIn(0f, 1f) else -1f,
            sparks = sparks.sparks, wearer = if (q > 0f) side(wearer.id) else 0,
            voiceBlooms = voiceBlooms, voiceSide = side(voiceBloomId),
            teaseNear = if (teaseOn) tease.near * q else 0f, teaseHold = hold,
        )
        return state
    }

    /** Each tracked head's speed this step (image units per second), for [Wearer]. */
    private fun headSpeeds(s: BodyScene, dt: Float): Map<Int, Float> {
        val out = HashMap<Int, Float>()
        val seen = HashSet<Int>()
        for (p in s.people) {
            if (!p.hasHead || !p.head.ok) continue
            seen += p.id
            val prev = heads[p.id]
            if (prev != null && dt > 0f) out[p.id] = hypot(p.head.u - prev[0], p.head.v - prev[1]) / dt
            heads[p.id] = floatArrayOf(p.head.u, p.head.v)
        }
        heads.keys.retainAll(seen)
        return out
    }

    companion object {
        /** How much her pulse rise and a tilted-back head add to the drive (times the band weight). */
        const val BIO_DRIVE = 0.35f
        const val BACK_DRIVE = 0.10f
        /** Tease holds the drive down by this share at full hold. */
        const val TEASE_DAMP = 0.6f
        const val TOUCH_ON_MS = 500L
        const val TOUCH_OFF_MS = 1500L

        /** KBF1's child flag, or a standing head height between [AdultGate.KID_MIN_M] and [AdultGate.KID_HEIGHT_M]. */
        fun isKid(p: BodyFrame.Person): Boolean {
            if (p.child == true) return true
            return p.posture == 1 && p.height >= AdultGate.KID_MIN_M && p.height < AdultGate.KID_HEIGHT_M
        }
    }
}
