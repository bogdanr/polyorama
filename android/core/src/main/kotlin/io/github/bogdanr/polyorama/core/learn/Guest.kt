package io.github.bogdanr.polyorama.core.learn

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * A guest of Tastez (plan typing-v1, owner 2026-12-11: "la adulți or să fie în special musafiri"): an adult who
 * made their own profile on the wall by typing their name. The value of the cluster key `learn.guest.<id>`, so
 * every wall knows them; a first name and a colour only. Never among the children (Învățăm's maths and reading
 * never see a guest), never on a parent's list of children. Forgotten after [KEEP_DAYS] without a visit.
 */
data class Guest(
    val id: String,
    val name: String,
    /** Design.accent index, 0..5. */
    val accent: Int,
    val createdMs: Long,
    val lastMs: Long = createdMs,
) {
    fun encode(): String = listOf(
        "name" to name, "accent" to "$accent", "created" to "${createdMs / 1000}", "last" to "${lastMs / 1000}",
    ).joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }

    companion object {
        const val KEY = "learn.guest."
        const val KEEP_DAYS = 365L
        /** Guests shown on the wall's "who" (the most recent first). */
        const val SHOWN = 6

        fun key(id: String) = KEY + id

        fun decode(id: String, text: String?): Guest? = try {
            val m = text.orEmpty().split('&').filter { it.contains('=') }
                .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            val name = Child.cleanName(m["name"])
            val created = m["created"]?.toLongOrNull()
            if (!Child.validId(id) || name == null || created == null) null
            else Guest(id, name, (m["accent"]?.toIntOrNull() ?: 0).coerceIn(0, 5), created * 1000, (m["last"]?.toLongOrNull() ?: created) * 1000)
        } catch (e: IllegalArgumentException) {
            null
        }

        /** Not seen for [KEEP_DAYS] at [nowMs]: the wall forgets them. */
        fun stale(g: Guest, nowMs: Long) = nowMs - g.lastMs > KEEP_DAYS * 86_400_000L
    }
}
