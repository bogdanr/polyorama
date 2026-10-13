package io.github.bogdanr.polyorama.agent.scene

import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.core.scene.Cemetery
import io.github.bogdanr.polyorama.core.scene.DeadTree
import io.github.bogdanr.polyorama.core.scene.Scenes
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.min

/**
 * Halloween H1 "Cimitir" (art plan v3): a moonlit hill of graves and dead trees across every
 * wall, low fog drifting through, a lantern wandering between the graves, now and then a flock
 * of crows. Dark first: ground and graves are black; light lives only in the moon, a few stars,
 * the cold rims the moon draws on the silhouettes, the lantern's warm glow and the fog.
 *
 * Cost: what never moves (sky, moon, stars, crest) is drawn once into a texture whenever the
 * room, the wall or a setting that shapes it changes. A frame is then one texture copy, the
 * trees, the far graves (in front of the trees), the fog band, the near graves (in front of the
 * fog), the lantern and the crows.
 *
 * Trees (plan cimitir-trees-sound v2, T3-T5): grown in core ([DeadTree]), drawn every frame as
 * a few hundred thin tapered capsules, so they sway in the shared wind ([Cemetery.wind]): the
 * vertex shader moves each capsule end by its bend weight (0 at the base .. 1 at the tips), the
 * tips a moment behind the trunk, twigs fluttering. Two passes give one clean outline for the
 * whole tree: the first draws every capsule lit by the moon on the side facing it, the second
 * draws them again in black, [RIM_PX] thinner, so only a thin rim survives along the outside of
 * the union (no lit lines inside the tree where limbs join), and limbs thinner than ~3 px stay
 * dark.
 *
 * Frame rate: lantern or crows on the wall, or a gust over its trees, 20 fps; breeze over its
 * trees or fog only, 10; nothing moving, 5.
 */
class CemeteryDraw : SceneDraw {
    private val def = Scenes.CEMETERY
    private val inst: FloatBuffer = ByteBuffer.allocateDirect(MAX_INST * STRIDE).order(ByteOrder.nativeOrder()).asFloatBuffer()

    private var pSky = 0
    private var pStar = 0
    private var pGrave = 0
    private var pFog = 0
    private var pLantern = 0
    private var pCrow = 0
    private var pBlit = 0
    private var pTree = 0
    private var vaoTree = 0
    /** One static instance buffer per tree shape (variant): (buffer, pieces). */
    private val treeBufs = HashMap<Double, Pair<Int, Int>>()
    private var vao = 0
    private var vaoQuad = 0
    private var vbo = 0
    private var fbo = 0
    private var tex = 0
    private var staticKey = ""

    private var graves: List<Cemetery.Grave> = emptyList()
    private var gravesKey = ""
    private var fogA = -1.0
    private var lanA = -1.0
    private var lastT = Double.NaN
    /** Wind level easing after a setting change: from, to, progress 0..1. */
    private var windFrom = -1
    private var windTo = -1
    private var windK = 1.0

    @Volatile override var wantFps = 0
        private set

    override fun created() {
        pSky = Gl.program(VS_FULL, FS_SKY)
        pStar = Gl.program(VS_STAR, FS_STAR)
        pGrave = Gl.program(VS_GRAVE, FS_GRAVE)
        pFog = Gl.program(VS_FULL, FS_FOG)
        pLantern = Gl.program(VS_LANTERN, FS_LANTERN)
        pCrow = Gl.program(VS_CROW, FS_CROW)
        pBlit = Gl.program(VS_FULL, FS_BLIT)
        pTree = Gl.program(VS_TREE, FS_TREE)
        val ids = IntArray(1)
        glGenVertexArrays(1, ids, 0); vaoTree = ids[0]
        treeBufs.clear() // the old context's buffers are gone
        glGenVertexArrays(1, ids, 0); vao = ids[0]
        glGenVertexArrays(1, ids, 0); vaoQuad = ids[0] // no attributes: quads from gl_VertexID
        glGenBuffers(1, ids, 0); vbo = ids[0]
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        glBufferData(GL_ARRAY_BUFFER, MAX_INST * STRIDE, null, GL_STREAM_DRAW)
        glEnableVertexAttribArray(0)
        glVertexAttribPointer(0, 4, GL_FLOAT, false, STRIDE, 0)
        glVertexAttribDivisor(0, 1)
        glEnableVertexAttribArray(1)
        glVertexAttribPointer(1, 4, GL_FLOAT, false, STRIDE, 16)
        glVertexAttribDivisor(1, 1)
        glBindVertexArray(0)
        // A new context: the old texture and framebuffer are gone.
        fbo = 0; tex = 0; staticKey = ""
    }

    private fun u(p: Int, n: String) = glGetUniformLocation(p, n)

    /** Uploads [n] instances from [inst] and draws them as quads with the current program. */
    private fun instances(n: Int) {
        if (n == 0) return
        inst.flip()
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        glBufferData(GL_ARRAY_BUFFER, inst.limit() * 4, inst, GL_STREAM_DRAW)
        glVertexAttribPointer(0, 4, GL_FLOAT, false, STRIDE, 0)
        glVertexAttribPointer(1, 4, GL_FLOAT, false, STRIDE, 16)
        glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, n)
        glBindVertexArray(0)
    }

    private fun fullQuad() {
        glBindVertexArray(vaoQuad)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBindVertexArray(0)
    }

    /** Where this wall is, in screen px: world px -> screen px. */
    private class View(val left: Double, val sx: Double, val sy: Double, val w: Int, val h: Int) {
        fun x(wx: Double) = ((wx - left) * sx).toFloat()
        fun y(wy: Double) = (wy * sy).toFloat()
        /** gl_FragCoord y (up) of world y. */
        fun fy(wy: Double) = (h - wy * sy).toFloat()
    }

    private fun putGrave(g: Cemetery.Grave, v: View) {
        inst.put(v.x(g.x)).put(v.y(g.y)).put((g.height * v.sy).toFloat()).put(g.tilt.toFloat())
        inst.put(g.kind.ordinal.toFloat()).put(g.variant.toFloat()).put(g.depth.toFloat()).put(0f)
    }

    private fun graveUniforms(v: View, moonLight: Float, moon: Triple<Double, Double, Double>, lan: Cemetery.Lantern?, lanI: Float) {
        glUseProgram(pGrave)
        glUniform2f(u(pGrave, "u_res"), v.w.toFloat(), v.h.toFloat())
        glUniform3f(u(pGrave, "u_moon"), v.x(moon.first), v.fy(moon.second), moonLight)
        if (lan != null && lanI > 0f) {
            glUniform4f(u(pGrave, "u_lan"), v.x(lan.x), v.fy(lan.y), lanI, (LANTERN_R * v.sx).toFloat())
            glUniform1f(u(pGrave, "u_lanD"), lan.depth.toFloat())
        } else {
            glUniform4f(u(pGrave, "u_lan"), 0f, 0f, 0f, 1f)
            glUniform1f(u(pGrave, "u_lanD"), 0f)
        }
    }

    /** The tree shape's instance buffer (a, b; ra, rb, wa, wb per piece), built once. */
    private fun treeBuf(variant: Double): Pair<Int, Int> = treeBufs.getOrPut(variant) {
        val segs = DeadTree.grow(variant).segs
        val fb = ByteBuffer.allocateDirect(segs.size * STRIDE).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (s in segs) {
            fb.put(s.ax.toFloat()).put(s.ay.toFloat()).put(s.bx.toFloat()).put(s.by.toFloat())
            fb.put(s.ra.toFloat()).put(s.rb.toFloat()).put(s.wa.toFloat()).put(s.wb.toFloat())
        }
        fb.flip()
        val ids = IntArray(1)
        glGenBuffers(1, ids, 0)
        glBindBuffer(GL_ARRAY_BUFFER, ids[0])
        glBufferData(GL_ARRAY_BUFFER, segs.size * STRIDE, fb, GL_STATIC_DRAW)
        ids[0] to segs.size
    }

    /**
     * This wall's trees, swaying: wind at each tree now and [LAG_S] ago (the crown follows the
     * trunk), two passes for a single outer rim. Returns the number of trees drawn.
     */
    private fun drawTrees(s: SceneView.Snap, v: View, trees: List<Cemetery.Grave>, tS: Double, worldW: Double,
                          moon: Triple<Double, Double, Double>, moonLight: Float): Int {
        if (trees.isEmpty()) return 0
        val dir = Cemetery.windDir(s.seed).toFloat()
        val e = Cemetery.smooth(windK)
        fun wind(x: Double, t: Double): Float {
            val a = Cemetery.wind(s.seed, windFrom, t, x, worldW)
            val b = if (windTo == windFrom) a else Cemetery.wind(s.seed, windTo, t, x, worldW)
            return (a + (b - a) * e).toFloat()
        }
        glUseProgram(pTree)
        glUniform2f(u(pTree, "u_res"), v.w.toFloat(), v.h.toFloat())
        glUniform3f(u(pTree, "u_moon"), v.x(moon.first), v.y(moon.second), moonLight)
        val uTree = u(pTree, "u_tree")
        val uWind = u(pTree, "u_wind")
        val uTm = u(pTree, "u_tm")
        val tw = (tS % TREE_WRAP_S).toFloat()
        glBindVertexArray(vaoTree)
        for (pass in 0..1) {
            val erode = if (pass == 0) 0f else RIM_PX
            for (g in trees) {
                val (buf, n) = treeBuf(g.variant)
                glBindBuffer(GL_ARRAY_BUFFER, buf)
                glEnableVertexAttribArray(0)
                glVertexAttribPointer(0, 4, GL_FLOAT, false, STRIDE, 0)
                glVertexAttribDivisor(0, 1)
                glEnableVertexAttribArray(1)
                glVertexAttribPointer(1, 4, GL_FLOAT, false, STRIDE, 16)
                glVertexAttribDivisor(1, 1)
                glUniform4f(uTree, v.x(g.x), v.y(g.y), (g.height * v.sy).toFloat(), g.tilt.toFloat())
                glUniform4f(uWind, wind(g.x, tS), wind(g.x, tS - LAG_S), dir, (g.variant * 43.0 % 6.2832).toFloat())
                glUniform2f(uTm, tw, erode)
                glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, n)
            }
        }
        glBindVertexArray(0)
        return trees.size
    }

    /** Sky, moon, stars and crest into the texture. */
    private fun drawStatic(s: SceneView.Snap, v: View, worldW: Double, crescent: Boolean, moonLight: Float) {
        if (tex == 0) {
            val ids = IntArray(1)
            glGenTextures(1, ids, 0); tex = ids[0]
            glGenFramebuffers(1, ids, 0); fbo = ids[0]
        }
        glBindTexture(GL_TEXTURE_2D, tex)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, v.w, v.h, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        glBindFramebuffer(GL_FRAMEBUFFER, fbo)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0)
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) SceneStats.err("cemetery: framebuffer incomplete")
        glViewport(0, 0, v.w, v.h)
        glClearColor(0f, 0f, 0f, 1f)
        glClear(GL_COLOR_BUFFER_BIT)

        val moon = Cemetery.moon(worldW)
        val (p1, p2) = Cemetery.crestPhases(s.seed)
        glUseProgram(pSky)
        glUniform2f(u(pSky, "u_res"), v.w.toFloat(), v.h.toFloat())
        glUniform4f(u(pSky, "u_view"), v.left.toFloat(), v.sx.toFloat(), v.sy.toFloat(), Cemetery.H.toFloat())
        glUniform2f(u(pSky, "u_ph"), p1.toFloat(), p2.toFloat())
        glUniform4f(u(pSky, "u_moon"), moon.first.toFloat(), moon.second.toFloat(), moon.third.toFloat(), if (crescent) 1f else 0f)
        glUniform1f(u(pSky, "u_ml"), moonLight)
        fullQuad()

        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        // Stars: only above the crest (the hill hides the rest).
        inst.clear()
        var n = 0
        // Every wall's stars this picture overlaps (a vertical picture can straddle two).
        val first = kotlin.math.floor(s.x0 + 1e-9).toInt()
        val last = kotlin.math.ceil(s.x0 + s.span - 1e-9).toInt() - 1
        val skyStars = (first..maxOf(first, last)).flatMap { Cemetery.stars(s.seed, it, worldW) }
        for ((x, y, b) in skyStars) {
            if (y > Cemetery.crest(s.seed, x) - 14 || n >= MAX_INST) continue
            inst.put(v.x(x)).put(v.y(y)).put((b * (1.15 - 0.5 * moonLight)).toFloat()).put((1.2 + 1.3 * b).toFloat() * v.sx.toFloat())
            inst.put(0f).put(0f).put(0f).put(0f)
            n++
        }
        glUseProgram(pStar)
        glUniform2f(u(pStar, "u_res"), v.w.toFloat(), v.h.toFloat())
        instances(n)

        glDisable(GL_BLEND)
        Gl.bindTarget()
        glViewport(0, 0, v.w, v.h)
    }

    /** This wall's graves (with room for the widest tree). */
    private fun mine(v: View) = graves.filter { it.x > v.left - SLACK && it.x < v.left + Cemetery.W + SLACK }

    override fun draw(s: SceneView.Snap, tS: Double, w: Int, h: Int): Int {
        val p = s.params
        val idx = { key: String -> def.settings[def.index(key)].options.indexOf(def.option(p, key)) }
        val gravesN = idx("graves")
        val fogN = idx("fog")
        val crowsN = idx("crows")
        val windN = idx("wind")
        val lanOn = def.option(p, "lantern") == "on"
        val crescent = def.option(p, "moon") == "crescent"
        val moonLight = if (crescent) 0.6f else 1f

        // The room's world strip (room plan v7): this picture's left edge, its width, the strip.
        val worldW = s.worldW(Cemetery.W)
        val v = View(s.left(Cemetery.W), w / (s.span * Cemetery.W), h / Cemetery.H, w, h)

        val gk = "${s.seed}/$gravesN/${s.total}"
        if (gk != gravesKey) {
            graves = Cemetery.graves(s.seed, gravesN, worldW)
            gravesKey = gk
        }
        val sk = "$gk/${s.x0}/${s.span}/$crescent/$w/$h"
        if (sk != staticKey || tex == 0) {
            drawStatic(s, v, worldW, crescent, moonLight)
            staticKey = sk
        }

        // Local easing (fog thickens, the lantern is lit or put out over ~2 s).
        val dt = if (lastT.isNaN()) 1e9 else (tS - lastT).coerceIn(0.0, 1.0)
        lastT = tS
        val k = min(1.0, dt / EASE_S)
        val (fogMax, fogTop) = Cemetery.fog(fogN)
        fogA = if (fogA < 0) fogMax else fogA + (fogMax - fogA) * k
        val lanT = if (lanOn) 1.0 else 0.0
        lanA = if (lanA < 0) lanT else lanA + (lanT - lanA) * k
        if (windTo < 0) { windFrom = windN; windTo = windN; windK = 1.0 }
        if (windN != windTo) { windFrom = if (windK < 0.5) windFrom else windTo; windTo = windN; windK = 0.0 }
        windK = min(1.0, windK + dt / EASE_S)
        if (windK >= 1.0) windFrom = windTo

        // 1. The still layer.
        glUseProgram(pBlit)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, tex)
        glUniform1i(u(pBlit, "u_tex"), 0)
        fullQuad()

        val moon = Cemetery.moon(worldW)
        val lan = Cemetery.lantern(s.seed, tS, worldW)
        val lanI = (lanA * lan.light).toFloat()
        val lanHere = lanI > 0.01f && lan.x > v.left - LANTERN_R && lan.x < v.left + Cemetery.W + LANTERN_R

        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)

        // 2. Trees on the crest, swaying; then the far graves, which stand in front of them.
        val here = mine(v)
        val trees = here.filter { it.kind == Cemetery.Kind.TREE }
        val nTrees = drawTrees(s, v, trees, tS, worldW, moon, moonLight)
        val far = here.filter { it.kind != Cemetery.Kind.TREE && it.depth < Cemetery.NEAR }
        graveUniforms(v, moonLight, moon, null, 0f)
        inst.clear(); far.take(MAX_INST).forEach { putGrave(it, v) }; instances(min(far.size, MAX_INST))

        // 3. Fog: in front of the far graves, behind the near ones.
        val fogOn = fogA > 0.004
        if (fogOn) {
            glUseProgram(pFog)
            glUniform2f(u(pFog, "u_res"), w.toFloat(), h.toFloat())
            glUniform4f(u(pFog, "u_view"), v.left.toFloat(), v.sx.toFloat(), v.sy.toFloat(), Cemetery.H.toFloat())
            // The fog rolls faster in more wind (one rate per setting: the same on every wall).
            val drift = Cemetery.FOG_DRIFT.getOrElse(windN) { 1.0 }
            glUniform3f(u(pFog, "u_fog"), fogA.toFloat(), fogTop.toFloat(), (tS * drift % FOG_WRAP_S).toFloat())
            glUniform4f(u(pFog, "u_lan"), lan.x.toFloat(), lan.y.toFloat(), if (lanHere) lanI else 0f, LANTERN_R.toFloat())
            glUniform1f(u(pFog, "u_ml"), moonLight)
            // Only the band the fog can reach.
            val top = fogTop - 8
            glEnable(GL_SCISSOR_TEST)
            glScissor(0, 0, w, (h - top * v.sy).toInt().coerceIn(0, h))
            fullQuad()
            glDisable(GL_SCISSOR_TEST)
        }

        // 4. Near graves, split at the lantern's depth: those behind it, the lantern, those in front.
        val near = here.filter { it.depth >= Cemetery.NEAR }
        val behind = if (lanHere) near.filter { it.depth < lan.depth } else near
        val front = if (lanHere) near.filter { it.depth >= lan.depth } else emptyList()
        graveUniforms(v, moonLight, moon, if (lanHere) lan else null, lanI)
        inst.clear(); behind.forEach { putGrave(it, v) }; instances(behind.size)
        if (lanHere) {
            glBlendFunc(GL_ONE, GL_ONE) // light adds up
            glUseProgram(pLantern)
            glUniform2f(u(pLantern, "u_res"), w.toFloat(), h.toFloat())
            glUniform4f(u(pLantern, "u_l"), v.x(lan.x), v.y(lan.y), lanI, (LANTERN_R * v.sx).toFloat())
            glUniform1f(u(pLantern, "u_px"), v.sx.toFloat())
            fullQuad()
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
            graveUniforms(v, moonLight, moon, lan, lanI)
            inst.clear(); front.forEach { putGrave(it, v) }; instances(front.size)
        }

        // 5. Crows, high in the sky.
        val crows = Cemetery.crows(s.seed, crowsN, tS, worldW)
            .filter { it.x > v.left - 2 * it.size && it.x < v.left + Cemetery.W + 2 * it.size }
        if (crows.isNotEmpty()) {
            glUseProgram(pCrow)
            glUniform2f(u(pCrow, "u_res"), w.toFloat(), h.toFloat())
            glUniform3f(u(pCrow, "u_moon"), v.x(moon.first), v.fy(moon.second), moonLight)
            inst.clear()
            for (c in crows) {
                inst.put(v.x(c.x)).put(v.y(c.y)).put((c.size * v.sx).toFloat()).put((c.flap % FLAP_WRAP).toFloat())
                inst.put(c.dir.toFloat()).put(0f).put(0f).put(0f)
            }
            instances(crows.size)
        }
        glDisable(GL_BLEND)

        // Moving parts here: the lantern, crows or a gust in the trees want 20 fps; a breeze in
        // the trees or fog alone 10; a still wall 5. Crows and gusts come from outside the wall,
        // so a still wall checks 5 times a second.
        val windy = windTo > 0 && nTrees > 0
        val gust = windy && Cemetery.gustActive(s.seed, windTo, tS, v.left - SLACK, v.left + Cemetery.W + SLACK, worldW)
        wantFps = when {
            lanHere || crows.isNotEmpty() || gust -> 0
            windy || fogOn -> 10
            else -> 5
        }
        return nTrees + far.size + near.size + (if (lanHere) 1 else 0) + crows.size + (if (fogOn) 1 else 0) + 1
    }

    private companion object {
        const val STRIDE = 8 * 4
        const val MAX_INST = 128
        const val EASE_S = 2.0
        /** Half the widest tree quad (0.8 x 430 px) and its tilt. */
        const val SLACK = 400.0
        /** Lantern light radius, world px. */
        const val LANTERN_R = 190.0
        /** Fog time wraps every 2.7 h (one small jump) to keep float precision in the shader. */
        const val FOG_WRAP_S = 10000.0
        const val FLAP_WRAP = 6283.1853
        /** Tree sway time wraps (one tiny jump every ~1.7 h) to keep float precision. */
        const val TREE_WRAP_S = 6283.1853
        /** The crown follows the wind this many seconds after the trunk. */
        const val LAG_S = 0.8
        /** Width of the moonlit rim on the trees, screen px (second pass erodes this much). */
        const val RIM_PX = 4.0f

        /** A full-screen quad from gl_VertexID (no attributes). */
        const val VS_FULL = """#version 300 es
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    gl_Position = vec4(c * 2.0 - 1.0, 0.0, 1.0);
}"""

        const val FS_BLIT = """#version 300 es
precision mediump float;
uniform sampler2D u_tex;
out vec4 o;
void main() { o = texelFetch(u_tex, ivec2(gl_FragCoord.xy), 0); }"""

        /** Shared helpers: hash, dithering, world coordinates of the fragment. */
        const val COMMON = """
float hash(vec2 p) { return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453); }
// u_view: world x of this wall's left edge, screen px per world px (x, y), wall height.
vec2 world() { return vec2(u_view.x + gl_FragCoord.x / u_view.y, (u_res.y - gl_FragCoord.y) / u_view.z); }
"""

        const val FS_SKY = """#version 300 es
precision highp float;
uniform vec2 u_res;
uniform vec4 u_view;
uniform vec2 u_ph;
uniform vec4 u_moon; // world x, y, radius, crescent
uniform float u_ml;  // moonlight 0..1
out vec4 o;
""" + COMMON + """
void main() {
    vec2 w = world();
    float H = u_view.w;
    float crest = H * (0.58 + 0.028 * sin(w.x * 0.0019 + u_ph.x) + 0.012 * sin(w.x * 0.0053 + u_ph.y));
    float px = 1.0 / u_view.z; // world px per screen px
    vec3 col = vec3(0.0);
    float above = crest - w.y;
    // A faint cold glow low over the hill, so its outline reads against the sky.
    col += vec3(0.020, 0.030, 0.052) * exp(-max(above, 0.0) / 110.0) * (0.5 + 0.5 * u_ml);
    vec2 d = w - u_moon.xy;
    float r = length(d);
    float R = u_moon.z;
    col += vec3(0.62, 0.70, 0.86) * (0.075 * exp(-r / (R * 1.6)) + 0.022 * exp(-r / (R * 7.0))) * u_ml;
    // The moon: full, or a crescent (the dark part keeps a trace of earthshine).
    float disc = 1.0 - smoothstep(R - px, R + px, r);
    float lit = disc;
    if (u_moon.w > 0.5) {
        float r2 = length(d - vec2(R * 0.42, -R * 0.16));
        lit *= smoothstep(R * 0.93 - px, R * 0.93 + px, r2);
    }
    // Maria: a few soft grey patches (not a pattern), and a slightly darker limb.
    vec2 m = d / R;
    float maria = 1.0 - 0.16 * exp(-dot(m - vec2(-0.25, 0.20), m - vec2(-0.25, 0.20)) * 9.0)
                      - 0.12 * exp(-dot(m - vec2(0.18, 0.05), m - vec2(0.18, 0.05)) * 14.0)
                      - 0.10 * exp(-dot(m - vec2(-0.05, -0.35), m - vec2(-0.05, -0.35)) * 12.0)
                      - 0.10 * dot(m, m);
    col = mix(col, vec3(0.012, 0.014, 0.02), disc * 0.85);
    col += vec3(0.93, 0.92, 0.84) * lit * maria;
    // The hill: black, with a thin cold rim along the crest.
    float ground = smoothstep(-px, px, -above);
    float rim = exp(-max(-above, 0.0) / (1.4 * px)) * 0.09 * u_ml;
    col = mix(col, vec3(0.0), ground) + vec3(0.55, 0.62, 0.78) * rim * ground;
    col += (hash(gl_FragCoord.xy) - 0.5) / 255.0; // dither: no bands in the dark gradients
    o = vec4(max(col, 0.0), 1.0);
}"""

        const val VS_STAR = """#version 300 es
layout(location = 0) in vec4 a_s; // x, y (screen px, y down), brightness, size px
uniform vec2 u_res;
out vec2 v_p;
out float v_b;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1)) * 2.0 - 1.0;
    v_p = c * 1.6;
    v_b = a_s.z;
    vec2 px = a_s.xy + c * a_s.w * 1.6;
    vec2 ndc = px / u_res * 2.0 - 1.0;
    gl_Position = vec4(ndc.x, -ndc.y, 0.0, 1.0);
}"""

        const val FS_STAR = """#version 300 es
precision mediump float;
in vec2 v_p;
in float v_b;
out vec4 o;
void main() {
    float a = v_b * (1.0 - smoothstep(0.45, 1.05, length(v_p)));
    o = vec4(vec3(0.85, 0.9, 1.0) * a, a);
}"""

        const val VS_GRAVE = """#version 300 es
layout(location = 0) in vec4 a_g; // base x, y (screen px, y down), height px, tilt
layout(location = 1) in vec4 a_h; // kind, variant, depth, -
uniform vec2 u_res;
out vec2 v_p;
out vec3 v_k;
out float v_upp;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    vec2 p = mix(vec2(-0.42, -0.06), vec2(0.42, 1.06), c); // grave units, base at 0, y up
    v_p = p;
    v_k = a_h.xyz;
    v_upp = 1.0 / a_g.z;
    float s = sin(a_g.w), co = cos(a_g.w);
    vec2 q = vec2(co * p.x - s * p.y, s * p.x + co * p.y) * a_g.z;
    vec2 px = a_g.xy + vec2(q.x, -q.y);
    vec2 ndc = px / u_res * 2.0 - 1.0;
    gl_Position = vec4(ndc.x, -ndc.y, 0.0, 1.0);
}"""

        const val FS_GRAVE = """#version 300 es
precision highp float;
in vec2 v_p;
in vec3 v_k;
in float v_upp;
uniform vec3 u_moon; // gl_FragCoord x, y, moonlight
uniform vec4 u_lan;  // gl_FragCoord x, y, intensity, radius px
uniform float u_lanD;
out vec4 o;

float box(vec2 p, vec2 c, vec2 b) { vec2 q = abs(p - c) - b; return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0); }
float seg(vec2 p, vec2 a, vec2 b, float ra, float rb) {
    vec2 pa = p - a, ba = b - a;
    float h = clamp(dot(pa, ba) / dot(ba, ba), 0.0, 1.0);
    return length(pa - ba * h) - mix(ra, rb, h);
}

float grave(vec2 p, float kind, float v) {
    if (kind < 0.5) {
        // Headstone: round top, or (some) square with a chipped corner.
        if (v > 0.7) return max(box(p, vec2(0.0, 0.45), vec2(0.26, 0.45)) - 0.02, -box(p, vec2(0.27, 0.92), vec2(0.07, 0.07)));
        return min(box(p, vec2(0.0, 0.36), vec2(0.28, 0.36)), length(p - vec2(0.0, 0.70)) - 0.28) - 0.01;
    }
    if (kind < 1.5) {
        // Cross: a post and an arm (Orthodox ones, v > 0.6, have the slanted foot bar).
        float d = min(box(p, vec2(0.0, 0.5), vec2(0.065, 0.5)), box(p, vec2(0.0, 0.72), vec2(0.30, 0.06)));
        if (v > 0.6) d = min(d, seg(p, vec2(-0.17, 0.30), vec2(0.17, 0.40), 0.035, 0.035));
        return d - 0.008;
    }
    if (kind < 2.5) {
        // Obelisk: a plinth, a tapered shaft and a pointed tip.
        float d = box(p, vec2(0.0, 0.07), vec2(0.21, 0.07));
        float t = clamp((p.y - 0.14) / 0.74, 0.0, 1.0);
        d = min(d, max(abs(p.x) - mix(0.12, 0.08, t), abs(p.y - 0.51) - 0.37));
        float tip = (1.0 - p.y) / 0.12;
        d = min(d, max(abs(p.x) - 0.08 * clamp(tip, 0.0, 1.0), max(0.88 - p.y, p.y - 1.0)));
        return d;
    }
    return 1.0; // trees have their own program (VS_TREE)
}

void main() {
    vec2 p = v_p;
    float d = grave(p, v_k.x, v_k.y);
    vec2 g = vec2(dFdx(d), dFdy(d));
    float aa = max(length(g), 0.7 * v_upp);
    float inside = 1.0 - smoothstep(-aa, aa, d);
    if (inside <= 0.0) discard;
    // Outward normal on screen (gl_FragCoord axes) and a thin band along the outline.
    vec2 n = g / max(length(g), 1e-6);
    // A rim ~2-3 screen px wide: thin branches stay dark inside, not lit through.
    float band = 1.0 - smoothstep(0.0, 2.5 * aa, -d);
    vec2 toMoon = normalize(u_moon.xy - gl_FragCoord.xy);
    float near = v_k.z;
    vec3 col = vec3(0.60, 0.68, 0.86) * band * max(dot(n, toMoon), 0.0) * (0.55 - 0.15 * near) * u_moon.z;
    if (u_lan.z > 0.0) {
        vec2 dl = u_lan.xy - gl_FragCoord.xy;
        float fall = u_lan.z * exp(-dot(dl, dl) / (u_lan.w * u_lan.w * 0.35));
        vec3 warm = vec3(1.0, 0.60, 0.24);
        if (near >= u_lanD) {
            // In front of the lantern: backlit, a warm rim all along the edge facing it.
            col += warm * band * fall * (0.35 + 0.65 * max(dot(n, normalize(dl)), 0.0)) * 1.1;
        } else {
            // Behind it: the face catches the light.
            col += warm * fall * (0.16 * inside + 0.5 * band * max(dot(n, normalize(dl)), 0.0));
        }
    }
    o = vec4(col * inside, inside);
}"""

        /**
         * One tree piece per instance (tree units, y up): the ends sway by their bend weight
         * (trunk still, tips most, the crown [LAG_S] behind, twigs fluttering), then a quad
         * hugging the tapered capsule on screen.
         */
        const val VS_TREE = """#version 300 es
layout(location = 0) in vec4 a_ab; // a.xy, b.xy (tree units, base at 0, y up)
layout(location = 1) in vec4 a_rw; // ra, rb (tree units), bend weight at a, at b
uniform vec2 u_res;
uniform vec4 u_tree; // base x, y (screen px, y down), px per tree unit, tilt
uniform vec4 u_wind; // wind now, wind LAG_S ago, direction (+-1), the tree's phase
uniform vec2 u_tm;   // time s (wrapped), px eroded from the radius (second pass)
out vec2 v_p;
flat out vec4 v_ab;
flat out vec3 v_r;   // ra, rb (px, eroded), along-axis noise seed
flat out float v_full; // un-eroded radius at a (px): the rim's thickness fade
vec2 sway(vec2 p, float w) {
    float s = mix(u_wind.x, u_wind.y, w);
    float t = u_tm.x;
    // Bend downwind with a slow rocking of its own, plus a quick small flutter in the twigs.
    float rock = 0.80 + 0.20 * sin(t * 1.9 + u_wind.w);
    float dx = u_wind.z * 0.075 * s * rock * w
             + 0.014 * (0.3 + s) * w * w * sin(t * 5.3 + p.x * 23.0 + p.y * 17.0 + u_wind.w);
    // Bending, not shearing: the tip drops a little as it leans.
    return p + vec2(dx, -0.5 * dx * dx / max(p.y, 0.2));
}
vec2 toPx(vec2 p) {
    float s = sin(u_tree.w), c = cos(u_tree.w);
    vec2 q = vec2(c * p.x - s * p.y, s * p.x + c * p.y) * u_tree.z;
    return u_tree.xy + vec2(q.x, -q.y);
}
void main() {
    vec2 A = toPx(sway(a_ab.xy, a_rw.z));
    vec2 B = toPx(sway(a_ab.zw, a_rw.w));
    float ra = a_rw.x * u_tree.z - u_tm.y;
    float rb = a_rw.y * u_tree.z - u_tm.y;
    v_ab = vec4(A, B);
    v_r = vec3(ra, rb, fract(a_ab.x * 13.7 + a_ab.y * 7.3) * 50.0);
    v_full = a_rw.x * u_tree.z;
    // Quad around the capsule, ~1.6 px margin for anti-aliasing and the bark.
    vec2 c = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    vec2 d = B - A;
    float l = length(d);
    vec2 ax = l > 1e-3 ? d / l : vec2(1.0, 0.0);
    vec2 nx = vec2(-ax.y, ax.x);
    float R = max(max(ra, rb), 0.0) + 1.6;
    vec2 px = mix(A - ax * R, B + ax * R, c.x) + nx * (c.y * 2.0 - 1.0) * R;
    if (max(ra, rb) <= 0.0) px = vec2(-10.0); // eroded away: nothing to draw
    v_p = px;
    vec2 ndc = px / u_res * 2.0 - 1.0;
    gl_Position = vec4(ndc.x, -ndc.y, 0.0, 1.0);
}"""

        /**
         * Pass 1 (u_tm.y = 0): the piece, lit by the moon on its side facing it, thick parts
         * only. Pass 2 (u_tm.y = [RIM_PX]): the same piece thinner, in black, which leaves the
         * light only along the outside of the whole tree.
         */
        const val FS_TREE = """#version 300 es
precision highp float;
in vec2 v_p;
flat in vec4 v_ab;
flat in vec3 v_r;
flat in float v_full;
uniform vec3 u_moon; // moon x, y (screen px, y down), moonlight
uniform vec2 u_tm;
out vec4 o;
float hash1(float n) { return fract(sin(n) * 43758.5453); }
float noise1(float x) { float i = floor(x), f = fract(x); f = f * f * (3.0 - 2.0 * f); return mix(hash1(i), hash1(i + 1.0), f); }
void main() {
    vec2 a = v_ab.xy, b = v_ab.zw;
    vec2 pa = v_p - a, ba = b - a;
    float bb = max(dot(ba, ba), 1e-6);
    float h = clamp(dot(pa, ba) / bb, 0.0, 1.0);
    vec2 q = pa - ba * h;
    float r = mix(v_r.x, v_r.y, h);
    float L = length(q);
    float d = L - r;
    // Bark: a rough edge along the limb, up to ~1.2 px on the trunk, nothing on twigs.
    float along = h * sqrt(bb);
    d -= min(1.2, 0.12 * max(r, 0.0)) * (noise1(along * 0.25 + v_r.z) - 0.5) * 2.0;
    // The black pass has a soft edge (~3 px), so the rim fades into the limb instead of ending
    // in a hard inner line (a bright line with black on both sides reads as a crack).
    float cov = clamp(0.5 - d / (u_tm.y > 0.0 ? 3.0 : 1.1), 0.0, 1.0);
    if (cov <= 0.0) discard;
    if (u_tm.y > 0.0) { o = vec4(0.0, 0.0, 0.0, cov); return; }
    vec2 n = L > 1e-4 ? q / L : vec2(0.0);
    float face = max(dot(n, normalize(u_moon.xy - v_p)), 0.0);
    // Only the trunk and big limbs catch the moon; limbs under ~3 px stay black silhouettes
    // (on the wall, lit thin limbs read as a line drawing).
    float thick = smoothstep(4.0, 9.0, v_full);
    // Brightest right at the silhouette, dimmer inward: an edge catching light, not a line.
    float edge = exp(-max(-d, 0.0) / 2.4);
    vec3 col = vec3(0.60, 0.68, 0.86) * face * face * thick * edge * 0.48 * u_moon.z;
    o = vec4(col * cov, cov);
}"""

        const val FS_FOG = """#version 300 es
precision highp float;
uniform vec2 u_res;
uniform vec4 u_view;
uniform vec3 u_fog;  // max alpha, top (world y), time s
uniform vec4 u_lan;  // world x, y, intensity, radius (world px)
uniform float u_ml;
out vec4 o;
""" + COMMON + """
float noise(vec2 p) {
    vec2 i = floor(p), f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + vec2(1.0, 0.0)), f.x), mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), f.x), f.y);
}
void main() {
    vec2 w = world();
    float t = u_fog.z;
    float H = u_view.w;
    // Two layers drifting at different speeds: slow wisps rolling across the walls.
    vec2 q = vec2(w.x * 0.0045, w.y * 0.014);
    float n = 0.55 * noise(q + vec2(t * 0.045, 0.0)) + 0.30 * noise(q * 2.1 + vec2(-t * 0.07, t * 0.01)) + 0.15 * noise(q * 4.3 + vec2(t * 0.11, 0.0));
    float prof = smoothstep(u_fog.y, u_fog.y + 0.22 * H, w.y);
    float a = u_fog.x * prof * smoothstep(0.18, 0.85, n);
    vec3 col = vec3(0.52, 0.58, 0.70) * (0.45 + 0.55 * u_ml);
    if (u_lan.z > 0.0) {
        vec2 dl = w - u_lan.xy;
        col += vec3(1.0, 0.58, 0.22) * 1.6 * u_lan.z * exp(-dot(dl, dl) / (u_lan.w * u_lan.w * 0.5));
    }
    a += (hash(gl_FragCoord.xy) - 0.5) / 255.0;
    a = clamp(a, 0.0, 1.0);
    o = vec4(col * a, a);
}"""

        const val VS_LANTERN = """#version 300 es
uniform vec2 u_res;
uniform vec4 u_l; // centre x, y (screen px, y down), intensity, radius px
out vec2 v_p;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1)) * 2.0 - 1.0;
    v_p = c * u_l.w;
    vec2 px = u_l.xy + v_p;
    vec2 ndc = px / u_res * 2.0 - 1.0;
    gl_Position = vec4(ndc.x, -ndc.y, 0.0, 1.0);
}"""

        const val FS_LANTERN = """#version 300 es
precision highp float;
in vec2 v_p;
uniform vec4 u_l;
uniform float u_px; // screen px per world px
out vec4 o;
void main() {
    float R = u_l.w;
    float r2 = dot(v_p, v_p);
    vec3 warm = vec3(1.0, 0.60, 0.24);
    float glow = 0.20 * exp(-r2 / (R * R * 0.06)) + 0.07 * exp(-sqrt(r2) / (R * 0.32));
    // The flame behind the glass: a small bright core, a little taller than wide.
    vec2 f = v_p / (u_px * vec2(4.0, 6.0));
    float core = exp(-dot(f, f) * 1.4);
    vec3 col = warm * glow * u_l.z + vec3(1.0, 0.86, 0.55) * core * min(1.0, u_l.z * 1.6);
    o = vec4(col, 0.0);
}"""

        const val VS_CROW = """#version 300 es
layout(location = 0) in vec4 a_c; // centre x, y (screen px, y down), px per unit, flap phase
layout(location = 1) in vec4 a_d; // direction (+-1)
uniform vec2 u_res;
out vec2 v_p;
out vec2 v_f;
out float v_upp;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1)) * 2.0 - 1.0;
    v_p = c * 1.15;
    v_f = vec2(a_c.w, a_d.x);
    v_upp = 1.0 / a_c.z;
    vec2 px = a_c.xy + vec2(v_p.x, -v_p.y) * a_c.z;
    vec2 ndc = px / u_res * 2.0 - 1.0;
    gl_Position = vec4(ndc.x, -ndc.y, 0.0, 1.0);
}"""

        const val FS_CROW = """#version 300 es
precision highp float;
in vec2 v_p;
in vec2 v_f;
in float v_upp;
uniform vec3 u_moon;
out vec4 o;
float seg(vec2 p, vec2 a, vec2 b, float ra, float rb) {
    vec2 pa = p - a, ba = b - a;
    float h = clamp(dot(pa, ba) / dot(ba, ba), 0.0, 1.0);
    return length(pa - ba * h) - mix(ra, rb, h);
}
float ell(vec2 p, vec2 c, vec2 r) { return (length((p - c) / r) - 1.0) * min(r.x, r.y); }
void main() {
    vec2 p = vec2(v_p.x * v_f.y, v_p.y); // facing +x
    float up = sin(v_f.x);
    float d = ell(p, vec2(0.0), vec2(0.36, 0.11));
    d = min(d, length(p - vec2(0.38, 0.05)) - 0.10);
    d = min(d, seg(p, vec2(0.45, 0.05), vec2(0.58, 0.02), 0.035, 0.008)); // beak
    d = min(d, seg(p, vec2(-0.30, 0.0), vec2(-0.62, -0.02 + 0.03 * up), 0.07, 0.03)); // tail
    // Two wings seen from the side: shoulder -> elbow -> tip, flapping.
    for (int k = 0; k < 2; k++) {
        float s = k == 0 ? 1.0 : -0.75; // far wing a little shorter (perspective)
        vec2 sh = vec2(0.02, 0.04);
        vec2 el = sh + vec2(-0.12, 0.42 * up * s + 0.10);
        vec2 tp = el + vec2(-0.32, 0.50 * up * s - 0.05);
        d = min(d, min(seg(p, sh, el, 0.09, 0.06), seg(p, el, tp, 0.06, 0.015)));
    }
    vec2 g = vec2(dFdx(d), dFdy(d));
    float aa = max(length(g), 0.7 * v_upp);
    float inside = 1.0 - smoothstep(-aa, aa, d);
    if (inside <= 0.0) discard;
    vec2 n = g / max(length(g), 1e-6);
    float band = 1.0 - smoothstep(0.0, 2.5 * aa, -d);
    vec3 col = vec3(0.60, 0.68, 0.86) * band * (0.15 + 0.4 * max(dot(n, normalize(u_moon.xy - gl_FragCoord.xy)), 0.0)) * u_moon.z;
    o = vec4(col * inside, inside);
}"""
    }
}
