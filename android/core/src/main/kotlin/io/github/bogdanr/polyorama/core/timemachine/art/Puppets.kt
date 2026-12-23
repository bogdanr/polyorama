package io.github.bogdanr.polyorama.core.timemachine.art

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * The creatures of the time machine's worlds (plan time-machine v1): shadow puppets. Each is a few
 * stiff painted parts (a body, the links of a neck, a thigh…) and a rig that says where every part
 * is at a moment of its walk or flight; the wall paints the parts once into a sheet and then only
 * moves them. Silhouettes against the evening sky: no faces to get wrong, and a sauropod reads as
 * a sauropod from across the room.
 *
 * A puppet's own units: x forward (it faces +x), y up, the ground at y = 0, [height] tall.
 */
abstract class Puppet(val name: String) {
    /**
     * One stiff part, around its own pivot (0, 0), in puppet units, y up: its outline, and how it is
     * painted inside it ([look], in the same units, staying inside [shape]; none = white, which the
     * wall tints: a silhouette). A [light] part is light thrown on what is behind it (a fire's glow
     * on a tent, a lamp's pool): the wall adds it to the picture instead of covering with it, so it
     * can breathe with its flame ([Frame.fade]) without hiding anything.
     */
    class Part(val shape: Shape, val look: ((Painter) -> Unit)? = null, val light: Boolean = false) {
        /** left, bottom, right, top */
        val box: FloatArray = shape.bounds()
        /** Paints the part through [p] (puppet units, y up). */
        fun paint(p: Painter) { val l = look; if (l == null) p.fill(shape, Ink.Solid(-1)) else l(p) }
    }

    val parts = ArrayList<Part>()
    abstract val height: Double
    /** Puppet units walked in one cycle of [pose]'s phase (so feet do not slide). 0 = it flies. */
    open val stride: Double = 0.0
    /** Where in its cycle a walker can stand still, and how often that place comes round ([Halt]): one foot under the hip, the other beside it. */
    open val rest: Double get() = 0.31
    open val restStep: Double get() = 0.5

    protected fun part(s: Shape, look: ((Painter) -> Unit)? = null): Int { parts += Part(s, look); return parts.size - 1 }
    /** A part that is light ([Part.light]): added to the picture, never covering it. */
    protected fun light(s: Shape, look: (Painter) -> Unit): Int { parts += Part(s, look, light = true); return parts.size - 1 }

    /**
     * Where every part is: [phase] = cycles of its walk or wingbeat (it may be any number), [t] =
     * seconds, for what sways on its own; [mood] 0..1 = something the puppet does now and then (a
     * roar, a look around). Fills [out] back to front.
     */
    abstract fun pose(phase: Double, t: Double, mood: Double, out: Pose)

    /** A pose: for each part drawn, its index and where its pivot and axes are (a, b, c, d, tx, ty). */
    class Pose(max: Int = 96) {
        val part = IntArray(max)
        val m = FloatArray(max * 6)
        /** How much of each part is there, 0..1 ([Frame.fade]). */
        val k = FloatArray(max)
        var n = 0
        /** How its walk stands just now ([Halt]), set before [Puppet.pose] ([Actor.pose]); [clear] leaves it. */
        var stand = 0.0; var push = 0.0; var since = -1.0; var ready = 0.0
        /** This walk too, for one who goes along ([Puppet]s made of two). */
        fun like(o: Pose) { stand = o.stand; push = o.push; since = o.since; ready = o.ready }
        fun clear() { n = 0 }
        /** All of it turned about (0, 0) ([Actor.tilt]). */
        fun turn(r: Double) {
            val c = cos(r).toFloat(); val s = sin(r).toFloat()
            for (i in 0 until n) for (q in 0 until 3) { val o = i * 6 + q * 2; val x = m[o]; val y = m[o + 1]; m[o] = c * x - s * y; m[o + 1] = s * x + c * y }
        }
        fun add(p: Int, f: Frame) {
            if (n >= part.size) return
            part[n] = p
            val o = n * 6
            m[o] = f.a; m[o + 1] = f.b; m[o + 2] = f.c; m[o + 3] = f.d; m[o + 4] = f.tx; m[o + 5] = f.ty
            k[n] = f.k
            n++
        }
    }

    /** A place and a direction: where a part hangs, and how much of it is there ([k]). [at] moves along it, [turn] turns it (radians, anticlockwise). */
    class Frame(val a: Float, val b: Float, val c: Float, val d: Float, val tx: Float, val ty: Float, val k: Float = 1f) {
        fun at(x: Double, y: Double) = Frame(a, b, c, d, (a * x + c * y + tx).toFloat(), (b * x + d * y + ty).toFloat(), k)
        /** What hangs here is only [by] there (0..1): smoke thinning out, a window going dark, a light breathing. */
        fun fade(by: Double) = Frame(a, b, c, d, tx, ty, (k * by.coerceIn(0.0, 1.0)).toFloat())
        fun turn(r: Double): Frame {
            val co = cos(r).toFloat(); val si = sin(r).toFloat()
            return Frame(a * co + c * si, b * co + d * si, -a * si + c * co, -b * si + d * co, tx, ty, k)
        }
        fun scale(sx: Double, sy: Double) = Frame((a * sx).toFloat(), (b * sx).toFloat(), (c * sy).toFloat(), (d * sy).toFloat(), tx, ty, k)
        companion object { val ROOT = Frame(1f, 0f, 0f, 1f, 0f, 0f) }
    }

    companion object {
        /** A limb link from its joint (0, 0) along +x, [len] long, [w0] thick at the joint and [w1] at its end, both ends round. */
        fun link(len: Double, w0: Double, w1: Double): Shape {
            val l = len.toFloat(); val a = (w0 / 2).toFloat(); val b = (w1 / 2).toFloat()
            val k = 0.5523f
            return Shape().moveTo(0f, a).lineTo(l, b)
                .cubicTo(l + b * k * 2, b, l + b * k * 2, -b, l, -b)
                .lineTo(0f, -a)
                .cubicTo(-a * k * 2, -a, -a * k * 2, a, 0f, a).close()
        }

        /** A closed smooth outline through [xy] (x, y, …): a rounded blob, for bodies and heads. */
        fun blob(vararg xy: Double): Shape {
            val n = xy.size / 2
            fun px(i: Int) = xy[Math.floorMod(i, n) * 2].toFloat()
            fun py(i: Int) = xy[Math.floorMod(i, n) * 2 + 1].toFloat()
            val s = Shape().moveTo((px(0) + px(1)) / 2, (py(0) + py(1)) / 2)
            for (i in 1..n) s.quadTo(px(i), py(i), (px(i) + px(i + 1)) / 2, (py(i) + py(i + 1)) / 2)
            return s.close()
        }

        /**
         * A four-footed walker's leg from [hip]: [thigh] then [shin] ([upper] long), carrying for
         * [carry] of the cycle and stepping, knee bent, for the rest; [swing] = how far it swings (radians).
         */
        fun walkLeg(out: Pose, thigh: Int, shin: Int, hip: Frame, ph: Double, upper: Double, swing: Double = 0.30, carry: Double = 0.68, bend: Double = 0.42) {
            val c = ph - Math.floor(ph)
            val up = c > carry
            val u = if (up) (c - carry) / (1 - carry) else c / carry
            val a = if (up) -swing + 2 * swing * (0.5 - 0.5 * cos(PI * u)) else swing - 2 * swing * u
            val knee = if (up) bend * sin(PI * u) else 0.0
            val f = hip.turn(-PI / 2 + a + knee * 0.30)
            out.add(thigh, f)
            out.add(shin, f.at(upper, 0.0).turn(-knee))
        }

        /** A chain of links from [root], each [bend] further round than the last plus its own [sway]; draws them, returns the end. */
        fun chain(out: Pose, root: Frame, parts: IntArray, lens: DoubleArray, bend: (Int) -> Double): Frame {
            var f = root
            for (i in parts.indices) {
                f = f.turn(bend(i))
                out.add(parts[i], f)
                f = f.at(lens[i], 0.0)
            }
            return f
        }
    }
}
