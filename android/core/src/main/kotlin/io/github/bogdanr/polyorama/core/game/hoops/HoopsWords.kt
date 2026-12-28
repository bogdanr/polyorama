package io.github.bogdanr.polyorama.core.game.hoops

/** What the coach says, with the player's own numbers in it: as digits to read, as words to say. */
object HoopsWords {
    /** A line's ways of being said, `one|another`: he takes them by turns (owner 2026-12-25: "vocea să nu se repete prea mult"). */
    fun ways(line: String): List<String> = line.split('|').map { it.trim() }
    fun text(line: String, w: HoopsWorld, drills: Array<String>, aloud: Boolean, lang: String = "ro"): String {
        if ('{' !in line) return line
        fun n(v: Int) = if (aloud && lang == "ro") number(v) else "$v"
        if (aloud && "{cm} cm" in line) return line.replace("{cm} cm", centimetres(w.lastJump, lang))
        return line.replace("{cm}", n(w.lastJump)).replace("{drill}", drills.getOrElse(w.drill.ordinal) { "" }).replace("{was}", n(w.lastTime)).replace("{goal}", n(w.goal))
    }

    private val ONES = arrayOf("zero", "unu", "doi", "trei", "patru", "cinci", "șase", "șapte", "opt", "nouă", "zece", "unsprezece", "doisprezece", "treisprezece", "paisprezece", "cincisprezece", "șaisprezece", "șaptesprezece", "optsprezece", "nouăsprezece")
    private val TENS = arrayOf("", "", "douăzeci", "treizeci", "patruzeci", "cincizeci", "șaizeci", "șaptezeci", "optzeci", "nouăzeci")

    /** "optsprezece centimetri", "treizeci și patru de centimetri"; "34 centimetres" (an English voice reads digits right). */
    fun centimetres(v: Int, lang: String = "ro") = if (lang != "ro") "$v centimetres" else number(v) + (if (v % 100 in 1..19) " centimetri" else " de centimetri")

    /** Counting in Romanian, 0..199. */
    fun number(v: Int): String = when {
        v < 0 -> number(-v)
        v < 20 -> ONES[v]
        v < 100 -> TENS[v / 10] + if (v % 10 > 0) " și " + ONES[v % 10] else ""
        v < 200 -> "o sută" + if (v % 100 > 0) " " + number(v % 100) else ""
        else -> "$v"
    }
}
