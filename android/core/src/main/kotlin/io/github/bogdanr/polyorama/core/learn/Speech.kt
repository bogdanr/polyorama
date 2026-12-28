package io.github.bogdanr.polyorama.core.learn

/**
 * What the wall's voice reads (learn-v2 LV): the line shown, with what fono's voice gets wrong put
 * right. Measured on the room's fono (2026-12-11, its TTS heard back through its own Whisper): `=` is
 * read as the English "equal", while "plus", "minus", "ori" and "fac" are read right; a sentence comes
 * back word for word, a lone syllable does not (so the wall never says one on its own).
 *
 * Never put a child's name in a spoken line: the voice is a cloud service (plan v1 §6, names stay in
 * the cluster doc).
 */
object Speech {
    private val THOUSANDS = Regex("""(\d)[   ](\d{3})(?!\d)""")
    private val DIVIDE = Regex("""(\d) : (\d)""")
    private val SPACES = Regex("""\s+""")

    /** [shown] as the voice should read it: signs as words, numbers whole ("10 000" → "10000"). */
    fun ro(shown: String): String {
        var s = shown
        // Twice: "1 000 000" has two separators.
        repeat(2) { s = THOUSANDS.replace(s, "$1$2") }
        s = DIVIDE.replace(s, "$1 împărțit la $2")
        s = s.replace(" = ", " fac ")
            .replace(" + ", " plus ")
            .replace(" − ", " minus ").replace(" - ", " minus ")
            .replace(" × ", " ori ")
            .replace(" ? ", " cât ")
            .replace("…", "")
        return SPACES.replace(s, " ").trim()
    }

    /** The same for English: only the signs a voice skips or misreads. */
    fun en(shown: String): String = SPACES.replace(shown.replace(" = ", " equals ").replace(" + ", " plus ").replace(" − ", " minus ").replace(" - ", " minus ")
        .replace(" × ", " times ").replace(" ÷ ", " divided by ").replace("…", ""), " ").trim()

    /** How long [said] takes at a calm pace, before its recording exists: about 14 characters a second. */
    fun estimateMs(said: String): Long = if (said.isBlank()) 0L else 500L + said.length * 70L
}
