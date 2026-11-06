package io.github.bogdanr.polyorama.core.archeology

/**
 * Archaeology (plan archeology v1): museum scans of key artefacts, shown real size on the wall.
 *
 * Everything about the artefacts comes from the published [ArchCatalog] (`archeology/catalog.json`
 * on the Polyorama bucket); the agent keeps [catalog] current and downloads a pack the first time
 * its artefact is shown. The 3D scans are never in the APK or git (most are CC BY-NC(-SA)).
 *
 * The settings strip stores option indexes, so its options are fixed slots: `collection` = `all`
 * then `k1..k16`, `item` = `i1..i128`, each mapped to the catalog entry with that slot.
 */
object Artefacts {
    const val ALL = "all"
    const val COLLECTION_PREFIX = "k"
    const val ITEM_PREFIX = "i"

    val COLLECTION_SLOTS = (1..ArchCatalog.MAX_COLLECTION_SLOT).map { "$COLLECTION_PREFIX$it" }
    val ITEM_SLOTS = (1..ArchCatalog.MAX_ITEM_SLOT).map { "$ITEM_PREFIX$it" }

    /** The catalog in use (the agent replaces it when a newer one is published). */
    @Volatile var catalog: ArchCatalog = ArchCatalog.EMPTY

    /** Packs complete on this unit, by id (the agent keeps it current). */
    @Volatile var installed: Set<String> = emptySet()

    private fun slotNo(option: String, prefix: String): Int? =
        option.takeIf { it.startsWith(prefix) }?.drop(prefix.length)?.toIntOrNull()

    /** The artefact an `item` option names, or null for an empty slot. */
    fun itemOf(option: String): ArchCatalog.Item? = slotNo(option, ITEM_PREFIX)?.let { catalog.itemBySlot[it] }

    /** The collection id a `collection` option names: [ALL], an id, or null for an empty slot. */
    fun collectionOf(option: String): String? =
        if (option == ALL) ALL else slotNo(option, COLLECTION_PREFIX)?.let { catalog.collectionBySlot[it]?.id }

    fun inCollection(item: ArchCatalog.Item, collection: String?): Boolean =
        collection == ALL || (collection != null && collection in item.collections)

    /** The `item` options [collectionOption] shows, in slot order. */
    fun shown(collectionOption: String): List<String> {
        val c = collectionOf(collectionOption)
        return catalog.items.filter { inCollection(it, c) }.map { "$ITEM_PREFIX${it.slot}" }
    }

    /** Strip rule: a collection slot is skipped when the catalog has no artefact in it. */
    fun skipCollection(option: String): Boolean {
        val c = collectionOf(option) ?: return true
        return c != ALL && catalog.items.none { c in it.collections }
    }

    /** Strip rule: an item slot is skipped when empty or outside the chosen collection. */
    fun skipItem(option: String, collectionOption: String?): Boolean {
        val i = itemOf(option) ?: return true
        return collectionOption != null && !inCollection(i, collectionOf(collectionOption))
    }
}
