package io.github.bogdanr.polyorama.core.entity

import kotlin.math.cos
import kotlin.math.sin

/**
 * What every rigged god shares (plan entity-v1, E5b; [EternalLook], [VisitorLook]): its [Rig], the
 * GPU-skinned body ([AvatarGeometry.skin]), where it stands on the stage ([place]) and the stage's
 * perspective camera ([project], the same as the skin shader's), and its extent over a pose.
 */
abstract class RigLook(final override val model: GodModel, extraPoints: Int) : AvatarLook {
    override val shader = ""
    override val needsDepth get() = true
    override val radius = 640f
    final override val geometry = AvatarGeometry(maxRibbonVerts = 8, maxPoints = model.orbs + extraPoints + 8, maxBones = model.bones)
    protected val rig = Rig(model)
    private val skinned = FloatArray(model.vertices * 3)

    /** The model's extent over [poses] (seconds into its animation): lo xyz, hi xyz, model units. */
    protected fun extent(poses: List<Double>, pose: (Double) -> Unit = { rig.sample(it) }): DoubleArray {
        val e = doubleArrayOf(1e9, 1e9, 1e9, -1e9, -1e9, -1e9)
        val pal = FloatArray(model.bones * 12)
        for (t in poses) {
            pose(t); rig.clearTurns(); rig.solve(); rig.palette(pal); rig.skin(pal, skinned)
            for (v in 0 until model.vertices) for (k in 0..2) {
                val x = skinned[3 * v + k].toDouble()
                if (x < e[k]) e[k] = x; if (x > e[3 + k]) e[3 + k] = x
            }
        }
        return e
    }

    /**
     * Stands the model on the stage: [s] px per model unit, turned by [yaw] about its vertical (0:
     * facing us; + turns its face toward the right of the wall), its point ([px], [py], [pz]) at
     * ([x], [y], [z]) on the stage. Into [AvatarGeometry.skin]'s place, and kept for [project].
     */
    protected fun place(s: Double, yaw: Double, px: Double, py: Double, pz: Double, x: Double, y: Double, z: Double) {
        val c = cos(yaw); val n = sin(yaw)
        val m = geometry.skin.place
        m[0] = (s * c).toFloat(); m[1] = 0f; m[2] = (s * n).toFloat(); m[3] = (x - s * (c * px + n * pz)).toFloat()
        m[4] = 0f; m[5] = (-s).toFloat(); m[6] = 0f; m[7] = (y + s * py).toFloat()
        m[8] = (-s * n).toFloat(); m[9] = 0f; m[10] = (s * c).toFloat(); m[11] = (z - s * (-n * px + c * pz)).toFloat()
    }

    protected var sx = 0f; protected var sy = 0f; protected var sd = 0f; protected var sk = 1f

    /** A model point through [place] and the camera: [sx], [sy] (design px from the centre), [sd] depth, [sk] its scale. */
    protected fun project(x: Float, y: Float, z: Float) {
        val m = geometry.skin.place
        val X = m[0] * x + m[1] * y + m[2] * z + m[3]
        val Y = m[4] * x + m[5] * y + m[6] * z + m[7]
        val Z = m[8] * x + m[9] * y + m[10] * z + m[11]
        sk = (PERSP / (PERSP - Z)).toFloat()
        sx = X * sk; sy = Y * sk
        sd = (0.5f - Z / 6000f).coerceIn(0.001f, 0.999f)
    }

    /** Poses the rig into the skin (after [Rig.sample]/[Rig.blend] and turns). */
    protected fun posed() {
        rig.solve(); rig.palette(geometry.skin.palette); geometry.skin.boneN = model.bones
    }

    /** Where [node] is on the wall this frame, design px from the stage centre (tests). */
    fun nodeOnWall(node: Int): FloatArray {
        val p = FloatArray(3); rig.at(node, 0f, 0f, 0f, p); project(p[0], p[1], p[2])
        return floatArrayOf(sx, sy)
    }

    /** Every vertex this frame on the stage, design px (tests: whole on the wall). */
    fun projected(out: FloatArray) {
        rig.skin(geometry.skin.palette, skinned)
        for (v in 0 until model.vertices) {
            project(skinned[3 * v], skinned[3 * v + 1], skinned[3 * v + 2])
            out[2 * v] = sx; out[2 * v + 1] = sy
        }
    }

    companion object {
        /** The stage camera's distance, design px (the skin shader's `uPersp`). */
        const val PERSP = 2200.0
        fun frac(x: Double) = x - kotlin.math.floor(x)
    }
}
