package io.github.bogdanr.polyorama.core.flora

/**
 * What grows in the Jungle: the `mix` setting, "Plants" on the wall (plan flora-jungle v4, J8).
 *
 * One list holds both the mix and the single kinds. Before J8 a mix and a separate "one species"
 * setting said the same thing and one of them was always ignored (owner, 2026-11-06). The amount
 * of plants is the other setting ([FloraScene.layout]), so every entry here shows on the wall at
 * every amount.
 *
 * The setting stores an index into [PRESETS]. The order keeps the pre-J8 indices on their nearest
 * entry: jungle, aroids -> alocasia (an aroid), palms, understory -> ferns. New entries go last.
 */
object FloraMix {
    /** Option id to the species it grows; repeats weight a species within a mix. */
    val PRESETS: List<Pair<String, List<String>>> = listOf(
        "jungle" to listOf("alocasia", "alocasia", "banana", "schefflera", "palm"),
        "alocasia" to listOf("alocasia"),
        "palms" to listOf("palm"),
        "ferns" to listOf("fern_male"),
        "banana" to listOf("banana"),
        "schefflera" to listOf("schefflera"),
        // The Forest by day (J12, owner 2026-11-06): a Carpathian spruce forest in daylight. Its
        // floor plants; the trees and the ground cover are its [Stand].
        "forest_day" to listOf("boulder", "boulder", "stone", "stump", "spruce_young", "spruce_young"),
    )

    /** The setting's option names, in order. */
    val OPTIONS: List<String> get() = PRESETS.map { it.first }

    /** Species for an option index; an unknown index is the jungle mix, never nothing. */
    fun of(index: Int): List<String> = (PRESETS.getOrNull(index) ?: PRESETS[0]).second

    /** The surroundings of an option index: the forest's own, or the jungle's for every other. */
    fun stand(index: Int): Stand = if (PRESETS.getOrNull(index)?.first == "forest_day") FOREST else JUNGLE

    /**
     * The [FloraCatalog] packs option [index] draws from: its species, its stand's trees and
     * ground cover, and the floor texture by day (J13: what a wall downloads before showing it).
     */
    fun packs(index: Int): Set<String> {
        val stand = stand(index)
        return (of(index) + stand.trees + stand.ground).toSet() + (if (stand.day) setOf(FloraCatalog.FLOOR) else emptySet())
    }

    /**
     * Things that do not move in the wind or under a hand (owner: "rocks don't move in the wind").
     * A mushroom is stiff too.
     */
    val RIGID: Set<String> = setOf("boulder", "stone", "stump", "agaric")

    /** The jungle's surroundings: exactly the constants every jungle entry used up to J9. */
    val JUNGLE = Stand(
        trees = listOf("palm", "canopy", "trunk"),
        ground = listOf("fern_male"),
    )

    /**
     * The Forest by day: mature spruces and firs with a pine and a birch, close together (a stand
     * is mostly trunks), bracken, polypody and fly agaric on a moss floor. Seen standing among
     * the trees: the near trunks leave the top of the wall, the far ones fade into the bright
     * haze of a forest by day.
     */
    val FOREST = Stand(
        trees = listOf("spruce", "spruce", "spruce", "spruce", "fir", "pine", "birch"),
        ground = listOf("bracken", "bracken", "polypody", "fern_male", "agaric"),
        count = 40, fewCount = 0, treesPerMain = 4.5f, treeM = 4f, farM = 34f, mist = 2.5f,
        horizon = 0.62f, fovDeg = 70f, maxLive = 52, maxFootM = 3f, soloTrees = true, day = true,
    )
}

/**
 * Where a mix grows (plan flora-jungle v4, J12): the trees behind it, the ground cover, how many
 * plants and how the wall sees them. The defaults are the jungle's.
 *
 * - [count] main plants around the room at Amount `forest`; [fewCount] at `few` (0 = about four
 *   a wall for the lens); [treesPerMain] back-layer trees per main plant, from [treeM] to [farM].
 * - [mist] stretches the depth scale ([FloraScene.view]); [horizon] is where the horizon sits
 *   (0 top .. 1 bottom); [fovDeg] the lens; [maxLive] the most sprites a wall draws.
 * - [maxFootM] caps the ground one plant keeps to itself (a spruce's crown is wide, its trunk
 *   is not); [soloTrees]: Amount `one` may show one of the trees too.
 * - [day]: drawn by daylight (sky, sunlit moss and sun patches) instead of the night rig.
 */
data class Stand(
    val trees: List<String>,
    val ground: List<String>,
    val count: Int = 90,
    val fewCount: Int = 25,
    val treesPerMain: Float = 0.2f,
    val treeM: Float = FloraScene.TREE_M,
    val farM: Float = FloraScene.FAR_M,
    val mist: Float = 1f,
    val horizon: Float = FloraScene.HORIZON,
    val fovDeg: Float = FloraScene.FOV_DEG,
    val maxLive: Int = FloraScene.MAX_LIVE,
    val maxFootM: Float = Float.MAX_VALUE,
    val soloTrees: Boolean = false,
    val day: Boolean = false,
)
