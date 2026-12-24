package io.github.bogdanr.polyorama.core.snowglobe

import io.github.bogdanr.polyorama.core.scene.Events
import io.github.bogdanr.polyorama.core.scene.Rnd
import io.github.bogdanr.polyorama.core.scene.SceneEvent
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin

/**
 * The Snow Globe (plan snow-globe v1): the room is inside a snow globe holding a Romanian winter
 * village at night. Everything here is a pure function of (seed, settings, show time, the date in the
 * room's time zone), so every wall finds the same occasion, the same moments and the same countdown
 * without messages.
 *
 *  - **Occasion:** Christmas (Advent and the holidays) or New Year (Dec 28 - Jan 7, St John's day ends
 *    the Romanian winter holidays); from Jan 8 plain winter: no Santa, carols or strings of lights. `auto` follows the date.
 *  - **Moments:** the timed spectacles, one per slot of [slotS] (Events: never two at once, never in a
 *    burst): the lighting ceremony, Santa's sleigh, carolers with the Star, a shooting star, fireworks.
 *  - **Advent:** from Dec 1 to Dec 24 one more window of the street opens each day.
 *  - **Midnight:** on New Year's Eve a countdown on the clock tower and a finale over the church.
 */
object SnowGlobe {
    /** Setting indexes in [io.github.bogdanr.polyorama.core.scene.Scenes.SNOWGLOBE]. */
    const val OCCASION = 0
    const val SNOW = 1
    const val MOMENTS = 2
    const val SOUND = 3

    val OCCASIONS = listOf("auto", "christmas", "new_year", "winter")
    /** Owner 2026-12-08: "snow can have only two settings. Light and blizzard." */
    val SNOWS = listOf("light", "blizzard")
    const val BLIZZARD = 1
    val MOMENT_RATES = listOf("rare", "often")
    /** off = silent; ambience = the village, no music; quiet = ambience and soft music; full. */
    val SOUNDS = listOf("off", "ambience", "quiet", "full")

    enum class Occasion(val key: String) { CHRISTMAS("christmas"), NEW_YEAR("new_year"), WINTER("winter") }

    /** The New Year days: Dec 28 to Jan 7 (St John's, Sf. Ion, ends the winter holidays); then winter until December. */
    fun occasion(option: String, epochMs: Long, tz: TimeZone): Occasion = when (option) {
        "christmas" -> Occasion.CHRISTMAS
        "new_year" -> Occasion.NEW_YEAR
        "winter" -> Occasion.WINTER
        else -> {
            val c = cal(epochMs, tz)
            val m = c.get(Calendar.MONTH); val d = c.get(Calendar.DAY_OF_MONTH)
            when {
                (m == Calendar.DECEMBER && d >= 28) || (m == Calendar.JANUARY && d <= 7) -> Occasion.NEW_YEAR
                m == Calendar.DECEMBER -> Occasion.CHRISTMAS
                else -> Occasion.WINTER
            }
        }
    }

    /**
     * Advent windows open today: 1 on Dec 1 ... 24 on Dec 24 and after it (the holidays keep them
     * all lit); outside December (out of season, or January) all [ADVENT] are open.
     */
    fun adventOpen(epochMs: Long, tz: TimeZone): Int {
        val c = cal(epochMs, tz)
        return if (c.get(Calendar.MONTH) == Calendar.DECEMBER) c.get(Calendar.DAY_OF_MONTH).coerceIn(1, ADVENT) else ADVENT
    }

    const val ADVENT = 24

    /**
     * The light groups of the Advent windows still shut at [epochMs]: [windows] in the order they open, spread over
     * Dec 1-24 when the street has fewer than 24 (all open outside December, and from Christmas Eve).
     */
    fun adventShut(windows: List<List<Int>>, epochMs: Long, tz: TimeZone): Set<Int> {
        if (windows.isEmpty()) return emptySet()
        val day = adventOpen(epochMs, tz)
        val open = kotlin.math.ceil(day * windows.size / ADVENT.toDouble()).toInt()
        return windows.drop(open).flatten().toSet()
    }

    // --- Midnight -----------------------------------------------------------------------------

    /** Seconds from [epochMs] to the next New Year's midnight in [tz] (may be months away). */
    fun toNewYearS(epochMs: Long, tz: TimeZone): Double {
        val c = cal(epochMs, tz)
        val y = c.get(Calendar.YEAR) + 1
        val n = Calendar.getInstance(tz).apply { clear(); set(y, Calendar.JANUARY, 1, 0, 0, 0) }
        return (n.timeInMillis - epochMs) / 1000.0
    }

    /** Seconds since the last New Year's midnight in [tz]. */
    fun sinceNewYearS(epochMs: Long, tz: TimeZone): Double {
        val c = cal(epochMs, tz)
        val n = Calendar.getInstance(tz).apply { clear(); set(c.get(Calendar.YEAR), Calendar.JANUARY, 1, 0, 0, 0) }
        return (epochMs - n.timeInMillis) / 1000.0
    }

    /** The countdown shows the last [COUNTDOWN_S] seconds; the finale lasts [FINALE_S]. */
    const val COUNTDOWN_S = 10.0
    const val FINALE_S = 180.0

    /** The year the countdown leads into, shown in lights ("2027"). */
    fun newYear(epochMs: Long, tz: TimeZone): Int {
        val c = cal(epochMs, tz)
        return if (c.get(Calendar.MONTH) == Calendar.JANUARY) c.get(Calendar.YEAR) else c.get(Calendar.YEAR) + 1
    }

    // --- Moments ------------------------------------------------------------------------------

    enum class Moment(val durS: Double) {
        /** The village lights run house to house round every wall, then up the tree; the star lights. */
        LIGHTING(36.0),
        /** Santa's sleigh comes in, circles the whole room in the sky and leaves. */
        SLEIGH(44.0),
        /** Carolers with the Star walk the street; windows light as they pass. */
        CAROLERS(44.0),
        /** A shooting star crosses the sky of one wall. */
        SHOOTING_STAR(4.0),
        /** A few fireworks over the church (New Year; and practice volleys). */
        FIREWORKS(30.0),
    }

    /** Slot length for rare / often (a slot holds exactly one moment; durS < 0.3 x slot). */
    val SLOT_S = doubleArrayOf(300.0, 150.0)

    /** Which moments each occasion rotates through, in order. */
    fun rotation(o: Occasion): List<Moment> = when (o) {
        Occasion.CHRISTMAS -> listOf(Moment.LIGHTING, Moment.SLEIGH, Moment.SHOOTING_STAR, Moment.CAROLERS, Moment.SLEIGH, Moment.SHOOTING_STAR)
        // The Capra troupe dances where the carolers sang (Plugușorul and the goat: the New Year's customs).
        // No sleigh: Santa has been and gone (owner 2026-12-09: "I put on the New Year scene and Santa came?!").
        Occasion.NEW_YEAR -> listOf(Moment.FIREWORKS, Moment.CAROLERS, Moment.SHOOTING_STAR, Moment.FIREWORKS, Moment.LIGHTING, Moment.CAROLERS)
        Occasion.WINTER -> listOf(Moment.SHOOTING_STAR)
    }

    /** A moment in progress: [p] is 0..1 through it; [r1], [r2] its own random numbers. */
    data class Running(val moment: Moment, val startS: Double, val p: Double, val r1: Double, val r2: Double, val slot: Long)

    private const val KIND_MOMENT = 41

    /** The moment that slot [slot] holds. */
    fun inSlot(seed: Long, o: Occasion, rate: Int, slot: Long): Pair<Moment, SceneEvent> {
        val every = SLOT_S[rate.coerceIn(0, SLOT_S.size - 1)]
        val e = Events.inSlot(seed, KIND_MOMENT, every, slot)
        val list = rotation(o)
        val shift = (Rnd.hash(seed, 4100, o.ordinal.toLong()) ushr 1) % list.size
        return list[Math.floorMod(slot + shift, list.size.toLong()).toInt()] to e
    }

    /** The moment running at scene time [tS], if any. */
    fun moment(seed: Long, o: Occasion, rate: Int, tS: Double): Running? {
        val every = SLOT_S[rate.coerceIn(0, SLOT_S.size - 1)]
        val k = floor(tS / every).toLong()
        for (s in k - 1..k) {
            if (s < 0) continue
            val (m, e) = inSlot(seed, o, rate, s)
            if (tS >= e.startS && tS < e.startS + m.durS) return Running(m, e.startS, (tS - e.startS) / m.durS, e.r1, e.r2, s)
        }
        return null
    }

    /** The next moment that starts after [tS] (for prefetching what it needs). */
    fun next(seed: Long, o: Occasion, rate: Int, tS: Double): Pair<Moment, Double> {
        val every = SLOT_S[rate.coerceIn(0, SLOT_S.size - 1)]
        var s = floor(tS / every).toLong().coerceAtLeast(0)
        while (true) {
            val (m, e) = inSlot(seed, o, rate, s)
            if (e.startS > tS) return m to e.startS
            s++
        }
    }

    // --- Cues: what someone in the room asked for (SG8) ------------------------------------------------

    /**
     * Something a person did (shook the DualShock, jumped, raised their hands, pulled R2) that every wall plays at once.
     * It rides in the replicated room state as the scene's [PaceAnchor] (the Snow Globe has no travel clock of its own):
     * tMs = the shared show ms it happened, baseMs = [code], fromPermille = [value] (a strength, or where: an azimuth
     * in thousandths of a turn). Only the newest is kept: a new cue replaces the one playing.
     */
    enum class Cue(val code: Int, val durS: Double) {
        /** The globe is shaken: the snow whirls up on every wall and settles (value: strength 0..1000). */
        SHAKE(1, 9.0),
        /** Santa's sleigh, now. */
        SLEIGH(2, Moment.SLEIGH.durS),
        /** A shooting star (value: the azimuth it crosses, thousandths of a turn; 0 = anywhere). */
        STAR(3, Moment.SHOOTING_STAR.durS),
        /** One firework (value: its azimuth, thousandths of a turn). */
        FIREWORK(4, 7.0),
        /** Every light of the village twinkles and golden sparks rise (hands up). */
        SPARKLE(5, 6.0);

        companion object {
            fun of(code: Long): Cue? = values().firstOrNull { it.code.toLong() == code }
            fun of(key: String): Cue? = values().firstOrNull { it.name.equals(key, ignoreCase = true) }
        }
    }

    /** A cue in progress: [p] 0..1 through it, started at scene time [startS]. */
    data class Cued(val cue: Cue, val startS: Double, val p: Double, val value: Int) {
        /** The azimuth [value] carries (radians), or null for "anywhere". */
        val az: Double? get() = if (value <= 0) null else value / 1000.0 * 2 * PI
    }

    /** The cue [anchor] carries, if it is still playing at scene time [tS] (scene started at shared ms [t0Ms]). */
    fun cued(anchor: io.github.bogdanr.polyorama.core.scene.PaceAnchor, t0Ms: Long, tS: Double): Cued? {
        if (anchor.none) return null
        val cue = Cue.of(anchor.baseMs) ?: return null
        val start = (anchor.tMs - t0Ms) / 1000.0
        val d = tS - start
        if (d < 0 || d >= cue.durS) return null
        return Cued(cue, start, d / cue.durS, anchor.fromPermille)
    }

    /**
     * The moment running at [tS]: one the room asked for ([cue]: a sleigh, a shooting star) wins over the schedule.
     * Its own numbers come from when it was asked, so every wall agrees.
     */
    fun momentAt(seed: Long, o: Occasion, rate: Int, tS: Double, cue: Cued?): Running? {
        val m = when (cue?.cue) {
            // Calling the sleigh at New Year calls a volley of fireworks instead.
            Cue.SLEIGH -> when (o) {
                Occasion.NEW_YEAR -> Moment.FIREWORKS
                Occasion.WINTER -> Moment.SHOOTING_STAR
                Occasion.CHRISTMAS -> Moment.SLEIGH
            }
            Cue.STAR -> Moment.SHOOTING_STAR
            else -> null
        }
        if (m != null && cue != null) {
            val k = Math.round(cue.startS * 1000)
            var r1 = Rnd.unit(seed, 4200, k)
            if (m == Moment.SHOOTING_STAR) cue.az?.let { r1 = (side(it).ordinal + 0.5) / 4 }
            return Running(m, cue.startS, cue.p, r1, Rnd.unit(seed, 4201, k), -1 - k)
        }
        return moment(seed, o, rate, tS)
    }

    // --- The sleigh -----------------------------------------------------------------------------

    /**
     * Where the sleigh is at [p] (0..1 through [Moment.SLEIGH]), seen from the middle of the room:
     * azimuth (radians, 0 = ahead, + = to the right) and elevation (radians above the horizon), and
     * its heading (+1 flying to the right, -1 to the left). It comes in from far away high on the
     * back wall's side, sweeps once round the room, low enough to read the reindeer (and Santa),
     * and climbs away. Slow enough that a three-picture wall sees the team for a few seconds on
     * each picture. [r1], [r2] place and turn it.
     */
    fun sleigh(p: Double, r1: Double, r2: Double): DoubleArray {
        val dir = if (r2 < 0.5) 1.0 else -1.0
        val a0 = PI + (r1 - 0.5) * PI * 0.6
        // Eased: in quickly from the distance, steady round the room, slowing as it climbs away.
        val q = ease(p)
        val az = a0 + dir * q * 2.0 * PI
        // In from high and far, a long gentle dip, out climbing.
        val el = 0.33 - 0.17 * sin(PI * p) + 0.03 * sin(2 * PI * 3.0 * p + r1 * 6.0)
        // Distance factor (1 = the nearest it comes): far at both ends.
        val near = 0.35 + 0.65 * sin(PI * p).let { it * it }
        return doubleArrayOf(az, el, dir, near)
    }

    private fun ease(p: Double): Double = p * p * (3 - 2 * p) * 0.35 + p * 0.65

    // --- The flurry (a gust of snow crossing the room) --------------------------------------------

    /**
     * A flurry passing world [x] (0..1 bump) at [tS]: [Wind]-like gust fronts that start at one end of
     * the room and cross it wall by wall. The reveal of a new picture hides behind one, and the shake
     * of the globe is one round every wall at once.
     */
    fun flurry(seed: Long, level: Int, tS: Double, x: Double, worldW: Double): Double {
        val every = FLURRY_EVERY_S[level.coerceIn(0, FLURRY_EVERY_S.size - 1)]
        val up = if (Rnd.unit(seed, 7401, 0) < 0.5) x else worldW - x
        val tl = tS - up / FLURRY_SPEED
        val e = Events.active(seed, KIND_FLURRY, every, FLURRY_S, tl) ?: return 0.0
        val p = (tl - e.startS) / FLURRY_S
        val s = sin(PI * p)
        return s * s * (0.6 + 0.4 * e.r1)
    }

    private const val KIND_FLURRY = 42
    /** A flurry every so often, by [SNOWS]: now and then in light snow, every half minute in a blizzard. */
    val FLURRY_EVERY_S = doubleArrayOf(120.0, 25.0)
    const val FLURRY_S = 7.0
    /** Wall widths per second. */
    const val FLURRY_SPEED = 0.55

    // --- Walls ----------------------------------------------------------------------------------

    /** Which side of the square a picture faces, from its turn in the room (0 = ahead). */
    enum class Side(val key: String) { FRONT("front"), RIGHT("right"), BACK("back"), LEFT("left") }

    fun side(yaw: Double): Side {
        val q = Math.floorMod(Math.round(yaw / (PI / 2)), 4L).toInt()
        return Side.values()[q]
    }

    /** True when [a] and [b] (radians) are within [tol] of each other round the circle. */
    fun near(a: Double, b: Double, tol: Double): Boolean {
        var d = (a - b) % (2 * PI)
        if (d > PI) d -= 2 * PI
        if (d < -PI) d += 2 * PI
        return abs(d) <= tol
    }

    private fun cal(epochMs: Long, tz: TimeZone): Calendar = Calendar.getInstance(tz).apply { timeInMillis = epochMs }

    /**
     * Something in the forest (owner 2026-12-08: "animal eyes and a subtle silhouette appearing occasionally from the
     * forest ... a little scary"): now and then a wolf stands between the firs behind the pond and watches. Every
     * [LURK_SLOT_S] it may come ([LURK_CHANCE], by the moments setting), for [LURK_S]: [p] 0..1 through its visit, [pick] 0..1 which of the
     * plate's spots, [howl] whether one is heard far off first. Null: nothing there.
     */
    class Lurk(val startS: Double, val p: Double, val pick: Double, val howl: Boolean)
    const val LURK_SLOT_S = 170.0
    const val LURK_S = 26.0
    /** The chance it comes in a slot, for moments rare / often (owner 2026-12-12: the setting should move the wolf too):
     *  about every 11 minutes, or every 4. */
    val LURK_CHANCE = doubleArrayOf(0.25, 0.7)
    fun lurk(seed: Long, tS: Double, rate: Int): Lurk? {
        val slot = kotlin.math.floor(tS / LURK_SLOT_S).toLong()
        if (slot < 0 || Rnd.unit(seed, 9900, slot) > LURK_CHANCE[rate.coerceIn(0, LURK_CHANCE.size - 1)]) return null
        val start = slot * LURK_SLOT_S + (LURK_SLOT_S - LURK_S - 8.0) * Rnd.unit(seed, 9901, slot) + 8.0
        if (tS < start - 8.0 || tS > start + LURK_S) return null
        return Lurk(start, (tS - start) / LURK_S, Rnd.unit(seed, 9902, slot), Rnd.unit(seed, 9903, slot) < 0.6)
    }
}
