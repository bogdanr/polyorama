package io.github.bogdanr.polyorama.core.flora

/**
 * Which species a Flora scene draws (plan flora-jungle-night v3, S3).
 *
 * The setting stores an index into [PRESETS]; the custom entry means "use the cluster setting
 * `flora_jungle_mix`", which the caller resolves. A preset is only a list of species ids, so a
 * later scene (lush forest, a single-species tuning screen) reuses the same sprites without new
 * plant code.
 */
object FloraMix {
    /** Species that have sprites in the APK today (the single-species setting offers these). */
    val SHIPPED: List<String> = listOf("anthurium", "calathea", "philodendron", "pachira", "fern")

    /**
     * Species ids per preset, in the order the scene prefers them. The order is also the
     * setting's option order ([OPTIONS]), so the two can never drift apart.
     */
    val PRESETS: List<Pair<String, List<String>>> = listOf(
        // Pachira is a thin sapling at hero size and read as a weed in the jungle mix (2026-10-19);
        // it stays in the library for the tall/back layer and the later forest scene. Ferns are a
        // filler tier: as a hero one of the three slots became a small fern and the wall read as
        // one plant with a weed beside it (v3_8), so they only appear at the bases now.
        "jungle" to listOf("anthurium", "calathea", "philodendron"),
        "aroids" to listOf("anthurium", "calathea", "philodendron"),
        "palms" to listOf("pachira", "philodendron"),
        "understory" to listOf("fern", "calathea"),
        "every" to listOf("anthurium", "calathea", "philodendron", "pachira"),
        "custom" to emptyList(),
    )

    /** The setting's option names, in order. */
    val OPTIONS: List<String> get() = PRESETS.map { it.first }

    /** Index of the custom entry, where the caller substitutes the cluster setting. */
    val CUSTOM: Int get() = PRESETS.indexOfFirst { it.first == "custom" }

    /**
     * Species for a preset index, or null for "every species that has sprites" (also the answer
     * for custom when the caller has nothing better: the scene still shows a full jungle).
     */
    fun of(index: Int): List<String>? {
        val p = PRESETS.getOrNull(index) ?: PRESETS[0]
        return p.second.ifEmpty { null }
    }

    /** Parses a custom list such as `monstera:3,alocasia:2` into species ids, repeats included. */
    fun parse(text: String?): List<String> {
        if (text.isNullOrBlank()) return emptyList()
        val out = ArrayList<String>()
        for (part in text.split(',')) {
            val bits = part.trim().split(':')
            val id = bits[0].trim().lowercase()
            if (id.isEmpty()) continue
            val n = bits.getOrNull(1)?.trim()?.toIntOrNull() ?: 1
            repeat(n.coerceIn(1, 8)) { out += id }
        }
        return out
    }
}
