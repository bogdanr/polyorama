package io.github.bogdanr.polyorama.core.entity

/**
 * Who appears when the entity is summoned (plan entity-v1, E5), the setting `entity_avatar`. All
 * move with the same [EntityMotion]; each draws it its own way:
 * - [MERCURY]: the chrome ring of Unwind, droplets coalescing into it;
 * - [RED_EYE]: a machine eye, a red core behind black glass in a brushed-steel bezel; it wakes as the
 *   core lights, its hot spot turns toward whoever speaks, it flares with its own voice;
 * - [ABYSS]: a bioluminescent jellyfish rising from the deep; its bell beats with each syllable, its
 *   lights answer your voice, it sinks away when dismissed;
 * - [ETERNAL]: a four-armed being of painted light building a galaxy, its nine eyes its voice;
 * - [VISITOR]: a grey alien that walks out of the dark, stops and looks at you.
 * The model gods ([ETERNAL], [VISITOR], and [ABYSS]'s squid) need their pack downloaded first.
 */
enum class EntityAvatar(val id: String, val pack: String? = null) {
    MERCURY("mercury"), RED_EYE("red_eye"), ABYSS("abyss", "firefly"), ETERNAL("eternal", "eternal"), VISITOR("visitor", "visitor");

    companion object {
        val ids = entries.map { it.id }
        fun of(id: String?): EntityAvatar = entries.firstOrNull { it.id == id } ?: MERCURY
    }
}
