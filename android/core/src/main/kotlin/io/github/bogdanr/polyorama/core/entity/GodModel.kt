package io.github.bogdanr.polyorama.core.entity

import io.github.bogdanr.polyorama.core.mood.MiniJson
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A drawn god's rigged model, pack v2 (`tools/entity/pack_model.py`, plan entity-v1 E5b): the mesh
 * at rest (several parts in one vertex array, up to 4 bones per vertex), the node hierarchy with
 * its animation as local TRS tracks (the app poses it itself: [Rig]), orbs (small meshes drawn as
 * crisp lights) and its textures (JPEG/PNG bytes, decoded by the app). The GPU skins it, so the
 * vertex arrays are uploaded once. Parsed from bytes; pure, so host tests run the wall's code.
 */
class GodModel(private val bytes: ByteArray) {
    val vertices: Int
    val triangles: Int
    val nodes: Int
    val bones: Int
    val channels: Int
    val frames: Int
    val fps: Double
    val duration: Double
    val orbs: Int
    val index32: Boolean
    /** Painted (its texture is its light), not lit by the studio. */
    val unlit: Boolean
    val lo = DoubleArray(3)
    val hi = DoubleArray(3)
    val parts: List<String>
    val nodeNames: List<String>
    val credit: String
    val pos: FloatArray
    val nrm: FloatArray
    /** xyz + handedness; all zero when the model has no tangents. */
    val tan: FloatArray
    val uv: FloatArray
    /** Bone indices, u16 (read with `and 0xffff`). */
    val jnt: ShortArray
    val wgt: FloatArray
    val part: ByteArray
    /** Triangles: [tri16] or [tri32] by [index32]. */
    val tri16: ShortArray?
    val tri32: IntArray?
    /** Each node's parent (-1: a root); parents come before their children. */
    val parent: IntArray
    /** Each node at rest: t xyz, q xyzw, s xyz. */
    val rest: FloatArray
    val boneNode: IntArray
    /** Each bone's inverse bind matrix, 3x4 row major. */
    val ibm: FloatArray
    /** Per node: bit 0 translation, 1 rotation, 2 scale animated. */
    val track: ByteArray
    /** frames x [channels]: the animated components, node by node. */
    val frameData: FloatArray
    /** orbs x 8: node, centre xyz (in the node), radius, r g b. */
    val orb: FloatArray
    class Texture(val kind: String, val w: Int, val h: Int, val format: String, val offset: Int, val size: Int)
    val textures: List<Texture>

    init {
        require(bytes.size > 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "PGOD") { "not a god pack" }
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        b.position(4)
        val version = b.int; require(version == 2) { "pack version $version" }
        val hl = b.int
        val h = MiniJson.obj(String(bytes, 12, hl, Charsets.UTF_8))
        fun n(k: String) = (h[k] as? Double) ?: error("pack header: $k")
        vertices = n("vertices").toInt(); triangles = n("triangles").toInt(); nodes = n("nodes").toInt()
        bones = n("bones").toInt(); channels = n("channels").toInt(); frames = n("frames").toInt()
        fps = n("fps"); duration = n("duration"); orbs = n("orbs").toInt()
        index32 = h["index32"] == true; unlit = h["unlit"] == true
        @Suppress("UNCHECKED_CAST")
        (h["bounds"] as List<List<Double>>).let { for (i in 0..2) { lo[i] = it[0][i]; hi[i] = it[1][i] } }
        parts = (h["parts"] as? List<*>)?.map { it.toString() } ?: emptyList()
        nodeNames = (h["node_names"] as? List<*>)?.map { it.toString() } ?: emptyList()
        credit = h["credit"] as? String ?: ""
        var o = 12 + hl
        fun floats(c: Int): FloatArray { val a = FloatArray(c); b.position(o); b.asFloatBuffer().get(a); o += (c * 4 + 3) / 4 * 4; return a }
        fun shorts(c: Int): ShortArray { val a = ShortArray(c); b.position(o); b.asShortBuffer().get(a); o += (c * 2 + 3) / 4 * 4; return a }
        fun ints(c: Int): IntArray { val a = IntArray(c); b.position(o); b.asIntBuffer().get(a); o += c * 4; return a }
        fun raw(c: Int): ByteArray { val a = ByteArray(c); b.position(o); b.get(a); o += (c + 3) / 4 * 4; return a }
        pos = floats(vertices * 3); nrm = floats(vertices * 3); tan = floats(vertices * 4); uv = floats(vertices * 2)
        jnt = shorts(vertices * 4); wgt = floats(vertices * 4); part = raw(vertices)
        if (index32) { tri32 = ints(triangles * 3); tri16 = null } else { tri16 = shorts(triangles * 3); tri32 = null }
        parent = ints(nodes); rest = floats(nodes * 10)
        boneNode = ints(bones); ibm = floats(bones * 12)
        track = raw(nodes); frameData = floats(frames * channels)
        orb = floats(orbs * 8)
        val tl = ArrayList<Texture>()
        (h["textures"] as? List<*>)?.forEach { t ->
            val m = t as Map<*, *>
            val size = (m["bytes"] as Double).toInt()
            tl.add(Texture(m["kind"].toString(), (m["w"] as Double).toInt(), (m["h"] as Double).toInt(), m["format"].toString(), o, size))
            o += (size + 3) / 4 * 4
        }
        textures = tl
        require(o <= bytes.size) { "pack truncated" }
        for (i in 0 until nodes) require(parent[i] < i) { "pack: node $i before its parent" }
    }

    /** A texture's encoded bytes ("base", "normal"), or null. */
    fun texture(kind: String): ByteArray? = textures.firstOrNull { it.kind == kind }?.let { bytes.copyOfRange(it.offset, it.offset + it.size) }

    /** The first node whose name contains [name] (case blind), or -1. */
    fun node(name: String): Int = nodeNames.indexOfFirst { it.contains(name, ignoreCase = true) }

    /** The part vertex [v] belongs to (an index into [parts]). */
    fun partOf(v: Int) = part[v].toInt() and 0xff

    val height get() = hi[1] - lo[1]
}
