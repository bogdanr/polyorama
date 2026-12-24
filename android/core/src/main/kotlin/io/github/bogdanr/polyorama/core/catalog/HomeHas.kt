package io.github.bogdanr.polyorama.core.catalog

/**
 * The accessories a home owns (owner 2026-12-24: hide what can't be used, in every home). The projector that
 * sees one writes `has.<what>.<unit id>` = the day it was last there, into the home's document, so every wall
 * has the same menu: owned but not plugged in = its items stay, dimmed; never seen here = not in the menu.
 */
object HomeHas {
    const val PREFIX = "has."
    /** An accessory not seen for this long is no longer the home's. */
    const val KEEP_DAYS = 60L
    /** The day is written again only when it is this old: a write a week, not one a minute. */
    const val RENEW_DAYS = 7L

    enum class What(val id: String) { KINECT("kinect"), HEADBAND("headband") }

    fun key(w: What, unitId: String) = "$PREFIX${w.id}.$unitId"

    fun day(nowMs: Long): Long = Math.floorDiv(nowMs, 86_400_000L)

    /** What to write for an accessory that is here now, or null when [stored] is recent enough. */
    fun renew(stored: String?, nowMs: Long): String? {
        val d = stored?.toLongOrNull()
        val today = day(nowMs)
        return if (d != null && d <= today && today - d < RENEW_DAYS) null else today.toString()
    }

    /** What the home owns: the entries ([key] to value) of its present members only. */
    fun owned(entries: Map<String, String?>, members: Set<String>, nowMs: Long): Set<What> = What.values().filter { w ->
        members.any { m -> entries[key(w, m)]?.toLongOrNull()?.let { day(nowMs) - it <= KEEP_DAYS } == true }
    }.toSet()
}
