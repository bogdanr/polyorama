package io.github.bogdanr.polyorama.core.learn

import io.github.bogdanr.polyorama.core.photos.Rng

/**
 * Tabla înmulțirii (learn-v3, owner 2026-12-12: "both children can learn the multiplication table: the younger one
 * only with 2, then with 3; the older one up to 4 at first, then up to 10, then maybe more; he knows it well when he
 * multiplies quickly"). A track of its own ([Track.TABLE]), one stage per star:
 *
 * - a child (clasa pregătitoare to a II-a): one table at a time, ×2, ×3 … ×10, with skip counting as its
 *   "Uite cum" ("3, 6, 9, 12: 4 × 3 = 12");
 * - a child (clasa a III-a and up): "up to 4" (×2, ×3, ×4), then "up to 10", with the derived facts
 *   (×9 = ×10 − n, ×8 = double the ×4) as "Uite cum" ([MathFacts.derived]).
 *
 * Each fact is tracked for the child ([Progress.Fact]), 7 × 8 and 8 × 7 as one. A stage is mastered when every one
 * of its facts is automatic: right and fast ([TABLE_FLUENT_MS]) on two different days. A round ([round]) is
 * incremental rehearsal (Burns 2005; Codding et al. 2011): at most [NEW_MAX] new facts, each shown with its way
 * first (not counted) and asked again later the other way round, among the facts being learnt and one automatic
 * fact for review. No timer on screen: the speed is only used to decide what is known.
 */
enum class TableSkill(
    override val id: String,
    override val title: String,
    /** The tables (first factors) it covers. */
    val tables: List<Int>,
    /** The other factor's range. */
    val by: IntRange,
    /** For a young child (skip counting) or an older one (derived facts). */
    val young: Boolean,
) : Skill {
    T2("tab2", "Tabla cu 2", listOf(2), 1..10, true),
    T3("tab3", "Tabla cu 3", listOf(3), 1..10, true),
    T4("tab4", "Tabla cu 4", listOf(4), 1..10, true),
    T5("tab5", "Tabla cu 5", listOf(5), 1..10, true),
    T10("tab10", "Tabla cu 10", listOf(10), 1..10, true),
    T6("tab6", "Tabla cu 6", listOf(6), 1..10, true),
    T7("tab7", "Tabla cu 7", listOf(7), 1..10, true),
    T8("tab8", "Tabla cu 8", listOf(8), 1..10, true),
    T9("tab9", "Tabla cu 9", listOf(9), 1..10, true),
    UP4("tabto4", "Tabla până la 4", listOf(2, 3, 4), 2..10, false),
    UP10("tabto10", "Tabla până la 10", (2..10).toList(), 2..10, false);

    override val format get() = Format.PICK
    override val track get() = Track.TABLE
    override val deadlineMs get() = 15_000L
    override val fluentMs get() = TABLE_FLUENT_MS
    override val fluentGates get() = true
    override val pack get() = Pack.MATH
    override val timed get() = true

    /** Its facts as families (a ≤ b), in teaching order: by table, then by the other factor. */
    val facts: List<Pair<Int, Int>> by lazy {
        tables.flatMap { t -> by.map { o -> t to o } }.map { (x, y) -> minOf(x, y) to maxOf(x, y) }.distinct()
    }

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id }

        /** The stages of a child in [grade]: one table at a time up to clasa a II-a, then the two big stages. */
        fun path(grade: Int): List<TableSkill> = if (grade <= 2) entries.filter { it.young } else listOf(UP4, UP10)
    }
}

object Tables {
    /** New facts a round brings in, at most, and the facts being learnt above which none come in. */
    const val NEW_MAX = 2
    const val LEARNING_MAX = 6

    /** "7x8" (either order) → 7 to 8. */
    fun family(key: String): Pair<Int, Int>? {
        val f = key.substringAfter(':').split('x')
        val a = f.getOrNull(0)?.toIntOrNull() ?: return null
        val b = f.getOrNull(1)?.toIntOrNull() ?: return null
        return minOf(a, b) to maxOf(a, b)
    }

    /** The key [Progress.Kid.facts] uses for a family. */
    fun factKey(f: Pair<Int, Int>) = "${f.first}x${f.second}"

    /** Is this answer about a multiplication fact (the old Alege skill or a table stage)? */
    fun isFact(skill: String) = skill == MathSkill.MUL.id || TableSkill.of(skill) != null

    /** The fact [a] × [b] of [skill], with its way for that child's stage. */
    fun item(skill: TableSkill, a: Int, b: Int, rng: Rng, intro: Boolean = false): Item =
        MathFacts.mulItem(skill.id, a, b, if (skill.young) counting(skill.tables[0], a, b) else MathFacts.derived(a, b), rng, intro)

    /** Skip counting by the stage's table [t]: "Numărăm din 3 în 3: 3, 6, 9, 12. 4 × 3 = 12". */
    internal fun counting(t: Int, a: Int, b: Int): String {
        val times = if (a == t) b else a
        val p = a * b
        if (times == 1) return "Orice număr înmulțit cu 1 rămâne la fel: $p"
        return "Numărăm din $t în $t: ${(1..times).joinToString(", ") { "${it * t}" }}. $a × $b = $p"
    }

    fun candidates(skill: TableSkill, rng: Rng): List<Item> = skill.facts.flatMap { (a, b) ->
        if (a == b) listOf(item(skill, a, b, rng)) else listOf(item(skill, a, b, rng), item(skill, b, a, rng))
    }

    fun byKey(key: String, rng: Rng): Item? {
        val skill = TableSkill.of(key.substringBefore(':')) ?: return null
        val f = key.substringAfter(':').split('x')
        val a = f.getOrNull(0)?.toIntOrNull() ?: return null
        val b = f.getOrNull(1)?.toIntOrNull() ?: return null
        return if ((minOf(a, b) to maxOf(a, b)) in skill.facts) item(skill, a, b, rng) else null
    }

    /** Where a family stands for this child. */
    enum class State { NEW, LEARNING, AUTOMATIC }

    fun state(kid: Progress.Kid?, f: Pair<Int, Int>): State {
        val st = kid?.facts?.get(factKey(f)) ?: return State.NEW
        return if (st.automatic) State.AUTOMATIC else State.LEARNING
    }

    /** Every fact of [skill] automatic: the stage is known. */
    fun mastered(kid: Progress.Kid?, skill: TableSkill) = skill.facts.all { state(kid, it) == State.AUTOMATIC }

    /**
     * A round of [size]: up to [NEW_MAX] new facts (shown first, then asked the other way round near the end), the
     * facts missed last time, those being learnt (least recently asked first), and one automatic fact for review.
     * The young child's stage asks its table's number first ("3 × 4" in tabla cu 3).
     */
    fun round(skill: TableSkill, kid: Progress.Kid?, rng: Rng, nowMs: Long, size: Int = Composer.PICK_SIZE): List<Item> {
        val st = kid?.skill(skill.id)
        val byState = skill.facts.groupBy { state(kid, it) }
        fun lastSeen(f: Pair<Int, Int>) = kid?.facts?.get(factKey(f))?.seenMs ?: 0L
        val owed = st?.owed?.mapNotNull(::family)?.filter { it in skill.facts }?.distinct().orEmpty()
        val learning = (owed + (byState[State.LEARNING].orEmpty() - owed.toSet()).sortedBy(::lastSeen)).distinct()
        val auto = byState[State.AUTOMATIC].orEmpty().sortedBy(::lastSeen)
        val nNew = when {
            learning.size >= LEARNING_MAX -> 0
            learning.size >= LEARNING_MAX / 2 -> 1
            else -> NEW_MAX
        }
        val fresh = byState[State.NEW].orEmpty().take(nNew)
        // Orientation: the young child's table first; otherwise either way, chosen once per fact.
        fun orient(f: Pair<Int, Int>): Pair<Int, Int> {
            val (x, y) = f
            return if (skill.young) (if (x in skill.tables) x to y else y to x) else if (rng.nextInt(2) == 0) x to y else y to x
        }
        fun ask(f: Pair<Int, Int>) = orient(f).let { (a, b) -> item(skill, a, b, rng) }
        val fill = ArrayDeque(learning.map(::ask) + auto.take(1).map(::ask))
        val out = ArrayList<Item>()
        val shown = fresh.map(::orient)
        // A new fact is asked again near the end, the other way round (the young child: its table's way).
        val flips = shown.map { (a, b) -> if (skill.young) item(skill, a, b, rng) else item(skill, b, a, rng) }
        shown.getOrNull(0)?.let { (a, b) -> out += item(skill, a, b, rng, intro = true) }
        fill.removeFirstOrNull()?.let { out += it }
        shown.getOrNull(1)?.let { (a, b) -> out += item(skill, a, b, rng, intro = true) }
        while (out.size < size - flips.size && fill.isNotEmpty()) out += fill.removeFirst()
        // Few facts left to learn: more review, then the new ones once more.
        val extra = ArrayDeque(auto.drop(1).map(::ask))
        while (out.size < size - flips.size && extra.isNotEmpty()) out += extra.removeFirst()
        out += flips
        if (out.isEmpty()) out += skill.facts.shuffledBy(rng).take(size).map(::ask)
        return out.take(size)
    }

    private fun <T> List<T>.shuffledBy(rng: Rng): List<T> {
        val a = toMutableList()
        for (i in a.size - 1 downTo 1) { val j = rng.nextInt(i + 1); val t = a[i]; a[i] = a[j]; a[j] = t }
        return a
    }
}
