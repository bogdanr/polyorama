package io.github.bogdanr.polyorama.core.game.hoops

import kotlin.math.abs

/**
 * What each player can do, training by training (owner 2026-12-25: "să le arate statistici"). Known by height alone, never by
 * name: 0 = the taller child, 1 = the smaller, 2..5 = the grown-ups, each with their own height. Kept on the wall as a text file, one line a training:
 * `s <player> <day> <seconds> <bounces> <one number a [Stat]>`, `h <player> <height m>`,
 * `a <player> <place>`. -1 = not done or not seen, never "worse".
 */
class HoopsDiary {
    /** What is measured; [pro] is worth 99 on the card, [none] 30. For REACT less is better. */
    enum class Stat(val id: String, val none: Float, val pro: Float) {
        RIGHT("right", 0f, 55f), LEFT("left", 0f, 55f), HEIGHT("height", 0f, 52f), CHANGE("changes", 0f, 36f), LEGS("legs", 0f, 32f),
        REACT("react_ms", 2600f, 700f), JUMP("jump_cm", 4f, 55f), RHYTHM("rhythm", 30f, 98f), MATCH("match", 0f, 24f), DRIVE("drive", 0f, 18f), PIVOT("pivot", 0f, 26f), SHIELD("shield", 0f, 46f), STOP("stop", 0f, 16f);
        fun rate(v: Int) = if (v < 0) -1 else (30 + 69 * ((v - none) / (pro - none)).coerceIn(0f, 1f)).toInt()
        fun better(a: Int, b: Int) = if (this == REACT) a < b else a > b
    }
    class Entry(val who: Int, val day: Int, val seconds: Int, val bounces: Int, val v: IntArray)

    val entries = ArrayList<Entry>()
    /** Everybody's height, m; 0 = not met yet. */
    val height = FloatArray(PLAYERS)
    /** The place each has come to, 0..4: it only grows. */
    private val came = IntArray(PLAYERS)

    /**
     * How big a place they play in (owner 2026-12-25: "progres care se vede"): the yard, the block's court, the gym, the city hall,
     * the arena. By their levels and by how often they came, so that who trains gets on even when a number does not.
     */
    fun place(who: Int): Int {
        val n = entries.count { it.who == who }
        val points = Stat.entries.sumOf { if (last(who, it) == null) 0 else level(who, it) - 1 } + n / 2
        came[who] = maxOf(came[who], if (n == 0) 0 else PLACES.count { points >= it })
        return came[who]
    }

    fun of(who: Int, s: Stat) = entries.filter { it.who == who && it.v[s.ordinal] >= 0 }
    fun best(who: Int, s: Stat): Int? = of(who, s).map { it.v[s.ordinal] }.reduceOrNull { a, b -> if (s.better(b, a)) b else a }
    fun first(who: Int, s: Stat) = of(who, s).firstOrNull()?.v?.get(s.ordinal)
    fun last(who: Int, s: Stat) = of(who, s).lastOrNull()?.v?.get(s.ordinal)

    /** What they do lately: the middle of the last three. */
    fun lately(who: Int, s: Stat): Float? = of(who, s).takeLast(3).map { it.v[s.ordinal].toFloat() }.takeIf { it.isNotEmpty() }?.average()?.toFloat()

    /** 1..5, by what they do lately: how hard the coach makes it. [with] = this training's number too. */
    fun level(who: Int, s: Stat, with: Int = -1): Int {
        val l = of(who, s).map { it.v[s.ordinal] } + (if (with >= 0) listOf(with) else emptyList())
        if (l.isEmpty()) return 1
        val r = s.rate(Math.round(l.takeLast(3).average()).toInt())
        return 1 + STEPS.count { r >= it }
    }

    /** A step from where they are: a little over what they do lately; null = never done. */
    fun aim(who: Int, s: Stat): Int? = lately(who, s)?.let { if (s == Stat.REACT) (it * 0.93f).toInt() else maxOf(Math.ceil(it * if (s == Stat.JUMP) 1.04 else 1.1).toInt(), it.toInt() + 1) }

    internal fun adopt(o: HoopsDiary) { o.came.copyInto(came) }

    /** Whose height [h] is: 0, 1 or a grown-up. A child not met yet takes the free place on the right side of the one known. */
    fun who(h: Float): Int {
        if (h > ADULT) {
            val k = (GROWN until PLAYERS).filter { height[it] > 0f }.minByOrNull { abs(height[it] - h) }
            if (k != null && abs(height[k] - h) < SAME_GROWN) return k
            return (GROWN until PLAYERS).firstOrNull { height[it] <= 0f } ?: k!!
        }
        val known = (0..1).filter { height[it] > 0f }.minByOrNull { abs(height[it] - h) } ?: return 0
        if (abs(height[known] - h) < SAME || height[1 - known] > 0f) return known
        val other = 1 - known
        if ((h > height[known]) == (other == 0)) return other
        // the one known alone sat in the wrong place: change them over
        height[other] = height[known]; height[known] = 0f; came[other] = came[known]; came[known] = 0
        for (i in entries.indices) { val e = entries[i]; if (e.who < 2) entries[i] = Entry(1 - e.who, e.day, e.seconds, e.bounces, e.v) }
        return known
    }

    /** Children grow: the height kept follows slowly. */
    fun met(who: Int, h: Float) { if (who in 0 until PLAYERS && h > 0.9f && (h > ADULT) == (who >= GROWN)) height[who] = if (height[who] <= 0f) h else height[who] + (h - height[who]) * 0.25f }

    fun add(e: Entry) { entries.add(e); while (entries.size > 900) entries.removeAt(0) }

    fun write() = buildString {
        for (k in 0 until PLAYERS) if (height[k] > 0f) append("h $k ${Math.round(height[k] * 100) / 100.0}\n")
        for (k in 0 until PLAYERS) if (place(k) > 0) append("a $k ${came[k]}\n")
        for (e in entries) append("s ${e.who} ${e.day} ${e.seconds} ${e.bounces} ${e.v.joinToString(" ")}\n")
    }

    companion object {
        const val GROWN = 2
        const val PLAYERS = 6
        /** On the card's scale: where the levels 2..5 begin. */
        private val PLACES = intArrayOf(2, 8, 15, 23)
        private val STEPS = intArrayOf(50, 64, 76, 88)
        /** Taller than this is a grown-up, m (a grown-up bent over the ball reads 5 to 15 cm short: the greatest height seen counts). */
        const val ADULT = 1.62f
        /** Nearer than this is the same child, m (they are about a head apart). */
        const val SAME = 0.11f
        /** The same grown-up, m: read over a whole training a height holds to a centimetre or two. */
        const val SAME_GROWN = 0.04f

        /** A line that cannot be read is skipped. */
        fun read(s: String) = HoopsDiary().apply {
            for (l in s.lines()) try {
                val c = l.trim().split(' ')
                when (c[0]) {
                    "h" -> height[c[1].toInt()] = c[2].toFloat()
                    "a" -> came[c[1].toInt()] = c[2].toInt().coerceIn(0, 4)
                    "s" -> { val n = c.drop(1).map { it.toInt() }; if (n[0] in 0 until PLAYERS) add(Entry(n[0], n[1], n[2], n[3], IntArray(Stat.entries.size) { n.getOrElse(4 + it) { -1 } })) }
                }
            } catch (_: Exception) { }
        }
    }
}
