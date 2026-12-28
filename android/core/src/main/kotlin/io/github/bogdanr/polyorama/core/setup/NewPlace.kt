package io.github.bogdanr.polyorama.core.setup

/**
 * A projector that was set up once and starts with no network: did it move to another home (none of its networks is
 * around: the Wi-Fi screen comes by itself), or is its Wi-Fi only slow or away (nothing on the wall)? Someone who said
 * "without Wi-Fi" is not asked again in the same place, known by the networks seen there.
 */
object NewPlace {
    enum class Answer { /** Look again later. */ WAIT, /** Show the Wi-Fi screen. */ SHOW, /** Not at this start. */ NO }

    /** A slow start: this long the network may still come by itself (also a hidden one, which no scan lists). */
    const val WAIT_MS = 25_000L
    /** Scans that must agree: one alone misses networks. */
    const val SCANS = 2

    /**
     * @param saved the networks it knows; @param seen every name seen since the start, by [scans] scans;
     * @param skipped the names around when the screen was last put away, empty = never.
     */
    fun answer(saved: Set<String>, seen: Set<String>, scans: Int, skipped: Set<String>, offlineMs: Long): Answer = when {
        saved.any { it in seen } -> Answer.NO // its own network is here: Android and the watchdog bring it back
        offlineMs < WAIT_MS || scans < SCANS || seen.isEmpty() -> Answer.WAIT // nothing around: nothing to choose from
        samePlace(skipped, seen) -> Answer.NO
        else -> Answer.SHOW
    }

    /** A third of the names from then are still there: neighbours come and go, a move changes them all. */
    fun samePlace(then: Set<String>, now: Set<String>): Boolean =
        then.isNotEmpty() && then.count { it in now } * 3 >= then.size
}
