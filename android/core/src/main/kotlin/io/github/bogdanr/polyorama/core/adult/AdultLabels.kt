package io.github.bogdanr.polyorama.core.adult

/**
 * What is 18+ (adult lock plan v3): any scene or mood, video clip, art pack or photo collection
 * can carry the label. While the section is locked a labelled item is left out of every list and
 * never starts or plays; while it is open it shows in its usual place with an 18+ badge.
 *
 * Keys: `scene:<id>` (built-in scenes and moods), `video:<file>`, `gallery:<slot>` (a photo
 * collection `c1..c8` or an art pack `a1..a32`; a pack keeps its slot for life). The built-in
 * adult scenes and the nudes pack ([BUILT_IN]) are always 18+ and can't be unlabelled.
 *
 * Process-wide like [io.github.bogdanr.polyorama.core.gallery.ArtShelf.filled]: the agent keeps
 * [keys] in step with the cluster document (`adult.labels`) and points [open] at its gate, so
 * core code (catalogue, menu, playlist) asks one place.
 */
object AdultLabels {
    /** Cluster document key of the label set ([encode]). */
    const val DOC_KEY = "adult.labels"

    val BUILT_IN: Set<String> = setOf("scene:embers", "scene:skin", "scene:crescendo",
        "gallery:a9") // Helmut Newton (Big Nudes), assets/gallery/09-*: a projector nobody has set up must not show it

    @Volatile var keys: Set<String> = emptySet()

    /** Whether the section is unlocked on this wall (the agent sets it to its [AdultGate]). */
    @Volatile var open: () -> Boolean = { false }

    fun scene(id: String) = "scene:$id"
    fun video(file: String) = "video:$file"
    fun gallery(slot: String) = "gallery:$slot"

    fun valid(key: String): Boolean {
        val i = key.indexOf(':')
        return i > 0 && key.substring(0, i) in KINDS && key.length - i - 1 in 1..120 && '|' !in key && key.none { it < ' ' }
    }

    fun labelled(key: String): Boolean = key in BUILT_IN || key in keys

    /** Labelled and the section is locked: leave it out, refuse it. */
    fun hidden(key: String): Boolean = labelled(key) && !open()

    fun sceneHidden(id: String) = hidden(scene(id))
    fun videoHidden(file: String) = hidden(video(file))
    fun galleryHidden(slot: String) = hidden(gallery(slot))

    /** `|`-separated, sorted: the same set always gives the same document value. */
    fun encode(set: Set<String>): String? = set.filter(::valid).filter { it !in BUILT_IN }.sorted().joinToString("|").ifEmpty { null }

    fun decode(text: String?): Set<String> =
        text.orEmpty().split('|').map { it.trim() }.filter { it.isNotEmpty() && valid(it) }.toSet()

    private val KINDS = setOf("scene", "video", "gallery")
}
