package io.github.bogdanr.polyorama.core.snowglobe

import io.github.bogdanr.polyorama.core.scene.Rnd
import kotlin.math.floor

/**
 * The Snow Globe's music box (plan snow-globe v1, SG6): public-domain carols (Romanian ones first), played one after another with a pause
 * between, as a pure function of the show time so every wall plays the same note at the same moment.
 *
 * A carol is its melody (MIDI note, beats) and one chord root per bar for the low tine. Everything is written in C
 * and played two octaves up, where a music box sings.
 */
object Carols {
    class Note(val atBeats: Double, val midi: Int, val beats: Double)
    class Song(val id: String, val bpm: Double, val beatsPerBar: Int, val pickup: Double, val notes: List<Note>, val roots: List<Int>) {
        val beats: Double = notes.last().let { it.atBeats + it.beats }
        val seconds: Double get() = beats * 60.0 / bpm
    }

    private fun song(id: String, bpm: Double, bar: Int, pickup: Double, mel: String, roots: String): Song {
        var t = 0.0
        val notes = ArrayList<Note>()
        for (tok in mel.trim().split(Regex("\\s+"))) {
            val (n, d) = tok.split(':')
            val beats = d.toDouble()
            if (n != "r") notes += Note(t, NAMES.getValue(n), beats)
            t += beats
        }
        val r = roots.trim().split(Regex("\\s+")).map { NAMES.getValue(it) }
        return Song(id, bpm, bar, pickup, notes, r)
    }

    private val NAMES: Map<String, Int> = run {
        val m = HashMap<String, Int>()
        val base = mapOf("C" to 0, "D" to 2, "E" to 4, "F" to 5, "G" to 7, "A" to 9, "B" to 11)
        for (o in 1..6) for ((k, v) in base) {
            m["$k$o"] = 12 * (o + 1) + v
            m["$k#$o"] = 12 * (o + 1) + v + 1
            m["${k}b$o"] = 12 * (o + 1) + v - 1
        }
        m
    }

    /** Silent Night (Stille Nacht, Gruber 1818), 3/4. */
    val SILENT_NIGHT = song("silent_night", 66.0, 3, 0.0, """
        G4:1.5 A4:0.5 G4:1 E4:3  G4:1.5 A4:0.5 G4:1 E4:3
        D5:2 D5:1 B4:3  C5:2 C5:1 G4:3
        A4:2 A4:1 C5:1.5 B4:0.5 A4:1  G4:1.5 A4:0.5 G4:1 E4:3
        A4:2 A4:1 C5:1.5 B4:0.5 A4:1  G4:1.5 A4:0.5 G4:1 E4:3
        D5:2 D5:1 F5:1.5 D5:0.5 B4:1  C5:3 E5:3
        C5:1 G4:1 E4:1 G4:1.5 F4:0.5 D4:1  C4:6""",
        "C3 C3 C3 C3 G2 G2 C3 C3 F2 F2 C3 C3 F2 F2 C3 C3 G2 G2 C3 C3 C3 G2 C3 C3")

    /** Jingle Bells (Pierpont 1857), the chorus twice, 4/4. */
    val JINGLE_BELLS = song("jingle_bells", 112.0, 4, 0.0, """
        E4:1 E4:1 E4:2  E4:1 E4:1 E4:2  E4:1 G4:1 C4:1.5 D4:0.5  E4:4
        F4:1 F4:1 F4:1.5 F4:0.5  F4:1 E4:1 E4:1 E4:0.5 E4:0.5  E4:1 D4:1 D4:1 E4:1  D4:2 G4:2
        E4:1 E4:1 E4:2  E4:1 E4:1 E4:2  E4:1 G4:1 C4:1.5 D4:0.5  E4:4
        F4:1 F4:1 F4:1.5 F4:0.5  F4:1 E4:1 E4:1 E4:0.5 E4:0.5  G4:1 G4:1 F4:1 D4:1  C4:4""",
        "C3 C3 C3 C3 F2 C3 D3 G2 C3 C3 C3 C3 F2 C3 G2 C3")

    /** Deck the Halls (Welsh traditional), 4/4. */
    val DECK_THE_HALLS = song("deck_the_halls", 104.0, 4, 0.0, """
        G4:1.5 F4:0.5 E4:1 D4:1  C4:1 D4:1 E4:1 C4:1  D4:0.5 E4:0.5 F4:0.5 D4:0.5 E4:1.5 D4:0.5  C4:1 B3:1 C4:2
        G4:1.5 F4:0.5 E4:1 D4:1  C4:1 D4:1 E4:1 C4:1  D4:0.5 E4:0.5 F4:0.5 D4:0.5 E4:1.5 D4:0.5  C4:1 B3:1 C4:2
        D4:1.5 E4:0.5 F4:1 D4:1  E4:1.5 F4:0.5 G4:1 D4:1  E4:0.5 F#4:0.5 G4:1 A4:0.5 B4:0.5 C5:1  B4:1 A4:1 G4:2
        G4:1.5 F4:0.5 E4:1 D4:1  C4:1 D4:1 E4:1 C4:1  A4:0.5 A4:0.5 A4:0.5 A4:0.5 G4:1.5 F4:0.5  E4:1 D4:1 C4:2""",
        "C3 C3 G2 C3 C3 C3 G2 C3 G2 C3 D3 G2 C3 C3 F2 C3")

    /** We Wish You a Merry Christmas (English traditional), 3/4 with a pickup. */
    val WE_WISH_YOU = song("we_wish_you", 116.0, 3, 1.0, """
        G3:1  C4:1 C4:0.5 D4:0.5 C4:0.5 B3:0.5  A3:1 A3:1 A3:1  D4:1 D4:0.5 E4:0.5 D4:0.5 C4:0.5  B3:1 G3:1 G3:1
        E4:1 E4:0.5 F4:0.5 E4:0.5 D4:0.5  C4:1 A3:1 G3:0.5 G3:0.5  A3:1 D4:1 B3:1  C4:3""",
        "C3 C3 F2 D3 G2 C3 F2 G2 C3")

    /** Auld Lang Syne (Scottish traditional), for New Year, 4/4 with a pickup. */
    val AULD_LANG_SYNE = song("auld_lang_syne", 76.0, 4, 1.0, """
        G3:1  C4:1.5 C4:0.5 C4:1 E4:1  D4:1.5 C4:0.5 D4:1 E4:1  C4:1.5 C4:0.5 E4:1 G4:1  A4:3 A4:1
        G4:1.5 E4:0.5 E4:1 C4:1  D4:1.5 C4:0.5 D4:1 E4:1  C4:1.5 A3:0.5 A3:1 G3:1  C4:4""",
        "C3 C3 G2 C3 F2 C3 G2 F2 C3")


    // --- Romanian carols (owner 2026-12-09: "let's put the Romanian carols in too"). Each transcribed from a published
    // score (the sources: plans/2026-12-07-polyorama-snow-globe-v1.md), set in C; traditional, or its composer long dead.

    /** O, ce veste minunată (traditional, as set by D. G. Kiriac, d. 1928), 4/4 with a pickup. */
    val O_CE_VESTE = song("o_ce_veste", 96.0, 4, 1.0, """
        G3:0.5 G3:0.5 C4:1 C4:1 D4:1 F4:1 E4:2 D4:1 G3:0.5 G3:0.5 C4:1 C4:1 D4:1 F4:1 E4:2 D4:2 G4:1.5 E4:0.5 F4:0.5 E4:0.5 D4:1 E4:1.5 F4:0.5 E4:0.5 D4:0.5 C4:1 B3:0.5 C4:0.5 D4:0.5 E4:0.5 D4:1.5 C4:0.5 E4:3 r:1 G4:1.5 E4:0.5 F4:0.5 E4:0.5 D4:1 E4:1.5 F4:0.5 E4:0.5 D4:0.5 C4:1 B3:0.5 C4:0.5 D4:0.5 E4:0.5 D4:1.5 C4:0.5 C4:4""",
        "G2 C3 C3 C3 G2 C3 C3 G2 C3 C3 C3 G2 C3")

    /** Trei păstori (traditional, Banat), 2/4 with a pickup. */
    val TREI_PASTORI = song("trei_pastori", 92.0, 2, 1.0, """
        E4:0.5 F4:0.5 G4:1.5 E4:0.5 G4:0.5 A4:0.5 G4:0.5 F4:0.25 E4:0.25 D4:0.5 E4:0.5 F4:1.5 E4:0.5 F4:0.5 G4:0.5 F4:0.5 E4:0.5 C4:0.5 C4:0.5 D4:1.5 E4:0.5 D4:1 C4:0.5 E4:0.5 G4:1.5 A4:0.5 G4:0.5 F4:0.25 E4:0.25 D4:0.5 E4:0.5 F4:1.5 E4:0.5 F4:0.5 G4:0.5 F4:0.5 E4:2.5""",
        "C3 C3 C3 G2 G2 C3 G2 G2 C3 C3 G2 G2 C3")

    /** Steaua sus răsare (traditional star song), 2/4. */
    val STEAUA_SUS_RASARE = song("steaua_sus_rasare", 92.0, 2, 0.0, """
        C4:1.5 B3:0.5 C4:1 D4:1 E4:1 D4:1 G3:2 C4:1.5 B3:0.5 C4:1 D4:1 E4:0.5 F4:0.5 G4:0.5 A4:0.5 G4:2 F4:1.5 E4:0.5 D4:1 F4:1 E4:1 G4:0.5 E4:0.5 C4:1 E4:1 D4:1 D4:1 A3:1 B3:1 C4:1 E4:0.5 D4:0.5 C4:2""",
        "C3 C3 C3 G2 C3 C3 C3 G2 F2 G2 C3 C3 G2 G2 C3 C3")

    /** Astăzi s-a născut Hristos (Timotei Popovici, d. 1950), 2/4, twice through. */
    val ASTAZI_S_A_NASCUT = song("astazi_s_a_nascut", 100.0, 2, 0.0, """
        G3:0.5 C4:0.5 C4:0.5 C4:0.5 E4:0.5 E4:0.5 D4:1 G3:0.5 C4:0.5 C4:0.5 C4:0.5 E4:0.5 E4:0.5 D4:1 F4:0.5 F4:0.5 E4:1 A4:0.5 A4:0.5 G4:1 F4:0.5 E4:0.5 D4:0.5 D4:0.5 C4:2 G3:0.5 C4:0.5 C4:0.5 C4:0.5 E4:0.5 E4:0.5 D4:1 G3:0.5 C4:0.5 C4:0.5 C4:0.5 E4:0.5 E4:0.5 D4:1 F4:0.5 F4:0.5 E4:1 A4:0.5 A4:0.5 G4:1 F4:0.5 E4:0.5 D4:0.5 D4:0.5 C4:2""",
        "C3 C3 C3 C3 C3 F2 G2 C3 C3 C3 C3 C3 C3 F2 G2 C3")

    /** Sus la poarta Raiului (traditional, Muntenia), 2/4. */
    val SUS_LA_POARTA_RAIULUI = song("sus_la_poarta_raiului", 80.0, 2, 0.0, """
        G3:0.5 C4:0.5 B3:0.5 C4:0.5 D4:0.5 E4:0.5 D4:1 E4:0.5 D4:0.5 E4:0.5 F4:0.5 D4:2 G3:0.5 C4:0.5 B3:0.5 C4:0.5 D4:0.5 E4:0.5 D4:1 E4:0.5 D4:0.5 E4:0.5 F4:0.5 D4:2 G4:0.5 A4:0.25 G4:0.25 F4:0.5 E4:0.5 D4:0.5 E4:0.5 F4:1 F4:0.5 G4:0.25 F4:0.25 E4:0.5 D4:0.5 C4:0.5 D4:0.5 E4:1 D4:0.5 G4:0.25 F4:0.25 E4:1 D4:1 C4:1""",
        "C3 G2 C3 G2 C3 G2 C3 G2 C3 G2 G2 C3 G2 C3")

    /** Am plecat să colindăm / Domn, Domn să-nălțăm (traditional), 2/4. */
    val DOMN_DOMN = song("domn_domn_sa_naltam", 120.0, 2, 0.0, """
        G4:0.5 G4:0.5 G4:0.5 A4:0.5 G4:0.5 F4:0.5 E4:0.5 F4:0.5 G4:1 G4:0.5 A4:0.5 G4:0.5 F4:0.5 E4:1 D4:0.5 D4:0.5 D4:0.5 D4:0.5 C4:0.5 E4:0.5 G4:0.5 F4:0.5 E4:1 D4:1 C4:0.5 E4:0.5 G4:0.5 r:0.5 D4:0.5 D4:0.5 D4:0.5 D4:0.5 C4:0.5 E4:0.5 G4:0.5 F4:0.5 E4:1 D4:1 C4:0.5 C4:0.5 C4:0.5 r:0.5 G3:1 C4:1 G3:0.5 G3:0.5 C4:1 G3:1 C4:1 G3:0.5 G3:0.5 C4:1""",
        "C3 C3 C3 C3 G2 C3 C3 C3 G2 C3 C3 C3 C3 C3 C3 C3")

    /** Bună dimineața la Moș Ajun (melody Alexandru Podoleanu, d. 1907), 2/4, its first ten bars. */
    val BUNA_DIMINEATA = song("buna_dimineata", 108.0, 2, 0.0, """
        G3:0.5 G3:0.5 G3:0.5 G3:0.5 E4:1.5 D4:0.25 C4:0.25 B3:1 A3:1 G3:1 r:0.5 C4:0.5 B3:0.5 D4:0.5 A3:0.5 B3:0.5 C4:1 r:0.5 C4:0.5 B3:0.5 D4:0.5 A3:0.5 B3:0.5 C4:0.5 r:0.25 C4:0.25 D4:0.5 r:0.25 D4:0.25 E4:4""",
        "C3 C3 G2 C3 G2 C3 G2 G2 C3 C3")

    /** Sorcova (traditional New Year chant, as noted by G. Breazul), 2/4, twice. */
    val SORCOVA = song("sorcova", 112.0, 2, 0.0, """
        G4:0.5 G4:0.5 E4:0.5 E4:0.5 G4:0.5 G4:0.5 E4:0.5 E4:0.5 G4:0.5 G4:0.5 E4:0.5 E4:0.5 G4:0.5 G4:0.5 E4:0.5 E4:0.5 G4:0.5 G4:0.5 E4:0.5 E4:0.5 G4:0.5 G4:0.5 E4:1 G4:0.5 G4:0.5 E4:0.5 E4:0.5 G4:1 E4:1 G4:0.5 G4:0.5 E4:0.5 E4:0.5 G4:0.5 G4:0.5 E4:0.5 E4:0.5 G4:0.5 G4:0.5 E4:0.5 E4:0.5 G4:0.5 G4:0.5 E4:0.5 E4:0.5 G4:0.5 G4:0.5 E4:0.5 E4:0.5 G4:0.5 G4:0.5 E4:1 G4:0.5 G4:0.5 E4:0.5 E4:0.5 G4:1 E4:1""",
        "C3 C3 C3 C3 C3 C3 C3 C3 C3 C3 C3 C3 C3 C3 C3 C3")

    /** Mostly the Romanian ones, one from elsewhere now and then. */
    fun playlist(o: SnowGlobe.Occasion): List<Song> = when (o) {
        SnowGlobe.Occasion.CHRISTMAS -> listOf(O_CE_VESTE, TREI_PASTORI, SILENT_NIGHT, STEAUA_SUS_RASARE, BUNA_DIMINEATA, ASTAZI_S_A_NASCUT,
            DECK_THE_HALLS, SUS_LA_POARTA_RAIULUI, DOMN_DOMN, JINGLE_BELLS, WE_WISH_YOU)
        SnowGlobe.Occasion.NEW_YEAR -> listOf(SORCOVA, AULD_LANG_SYNE, DOMN_DOMN, O_CE_VESTE, WE_WISH_YOU, STEAUA_SUS_RASARE, JINGLE_BELLS)
        SnowGlobe.Occasion.WINTER -> emptyList()
    }

    /** Seconds of quiet between two carols. */
    const val GAP_S = 28.0

    /**
     * The carol playing at scene time [tS] and how far into it (seconds), or null in a pause. Songs follow each other
     * round the playlist, starting from one the seed picks; a cycle is the playlist's length plus the pauses.
     */
    fun at(seed: Long, o: SnowGlobe.Occasion, tS: Double): Pair<Song, Double>? {
        val list = playlist(o)
        if (list.isEmpty()) return null
        val cycle = list.sumOf { it.seconds + GAP_S }
        val first = (Rnd.hash(seed, 6100, o.ordinal.toLong()) ushr 1) % list.size
        var t = tS - floor(tS / cycle) * cycle - GAP_S / 2
        for (i in list.indices) {
            val s = list[((first + i) % list.size).toInt()]
            if (t < 0) return null
            if (t < s.seconds) return s to t
            t -= s.seconds + GAP_S
        }
        return null
    }
}
