package io.github.bogdanr.polyorama.core.entity

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The Visitor (plan entity-v1, E5b; owner 2026-11-07): "Alien Walk" by ShaxerTakkuY, CC BY 4.0
 * (credit shown). A grey, lit by the studio: pale skin over a normal map, black eyes that hold the
 * softbox. Its model only walks; standing is the walk's mean pose, and everything else is turns.
 *
 * Summon (5.2 s): it walks toward us out of the dark, its rim found first, the key coming up as it
 * nears; it slows, stops, lifts its head and looks at the person. Awake it stands nearly still,
 * breathing, its head on the person (Kinect, else the voice): it tilts its head as it hears, lowers
 * it as it thinks. When it speaks it holds the floor ([Delivery]): it draws itself up and comes
 * forward until it looms (its feet stay where they stand), the light on it rises, a cold light wakes
 * deep in its black eyes and swells with its voice; each phrase brings a slow, deliberate gesture
 * (a hand toward the person, both hands open, a raised palm, the other hand). Its body never
 * follows single syllables (only its light does): every move is a smooth stroke at the pace of its
 * phrases (owner 2026-11-07). Dismiss (4.2 s): it turns away and walks back into the dark.
 */
class VisitorLook(model: GodModel) : RigLook(model, 0) {
    override val avatar = EntityAvatar.VISITOR
    override val names = listOf("uFade", "uVeil", "uZoom", "uT", "uLight", "uRim", "uPersp", "uReveal", "uGlow", "uGlowLo",
        "uGlowHi", "uThink", "uLoY", "uHiY", "uUnlit", "uGloss", "uEyeGlow")
    override val centreY = 350f
    override val summonS = 5.2
    override val dismissS = 4.2
    override val credit get() = CREDIT
    override val defines = listOf("CULL")

    private val walk = FloatArray(model.nodes * 10)
    private val stand = FloatArray(model.nodes * 10)
    private val hips = model.node("Hips")
    private val spine = model.node("Spine2")
    private val neck = model.node("Neck")
    private val head = model.node("Head_").let { if (it >= 0) it else model.node("Head") }
    private val scale: Double
    private val pivotY: Double
    /** Its ground speed in model units per second (what keeps its feet from sliding). */
    private val ground: Double
    private val loY: Double
    private val hiY: Double

    private var animT = 0.0
    private var z = 0.0
    private var walkW = 1.0
    private val yaw = Spring(2.4, 0.95)
    private val headYaw = Spring(5.0, 0.8)
    private val headPitch = Spring(5.0, 0.8)
    private val tilt = Spring(3.0, 0.7)
    private var lastState = EntityState.HIDDEN
    private val delivery = Delivery()

    /** One arm's bones and which way (sign) its turns go: forward toward us, out from the body. */
    private inner class Arm(side: String) {
        val upper = model.node("${side}Arm"); val fore = model.node("${side}ForeArm"); val hand = model.node("${side}Hand")
        var fwd = 1f; var out = 1f
        /** Upper arm raised forward / out, forearm bent forward / up (rad, before the signs). */
        fun pose(f: Double, o: Double, ff: Double, fo: Double, wrist: Double) {
            // the hand lifted at the wrist (palm open, fingers out), not hanging
            rig.turn(hand, 0f, 0f, 1f, (wrist * out).toFloat())
            rig.turn(upper, 0f, 0f, 1f, (o * out).toFloat())
            rig.turn(upper, 1f, 0f, 0f, (f * fwd).toFloat())
            rig.turn(fore, 0f, 0f, 1f, (fo * out).toFloat())
            rig.turn(fore, 1f, 0f, 0f, (ff * fwd).toFloat())
        }
    }
    private val left = Arm("Left")
    private val right = Arm("Right")
    private val headTop = model.node("HeadTop").let { if (it >= 0) it else head }
    /** Turning about model x by +: the head nods down (+1) or up (-1); the spine leans forward (+1) or back. */
    private var nodSign = 1f
    private var leanSign = 1f

    init {
        rig.mean(stand)
        // standing: the walk's mean above the hips (arms hang, the spine settles) and straight legs
        // from the model's rest (the mean of a stride bends both knees); the hips lowered so the
        // straight legs stand on the walk's own floor (no step down when it stops)
        val toe = model.node("LeftToeBase").let { if (it >= 0) it else model.node("LeftFoot") }
        val floor = lowest(toe, stand)
        for (i in 0 until model.nodes) {
            val nm = model.nodeNames.getOrElse(i) { "" }
            if (LEG.any { nm.contains(it) }) System.arraycopy(model.rest, i * 10, stand, i * 10, 10)
        }
        if (hips >= 0 && toe >= 0) repeat(2) {
            // the hips' local y against the toe's height: linear, so a secant step lands it
            val y0 = stand[hips * 10 + 1]
            val a = lowest(toe, stand); stand[hips * 10 + 1] = y0 + 1f; val b = lowest(toe, stand)
            stand[hips * 10 + 1] = if (abs(b - a) > 1e-6) (y0 + (floor - a) / (b - a)).toFloat() else y0
        }
        // which way the turns go on this rig (measured, not assumed): an arm forward moves its hand
        // toward us (+z), out moves it away from the body's middle; a nod moves the crown forward
        val p0 = FloatArray(3); val p1 = FloatArray(3)
        fun at(node: Int, out: FloatArray, turns: () -> Unit) {
            System.arraycopy(stand, 0, rig.local, 0, stand.size); rig.clearTurns(); turns(); rig.solve(); rig.at(node, 0f, 0f, 0f, out)
        }
        for (a in listOf(left, right)) if (a.upper >= 0 && a.hand >= 0) {
            at(a.hand, p0) {}
            at(a.hand, p1) { rig.turn(a.upper, 1f, 0f, 0f, 0.5f) }; a.fwd = if (p1[2] > p0[2]) 1f else -1f
            at(a.hand, p1) { rig.turn(a.upper, 0f, 0f, 1f, 0.5f) }; a.out = if (abs(p1[0]) > abs(p0[0])) 1f else -1f
        }
        if (headTop >= 0) {
            at(headTop, p0) {}
            at(headTop, p1) { rig.turn(head, 1f, 0f, 0f, 0.3f) }; nodSign = if (p1[2] > p0[2]) 1f else -1f
            at(headTop, p1) { rig.turn(spine, 1f, 0f, 0f, 0.2f) }; leanSign = if (p1[2] > p0[2]) 1f else -1f
        }
        val e = extent(listOf(0.0)) { System.arraycopy(stand, 0, rig.local, 0, stand.size) }
        loY = e[1]; hiY = e[4]
        scale = HEIGHT / (e[4] - e[1])
        pivotY = (e[1] + e[4]) / 2
        // the ground speed: a toe's travel back along the walk while it is down, over the cycle
        ground = if (toe < 0 || model.frames < 2) 1.0 else {
            val p = FloatArray(3); var lo = 1e9; var hi = -1e9
            for (f in 0 until model.frames) {
                rig.sample(f / model.fps); rig.clearTurns(); rig.solve(); rig.at(toe, 0f, 0f, 0f, p)
                lo = min(lo, p[2].toDouble()); hi = max(hi, p[2].toDouble())
            }
            (hi - lo) / (STANCE * model.duration)
        }
    }

    /** [node]'s height (model y) in [pose]. */
    private fun lowest(node: Int, pose: FloatArray): Double {
        if (node < 0) return 0.0
        System.arraycopy(pose, 0, rig.local, 0, pose.size); rig.clearTurns(); rig.solve()
        val p = FloatArray(3); rig.at(node, 0f, 0f, 0f, p)
        return p[1].toDouble()
    }

    override fun step(pose: EntityMotion.Pose, g: Gaze, t: Double, dt: Double, out: FloatArray) {
        val s = pose.state
        val u = when (s) { EntityState.SUMMON -> pose.age / summonS; EntityState.DISMISS -> pose.age / dismissS; else -> 1.0 }
        val v = ground * scale    // px per second at full stride
        // ---- where it walks: the summon is solved so that it stops exactly at the front
        when (s) {
            EntityState.HIDDEN -> { walkW = 1.0; z = -v * (WALK_S + SLOW_S / 2); yaw.x = 0.0 }
            EntityState.SUMMON -> {
                val a = pose.age
                walkW = if (a < WALK_S) 1.0 else 1 - AvatarLook.smooth(0.0, 1.0, (a - WALK_S) / SLOW_S)
                if (lastState != EntityState.SUMMON) { z = -v * (WALK_S + SLOW_S / 2); yaw.x = 0.12 }
                z = min(0.0, z + v * walkW * dt)
            }
            EntityState.DISMISS -> {
                // it turns away stepping round, then walks into the dark
                walkW = AvatarLook.smooth(0.0, 0.25, u)
                if (pose.age > TURN_S) z -= v * walkW * dt
            }
            else -> { walkW = AvatarLook.ease(walkW, 0.0, dt, 0.3); z = AvatarLook.ease(z, 0.0, dt, 0.5) }
        }
        lastState = s
        animT += dt * walkW
        rig.sample(animT, walk)
        rig.blend(stand, walk, walkW.toFloat())

        // ---- which way it faces: toward us (a little toward the person); away as it leaves
        val toPerson = g.x / Gaze.MAX * 0.18
        yaw.step(if (s == EntityState.DISMISS && pose.age > 0.15) PI * 0.97 else toPerson, dt)

        // ---- its head: on the person; tilted as it hears, lowered as it thinks, a nod per syllable
        val awake = if (s == EntityState.SUMMON) AvatarLook.smooth(0.72, 0.95, u) else if (s == EntityState.DISMISS) 1 - AvatarLook.smooth(0.0, 0.15, u) else if (s == EntityState.HIDDEN) 0.0 else 1.0
        headYaw.step(awake * (g.x / Gaze.MAX * 0.75 - (yaw.x.coerceIn(-1.0, 1.0))), dt)
        // ---- how it speaks: drawn up, forward, a gesture per phrase
        delivery.step(pose, dt)
        val d = delivery
        headPitch.step(awake * (g.y / Gaze.MAX * 0.35 + (if (s == EntityState.THINK) 0.16 * pose.think else 0.0)) - (1 - awake) * 0.08, dt)
        val nod = 0.05 * d.swell - 0.1 * d.rise
        tilt.step(when (s) {
            EntityState.LISTEN -> 0.14 * min(1.0, pose.heard * 3)
            EntityState.THINK -> -0.08 * pose.think
            else -> 0.0
        } * awake, dt)
        val breath = sin(t * 2 * PI / 5.4)
        rig.clearTurns()
        rig.turn(spine, 1f, 0f, 0f, (0.018 * breath * (1 - walkW)).toFloat())
        // chest up while it holds the floor, toward us as its voice swells
        rig.turn(spine, 1f, 0f, 0f, (leanSign * (-0.07 * d.rise + 0.05 * d.swell)).toFloat())
        rig.turn(head, 1f, 0f, 0f, (nodSign * nod).toFloat())
        arms(t)
        rig.turn(hips, 0f, 0f, 1f, (0.012 * sin(t * 2 * PI / 9.0) * (1 - walkW)).toFloat())
        rig.turn(neck, 0f, 1f, 0f, (headYaw.x * 0.4).toFloat())
        rig.turn(head, 0f, 1f, 0f, (headYaw.x * 0.6).toFloat())
        rig.turn(neck, 1f, 0f, 0f, (headPitch.x * 0.4).toFloat())
        rig.turn(head, 1f, 0f, 0f, (headPitch.x * 0.6).toFloat())
        rig.turn(head, 0f, 0f, 1f, tilt.x.toFloat())
        posed()
        // it comes forward until it looms, its feet kept where they stand (a perspective push in)
        val loom = LOOM * d.rise + 20 * d.swell
        val kz = RigLook.PERSP / (RigLook.PERSP - loom)
        place(scale, yaw.x, 0.0, pivotY, 0.0, 0.0, HEIGHT / 2 * (1 / kz - 1), z + loom)

        // ---- light: its rim first, the key as it nears; both fall as it leaves
        val near = (1 + z / (v * (WALK_S + SLOW_S / 2))).coerceIn(0.0, 1.0)
        val rim = when (s) {
            EntityState.SUMMON -> AvatarLook.smooth(0.02, 0.3, u)
            EntityState.DISMISS -> 1 - AvatarLook.smooth(0.55, 0.95, u)
            EntityState.HIDDEN -> 0.0
            else -> 1.0
        }
        val key = when (s) {
            EntityState.SUMMON -> AvatarLook.smooth(0.2, 1.0, near * near)
            EntityState.DISMISS -> AvatarLook.smooth(0.15, 1.0, near * near)
            EntityState.HIDDEN -> 0.0
            else -> 1.0
        }
        val geo = geometry
        geo.clear()
        geo.box[0] = -640f; geo.box[1] = -360f; geo.box[2] = 640f; geo.box[3] = 360f
        var k = 0
        fun put(x: Double) { out[k++] = x.toFloat() }
        put(pose.presence.toDouble()); put(min(1.0, pose.veil * VEIL / EntityMotion.VEIL)); put(1.0); put(t % 3600)
        // the light on it rises as it speaks; the rim catches each stress; a cold light in its eyes
        val eyeGlow = min(1.0, d.rise * (0.3 + 0.5 * d.energy) + 0.35 * d.accent)
        put(key * (1 + 0.28 * d.rise + 0.2 * d.accent)); put(rim * (1 + 0.3 * d.rise + 0.7 * d.accent)); put(RigLook.PERSP); put(1.0); put(0.0); put(0.0); put(-1.0)
        put(0.0); put(loY); put(hiY); put(0.0); put(1.0); put(eyeGlow)
    }

    /**
     * Its arms: a slow gesture per phrase ([Delivery.weight] of each kind), held with a little life,
     * the gesturing hand rising a little as its voice swells; while it holds the floor the hands come
     * a little away from the body (a stance, not a hang).
     */
    private fun arms(t: Double) {
        val d = delivery
        val w0 = d.weight(0); val w1 = d.weight(1); val w2 = d.weight(2); val w3 = d.weight(3)
        val stance = 0.12 * d.rise
        val live = 0.04 * sin(t * 0.9)
        // 0: the right hand toward the person, palm up; 1: both open; 2: the left palm raised; 3: the left hand toward them
        val rBeat = 0.12 * d.swell * (w0 + w1).coerceIn(0.0, 1.0)
        val lBeat = 0.12 * d.swell * (w1 + w3).coerceIn(0.0, 1.0)
        // a gesture reads from the front by how far the hand leaves the body, so they open out to the
        // side (a forward reach is foreshortened into a claw)
        right.pose(stance * 0.5 + 0.55 * w0 + 0.45 * w1 + live * w0,
            stance + 0.6 * w0 + 0.42 * w1,
            stance + 0.35 * w0 + 0.5 * w1 + rBeat,
            0.0, 0.6 * (w0 + w1).coerceIn(-0.2, 1.1))
        left.pose(stance * 0.5 + 0.3 * w2 + 0.45 * w1 + 0.5 * w3 + live * w3,
            stance + 1.2 * w2 + 0.42 * w1 + 0.5 * w3,
            stance + 0.5 * w1 + 0.35 * w3 + lBeat,
            1.5 * w2 + 0.06 * d.swell * w2, 0.6 * (w1 + w3).coerceIn(-0.2, 1.1) + 0.3 * w2)
    }

    /** Where it stands (tests): stage depth, px (0 at the front, negative behind). */
    val depth get() = z

    companion object {
        const val HEIGHT = 510.0
        /** How far it comes forward while it speaks, px (it grows about 7 %). */
        const val LOOM = 150.0
        const val VEIL = 0.97
        /** The summon: [WALK_S] of full stride, then it slows to a stand over [SLOW_S]. */
        const val WALK_S = 3.3
        const val SLOW_S = 1.4
        const val TURN_S = 0.9
        /** The part of a walk cycle a foot is on the ground. */
        const val STANCE = 0.55
        const val CREDIT = "Alien Walk by ShaxerTakkuY, CC BY 4.0"
        private val LEG = listOf("UpLeg", "Leg_", "Foot", "Toe")
    }
}
