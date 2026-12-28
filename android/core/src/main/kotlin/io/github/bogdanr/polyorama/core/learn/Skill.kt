package io.github.bogdanr.polyorama.core.learn

import io.github.bogdanr.polyorama.core.learn.exam.Exam
import io.github.bogdanr.polyorama.core.learn.exam.ExamMath
import io.github.bogdanr.polyorama.core.learn.exam.ExamSkill
import io.github.bogdanr.polyorama.core.photos.Rng

/**
 * A skill of any subject: one star in the child's sky (plan learn-v1 §1.2; learn-v2). Maths
 * ([MathSkill]), reading ([ReadSkill]) and word problems ([ProblemSkill]) are all one, so the sky, the
 * [Composer], the log and the parent page treat them alike. [title] is content (Romanian), not UI chrome.
 */
interface Skill {
    val id: String
    val format: Format
    val track: Track
    val title: String
    val deadlineMs: Long
    /** The speed goal of [Progress.Skill.fluent] (facts, reading); 0 = none. */
    val fluentMs: Long
    /** Mastery waits for [fluentMs] too (reading: a word read right but slowly is not known yet). Facts: false. */
    val fluentGates: Boolean get() = false
    /** The release pack it belongs to: a child sees it once that pack is released ([Releases]). */
    val pack: Pack
    /** Ratings from speed and accuracy (maths); false = accuracy only (reading, word problems: plan §6). */
    val timed: Boolean
    /** Mastery: this many first tries over [Progress.MASTER_DAYS] days, the last ones at [masterAcc] or better. */
    val masterN: Int get() = Progress.MASTER_N
    val masterAcc: Double get() = Progress.MASTER_ACC
    /** Test-out: all but one of the first this many right (the child already knows it). */
    val testOut: Int get() = Progress.TEST_OUT
}

/**
 * The sky's tracks (plan §1.1 rule 5): each offers its first skill not mastered, and "Continuăm" is the
 * track played least recently, so rounds go round the subjects (interleaving: Rohrer & Taylor 2007).
 * Ids are stable.
 */
enum class Track(val id: String) {
    READ("read"), BUILD("build"), FACTS("facts"), PROBLEMS("problems"), LINE("line"),
    /** Tabla înmulțirii, stage by stage ([TableSkill], 2026-12-12). */
    TABLE("table"),
    /** "Care metodă?": which method a word problem needs, and its first step ([MethodSkill], 2026-12-12). */
    METHODS("methods"),
    /** One exam's questions, for a child whose parent chose its programme ([io.github.bogdanr.polyorama.core.learn.exam.Program]). */
    EXAM("exam");

    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } }
}

/**
 * Reading for the young reader (plan v1 §4, learn-v2 LR): [Track.READ] = Citesc (read the word, pick
 * its picture), [Track.BUILD] = Silabe magnet (hear the word, pick its syllables in order) and the
 * letter groups. Words of [levels] ([RoWords]).
 */
enum class ReadSkill(
    override val id: String,
    override val track: Track,
    override val title: String,
    val levels: IntRange,
    /** Reading time (right answers, the remote; Kinect walking taken off) that counts as fluent; 0 = none. */
    override val fluentMs: Long = 0L,
) : Skill {
    WORDS("readwords", Track.READ, "Citesc cuvinte", 1..1, 6_000L),
    LONG("readlong", Track.READ, "Citesc cuvinte lungi", 2..3, 8_000L),
    /** A sentence with a word missing: read it, pick the picture that completes it (2026-12-12). */
    SENTENCES("readsent", Track.READ, "Citesc propoziții", 0..0, 15_000L),
    SYL("syl", Track.BUILD, "Silabe magnet", 1..1),
    /** ă/a, â/î, ș/s, ț/t: the word with its syllable that has one missing (2026-12-12). */
    DIACRITICS("diac", Track.BUILD, "Ă sau A? Ț sau T?", 1..3),
    SYL_LONG("syllong", Track.BUILD, "Silabe magnet: cuvinte lungi", 2..3),
    /** ce, ci, che, chi, ge, gi, ghe, ghi: the word with its group missing. */
    GROUPS("groups", Track.BUILD, "Ce sau che? Ge sau ghe?", 0..0);

    override val format get() = Format.PICK
    override val deadlineMs get() = if (this == SENTENCES) 60_000L else 30_000L
    /** Citesc: read right *and* without labouring (13 s a word on 2026-12-11 counted as mastered). */
    override val fluentGates get() = fluentMs > 0
    override val pack get() = Pack.READ
    override val timed get() = false

    companion object {
        /** Reading rounds are for clasa pregătitoare to a II-a (older ones read already). */
        val GRADES = 0..2
        fun of(id: String) = entries.firstOrNull { it.id == id }
    }
}

/**
 * Word problems (plan v1 §4 Masa, learn-v2 LW): metoda figurativă and mersul invers, solved step by
 * step on the bar model ([WordProblems]). A problem takes minutes, so mastery asks for fewer of them.
 */
enum class ProblemSkill(override val id: String, override val title: String) : Skill {
    SUM_DIFF("sumdiff", "Suma și diferența"),
    SUM_RATIO("sumratio", "Suma și câtul"),
    DIFF_RATIO("diffratio", "Diferența și câtul"),
    BACKWARDS("backwards", "Mersul invers");

    override val format get() = Format.DESK
    override val track get() = Track.PROBLEMS
    override val deadlineMs get() = 300_000L
    override val fluentMs get() = 0L
    override val pack get() = Pack.PROBLEMS
    override val timed get() = false
    override val masterN get() = 8
    /** 7 of the last 8. */
    override val masterAcc get() = 0.85
    override val testOut get() = 4

    companion object {
        /** From clasa a III-a, where metoda figurativă is taught (and the college tests ask for it). */
        val GRADES = 3..8
        fun of(id: String) = entries.firstOrNull { it.id == id }
    }
}

/**
 * "Care metodă?" (learn-v3, 2026-12-12): at the exam nobody says which method a problem needs. A problem of any
 * type ([WordProblems.method]); the child picks its method (the cue words: "împreună" is a sum, "cu … mai mult" a
 * difference, "de … ori" a quotient, "m-am gândit la un număr" going back), then its first step; the wall shows the
 * rest of the solution. Interleaved types (Rohrer & Taylor 2007; schema-based instruction: Fuchs et al. 2004).
 */
object MethodSkill : Skill {
    override val id = "methods"
    override val format = Format.DESK
    override val track = Track.METHODS
    override val title = "Care metodă?"
    override val deadlineMs = 300_000L
    override val fluentMs = 0L
    override val pack = Pack.PROBLEMS
    override val timed = false
    override val masterN get() = 12
    override val masterAcc get() = 0.85
    override val testOut get() = 8
}

/** Every skill, by id; the tracks a child has; the items of any skill. */
object Skills {
    val all: List<Skill> = MathSkill.entries + ReadSkill.entries + ProblemSkill.entries + TableSkill.entries + MethodSkill + ExamSkill.entries + ExamMath
    private val byId: Map<String, Skill> = all.associateBy { it.id }

    fun of(id: String): Skill? = byId[id]

    /** The skills of [track] for a child in [grade], in teaching order. */
    fun path(grade: Int, track: Track): List<Skill> = when (track) {
        // Multiplication is its own track now (Tabla înmulțirii); the old Alege skill stays for its answers.
        Track.FACTS -> MathSkill.path(grade).filter { it.format == Format.PICK && it != MathSkill.MUL }
        Track.LINE -> MathSkill.path(grade).filter { it.format == Format.WALK }
        Track.READ, Track.BUILD -> if (grade in ReadSkill.GRADES) ReadSkill.entries.filter { it.track == track } else emptyList()
        Track.PROBLEMS -> if (grade in ProblemSkill.GRADES) ProblemSkill.entries.toList() else emptyList()
        Track.TABLE -> TableSkill.path(grade)
        Track.METHODS -> if (grade in ProblemSkill.GRADES) listOf(MethodSkill) else emptyList()
        Track.EXAM -> if (grade in ExamSkill.GRADES) listOf(ExamMath) else emptyList()
    }

    /** The tracks a child in [grade] has, those whose pack they see. */
    fun tracks(grade: Int, sees: (Pack) -> Boolean): List<Track> =
        Track.entries.filter { t -> path(grade, t).any { sees(it.pack) } }

    /** The sky's stars: the maths path as before (its curriculum order), then reading and word problems. */
    fun stars(grade: Int, sees: (Pack) -> Boolean): List<Skill> =
        (MathSkill.path(grade).filter { it != MathSkill.MUL } + path(grade, Track.TABLE) + path(grade, Track.READ) + path(grade, Track.BUILD) +
            path(grade, Track.PROBLEMS) + path(grade, Track.METHODS) + (if (grade in ExamSkill.GRADES) ExamSkill.entries else emptyList())).filter { sees(it.pack) }

    /** Every item of [skill] (cards freshly shuffled), or a fresh batch of a skill too large to list. */
    fun candidates(skill: Skill, rng: Rng): List<Item> = when (skill) {
        is MathSkill -> MathFacts.candidates(skill, rng)
        is ReadSkill -> RoReading.candidates(skill, rng)
        is ProblemSkill -> WordProblems.candidates(skill)
        is TableSkill -> Tables.candidates(skill, rng)
        MethodSkill -> WordProblems.methods()
        else -> emptyList()
    }

    /** The item with this key (a retest, a replayed answer); null if no subject knows it. */
    fun byKey(key: String, rng: Rng): Item? = when (of(key.substringBefore(':'))) {
        is MathSkill -> MathFacts.byKey(key, rng)
        is ReadSkill -> RoReading.byKey(key, rng)
        is ProblemSkill -> WordProblems.byKey(key)
        is TableSkill -> Tables.byKey(key, rng)
        MethodSkill -> WordProblems.method(key.substringAfter(':'))
        is ExamSkill -> Exam.byKey(key)
        else -> null
    }

    /** The starting difficulty of an item key ([Progress]'s prior); 0 for an unknown one. */
    fun prior(key: String): Double = byKey(key, Rng(0))?.beta ?: 0.0
}
