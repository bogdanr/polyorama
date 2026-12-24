package io.github.bogdanr.polyorama.core.scene.varmints

import kotlin.math.hypot

/**
 * One strip of a creature's picture: laid straight in the atlas (head end or joint first), drawn along [px],[py]. A leg's
 * bone has two points and stays stiff; a tail, a feeler or a body has more and bends.
 *
 * Creature space is metres, x forward, y to its left (seen from above) or up (seen from the side; 0 = the ground), the
 * origin where it turns.
 */
class Part(
    val name: String,
    /** Drawn low to high. */
    val z: Int,
    /** Light on it (a leg on the far side is darker). */
    val shade: Float,
    /** Uses another part's strip, the other way up. */
    val mirror: Boolean,
    /** The strip in the atlas, texels. */
    val u: Int, val v: Int, val uw: Int, val vh: Int,
    /** How far the strip goes on past its first and last point, and its half width, metres. */
    val capA: Float, val capB: Float, val hw: Float,
    /** Half width of what is really drawn in it (the strip has clear borders): thin parts are kept visible by this. */
    val ink: Float,
    val px: FloatArray, val py: FloatArray,
) {
    val n get() = px.size
    val len: Float = (1 until px.size).fold(0f) { a, i -> a + hypot(px[i] - px[i - 1], py[i] - py[i - 1]) }
}

/** Several bones from a joint on the body to a foot (or a claw). */
class Limb(val name: String, val bones: IntArray, /** Joints, hip first, foot last. */ val jx: FloatArray, val jy: FloatArray) {
    /** Which leg of its side counted from the front (0..), which side (+1 left / near, -1 right / far). */
    val row: Int = name.last { it.isDigit() }.digitToInt() - 1 + 10 * (name.filter { it.isDigit() }.dropLast(1).toIntOrNull() ?: 0)
    val side: Int = if (name.substringAfter('.').firstOrNull() in setOf('l', 'n')) 1 else -1
    /** A leg steps; an arm (a claw, a mantis' grasping leg) is only held and moved a little. */
    val steps: Boolean = name.startsWith("leg")
}

/**
 * A creature cut into parts, as `tools/varmints/cut.py` writes it (`assets/varmints/<id>.rig`, plain text):
 *
 * ```
 * species cockroach
 * view top | side
 * atlas cockroach.webp 256 192
 * k <key> <number>                      how it moves (see Gait and Critter for the keys and their defaults)
 * p <name> <z> <shade> <mirror 0|1> <u> <v> <w> <h> <capA> <capB> <hw> <ink> <x y> <x y> ...
 * ```
 * Names: `body` (front to back), `head` (neck first), `tail`, `ant.l`, `ant.r`, `wing.l1`.., `leg.<l|r|n|f><row>.<bone>`,
 * `arm.<l|r>1.<bone>`; `h:` before a name = it sits on the head, not on the body.
 */
class Rig(
    val species: String, val side: Boolean, val atlas: String, val atlasW: Int, val atlasH: Int,
    val parts: List<Part>, private val keys: Map<String, Double>,
) {
    val body: Part = parts.first { it.name == "body" }
    val limbs: List<Limb> = parts.indices.filter { limbOf(parts[it].name) != null }.groupBy { limbOf(parts[it].name)!! }.map { (n, ix) ->
        val b = ix.sortedBy { parts[it].name.substringAfterLast('.').toInt() }
        Limb(n.removePrefix(ON_HEAD), b.toIntArray(),
            FloatArray(b.size + 1) { k -> if (k == 0) parts[b[0]].px[0] else parts[b[k - 1]].px.last() },
            FloatArray(b.size + 1) { k -> if (k == 0) parts[b[0]].py[0] else parts[b[k - 1]].py.last() })
    }
    /** Nose to tail, metres (feelers left out). */
    val length: Double = run {
        var lo = 1e9f; var hi = -1e9f
        for (p in parts) if (!p.name.removePrefix(ON_HEAD).startsWith("ant")) for (x in p.px) { lo = minOf(lo, x); hi = maxOf(hi, x) }
        (hi - lo).toDouble()
    }
    /** Half the space it takes up whichever way it faces, metres: where it may stop without being cut by an edge. */
    val reach: Double = parts.maxOf { p -> p.px.indices.maxOf { hypot(p.px[it], if (side) 0f else p.py[it]) } }.toDouble()

    fun k(key: String, default: Double): Double = keys[key] ?: default

    companion object {
        const val ON_HEAD = "h:"
        private fun limbOf(name: String): String? =
            if (name.removePrefix(ON_HEAD).let { it.startsWith("leg.") || it.startsWith("arm.") }) name.substringBeforeLast('.') else null

        /** Throws [IllegalArgumentException] on a line it cannot read: a broken rig is left out, the others stay. */
        fun parse(text: String): Rig {
            var species = ""; var side = false; var atlas = ""; var w = 0; var h = 0
            val parts = ArrayList<Part>(); val keys = HashMap<String, Double>()
            text.lineSequence().forEachIndexed { i, raw ->
                val line = raw.substringBefore('#').trim()
                if (line.isEmpty()) return@forEachIndexed
                val t = line.split(' ').filter { it.isNotEmpty() }
                try {
                    when (t[0]) {
                        "species" -> species = t[1]
                        "view" -> side = t[1] == "side"
                        "atlas" -> { atlas = t[1]; w = t[2].toInt(); h = t[3].toInt() }
                        "k" -> keys[t[1]] = t[2].toDouble()
                        "p" -> {
                            val c = t.drop(13).map { it.toFloat() }
                            require(c.size >= 4 && c.size % 2 == 0) { "points" }
                            parts += Part(t[1], t[2].toInt(), t[3].toFloat(), t[4] == "1", t[5].toInt(), t[6].toInt(), t[7].toInt(), t[8].toInt(),
                                t[9].toFloat(), t[10].toFloat(), t[11].toFloat(), t[12].toFloat(),
                                FloatArray(c.size / 2) { c[2 * it] }, FloatArray(c.size / 2) { c[2 * it + 1] })
                        }
                        else -> throw IllegalArgumentException("?")
                    }
                } catch (e: RuntimeException) { throw IllegalArgumentException("line ${i + 1}: $raw (${e.message})") }
            }
            require(species.isNotEmpty() && atlas.isNotEmpty() && w > 0 && h > 0) { "species or atlas missing" }
            require(parts.any { it.name == "body" }) { "no body" }
            return Rig(species, side, atlas, w, h, parts.sortedBy { it.z }, keys)
        }
    }
}
