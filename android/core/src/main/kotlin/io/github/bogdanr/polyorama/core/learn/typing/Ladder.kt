package io.github.bogdanr.polyorama.core.learn.typing

import java.util.TreeMap
import kotlin.math.max
import kotlin.math.pow

/** The games of Tastez (plan typing-v1), ids stable (they are in the log). */
enum class Game(val id: String) {
    /** Mâinile acasă: the hands over the keyboard, a new key pressed a few times. */
    HANDS("hands"),
    /** Licurici: one letter at a time. */
    FLY("fly"),
    /** Meteori: words drifting across the wall. */
    METEOR("meteor"),
    /** Povestea: a story, a sentence at a time, read aloud when done. */
    STORY("story"),
    /** Cursa cu fantoma: a text against your own best run on it. */
    RACE("race"),
    /** Scriu liber: anything, read aloud on Enter; not scored, never logged. */
    FREE("free"),
    /** A guest's first minute: every key typed well opens at once. */
    PLACE("place"),
    /** Agentul T (plan hacker v1): the room is the network; real commands free the walls. */
    HACK("hack");

    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } }
}

/** One key's share of a logged run: [hits], [misses], the median clean time [ms] over [timed] presses. */
data class KeySum(val hits: Int, val misses: Int, val ms: Long, val timed: Int)

/**
 * A finished run, as logged (record `T`, [io.github.bogdanr.polyorama.core.learn.LogCodec]). [text] names
 * what was typed (`story:<id>:<n>`, `race:<id>`, `w` for generated words or letters), never free text.
 * [targetMs] is the person's speed goal per key when it was typed, so the replay never depends on a
 * profile changed later. [ghost]: a race's character times from its first key (else empty).
 */
data class Typed(
    val tMs: Long,
    val child: String,
    val game: Game,
    val text: String,
    val targetMs: Long,
    val chars: Int,
    val slips: Int,
    val ms: Long,
    val points: Int,
    val units: Int,
    val keys: Map<Char, KeySum>,
    val ghost: LongArray = LongArray(0),
) {
    val cpm: Double get() = if (chars <= 1 || ms <= 0) 0.0 else (chars - 1) * 60_000.0 / ms
    val accuracy: Double get() = if (chars + slips == 0) 1.0 else chars.toDouble() / (chars + slips)

    override fun equals(other: Any?) = other is Typed && other.tMs == tMs && other.child == child && other.text == text &&
        other.game == game && other.chars == chars && other.slips == slips && other.ms == ms && other.keys == keys &&
        other.ghost.contentEquals(ghost) && other.points == points && other.units == units && other.targetMs == targetMs
    override fun hashCode() = (tMs * 31 + child.hashCode()).toInt()

    companion object {
        /** A run's record from [run] (generated text: [text] = "w"). */
        fun of(tMs: Long, child: String, game: Game, text: String, targetMs: Long, run: TypeRun): Typed = Typed(
            tMs, child, game, text, targetMs,
            chars = run.at.count { it >= 0 }, slips = run.totalSlips, ms = run.ms,
            points = run.points, units = run.spans.size,
            keys = run.keyStats().mapValues { (_, r) -> KeySum(r.hits, r.misses, r.medianMs(), r.times.size) },
            ghost = if (game == Game.RACE) run.ghost() else LongArray(0),
        )
    }
}

/**
 * How Tastez opens the keyboard (plan typing-v1, the keybr method): the home row first, then the letters by
 * how often Romanian uses them; a new key only when every key already open is confident; the games open
 * with the number of keys.
 */
object Ladder {
    /** f j d k s l a (the home row, from the index fingers out), then Romanian letter frequency. */
    const val ORDER = "fjdksla" + "eirntucoăpmșgvbzțîhâxywq"
    /** Keys open at the very first run. */
    const val START = 4
    /** Presses before a key's numbers mean anything. */
    const val SEEN_MIN = 12
    /** Recent accuracy a confident key needs (accuracy first, owner 2026-12-20: 0.93 held both children on f j d k). */
    const val ACC_MIN = 0.90
    /** The moving averages weigh the last ~30 presses (steadier than 15: one slip moved a key across the line). */
    const val ALPHA = 1.0 / 30
    /**
     * Speed for a new key (owner 2026-12-20, after 750 presses of f j d k): the goal per key is a text speed, and single
     * letters are typed much slower than words (Salthouse 1986), so a key is fast enough at [SLOW_FACTOR] × the goal
     * (clasa 3-4: 2 s, 0-2: 3 s) if it is not lagging behind the person's other keys ([PEER_FACTOR] × their median).
     * The goal stays the aim of the word games.
     */
    const val SLOW_FACTOR = 2.0
    const val PEER_FACTOR = 1.3
    /**
     * A key is never held back for speed under this: single letters appearing at random are a choice reaction, about
     * 0.5-0.8 s even for a practised typist (Hick 1952; Salthouse 1986). Owner 2026-12-20: an adult who touch-types
     * stayed on f j d k at 0.6-0.95 s against a 0.8 s bar.
     */
    const val LETTER_FLOOR_MS = 1200.0
    /** Practice is enough too: this many right presses at [PRACTICE_ACC] own a key whatever its speed (speed comes with words). */
    const val PRACTICE_HITS = 150
    const val PRACTICE_ACC = 0.85
    const val METEOR_AT = 8
    const val STORY_AT = 20

    /** Speed goal per key, ms: clasa 0-2 40 chars/min, 3-4 60, 5-8 90, an adult 150 (≈ 30 words/min). */
    fun targetMs(grade: Int?): Long = 60_000L / when {
        grade == null -> 150
        grade <= 2 -> 40
        grade <= 4 -> 60
        else -> 90
    }

    /** The letters open when [known] keys are. */
    fun letters(known: Int): Set<Char> = ORDER.take(known.coerceIn(0, ORDER.length)).toSet()

    /** How many keys open [g] (the home shows a game still closed, dimmed, with this number). */
    fun opensAt(g: Game): Int = when (g) {
        Game.METEOR, Game.FREE, Game.HACK -> METEOR_AT
        Game.STORY, Game.RACE -> STORY_AT
        else -> 0
    }

    /** The games still closed at [known] keys, in the order they open (the home shows them dimmed). */
    fun closed(known: Int): List<Game> =
        listOf(Game.METEOR, Game.HACK, Game.FREE, Game.STORY, Game.RACE).filter { opensAt(it) > known.coerceAtLeast(START) }

    /** The games [known] keys open, in the order the home shows them. */
    fun games(known: Int): List<Game> = buildList {
        add(Game.FLY)
        if (known >= METEOR_AT) add(Game.METEOR)
        if (known >= STORY_AT) { add(Game.STORY); add(Game.RACE) }
        if (known >= METEOR_AT) add(Game.HACK)
        if (known >= METEOR_AT) add(Game.FREE)
    }

    /** Capitals need Shift only once every letter is open (until then a small letter does). */
    fun shiftOn(known: Int): Boolean = known >= ORDER.length

    /**
     * A guest's first minute ([Game.PLACE]). The whole minute decides, not one press: the letters' typical time (the
     * median over the keys) at most 1.5 times the goal and [PLACE_ACC] right overall; then the longest start of [ORDER]
     * whose keys were each typed, more than [PLACE_KEY_ACC] of the time right, none clearly slow ([PLACE_SLOW] × the goal,
     * over two timed presses or more). The text has every letter, the rare ones once, so one pause or slip on a key
     * typed once must not stop it (owner 2026-12-20: placed at 4 keys by a single 1.6 s F). Never less than [START].
     */
    fun placed(keys: Map<Char, KeySum>, targetMs: Long): Int {
        val hits = keys.values.sumOf { it.hits }
        val misses = keys.values.sumOf { it.misses }
        val times = keys.values.filter { it.timed > 0 && it.ms > 0 }.map { it.ms }.sorted()
        if (hits == 0 || times.isEmpty()) return START
        val med = times[times.size / 2]
        if (hits.toDouble() / (hits + misses) < PLACE_ACC || med > targetMs * 3 / 2) return START
        var n = 0
        for (c in ORDER) {
            val s = keys[c] ?: break
            val acc = s.hits.toDouble() / max(1, s.hits + s.misses)
            if (s.hits < 1 || acc <= PLACE_KEY_ACC || (s.timed >= 2 && s.ms > targetMs * PLACE_SLOW)) break
            n++
        }
        return max(START, n)
    }

    const val PLACE_ACC = 0.9
    const val PLACE_KEY_ACC = 0.5
    const val PLACE_SLOW = 3
}

/** What still holds a key back from being owned (the weakest of the three), [NONE] once owned. */
enum class Need { PRACTICE, CAREFUL, FASTER, NONE }

/**
 * How far a key is towards owned, 0..1 ([frac]), and what holds it back ([need]): the weakest of presses (out of
 * [Ladder.SEEN_MIN]), accuracy (50 % counts as nothing, [Ladder.ACC_MIN] as all) and speed (the goal over its time).
 * The rule that opens keys is unchanged ([KeyStat.confident]); this only says how far each key has to go.
 */
data class KeyProgress(val key: Char, val frac: Float, val need: Need)

/** A key's learning so far: everything counted, and moving averages of its accuracy and its time. */
class KeyStat {
    var hits = 0
        private set
    var misses = 0
        private set
    /** Recent share right, NaN before any press. */
    var acc = Double.NaN
        private set
    /** Recent clean time, ms; NaN before any. */
    var ms = Double.NaN
        private set

    fun add(s: KeySum) {
        hits += s.hits
        misses += s.misses
        val n = s.hits + s.misses
        if (n > 0) {
            val r = s.hits.toDouble() / n
            acc = if (acc.isNaN()) r else acc + (r - acc) * (1 - (1 - Ladder.ALPHA).pow(n))
        }
        if (s.timed > 0 && s.ms > 0) {
            ms = if (ms.isNaN()) s.ms.toDouble() else ms + (s.ms - ms) * (1 - (1 - Ladder.ALPHA).pow(s.timed))
        }
    }

    /**
     * Owned: pressed enough, right, and fast enough for [barMs] ([TypingState.barMs]); or practised enough
     * ([Ladder.PRACTICE_HITS]) and mostly right.
     */
    fun confident(barMs: Double): Boolean = hits >= Ladder.SEEN_MIN && !acc.isNaN() &&
        ((acc >= Ladder.ACC_MIN && !ms.isNaN() && ms <= barMs) || (hits >= Ladder.PRACTICE_HITS && acc >= Ladder.PRACTICE_ACC))

    /** How far towards owned, and what holds it back ([KeyProgress]). */
    fun progress(c: Char, barMs: Double): KeyProgress {
        if (confident(barMs)) return KeyProgress(c, 1f, Need.NONE)
        val p = (hits.toFloat() / Ladder.SEEN_MIN).coerceIn(0f, 1f)
        val a = if (acc.isNaN()) 0f else ((acc - 0.5) / (Ladder.ACC_MIN - 0.5)).toFloat().coerceIn(0f, 1f)
        val s = if (ms.isNaN()) 0f else (barMs / ms).toFloat().coerceIn(0f, 1f)
        val (f, need) = listOf(p to Need.PRACTICE, a to Need.CAREFUL, s to Need.FASTER).minByOrNull { it.first }!!
        // Not owned is never shown full (a rounding of 0.999 would look done).
        return KeyProgress(c, f.coerceAtMost(0.97f), need)
    }

    /** How much this key needs practice, 0 (owned) .. ~3 (slow and wrong): the texts lean towards the weak ones. */
    fun need(barMs: Double): Double {
        if (hits < Ladder.SEEN_MIN) return 2.0
        val a = if (acc.isNaN()) 1.0 else (1 - acc) * 10
        val t = if (ms.isNaN()) 1.0 else (ms / barMs - 1).coerceAtLeast(0.0)
        return (a + t).coerceAtMost(3.0)
    }
}

/**
 * Everything Tastez knows about one person, rebuilt from the log ([io.github.bogdanr.polyorama.core.learn.Progress]).
 */
class TypingState {
    class Day {
        var runs = 0
            internal set
        var chars = 0
            internal set
        var slips = 0
            internal set
        var ms = 0L
            internal set
        var points = 0
            internal set
        /** The best speed of the day (runs of at least [BEST_MIN_CHARS]). */
        var bestCpm = 0.0
            internal set
    }

    /** A race text's best run: its speed, its accuracy and its timing (the ghost). */
    class Best(val cpm: Double, val accuracy: Double, val ghost: LongArray, val tMs: Long)

    val keys = HashMap<Char, KeyStat>()
    /** Keys of [Ladder.ORDER] open; 0 = never typed. */
    var known = 0
        private set
    /** The last key opened and when (the home shows it with its hands first). */
    var newKey: Char? = null
        private set
    var newKeyMs = 0L
        private set
    /** When the hands last showed [newKey] (a [Game.HANDS] run on it). */
    var handsMs = 0L
        private set
    var placed = false
        private set
    var runs = 0
        private set
    var lastMs = 0L
        private set
    /** When each game was last played. */
    val played = HashMap<Game, Long>()
    /** Local day → that day. */
    val days = TreeMap<Long, Day>()
    /** Race text id → best run. */
    val best = HashMap<String, Best>()
    /** Story id → sentences typed (the next one to type). */
    val story = HashMap<String, Int>()
    /** Agentul T: mission id → its best time, ms (a mission is done once it is here; `hack:<id>:done`). */
    val missions = HashMap<String, Long>()
    /** The person's speed goal (the last run's). */
    var targetMs = Ladder.targetMs(null)
        private set

    fun key(c: Char): KeyStat = keys.getOrPut(c) { KeyStat() }

    /**
     * A key's state for the drawn constellation: "new" (closed), "learning", "owned". Before the first run the start
     * keys are open already (they are what the first round teaches); the space is always open, the punctuation from
     * the story on.
     */
    fun state(c: Char): String {
        val k = Keyboard.lower(c)
        val open = known.coerceAtLeast(Ladder.START)
        if (k == ' ') return "learning"
        if (!k.isLetter()) return if (k in ",.-" && open >= Ladder.STORY_AT) "learning" else "new"
        val i = Ladder.ORDER.indexOf(k)
        if (i < 0 || i >= open) return "new"
        return if (keys[k]?.confident(barMs()) == true) "owned" else "learning"
    }

    /**
     * The speed a key must reach to be owned, ms: [Ladder.SLOW_FACTOR] × the goal, and no slower than
     * [Ladder.PEER_FACTOR] × the median of the open keys' times (no key lagging behind the others); never under
     * [Ladder.LETTER_FLOOR_MS].
     */
    fun barMs(): Double {
        val slow = targetMs * Ladder.SLOW_FACTOR
        val times = Ladder.ORDER.take(known.coerceAtLeast(Ladder.START)).mapNotNull { keys[it]?.ms?.takeIf { m -> !m.isNaN() } }.sorted()
        val bar = if (times.isEmpty()) slow else {
            val med = if (times.size % 2 == 1) times[times.size / 2] else (times[times.size / 2 - 1] + times[times.size / 2]) / 2
            minOf(slow, med * Ladder.PEER_FACTOR)
        }
        return maxOf(Ladder.LETTER_FLOOR_MS, bar)
    }

    /** How much key [c] needs practice ([KeyStat.need]). */
    fun need(c: Char): Double = key(c).need(barMs())

    /** The open keys and how far each is (the home's keyboard fills them; all full opens [nextKey]). */
    fun progress(): List<KeyProgress> =
        Ladder.ORDER.take(known.coerceAtLeast(Ladder.START)).map { c -> (keys[c] ?: KeyStat()).progress(c, barMs()) }

    /** The key that opens next (null once every key is open). */
    val nextKey: Char? get() = Ladder.ORDER.getOrNull(known.coerceAtLeast(Ladder.START))

    /** Has the newest key had its hands yet? */
    val handsOwed: Boolean get() = newKey != null && handsMs < newKeyMs

    fun apply(t: Typed, day: Long) {
        targetMs = t.targetMs
        runs++
        lastMs = max(lastMs, t.tMs)
        played[t.game] = max(played[t.game] ?: 0L, t.tMs)
        days.getOrPut(day) { Day() }.apply {
            runs++; chars += t.chars; slips += t.slips; ms += t.ms; points += t.points
            // A best is real typing (words, sentences, races), typed well: single letters and key mashing are not.
            if (t.chars >= BEST_MIN_CHARS && t.game in SPEED_GAMES && t.accuracy >= RACE_ACC) bestCpm = max(bestCpm, t.cpm)
        }
        for ((c, s) in t.keys) key(c).add(s)
        val first = known == 0
        if (first) known = Ladder.START
        if (t.game == Game.HANDS) { handsMs = max(handsMs, t.tMs); return }
        if (t.game == Game.PLACE) {
            placed = true
            val n = Ladder.placed(t.keys, t.targetMs)
            if (n > known) open(n, t.tMs)
            return
        }
        if (first) return
        when (t.game) {
            Game.RACE -> {
                val id = t.text.removePrefix("race:")
                val b = best[id]
                if (t.accuracy >= RACE_ACC && t.chars >= 2 && (b == null || t.cpm > b.cpm)) best[id] = Best(t.cpm, t.accuracy, t.ghost, t.tMs)
            }
            Game.HACK -> {
                val parts = t.text.split(':')
                if (parts.size == 3 && parts[0] == "hack" && parts[2] == "done" && t.ms in 1..MISSION_MAX_MS) missions[parts[1]] = minOf(missions[parts[1]] ?: Long.MAX_VALUE, t.ms)
            }
            Game.STORY -> {
                val parts = t.text.split(':')
                val n = parts.getOrNull(2)?.toIntOrNull()
                if (parts.size == 3 && n != null) story[parts[1]] = max(story[parts[1]] ?: 0, n + 1)
            }
            else -> Unit
        }
        // One new key a run at most, so each gets its hands.
        if (known < Ladder.ORDER.length && barMs().let { bar -> (0 until known).all { keys[Ladder.ORDER[it]]?.confident(bar) == true } }) open(known + 1, t.tMs)
    }

    private fun open(n: Int, tMs: Long) {
        val was = known
        known = n.coerceAtMost(Ladder.ORDER.length)
        // A guest placed past the start meets no key's hands; one key at a time does.
        if (known == was + 1) { newKey = Ladder.ORDER[known - 1]; newKeyMs = tMs } else if (known > was) newKey = null
    }

    companion object {
        /** A day's best speed counts runs at least this long. */
        const val BEST_MIN_CHARS = 20
        /** A race counts as a best only this accurate (speed bought with slips is not a best). */
        const val RACE_ACC = 0.9
        /** A mission longer than this was left open, not played: no best. */
        const val MISSION_MAX_MS = 2 * 3_600_000L
        /** The games whose speed is a typing speed (a day's best). */
        val SPEED_GAMES = setOf(Game.METEOR, Game.STORY, Game.RACE, Game.PLACE)
    }
}
