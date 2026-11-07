package io.github.bogdanr.polyorama.core.entity

/**
 * What a drawn god adds to its body pass each frame (plan entity-v1, E5b): antialiased ribbons
 * (tentacles, arms) and crisp points (lights, marine snow), each [Layer] drawn [BACK] (before the
 * body, seen through it) or [FRONT] (after it). Design px from the stage centre, y down. Reused
 * frame after frame (no allocation). A ribbon is one triangle strip; ribbons are joined with
 * degenerate triangles, so a layer is one draw call.
 */
class AvatarGeometry(maxRibbonVerts: Int = 3200, maxPoints: Int = 256, maxMeshVerts: Int = 0, maxMeshTris: Int = 0, maxBones: Int = 0) {
    class Layer(maxRibbonVerts: Int, maxPoints: Int) {
        /** Per vertex: x, y, across (-1..1), half width px, along 0..1, brightness, kind. */
        val ribbon = FloatArray(maxRibbonVerts * RIBBON)
        var ribbonN = 0
        /** Per point: x, y, depth 0..1 (near 0), radius px, halo px, brightness, kind. */
        val points = FloatArray(maxPoints * POINT)
        var pointN = 0
        private var open = false

        fun clear() { ribbonN = 0; pointN = 0 }

        fun point(x: Float, y: Float, r: Float, halo: Float, b: Float, kind: Float, depth: Float = 0.5f) {
            if ((pointN + 1) * POINT > points.size) return
            val o = pointN * POINT
            points[o] = x; points[o + 1] = y; points[o + 2] = depth; points[o + 3] = r; points[o + 4] = halo; points[o + 5] = b; points[o + 6] = kind
            pointN++
        }

        /** Starts a ribbon (joined to the previous one by a degenerate pair). */
        fun begin() { open = ribbonN > 0 }

        /** Adds a node at ([x], [y]) whose ribbon runs along ([dx], [dy]) (unit), [hw] px either side. */
        fun node(x: Float, y: Float, dx: Float, dy: Float, hw: Float, along: Float, b: Float, kind: Float) {
            if ((ribbonN + 4) * RIBBON > ribbon.size) return
            // one px more than the ribbon, so the fragment can antialias its edge
            val e = hw + 1.2f
            val nx = -dy * e; val ny = dx * e
            // joining a new ribbon to the last one: its last vertex again, then this one twice; every
            // triangle in between has no area
            if (open) { repeatLast(); put(x + nx, y + ny, 1f, hw, along, b, kind); open = false }
            put(x + nx, y + ny, 1f, hw, along, b, kind)
            put(x - nx, y - ny, -1f, hw, along, b, kind)
        }

        private fun repeatLast() {
            // the degenerate join: repeat the previous ribbon's last vertex
            val o = (ribbonN - 1) * RIBBON
            System.arraycopy(ribbon, o, ribbon, ribbonN * RIBBON, RIBBON); ribbonN++
        }

        private fun put(x: Float, y: Float, across: Float, hw: Float, along: Float, b: Float, kind: Float) {
            val o = ribbonN * RIBBON
            ribbon[o] = x; ribbon[o + 1] = y; ribbon[o + 2] = across; ribbon[o + 3] = hw
            ribbon[o + 4] = along; ribbon[o + 5] = b; ribbon[o + 6] = kind
            ribbonN++
        }

        fun copyTo(o: Layer) {
            System.arraycopy(ribbon, 0, o.ribbon, 0, ribbonN * RIBBON); o.ribbonN = ribbonN
            System.arraycopy(points, 0, o.points, 0, pointN * POINT); o.pointN = pointN
        }
    }

    val back = Layer(maxRibbonVerts, maxPoints)
    val front = Layer(maxRibbonVerts, maxPoints)

    /**
     * A 3D body (a creature mesh), drawn between the back and front layers with a depth test:
     * per vertex x, y (design px), depth 0..1, facing (|normal.z| toward us), u, v, light; triangles.
     * Front points are depth-tested against it (a light on its far side is hidden).
     */
    class Mesh(maxVerts: Int, maxTris: Int) {
        val verts = FloatArray(maxVerts * MESH)
        var vertN = 0
        val tris = ShortArray(maxTris * 3)
        var triN = 0
        fun copyTo(o: Mesh) {
            System.arraycopy(verts, 0, o.verts, 0, vertN * MESH); o.vertN = vertN
            System.arraycopy(tris, 0, o.tris, 0, triN * 3); o.triN = triN
        }
    }
    val mesh = Mesh(maxMeshVerts, maxMeshTris)

    /**
     * A rigged body the GPU skins ([GodModel], uploaded once by the renderer): this frame's bone
     * matrices ([Rig.palette], 3x4 row major) and where the model stands: [place], model units to
     * the stage (design px from the stage centre, y down, z toward us; 3x4 row major), seen through
     * the stage's perspective camera ([AvatarLook] `uPersp`).
     */
    class Skin(maxBones: Int) {
        val palette = FloatArray(maxBones * 12)
        var boneN = 0
        val place = FloatArray(12)
        fun copyTo(o: Skin) {
            System.arraycopy(palette, 0, o.palette, 0, boneN * 12); o.boneN = boneN
            System.arraycopy(place, 0, o.place, 0, 12)
        }
    }
    val skin = Skin(maxBones)
    /** The body pass's box this frame, design px from the stage centre: x0, y0, x1, y1. */
    val box = FloatArray(4)

    fun clear() { back.clear(); front.clear(); mesh.vertN = 0; mesh.triN = 0 }

    fun copyTo(o: AvatarGeometry) { back.copyTo(o.back); front.copyTo(o.front); mesh.copyTo(o.mesh); skin.copyTo(o.skin); System.arraycopy(box, 0, o.box, 0, 4) }

    /** An empty geometry of the same capacities (the renderer's copy). */
    fun twin() = AvatarGeometry(back.ribbon.size / RIBBON, back.points.size / POINT, mesh.verts.size / MESH, mesh.tris.size / 3, skin.palette.size / 12)

    companion object {
        const val RIBBON = 7
        const val POINT = 7
        const val MESH = 7
        /** Kinds: what colour the shaders give them. */
        const val TENTACLE = 0f
        const val ARM = 1f
        const val SNOW = 2f
        const val LIGHT = 3f
        /** A star: warm white, crisp (the Eternal's). */
        const val STAR = 4f
    }
}
