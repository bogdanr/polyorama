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
        // The Forest by day (J12, owner 2026-11-06; J14/J15 after the owner's photo): an old spruce
        // stand against a low sun, rendered offline as a panorama ([ForestDay]); no sprites.
        "forest_day" to emptyList(),
    )

    /** The setting's option names, in order. */
    val OPTIONS: List<String> get() = PRESETS.map { it.first }

    /** Species for an option index; an unknown index is the jungle mix, never nothing. */
    fun of(index: Int): List<String> = (PRESETS.getOrNull(index) ?: PRESETS[0]).second

    /** The surroundings of an option index: the forest's own, or the jungle's for every other. */
    fun stand(index: Int): Stand = if (PRESETS.getOrNull(index)?.first == "forest_day") FOREST else JUNGLE

    /**
     * The [FloraCatalog] packs option [index] draws from: its species, its stand's trees and
     * ground cover; by day only the panorama (J13: what a wall downloads before showing it).
     */
    fun packs(index: Int): Set<String> {
        val stand = stand(index)
        if (stand.day) return setOf(FloraCatalog.PANO)
        return (of(index) + stand.trees + stand.ground).toSet()
    }

    /** The jungle's surroundings: exactly the constants every jungle entry used up to J9. */
    val JUNGLE = Stand(
        trees = listOf("palm", "canopy", "trunk"),
        ground = listOf("fern_male"),
    )

    /** The Forest by day (J15): the offline panorama, shown by `ForestDayDraw`; it grows nothing itself. */
    val FOREST = Stand(trees = emptyList(), ground = emptyList(), day = true)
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
 * - [day]: the Forest by day, drawn by [ForestDay] / `ForestDayDraw` instead of the sprite layout.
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
