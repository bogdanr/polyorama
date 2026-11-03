package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES30.*
import android.opengl.GLUtils
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.scene.gfx.Gfx
import io.github.bogdanr.polyorama.agent.scene.gfx.MoonBody
import io.github.bogdanr.polyorama.core.scene.Cemetery
import io.github.bogdanr.polyorama.core.scene.CemeterySprite
import io.github.bogdanr.polyorama.core.scene.CemeterySprites
import io.github.bogdanr.polyorama.core.scene.DeadTree
import io.github.bogdanr.polyorama.core.scene.Rnd
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.sky.Moon
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.floor
import kotlin.math.min

/**
 * Halloween H1 "Cimitir" (art plan v3): a moonlit hill of graves and dead trees across every
 * wall, low fog drifting through, a lantern wandering between the graves, now and then a flock
 * of crows. Dark first: ground and graves are black; light lives only in the moon, a few stars,
 * the cold rims the moon draws on the silhouettes, the lantern's warm glow and the fog.
 *
 * Cimitir v3 (plan 2026-10-29-polyorama-cemetery-v3) added what haunts it and a second look:
 *  - **Haunting** (one setting): crows, small Fantome ghosts crossing a wall ([GhostShader], in
 *    Fantome's style, carried in the seed), and skeletons that climb out in front of a grave, hand
 *    first, and shamble off the picture. A skeleton is a Blender-rendered frame strip slid up
 *    through the ground line and clipped below it, so one strip serves every grave.
 *  - **Look:** `cartoon` is the silhouette art of v2 (skeletons drawn as silhouettes too);
 *    `realistic` reads like a night video: the real Moon from the LRO maps in tonight's phase,
 *    clouds drifting across it, photographic stones and dead trees (sprites rendered from scans,
 *    `assets/cemetery/`), a ground texture and a fine film grain. A missing sprite falls back to
 *    the drawn one, so the art can roll out piece by piece.
 *
 * Cost: what never moves (sky, moon, stars, crest, ground) is drawn once into a texture whenever the
 * room, the wall, the phase or a setting that shapes it changes. A frame is then one texture copy,
 * the clouds (realistic), the trees, the far graves, the fog band, the near layer (graves,
 * skeletons and the lantern, back to front), ghosts, crows and the grain (realistic).
 *
 * Trees (plan cimitir-trees-sound v2, T3-T5): in the cartoon look grown in core ([DeadTree]), drawn
 * every frame as a few hundred thin tapered capsules, so they sway in the shared wind
 * ([Cemetery.wind]): the vertex shader moves each capsule end by its bend weight (0 at the base ..
 * 1 at the tips), the tips a moment behind the trunk, twigs fluttering. Two passes give one clean
 * outline for the whole tree: the first draws every capsule lit by the moon on the side facing it,
 * the second draws them again in black, [RIM_PX] thinner, so only a thin rim survives along the
 * outside of the union. In the realistic look a tree is a photo on a grid of [TREE_CELLS] that
 * bends with the same wind (weight = height squared), so wind, gusts and sound stay one.
 *
 * Frame rate: lantern, crows, a ghost or a skeleton on the wall, or a gust over its trees, 20 fps;
 * breeze over its trees, fog or the realistic clouds, 10; nothing moving, 5.
 */
class CemeteryDraw(private val ctx: Context) : SceneDraw {
    private val def = Scenes.CEMETERY
    private val inst: FloatBuffer = ByteBuffer.allocateDirect(MAX_INST * STRIDE).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val sInst: FloatBuffer = ByteBuffer.allocateDirect(MAX_INST * S_STRIDE).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val moonBody = MoonBody(ctx)

    private var pSky = 0
    private var pSkyR = 0
    private var pStar = 0
    private var pGrave = 0
    private var pFog = 0
    private var pLantern = 0
    private var pCrow = 0
    private var pBlit = 0
    private var pTree = 0
    private var pGhost = 0
    private var pSprite = 0
    private var pCloud = 0
    private var pBlitR = 0
    private var pUp = 0
    private var pBright = 0
    private var pPost = 0
    /** The soft layers at 1/[LOW] resolution: 0 clouds, 1.. the fog slices (textures, framebuffers), and their size. */
    private val lowTex = IntArray(3 + MAX_FOG)
    private val lowFbo = IntArray(3 + MAX_FOG)
    private var lowW = 0
    private var lowH = 0
    private var frameNo = 0L
    private var lastLowKey = ""
    /** The scene's own buffer above 720p: texture, framebuffer, size; [mainFbo] = bound for this frame (0 = the wall). */
    private var mainTex = 0
    private var mainFb = 0
    private var mainFbo = 0
    private var mainW = 0
    private var mainH = 0
    /** The last fog level that was on (the slices keep their layout while the fog eases out). */
    private var fogLevel = 1
    private var pDirt = 0
    private var pContact = 0
    private var vaoTree = 0
    /** One static instance buffer per tree shape (variant): (buffer, pieces). */
    private val treeBufs = HashMap<Double, Pair<Int, Int>>()
    private var vao = 0
    private var vaoQuad = 0
    private var vbo = 0
    private var vaoSprite = 0
    private var vboSprite = 0
    private var fbo = 0
    private var tex = 0
    private var noise = 0
    private var staticKey = ""
    private val uSprite = HashMap<String, Int>()

    private var graves: List<Cemetery.Grave> = emptyList()
    private var gravesKey = ""
    private var fogA = -1.0
    private var lanA = -1.0
    private var lastT = Double.NaN
    /** Wind level easing after a setting change: from, to, progress 0..1. */
    private var windFrom = -1
    private var windTo = -1
    private var windK = 1.0

    // --- Sprites (realistic look, skeletons): decoded off the GL thread, uploaded a few per frame.
    private var sprites: List<CemeterySprite> = emptyList()
    private val spriteTex = HashMap<String, Int>()
    /** Normal atlases (index v2) by sprite id: those sprites are lit here, not as rendered. */
    private val normTex = HashMap<String, Int>()
    private val decoded = ConcurrentLinkedQueue<Pair<String, Bitmap>>()
    @Volatile private var pending = 0
    private var loadStartMs = 0L
    /** The index was read for this run (no art shipped = read once, not every frame). */
    private var indexRead = false
    /** Bumped when the scene stops: a decode still running for the old run throws its bitmaps away. */
    @Volatile private var loadGen = 0

    @Volatile override var wantFps = 0
        private set

    /** Holds the outgoing picture while the sprites load (at most [LOAD_WAIT_MS]): no half-drawn first frames. */
    override val ready: Boolean
        get() = pending <= 0 || System.currentTimeMillis() - loadStartMs > LOAD_WAIT_MS

    override fun created() {
        pSky = Gl.program(VS_FULL, FS_SKY)
        pSkyR = Gl.program(VS_FULL, FS_SKY_R)
        pStar = Gl.program(VS_STAR, FS_STAR)
        pGrave = Gl.program(VS_GRAVE, FS_GRAVE)
        pFog = Gl.program(VS_FULL, FS_FOG)
        pLantern = Gl.program(VS_LANTERN, FS_LANTERN)
        pCrow = Gl.program(VS_CROW, FS_CROW)
        pBlit = Gl.program(VS_FULL, FS_BLIT)
        pTree = Gl.program(VS_TREE, FS_TREE)
        pGhost = Gl.program(GhostShader.VS, GhostShader.FS)
        pSprite = Gl.program(VS_SPRITE, FS_SPRITE)
        pCloud = Gl.program(VS_FULL, FS_CLOUD)
        pBlitR = Gl.program(VS_FULL, FS_BLIT_R)
        pUp = Gl.program(VS_FULL, FS_UP)
        pBright = Gl.program(VS_FULL, FS_BRIGHT)
        pPost = Gl.program(VS_FULL, FS_POST)
        lowTex.fill(0); lowFbo.fill(0); lowW = 0; lowH = 0
        mainTex = 0; mainFb = 0; mainFbo = 0
        pDirt = Gl.program(VS_STAR, FS_DIRT)
        pContact = Gl.program(VS_STAR, FS_CONTACT)
        moonBody.created()
        noise = Gfx.noise3D()
        uSprite.clear()
        for (n in listOf("u_res", "u_grid", "u_anchor", "u_aspect", "u_cells", "u_tm", "u_tex", "u_ntex", "u_hasN", "u_mode", "u_moon",
                "u_lan", "u_gain", "u_frames", "u_haze", "u_shlen")) uSprite[n] = glGetUniformLocation(pSprite, n)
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
        glGenVertexArrays(1, ids, 0); vaoSprite = ids[0]
        glGenBuffers(1, ids, 0); vboSprite = ids[0]
        glBindVertexArray(vaoSprite)
        glBindBuffer(GL_ARRAY_BUFFER, vboSprite)
        glBufferData(GL_ARRAY_BUFFER, MAX_INST * S_STRIDE, null, GL_STREAM_DRAW)
        for (a in 0..2) {
            glEnableVertexAttribArray(a)
            glVertexAttribPointer(a, 4, GL_FLOAT, false, S_STRIDE, a * 16)
            glVertexAttribDivisor(a, 1)
        }
        glBindVertexArray(0)
        // A new context: the old textures and framebuffer are gone.
        fbo = 0; tex = 0; staticKey = ""
        spriteTex.clear()
        normTex.clear()
        indexRead = false
        loadSprites()
    }

    override fun stopped() {
        // The photographs are the big part (tens of MB decoded): give them back.
        if (spriteTex.isNotEmpty() && android.opengl.EGL14.eglGetCurrentContext() != android.opengl.EGL14.EGL_NO_CONTEXT) {
            spriteTex.values.forEach { Gfx.delete(it) }
            normTex.values.forEach { Gfx.delete(it) }
        }
        spriteTex.clear()
        normTex.clear()
        // The static layer, the soft layers and the scene's own buffer too (snappy plan v1): all
        // are made again on the next start; held, they sat in a 1 GB HY300's memory all evening.
        if (android.opengl.EGL14.eglGetCurrentContext() != android.opengl.EGL14.EGL_NO_CONTEXT) {
            if (tex != 0) { glDeleteTextures(1, intArrayOf(tex), 0); glDeleteFramebuffers(1, intArrayOf(fbo), 0) }
            if (lowTex[0] != 0) { glDeleteTextures(lowTex.size, lowTex, 0); glDeleteFramebuffers(lowFbo.size, lowFbo, 0) }
            if (mainTex != 0) { glDeleteTextures(1, intArrayOf(mainTex), 0); glDeleteFramebuffers(1, intArrayOf(mainFb), 0) }
        }
        tex = 0; fbo = 0; staticKey = ""
        lowTex.fill(0); lowFbo.fill(0); lowW = 0; lowH = 0
        mainTex = 0; mainFb = 0; mainFbo = 0
        loadGen++
        while (true) decoded.poll()?.second?.recycle() ?: break
        sprites = emptyList()
        pending = 0
        indexRead = false
    }

    /** Reads the index and decodes every sprite on a background thread; [uploadSome] takes them in. */
    private fun loadSprites() {
        if (indexRead) return
        indexRead = true
        val list = try {
            ctx.assets.open("cemetery/index.txt").bufferedReader().use { CemeterySprites.parse(it.readText()) { n, l -> AgentLog.add("cemetery: bad sprite line $n: $l") } }
        } catch (e: java.io.IOException) { emptyList() } // no art shipped yet: everything is drawn
        sprites = list
        if (list.isEmpty()) return
        // Albedo then normal atlas of each sprite; a normal atlas is keyed "<id>#n".
        val jobs = list.flatMap { sp -> listOf(sp.id to sp.file) + (sp.normal?.let { listOf("${sp.id}#n" to it) } ?: emptyList()) }
        pending = jobs.size
        loadStartMs = System.currentTimeMillis()
        val gen = loadGen
        Thread({
            for ((key, file) in jobs) {
                if (gen != loadGen) return@Thread
                val bmp = try {
                    ctx.assets.open("cemetery/$file").use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inScaled = false }) }
                } catch (e: Exception) { null }
                when {
                    gen != loadGen -> { bmp?.recycle(); return@Thread }
                    bmp == null -> { AgentLog.add("cemetery: sprite $file unreadable"); pending-- }
                    else -> decoded.add(key to bmp)
                }
            }
        }, "cemetery-sprites").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
    }

    /** Uploads at most two decoded sprites per frame (a big texture upload is a frozen frame). */
    private fun uploadSome() {
        repeat(2) {
            val (key, bmp) = decoded.poll() ?: return
            val isNormal = key.endsWith("#n")
            val id = key.removeSuffix("#n")
            val t = IntArray(1).also { glGenTextures(1, it, 0) }[0]
            glBindTexture(GL_TEXTURE_2D, t)
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0) // premultiplied, like every Bitmap
            glGenerateMipmap(GL_TEXTURE_2D)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            // The ground tiles: seamless across; in depth too with a normal map (v2), else mirrored
            // (the v1 photo only tiles across).
            val sp = sprites.firstOrNull { it.id == id }
            val ground = sp?.kind == "ground"
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, if (ground) GL_REPEAT else GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, if (!ground) GL_CLAMP_TO_EDGE else if (sp?.normal != null) GL_REPEAT else GL_MIRRORED_REPEAT)
            bmp.recycle()
            if (isNormal) normTex[id] = t else spriteTex[id] = t
            pending--
        }
    }

    /** A sprite of [kind] for [variant], if its texture is in. */
    private fun sprite(kind: String, variant: Double, vararg fallback: String): CemeterySprite? =
        CemeterySprites.pick(sprites, kind, variant, *fallback)?.takeIf { it.id in spriteTex && (it.normal == null || it.id in normTex) }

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

    /** The moon tonight: Sun-Moon-Earth angle, waxing, and how much light it gives the scene. */
    private class Sky(val angle: Double, val waxing: Boolean, val light: Float) {
        /** Towards the Sun as seen from here (x right, y up, z towards the viewer). */
        val sun: DoubleArray get() = Moon.sunDir(angle, waxing)
    }

    private fun sky(): Sky {
        val ph = Moon.phase(System.currentTimeMillis())
        // Even at new moon the graves keep a faint rim: the sky itself still lights them a little.
        return Sky(ph.angleDeg, ph.waxing, (0.5 + 0.5 * ph.illuminated).toFloat())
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

    /** Wind at world x and time t, eased across a setting change. */
    private fun windAt(seed: Long, x: Double, t: Double, worldW: Double): Float {
        val e = Cemetery.smooth(windK)
        val a = Cemetery.wind(seed, windFrom, t, x, worldW)
        val b = if (windTo == windFrom) a else Cemetery.wind(seed, windTo, t, x, worldW)
        return (a + (b - a) * e).toFloat()
    }

    /**
     * This wall's drawn trees, swaying: wind at each tree now and [LAG_S] ago (the crown follows
     * the trunk), two passes for a single outer rim.
     */
    private fun drawTrees(seed: Long, v: View, trees: List<Cemetery.Grave>, tS: Double, worldW: Double,
                          moon: Triple<Double, Double, Double>, moonLight: Float) {
        if (trees.isEmpty()) return
        val dir = Cemetery.windDir(seed).toFloat()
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
                glUniform4f(uWind, windAt(seed, g.x, tS, worldW), windAt(seed, g.x, tS - LAG_S, worldW), dir, (g.variant * 43.0 % 6.2832).toFloat())
                glUniform2f(uTm, tw, erode)
                glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, n)
            }
        }
        glBindVertexArray(0)
    }

    /**
     * One sprite instance: what [spriteBatch] draws. [heightPx] is the object's height (anchor to
     * top); [frame] may fall between two frames (they are crossfaded). [depth] 0..1 as for graves
     * (haze), [shear] where its moon shadow leans (screen x per unit of height).
     */
    private class SpriteInst(
        val x: Float, val y: Float, val heightPx: Float, val tilt: Float, val frame: Float, val flip: Float,
        val clipY: Float = -1f, val alpha: Float = 1f, val wind: Float = 0f, val windLag: Float = 0f,
        val phase: Float = 0f, val bend: Float = 0f, val depth: Float = 0.5f, val shear: Float = 0f,
    )

    /**
     * Draws [items] of one sprite [sp] in [mode]: [LIT] (relit from its normal atlas, or the colour as
     * rendered), [SILHOUETTE] (cartoon: black with a moonlit rim) or [SHADOW] (its moon shadow on the
     * ground: mirrored below the foot, leaning away from the moon, soft). The lantern [lan] (screen
     * px, y up; intensity, radius) lights it from behind ([lanFront] > 0: it stands in front) or from
     * in front. Trees bend on a [TREE_CELLS] grid ([cells]); [loop] strips wrap their frames.
     */
    private fun spriteBatch(sp: CemeterySprite, items: List<SpriteInst>, v: View, mode: Int, moonPx: FloatArray,
                            lan: FloatArray, lanFront: Float, gain: Float, tS: Double, windDir: Float,
                            cells: IntArray = ONE_CELL, loop: Boolean = false, haze: Float = 0f) {
        if (items.isEmpty()) return
        val t = spriteTex[sp.id] ?: return
        val nt = normTex[sp.id]
        glUseProgram(pSprite)
        glUniform2f(uSprite["u_res"]!!, v.w.toFloat(), v.h.toFloat())
        glUniform2f(uSprite["u_grid"]!!, sp.cols.toFloat(), sp.rows.toFloat())
        glUniform2f(uSprite["u_frames"]!!, sp.frames.toFloat(), if (loop) 1f else 0f)
        // The anchor relative to the object's extent: the top of the frame is the top of the object.
        glUniform2f(uSprite["u_anchor"]!!, sp.anchorX.toFloat(), sp.anchorY.toFloat())
        glUniform1f(uSprite["u_aspect"]!!, sp.aspect.toFloat())
        glUniform2f(uSprite["u_cells"]!!, cells[0].toFloat(), cells[1].toFloat())
        glUniform2f(uSprite["u_tm"]!!, (tS % TREE_WRAP_S).toFloat(), windDir)
        glUniform1f(uSprite["u_mode"]!!, mode.toFloat())
        glUniform3f(uSprite["u_moon"]!!, moonPx[0], moonPx[1], moonPx[2])
        glUniform4f(uSprite["u_lan"]!!, lan[0], lan[1], lan[2] * lanFront, lan[3])
        glUniform1f(uSprite["u_gain"]!!, gain)
        glUniform1f(uSprite["u_haze"]!!, haze)
        glUniform1f(uSprite["u_shlen"]!!, SHADOW_LEN)
        glUniform1f(uSprite["u_hasN"]!!, if (nt != null) 1f else 0f)
        glActiveTexture(GL_TEXTURE1)
        glBindTexture(GL_TEXTURE_2D, nt ?: t)
        glUniform1i(uSprite["u_ntex"]!!, 1)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, t)
        glUniform1i(uSprite["u_tex"]!!, 0)
        sInst.clear()
        val n = min(items.size, MAX_INST)
        for (k in 0 until n) {
            val it = items[k]
            // Quad height covers the whole frame: the object spans anchorY of it.
            sInst.put(it.x).put(it.y).put(it.heightPx / sp.anchorY.toFloat()).put(it.tilt)
            sInst.put(it.frame).put(it.flip).put(it.clipY).put(if (mode == SHADOW) it.shear else it.alpha)
            // Trees: wind, wind LAG_S ago, phase, bend. Everything else: -, -, depth, 0.
            if (it.bend > 0f) sInst.put(it.wind).put(it.windLag).put(it.phase).put(it.bend)
            else sInst.put(0f).put(0f).put(it.depth).put(0f)
        }
        sInst.flip()
        glBindVertexArray(vaoSprite)
        glBindBuffer(GL_ARRAY_BUFFER, vboSprite)
        glBufferData(GL_ARRAY_BUFFER, sInst.limit() * 4, sInst, GL_STREAM_DRAW)
        for (a in 0..2) glVertexAttribPointer(a, 4, GL_FLOAT, false, S_STRIDE, a * 16)
        glDrawArraysInstanced(GL_TRIANGLES, 0, 6 * cells[0] * cells[1], n)
        glBindVertexArray(0)
        glActiveTexture(GL_TEXTURE0)
    }

    /** Where a moon shadow leans for an object at world [x]: away from the moon, screen x per unit of height. */
    private fun shear(x: Double, moonX: Double): Float = ((x - moonX) / (Cemetery.W * 0.7)).coerceIn(-1.4, 1.4).toFloat()

    /** The low-resolution layers, (re)made for [lw] x [lh]. */
    private fun ensureLow(lw: Int, lh: Int) {
        if (lowTex[0] != 0 && lw == lowW && lh == lowH) return
        if (lowTex[0] == 0) { glGenTextures(lowTex.size, lowTex, 0); glGenFramebuffers(lowFbo.size, lowFbo, 0) }
        for (i in lowTex.indices) {
            glBindTexture(GL_TEXTURE_2D, lowTex[i])
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, lw, lh, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
            glBindFramebuffer(GL_FRAMEBUFFER, lowFbo[i])
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, lowTex[i], 0)
        }
        lowW = lw; lowH = lh
    }

    /** Starts drawing low layer [i]: cleared to nothing, no blending (each pass writes premultiplied). */
    private fun lowBegin(i: Int, lw: Int, lh: Int) {
        glBindFramebuffer(GL_FRAMEBUFFER, lowFbo[i])
        glViewport(0, 0, lw, lh)
        glDisable(GL_BLEND)
        glClearColor(0f, 0f, 0f, 0f)
        glClear(GL_COLOR_BUFFER_BIT)
    }

    /** Low layer [i] scaled up (bilinear) over the wall's rows [y0, y1) (gl_FragCoord, y up), premultiplied over. */
    private fun lowCompose(i: Int, w: Int, h: Int, y0: Int, y1: Int) {
        if (y1 <= y0) return
        glUseProgram(pUp)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, lowTex[i])
        glUniform1i(u(pUp, "u_tex"), 0)
        glUniform2f(u(pUp, "u_res"), w.toFloat(), h.toFloat())
        glEnable(GL_SCISSOR_TEST)
        glScissor(0, y0, w, y1 - y0)
        fullQuad()
        glDisable(GL_SCISSOR_TEST)
    }

    /** Sky, moon, stars, crest (and the ground, realistic) into the texture. */
    private fun drawStatic(seed: Long, s: SceneView.Snap, v: View, worldW: Double, sky: Sky, realistic: Boolean) {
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
        val (p1, p2) = Cemetery.crestPhases(seed)
        val L = sky.sun
        val ground = if (realistic) sprite("ground", 0.0) else null
        val p = if (realistic) pSkyR else pSky
        glUseProgram(p)
        glUniform2f(u(p, "u_res"), v.w.toFloat(), v.h.toFloat())
        glUniform4f(u(p, "u_view"), v.left.toFloat(), v.sx.toFloat(), v.sy.toFloat(), Cemetery.H.toFloat())
        glUniform2f(u(p, "u_ph"), p1.toFloat(), p2.toFloat())
        glUniform4f(u(p, "u_moon"), moon.first.toFloat(), moon.second.toFloat(), moon.third.toFloat(), 0f)
        glUniform3f(u(p, "u_sun"), L[0].toFloat(), L[1].toFloat(), L[2].toFloat())
        glUniform1f(u(p, "u_ml"), sky.light)
        if (realistic) {
            glActiveTexture(GL_TEXTURE1)
            glBindTexture(GL_TEXTURE_2D, ground?.let { normTex[it.id] } ?: 0)
            glUniform1i(u(p, "u_gnorm"), 1)
            glActiveTexture(GL_TEXTURE0)
            glBindTexture(GL_TEXTURE_2D, ground?.let { spriteTex[it.id] } ?: 0)
            glUniform1i(u(p, "u_ground"), 0)
            glUniform2f(u(p, "u_gsz"), (ground?.w ?: 1).toFloat(), when { ground == null -> 0f; ground.normal != null -> 2f; else -> 1f })
        }
        fullQuad()

        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        // Stars: only above the crest (the hill hides the rest).
        inst.clear()
        var n = 0
        // Every wall's stars this picture overlaps (a vertical picture can straddle two).
        val first = floor(s.x0 + 1e-9).toInt()
        val last = kotlin.math.ceil(s.x0 + s.span - 1e-9).toInt() - 1
        val skyStars = (first..maxOf(first, last)).flatMap { Cemetery.stars(seed, it, worldW) }
        // A night photo shows fewer, finer stars (the moon washes them out).
        val sk = if (realistic) 0.55f else 1f
        for ((x, y, b) in skyStars) {
            if (y > Cemetery.crest(seed, x) - 14 || n >= MAX_INST) continue
            inst.put(v.x(x)).put(v.y(y)).put((b * (1.15 - 0.5 * sky.light)).toFloat() * sk).put((1.2 + 1.3 * b).toFloat() * v.sx.toFloat() * sk)
            inst.put(0f).put(0f).put(0f).put(0f)
            n++
        }
        glUseProgram(pStar)
        glUniform2f(u(pStar, "u_res"), v.w.toFloat(), v.h.toFloat())
        instances(n)

        // The real Moon (LRO maps) in tonight's phase, a little larger than the drawn one.
        if (realistic) {
            val r = (moon.third * MOON_R_REAL * v.sx).toFloat()
            val cx = v.x(moon.first)
            if (cx + r > 0 && cx - r < v.w) {
                val lib = Moon.libration(System.currentTimeMillis())
                // Added, not laid over: the glow round the moon is air in front of it, so the night
                // side must not punch a black disc out of it.
                glBlendFunc(GL_ONE, GL_ONE)
                moonBody.draw(cx, v.fy(moon.second), r, v.w.toFloat(), v.h.toFloat(), 1.03f, sky.angle, sky.waxing, lib.lonDeg, lib.latDeg, 0.92f)
                glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
            }
        }

        glDisable(GL_BLEND)
        bindMain()
        glViewport(0, 0, v.w, v.h)
    }

    /** This wall's graves (with room for the widest tree). */
    private fun mine(v: View) = graves.filter { it.x > v.left - SLACK && it.x < v.left + Cemetery.W + SLACK }

    /**
     * Above 720p (p4's 1080p panel) the scene is drawn at 1280 x 720 into its own buffer and scaled
     * up once: 2.25x fewer pixels for every layer (the realistic look with fog was 12 fps at 1080p).
     *
     * The realistic look always goes through that buffer, because the picture is finished like a
     * film's night shot ([FS_POST], owner 2026-10-29: "it needs to look like a movie, the shapes need
     * to blend with the darkness"): halation round the lights, a filmic curve, blacks lifted into a
     * deep teal so shapes sink into the dark instead of being cut out of it, colour drained except
     * the lantern's warmth, grain and a vignette. The cartoon look draws straight to the wall at 720p.
     */
    override fun draw(s: SceneView.Snap, tS: Double, w: Int, h: Int): Int {
        readOff()
        val realistic = def.option(s.params, "look") == "realistic"
        val scale = minOf(1.0, kotlin.math.sqrt(MAX_PIXELS.toDouble() / (w.toLong() * h)))
        if (scale >= 0.999 && !realistic) { mainFbo = 0; return drawAt(s, tS, w, h) }
        val rw = (w * scale).toInt(); val rh = (h * scale).toInt()
        ensureMain(rw, rh)
        glBindFramebuffer(GL_FRAMEBUFFER, mainFbo)
        glViewport(0, 0, rw, rh)
        glClearColor(0f, 0f, 0f, 1f)
        glClear(GL_COLOR_BUFFER_BIT)
        val n = drawAt(s, tS, rw, rh)
        glDisable(GL_BLEND)
        if (realistic && !off(OFF_POST)) {
            // The bright parts at a third of the size: the halation glows from them.
            val lw = (rw + LOW - 1) / LOW
            val lh = (rh + LOW - 1) / LOW
            ensureLow(lw, lh)
            lowBegin(BLOOM, lw, lh)
            if (!off(OFF_BLOOM)) {
                glUseProgram(pBright)
                glActiveTexture(GL_TEXTURE0)
                glBindTexture(GL_TEXTURE_2D, mainTex)
                glUniform1i(u(pBright, "u_tex"), 0)
                glUniform2f(u(pBright, "u_res"), lw.toFloat(), lh.toFloat())
                fullQuad()
            }
            Gl.bindTarget()
            glViewport(0, 0, w, h)
            glUseProgram(pPost)
            glActiveTexture(GL_TEXTURE1)
            glBindTexture(GL_TEXTURE_2D, lowTex[BLOOM])
            glUniform1i(u(pPost, "u_bloom"), 1)
            glActiveTexture(GL_TEXTURE0)
            glBindTexture(GL_TEXTURE_2D, mainTex)
            glUniform1i(u(pPost, "u_tex"), 0)
            glUniform2f(u(pPost, "u_res"), w.toFloat(), h.toFloat())
            glUniform2f(u(pPost, "u_lpx"), 1f / lw, 1f / lh)
            glUniform1f(u(pPost, "u_t"), (tS % 97.0).toFloat())
            fullQuad()
            return n
        }
        Gl.bindTarget()
        glViewport(0, 0, w, h)
        glUseProgram(pUp)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, mainTex)
        glUniform1i(u(pUp, "u_tex"), 0)
        glUniform2f(u(pUp, "u_res"), w.toFloat(), h.toFloat())
        fullQuad()
        return n
    }

    /**
     * Developer switch for timing the layers on a unit: `adb shell setprop debug.cimitir.off <bits>`
     * ([OFF_CLOUDS], [OFF_FOG], [OFF_TREES], [OFF_SHADOWS], [OFF_POST], [OFF_STONES]); read once a second.
     */
    private var offBits = 0
    private var offReadMs = 0L
    private fun readOff() {
        val now = System.currentTimeMillis()
        if (now - offReadMs < 1000) return
        offReadMs = now
        offBits = try {
            (Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "debug.cimitir.off") as String).toIntOrNull() ?: 0
        } catch (e: Throwable) { 0 }
    }
    private fun off(bit: Int) = offBits and bit != 0

    /** The scene's own buffer (above 720p), bound; or the wall's target. */
    private fun bindMain() {
        if (mainFbo != 0) glBindFramebuffer(GL_FRAMEBUFFER, mainFbo) else Gl.bindTarget()
    }

    private fun ensureMain(rw: Int, rh: Int) {
        if (mainTex != 0 && mainW == rw && mainH == rh && mainFb != 0) { mainFbo = mainFb; return }
        if (mainTex == 0) { val ids = IntArray(1); glGenTextures(1, ids, 0); mainTex = ids[0]; glGenFramebuffers(1, ids, 0); mainFb = ids[0] }
        glBindTexture(GL_TEXTURE_2D, mainTex)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, rw, rh, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        glBindFramebuffer(GL_FRAMEBUFFER, mainFb)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, mainTex, 0)
        mainW = rw; mainH = rh; mainFbo = mainFb
    }

    private fun drawAt(s: SceneView.Snap, tS: Double, w: Int, h: Int): Int {
        val p = s.params
        val seed = Cemetery.layout(s.seed)
        val idx = { key: String -> def.settings[def.index(key)].options.indexOf(def.option(p, key)) }
        val gravesN = idx("graves")
        val fogN = idx("fog")
        val hauntN = idx("haunting")
        val windN = idx("wind")
        val lanOn = def.option(p, "lantern") == "on"
        val realistic = def.option(p, "look") == "realistic"
        val cartoon = !realistic
        loadSprites()
        uploadSome()

        // The room's world strip (room plan v7): this picture's left edge, its width, the strip.
        val worldW = s.worldW(Cemetery.W)
        val v = View(s.left(Cemetery.W), w / (s.span * Cemetery.W), h / Cemetery.H, w, h)
        val sky = sky()
        val moonLight = sky.light

        val gk = "$seed/$gravesN/${s.total}"
        if (gk != gravesKey) {
            graves = Cemetery.graves(seed, gravesN, worldW)
            gravesKey = gk
        }
        // The phase moves ~12 degrees a day: redraw the still layer every 2 degrees, and once the ground is in.
        val sk = "$gk/${s.x0}/${s.span}/$realistic/${(sky.angle / 2).toInt()}/${sky.waxing}/$w/$h/${realistic && sprite("ground", 0.0) != null}"
        if (sk != staticKey || tex == 0) {
            drawStatic(seed, s, v, worldW, sky, realistic)
            staticKey = sk
        }

        // Local easing (fog thickens, the lantern is lit or put out over ~2 s).
        val dt = if (lastT.isNaN()) 1e9 else (tS - lastT).coerceIn(0.0, 1.0)
        lastT = tS
        val k = min(1.0, dt / EASE_S)
        val fogMax = Cemetery.fog(fogN).first
        fogA = if (fogA < 0) fogMax else fogA + (fogMax - fogA) * k
        val lanT = if (lanOn) 1.0 else 0.0
        lanA = if (lanA < 0) lanT else lanA + (lanT - lanA) * k
        if (windTo < 0) { windFrom = windN; windTo = windN; windK = 1.0 }
        if (windN != windTo) { windFrom = if (windK < 0.5) windFrom else windTo; windTo = windN; windK = 0.0 }
        windK = min(1.0, windK + dt / EASE_S)
        if (windK >= 1.0) windFrom = windTo

        val moon = Cemetery.moon(worldW)
        val moonPx = floatArrayOf(v.x(moon.first), v.fy(moon.second), moonLight)
        val lan = Cemetery.lantern(seed, tS, worldW)
        val lanI = (lanA * lan.light).toFloat()
        val lanHere = lanI > 0.01f && lan.x > v.left - LANTERN_R && lan.x < v.left + Cemetery.W + LANTERN_R
        val lanPx = if (lanHere) floatArrayOf(v.x(lan.x), v.fy(lan.y), lanI, (LANTERN_R * v.sx).toFloat()) else floatArrayOf(0f, 0f, 0f, 1f)
        val windDir = Cemetery.windDir(seed).toFloat()
        val drift = Cemetery.FOG_DRIFT.getOrElse(windN) { 1.0 }
        val fogOn = fogA > 0.004
        if (fogN > 0) fogLevel = fogN
        // Fog slices: thin ground-hugging layers at these depths, between the rows of graves.
        val fogDepths = if (fogOn && !off(OFF_FOG)) FOG_DEPTHS[fogLevel.coerceIn(1, FOG_DEPTHS.size - 1)] else DoubleArray(0)
        val (cMin, cMax) = crestRange(seed, v)

        // 0. The soft layers (clouds, fog) at a third of the resolution, before anything touches the
        // wall's target: the noise per pixel was most of the frame (fog low: 20 -> 15 fps on p4), and
        // switching targets mid-frame would flush the tiles. They are scaled up where they belong.
        val lw = (w + LOW - 1) / LOW
        val lh = (h + LOW - 1) / LOW
        if (realistic || fogOn) ensureLow(lw, lh)
        val lv = floatArrayOf(v.left.toFloat(), (v.sx * lw / w).toFloat(), (v.sy * lh / h).toFloat(), Cemetery.H.toFloat())
        // The clouds and the fog drift slowly: they are redrawn every other frame (half their cost),
        // and whenever their layout changes.
        frameNo++
        val lowKey = "$lw/$lh/${v.left}/$fogLevel/${fogDepths.size}/$realistic/${(fogA * 50).toInt()}"
        val redrawLow = frameNo % 2 == 0L || lowKey != lastLowKey
        lastLowKey = lowKey
        if (realistic && !off(OFF_CLOUDS) && redrawLow) {
            lowBegin(0, lw, lh)
            glUseProgram(pCloud)
            glUniform2f(u(pCloud, "u_res"), lw.toFloat(), lh.toFloat())
            glUniform4f(u(pCloud, "u_view"), lv[0], lv[1], lv[2], lv[3])
            glUniform4f(u(pCloud, "u_moon"), moon.first.toFloat(), moon.second.toFloat(), (moon.third * MOON_R_REAL).toFloat(), moonLight)
            glUniform3f(u(pCloud, "u_cl"), (tS * drift % FOG_WRAP_S).toFloat(), 0.35f + 0.25f * windN, windDir)
            glActiveTexture(GL_TEXTURE0)
            glBindTexture(GL_TEXTURE_3D, noise)
            glUniform1i(u(pCloud, "u_noise"), 0)
            glEnable(GL_SCISSOR_TEST)
            glScissor(0, (lh - Cemetery.H * 0.66 * lv[2]).toInt().coerceIn(0, lh), lw, lh)
            fullQuad()
            glDisable(GL_SCISSOR_TEST)
            glBindTexture(GL_TEXTURE_3D, 0)
        }
        val fogBands = ArrayList<IntArray>(fogDepths.size)
        if (fogDepths.isNotEmpty()) {
            val (p1, p2) = Cemetery.crestPhases(seed)
            glUseProgram(pFog)
            glUniform2f(u(pFog, "u_res"), lw.toFloat(), lh.toFloat())
            glUniform4f(u(pFog, "u_view"), lv[0], lv[1], lv[2], lv[3])
            glUniform2f(u(pFog, "u_ph"), p1.toFloat(), p2.toFloat())
            glUniform4f(u(pFog, "u_moon"), moon.first.toFloat(), moon.second.toFloat(), moonLight, windDir)
            glUniform4f(u(pFog, "u_lan"), lan.x.toFloat(), lan.y.toFloat(), if (lanHere) lanI else 0f, LANTERN_R.toFloat())
            glActiveTexture(GL_TEXTURE0)
            glBindTexture(GL_TEXTURE_3D, noise)
            glUniform1i(u(pFog, "u_noise"), 0)
            for ((i, d) in fogDepths.withIndex()) {
                val th = fogThick(d)
                // World rows this slice can reach on this wall: above its ground line up to ~4
                // thicknesses, a little below it.
                val top = groundAt(cMin, d) - 3.6 * th
                val bot = groundAt(cMax, d) + 0.9 * th
                fogBands += intArrayOf((h - bot * v.sy).toInt().coerceIn(0, h), (h - top * v.sy).toInt().coerceIn(0, h))
                if (!redrawLow) continue
                lowBegin(1 + i, lw, lh)
                glUseProgram(pFog)
                // The fog rolls faster in more wind (one rate per setting: the same on every wall).
                glUniform4f(u(pFog, "u_fog"), (fogA * FOG_DENSITY).toFloat(), d.toFloat(), th.toFloat(), (tS * drift % FOG_WRAP_S).toFloat())
                glEnable(GL_SCISSOR_TEST)
                glScissor(0, (lh - bot * lv[2]).toInt().coerceIn(0, lh), lw, ((bot - top) * lv[2]).toInt() + 2)
                fullQuad()
                glDisable(GL_SCISSOR_TEST)
            }
            glBindTexture(GL_TEXTURE_3D, 0)
        }
        // Realistic: the ghosts at a third of the resolution (every frame, they move): scaled up they
        // are soft and smoky, their faces half lost, not a crisp cartoon over a film.
        val ghosts = Cemetery.ghosts(seed, hauntN, tS, worldW)
            .filter { it.x > v.left - GHOST_SLACK && it.x < v.left + Cemetery.W + GHOST_SLACK }
        val smoky = realistic && ghosts.isNotEmpty()
        if (smoky) {
            lowBegin(GHOSTS, lw, lh)
            drawGhosts(ghosts, s.seed, v, lw.toFloat() / w, lh.toFloat() / h, lw, lh, GHOST_ALPHA_REAL)
        }
        if (((realistic || fogOn) && redrawLow) || smoky) bindMain()
        glViewport(0, 0, w, h)

        // 1. The still layer (realistic: with the film grain and a darker sky top, a night video).
        val pb = if (realistic) pBlitR else pBlit
        glUseProgram(pb)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, tex)
        glUniform1i(u(pb, "u_tex"), 0)
        if (realistic) {
            glUniform2f(u(pb, "u_res"), w.toFloat(), h.toFloat())
            glUniform1f(u(pb, "u_t"), (tS % 97.0).toFloat())
        }
        fullQuad()

        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)

        // 2. Realistic: clouds drifting across the moon, above the hill (behind the trees).
        if (realistic && !off(OFF_CLOUDS)) lowCompose(0, w, h, (h - Cemetery.H * 0.66 * v.sy).toInt().coerceIn(0, h), h)

        // 3. Trees on the crest, swaying (photos cast their moon shadows down the hill).
        val here = mine(v)
        val trees = here.filter { it.kind == Cemetery.Kind.TREE }
        val drawnTrees = ArrayList<Cemetery.Grave>()
        val photoTrees = HashMap<CemeterySprite, MutableList<SpriteInst>>()
        for (g in trees) {
            val sp = if (realistic) sprite("tree", g.variant) else null
            if (sp == null) { drawnTrees += g; continue }
            photoTrees.getOrPut(sp) { ArrayList() } += SpriteInst(v.x(g.x), v.y(g.y), (g.height * v.sy).toFloat(), g.tilt.toFloat(), 0f,
                lit(g.x, moon.first, sp), wind = windAt(seed, g.x, tS, worldW), windLag = windAt(seed, g.x, tS - LAG_S, worldW),
                phase = (g.variant * 43.0 % 6.2832).toFloat(), bend = 1f, depth = g.depth.toFloat(), shear = shear(g.x, moon.first))
        }
        drawTrees(seed, v, drawnTrees, tS, worldW, moon, moonLight)
        if (!off(OFF_SHADOWS)) for ((sp, items) in photoTrees) spriteBatch(sp, items, v, SHADOW, moonPx, NO_LAN, 0f, 1f, tS, windDir, TREE_CELLS)
        if (!off(OFF_TREES)) for ((sp, items) in photoTrees) spriteBatch(sp, items, v, LIT, moonPx, lanPx, 0f, 1f, tS, windDir, TREE_CELLS, haze = 1f)

        // 4. Back to front by depth: graves, the fog slices between their rows, skeletons, the lantern.
        val stones = here.filter { it.kind != Cemetery.Kind.TREE }
        val skels = Cemetery.skeletons(seed, hauntN, tS, worldW, graves)
            .filter { it.x > v.left - it.height && it.x < v.left + Cemetery.W + it.height }
        val emerge = sprite("skel_emerge", 0.0)
        val rise = emerge ?: sprite("skel_rise", 0.0)
        val walk = sprite("skel_walk", 0.0) ?: rise
        val shown = skels.filter { (if (it.act == Cemetery.Act.RISE) rise else walk) != null }
        val cuts = (shown.map { it.depth } + fogDepths.toList() + (if (lanHere) listOf(lan.depth) else emptyList())).distinct().sorted()
        var from = -1.0
        var nearDrawn = 0
        for (cut in cuts + 2.0) {
            // A stone at a skeleton's own depth is behind it (it stands in front of its grave).
            val run = stones.filter { it.depth > from && it.depth <= cut }
            val lanFront = if (lanHere && run.isNotEmpty() && run.first().depth >= lan.depth) 1f else -1f
            drawGraves(run, v, realistic, moon, moonPx, moonLight, if (lanHere) lan else null, lanI, lanPx, lanFront, tS)
            nearDrawn += run.size
            if (cut > 1.5) break
            fogDepths.indexOfFirst { it == cut }.takeIf { it >= 0 }?.let { i -> lowCompose(1 + i, w, h, fogBands[i][0], fogBands[i][1]) }
            if (lanHere && cut == lan.depth) drawLantern(v, lan, lanI, w, h)
            for (sk in shown.filter { it.depth == cut }) {
                val sp = if (sk.act == Cemetery.Act.RISE) rise!! else walk!!
                drawSkeleton(seed, sk, v, sp, cartoon, moonPx, moon.first, lanPx, lan.depth, tS)
            }
            from = cut
        }

        // 6. Ghosts crossing, over the graves; Fantome's style, decided by the unit that started the scene.
        if (smoky) lowCompose(GHOSTS, w, h, 0, h)
        else if (ghosts.isNotEmpty()) {
            glEnable(GL_BLEND)
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
            drawGhosts(ghosts, s.seed, v, 1f, 1f, w, h, 1f)
        }

        // 7. Crows, high in the sky.
        val crows = Cemetery.crows(seed, hauntN, tS, worldW)
            .filter { it.x > v.left - 2 * it.size && it.x < v.left + Cemetery.W + 2 * it.size }
        if (crows.isNotEmpty()) {
            glUseProgram(pCrow)
            glUniform2f(u(pCrow, "u_res"), w.toFloat(), h.toFloat())
            glUniform3f(u(pCrow, "u_moon"), moonPx[0], moonPx[1], moonLight)
            inst.clear()
            for (c in crows) {
                inst.put(v.x(c.x)).put(v.y(c.y)).put((c.size * v.sx).toFloat()).put((c.flap % FLAP_WRAP).toFloat())
                inst.put(c.dir.toFloat()).put(0f).put(0f).put(0f)
            }
            instances(crows.size)
        }

        glDisable(GL_BLEND)

        // Moving parts here: the lantern, crows, a ghost, a skeleton or a gust in the trees want 20
        // fps; a breeze in the trees, fog or clouds 10; a still wall 5. They come from outside the
        // wall, so a still wall checks 5 times a second.
        val windy = windTo > 0 && trees.isNotEmpty()
        val gust = windy && Cemetery.gustActive(seed, windTo, tS, v.left - SLACK, v.left + Cemetery.W + SLACK, worldW)
        wantFps = when {
            lanHere || crows.isNotEmpty() || ghosts.isNotEmpty() || shown.isNotEmpty() || gust -> 0
            windy || fogOn || realistic -> 10
            else -> 5
        }
        return trees.size + nearDrawn + (if (lanHere) 1 else 0) + crows.size + ghosts.size + shown.size + fogDepths.size + 1
    }

    /** The ghosts with Fantome's shader, at [kx] x [ky] of this wall's pixels on a [rw] x [rh] target, alpha x [alpha]. */
    private fun drawGhosts(ghosts: List<io.github.bogdanr.polyorama.core.scene.GhostPose>, rawSeed: Long, v: View,
                           kx: Float, ky: Float, rw: Int, rh: Int, alpha: Float) {
        val sc = if (Cemetery.scary(rawSeed)) 1f else 0f
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        glUseProgram(pGhost)
        glUniform2f(u(pGhost, "u_res"), rw.toFloat(), rh.toFloat())
        glUniform3f(u(pGhost, "u_tint"), 0.80f - 0.08f * sc, 0.92f + 0.04f * sc, 1.0f - 0.12f * sc)
        glUniform1f(u(pGhost, "u_scary"), sc)
        inst.clear()
        for (g in ghosts) {
            inst.put(v.x(g.x) * kx).put(v.y(g.y) * ky).put((g.size * v.sx).toFloat() * kx).put(g.alpha.toFloat() * alpha)
            inst.put(g.tilt.toFloat()).put((g.phase % PHASE_WRAP).toFloat()).put(g.flip.toFloat()).put(g.mouth.toFloat())
        }
        instances(ghosts.size)
    }

    /**
     * Mirroring of a stone or tree: a v1 sprite has its moonlight baked on its left, so it is turned
     * to face the moon (+1 when the moon is left of world x); a v2 sprite is lit here from wherever
     * the moon is, so it is mirrored by [x] alone, for variety.
     */
    private fun lit(x: Double, moonX: Double, sp: CemeterySprite): Float =
        if (sp.normal != null) (if (((x * 0.013).toLong() and 1L) == 0L) 1f else -1f) else if (moonX <= x) 1f else -1f

    /** The crest's lowest and highest y (world px) over this wall. */
    private fun crestRange(seed: Long, v: View): Pair<Double, Double> {
        var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
        for (k in 0..16) { val c = Cemetery.crest(seed, v.left + Cemetery.W * k / 16.0); lo = min(lo, c); hi = maxOf(hi, c) }
        return lo to hi
    }

    /** The ground line at [depth] under a crest at [crest] (as [Cemetery.groundY]). */
    private fun groundAt(crest: Double, depth: Double) = crest + 6.0 + depth * (Cemetery.H * 0.97 - crest - 6.0)

    /** Height of a fog slice at [depth], world px: deeper (nearer) slices are thicker on the wall. */
    private fun fogThick(depth: Double) = 16.0 + 58.0 * depth

    /** Graves: photographs (realistic, when shipped) with their moon shadows, or the drawn silhouettes. */
    private fun drawGraves(gs: List<Cemetery.Grave>, v: View, realistic: Boolean, moon: Triple<Double, Double, Double>,
                           moonPx: FloatArray, moonLight: Float, lan: Cemetery.Lantern?, lanI: Float, lanPx: FloatArray,
                           lanFront: Float, tS: Double) {
        if (gs.isEmpty()) return
        val drawn = ArrayList<Cemetery.Grave>()
        val photo = LinkedHashMap<CemeterySprite, MutableList<SpriteInst>>()
        for (g in gs) {
            val kind = when (g.kind) { Cemetery.Kind.CROSS -> "cross"; Cemetery.Kind.OBELISK -> "obelisk"; else -> "headstone" }
            val sp = if (realistic) sprite(kind, g.variant, "headstone", "cross") else null
            if (sp == null) { drawn += g; continue }
            photo.getOrPut(sp) { ArrayList() } += SpriteInst(v.x(g.x), v.y(g.y), (g.height * v.sy).toFloat(), g.tilt.toFloat(), 0f,
                lit(g.x, moon.first, sp), depth = g.depth.toFloat(), shear = shear(g.x, moon.first))
        }
        // The obelisk is pale marble: it outshone the grey stones (v1 renders, lighting baked in).
        fun kindGain(sp: CemeterySprite) = if (sp.kind == "obelisk" && sp.normal == null) 0.62f else 1f
        if (drawn.isNotEmpty()) {
            graveUniforms(v, moonLight, moon, lan, lanI)
            inst.clear(); drawn.take(MAX_INST).forEach { putGrave(it, v) }; instances(min(drawn.size, MAX_INST))
        }
        if (off(OFF_STONES)) return
        contact(photo.flatMap { (sp, items) -> items.map { it to sp.aspect } }, v)
        if (!off(OFF_SHADOWS)) for ((sp, items) in photo) spriteBatch(sp, items, v, SHADOW, moonPx, NO_LAN, 0f, 1f, tS, 0f)
        for ((sp, items) in photo) spriteBatch(sp, items, v, LIT, moonPx, lanPx, lanFront, kindGain(sp), tS, 0f, haze = 1f)
    }

    /**
     * Where a stone meets the earth: a soft dark patch a little wider than its foot (ambient
     * occlusion), so it stands in the ground instead of floating over it.
     */
    private fun contact(items: List<Pair<SpriteInst, Double>>, v: View) {
        if (items.isEmpty()) return
        inst.clear()
        var n = 0
        for ((it, aspect) in items) {
            if (n >= MAX_INST) break
            val wPx = (it.heightPx * aspect * 0.42).toFloat()
            inst.put(it.x).put(it.y + 0.03f * it.heightPx).put(0.75f).put(wPx)
            inst.put(0f).put(0f).put(0f).put(0f)
            n++
        }
        glUseProgram(pContact)
        glUniform2f(u(pContact, "u_res"), v.w.toFloat(), v.h.toFloat())
        instances(n)
    }

    private fun drawLantern(v: View, lan: Cemetery.Lantern, lanI: Float, w: Int, h: Int) {
        glBlendFunc(GL_ONE, GL_ONE) // light adds up
        glUseProgram(pLantern)
        glUniform2f(u(pLantern, "u_res"), w.toFloat(), h.toFloat())
        glUniform4f(u(pLantern, "u_l"), v.x(lan.x), v.y(lan.y), lanI, (LANTERN_R * v.sx).toFloat())
        glUniform1f(u(pLantern, "u_px"), v.sx.toFloat())
        fullQuad()
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
    }

    /**
     * A skeleton from its strip, clipped at its ground line, with its moon shadow, and the earth it
     * breaks: the broken soil where it came out, clods thrown up by the hand, the slams and the
     * heave, crumbs falling off the bones as it climbs. The emerge clip carries the climb itself;
     * an old rise strip (v1) is slid up through the ground instead.
     */
    private fun drawSkeleton(seed: Long, sk: Cemetery.Skeleton, v: View, sp: CemeterySprite, cartoon: Boolean,
                             moonPx: FloatArray, moonX: Double, lanPx: FloatArray, lanDepth: Double, tS: Double) {
        val walking = sk.act == Cemetery.Act.WALK
        val cycle = walking && sp.kind == "skel_walk"
        val sc = sk.height / 220.0
        // Where the body came up: behind where it stands (the climb carries it forward over the edge).
        val hole = sk.holeX - sk.dir * HOLE_BACK * sk.height
        val holeA = min(Cemetery.smooth(sk.rise / 0.25), Cemetery.smooth((Cemetery.RISE_S + Cemetery.HOLE_S - sk.rise) / 3.0))
        if (holeA > 0.0) {
            glUseProgram(pContact)
            glUniform2f(u(pContact, "u_res"), v.w.toFloat(), v.h.toFloat())
            inst.clear()
            val open = Cemetery.smooth((sk.rise - Cemetery.STIR_S) / 2.6)
            inst.put(v.x(hole)).put(v.y(sk.groundY + 2.0)).put((0.55 * holeA).toFloat()).put((sk.height * (0.10 + 0.08 * open) * v.sx).toFloat())
            inst.put(0f).put(0f).put(0f).put(0f)
            inst.put(v.x(hole)).put(v.y(sk.groundY + 1.0)).put((0.75 * holeA * open).toFloat()).put((sk.height * 0.07 * v.sx).toFloat())
            inst.put(0f).put(0f).put(0f).put(0f)
            instances(2)
        }
        if (sk.frame >= 0.0) {
            // Whole frames: the mocap moves a lot between two frames, and a crossfade drew two skulls.
            val frame = floor(when {
                cycle -> (sk.frame - floor(sk.frame)) * sp.frames
                walking -> (sp.frames - 1).toDouble()
                else -> sk.frame * (sp.frames - 1) + 0.5
            }).toFloat().coerceIn(0f, (sp.frames - 1).toFloat())
            // A still strip (no walk frames) still steps: a small bob with the distance walked.
            val bob = if (walking && !cycle) (0.02 * sk.height * kotlin.math.abs(kotlin.math.sin(sk.frame * Math.PI * 2))).toFloat() else 0f
            // A v1 rise strip has no root motion: slide it up through the ground, slow at first.
            val slide = if (!walking && sp.kind == "skel_rise") {
                val p = sk.frame
                sk.height * (1 - (Cemetery.smooth(p) * 0.85 + 0.15 * p))
            } else 0.0
            val front = if (lanPx[2] > 0f && sk.depth >= lanDepth) 1f else -1f
            // Every strip is rendered at one pixel scale: size by pixels against the walk strip, whose
            // frame spans the standing skeleton.
            val ref = sprite("skel_walk", 0.0) ?: sp
            val hPx = sk.height * (sp.h * sp.anchorY) / (ref.h * ref.anchorY)
            val one = listOf(SpriteInst(v.x(sk.x), v.y(sk.footY + slide) - bob * v.sy.toFloat(), (hPx * v.sy).toFloat(), 0f, frame, sk.dir.toFloat(),
                clipY = v.y(sk.groundY), alpha = sk.alpha.toFloat(), depth = sk.depth.toFloat(), shear = shear(sk.x, moonX)))
            if (!cartoon) spriteBatch(sp, one, v, SHADOW, moonPx, NO_LAN, 0f, 1f, tS, 0f, loop = cycle)
            spriteBatch(sp, one, v, if (cartoon) SILHOUETTE else LIT, moonPx, lanPx, front, 1f, tS, 0f, loop = cycle, haze = if (cartoon) 0f else 1f)
        }
        if (walking || sk.rise > Cemetery.RISE_S) return
        // Earth: each bit flies from its own moment (strip seconds e = rise - STIR_S) on a parabola.
        val e = sk.rise - Cemetery.STIR_S
        val salt = (sk.holeX * 7.0).toLong()
        val g = 1000.0 * sc
        val body = { t: Double -> hole + (sk.x - hole) * Cemetery.smooth((t - 1.4 - (Cemetery.HAND_S - 0.72)) / 2.7) }
        inst.clear()
        var n = 0
        var k = 0
        fun bit(t0: Double, x0: Double, y0: Double, vx: Double, vy: Double, size: Double) {
            val tau = e - t0
            k++
            if (tau < 0 || n >= MAX_INST) return
            val x = x0 + vx * tau
            val y = y0 - vy * tau + 0.5 * g * tau * tau
            if (y > sk.groundY + 1.5 || tau > 2.0) return
            inst.put(v.x(x)).put(v.y(y)).put(1f).put((size * sc * v.sx).toFloat())
            inst.put(0f).put(0f).put(0f).put(0f)
            n++
        }
        fun r(i: Int) = Rnd.unit(seed, 7600L + k * 8 + i, salt)
        // The earth stirs: crumbs hop over the grave before anything comes out.
        for (c in 0 until 8) bit(-Cemetery.STIR_S + 0.45 * r(0), hole + (r(1) - 0.5) * 0.22 * sk.height, sk.groundY, (r(2) - 0.5) * 30 * sc, (50 + 70 * r(3)) * sc, 1.5 + 1.5 * r(4))
        // The hand punches through: a spray.
        for (c in 0 until 14) bit(0.01 * r(0), hole + (r(1) - 0.3) * 0.12 * sk.height * sk.dir, sk.groundY, (r(2) - 0.5) * 160 * sc, (180 + 240 * r(3)) * sc, 2.0 + 3.5 * r(4))
        // Earth sliding off the forearm while the hand claws the air.
        for (c in 0 until 10) bit(0.25 + 1.3 * r(0), hole + (r(1) - 0.5) * 0.05 * sk.height, sk.groundY - (0.05 + 0.12 * r(2)) * sk.height, (r(3) - 0.5) * 16 * sc, 0.0, 1.0 + 1.5 * r(4))
        // Both slams (right, then left) knock earth sideways; the climb starts a second after the left.
        val late = Cemetery.HAND_S - 0.72
        for ((ts, c0) in listOf(Cemetery.HAND_S + 0.08 to 6, 1.08 + late to 6)) for (c in 0 until c0)
            bit(ts + 0.03 * r(0), hole + sk.dir * 0.28 * sk.height + (r(1) - 0.5) * 0.1 * sk.height, sk.groundY, (r(2) - 0.5) * 140 * sc, (60 + 90 * r(3)) * sc, 1.5 + 2.5 * r(4))
        // The heave: the skull and shoulders break the surface, clods roll off.
        for (c in 0 until 16) {
            val t0 = 1.4 + late + 1.0 * r(0)
            bit(t0, body(t0) + (r(1) - 0.5) * 0.25 * sk.height, sk.groundY - 4 * sc, (r(2) - 0.5) * 120 * sc, (90 + 160 * r(3)) * sc, 2.0 + 3.0 * r(4))
        }
        // Crumbs dropping off the bones as it climbs out.
        for (c in 0 until 18) {
            val t0 = 1.6 + late + 2.6 * r(0)
            bit(t0, body(t0) + (r(1) - 0.5) * 0.22 * sk.height, sk.groundY - (0.08 + 0.45 * r(2)) * sk.height * Cemetery.smooth((t0 - 1.4 - late) / 1.5), (r(3) - 0.5) * 20 * sc, 0.0, 1.0 + 1.8 * r(4))
        }
        // The knee comes over the edge.
        for (c in 0 until 6) bit(3.0 + late + 0.1 * r(0), body(3.0 + late) + sk.dir * 0.15 * sk.height, sk.groundY, (r(2) - 0.5) * 100 * sc, (60 + 80 * r(3)) * sc, 1.5 + 2.0 * r(4))
        if (n == 0) return
        glUseProgram(pDirt)
        glUniform2f(u(pDirt, "u_res"), v.w.toFloat(), v.h.toFloat())
        instances(n)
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
        /** Sprite instance: 3 x vec4 (ground point, frame/flip/clip/alpha, wind). */
        const val S_STRIDE = 12 * 4
        /** The real Moon is drawn a little larger than the drawn one (its maria need the pixels). */
        const val MOON_R_REAL = 1.3
        /** Grid a photo tree bends on (columns, rows). */
        val TREE_CELLS = intArrayOf(6, 14)
        val ONE_CELL = intArrayOf(1, 1)
        /** No lantern light on a sprite batch. */
        val NO_LAN = floatArrayOf(0f, 0f, 0f, 1f)
        /** Half the widest passing-ghost quad (0.85 units x ~90 px) plus tilt. */
        const val GHOST_SLACK = 150.0
        /** Keeps the ghosts' wave phase small for float precision (as Fantome). */
        const val PHASE_WRAP = 16384.0
        /** The hole is this many skeleton heights behind where a climbed-out skeleton stands. */
        const val HOLE_BACK = 0.5
        /** Longest the outgoing picture waits for the sprites. */
        const val LOAD_WAIT_MS = 6000L
        /** Clouds and fog are drawn at 1/LOW of the wall's resolution (both are soft). */
        const val LOW = 3
        const val OFF_CLOUDS = 1
        const val OFF_FOG = 2
        const val OFF_TREES = 4
        const val OFF_SHADOWS = 8
        const val OFF_POST = 16
        const val OFF_STONES = 32
        const val OFF_BLOOM = 64
        /** Most pixels the scene draws at (720p); a larger wall gets them scaled up. */
        const val MAX_PIXELS = 1280 * 720
        /** Sprite modes: lit (from the normal atlas, or as rendered), cartoon silhouette, moon shadow. */
        const val LIT = 0
        const val SILHOUETTE = 1
        const val SHADOW = 2
        /** Moon shadow length per unit of height (the moon stands high behind the hill). */
        const val SHADOW_LEN = 0.42f
        /** Fog slice depths for fog off (none) / low / dense: thin layers between the rows of graves. */
        val FOG_DEPTHS = arrayOf(doubleArrayOf(), doubleArrayOf(0.22, 0.6, 0.9), doubleArrayOf(0.06, 0.34, 0.62, 0.9))
        const val MAX_FOG = 4
        /** The low-resolution layer the halation glows from (after the clouds and the fog slices). */
        const val BLOOM = 1 + MAX_FOG
        /** The realistic look's ghosts, drawn small so they come out soft as smoke. */
        const val GHOSTS = 2 + MAX_FOG
        /** A realistic ghost is thinner than Fantome's: half smoke. */
        const val GHOST_ALPHA_REAL = 0.72f
        /** Peak density of one slice per unit of the fog setting's alpha ([Cemetery.fog]). */
        const val FOG_DENSITY = 1.15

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
uniform vec4 u_moon; // world x, y, radius, -
uniform vec3 u_sun;  // towards the Sun (x right, y up, z to the viewer): tonight's phase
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
    // The moon in tonight's phase (the dark part keeps a trace of earthshine).
    float disc = 1.0 - smoothstep(R - px, R + px, r);
    vec2 m = d / R;
    vec3 sn = vec3(m.x, -m.y, sqrt(max(0.0, 1.0 - dot(m, m))));
    float lit = disc * smoothstep(-0.04, 0.04, dot(sn, u_sun));
    // Maria: a few soft grey patches (not a pattern), and a slightly darker limb.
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

        /**
         * The realistic sky: a night photo's gradient (near black overhead, a little lighter at
         * the horizon), a wide soft aureole round the Moon (the disc itself is [MoonBody]), the
         * hill covered by the ground photo when it is shipped, darker far away, a cold rim on the
         * crest.
         */
        const val FS_SKY_R = """#version 300 es
precision highp float;
uniform vec2 u_res;
uniform vec4 u_view;
uniform vec2 u_ph;
uniform vec4 u_moon; // world x, y, radius, -
uniform vec3 u_sun;
uniform float u_ml;
uniform sampler2D u_ground;
uniform sampler2D u_gnorm;
uniform vec2 u_gsz;  // ground photo width px; 0 none, 1 a v1 strip (lit as rendered), 2 albedo + normal (lit here)
out vec4 o;
""" + COMMON + """
void main() {
    vec2 w = world();
    float H = u_view.w;
    float crest = H * (0.58 + 0.028 * sin(w.x * 0.0019 + u_ph.x) + 0.012 * sin(w.x * 0.0053 + u_ph.y));
    float px = 1.0 / u_view.z;
    float above = crest - w.y;
    float hgt = clamp(above / crest, 0.0, 1.0);
    vec3 col = mix(vec3(0.030, 0.036, 0.050), vec3(0.005, 0.008, 0.018), pow(hgt, 0.6)) * (0.6 + 0.4 * u_ml);
    vec2 d = w - u_moon.xy;
    float r = length(d);
    float R = u_moon.z * 1.3;
    col += vec3(0.55, 0.62, 0.75) * (0.10 * exp(-r / (R * 1.4)) + 0.040 * exp(-r / (R * 5.0)) + 0.014 * exp(-r / (R * 16.0))) * u_ml;
    float ground = smoothstep(-px, px, -above);
    vec3 g = vec3(0.0);
    if (u_gsz.y > 1.5) {
        // Albedo + normal tile on a plane seen in perspective, lit by the moon behind the hill: the
        // blades and leaves that face it catch a cold rim, the rest is deep blue shade; patches of
        // bare earth and grass at a larger scale; far away it melts into the haze at the horizon.
        float v = clamp((w.y - crest) / max(H - crest, 1.0), 0.0, 1.0);
        float s = mix(0.26, 1.0, v);
        vec2 uv = vec2((w.x - u_moon.x) / (360.0 * s), 1.5 / s);
        vec3 alb = texture(u_ground, uv).rgb;
        vec3 nt = texture(u_gnorm, uv).rgb * 2.0 - 1.0;
        vec3 n = normalize(vec3(nt.x, nt.z * 1.6, -nt.y));
        vec2 dm = vec2(u_moon.x - w.x, w.y - u_moon.y);
        vec3 L = normalize(vec3(normalize(dm) * 0.62, -0.62));
        vec3 moonC = vec3(0.56, 0.67, 0.96) * u_ml;
        // Large soft patches (more moss here, bare earth there): smooth, never blocks.
        float patchy = 0.78 + 0.22 * sin(w.x * 0.0041 + uv.y * 1.3) * sin(w.x * 0.0017 - uv.y * 0.7 + 1.3);
        g = alb * (vec3(0.022, 0.028, 0.048) + moonC * max(dot(n, L), 0.0) * 0.75) * patchy * (0.45 + 0.55 * v);
        g += moonC * 0.035 * (1.0 - v) * (1.0 - v); // the hill top glows faintly against the moonlit sky
        g = mix(g, vec3(0.028, 0.034, 0.050), (1.0 - v) * (1.0 - v) * 0.55);
    } else if (u_gsz.y > 0.5) {
        float v = clamp((w.y - crest) / max(H - crest, 1.0), 0.0, 1.0);
        // The ground as a plane seen in perspective: s = how near the row is (1 at the bottom). x is
        // measured from the middle of the room (the same on every wall), so rows never slide.
        float s = mix(0.28, 1.0, v);
        vec2 uv = vec2((w.x - u_moon.x) / (u_gsz.x * 0.7 * s), 2.4 / s); // ~1.5 texels per px across, as deep (texture 4:1)
        // Two samples half a tile apart in depth hide the bands where the photo mirrors (still layer: free).
        vec3 t2 = 0.5 * (texture(u_ground, uv).rgb + texture(u_ground, uv + vec2(0.37, 0.5)).rgb);
        g = t2 * (0.14 + 0.30 * v) * (0.55 + 0.45 * u_ml) * vec3(0.80, 0.88, 1.05);
    }
    // The crest only melts into the sky glow: a hard rim line read as a drawing.
    float rim = exp(-max(-above, 0.0) / (9.0 * px)) * 0.022 * u_ml;
    col = mix(col, g, ground) + vec3(0.55, 0.62, 0.78) * rim * ground;
    col += (hash(gl_FragCoord.xy) - 0.5) / 255.0;
    o = vec4(max(col, 0.0), 1.0);
}"""

        /**
         * One sprite per instance on a grid of cells (1x1 for stones and skeletons, [TREE_CELLS] for
         * trees, which bend with the wind like the drawn ones). The frame is mirrored by `flip`.
         * Shadow mode: mirrored below the foot, [SHADOW_LEN] long, leaning by the instance's shear.
         * Two neighbouring frames are sampled and crossfaded (smooth motion from a short strip).
         */
        const val VS_SPRITE = """#version 300 es
layout(location = 0) in vec4 a0; // ground point x, y (screen px, y down), frame height px, tilt
layout(location = 1) in vec4 a1; // frame (fractional), flip (+-1), clip y (screen px, y down; < 0 none), alpha | shadow shear
layout(location = 2) in vec4 a2; // trees: wind now, wind LAG_S ago, phase, bend; others: -, -, depth, 0
uniform vec2 u_res;
uniform vec2 u_grid;   // columns, rows of the strip
uniform vec2 u_frames; // frames, loop (1) or clamp (0)
uniform vec2 u_anchor; // the ground point in a frame (0..1, y down)
uniform float u_aspect;
uniform vec2 u_cells;
uniform vec2 u_tm;     // time s (wrapped), wind direction
uniform float u_mode;  // 0 lit, 1 silhouette, 2 shadow
uniform float u_shlen;
out vec2 v_uv0;
out vec2 v_uv1;
out float v_mix;
out float v_a;
out float v_y;
out float v_h;
flat out float v_clip;
flat out float v_flip;
flat out float v_depth;
vec2 cellUv(float f, vec2 q) {
    float row = floor(f / u_grid.x);
    return (vec2(f - row * u_grid.x, row) + q) / u_grid;
}
void main() {
    int cell = gl_VertexID / 6;
    int k = gl_VertexID - cell * 6;
    int nx = int(u_cells.x + 0.5);
    vec2 ij = vec2(float(cell - (cell / nx) * nx), float(cell / nx));
    vec2 cc = k == 0 ? vec2(0.0) : (k == 1 || k == 3) ? vec2(1.0, 0.0) : (k == 2 || k == 5) ? vec2(0.0, 1.0) : vec2(1.0);
    vec2 q = (ij + cc) / u_cells; // 0..1 in the frame, y down
    vec2 p = vec2((q.x - u_anchor.x) * u_aspect * a1.y, u_anchor.y - q.y); // frame heights, y up
    // Sway as the drawn trees: weight by height over the ground, the crown LAG_S behind.
    float w = pow(clamp(p.y / max(u_anchor.y, 1e-3), 0.0, 1.0), 2.0) * a2.w;
    if (w > 0.0) {
        float s = mix(a2.x, a2.y, w);
        float t = u_tm.x;
        float rock = 0.80 + 0.20 * sin(t * 1.9 + a2.z);
        float dx = u_tm.y * 0.075 * s * rock * w + 0.014 * (0.3 + s) * w * w * sin(t * 5.3 + p.x * 23.0 + p.y * 17.0 + a2.z);
        p += vec2(dx, -0.5 * dx * dx / max(p.y, 0.2));
    }
    v_h = clamp(p.y / max(u_anchor.y, 1e-3), 0.0, 1.0);
    float sn = sin(a0.w), cs = cos(a0.w);
    vec2 r = vec2(cs * p.x - sn * p.y, sn * p.x + cs * p.y) * a0.z;
    vec2 upright = a0.xy + vec2(r.x, -r.y);
    vec2 px = upright;
    if (u_mode > 1.5) {
        // The moon shadow: what stands above the ground, laid down towards the viewer and leaning.
        float hh = max(r.y, 0.0);
        px = a0.xy + vec2(r.x + a1.w * hh * u_shlen, hh * u_shlen);
    }
    float f = a1.x;
    float f0 = floor(f);
    float f1 = f0 + 1.0;
    if (u_frames.y > 0.5) { f0 = mod(f0, u_frames.x); f1 = mod(f1, u_frames.x); }
    else { f0 = clamp(f0, 0.0, u_frames.x - 1.0); f1 = clamp(f1, 0.0, u_frames.x - 1.0); }
    v_uv0 = cellUv(f0, q);
    v_uv1 = cellUv(f1, q);
    v_mix = fract(f);
    v_a = u_mode > 1.5 ? 1.0 : a1.w;
    v_y = upright.y; // the clip (a skeleton's ground) cuts the upright figure, also for its shadow
    v_clip = a1.z;
    v_flip = a1.y;
    v_depth = a2.w > 0.0 ? 0.02 : a2.z;
    vec2 ndc = px / u_res * 2.0 - 1.0;
    gl_Position = vec4(ndc.x, -ndc.y, 0.0, 1.0);
}"""

        /**
         * Lit (v2, a normal atlas): the moon stands behind the scene, high, so it rims what faces it
         * (from where it really is for this wall), the rest stays in deep blue shade with a little
         * sky fill; a faint sheen on wet stone and bone; the lantern as a warm point light, from
         * behind what stands in front of it, from the front otherwise; far things sink into the
         * night haze. Lit (v1): the render's own lighting. Silhouette (cartoon): black with a cold rim
         * on the side facing the moon. Shadow: soft black, fading along its length. Below the clip
         * line (a skeleton's ground) nothing shows; just above it the bones are dark with earth.
         */
        const val FS_SPRITE = """#version 300 es
precision highp float;
in vec2 v_uv0;
in vec2 v_uv1;
in float v_mix;
in float v_a;
in float v_y;
in float v_h;
flat in float v_clip;
flat in float v_flip;
flat in float v_depth;
uniform sampler2D u_tex;
uniform sampler2D u_ntex;
uniform float u_hasN;
uniform float u_mode;  // 0 lit, 1 silhouette, 2 shadow
uniform vec3 u_moon;   // gl_FragCoord x, y, moonlight
uniform vec4 u_lan;    // gl_FragCoord x, y, intensity (> 0 in front of the lantern, < 0 behind), radius px
uniform float u_gain;
uniform float u_haze;
out vec4 o;
void main() {
    float above = v_clip > 0.0 ? v_clip - v_y : 1e3;
    if (above <= 0.0) discard;
    if (u_mode > 1.5) {
        float sa = texture(u_tex, v_uv0, 2.5).a;
        if (v_mix > 0.004) sa = mix(sa, texture(u_tex, v_uv1, 2.5).a, v_mix);
        float a = sa * 0.62 * (1.0 - 0.75 * v_h) * smoothstep(0.0, 2.5, above);
        if (a < 0.004) discard;
        o = vec4(0.0, 0.0, 0.0, a);
        return;
    }
    bool two = v_mix > 0.004; // a still or a frame exactly on its step: one sample
    // Soft focus: the far rows and the trees on the crest are out of focus, as through a lens.
    float dof = u_haze * clamp(1.0 - v_depth * 1.6, 0.0, 1.0) * 1.6;
    vec4 c = texture(u_tex, v_uv0, dof);
    if (two) c = mix(c, texture(u_tex, v_uv1, dof), v_mix);
    if (c.a < 0.004) discard;
    float ab = texture(u_tex, v_uv0, 2.0 + dof).a;
    if (two) ab = mix(ab, texture(u_tex, v_uv1, 2.0 + dof).a, v_mix);
    float edge = clamp((c.a - ab) * 2.5, 0.0, 1.0);
    vec2 dm = u_moon.xy - gl_FragCoord.xy;
    vec2 toMoon = dm / max(length(dm), 1.0);
    vec3 warm = vec3(1.0, 0.60, 0.26);
    vec3 col;
    if (u_mode > 0.5) {
        vec2 g = vec2(dFdx(ab), dFdy(ab));
        vec2 n = -g / max(length(g), 1e-5);
        col = vec3(0.60, 0.68, 0.86) * edge * (0.2 + 0.8 * max(dot(n, toMoon), 0.0)) * 0.6 * u_moon.z;
    } else if (u_hasN > 0.5) {
        vec4 nc = texture(u_ntex, v_uv0);
        if (two) nc = mix(nc, texture(u_ntex, v_uv1), v_mix);
        vec3 n = normalize((nc.rgb / max(nc.a, 1e-3)) * 2.0 - 1.0);
        n.x *= v_flip;
        // The moon high and a little behind: it rims what faces it, but still grazes the faces
        // (wrapped), so a stone reads as stone, not as a cut-out.
        vec3 L = normalize(vec3(toMoon * 0.80, -0.18));
        vec3 moonC = vec3(0.56, 0.67, 0.96) * u_moon.z;
        float ndl = clamp((dot(n, L) + 0.25) / 1.25, 0.0, 1.0);
        vec3 amb = vec3(0.050, 0.062, 0.100) * (0.55 + 0.45 * n.y);
        vec3 fill = vec3(0.16, 0.19, 0.27) * max(dot(n, vec3(0.0, 0.40, 0.92)), 0.0);
        vec3 hv = normalize(L + vec3(0.0, 0.0, 1.0));
        col = c.rgb * (amb + fill + moonC * ndl * 1.7) + moonC * pow(max(dot(n, hv), 0.0), 22.0) * 0.10 * c.a;
        if (u_lan.z != 0.0) {
            vec3 Ll = vec3(u_lan.xy - gl_FragCoord.xy, (u_lan.z > 0.0 ? -0.45 : 0.6) * u_lan.w);
            float d2 = dot(Ll, Ll);
            Ll *= inversesqrt(d2);
            float fall = abs(u_lan.z) * exp(-d2 / (u_lan.w * u_lan.w * 0.5));
            col += c.rgb * warm * fall * max(dot(n, Ll), 0.0) * 2.6 + warm * fall * edge * c.a * (u_lan.z > 0.0 ? 0.5 : 0.0);
        }
        // Low key: only what the moon rims really shows; the rest stays in the dark.
        col *= u_gain * mix(0.45, 0.80, v_depth);
    } else {
        col = c.rgb * u_gain * (0.75 + 0.25 * u_moon.z) * mix(0.75, 1.0, v_depth);
        if (u_lan.z != 0.0) {
            vec2 dl = u_lan.xy - gl_FragCoord.xy;
            float fall = abs(u_lan.z) * exp(-dot(dl, dl) / (u_lan.w * u_lan.w * 0.35));
            if (u_lan.z > 0.0) col += warm * fall * edge * 0.9;
            else col += warm * fall * (1.1 * col + 0.05 * c.a);
        }
    }
    // Night haze: the farther, the more it melts into the dark blue air.
    float hz = u_haze * (1.0 - v_depth) * 0.62;
    col = mix(col, vec3(0.030, 0.036, 0.052) * c.a, hz);
    // Fresh earth on whatever is just out of the ground.
    col *= mix(0.30, 1.0, smoothstep(0.0, 16.0, above));
    float a = c.a * smoothstep(0.0, 2.5, above);
    // Feathered edges (realistic): the outline dissolves into the night instead of being cut out.
    if (u_haze > 0.0) {
        float soft = mix(c.a, min(c.a, ab * 1.5), 0.65);
        col *= soft / max(c.a, 1e-4);
        a *= soft / max(c.a, 1e-4);
    }
    o = vec4(col, c.a) * (a / max(c.a, 1e-4)) * v_a;
}"""

        /**
         * Clouds drifting across the moon (realistic): two octaves of the shared noise volume, dark
         * grey-blue where thick, lit silver at the thin edges near the moon, thinning towards the
         * horizon. Drawn over the still layer, behind the trees.
         */
        const val FS_CLOUD = """#version 300 es
precision highp float;
precision highp sampler3D;
uniform vec2 u_res;
uniform vec4 u_view;
uniform vec4 u_moon; // world x, y, radius, moonlight
uniform vec3 u_cl;   // time s, cover 0..1, wind direction
uniform sampler3D u_noise;
out vec4 o;
""" + COMMON + """
void main() {
    vec2 w = world();
    float H = u_view.w;
    float t = u_cl.x;
    vec3 q = vec3(w.x * 0.0003 - t * 0.0021 * u_cl.z, w.y * 0.0009, t * 0.0007);
    float n = 0.64 * textureLod(u_noise, q, 0.0).r + 0.36 * textureLod(u_noise, q * 2.7 + vec3(0.37, 0.11, 0.0), 0.0).r;
    n = (n - 0.5) * 1.7 + 0.5; // fbm sits close to 0.5: stretch it into banks and gaps (more drew contour rings)
    float a = smoothstep(0.50 - 0.20 * u_cl.y, 0.85, n) * smoothstep(H * 0.62, H * 0.36, w.y) * 0.9;
    if (a < 0.004) discard;
    float r = length(w - u_moon.xy) / u_moon.z;
    float thin = 1.0 - smoothstep(0.1, 0.8, a);
    // Moonlit from above: grey-blue, a little brighter than the sky behind; silver at the thin
    // edges close to the moon. Thick banks in front of the moon hide most of it.
    vec3 col = vec3(0.060, 0.068, 0.088) * (0.4 + 0.6 * u_moon.w) * (0.55 + 0.45 * thin)
             + vec3(0.70, 0.75, 0.86) * exp(-r / 4.0) * (0.12 + 0.80 * thin) * u_moon.w
             + vec3(0.90, 0.92, 1.00) * exp(-r / 1.4) * 0.40 * thin * u_moon.w;
    a += (hash(gl_FragCoord.xy) - 0.5) / 255.0;
    o = vec4(col * a, a);
}"""

        /**
         * The still layer with film grain (realistic): a fresh grain every frame, multiplied in so
         * black stays black on the wall, and a little darker towards the top and bottom (only
         * vertically: walls side by side must not show seams). Costs no pass of its own.
         */
        const val FS_BLIT_R = """#version 300 es
precision highp float;
uniform sampler2D u_tex;
uniform vec2 u_res;
uniform float u_t;
out vec4 o;
float hash(vec2 p) { vec3 p3 = fract(vec3(p.xyx) * 0.1031); p3 += dot(p3, p3.yzx + 33.33); return fract((p3.x + p3.y) * p3.z); }
void main() {
    vec2 f = gl_FragCoord.xy;
    // Grain and vignette moved to the film finish (FS_POST), over everything.
    o = vec4(texelFetch(u_tex, ivec2(f), 0).rgb, 1.0);
}"""

        /**
         * The halation layer, small: the bright parts of the finished frame, already spread wide
         * (the blur runs here, on a ninth of the pixels; the full-size finish reads it once).
         */
        const val FS_BRIGHT = """#version 300 es
precision mediump float;
uniform sampler2D u_tex;
uniform vec2 u_res;
out vec4 o;
vec3 bright(vec2 uv) {
    vec3 c = textureLod(u_tex, uv, 0.0).rgb;
    return c * smoothstep(0.08, 0.55, max(c.r, max(c.g, c.b)));
}
void main() {
    vec2 uv = gl_FragCoord.xy / u_res;
    vec2 px = 1.0 / u_res;
    vec3 b = bright(uv) * 0.6
           + (bright(uv + vec2(px.x * 2.5, 0.0)) + bright(uv - vec2(px.x * 2.5, 0.0))
            + bright(uv + vec2(0.0, px.y * 2.5)) + bright(uv - vec2(0.0, px.y * 2.5))) * 0.4
           + (bright(uv + px * 4.0) + bright(uv - px * 4.0)
            + bright(uv + vec2(px.x, -px.y) * 4.0) + bright(uv - vec2(px.x, -px.y) * 4.0)) * 0.25;
    o = vec4(b / 3.2, 1.0);
}"""

        /**
         * The film finish (realistic): halation (a wide soft glow round the moon, the lantern, the
         * ghosts, slightly red like film), a filmic tone curve, colour drained to a cool moonlight
         * except warm light, blacks lifted into a deep teal so the shapes sink into the darkness,
         * grain and a vignette (stronger top and bottom than at the sides, where walls meet).
         */
        const val FS_POST = """#version 300 es
precision mediump float;
uniform sampler2D u_tex;
uniform sampler2D u_bloom;
uniform vec2 u_res;
uniform vec2 u_lpx;
uniform float u_t;
out vec4 o;
void main() {
    vec2 uv = gl_FragCoord.xy / u_res;
    vec3 c = texture(u_tex, uv).rgb + texture(u_bloom, uv).rgb * vec3(0.62, 0.61, 0.64);
    float l = dot(c, vec3(0.299, 0.587, 0.114));
    // Warm light keeps its colour (the lantern); judged against brightness, so the bright moon's
    // slightly warm edge is not mistaken for it (it showed a yellow band).
    float warm = smoothstep(0.30, 0.65, (c.r - c.b) / max(l, 0.03));
    c = mix(vec3(l), c, 0.55 + 0.45 * warm);
    c *= mix(vec3(0.84, 0.95, 1.12), vec3(1.0), warm);
    // Filmic shoulder (extended Reinhard, white at 1.2: the moon stays the brightest thing in the
    // frame, near white) and a toe that presses the deep shadows down.
    c = 1.12 * c * (1.0 + c / 1.44) / (1.0 + c);
    c = c * c / (c + 0.04);
    c = c * 0.97 + vec3(0.008, 0.012, 0.017);
    float y = uv.y;
    float vig = (1.0 - 0.30 * smoothstep(0.50, 1.05, y)) * (1.0 - 0.25 * smoothstep(0.35, -0.05, y));
    // Grain: one cheap hash per pixel, a new pattern every frame.
    vec2 p = gl_FragCoord.xy + vec2(u_t * 97.3, u_t * 51.1);
    float g = (fract(sin(dot(mod(p, 512.0), vec2(12.9898, 78.233))) * 43758.5453) - 0.5) * 0.10;
    o = vec4(c * vig * (1.0 + g), 1.0);
}"""

        /** A low-resolution layer scaled up to the wall (bilinear), premultiplied. */
        const val FS_UP = """#version 300 es
precision mediump float;
uniform sampler2D u_tex;
uniform vec2 u_res;
out vec4 o;
void main() { o = texture(u_tex, gl_FragCoord.xy / u_res); }"""

        /** Contact shade under a stone ([VS_STAR] quads: brightness = strength, size = half width): a flat soft ellipse. */
        const val FS_CONTACT = """#version 300 es
precision mediump float;
in vec2 v_p;
in float v_b;
out vec4 o;
void main() {
    float r = length(v_p * vec2(1.0 / 1.6, 1.0 / 0.32));
    float a = v_b * (1.0 - smoothstep(0.25, 1.0, r));
    o = vec4(0.0, 0.0, 0.0, a);
}"""

        /** A clod of earth thrown up by a rising skeleton ([VS_STAR] quads: brightness = alpha). */
        const val FS_DIRT = """#version 300 es
precision mediump float;
in vec2 v_p;
in float v_b;
out vec4 o;
void main() {
    float r = length(v_p * vec2(1.0, 1.25));
    float a = v_b * (1.0 - smoothstep(0.65, 1.0, r));
    vec3 c = vec3(0.040, 0.032, 0.026) + vec3(0.10, 0.11, 0.13) * max(0.0, -v_p.y) * 0.5;
    o = vec4(c * a, a);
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

        /**
         * One slice of ground fog at depth `u_fog.y` (Cimitir v3): it lies on the hill along that
         * depth's ground line, densest at the ground and thinning upwards over `u_fog.z` world px,
         * so the stones of that row stand in it to their knees. Warped noise that drifts with the
         * wind and slowly churns in place; moonlit from above and behind (bright tops, a glow towards
         * the moon, dark undersides), warm around the lantern. Drawn at low resolution.
         */
        const val FS_FOG = """#version 300 es
precision highp float;
precision highp sampler3D;
uniform vec2 u_res;
uniform vec4 u_view;
uniform vec2 u_ph;
uniform vec4 u_fog;  // density, depth, thickness (world px), time s
uniform vec4 u_moon; // world x, y, moonlight, wind direction
uniform vec4 u_lan;  // world x, y, intensity, radius (world px)
uniform sampler3D u_noise;
out vec4 o;
""" + COMMON + """
void main() {
    vec2 w = world();
    float H = u_view.w;
    float d = u_fog.y;
    float crest = H * (0.58 + 0.028 * sin(w.x * 0.0019 + u_ph.x) + 0.012 * sin(w.x * 0.0053 + u_ph.y));
    float gy = crest + 6.0 + d * (H * 0.97 - crest - 6.0);
    float th = u_fog.z;
    float hgt = gy - w.y; // above this slice's ground line
    float prof = exp(-max(hgt, 0.0) / th) * smoothstep(-0.8 * th, 0.0, hgt);
    if (prof < 0.01) discard;
    float t = u_fog.w;
    // Long, low banks: stretched sideways, thin in height (fog lies in layers), nearer = bigger.
    float sc = mix(0.0011, 0.00045, d);
    vec3 q = vec3(w.x * sc - t * 0.009 * u_moon.w, hgt * sc * 6.0 + d * 3.7, t * 0.006 + d * 1.9);
    vec2 wq = vec2(textureLod(u_noise, q * 0.5 + vec3(0.31, 0.12, t * 0.003), 0.0).r,
                   textureLod(u_noise, q * 0.5 + vec3(0.73, 0.91, 0.27), 0.0).r) - 0.5;
    q.xy += wq * vec2(0.45, 0.25); // a gentle warp: slow curls, never marble veins
    float n = 0.65 * textureLod(u_noise, q, 0.0).r + 0.35 * textureLod(u_noise, q * 2.1 + vec3(0.5, 0.2, 0.0), 0.0).r;
    n = clamp((n - 0.5) * 1.4 + 0.5, 0.0, 1.0);
    // Soft: the profile carries the fog, the noise only thins and thickens it. Far rows gather more.
    float a = u_fog.x * prof * (0.30 + 0.70 * smoothstep(0.2, 0.8, n)) * mix(1.3, 0.75, d);
    if (a < 0.003) discard;
    float top = smoothstep(-0.2 * th, 1.4 * th, hgt);
    float fwd = exp(-abs(w.x - u_moon.x) / 900.0);
    vec3 col = vec3(0.40, 0.46, 0.58) * (0.30 + 0.70 * u_moon.z) * (0.45 + 0.55 * top + 0.45 * fwd * (1.0 - min(a * 2.0, 1.0)));
    if (u_lan.z > 0.0) {
        vec2 dl = w - u_lan.xy;
        col += vec3(1.0, 0.58, 0.22) * 1.7 * u_lan.z * exp(-dot(dl, dl) / (u_lan.w * u_lan.w * 0.6));
    }
    a = clamp(a + (hash(gl_FragCoord.xy) - 0.5) / 255.0, 0.0, 1.0);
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
