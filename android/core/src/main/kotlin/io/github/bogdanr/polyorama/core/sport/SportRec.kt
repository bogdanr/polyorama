package io.github.bogdanr.polyorama.core.sport

/**
 * The training log (plan sport-v1), like Învățăm's: append-only files per wall and month, one record per line, the only
 * thing kept; every estimate is rebuilt from it ([SportState]). Tab-separated: a letter, the writer's sequence number,
 * wall-clock ms, the person's id (never a name), the session (its start, ms), then:
 *
 * - `B … mode`: a session began;
 * - `J … mm,mm,mm`: its test jumps;
 * - `S … exercise kg index side goal max reps hand cut depth:up:speed,…`: a set (kilograms added; hand = counted with
 *   the remote, cut = put down one early; % of a full depth, ms of the lift and cm/s per repetition);
 * - `E … effort activeMs`: it ended; effort 1..10, 0 = not said;
 * - `V … exercise kg`: the person chose this exercise and weight;
 * - `M … to`: the session belongs to someone else after all ("-" = to nobody: deleted). The lines stay, the last M counts.
 *
 * Unknown letters and broken lines are skipped, so an older wall reads a newer log.
 */
sealed class SportRec {
    abstract val seq: Long
    abstract val tMs: Long
    abstract val who: String
    abstract val session: Long

    data class Begin(override val seq: Long, override val tMs: Long, override val who: String, override val session: Long, val mode: Mode) : SportRec()
    data class Jumps(override val seq: Long, override val tMs: Long, override val who: String, override val session: Long, val mm: List<Int>) : SportRec()
    data class Did(override val seq: Long, override val tMs: Long, override val who: String, override val session: Long, val set: DoneSet) : SportRec()
    data class End(override val seq: Long, override val tMs: Long, override val who: String, override val session: Long, val effort: Int, val activeMs: Long) : SportRec()
    data class Pick(override val seq: Long, override val tMs: Long, override val who: String, override val session: Long, val level: Level) : SportRec()
    data class Move(override val seq: Long, override val tMs: Long, override val who: String, override val session: Long, val to: String) : SportRec()

    companion object {
        fun encode(r: SportRec): String {
            val (letter, rest) = when (r) {
                is Begin -> "B" to listOf(r.mode.id)
                is Jumps -> "J" to listOf(r.mm.joinToString(","))
                is Did -> "S" to with(r.set) {
                    listOf(ex.id, Gear.num(kg), "$index", "$side", "$goal", if (max) "1" else "0", "$reps", if (byHand) "1" else "0", if (cut) "1" else "0",
                        detail.joinToString(",") { "${it.depthPct}:${it.upMs}:${it.speedCms}" })
                }
                is End -> "E" to listOf("${r.effort}", "${r.activeMs}")
                is Pick -> "V" to listOf(r.level.ex.id, Gear.num(r.level.kg))
                is Move -> "M" to listOf(r.to)
            }
            return (listOf(letter, "${r.seq}", "${r.tMs}", r.who, "${r.session}") + rest).joinToString("\t")
        }

        fun decode(line: String): SportRec? {
            val f = line.split('\t')
            if (f.size < 6) return null
            val seq = f[1].toLongOrNull() ?: return null
            val t = f[2].toLongOrNull() ?: return null
            val who = f[3].ifEmpty { return null }
            val s = f[4].toLongOrNull() ?: return null
            return when (f[0]) {
                "B" -> Begin(seq, t, who, s, Mode.of(f[5]) ?: return null)
                "J" -> Jumps(seq, t, who, s, f[5].split(',').mapNotNull { it.toIntOrNull() })
                "S" -> {
                    if (f.size < 15) return null
                    Did(seq, t, who, s, DoneSet(
                        Exercise.of(f[5]) ?: return null, f[6].toFloatOrNull() ?: return null, f[7].toIntOrNull() ?: return null, f[8].toIntOrNull() ?: return null,
                        f[9].toIntOrNull() ?: return null, f[10] == "1", f[11].toIntOrNull() ?: return null, f[12] == "1", f[13] == "1",
                        f[14].split(',').mapNotNull { d ->
                            val p = d.split(':').mapNotNull { it.toIntOrNull() }
                            if (p.size == 3) RepSum(p[0], p[1], p[2]) else null
                        }))
                }
                "E" -> if (f.size < 7) null else End(seq, t, who, s, f[5].toIntOrNull() ?: return null, f[6].toLongOrNull() ?: return null)
                "V" -> Pick(seq, t, who, s, Level(Exercise.of(f[5]) ?: return null, f.getOrNull(6)?.toFloatOrNull() ?: return null))
                "M" -> Move(seq, t, who, s, f[5].ifEmpty { return null })
                else -> null
            }
        }
    }
}

/** What kind of session today is ([Programme.mode] says when). */
enum class Mode(val id: String) {
    /** The first sessions, and the first after a long break: easy, nothing near the max. */
    START("start"),
    /** Until 2026-12-23: one set to the max of every exercise on the same day. Only read. */
    TEST("test"),
    /** Recovered: one exercise to the max, the others two or three repetitions short of it. */
    BEAT("beat"),
    /** A week or so away: the same as last time. */
    SAME("same"),
    /** Two to four weeks away: less, and back up in a few sessions. */
    BACK("back"),
    /** Not recovered: fewer and easier, nothing to the max. */
    LIGHT("light"),
    /** Children and guests: counting, jumping, no targets to the max. */
    PLAY("play");

    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } }
}

/** One repetition as the log keeps it: how deep, % of a full one for this person, how long the way up took and its speed. */
data class RepSum(val depthPct: Int, val upMs: Int, val speedCms: Int) {
    companion object { fun of(r: RepCounter.Rep, fullM: Float) = RepSum((r.depthM / fullM * 100).toInt(), r.upMs, (r.upSpeed * 100).toInt()) }
}

/**
 * A set as it was done. [kg] added; [side]: 0 = both legs or the right one in front, 1 = the left; [goal] 0 = none;
 * [byHand]: the count came from the remote; [cut]: he put it down with about one left,
 * as asked with weights in the hands ([Exercise.stopShort]), so it says nothing about where his end is.
 */
data class DoneSet(
    val ex: Exercise, val kg: Float, val index: Int, val side: Int, val goal: Int, val max: Boolean, val reps: Int, val byHand: Boolean = false,
    val cut: Boolean = false, val detail: List<RepSum> = emptyList(),
) {
    val level: Level get() = Level(ex, kg)

    /** The repetitions as they weigh in the estimates: one that stopped a little high counts for less than one. */
    val worth: Float get() = if (detail.isEmpty()) reps.toFloat()
        else detail.sumOf { (it.depthPct / (100.0 * RepCounter.FULL)).coerceAtMost(1.0) }.toFloat() + (reps - detail.size).coerceAtLeast(0)

    /** Each repetition's speed, cm/s, those not measured left out. */
    val speeds: List<Int> get() = detail.map { it.speedCms }.filter { it > 0 }
}
