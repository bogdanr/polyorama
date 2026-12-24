package io.github.bogdanr.polyorama.core.setup

/**
 * Whether this projector shows its first-start screen (language, Wi-Fi). It is for a projector nobody has set up,
 * never for one that lost its Wi-Fi: once set up ([Known.done], stored), nothing here ever says SHOW again, however
 * long the network is away.
 */
object FirstStart {
    enum class Answer {
        /** Nothing to do, now or later: store "done" if it isn't yet. */
        DONE,
        /** Show the screen. */
        SHOW,
        /** Not known yet: ask again in a moment, show nothing. */
        WAIT,
    }

    /**
     * @property done set up before (stored).
     * @property begun the screen was shown and not finished (stored): a network saved since may have a wrong password.
     * @property online on a network right now.
     * @property saved how many networks Android has saved; null = could not be read.
     * @property waitedMs since the first time this start asked.
     */
    data class Known(val done: Boolean, val begun: Boolean, val online: Boolean, val saved: Int?, val waitedMs: Long)

    /** After a setup cut short (unplugged while joining): how long its saved network may take to connect. */
    const val BEGUN_WAIT_MS = 25_000L

    fun answer(k: Known): Answer = when {
        k.done || k.online -> Answer.DONE
        k.saved == null -> Answer.WAIT
        k.saved == 0 -> Answer.SHOW
        !k.begun -> Answer.DONE // set up before this screen existed: its Wi-Fi is only away
        k.waitedMs < BEGUN_WAIT_MS -> Answer.WAIT
        else -> Answer.SHOW
    }

    /** The saved networks in `cmd wifi list-networks`: one line each, starting with the id. Null = not that command's answer. */
    fun savedCount(listNetworks: String?): Int? {
        val lines = listNetworks?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() } ?: return null
        if (lines.any { it.startsWith("No networks", ignoreCase = true) }) return 0
        if (lines.none { it.startsWith("Network Id", ignoreCase = true) }) return null
        return lines.count { l -> l.substringBefore(' ').toIntOrNull() != null }
    }

    /**
     * [now] in the order of [shown], so a row never moves under the remote while the signals change: what is already
     * on the list keeps its place (also when one scan misses it), what is new goes to the end.
     */
    fun <T> steady(shown: List<T>, now: List<T>, id: (T) -> String): List<T> {
        val fresh = now.associateBy(id)
        val kept = shown.map { fresh[id(it)] ?: it }
        val have = kept.map(id).toSet()
        return kept + now.filter { id(it) !in have }
    }
}
