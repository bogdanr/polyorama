package io.github.bogdanr.polyorama.core.muse

import io.github.bogdanr.polyorama.core.mood.MiniJson
import kotlin.random.Random

/**
 * The Muse lab (plan 2026-12-11 muse-lab v1, ML): five short recordings with markers, done over
 * several sittings, to find out what the band can tell and to tune the detectors and the model on
 * real data. Each part is planned here (pure, tested); the wall's screen only plays the plan back and
 * writes down when each thing really appeared ([LabLog]).
 */
enum class LabPart(val id: String, val minutes: Double) {
    MIND("mind", 12.0), EYES("eyes", 2.5), FACE("face", 2.0), BREATH("breath", 3.5), HOLD("hold", 7.0);

    companion object {
        fun of(id: String?) = entries.firstOrNull { it.id == id }
    }
}

/**
 * Mind reader: six symbols flash one at a time in the centre; the person counts one of them (guided
 * runs, the symbol is given) or one they picked in secret. The picked symbol evokes a slightly bigger
 * response (P300 / N200), which the wall learns on the guided runs and looks for in the secret ones.
 */
object MindPlan {
    const val SYMBOLS = 6
    /** A flash is visible this long, fading in and out over [FADE_MS] (nothing changes in one frame). */
    const val SHOW_MS = 250.0
    const val FADE_MS = 50.0
    /** Onset to onset, with a random ± [JITTER_MS] so the next one cannot be timed. */
    const val SOA_MS = 750.0
    const val JITTER_MS = 100.0
    const val GUIDED = 4
    const val SECRET = 6
    const val ROUNDS_MIN = 8
    const val ROUNDS_MAX = 12
    /** The first flash comes this long after the run starts (after the countdown). */
    const val LEAD_MS = 1000.0
    /** After the last flash, before the question. */
    const val TAIL_MS = 1200.0

    class Flash(val symbol: Int, val atMs: Double)

    class Run(val index: Int, val target: Int, val rounds: Int, val flashes: List<Flash>) {
        /** Guided runs name the symbol to count; secret runs ([target] -1) do not. */
        val guided get() = target >= 0
        val lengthMs get() = flashes.last().atMs + SHOW_MS + TAIL_MS
        fun count(symbol: Int) = flashes.count { it.symbol == symbol }
    }

    /** The sitting's runs: [GUIDED] guided (four different symbols) first, then [SECRET] secret. */
    fun runs(seed: Long): List<Run> {
        val rnd = Random(seed)
        val targets = (0 until SYMBOLS).shuffled(rnd).take(GUIDED)
        return (0 until GUIDED + SECRET).map { i ->
            val rounds = rnd.nextInt(ROUNDS_MIN, ROUNDS_MAX + 1)
            Run(i, if (i < GUIDED) targets[i] else -1, rounds, flashes(rnd, rounds))
        }
    }

    /** [rounds] rounds, each symbol once per round in a random order, never the same symbol twice in a row. */
    fun flashes(rnd: Random, rounds: Int): List<Flash> {
        val out = ArrayList<Flash>(rounds * SYMBOLS)
        var t = LEAD_MS
        var last = -1
        repeat(rounds) {
            var order: List<Int>
            do { order = (0 until SYMBOLS).shuffled(rnd) } while (order[0] == last)
            for (s in order) {
                out += Flash(s, t)
                t += SOA_MS + rnd.nextDouble(-JITTER_MS, JITTER_MS)
            }
            last = order.last()
        }
        return out
    }

    /** Brightness 0..1 of [f] at [tMs] since the run started. */
    fun alpha(f: Flash, tMs: Double): Float {
        val d = tMs - f.atMs
        return when {
            d <= 0 || d >= SHOW_MS -> 0f
            d < FADE_MS -> (d / FADE_MS).toFloat()
            d > SHOW_MS - FADE_MS -> ((SHOW_MS - d) / FADE_MS).toFloat()
            else -> 1f
        }
    }

    /** The flash showing at [tMs] (index into [Run.flashes]) or -1; [from] = a hint where to start. */
    fun showing(r: Run, tMs: Double, from: Int = 0): Int {
        var i = from.coerceIn(0, r.flashes.size)
        while (i < r.flashes.size && r.flashes[i].atMs + SHOW_MS <= tMs) i++
        return if (i < r.flashes.size && alpha(r.flashes[i], tMs) > 0f) i else -1
    }
}

/** Eyes: follow a dot that jumps left and right of the centre, then 30 s with the eyes closed. */
object EyesPlan {
    enum class Kind { LOOK, CLOSED, OPEN }
    enum class Side(val id: String, val dx: Int) { CENTRE("centre", 0), LEFT("left", -1), RIGHT("right", 1) }
    class Step(val kind: Kind, val side: Side, val ms: Double)

    const val JUMPS = 24
    const val HOLD_MS = 1500.0
    const val FIRST_MS = 2000.0
    /** Alpha is up within 5-10 s of closing the eyes and stays level (three sittings, 2026-12-25); 30 s made people wonder. */
    const val CLOSED_MS = 15_000.0
    /** With the eyes closed a soft note says "still going", this often; then the bell. */
    const val NOTE_MS = 5_000.0
    const val OPEN_MS = 10_000.0

    fun steps(seed: Long): List<Step> {
        val rnd = Random(seed)
        val sides = balanced(rnd, listOf(Side.LEFT, Side.RIGHT), JUMPS / 2)
        val out = ArrayList<Step>()
        out += Step(Kind.LOOK, Side.CENTRE, FIRST_MS)
        for (s in sides) { out += Step(Kind.LOOK, s, HOLD_MS); out += Step(Kind.LOOK, Side.CENTRE, HOLD_MS) }
        out += Step(Kind.CLOSED, Side.CENTRE, CLOSED_MS)
        out += Step(Kind.OPEN, Side.CENTRE, OPEN_MS)
        return out
    }
}

/** Face: eyebrows, frown, clench and blink on cue, eight of each in a random order. */
object FacePlan {
    enum class Gesture(val id: String) { BROWS("brows"), FROWN("frown"), CLENCH("clench"), BLINK("blink") }

    const val EACH = 8
    /** The cue fills a ring for [CUE_MS], then "now" for [DO_MS], then a rest. */
    const val CUE_MS = 1000.0
    const val DO_MS = 1500.0
    const val REST_MS = 2000.0
    const val TRIAL_MS = CUE_MS + DO_MS + REST_MS

    fun order(seed: Long): List<Gesture> = balanced(Random(seed), Gesture.entries.toList(), EACH)
}

/** Breath: two minutes with the Unwind pacer (4 s in, 6 s out), then a minute of free breathing. */
object BreathPlan {
    const val IN_MS = 4000.0
    const val OUT_MS = 6000.0
    const val PACED_MS = 120_000.0
    const val FREE_MS = 60_000.0

    /** 0 = empty, 1 = full, at [tMs] into the paced part (the same eased curve as Unwind's ring). */
    fun lungs(tMs: Double): Double {
        val x = ((tMs % (IN_MS + OUT_MS)) + IN_MS + OUT_MS) % (IN_MS + OUT_MS)
        return if (x < IN_MS) (1 - kotlin.math.cos(Math.PI * x / IN_MS)) / 2 else (1 + kotlin.math.cos(Math.PI * (x - IN_MS) / OUT_MS)) / 2
    }
}

/**
 * Hold: a quiet minute, a 30 s breath hold, recovery, a 60 s hold, recovery. The holds are targets:
 * the person breathes whenever they need to and says so with OK (Muse lab plan, owner 2026-12-11).
 */
object HoldPlan {
    enum class Kind(val id: String) { QUIET("quiet"), READY("ready"), HOLD("hold"), RECOVER("recover") }
    class Step(val kind: Kind, val ms: Double)

    val steps = listOf(
        Step(Kind.QUIET, 60_000.0),
        Step(Kind.READY, 5_000.0), Step(Kind.HOLD, 30_000.0), Step(Kind.RECOVER, 120_000.0),
        Step(Kind.READY, 5_000.0), Step(Kind.HOLD, 60_000.0), Step(Kind.RECOVER, 150_000.0),
    )
}

/**
 * [each] of every item of [items], shuffled, with no item three times in a row (a person would
 * start to expect it).
 */
internal fun <T> balanced(rnd: Random, items: List<T>, each: Int): List<T> {
    while (true) {
        val l = items.flatMap { x -> List(each) { x } }.shuffled(rnd)
        if ((2 until l.size).none { l[it] == l[it - 1] && l[it] == l[it - 2] }) return l
    }
}

/**
 * The lab's marker file (`<recording>.events.jsonl`): a header line, then one line per thing shown,
 * asked or answered, each with `t` = ms on the recording's clock (the same as the `.bin` records), so
 * the host lines them up with the samples. Frames that came late are flagged (`late`).
 */
object LabLog {
    const val VERSION = 1

    fun header(part: LabPart, person: String, seed: Long, extra: Map<String, Any?>): String =
        MiniJson.write(linkedMapOf<String, Any?>("v" to VERSION, "e" to "header", "part" to part.id, "person" to person, "seed" to seed) + extra)

    fun line(tMs: Double, e: String, vararg fields: Pair<String, Any?>): String =
        MiniJson.write(linkedMapOf<String, Any?>("t" to Math.round(tMs * 100) / 100.0, "e" to e) + fields)
}
