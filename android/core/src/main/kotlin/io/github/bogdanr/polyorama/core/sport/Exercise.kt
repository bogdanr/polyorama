package io.github.bogdanr.polyorama.core.sport

/** What a set works; a session takes one exercise from each of its groups. The jump is freshness and play, never growth work. */
enum class Group { LEGS, HINGE, PUSH, PULL, PRESS, CURL, JUMP }

/** What the hands (or the back) carry. */
enum class Load {
    NONE,
    /** One dumbbell in both hands. */
    ONE,
    /** One in each hand: the kilograms are both together. */
    PAIR,
    BAR,
    VEST,
    BAND,
}

/** What the camera follows to count: see [RepCounter] and [ArmSignal]. */
enum class Track {
    /** The head comes down and up. */
    HEAD,
    /** The hands rise over the shoulders. */
    OVER,
    /** The elbows come up beside the trunk, bent over: a row. */
    ELBOWS,
    /** The hands come up to the body and vanish against it. */
    NEAR,
    /** The hands go apart. */
    APART,
}

/**
 * The exercises of Sport (plan sport-v1; owner 2026-12-22: nothing that needs balance under strain, so no one-leg
 * squats: the load comes from weights). In a group they stand from light to heavy.
 *
 * [body] and [carry]: what the working limbs move is `body` × the person's mass + `carry` × the kilograms added.
 * Push-ups: Ebben 2011 (hands on 61 cm 41 %, on 30 cm 55 %, floor 64 %, feet on 30 cm 70 %). The split squat counts
 * as the squat it is worth: the front leg takes about three quarters. They only convert repetitions between weights
 * and guess the first set of something new.
 *
 * [endLoss]: how much slower the last possible repetition rises than the best one, where the estimate starts from:
 * bench press 0.80 at 60 % of the maximum (Rodiles-Guerrero 2026), squat 0.46 (Applied Sciences 14:4531); the others
 * are our guesses between the two. Each person's own sets correct it ([SpeedModel]).
 *
 * [stopShort]: with this weight in the hands the wall stops the set about one repetition early; it grows as much
 * (Refalo 2024) and nobody is left under a weight he can't lift.
 */
enum class Exercise(
    val id: String, val group: Group, val body: Float, val carry: Float = 0f, val load: Load = Load.NONE,
    val track: Track = Track.HEAD, val endLoss: Float = 0.5f, val oneSided: Boolean = false, val stopShort: Boolean = false,
) {
    SQUAT("squat", Group.LEGS, 0.88f, endLoss = 0.46f),
    GOBLET("goblet", Group.LEGS, 0.88f, 1f, Load.ONE, endLoss = 0.46f, stopShort = true),
    SPLIT("split", Group.LEGS, 1.10f, 1.25f, Load.PAIR, endLoss = 0.46f, oneSided = true, stopShort = true),

    RDL("rdl", Group.HINGE, 0.55f, 1f, Load.PAIR, stopShort = true),
    RDL_BAR("rdl_bar", Group.HINGE, 0.55f, 1f, Load.BAR, stopShort = true),

    /** Hands on the edge of a table against the wall. */
    PUSH_TABLE("push_table", Group.PUSH, 0.35f, endLoss = 0.75f),
    /** Hands on a chair against the wall: the load of a push-up from the knees, and the camera still sees the person. */
    PUSH_CHAIR("push_chair", Group.PUSH, 0.48f, endLoss = 0.75f),
    /** On the floor; with the vest once it is too light. */
    PUSH("push", Group.PUSH, 0.64f, 0.75f, Load.VEST, endLoss = 0.75f),
    PUSH_FEET_UP("push_feet_up", Group.PUSH, 0.72f, 0.80f, Load.VEST, endLoss = 0.75f),

    BAND_APART("band_apart", Group.PULL, 0.05f, load = Load.BAND, track = Track.APART),
    ROW("row", Group.PULL, 0f, 1f, Load.PAIR, Track.ELBOWS, stopShort = true),
    ROW_BAR("row_bar", Group.PULL, 0f, 1f, Load.BAR, Track.ELBOWS, stopShort = true),

    PRESS("press", Group.PRESS, 0f, 1f, Load.PAIR, Track.OVER, endLoss = 0.70f, stopShort = true),

    CURL("curl", Group.CURL, 0f, 1f, Load.PAIR, Track.NEAR, endLoss = 0.60f),
    CURL_BAR("curl_bar", Group.CURL, 0f, 1f, Load.BAR, Track.NEAR, endLoss = 0.60f),

    JUMP("jump", Group.JUMP, 1f);

    /** The muscles lift on the way out (a row, a press), not on the way back (a squat, a push-up). */
    val liftsFirst: Boolean get() = track != Track.HEAD
    /** On the floor or nearly: nobody stands. */
    val low: Boolean get() = group == Group.PUSH
    /** It is done with dumbbells. */
    val hands: Boolean get() = load == Load.PAIR || load == Load.ONE
    /** The same movement with something else in the hands (dumbbells, barbell): the kilograms go on from one to the other. */
    fun twin(o: Exercise): Boolean = o != this && o.group == group && o.body == body && o.carry == carry && carry > 0f

    companion object {
        fun of(id: String?): Exercise? = entries.firstOrNull { it.id == id }
        fun ladder(g: Group): List<Exercise> = entries.filter { it.group == g }
    }
}

/** An exercise with the kilograms added, all together (0 = the body alone). */
data class Level(val ex: Exercise, val kg: Float = 0f) {
    /** What is moved, kg, for somebody of [mass] kg. */
    fun moved(mass: Float): Float = (ex.body * mass + ex.carry * kg).coerceAtLeast(1f)

    /** What one thing in the hand weighs: a pair counts both together. */
    val each: Float get() = if (ex.load == Load.PAIR) kg / 2 else kg

    /** "2 × 10 kg", "40 kg", "+10 kg"; "" = nothing added. */
    fun text(comma: Boolean = false): String = if (kg <= 0f) "" else when (ex.load) {
        Load.PAIR -> "2 × ${Gear.num(each)} kg"
        Load.VEST -> "+${Gear.num(kg)} kg"
        else -> "${Gear.num(kg)} kg"
    }.let { if (comma) it.replace('.', ',') else it }
}

/**
 * The weights in the house (cluster key [KEY]): kilograms of one dumbbell (there are two of each), of the vest, of
 * the barbell with its plates; and whether there are elastic bands. [adjust]: the dumbbells are one pair, set to each
 * of these weights by hand, so it takes a while to change them.
 */
data class Gear(val hand: List<Float> = emptyList(), val vest: List<Float> = emptyList(), val bar: List<Float> = emptyList(), val band: Boolean = false, val adjust: Boolean = false) {
    /** The kilograms [ex] can be done with, light to heavy; empty = not with what there is. */
    fun kgs(ex: Exercise): List<Float> = when (ex.load) {
        Load.NONE -> BARE
        Load.ONE -> hand
        // A split squat can do without.
        Load.PAIR -> (if (ex.body > 0.6f) BARE else emptyList()) + hand.map { it * 2 }
        Load.BAR -> bar
        Load.VEST -> BARE + vest
        Load.BAND -> if (band) BARE else emptyList()
    }

    fun ladder(g: Group): List<Exercise> = Exercise.ladder(g).filter { kgs(it).isNotEmpty() }
    /**
     * [a] and [b] would have their weights changed before every set if their sets took turns: the one pair of
     * dumbbells, or a vest to put on and take off. Then all the sets of one come before the other's.
     */
    fun clash(a: Level, b: Level): Boolean = adjust && a.ex.hands && b.ex.hands || (a.ex.load == Load.VEST && a.kg > 0f) != (b.ex.load == Load.VEST && b.kg > 0f)

    val any get() = hand.isNotEmpty() || vest.isNotEmpty() || bar.isNotEmpty() || band

    fun encode(): String = "hand=${text(hand)};vest=${text(vest)};bar=${text(bar)};band=${if (band) 1 else 0};adjust=${if (adjust) 1 else 0}"

    companion object {
        const val KEY = "sport.gear"
        private val BARE = listOf(0f)
        private const val MOST = 60

        fun decode(s: String?): Gear {
            val f = (s ?: return Gear()).split(';').mapNotNull { p -> p.indexOf('=').takeIf { it > 0 }?.let { p.substring(0, it) to p.substring(it + 1) } }.toMap()
            return Gear(parse(f["hand"]), parse(f["vest"]), parse(f["bar"]), f["band"] == "1", f["adjust"] == "1")
        }

        /** "5, 7.5, 10" or "2-20/2" (from 2 to 20 in steps of 2; without a step, 2 kg); what isn't a weight is left out. */
        fun parse(s: String?): List<Float> {
            val out = sortedSetOf<Float>()
            for (p in (s ?: "").replace('–', '-').split(',', ' ').filter { it.isNotBlank() }) {
                val m = RANGE.matchEntire(p)
                if (m == null) { p.toFloatOrNull()?.let { out += it }; continue }
                val a = m.groupValues[1].toFloat(); val b = m.groupValues[2].toFloat()
                val by = m.groupValues[3].toFloatOrNull()?.takeIf { it >= 0.5f } ?: 2f
                var i = 0
                while (a + i * by <= b + 0.01f && i < MOST) out += a + by * i++
            }
            return out.filter { it in 0.5f..300f }.take(MOST)
        }

        fun text(l: List<Float>) = l.joinToString(",") { num(it) }
        /** 10 → "10", 7.5 → "7.5". */
        fun num(v: Float) = if (v == v.toInt().toFloat()) "${v.toInt()}" else "%.2f".format(java.util.Locale.US, v).trimEnd('0').trimEnd('.')

        private val RANGE = Regex("(\\d+(?:\\.\\d+)?)-(\\d+(?:\\.\\d+)?)(?:/(\\d+(?:\\.\\d+)?))?")
    }
}
