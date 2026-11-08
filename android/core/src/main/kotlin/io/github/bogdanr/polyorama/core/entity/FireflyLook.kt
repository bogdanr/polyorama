package io.github.bogdanr.polyorama.core.entity

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin

/**
 * The Deep One as a firefly squid (Abyss, plan entity-v1 E5b; owner 2026-11-06): "Firefly squid
 * (glowing)" by misaooo, CC BY-NC 4.0 (credit shown; NonCommercial: replace before anything
 * commercial, owner's note). Its body is a skinned mesh ([ModelPack], its own swim cycle), drawn
 * as dark tissue with a faint rim; its ~2400 light organs are crisp points flashed one by one.
 *
 * It holds a three-quarter view across the wall (~1000 px long, whole), arms toward the person it
 * attends to; when they change sides it turns through facing us. Its light show is its voice: waves
 * of flashes run from the arms down the mantle on each syllable; it twinkles as it hears, slow
 * chases run along it while it thinks; a tool sends one bright wave the whole length. It swims
 * faster as it speaks.
 *
 * Summon (3.4 s): it comes out of the depth (far, small, dark) toward the wall, its lights coming
 * on from the arm tips to the mantle tip. Dismiss (2.8 s): it turns its tail to us and recedes into
 * the depth, its lights going out from the mantle tip forward.
 */
class FireflyLook(private val pack: ModelPack) : AvatarLook {
    override val avatar = EntityAvatar.ABYSS
    override val shader = ""
    override val names = listOf("uFade", "uVeil", "uZoom", "uT", "uLight", "uRim", "uTool")
    override val radius = 640f
    override val centreY = 330f
    override val summonS = 3.4
    override val dismissS = 2.8
    override val geometry = AvatarGeometry(maxRibbonVerts = 8, maxPoints = pack.lights * 2 + SNOW + 8,
        maxMeshVerts = pack.vertices, maxMeshTris = pack.triangles)
    override val needsDepth get() = true
    override val credit get() = CREDIT

    private val p = FloatArray(pack.vertices * 3)
    private val n = FloatArray(pack.vertices * 3)
    private val lp = FloatArray(3)
    private val cx = (pack.lo[0] + pack.hi[0]) / 2
    private val cy = (pack.lo[1] + pack.hi[1]) / 2
    private val cz = (pack.lo[2] + pack.hi[2]) / 2
    private val scale = LENGTH / pack.length
    /** Where along its length each light is: 0 at the arm tips, 1 at the mantle tip. */
    private val along = FloatArray(pack.lights)
    private val phase = FloatArray(pack.lights)
    /** Each light's colour, 0 deep blue .. 1 green-cyan (the organ's own). */
    private val hue = FloatArray(pack.lights)
    // levelled: the model rests tilted; its long axis turned to lie along the wall
    private val levelC: Double
    private val levelS: Double

    private var animT = 0.0
    private val yaw = Spring(2.2, 0.85)
    private var side = 1.0
    private val depth = Spring(2.6, 1.0)
    private var bob = 0.0
    private val waves = DoubleArray(10) { -100.0 }
    private var waveAt = 0
    private var toolWave = -100.0
    private var first = true
    private var centreFirst = true
    private val shiftX = Spring(1.6, 1.0)
    private val shiftY = Spring(1.6, 1.0)
    private val delivery = Delivery()

    init {
        // the arms are at +z in the model, the mantle tip at -z
        pack.pose(0.0, p, n)
        var syy = 0.0; var szz = 0.0; var syz = 0.0
        for (v in 0 until pack.vertices) { val y = p[3 * v + 1] - cy; val z = p[3 * v + 2] - cz; syy += y * y; szz += z * z; syz += y * z }
        val tilt = 0.5 * kotlin.math.atan2(2 * syz, szz - syy)
        levelC = cos(-tilt * 0.9); levelS = sin(-tilt * 0.9)
        for (i in 0 until pack.lights) {
            pack.lightAt(i, p, lp, 0)
            along[i] = (1 - (lp[2] - pack.lo[2]) / (pack.hi[2] - pack.lo[2])).toFloat().coerceIn(0f, 1f)
            phase[i] = frac(i * 0.6180339).toFloat()
            val r = pack.light[8 * i + 4]; val gg = pack.light[8 * i + 5]; val bb = pack.light[8 * i + 6]
            hue[i] = (gg / (bb + gg + 1e-3f) * 2 - 0.6f).coerceIn(0f, 0.99f) * (1 - 0.0f * r)
        }
    }

    override fun step(pose: EntityMotion.Pose, g: Gaze, t: Double, dt: Double, out: FloatArray) {
        val s = pose.state
        val u = when (s) { EntityState.SUMMON -> pose.age / summonS; EntityState.DISMISS -> pose.age / dismissS; else -> 1.0 }
        if (first) { depth.x = FAR; yaw.x = PI / 2 - 1.0; first = false }
        delivery.step(pose, dt)
        val d = delivery

        // ---- where it is: comes out of the depth, recedes into it
        // while it speaks it swims up to the glass and fills it
        val depthTo = when (s) { EntityState.SUMMON -> 0.0; EntityState.DISMISS, EntityState.HIDDEN -> FAR * 1.2; else -> -LOOM * d.rise }
        depth.step(depthTo, dt)
        bob = 8 * sin(t * 0.7) + 3 * sin(t * 1.3 + 1.0)

        // ---- which way it faces: arms toward the person; a side kept until they clearly cross
        if (abs(g.x) > 0.05) side = sign(g.x)
        var yawTo = PI / 2 - side * 0.95 - g.x * 1.1
        if (s == EntityState.DISMISS) yawTo = PI / 2 + side * 2.2   // tail to us
        yaw.step(yawTo, dt)

        // ---- its swim: faster as it speaks, slower as it rests
        val speed = when (s) { EntityState.SPEAK -> 1.0 + 0.9 * d.swell; EntityState.THINK -> 1.2; EntityState.LISTEN -> 0.75; else -> 0.6 }
        animT += dt * speed
        pack.pose(animT, p, n)

        // ---- lights on: summon from the arms back, dismiss from the tail forward
        val onFront = when (s) {
            EntityState.SUMMON -> AvatarLook.lin(0.35, 0.95, u) * 1.4 - 0.2
            EntityState.DISMISS -> 1.2 - AvatarLook.lin(0.0, 0.6, u) * 1.4
            EntityState.HIDDEN -> -1.0
            else -> 2.0
        }
        if (pose.beat && s == EntityState.SPEAK) { waves[waveAt] = t; waveAt = (waveAt + 1) % waves.size }
        if (pose.tool >= 0 && pose.tool < 0.05 && t - toolWave > 1.0) toolWave = t

        // ---- the body and its lights into the stage
        val geo = geometry
        geo.clear()
        val cyaw = cos(yaw.x); val syaw = sin(yaw.x)
        val m = geo.mesh
        val mv = m.verts
        for (v in 0 until pack.vertices) {
            project(p[3 * v], p[3 * v + 1], p[3 * v + 2], cyaw, syaw, depth.x)
            // facing: the normal's z toward us, through the same turn
            val nx0 = n[3 * v + 2]; val nz0 = n[3 * v]
            val nz = -syaw * nx0 + cyaw * nz0
            val o = v * AvatarGeometry.MESH
            mv[o] = sx; mv[o + 1] = sy; mv[o + 2] = sd; mv[o + 3] = abs(nz).toFloat()
            mv[o + 4] = pack.uv[2 * v]; mv[o + 5] = pack.uv[2 * v + 1]; mv[o + 6] = 0f
        }
        m.vertN = pack.vertices
        // kept centred on the wall whichever way it turns: its own extent, followed by a spring
        var x0 = 1e9; var x1 = -1e9; var y0 = 1e9; var y1 = -1e9
        for (v in 0 until pack.vertices) {
            val x = mv[v * AvatarGeometry.MESH].toDouble(); val y = mv[v * AvatarGeometry.MESH + 1].toDouble()
            if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y
        }
        if (centreFirst) { shiftX.x = -(x0 + x1) / 2; shiftY.x = -(y0 + y1) / 2; centreFirst = false }
        shiftX.step(-(x0 + x1) / 2, dt); shiftY.step(-(y0 + y1) / 2, dt)
        val dx = shiftX.x.toFloat(); val dy = shiftY.x.toFloat()
        for (v in 0 until pack.vertices) { mv[v * AvatarGeometry.MESH] += dx; mv[v * AvatarGeometry.MESH + 1] += dy }
        System.arraycopy(pack.tri, 0, m.tris, 0, pack.triangles * 3); m.triN = pack.triangles
        val near = (1.0 - depth.x.coerceAtLeast(0.0) / FAR).coerceIn(0.0, 1.0)
        val sizeK = (PERSP / (PERSP + depth.x)).toFloat()
        for (i in 0 until pack.lights) {
            val a = along[i]
            val on = AvatarLook.smooth(0.0, 0.25, onFront - a)
            if (on <= 0.001) continue
            pack.lightAt(i, p, lp, 0)
            project(lp[0], lp[1], lp[2], cyaw, syaw, depth.x)
            var b = 0.42 + 0.18 * sin(t * (1.3 + phase[i]) + phase[i] * 6.28)
            // it hears: a quick twinkle rising with the voice
            b += pose.heard * 0.55 * (0.5 + 0.5 * sin(t * 11 + phase[i] * 40))
            // it thinks: slow chases running both ways
            if (pose.think > 0.01) b += pose.think * 0.6 * (pulse(a - frac(t * 0.35)) + pulse(1 - a - frac(t * 0.27 + 0.5)))
            // it speaks: a wave of flashes from the arms down the mantle on each syllable
            for (w in waves) { val x = a - (t - w) * 1.3; if (x > -0.2 && x < 0.2) b += 0.9 * exp(-x * x / 0.006) }
            b += d.energy * 0.3 + d.rise * 0.12
            val tw = a - (t - toolWave) * 0.8; b += 1.2 * exp(-tw * tw / 0.01)
            b = min(1.0, b) * on * (0.35 + 0.65 * near)
            geo.front.point(sx + dx, sy + dy, (pack.light[8 * i + 7] * 0.55f + 0.9f) * sizeK, 4f * sizeK, b.toFloat(), AvatarGeometry.LIGHT + hue[i], sd - 0.0015f)
        }
        snow(geo, t, g, AvatarLook.smooth(0.0, 0.5, if (s == EntityState.DISMISS) 1 - u else if (s == EntityState.SUMMON) u else 1.0))
        geo.box[0] = -640f; geo.box[1] = -330f; geo.box[2] = 640f; geo.box[3] = 390f

        var k = 0
        fun put(v: Double) { out[k++] = v.toFloat() }
        val rim = when (s) { EntityState.SUMMON -> AvatarLook.smooth(0.1, 0.6, u); EntityState.DISMISS -> 1 - AvatarLook.smooth(0.3, 0.9, u); EntityState.HIDDEN -> 0.0; else -> 1.0 }
        put(pose.presence.toDouble()); put(min(1.0, pose.veil * VEIL / EntityMotion.VEIL)); put(1.0); put(t % 3600)
        put(rim); put(rim * (0.6 + 0.4 * near)); put(pose.tool)
    }

    private var sx = 0f; private var sy = 0f; private var sd = 0f

    /** A model point through its pose on the wall: model z along the wall, y up, x toward us; turned by
     *  [yaw] about the vertical; pushed [back] px into the depth; a perspective camera. */
    private fun project(mx: Float, my: Float, mz: Float, c: Double, s: Double, back: Double) {
        val ly = my - cy; val lz = mz - cz
        val wx0 = (levelC * lz - levelS * ly) * scale; val wy = -(levelS * lz + levelC * ly) * scale; val wz0 = (mx - cx) * scale
        // yaw: arms (+wx0) to the right at 0, toward us at PI/2
        val wx = c * wx0 - s * wz0; val wz = s * wx0 + c * wz0 - back
        val k = PERSP / (PERSP - wz)
        sx = (wx * k).toFloat(); sy = ((wy + bob) * k).toFloat()
        sd = (0.5 - wz / 6000.0).toFloat().coerceIn(0.001f, 0.999f)
    }

    private fun pulse(x: Double) = exp(-x * x / 0.004)

    private fun snow(geo: AvatarGeometry, t: Double, g: Gaze, on: Double) {
        for (k in 0 until SNOW) {
            val layer = k % 3
            val x0 = (frac(k * 0.7548777) - 0.5) * 1280
            val y0 = frac(k * 0.5698403) * 720
            val y = ((y0 - (4.0 + 6.0 * layer) * t) % 720 + 720) % 720 - 360
            val x = x0 - g.x * 90 * (0.35 + 0.35 * layer) + 6 * sin(t * 0.2 + k)
            val b = on * (0.06 + 0.07 * layer) * (0.7 + 0.3 * frac(k * 0.31))
            geo.front.point(x.toFloat(), y.toFloat(), (1.5 + 0.35 * layer).toFloat(), 0f, b.toFloat(), AvatarGeometry.SNOW,
                if (layer == 2) 0.2f else 0.9f)
        }
    }

    private fun frac(x: Double) = x - kotlin.math.floor(x)

    companion object {
        const val LENGTH = 850.0
        const val PERSP = 1800.0
        const val FAR = 2600.0
        /** How near it comes while it speaks, px (it grows about 3 %; it already fills the wall). */
        const val LOOM = 50.0
        const val SNOW = 90
        const val VEIL = 0.97
        /** Credit shown with the avatar (CC BY-NC 4.0). */
        const val CREDIT = "Firefly squid (glowing) by misaooo, CC BY-NC 4.0"
    }
}
