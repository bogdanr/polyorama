package io.github.bogdanr.polyorama.core.learn

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * Learn v1 ("Învățăm", plan 2026-11-02-polyorama-learn-v1): the shared words of the school on the
 * wall. Pure Kotlin, host-tested; the agent draws the rounds, keeps the log and the profiles.
 */

/** The four round formats (plan §1.4); every subject is content poured into them. Ids are stable. */
enum class Format(val id: String) {
    /** A question at the top, 2-3 cards: walk under one and jump, or ← → OK. */
    PICK("pick"),
    /** A line across the top: walk to where the number belongs and jump, or ← → OK. */
    WALK("walk"),
    DO("do"),
    DESK("desk");

    companion object { fun of(id: String) = entries.firstOrNull { it.id == id } }
}

/** Which try of a question an answer was (plan §1.1 rule 4, [Round]). Only [FIRST] earns a point. */
enum class Attempt(val code: Char) {
    FIRST('f'),
    /** Asked again right after "Uite cum": logged, never counted. */
    AGAIN('a'),
    /** A missed item back a few items later: counts for the ratings, not for points or mastery. */
    RETEST('r'),
    /** A word problem the wall partly solved (backward fading, learn-v2): logged, never counted. */
    GUIDED('g'),
    /**
     * Answered after the wall said the answer (Tabla înmulțirii, constant time delay): not known yet. Never a point and
     * never counted as right; for the fact it is a miss (it comes back, its run starts again).
     */
    PROMPTED('p');

    companion object { fun of(c: Char) = entries.firstOrNull { it.code == c } }
}

/** How the answer was given. */
enum class Input(val code: Char) {
    REMOTE('r'), KINECT('k'), WEB('w');

    companion object { fun of(c: Char) = entries.firstOrNull { it.code == c } }
}

/**
 * A number line question for Drumul: the line runs [lo]..[hi] and the child looks for [target].
 * A jump within [near] (10 % of the line) is right: a 7-year-old's number line is that rough while it is
 * being learnt (Siegler & Booth 2004), and a stricter bar makes most jumps "wrong". Mastery asks for more:
 * a typical [error] of [PRECISE_SHARE] (5 %, the plan's target; [Progress]).
 */
data class LineSpec(val lo: Int, val hi: Int, val target: Int) {
    val near: Int get() = max(1, ((hi - lo) * NEAR_SHARE).roundToInt())
    /** One remote press moves this far (1 % of the line, at least 1). */
    val step: Int get() = max(1, (hi - lo) / 100)

    fun ok(given: Int) = abs(given - target) <= near

    /** The marks along the line while it is supported ([Support]): every 5 up to 20, else every tenth. */
    val tick: Int get() = if (hi - lo <= 20) 5 else (hi - lo) / 10
    /** The way to a number ("Uite cum"): jumps of [jump] (ten up to 100, then the line's tenth), then [small] steps. */
    val jump: Int get() = if (hi - lo <= 100) 10 else (hi - lo) / 10
    val small: Int get() = max(1, jump / 10)

    /** How far [given] is from the target, as a share of the line (Siegler's percent absolute error / 100). */
    fun error(given: Int): Double = abs(given - target).toDouble() / max(1, hi - lo)

    companion object {
        const val NEAR_SHARE = 0.10
        const val PRECISE_SHARE = 0.05
    }

    /**
     * How much of the line is drawn for a child (a child guessed on a bare 0..100 line). It starts with
     * every mark numbered and fades: [UP_AFTER] precise jumps in a row take one support away, a jump outside [NEAR_SHARE]
     * gives one back. Counted from the child's own jumps (fading scaffolds; Siegler & Booth 2004 on anchors).
     */
    enum class Support {
        /** Every [tick] marked and numbered. */
        NUMBERED,
        /** Every [tick] marked, only the middle numbered. */
        MARKED,
        /** Only the middle, marked and numbered. */
        MIDDLE,
        /** The bare line: its ends only. Mastery needs this. */
        BARE;

        /** After a jump with [error] (share of the line), with [run] precise jumps before it here: the support and run. */
        fun after(error: Double, run: Int): Pair<Support, Int> = when {
            error > NEAR_SHARE -> entries[maxOf(0, ordinal - 1)] to 0
            error > PRECISE_SHARE -> this to 0
            run + 1 >= UP_AFTER && this != BARE -> entries[ordinal + 1] to 0
            else -> this to run + 1
        }

        companion object { const val UP_AFTER = 3 }
    }
}

/**
 * One step of an item answered in several picks (learn-v2): a syllable of Silabe magnet, an operation
 * of a word problem. [ask] is its question ("" = none), [answer] the right card among [choices], [how]
 * the worked way after a wrong pick ("48 − 12 = 36"), [said] what the voice reads for the question.
 */
data class Step(
    val ask: String,
    val answer: String,
    val choices: List<String>,
    val how: String = "",
    val said: String = "",
    /** A wrong card → why it is wrong (a word problem's typical mistakes), said and shown with "Uite cum". */
    val mistakes: Map<String, String> = emptyMap(),
    /** Words, not numbers, on its cards ("Sumă și cât"): drawn as three wide cards ("Care metodă?"). */
    val wide: Boolean = false,
) {
    /** The cards after [shift] rotations: each shift moves the right card ([Item.shown]). */
    fun shown(shift: Int): List<String> = rotate(choices, shift)
}

/** [xs] rotated left [shift] times. */
internal fun <T> rotate(xs: List<T>, shift: Int): List<T> {
    val n = xs.size
    if (n == 0) return xs
    val s = ((shift % n) + n) % n
    return List(n) { xs[(it + s) % n] }
}

/**
 * One question. [key] is canonical and stable ("add20:7+8", "line100:73"): the log, the item ratings
 * and the retests use it. [prompt] is what the wall shows, [solved] the same line answered (shown with
 * every outcome), [choices] the cards (Alege; the right one is [answer]), [how] the "Uite cum" line,
 * [beta] the item's starting difficulty on its skill's logit scale (0 = an average item of the skill).
 * Drumul questions carry their [line] instead of choices.
 *
 * Learn-v2 additions, all empty for maths:
 * - [faces]: what a card shows instead of its text (Citesc: the word's picture);
 * - [parts]: the prompt in pieces (a word's syllables: the syllable cue; Silabe magnet: its slots);
 * - [gaps]: the [parts] the child fills, in order, one [steps] entry each (Silabe magnet);
 * - [steps]: the picks of a multi-step item (Silabe magnet, word problems);
 * - [picture]: shown with the question; [said]: what the voice reads for it ("" = nothing);
 * - [problem]: a word problem's text and figure ([WordProblems]).
 */
data class Item(
    val key: String,
    val skill: String,
    val prompt: String,
    val answer: String,
    val choices: List<String> = emptyList(),
    val how: String = "",
    val beta: Double = 0.0,
    val line: LineSpec? = null,
    val solved: String = if (line != null) prompt else "$prompt = $answer",
    val faces: Map<String, String> = emptyMap(),
    val parts: List<String> = emptyList(),
    val gaps: List<Int> = emptyList(),
    val steps: List<Step> = emptyList(),
    val picture: String = "",
    val said: String = "",
    val problem: Problem? = null,
    /** A new fact: the wall shows it (and its "Uite cum") before asking it; that first answer is not counted. */
    val intro: Boolean = false,
    /** An exam question: its options, its way, its figure. */
    val exam: io.github.bogdanr.polyorama.core.learn.exam.ExamQ? = null,
) {
    /** The cards in the order shown after [shift] rotations ([Round.shift]): each shift moves the right card. */
    fun shown(shift: Int): List<String> = rotate(choices, shift)

    /** What a card with [choice] on it shows: its picture, or the text itself. */
    fun face(choice: String): String = faces[choice] ?: choice

    /** Is [given] (a card's text, or a Drumul number) right? */
    fun right(given: String): Boolean {
        val l = line ?: return given == answer
        return given.toIntOrNull()?.let(l::ok) ?: false
    }
}

/** One answer, as logged (record `A`, [LogCodec]). */
data class Answer(
    /** Wall clock, epoch ms. */
    val tMs: Long,
    val child: String,
    val skill: String,
    val item: String,
    /** The card's text or the number jumped to; "" = no answer. */
    val given: String,
    val ok: Boolean,
    /** From the question appearing to the commit. */
    val rtMs: Long,
    val deadlineMs: Long,
    val attempt: Attempt,
    val input: Input,
)
