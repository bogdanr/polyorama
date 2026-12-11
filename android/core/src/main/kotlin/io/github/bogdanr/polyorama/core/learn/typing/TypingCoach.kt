package io.github.bogdanr.polyorama.core.learn.typing

/**
 * What Tastez offers next (plan typing-v1): the home shows the open games with the suggested one first, focused.
 * - A guest's first visit: the placement minute.
 * - A child's first time: the hands on the home row. A key just opened: its hands first.
 * - Few keys open: Licurici. Then the game played least recently (Meteori, Povestea, Cursa; Licurici again while
 *   a key is still weak), so the games go round. Scriu liber is never suggested, always there.
 */
object TypingCoach {
    fun suggest(st: TypingState, guest: Boolean): List<Game> {
        if (guest && !st.placed) return listOf(Game.PLACE)
        val open = Ladder.games(st.known.coerceAtLeast(Ladder.START))
        // A child's very first time: the hands on the home row; later, each key just opened.
        if (st.handsOwed || (!guest && st.runs == 0)) return listOf(Game.HANDS) + open
        val first = if (st.known < Ladder.METEOR_AT) Game.FLY
        else open.filter { it != Game.FREE }.minByOrNull { st.played[it] ?: 0L } ?: Game.FLY
        return listOf(first) + open.filter { it != first }
    }
}
