package io.github.bogdanr.polyorama.core.snowglobe

import io.github.bogdanr.polyorama.core.mood.MiniJson

/**
 * The Snow Globe's pictures on the Polyorama bucket (plan snow-globe v1, SG3): `snowglobe/catalog.json`,
 * written by `tools/snowglobe/publish.py`. Nothing is in the APK: a wall fetches the plates of its own side
 * first, the figures of the next moment after, the rest when idle; the scene plays from the first second
 * with whatever is here (the sky and the snow need nothing) and takes in each picture as it lands.
 *
 *     {"format": "polyorama.snowglobe", "version": 1, "id": "<12 hex>",
 *      "plates": [{"id": "christmas_front", "side": "front", "occasion": "christmas", "w": 9536, "h": 2688,
 *                  "horizon": 0.73, "band": [0.12, 0.9], "groups": 165, "advent": [[12], [40, 41], ...],
 *                  "preview": "<pack>", "full": "<pack>"}],
 *      "sprites": [{"id": "sleigh", "pack": "<pack>", "file": "sleigh.webp", "frames": 16, "cols": 4,
 *                   "fps": 12, "w": 512, "h": 256, "ax": 0.5, "ay": 0.5, "glow": [[0.23, 0.55]]}],
 *      "packs": [{"id": "<pack>", "path": "packs/<id>/<hash>/", "version": "<hash>",
 *                 "files": [{"name", "size", "sha256"}]}]}
 *
 * A plate is one side of the square (front, right, back, left) for one occasion: a wide photograph of the
 * village at night with a black sky. Its preview pack holds [PREVIEW] and [PREVIEW_LIGHTS] (about 1600 px
 * wide: the first seconds); the full pack [COLOR] (moonlight only, the lights off), [LIGHTS] (what the lights
 * add, so they can come on one by one), [DEPTH] (near = white) and [IDS] (which light a pixel belongs to).
 * [band] is the part of the plate's height that must stay visible on a wall (the tree's star to the snow in
 * front); [horizon] where the eye level is.
 */
data class GlobeCatalog(val id: String, val plates: List<Plate>, val sprites: List<SpriteSheet>, val packs: List<Pack>) {
    data class File(val name: String, val size: Long, val sha256: String)

    data class Pack(val id: String, val path: String, val version: String, val files: List<File>) {
        val bytes: Long get() = files.sumOf { it.size }
    }

    data class Plate(
        val id: String, val side: String, val occasion: String, val w: Int, val h: Int,
        val horizon: Double, val band0: Double, val band1: Double, val preview: String, val full: String,
        /** How many light groups [IDS] numbers (1..groups, left to right). */
        val groups: Int = 1,
        /** The Advent windows (light groups) in the order they open, Dec 1 first; empty = none on this plate. */
        val advent: List<List<Int>> = emptyList(),
        /** Where the village meets the sky (fraction of the height): fireworks and the sleigh stay above it. */
        val skyline: Double = 0.25,
        /** The people of this side (skaters on the pond, carolers at a door), placed on the painting. */
        val figures: List<Figure> = emptyList(),
        /** The lit windows, left to right ([WindowLife]: someone passing behind the curtain, a TV, a candle). */
        val windows: List<Window> = emptyList(),
        /**
         * How many bulbs [BULBS] lists (tools/snowglobe/lights.py): the string lights and the tree's, drawn by the wall
         * as lights of their own over [LIGHTS] (which then has none painted in) and [GLOW] (the light they throw).
         */
        val bulbs: Int = 0,
        /** Where [GLOW] has anything: boxes (u0, v0, u1, v1 of the plate); the wall adds the glow only inside them. */
        val glow: List<DoubleArray> = emptyList(),
        /** Where the frozen pond's ice is (u0, v0, u1, v1; its shape is the ids' blue): it shimmers, the snow's glints stay off it. */
        val ice: DoubleArray? = null,
        /** Open flames (a bonfire's, a torch's): boxes (u0, v0, u1, v1); the wall makes them lick and flicker. */
        val flames: List<DoubleArray> = emptyList(),
    )

    /** A lit window: its box ([u0], [v0])..([u1], [v1]), 0..1 of the plate; [groups] its light's, empty = shared. */
    data class Window(val groups: List<Int>, val u0: Double, val v0: Double, val u1: Double, val v1: Double)

    /**
     * A figure on a plate: [sprite] stands with its feet at ([u], [v]) of the plate, [h] of the plate's height tall.
     * [kind] "skate": always there, gliding round an ellipse of radii [ru], [rv] about (u, v), [hBack] tall at its far
     * side, [speed] radians a second, starting [phase] (0..1) of the way round. "carol": only during
     * the carolers' moment, at one of the room's carol spots (the moment picks which).
     */
    data class Figure(
        val sprite: String, val kind: String, val u: Double, val v: Double, val h: Double,
        val ru: Double = 0.0, val rv: Double = 0.0, val hBack: Double = h, val speed: Double = 0.0, val phase: Double = 0.0,
    )

    data class SpriteSheet(
        val id: String, val pack: String, val file: String, val frames: Int, val cols: Int, val fps: Double,
        val w: Int, val h: Int, val ax: Double, val ay: Double,
        /** Lights in the figure (x, y pairs, 0..1 of a frame, y down): a warm halo flickers round each (a lantern). */
        val glow: List<Double> = emptyList(),
    )

    private val byId = packs.associateBy { it.id }

    fun pack(id: String): Pack? = byId[id]

    /** The plate for [side] and [occasion]; a missing New Year plate falls back to Christmas (same village). */
    fun plate(side: String, occasion: String): Plate? =
        plates.firstOrNull { it.side == side && it.occasion == occasion } ?: plates.firstOrNull { it.side == side }

    fun sprite(id: String): SpriteSheet? = sprites.firstOrNull { it.id == id }

    companion object {
        const val FORMAT = "polyorama.snowglobe"
        const val VERSION = 2
        const val PREVIEW = "preview.webp"
        const val PREVIEW_LIGHTS = "preview_lights.webp"
        const val COLOR = "color.webp"
        const val LIGHTS = "lights.webp"
        const val DEPTH = "depth.webp"
        const val IDS = "ids.png"
        const val GLOW = "glow.webp"
        const val BULBS = "bulbs.bin"
        /** [BULBS]: "SGB3", the count (u32 LE), then [BULB_FLOATS] float32 LE a bulb: u, v, r (plate widths), kind, a, b, c, seed,
         *  then its own colour as photographed (r, g, b, the largest 1) and how bright it is among its string's (about 1). */
        const val BULB_MAGIC = "SGB3"
        const val BULB_FLOATS = 12
        const val MAX_BULBS = 20000
        val EMPTY = GlobeCatalog("", emptyList(), emptyList(), emptyList())
        val SIDES = setOf("front", "right", "back", "left")
        private val ID = Regex("^[a-z][a-z0-9_]{1,47}$")
        private val NAME = Regex("^[a-z0-9_]+\\.(webp|png|jpg|bin)$")
        private val PATH = Regex("^[a-z0-9_/.-]{1,200}/$")
        private val SHA = Regex("^[0-9a-f]{64}$")

        private fun num(x: Any?): Double? = (x as? Number)?.toDouble()

        private val KINDS = setOf("skate", "carol", "prop", "lurk", "fire")

        private fun figure(m: Map<*, *>?): Figure? {
            m ?: return null
            val sprite = (m["sprite"] as? String)?.takeIf { ID.matches(it) } ?: return null
            val kind = (m["kind"] as? String)?.takeIf { it in KINDS } ?: return null
            val u = num(m["u"])?.coerceIn(0.0, 1.0) ?: return null
            val v = num(m["v"])?.coerceIn(0.0, 1.0) ?: return null
            val h = num(m["h"])?.coerceIn(0.005, 1.0) ?: return null
            return Figure(sprite, kind, u, v, h, num(m["ru"])?.coerceIn(0.0, 0.5) ?: 0.0, num(m["rv"])?.coerceIn(0.0, 0.5) ?: 0.0,
                num(m["h_back"])?.coerceIn(0.005, 1.0) ?: h, num(m["speed"])?.coerceIn(-2.0, 2.0) ?: 0.0,
                num(m["phase"])?.coerceIn(0.0, 1.0) ?: 0.0)
        }

        private fun window(m: Map<*, *>?): Window? {
            m ?: return null
            val b = (m["b"] as? List<*>)?.mapNotNull { num(it) }?.takeIf { it.size == 4 } ?: return null
            if (b.any { it < 0.0 || it > 1.0 } || b[2] <= b[0] || b[3] <= b[1]) return null
            val gs = (m["g"] as? List<*>).orEmpty().mapNotNull { num(it)?.toInt()?.takeIf { g -> g in 1..255 } }
            return Window(gs, b[0], b[1], b[2], b[3])
        }

        /** Parses a catalog; throws on a malformed one. A bad pack, plate or sprite is left out. */
        fun parse(json: String): GlobeCatalog {
            val o = MiniJson.obj(json)
            require(o["format"] == FORMAT) { "not a snow globe catalog" }
            val v = num(o["version"])?.toInt() ?: 0
            require(v in 1..VERSION) { "catalog version $v (this APK reads $VERSION)" }
            val packs = (o["packs"] as? List<*>).orEmpty().mapNotNull { x ->
                val m = x as? Map<*, *> ?: return@mapNotNull null
                val id = (m["id"] as? String)?.takeIf { ID.matches(it) } ?: return@mapNotNull null
                val path = (m["path"] as? String)?.takeIf { PATH.matches(it) && !it.contains("..") } ?: return@mapNotNull null
                val files = (m["files"] as? List<*>).orEmpty().mapNotNull { f ->
                    val fm = f as? Map<*, *> ?: return@mapNotNull null
                    val n = (fm["name"] as? String)?.takeIf { NAME.matches(it) } ?: return@mapNotNull null
                    val sz = num(fm["size"])?.toLong()?.takeIf { it in 1..40_000_000 } ?: return@mapNotNull null
                    val sha = (fm["sha256"] as? String)?.takeIf { SHA.matches(it) } ?: return@mapNotNull null
                    File(n, sz, sha)
                }
                if (files.isEmpty()) null else Pack(id, path, (m["version"] as? String).orEmpty().take(40), files)
            }.distinctBy { it.id }
            val ids = packs.map { it.id }.toSet()
            val plates = (o["plates"] as? List<*>).orEmpty().mapNotNull { x ->
                val m = x as? Map<*, *> ?: return@mapNotNull null
                val id = (m["id"] as? String)?.takeIf { ID.matches(it) } ?: return@mapNotNull null
                val side = (m["side"] as? String)?.takeIf { it in SIDES } ?: return@mapNotNull null
                val occ = (m["occasion"] as? String)?.takeIf { it in SnowGlobe.Occasion.values().map { o -> o.key } } ?: return@mapNotNull null
                val w = num(m["w"])?.toInt()?.takeIf { it in 16..32768 } ?: return@mapNotNull null
                val h = num(m["h"])?.toInt()?.takeIf { it in 16..16384 } ?: return@mapNotNull null
                val band = (m["band"] as? List<*>)?.mapNotNull { num(it) }
                val b0 = band?.getOrNull(0)?.coerceIn(0.0, 1.0) ?: 0.0
                val b1 = band?.getOrNull(1)?.coerceIn(b0, 1.0) ?: 1.0
                val preview = (m["preview"] as? String)?.takeIf { it in ids } ?: return@mapNotNull null
                val full = (m["full"] as? String)?.takeIf { it in ids } ?: return@mapNotNull null
                Plate(id, side, occ, w, h, num(m["horizon"])?.coerceIn(0.0, 1.0) ?: 0.7, b0, b1, preview, full,
                    num(m["groups"])?.toInt()?.coerceIn(1, 255) ?: 1,
                    // One entry a window, in the order they open: its light groups (a bare number: one group).
                    (m["advent"] as? List<*>).orEmpty().mapNotNull { e ->
                        val gs = ((e as? List<*>) ?: listOf(e)).mapNotNull { num(it)?.toInt()?.takeIf { g -> g in 1..255 } }
                        gs.takeIf { it.isNotEmpty() }
                    }.take(SnowGlobe.ADVENT),
                    num(m["skyline"])?.coerceIn(0.05, 0.9) ?: 0.25,
                    (m["figures"] as? List<*>).orEmpty().take(16).mapNotNull { f -> figure(f as? Map<*, *>) },
                    (m["windows"] as? List<*>).orEmpty().take(64).mapNotNull { e -> window(e as? Map<*, *>) },
                    num(m["bulbs"])?.toInt()?.coerceIn(0, MAX_BULBS) ?: 0,
                    (m["glow"] as? List<*>).orEmpty().take(24).mapNotNull { e ->
                        (e as? List<*>)?.mapNotNull { num(it)?.coerceIn(0.0, 1.0) }?.takeIf { it.size == 4 && it[2] > it[0] && it[3] > it[1] }?.toDoubleArray()
                    },
                    (m["ice"] as? List<*>)?.mapNotNull { num(it)?.coerceIn(0.0, 1.0) }?.takeIf { it.size == 4 && it[2] > it[0] && it[3] > it[1] }?.toDoubleArray(),
                    (m["flames"] as? List<*>).orEmpty().take(12).mapNotNull { e ->
                        (e as? List<*>)?.mapNotNull { num(it)?.coerceIn(0.0, 1.0) }?.takeIf { it.size == 4 && it[2] > it[0] && it[3] > it[1] }?.toDoubleArray()
                    })
            }.distinctBy { it.id }
            val sprites = (o["sprites"] as? List<*>).orEmpty().mapNotNull { x ->
                val m = x as? Map<*, *> ?: return@mapNotNull null
                val id = (m["id"] as? String)?.takeIf { ID.matches(it) } ?: return@mapNotNull null
                val pack = (m["pack"] as? String)?.takeIf { it in ids } ?: return@mapNotNull null
                val file = (m["file"] as? String)?.takeIf { NAME.matches(it) } ?: return@mapNotNull null
                if (packs.first { it.id == pack }.files.none { it.name == file }) return@mapNotNull null
                SpriteSheet(id, pack, file,
                    num(m["frames"])?.toInt()?.coerceIn(1, 256) ?: 1, num(m["cols"])?.toInt()?.coerceIn(1, 64) ?: 1,
                    num(m["fps"])?.coerceIn(0.0, 60.0) ?: 12.0,
                    num(m["w"])?.toInt()?.coerceIn(1, 8192) ?: 1, num(m["h"])?.toInt()?.coerceIn(1, 8192) ?: 1,
                    num(m["ax"])?.coerceIn(0.0, 1.0) ?: 0.5, num(m["ay"])?.coerceIn(0.0, 1.0) ?: 0.5,
                    (m["glow"] as? List<*>).orEmpty().take(8).mapNotNull { g ->
                        val xy = (g as? List<*>)?.mapNotNull { num(it) }
                        if (xy == null || xy.size != 2) null else xy.map { it.coerceIn(0.0, 1.0) }
                    }.flatten())
            }.distinctBy { it.id }
            return GlobeCatalog((o["id"] as? String).orEmpty().take(40), plates, sprites, packs)
        }
    }
}
