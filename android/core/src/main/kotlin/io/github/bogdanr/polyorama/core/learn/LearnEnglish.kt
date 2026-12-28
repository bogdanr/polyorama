package io.github.bogdanr.polyorama.core.learn

/**
 * The general maths lessons in English (owner 2026-12-28), for a home whose language is not Romanian. The Romanian
 * generators stay the source: an [Item] is made as always and its words are then said in English ([of]), so a question's
 * key, numbers, cards' order and difficulty are the same in both languages, and so is a child's progress. An answer that has
 * words in it (a remainder, a method) is logged as its Romanian card ([given]). Reading and syllables are Romanian lessons
 * and have no English ([has]).
 *
 * The rules cover every sentence of [MathFacts], [Tables], [WordProblems] and [Figure]; LearnEnglishTest goes through all of
 * them, so a Romanian sentence added without its rule fails there.
 */
object LearnEnglish {
    fun has(p: Pack) = p != Pack.READ

    private const val N = "(\\d+)"
    private const val WHO = "([A-Z][a-z]+)"
    private val NOUNS = mapOf(
        "nuci" to "walnuts", "timbre" to "stamps", "creioane" to "pencils", "mere" to "apples", "cărți" to "books",
        "bile" to "marbles", "cartonașe" to "cards", "nasturi" to "buttons", "pești" to "fish", "lei" to "coins",
    )
    private val NOUN = NOUNS.keys.joinToString("|", "(", ")")
    /** "48 de nuci" */
    private val SOME = "$N(?: de)? $NOUN"
    private fun noun(ro: String) = NOUNS.getValue(ro)

    private class Rule(pattern: String, val to: (List<String>) -> String) { val re = Regex(pattern) }
    private fun r(pattern: String, to: (List<String>) -> String) = Rule(pattern, to)
    private fun r(pattern: String, to: String) = Rule(pattern) { g -> Regex("#(\\d)").replace(to) { g[it.groupValues[1].toInt()] } }
    private fun many(n: String, one: String, more: String) = "$n ${if (n == "1") one else more}"

    private val METHODS = mapOf(
        "Sumă și diferență" to "Sum and difference", "Sumă și cât" to "Sum and ratio",
        "Diferență și cât" to "Difference and ratio", "Mersul invers" to "Working backwards",
    )

    private val RULES: List<Rule> = METHODS.map { (ro, en) -> r("^${Regex.escape(ro)}$", en) } + listOf(
        // word problems: the text
        r("$WHO și $WHO au împreună $SOME\\.") { "${it[1]} and ${it[2]} have ${it[3]} ${noun(it[4])} together." },
        r("$WHO are cu $SOME mai mult decât $WHO\\.") { "${it[1]} has ${it[2]} more ${noun(it[3])} than ${it[4]}." },
        r("$WHO are de $N ori mai mul(?:te|ți) $NOUN decât $WHO, adică cu $SOME mai mult\\.") { "${it[1]} has ${it[2]} times as many ${noun(it[3])} as ${it[4]}, which is ${it[5]} more." },
        r("$WHO are de $N ori mai mul(?:te|ți) $NOUN decât $WHO\\.") { "${it[1]} has ${it[2]} times as many ${noun(it[3])} as ${it[4]}." },
        r("C[âa]\\p{L}+ $NOUN are fiecare\\?") { "How many ${noun(it[1])} does each of them have?" },
        r("C[âa]\\p{L}+ $NOUN are $WHO\\?") { "How many ${noun(it[1])} does ${it[2]} have?" },
        r("$WHO are $SOME, iar $WHO are $SOME\\.") { "${it[1]} has ${it[2]} ${noun(it[3])} and ${it[4]} has ${it[5]} ${noun(it[6])}." },
        r("M-am gândit la un număr\\.", "I thought of a number."),
        r("L-am înmulțit cu $N", "I multiplied it by #1"), r("L-am împărțit la $N", "I divided it by #1"),
        r("I-am adunat $N", "I added #1"), r("Am scăzut din el $N", "I subtracted #1 from it"),
        r("am înmulțit rezultatul cu $N", "I multiplied the result by #1"), r("am împărțit rezultatul la $N", "I divided the result by #1"),
        r("am adunat $N", "I added #1"), r("am scăzut $N", "I subtracted #1"),
        r(" și am obținut $N\\.", " and got #1."), r("La ce număr m-am gândit\\?", "What number did I think of?"), r("Numărul este $N\\.", "The number is #1."),
        // their steps
        r("Cât rămâne fără partea în plus\\?", "How much is left without the extra part?"), r("Cât este o parte\\?", "How much is one part?"),
        r("Câte părți egale sunt în total\\?", "How many equal parts are there in all?"), r("Câte părți are $WHO în plus\\?", "How many extra parts does #1 have?"),
        r("Ce număr aveam înainte să înmulțesc cu $N\\?", "What number did I have before I multiplied by #1?"), r("Ce număr aveam înainte să împart la $N\\?", "What number did I have before I divided by #1?"),
        r("Ce număr aveam înainte să adun $N\\?", "What number did I have before I added #1?"), r("Ce număr aveam înainte să scad $N\\?", "What number did I have before I subtracted #1?"),
        r("Facem invers: ", "Do the opposite: "), r("Ce fel de problemă este\\?", "What kind of problem is it?"),
        // why a card is wrong
        r("Partea în plus nu se adună: o scoatem din total\\.", "We don't add the extra part: we take it out of the total."),
        r("Întâi scoatem partea în plus din total\\.", "First we take the extra part out of the total."),
        r("Încă nu împărțim: întâi scoatem partea în plus\\.", "We don't divide yet: first we take out the extra part."),
        r("Au rămas două părți egale: împărțim la 2\\.", "Two equal parts are left: we divide by 2."),
        r("Nu împărțim totul: împărțim ce a rămas fără partea în plus\\.", "We don't divide everything: we divide what is left without the extra part."),
        r("O parte e cât are cel cu mai puțin\\.", "One part is what the one with less has."),
        r("Atât are cel cu mai puțin; $WHO are în plus diferența\\.", "That is what the one with less has; #1 has the difference on top."),
        r("$WHO are o parte și partea în plus\\.", "#1 has one part and the extra part."), r("Partea în plus se adaugă o singură dată\\.", "The extra part is added only once."),
        r("Nu uita partea celui cu mai puțin\\.", "Don't forget the part of the one with less."),
        r("Cel cu mai puțin are o parte, $WHO are $N părți\\.", "The one with less has one part, #1 has #2 parts."),
        r("Împărțim la toate părțile, și la partea celui cu mai puțin\\.", "We divide by all the parts, also the part of the one with less."),
        r("O parte se află împărțind totul la numărul de părți\\.", "To find one part, divide everything by the number of parts."),
        r("Aceasta e o singură parte; $WHO are $N părți\\.", "That is only one part; #1 has #2 parts."), r("Acesta e totul; $WHO are $N părți\\.", "That is everything; #1 has #2 parts."),
        r("Înmulțim o parte cu $N\\.", "We multiply one part by #1."),
        r("O parte din cele $N e la fel cu a celui cu mai puțin\\.", "One of the #1 parts is the same as the one with less has."),
        r("La diferență nu adunăm partea celui cu mai puțin\\.", "The difference does not include the part of the one with less."),
        r("În plus sunt toate părțile, fără una\\.", "The extra is all the parts but one."),
        r("Diferența are $N părți, nu $N\\.") { "The difference has ${many(it[1], "part", "parts")}, not ${it[2]}." },
        r("Diferența are mai multe părți: o împărțim\\.", "The difference has several parts: we divide it."), r("O parte se află prin împărțire\\.", "To find one part, we divide."),
        r("Aceasta e diferența; $WHO are $N părți\\.", "That is the difference; #1 has #2 parts."),
        r("Mergem înapoi: înmulțirea devine împărțire\\.", "We go back: multiplying turns into dividing."), r("Mergem înapoi: împărțirea devine înmulțire\\.", "We go back: dividing turns into multiplying."),
        r("Mergem înapoi: adunarea devine scădere\\.", "We go back: adding turns into subtracting."), r("Mergem înapoi: scăderea devine adunare\\.", "We go back: subtracting turns into adding."),
        r("Întâi desfacem ultima operație\\.", "First we undo the last operation."), r("Mai e o operație de desfăcut\\.", "There is one more operation to undo."),
        // which method
        r("„Împreună” e suma, „cu … mai mult” e diferența: sumă și diferență", "“Together” is the sum, “… more” is the difference: sum and difference"),
        r("„Împreună” e suma, „de … ori” e câtul: sumă și cât", "“Together” is the sum, “… times as many” is the ratio: sum and ratio"),
        r("„De … ori” e câtul, „cu … mai mult” e diferența: diferență și cât", "“… times as many” is the ratio, “… more” is the difference: difference and ratio"),
        r("Știm doar ce a ieșit la sfârșit: mergem înapoi", "We only know what came out at the end: we go back"),
        r("E un singur număr, cu operații făcute pe rând: mergem înapoi\\.", "It is one number, with operations done in turn: we go back."),
        r("Sunt doi copii și ce au ei, nu un număr la care ne-am gândit\\.", "It is about two children and what they have, not a number somebody thought of."),
        r("Scrie „cu … mai mult”: e o diferență, nu „de … ori”\\.", "It says “… more”: that is a difference, not “… times as many”."),
        r("Scrie „de … ori”: e un cât, nu o diferență\\.", "It says “… times as many”: that is a ratio, not a difference."),
        r("Nu știm cât au împreună; știm cu cât are unul mai mult\\.", "We don't know how many they have together; we know how many more one has."),
        r("Nu știm cât au împreună, iar „de … ori” e un cât\\.", "We don't know how many they have together, and “… times as many” is a ratio."),
        r("Știm cât au împreună: e o sumă\\.", "We know how many they have together: that is a sum."),
        // the figure
        r("^$N părți$", "#1 parts"), r("^$N = $N părți$", "#1 = #2 parts"), r("^$N = 1 parte$", "#1 = 1 part"),
        // facts
        r("Pornești de la $N și mai numeri $N: ", "Start at #1 and count on #2: "), r("Pornești de la $N și numeri înapoi $N: ", "Start at #1 and count back #2: "),
        r("$N și $N fac 10", "#1 and #2 make 10"), r("Dublul lui $N: ", "Double #1: "), r("După $N vine $N", "After #1 comes #2"), r("Înainte de $N vine $N", "Before #1 comes #2"),
        r("Dacă iei tot, rămâne 0", "Take it all away and 0 is left"), r("Gândește adunarea: ", "Think of the sum: "),
        r("Orice număr înmulțit cu 1 rămâne la fel: ", "Any number times 1 stays the same: "), r(", jumătate: ", ", half of that: "),
        r(", iar dublul lui $N e $N", ", and double #1 is #2"), r(", pentru că ", ", because "), r("^$N rest $N$", "#1 r #2") /* a card has no room for the word */, r("$N rest $N", "#1 remainder #2"),
        r("Numărăm din $N în $N: ", "Count in #1s: "), r("$N ori $N fac $N", "#1 times #2 is #3"),
        // the number line
        r("$N e chiar la început\\.", "#1 is right at the start."), r("$N înseamnă ", "#1 is "),
        r("$N (?:unități|unitate)") { many(it[1], "one", "ones") }, r("$N (?:zeci|zece)") { many(it[1], "ten", "tens") }, r("$N (?:sute|sută)") { many(it[1], "hundred", "hundreds") },
        r("$N (?:mii|mie)") { many(it[1], "thousand", "thousands") }, r("$N (?:pași|pas)\\b") { many(it[1], "step", "steps") },
        r("$N (?:salturi|salt) de $N") { "${many(it[1], "jump", "jumps")} of ${it[2]}" },
        r("(?<=\\p{L}|\\d) și (?=\\d)", " and "), r(", apoi ", ", then "), r(", deci ", ", so "),
        // the sign of a division (never a colon after a word)
        r("(^| ):(?= ?\\d)", "#1÷"),
    )

    /** [ro], a sentence of the maths lessons, in English. */
    fun say(ro: String): String = RULES.fold(ro) { s, r -> if (s.isEmpty()) s else r.re.replace(s) { m -> r.to(m.groupValues) } }

    private fun step(s: Step) = s.copy(ask = say(s.ask), answer = say(s.answer), choices = s.choices.map(::say), how = say(s.how), said = say(s.said),
        mistakes = s.mistakes.entries.associate { (k, v) -> say(k) to say(v) })

    /** [item] as a child in an English lesson sees and hears it; the exam's questions have their own way ([exam.Exam.inEnglish]). */
    fun of(item: Item): Item = if (item.exam != null || item.faces.isNotEmpty() || item.parts.isNotEmpty()) item else item.copy(
        prompt = say(item.prompt), answer = say(item.answer), choices = item.choices.map(::say), how = say(item.how), solved = say(item.solved), said = say(item.said),
        steps = item.steps.map(::step),
        problem = item.problem?.let { p -> p.copy(text = say(p.text), answer = say(p.answer), ops = p.ops.map(::say), undo = p.undo.map(::say)) },
    )

    /** The Romanian card an English card [given] stands for, for the log: an answer reads the same whatever the language. */
    fun given(given: String): String = METHODS.entries.firstOrNull { it.value == given }?.key ?: given.replace(" r ", " rest ")

    private val TITLES: Map<Skill, String> = mapOf(
        MathSkill.BOND10 to "Making 10", MathSkill.ADD10 to "Adding up to 10", MathSkill.SUB10 to "Taking away up to 10", MathSkill.LINE20 to "The road to 20",
        MathSkill.ADD20 to "Adding past 10", MathSkill.SUB20 to "Taking away past 10", MathSkill.LINE100 to "The road to 100",
        MathSkill.ADDSUB100 to "Adding and subtracting up to 100", MathSkill.MUL to "Times tables", MathSkill.DIV to "Dividing", MathSkill.LINE1000 to "The road to 1000",
        MathSkill.ADDSUB1000 to "Adding and subtracting up to 1000", MathSkill.DIVREM to "Dividing with a remainder", MathSkill.LINE10000 to "The road to 10,000",
        ProblemSkill.SUM_DIFF to "Sum and difference", ProblemSkill.SUM_RATIO to "Sum and ratio", ProblemSkill.DIFF_RATIO to "Difference and ratio",
        ProblemSkill.BACKWARDS to "Working backwards", MethodSkill to "Which method?",
    ) + TableSkill.entries.associateWith { t ->
        when (t) { TableSkill.UP4 -> "Tables up to 4"; TableSkill.UP5 -> "Tables of 2, 3, 4, 5 and 10"; TableSkill.UP10 -> "Tables up to 10"; else -> "The ${t.tables[0]} times table" }
    }

    fun title(s: Skill): String = TITLES[s] ?: s.title
}
