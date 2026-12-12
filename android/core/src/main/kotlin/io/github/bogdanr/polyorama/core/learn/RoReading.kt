package io.github.bogdanr.polyorama.core.learn

import io.github.bogdanr.polyorama.core.photos.Rng

/**
 * The reading items (learn-v2 LR; plan v1 §3 "systematic phonics → fluency": Ehri et al. 2001, Castles,
 * Rastle & Nation 2018) from [RoWords]:
 *
 * - **Citesc** ([Track.READ]): the word on the wall in its syllables, three pictures; the child reads it
 *   and picks its picture. The other two pictures' words start like it where possible (same first
 *   syllable or letter, same length), so the first letter alone never gives it away.
 * - **Silabe magnet** ([Track.BUILD]): the picture, the word's empty slots, the voice says the word; the
 *   child picks its syllables in order. Each pick's other cards are the same syllable one letter away
 *   (a confusable consonant, b/d/p, m/n, l/r, c/g…, or vowel, a/ă, e/i, o/u) and, when the word has one,
 *   another of its own syllables (the order).
 * - **Groups** ([ReadSkill.GROUPS]): the word with its letter group missing; the cards are the group and
 *   the two it is mixed up with (che / ce / chi).
 * - **Sentences** ([ReadSkill.SENTENCES], 2026-12-12): a sentence with a word missing; the child reads it and picks
 *   the picture that completes it ([RoWords.SENTENCES]). Reading for meaning, the step after single words.
 * - **Diacritics** ([ReadSkill.DIACRITICS], 2026-12-12): the word with its syllable that has ă, â, î, ș or ț missing;
 *   the cards are that syllable and its twins without them or with the other one ("ță": ta, tă, ța). The younger
 *   child's Silabe magnet misses on 2026-12-11 were all of this kind (ușă → u-șa, rață → ra-tă).
 *
 * Reading is rated on accuracy; Citesc's mastery also waits for a fluent reading time ([Skill.fluentGates]).
 * Keys are `<skill>:<word>`.
 */
object RoReading {
    fun words(skill: ReadSkill): List<Word> = when (skill) {
        ReadSkill.GROUPS -> RoWords.ALL.filter { it.group.isNotEmpty() }
        ReadSkill.SENTENCES -> emptyList()
        ReadSkill.DIACRITICS -> RoWords.ALL.filter { it.group.isEmpty() && diacriticAt(it) >= 0 && twins(it.syl[diacriticAt(it)], Rng(0)).size >= 2 }
        else -> RoWords.ALL.filter { it.group.isEmpty() && it.level in skill.levels }
    }

    fun candidates(skill: ReadSkill, rng: Rng): List<Item> =
        if (skill == ReadSkill.SENTENCES) RoWords.SENTENCES.mapNotNull { sentence(it, rng) }
        else words(skill).map { item(skill, it, rng) }

    fun byKey(key: String, rng: Rng): Item? {
        val skill = ReadSkill.of(key.substringBefore(':')) ?: return null
        val rest = key.substringAfter(':', "")
        if (skill == ReadSkill.SENTENCES) return RoWords.SENTENCES.firstOrNull { it.word == rest }?.let { sentence(it, rng) }
        val w = RoWords.byWord(rest) ?: return null
        return if (w in words(skill)) item(skill, w, rng) else null
    }

    fun item(skill: ReadSkill, w: Word, rng: Rng): Item = when {
        skill.track == Track.READ -> read(skill, w, rng)
        skill == ReadSkill.GROUPS -> group(skill, w, rng)
        skill == ReadSkill.DIACRITICS -> diacritic(skill, w, rng)
        else -> build(skill, w, rng)
    }

    private fun key(skill: ReadSkill, w: Word) = "${skill.id}:${w.word}"

    private fun hard(w: Word) = w.word.count { it in "ășțâî" }

    private fun read(skill: ReadSkill, w: Word, rng: Rng): Item {
        val others = lookAlikes(w, rng)
        val choices = shuffled(others.map { it.word } + w.word, rng)
        return Item(
            key = key(skill, w), skill = skill.id, prompt = w.word, answer = w.word, choices = choices,
            how = w.syl.joinToString("-"),
            beta = -0.6 + 0.35 * (w.syl.size - 1) + 0.3 * (w.level - 1) + 0.1 * hard(w),
            solved = w.word, faces = (others + w).associate { it.word to it.pic }, parts = w.syl, picture = w.pic,
        )
    }

    /** A sentence with a word missing, its picture among two that don't fit; null if a word has no picture. */
    private fun sentence(st: Sentence, rng: Rng): Item? {
        val w = RoWords.byWord(st.word) ?: return null
        val others = st.not.map { RoWords.byWord(it) ?: return null }
        return Item(
            key = "${ReadSkill.SENTENCES.id}:${st.word}", skill = ReadSkill.SENTENCES.id, prompt = st.text, answer = w.word,
            choices = shuffled(others.map { it.word } + w.word, rng), how = st.whole,
            beta = -0.4 + 0.08 * st.text.split(' ').size,
            solved = st.whole, faces = (others + w).associate { it.word to it.pic }, parts = listOf(st.text), picture = w.pic,
        )
    }

    private const val DIACRITICS = "ăâîșț"

    /** The first syllable of [w] with a diacritic, -1 if none. */
    internal fun diacriticAt(w: Word): Int = w.syl.indexOfFirst { s -> s.any { it in DIACRITICS } }

    private val TWINS = mapOf('ă' to "aâ", 'â' to "aîă", 'î' to "iâ", 'ș' to "s", 'ț' to "t")
    private val PLAIN = mapOf('a' to "ă", 'i' to "î")

    /**
     * Wrong cards for syllable [s]: one diacritic dropped (the slip: "ță" → tă, ța), then all dropped ("ta"), then a
     * vowel's other twin ("nă" → nâ) when that is all there is.
     */
    internal fun twins(s: String, rng: Rng): List<String> {
        val at = s.indices.filter { s[it] in TWINS }
        fun swap(x: String, i: Int, c: Char) = x.substring(0, i) + c + x.substring(i + 1)
        val dropOne = at.map { i -> swap(s, i, TWINS.getValue(s[i])[0]) }
        val dropAll = at.fold(s) { x, i -> swap(x, i, TWINS.getValue(s[i])[0]) }
        val other = at.flatMap { i -> TWINS.getValue(s[i]).drop(1).map { swap(s, i, it) } }
        // Last: a plain vowel given a diacritic ("și" → șî), for a syllable whose only twin is its consonant's.
        val added = s.indices.filter { s[it] in PLAIN }.flatMap { i -> PLAIN.getValue(s[i]).map { swap(s, i, it) } }
        return (shuffled(dropOne, rng) + dropAll + shuffled(other, rng) + shuffled(added, rng)).distinct().filter { it != s }
    }

    private fun diacritic(skill: ReadSkill, w: Word, rng: Rng): Item {
        val at = diacriticAt(w)
        val syl = w.syl[at]
        val before = w.syl.take(at).joinToString("")
        val after = w.syl.drop(at + 1).joinToString("")
        val parts = listOf(before, syl, after).filter { it.isNotEmpty() }
        val cards = shuffled(twins(syl, rng).take(2) + syl, rng)
        return Item(
            key = key(skill, w), skill = skill.id, prompt = w.word, answer = w.word, how = w.syl.joinToString("-"),
            beta = -0.1 + 0.2 * syl.count { it in DIACRITICS } + 0.1 * (w.level - 1),
            solved = w.word, parts = parts, gaps = listOf(parts.indexOf(syl)),
            steps = listOf(Step(ask = "", answer = syl, choices = cards)), picture = w.pic, said = w.word,
        )
    }

    private fun build(skill: ReadSkill, w: Word, rng: Rng): Item {
        val steps = w.syl.map { s -> Step(ask = "", answer = s, choices = shuffled(syllableCards(s, w, rng) + s, rng)) }
        return Item(
            key = key(skill, w), skill = skill.id, prompt = w.word, answer = w.word,
            how = w.syl.joinToString("-"),
            beta = -0.3 + 0.35 * (w.syl.size - 1) + 0.25 * (w.level - 1),
            solved = w.word, parts = w.syl, gaps = w.syl.indices.toList(), steps = steps, picture = w.pic, said = w.word,
        )
    }

    private fun group(skill: ReadSkill, w: Word, rng: Rng): Item {
        val at = w.groupAt
        val parts = listOf(w.word.substring(0, at), w.group, w.word.substring(at + w.group.length)).filter { it.isNotEmpty() }
        val cards = shuffled(RoWords.GROUP_CONFUSERS.getValue(w.group) + w.group, rng)
        return Item(
            key = key(skill, w), skill = skill.id, prompt = w.word, answer = w.word,
            how = w.syl.joinToString("-"),
            beta = when (w.group) { "ce", "ci" -> 0.1; "ge", "gi" -> 0.25; "che", "chi" -> 0.35; else -> 0.5 },
            solved = w.word, parts = parts, gaps = listOf(parts.indexOf(w.group)),
            steps = listOf(Step(ask = "", answer = w.group, choices = cards)), picture = w.pic, said = w.word,
        )
    }

    /** Two other words with other pictures, alike where possible: same first syllable, first letter, length. */
    private fun lookAlikes(w: Word, rng: Rng): List<Word> {
        val pool = RoWords.ALL.filter { it.word != w.word && it.pic != w.pic && it.group.isEmpty() }
        return pool.map { o ->
            var s = 0.0
            if (o.syl[0] == w.syl[0]) s += 4
            else if (o.word[0] == w.word[0]) s += 3.2
            if (o.syl.size == w.syl.size) s += 1.5
            if (o.level == w.level) s += 0.5
            // A little noise only: a word starting alike always beats one that doesn't (the first letter never gives it away).
            o to s + rng.nextInt(1000) / 1000.0
        }.sortedByDescending { it.second }.take(2).map { it.first }
    }

    private const val VOWELS = "aăâeiîou"
    private val CONSONANT = mapOf(
        'b' to "dp", 'd' to "bt", 'p' to "bt", 't' to "dp", 'm' to "n", 'n' to "m", 'l' to "r", 'r' to "l",
        's' to "ș", 'ș' to "s", 'ț' to "t", 'c' to "g", 'g' to "c", 'f' to "v", 'v' to "f", 'z' to "s",
    )
    private val VOWEL = mapOf('a' to "ă", 'ă' to "a", 'â' to "ă", 'î' to "ă", 'e' to "i", 'i' to "e", 'o' to "u", 'u' to "o")

    /** Two wrong cards for syllable [s] of [w]: another of its syllables (the order), then one letter away. */
    internal fun syllableCards(s: String, w: Word, rng: Rng): List<String> {
        val out = LinkedHashSet<String>()
        w.syl.filter { it != s }.let { if (it.isNotEmpty()) out += it[rng.nextInt(it.size)] }
        val near = ArrayList<String>()
        val c = s.indexOfFirst { it !in VOWELS }
        if (c >= 0) CONSONANT[s[c]]?.let { alt -> near += s.substring(0, c) + alt[rng.nextInt(alt.length)] + s.substring(c + 1) }
        // A vowel swap only in a syllable with one vowel: "soa" → "sua" is no syllable anyone writes.
        val v = s.indices.filter { s[it] in VOWELS }
        if (v.size == 1) VOWEL[s[v[0]]]?.let { alt -> near += s.substring(0, v[0]) + alt + s.substring(v[0] + 1) }
        for (x in shuffled(near, rng)) if (out.size < 2 && x != s) out += x
        // Still short (a one-syllable word with no swap): a syllable of another word starting alike.
        if (out.size < 2) {
            val others = RoWords.ALL.flatMap { it.syl }.distinct().filter { it != s && it !in out }
            val alike = others.filter { it[0] == s[0] }.ifEmpty { others.filter { it.length == s.length } }.ifEmpty { others }
            for (x in shuffled(alike, rng)) { if (out.size >= 2) break; out += x }
        }
        return out.take(2)
    }

    private fun <T> shuffled(xs: List<T>, rng: Rng): List<T> {
        val a = xs.toMutableList()
        for (i in a.size - 1 downTo 1) {
            val j = rng.nextInt(i + 1)
            val t = a[i]; a[i] = a[j]; a[j] = t
        }
        return a
    }
}
