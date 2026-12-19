package io.github.bogdanr.polyorama.core.learn

import io.github.bogdanr.polyorama.core.photos.Rng

/**
 * Tabla înmulțirii (learn-v3, owner 2026-12-12): one lesson for every child, the same path whatever the age; what
 * differs is how fast a child moves along it, decided by what the child shows, not by the grade.
 *
 * The path ([TableSkill], in order): ×2, ×3, ×4, mixed up to 4, ×5, ×10, mixed 2-3-4-5-10, ×9, ×6, ×8, ×7, mixed up
 * to 10. A table's stage brings its facts in and is passed when each of them was last answered right and quick; a
 * mixed stage consolidates and is passed only when every one of its facts is automatic (right and quick on two
 * different days). The owner: "he knows it well when he multiplies quickly".
 *
 * - Per fact, for the child ([Progress.Fact]): 7 × 8 and 8 × 7 are one fact.
 * - Rounds ([round]): incremental rehearsal (Burns 2005; Codding et al. 2011) while the child is learning: at most
 *   [NEW_MAX] new facts, each shown with its way first (not counted) and asked again later the other way round. A
 *   child whose recent table answers are all right and quick is asked the new facts straight away ([probing]), many at
 *   a time, so a child who knows the table passes a stage in a round or two; a slip brings the teaching back. With no
 *   answers yet, the grade is the only guess: from clasa a III-a the wall asks first.
 * - The way follows the fact, only when it is met ([Item.intro]): counting by the number for ×2, ×3, ×4, ×5 and ×10;
 *   derived facts for the others and in the mixed stages (×9 = ×10 − n, ×8 = double the ×4: [MathFacts.derived]).
 *   After a miss the wall says the fact itself, said like a line of a poem ([recite]: "7 ori 8 fac 56"), never the
 *   count again (owner 2026-12-18; Baroody 2006: counting is a step to understand, retrieval is the goal, and each
 *   counted answer practises the count, not the fact).
 * - Constant time delay ([promptMs]; Wolery et al. 1992, McCallum et al. 2004 "taped problems"): a fact the child
 *   missed is answered by the wall after [PROMPT_SOON_MS]; any other after the child's quick goal and
 *   [PROMPT_AFTER_MS] more. An answer after the wall's is [Attempt.PROMPTED]: a fact is known only when the child is
 *   faster than the voice. Counting loses: it is slower than the voice.
 * - Counting shows in the times ([counting]): a child who retrieves answers ×7 about as fast as ×2; one who counts
 *   takes longer the further the count. When a table's right answers grow by [COUNT_SLOPE_MS] or more per step, the
 *   table is counted: its stage is not passed, and the voice comes as soon as a retrieved fact would ([retrievalMs]).
 * - Quick ([goalFor]) follows age: a younger child presses the remote more slowly.
 */
enum class TableSkill(
    override val id: String,
    override val title: String,
    /** The tables (first factors) it covers. */
    val tables: List<Int>,
    /** A mixed stage (consolidation) rather than one table. */
    val mixed: Boolean,
) : Skill {
    T2("tab2", "Tabla cu 2", listOf(2), false),
    T3("tab3", "Tabla cu 3", listOf(3), false),
    T4("tab4", "Tabla cu 4", listOf(4), false),
    UP4("tabto4", "Tabla până la 4", listOf(2, 3, 4), true),
    T5("tab5", "Tabla cu 5", listOf(5), false),
    T10("tab10", "Tabla cu 10", listOf(10), false),
    UP5("tabto5", "Tabla cu 2, 3, 4, 5 și 10", listOf(2, 3, 4, 5, 10), true),
    T9("tab9", "Tabla cu 9", listOf(9), false),
    T6("tab6", "Tabla cu 6", listOf(6), false),
    T8("tab8", "Tabla cu 8", listOf(8), false),
    T7("tab7", "Tabla cu 7", listOf(7), false),
    UP10("tabto10", "Tabla până la 10", (2..10).toList(), true);

    override val format get() = Format.PICK
    override val track get() = Track.TABLE
    override val deadlineMs get() = 15_000L
    override val fluentMs get() = TABLE_FLUENT_MS
    override val fluentGates get() = true
    override val pack get() = Pack.TABLE
    override val timed get() = true

    /** The other factor: 1..10 for one table (×1 belongs to it), 2..10 in a mixed stage. */
    val by: IntRange get() = if (mixed) 2..10 else 1..10

    /** Its facts as families (a ≤ b), in teaching order: by table, then by the other factor. */
    val facts: List<Pair<Int, Int>> by lazy {
        tables.flatMap { t -> by.map { o -> t to o } }.map { (x, y) -> minOf(x, y) to maxOf(x, y) }.distinct()
    }

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id }

        /** The same path for every child (owner 2026-12-12: one lesson, shown according to the child). */
        fun path(@Suppress("UNUSED_PARAMETER") grade: Int): List<TableSkill> = entries.toList()
    }
}

object Tables {
    /** New facts a round brings in while teaching, and the facts being learnt above which none come in. */
    const val NEW_MAX = 2
    const val LEARNING_MAX = 6
    /** Recent table answers looked at to decide between teaching and asking straight away. */
    const val PROBE_N = 6
    /** The tables counted by their number in "Uite cum" (short counts); the others use derived facts. */
    private val COUNTED = setOf(2, 3, 4, 5, 10)
    /** Constant time delay: a fact missed or not yet answered right since; then any other after the goal plus this. */
    const val PROMPT_SOON_MS = 2000L
    const val PROMPT_AFTER_MS = 500L
    /** A table counted: its right answers take this much longer per step of the other factor (and grow steadily). */
    const val COUNT_SLOPE_MS = 250.0
    const val COUNT_MIN_R = 0.6
    const val COUNT_MIN_FACTS = 5
    /** While counted: the voice comes this long after the child's own retrieval time, never before [PROMPT_SOON_MS]. */
    const val RETRIEVE_MARGIN_MS = 1000L

    /**
     * Quick, for a child of [grade]: the remote's presses take a young child longer (owner: speed by age). Clasa
     * pregătitoare 4.7 s, a I-a 4.3 s, a II-a 3.9 s, from a III-a [TABLE_FLUENT_MS].
     */
    fun goalFor(grade: Int): Long = TABLE_FLUENT_MS + 400L * (3 - grade).coerceIn(0, 3)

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

    /** The fact [a] × [b] of [skill], with the way that suits the fact. */
    fun item(skill: TableSkill, a: Int, b: Int, rng: Rng, intro: Boolean = false): Item {
        val t = if (!skill.mixed) skill.tables[0] else 0
        val how = when {
            !intro -> recite(a, b)
            t in COUNTED -> counting(t, a, b)
            else -> MathFacts.derived(a, b)
        }
        return MathFacts.mulItem(skill.id, a, b, how, rng, intro)
    }

    /** The fact as it is said, like a line of a poem: "7 ori 8 fac 56". */
    fun recite(a: Int, b: Int) = "$a ori $b fac ${a * b}"

    /** A fact asked again, not met: the wall says the fact itself after a miss, no "Uite cum". */
    fun recited(item: Item) = TableSkill.of(item.skill) != null && !item.intro

    /**
     * When the wall says the answer of table item [key] for this child, ms after it is asked; null = never (not a
     * table fact). A fact last missed (or answered after the voice) gets it soon; while a table of it is counted,
     * as soon as a retrieved fact would come ([retrievalMs]). [kinect]: answered with the Kinect ([withMove]).
     */
    fun promptMs(kid: Progress.Kid?, key: String, goalMs: Long, kinect: Boolean = false): Long? =
        baseMs(kid, key, goalMs)?.let { withMove(it, kinect) }

    /**
     * The voice's delay [ms] when the child answers with the Kinect: plus the walk to the card and the jump
     * ([Progress.KINECT_MOVE_MS], the same time [Progress] takes off a Kinect answer). Without it a child on the Kinect
     * never beats the voice (a child 2026-12-19: ×2 right 59 of 60 in 3.4 s plus the walk, the voice at 4 s).
     */
    fun withMove(ms: Long, kinect: Boolean) = if (kinect) ms + Progress.KINECT_MOVE_MS else ms

    private fun baseMs(kid: Progress.Kid?, key: String, goalMs: Long): Long? {
        if (TableSkill.of(key.substringBefore(':')) == null) return null
        val f = family(key) ?: return null
        val st = kid?.facts?.get(factKey(f))
        if (st != null && st.streak == 0) return PROMPT_SOON_MS
        val counted = listOf(f.first, f.second).distinct().mapNotNull { t -> if (counting(kid, t)) retrievalMs(kid, t) else null }
        val late = goalMs + PROMPT_AFTER_MS
        return counted.minOrNull()?.let { minOf(late, maxOf(PROMPT_SOON_MS, it + RETRIEVE_MARGIN_MS)) } ?: late
    }

    /** Table [t]'s facts with a last right time: the other factor (2..10) → ms. */
    private fun times(kid: Progress.Kid?, t: Int): List<Pair<Int, Long>> = (2..10).mapNotNull { o ->
        val ms = kid?.facts?.get(factKey(minOf(t, o) to maxOf(t, o)))?.lastMs ?: -1L
        if (ms >= 0) o to ms else null
    }

    /**
     * Is table [t] counted rather than known? Its last right times against the other factor: a slope of at least
     * [COUNT_SLOPE_MS] per step with a correlation of at least [COUNT_MIN_R], over [COUNT_MIN_FACTS] facts or more.
     */
    fun counting(kid: Progress.Kid?, t: Int): Boolean {
        val pts = times(kid, t)
        if (pts.size < COUNT_MIN_FACTS) return false
        val n = pts.size.toDouble()
        val mx = pts.sumOf { it.first } / n
        val my = pts.sumOf { it.second.toDouble() } / n
        var sxy = 0.0; var sxx = 0.0; var syy = 0.0
        for ((x, y) in pts) { sxy += (x - mx) * (y - my); sxx += (x - mx) * (x - mx); syy += (y - my) * (y - my) }
        if (sxx <= 0 || syy <= 0) return false
        val slope = sxy / sxx
        val r = sxy / kotlin.math.sqrt(sxx * syy)
        return slope >= COUNT_SLOPE_MS && r >= COUNT_MIN_R
    }

    /** How long a fact of table [t] takes this child when it is retrieved: its third quickest right time. */
    fun retrievalMs(kid: Progress.Kid?, t: Int): Long? = times(kid, t).map { it.second }.sorted().let { it.getOrNull(2) ?: it.lastOrNull() }

    /** Skip counting by the stage's table [t]: "Numărăm din 3 în 3: 3, 6, 9, 12. 3 × 4 = 12". */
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

    /** Where a fact stands for this child: [QUICK] = last answered right and quick (not yet on two days). */
    enum class State { NEW, LEARNING, QUICK, AUTOMATIC }

    fun state(kid: Progress.Kid?, f: Pair<Int, Int>, goalMs: Long): State {
        val st = kid?.facts?.get(factKey(f)) ?: return State.NEW
        return when {
            st.automatic(goalMs) -> State.AUTOMATIC
            st.quick(goalMs) -> State.QUICK
            else -> State.LEARNING
        }
    }

    /**
     * A table's stage: every fact last answered right and quick. A mixed stage: every fact automatic. Neither while
     * one of its tables is still counted ([counting]).
     */
    fun passed(kid: Progress.Kid?, skill: TableSkill, goalMs: Long): Boolean = skill.facts.all {
        val s = state(kid, it, goalMs)
        s == State.AUTOMATIC || (!skill.mixed && s == State.QUICK)
    } && skill.tables.none { counting(kid, it) }

    /**
     * Ask the new facts straight away: the child's last [PROBE_N] counted table answers were all right and quick, or
     * (no table answers yet) the child is in clasa a III-a or above.
     */
    fun probing(kid: Progress.Kid?, grade: Int, goalMs: Long): Boolean {
        val recent = kid?.tableRecent.orEmpty()
        if (recent.isEmpty()) return grade >= 3
        return recent.size >= minOf(PROBE_N, 3) && recent.takeLast(PROBE_N).all { it in 0..goalMs }
    }

    /**
     * A round of [size]. Teaching: up to [NEW_MAX] new facts (shown first, then asked the other way round near the
     * end), the facts missed last time, those being learnt (least recently asked first) and one known fact for review.
     * Probing: the facts missed and being learnt, then new facts asked straight away, one each.
     */
    fun round(skill: TableSkill, kid: Progress.Kid?, grade: Int, rng: Rng, size: Int = Composer.PICK_SIZE): List<Item> {
        val goal = goalFor(grade)
        val st = kid?.skill(skill.id)
        val by = skill.facts.groupBy { state(kid, it, goal) }
        fun lastSeen(f: Pair<Int, Int>) = kid?.facts?.get(factKey(f))?.seenMs ?: 0L
        val owed = st?.owed?.mapNotNull(::family)?.filter { it in skill.facts }?.distinct().orEmpty()
        val learning = (owed + (by[State.LEARNING].orEmpty() - owed.toSet()).sortedBy(::lastSeen)).distinct()
        // A mixed stage is for the facts known once (not yet on two days): they come next. In a one-table stage they
        // are done, and come back only as review.
        val quick = by[State.QUICK].orEmpty().sortedBy(::lastSeen)
        val auto = by[State.AUTOMATIC].orEmpty().sortedBy(::lastSeen)
        val fresh = by[State.NEW].orEmpty()
        val pending = if (skill.mixed) learning + quick else learning
        val review = if (skill.mixed) auto else (quick + auto).sortedBy(::lastSeen)
        // A one-table stage asks its own table first ("3 × 4" in tabla cu 3); otherwise either way, once per fact.
        fun orient(f: Pair<Int, Int>): Pair<Int, Int> {
            val (x, y) = f
            return if (!skill.mixed) (if (x in skill.tables) x to y else y to x) else if (rng.nextInt(2) == 0) x to y else y to x
        }
        fun ask(f: Pair<Int, Int>) = orient(f).let { (a, b) -> item(skill, a, b, rng) }

        if (probing(kid, grade, goal)) {
            val pool = pending + fresh + review.take(1)
            val out = pool.take(size).map(::ask)
            return if (out.isNotEmpty()) out else skill.facts.shuffledBy(rng).take(size).map(::ask)
        }

        val nNew = when {
            learning.size >= LEARNING_MAX -> 0
            learning.size >= LEARNING_MAX / 2 -> 1
            else -> NEW_MAX
        }
        val shown = fresh.take(nNew).map(::orient)
        val fill = ArrayDeque(pending.map(::ask) + review.take(1).map(::ask))
        val out = ArrayList<Item>()
        // A new fact is asked again near the end, the other way round (a one-table stage: its table's way).
        val again = shown.map { (a, b) -> if (!skill.mixed) item(skill, a, b, rng) else item(skill, b, a, rng) }
        shown.getOrNull(0)?.let { (a, b) -> out += item(skill, a, b, rng, intro = true) }
        fill.removeFirstOrNull()?.let { out += it }
        shown.getOrNull(1)?.let { (a, b) -> out += item(skill, a, b, rng, intro = true) }
        while (out.size < size - again.size && fill.isNotEmpty()) out += fill.removeFirst()
        // Few facts left to learn: more review.
        val extra = ArrayDeque(review.drop(1).map(::ask))
        while (out.size < size - again.size && extra.isNotEmpty()) out += extra.removeFirst()
        out += again
        if (out.isEmpty()) out += skill.facts.shuffledBy(rng).take(size).map(::ask)
        return out.take(size)
    }

    private fun <T> List<T>.shuffledBy(rng: Rng): List<T> {
        val a = toMutableList()
        for (i in a.size - 1 downTo 1) { val j = rng.nextInt(i + 1); val t = a[i]; a[i] = a[j]; a[j] = t }
        return a
    }
}
