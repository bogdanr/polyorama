package io.github.bogdanr.polyorama.core.tutorial

/**
 * Tips, PaintStudio-style (SMC-PAD plan PD8): remembers what people have already found out (a [Tip.unless] seen once is
 * enough, per unit, kept) and, when someone has been in a place a while without finding a feature, picks the one line
 * to show, at most once every [EVERY_MS] per tip. Not thread-safe: [TutorialState] owns it.
 */
class Coach(val tips: List<Tip> = Lessons.TIPS) {
    /** Tips whose feature was found: never shown again. */
    val found = HashSet<String>()
    /** When each tip last showed (the caller's clock, kept across restarts: wall-clock ms). */
    val shownAt = HashMap<String, Long>()

    /** Something happened: the tips it teaches are found. */
    fun event(e: TutorialEvent) {
        for (t in tips) if (t.unless?.matches(e) == true) found += t.id
    }

    /**
     * The tip due now for someone in [place] with [input] for [inPlaceMs], or null. A lesson's tip ([Tip.lesson]) waits
     * for its [Tip.after] lesson to be [done] and is never due once its own lesson is.
     */
    fun due(place: String, input: Input, inPlaceMs: Long, now: Long, done: Set<String>): Tip? = tips.firstOrNull { t ->
        t.place == place && (t.inputs == null || input in t.inputs) && t.id !in found && inPlaceMs >= t.afterMs &&
            now - (shownAt[t.id] ?: Long.MIN_VALUE / 2) >= EVERY_MS &&
            (t.lesson.isEmpty() || (t.lesson !in done && (t.after.isEmpty() || t.after in done)))
    }

    fun shown(t: Tip, now: Long) { shownAt[t.id] = now }

    companion object {
        /** A tip shows at most this often. */
        const val EVERY_MS = 10 * 60_000L
        /** How long a tip's line stays. */
        const val SHOW_MS = 6_000L
    }
}
