package io.github.bogdanr.polyorama.agent.scene.snowglobe

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.opengl.GLES30.*
import android.opengl.GLUtils
import io.github.bogdanr.polyorama.agent.scene.Gl
import io.github.bogdanr.polyorama.agent.scene.SceneDraw
import io.github.bogdanr.polyorama.agent.scene.SceneHost
import io.github.bogdanr.polyorama.agent.scene.SceneSnap
import io.github.bogdanr.polyorama.agent.scene.SceneStats
import io.github.bogdanr.polyorama.agent.scene.gfx.Gfx
import io.github.bogdanr.polyorama.agent.scene.gfx.StarField
import io.github.bogdanr.polyorama.core.scene.Rnd
import io.github.bogdanr.polyorama.core.snowglobe.GlobeCatalog
import io.github.bogdanr.polyorama.core.snowglobe.GlobeLayout
import io.github.bogdanr.polyorama.core.snowglobe.SnowGlobe
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.TimeZone
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The Snow Globe (plan snow-globe v1): one side of a Romanian village square at night on every wall, snow
 * falling in front of it in three depths, the lights of the village coming on house by house.
 *
 * **Nothing is needed to start** (owner 2026-12-07: "start the scene with some of the assets missing and show
 * them when downloaded in a seamless clever way"). The night sky and the snow are drawn from code, so a wall
 * opens on a snowy night at once; then, as each picture lands ([SnowGlobeStore]):
 *  - the **preview** (a small copy of the whole plate) comes in out of the dark like a village appearing through
 *    falling snow, softened (it is small), and its lights wake one by one;
 *  - the **full plate** (this picture's part only, decoded at the size the wall needs) takes over behind a
 *    **flurry** that sweeps across the wall, so the sharpening is never seen as a switch;
 *  - lights belong to numbered groups ([GlobeCatalog.IDS], numbered left to right), each with its own level in a
 *    256-entry table the CPU writes every frame: the wake-up sweep, the lighting ceremony, twinkling.
 *
 * Every motion is a function of (seed, show time, world position): two pictures of one wall show one snowfall.
 */
/** Measuring only (`POST /api/snowglobe/skip/<mask>`): parts of the frame left out, to see what each costs. 0 = all drawn. */
internal object SnowGlobeBench {
    @Volatile var skip = 0
    const val SKY = 1; const val LEVEL = 2; const val PLATE = 4; const val BLIT = 8; const val TINT = 16; const val BULBS = 32
    const val FIGURES = 64; const val SNOW = 128; const val FEATHER = 256; const val GLOW = 512; const val GLINTS = 1024
    fun off(bit: Int) = skip and bit != 0
}

class SnowGlobeDraw(private val ctx: Context) : SceneDraw {

    private val stars = StarField()
    /** The ceiling and the floor (projectors aimed up or down). */
    private val overhead = SnowGlobeOverhead()
    private val overPts = object : SnowGlobeOverhead.Points {
        override fun add(x: Double, y: Double, size: Float, r: Float, g: Float, b: Float, a: Float) = spark(x, y, size, r, g, b, a)
        override fun flush() = flushSparks()
    }
    /** Tonight's real Moon (NASA LRO maps, the phase and libration of the date), over the church. */
    private val moonBody = io.github.bogdanr.polyorama.agent.scene.gfx.MoonBody(ctx)
    private var vao = 0
    private var plateProg = 0
    private var snowProg = 0

    // Plate uniforms
    private var uMap = 0; private var uReg = 0; private var uFull = 0; private var uSwap = 0; private var uFade = 0
    private var uGlob = 0; private var uTime = 0; private var uHaveIds = 0; private var uPrevSharp = 0; private var uPrevOn = 0
    // Snow uniforms
    private var sPic = 0; private var sLay = 0; private var sMov = 0; private var sOff = 0; private var sSeed = 0
    private var sShake = 0; private var sStreak = 0; private var sDir = 0
    private var sFlur = 0; private var sFrac = 0; private var sMap = 0; private var sReg = 0; private var sHave = 0
    private var sOcc = 0; private var sTime = 0; private var sRes = 0

    /** A GL texture and what part of the plate it holds (plate uv). */
    private class Tex(val id: Int, val w: Int, val h: Int, val u0: Float = 0f, val v0: Float = 0f, val u1: Float = 1f, val v1: Float = 1f)

    private var prevCol: Tex? = null
    private var prevLit: Tex? = null
    private var fullCol: Tex? = null
    private var fullLit: Tex? = null
    private var fullDep: Tex? = null
    private var fullIds: Tex? = null
    /** The light the bulbs throw ([GlobeCatalog.GLOW]); null on a plate without drawn bulbs. */
    private var fullGlow: Tex? = null
    // The bulbs (string lights, the tree's): points with their own programs, and the small picture of their colour
    // and brightness round them (the tint) that the plate multiplies their glow by.
    private var bulbProg = 0
    private var bulbVao = 0
    private var bulbVbo = 0
    private var bulbN = 0
    private var tintTex = 0
    private var tintFbo = 0
    private var tintOk = false
    // The tint as the glow reads it: colour x brightness / [TINT_MAX], worked out once a texel here, not once a pixel
    // of the wall from the half floats (the glow was 8.5 of 30 ms at 1920x1080 on a Mali-G31).
    private var tintResTex = 0
    private var tintResFbo = 0
    private var tintResProg = 0
    private var bMap = 0; private var bProg = 0; private var bTime = 0; private var bView = 0; private var bShow = 0; private var bPass = 0
    private var uGlowOn = 0
    // The plate, kept: its shader reads five big pictures a pixel, and almost nothing of it changes from frame to
    // frame (a slow twinkle), so it is drawn into a picture of its own, a band of it a frame (all of it while it
    // changes fast: appearing, the lighting ceremony), and that picture goes onto the wall every frame.
    // Three of them: a band of the plate a frame would show as a seam where the newest band meets the oldest (the
    // lights' slow twinkle: 12 of 255 apart on a lit wall, measured 2026-12-08), so the wall shows a cross-fade
    // from one complete picture (kA) to the next (kB) while the one after is drawn (kC), each drawn with the lights
    // as they will be when the wall reaches it.
    private val keepTexs = IntArray(3)
    private val keepFbos = IntArray(3)
    private var kA = 0; private var kB = 1; private var kC = 2
    private var keepAB = false
    private var keepDt = 1.0 / 30
    private var showA = 0; private var showB = 0; private var showF = 1f
    private var uBlitF = 0
    private var levelKeyTex = 0
    private var levelKeyFbo = 0
    private var keepW = 0; private var keepH = 0
    private var keepKey = ""
    private var keepBand = 0
    private var keepT = -1.0
    private var blitProg = 0
    private var glowProg = 0
    private var kMap = 0; private var kReg = 0; private var kKf = 0
    // The snow's glints: points on the lying snow.
    // The pond's ice: a slow sheen moving over its reflections (the plate's ice mask, the ids' blue).
    private var iceProg = 0
    private var iMap = 0; private var iReg = 0; private var iKf = 0
    // Fire: a flame's patch of the plate drawn again, licking upwards; its light round it flickering.
    private var flameProg = 0
    private var fBox = 0; private var fKf = 0; private var fRect = 0
    private var starProg = 0
    private var starVao = 0
    private var stC = 0; private var stT = 0; private var stA = 0; private var stB = 0; private var stMode = 0
    private var glintProg = 0
    private var glintVao = 0
    private var glintVbo = 0
    private var glintN = 0
    private var gMap = 0; private var gKf = 0
    /** When a full plate that has bulbs last came up without them and was asked for again (System.nanoTime). */
    private var bulbRetryNs = 0L
    private var bulbRetries = 0
    private var bulbRetryKey = ""
    private var table = 0
    private var featherProg = 0
    private var uFeather = 0
    // The lights' levels as a small soft picture (LV_W x LV_H): a light going on or off fades into its neighbours
    // instead of switching its whole patch of the painting with a hard edge.
    private var levelProg = 0
    private var levelTex = 0
    private var levelFbo = 0
    private var lMap = 0; private var lReg = 0; private var lPx = 0
    private var uLevel = 0; private var uAdvent = 0
    private var uSil = 0; private var uSilP = 0; private var uTvBox = 0; private var uTv = 0
    private val tableBuf: ByteBuffer = ByteBuffer.allocateDirect(256 * 4).order(ByteOrder.nativeOrder())

    /** Which plate the textures are for ("<plate id>|<catalog id>"), and for the full one also the region. */
    private var prevKey = ""
    private var fullKey = ""
    @Volatile private var decoding = false
    /**
     * A finished decode: its pictures and, for a full plate, its bulbs and snow glints. They travel together (they were
     * kept in maps of their own until 2026-12-19: a clear between the decode and its upload brought a plate back
     * without its bulbs, and it never loaded again; the tree stayed dark after the room's layout changed).
     */
    private class Decoded(val bmps: Map<String, Bitmap>, val bulbs: FloatArray? = null, val glints: FloatArray? = null)
    private val done = ConcurrentLinkedQueue<Pair<String, Decoded>>()

    /** The reveal: when this wall first showed its preview, when the full plate took over (scene time, s). */
    private var prevAt = -1.0
    private var fullAt = -1.0
    private var lastT0 = Long.MIN_VALUE
    private var revealKey = ""
    private var maxId = 1

    override var wantFps: Int = 30
        private set

    // Sparks (fireworks, shooting stars): points the CPU places every frame, drawn additively behind the plate.
    private var sparkProg = 0
    private var sparkVao = 0
    private var sparkVbo = 0
    private val sparkBuf: java.nio.FloatBuffer = ByteBuffer.allocateDirect(MAX_SPARKS * 7 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var sparkN = 0

    // Sprite sheets (Santa's sleigh...): decoded once each, kept while the scene runs.
    private var spriteProg = 0
    private var uSpRect = 0; private var uSpFrame = 0; private var uSpFlip = 0; private var uSpAlpha = 0; private var uSpTint = 0
    private var uSpMode = 0; private var uSpMap = 0; private var uSpReg = 0; private var uSpFeet = 0; private var uSpDepOn = 0
    private var uSpTurn = 0
    private class Sheet(val tex: Int, val def: GlobeCatalog.SpriteSheet, val key: String)
    private val sheets = HashMap<String, Sheet>()
    private val sheetJobs = ConcurrentLinkedQueue<Triple<GlobeCatalog.SpriteSheet, String, Bitmap>>()
    @Volatile private var sheetDecoding = false

    override fun created() {
        vao = Gfx.vao()
        overhead.created(vao)
        stars.created()
        moonBody.created()
        plateProg = Gl.program(VS_FULL, FS_PLATE)
        for ((name, set) in listOf<Pair<String, (Int) -> Unit>>(
            "u_map" to { uMap = it }, "u_reg" to { uReg = it }, "u_full" to { uFull = it }, "u_swap" to { uSwap = it },
            "u_fade" to { uFade = it }, "u_glob" to { uGlob = it }, "u_time" to { uTime = it }, "u_haveIds" to { uHaveIds = it },
            "u_prevSharp" to { uPrevSharp = it }, "u_prevOn" to { uPrevOn = it },
        )) set(glGetUniformLocation(plateProg, name))
        glUseProgram(plateProg)
        listOf("u_prev", "u_prevLit", "u_col", "u_lit", "u_ids", "u_tab", "u_level").forEachIndexed { i, n -> glUniform1i(glGetUniformLocation(plateProg, n), i) }
        uLevel = glGetUniformLocation(plateProg, "u_levelOn"); uAdvent = glGetUniformLocation(plateProg, "u_advent")
        blitProg = Gl.program(VS_FULL, FS_BLIT)
        glUseProgram(blitProg); glUniform1i(glGetUniformLocation(blitProg, "u_cache"), 0); glUniform1i(glGetUniformLocation(blitProg, "u_next"), 1)
        uBlitF = glGetUniformLocation(blitProg, "u_f")
        glowProg = Gl.program(VS_FULL, FS_GLOW)
        uGlowOn = glGetUniformLocation(glowProg, "u_glowOn"); kMap = glGetUniformLocation(glowProg, "u_map"); kReg = glGetUniformLocation(glowProg, "u_reg")
        kKf = glGetUniformLocation(glowProg, "u_kf")
        glUseProgram(glowProg)
        glUniform1i(glGetUniformLocation(glowProg, "u_glow"), 0); glUniform1i(glGetUniformLocation(glowProg, "u_tint"), 1)
        iceProg = Gl.program(VS_FULL, FS_ICE)
        iMap = glGetUniformLocation(iceProg, "u_map"); iReg = glGetUniformLocation(iceProg, "u_reg"); iKf = glGetUniformLocation(iceProg, "u_kf")
        glUseProgram(iceProg); glUniform1i(glGetUniformLocation(iceProg, "u_cache"), 0); glUniform1i(glGetUniformLocation(iceProg, "u_ids"), 1)
        flameProg = Gl.program(VS_FULL, FS_FLAME)
        fBox = glGetUniformLocation(flameProg, "u_box"); fKf = glGetUniformLocation(flameProg, "u_kf"); fRect = glGetUniformLocation(flameProg, "u_rect")
        glUseProgram(flameProg); glUniform1i(glGetUniformLocation(flameProg, "u_cache"), 0)
        starProg = Gl.program(VS_STAR, FS_STAR)
        stC = glGetUniformLocation(starProg, "u_c"); stT = glGetUniformLocation(starProg, "u_t")
        stA = glGetUniformLocation(starProg, "u_a"); stB = glGetUniformLocation(starProg, "u_b"); stMode = glGetUniformLocation(starProg, "u_mode")
        glintProg = Gl.program(VS_GLINT, FS_GLINT)
        gMap = glGetUniformLocation(glintProg, "u_map"); gKf = glGetUniformLocation(glintProg, "u_kf")
        glUseProgram(glintProg); glUniform1i(glGetUniformLocation(glintProg, "u_cache"), 0)
        java.util.Arrays.fill(keepTexs, 0); java.util.Arrays.fill(keepFbos, 0); keepW = 0; keepH = 0; keepKey = ""
        bulbProg = Gl.program(VS_BULB, FS_BULB)
        bMap = glGetUniformLocation(bulbProg, "u_map"); bProg = glGetUniformLocation(bulbProg, "u_prog"); bTime = glGetUniformLocation(bulbProg, "u_btime")
        bView = glGetUniformLocation(bulbProg, "u_view"); bShow = glGetUniformLocation(bulbProg, "u_show"); bPass = glGetUniformLocation(bulbProg, "u_pass")
        glUseProgram(bulbProg); glUniform1i(glGetUniformLocation(bulbProg, "u_level"), 0)
        tintResProg = Gl.program(VS_FULL, FS_TINT_RES)
        glUseProgram(tintResProg); glUniform1i(glGetUniformLocation(tintResProg, "u_tint"), 0)
        uSil = glGetUniformLocation(plateProg, "u_sil"); uSilP = glGetUniformLocation(plateProg, "u_silp")
        uTvBox = glGetUniformLocation(plateProg, "u_tvBox"); uTv = glGetUniformLocation(plateProg, "u_tv")
        featherProg = Gl.program(VS_FULL, FS_FEATHER)
        uFeather = glGetUniformLocation(featherProg, "u_band")
        levelProg = Gl.program(VS_FULL, FS_LEVEL)
        lMap = glGetUniformLocation(levelProg, "u_map"); lReg = glGetUniformLocation(levelProg, "u_reg"); lPx = glGetUniformLocation(levelProg, "u_px")
        glUseProgram(levelProg)
        glUniform1i(glGetUniformLocation(levelProg, "u_ids"), 0); glUniform1i(glGetUniformLocation(levelProg, "u_tab"), 1)
        buffers()
        snowProg = Gl.program(VS_SNOW, FS_SNOW)
        for ((name, set) in listOf<Pair<String, (Int) -> Unit>>(
            "u_pic" to { sPic = it }, "u_lay" to { sLay = it }, "u_mov" to { sMov = it }, "u_off" to { sOff = it },
            "u_seed" to { sSeed = it }, "u_flur" to { sFlur = it }, "u_shake" to { sShake = it }, "u_streak" to { sStreak = it }, "u_dir" to { sDir = it }, "u_frac" to { sFrac = it }, "u_map" to { sMap = it },
            "u_reg" to { sReg = it }, "u_have" to { sHave = it }, "u_occ" to { sOcc = it }, "u_time" to { sTime = it },
            "u_res" to { sRes = it },
        )) set(glGetUniformLocation(snowProg, name))
        glUseProgram(snowProg)
        listOf("u_lit", "u_col", "u_dep").forEachIndexed { i, n -> glUniform1i(glGetUniformLocation(snowProg, n), i) }
        spriteProg = Gl.program(VS_SPRITE, FS_SPRITE)
        uSpRect = glGetUniformLocation(spriteProg, "u_rect"); uSpFrame = glGetUniformLocation(spriteProg, "u_frame")
        uSpFlip = glGetUniformLocation(spriteProg, "u_flip"); uSpAlpha = glGetUniformLocation(spriteProg, "u_alpha")
        uSpTint = glGetUniformLocation(spriteProg, "u_tint")
        uSpMode = glGetUniformLocation(spriteProg, "u_mode"); uSpMap = glGetUniformLocation(spriteProg, "u_map")
        uSpReg = glGetUniformLocation(spriteProg, "u_reg"); uSpFeet = glGetUniformLocation(spriteProg, "u_feet")
        uSpDepOn = glGetUniformLocation(spriteProg, "u_depOn"); uSpTurn = glGetUniformLocation(spriteProg, "u_turn")
        glUseProgram(spriteProg); glUniform1i(glGetUniformLocation(spriteProg, "u_tex"), 0)
        glUniform1i(glGetUniformLocation(spriteProg, "u_dep"), 1)
        glUniform1i(glGetUniformLocation(spriteProg, "u_amb"), 2)
        sheets.clear()
        sparkProg = Gl.program(VS_SPARK, FS_SPARK)
        IntArray(1).also { glGenVertexArrays(1, it, 0); sparkVao = it[0] }
        IntArray(1).also { glGenBuffers(1, it, 0); sparkVbo = it[0] }
        glBindVertexArray(sparkVao)
        glBindBuffer(GL_ARRAY_BUFFER, sparkVbo)
        glBufferData(GL_ARRAY_BUFFER, MAX_SPARKS * 7 * 4, null, GL_DYNAMIC_DRAW)
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 3, GL_FLOAT, false, 28, 0)
        glEnableVertexAttribArray(1); glVertexAttribPointer(1, 4, GL_FLOAT, false, 28, 12)
        glBindVertexArray(0)
        table = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, table)
        tableBuf.position(0)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, 256, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, tableBuf)
        nearest()
        // A new context: every texture name is gone.
        prevCol = null; prevLit = null; fullCol = null; fullLit = null; fullDep = null; fullIds = null; fullGlow = null
        prevKey = ""; fullKey = ""
    }

    /**
     * What [stopped] gives back: the bulbs', glints' and shells' buffers, the tint and the level pictures. Made with the
     * context, and again when the scene comes back in the same one: [created] runs once a context, [stopped] at every
     * switch of scene, so from its second start on the globe had no bulbs (owner 2026-12-23: the tree black, and some
     * strings of lights; every retry loaded them for a buffer that was not there).
     */
    private fun buffers() {
        IntArray(1).also { glGenVertexArrays(1, it, 0); starVao = it[0] }
        IntArray(1).also { glGenVertexArrays(1, it, 0); glintVao = it[0] }
        IntArray(1).also { glGenBuffers(1, it, 0); glintVbo = it[0] }
        glBindVertexArray(glintVao)
        glBindBuffer(GL_ARRAY_BUFFER, glintVbo)
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 3, GL_FLOAT, false, 12, 0)
        glBindVertexArray(0)
        glintN = 0
        IntArray(1).also { glGenVertexArrays(1, it, 0); bulbVao = it[0] }
        IntArray(1).also { glGenBuffers(1, it, 0); bulbVbo = it[0] }
        glBindVertexArray(bulbVao)
        glBindBuffer(GL_ARRAY_BUFFER, bulbVbo)
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 4, GL_FLOAT, false, 48, 0)
        glEnableVertexAttribArray(1); glVertexAttribPointer(1, 4, GL_FLOAT, false, 48, 16)
        glEnableVertexAttribArray(2); glVertexAttribPointer(2, 4, GL_FLOAT, false, 48, 32)
        glBindVertexArray(0)
        bulbN = 0
        // The tint: sums of colour x weight and of weight, so half floats (a tree's bulbs overlap by the hundred).
        tintTex = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, tintTex)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA16F, TINT_W, TINT_H, 0, GL_RGBA, GL_HALF_FLOAT, null)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        tintFbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
        glBindFramebuffer(GL_FRAMEBUFFER, tintFbo)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tintTex, 0)
        tintOk = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE
        if (!tintOk) SceneStats.err("snowglobe: no half-float target here, the bulbs' glow keeps its painted colour")
        tintResTex = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, tintResTex)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGB10_A2, TINT_W, TINT_H, 0, GL_RGBA, GL_UNSIGNED_INT_2_10_10_10_REV, null)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        tintResFbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
        glBindFramebuffer(GL_FRAMEBUFFER, tintResFbo)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tintResTex, 0)
        tintOk = tintOk && glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE
        levelTex = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, levelTex)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, LV_W, LV_H, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        levelFbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
        glBindFramebuffer(GL_FRAMEBUFFER, levelFbo)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, levelTex, 0)
        // The same for the kept plate's next picture (the lights as they will be).
        levelKeyTex = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, levelKeyTex)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, LV_W, LV_H, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        levelKeyFbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
        glBindFramebuffer(GL_FRAMEBUFFER, levelKeyFbo)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, levelKeyTex, 0)
        Gl.bindTarget()
    }

    override fun stopped() {
        moonBody.release()
        overhead.stopped()
        if (keepFbos[0] != 0) { glDeleteFramebuffers(3, keepFbos, 0); java.util.Arrays.fill(keepFbos, 0) }
        if (keepTexs[0] != 0) { glDeleteTextures(3, keepTexs, 0); java.util.Arrays.fill(keepTexs, 0) }
        keepW = 0; keepH = 0; keepKey = ""
        if (levelKeyFbo != 0) { glDeleteFramebuffers(1, intArrayOf(levelKeyFbo), 0); levelKeyFbo = 0 }
        if (levelKeyTex != 0) { glDeleteTextures(1, intArrayOf(levelKeyTex), 0); levelKeyTex = 0 }
        if (tintFbo != 0) { glDeleteFramebuffers(1, intArrayOf(tintFbo), 0); tintFbo = 0 }
        if (tintTex != 0) { glDeleteTextures(1, intArrayOf(tintTex), 0); tintTex = 0 }
        if (tintResFbo != 0) { glDeleteFramebuffers(1, intArrayOf(tintResFbo), 0); tintResFbo = 0 }
        if (tintResTex != 0) { glDeleteTextures(1, intArrayOf(tintResTex), 0); tintResTex = 0 }
        if (bulbVbo != 0) { glDeleteBuffers(1, intArrayOf(bulbVbo), 0); bulbVbo = 0 }
        if (glintVbo != 0) { glDeleteBuffers(1, intArrayOf(glintVbo), 0); glintVbo = 0 }
        if (glintVao != 0) { glDeleteVertexArrays(1, intArrayOf(glintVao), 0); glintVao = 0 }
        if (starVao != 0) { glDeleteVertexArrays(1, intArrayOf(starVao), 0); starVao = 0 }
        if (bulbVao != 0) { glDeleteVertexArrays(1, intArrayOf(bulbVao), 0); bulbVao = 0 }
        if (levelFbo != 0) { glDeleteFramebuffers(1, intArrayOf(levelFbo), 0); levelFbo = 0 }
        if (levelTex != 0) { glDeleteTextures(1, intArrayOf(levelTex), 0); levelTex = 0 }
        free()
    }

    private fun free() {
        for (sh in sheets.values) glDeleteTextures(1, intArrayOf(sh.tex), 0)
        sheets.clear(); sheetJobs.clear()
        for (t in listOf(prevCol, prevLit, fullCol, fullLit, fullDep, fullIds, fullGlow)) if (t != null && t.id != 0) glDeleteTextures(1, intArrayOf(t.id), 0)
        prevCol = null; prevLit = null; fullCol = null; fullLit = null; fullDep = null; fullIds = null; fullGlow = null
        bulbN = 0; glintN = 0
        prevKey = ""; fullKey = ""; prevAt = -1.0; fullAt = -1.0
        done.clear()
    }

    // --- Where this picture is --------------------------------------------------------------------

    private class Where(val side: SnowGlobe.Side, val wallW: Double, val wallH: Double, val across: Double, val rise: Double)

    private fun where(s: SceneSnap, w: Int, h: Int): Where {
        val c = s.cabin
        val asp = h.toDouble() / w
        // The wall as the pictures that are on make it: a projector off, the painting spreads over the others (its middle,
        // the tree and the tower on the front wall, stays in view).
        return if (c != null && c.pitch == 0) Where(SnowGlobe.side(c.yaw), c.onW, max(c.onH, asp), c.onAcross, c.onRise)
        else Where(GlobeLayout.ringSide(s.strip), 1.0, asp, 0.0, 0.0)
    }

    // --- Loading ------------------------------------------------------------------------------------

    private fun upload(b: Bitmap, linear: Boolean = true, mip: Boolean = true, trilinear: Boolean = true): Int {
        val id = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, id)
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, b, 0)
        if (linear) {
            if (mip) glGenerateMipmap(GL_TEXTURE_2D)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, if (!mip) GL_LINEAR else if (trilinear) GL_LINEAR_MIPMAP_LINEAR else GL_LINEAR_MIPMAP_NEAREST)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        } else nearest()
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        return id
    }

    private fun nearest() {
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
    }

    /** One decode job at a time, off the GL thread; the GL thread uploads what is [done]. */
    private fun decode(key: String, job: () -> Decoded) {
        decoding = true
        Thread({
            try { done.add(key to job()) } catch (e: Throwable) { SceneStats.err("snowglobe: decode $key: ${e.message}") } finally { decoding = false }
        }, "snowglobe-load").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }.start()
    }

    /** The plate region (plate uv) this picture needs, a little wider for parallax and the swap. */
    private fun region(m: GlobeLayout.Map): FloatArray {
        val mu = 0.02 * m.du; val mv = 0.02 * m.dv
        val u0 = (m.u0 - mu).coerceIn(0.0, 1.0); val u1 = (m.u0 + m.du + mu).coerceIn(0.0, 1.0)
        val v0 = (m.v0 - mv).coerceIn(0.0, 1.0); val v1 = (m.v0 + m.dv + mv).coerceIn(0.0, 1.0)
        return floatArrayOf(u0.toFloat(), v0.toFloat(), max(u1, u0 + 0.001).toFloat(), max(v1, v0 + 0.001).toFloat())
    }

    private fun load(store: SnowGlobeStore, plate: GlobeCatalog.Plate, m: GlobeLayout.Map, w: Int, catId: String) {
        // Uploads first: one finished job a frame.
        done.poll()?.let { (key, dec) ->
            val bmps = dec.bmps
            when {
                key.startsWith("p|") && key.removePrefix("p|") == "${plate.id}|$catId" -> {
                    prevCol?.let { glDeleteTextures(1, intArrayOf(it.id), 0) }; prevLit?.let { glDeleteTextures(1, intArrayOf(it.id), 0) }
                    prevCol = bmps["c"]?.let { Tex(upload(it), it.width, it.height) }
                    prevLit = bmps["l"]?.let { Tex(upload(it), it.width, it.height) }
                    prevKey = key.removePrefix("p|")
                }
                key.startsWith("f|") && key.removePrefix("f|").substringBeforeLast('|') == "${plate.id}|$catId" -> {
                    for (t in listOf(fullCol, fullLit, fullDep, fullIds, fullGlow)) t?.let { glDeleteTextures(1, intArrayOf(it.id), 0) }
                    val r = key.substringAfterLast('|').split(',').map { it.toFloat() }
                    // Decoded at about the wall's size: bilinear from the nearest mip is enough (half the reads of trilinear).
                    fun tex(b: Bitmap?, lin: Boolean) = b?.let { Tex(upload(it, lin, lin, trilinear = false), it.width, it.height, r[0], r[1], r[2], r[3]) }
                    fullCol = tex(bmps["c"], true); fullLit = tex(bmps["l"], true); fullDep = tex(bmps["d"], true); fullIds = tex(bmps["i"], false)
                    fullGlow = tex(bmps["g"], true)
                    // The plate's bulbs (all of them: a few thousand points), read with its pictures.
                    val bd = dec.bulbs
                    bulbN = 0
                    if (bd != null && fullGlow != null && bulbVbo != 0) {
                        val fb = ByteBuffer.allocateDirect(bd.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(bd)
                        fb.position(0)
                        glBindBuffer(GL_ARRAY_BUFFER, bulbVbo)
                        glBufferData(GL_ARRAY_BUFFER, bd.size * 4, fb, GL_STATIC_DRAW)
                        bulbN = bd.size / GlobeCatalog.BULB_FLOATS
                    }
                    val gd = dec.glints
                    glintN = 0
                    if (gd != null && glintVbo != 0) {
                        val fb = ByteBuffer.allocateDirect(gd.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(gd)
                        fb.position(0)
                        glBindBuffer(GL_ARRAY_BUFFER, glintVbo)
                        glBufferData(GL_ARRAY_BUFFER, gd.size * 4, fb, GL_STATIC_DRAW)
                        glintN = gd.size / 3
                    }
                    fullKey = key.removePrefix("f|")
                }
            }
            bmps.values.forEach { it.recycle() }
        }
        if (decoding) return
        val pk = "${plate.id}|$catId"
        if (prevKey != pk && store.has(plate.preview)) {
            decode("p|$pk") {
                val o = BitmapFactory.Options().apply { inScaled = false; inPreferredConfig = Bitmap.Config.ARGB_8888 }
                val out = HashMap<String, Bitmap>()
                BitmapFactory.decodeFile(store.file(plate.preview, GlobeCatalog.PREVIEW).path, o)?.let { out["c"] = it }
                BitmapFactory.decodeFile(store.file(plate.preview, GlobeCatalog.PREVIEW_LIGHTS).path, o)?.let { out["l"] = it }
                Decoded(out)
            }
            return
        }
        val reg = region(m)
        val rk = reg.joinToString(",") { "%.4f".format(java.util.Locale.ROOT, it) }
        val fk = "$pk|$rk"
        // A full plate up without the bulbs it has (whatever the cause): asked for again, at most every BULB_RETRY_S.
        val now = System.nanoTime()
        if (bulbN > 0 || bulbRetryKey != pk) { bulbRetries = 0; bulbRetryKey = pk }
        val bulbsLost = fullKey.substringBeforeLast('|') == pk && plate.bulbs > 0 && (bulbN <= 0 || fullGlow == null) &&
            bulbRetries < BULB_RETRIES && (bulbRetryNs == 0L || now - bulbRetryNs > BULB_RETRY_S * 1_000_000_000L)
        if (bulbsLost) bulbRetries++
        if (fullKey.substringBeforeLast('|') != pk || (fullKey != fk && regionMoved(fullKey, reg)) || bulbsLost) {
            if (!store.has(plate.full)) return
            if (bulbsLost) { bulbRetryNs = now; SceneHost.current.log("snowglobe: ${plate.id} up without its bulbs, loading it again") }
            decode("f|$fk") {
                val out = HashMap<String, Bitmap>()
                var glints: FloatArray? = null
                var bulbsRead: FloatArray? = null
                // Decoded at the size the wall needs: a power-of-two subsample never below the picture's width.
                val rw = (reg[2] - reg[0]) * plate.w
                var sample = 1
                while (rw / (sample * 2) >= w * 1.05) sample *= 2
                fun cut(name: String, sub: Int, cfg: Bitmap.Config): Bitmap? {
                    val f = store.file(plate.full, name)
                    if (!f.isFile) return null
                    val d = BitmapRegionDecoder.newInstance(f.path, false) ?: return null
                    try {
                        val pw = d.width; val ph = d.height
                        val rect = Rect((reg[0] * pw).toInt(), (reg[1] * ph).toInt(), (reg[2] * pw).toInt().coerceAtMost(pw), (reg[3] * ph).toInt().coerceAtMost(ph))
                        return d.decodeRegion(rect, BitmapFactory.Options().apply { inSampleSize = sub; inPreferredConfig = cfg })
                    } finally { d.recycle() }
                }
                cut(GlobeCatalog.COLOR, sample, Bitmap.Config.ARGB_8888)?.let { out["c"] = it }
                cut(GlobeCatalog.LIGHTS, sample, Bitmap.Config.ARGB_8888)?.let { out["l"] = it }
                // Depth and the light groups are published at half size already.
                cut(GlobeCatalog.DEPTH, sample, Bitmap.Config.ARGB_8888)?.let { out["d"] = it }
                cut(GlobeCatalog.IDS, sample, Bitmap.Config.ARGB_8888)?.let { out["i"] = it }
                // Where the snow's glints are: points picked on the lying snow (the ids' green), the same ones every time.
                out["i"]?.let { ib ->
                    val rnd = java.util.Random(plate.id.hashCode().toLong() * 31 + fk.hashCode())
                    val g = FloatArray(GLINTS * 3)
                    var n = 0; var tries = 0
                    while (n < GLINTS && tries < GLINTS * 12) {
                        tries++
                        val fx = rnd.nextFloat(); val fy = rnd.nextFloat()
                        val px = ib.getPixel((fx * (ib.width - 1)).toInt(), (fy * (ib.height - 1)).toInt())
                        if ((px shr 8) and 0xff < 128) continue
                        g[n * 3] = reg[0] + fx * (reg[2] - reg[0]); g[n * 3 + 1] = reg[1] + fy * (reg[3] - reg[1]); g[n * 3 + 2] = rnd.nextFloat()
                        n++
                    }
                    if (n > 0) glints = g.copyOf(n * 3)
                }
                if (plate.bulbs > 0) {
                    val bf = store.file(plate.full, GlobeCatalog.BULBS)
                    val bulbs = if (bf.isFile) readBulbs(bf.readBytes()) else null
                    if (bulbs != null) {
                        cut(GlobeCatalog.GLOW, sample, Bitmap.Config.ARGB_8888)?.let { out["g"] = it }
                        bulbsRead = bulbs
                    }
                }
                Decoded(out, bulbsRead, glints)
            }
        }
    }

    /** The kept plate's picture, the target's size. */
    private fun plateKept(w: Int, h: Int) {
        if (keepFbos[0] != 0) glDeleteFramebuffers(3, keepFbos, 0)
        if (keepTexs[0] != 0) glDeleteTextures(3, keepTexs, 0)
        glGenTextures(3, keepTexs, 0)
        glGenFramebuffers(3, keepFbos, 0)
        // Allocated from zeros and cleared: a new texture holds whatever the memory held (the pictures of the size
        // before), and a Mali does not write a tile it believes unchanged, so the sky's tiles (all transparent black)
        // kept blocks of old picture after the surface changed size (owner 2026-12-08: "blocky textures that look
        // broken in the sky", on p3).
        val zeros = ByteBuffer.allocateDirect(w * h * 4)
        for (i in 0 until 3) {
            glBindTexture(GL_TEXTURE_2D, keepTexs[i])
            zeros.position(0)
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, zeros)
            nearest()
            glBindFramebuffer(GL_FRAMEBUFFER, keepFbos[i])
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, keepTexs[i], 0)
            glViewport(0, 0, w, h)
            glDisable(GL_SCISSOR_TEST)
            glClearColor(0f, 0f, 0f, 0f)
            glClear(GL_COLOR_BUFFER_BIT)
        }
        keepW = w; keepH = h; keepKey = ""; keepAB = false
    }

    /** The lights' levels now in [table], as the soft level picture of [fbo]. */
    private fun levelPass(map: GlobeLayout.Map, fbo: Int) {
        val fi = fullIds ?: return
        glBindFramebuffer(GL_FRAMEBUFFER, fbo)
        glViewport(0, 0, LV_W, LV_H)
        glDisable(GL_BLEND)
        glUseProgram(levelProg)
        glUniform4f(lMap, map.u0.toFloat(), map.du.toFloat(), map.v0.toFloat(), map.dv.toFloat())
        glUniform4f(lReg, fi.u0, fi.v0, fi.u1 - fi.u0, fi.v1 - fi.v0)
        glUniform2f(lPx, 1f / LV_W, 1f / LV_H)
        glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, fi.id)
        glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D, table)
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    }

    /** [GlobeCatalog.BULBS] as its floats ([GlobeCatalog.BULB_FLOATS] a bulb), or null if it is not one. */
    private fun readBulbs(b: ByteArray): FloatArray? {
        if (b.size < 8 || String(b, 0, 4, Charsets.US_ASCII) != GlobeCatalog.BULB_MAGIC) return null
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        val n = bb.getInt(4)
        if (n !in 1..GlobeCatalog.MAX_BULBS || b.size < 8 + n * GlobeCatalog.BULB_FLOATS * 4) return null
        val out = FloatArray(n * GlobeCatalog.BULB_FLOATS)
        bb.position(8)
        bb.asFloatBuffer().get(out)
        return out
    }

    /** A new region is decoded only when the picture moved past the margin of the one we have. */
    private fun regionMoved(key: String, want: FloatArray): Boolean {
        val have = key.substringAfterLast('|').split(',').mapNotNull { it.toFloatOrNull() }
        if (have.size != 4) return true
        return want[0] < have[0] - 1e-3f || want[1] < have[1] - 1e-3f || want[2] > have[2] + 1e-3f || want[3] > have[3] + 1e-3f
    }

    // --- Lights -------------------------------------------------------------------------------------

    /**
     * Each light group's level for this frame into [table]: the wake-up sweep after the plate appears, the
     * lighting ceremony, and a gentle twinkle. Groups are numbered left to right, so a sweep runs along the wall.
     */
    private fun lights(seed: Long, tS: Double, wake: Double, moment: SnowGlobe.Running?, sideIdx: Int, closed: Set<Int>,
                       cued: SnowGlobe.Cued? = null, dim: Map<Int, Double> = emptyMap()): Float {
        tableBuf.position(0)
        val n = maxId.coerceAtLeast(1)
        // The ceremony: every wall goes dark in turn (left, back, right, front), then lights again house by
        // house, the front wall (the tree) last.
        // off: how far the lights of the whole room have gone out; sweep: this wall's lights coming back.
        var off = 0.0
        var sweep = 2.0
        if (moment?.moment == SnowGlobe.Moment.LIGHTING) {
            val order = intArrayOf(3, 1, 0, 2)[sideIdx] // left, back, right, then the front (the tree) last
            off = smooth((moment.p - 0.02) / 0.12)
            sweep = (moment.p - (0.22 + order * 0.16)) / 0.16
        }
        for (i in 0 until 256) {
            val x = (i - 1).toDouble() / n
            val wakeOn = smooth((wake * 1.25 - x) / 0.08)
            val cerOn = max(1.0 - off, smooth((sweep * 1.25 - x) / 0.08))
            val h = Rnd.unit(seed, 5100, i.toLong())
            var tw = 0.92 + 0.08 * kotlin.math.sin(tS * (0.7 + 1.3 * h) * 2 * PI / 3.0 + h * 40.0)
            // Hands up: every light twinkles, a wave of it running across the wall.
            if (cued?.cue == SnowGlobe.Cue.SPARKLE) {
                val k = kotlin.math.sin(PI * cued.p)
                tw *= 1.0 - 0.30 * k * (0.5 + 0.5 * kotlin.math.sin(tS * (9.0 + 7.0 * h) + h * 60.0 - x * 8.0))
            }
            // An Advent window not yet opened stays dark (Dec 1: one open ... Dec 24: all).
            // An Advent window not yet opened: only its panes are dark (G); the light round it is the street's too.
            // A room's light gone out, a candle (WindowLife).
            val lv = if (i == 0) 0.0 else (wakeOn * cerOn * tw * (dim[i] ?: 1.0)).coerceIn(0.0, 1.0)
            val b = (lv * 255).toInt().toByte()
            tableBuf.put(b); tableBuf.put(if (i in closed) 255.toByte() else 0); tableBuf.put(b); tableBuf.put(255.toByte())
        }
        tableBuf.position(0)
        glActiveTexture(GL_TEXTURE5)
        glBindTexture(GL_TEXTURE_2D, table)
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 256, 1, GL_RGBA, GL_UNSIGNED_BYTE, tableBuf)
        // The preview has no groups: one level for all of it.
        val globWake = smooth(wake)
        return (globWake * max(1.0 - off, smooth(sweep))).toFloat()
    }

    private fun smooth(x: Double): Double { val c = x.coerceIn(0.0, 1.0); return c * c * (3 - 2 * c) }

    private val silBox = FloatArray(12)
    private val silPos = FloatArray(12)

    /** [FS_PLATE]'s window life: the passers' boxes and places, the TV's box and light. */
    private fun windowLife(life: io.github.bogdanr.polyorama.core.snowglobe.WindowLife.Now, plate: GlobeCatalog.Plate?) {
        java.util.Arrays.fill(silBox, 0f); java.util.Arrays.fill(silPos, 0f)
        val ws = plate?.windows.orEmpty()
        val pAr = if (plate != null) plate.w.toDouble() / plate.h else 2.0
        for ((k, ps) in life.passers.take(3).withIndex()) {
            val wdw = ws.getOrNull(ps.window) ?: continue
            silBox[k * 4] = wdw.u0.toFloat(); silBox[k * 4 + 1] = wdw.v0.toFloat(); silBox[k * 4 + 2] = wdw.u1.toFloat(); silBox[k * 4 + 3] = wdw.v1.toFloat()
            // The box's width in its heights (the plate is pAr times wider than tall).
            silPos[k * 4] = ps.x.toFloat(); silPos[k * 4 + 1] = ps.tall.toFloat(); silPos[k * 4 + 2] = ps.alpha.toFloat()
            silPos[k * 4 + 3] = ((wdw.u1 - wdw.u0) * pAr / (wdw.v1 - wdw.v0)).toFloat()
        }
        glUniform4fv(uSil, 3, silBox, 0)
        glUniform4fv(uSilP, 3, silPos, 0)
        val tv = life.tv
        val tw = tv?.let { ws.getOrNull(it.window) }
        if (tv != null && tw != null) {
            glUniform4f(uTvBox, tw.u0.toFloat(), tw.v0.toFloat(), tw.u1.toFloat(), tw.v1.toFloat())
            glUniform4f(uTv, tv.r.toFloat(), tv.g.toFloat(), tv.b.toFloat(), tv.amount.toFloat())
        } else glUniform4f(uTv, 0f, 0f, 0f, 0f)
    }

    /**
     * The light installation (owner 2026-12-08: "gentle but more interesting patterns, like a real light installation";
     * then "multicolor they look very bad, single color they don't animate at all, strange artefacts"): the bulbs
     * are lights the wall draws ([GlobeCatalog.BULBS]), each a white-hot core and a halo of its colour, and the glow
     * they throw on the needles and the walls takes their colour and brightness. They run one program after
     * another, every [BULB_PROGRAM_S], fading from one to the next; every wall the same program at the same moment
     * ([VS_BULB]'s pattern(): glow, a wave along the street and up the tree, a chase and the tree's spiral, twinkles,
     * filling up from one end, breathing, two halves taking turns). New Year: faster, in colours.
     *
     * Twice: first small into the tint picture (for the plate drawn next), then ([tint] false) as the bulbs
     * themselves over the plate.
     */
    private fun bulbs(seed: Long, tS: Double, occ: SnowGlobe.Occasion, map: GlobeLayout.Map, w: Int, h: Int, show: Float, swap: Float,
                      glob: Float, levels: Boolean, tint: Boolean) {
        if (bulbN <= 0 || SnowGlobeBench.off(if (tint) SnowGlobeBench.TINT else SnowGlobeBench.BULBS)) return
        val slot = floor(tS / BULB_PROGRAM_S).toLong()
        fun raw(k: Long) = (Rnd.unit(seed, 5300, k) * BULB_PROGRAMS).toInt().coerceIn(0, BULB_PROGRAMS - 1)
        fun prog(k: Long) = raw(k).let { if (it == raw(k - 1)) (it + 1) % BULB_PROGRAMS else it }
        val into = tS - slot * BULB_PROGRAM_S
        val ny = occ == SnowGlobe.Occasion.NEW_YEAR
        val speed = 1.0
        glUseProgram(bulbProg)
        glUniform4f(bProg, prog(slot).toFloat(), prog(slot - 1).toFloat(), smooth(into / 5.0).toFloat(), if (ny) 1f else 0f)
        glUniform2f(bTime, (into * speed).toFloat(), ((into + BULB_PROGRAM_S) * speed).toFloat())
        glUniform4f(bMap, map.u0.toFloat(), map.du.toFloat(), map.v0.toFloat(), map.dv.toFloat())
        glUniform4f(bShow, show, swap, glob, if (levels) 1f else 0f)
        glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, levelTex)
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE)
        if (tint) {
            glBindFramebuffer(GL_FRAMEBUFFER, tintFbo)
            glViewport(0, 0, TINT_W, TINT_H)
            glClearColor(0f, 0f, 0f, 0f)
            glClear(GL_COLOR_BUFFER_BIT)
            glUniform4f(bView, w.toFloat(), TINT_W.toFloat() / w, 0f, 0f)
            glUniform1f(bPass, 1f)
            glBindVertexArray(bulbVao)
            glDrawArrays(GL_POINTS, 0, bulbN)
            glUniform4f(bView, w.toFloat(), TINT_W.toFloat() / w, 1f, 0f)
        } else {
            glUniform4f(bView, w.toFloat(), 1f, 0f, 0f)
            glUniform1f(bPass, 0f)
        }
        glBindVertexArray(bulbVao)
        glDrawArrays(GL_POINTS, 0, bulbN)
        glBindVertexArray(0)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
    }

    // --- The sky: fireworks, shooting stars ------------------------------------------------------------

    /**
     * A point of the sky over the village on this picture: [az] (radians round the room, 0 = the front wall) picks
     * the side and how far across its plate; [e] how high above its skyline (0 = on it, 1 = the top of the plate).
     * Placed on the plate, not on the room, so a firework always bursts over the church and the sleigh always flies
     * above the roofs, whatever the walls' sizes. [out]: picture x, y (0..1, y down) and picture widths per plate width.
     */
    private fun skyAt(plate: GlobeCatalog.Plate, map: GlobeLayout.Map, side: SnowGlobe.Side, az: Double, e: Double, out: DoubleArray,
                      near: Boolean = false): Boolean {
        if (SnowGlobe.side(az) != side) return false
        var rel = (az - GlobeLayout.yaw(side)) % (2 * PI)
        if (rel > PI) rel -= 2 * PI
        if (rel < -PI) rel += 2 * PI
        val u = 0.5 + rel / (PI / 2)
        // The sky this room shows of the plate: from just under the wall's top down to the skyline (where most roofs
        // end), so a one-row wall still sees its fireworks and its sleigh.
        // Something near (the sleigh) may come down in front of the roofs; fireworks stay over them, far away.
        val top = map.wallTopV + 0.03
        val low = if (near) max(top + 0.14, plate.skyline * 0.95) else max(top + 0.06, plate.skyline * 0.95)
        val v = low - e * (low - top)
        out[0] = (u - map.u0) / map.du
        out[1] = (v - map.v0) / map.dv
        out[2] = 1.0 / map.du
        return out[0] > -0.5 && out[0] < 1.5 && out[1] > -0.5 && out[1] < 1.5
    }

    /**
     * Tonight's Moon in its real phase, high in the sky above the church and a little to its side: the light that falls
     * cold and blue on the snow of every plate. Added to the sky (the glow round it is the air in front of it).
     */
    private fun moon(plate: GlobeCatalog.Plate, map: GlobeLayout.Map, side: SnowGlobe.Side, epochMs: Long, w: Int, h: Int, a: Float) {
        if (!skyAt(plate, map, side, MOON_AZ, 0.80, tmp)) return
        val cx = tmp[0]; val cy = tmp[1]
        val r = (MOON_R * tmp[2] * w).toFloat()
        if (cx * w + r * 3 < 0 || cx * w - r * 3 > w || cy * h + r * 3 < 0 || cy * h - r * 3 > h) return
        val ph = io.github.bogdanr.polyorama.core.sky.Moon.phase(epochMs)
        if (ph.illuminated < 0.03) return // new moon: none tonight
        val lib = io.github.bogdanr.polyorama.core.sky.Moon.libration(epochMs)
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE)
        moonBody.drawCached((cx * w).toFloat(), ((1 - cy) * h).toFloat(), r, w.toFloat(), h.toFloat(), 1.03f, ph.angleDeg, ph.waxing,
            lib.lonDeg, lib.latDeg, 0.85f * a)
        // A faint halo of the cold air round it.
        sparkBuf.position(0); sparkN = 0
        spark(cx, cy, r * 7f, 0.55f, 0.65f, 0.85f, (0.10 * ph.illuminated).toFloat() * a)
        flushSparks()
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
    }

    private fun spark(x: Double, y: Double, size: Float, r: Float, g: Float, b: Float, a: Float) {
        if (sparkN >= MAX_SPARKS || a <= 0.003f) return
        sparkBuf.put(x.toFloat() * 2 - 1).put(1 - y.toFloat() * 2).put(size).put(r).put(g).put(b).put(a)
        sparkN++
    }

    private val tmp = DoubleArray(3)

    /** A shell that has burst: where on the picture, how big (picture widths), how long ago, its size on this wall. */
    private class Burst(val sh: io.github.bogdanr.polyorama.core.snowglobe.Fireworks.Shell, val x: Double, val y: Double, val r: Double, val tau: Double, val k: Double)
    private val bursts = ArrayList<Burst>()

    /** The bursts' stars ([VS_STAR]: every star and its tail worked out on the GPU from the shell's number and age). */
    private fun stars(asp: Double, w: Int, h: Int, px: Float) {
        if (bursts.isEmpty()) return
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE)
        glUseProgram(starProg)
        glBindVertexArray(starVao)
        for (b in bursts) {
            val sh = b.sh
            val c1 = io.github.bogdanr.polyorama.core.snowglobe.Fireworks.COLORS[sh.color]; val c2 = io.github.bogdanr.polyorama.core.snowglobe.Fireworks.COLORS[sh.color2]
            glUniform4f(stC, b.x.toFloat(), b.y.toFloat(), b.r.toFloat(), (w.toDouble() / h).toFloat())
            glUniform4f(stT, b.tau.toFloat(), sh.lifeS.toFloat(), (sh.id % 9973).toFloat(), sh.kind.ordinal.toFloat())
            glUniform4f(stA, c1[0], c1[1], c1[2], if (sh.crackle) 1f else 0f)
            glUniform4f(stB, c2[0], c2[1], c2[2], (px * b.k).toFloat())
            // Fewer stars for a far, small shell: it is a few pixels across.
            val n = if (sh.size < 0.7) STAR_N / 3 else STAR_N
            glUniform1f(stMode, 1f)
            glLineWidth(if (px > 1.2f) 2f else 1f)
            glDrawArrays(GL_LINES, 0, n * 2 * (STAR_TRAIL - 1))
            glUniform1f(stMode, 0f)
            glDrawArrays(GL_POINTS, 0, n)
        }
        glBindVertexArray(0)
    }

    private fun sky(s: SceneSnap, tS: Double, wh: Where, asp: Double, w: Int, h: Int, occ: SnowGlobe.Occasion,
                    moment: SnowGlobe.Running?, epochMs: Long, tz: TimeZone, plate: GlobeCatalog.Plate?, map: GlobeLayout.Map?,
                    cued: SnowGlobe.Cued?) {
        sparkBuf.position(0); sparkN = 0
        if (plate == null || map == null) return
        val pAr = plate.h.toDouble() / plate.w
        val px = h / 720f
        // Fireworks: a volley, or the New Year's finale (midnight in the room's time zone).
        val shells = ArrayList<io.github.bogdanr.polyorama.core.snowglobe.Fireworks.Shell>()
        if (moment?.moment == SnowGlobe.Moment.FIREWORKS) shells += io.github.bogdanr.polyorama.core.snowglobe.Fireworks.shells(s.seed, moment)
        // One someone launched: where the pad pointed (the throw went), else over the church.
        if (cued?.cue == SnowGlobe.Cue.FIREWORK)
            shells += io.github.bogdanr.polyorama.core.snowglobe.Fireworks.cued(s.seed, cued.startS, cued.az)
        if (occ == SnowGlobe.Occasion.NEW_YEAR) {
            val since = SnowGlobe.sinceNewYearS(epochMs, tz).let { if (it > 60 * 86400.0) -SnowGlobe.toNewYearS(epochMs, tz) else it }
            // Someone's fireworks far off all evening, low over the roofs (not over the finale's).
            if (since < -SnowGlobe.COUNTDOWN_S - 1 || since > SnowGlobe.FINALE_S + 5)
                shells += io.github.bogdanr.polyorama.core.snowglobe.Fireworks.distant(s.seed, tS)
            if (since > -5 && since < SnowGlobe.FINALE_S + 5) {
                val mid = tS - since
                for (sh in io.github.bogdanr.polyorama.core.snowglobe.Fireworks.finale(s.seed, since))
                    shells += io.github.bogdanr.polyorama.core.snowglobe.Fireworks.Shell(sh.id, sh.launchS + mid, sh.burstS + mid, sh.az, sh.el,
                        sh.color, sh.color2, sh.size, sh.kind, sh.crackle)
            }
        }
        bursts.clear()
        for (sh in shells) {
            if (tS < sh.launchS || tS > sh.burstS + sh.lifeS) continue
            if (!skyAt(plate, map, wh.side, sh.az, ((sh.el - 0.22) / 0.22).coerceIn(0.0, 1.0) * 0.8 + 0.15, tmp)) continue
            val bx = tmp[0]; val by = tmp[1]
            // Sizes in plate widths, turned into picture widths: the same firework is as big on every wall.
            val scale = tmp[2]
            if (tS < sh.burstS) {
                // The rising shell: a thin thread of gold sparks that slows as it climbs and goes out before the burst.
                val p = (tS - sh.launchS) / (sh.burstS - sh.launchS)
                val e = 1 - (1 - p) * (1 - p)
                val out = (1 - smooth((p - 0.8) / 0.2)).toFloat()
                for (k in 0 until 14) {
                    val q = (e - k * 0.011).coerceAtLeast(0.0)
                    val y = by + (1 - q) * (plate.skyline * 1.2) / map.dv
                    val wob = 0.0016 * kotlin.math.sin(q * 46.0 + sh.id % 7) + 0.0009 * k * (Rnd.unit(sh.id, 7, (tS * 30).toLong() + k) - 0.5)
                    spark(bx + wob, y, (3.4f - k * 0.17f) * px, 1f, 0.74f - k * 0.02f, 0.38f - k * 0.02f, 0.62f * (1 - k / 14f) * out)
                }
                continue
            }
            val tau = tS - sh.burstS
            val col = io.github.bogdanr.polyorama.core.snowglobe.Fireworks.COLORS[sh.color]
            val radius = 0.062 * sh.size * scale
            // A short local bloom at the burst (not a full-screen flash); the stars themselves are drawn after the sparks.
            if (tau < 0.25) spark(bx, by, (220f * (1 - tau.toFloat() / 0.25f) * (scale / 2.4).toFloat() * sh.size.toFloat()) * px, col[0], col[1], col[2], 0.22f * (1 - tau.toFloat() / 0.25f))
            bursts += Burst(sh, bx, by, radius, tau, (scale / 2.4).coerceIn(0.6, 1.6))
        }
        // A shooting star: one streak high across this wall (the moment picks the wall by its own numbers).
        if (moment?.moment == SnowGlobe.Moment.SHOOTING_STAR) {
            val sideOf = SnowGlobe.Side.values()[(moment.r1 * 4).toInt().coerceIn(0, 3)]
            if (sideOf == wh.side) {
                val p = moment.p
                val x0 = 0.1 + 0.5 * moment.r2; val y0 = 0.08 + 0.12 * moment.r1
                val dx = 0.45 * (if (moment.r2 < 0.5) 1 else -1); val dy = 0.18
                for (k in 0 until 24) {
                    val q = (p * 1.3 - k * 0.012)
                    if (q < 0 || q > 1) continue
                    val a = (kotlin.math.sin(PI * p) * (1 - k / 24.0)).toFloat()
                    spark(x0 + dx * q, y0 + dy * q, (3.0f - k * 0.08f) * px, 0.9f, 0.95f, 1f, a)
                }
            }
        }
        if (sparkN == 0) { stars(asp, w, h, px); return }
        sparkBuf.position(0)
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE)
        glUseProgram(sparkProg)
        glBindVertexArray(sparkVao)
        glBindBuffer(GL_ARRAY_BUFFER, sparkVbo)
        glBufferSubData(GL_ARRAY_BUFFER, 0, sparkN * 7 * 4, sparkBuf)
        glDrawArrays(GL_POINTS, 0, sparkN)
        stars(asp, w, h, px)
        glBindVertexArray(0)
    }

    // --- Figures: sprite sheets ------------------------------------------------------------------------

    /** The sheet [id] when it is here (uploaded), else null; asks for its decode once its pack is installed. */
    private fun sheet(store: SnowGlobeStore?, cat: GlobeCatalog, id: String): Sheet? {
        val def = cat.sprite(id) ?: return null
        val key = "${def.pack}|${store?.catalog?.pack(def.pack)?.version}"
        sheets[id]?.let { if (it.key == key) return it }
        sheetJobs.poll()?.let { (d, k, bmp) ->
            sheets.remove(d.id)?.let { glDeleteTextures(1, intArrayOf(it.tex), 0) }
            sheets[d.id] = Sheet(upload(bmp, true, true), d, k)
            bmp.recycle()
        }
        sheets[id]?.let { if (it.key == key) return it }
        if (store == null || !store.has(def.pack) || sheetDecoding) return null
        sheetDecoding = true
        Thread({
            try {
                BitmapFactory.decodeFile(store.file(def.pack, def.file).path, BitmapFactory.Options().apply { inScaled = false })
                    ?.let { sheetJobs.add(Triple(def, key, it)) }
            } catch (e: Throwable) { SceneStats.err("snowglobe: sheet $id: ${e.message}") } finally { sheetDecoding = false }
        }, "snowglobe-sheet").apply { isDaemon = true }.start()
        return null
    }

    /** One frame of [sh] in the picture rectangle (x0, y0, x1, y1 in 0..1, y down), mirrored when [flip]. */
    private fun drawSprite(sh: Sheet, frame: Int, x0: Double, y0: Double, x1: Double, y1: Double, flip: Boolean, alpha: Float, tint: Float,
                           mode: Int = 0, ground: Ground? = null, turn: FloatArray? = null) {
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        glUseProgram(spriteProg)
        // Turned about a pivot (x, y in the picture), by an angle (radians), for a picture h / w.
        if (turn != null) glUniform4f(uSpTurn, turn[0], turn[1], turn[2], turn[3]) else glUniform4f(uSpTurn, 0f, 0f, 0f, 1f)
        glUniform1f(uSpMode, mode.toFloat())
        val dep = fullDep
        if (ground != null && dep != null) {
            // Hidden behind what the painting has nearer than its feet (a snowbank, a post): the plate's depth.
            glUniform1f(uSpDepOn, 1f)
            glUniform4f(uSpMap, ground.map.u0.toFloat(), ground.map.du.toFloat(), ground.map.v0.toFloat(), ground.map.dv.toFloat())
            glUniform4f(uSpReg, dep.u0, dep.v0, dep.u1 - dep.u0, dep.v1 - dep.v0)
            glUniform2f(uSpFeet, ground.u.toFloat(), ground.v.toFloat())
            glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D, dep.id)
            glActiveTexture(GL_TEXTURE2); glBindTexture(GL_TEXTURE_2D, (fullLit ?: dep).id)
        } else glUniform1f(uSpDepOn, 0f)
        glUniform4f(uSpRect, x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat())
        val d = sh.def
        val rows = (d.frames + d.cols - 1) / d.cols
        val f = Math.floorMod(frame, d.frames)
        glUniform4f(uSpFrame, (f % d.cols).toFloat() / d.cols, (f / d.cols).toFloat() / rows, 1f / d.cols, 1f / rows)
        glUniform1f(uSpFlip, if (flip) 1f else 0f)
        glUniform1f(uSpAlpha, alpha)
        glUniform1f(uSpTint, tint)
        glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, sh.tex)
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    }

    /** Where a figure stands on the plate, for the depth test (its feet in plate uv). */
    private class Ground(val map: GlobeLayout.Map, val u: Double, val v: Double)

    /**
     * The people of this side (SG7): skaters always gliding round the pond, and the carolers with their Star during their
     * moment, at the one spot of the room the moment picks. Painted figures: they stand on the painting at their place
     * (scaled by how far they are), with a soft contact shadow, a reflection on the ice, flickering lantern halos, and hidden
     * by whatever the painting has in front of them.
     */
    private fun figures(store: SnowGlobeStore?, cat: GlobeCatalog, plate: GlobeCatalog.Plate, map: GlobeLayout.Map, occ: SnowGlobe.Occasion,
                        moment: SnowGlobe.Running?, tS: Double, show: Float, w: Int, h: Int, seed: Long = 0L, rate: Int = 0) {
        if (plate.figures.isEmpty() || show <= 0.01f) return
        val pAr = plate.h.toDouble() / plate.w
        // Something in the forest: which of this plate's spots, how far through its visit.
        val lurk = SnowGlobe.lurk(seed, tS, rate)?.takeIf { it.p >= 0 }
        val lurkSpots = plate.figures.filter { it.kind == "lurk" }
        val lurkAt = if (lurk != null && lurkSpots.isNotEmpty()) lurkSpots[(lurk.pick * lurkSpots.size).toInt().coerceIn(0, lurkSpots.size - 1)] else null
        var eyes = 0f
        // The carolers' spot: one in the room, the same on every wall.
        var carol: GlobeCatalog.Figure? = null
        var carolA = 0f
        if (moment?.moment == SnowGlobe.Moment.CAROLERS) {
            val spots = SnowGlobe.Side.values().flatMap { sd -> cat.plate(sd.key, occ.key)?.figures.orEmpty().filter { it.kind == "carol" }.map { sd to it } }
            if (spots.isNotEmpty()) {
                val (sd, f) = spots[(moment.r1 * spots.size).toInt().coerceIn(0, spots.size - 1)]
                if (sd.key == plate.side) {
                    carol = f
                    // Out of the dark as their lanterns are lit; back into it at the end.
                    val tIn = moment.p * SnowGlobe.Moment.CAROLERS.durS
                    val tOut = (1 - moment.p) * SnowGlobe.Moment.CAROLERS.durS
                    carolA = smooth(min(tIn / 4.0, tOut / 3.0).coerceIn(0.0, 1.0)).toFloat()
                }
            }
        }
        // Far ones first: a skater passing in front of another covers it (owner 2026-12-08: "they pass through one
        // another"). The feet's height on the plate is the depth.
        fun feetV(f: GlobeCatalog.Figure): Double = if (f.kind != "skate") f.v else {
            val run = f.speed * tS
            f.v + f.rv * sin(f.phase * 2 * PI + run + 0.10 * sin(run * 4.0 + f.phase * 9))
        }
        for (f in plate.figures.sortedBy { feetV(it) }) {
            // New Year has its own people where it has them (the Capra troupe at the carolers' door).
            val id = if (occ == SnowGlobe.Occasion.NEW_YEAR && cat.sprite(f.sprite + "_ny") != null) f.sprite + "_ny" else f.sprite
            val sh = sheet(store, cat, id) ?: continue
            var u = f.u; var v = f.v; var hh = f.h; var flip = false; var a = show; var ice = false
            var lit = 1f
            // The views drawn, side first: (sheet, alpha, mirrored, height factor).
            val views = ArrayList<SkaterView>(2)
            when (f.kind) {
                "skate" -> {
                    // Push and glide: a little faster after each push, a little slower as the glide runs out.
                    val run = f.speed * tS
                    val th = f.phase * 2 * PI + run + 0.10 * sin(run * 4.0 + f.phase * 9)
                    u = f.u + f.ru * cos(th)
                    v = f.v + f.rv * sin(th)
                    hh = f.hBack + (f.h - f.hBack) * (sin(th) + 1) / 2
                    // Which way they skate (owner 2026-12-08: "the 2D skaters look weird when turning"): seen from the
                    // side along the pond, from the front coming round its right end towards the room, from behind
                    // going round its left end away; each painted (the same people), the turn a short crossfade.
                    val dir = if (f.speed < 0) -1.0 else 1.0
                    val hx = -sin(th) * dir            // to the right
                    val hz = cos(th) * dir             // towards the room
                    flip = hx < 0
                    val deg = Math.toDegrees(kotlin.math.atan2(kotlin.math.abs(hx), hz))  // 0 towards, 180 away
                    val front = cat.sprite(f.sprite + "_front")?.let { sheet(store, cat, it.id) }
                    val back = cat.sprite(f.sprite + "_back")?.let { sheet(store, cat, it.id) }
                    val wF = if (front != null) 1 - smooth((deg - 42) / 14) else 0.0
                    val wB = if (back != null) smooth((deg - 124) / 14) else 0.0
                    val wS = (1 - wF - wB).coerceAtLeast(0.0)
                    // Side under, the other on top; each at full strength through the middle of the change.
                    if (wS > 0.005) views += SkaterView(sh, min(1.0, 2 * wS).toFloat(), flip, 1.0)
                    // From behind the pair is mirrored: who was on the left coming is on the right going.
                    if (wF > 0.005) views += SkaterView(front!!, min(1.0, 2 * wF).toFloat(), false, 0.93)
                    if (wB > 0.005) views += SkaterView(back!!, min(1.0, 2 * wB).toFloat(), true, 0.93)
                    ice = true
                }
                "fire" -> {
                    // A fire: photographed flames, one after another nine times a second, each giving way to the next quickly;
                    // every fire at its own place in the round, and a little taller and shorter as it burns.
                    val d = sh.def
                    val ph = tS * d.fps + f.u * 977.0
                    val i0 = floor(ph).toInt(); val fr = (ph - i0).toFloat()
                    val breathe = 1.0 + 0.06 * sin(tS * 3.1 + f.u * 50) + 0.04 * sin(tS * 7.7 + f.u * 20)
                    val fx = (f.u - map.u0) / map.du; val fy = (f.v - map.v0) / map.dv
                    val hP = f.h * breathe / map.dv; val wP = f.h * pAr / map.du
                    if (fx + wP < -0.05 || fx - wP > 1.05) continue
                    val x0 = fx - wP * d.ax; val y0 = fy - hP * d.ay
                    val fl = (0.86 + 0.09 * sin(tS * 9.1 + f.u * 9) + 0.05 * sin(tS * 14.3 + 1.7)).toFloat()
                    // Its light on what is round it, then the flames (the next one over this one, as it comes).
                    sparkBuf.position(0); sparkN = 0
                    spark(fx, fy - hP * 0.30, (hP * h * 2.6).toFloat().coerceIn(12f, 500f), 1f, 0.50f, 0.16f, 0.20f * show * fl)
                    flushSparks()
                    drawSprite(sh, i0, x0, y0, x0 + wP, y0 + hP, false, show, 1.15f, 0, null)
                    // (Half-and-half is two fires at once: the next comes in over the last third of this one's time.)
                    val into = smooth(((fr - 0.62) / 0.38).toDouble()).toFloat()
                    if (into > 0.01f) drawSprite(sh, i0 + 1, x0, y0, x0 + wP, y0 + hP, false, show * into, 1.15f, 0, null)
                    continue
                }
                "prop" -> {
                    // A thing of the village (a sign of bulbs on its posts, a banner on its cables): there all night,
                    // its bulbs a little alive; never above the wall's top.
                    v = max(f.v, map.wallTopV + f.h + 0.012)
                    lit = (0.93 + 0.07 * sin(tS * 2.1 + f.u * 40)).toFloat()
                }
                "lurk" -> {
                    // The wolf: a darker shape among the dark firs that was not there before; then its eyes open.
                    if (f !== lurkAt || lurk == null) continue
                    val tIn = lurk.p * SnowGlobe.LURK_S; val tOut = (1 - lurk.p) * SnowGlobe.LURK_S
                    a *= (smooth(tIn / 6.0) * smooth(tOut / 4.0)).toFloat() * 0.92f
                    lit = 0.42f
                    // Eyes: open a few seconds in, a slow blink now and then, shut before it goes.
                    val blink = if ((tIn % 5.3) in 3.9..4.12) 0.0 else 1.0
                    eyes = (smooth((tIn - 5.0) / 1.2) * smooth((tOut - 3.0) / 0.8) * blink).toFloat()
                }
                "carol" -> {
                    // Out of the dark, not out of thin air (owner 2026-12-08: "a New Year's ghost appears at the house on
                    // the right of the square": the group faded in see-through): solid at once, lit as it steps forward.
                    if (f !== carol) continue
                    a *= smooth(carolA * 6.0).toFloat(); lit = 0.10f + 0.90f * carolA
                }
            }
            if (views.isEmpty()) views += SkaterView(sh, 1f, flip, 1.0)
            if (a <= 0.01f) continue
            val fx = (u - map.u0) / map.du
            val fy = (v - map.v0) / map.dv
            val hPic0 = hh / map.dv
            if (fx + hPic0 < -0.05 || fx - hPic0 > 1.05 || fy - hPic0 > 1.05 || fy < -0.05) continue
            val gr = Ground(map, u, v)
            // The contact shadow (of the main view), then for each view (on the ice) its reflection and itself.
            val main = views.maxByOrNull { it.alpha }!!
            val wMain = hh * main.tall * pAr * (main.sheet.def.w.toDouble() / main.sheet.def.h) / map.du
            val sw = wMain * (if (ice) 0.5 else 0.8); val shh = hPic0 * 0.045
            if (f.kind != "prop" && f.kind != "lurk")
                drawSprite(main.sheet, 0, fx - sw / 2, fy - shh * 0.55, fx + sw / 2, fy + shh * 0.45, false, a * 0.55f, 1f, 1, gr)
            var x0 = 0.0; var y0 = 0.0; var wPic = 0.0; var hPic = hPic0
            for (vw in views) {
                val sd = vw.sheet.def
                hPic = hh * vw.tall / map.dv
                wPic = hh * vw.tall * pAr * (sd.w.toDouble() / sd.h) / map.du
                x0 = fx - wPic * (if (vw.flip) 1 - sd.ax else sd.ax)
                y0 = fy - hPic * sd.ay
                val va = a * vw.alpha
                if (ice) drawSprite(vw.sheet, 0, x0, fy - hPic * (1 - sd.ay) * 0.2, x0 + wPic, fy + hPic * sd.ay * 0.55, vw.flip, va * 0.30f, 0.8f, 2, gr)
                drawSprite(vw.sheet, 0, x0, y0, x0 + wPic, y0 + hPic, vw.flip, va, lit, 0, gr)
            }
            // Lantern and star halos.
            val g = sh.def.glow
            if (f.kind == "lurk") {
                // Its eyes: two small pale lights, close together, steady.
                sparkBuf.position(0); sparkN = 0
                for (i in 0 until g.size / 2) {
                    val gx = x0 + wPic * g[2 * i]; val gy = y0 + hPic * g[2 * i + 1]
                    val e = (hPic * h * 0.030).toFloat().coerceIn(2.2f, 9f)
                    spark(gx, gy, e * 3.2f, 0.75f, 0.95f, 0.35f, 0.16f * eyes * a)
                    spark(gx, gy, e, 0.92f, 1f, 0.62f, 0.95f * eyes * a)
                }
                flushSparks()
            } else if (g.isNotEmpty()) {
                sparkBuf.position(0); sparkN = 0
                for (i in 0 until g.size / 2) {
                    val fl = (0.80 + 0.12 * sin(tS * (19.0 + i * 3.1) + i) + 0.08 * sin(tS * (31.0 + i * 5.3) + 2 * i)).toFloat()
                    val gx = x0 + wPic * (if (flip) 1 - g[2 * i] else g[2 * i])
                    val gy = y0 + hPic * g[2 * i + 1]
                    // The first is the brightest (the carolers' Star, the sleigh's lantern): a wider, stronger halo.
                    val first = i == 0
                    val big = (hPic * h * (if (first) 0.7 else 0.32)).toFloat().coerceIn(26f, 400f)
                    spark(gx, gy, big, 1f, 0.6f, 0.25f, (if (first) 0.42f else 0.26f) * a * fl)
                    spark(gx, gy, (hPic * h * (if (first) 0.09 else 0.05)).toFloat().coerceIn(3f, 23f), 1f, 0.82f, 0.5f, 0.55f * a * fl)
                }
                flushSparks()
            }
        }
    }

    /** A skater's painted view drawn this frame: [alpha] of its own, mirrored when [flip], [tall] of the figure's height. */
    private class SkaterView(val sheet: Sheet, val alpha: Float, val flip: Boolean, val tall: Double)

    /** Hands up (or L2): golden sparks rise from the village on every wall, in front of it. */
    private fun sparkle(s: SceneSnap, tS: Double, wh: Where, h: Int, cued: SnowGlobe.Cued?) {
        if (cued?.cue != SnowGlobe.Cue.SPARKLE) return
        sparkBuf.position(0); sparkN = 0
        val px = h / 720f
        val d = cued.p * cued.cue.durS
        for (i in 0 until 140) {
            val born = Rnd.unit(s.seed, 9601, i.toLong()) * 3.2
            val age = d - born
            if (age < 0 || age > 2.8) continue
            val x = Rnd.unit(s.seed, 9602, i.toLong() + wh.side.ordinal * 1000L + Math.round(wh.across * 10) * 100000L)
            val y0 = 0.62 + 0.36 * Rnd.unit(s.seed, 9603, i.toLong())
            val y = y0 - age * (0.12 + 0.10 * Rnd.unit(s.seed, 9604, i.toLong()))
            val wob = 0.012 * kotlin.math.sin(age * 5.0 + i)
            val a = (kotlin.math.sin(PI * age / 2.8) * (0.65 + 0.35 * kotlin.math.sin(tS * 17.0 + i * 1.3))).toFloat()
            spark(x + wob, y, (9f + 8f * Rnd.unit(s.seed, 9605, i.toLong()).toFloat()) * px, 1f, 0.8f, 0.35f, a)
        }
        flushSparks()
    }

    /**
     * New Year (SG9): a sign of light bulbs hangs over the square with the coming year; the last ten seconds of the year
     * count down in bulbs on every wall, the year flashes at midnight, then the sign wishes "La mulți ani" between the years.
     */
    private fun newYear(tS: Double, wh: Where, plate: GlobeCatalog.Plate?, map: GlobeLayout.Map?, occ: SnowGlobe.Occasion,
                        epochMs: Long, tz: TimeZone, show: Float, w: Int, h: Int) {
        if (occ != SnowGlobe.Occasion.NEW_YEAR || show <= 0.01f) return
        val since = SnowGlobe.sinceNewYearS(epochMs, tz).let { if (it > 60 * 86400.0) -SnowGlobe.toNewYearS(epochMs, tz) else it }
        val year = io.github.bogdanr.polyorama.core.snowglobe.BulbSign.year(epochMs, tz).toString()
        sparkBuf.position(0); sparkN = 0
        if (since > -SnowGlobe.COUNTDOWN_S && since < 0) {
            // 10 ... 1, big on every picture: each number pops in and fades as its second runs out.
            val n = kotlin.math.ceil(-since).toInt().coerceIn(1, 10)
            val left = -since - (n - 1) // 1 -> 0 through its second
            val pop = 1 + 0.10 * smooth((left - 0.85) / 0.15)
            bulbSign(n.toString(), 0.5, 0.34, 0.045 * pop, (smooth(left / 0.2) * show).toFloat(), tS, w, h, 1.0)
        } else if (since >= 0 && since < 10) {
            // Midnight: the year, flashing.
            val flash = if (since < 4) (0.55 + 0.45 * kotlin.math.cos(since * 2 * PI * 2.0)) else 1.0
            bulbSign(year, 0.5, 0.30, 0.03, (flash * show * smooth((10 - since) / 1.5).coerceAtLeast(0.0)).toFloat(), tS, w, h, 1.0)
        }
        if (plate != null && map != null && wh.side == SnowGlobe.Side.FRONT && !(since > -SnowGlobe.COUNTDOWN_S && since < 10)) {
            // The sign over the square, left of the tree: the year; after midnight it takes turns with the wish.
            val text = if (since in 10.0..SnowGlobe.FINALE_S * 4 && ((since / 7).toInt() % 2 == 1))
                io.github.bogdanr.polyorama.core.snowglobe.BulbSign.WISH else year
            if (plate.occasion == SnowGlobe.Occasion.NEW_YEAR.key) {
                // New Year's square has its own sign: painted numerals of bulbs on posts over the stage (a figure of
                // the plate, kind "prop": owner 2026-12-08, of the board of dots that stood here, "doesn't look good").
            } else {
                val pitchPlate = 0.0040 // a bulb's spacing, in plate widths
                // Just under the wall's top (the room sees only so much of the painting's sky).
                val v = max(SIGN_V, map.wallTopV + 0.085)
                val cx = (SIGN_U - map.u0) / map.du
                val cy = (v - map.v0) / map.dv
                bulbSign(text, cx, cy, pitchPlate / map.du, show, tS, w, h, 0.85)
            }
        }
        if (plate != null && map != null && wh.side == SnowGlobe.Side.LEFT && plate.occasion != SnowGlobe.Occasion.NEW_YEAR.key &&
            !(since > -SnowGlobe.COUNTDOWN_S && since < 10)) {
            // A banner of bulbs hung across the street (New Year's own street has a painted one, a "prop").
            val v = max(STREET_SIGN_V, map.wallTopV + 0.06)
            bulbSign(io.github.bogdanr.polyorama.core.snowglobe.BulbSign.WISH, (STREET_SIGN_U - map.u0) / map.du, (v - map.v0) / map.dv,
                0.0018 / map.du, show, tS, w, h, 0.6)
        }
        flushSparks()
    }

    /** [text] in bulbs centred on ([cx], [cy]) of the picture, [pitch] picture widths between bulbs, a chase running along. */
    private fun bulbSign(text: String, cx: Double, cy: Double, pitch: Double, alpha: Float, tS: Double, w: Int, h: Int, warm: Double) {
        if (alpha <= 0.01f) return
        val bs = io.github.bogdanr.polyorama.core.snowglobe.BulbSign
        val cols = bs.width(text)
        val py = pitch * w / h
        if (cx + cols * pitch / 2 < -0.05 || cx - cols * pitch / 2 > 1.05) return
        val halo = (pitch * w * 2.6).toFloat().coerceIn(6f, 300f)
        val core = (pitch * w * 0.85).toFloat().coerceIn(2f, 80f)
        bs.bulbs(text) { c, r, lit ->
            val x = cx + (c - (cols - 1) / 2.0) * pitch
            val y = cy + (r - (bs.ROWS - 1) / 2.0) * py
            if (lit) {
                val chase = (0.78 + 0.22 * kotlin.math.sin(tS * 5.0 - c * 0.55)).toFloat()
                spark(x, y, halo, 1f, (0.62 + 0.2 * warm).toFloat(), (0.25 + 0.2 * warm).toFloat(), 0.30f * alpha * chase)
                spark(x, y, core, 1f, 0.92f, 0.75f, 1.0f * alpha * chase)
            } else spark(x, y, core * 0.6f, 0.5f, 0.4f, 0.3f, 0.10f * alpha)
        }
    }

    /**
     * Santa's sleigh (SG7): during its moment it comes in high from the back wall's side, circles the room above
     * the roofs and climbs away; a trail of golden sparkles follows it. Without its sheet only the bells are heard.
     */
    private fun sleigh(store: SnowGlobeStore?, cat: GlobeCatalog, plate: GlobeCatalog.Plate, map: GlobeLayout.Map, side: SnowGlobe.Side,
                       moment: SnowGlobe.Running?, tS: Double, asp: Double, w: Int, h: Int) {
        val sh = sheet(store, cat, "sleigh")
        if (moment?.moment != SnowGlobe.Moment.SLEIGH) return
        val dur = SnowGlobe.Moment.SLEIGH.durS
        val pAr = plate.h.toDouble() / plate.w
        // The team's size on this picture at [near]: a third of the plate's width when nearest.
        fun wPicAt(near: Double, perPlate: Double) = 0.30 * near * perPlate
        val spAr = if (sh != null) sh.def.h.toDouble() / sh.def.w else 0.27
        val spAy = sh?.def?.ay ?: 0.6
        fun pos(p: Double): DoubleArray? {
            val s = SnowGlobe.sleigh(p.coerceIn(0.0, 1.0), moment.r1, moment.r2)
            if (!skyAt(plate, map, side, s[0], ((s[1] - 0.10) / 0.28).coerceIn(0.0, 1.0) * 0.75, tmp, near = true)) return null
            // Never above the wall: Santa's hat and the antlers stay under its top edge (in plate v, so every picture
            // of a two-row wall agrees).
            val hV = 0.30 * s[3] * spAr / pAr
            val vMin = map.wallTopV + 0.012 + hV * spAy * 0.92
            val v = max(tmp[1] * map.dv + map.v0, vMin)
            return doubleArrayOf(tmp[0], (v - map.v0) / map.dv, tmp[2], s[2], s[3])
        }
        val sleighHalf = if (sh != null) (sh.def.ax * 0.9) else 0.14
        // The trail: sparkles left along the path behind the sleigh, drifting down and fading over two seconds.
        sparkBuf.position(0); sparkN = 0
        val px = h / 720f
        for (k in 1..70) {
            val back = k * 0.03 // seconds behind
            val q = moment.p - back / dur
            if (q < 0) break
            val at = pos(q) ?: continue
            val near = at[4]
            val jx = (Rnd.unit(moment.slot, 7700, (q * dur * 33).toLong()) - 0.5) * 0.02
            val fall = back * back * 0.010
            // From the sleigh's back (the sprite's anchor is the sleigh's middle).
            val tail = -at[3] * wPicAt(near, at[2]) * sleighHalf
            val a = ((1 - back / 2.1) * near).toFloat().coerceIn(0f, 1f)
            val tw = if (Rnd.unit(moment.slot, 7701, k.toLong() + (tS * 12).toLong()) < 0.3) 1.8f else 1f
            spark(at[0] + tail + jx, at[1] + fall / asp + 0.012 / asp, (5f + 4f * near.toFloat()) * px, 1f, 0.82f, 0.45f, a * 0.7f * tw)
        }
        flushSparks()
        if (sh == null) return
        val at = pos(moment.p) ?: return
        val near = at[4]
        val wPic = wPicAt(near, at[2])
        // Square plate pixels: its height through the plate (wPic / at[2] is the team's width in plate widths).
        val hPic = wPic / at[2] * (sh.def.h.toDouble() / sh.def.w) / pAr / map.dv
        val flip = at[3] < 0
        // The anchor is the sleigh (not the middle of the team): the team runs ahead of it.
        val ax = if (flip) 1 - sh.def.ax else sh.def.ax
        val x0 = at[0] - wPic * ax
        val y0 = at[1] - hPic * sh.def.ay
        val fade = (kotlin.math.min(moment.p, 1 - moment.p) / 0.06).coerceIn(0.0, 1.0).toFloat()
        val frame = floor(tS * sh.def.fps).toInt()
        // The team leans into its climb and its dip: the angle of its path on the picture, gently.
        var pitch = 0.0
        pos(moment.p + 0.25 / dur)?.let { ahead ->
            val dxp = (ahead[0] - at[0]) * w; val dyp = (ahead[1] - at[1]) * h
            if (kotlin.math.abs(dxp) > 0.5) {
                val a = kotlin.math.atan2(dyp, kotlin.math.abs(dxp))
                pitch = (if (flip) -a else a).coerceIn(-0.21, 0.21) * 0.8
            }
        }
        val turn = floatArrayOf(at[0].toFloat(), at[1].toFloat(), pitch.toFloat(), (h.toFloat() / w))
        drawSprite(sh, frame, x0, y0, x0 + wPic, y0 + hPic, flip, fade, 0.85f + 0.15f * near.toFloat(), turn = turn)
        // The lantern: a warm halo that flickers like a flame, over the painting.
        sparkBuf.position(0); sparkN = 0
        val g = sh.def.glow
        val flick = (0.82 + 0.10 * kotlin.math.sin(tS * 23.0) + 0.08 * kotlin.math.sin(tS * 37.0 + 1.3)).toFloat()
        for (i in 0 until g.size / 2) {
            var gx = x0 + wPic * (if (flip) 1 - g[2 * i] else g[2 * i])
            var gy = y0 + hPic * g[2 * i + 1]
            if (pitch != 0.0) {
                // Turned with the team (as the shader turns the picture).
                val asp = h.toDouble() / w
                val qx = gx - at[0]; val qy = (gy - at[1]) * asp
                gx = at[0] + kotlin.math.cos(pitch) * qx - kotlin.math.sin(pitch) * qy
                gy = at[1] + (kotlin.math.sin(pitch) * qx + kotlin.math.cos(pitch) * qy) / asp
            }
            val big = (hPic * h * 0.42).toFloat().coerceAtLeast(26f)
            spark(gx, gy, big, 1f, 0.62f, 0.28f, 0.30f * fade * flick)
            spark(gx, gy, (hPic * h * 0.08).toFloat().coerceIn(3f, 23f), 1f, 0.85f, 0.55f, 0.55f * fade * flick)
        }
        flushSparks()
    }

    private fun flushSparks() {
        if (sparkN <= 0) return
        sparkBuf.position(0)
        glEnable(GL_BLEND); glBlendFunc(GL_ONE, GL_ONE)
        glUseProgram(sparkProg); glBindVertexArray(sparkVao); glBindBuffer(GL_ARRAY_BUFFER, sparkVbo)
        glBufferSubData(GL_ARRAY_BUFFER, 0, sparkN * 7 * 4, sparkBuf)
        glDrawArrays(GL_POINTS, 0, sparkN)
        sparkN = 0
    }

    // --- Frame --------------------------------------------------------------------------------------

    override fun draw(s: SceneSnap, tS: Double, w: Int, h: Int): Int {
        if (w <= 0 || h <= 0) return 0
        if (bulbVbo == 0) buffers() // back after another scene, in the same context
        if (s.t0Ms != lastT0) { lastT0 = s.t0Ms; prevAt = -1.0; fullAt = -1.0 }
        val p = s.params
        val tz = TimeZone.getDefault()
        val epochMs = s.t0Ms + (tS * 1000).toLong()
        val occ = SnowGlobe.occasion(SnowGlobe.OCCASIONS.getOrElse(p.getOrElse(SnowGlobe.OCCASION) { 0 }) { "auto" }, epochMs, tz)
        val snow = p.getOrElse(SnowGlobe.SNOW) { 0 }.coerceIn(0, SnowGlobe.SNOWS.size - 1)
        val rate = p.getOrElse(SnowGlobe.MOMENTS) { 0 }.coerceIn(0, 1)
        val wh = where(s, w, h)
        val asp = h.toDouble() / w
        val store = SceneHost.current.snowglobe
        val cat = store?.catalog ?: GlobeCatalog.EMPTY
        val plate = cat.plate(wh.side.key, occ.key)
        val map = if (plate != null) GlobeLayout.place(wh.side, wh.wallW, wh.wallH, wh.across, wh.rise, asp,
            plate.h.toDouble() / plate.w, plate.band0, plate.band1) else null
        val overheadSurface = s.surface != io.github.bogdanr.polyorama.core.room.Kind.WALL
        if (store != null && plate != null && map != null && !overheadSurface) {
            // What this wall wants, most first: its preview, its full plate, the figures (the next moment's first),
            // then every other side's previews.
            val others = cat.plates.filter { it.occasion == plate.occasion && it.id != plate.id }.map { it.preview }
            store.want(listOf(plate.preview, plate.full) + cat.sprites.map { it.pack }.distinct() + others)
            load(store, plate, map, w, cat.id)
        }
        // What someone in the room asked for (the pad, the Kinect): a sleigh or a star now beats the schedule.
        val cued = SnowGlobe.cued(s.pace, s.t0Ms, tS)
        val moment = SnowGlobe.momentAt(s.seed, occ, rate, tS, cued)
        // A projector aimed at the ceiling or the floor: the sky overhead, the snow underfoot (no pictures needed).
        if (overheadSurface) {
            val up = s.surface == io.github.bogdanr.polyorama.core.room.Kind.CEILING
            // Underfoot the boot prints are a photograph's (a sprite like the figures); overhead needs nothing.
            if (!up) store?.want(listOf("bootprint"))
            val print = if (up) 0 else sheet(store, cat, "bootprint")?.tex ?: 0
            val c = io.github.bogdanr.polyorama.core.room.Cabin
            val v = s.cabin?.takeIf { it.pitch != 0 }
                ?: io.github.bogdanr.polyorama.core.room.Cabin.View(0.0, if (up) c.CEILING else c.FLOOR, 0.0, 0.0, if (up) c.UP else c.DOWN, words = false)
            val since = SnowGlobe.sinceNewYearS(epochMs, tz).let { if (it > 60 * 86400.0) -SnowGlobe.toNewYearS(epochMs, tz) else it }
            Gl.bindTarget()
            glViewport(0, 0, w, h)
            val n = overhead.draw(v, up, s.seed, tS, w, h, snow, occ, moment, cued, since, overPts, print)
            glDisable(GL_BLEND)
            wantFps = 30
            return n
        }
        maxId = plate?.groups ?: 1

        // Reveal clock: restarts for a new plate (another side, a new publish) and if time went back (the lab).
        val rk = "${plate?.id}|${cat.id}"
        if (rk != revealKey || (prevAt >= 0 && tS < prevAt)) { revealKey = rk; prevAt = -1.0; fullAt = -1.0 }
        // The preview's lights are one painting, the lit Christmas tree in it: plain winter waits for the full plate.
        val havePrev = occ != SnowGlobe.Occasion.WINTER && prevCol != null && prevKey == "${plate?.id}|${cat.id}"
        val haveFull = fullCol != null && fullKey.startsWith("${plate?.id}|${cat.id}|")
        if (havePrev && prevAt < 0) prevAt = tS
        if (haveFull && fullAt < 0) fullAt = if (prevAt < 0) { prevAt = tS - 0.001; tS } else max(tS, prevAt + MIST_S)
        if (!havePrev && haveFull && prevAt < 0) prevAt = tS
        val fade = if (prevAt < 0) 0.0 else smooth((tS - prevAt) / MIST_S)
        val wake = if (prevAt < 0) 0.0 else ((tS - prevAt - MIST_S * 0.6) / WAKE_S).coerceIn(0.0, 1.2)
        val swap = if (fullAt < 0) -1.0 else (tS - fullAt) / SWAP_S

        // A tile renderer pays a whole screen's copy each time a frame leaves its target and comes back, so: every
        // picture drawn off screen first (the lights' levels, the bulbs' tint, the kept plate), then the wall, once.
        val bench = SnowGlobeBench
        // 2. The plate.
        val closed = plate?.let { SnowGlobe.adventShut(it.advent, epochMs, tz) } ?: emptySet()
        // The life behind the windows this picture shows (WindowLife): someone passing, a TV, a room going dark.
        val life = if (plate != null && map != null)
            io.github.bogdanr.polyorama.core.snowglobe.WindowLife.now(s.seed, plate.id, plate.windows, tS, map.u0, map.u0 + map.du, closed,
                occ == SnowGlobe.Occasion.NEW_YEAR)
        else io.github.bogdanr.polyorama.core.snowglobe.WindowLife.NONE
        var drawn = 1
        val levels = map != null && haveFull && fullIds != null && levelFbo != 0
        // The kept plate: all of it when it is new or changing fast, else one band of the next picture a frame.
        var whole = true
        if (map != null && (havePrev || haveFull)) {
            if (keepW != w || keepH != h || keepFbos[0] == 0) plateKept(w, h)
            val ck = "$prevKey|$fullKey|$havePrev|$haveFull|${map.u0}|${map.du}|${map.v0}|${map.dv}|${closed.hashCode()}|${occ.key}"
            val busy = fade < 1.0 || wake < 1.2 || (havePrev && haveFull && swap < 1.25) || moment?.moment == SnowGlobe.Moment.LIGHTING ||
                cued?.cue == SnowGlobe.Cue.SPARKLE
            val dtS = tS - keepT
            whole = ck != keepKey || busy || dtS < 0 || dtS > 0.5
            if (!whole) keepDt += (dtS.coerceIn(1.0 / 60, 0.1) - keepDt) * 0.2
            keepKey = ck; keepT = tS
            if (whole) { keepBand = 0; keepAB = false }
            // A new picture begins: the lights as they will be when the wall has faded all the way to it (the end of
            // the round of bands after this one).
            if (!whole && keepBand == 0 && levels && !bench.off(bench.LEVEL)) {
                val kT = tS + (2 * KEEP_BANDS - 1) * keepDt
                val kLife = if (plate != null) io.github.bogdanr.polyorama.core.snowglobe.WindowLife.now(s.seed, plate.id, plate.windows, kT, map.u0, map.u0 + map.du, closed,
                    occ == SnowGlobe.Occasion.NEW_YEAR) else io.github.bogdanr.polyorama.core.snowglobe.WindowLife.NONE
                lights(s.seed, kT, wake, moment, wh.side.ordinal, closed, cued, kLife.dim)
                levelPass(map, levelKeyFbo)
            }
        }
        val glob = lights(s.seed, tS, wake, moment, wh.side.ordinal, closed, cued, life.dim)
        // The soft level picture: every light's level, averaged round each texel (the ids are nearest).
        if (levels && map != null && !bench.off(bench.LEVEL)) levelPass(map, levelFbo)
        // The bulbs' own show: with the full plate, from behind the flurry that brings it.
        val swapK = if (!havePrev) 2f else (swap * 1.4 - 0.2).coerceIn(-0.5, 1.6).toFloat()
        // Plain winter: the strings of lights are down.
        val bulbsOn = map != null && haveFull && bulbN > 0 && fullGlow != null && occ != SnowGlobe.Occasion.WINTER
        if (bulbsOn && tintOk) {
            bulbs(s.seed, tS, occ, map!!, w, h, fade.toFloat(), swapK, glob, levels, tint = true)
            glBindFramebuffer(GL_FRAMEBUFFER, tintResFbo)
            glViewport(0, 0, TINT_W, TINT_H)
            glDisable(GL_BLEND)
            glUseProgram(tintResProg)
            glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, tintTex)
            glBindVertexArray(vao)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        }
        if (map != null && (havePrev || haveFull)) {
            glBindFramebuffer(GL_FRAMEBUFFER, keepFbos[if (whole) kB else kC])
            glViewport(0, 0, w, h)
            glDisable(GL_BLEND)
            glUseProgram(plateProg)
            glUniform1f(uLevel, if (levels) 1f else 0f)
            glUniform1f(uAdvent, if (closed.isNotEmpty()) 1f else 0f)
            glActiveTexture(GL_TEXTURE6); glBindTexture(GL_TEXTURE_2D, if (whole) levelTex else levelKeyTex)
            glUniform4f(uMap, map.u0.toFloat(), map.du.toFloat(), map.v0.toFloat(), map.dv.toFloat())
            val fc = fullCol
            val rg = if (fc != null && haveFull) floatArrayOf(fc.u0, fc.v0, fc.u1 - fc.u0, fc.v1 - fc.v0) else REG_ALL
            glUniform4f(uReg, rg[0], rg[1], rg[2], rg[3])
            glUniform1f(uFull, if (haveFull) 1f else 0f)
            // Before the swap the preview, after it the full plate; with no preview at all, the full plate at once.
            glUniform1f(uSwap, swapK)
            glUniform1f(uFade, fade.toFloat())
            glUniform1f(uGlob, glob)
            glUniform1f(uHaveIds, if (fullIds != null && haveFull) 1f else 0f)
            // What moves behind a window (someone passing, a TV) is not for a picture the wall fades to: those windows
            // are drawn on the wall itself, every frame (below).
            windowLife(if (whole) life else io.github.bogdanr.polyorama.core.snowglobe.WindowLife.NONE, plate)
            glUniform1f(uPrevSharp, 0f)
            // Once the swap has crossed the whole picture the preview is never seen again.
            glUniform1f(uPrevOn, if (havePrev && (!haveFull || swap < 1.15)) 1f else 0f)
            drawn++
            bind(0, prevCol); bind(1, prevLit); bind(2, fullCol); bind(3, fullLit); bind(4, fullIds)
            glActiveTexture(GL_TEXTURE5); glBindTexture(GL_TEXTURE_2D, table)
            glBindVertexArray(vao)
            showA = keepTexs[kB]; showB = keepTexs[kB]; showF = 1f
            if (whole) {
                if (!bench.off(bench.PLATE)) glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            } else {
                glEnable(GL_SCISSOR_TEST)
                val y0 = h * keepBand / KEEP_BANDS; val y1 = h * (keepBand + 1) / KEEP_BANDS
                glScissor(0, y0, w, y1 - y0)
                if (!bench.off(bench.PLATE)) glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
                glDisable(GL_SCISSOR_TEST)
                keepBand++
                if (keepAB) { showA = keepTexs[kA]; showF = keepBand.toFloat() / KEEP_BANDS }
                if (keepBand >= KEEP_BANDS) {
                    // The next picture is whole: the wall has reached kB, and fades on to this one.
                    keepBand = 0
                    val a = kA; kA = kB; kB = kC; kC = a
                    keepAB = true
                }
            }
        }

        // 1. The wall. The sky first: stars (behind the plate; the plate's sky is transparent).
        Gl.bindTarget()
        glViewport(0, 0, w, h)
        val leftPx = ((s.x0) * 1280.0).toFloat()
        if (!bench.off(bench.SKY)) {
            stars.draw(leftPx, 0.45f, 0f, (-wh.rise * 1280.0).toFloat(), 0f, 0f, 0f, ZERO3, 0.7f)
            // The Moon, tonight's, high over the church (behind the village, like the stars).
            if (plate != null && map != null) moon(plate, map, wh.side, epochMs, w, h, 1f)
            // Fireworks and shooting stars, behind the village (the plate's sky is transparent).
            sky(s, tS, wh, asp, w, h, occ, moment, epochMs, tz, plate, map, cued)
        }
        // 2. The kept plate, as it is (a copy: at 1080p every operation a pixel here is milliseconds).
        if (map != null && (havePrev || haveFull) && keepTexs[0] != 0) {
            glEnable(GL_BLEND)
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
            glUseProgram(blitProg)
            glUniform1f(uBlitF, showF)
            glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D, showB)
            glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, if (showF >= 1f) showB else showA)
            glBindVertexArray(vao)
            if (!bench.off(bench.BLIT)) glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            drawn++
            // What moves behind a window (someone passing, a TV): that window as it is now, every frame.
            val live = if (whole || bench.off(bench.PLATE)) emptyList() else life.passers.take(3).map { it.window } + listOfNotNull(life.tv?.window)
            if (live.isNotEmpty()) {
                glUseProgram(plateProg)
                windowLife(life, plate)
                glActiveTexture(GL_TEXTURE6); glBindTexture(GL_TEXTURE_2D, levelTex)
                bind(0, prevCol); bind(1, prevLit); bind(2, fullCol); bind(3, fullLit); bind(4, fullIds)
                glActiveTexture(GL_TEXTURE5); glBindTexture(GL_TEXTURE_2D, table)
                glEnable(GL_SCISSOR_TEST)
                val ws = plate?.windows.orEmpty()
                for (wi in live) {
                    val wd = ws.getOrNull(wi) ?: continue
                    val x0 = ((wd.u0 - map.u0) / map.du * w).toInt() - 3; val x1 = ((wd.u1 - map.u0) / map.du * w).toInt() + 3
                    val yb = ((1 - (wd.v1 - map.v0) / map.dv) * h).toInt() - 3; val yt = ((1 - (wd.v0 - map.v0) / map.dv) * h).toInt() + 3
                    val sx = x0.coerceIn(0, w); val sy = yb.coerceIn(0, h)
                    val sw = x1.coerceIn(0, w) - sx; val sh = yt.coerceIn(0, h) - sy
                    if (sw <= 0 || sh <= 0) continue
                    glScissor(sx, sy, sw, sh)
                    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
                }
                glDisable(GL_SCISSOR_TEST)
            }
            val fc = fullCol
            val rg = if (fc != null && haveFull) floatArrayOf(fc.u0, fc.v0, fc.u1 - fc.u0, fc.v1 - fc.v0) else REG_ALL
            // What the bulbs throw on the needles, the walls, the snow: only where there is any (the plate's boxes).
            if (bulbsOn && plate != null && !bench.off(bench.GLOW)) {
                glBlendFunc(GL_ONE, GL_ONE)
                glUseProgram(glowProg)
                // 1 the glow as painted (no tint picture here), 2 the glow x the bulbs' tint.
                glUniform3f(uGlowOn, if (tintOk) 2f else 1f, 1f / w, 1f / h)
                glUniform4f(kMap, map.u0.toFloat(), map.du.toFloat(), map.v0.toFloat(), map.dv.toFloat())
                glUniform4f(kReg, rg[0], rg[1], rg[2], rg[3])
                glUniform4f(kKf, swapK, fade.toFloat(), 0f, 0f)
                glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, fullGlow?.id ?: 0)
                glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D, tintResTex)
                glEnable(GL_SCISSOR_TEST)
                for (b in plate.glow) {
                    val x0 = ((b[0] - map.u0) / map.du * w).toInt().coerceIn(0, w); val x1 = ((b[2] - map.u0) / map.du * w).toInt().coerceIn(0, w)
                    val yb = ((1 - (b[3] - map.v0) / map.dv) * h).toInt().coerceIn(0, h); val yt = ((1 - (b[1] - map.v0) / map.dv) * h).toInt().coerceIn(0, h)
                    if (x1 <= x0 || yt <= yb) continue
                    glScissor(x0, yb, x1 - x0, yt - yb)
                    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
                }
                glDisable(GL_SCISSOR_TEST)
                drawn++
            }
            // Fire burns: each flame's patch of the plate again, its columns swaying more the higher they are, and the
            // firelight round it (twice the flame's box) a little brighter and darker, quickly.
            if (plate != null && plate.flames.isNotEmpty() && haveFull) {
                glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
                glUseProgram(flameProg)
                glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, showB)
                glBindVertexArray(vao)
                glEnable(GL_SCISSOR_TEST)
                for ((fi2, b) in plate.flames.withIndex()) {
                    // The flame's box on the wall (0..1, y down), and the patch drawn: wider and lower for its light.
                    val bx0 = ((b[0] - map.u0) / map.du).toFloat(); val bx1 = ((b[2] - map.u0) / map.du).toFloat()
                    val by0 = ((b[1] - map.v0) / map.dv).toFloat(); val by1 = ((b[3] - map.v0) / map.dv).toFloat()
                    val bw = bx1 - bx0; val bh = by1 - by0
                    val rx0 = bx0 - bw * 1.6f; val rx1 = bx1 + bw * 1.6f; val ry0 = by0 - bh * 0.25f; val ry1 = by1 + bh * 0.9f
                    val sx0 = (rx0 * w).toInt().coerceIn(0, w); val sx1 = (rx1 * w).toInt().coerceIn(0, w)
                    val syb = ((1 - ry1) * h).toInt().coerceIn(0, h); val syt = ((1 - ry0) * h).toInt().coerceIn(0, h)
                    if (sx1 <= sx0 || syt <= syb) continue
                    glUniform4f(fBox, bx0, by0, bx1, by1)
                    glUniform4f(fRect, rx0, ry0, rx1, ry1)
                    glUniform4f(fKf, swapK, fade.toFloat(), (tS % 600.0).toFloat(), fi2 * 7.31f)
                    glScissor(sx0, syb, sx1 - sx0, syt - syb)
                    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
                }
                glDisable(GL_SCISSOR_TEST)
                drawn++
                // A bonfire throws sparks: each rises on the hot air, swaying, and goes out.
                sparkBuf.position(0); sparkN = 0
                for ((fi2, b) in plate.flames.withIndex()) {
                    if (b[3] - b[1] < 0.12) continue
                    val bx = ((b[0] + b[2]) / 2 - map.u0) / map.du; val bw = (b[2] - b[0]) / map.du
                    val byTop = (b[1] - map.v0) / map.dv; val bh = (b[3] - b[1]) / map.dv
                    for (j in 0 until 22) {
                        val lifeS = 1.8 + 1.6 * Rnd.unit(s.seed, 9801L + fi2, j.toLong())
                        val ph = ((tS + 7.0 * Rnd.unit(s.seed, 9802L + fi2, j.toLong())) / lifeS)
                        val round = floor(ph).toLong(); val p = ph - round
                        val x0 = (Rnd.unit(s.seed, 9803L + j * 10, round) - 0.5) * 0.5 * bw
                        val drift = (Rnd.unit(s.seed, 9804L + j * 10, round) - 0.5) * 0.9 * bw
                        val x = bx + x0 + drift * p + 0.06 * bw * kotlin.math.sin(p * 9.0 + j)
                        val y = byTop + bh * (0.55 - 1.55 * p * (0.6 + 0.4 * Rnd.unit(s.seed, 9805L + j * 10, round)))
                        val a = (smooth(p / 0.1) * (1 - p) * (1 - p)).toFloat() * fade.toFloat()
                        spark(x, y, (2.6f - 1.2f * p.toFloat()) * h / 720f, 1f, (0.62 - 0.25 * p).toFloat(), (0.20 - 0.15 * p).toFloat().coerceAtLeast(0.02f), 0.9f * a)
                    }
                }
                flushSparks()
            }
            // Ice shimmers (owner 2026-12-08: "the ice should be shimmering not glittering. It should look like ice, not
            // snow"): what it reflects swells and fades in long low streaks that drift, inside the plate's ice box.
            val ice = plate?.ice
            val fiI = fullIds
            if (ice != null && fiI != null && haveFull && !bench.off(bench.GLINTS)) {
                val x0 = ((ice[0] - map.u0) / map.du * w).toInt().coerceIn(0, w); val x1 = ((ice[2] - map.u0) / map.du * w).toInt().coerceIn(0, w)
                val yb = ((1 - (ice[3] - map.v0) / map.dv) * h).toInt().coerceIn(0, h); val yt = ((1 - (ice[1] - map.v0) / map.dv) * h).toInt().coerceIn(0, h)
                if (x1 > x0 && yt > yb) {
                    glBlendFunc(GL_ONE, GL_ONE)
                    glUseProgram(iceProg)
                    glUniform4f(iMap, map.u0.toFloat(), map.du.toFloat(), map.v0.toFloat(), map.dv.toFloat())
                    glUniform4f(iReg, fiI.u0, fiI.v0, fiI.u1 - fiI.u0, fiI.v1 - fiI.v0)
                    glUniform4f(iKf, swapK, fade.toFloat(), (tS % 3600.0).toFloat(), 0f)
                    glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, showB)
                    glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D, fiI.id)
                    glBindVertexArray(vao)
                    glEnable(GL_SCISSOR_TEST)
                    glScissor(x0, yb, x1 - x0, yt - yb)
                    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
                    glDisable(GL_SCISSOR_TEST)
                    drawn++
                }
            }
            // Snow catches the light: a few glints that come and go, where snow lies, brighter under the lamps.
            if (glintN > 0 && haveFull && !bench.off(bench.GLINTS)) {
                glBlendFunc(GL_ONE, GL_ONE)
                glUseProgram(glintProg)
                glUniform4f(gMap, map.u0.toFloat(), map.du.toFloat(), map.v0.toFloat(), map.dv.toFloat())
                glUniform4f(gKf, swapK, fade.toFloat(), (tS % 600.0).toFloat(), 2.6f * h / 720f)
                glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, showB)
                glBindVertexArray(glintVao)
                glDrawArrays(GL_POINTS, 0, glintN)
                drawn++
            }
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        }
        if (bulbsOn) { bulbs(s.seed, tS, occ, map!!, w, h, fade.toFloat(), swapK, glob, levels, tint = false); drawn++ }

        // The people of this side, on the painting (with it as it comes out of the dark).
        if (plate != null && map != null && !bench.off(bench.FIGURES)) figures(store, cat, plate, map, occ, moment, tS, (fade * glob).toFloat(), w, h, s.seed, rate)

        sparkle(s, tS, wh, h, cued)
        newYear(tS, wh, plate, map, occ, epochMs, tz, (fade * glob).toFloat(), w, h)

        // Santa's sleigh above the roofs (in front of the plate: it is nearer than the church).
        if (plate != null && map != null) sleigh(store, cat, plate, map, wh.side, moment, tS, asp, w, h)

        // 3. Snow in three depths, in front.
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        glUseProgram(snowProg)
        val x0 = s.x0
        val worldW = max(s.total, 1.0)
        // Flurry at five points across the picture (and a strong one following the full plate's swap).
        val fl = FloatArray(5)
        for (i in 0 until 5) {
            val xw = x0 + s.span * i / 4.0
            var f = SnowGlobe.flurry(s.seed, snow, tS, xw, worldW)
            if (swap in -0.1..1.3) {
                val front = swap * 1.4 - 0.2
                val d = (i / 4.0 - front) / 0.35
                f = max(f, kotlin.math.exp(-d * d) * 0.9)
            }
            fl[i] = f.toFloat()
        }
        // The globe shaken (the pad, a jump): the snow thrown up all round, whirling, settling over seconds.
        var shakeA = 0.0; var shakeT = 0.0
        if (cued?.cue == SnowGlobe.Cue.SHAKE) {
            shakeT = cued.p * cued.cue.durS
            shakeA = (cued.value / 1000.0).coerceIn(0.3, 1.0) * (1 - kotlin.math.exp(-shakeT * 5.0)) * kotlin.math.exp(-shakeT / 3.2) * 1.5
            for (i in 0 until 5) fl[i] = max(fl[i], (shakeA * 1.6).coerceAtMost(1.0).toFloat())
        }
        glUniform2f(sShake, shakeA.toFloat(), shakeT.toFloat())
        glUniform1fv(sFlur, 5, fl, 0)
        // Snow lives on the wall: one snowfall for all its pictures, rows included (the strip lays stacked pictures
        // side by side). Walls are 10 picture widths apart in this space: no wall shares a flake with another.
        val snowX0 = if (s.cabin != null && s.cabin!!.pitch == 0) wh.side.ordinal * 10.0 + wh.across - 0.5 + wh.wallW / 2 else x0
        glUniform4f(sPic, snowX0.toFloat(), (wh.rise + asp / 2).toFloat(), asp.toFloat(), w.toFloat())
        glUniform2f(sRes, w.toFloat(), h.toFloat())
        if (map != null) glUniform4f(sMap, map.u0.toFloat(), map.du.toFloat(), map.v0.toFloat(), map.dv.toFloat()) else glUniform4f(sMap, 0f, 1f, 0f, 1f)
        val fc = fullCol
        if (fc != null && haveFull) glUniform4f(sReg, fc.u0, fc.v0, fc.u1 - fc.u0, fc.v1 - fc.v0) else glUniform4f(sReg, 0f, 0f, 1f, 1f)
        glUniform2f(sHave, if (havePrev || haveFull) fade.toFloat() * glob else 0f, if (haveFull && fullDep != null) 1f else 0f)
        glUniform1f(sTime, (tS % 600.0).toFloat())
        glUniform1ui(sSeed, (s.seed xor (s.seed ushr 32)).toInt())
        val full = haveFull && fullLit != null && fullCol != null
        bind(0, if (full) fullLit else prevLit); bind(1, if (full) fullCol else prevCol); bind(2, fullDep)
        glBindVertexArray(vao)
        // Light: a gentle fall. Blizzard (owner 2026-12-08: "needs to be more than now"): four times the flakes, driven
        // sideways by the wind, falling fast, gusting every half minute.
        val blizzard = snow == SnowGlobe.BLIZZARD
        val amount = if (blizzard) 7.0 else 0.7
        val drift = (if (blizzard) 0.16 else 0.014) * io.github.bogdanr.polyorama.core.scene.Wind.dir(s.seed)
        for ((li, lay) in LAYERS.withIndex()) {
            if (bench.off(bench.SNOW)) break
            // Shaken, the globe is full of snow for a while.
            val count = (lay.count * amount * (1.0 + 2.5 * shakeA.coerceAtMost(1.0))).toInt().coerceAtLeast(4)
            glUniform4f(sLay, count.toFloat(), lay.size0, lay.size1, lay.alpha)
            val fall = lay.fall * (if (blizzard) 1.9 else 1.0)
            val dr = drift * lay.par
            glUniform4f(sMov, fall.toFloat(), dr.toFloat(), lay.sway, li.toFloat())
            // Offsets in double, wrapped to the tile, so a scene that runs for days keeps its precision.
            glUniform2f(sOff, posMod(fall * tS, TILE_H).toFloat(), posMod(dr * tS, TILE_W).toFloat())
            glUniform1f(sFrac, if (blizzard) min(1f, lay.frac + 0.3f) else lay.frac)
            // A blizzard's flakes fly: streaks along their way, longer for the small fast ones far away.
            val k = if (blizzard) (if (li == 2) 0.7f else 1.6f) else 0f
            val vx = dr; val vy = fall
            val vl = kotlin.math.hypot(vx, vy).coerceAtLeast(1e-6)
            glUniform1f(sStreak, k)
            glUniform3f(sDir, (vx / vl).toFloat(), (vy / vl).toFloat(), k)
            glUniform1f(sOcc, lay.occ)
            glDrawArrays(GL_POINTS, 0, count * 4)
            drawn++
        }
        glBindVertexArray(0)
        feather(wh, asp, w, h)
        glDisable(GL_BLEND)
        wantFps = 30
        return drawn
    }

    /**
     * The wall's top and bottom fade out (owner 2026-12-08: "feather the top and bottom edge a little bit"): only
     * where this picture is the wall's edge (between the back wall's two rows the pictures meet), the last
     * [FEATHER] of the wall's height, over everything drawn.
     */
    private fun feather(wh: Where, asp: Double, w: Int, h: Int) {
        if (SnowGlobeBench.off(SnowGlobeBench.FEATHER)) return
        val top = wh.rise + asp / 2 >= wh.wallH / 2 - 0.01
        val bottom = wh.rise - asp / 2 <= -wh.wallH / 2 + 0.01
        if (!top && !bottom) return
        val band = (FEATHER * wh.wallH / asp).toFloat() // picture heights
        glEnable(GL_BLEND)
        glBlendFunc(GL_ZERO, GL_SRC_COLOR)
        glUseProgram(featherProg)
        glUniform3f(uFeather, if (top) band else 0f, if (bottom) band else 0f, 0f)
        glBindVertexArray(vao)
        // Only the two bands' rows (the rest of the picture is multiplied by one: a whole screen of blending for nothing).
        val rows = (band * h).toInt() + 2
        glEnable(GL_SCISSOR_TEST)
        if (top) { glScissor(0, h - rows, w, rows); glDrawArrays(GL_TRIANGLE_STRIP, 0, 4) }
        if (bottom) { glScissor(0, 0, w, rows); glDrawArrays(GL_TRIANGLE_STRIP, 0, 4) }
        glDisable(GL_SCISSOR_TEST)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
    }

    private fun bind(unit: Int, t: Tex?) {
        glActiveTexture(GL_TEXTURE0 + unit)
        glBindTexture(GL_TEXTURE_2D, t?.id ?: 0)
    }

    private fun posMod(a: Double, m: Double): Double { val r = a % m; return if (r < 0) r + m else r }

    private class Layer(val count: Int, val size0: Float, val size1: Float, val alpha: Float, val fall: Double, val par: Double,
                        val sway: Float, val frac: Float, val occ: Float)

    private companion object {
        val ZERO3 = floatArrayOf(0f, 0f, 0f)
        val REG_ALL = floatArrayOf(0f, 0f, 1f, 1f)
        /** How many glints a picture's snow has (each lit a tenth of the time). */
        const val GLINTS = 420
        /** A burst: [STAR_N] stars, each drawn [STAR_TRAIL] times along its path (its tail). */
        const val STAR_N = 360
        const val STAR_TRAIL = 14

        const val MIST_S = 3.5
        const val WAKE_S = 7.0
        const val SWAP_S = 3.2
        /** The snow's tile (picture widths): flakes repeat every tile, drawn in 2 x 2 tiles round the picture. */
        const val TILE_W = 1.0
        const val TILE_H = 0.75

        /**
         * Far, middle and near snow. Fall speeds in picture widths a second (a picture is ~2 m wide: real snow
         * falls ~1 m/s, seen far away it crawls); [Layer.par] scales the wind drift (near flakes cross faster);
         * [Layer.frac] is the share always visible, the rest only shows in a flurry; [Layer.occ] the depth
         * from which the plate hides the flake (far flakes only fall in front of far things).
         */
        val LAYERS = listOf(
            Layer(620, 1.3f, 2.4f, 0.55f, 0.045, 0.45, 0.010f, 0.75f, 0.45f),
            Layer(170, 2.6f, 4.6f, 0.80f, 0.085, 1.0, 0.018f, 0.7f, 0.85f),
            Layer(46, 9.0f, 20.0f, 0.42f, 0.16, 2.0, 0.035f, 0.35f, 2.0f),
        )

        const val MAX_SPARKS = 6000
        /** How long the bulbs run one program ([bulbProgram]), and how many there are. */
        const val BULB_PROGRAM_S = 40.0
        const val BULB_PROGRAMS = 6
        /** A full plate that came up without its bulbs is loaded again after this long (and then this long apart). */
        const val BULB_RETRY_S = 30L
        /** At most this many times a plate (a pack really without its bulbs must not be decoded every half minute). */
        const val BULB_RETRIES = 5
        /** The tint picture's size (the bulbs' colour and brightness round each place of the picture). */
        /** The kept plate is drawn again this many frames apart, a band of it a frame. */
        const val KEEP_BANDS = 12
        const val TINT_W = 96
        const val TINT_H = 54

        /**
         * A bulb: where it is on the picture, how bright its program has it now, its colour. [u_pass] 1: into the tint
         * picture, a wide soft point carrying (its colour relative to the painted warm white) x brightness.
         */
        const val VS_BULB = """#version 300 es
precision highp float;
layout(location = 0) in vec4 a_p;   // u, v (plate), r (plate widths), kind (0 a string's, 1 a tree's)
layout(location = 1) in vec4 a_q;   // a, b, c (see GlobeCatalog.BULBS), its own random value
layout(location = 2) in vec4 a_c;   // its own colour as photographed, its brightness among its string's
uniform vec4 u_map;     // the picture on the plate: u0, du, v0, dv
uniform vec4 u_prog;    // the program now, the one before, how far from that one to this (0..1), New Year (1)
uniform vec2 u_btime;   // seconds into the program now, into the one before
uniform vec4 u_view;    // the picture's width (px), this target's px per picture px
uniform vec4 u_show;    // the picture out of the dark (0..1), the swap's front, the lights' level without a level picture, level picture on
uniform float u_pass;
uniform sampler2D u_level;
out vec3 v_col;
out float v_core;

const vec3 WARM = vec3(1.0, 0.62, 0.24);

// What a real string of lights does (owner 2026-12-08: first "the animations are not right, the light decorations
// don't look realistic", then of the calm version "too little animated"): the effects of a real controller. Its bulbs
// are wired in four circuits, every fourth bulb of a string on the same one (on a tree they come out mixed), and the
// controller fades the circuits: all together, one after another, two against two; and some bulbs twinkle of their own.
float pattern(float prog, float tree, vec3 q, float h, vec2 uv, float t) {
    float c = tree > 0.5 ? floor(h * 4.0) : mod(q.x, 4.0);                                             // its circuit
    float live = 0.95 + 0.05 * sin(t * (0.5 + 0.9 * h) + h * 40.0);                                    // never quite still
    // Twinkling bulbs: one in four, each dipping and flaring at its own pace (under every program).
    float tw = step(0.75, fract(h * 13.7));
    float s = sin(t * (2.2 + 2.6 * fract(h * 5.3)) + h * 97.0);
    live *= 1.0 - tw * (0.65 * smoothstep(0.2, 0.9, s) - 0.35 * smoothstep(0.6, 1.0, -s));
    if (prog < 0.5) return live;                                                                       // steady, twinkling
    if (prog < 1.5) return live * (0.22 + 0.78 * pow(0.5 + 0.5 * cos(6.2832 * (t / 3.6 - c / 4.0)), 1.6));   // in waves: circuit after circuit
    if (prog < 2.5) {                                                                                  // a swell: along the street, up the tree
        float x = tree > 0.5 ? q.x * 1.2 + t / 5.0 : uv.x * 3.0 - t / 6.0;
        return live * (0.30 + 0.70 * pow(0.5 + 0.5 * cos(6.2832 * x), 1.4));
    }
    if (prog < 3.5) return live * (0.25 + 0.75 * smoothstep(0.15, 0.85, 0.5 + 0.5 * sin(6.2832 * t / 4.4 + mod(c, 2.0) * 3.1416)));  // two against two
    if (prog < 4.5) {                                                                                  // a slow chase; round the tree
        float x = tree > 0.5 ? q.x * 2.5 + q.y * 0.5 + t / 4.0 : q.x / 8.0 - t * 0.45;
        return live * (0.28 + 0.72 * pow(0.5 + 0.5 * cos(6.2832 * x), 2.0));
    }
    return live * (0.35 + 0.65 * (0.5 + 0.5 * sin(6.2832 * t / 6.0)));                                 // slow fade, all together
}

void main() {
    vec2 p = vec2((a_p.x - u_map.x) / u_map.y, (a_p.y - u_map.z) / u_map.w);   // the picture, 0..1, y down
    float tree = a_p.w;
    float bp = mix(pattern(u_prog.y, tree, a_q.xyz, a_q.w, a_p.xy, u_btime.y), pattern(u_prog.x, tree, a_q.xyz, a_q.w, a_p.xy, u_btime.x), u_prog.z);
    float lv = u_show.w > 0.5 ? textureLod(u_level, vec2(p.x, 1.0 - p.y), 0.0).r : u_show.z;
    float k = (1.0 - smoothstep(u_show.y - 0.12, u_show.y + 0.12, p.x)) * u_show.x;
    // Its own colour (a warm bulb is warm, a lantern's bulb its lantern's colour), not one made up for it.
    // (lights.py stores it a little stronger than photographed; as light on a wall that reads red, so: back, and no
    // warmer than the painted warm white.)
    vec3 col = pow(a_c.rgb, vec3(0.6));
    col = max(col, WARM * 0.999 * step(col.b, 0.5) * step(col.g, WARM.g));
    float bright = bp * lv * k * a_c.w;
    float rpx = a_p.z / u_map.y * u_view.x;        // the bulb's radius on the picture, px
    gl_Position = vec4(p.x * 2.0 - 1.0, 1.0 - p.y * 2.0, 0.0, 1.0);
    if (u_pass > 0.5) {
        // Near a bulb its own colour counts; far from all of them (a tree's light on the snow) their mean: one bulb
        // in three also drawn very wide and faint, for the three (every bulb wide was a screenful of blending; one
        // in eight less wide left single bulbs' colours on the snow).
        bool wide = (gl_VertexID % 3) == 0 && u_view.z > 0.5;
        float r = (wide ? (tree > 0.5 ? 0.15 : 0.05) : 0.03) * u_view.x * u_view.y;
        gl_PointSize = clamp(2.0 * r, 3.0, 64.0);
        v_col = col / WARM * bright;
        v_core = wide ? 1.0 : 0.0;
    } else {
        float halo = clamp(rpx * 3.4, 3.0, 34.0);
        gl_PointSize = 2.0 * halo;
        v_col = col * bright;
        v_core = max(rpx * 0.9, 0.95) / halo;
    }
}"""

        const val FS_BULB = """#version 300 es
precision mediump float;
in vec3 v_col;
in float v_core;
uniform highp float u_pass;
out vec4 o;
void main() {
    vec2 c = gl_PointCoord * 2.0 - 1.0;
    float r2 = dot(c, c);
    if (r2 > 1.0) discard;
    if (u_pass > 0.5) {
        float w = v_core > 0.5 ? 0.05 * (exp(-r2 * 3.0) - 0.05) : exp(-r2 * 4.0) - 0.018;
        o = vec4(v_col * w, w);
        return;
    }
    // A white-hot core, its colour in the halo round it.
    float core = exp(-r2 / (v_core * v_core));
    float halo = exp(-r2 * 5.0) - 0.0067;
    float top = max(v_col.r, max(v_col.g, v_col.b));
    o = vec4(mix(v_col, vec3(top), 0.45) * core * 1.35 + v_col * halo * 0.5, 0.0);
}"""
        /** How much of the wall's height its top and bottom edges fade over. */
        const val FEATHER = 0.06
        /** The soft level picture's size: a light's edge fades over a few per cent of the picture. */
        const val LV_W = 128
        const val LV_H = 72
        /** The Moon: over the church (the back wall, pi) and a little to the right; its radius in plate widths. */
        const val MOON_AZ = PI + 0.19
        const val MOON_R = 0.016
        /** Where the New Year's sign hangs on the front plate (the sky left of the tree, over the square). */
        const val SIGN_U = 0.428
        const val SIGN_V = 0.125
        /** The New Year's banner across the left wall's street (its plate: between the houses, over the light strings). */
        const val STREET_SIGN_U = 0.49
        const val STREET_SIGN_V = 0.33

        /**
         * A burst's stars, from nothing but the shell's number and its age: star i leaves the centre in its own
         * direction on a sphere, slows in the air, sinks, and is drawn STAR_TRAIL times along the way it came (its tail:
         * short for a peony, long and glittering for a willow). u_t.w is Fireworks.Kind's ordinal.
         */
        const val VS_STAR = """#version 300 es
precision highp float;
precision highp int;
uniform vec4 u_c;   // the burst on the picture (x, y: 0..1, y down), its radius (picture widths), the picture's w / h
uniform vec4 u_t;   // seconds since the burst, the stars' life, the shell's number, its kind
uniform vec4 u_a;   // its colour, crackling (1)
uniform vec4 u_b;   // its second colour, a pixel's size here
uniform highp float u_mode;
out vec4 v_c;
const int TRAIL = 14;

float hs(float a, float b) { return fract(sin(a * 12.9898 + b * 78.233 + u_t.z * 0.731) * 43758.5453); }

void main() {
    // u_mode 0: the stars' heads, a point each. 1: their tails, TRAIL - 1 line segments each (dots along the way read
    // as dotted lines; a burning star draws a streak).
    int star = gl_VertexID; float k = 0.0;
    if (u_mode > 0.5) {
        int per = 2 * (TRAIL - 1);
        star = gl_VertexID / per;
        int r = gl_VertexID - star * per;
        k = float(r / 2 + (r - (r / 2) * 2));
    }
    float fs = float(star);
    float kind = u_t.w;
    float h1 = hs(fs, 1.0), h2 = hs(fs, 2.0), h3 = hs(fs, 3.0), h4 = hs(fs, 4.0);
    bool willow = kind > 0.5 && kind < 1.5, ring = kind > 1.5 && kind < 2.5, cross = kind > 2.5 && kind < 3.5;
    bool chrys = kind > 3.5 && kind < 4.5, palm = kind > 4.5 && kind < 5.5, strobe = kind > 5.5 && kind < 6.5, brocade = kind > 6.5;
    bool peony = kind < 0.5;

    // Its direction: a point of a sphere (seen from the side, so many stars sit near its rim).
    float z = h1 * 2.0 - 1.0, ph = 6.2832 * h2;
    vec3 d = vec3(sqrt(1.0 - z * z) * cos(ph), sqrt(1.0 - z * z) * sin(ph), z);
    float speed = 0.86 + 0.14 * h3;
    bool pistil = !ring && !palm && h4 < 0.16;                 // a small ball of the second colour inside
    if (pistil) speed *= 0.38;
    if (ring) {
        // A ring, tilted as it happens to be.
        float tilt = 0.25 + 0.6 * hs(0.0, 9.0), turn = 6.2832 * hs(0.0, 8.0);
        vec2 r = vec2(cos(ph), sin(ph) * tilt);
        d = vec3(r.x * cos(turn) - r.y * sin(turn), r.x * sin(turn) + r.y * cos(turn), 0.0);
        speed = 0.97 + 0.03 * h3;
    }
    if (palm) {
        // Seven arms, each a thick rope of stars of one direction, thrown up and out.
        float arm = floor(h1 * 7.0);
        float a2 = 6.2832 * (arm + 0.5 * hs(arm, 5.0)) / 7.0;
        d = normalize(vec3(cos(a2), sin(a2) * 0.7 - 0.45, 0.25 * (hs(arm, 6.0) - 0.5)) + 0.05 * (vec3(h2, h3, h4) - 0.5));
        speed = 0.45 + 0.6 * h3;
    }
    if (chrys || willow || brocade) speed = 0.62 + 0.38 * h3;
    if (strobe) speed = 0.5 + 0.5 * h3;

    float drag = willow || brocade ? 1.35 : (palm ? 1.7 : 2.6);
    float grav = willow || brocade ? 0.034 : (strobe ? 0.010 : 0.016);
    float gap = peony || ring ? 0.012 : (chrys || cross ? 0.032 : (palm ? 0.040 : (strobe ? 0.006 : 0.085)));
    float tt = max(u_t.x - k * gap, 0.0);
    float life = u_t.y * (0.72 + 0.28 * h4);
    float reach = (1.0 - exp(-drag * tt)) / (1.0 - exp(-drag * 1.1));
    vec2 p = d.xy * speed * u_c.z * reach;
    // A crossette: each star breaks in four, crosswise, a third of the way through its life.
    if (cross) {
        float tc = 0.34 * u_t.y;
        float q = mod(fs, 4.0);
        vec2 cd = vec2(q < 1.5 ? 1.0 : -1.0, mod(q, 2.0) < 0.5 ? 1.0 : -1.0) * 0.7071;
        float base = floor(fs / 4.0);
        float zz = hs(base, 1.0) * 2.0 - 1.0, pp = 6.2832 * hs(base, 2.0);
        vec2 d0 = vec2(sqrt(1.0 - zz * zz) * cos(pp), sqrt(1.0 - zz * zz) * sin(pp));
        float r0 = (1.0 - exp(-drag * min(tt, tc))) / (1.0 - exp(-drag * 1.1));
        float after = max(tt - tc, 0.0);
        p = d0 * 0.9 * u_c.z * (r0 + 0.25 * (1.0 - exp(-drag * after)))
            + cd * u_c.z * 0.30 * (1.0 - exp(-3.2 * after));
    }
    p.y += grav * u_c.z * 12.0 * tt * tt * (0.8 + 0.4 * h3);        // sinking (y is down)
    p.x += 0.012 * u_c.z * 12.0 * tt * (hs(0.0, 3.0) - 0.5);          // the night's air moves it a little
    vec2 pos = u_c.xy + vec2(p.x, p.y * u_c.w);

    float age = clamp(tt / life, 0.0, 1.0);
    float head = 1.0 - k / float(TRAIL);
    float a = (1.0 - smoothstep(0.5, 1.0, age)) * head * head * (u_mode > 0.5 ? 0.55 : 1.0);
    if (tt <= 0.0 && k > 0.5) a = 0.0;
    // Colours: its own; the pistil the second; a colour change two thirds through for some shells.
    vec3 col = pistil ? u_b.rgb : u_a.rgb;
    if (hs(0.0, 7.0) < 0.4 && !pistil && !willow && !brocade) col = mix(col, u_b.rgb, smoothstep(0.42, 0.55, age));
    if (willow || brocade) col = vec3(1.0, 0.70, 0.28);
    if (strobe) col = vec3(0.95, 0.97, 1.0);
    if (palm) col = mix(vec3(1.0, 0.72, 0.30), col, 0.35);
    // White hot at its head, cooling to ember along its tail and at its end.
    col = mix(col, vec3(1.0, 0.96, 0.9), 0.55 * head * head * (1.0 - age));
    col = mix(col, col * vec3(1.0, 0.55, 0.25), smoothstep(0.55, 1.0, age) * 0.7 + 0.4 * (1.0 - head));
    // Glitter: a willow's and a brocade's tails sparkle; a strobe's stars blink; a crackling shell spits at its end.
    float tick = floor(u_t.x * 24.0);
    if (willow || brocade || palm) a *= 0.35 + 1.5 * step(0.62, hs(fs * 3.1 + k, tick));
    if (strobe) a = step(0.2, tt) * (1.0 - smoothstep(0.75, 1.0, age)) * step(0.72, hs(fs, floor(u_t.x * 11.0 + h2 * 5.0))) * step(k, 0.5) * 1.6;
    if (u_a.w > 0.5 && age > 0.55) a *= 0.2 + 2.2 * step(0.7, hs(fs + k, tick));
    if (brocade) a *= 1.25;

    float size = (palm ? 5.6 : (strobe ? 5.0 : 4.2)) * (0.5 + 0.5 * head) * u_b.w;
    gl_Position = vec4(pos.x * 2.0 - 1.0, 1.0 - pos.y * 2.0, 0.0, 1.0);
    gl_PointSize = max(size, 1.0);
    // Smaller than a pixel: dimmer instead.
    v_c = vec4(col, 1.0) * a * (u_mode > 0.5 ? 1.0 : min(size, 1.0) * 2.3);
}"""

        const val FS_STAR = """#version 300 es
precision mediump float;
in vec4 v_c;
uniform highp float u_mode;
out vec4 o;
void main() {
    if (u_mode > 0.5) { o = vec4(v_c.rgb, 0.0); return; }
    vec2 c = gl_PointCoord * 2.0 - 1.0;
    float r = dot(c, c);
    o = vec4(v_c.rgb * (exp(-r * 5.0) + 0.22 * exp(-r * 1.3)), 0.0);
}"""

        const val VS_SPARK = """#version 300 es
layout(location = 0) in vec3 a_p;
layout(location = 1) in vec4 a_c;
out vec4 v_c;
out float v_big;
void main() {
    gl_Position = vec4(a_p.xy, 0.0, 1.0);
    gl_PointSize = a_p.z;
    v_big = step(24.0, a_p.z);
    v_c = a_c;
}"""

        /** A spark: a hot core and a small halo; a big point is the burst's soft bloom. Premultiplied, additive. */
        const val FS_SPARK = """#version 300 es
precision mediump float;
in vec4 v_c;
in float v_big;
out vec4 o;
void main() {
    vec2 c = gl_PointCoord * 2.0 - 1.0;
    float r = dot(c, c);
    if (r > 1.0) discard;
    float core = exp(-r * 7.0) * 1.5;
    float halo = exp(-r * 2.0) * 0.45;
    float bloom = exp(-r * 3.5) * 0.6;
    float k = mix(core + halo, bloom, v_big);
    vec3 col = mix(v_c.rgb, vec3(1.0), core * 0.55 * (1.0 - v_big));
    o = vec4(col * k * v_c.a, 0.0);
}"""

        const val VS_SPRITE = """#version 300 es
uniform vec4 u_rect;   // x0, y0, x1, y1 in the picture, 0..1, y down
uniform vec4 u_frame;  // u0, v0, du, dv of the frame in the sheet
uniform float u_flip;
uniform float u_mode;  // 0 the figure, 1 its contact shadow, 2 its reflection (upside down)
uniform vec4 u_turn;   // pivot x, y (picture), angle (radians, + = clockwise on the wall), picture h / w
out vec2 v_uv;
out vec2 v_loc;
out vec2 v_pic;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    vec2 p = mix(u_rect.xy, u_rect.zw, vec2(c.x, 1.0 - c.y));
    float fx = mix(c.x, 1.0 - c.x, u_flip);
    float fy = u_mode > 1.5 ? c.y : 1.0 - c.y;
    v_uv = u_frame.xy + vec2(fx, fy) * u_frame.zw;
    v_loc = vec2(c.x, 1.0 - c.y);
    if (u_turn.z != 0.0) {
        // Turn in square units (x as is, y scaled by h / w), then back.
        vec2 q = p - u_turn.xy;
        q.y *= u_turn.w;
        float cs = cos(u_turn.z), sn = sin(u_turn.z);
        q = vec2(cs * q.x - sn * q.y, sn * q.x + cs * q.y);
        q.y /= u_turn.w;
        p = u_turn.xy + q;
    }
    v_pic = p;
    gl_Position = vec4(p.x * 2.0 - 1.0, 1.0 - p.y * 2.0, 0.0, 1.0);
}"""

        const val FS_SPRITE = """#version 300 es
precision mediump float;
in vec2 v_uv;
in vec2 v_loc;
in vec2 v_pic;
uniform sampler2D u_tex;
uniform sampler2D u_dep;
uniform sampler2D u_amb;   // the lit plate: the light where the figure stands
uniform float u_alpha;
uniform float u_tint;
uniform highp float u_mode;  // shared with the vertex shader: same precision
uniform float u_depOn;
uniform vec4 u_map;    // picture -> plate uv
uniform vec4 u_reg;    // the depth texture's region of the plate
uniform vec2 u_feet;   // plate uv of the feet
out vec4 o;
void main() {
    float seen = 1.0;
    vec3 light = vec3(1.0);
    if (u_depOn > 0.5) {
        vec2 puv = vec2(u_map.x + v_pic.x * u_map.y, u_map.z + v_pic.y * u_map.w);
        vec2 tuv = (puv - u_reg.xy) / u_reg.zw;
        float d = texture(u_dep, tuv).r;
        float d0 = texture(u_dep, (u_feet + vec2(0.0, 0.004) - u_reg.xy) / u_reg.zw).r;
        seen = 1.0 - smoothstep(d0 + 0.02, d0 + 0.06, d);
        // Lit like the place they stand in: the painting's light round them, much blurred (its colour and strength).
        vec3 amb = texture(u_amb, tuv, 5.0).rgb;
        float l = dot(amb, vec3(0.3, 0.59, 0.11));
        vec3 hue = amb / max(l, 0.04);
        light = mix(vec3(1.0), hue, 0.45) * clamp(l / 0.30, 0.55, 1.4);
    }
    if (u_mode > 0.5 && u_mode < 1.5) {
        vec2 c = v_loc * 2.0 - 1.0;
        float a = exp(-dot(c, c) * 3.0) * (1.0 - smoothstep(0.7, 1.0, dot(c, c))) * u_alpha * seen;
        o = vec4(0.0, 0.0, 0.0, a);
        return;
    }
    // Android uploads bitmaps premultiplied.
    vec4 c = texture(u_tex, v_uv, u_mode > 1.5 ? 1.5 : 0.0);
    float k = u_alpha * seen;
    if (u_mode > 1.5) { float f = 1.0 - v_loc.y; k *= f * f; }
    o = vec4(c.rgb * light * u_tint * k, c.a * k);
}"""

        /** The wall's soft top and bottom: a multiplier, 1 inside, easing to 0 at the edge ([feather]). */
        const val FS_FEATHER = """#version 300 es
precision mediump float;
in vec2 v_p;
uniform vec3 u_band;   // top band, bottom band (picture heights; 0 = none)
out vec4 o;
void main() {
    float k = 1.0;
    if (u_band.x > 0.0) k *= smoothstep(0.0, 1.0, v_p.y / u_band.x);
    if (u_band.y > 0.0) k *= smoothstep(0.0, 1.0, (1.0 - v_p.y) / u_band.y);
    o = vec4(k, k, k, 1.0);
}"""

        /** The level picture: each texel the mean of the lights' levels over a 3 x 3 patch round it. */
        const val FS_LEVEL = """#version 300 es
precision highp float;
in vec2 v_p;
uniform sampler2D u_ids, u_tab;
uniform vec4 u_map;
uniform vec4 u_reg;
uniform vec2 u_px;
out vec4 o;
float lv(vec2 p) {
    vec2 uv = vec2(u_map.x + p.x * u_map.y, u_map.z + p.y * u_map.w);
    float id = texture(u_ids, (uv - u_reg.xy) / u_reg.zw).r * 255.0;
    return texture(u_tab, vec2((floor(id + 0.5) + 0.5) / 256.0, 0.5)).r;
}
void main() {
    float s = 0.0;
    for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) s += lv(v_p + vec2(float(i), float(j)) * u_px);
    o = vec4(s / 9.0, 0.0, 0.0, 1.0);
}"""

        const val VS_FULL = """#version 300 es
out vec2 v_p;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    v_p = vec2(c.x, 1.0 - c.y);
    gl_Position = vec4(c * 2.0 - 1.0, 0.0, 1.0);
}"""

        /** The kept plate onto the wall: a copy, or a cross-fade from one kept picture to the next. */
        const val FS_BLIT = """#version 300 es
precision mediump float;
in highp vec2 v_p;
uniform sampler2D u_cache, u_next;
uniform float u_f;   // below 1: on the way from u_cache to u_next
out vec4 o;
void main() {
    highp vec2 q = vec2(v_p.x, 1.0 - v_p.y);
    o = texture(u_cache, q);
    if (u_f < 1.0) o = mix(o, texture(u_next, q), u_f);
}"""

        /**
         * What the bulbs throw on the needles, the walls, the snow: the painted glow x their colour and brightness now
         * round here (the tint picture: sums of colour x weight and of weight). Added, inside the plate's glow boxes.
         */
        const val FS_GLOW = """#version 300 es
precision mediump float;
in highp vec2 v_p;
uniform sampler2D u_glow;
uniform sampler2D u_tint;
uniform highp vec4 u_map;
uniform highp vec4 u_reg;
uniform highp vec3 u_glowOn;  // 1 the glow as painted, 2 x the bulbs' tint; 1 / the target's size (px)
uniform highp vec4 u_kf;      // the swap's front, out of the dark (0..1)
out vec4 o;
void main() {
    highp vec2 uv = vec2(u_map.x + v_p.x * u_map.y, u_map.z + v_p.y * u_map.w);
    vec3 g = texture(u_glow, (uv - u_reg.xy) / u_reg.zw).rgb;
    if (u_glowOn.x > 1.5) g *= texture(u_tint, gl_FragCoord.xy * u_glowOn.yz).rgb * 6.0;
    float k = (1.0 - smoothstep(u_kf.x - 0.12, u_kf.x + 0.12, v_p.x)) * u_kf.y * smoothstep(0.0, 0.035, uv.x) * smoothstep(1.0, 0.965, uv.x);
    o = vec4(g * k, 0.0);
}"""

        /** The bulbs' tint (sums of colour x weight and of weight) as colour x brightness / 6, for [FS_GLOW]. */
        const val FS_TINT_RES = """#version 300 es
precision highp float;
in vec2 v_p;
uniform sampler2D u_tint;
out vec4 o;
void main() {
    vec4 t = texture(u_tint, vec2(v_p.x, 1.0 - v_p.y));
    vec3 c = min(t.rgb / max(t.a, 0.0004), vec3(6.0));
    // Far from every bulb (the snow round a tree) the light of many colours is nearly white: less of its colour there
    // (New Year's tree left the snow violet).
    float l = dot(c, vec3(0.3, 0.5, 0.2));
    c = mix(vec3(l), c, mix(0.12, 1.0, smoothstep(0.3, 2.5, t.a)));
    o = vec4(c / 6.0, 1.0);
}"""

        /**
         * Under a fire: the painted flame (which cannot move) put out, softly, inside its box. The fire itself is a
         * flipbook of photographed flames drawn over it (a figure of kind "fire": owner 2026-12-09, of the photograph
         * made to sway and then of a flame made of noise, "the fire is still bad").
         */
        const val FS_FLAME = """#version 300 es
precision mediump float;
in highp vec2 v_p;
uniform highp vec4 u_box;     // the flame on the wall: x0, y0, x1, y1 (0..1, y down)
uniform highp vec4 u_rect;
uniform highp vec4 u_kf;      // the swap's front, out of the dark
out vec4 o;
void main() {
    highp vec2 q = (v_p - u_box.xy) / (u_box.zw - u_box.xy);
    // An oval, soft all round (a box of darkness behind the fire showed).
    highp vec2 e = (q - vec2(0.5, 0.52)) / vec2(0.46, 0.50);
    float m = 1.0 - smoothstep(0.35, 1.0, dot(e, e));
    float k = (1.0 - smoothstep(u_kf.x - 0.12, u_kf.x + 0.12, v_p.x)) * step(0.999, u_kf.y);
    o = vec4(0.0, 0.0, 0.0, 0.62 * m * k);
}"""

        /** The ice's sheen: the plate's own reflections on it, a little more and a little less, in long low drifting streaks. */
        const val FS_ICE = """#version 300 es
precision highp float;
in vec2 v_p;
uniform sampler2D u_cache, u_ids;
uniform vec4 u_map, u_reg;
uniform vec4 u_kf;      // the swap's front, out of the dark, the time
out vec4 o;
void main() {
    vec2 uv = vec2(u_map.x + v_p.x * u_map.y, u_map.z + v_p.y * u_map.w);
    float ice = texture(u_ids, (uv - u_reg.xy) / u_reg.zw).b;
    if (ice < 0.02) { o = vec4(0.0); return; }
    float t = u_kf.z;
    // Streaks: long across, thin up and down (the pond lies flat), two sets drifting against each other.
    float a = sin(uv.x * 23.0 + sin(uv.y * 34.0 + t * 0.23) * 1.3 + t * 0.19);
    float b = sin(uv.x * 9.0 - t * 0.13 + uv.y * 55.0 + sin(uv.x * 31.0 + t * 0.09) * 0.8);
    float sheen = 0.5 + 0.25 * a + 0.25 * b;
    sheen = sheen * sheen;
    vec3 c = texture(u_cache, vec2(v_p.x, 1.0 - v_p.y)).rgb;
    float k = (1.0 - smoothstep(u_kf.x - 0.12, u_kf.x + 0.12, v_p.x)) * u_kf.y;
    // The reflections breathe with it; a breath of cold sky light where the sheen is strongest.
    o = vec4((c * 0.42 * sheen + vec3(0.008, 0.013, 0.022) * smoothstep(0.5, 1.0, sheen)) * ice * k, 0.0);
}"""

        /** The snow's glints: points on the lying snow (picked from the plate's snow mask), each flashing now and then. */
        const val VS_GLINT = """#version 300 es
precision highp float;
layout(location = 0) in vec3 a_g;   // u, v (plate), its own random value
uniform vec4 u_map;
uniform vec4 u_kf;      // the swap's front, out of the dark, the time, a glint's size (px)
uniform sampler2D u_cache;
out float v_a;
void main() {
    vec2 p = vec2((a_g.x - u_map.x) / u_map.y, (a_g.y - u_map.z) / u_map.w);
    float h = a_g.z;
    // Now and then, and slowly (owner 2026-12-08: "glittering on the snow is too intense"): each a soft catch of light.
    float glint = pow(max(0.0, sin(u_kf.z * (0.25 + 0.5 * fract(h * 91.7)) + h * 60.0)), 40.0);
    float k = (1.0 - smoothstep(u_kf.x - 0.12, u_kf.x + 0.12, p.x)) * u_kf.y;
    v_a = 0.0;
    gl_PointSize = u_kf.w;
    gl_Position = vec4(4.0, 4.0, 4.0, 1.0);
    if (glint * k > 0.02 && p.x > 0.0 && p.x < 1.0 && p.y > 0.0 && p.y < 1.0) {
        // Brighter under the lamps than in the moonlight.
        float lit = dot(textureLod(u_cache, vec2(p.x, 1.0 - p.y), 0.0).rgb, vec3(0.3, 0.5, 0.2));
        v_a = glint * k * (0.25 + 0.75 * smoothstep(0.12, 0.45, lit)) * 0.5;
        gl_Position = vec4(p.x * 2.0 - 1.0, 1.0 - p.y * 2.0, 0.0, 1.0);
    }
}"""

        const val FS_GLINT = """#version 300 es
precision mediump float;
in float v_a;
out vec4 o;
void main() {
    vec2 c = gl_PointCoord * 2.0 - 1.0;
    float r2 = dot(c, c);
    o = vec4(vec3(0.85, 0.92, 1.0) * v_a * (1.0 - smoothstep(0.25, 1.0, r2)), 0.0);
}"""

        /**
         * The plate: colour (moonlight only) + each light group's light x its level in the table. Premultiplied
         * output; the sky is transparent (the colour's alpha), so the stars drawn before show through. Drawn into
         * the kept picture ([plateKept]), not onto the wall.
         */
        const val FS_PLATE = """#version 300 es
precision highp float;
in vec2 v_p;
uniform sampler2D u_prev, u_prevLit, u_col, u_lit, u_ids, u_tab, u_level;
uniform float u_levelOn, u_advent;
uniform vec4 u_map;
uniform vec4 u_reg;
uniform float u_full, u_swap, u_fade, u_glob, u_time, u_haveIds, u_prevSharp, u_prevOn;
uniform vec4 u_sil[3];  // someone behind a window's curtain: the window's box (u0, v0, u1, v1 of the plate), none = 0
uniform vec4 u_silp[3]; // where they are across it (0..1), how tall (1 a grown-up), how dark, the box's width / height
uniform vec4 u_tvBox;   // the window with a TV on
uniform vec4 u_tv;      // its light now (rgb, of the window's own light's brightness), how much (0 = no TV)
out vec4 o;

float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

void main() {
    vec2 uv = vec2(u_map.x + v_p.x * u_map.y, u_map.z + v_p.y * u_map.w);
    if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) { o = vec4(0.0); return; }
    float edge = smoothstep(0.0, 0.035, uv.x) * smoothstep(1.0, 0.965, uv.x);

    // The preview: small, so a little soft; its lights all at one level. Not read at all once the full plate
    // has taken over (a uniform branch: it was a third of the frame on a Mali-G31).
    vec3 prevRgb = vec3(0.0);
    float prevA = 0.0;
    if (u_prevOn > 0.5) {
        vec4 pc = texture(u_prev, uv, 0.6);
        vec3 pl = texture(u_prevLit, uv, 0.6).rgb;
        prevRgb = mix(pc.rgb, pl, u_glob);
        prevA = pc.a;
    }

    vec3 rgb = prevRgb;
    float a = prevA;
    if (u_full > 0.5) {
        vec2 r = (uv - u_reg.xy) / u_reg.zw;
        vec4 c = texture(u_col, r);
        vec3 l = texture(u_lit, r).rgb;
        float lv = u_glob;
        if (u_levelOn > 0.5) lv = texture(u_level, vec2(v_p.x, 1.0 - v_p.y)).r;
        vec3 full = mix(c.rgb, l, lv);
        // The light groups (red), the snow (green), the bulbs (blue): read once.
        vec4 idv = u_haveIds > 0.5 ? texture(u_ids, r) : vec4(0.0);
        // Someone passing behind a curtain: their soft shadow on it, on the window's light (not on the wall).
        vec3 addW = max(l - c.rgb, 0.0) * lv;
        for (int i = 0; i < 3; i++) {
            vec4 b = u_sil[i];
            if (b.z <= b.x) continue;
            vec2 q = (uv - b.xy) / (b.zw - b.xy);
            if (q.x < 0.0 || q.x > 1.0 || q.y < 0.0 || q.y > 1.0) continue;
            vec4 sp = u_silp[i];
            float dx = (q.x - sp.x) * sp.w;               // in the window's heights
            float yh = 1.0 - 0.55 * sp.y;                   // the head (a child's lower)
            float head = 1.0 - smoothstep(0.05, 0.13, length(vec2(dx, (q.y - yh) * 0.9)));
            float body = 1.0 - smoothstep(0.75, 1.3, length(vec2(dx / 0.21, (q.y - yh - 0.36) / 0.25)));
            float neck = (1.0 - smoothstep(0.03, 0.08, abs(dx))) * step(yh, q.y) * step(q.y, yh + 0.22);
            full -= addW * max(max(head, body), neck) * sp.z * 0.78;
        }
        // A TV on: the window's light takes its flicker and its blue.
        if (u_tv.w > 0.0) {
            vec2 q = (uv - u_tvBox.xy) / (u_tvBox.zw - u_tvBox.xy);
            float inb = smoothstep(0.0, 0.1, q.x) * smoothstep(1.0, 0.9, q.x) * smoothstep(0.0, 0.1, q.y) * smoothstep(1.0, 0.9, q.y);
            if (inb > 0.0) {
                // Only the glass (where the light comes from: bright lit, far brighter than unlit), not the frame, the
                // sill or the wall the box also holds (owner 2026-12-08: "very bad artefacts from the colors, in the windows").
                float wl = dot(l, vec3(0.3, 0.5, 0.2));
                float glass = smoothstep(0.30, 0.55, wl) * smoothstep(0.12, 0.28, wl - dot(c.rgb, vec3(0.3, 0.5, 0.2)));
                full += (dot(addW, vec3(0.3, 0.5, 0.2)) * u_tv.rgb - addW) * inb * u_tv.w * glass;
            }
        }
        if (u_advent > 0.5) {
            // An Advent window not opened yet: its panes (where the light is) stay dark.
            float id = idv.r * 255.0;
            float shut = texture(u_tab, vec2((floor(id + 0.5) + 0.5) / 256.0, 0.5)).g;
            // The panes are the light's source: very bright lit, far brighter than unlit (a lit wall is neither).
            float ll = dot(l, vec3(0.3, 0.5, 0.2));
            float pane = smoothstep(0.45, 0.70, ll) * smoothstep(0.20, 0.40, ll - dot(c.rgb, vec3(0.3, 0.5, 0.2)));
            full = mix(full, c.rgb * 0.6, shut * pane);
        }
        // The swap: a front runs across the picture behind a flurry; behind it the sharp plate.
        float k = 1.0 - smoothstep(u_swap - 0.12, u_swap + 0.12, v_p.x);
        rgb = mix(prevRgb, full, k);
        a = mix(prevA, c.a, k);
    }
    // Out of the dark: a cold night haze that clears.
    vec3 haze = vec3(0.010, 0.014, 0.026);
    rgb = mix(haze * a, rgb, u_fade);
    a *= edge * u_fade;
    rgb *= edge * u_fade;
    o = vec4(rgb, a);
}"""

        /**
         * Snowflakes as points. A flake's place is a hash of its number; it falls and drifts with the shared wind
         * (offsets wrapped on the CPU), sways, and swirls in a flurry. Flakes take the colour of the light behind
         * them: snow in front of a lit window glows warm.
         */
        const val VS_SNOW = """#version 300 es
precision highp float;
precision highp int;
uniform vec4 u_pic;   // strip x of the picture's left (pw), y of its top (pw, up), aspect h/w, width px
uniform vec4 u_lay;   // flakes per tile, size min, size max (px at 720p), alpha
uniform vec4 u_mov;   // fall, drift (pw/s), sway amplitude (pw), layer index
uniform vec2 u_off;   // fall offset (mod tile height), drift offset (mod tile width)
uniform uint u_seed;
uniform float u_flur[5];
uniform vec2 u_shake;  // the globe shaken: amplitude, seconds since
uniform float u_streak; // a blizzard's flakes drawn as streaks this much longer than wide (0 = round)
uniform float u_frac;
uniform float u_time;
uniform vec4 u_map;
uniform vec2 u_res;
uniform sampler2D u_lit, u_col, u_dep;
uniform vec4 u_reg;
uniform vec2 u_have;   // light level of the plate behind (0 = none yet), full plate present
uniform float u_occ;
out float v_a;
out float v_soft;
out vec3 v_col;

uint hash(uint x) {
    x ^= x >> 16; x *= 0x7feb352du; x ^= x >> 15; x *= 0x846ca68bu; x ^= x >> 16;
    return x;
}
float rnd(inout uint s) { s = hash(s); return float(s >> 8) / 16777216.0; }

const float TW = 1.0;
const float TH = 0.75;

void main() {
    uint n = uint(u_lay.x);
    uint id = uint(gl_VertexID);
    uint tile = id / n;
    uint k = id % n;
    uint s = hash(k * 2654435761u + u_seed * 97u + uint(u_mov.w) * 0x9e3779b9u);
    float r1 = rnd(s), r2 = rnd(s), r3 = rnd(s), r4 = rnd(s), r5 = rnd(s), r6 = rnd(s);

    // Sway: whole cycles in 600 s, so the wrapped clock never jumps.
    float w1 = 6.2831853 * float(120 + int(r3 * 180.0)) / 600.0;
    float sway = u_mov.z * (sin(u_time * w1 + r4 * 6.28) + 0.4 * sin(u_time * w1 * 2.3 + r5 * 6.28));

    float picX0 = u_pic.x;
    float picTop = u_pic.y;
    float asp = u_pic.z;
    // Horizontal: tiles from the one holding the picture's left edge.
    float xm = mod(r1 * TW + u_off.y + sway, TW);
    float tx = float(tile % 2u);
    float x = (floor(picX0 / TW) + tx) * TW + xm;
    // Vertical: falling (y up), tiles from the one holding the picture's bottom.
    float ym = mod(r2 * TH - u_off.x, TH);
    float ty = float(tile / 2u);
    float picBot = picTop - asp;
    float y = (floor(picBot / TH) + ty) * TH + ym;

    float px = (x - picX0);              // 0..1 across the picture
    // The flurry here (linear between the five samples): flakes swirl and more of them show.
    float fi = clamp(px, 0.0, 1.0) * 4.0;
    int i0 = int(floor(fi));
    int i1 = min(i0 + 1, 4);
    float f = mix(u_flur[min(i0, 4)], u_flur[i1], fract(fi));
    float swirl = f * 0.10 * (1.0 + float(u_mov.w)) * sin(u_time * (2.0 + r6 * 3.0) + r5 * 6.28);
    px += swirl;
    float py = (picTop - y + f * 0.05 * cos(u_time * (1.7 + r4 * 2.0) + r3 * 6.28)) / asp;   // 0..1 down
    // Shaken: each flake thrown its own way (mostly up), turning slowly round, then sinking back.
    if (u_shake.x > 0.001) {
        float ang = r3 * 6.2831853 + u_shake.y * (0.5 + r4) * (r5 > 0.5 ? 1.0 : -1.0);
        px += u_shake.x * 0.16 * cos(ang) * (0.4 + r1);
        py -= u_shake.x * (0.10 + 0.28 * r2) * (0.65 + 0.35 * sin(ang));
    }

    float visible = step(r6, u_frac + (1.0 - u_frac) * f);
    float size = mix(u_lay.y, u_lay.z, r5 * r5) * (u_res.y / 720.0);
    gl_PointSize = size * (1.0 + u_streak);
    v_soft = clamp((size - 6.0) / 10.0, 0.0, 1.0);
    // What is behind the flake, read here once a flake (it was three reads a pixel of every flake): the light the
    // lamps add there (snow before a window glows warm), and whether the plate hides it.
    vec3 col = vec3(0.80, 0.86, 0.95);
    float a = u_lay.w * (0.55 + 0.45 * r4) * visible;
    if (visible > 0.5 && (u_have.x > 0.0 || u_have.y > 0.0)) {
        vec2 rr = (vec2(u_map.x + px * u_map.y, u_map.z + py * u_map.w) - u_reg.xy) / u_reg.zw;
        if (rr.x >= 0.0 && rr.x <= 1.0 && rr.y >= 0.0 && rr.y <= 1.0) {
            vec3 l = max(textureLod(u_lit, rr, 3.0).rgb - textureLod(u_col, rr, 3.0).rgb, 0.0);
            col += l * 1.8 * u_have.x;
            if (u_have.y > 0.5 && u_occ < 1.5) a *= 1.0 - smoothstep(u_occ - 0.08, u_occ, textureLod(u_dep, rr, 0.0).r);
        }
    }
    v_col = col;
    v_a = a;
    gl_Position = visible > 0.5 ? vec4(px * 2.0 - 1.0, 1.0 - py * 2.0, 0.0, 1.0) : vec4(4.0, 4.0, 4.0, 1.0);
}"""

        const val FS_SNOW = """#version 300 es
precision mediump float;
in float v_a;
in float v_soft;
in vec3 v_col;
uniform mediump vec3 u_dir;    // streaks: the flakes' way across the picture (x, y down), how much longer than wide
out vec4 o;
void main() {
    vec2 c = gl_PointCoord * 2.0 - 1.0;
    float r = dot(c, c);
    if (u_dir.z > 0.0) {
        // Driven by the wind: an ellipse along the way it flies (a flake blurred by its speed).
        float along = dot(c, u_dir.xy);
        float across = dot(c, vec2(-u_dir.y, u_dir.x)) * (1.0 + u_dir.z);
        r = along * along + across * across;
    }
    // A crisp flake far away, a soft out-of-focus disc up close.
    float edge = mix(1.0 - smoothstep(0.55, 1.0, r), (1.0 - smoothstep(0.15, 1.0, r)) * 0.8, v_soft);
    if (edge <= 0.0) discard;
    float a = v_a * edge;
    o = vec4(v_col * a, a);
}"""
    }
}
