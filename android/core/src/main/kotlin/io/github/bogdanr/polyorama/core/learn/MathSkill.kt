package io.github.bogdanr.polyorama.core.learn

/** Speed goals of [MathSkill.fluentMs] (top level: an enum's entries can't read its companion). */
const val FACT_FLUENT_MS = 4000L
const val TABLE_FLUENT_MS = 3500L

/**
 * The maths skills of L0 (plan §4): what each asks, in which format, from which grade. Each is one
 * star in the child's sky. [title] is content (Romanian, like the questions), not UI chrome.
 *
 * A child's path ([path]) starts at their grade; Alege and Drumul skills form two tracks so the wall
 * can offer one of each ([Composer]). Facts come before speed (Baroody 2006; Gersten et al. 2009):
 * every Alege item carries its strategy ("Uite cum") and the deadline only feeds the ratings.
 */
enum class MathSkill(
    override val id: String,
    override val format: Format,
    /** First grade (clasa) it belongs to; 0 = clasa pregătitoare. */
    val grade: Int,
    override val title: String,
    override val deadlineMs: Long,
    /**
     * Facts only: a skill is fluent once the median of its recent right first tries is at most this
     * ([Progress.Skill.fluent]); 0 = no speed goal. The plan's goals (§2) are 3 s for +/− within 20 and
     * 2.5 s for ×/÷, plus about 1 s for the ← → OK presses that every answer here includes.
     */
    override val fluentMs: Long = 0,
) : Skill {
    BOND10("bond10", Format.PICK, 1, "Prietenii lui 10", 12_000, FACT_FLUENT_MS),
    ADD10("add10", Format.PICK, 1, "Adunări până la 10", 12_000, FACT_FLUENT_MS),
    SUB10("sub10", Format.PICK, 1, "Scăderi până la 10", 12_000, FACT_FLUENT_MS),
    LINE20("line20", Format.WALK, 1, "Drumul până la 20", 20_000),
    ADD20("add20", Format.PICK, 1, "Adunări peste 10", 15_000, FACT_FLUENT_MS),
    SUB20("sub20", Format.PICK, 1, "Scăderi peste 10", 15_000, FACT_FLUENT_MS),
    LINE100("line100", Format.WALK, 1, "Drumul până la 100", 20_000),
    ADDSUB100("addsub100", Format.PICK, 2, "Adunări și scăderi până la 100", 20_000),
    MUL("mul", Format.PICK, 2, "Tabla înmulțirii", 15_000, TABLE_FLUENT_MS),
    DIV("div", Format.PICK, 2, "Împărțiri", 15_000, TABLE_FLUENT_MS),
    LINE1000("line1000", Format.WALK, 3, "Drumul până la 1000", 20_000),
    ADDSUB1000("addsub1000", Format.PICK, 3, "Adunări și scăderi până la 1000", 25_000),
    DIVREM("divrem", Format.PICK, 3, "Împărțiri cu rest", 25_000),
    LINE10000("line10000", Format.WALK, 3, "Drumul până la 10 000", 20_000);

    override val track get() = if (format == Format.WALK) Track.LINE else Track.FACTS
    override val pack get() = Pack.MATH
    override val timed get() = true
    /** Division: known only once fast (owner 2026-12-12: "he knows it well when he does them quickly"). */
    override val fluentGates get() = this == DIV

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id }

        /**
         * The skills a child of [grade] works through, in order. The previous grade's skills stay in (the
         * Composer's test-out skips what is already sure), and so do the multiplication and division
         * facts for everyone past them: everything later stands on them.
         */
        fun path(grade: Int): List<MathSkill> {
            val g = grade.coerceIn(1, 4)
            return entries.filter { it.grade >= g - 1 || (g >= 3 && (it == MUL || it == DIV)) }
        }
    }
}
