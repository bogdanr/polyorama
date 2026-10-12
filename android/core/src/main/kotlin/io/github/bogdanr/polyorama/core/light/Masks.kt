package io.github.bogdanr.polyorama.core.light

/**
 * A light mask (plan light-fixtures v3): an alpha/luminance field, white = full light, black =
 * none. The light's colour is applied at render time, so a mask carries no colour — that keeps it
 * small, fast and format-agnostic (the same trick as the launcher's grain, an ALPHA_8 bitmap).
 *
 *  - [Kind.PROCEDURAL]: drawn in GL, no asset, resolution-independent (glow, wash, beam, panel).
 *  - [Kind.IMAGE]: a PNG/WebP under the APK's `assets/`; the alpha channel is the mask (the
 *    luminance is used when the image is opaque). Any resolution: the loader downscales to the
 *    panel and letterboxes with black.
 *
 * Masks are contributable like scenes: one file + one manifest entry, discovered by every surface
 * (launcher, web UI, Home Assistant) with no UI code change.
 */
data class MaskDef(val id: String, val name: String, val kind: Kind, val asset: String = "") {
    enum class Kind { PROCEDURAL, IMAGE }

    init {
        require(id.isNotEmpty() && ' ' !in id && ',' !in id) { "mask id '$id'" }
        require(kind == Kind.PROCEDURAL || asset.isNotEmpty()) { "image mask $id needs an asset" }
    }
}

object Masks {
    const val DEFAULT = "glow"

    val GLOW = MaskDef("glow", "Glow", MaskDef.Kind.PROCEDURAL)
    val WASH = MaskDef("wash", "Wash", MaskDef.Kind.PROCEDURAL)
    val BEAM = MaskDef("beam", "Beam", MaskDef.Kind.PROCEDURAL)
    val PANEL = MaskDef("panel", "Panel", MaskDef.Kind.PROCEDURAL)

    /** Decorative: a honeycomb lattice, shipped as an alpha PNG (any resolution). */
    val HONEYCOMB = MaskDef("honeycomb", "Honeycomb", MaskDef.Kind.IMAGE, "masks/honeycomb.png")

    val all = listOf(GLOW, WASH, BEAM, PANEL, HONEYCOMB)

    fun byId(id: String): MaskDef? = all.firstOrNull { it.id == id }

    /** The mask [dir] steps after [id], wrapping around (unknown id: the first). */
    fun step(id: String, dir: Int): MaskDef {
        val i = all.indexOfFirst { it.id == id }
        if (i < 0) return all.first()
        return all[Math.floorMod(i + dir, all.size)]
    }
}
