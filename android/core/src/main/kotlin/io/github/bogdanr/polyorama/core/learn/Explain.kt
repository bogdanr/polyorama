package io.github.bogdanr.polyorama.core.learn

/**
 * How long the wall shows the worked explanation after a wrong answer, alone on a calm screen
 * (owner, 2026-11-03: "only the explanation on screen, at least 5 seconds, depending on the difficulty
 * of the question" and "it depends on the game").
 *
 * - The game: a base per [Format] (Drumul's line shows the gap at a glance; Alege's way is read).
 * - The explanation: each step after the first ("…, apoi …") and every character past a short line
 *   give the child time to follow it (a 7-year-old reads by syllables).
 * - The question: harder items ([Item.beta], logits) stay a little longer.
 *
 * Never under [MIN_MS], never over [MAX_MS] (a long wait reads as the wall being stuck).
 */
object Explain {
    const val MIN_MS = 5000L
    const val MAX_MS = 14_000L
    /** Characters a short line has before reading time is added. */
    const val SHORT = 24
    const val PER_CHAR_MS = 60L
    const val PER_STEP_MS = 1500L
    const val PER_LOGIT_MS = 700L

    fun baseMs(f: Format): Long = when (f) {
        Format.WALK -> 5000L
        Format.PICK -> 5500L
        Format.DO -> 5000L
        Format.DESK -> 7000L
    }

    /** Extra steps of a worked way: "a, apoi b" has one. */
    fun steps(how: String): Int = Regex(""",\s*(?:apoi|then)\b|;\s""").findAll(how).count()

    fun ms(format: Format, item: Item): Long {
        val reading = (item.how.length - SHORT).coerceAtLeast(0) * PER_CHAR_MS
        val hard = (item.beta.coerceIn(0.0, 3.0) * PER_LOGIT_MS).toLong()
        return (baseMs(format) + steps(item.how) * PER_STEP_MS + reading + hard).coerceIn(MIN_MS, MAX_MS)
    }
}
