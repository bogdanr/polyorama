package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.scene.gfx.FrameFade
import io.github.bogdanr.polyorama.agent.scene.gfx.Gfx
import io.github.bogdanr.polyorama.agent.scene.gfx.Glsl
import io.github.bogdanr.polyorama.agent.scene.gfx.MoonBody
import io.github.bogdanr.polyorama.agent.scene.gfx.Planets
import io.github.bogdanr.polyorama.agent.scene.gfx.StarField
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.sky.Moon
import io.github.bogdanr.polyorama.core.sky.SkyLayout
import kotlin.math.cos

/**
 * Light Studio "Luna & cerul" (plan light-fixtures v7, replaces "Planete"): the Moon as a 3D
 * body from NASA's LRO maps (colour + elevation), in tonight's phase or a chosen one.
 *
 *  - Lommel-Seeliger reflectance (the real regolith law: a full Moon stays bright to the limb, the
 *    terminator is sharp), not Lambert.
 *  - Relief from the elevation map: per-pixel normals, plus shadows marched towards the Sun near
 *    the terminator, so crater walls throw long shadows and peaks catch light past it.
 *  - Earthshine on the night side, libration (the face nods over the month).
 *  - Stars at infinity and small 3D planets on the other walls, lit by the same Sun; an optional
 *    slow camera drift moves the Moon more than the planets and the stars not at all (parallax).
 */
class MoonDraw(private val ctx: Context) : SceneDraw {
    private val def = Scenes.MOON
    private val stars = StarField()
    private val frame = FrameFade()
    private val planets = Planets()
    private val moon = MoonBody(ctx)
    private var noise = 0

    override fun created() {
        stars.created()
        frame.created()
        planets.created()
        moon.created()
        noise = Gfx.noise3D()
    }

    override fun draw(s: SceneView.Snap, tS: Double, w: Int, h: Int): Int {
        val p = s.params
        val now = System.currentTimeMillis()
        val real = Moon.phase(now)
        val fixed = Moon.fixedAngle(def.option(p, "phase"))
        val angle = fixed ?: real.angleDeg
        val waxing = if (fixed != null) true else real.waxing
        val L = Moon.sunDir(angle, waxing)
        val lib = Moon.libration(now)
        val rPx = SkyLayout.heroRadius(def.option(p, "size"), 0.89) * s.heroFit // clear of the frame fade
        val motion = def.option(p, "motion")
        val drift = motion != "still"
        // Orbiter view (plan v8, 8.4, the default): the Moon turns under a fixed Sun, so craters
        // move through the terminator. "Tonight" keeps the real pose.
        val orbit = if (motion == "orbit" && fixed != null) 360.0 * (tS % ORBIT_S) / ORBIT_S else 0.0
        val density = when (def.option(p, "stars")) { "off" -> 0f; "many" -> 1f; else -> 0.45f }
        val left = s.left(SkyLayout.W)

        // As a lamp: eased brightness x the replicated fade in/out (plan light-fixtures v7, 5.1/5.2).
        val gain = if (s.light != null) Lamp.current.level.toDouble() else 1.0

        val (mx, my) = if (drift) SkyLayout.drift(tS, 1.0) else Pair(0.0, 0.0)
        val cx = (s.hero * SkyLayout.W - left + mx).toFloat()
        val cy = (SkyLayout.HERO_Y + my).toFloat()

        // Stars, with the Moon's small glow (scaled by how much of it is lit).
        val lit = ((1 + cos(Math.toRadians(angle))) / 2).toFloat()
        val glow = 0.018f * lit
        if (GpuTimer.mark("moon:stars")) stars.draw(left.toFloat(), density, 0f, 0f, cx, cy, rPx.toFloat(), floatArrayOf(glow * 0.9f, glow * 0.93f, glow), gain.toFloat())
        var count = 0

        if (GpuTimer.mark("moon:planets") && def.option(p, "planets") == "on") {
            val (px, py) = if (drift) SkyLayout.drift(tS, 0.35) else Pair(0.0, 0.0)
            for (pl in SkyLayout.planets(kotlin.math.ceil(s.total - 1e-9).toInt())) {
                val x = pl.x - left + px
                val reach = pl.r * 2.4
                if (x + reach < 0 || x - reach > s.span * SkyLayout.W) continue
                val pL = SkyLayout.planetLight(pl.kind, L[0].toDouble())
                val lf = floatArrayOf(pL[0].toFloat(), pL[1].toFloat(), pL[2].toFloat())
                planets.draw(pl, x.toFloat(), (pl.y + py).toFloat(), tS, lf, noise, gain.toFloat() * 0.9f)
                count++
            }
        }

        val half = 1.03f
        if (cx + half * rPx < 0 || cx - half * rPx > SkyLayout.W) { frame.draw(); return count }
        val bodyOn = GpuTimer.mark("moon:body")
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        if (bodyOn) moon.drawCached(cx, cy, rPx.toFloat(), Glsl.WALL_W, Glsl.WALL_H, half, angle, waxing, lib.lonDeg + orbit, lib.latDeg, gain.toFloat())
        glDisable(GL_BLEND)
        if (GpuTimer.mark("moon:frame")) frame.draw()
        return count + 1
    }

    override fun stopped() { moon.release() }

    private companion object {
        /** One turn of the orbiter view: ~1.5 px/s at the centre of a wall-high Moon, visibly alive. */
        const val ORBIT_S = 1440.0
    }
}
