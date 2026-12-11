package io.github.bogdanr.polyorama.core.learn.typing

/**
 * One text being typed (plan typing-v1): the cursor waits on a slip (nothing wrong is ever written, so no
 * Backspace in the games), every key is timed, and a unit (a word; Licurici: a letter) is a point only when
 * it was typed without a slip (the honest points of learn-v1 §1.1 rule 4).
 *
 * - [text] the target; [units] how it splits into points: [Units.WORDS] (words; the space after a word
 *   belongs to it) or [Units.CHARS] (every character; Licurici).
 * - [known] the letters the person has learnt (lowercase): an unknown diacritic letter may be typed as its
 *   plain letter (ă as a), so a sentence never stops on a key not taught yet.
 * - [caseFree]: a capital may be typed small (until Shift is taught).
 *
 * Times are the caller's clock in ms (elapsed realtime on the wall). Pure and single-threaded.
 */
class TypeRun(
    val text: String,
    val units: Units = Units.WORDS,
    private val known: Set<Char> = emptySet(),
    private val caseFree: Boolean = true,
) {
    enum class Units { WORDS, CHARS }
    enum class Hit { RIGHT, SLIP, DONE }

    init { require(text.isNotEmpty()) }

    var pos = 0
        private set
    /** Slips made while waiting at each character. */
    val slips = IntArray(text.length)
    /** When each character was typed right; -1 = not yet. */
    val at = LongArray(text.length) { -1L }
    /** The wrong key of the last slip (shown in place for a moment); null after a right key. */
    var wrong: Char? = null
        private set

    val done: Boolean get() = pos >= text.length
    val expected: Char? get() = text.getOrNull(pos)

    /** Does [typed] count for [want]? */
    fun accepts(want: Char, typed: Char): Boolean {
        if (typed == want) return true
        val w = Keyboard.lower(want)
        val t = Keyboard.lower(typed)
        val caseOk = caseFree || want.isUpperCase() == typed.isUpperCase() || !want.isLetter()
        if (w == t) return caseOk
        // A diacritic not learnt yet: its plain letter does (ă → a).
        if (w != Keyboard.base(w) && w !in known && t == Keyboard.base(w)) return caseOk
        // Typographic quotes and dashes in a text: the keyboard's plain ones.
        return (want in "„”“\"" && typed == '"') || (want in "–—" && typed == '-') || (want == '’' && typed == '\'')
    }

    fun type(ch: Char, tMs: Long): Hit {
        val want = expected ?: return Hit.DONE
        if (!accepts(want, ch)) {
            slips[pos]++
            wrong = ch
            return Hit.SLIP
        }
        wrong = null
        at[pos] = tMs
        pos++
        return if (done) Hit.DONE else Hit.RIGHT
    }

    /** The units as ranges of [text] (a word with the space after it; a character). */
    val spans: List<IntRange> by lazy {
        when (units) {
            Units.CHARS -> text.indices.map { it..it }
            Units.WORDS -> {
                val out = ArrayList<IntRange>()
                var s = 0
                var i = 0
                while (i < text.length) {
                    if (text[i] == ' ') {
                        // the space after a word is the word's
                        while (i + 1 < text.length && text[i + 1] == ' ') i++
                        out += s..i
                        s = i + 1
                    }
                    i++
                }
                if (s < text.length) out += s until text.length
                out
            }
        }
    }

    /** The unit [pos] is in (the last one when done). */
    fun unitAt(p: Int = pos): Int = spans.indexOfFirst { p in it }.let { if (it < 0) spans.size - 1 else it }

    /** Unit [u] is finished. */
    fun finished(u: Int): Boolean = spans[u].last < pos

    /** Unit [u] finished without a slip: a point. */
    fun clean(u: Int): Boolean = finished(u) && spans[u].all { slips[it] == 0 }

    val points: Int get() = spans.indices.count(::clean)
    val totalSlips: Int get() = slips.sum()

    /** From the first key typed right to the last, ms (the reading before the first key is not typing). */
    val ms: Long get() {
        val first = at.firstOrNull { it >= 0 } ?: return 0
        val last = at.lastOrNull { it >= 0 } ?: return 0
        return last - first
    }

    /** Characters per minute over [ms] (the first character starts the clock, so it is not counted). */
    fun cpm(): Double {
        val n = at.count { it >= 0 } - 1
        val m = ms
        return if (n <= 0 || m <= 0) 0.0 else n * 60_000.0 / m
    }

    /** Words per minute, the typists' way: 5 characters a word. */
    fun wpm(): Double = cpm() / 5

    /** Right first time, share of the characters typed. */
    fun accuracy(): Double {
        val n = at.count { it >= 0 }
        return if (n + totalSlips == 0) 1.0 else n.toDouble() / (n + totalSlips)
    }

    /**
     * What each key did in this run: presses right, slips, and the clean times (from the previous character
     * typed right to this one, both without a slip, under [PAUSE_MS]). Keys are lowercase; the space is ' '.
     */
    fun keyStats(): Map<Char, KeyRun> {
        val out = HashMap<Char, KeyRun>()
        for (i in 0 until minOf(text.length, pos + 1)) {
            val k = Keyboard.lower(text[i])
            if (Keyboard.keyOf(k) == null) continue
            val r = out.getOrPut(k) { KeyRun() }
            r.misses += slips[i]
            if (at[i] < 0) continue
            r.hits++
            if (i > 0 && slips[i] == 0 && slips[i - 1] == 0 && at[i - 1] >= 0) {
                val dt = at[i] - at[i - 1]
                if (dt in 1 until PAUSE_MS) r.times += dt
            }
        }
        return out
    }

    /** The times each character was typed, from the first, ms (the ghost of a race). */
    fun ghost(): LongArray {
        val first = at.firstOrNull { it >= 0 } ?: return LongArray(0)
        return LongArray(pos) { at[it] - first }
    }

    companion object {
        /** A key that took longer than this was a pause, not typing: its time is left out. */
        const val PAUSE_MS = 5000L
    }
}

/** One key's part of a run: [hits] right, [misses] slips while it was wanted, [times] clean ms. */
class KeyRun(var hits: Int = 0, var misses: Int = 0, val times: MutableList<Long> = ArrayList()) {
    fun medianMs(): Long = if (times.isEmpty()) 0 else times.sorted().let { s -> (s[(s.size - 1) / 2] + s[s.size / 2]) / 2 }
}
