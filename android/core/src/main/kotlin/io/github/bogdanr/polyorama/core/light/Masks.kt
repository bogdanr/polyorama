package io.github.bogdanr.polyorama.core.light

/**
 * A light mask (plan light-fixtures v3): an alpha/luminance field, white = full light, black =
 * none. The light's colour is applied at render time, so a mask carries no colour — that keeps it
 * small, fast and format-agnostic (the same trick as the launcher's grain, an ALPHA_8 bitmap).
 *
 *  - [Kind.PROCEDURAL]: drawn in GL, no asset, resolution-independent (flood, wash, beam, panel).
 *  - [Kind.IMAGE]: a PNG/WebP under the APK's `assets/`; the alpha channel is the mask (the
 *    luminance is used when the image is opaque). Any resolution: the loader downscales to the
 *    panel and letterboxes with black.
 *  - [Kind.SHADER]: an animated light shape (plan light-shapes v2), a small GLSL file under
 *    `assets/shapes/` that follows the [ShapeLint] contract. [fps] is the rate it animates at.
 *
 * Masks are contributable like scenes: one file + one manifest entry, discovered by every surface
 * (launcher, web UI, Home Assistant) with no UI code change.
 */
data class MaskDef(
    val id: String,
    val name: String,
    val kind: Kind,
    val asset: String = "",
    /** Frames per second a [Kind.SHADER] shape animates at (static masks redraw only on change). */
    val fps: Int = 0,
    /** Who wrote it (a person, or the model that generated it): shown in the catalogue. */
    val author: String = "",
) {
    enum class Kind { PROCEDURAL, IMAGE, SHADER }

    init {
        require(id.isNotEmpty() && ' ' !in id && ',' !in id) { "mask id '$id'" }
        require(kind == Kind.PROCEDURAL || asset.isNotEmpty()) { "${kind.name.lowercase()} mask $id needs an asset" }
        require(kind != Kind.SHADER || fps in 1..30) { "shader mask $id needs fps 1..30" }
    }

    val animated: Boolean get() = kind == Kind.SHADER
}

object Masks {
    const val DEFAULT = "flood"

    /**
     * The room light (owner 2026-11-28: 'Un punct portocaliu face foarte puțină lumină ... 99% din ce
     * poate proiectorul să scoată pe perete și doar să facem un pic de softing la margini'): the whole
     * picture at full level, only a narrow band at its edges ([EDGE_KEY]) rolls off.
     */
    val FLOOD = MaskDef("flood", "Flood", MaskDef.Kind.PROCEDURAL)
    val WASH = MaskDef("wash", "Wash", MaskDef.Kind.PROCEDURAL)
    val PANEL = MaskDef("panel", "Panel", MaskDef.Kind.PROCEDURAL)

    private fun shape(id: String, name: String, fps: Int, author: String = "polyorama") =
        MaskDef(id, name, MaskDef.Kind.SHADER, "shapes/$id.glsl", fps, author)

    /** Animated shapes (plan light-shapes v2): calm ones first, then the spectacular ones. */
    val SHAPES = listOf(
        shape("breathe", "Breathe", 15),
        shape("drift", "Drift", 15),
        shape("aurora", "Aurora", 20),
        shape("rays", "Rays", 20),
        shape("leaves", "Leaves", 20),
        shape("fire", "Fire", 30),
        shape("lava", "Lava lamp", 20),
        shape("nebula", "Nebula", 15),
        shape("disco", "Disco", 20),
        shape("kaleido", "Kaleidoscope", 20),
        shape("glass", "Stained glass", 10),
        shape("fireflies", "Fireflies", 20),
        shape("warp", "Warp", 30),
        shape("crt", "CRT", 20),
    )

    val all = listOf(FLOOD, WASH, PANEL) + SHAPES

    /**
     * Retired ids still sent by older peers, presets and Home Assistant automations: "glow", the
     * small soft ellipse that was the default lamp (about a fifth of the light the panel can give),
     * and the shapes the owner found ugly (2026-11-28: 'beam, honeycomb, laser scan, caustics, candle').
     */
    private val RETIRED = listOf("glow", "beam", "honeycomb", "laser", "caustics", "candle").associateWith { DEFAULT }

    /** [id] with a retired mask replaced by its successor. */
    fun canonical(id: String): String = RETIRED[id] ?: id

    fun byId(id: String): MaskDef? = canonical(id).let { c -> all.firstOrNull { it.id == c } }

    /** The cluster setting for [FLOOD]'s soft edge: percent of the picture's shorter side. */
    const val EDGE_KEY = "light_edge"
    const val EDGE_DEFAULT = 3
    const val EDGE_MAX = 10

    /** The mask [dir] steps after [id], wrapping around (unknown id: the first). */
    fun step(id: String, dir: Int): MaskDef {
        val c = canonical(id)
        val i = all.indexOfFirst { it.id == c }
        if (i < 0) return all.first()
        return all[Math.floorMod(i + dir, all.size)]
    }
}
