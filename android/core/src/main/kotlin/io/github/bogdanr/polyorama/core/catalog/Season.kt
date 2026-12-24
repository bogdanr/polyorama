package io.github.bogdanr.polyorama.core.catalog

import java.util.Calendar
import java.util.TimeZone

/**
 * The part of the year a face is offered in: `MM-dd` to `MM-dd`, both days included, over New Year when
 * [from] is later than [to]. Out of it the face is not in the menu; starting it by id still works.
 */
data class Season(val from: String, val to: String) {
    fun has(epochMs: Long, tz: TimeZone = TimeZone.getDefault()): Boolean {
        val c = Calendar.getInstance(tz).apply { timeInMillis = epochMs }
        val d = "%02d-%02d".format(java.util.Locale.ROOT, c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
        return if (from <= to) d in from..to else d >= from || d <= to
    }

    companion object {
        /** Ghosts and Cemetery, one schedule (owner 2026-12-24). */
        val HALLOWEEN = Season("10-15", "11-05")
        /** The Snow Globe stays all winter (owner 2026-12-24). */
        val WINTER = Season("12-01", "02-29")
    }
}
