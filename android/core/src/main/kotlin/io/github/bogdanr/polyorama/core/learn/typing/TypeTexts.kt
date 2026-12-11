package io.github.bogdanr.polyorama.core.learn.typing

import io.github.bogdanr.polyorama.core.learn.RoWords
import io.github.bogdanr.polyorama.core.photos.Rng

/**
 * What Tastez gives to type (plan typing-v1). Content, in Romanian with ș and ț comma-below. The stories are
 * our own; the race texts are folk proverbs and lines of Eminescu (public domain). Ids are stable: the log
 * names them, and the voice keeps a sentence's recording by its text.
 */
object TypeTexts {
    /** A story: a title and its sentences, typed one at a time. */
    class Story(val id: String, val title: String, val sentences: List<String>)

    /** A race text; [kids] = short enough for a child. */
    class Race(val id: String, val text: String, val kids: Boolean)

    /** Everyday words a child knows, and the first words the home row can make. */
    val WORDS: List<String> = (
        "la sa da de le se ea ele ale fel deja deal ales fals jaf sale lalele fade " +
            "el ei eu tu noi voi ce cu nu în din pe sau și dar mai tot bine rău mare mic mică nou vechi alb negru roșu verde galben " +
            "albastru casă masă scaun pat ușă geam cameră pâine lapte apă suc ceai miere zahăr sare ulei mere pere prune struguri " +
            "cireșe căpșuni lămâie banană morcov ceapă cartof roșie varză fasole supă ciorbă tort bomboane ciocolată înghețată " +
            "mamă tată frate soră bunic bunică unchi mătușă copil copii prieten vecin doamnă domn școală clasă carte caiet creion " +
            "pix gumă ghiozdan pauză lecție temă joc jucărie minge păpușă mașină tren avion vapor bicicletă trotinetă robot zmeu " +
            "balon câine pisică cal vacă oaie capră porc găină rață gâscă cocoș iepure vulpe lup urs veveriță arici cerb șoarece " +
            "pasăre vrabie cioară barză pește broască fluture albină furnică melc păianjen dinozaur dragon zână prinț prințesă rege " +
            "regină castel pădure munte câmp râu lac ocean plajă nisip piatră copac floare iarbă frunză cer soare lună stea nor " +
            "ploaie zăpadă vânt fulger curcubeu iarnă primăvară vară toamnă zi noapte dimineață seară azi mâine ieri acum apoi aici " +
            "acolo sus jos stânga dreapta unu doi trei patru cinci șase șapte opt nouă zece merge vine pleacă aleargă zboară înoată " +
            "cântă dansează râde doarme mănâncă bea citește scrie desenează joacă face vede aude ține spune caută găsește ajută " +
            "iubește vrea poate știe are este sunt frumos bun bună vesel cald rece repede încet ușor greu lung scurt înalt gol plin " +
            "dulce acru"
        ).split(' ').filter { it.isNotEmpty() }.distinct()

    val STORIES: List<Story> = listOf(
        Story("fulg", "Fluturele Fulg", listOf(
            "Fulg este un fluture alb.",
            "El zboară peste o pajiște verde.",
            "Pe o floare galbenă stă o albină.",
            "Albina îi spune bună dimineața.",
            "Fulg vrea să vadă marea.",
            "Albina îi arată drumul spre soare.",
            "Seara, Fulg ajunge pe o plajă caldă.",
            "Valurile cântă, iar fluturele adoarme fericit.",
        )),
        Story("racheta", "Racheta din cutie", listOf(
            "Ana și Luca au o cutie mare.",
            "Din cutie fac o rachetă.",
            "Pun două perne și o lanternă.",
            "Numără încet de la zece la unu.",
            "Racheta pleacă spre lună!",
            "Pe lună găsesc o stea mică.",
            "Steluța vrea să vină acasă cu ei.",
            "Acum, în camera lor, noaptea strălucește.",
        )),
        Story("bruno", "Ursul care nu putea dormi", listOf(
            "Iarna, toți urșii dorm în peșteri.",
            "Doar Bruno, ursul cel mic, nu poate dormi.",
            "El iese afară și se uită la zăpadă.",
            "O bufniță îl întreabă de ce nu doarme.",
            "Bruno spune că îi este dor de primăvară.",
            "Bufnița îi cântă un cântec despre flori.",
            "Ursul cască o dată, apoi încă o dată.",
            "Bruno doarme până când vine primăvara.",
        )),
    )

    val RACES: List<Race> = listOf(
        Race("graba", "Graba strică treaba.", true),
        Race("carte", "Ai carte, ai parte.", true),
        Race("vorba", "Vorba dulce mult aduce.", true),
        Race("fapta", "Fapta bună nu se uită.", true),
        Race("omul", "Omul sfințește locul.", true),
        Race("fierul", "Bate fierul cât e cald.", true),
        Race("prieten", "Prietenul la nevoie se cunoaște.", true),
        Race("ziua", "Ziua bună se cunoaște de dimineață.", true),
        Race("scoala", "Cine se scoală de dimineață, departe ajunge.", true),
        Race("risca", "Cine nu riscă nu câștigă.", true),
        Race("ulciorul", "Ulciorul nu merge de multe ori la apă.", false),
        Race("groapa", "Cine sapă groapa altuia cade singur în ea.", false),
        Race("lupul", "Lupul își schimbă părul, dar năravul ba.", false),
        Race("socoteala", "Socoteala de acasă nu se potrivește cu cea din târg.", false),
        Race("plopii", "Pe lângă plopii fără soț adesea am trecut.", false),
        Race("codrule", "Ce te legeni, codrule, fără ploaie, fără vânt, cu crengile la pământ?", false),
        Race("pasarele", "Somnoroase păsărele pe la cuiburi se adună.", false),
    )

    /** A guest's first minute: every letter of the alphabet, every diacritic (the first is the Romanian pangram). */
    const val PLACE = "Muzicologă în bej vând whisky și tequila, preț fix. Câinele jucăuș mănâncă pâine lângă gară."

    fun story(id: String): Story? = STORIES.firstOrNull { it.id == id }
    fun race(id: String): Race? = RACES.firstOrNull { it.id == id }

    /** The picture of a word a young reader knows (the Citesc words), "" for others. */
    fun picture(word: String): String = RoWords.byWord(word)?.pic.orEmpty()

    /** Only letters (and the space and punctuation) [open] allows? */
    private fun typable(w: String, open: Set<Char>) = w.all { Keyboard.lower(it) in open || !it.isLetter() }

    /** [n] letters for Licurici, the keys most in need first: weighted by need, never three alike in a row. */
    fun letters(st: TypingState, n: Int, rng: Rng): String {
        val open = Ladder.letters(st.known.coerceAtLeast(Ladder.START)).toList()
        val w = open.map { c -> 1.0 + st.key(c).need(st.targetMs) + if (c == st.newKey) 2.0 else 0.0 }
        val out = StringBuilder()
        while (out.length < n) {
            val c = pick(open, w, rng)
            if (out.length >= 2 && out[out.length - 1] == c && out[out.length - 2] == c) continue
            out.append(c)
        }
        return out.toString()
    }

    /**
     * [n] words for Meteori from the open letters, the ones with weak keys more often; the Citesc words too for
     * a young reader. With too few real words (just past the home row), syllables of the open letters fill in.
     */
    fun words(st: TypingState, n: Int, rng: Rng, young: Boolean = false): List<String> {
        val open = Ladder.letters(st.known.coerceAtLeast(Ladder.START))
        val bank = (WORDS + if (young) RoWords.ALL.map { it.word } else emptyList()).distinct().filter { typable(it, open) }
        // No vowel open yet (a test profile starting Meteori early): the letters themselves.
        val pool = (if (bank.size >= MIN_BANK) bank else bank + syllables(open)).ifEmpty { open.map { it.toString() } }
        val w = pool.map { word -> 1.0 + word.toSet().sumOf { c -> st.key(c).need(st.targetMs) + if (c == st.newKey) 1.5 else 0.0 } / word.length * 2 }
        val out = ArrayList<String>()
        while (out.size < n) {
            val word = pick(pool, w, rng)
            if (out.lastOrNull() != word) out += word
        }
        return out
    }

    /** Two-letter syllables (consonant + vowel) of [open], and pairs of them: drills while few words exist. */
    fun syllables(open: Set<Char>): List<String> {
        val vowels = open.filter { it in "aeiouăâî" }
        val cons = open.filter { it !in "aeiouăâî" }
        val one = cons.flatMap { c -> vowels.map { v -> "$c$v" } }
        return one + one.take(6).flatMap { a -> one.take(6).filter { it != a }.map { b -> a + b } }
    }

    /**
     * The story to go on with and the number of its next sentence, counted over every reading of it (the log's
     * `story:<id>:<n>`; the sentence is `n % size`): a story half typed first, else the one typed least, so a
     * finished story comes round again only after the others.
     */
    fun nextStory(st: TypingState): Pair<Story, Int> {
        STORIES.firstOrNull { s -> (st.story[s.id] ?: 0) % s.sentences.size != 0 }?.let { return it to st.story.getValue(it.id) }
        val s = STORIES.minByOrNull { (st.story[it.id] ?: 0) / it.sentences.size }!!
        return s to (st.story[s.id] ?: 0)
    }

    /** Sentence [n] of [s] (counted over its readings). */
    fun sentence(s: Story, n: Int): String = s.sentences[n % s.sentences.size]

    /** A race text: one with a ghost to beat half the time, else one not raced yet; short ones for a child. */
    fun race(st: TypingState, adult: Boolean, rng: Rng): Race {
        val fits = RACES.filter { adult || it.kids }
        val raced = fits.filter { st.best.containsKey(it.id) }
        val fresh = fits.filter { !st.best.containsKey(it.id) }
        return when {
            raced.isNotEmpty() && (fresh.isEmpty() || rng.nextInt(2) == 0) -> raced[rng.nextInt(raced.size)]
            fresh.isNotEmpty() -> fresh[rng.nextInt(fresh.size)]
            else -> fits[rng.nextInt(fits.size)]
        }
    }

    private fun <T> pick(xs: List<T>, w: List<Double>, rng: Rng): T {
        val total = w.sum()
        var r = (rng.nextLong() ushr 11).toDouble() / (1L shl 53) * total
        for (i in xs.indices) { r -= w[i]; if (r <= 0) return xs[i] }
        return xs.last()
    }

    /** Real words needed before the syllable drills step aside. */
    const val MIN_BANK = 12
}
