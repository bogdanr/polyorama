package io.github.bogdanr.polyorama.core.stereo

import io.github.bogdanr.polyorama.core.scene.SceneDef
import kotlin.math.abs
import kotlin.math.pow

/**
 * The room's 3D glasses (plan 3d-glasses v1): what the two calibrations found, kept as room
 * settings so every scene draws for the same pair and none carries a copy.
 *
 * A calibration is a scene with pages ("stereo" for red-blue glasses, "chroma" for ChromaDepth).
 * Its strip changes scene options; [toSettings] says which room settings the active wall writes
 * for them, and [seeded] starts a calibration from what the room already knows.
 */
object Glasses {
    /** Which eye the red lens is on. Standard pairs: the left. */
    const val EYES = "glasses_eyes"
    /** The light of the other eye's picture: cyan, or blue or green alone when green or blue leaks through the red lens. */
    const val COLOUR = "glasses_colour"
    /** How bright each eye's picture is drawn, in percent of full: a leaking lens asks for less. */
    const val RED = "glasses_red"
    const val OTHER = "glasses_other"
    /**
     * How far in front of the wall a wall shows one clean picture, not two: nominal cm, for someone
     * 2.5 m from a picture 250 cm wide ([reachPart] is what it means on any wall). Found by eye on
     * the calibration's page "deep". The default is what a poor pair holds.
     */
    const val REACH = "glasses_reach"

    /**
     * What one wall may have for itself: walls differ in how bright their picture is, and a brighter
     * picture shows a ghost sooner (owner's room 2026-12-09: the side walls, 1.8 times as bright as
     * the front one, held one step less depth). The room's value holds where a wall has none.
     */
    val PER_WALL = setOf(RED, OTHER, REACH)

    val REACH_OPTIONS = listOf("30", "50", "70", "90", "110", "130", "150")
    const val REACH_DEFAULT = 30

    /** The setting to write for [key] from a wall's own strip: its own value where a wall may have one. */
    fun written(key: String): String = if (key in PER_WALL) "override.$key" else key

    /** How far apart the two eyes' pictures are at [reachCm], as a part of the picture's width. */
    fun reachPart(reachCm: Int): Double = Stereo.disparityCm(reachCm.toDouble(), Stereo.EYES_ADULT_CM) / Stereo.DEFAULT_WIDTH_CM

    val EYES_OPTIONS = listOf("red_left", "red_right")
    val COLOUR_OPTIONS = listOf("cyan", "blue", "green")
    val LEVELS = listOf("20", "30", "40", "50", "60", "80", "100")

    /** The scene that calibrates red-blue glasses, and the one for ChromaDepth glasses. */
    const val SCENE_RED_BLUE = "stereo"
    const val SCENE_CHROMA = "chroma"

    private val RED_BLUE = mapOf("eyes" to EYES, "colour" to COLOUR, "red" to RED, "other" to OTHER, "reach" to REACH)
    private val CHROMA = mapOf(
        "left" to Chroma.LEFT, "right" to Chroma.RIGHT, "green" to Chroma.GREEN,
        "red_light" to Chroma.RED_LIGHT, "green_light" to Chroma.GREEN_LIGHT, "blue_light" to Chroma.BLUE_LIGHT,
    )
    /** The calibration page that shows a bound option, where it is not the option's own name. */
    private val CHROMA_PAGE = mapOf("red_light" to "light", "green_light" to "light", "blue_light" to "light")

    /** Every room setting a calibration writes. */
    val KEYS: Set<String> get() = (RED_BLUE.values + CHROMA.values).toSet()

    /** Scene option key to room setting key, for a scene that calibrates; null for any other scene. */
    fun binding(sceneId: String): Map<String, String>? = when (sceneId) {
        SCENE_RED_BLUE -> RED_BLUE
        SCENE_CHROMA -> CHROMA
        else -> null
    }

    /**
     * The room settings to write for [def] showing [params]: the bound options whose value is not
     * what the room has ([value] = a setting's effective value). Empty for a scene that calibrates
     * nothing, and when nothing differs.
     */
    fun toSettings(def: SceneDef, params: List<Int>, value: (String) -> String?): Map<String, String> {
        val bound = binding(def.id) ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for ((option, key) in bound) {
            if (def.index(option) < 0) continue
            val v = def.option(params, option)
            if (value(key) != v) out[key] = v
        }
        return out
    }

    /**
     * [params] of [def] with the bound options set from the room's settings: a number the strip
     * has no step for lands on the nearest one. Options the room knows nothing about stay.
     */
    fun seeded(def: SceneDef, params: List<Int>, value: (String) -> String?): List<Int> = seeded(def, params, null, value)

    /**
     * [params] of a calibration as one wall shows them: what a wall may have for itself
     * ([PER_WALL]) is this wall's ([value] = its effective settings), the rest is the room's as
     * the strip has it. The strip is on one wall at a time and changes that wall.
     */
    fun forWall(def: SceneDef, params: List<Int>, value: (String) -> String?): List<Int> =
        if (def.id == SCENE_RED_BLUE) seeded(def, params, PER_WALL, value) else def.normalize(params)

    private fun seeded(def: SceneDef, params: List<Int>, only: Set<String>?, value: (String) -> String?): List<Int> {
        val bound = binding(def.id) ?: return def.normalize(params)
        val out = def.normalize(params).toMutableList()
        for ((option, key) in bound) {
            if (only != null && key !in only) continue
            val i = def.index(option)
            val v = value(key) ?: continue
            if (i < 0) continue
            val opts = def.settings[i].options
            val exact = opts.indexOf(v)
            val n = v.toIntOrNull()
            out[i] = when {
                exact >= 0 -> exact
                n != null -> opts.indices.filter { opts[it].toIntOrNull() != null }.minByOrNull { abs(opts[it].toInt() - n) } ?: out[i]
                else -> out[i]
            }
        }
        return out
    }

    /**
     * [params] of the ChromaDepth calibration turned to the page that shows room setting [key],
     * just changed in Settings (owner 2026-11-28: "Sliderele tot nu par să facă ceva": the first
     * page does not use the numbers at all). Any other
     * scene or key: [params] as they are.
     */
    fun showing(def: SceneDef, params: List<Int>, key: String): List<Int> {
        if (def.id != SCENE_CHROMA) return params
        val option = CHROMA.entries.firstOrNull { it.value == key }?.key ?: return params
        val i = def.index("page")
        if (i < 0) return params
        val to = def.settings[i].options.indexOf(CHROMA_PAGE[option] ?: option)
        return if (to < 0) params else params.toMutableList().also { it[i] = to }
    }

    /**
     * The room setting to write for a press on the calibration's strip, or null: only the option
     * the strip has selected ([strip]), only when it moved since [before], only when the room has
     * something else. A change that came from Settings (the strip did not move it) is never written
     * back: an active wall that saw the scene change before the setting did wrote the old value over
     * the new one (2026-11-28, the sliders fought the wall).
     */
    fun pressed(def: SceneDef, before: List<Int>?, after: List<Int>, strip: Int, value: (String) -> String?): Pair<String, String>? {
        val bound = binding(def.id) ?: return null
        if (before == null || strip !in def.settings.indices || strip !in before.indices || strip !in after.indices) return null
        if (before[strip] == after[strip]) return null
        val option = def.settings[strip].key
        val key = bound[option] ?: return null
        val v = def.option(after, option)
        return if (value(key) == v) null else key to v
    }

    /** A pair of red-blue glasses: where the red lens is and the light of each eye's picture, percent of full. */
    class RedBlue(val redLeft: Boolean, val red: Int, val green: Int, val blue: Int, val reachCm: Int = REACH_DEFAULT)

    /** The room's red-blue pair; what [value] does not know is the standard pair (red on the left, cyan, full light). */
    fun redBlue(value: (String) -> String?): RedBlue {
        val colour = value(COLOUR)?.takeIf { it in COLOUR_OPTIONS } ?: "cyan"
        val other = value(OTHER)?.toIntOrNull()?.coerceIn(0, 100) ?: 100
        return RedBlue(
            redLeft = value(EYES) != "red_right",
            red = value(RED)?.toIntOrNull()?.coerceIn(0, 100) ?: 100,
            green = StereoCard.green(colour, other),
            blue = StereoCard.blue(colour, other),
            reachCm = value(REACH)?.toIntOrNull()?.coerceIn(0, 200) ?: REACH_DEFAULT,
        )
    }
}

/**
 * ChromaDepth glasses (plans 3d-glasses v1, chromadepth v1): each lens bends light sideways, red
 * more than blue, the two eyes in opposite directions. One picture is enough: a red thing reaches
 * the two eyes a little crossed against a blue one and floats in front of it.
 *
 * Shifts are millimetres on the wall seen from [Stereo.VIEW_CM] (really an angle: someone farther
 * away sees more depth). A depth is a place on the ramp from 0 (far: blue) to 1 (near: red).
 */
object Chroma {
    /** Where the left eye sees a blue line against a red one drawn at the same place, mm, + = to the right. */
    const val LEFT = "chroma_left"
    /** The same for the right eye. */
    const val RIGHT = "chroma_right"
    /** The same for a green line against a red one, through the eye whose blue shifts more ([mainIsLeft]). */
    const val GREEN = "chroma_green"

    /**
     * The most light of red, green and blue a scene gives these glasses, percent of full: the lens
     * film repeats a bright edge in fainter copies, and below this they are not seen (owner's pair,
     * 2026-11-28: green sharp clean at 50-70 %, red at 35-50 %, blue fine at full). Set on the
     * calibration's page "light".
     */
    const val RED_LIGHT = "chroma_red_light"
    const val GREEN_LIGHT = "chroma_green_light"
    const val BLUE_LIGHT = "chroma_blue_light"
    const val LIGHT_MIN = 20
    const val LIGHT_STEP = 5
    const val DEFAULT_RED_LIGHT = 50
    const val DEFAULT_GREEN_LIGHT = 60
    const val DEFAULT_BLUE_LIGHT = 70

    /** The owner's pair measured 4 mm each way (2026-11-28): ten is plenty (owner: "ar trebui să meargă până la +/- 10"). */
    const val MAX_MM = 10
    /** One step of the calibration's strip, mm: about half a pixel of a 2.5 m wide picture at 720p. */
    const val STEP_MM = 1
    /** Before any calibration: a guess, so the pages start near the answer and the ramp runs the right way. */
    const val DEFAULT_LEFT = -4
    const val DEFAULT_RIGHT = 4
    const val DEFAULT_GREEN = 2
    /** Where green sits between blue (0) and red (1) when it cannot be told: about where its wavelength puts it. */
    const val GREEN_PLACE = 0.45

    /** What the calibration measured. */
    class Lens(val leftMm: Int, val rightMm: Int, val greenMm: Int) {
        /** How far apart the two eyes see red against blue, cm on the wall; positive = crossed, red in front. */
        val disparityCm: Double get() = (rightMm - leftMm) / 10.0

        /** The eye the green line is measured through: the one whose blue shifts more (the right one when equal). */
        val mainIsLeft: Boolean get() = abs(leftMm) > abs(rightMm)

        /** Where green sits on the ramp, between blue (0) and red (1). */
        val greenPlace: Double get() {
            val blue = if (mainIsLeft) leftMm else rightMm
            if (blue == 0) return GREEN_PLACE
            return (1.0 - greenMm.toDouble() / blue).coerceIn(0.1, 0.9)
        }

        /**
         * How far red floats in front of blue, cm, for eyes [eyesCm] apart, [viewCm] from the wall:
         * blue as far behind the wall as red is in front of it. Negative: the glasses are the
         * wrong way round, blue comes forward.
         */
        fun reliefCm(eyesCm: Double = Stereo.EYES_ADULT_CM, viewCm: Double = Stereo.VIEW_CM): Double {
            // the same angle is a wider offset on the wall from farther away
            val half = disparityCm / 2 * viewCm / Stereo.VIEW_CM
            return Stereo.depthCm(half, eyesCm, viewCm) - Stereo.depthCm(-half, eyesCm, viewCm)
        }
    }

    /** How much of each light a scene gives, 0..1 ([RED_LIGHT] ...). */
    class Light(val red: Float, val green: Float, val blue: Float) {
        /** [argb] with each of its lights scaled by this pair's most. */
        fun argb(argb: Int): Int {
            val r = Math.round(((argb shr 16) and 0xFF) * red)
            val g = Math.round(((argb shr 8) and 0xFF) * green)
            val b = Math.round((argb and 0xFF) * blue)
            return (argb and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
        }
    }

    /** The room's [Light]; what [value] does not know is the default. */
    fun light(value: (String) -> String?): Light {
        fun pc(key: String, d: Int) = (value(key)?.toIntOrNull()?.coerceIn(LIGHT_MIN, 100) ?: d) / 100f
        return Light(pc(RED_LIGHT, DEFAULT_RED_LIGHT), pc(GREEN_LIGHT, DEFAULT_GREEN_LIGHT), pc(BLUE_LIGHT, DEFAULT_BLUE_LIGHT))
    }

    /** The room's lens; what [value] does not know is the guess. */
    fun lens(value: (String) -> String?): Lens = Lens(
        value(LEFT)?.toIntOrNull()?.coerceIn(-MAX_MM, MAX_MM) ?: DEFAULT_LEFT,
        value(RIGHT)?.toIntOrNull()?.coerceIn(-MAX_MM, MAX_MM) ?: DEFAULT_RIGHT,
        value(GREEN)?.toIntOrNull()?.coerceIn(-MAX_MM, MAX_MM) ?: DEFAULT_GREEN,
    )

    /**
     * How much each primary counts when the eyes fuse two of them into one depth: by how bright it
     * looks. Blue counts little, so a little green pulls a blue thing a long way forward.
     */
    private const val W_RED = 0.30
    private const val W_GREEN = 0.59
    private const val W_BLUE = 0.11
    private const val GAMMA = 2.2

    /**
     * The colour for depth [t] (0 = far, 1 = near) as red, green, blue in 0..1, for a projector
     * whose green sits at [green] on the ramp ([Lens.greenPlace]).
     *
     * A projector has three colours of light, each at its own depth: blue 0, green [green], red 1.
     * Anything between two of them is a mix, which the eyes put at the middle of the two weighted
     * by brightness. The mix is chosen so that equal steps of [t] are equal steps of depth; one of
     * the two is always at full, so the colours stay saturated. Never red with blue (they are the
     * farthest apart and tear), never all three (white has no depth of its own).
     */
    fun rgb(t: Double, green: Double = GREEN_PLACE): FloatArray {
        val g = green.coerceIn(0.1, 0.9)
        val x = t.coerceIn(0.0, 1.0)
        return if (x <= g) {
            val m = mix(x / g, W_BLUE, W_GREEN)
            floatArrayOf(0f, m[1], m[0])
        } else {
            val m = mix((x - g) / (1 - g), W_GREEN, W_RED)
            floatArrayOf(m[1], m[0], 0f)
        }
    }

    /** [rgb] as an opaque ARGB colour. */
    fun argb(t: Double, green: Double = GREEN_PLACE): Int {
        val c = rgb(t, green)
        return (0xFF shl 24) or (Math.round(c[0] * 255) shl 16) or (Math.round(c[1] * 255) shl 8) or Math.round(c[2] * 255)
    }

    /**
     * The levels (0..1, as sent to the panel) of a far light weighing [wFar] and a near one
     * weighing [wNear] whose mix is seen [u] of the way from the far one to the near one.
     */
    private fun mix(u: Double, wFar: Double, wNear: Double): FloatArray {
        if (u <= 0.0) return floatArrayOf(1f, 0f)
        if (u >= 1.0) return floatArrayOf(0f, 1f)
        // light of the near one for each unit of the far one
        val r = u / (1 - u) * wFar / wNear
        val far = if (r <= 1) 1.0 else 1 / r
        val near = if (r <= 1) r else 1.0
        return floatArrayOf(far.pow(1 / GAMMA).toFloat(), near.pow(1 / GAMMA).toFloat())
    }

    /** The depth [rgb] is seen at, by the same rule: the inverse of the ramp, and what a test checks it against. */
    fun place(rgb: FloatArray, green: Double = GREEN_PLACE): Double {
        val g = green.coerceIn(0.1, 0.9)
        val r = W_RED * rgb[0].toDouble().pow(GAMMA)
        val gr = W_GREEN * rgb[1].toDouble().pow(GAMMA)
        val b = W_BLUE * rgb[2].toDouble().pow(GAMMA)
        val sum = r + gr + b
        return if (sum <= 0.0) 0.0 else (r * 1.0 + gr * g) / sum
    }
}
