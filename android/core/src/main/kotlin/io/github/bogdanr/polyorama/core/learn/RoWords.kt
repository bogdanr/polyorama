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
        w("sa-re", "🧂", 1), w("mâ-nă", "✋", 1), w("gu-ră", "👄", 1), w("zâ-nă", "🧚", 1), w("os", "🦴", 1),
        // Level 2: three syllables, closed syllables, consonant clusters.
        w("pi-si-că", "🐱", 2), w("ma-și-nă", "🚗", 2), w("ba-na-nă", "🍌", 2), w("ba-lon", "🎈", 2),
        w("ca-dou", "🎁", 2), w("car-te", "📖", 2), w("ca-pră", "🐐", 2), w("peș-te", "🐟", 2),
        w("șar-pe", "🐍", 2), w("tren", "🚂", 2), w("melc", "🐌", 2), w("tort", "🎂", 2), w("lap-te", "🥛", 2),
        w("mun-te", "⛰️", 2), w("mor-cov", "🥕", 2), w("al-bi-nă", "🐝", 2), w("fur-ni-că", "🐜", 2),
        w("flu-tu-re", "🦋", 2), w("i-ni-mă", "❤️", 2), w("a-vi-on", "✈️", 2), w("ro-bot", "🤖", 2),
        w("va-por", "🚢", 2), w("din-te", "🦷", 2), w("lin-gu-ră", "🥄", 2), w("por-to-ca-lă", "🍊", 2),
        w("căp-șu-nă", "🍓", 2), w("ro-și-e", "🍅", 2),
        // 2026-12-12 (owner: "add more words"): animals, food, things, nature, the body.
        w("ve-ve-ri-ță", "🐿️", 2), w("pa-pa-gal", "🦜", 2), w("pin-gu-in", "🐧", 2), w("ti-gru", "🐯", 2),
        w("e-le-fant", "🐘", 2), w("ze-bră", "🦓", 2), w("cro-co-dil", "🐊", 2), w("că-mi-lă", "🐫", 2),
        w("vul-pe", "🦊", 2), w("porc", "🐷", 2), w("co-coș", "🐓", 2), w("gă-i-nă", "🐔", 2), w("buf-ni-ță", "🦉", 2),
        w("le-bă-dă", "🦢", 2), w("ca-ra-ca-ti-ță", "🐙", 2), w("ba-le-nă", "🐋", 2), w("del-fin", "🐬", 2),
        w("bu-bu-ru-ză", "🐞", 2), w("pa-să-re", "🐦", 2), w("pe-pe-ne", "🍉", 2), w("a-na-nas", "🍍", 2),
        w("co-cos", "🥥", 2), w("cas-tra-ve-te", "🥒", 2), w("po-rumb", "🌽", 2), w("car-tof", "🥔", 2),
        w("brân-ză", "🧀", 2), w("cu-țit", "🔪", 2), w("um-bre-lă", "☂️", 2), w("pă-lă-ri-e", "🎩", 2),
        w("te-le-fon", "📱", 2), w("te-le-vi-zor", "📺", 2), w("lu-mâ-na-re", "🕯️", 2), w("clo-pot", "🔔", 2),
        w("mă-tu-ră", "🧹", 2), w("să-pun", "🧼", 2), w("sca-un", "🪑", 2), w("cas-tel", "🏰", 2), w("cort", "⛺", 2),
        w("trac-tor", "🚜", 2), w("mo-to-ci-cle-tă", "🏍️", 2), w("e-li-cop-ter", "🚁", 2), w("an-co-ră", "⚓", 2),
        w("tro-ti-ne-tă", "🛴", 2), w("fulg", "❄️", 2), w("vul-can", "🌋", 2), w("frun-ză", "🍁", 2),
        w("tran-da-fir", "🌹", 2), w("cac-tus", "🌵", 2), w("brad", "🌲", 2), w("lim-bă", "👅", 2),
        w("ur-su-leț", "🧸", 2), w("fan-to-mă", "👻", 2), w("șo-se-te", "🧦", 2), w("cu-ti-e", "📦", 2),
        w("pi-an", "🎹", 2), w("trom-pe-tă", "🎺", 2), w("sa-xo-fon", "🎷", 2), w("ta-xi", "🚕", 2),
        w("a-u-to-buz", "🚌", 2), w("ca-mi-on", "🚚", 2),
        // Level 3: diphthongs and harder clusters.
        w("pâi-ne", "🍞", 3), w("câi-ne", "🐶", 3), w("soa-re", "☀️", 3), w("floa-re", "🌸", 3), w("stea", "⭐", 3),
        w("ploa-ie", "🌧️", 3), w("lă-mâ-ie", "🍋", 3), w("mie-re", "🍯", 3), w("stru-guri", "🍇", 3),
        w("la-lea", "🌷", 3), w("bi-ci-cle-tă", "🚲", 3), w("cre-ion", "✏️", 3),
        w("ie-pu-re", "🐰", 3), w("șoa-re-ce", "🐭", 3), w("oa-ie", "🐑", 3), w("broas-că", "🐸", 3),
        w("țes-toa-să", "🐢", 3), w("pă-ian-jen", "🕷️", 3), w("leu", "🦁", 3), w("zmeu", "🪁", 3), w("mai-mu-ță", "🐒", 3),
        w("pier-si-că", "🍑", 3), w("ar-dei", "🌶️", 3), w("us-tu-roi", "🧄", 3), w("bom-boa-nă", "🍬", 3),
        w("a-ca-dea", "🍭", 3), w("foar-fe-că", "✂️", 3), w("co-roa-nă", "👑", 3), w("cur-cu-beu", "🌈", 3),
        w("scoi-că", "🐚", 3), w("vi-oa-ră", "🎻", 3),
        // The letter groups (clasa I, after the letters): the group is missing, the child picks it.
        g("ceas", "⌚", "ce"), g("cerc", "⭕", "ce"), g("cerb", "🦌", "ce"), g("cea-pă", "🧅", "ce"),
        g("ci-re-șe", "🍒", "ci"), g("ciu-per-că", "🍄", "ci"), g("a-ri-ci", "🦔", "ci"),
        g("che-ie", "🔑", "che"), g("u-re-che", "👂", "che"), g("o-che-la-ri", "👓", "che"),
        g("chi-ta-ră", "🎸", "chi"), g("ochi", "👁️", "chi"),
        g("gean-tă", "👜", "ge"), g("min-ge", "⚽", "ge"), g("ful-ger", "⚡", "ge"),
        g("gi-ra-fă", "🦒", "gi"),
        g("ghea-ță", "🧊", "ghe"), g("ghem", "🧶", "ghe"),
        g("ghioz-dan", "🎒", "ghi"),
        g("ra-che-tă", "🚀", "che"), g("re-chin", "🦈", "chi"), g("ro-chi-e", "👗", "chi"), g("pi-cior", "🦵", "ci"),
        g("cio-can", "🔨", "ci"), g("cio-co-la-tă", "🍫", "ci"), g("în-ghe-ța-tă", "🍦", "ghe"),
    )

    /**
     * Sentences to read (Citesc propoziții, 2026-12-12): the child reads the sentence and picks the picture of
     * its missing word ([Sentence.word], a picture word above); the two other pictures do not fit it.
     */
    val SENTENCES: List<Sentence> = listOf(
        s("Vaca ne dă …", "lapte", "lapte", "foc", "tren"),
        s("Albina face …", "miere", "miere", "nor", "cal"),
        s("Pisica prinde un …", "șoarece", "șoarece", "tren", "nor"),
        s("Noaptea pe cer vedem …", "luna", "lună", "pat", "măr"),
        s("Ziua pe cer strălucește …", "soarele", "soare", "ou", "pui"),
        s("Găina a făcut un …", "ou", "ou", "lup", "foc"),
        s("Mama taie pâinea cu …", "cuțitul", "cuțit", "balon", "nor"),
        s("Plouă, așa că iau …", "umbrela", "umbrelă", "pește", "cal"),
        s("Seara mă culc în …", "pat", "pat", "nor", "pom"),
        s("Cu … deschid ușa.", "cheia", "cheie", "măr", "lup"),
        s("Iepurele mănâncă un …", "morcov", "morcov", "tren", "bec"),
        s("În apă înoată un …", "pește", "pește", "cal", "pat"),
        s("Pe cer zboară un …", "avion", "avion", "pat", "urs"),
        s("Pe șine merge un …", "tren", "tren", "pom", "nas"),
        s("În pom cântă o …", "pasăre", "pasăre", "vacă", "tobă"),
        s("Cățelul roade un …", "os", "os", "nor", "bec"),
        s("Cu … mă spăl pe mâini.", "săpun", "săpun", "lup", "tort"),
        s("La ziua mea am un …", "tort", "tort", "tren", "urs"),
        s("Când e întuneric, aprind …", "becul", "bec", "zar", "pui"),
        s("Mănânc supa cu …", "lingura", "lingură", "pat", "nor"),
        s("Seara ne încălzim la …", "foc", "foc", "nor", "pește"),
        s("Băieții joacă fotbal cu …", "mingea", "minge", "pat", "pește"),
        s("Tata merge la lucru cu …", "mașina", "mașină", "pom", "ou"),
        s("Copiii citesc o …", "carte", "carte", "vacă", "nor"),
        s("Desenez cu un …", "creion", "creion", "urs", "foc"),
        s("Pisica fuge de …", "câine", "câine", "nor", "bec"),
        s("Toamna cad …", "frunzele", "frunză", "tren", "cal"),
        s("Vara mâncăm …", "înghețată", "înghețată", "pat", "foc"),
        s("După ploaie apare …", "curcubeul", "curcubeu", "urs", "pat"),
        s("Pe cap port o …", "pălărie", "pălărie", "pește", "tort"),
        s("Mă joc cu un … de pluș.", "ursuleț", "ursuleț", "nor", "foc"),
        s("Cu … tai hârtia.", "foarfeca", "foarfecă", "lup", "ou"),
        s("Albina zboară din floare în …", "floare", "floare", "tren", "pat"),
    )

    private fun s(text: String, fill: String, word: String, vararg not: String) = Sentence(text, fill, word, not.toList())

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

/**
 * A sentence with one word missing ("…"): [fill] completes it ("Vaca ne dă lapte."), [word] is the picture word
 * shown on its card, [not] the two picture words that don't fit.
 */
data class Sentence(val text: String, val fill: String, val word: String, val not: List<String>) {
    val whole: String get() = text.replace("…", fill).let { if (it.endsWith(".") || it.endsWith("?")) it else "$it." }
}
