package io.github.bogdanr.polyorama.core.learn

/**
 * A picture word for the young reader (learn-v2 LR): [syl] its syllables as the school splits them
 * (DOOM: "peș-te", "ca-pră", "soa-re"), [pic] its picture (an emoji: the wall draws it with the system
 * font, and leaves out a word whose picture that font lacks), [level] 1 = one syllable or two open ones,
 * 2 = longer words and consonant clusters, 3 = diphthongs (oa, ea, ie, âi). [group] = the letter group
 * the word teaches (ce, ci, che, chi, ge, gi, ghe, ghi), "" for the others.
 */
data class Word(val word: String, val syl: List<String>, val pic: String, val level: Int, val group: String = "") {
    /** Where [group] starts in [word] (-1 without one). */
    val groupAt: Int get() = if (group.isEmpty()) -1 else word.indexOf(group)
}

/**
 * The words (learn-v2 LR). Pictures a 7-year-old names at once, words of the abecedar's kind, no
 * pictures with two likely names (a wave could be "val" or "mare": left out). The group words have the
 * group where the child hears it: "ceas" (ce), "ochi" (chi), "minge" (ge).
 */
object RoWords {
    val ALL: List<Word> = listOf(
        // Level 1: one syllable, or two open syllables.
        w("cal", "🐴", 1), w("pat", "🛏️", 1), w("nas", "👃", 1), w("pom", "🌳", 1), w("lup", "🐺", 1),
        w("nor", "☁️", 1), w("foc", "🔥", 1), w("urs", "🐻", 1), w("măr", "🍎", 1), w("ou", "🥚", 1),
        w("zar", "🎲", 1), w("bec", "💡", 1), w("pui", "🐤", 1), w("lu-nă", "🌙", 1), w("ca-să", "🏠", 1),
        w("va-că", "🐄", 1), w("ra-ță", "🦆", 1), w("pa-ră", "🍐", 1), w("to-bă", "🥁", 1), w("u-șă", "🚪", 1),
        w("sa-re", "🧂", 1),
        // Level 2: three syllables, closed syllables, consonant clusters.
        w("pi-si-că", "🐱", 2), w("ma-și-nă", "🚗", 2), w("ba-na-nă", "🍌", 2), w("ba-lon", "🎈", 2),
        w("ca-dou", "🎁", 2), w("car-te", "📖", 2), w("ca-pră", "🐐", 2), w("peș-te", "🐟", 2),
        w("șar-pe", "🐍", 2), w("tren", "🚂", 2), w("melc", "🐌", 2), w("tort", "🎂", 2), w("lap-te", "🥛", 2),
        w("mun-te", "⛰️", 2), w("mor-cov", "🥕", 2), w("al-bi-nă", "🐝", 2), w("fur-ni-că", "🐜", 2),
        w("flu-tu-re", "🦋", 2), w("i-ni-mă", "❤️", 2), w("a-vi-on", "✈️", 2), w("ro-bot", "🤖", 2),
        w("va-por", "🚢", 2), w("din-te", "🦷", 2), w("lin-gu-ră", "🥄", 2), w("por-to-ca-lă", "🍊", 2),
        w("căp-șu-nă", "🍓", 2), w("ro-și-e", "🍅", 2),
        // Level 3: diphthongs and harder clusters.
        w("pâi-ne", "🍞", 3), w("câi-ne", "🐶", 3), w("soa-re", "☀️", 3), w("floa-re", "🌸", 3), w("stea", "⭐", 3),
        w("ploa-ie", "🌧️", 3), w("lă-mâ-ie", "🍋", 3), w("mie-re", "🍯", 3), w("stru-guri", "🍇", 3),
        w("la-lea", "🌷", 3), w("bi-ci-cle-tă", "🚲", 3), w("cre-ion", "✏️", 3),
        // The letter groups (clasa I, after the letters): the group is missing, the child picks it.
        g("ceas", "⌚", "ce"), g("cerc", "⭕", "ce"), g("cerb", "🦌", "ce"), g("cea-pă", "🧅", "ce"),
        g("ci-re-șe", "🍒", "ci"), g("ciu-per-că", "🍄", "ci"), g("a-ri-ci", "🦔", "ci"),
        g("che-ie", "🔑", "che"), g("u-re-che", "👂", "che"), g("o-che-la-ri", "👓", "che"),
        g("chi-ta-ră", "🎸", "chi"), g("ochi", "👁️", "chi"),
        g("gean-tă", "👜", "ge"), g("min-ge", "⚽", "ge"), g("ful-ger", "⚡", "ge"),
        g("gi-ra-fă", "🦒", "gi"),
        g("ghea-ță", "🧊", "ghe"), g("ghem", "🧶", "ghe"),
        g("ghioz-dan", "🎒", "ghi"),
    )

    private val BY_WORD: Map<String, Word> = ALL.associateBy { it.word }

    fun byWord(word: String): Word? = BY_WORD[word]

    /** The letter groups and the two each is mixed up with (same consonant sound family, one letter apart). */
    val GROUP_CONFUSERS: Map<String, List<String>> = mapOf(
        "ce" to listOf("che", "ci"), "ci" to listOf("chi", "ce"),
        "che" to listOf("ce", "chi"), "chi" to listOf("ci", "che"),
        "ge" to listOf("ghe", "gi"), "gi" to listOf("ghi", "ge"),
        "ghe" to listOf("ge", "ghi"), "ghi" to listOf("gi", "ghe"),
    )

    private fun w(syl: String, pic: String, level: Int): Word {
        val parts = syl.split('-')
        return Word(parts.joinToString(""), parts, pic, level)
    }

    private fun g(syl: String, pic: String, group: String): Word {
        val parts = syl.split('-')
        return Word(parts.joinToString(""), parts, pic, 3, group)
    }
}
