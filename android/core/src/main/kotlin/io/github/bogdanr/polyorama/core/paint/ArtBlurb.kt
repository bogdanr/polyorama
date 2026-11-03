package io.github.bogdanr.polyorama.core.paint

/**
 * A saved light painting's museum label (owner 2026-11-03: the other walls show past works "framed
 * in a nice frame with the year as date when it was painted and some pretentious bullshit
 * description"): a title and a two-sentence description, in English and Romanian, made up from
 * what was actually painted ([Meta]). The same painting always gets the same label (the seed is
 * its file name), so the label doesn't change between walls or shows.
 */
object ArtBlurb {
    /**
     * What a painting is made of: [colors] palette indices ([Palette.COLORS]) by how much of the
     * picture they hold, most first; [brushes] the [Brush.id]s used; [strokes], [minutes] from the
     * first stroke to the save, [painters] (people), [hour] of day (0-23, -1 = unknown).
     */
    data class Meta(
        val name: String,
        val year: Int,
        val colors: List<Int> = emptyList(),
        val brushes: Set<String> = emptySet(),
        val strokes: Int = 0,
        val minutes: Double = 0.0,
        val painters: Int = 0,
        val hour: Int = -1,
    )

    data class Label(val title: Map<String, String>, val description: Map<String, String>)

    /** Colour names in [Palette.COLORS]' order. */
    private val EN_COLORS = listOf("cyan", "amber", "magenta", "lime", "violet", "blue", "white", "rainbow")
    private val RO_COLORS = listOf("cyan", "chihlimbar", "magenta", "verde acid", "violet", "albastru", "alb", "curcubeu")

    fun label(m: Meta): Label {
        val r = Rng(m.name)
        val c = m.colors.filter { it in EN_COLORS.indices }
        fun en(i: Int) = EN_COLORS[c[i]]
        fun ro(i: Int) = RO_COLORS[c[i]]
        val n = m.strokes
        // "1 gesture" / "1 gest"; 20 and over take "de" in Romanian ("25 de gesturi").
        val gEn = if (n == 1) "1 gesture" else "$n gestures"
        val gRo = if (n == 1) "1 gest" else if (n % 100 >= 20 || n >= 100 && n % 100 == 0) "$n de gesturi" else "$n gesturi"
        val no = 1 + (r.next() % 99)

        // The title.
        val titles = mutableListOf<Pair<String, String>>()
        titles += if (n > 0) "Untitled ($gEn)" to "Fără titlu ($gRo)" else "Untitled" to "Fără titlu"
        val noun = r.pick(listOf("Composition" to "Compoziție", "Nocturne" to "Nocturnă", "Fugue" to "Fugă",
            "Elegy" to "Elegie", "Manifesto" to "Manifest", "Meditation" to "Meditație"))
        titles += "${noun.first} No. $no" to "${noun.second} nr. $no"
        if (c.size >= 2) titles += "Study in ${en(0)} and ${en(1)}" to "Studiu în ${ro(0)} și ${ro(1)}"
        if (c.isNotEmpty()) {
            titles += "${en(0).cap()} Against the Void" to "${ro(0).cap()} împotriva neantului"
            titles += "The Hand That Remembered ${en(0).cap()}" to "Mâna care își amintea de ${ro(0)}"
        }
        if (m.painters >= 2) titles += "Conversation for ${m.painters} Hands" to "Conversație pentru ${m.painters} mâini"
        val title = r.pick(titles)

        // First sentence: how it was made.
        val how = mutableListOf<Pair<String, String>>()
        val min = when {
            m.minutes <= 0.0 -> null
            m.minutes < 1.5 -> "barely a minute" to "abia un minut"
            else -> "${Math.round(m.minutes)} minutes" to "${Math.round(m.minutes)} de minute".let { if (Math.round(m.minutes) < 20) it.replace(" de ", " ") else it }
        }
        how += when {
            // An older painting saved before its making was recorded.
            n == 0 -> "Of its making nothing was recorded, which is precisely the point." to
                "Despre facerea ei nu s-a păstrat nimic, și tocmai asta e ideea."
            min != null -> "In $gEn and ${min.first}, the artist interrogates the very notion of the wall." to
                "În $gRo și ${min.second}, artistul interoghează însăși noțiunea de perete."
            else -> "In $gEn, the artist interrogates the very notion of the wall." to "În $gRo, artistul interoghează însăși noțiunea de perete."
        }
        if ("splash" in m.brushes) how += "Paint hurled at the void becomes a meditation on consent between pigment and plaster." to
            "Vopseaua aruncată în gol devine o meditație despre consimțământul dintre pigment și tencuială."
        if ("mirror" in m.brushes) how += "Its kaleidoscopic symmetry mocks our longing for a single point of view." to
            "Simetria sa caleidoscopică ironizează dorința noastră de a avea un singur punct de vedere."
        if ("music" in m.brushes) how += "Every bead is a note: unusually, the canvas is also the score." to
            "Fiecare mărgea e o notă: neobișnuit, pânza este și partitura."
        if ("eraser" in m.brushes) how += "What was erased speaks louder than what remains." to
            "Ce a fost șters vorbește mai tare decât ce a rămas."
        if (m.painters >= 2) how += "${m.painters} anonymous hands negotiate, and fail to agree on, the meaning of light." to
            "${m.painters} mâini anonime negociază, fără să cadă de acord, sensul luminii."
        // The brushes' own sentences are more to the point: they win when there are any.
        val first = if (how.size > 1 && r.next() % 3 != 0) r.pick(how.drop(1)) else how[0]

        // Second sentence: what it says.
        val what = mutableListOf<Pair<String, String>>()
        what += "The black is not background; it is the protagonist." to "Negrul nu e fundal; e protagonistul."
        what += "Critics remain divided; the artist was unavailable for comment, having gone to bed." to
            "Criticii rămân împărțiți; artistul nu a putut fi contactat, fiind deja la culcare."
        if (c.size == 1) what += "A radical monochrome in ${en(0)}, uncompromising and slightly smug." to
            "Un monocrom radical în ${ro(0)}, intransigent și ușor înfumurat."
        if (c.size >= 2) what += "The dialogue between ${en(0)} and ${en(1)} recalls late Rothko, had Rothko owned a depth camera." to
            "Dialogul dintre ${ro(0)} și ${ro(1)} amintește de Rothko târziu, dacă Rothko ar fi avut o cameră de adâncime."
        if (7 in c) what += "The rainbow, a cliché embraced with total sincerity, dares us to look away." to
            "Curcubeul, un clișeu asumat cu toată sinceritatea, ne provoacă să ne uităm în altă parte."
        when (m.hour) {
            in 5..11 -> what += "Made in the morning, it carries the optimism of coffee not yet finished." to
                "Făcută dimineața, poartă optimismul unei cafele încă neterminate."
            in 18..21 -> what += "Made after dinner, it carries the melancholy of a living room at dusk." to
                "Făcută după cină, poartă melancolia unei sufragerii la apus."
            in 22..23, in 0..4 -> what += "Made late at night, when the neighbours had stopped judging." to
                "Făcută noaptea târziu, când vecinii încetaseră să judece."
            else -> Unit
        }
        val second = r.pick(what)

        return Label(
            title = mapOf("en" to title.first, "ro" to title.second),
            description = mapOf("en" to "${first.first} ${second.first}", "ro" to "${first.second} ${second.second}"),
        )
    }

    private fun String.cap() = replaceFirstChar { it.uppercase() }

    /** A small deterministic generator seeded by a string (the label must not change between walls). */
    private class Rng(seed: String) {
        private var s = seed.fold(1469598103934665603L) { h, ch -> (h xor ch.code.toLong()) * 1099511628211L }
        fun next(): Int { s = s * 6364136223846793005L + 1442695040888963407L; return ((s ushr 33) and 0x7fffffff).toInt() }
        fun <T> pick(l: List<T>): T = l[next() % l.size]
    }
}
