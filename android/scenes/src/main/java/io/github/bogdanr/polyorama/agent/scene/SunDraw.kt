package io.github.bogdanr.polyorama.agent.scene

import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.scene.gfx.FrameFade
import io.github.bogdanr.polyorama.agent.scene.gfx.Gfx
import io.github.bogdanr.polyorama.agent.scene.gfx.Glsl
import io.github.bogdanr.polyorama.agent.scene.gfx.StarField
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.sky.SkyLayout
import io.github.bogdanr.polyorama.core.sky.Sun
import io.github.bogdanr.polyorama.core.sky.V3
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Light Studio "Soare" (plan light-fixtures v7, D6/D7): a 3D Sun, as big as the wall height
 * allows, on the hero wall (never split by a seam).
 *
 *  - **Body** (a quad around the disc only): a true sphere computed per pixel. Rotating surface
 *    (faster at the equator) sampled from a tileable 3D noise volume *on the sphere*: no seams,
 *    no pole pinch, no textures in the APK. Spots with umbra and filamentary penumbra, faculae
 *    and plage, limb darkening and reddening. Prominences are 3D curtains standing on the
 *    rotating surface: bright against space at the limb, dark filaments on the disc, hidden
 *    correctly once they turn behind it.
 *  - **Sky** (full screen, every wall): the glare/corona around the disc and the eruption's CME
 *    front, which leaves the hero wall and crosses onto the side walls.
 *
 * Styles: H-alpha (orange chromosphere, the default), visible light (white, spots, the lamp),
 * eclipse (black disc, pink prominences, pearly corona, stars). Every frame is
 * f(seed, show time, settings): the walls agree with no messages.
 */
class SunDraw(private val ctx: android.content.Context) : SceneDraw {
    private val def = Scenes.SUN
    private val stars = StarField()
    private val frame = FrameFade()
    private val rope = io.github.bogdanr.polyorama.agent.scene.gfx.EruptionRope()
    private val disc = io.github.bogdanr.polyorama.agent.scene.gfx.DiscCache()
    private val discKey = DoubleArray(8) { Double.NaN }
    private var body = 0
    private var sky = 0
    private var polar = 0
    private var vao = 0
    private var noise = 0
    private var polarTex = 0
    /** The real chromosphere in H-alpha (NSO/GONG, tools/make_sun_assets.py), equirect, 128 = quiet. */
    private var haTex = 0
    private var polarFbo = 0
    private val ub = HashMap<String, Int>()
    private val us = HashMap<String, Int>()
    private val up = HashMap<String, Int>()

    private var cacheKey = ""
    private var spots: List<Sun.Spot> = emptyList()
    private var proms: List<Sun.Prominence> = emptyList()
    private val spotBuf = FloatArray(Sun.MAX_SPOTS * 4)
    private val strokes = FloatArray(SLOTS * K * 4)
    private val sinfo = FloatArray(SLOTS * K)
    private val boxes = FloatArray(SLOTS * 4)
    private val pbright = FloatArray(SLOTS)

    @Volatile private var want = 15
    override val wantFps: Int get() = want

    override fun created() {
        stars.created()
        frame.created()
        rope.created()
        body = Gl.program(VS_BODY_RES, FS_BODY)
        sky = Gl.program(VS_SKY, FS_SKY)
        polar = Gl.program(Glsl.VS_FULL, FS_POLAR)
        vao = Gfx.vao()
        noise = Gfx.noise3D()
        haTex = Gfx.texture(ctx, "sky/sun_halpha.webp")
        for (n in listOf("u_body", "u_half", "u_style", "u_t", "u_gain", "u_noise", "u_spots", "u_nSpots",
            "u_stroke", "u_sinfo", "u_box", "u_pb", "u_nProm", "u_flare", "u_flareK", "u_turn", "u_ha", "u_res", "u_part")) ub[n] = glGetUniformLocation(body, n)
        for (n in listOf("u_body", "u_half", "u_style", "u_t", "u_gain", "u_noise", "u_polar", "u_cme", "u_cmeK", "u_box")) us[n] = glGetUniformLocation(sky, n)
        for (n in listOf("u_t", "u_noise")) up[n] = glGetUniformLocation(polar, n)
        // The corona in polar coordinates (angle x radius), redrawn each frame: the full-screen
        // pass then does one 2D fetch instead of three 3D ones (eclipse ran 9.5 of 15 fps on p2).
        polarTex = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, polarTex)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, POLAR_W, POLAR_H, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        polarFbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
        glBindFramebuffer(GL_FRAMEBUFFER, polarFbo)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, polarTex, 0)
        val st = glCheckFramebufferStatus(GL_FRAMEBUFFER)
        if (st != GL_FRAMEBUFFER_COMPLETE) SceneStats.err("sun: corona FBO status $st")
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
        cacheKey = ""
    }

    override fun draw(s: SceneSnap, tS: Double, w: Int, h: Int): Int {
        val p = s.params
        val style = when (def.option(p, "style")) { "visible" -> 1; "eclipse" -> 2; else -> 0 }
        val activity = when (def.option(p, "activity")) { "calm" -> 0; "active" -> 2; else -> 1 }
        val turnS = if (def.option(p, "rotation") == "show") 600.0 else 7200.0
        val every = Sun.everyS(def.option(p, "eruptions"))
        // The eclipse is about its corona: a smaller disc lets the whole corona fit inside the
        // wall (at 0.86 it ran into the top and bottom edges on p2, 23:40).
        val rPx = SkyLayout.heroRadius(def.option(p, "size"), if (style == 2) 0.52 else 0.86) * s.heroFit
        val left = s.left(SkyLayout.W)
        val cx = (s.hero * SkyLayout.W - left).toFloat()
        val cy = SkyLayout.HERO_Y.toFloat()

        // As a lamp: eased brightness x the replicated fade in/out (plan light-fixtures v7, 5.1/5.2).
        var gain = if (s.light != null) Lamp.current.level.toDouble() else 1.0

        val key = "${s.seed}/$activity"
        if (key != cacheKey) {
            spots = Sun.spots(s.seed, activity)
            proms = Sun.prominences(s.seed, activity)
            cacheKey = key
        }
        spotBuf.fill(0f)
        spots.forEachIndexed { i, sp ->
            spotBuf[i * 4] = sp.dir.x.toFloat(); spotBuf[i * 4 + 1] = sp.dir.y.toFloat()
            spotBuf[i * 4 + 2] = sp.dir.z.toFloat(); spotBuf[i * 4 + 3] = sp.radius.toFloat()
        }

        // Prominences: quiescent ones turn with the Sun; the eruption's curtain is the last slot.
        val e = if (every > 0) Sun.eruption(s.seed, every, tS) else null
        var n = 0
        // Quiescent prominences: hedgerows of fine threads ([rope]), not the old stroke curtains.
        rope.begin()
        if (style != 1) for ((qi, pr) in proms.withIndex()) {
            // One rigid angle per prominence (rate at its mid latitude): per-point rates would shear
            // the filament across the disc after hours of differential rotation.
            val mid = (pr.a + pr.b).unit()
            val a = Sun.angle(asin(mid.y.coerceIn(-1.0, 1.0)), tS, turnS)
            rope.quiet(Sun.toViewAt(pr.a, a), Sun.toViewAt(pr.b, a), pr.height, if (style == 2) 0.55f else 1.1f,
                s.seed * 31 + qi, tS, cx, cy, rPx.toFloat())
        }
        // The eruption itself (rope, flare ribbons, arcade) is [rope], drawn after the disc: the old
        // curtain of strokes read as a comb, the flare as two white bars (owner 2026-11-03).
        want = if (e != null) 20 else 15

        val t = (tS % 7200.0).toFloat()
        // The CME is white light scattered by the corona: only the eclipse shows it.
        val cme = e != null && e.cmeLevel > 0.0 && style == 2
        // Glow, corona and CME on a quad around the Sun only, fading to exactly 0 inside it: the
        // rest of every wall is never drawn, so it stays black (plan v8, 8.1). A CME needs the
        // whole strip of walls while it runs.
        val skyHalf = if (cme) 14f else if (style == 2) CORONA_MAX else GLOW_MAX
        // The sky's rectangle in solar radii (x0, y0, x1, y1): the glow's square, plus during a CME
        // only where it lights anything (snappy plan v1: the 14-radius square covered every 1080p
        // wall, 175 ms a frame on the HY450). Front, sheath and cavity are exactly 0 past 1.6 shell
        // radii from the shell centre (the front's Gaussian is e^-64 there); the core's Gaussian
        // is gone 3.5 widths from its own centre.
        val box = floatArrayOf(-skyHalf, -skyHalf, skyHalf, skyHalf)
        if (cme && "sun:fullbox" !in GpuTimer.skip) { // the bench can ask for the old square
            val base = if (style == 2) CORONA_MAX else GLOW_MAX
            box[0] = -base; box[1] = -base; box[2] = base; box[3] = base
            fun add(x: Double, y: Double, r: Double) {
                box[0] = minOf(box[0], (x - r).toFloat()); box[1] = minOf(box[1], (y - r).toFloat())
                box[2] = maxOf(box[2], (x + r).toFloat()); box[3] = maxOf(box[3], (y + r).toFloat())
            }
            val qx = if (e!!.halo) 0.0 else e.dirX * e.cmeDist
            val qy = if (e.halo) 0.0 else e.dirY * e.cmeDist
            add(qx, qy, 1.77 * e.cmeRadius) // the front's fall (width 0.16) is e^-20 by 1.72
            for (i in 0..1) box[i] = box[i].coerceAtLeast(-skyHalf)
            for (i in 2..3) box[i] = box[i].coerceAtMost(skyHalf)
        }
        glBindVertexArray(vao)
        if (style == 2) {
            GpuTimer.mark("sun:polar")
            glBindFramebuffer(GL_FRAMEBUFFER, polarFbo)
            glViewport(0, 0, POLAR_W, POLAR_H)
            glDisable(GL_BLEND)
            glUseProgram(polar)
            glUniform1f(up["u_t"]!!, t)
            bindNoise(up["u_noise"]!!)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            Gl.bindTarget()
            glViewport(0, 0, w, h)
            if (GpuTimer.mark("sun:stars")) stars.draw(left.toFloat(), 0.35f, 0f, 0f, cx, cy, rPx.toFloat() * 1.6f, ZERO, 0.8f)
        }
        glBindVertexArray(vao)
        if (cx + box[2] * rPx > 0 && cx + box[0] * rPx < SkyLayout.W) {
            val skyOn = GpuTimer.mark("sun:sky")
            glEnable(GL_BLEND)
            glBlendFunc(GL_ONE, GL_ONE)
            glUseProgram(sky)
            glUniform3f(us["u_body"]!!, cx, cy, rPx.toFloat())
            glUniform4f(us["u_box"]!!, box[0], box[1], box[2], box[3])
            glUniform1i(us["u_style"]!!, style)
            glUniform1f(us["u_t"]!!, t)
            glUniform1f(us["u_gain"]!!, gain.toFloat())
            if (cme) {
                glUniform4f(us["u_cme"]!!, e!!.dirX.toFloat(), e.dirY.toFloat(), e.cmeDist.toFloat(), e.cmeRadius.toFloat())
                glUniform2f(us["u_cmeK"]!!, e.cmeLevel.toFloat(), if (e.halo) 1f else 0f)
            } else glUniform2f(us["u_cmeK"]!!, 0f, 0f)
            bindNoise(us["u_noise"]!!)
            glActiveTexture(GL_TEXTURE1)
            glBindTexture(GL_TEXTURE_2D, polarTex)
            glUniform1i(us["u_polar"]!!, 1)
            glActiveTexture(GL_TEXTURE0)
            if (skyOn) glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        }

        // The body, only where it can be: skipped on walls it can't reach.
        // Off the disc only the spicule fringe (< 0.08 radii) is left here: prominences are [rope].
        val half = 1.1f
        if (cx + half * rPx > -1 && cx - half * rPx < SkyLayout.W + 1) {
            val bodyOn = GpuTimer.mark("sun:body")
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
            glUseProgram(body)
            glUniform3f(ub["u_body"]!!, cx, cy, rPx.toFloat())
            glUniform1f(ub["u_half"]!!, half)
            glUniform1i(ub["u_style"]!!, style)
            glUniform1f(ub["u_t"]!!, t)
            glUniform1f(ub["u_turn"]!!, (2 * PI * tS / turnS % (2 * PI * 1000)).toFloat())
            glUniform1f(ub["u_gain"]!!, gain.toFloat())
            glUniform4fv(ub["u_spots"]!!, Sun.MAX_SPOTS, spotBuf, 0)
            glUniform1i(ub["u_nSpots"]!!, spots.size)
            glUniform4fv(ub["u_stroke"]!!, SLOTS * K, strokes, 0)
            glUniform1fv(ub["u_sinfo"]!!, SLOTS * K, sinfo, 0)
            glUniform4fv(ub["u_box"]!!, SLOTS, boxes, 0)
            glUniform1fv(ub["u_pb"]!!, SLOTS, pbright, 0)
            glUniform1i(ub["u_nProm"]!!, n)
            if (e != null && false && e.flare > 0.0) {   // (off; K2 smart-casts e only before the constant)
                val a = e.curtain.a; val b = e.curtain.b
                glUniform4f(ub["u_flare"]!!, a.x.toFloat(), a.y.toFloat(), b.x.toFloat(), b.y.toFloat())
                glUniform2f(ub["u_flareK"]!!, e.flare.toFloat(), (0.015 + 0.05 * ((e.tS - Sun.FLARE_S) / 20.0).coerceIn(0.0, 1.0)).toFloat())
            } else glUniform2f(ub["u_flareK"]!!, 0f, 0f)
            bindNoise(ub["u_noise"]!!)
            glActiveTexture(GL_TEXTURE2)
            glBindTexture(GL_TEXTURE_2D, haTex)
            glUniform1i(ub["u_ha"]!!, 2)
            glActiveTexture(GL_TEXTURE0)
            val turn = 2 * PI * tS / turnS % (2 * PI * 1000)
            val k = w / SkyLayout.W.toFloat()          // wall px -> target px
            val sz = if (style == 2) 0 else disc.sizeFor(rPx.toFloat() * k, half)
            if (bodyOn && sz > 0) {
                // The surface from its cache, redrawn once it turned or moved half a pixel (or the
                // brightness changed); the spicule fringe, alive every frame, drawn over it.
                val stale = discKey[0] != cx * k.toDouble() || discKey[1] != cy * k.toDouble() || discKey[2] != rPx * k ||
                    discKey[3] != style.toDouble() || kotlin.math.abs(turn - discKey[4]) * rPx * k >= 0.5 ||
                    discKey[5] != gain || discKey[6] != (s.seed * 3 + activity).toDouble() || discKey[7] != w * 10000.0 + h
                if (stale) {
                    disc.render(cx * k, cy * k, sz) { lx, ly, size ->
                        glUniform3f(ub["u_body"]!!, lx, ly, rPx.toFloat() * k)
                        glUniform2f(ub["u_res"]!!, size.toFloat(), size.toFloat())
                        glUniform1i(ub["u_part"]!!, 1)
                        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
                    }
                    discKey[0] = cx * k.toDouble(); discKey[1] = cy * k.toDouble(); discKey[2] = rPx * k; discKey[3] = style.toDouble()
                    discKey[4] = turn; discKey[5] = gain; discKey[6] = (s.seed * 3 + activity).toDouble(); discKey[7] = w * 10000.0 + h
                }
                glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
                disc.copy(w.toFloat(), h.toFloat())
                glUseProgram(body)
                glBindVertexArray(vao)
                glUniform3f(ub["u_body"]!!, cx, cy, rPx.toFloat())
                glUniform2f(ub["u_res"]!!, SkyLayout.W.toFloat(), SkyLayout.H.toFloat())
                glUniform1i(ub["u_part"]!!, 2)
                if (style != 1) glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            } else if (bodyOn) {
                glUniform2f(ub["u_res"]!!, SkyLayout.W.toFloat(), SkyLayout.H.toFloat())
                glUniform1i(ub["u_part"]!!, 0)
                glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            }
        }
        glBindVertexArray(0)
        glDisable(GL_BLEND)
        if (GpuTimer.mark("sun:eruption")) {
            if (e != null) rope.draw(e, style, cx, cy, rPx.toFloat(), s.seed, tS, gain.toFloat())
            rope.flush(style, cx, cy, rPx.toFloat(), gain.toFloat())
        }
        if (GpuTimer.mark("sun:frame")) frame.draw()
        return 1
    }

    override fun stopped() {
        disc.release()
        java.util.Arrays.fill(discKey, Double.NaN)
    }

    private fun bindNoise(loc: Int) {
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_3D, noise)
        glUniform1i(loc, 0)
    }

    /**
     * Slot [slot] = the curtain [pr] as [K] radial strokes (foot on the surface, top at the
     * local height), projected to the screen in solar radii. A stroke behind the Sun keeps only
     * the part that rises past the limb; one in front is flagged (a dark filament on the disc).
     */
    private fun curtain(slot: Int, pr: Sun.Prominence, toView: (V3) -> V3, bright: Float, tS: Double) {
        var x0 = 9.0; var y0 = 9.0; var x1 = -9.0; var y1 = -9.0
        var prevX = Double.NaN; var prevY = Double.NaN
        for (k in 0 until K) {
            val sK = (k + 0.5) / K
            // Uneven top: arches and tufts, swaying slowly.
            val sway = 0.12 * sin(tS * 0.05 + k * 1.7 + slot * 2.3)
            val hk = pr.height * (0.45 + 0.55 * sin(PI * sK)) * (0.85 + 0.15 * sin(k * 2.9 + slot) + sway)
            val f = toView((pr.a * (1 - sK) + pr.b * sK).unit()).unit()
            val rxy = hypot(f.x, f.y)
            val i = slot * K + k
            var t0 = 0.0
            var front = true
            if (f.z < 0) {
                front = false
                t0 = if (rxy * (1 + hk) <= 1.0 || rxy < 1e-6) 2.0 else ((1 / rxy) - 1) / hk
            }
            if (t0 > 1.0) { sinfo[i] = 0f; continue }
            val fx = f.x * (1 + t0 * hk); val fy = f.y * (1 + t0 * hk)
            val tx = f.x * (1 + hk); val ty = f.y * (1 + hk)
            strokes[i * 4] = fx.toFloat(); strokes[i * 4 + 1] = fy.toFloat()
            strokes[i * 4 + 2] = tx.toFloat(); strokes[i * 4 + 3] = ty.toFloat()
            val gap = if (prevX.isNaN()) 0.02 else hypot(f.x - prevX, f.y - prevY)
            prevX = f.x; prevY = f.y
            val wd = max(0.012, min(0.05, gap * 0.9 + 0.008))
            sinfo[i] = (if (front) wd else -wd).toFloat()
            x0 = min(x0, min(fx, tx) - wd); x1 = max(x1, max(fx, tx) + wd)
            y0 = min(y0, min(fy, ty) - wd); y1 = max(y1, max(fy, ty) + wd)
        }
        boxes[slot * 4] = x0.toFloat(); boxes[slot * 4 + 1] = y0.toFloat()
        boxes[slot * 4 + 2] = x1.toFloat(); boxes[slot * 4 + 3] = y1.toFloat()
        pbright[slot] = bright
    }

    private companion object {
        /** Strokes per curtain, curtain slots (6 quiescent + the eruption). */
        const val K = 8
        const val SLOTS = Sun.MAX_PROMINENCES + 1
        val ZERO = floatArrayOf(0f, 0f, 0f)

        /** Where the glow (H-alpha, visible) and the corona (eclipse) reach exactly 0, in solar radii. */
        const val GLOW_MAX = 1.9f
        // 2.1 (was 3.6): a wall is only ~2 radii wide, so a longer corona hit the frame edge and
        // the frame fade showed as a dark border (p2, 23:35). Smaller quad, fewer pixels too.
        const val CORONA_MAX = 2.0f
        /** Polar corona texture: angle x radius (1 .. CORONA_MAX). */
        const val POLAR_W = 512
        const val POLAR_H = 64

        /**
         * The corona's structure per (angle, radius): R = streamer brightness / 2.5, G = streamer
         * mask, B = outflowing blobs. Streamers hold still for minutes; blobs stream outwards
         * (time-lapse, like SOHO LASCO footage, plan v8 8.3).
         */
        const val FS_POLAR = """#version 300 es
precision highp float;
precision highp sampler3D;
in vec2 v_wp;
uniform float u_t;
uniform sampler3D u_noise;
out vec4 o;
""" + Glsl.LIB + """
void main() {
    float ang = (v_wp.x / 1280.0 - 0.5) * TAU;
    vec2 dir = vec2(cos(ang), sin(ang));
    float rr = 1.0 + v_wp.y / 720.0 * (3.6 - 1.0);
    float slow = u_t * 0.002;
    float st = texture(u_noise, vec3(dir * 0.9, 0.31 + slow)).r;
    vec2 fine = texture(u_noise, vec3(dir * 4.0, 0.77 - slow)).rg;
    float eq = 0.35 + 0.65 * pow(abs(dir.x), 1.5);
    // Uneven streamers: a few long helmets, gaps between them.
    float sm = smoothstep(0.45, 0.8, st * 0.7 + fine.x * 0.3);
    float rays = mix(0.08, 1.8, sm * sm) * eq + (1.0 - eq) * 0.35 * fine.y;
    // Blobs riding out along the streamers: constant in log(r) - t, so they move outwards.
    float blob = texture(u_noise, vec3(dir * 2.5, log(rr) * 1.4 - u_t * 0.03)).r;
    o = vec4(clamp(rays / 2.5, 0.0, 1.0), sm, blob, 1.0);
}"""

        const val FS_BODY = """#version 300 es
precision highp float;
precision highp sampler3D;
in vec2 v_p;
uniform int u_style;          // 0 H-alpha, 1 visible, 2 eclipse
uniform float u_t;
uniform float u_turn;         // equator rotation angle, radians
uniform float u_gain;
uniform sampler3D u_noise;
uniform vec4 u_spots[16];     // body dir, angular radius
uniform int u_nSpots;
uniform vec4 u_stroke[56];    // foot.xy, top.xy (solar radii, view)
uniform float u_sinfo[56];    // half width; > 0 in front of the disc, < 0 behind, 0 none
uniform vec4 u_box[7];
uniform float u_pb[7];
uniform int u_nProm;
uniform vec4 u_flare;         // ribbon footpoints a.xy, b.xy
uniform vec2 u_flareK;        // level, separation
uniform sampler2D u_ha;       // the real H-alpha chromosphere, equirect, 0.5 = quiet
uniform int u_part;           // 0 all, 1 the disc only (its cache), 2 the fringe only
out vec4 o;
""" + Glsl.LIB + Glsl.BOIL + """
const float B0 = 0.10472; // 6 degrees, Sun.B0_DEG

/** View -> body: the inverse of Sun.toView (tilt, then differential rotation). */
vec3 toBody(vec3 n) {
    float c = cos(B0), s = sin(B0);
    vec3 m = vec3(n.x, c * n.y + s * n.z, -s * n.y + c * n.z);
    float s2 = m.y * m.y;
    float a = u_turn * (14.713 - 2.396 * s2 - 1.787 * s2 * s2) / 14.713;
    float ca = cos(a), sa = sin(a);
    return vec3(ca * m.x - sa * m.z, m.y, sa * m.x + ca * m.z);
}

/** Spots (umbra, filamentary penumbra) and the bright faculae/plage around them. */
vec2 spotsAt(vec3 b) {
    float dark = 0.0, fac = 0.0;
    for (int i = 0; i < 16; i++) {
        if (i >= u_nSpots) break;
        vec4 s = u_spots[i];
        float d = length(b - s.xyz) / s.w;
        if (d > 3.2) continue;
        vec3 e1 = normalize(cross(s.xyz, vec3(0.0, 1.0, 0.0)));
        vec3 e2 = cross(s.xyz, e1);
        float ang = atan(dot(b, e2), dot(b, e1));
        // Penumbral filaments with the Evershed outflow running along them (time-lapse).
        float fil = 0.82 + 0.18 * sin(ang * 46.0 + 3.0 * sin(ang * 7.0)) * (0.7 + 0.3 * sin(d * 14.0 - u_t * 0.9 + ang * 5.0));
        float pen = smoothstep(1.0, 0.86, d) * fil;
        float umb = smoothstep(0.46, 0.36, d);
        dark = max(dark, max(pen * 0.55, umb * 0.88));
        // Plage is patchy, never a smooth ring (a white halo on p2, 2026-10-12), and it shimmers.
        float patchy = texture(u_noise, b * 23.0 + vec3(0.0, 0.0, u_t * 0.03)).r;
        fac = max(fac, smoothstep(3.2, 1.1, d) * (1.0 - smoothstep(1.1, 0.95, d)) * smoothstep(0.35, 0.8, patchy));
    }
    return vec2(dark, fac);
}

/** Prominence curtains: x = emission (off the disc), y = absorption (filaments on the disc). */
vec2 curtains(vec2 p, bool onDisc) {
    float em = 0.0, ab = 0.0;
    for (int j = 0; j < 7; j++) {
        if (j >= u_nProm) break;
        vec4 bx = u_box[j];
        if (p.x < bx.x || p.y < bx.y || p.x > bx.z || p.y > bx.w) continue;
        for (int k = 0; k < 8; k++) {
            int i = j * 8 + k;
            float w = abs(u_sinfo[i]);
            if (w == 0.0) continue;
            bool front = u_sinfo[i] > 0.0;
            if (onDisc && !front) continue;
            vec4 s = u_stroke[i];
            vec2 ab2 = s.zw - s.xy;
            float t = clamp(dot(p - s.xy, ab2) / max(dot(ab2, ab2), 1e-7), 0.0, 1.0);
            float d = length(p - s.xy - ab2 * t);
            if (d > w) continue;
            // Fine threads and knots with plasma flowing along them: up the even curtains,
            // draining down (coronal rain) the odd ones, a few seconds per loop on the wall.
            vec2 along = ab2 / max(length(ab2), 1e-5) * ((j - (j / 2) * 2) == 0 ? 1.0 : -1.0);
            float thr = texture(u_noise, vec3(p * 7.0 - along * u_t * 0.20, u_t * 0.004 + float(j) * 0.37)).r;
            float knot = texture(u_noise, vec3(p * 2.3 + 0.5 - along * u_t * 0.12, u_t * 0.002 + float(k) * 0.13)).g;
            float dens = smoothstep(w, w * 0.2, d) * (1.0 - 0.55 * t) * (0.35 + 1.3 * thr * knot);
            if (onDisc) ab = max(ab, dens);
            else em = max(em, dens * u_pb[j]);
        }
    }
    return vec2(em, ab);
}

/** Flare ribbons: two bright strands either side of the erupting filament's foot line. */
float ribbons(vec2 p) {
    if (u_flareK.x <= 0.0) return 0.0;
    vec2 a = u_flare.xy, b = u_flare.zw;
    vec2 ab2 = b - a;
    float t = dot(p - a, ab2) / dot(ab2, ab2);
    vec2 q = a + ab2 * clamp(t, 0.0, 1.0);
    vec2 nrm = normalize(vec2(-ab2.y, ab2.x));
    float n = dot(p - q, nrm);
    float along = smoothstep(-0.05, 0.12, t) * smoothstep(1.05, 0.88, t);
    float rib = exp(-pow((abs(n) - u_flareK.y) / 0.008, 2.0));
    float grain = 0.6 + 0.8 * texture(u_noise, vec3(p * 9.0, 0.71)).g;
    return u_flareK.x * along * rib * grain;
}

void main() {
    float aa = fwidth(v_p.x) * 1.2;
    float r = length(v_p);
    float cov = coverage(r, aa);
    float covF = cov; // the disc's own edge coverage: the fringe fades under it (both passes)
    vec3 col = vec3(0.0);
    float alpha = 0.0;
    // Eclipse prominences stay below the tone curve's shoulder, or they print white (p2).
    vec3 promCol = u_style == 2 ? vec3(1.000000, 0.070740, 0.172611) * 0.55 : vec3(1.000000, 0.148302, 0.009423) * 1.25;

    if (u_part == 2) {
        // The fringe pass over the cached disc: nothing of the disc here.
        if (r < 1.0 - aa) discard;
        cov = 0.0;
    }
    if (cov > 0.0 && u_style == 2) {
        // Eclipse: the Moon's black disc in front; none of the surface work (snappy plan v1).
        alpha = cov;
    } else if (cov > 0.0) {
        vec3 n = sphereAt(v_p);
        float mu = n.z;
        vec3 b = toBody(n);
        vec2 sf = spotsAt(b);
        vec3 disc;
        if (u_style == 1) {
            // White light: granulation boiling as in an SDO time-lapse (a granule lives ~3 s on
            // the wall), foreshortened towards the limb; strong limb darkening and reddening.
            // Photographed through a white-light filter the granules are below a wall pixel: only a
            // faint fine grain (the old cells read as polka dots, owner 2026-11-03). Yellow-white
            // in the centre, darkening and reddening to the limb.
            float g = hash13(floor(b * 700.0)); // a grain that turns with the surface (cheap: no 3D fetch)
            float gran = mix(1.0, 0.955 + 0.09 * g, 0.3 + 0.7 * mu);
            float sg = texture(u_noise, b * 9.0 + vec3(0.0, u_t * 0.003, 0.0)).r;
            gran *= 0.985 + 0.03 * sg;
            float ld = 0.30 + 0.93 * mu - 0.23 * mu * mu;
            vec3 tint = mix(vec3(1.000000, 0.400000, 0.120000), vec3(1.000000, 0.930000, 0.780000), pow(mu, 0.45));
            float fac = sf.y * 0.35 * pow(1.0 - mu, 1.5);
            disc = tint * ld * gran * (1.0 - sf.x) * 0.82 + tint * fac;
        } else if (u_style == 0) {
            // H-alpha: the real chromosphere (GONG filtergrams: network, fibrils, plage,
            // filaments, spots), turning with the Sun, alive with a faint boil; brighter plasma
            // shades from deep red-orange towards yellow, as in an H-alpha photograph.
            float s = (texture(u_ha, equirect(b)).r - 0.5) * 2.0;
            float ld = 0.62 + 0.38 * mu;
            float L = max(ld * (1.0 + 0.62 * s) * (1.0 - sf.x * 0.7), 0.0);
            disc = vec3(L, 0.20 * pow(L, 1.8), 0.012 * L * L * L) * 1.1;
            disc += vec3(1.000000, 0.349351, 0.060778) * sf.y * 0.22;
            vec2 cu = curtains(v_p, true);
            disc *= 1.0 - 0.62 * cu.y;
            disc += vec3(1.000000, 0.832402, 0.531049) * ribbons(v_p) * 1.6;
        } else {
            // Eclipse: the Moon's black disc in front.
            disc = vec3(0.0);
        }
        if (u_style == 1) disc += vec3(1.0, 0.97, 0.9) * ribbons(v_p) * 0.8;
        col = disc * cov;
        alpha = cov;
    }
    if (u_part == 1) {
        if (cov <= 0.0) discard;
    } else if (u_style != 1) {
        // The chromosphere: a fringe of spicules, thin jets that rise and fall in 1-2 s.
        float ang = atan(v_p.y, v_p.x);
        vec2 cs = vec2(cos(ang), sin(ang));
        // Short (<= ~1.5% of the radius): taller ones read as a flame ring, not a chromosphere.
        float hgt = max(r - 1.0, 0.0);
        float chrom = 0.0;
        if (hgt < 0.08) {
            // Fine jets (many per degree of limb), not the coarse noise's blocky steps.
            float j1 = texture(u_noise, vec3(cs * 11.0, u_t * 0.05)).r;
            float j2 = texture(u_noise, vec3(cs * 2.5 + 4.0, u_t * 0.015)).r;
            float jh = 0.003 + 0.009 * pow(clamp(j1 * 1.8 - 0.4, 0.0, 1.0), 2.0) * (0.5 + j2);
            chrom = exp(-hgt / jh) * (1.0 - covF) * step(1.0 - aa, r);
        }
        vec2 cu = r > 1.0 - aa ? curtains(v_p, false) : vec2(0.0);
        // Off the disc with no spicule and no curtain here: nothing to draw (most of the quad).
        if (cov <= 0.0 && chrom <= 0.0 && cu.x <= 0.0) discard;
        col += promCol * (chrom * (u_style == 2 ? 1.2 : 0.8) + cu.x * (0.9 + 0.6 * exp(-hgt * 6.0)));
    } else if (cov <= 0.0) discard; // white light: nothing off the disc
    o = vec4(finish(col * u_gain, gl_FragCoord.xy) * step(0.0005, max(alpha, max(col.r, col.g))), alpha);
}"""

        /** [Glsl.VS_BODY] on a target of any size: `u_body` in px of `u_res` (y up). */
        const val VS_BODY_RES = """#version 300 es
uniform vec3 u_body;
uniform float u_half;
uniform vec2 u_res;
out vec2 v_p;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1)) * 2.0 - 1.0;
    v_p = c * u_half;
    vec2 wp = u_body.xy + v_p * u_body.z;
    gl_Position = vec4(wp / u_res * 2.0 - 1.0, 0.0, 1.0);
}"""

        /** [Glsl.VS_BODY] over a rectangle `u_box` (x0, y0, x1, y1 in solar radii round the disc). */
        const val VS_SKY = """#version 300 es
uniform vec3 u_body;
uniform vec4 u_box;
out vec2 v_p;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    v_p = mix(u_box.xy, u_box.zw, c);
    vec2 wp = u_body.xy + v_p * u_body.z;
    gl_Position = vec4(wp / vec2(1280.0, 720.0) * 2.0 - 1.0, 0.0, 1.0);
}"""

        const val FS_SKY = """#version 300 es
precision highp float;
precision highp sampler3D;
in vec2 v_p;             // solar radii from the disc centre (y up)
uniform int u_style;
uniform float u_t;
uniform float u_gain;
uniform sampler3D u_noise;
uniform sampler2D u_polar;
uniform vec4 u_cme;      // direction xy, centre distance, shell radius (solar radii)
uniform vec2 u_cmeK;     // level, halo
out vec4 o;
""" + Glsl.LIB + """
void main() {
    vec2 d = v_p;
    float r = length(d);
    vec3 col = vec3(0.0);
    float x = max(r - 1.0, 0.0);
    vec2 dir = d / max(r, 1e-4);
    float outside = smoothstep(0.995, 1.01, r);
    // Does the CME light this pixel? Its front and sheath need the lobe and rr < 1.75 (the front's
    // fall, width 0.16, is e^-20 past 1.72), the cavity only
    // darkens the corona (rr < 0.98, r < 1.92). Elsewhere it adds exactly 0: the fast paths below
    // (snappy plan v1: during a CME the whole box took the slow path, ~80 ms at 1080p).
    bool cmeHere = false;
    if (u_cmeK.x > 0.0) {
        vec2 cq = u_cmeK.y > 0.5 ? vec2(0.0) : u_cme.xy * u_cme.z;
        vec2 ce = d - cq;
        float crr = length(ce) / u_cme.w;
        bool lobed = u_cmeK.y > 0.5 || dot(ce, u_cme.xy) > -0.55 * length(ce);
        bool coreOn = false;
        cmeHere = (lobed && crr < 1.75) || coreOn || (crr < 0.98 && r < 1.92);
    }
    // Snappy plan v1, the plain glows (no CME): one colour times a radial falloff, so the output is
    // the colour's own sRGB times falloff^(1/2.2) while the tone curve is linear (< 0.7), exactly
    // what finish() gives, without three pow for fromSrgb and three for toSrgb per pixel. Nothing
    // inside the disc or past the glow's end (it covered most of a 1080p wall).
    if (u_style < 2 && !cmeHere) {
        float cut = u_style == 0 ? 1.85 : 1.8;
        if (outside <= 0.0 || r >= cut) discard;
        float g = u_style == 0
            ? (0.20 * exp(-x * 10.0) + 0.012 * exp(-x * 3.0)) * outside * (1.0 - smoothstep(1.3, 1.85, r))
            : (0.36 * exp(-x * 14.0) + 0.010 * exp(-x * 3.0)) * outside * (1.0 - smoothstep(1.25, 1.8, r));
        g *= u_gain;
        if (g < 0.7) {
            vec3 c = (u_style == 0 ? vec3(1.0, 0.42, 0.10) : vec3(1.0, 0.90, 0.74)) * pow(g, 1.0 / 2.2);
            float lit = smoothstep(0.5 / 255.0, 3.0 / 255.0, max(c.r, max(c.g, c.b)));
            o = vec4(max(c + dither(gl_FragCoord.xy) * lit, 0.0), 1.0);
            return;
        }
    }
    if (u_style == 2 && !cmeHere) {
        // The corona without a CME: one colour (sRGB 1.0, 0.97, 0.93) times a scalar, the same
        // shortcut as the glows above; nothing inside the disc or past 1.92 radii.
        if (outside <= 0.0 || r >= 1.92) discard;
        float rr = max(r, 1.0);
        vec3 pc = texture(u_polar, vec2(atan(dir.y, dir.x) / TAU + 0.5, (rr - 1.0) / 2.6)).rgb;
        float g = (0.85 * pow(rr, -7.0) + 0.11 * pow(rr, mix(-3.4, -2.3, pc.g)) * pc.r * 2.5 * (0.55 + 0.9 * pc.b))
            * outside * (1.0 - smoothstep(1.3, 1.92, r)) * u_gain;
        if (g < 0.7) {
            vec3 c = vec3(1.0, 0.97, 0.93) * pow(g, 1.0 / 2.2);
            float lit = smoothstep(0.5 / 255.0, 3.0 / 255.0, max(c.r, max(c.g, c.b)));
            o = vec4(max(c + dither(gl_FragCoord.xy) * lit, 0.0), 1.0);
            return;
        }
    }
    vec3 tint;
    // Past each glow's end its term is exactly 0 (the CME's pixels out there skip it).
    if (r >= (u_style == 0 ? 1.85 : u_style == 1 ? 1.8 : 1.92)) {
    } else if (u_style == 0) {
        tint = fromSrgb(vec3(1.0, 0.42, 0.10));
        // Tight glow, reaching exactly 0 well inside the quad: black wall around it (v8 8.1).
        col = tint * (0.20 * exp(-x * 10.0) + 0.012 * exp(-x * 3.0)) * outside * (1.0 - smoothstep(1.3, 1.85, r));
    } else if (u_style == 1) {
        tint = fromSrgb(vec3(1.0, 0.90, 0.74));
        col = tint * (0.36 * exp(-x * 14.0) + 0.010 * exp(-x * 3.0)) * outside * (1.0 - smoothstep(1.25, 1.8, r));
    } else {
        // The corona from the polar texture: streamers, gaps, blobs streaming outwards;
        // brightness ~ r^-7 near the limb, ~ r^-2.5 further out, 0 by 3.5 radii.
        tint = fromSrgb(vec3(1.0, 0.97, 0.93));
        float rr = max(r, 1.0);
        vec3 pc = texture(u_polar, vec2(atan(dir.y, dir.x) / TAU + 0.5, (rr - 1.0) / 2.6)).rgb;
        float rays = pc.r * 2.5;
        float inner = 0.85 * pow(rr, -7.0);
        float outer = 0.11 * pow(rr, mix(-3.4, -2.3, pc.g)) * rays * (0.55 + 0.9 * pc.b);
        col = tint * (inner + outer) * outside * (1.0 - smoothstep(1.3, 1.92, r));
    }
    // The CME: a bright front, a dark cavity, a bright core; it crosses onto the side walls.
    if (cmeHere) {
        vec2 q = u_cmeK.y > 0.5 ? vec2(0.0) : u_cme.xy * u_cme.z;
        vec2 e = d - q;
        float rr = length(e) / u_cme.w;
        float lobe = u_cmeK.y > 0.5 ? 1.0 : smoothstep(-0.55, 0.45, dot(e / max(length(e), 1e-4), u_cme.xy));
        // Photographed CMEs are faint and diffuse: a broad bright loop streaked radially (its
        // plasma follows the field), not a crisp ring; the core is the rope itself (EruptionRope).
        float ang = atan(e.y, e.x) / TAU;
        float struc = 0.55 + 0.9 * texture(u_noise, vec3(ang * 7.0, rr * 0.35, u_t * 0.002)).r;
        // A bulb, not a ring: filled, brightening towards its edge, then a quick fall outside.
        float fr = (rr - 1.0) / 0.16;
        float shell = rr < 1.0 ? 0.25 + 0.75 * rr * rr * rr : exp(-fr * fr);
        float front = shell * smoothstep(0.15, 0.6, rr) * struc * lobe * 0.24; // fainter than the inner corona
        float cavity = smoothstep(0.98, 0.6, rr) * 0.10 * lobe;
        float cr = length(d - u_cme.xy * u_cme.z * 0.82) / (0.22 * u_cme.w);
        float core = 0.0 * cr;
        float sheath = smoothstep(1.7, 1.0, rr) * smoothstep(0.75, 1.0, rr) * 0.08 * lobe * struc;
        float level = u_cmeK.x * smoothstep(1.0, 1.2, r) / (1.0 + 0.12 * u_cme.w);
        vec3 cc = u_style == 0 ? fromSrgb(vec3(1.0, 0.52, 0.2)) : fromSrgb(vec3(1.0, 0.96, 0.9));
        float k = u_style == 1 ? 0.45 : 1.0;
        col = col * (1.0 - cavity * u_cmeK.x) + cc * level * k * (0.9 * front + 0.6 * core + sheath);
    }
    o = vec4(finish(col * u_gain, gl_FragCoord.xy), 1.0);
}"""
    }
}
