package io.github.bogdanr.polyorama.core.learn.typing

/**
 * The tunes Tastez plays as you type (plan typing-v1, owner 2026-12-11): every right key plays the next note, so
 * the typing is the tempo. Two classical (Beethoven, Grieg) on AMY's piano, and two classics arranged as electro
 * (Bach as synth-pop, Vivaldi as techno: the owner's choice, because electronic hits are under copyright and the
 * app is published). All four are public domain; only their opening themes, looped.
 *
 * Notes are MIDI numbers; each phrase may start a bass note under it (the electro ones).
 */
class Tune(
    val id: String,
    /** Shown on the wall (Romanian content, as the stories). */
    val title: String,
    val composer: String,
    val electro: Boolean,
    /** AMY patches: lead and bass (-1 = no bass). */
    val lead: Int,
    val bass: Int,
    private val phrases: List<Pair<Int?, List<Int>>>,
) {
    private val notes: IntArray = phrases.flatMap { it.second }.toIntArray()
    /** Bass note at each note's index, 0 = none. */
    private val basses: IntArray = IntArray(notes.size).also { b ->
        var i = 0
        for ((bass, ns) in phrases) { if (bass != null) b[i] = bass; i += ns.size }
    }

    val length: Int get() = notes.size

    /** The [i]-th note played (the tune loops). */
    fun note(i: Int): Int = notes[Math.floorMod(i, notes.size)]

    /** The bass note under the [i]-th note, or 0. */
    fun bassAt(i: Int): Int = basses[Math.floorMod(i, notes.size)]

    companion object {
        /** "E4 F#4 Bb3" → MIDI numbers (C4 = 60). */
        fun parse(s: String): List<Int> = s.trim().split(Regex("\\s+")).map(::midi)

        fun midi(n: String): Int {
            val name = "C D EF G A B".indexOf(n[0].uppercaseChar())
            require(name >= 0 && n[0] != ' ') { "note $n" }
            var i = 1
            var acc = 0
            while (i < n.length && (n[i] == '#' || n[i] == 'b')) { acc += if (n[i] == '#') 1 else -1; i++ }
            val octave = n.substring(i).toInt()
            return 12 * (octave + 1) + name + acc
        }

        private fun p(bass: String?, notes: String) = (bass?.let(::midi)) to parse(notes)

        const val PIANO = 256
        private const val LEAD = 34          // Juno A53 Lead III (louder than Lead I at full velocity, measured)
        private const val PLUCK = 70         // Juno B17 Perc. Pluck (6 dB over Bright Pluck, measured)
        private const val SYNTH_BASS = 36    // Juno A55 Synth Bass II

        val ODE = Tune("ode", "Oda bucuriei", "Beethoven", false, PIANO, -1, listOf(
            p(null, "F#4 F#4 G4 A4 A4 G4 F#4 E4 D4 D4 E4 F#4 F#4 E4 E4"),
            p(null, "F#4 F#4 G4 A4 A4 G4 F#4 E4 D4 D4 E4 F#4 E4 D4 D4"),
            p(null, "E4 E4 F#4 D4 E4 F#4 G4 F#4 D4 E4 F#4 G4 F#4 E4 D4 E4 A3"),
            p(null, "F#4 F#4 G4 A4 A4 G4 F#4 E4 D4 D4 E4 F#4 E4 D4 D4"),
        ))

        val GRIEG = Tune("grieg", "În grota regelui munților", "Grieg", false, PIANO, -1, listOf(
            p(null, "B3 C#4 D4 E4 F#4 D4 F#4"),
            p(null, "F4 C#4 F4"),
            p(null, "E4 C4 E4"),
            p(null, "B3 C#4 D4 E4 F#4 D4 F#4 B4"),
            p(null, "A4 F#4 D4 F#4 A4"),
        ))

        val TOCCATA = Tune("toccata", "Toccata în re minor", "Bach", true, LEAD, SYNTH_BASS, listOf(
            p("D2", "A5 G5 A5 G5 F5 E5 D5 C#5 D5"),
            p("D2", "A4 G4 A4 E4 F4 C#4 D4"),
            p("D2", "A3 G3 A3 G3 F3 E3 D3 C#3 D3"),
            p("C#2", "C#4 E4 G4 Bb4 C#5 E5 G5 Bb5"),
            p("D2", "D4 F4 A4 D5 F5 A5 D6"),
        ))

        val SPRING = Tune("spring", "Primăvara", "Vivaldi", true, PLUCK, SYNTH_BASS, listOf(
            p("E2", "E4 G#4 G#4 G#4 F#4 E4 B4"),
            p("E2", "B4 A4 G#4 G#4 G#4 F#4 E4 B4"),
            p("B1", "B4 A4 G#4 A4 B4 A4 G#4 F#4 D#4 B3"),
        ))

        val ALL: List<Tune> = listOf(ODE, GRIEG, TOCCATA, SPRING)

        fun of(id: String?): Tune? = ALL.firstOrNull { it.id == id }
    }
}
