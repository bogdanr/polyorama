package io.github.bogdanr.polyorama.core.learn

/**
 * The maths skills of L0 (plan §4): what each asks, in which format, from which grade. Each is one
 * star in the child's sky. [title] is content (Romanian, like the questions), not UI chrome.
 *
 * A child's path ([path]) starts at their grade; Alege and Drumul skills form two tracks so the wall
 * can offer one of each ([Composer]). Facts come before speed (Baroody 2006; Gersten et al. 2009):
 * every Alege item carries its strategy ("Uite cum") and the deadline only feeds the ratings.
 */
enum class MathSkill(
    val id: String,
    val format: Format,
    /** First grade (clasa) it belongs to; 0 = clasa pregătitoare. */
    val grade: Int,
    val title: String,
    val deadlineMs: Long,
) {
    BOND10("bond10", Format.PICK, 1, "Prietenii lui 10", 12_000),
    ADD10("add10", Format.PICK, 1, "Adunări până la 10", 12_000),
    SUB10("sub10", Format.PICK, 1, "Scăderi până la 10", 12_000),
    LINE20("line20", Format.WALK, 1, "Drumul până la 20", 20_000),
    ADD20("add20", Format.PICK, 1, "Adunări peste 10", 15_000),
    SUB20("sub20", Format.PICK, 1, "Scăderi peste 10", 15_000),
    LINE100("line100", Format.WALK, 1, "Drumul până la 100", 20_000),
    ADDSUB100("addsub100", Format.PICK, 2, "Adunări și scăderi până la 100", 20_000),
    MUL("mul", Format.PICK, 2, "Tabla înmulțirii", 15_000),
    DIV("div", Format.PICK, 2, "Împărțiri", 15_000),
    LINE1000("line1000", Format.WALK, 3, "Drumul până la 1000", 20_000),
    ADDSUB1000("addsub1000", Format.PICK, 3, "Adunări și scăderi până la 1000", 25_000),
    DIVREM("divrem", Format.PICK, 3, "Împărțiri cu rest", 25_000),
    LINE10000("line10000", Format.WALK, 3, "Drumul până la 10 000", 20_000);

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
