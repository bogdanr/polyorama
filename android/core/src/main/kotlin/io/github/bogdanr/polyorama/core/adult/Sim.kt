package io.github.bogdanr.polyorama.core.adult

import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.KinectCam
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * What the adult scenes see of the room (adult plan v2, 2.2): one 0/1 grid ([w] x [h], the KBF1
 * mask size) and the people in it, real ones from the Kinect plus simulated ones ([sim] ids).
 * Coordinates as [BodyFrame]: metres with the camera at the origin, y up, z forward.
 */
class BodyScene(
    val tMs: Long,
    val pitchDeg: Float,
    val mountH: Float,
    val w: Int,
    val h: Int,
    /** 1 = body, row-major. */
    val cells: ByteArray,
    val people: List<BodyFrame.Person>,
    val sim: Set<Int> = emptySet(),
) {
    fun at(x: Int, y: Int): Boolean = x in 0 until w && y in 0 until h && cells[y * w + x].toInt() != 0
    val realPeople get() = people.filter { it.id !in sim }

    /** Box-grid units per mask cell (KBF1 person boxes are in the 160x120 depth grid). */
    val kx: Float get() = BOX_W.toFloat() / w
    val ky: Float get() = BOX_H.toFloat() / h

    companion object {
        const val W = 80
        const val H = 60
        /** The grid of KBF1 person boxes (`kbody.c`, 640x480 / KB_STEP). */
        const val BOX_W = 160
        const val BOX_H = 120

        /** An empty room (sim only, or the camera saw nobody). */
        fun empty(tMs: Long, pitchDeg: Float = SimBody.DEFAULT_PITCH, mountH: Float = SimBody.DEFAULT_MOUNT) =
            BodyScene(tMs, pitchDeg, mountH, W, H, ByteArray(W * H), emptyList())

        /** A real KBF1 frame as a scene (the mask unpacked; no mask = an empty grid). */
        fun of(f: BodyFrame): BodyScene {
            val w = if (f.mask != null) f.maskW else W
            val h = if (f.mask != null) f.maskH else H
            val c = ByteArray(w * h)
            if (f.mask != null) for (y in 0 until h) for (x in 0 until w) if (f.maskAt(x, y)) c[y * w + x] = 1
            val mount = if (f.mountH > 0f) f.mountH else SimBody.DEFAULT_MOUNT
            return BodyScene(f.tMs, f.pitchDeg, mount, w, h, c, f.people)
        }
    }
}

enum class SimPosture(val code: Int) { STANDING(1), SITTING(2), LYING(3) }

/**
 * One simulated person's pose (adult plan v2, 2.1): where they stand ([x], [z], metres, camera
 * frame), which way they face ([facing], radians, 0 = away from the camera, +z), their posture,
 * stature and build, where their hands are (camera-frame metres, null = hanging), and how much
 * they move ([energy] 0..1, what KBF1 reports as motion energy).
 */
data class SimPose(
    val x: Float,
    val z: Float,
    val facing: Float = 0f,
    val posture: SimPosture = SimPosture.STANDING,
    val stature: Float = 1.70f,
    val width: Float = 1f,
    val handL: FloatArray? = null,
    val handR: FloatArray? = null,
    val energy: Float = 0.1f,
    /** A woman's figure ([SimBody.womanCapsules]): the partner. False = the plain capsule body. */
    val woman: Boolean = false,
    /** Hips shifted sideways (metres, + = her right), the shoulders a little the other way: the sway. */
    val hipSway: Float = 0f,
)

/**
 * The parametric body (adult plan v2, 2.1): capsules for head, torso, pelvis, arms and legs,
 * projected into the KBF1 grid through the Kinect's own geometry ([KinectCam]) and summarised as
 * a KBF1 person record (box, head, hands, energy, distance), so it reaches the scenes exactly as a
 * real body would. Overlapping a real body merges with it in the grid, as two real people would.
 */
object SimBody {
    /** Defaults for a room without a Kinect (sim only): a camera 2 m up, pitched 25 degrees down. */
    const val DEFAULT_PITCH = -25f
    const val DEFAULT_MOUNT = 2.0f
    /** Simulated people have ids from here up (KBF1 ids are small). */
    const val SIM_ID = 0x7000
    /** The mattress height for [SimPosture.LYING]. */
    const val BED = 0.5f

    /** A (possibly tapered) capsule: radius [r] at [a], [r1] at [b]. */
    class Capsule(val a: FloatArray, val b: FloatArray, val r: Float, val r1: Float = r)

    /**
     * Capsules of [p] in camera-frame metres; [floorY] = the floor's y (-mount height). The head is
     * always first and the two forearms (ending at the hands, [left, right]) always last.
     */
    fun capsules(p: SimPose, floorY: Float): List<Capsule> {
        if (p.woman) return womanCapsules(p, floorY)
        val h = p.stature
        val w = p.width
        val fx = sin(p.facing); val fz = cos(p.facing) // forward on the floor
        val rx = cos(p.facing); val rz = -sin(p.facing) // right
        // Local (lateral, height above floor, forward) -> camera frame, per posture.
        fun at(l: Float, up: Float, fw: Float): FloatArray = when (p.posture) {
            SimPosture.LYING -> {
                // The standing body laid on the bed along its facing: height becomes "forward".
                val along = up - h / 2f
                floatArrayOf(p.x + rx * l + fx * along, floorY + BED + 0.12f + fw, p.z + rz * l + fz * along)
            }
            else -> floatArrayOf(p.x + rx * l + fx * fw, floorY + up, p.z + rz * l + fz * fw)
        }
        val out = ArrayList<Capsule>(12)
        val sitting = p.posture == SimPosture.SITTING
        val seat = 0.45f
        val hip = if (sitting) seat else 0.50f * h
        val torsoTop = hip + 0.30f * h
        val headC = torsoTop + 0.12f * h * 0.75f + 0.04f
        out += Capsule(at(0f, headC, 0f), at(0f, headC, 0f), 0.105f)
        out += Capsule(at(0f, hip + 0.05f, 0f), at(0f, torsoTop, 0f), 0.15f * w)
        out += Capsule(at(-0.09f * w, hip, 0f), at(0.09f * w, hip, 0f), 0.13f * w)
        val arms = ArrayList<Capsule>(2) // always last: [left, right]
        for (s in listOf(-1f, 1f)) {
            if (sitting) {
                out += Capsule(at(s * 0.10f, seat, 0f), at(s * 0.11f, seat, 0.45f), 0.08f)
                out += Capsule(at(s * 0.11f, seat, 0.45f), at(s * 0.11f, 0.05f, 0.48f), 0.065f)
            } else {
                out += Capsule(at(s * 0.09f * w, hip - 0.02f, 0f), at(s * 0.10f, 0.05f, 0f), 0.075f)
            }
            val shoulder = at(s * 0.19f * w, torsoTop - 0.03f, 0f)
            val hand = (if (s < 0) p.handL else p.handR) ?: at(s * 0.23f * w, hip - 0.05f * h, 0.05f)
            // Never longer than an arm: a far target pulls the hand only that far.
            val dx = hand[0] - shoulder[0]; val dy = hand[1] - shoulder[1]; val dz = hand[2] - shoulder[2]
            val len = sqrt(dx * dx + dy * dy + dz * dz)
            val reach = 0.40f * h
            val k = if (len > reach) reach / len else 1f
            arms += Capsule(shoulder, floatArrayOf(shoulder[0] + dx * k, shoulder[1] + dy * k, shoulder[2] + dz * k), 0.05f)
        }
        return out + arms
    }

    /**
     * A woman's figure (owner: the partner must look like a sexy woman): long hair down the back, a
     * slender neck, narrow shoulders, a full bust, a small waist, wide hips and a round bottom,
     * thighs that taper to slim knees and calves, small feet, the weight on one leg (contrapposto)
     * and arms with elbows (two bones). Without hand targets one hand rests on her hip.
     * Proportions in units of her stature, so [SimPose.stature] scales the whole figure.
     */
    fun womanCapsules(p: SimPose, floorY: Float): List<Capsule> {
        val h = p.stature
        val w = p.width
        val fx = sin(p.facing); val fz = cos(p.facing)
        val rx = cos(p.facing); val rz = -sin(p.facing)
        val sitting = p.posture == SimPosture.SITTING
        fun at(l: Float, up: Float, fw: Float): FloatArray = when (p.posture) {
            SimPosture.LYING -> {
                val along = up - h / 2f
                floatArrayOf(p.x + rx * l + fx * along, floorY + BED + 0.11f + fw, p.z + rz * l + fz * along)
            }
            else -> floatArrayOf(p.x + rx * l + fx * fw, floorY + up, p.z + rz * l + fz * fw)
        }
        val sway = p.hipSway
        val hipY = if (sitting) 0.46f else 0.52f * h
        val waistY = hipY + 0.11f * h
        val bustY = hipY + 0.21f * h
        val shY = hipY + 0.30f * h
        val headY = shY + 0.115f * h
        val hipX = sway; val shX = -0.4f * sway
        val out = ArrayList<Capsule>(26)
        // head, then hair falling down her back to the shoulder blades
        out += Capsule(at(shX * 0.6f, headY, 0.01f), at(shX * 0.6f, headY, 0.01f), 0.062f * h)
        out += Capsule(at(shX * 0.6f, headY + 0.02f * h, -0.035f), at(shX + 0.012f, shY - 0.10f * h, -0.075f), 0.060f * h, 0.050f * h)
        out += Capsule(at(shX * 0.6f - 0.045f, headY, -0.02f), at(shX - 0.07f, shY - 0.03f * h, -0.05f), 0.032f * h, 0.022f * h)
        out += Capsule(at(shX * 0.6f + 0.045f, headY, -0.02f), at(shX + 0.07f, shY - 0.05f * h, -0.05f), 0.032f * h, 0.022f * h)
        // neck
        out += Capsule(at(shX * 0.7f, headY - 0.06f * h, 0f), at(shX, shY, 0f), 0.024f * h)
        // ribcage narrowing to the waist, shoulders, bust
        out += Capsule(at(shX, shY - 0.03f * h, -0.01f), at((shX + hipX) / 2f, waistY, 0f), 0.072f * h * w, 0.058f * h * w)
        out += Capsule(at(shX - 0.085f * h * w, shY - 0.005f * h, -0.01f), at(shX + 0.085f * h * w, shY - 0.005f * h, -0.01f), 0.032f * h)
        for (s in listOf(-1f, 1f)) out += Capsule(at(shX + s * 0.050f * h * w, bustY, 0.050f), at(shX + s * 0.054f * h * w, bustY - 0.025f * h, 0.058f), 0.040f * h, 0.044f * h)
        // waist flaring into wide hips, a round bottom behind
        out += Capsule(at((shX + hipX) / 2f, waistY, 0f), at(hipX, hipY + 0.02f * h, 0f), 0.058f * h * w, 0.080f * h * w)
        out += Capsule(at(hipX - 0.062f * h * w, hipY, 0f), at(hipX + 0.062f * h * w, hipY, 0f), 0.080f * h * w)
        for (s in listOf(-1f, 1f)) out += Capsule(at(hipX + s * 0.045f * h * w, hipY - 0.01f * h, -0.055f), at(hipX + s * 0.045f * h * w, hipY - 0.01f * h, -0.055f), 0.068f * h * w)
        // legs: the weight on her left leg, the right knee bent forward and in
        for (s in listOf(-1f, 1f)) {
            val hipJ = at(hipX + s * 0.058f * h * w, hipY - 0.03f * h, 0f)
            if (sitting) {
                val knee = at(hipX + s * 0.050f * h, hipY, 0.26f * h)
                out += Capsule(hipJ, knee, 0.066f * h * w, 0.034f * h)
                val ankle = at(s * 0.045f * h, 0.05f, 0.28f * h)
                out += Capsule(knee, ankle, 0.032f * h, 0.020f * h)
                continue
            }
            val relaxed = s > 0f
            val knee = at(hipX + s * (if (relaxed) 0.020f else 0.042f) * h, 0.285f * h, if (relaxed) 0.035f else 0f)
            val ankle = at(s * (if (relaxed) 0.010f else 0.038f) * h, 0.045f * h, if (relaxed) -0.01f else 0f)
            val calf = at(s * (if (relaxed) 0.017f else 0.040f) * h, 0.20f * h, if (relaxed) -0.005f else -0.012f)
            out += Capsule(hipJ, knee, 0.064f * h * w, 0.032f * h)
            out += Capsule(knee, calf, 0.032f * h, 0.034f * h)
            out += Capsule(calf, ankle, 0.034f * h, 0.019f * h)
            out += Capsule(ankle, at(s * 0.03f * h, 0.012f * h, 0.075f * h), 0.017f * h, 0.012f * h)
        }
        // arms: two bones; the elbow bends out and back. Default: left hand on the hip.
        val forearms = ArrayList<Capsule>(2)
        val upperLen = 0.172f * h; val foreLen = 0.150f * h
        for (s in listOf(-1f, 1f)) {
            val shoulder = at(shX + s * 0.100f * h * w, shY - 0.012f * h, -0.01f)
            val hand = (if (s < 0) p.handL else p.handR)
                ?: if (s < 0 && !sitting) at(hipX + s * 0.115f * h * w, hipY + 0.035f * h, -0.015f)
                else at(hipX + s * 0.095f * h * w, hipY - 0.075f * h, 0.04f)
            val out2 = FloatArray(3)
            val elbow = elbow(shoulder, hand, upperLen, foreLen, floatArrayOf(rx * s - fx * 0.5f, -0.35f, rz * s - fz * 0.5f), out2)
            out += Capsule(shoulder, elbow, 0.030f * h, 0.022f * h)
            forearms += Capsule(elbow, out2, 0.021f * h, 0.016f * h)
        }
        return out + forearms
    }

    /**
     * Two-bone arm: the elbow for a [shoulder] -> [hand] reach with bones [l1] and [l2], bent towards
     * [bend]; the reachable hand goes into [handOut] (a far target is pulled in to full reach).
     */
    private fun elbow(shoulder: FloatArray, hand: FloatArray, l1: Float, l2: Float, bend: FloatArray, handOut: FloatArray): FloatArray {
        var dx = hand[0] - shoulder[0]; var dy = hand[1] - shoulder[1]; var dz = hand[2] - shoulder[2]
        var d = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1e-4f)
        val reach = (l1 + l2) * 0.999f
        if (d > reach) { val k = reach / d; dx *= k; dy *= k; dz *= k; d = reach }
        handOut[0] = shoulder[0] + dx; handOut[1] = shoulder[1] + dy; handOut[2] = shoulder[2] + dz
        val ux = dx / d; val uy = dy / d; val uz = dz / d
        // bend direction, made orthogonal to the reach
        val bd = bend[0] * ux + bend[1] * uy + bend[2] * uz
        var bx = bend[0] - bd * ux; var by = bend[1] - bd * uy; var bz = bend[2] - bd * uz
        val bl = sqrt(bx * bx + by * by + bz * bz)
        if (bl < 1e-4f) { bx = 0f; by = -1f; bz = 0f } else { bx /= bl; by /= bl; bz /= bl }
        val a = ((l1 * l1 - l2 * l2 + d * d) / (2f * d)).coerceIn(0f, l1)
        val hgt = sqrt(max(0f, l1 * l1 - a * a))
        return floatArrayOf(shoulder[0] + ux * a + bx * hgt, shoulder[1] + uy * a + by * hgt, shoulder[2] + uz * a + bz * hgt)
    }

    /** Fills [p]'s cells into [cells] ([w] x [h]); returns the cell box (u0, v0, u1, v1) or null if unseen. */
    fun raster(p: SimPose, pitchDeg: Float, mountH: Float, w: Int, h: Int, cells: ByteArray): IntArray? {
        val foc = KinectCam.focalCells(w)
        var u0 = w; var v0 = h; var u1 = -1; var v1 = -1
        for (c in capsules(p, -mountH)) {
            val dx = c.b[0] - c.a[0]; val dy = c.b[1] - c.a[1]; val dz = c.b[2] - c.a[2]
            val n = max(1, (sqrt(dx * dx + dy * dy + dz * dz) / 0.03f).toInt())
            for (i in 0..n) {
                val t = i.toFloat() / n
                val im = KinectCam.toImage(c.a[0] + dx * t, c.a[1] + dy * t, c.a[2] + dz * t, pitchDeg) ?: continue
                val cu = im[0] * w; val cv = im[1] * h
                val r = (c.r + (c.r1 - c.r) * t) * foc / im[2]
                val r2 = r * r
                val xa = max(0, (cu - r).toInt()); val xb = min(w - 1, (cu + r).toInt())
                val ya = max(0, (cv - r).toInt()); val yb = min(h - 1, (cv + r).toInt())
                for (y in ya..yb) for (x in xa..xb) {
                    val ex = x + 0.5f - cu; val ey = y + 0.5f - cv
                    if (ex * ex + ey * ey <= r2 + 0.25f) {
                        cells[y * w + x] = 1
                        if (x < u0) u0 = x; if (x > u1) u1 = x
                        if (y < v0) v0 = y; if (y > v1) v1 = y
                    }
                }
            }
        }
        return if (u1 < 0) null else intArrayOf(u0, v0, u1, v1)
    }

    /** [p] as a KBF1 person record (id [id]); [box] from [raster]. */
    fun person(id: Int, p: SimPose, pitchDeg: Float, mountH: Float, box: IntArray, area: Float): BodyFrame.Person {
        val floorY = -mountH
        val caps = capsules(p, floorY)
        val head = caps[0].a
        fun pt(q: FloatArray?): BodyFrame.Point {
            if (q == null) return BodyFrame.Point(0f, 0f, 0f, 0f, 0f)
            val im = KinectCam.toImage(q[0], q[1], q[2], pitchDeg) ?: return BodyFrame.Point(0f, 0f, 0f, 0f, 0f)
            return BodyFrame.Point(im[0], im[1], im[2], q[1] - floorY, 1f)
        }
        val hands = listOf(caps[caps.size - 2].b, caps[caps.size - 1].b) // left arm, right arm
        // KBF1 hands: [0] image-left, [1] image-right.
        val iu0 = pt(hands[0]); val iu1 = pt(hands[1])
        val ordered = if (iu0.u <= iu1.u) listOf(iu0, iu1) else listOf(iu1, iu0)
        val kid = p.posture == SimPosture.STANDING && p.stature < AdultGate.KID_HEIGHT_M
        var flags = BodyFrame.F_HEAD or BodyFrame.F_HAND_L or BodyFrame.F_HAND_R or BodyFrame.F_CHILD_KNOWN
        if (kid) flags = flags or BodyFrame.F_CHILD
        val headTop = head[1] + caps[0].r
        return BodyFrame.Person(
            id, p.posture.code, flags, p.x, p.z, hypot(p.x, p.z),
            headTop, floorY, 0.45f * p.width, area,
            // KBF1 height = head above the floor; lying people report the stature here so the
            // child rule (standing only) never mistakes them.
            if (p.posture == SimPosture.STANDING) headTop - floorY else p.stature,
            p.energy.coerceIn(0f, 1f), pt(head), ordered,
            box[0], box[1], box[2], box[3],
        )
    }

    /** [p] with another id (records are not data classes). */
    fun withId(p: BodyFrame.Person, id: Int) = BodyFrame.Person(
        id, p.posture, p.flags, p.x, p.z, p.dist, p.top, p.bottom, p.width, p.area, p.height,
        p.energy, p.head, p.hands, p.u0, p.v0, p.u1, p.v1,
    )

    /**
     * [real] (or an empty room) with [poses] added: cells merged, records appended with ids from
     * [SIM_ID]. Geometry (pitch, mount) is the real frame's, so a partner lands where a real person
     * at that spot would.
     */
    fun compose(real: BodyScene, poses: List<SimPose>): BodyScene {
        if (poses.isEmpty()) return real
        val cells = real.cells.copyOf()
        val people = ArrayList(real.people)
        val sim = HashSet(real.sim)
        poses.forEachIndexed { i, p ->
            val own = ByteArray(real.w * real.h)
            val box = raster(p, real.pitchDeg, real.mountH, real.w, real.h, own) ?: return@forEachIndexed
            var n = 0
            for (k in own.indices) if (own[k].toInt() != 0) { cells[k] = 1; n++ }
            val id = SIM_ID + i
            // Mask cells -> the box grid KBF1 uses.
            val kx = BodyScene.BOX_W / real.w; val ky = BodyScene.BOX_H / real.h
            val gbox = intArrayOf(box[0] * kx, box[1] * ky, (box[2] + 1) * kx - 1, (box[3] + 1) * ky - 1)
            people += person(id, p, real.pitchDeg, real.mountH, gbox, n.toFloat() / (real.w * real.h))
            sim += id
        }
        return BodyScene(real.tMs, real.pitchDeg, real.mountH, real.w, real.h, cells, people, sim)
    }
}

/** The partner's behaviours (adult plan v2, 2.3). */
enum class SimScript(val id: String) {
    STILL("still"), APPROACH("approach"), TEASE("tease"), FOLLOW("follow"), EMBRACE("embrace"),
    HANDS("hands"), LIE_DOWN("lie"), ENERGY("energy"), KID("kid");

    companion object {
        fun byId(id: String): SimScript? = values().firstOrNull { it.id == id }
        val ids get() = values().map { it.id }
    }
}

/** Where simulated people come from (adult plan v2, 2.2). */
enum class SimMode(val id: String) {
    /** The real feed only. */
    OFF("off"),
    /** The real feed plus one partner, placed against the real person (or a fixed spot). */
    PARTNER("partner"),
    /** Two simulated people, no Kinect needed (any unit, the desk, host tests). */
    TWO("two");

    companion object {
        fun byId(id: String): SimMode? = values().firstOrNull { it.id == id }
        val ids get() = values().map { it.id }
    }
}

/**
 * Plays a [SimScript] (adult plan v2, 2.3-2.5): every call gives the simulated poses at show time
 * [tS] (seconds since the script started), deterministic for the same inputs. In [SimMode.PARTNER]
 * the partner is placed against [anchor] (the real person nearest to the camera's centre line);
 * in [SimMode.TWO] the first simulated person is the anchor and wanders gently.
 *
 * Manual control (web UI room map, remote keys): [manualX]/[manualZ] pin the partner there (the
 * script keeps its gestures); [energy] >= 0 overrides the script's motion energy.
 */
class SimDirector {
    @Volatile var mode = SimMode.OFF
    @Volatile var script = SimScript.TEASE
    /** Target gap between the bodies' surfaces, metres (still, approach, hands). */
    @Volatile var gap = 0.5f
    /** Script speed factor (0.25..4); ENERGY builds over 10 / speed minutes. */
    @Volatile var speed = 1f
    @Volatile var posture: SimPosture? = null
    @Volatile var manualX: Float? = null
    @Volatile var manualZ: Float? = null
    @Volatile var energy = -1f
    @Volatile var seed = 1L
    /** The partner stands on this side of the anchor: +1 image-right, -1 left. */
    @Volatile var side = 1

    private val hist = ArrayDeque<Triple<Float, Float, Float>>() // (t, x, z) of the anchor, for FOLLOW

    /** Surface-to-surface distance between two facing torsos whose centres are this far apart. */
    private val contact = 0.34f

    fun poses(tS: Float, anchor: BodyFrame.Person?): List<SimPose> {
        if (mode == SimMode.OFF) return emptyList()
        val ph = ((seed % 997) / 997f) * 2f * PI.toFloat()
        val lie = script == SimScript.LIE_DOWN || posture == SimPosture.LYING
        val post = if (lie) SimPosture.LYING else posture ?: SimPosture.STANDING
        val ts = tS * speed
        // The anchor: the real person, or the first simulated one.
        val a: SimPose? = when {
            mode == SimMode.TWO -> SimPose(
                x = 0.25f * sin(ts / 23f + ph) - 0.3f * side, z = 2.4f + 0.2f * sin(ts / 31f),
                facing = (PI / 2).toFloat() * side, posture = post, stature = 1.80f, width = 1.05f,
                energy = 0.12f,
            )
            else -> null
        }
        val ax = a?.x ?: anchor?.x ?: -0.3f * side
        val az = a?.z ?: anchor?.z ?: 2.4f
        val anchorH = a?.stature ?: anchor?.height?.takeIf { it > 1f } ?: 1.70f
        synchronized(hist) {
            hist.addLast(Triple(tS, ax, az))
            while (hist.size > 2 && hist.first().first < tS - 3f) hist.removeFirst()
        }
        var g = gap
        var e = 0.1f
        var sway = 0.02f
        var swayHz = 0.12f
        var handL: FloatArray? = null
        var handR: FloatArray? = null
        var px: Float? = null
        var pz: Float? = null
        var stature = 1.68f
        // Her hips sway slowly from side to side (amplitude m, frequency Hz); a hand in her hair.
        var hips = 0.035f
        var hipsHz = 0.22f
        var hairHand = false
        val floorY = 0f // hand targets are built relative to the floor, shifted later
        when (script) {
            SimScript.STILL -> { e = 0.05f; hips = 0.025f; hipsHz = 0.15f }
            SimScript.APPROACH -> {
                val k = smooth((ts / 10f).coerceIn(0f, 1f))
                // From 1.6 m away (still in the camera's view at 2.4 m) to [gap].
                g = 1.6f + (gap - 1.6f) * k
                e = if (k < 1f) 0.25f else 0.08f
            }
            SimScript.TEASE -> {
                val c = (1f + cos(2f * PI.toFloat() * ts / 14f + ph)) / 2f
                g = 0.12f + 0.6f * c * c
                e = 0.3f
                sway = 0.03f
                hips = 0.055f
                hairHand = true
            }
            SimScript.FOLLOW -> {
                // Mirror the anchor 1.5 s late and drift closer over two minutes.
                val late = synchronized(hist) { hist.firstOrNull { it.first >= tS - 1.5f } ?: hist.first() }
                val off = 1.2f + (0.15f - 1.2f) * (ts / 120f).coerceIn(0f, 1f)
                px = late.second + side * (off + contact)
                pz = late.third
                e = 0.25f
            }
            SimScript.EMBRACE -> {
                val k = smooth((ts / 6f).coerceIn(0f, 1f))
                g = 1.2f + (-0.12f - 1.2f) * k
                e = 0.35f + 0.15f * sin(ts * 0.8f)
                sway = 0.04f
                hips = 0.03f
                if (k > 0.6f) {
                    // Hands on the anchor's back.
                    handL = floatArrayOf(ax - side * 0.12f, floorY + 0.62f * anchorH, az - 0.15f)
                    handR = floatArrayOf(ax - side * 0.12f, floorY + 0.62f * anchorH, az + 0.15f)
                }
            }
            SimScript.HANDS -> {
                g = 0.08f
                e = 0.45f
                // One hand travels shoulder -> waist -> hip and back over the anchor's front.
                val s = pingPong(ts / 10f)
                val y = floorY + anchorH * (0.80f - 0.35f * s)
                val sweep = 0.12f * sin(ts * 0.9f)
                handR = floatArrayOf(ax + side * 0.17f, y, az + sweep)
            }
            SimScript.LIE_DOWN -> {
                g = 0.06f
                e = 0.15f + 0.05f * sin(ts * 0.3f)
                sway = 0.01f
                hips = 0f
            }
            SimScript.ENERGY -> {
                val minutes = 10f
                val k = (tS * speed / (60f * minutes)).coerceIn(0f, 1f)
                g = 0.6f * (1f - k) - 0.06f * smooth(((k - 0.7f) / 0.3f).coerceIn(0f, 1f))
                e = 0.08f + 0.9f * k
                sway = 0.02f + 0.12f * k
                swayHz = 0.12f + 0.6f * k
                hips = 0.03f + 0.04f * k
                hipsHz = 0.2f + 0.5f * k
            }
            SimScript.KID -> {
                // A child crosses the camera's view every 15 s, 2.2 m from the camera.
                stature = 1.15f
                hips = 0f
                val c = (ts % 15f) / 15f
                px = -0.9f + 1.8f * c
                pz = 2.2f
                e = 0.4f
            }
        }
        if (energy >= 0f) e = energy
        val swayOff = sway * sin(2f * PI.toFloat() * swayHz * ts + ph)
        val x = manualX ?: px ?: (ax + side * (g + contact) + swayOff)
        val z = manualZ ?: pz ?: (az + 0.6f * swayOff)
        // Face the anchor (or, crossing the room, the way the child walks).
        // A woman seen side-on is a pillar on the wall (owner 2026-10-19: "should look like a sexy
        // woman"): she turns ~3/4 to the camera (facing PI) so waist, hips and arms read in the
        // silhouette, still leaning towards her partner.
        val face = if (script == SimScript.KID) (PI / 2).toFloat() else turnTo(atan2(ax - x, az - z), PI.toFloat(), 0.6f)
        val kid = script == SimScript.KID
        val facing = if (lie) 0f else face
        if (hairHand && handR == null && post == SimPosture.STANDING) {
            // Her right hand slowly running through her hair, behind her head.
            val k = 0.5f + 0.5f * sin(2f * PI.toFloat() * ts / 9f + ph)
            val rgt = 0.07f + 0.03f * k
            handR = floatArrayOf(x + cos(facing) * rgt - sin(facing) * 0.06f, floorY + stature * (0.97f + 0.05f * k), z - sin(facing) * rgt - cos(facing) * 0.06f)
        }
        // Hand targets are floor-relative here; [toCamera] moves them into the camera frame.
        val partner = SimPose(
            x, z, facing, if (kid) SimPosture.STANDING else post,
            stature, 1f, handL, handR, e,
            woman = !kid, hipSway = hips * sin(2f * PI.toFloat() * hipsHz * ts + ph),
        )
        val list = ArrayList<SimPose>(2)
        if (a != null) list += if (lie) a.copy(facing = 0f) else a.copy(facing = atan2(x - a.x, z - a.z))
        list += partner
        // Two simulated people: keep the couple centred in the camera's view (the walk-in child
        // and a hand-placed partner keep their own spot).
        if (a != null && script != SimScript.KID && manualX == null) {
            val mid = (list[0].x + list[1].x) / 2f - 0.15f * sin(ts / 23f + ph)
            fun sh(h: FloatArray?) = h?.let { floatArrayOf(it[0] - mid, it[1], it[2]) }
            for (i in list.indices) list[i] = list[i].copy(x = list[i].x - mid, handL = sh(list[i].handL), handR = sh(list[i].handR))
        }
        return list
    }

    /** Hand targets are floor-relative in [poses]; this moves them into the camera frame. */
    fun toCamera(p: SimPose, mountH: Float): SimPose {
        fun f(h: FloatArray?) = h?.let { floatArrayOf(it[0], it[1] - mountH, it[2]) }
        return p.copy(handL = f(p.handL), handR = f(p.handR))
    }

    /** The poses (camera frame) of the last [apply], for drawing the simulated bodies on the wall. */
    @Volatile var lastPoses: List<SimPose> = emptyList(); private set

    /** [poses] for a real (or empty) [scene], composed into it. */
    fun apply(scene: BodyScene, tS: Float): BodyScene {
        if (mode == SimMode.OFF) { lastPoses = emptyList(); return scene }
        val anchor = scene.realPeople.filter { it.id < SimBody.SIM_ID }.minByOrNull { abs(it.x) + 0.3f * it.z }
        val poses = poses(tS, if (mode == SimMode.PARTNER) anchor else null).map { toCamera(it, scene.mountH) }
        lastPoses = poses
        return SimBody.compose(scene, poses)
    }

    private fun smooth(k: Float) = k * k * (3f - 2f * k)

    /** Angle [a] turned by fraction [k] towards [target] along the shorter way (radians). */
    private fun turnTo(a: Float, target: Float, k: Float): Float {
        var d = (target - a) % (2f * PI.toFloat())
        if (d > PI) d -= 2f * PI.toFloat()
        if (d < -PI) d += 2f * PI.toFloat()
        return a + d * k
    }
    private fun pingPong(t: Float): Float { val f = t - kotlin.math.floor(t); return if (f < 0.5f) f * 2f else 2f - f * 2f }
}
