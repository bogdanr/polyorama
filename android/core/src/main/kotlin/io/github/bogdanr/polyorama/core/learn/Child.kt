package io.github.bogdanr.polyorama.core.learn

import io.github.bogdanr.polyorama.core.learn.exam.Program
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * A child's profile: the value of the cluster key `learn.child.<id>` ([KEY]), so every wall knows
 * them (plan §5, §6). Only what the wall needs: a first name, the school grade, a colour, the daily
 * minutes, and up to [MAX_STATURE] confirmed heights for recognising them. No surname, no birthday,
 * no photos; the doc never leaves the cluster.
 *
 * [preview] marks the owner's adult preview profile, the only one that sees formats and content not
 * yet released (plan §1.5).
 */
data class Child(
    val id: String,
    val name: String,
    /** Clasa: 0 = pregătitoare, 1..8. */
    val grade: Int,
    /** Design.accent index, 0..5. */
    val accent: Int,
    /** Minutes a day that fill the day ring ("Gata pe azi"). */
    val dailyMin: Int = DAILY_MIN,
    /** Minutes a day after which the wall stops offering new rounds: lessons count lessons alone, Tastez counts both. */
    val capMin: Int = CAP_MIN,
    val preview: Boolean = false,
    /** Confirmed heights, oldest first. */
    val stature: List<Sample> = emptyList(),
    /** What they learn for, chosen by the parent. */
    val program: Program = Program.GENERAL,
    /** The random code this child's answers are shared under ([Share]); "" = the parent has not agreed. */
    val share: String = "",
) {
    /** A confirmed height: [cm] at wall-clock [tMs]. */
    data class Sample(val tMs: Long, val cm: Int)

    fun encode(): String = listOf(
        "name" to name, "grade" to "$grade", "accent" to "$accent", "daily" to "$dailyMin", "cap" to "$capMin",
        "preview" to if (preview) "1" else "0",
        "h" to stature.takeLast(MAX_STATURE).joinToString(",") { "${it.tMs / 1000}:${it.cm}" },
        "program" to program.id, "share" to share,
    ).filter { (k, v) -> v.isNotEmpty() || k !in LATER }.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }

    /** With a new confirmed height; keeps the last [MAX_STATURE], at most one per day. */
    fun withStature(tMs: Long, cm: Int): Child {
        val day = tMs / DAY_MS
        val kept = stature.filter { it.tMs / DAY_MS != day }
        return copy(stature = (kept + Sample(tMs, cm)).sortedBy { it.tMs }.takeLast(MAX_STATURE))
    }

    companion object {
        const val KEY = "learn.child."
        const val MAX_STATURE = 12
        const val DAILY_MIN = 15
        const val CAP_MIN = 40
        const val NAME_MAX = 24
        /** Left out while empty: most children have neither. */
        private val LATER = setOf("program", "share")
        private const val DAY_MS = 86_400_000L
        private val ID = Regex("[a-z0-9]{4,16}")

        fun key(id: String) = KEY + id

        fun validId(id: String?) = id != null && ID.matches(id)

        /** A first name as shown on the wall: trimmed, one line, at most [NAME_MAX] characters; null if empty. */
        fun cleanName(s: String?): String? =
            s?.replace(Regex("\\s+"), " ")?.trim()?.take(NAME_MAX)?.takeIf { it.isNotEmpty() }

        fun decode(id: String, text: String?): Child? = try {
            val m = text.orEmpty().split('&').filter { it.contains('=') }
                .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            val name = cleanName(m["name"])
            val grade = m["grade"]?.toIntOrNull()
            if (!validId(id) || name == null || grade == null || grade !in 0..8) null
            else Child(
                id, name, grade,
                accent = (m["accent"]?.toIntOrNull() ?: 0).coerceIn(0, 5),
                dailyMin = (m["daily"]?.toIntOrNull() ?: DAILY_MIN).coerceIn(5, 120),
                capMin = (m["cap"]?.toIntOrNull() ?: CAP_MIN).coerceIn(5, 180),
                preview = m["preview"] == "1",
                stature = m["h"].orEmpty().split(',').mapNotNull { s ->
                    val t = s.substringBefore(':').toLongOrNull()
                    val cm = s.substringAfter(':', "").toIntOrNull()
                    if (t == null || cm == null || cm !in 60..230) null else Sample(t * 1000, cm)
                }.sortedBy { it.tMs }.takeLast(MAX_STATURE),
                program = Program.of(m["program"]),
                share = m["share"]?.takeIf(Share::isCode).orEmpty(),
            )
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}
