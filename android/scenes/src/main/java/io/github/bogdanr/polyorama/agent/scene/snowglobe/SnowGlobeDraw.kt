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
    private var table = 0
    private var featherProg = 0
    private var uFeather = 0
    // The lights' levels as a small soft picture (LV_W x LV_H): a light going on or off fades into its neighbours
    // instead of switching its whole patch of the painting with a hard edge.
    private var levelProg = 0
    private var levelTex = 0
    private var levelFbo = 0
    private var lMap = 0; private var lReg = 0; private var lPx = 0
    private var uLevel = 0; private var uAdvent = 0; private var uBulbs = 0; private var uBtime = 0
    private var uSil = 0; private var uSilP = 0; private var uTvBox = 0; private var uTv = 0
    private val tableBuf: ByteBuffer = ByteBuffer.allocateDirect(256 * 4).order(ByteOrder.nativeOrder())

    /** Which plate the textures are for ("<plate id>|<catalog id>"), and for the full one also the region. */
    private var prevKey = ""
    private var fullKey = ""
    @Volatile private var decoding = false
    private val done = ConcurrentLinkedQueue<Pair<String, Map<String, Bitmap>>>()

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
        uBulbs = glGetUniformLocation(plateProg, "u_bulbs"); uBtime = glGetUniformLocation(plateProg, "u_btime")
        uSil = glGetUniformLocation(plateProg, "u_sil"); uSilP = glGetUniformLocation(plateProg, "u_silp")
        uTvBox = glGetUniformLocation(plateProg, "u_tvBox"); uTv = glGetUniformLocation(plateProg, "u_tv")
        featherProg = Gl.program(VS_FULL, FS_FEATHER)
        uFeather = glGetUniformLocation(featherProg, "u_band")
        levelProg = Gl.program(VS_FULL, FS_LEVEL)
        lMap = glGetUniformLocation(levelProg, "u_map"); lReg = glGetUniformLocation(levelProg, "u_reg"); lPx = glGetUniformLocation(levelProg, "u_px")
        glUseProgram(levelProg)
        glUniform1i(glGetUniformLocation(levelProg, "u_ids"), 0); glUniform1i(glGetUniformLocation(levelProg, "u_tab"), 1)
        levelTex = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, levelTex)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, LV_W, LV_H, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        levelFbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
        glBindFramebuffer(GL_FRAMEBUFFER, levelFbo)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, levelTex, 0)
        Gl.bindTarget()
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
        prevCol = null; prevLit = null; fullCol = null; fullLit = null; fullDep = null; fullIds = null
        prevKey = ""; fullKey = ""
    }

    override fun stopped() {
        moonBody.release()
        overhead.stopped()
        if (levelFbo != 0) { glDeleteFramebuffers(1, intArrayOf(levelFbo), 0); levelFbo = 0 }
        if (levelTex != 0) { glDeleteTextures(1, intArrayOf(levelTex), 0); levelTex = 0 }
        free()
    }

    private fun free() {
        for (sh in sheets.values) glDeleteTextures(1, intArrayOf(sh.tex), 0)
        sheets.clear(); sheetJobs.clear()
        for (t in listOf(prevCol, prevLit, fullCol, fullLit, fullDep, fullIds)) if (t != null && t.id != 0) glDeleteTextures(1, intArrayOf(t.id), 0)
        prevCol = null; prevLit = null; fullCol = null; fullLit = null; fullDep = null; fullIds = null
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
    private fun decode(key: String, job: () -> Map<String, Bitmap>) {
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
        done.poll()?.let { (key, bmps) ->
            when {
                key.startsWith("p|") && key.removePrefix("p|") == "${plate.id}|$catId" -> {
                    prevCol?.let { glDeleteTextures(1, intArrayOf(it.id), 0) }; prevLit?.let { glDeleteTextures(1, intArrayOf(it.id), 0) }
                    prevCol = bmps["c"]?.let { Tex(upload(it), it.width, it.height) }
                    prevLit = bmps["l"]?.let { Tex(upload(it), it.width, it.height) }
                    prevKey = key.removePrefix("p|")
                }
                key.startsWith("f|") && key.removePrefix("f|").substringBeforeLast('|') == "${plate.id}|$catId" -> {
                    for (t in listOf(fullCol, fullLit, fullDep, fullIds)) t?.let { glDeleteTextures(1, intArrayOf(it.id), 0) }
                    val r = key.substringAfterLast('|').split(',').map { it.toFloat() }
                    // Decoded at about the wall's size: bilinear from the nearest mip is enough (half the reads of trilinear).
                    fun tex(b: Bitmap?, lin: Boolean) = b?.let { Tex(upload(it, lin, lin, trilinear = false), it.width, it.height, r[0], r[1], r[2], r[3]) }
                    fullCol = tex(bmps["c"], true); fullLit = tex(bmps["l"], true); fullDep = tex(bmps["d"], true); fullIds = tex(bmps["i"], false)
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
                out
            }
            return
        }
        val reg = region(m)
        val rk = reg.joinToString(",") { "%.4f".format(java.util.Locale.ROOT, it) }
        val fk = "$pk|$rk"
        if (fullKey.substringBeforeLast('|') != pk || (fullKey != fk && regionMoved(fullKey, reg))) {
            if (!store.has(plate.full)) return
            decode("f|$fk") {
                val out = HashMap<String, Bitmap>()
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
                out
            }
        }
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
     * The street's light installation (owner 2026-12-08: "gentle but more interesting patterns, like a real light
     * installation"): the string lights' bulbs (bulbs.py: ids' blue) run one program after another, every
     * [BULB_PROGRAM_S], fading from one to the next; every wall the same program at the same moment. The programs
     * ([FS_PLATE]'s pattern()): glow, a wave along the street, a two-way chase, twinkles, a cascade falling, breathing.
     * The New Year's run faster, and in colours.
     */
    private fun bulbProgram(seed: Long, tS: Double, occ: SnowGlobe.Occasion) {
        val slot = floor(tS / BULB_PROGRAM_S).toLong()
        fun raw(k: Long) = (Rnd.unit(seed, 5300, k) * BULB_PROGRAMS).toInt().coerceIn(0, BULB_PROGRAMS - 1)
        fun prog(k: Long) = raw(k).let { if (it == raw(k - 1)) (it + 1) % BULB_PROGRAMS else it }
        val into = tS - slot * BULB_PROGRAM_S
        val ny = occ == SnowGlobe.Occasion.NEW_YEAR
        val speed = if (ny) 1.5 else 1.0
        glUniform4f(uBulbs, prog(slot).toFloat(), prog(slot - 1).toFloat(), smooth(into / 5.0).toFloat(), if (ny) 1f else 0f)
        glUniform2f(uBtime, (into * speed).toFloat(), ((into + BULB_PROGRAM_S) * speed).toFloat())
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
        for (sh in shells) {
            if (tS < sh.launchS || tS > sh.burstS + sh.lifeS) continue
            if (!skyAt(plate, map, wh.side, sh.az, ((sh.el - 0.22) / 0.22).coerceIn(0.0, 1.0) * 0.8 + 0.15, tmp)) continue
            val bx = tmp[0]; val by = tmp[1]
            // Sizes in plate widths, turned into picture widths: the same firework is as big on every wall.
            val scale = tmp[2]
            if (tS < sh.burstS) {
                // The rising shell: a spark with a short fading tail, from below the rooftops.
                val p = (tS - sh.launchS) / (sh.burstS - sh.launchS)
                val e = 1 - (1 - p) * (1 - p)
                for (k in 0 until 6) {
                    val q = (e - k * 0.018).coerceAtLeast(0.0)
                    val y = by + (1 - q) * (plate.skyline * 1.2) / map.dv
                    spark(bx + 0.004 * kotlin.math.sin(q * 30.0), y, (7.0f - k * 0.8f) * px, 1f, 0.78f, 0.45f, 0.75f * (1 - k / 6f))
                }
                continue
            }
            val tau = tS - sh.burstS
            val life = sh.lifeS
            val col = io.github.bogdanr.polyorama.core.snowglobe.Fireworks.COLORS[sh.color]
            val col2 = io.github.bogdanr.polyorama.core.snowglobe.Fireworks.COLORS[sh.color2]
            val n = when (sh.kind) {
                io.github.bogdanr.polyorama.core.snowglobe.Fireworks.Kind.WILLOW -> 70
                io.github.bogdanr.polyorama.core.snowglobe.Fireworks.Kind.RING -> 56
                else -> 120
            }
            val radius = 0.085 * sh.size * scale
            // A short local bloom at the burst (not a full-screen flash).
            if (tau < 0.3) spark(bx, by, (300f * (1 - tau.toFloat() / 0.3f) * (scale / 2.4).toFloat() * sh.size.toFloat()) * px, col[0], col[1], col[2], 0.32f * (1 - tau.toFloat() / 0.3f))
            for (i in 0 until n) {
                val h1 = Rnd.unit(sh.id, 1, i.toLong())
                val h2 = Rnd.unit(sh.id, 2, i.toLong())
                val ang = if (sh.kind == io.github.bogdanr.polyorama.core.snowglobe.Fireworks.Kind.RING) 2 * PI * i / n else 2 * PI * h1
                // A sphere seen from the side: most stars near the rim, some in front.
                val rr = if (sh.kind == io.github.bogdanr.polyorama.core.snowglobe.Fireworks.Kind.RING) 1.0 else kotlin.math.sqrt(1 - h2 * h2 * 0.85)
                val drag = if (sh.kind == io.github.bogdanr.polyorama.core.snowglobe.Fireworks.Kind.WILLOW) 1.6 else 2.4
                val grav = if (sh.kind == io.github.bogdanr.polyorama.core.snowglobe.Fireworks.Kind.WILLOW) 0.16 else 0.08
                val trail = if (sh.kind == io.github.bogdanr.polyorama.core.snowglobe.Fireworks.Kind.WILLOW) 6 else 4
                for (k in 0 until trail) {
                    val tt = (tau - k * 0.045).coerceAtLeast(0.0)
                    val reach = (1 - kotlin.math.exp(-drag * tt)) / (1 - kotlin.math.exp(-drag * 1.2))
                    val x = bx + kotlin.math.cos(ang) * rr * radius * reach
                    val y = by + kotlin.math.sin(ang) * rr * radius * reach / asp + grav * scale * tt * tt / asp * 0.5
                    val fade = (1 - tau / life).coerceIn(0.0, 1.0)
                    val mixC = (tau / life).coerceIn(0.0, 1.0)
                    val c2 = if (sh.kind == io.github.bogdanr.polyorama.core.snowglobe.Fireworks.Kind.CROSSETTE && tau > 0.9) col2 else col
                    // Burning stars cool towards ember orange.
                    val r = (c2[0] * (1 - mixC * 0.3) + 0.3 * mixC).toFloat()
                    val g = (c2[1] * (1 - mixC * 0.55)).toFloat()
                    val b = (c2[2] * (1 - mixC * 0.8)).toFloat()
                    var a = (Math.pow(fade, 1.4) * (1 - k / trail.toDouble())).toFloat()
                    if (sh.crackle && tau > 0.8) a *= if (Rnd.unit(sh.id, 3, (tS * 30).toLong() * 131 + i) < 0.5) 1.6f else 0.2f
                    spark(x, y, (9.0f - k * 1.3f) * px * (0.7f + 0.3f * sh.size.toFloat()) * (scale / 2.4).toFloat().coerceIn(0.6f, 1.6f), r, g, b, a.coerceAtMost(1f))
                }
            }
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
        if (sparkN == 0) return
        sparkBuf.position(0)
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE)
        glUseProgram(sparkProg)
        glBindVertexArray(sparkVao)
        glBindBuffer(GL_ARRAY_BUFFER, sparkVbo)
        glBufferSubData(GL_ARRAY_BUFFER, 0, sparkN * 7 * 4, sparkBuf)
        glDrawArrays(GL_POINTS, 0, sparkN)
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
                        moment: SnowGlobe.Running?, tS: Double, show: Float, w: Int, h: Int) {
        if (plate.figures.isEmpty() || show <= 0.01f) return
        val pAr = plate.h.toDouble() / plate.w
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
                "carol" -> { if (f !== carol) continue; a *= carolA }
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
                drawSprite(vw.sheet, 0, x0, y0, x0 + wPic, y0 + hPic, vw.flip, va, 1f, 0, gr)
            }
            // Lantern and star halos.
            val g = sh.def.glow
            if (g.isNotEmpty()) {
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
            val pitchPlate = 0.0040 // a bulb's spacing, in plate widths
            // Just under the wall's top (the room sees only so much of the painting's sky).
            val v = max(SIGN_V, map.wallTopV + 0.085)
            val cx = (SIGN_U - map.u0) / map.du
            val cy = (v - map.v0) / map.dv
            bulbSign(text, cx, cy, pitchPlate / map.du, show, tS, w, h, 0.85)
        }
        if (plate != null && map != null && wh.side == SnowGlobe.Side.LEFT && !(since > -SnowGlobe.COUNTDOWN_S && since < 10)) {
            // A banner of bulbs hung across the street, between the houses, over the strings of lights: the wish.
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
            val others = cat.plates.filter { it.occasion == occ.key && it.id != plate.id }.map { it.preview }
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
        val havePrev = prevCol != null && prevKey == "${plate?.id}|${cat.id}"
        val haveFull = fullCol != null && fullKey.startsWith("${plate?.id}|${cat.id}|")
        if (havePrev && prevAt < 0) prevAt = tS
        if (haveFull && fullAt < 0) fullAt = if (prevAt < 0) { prevAt = tS - 0.001; tS } else max(tS, prevAt + MIST_S)
        if (!havePrev && haveFull && prevAt < 0) prevAt = tS
        val fade = if (prevAt < 0) 0.0 else smooth((tS - prevAt) / MIST_S)
        val wake = if (prevAt < 0) 0.0 else ((tS - prevAt - MIST_S * 0.6) / WAKE_S).coerceIn(0.0, 1.2)
        val swap = if (fullAt < 0) -1.0 else (tS - fullAt) / SWAP_S

        // 1. The sky: stars (behind the plate; the plate's sky is transparent).
        Gl.bindTarget()
        val leftPx = ((s.x0) * 1280.0).toFloat()
        stars.draw(leftPx, 0.45f, 0f, (-wh.rise * 1280.0).toFloat(), 0f, 0f, 0f, ZERO3, 0.7f)
        // The Moon, tonight's, high over the church (behind the village, like the stars).
        if (plate != null && map != null) moon(plate, map, wh.side, epochMs, w, h, 1f)
        // Fireworks and shooting stars, behind the village (the plate's sky is transparent).
        sky(s, tS, wh, asp, w, h, occ, moment, epochMs, tz, plate, map, cued)

        // 2. The plate.
        val closed = plate?.let { SnowGlobe.adventShut(it.advent, epochMs, tz) } ?: emptySet()
        // The life behind the windows this picture shows (WindowLife): someone passing, a TV, a room going dark.
        val life = if (plate != null && map != null)
            io.github.bogdanr.polyorama.core.snowglobe.WindowLife.now(s.seed, plate.id, plate.windows, tS, map.u0, map.u0 + map.du, closed,
                occ == SnowGlobe.Occasion.NEW_YEAR)
        else io.github.bogdanr.polyorama.core.snowglobe.WindowLife.NONE
        val glob = lights(s.seed, tS, wake, moment, wh.side.ordinal, closed, cued, life.dim)
        var drawn = 1
        val levels = map != null && haveFull && fullIds != null && levelFbo != 0
        if (levels && map != null) {
            // The soft level picture: every light's level, averaged round each texel (the ids are nearest).
            val fi = fullIds!!
            glBindFramebuffer(GL_FRAMEBUFFER, levelFbo)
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
            Gl.bindTarget()
            glViewport(0, 0, w, h)
        }
        if (map != null && (havePrev || haveFull)) {
            glEnable(GL_BLEND)
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
            glUseProgram(plateProg)
            glUniform1f(uLevel, if (levels) 1f else 0f)
            glUniform1f(uAdvent, if (closed.isNotEmpty()) 1f else 0f)
            glActiveTexture(GL_TEXTURE6); glBindTexture(GL_TEXTURE_2D, levelTex)
            glUniform4f(uMap, map.u0.toFloat(), map.du.toFloat(), map.v0.toFloat(), map.dv.toFloat())
            val fc = fullCol
            if (fc != null && haveFull) glUniform4f(uReg, fc.u0, fc.v0, fc.u1 - fc.u0, fc.v1 - fc.v0) else glUniform4f(uReg, 0f, 0f, 1f, 1f)
            glUniform1f(uFull, if (haveFull) 1f else 0f)
            // Before the swap the preview, after it the full plate; with no preview at all, the full plate at once.
            glUniform1f(uSwap, if (!havePrev) 2f else (swap * 1.4 - 0.2).coerceIn(-0.5, 1.6).toFloat())
            glUniform1f(uFade, fade.toFloat())
            glUniform1f(uGlob, glob)
            glUniform1f(uTime, (tS % 600.0).toFloat())
            glUniform1f(uHaveIds, if (fullIds != null && haveFull) 1f else 0f)
            bulbProgram(s.seed, tS, occ)
            windowLife(life, plate)
            glUniform1f(uPrevSharp, 0f)
            // Once the swap has crossed the whole picture the preview is never seen again.
            glUniform1f(uPrevOn, if (havePrev && (!haveFull || swap < 1.15)) 1f else 0f)
            bind(0, prevCol); bind(1, prevLit); bind(2, fullCol); bind(3, fullLit); bind(4, fullIds)
            glActiveTexture(GL_TEXTURE5); glBindTexture(GL_TEXTURE_2D, table)
            glBindVertexArray(vao)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            drawn++
        }

        // The people of this side, on the painting (with it as it comes out of the dark).
        if (plate != null && map != null) figures(store, cat, plate, map, occ, moment, tS, (fade * glob).toFloat(), w, h)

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
        feather(wh, asp)
        glDisable(GL_BLEND)
        wantFps = 30
        return drawn
    }

    /**
     * The wall's top and bottom fade out (owner 2026-12-08: "feather the top and bottom edge a little bit"): only
     * where this picture is the wall's edge (between the back wall's two rows the pictures meet), the last
     * [FEATHER] of the wall's height, over everything drawn.
     */
    private fun feather(wh: Where, asp: Double) {
        val top = wh.rise + asp / 2 >= wh.wallH / 2 - 0.01
        val bottom = wh.rise - asp / 2 <= -wh.wallH / 2 + 0.01
        if (!top && !bottom) return
        val band = (FEATHER * wh.wallH / asp).toFloat() // picture heights
        glEnable(GL_BLEND)
        glBlendFunc(GL_ZERO, GL_SRC_COLOR)
        glUseProgram(featherProg)
        glUniform3f(uFeather, if (top) band else 0f, if (bottom) band else 0f, 0f)
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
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
        const val BULB_PROGRAM_S = 80.0
        const val BULB_PROGRAMS = 6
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

        /**
         * The plate: colour (moonlight only) + each light group's light x its level in the table. Premultiplied
         * output; the sky is transparent (the colour's alpha), so the stars drawn before show through.
         */
        const val FS_PLATE = """#version 300 es
precision highp float;
in vec2 v_p;
uniform sampler2D u_prev, u_prevLit, u_col, u_lit, u_ids, u_tab, u_level;
uniform float u_levelOn, u_advent;
uniform vec4 u_map;
uniform vec4 u_reg;
uniform float u_full, u_swap, u_fade, u_glob, u_time, u_haveIds, u_prevSharp, u_prevOn;
uniform vec4 u_bulbs;  // the bulbs' program now, the one before, how far from that one to this (0..1), New Year (1)
uniform vec2 u_btime;  // seconds into the program now, into the one before (the New Year's faster)
uniform vec4 u_sil[3];  // someone behind a window's curtain: the window's box (u0, v0, u1, v1 of the plate), none = 0
uniform vec4 u_silp[3]; // where they are across it (0..1), how tall (1 a grown-up), how dark, the box's width / height
uniform vec4 u_tvBox;   // the window with a TV on
uniform vec4 u_tv;      // its light now (rgb, of the window's own light's brightness), how much (0 = no TV)
out vec4 o;

// A bulb's brightness in a program: [h] its own random value, [p] where it is on the plate, [t] seconds in.
float pattern(float prog, float h, vec2 p, float t) {
    if (prog < 0.5) return 0.93 + 0.07 * sin(t * (0.7 + 1.1 * h) + h * 40.0);                   // glow
    if (prog < 1.5) { float c = 0.5 + 0.5 * cos(6.2832 * (p.x * 1.6 - t / 7.0)); return 0.45 + 0.8 * c * c * c; } // wave along
    if (prog < 2.5) {                                                                             // chase: every other bulb
        float ph = step(0.5, fract(h * 7.13));
        return 0.45 + 0.6 * (0.5 + 0.5 * sin(6.2832 * t / 2.8 + ph * 3.1416));
    }
    if (prog < 3.5) return 0.62 + 0.95 * pow(max(0.0, sin(t * (0.5 + 1.0 * h) + h * 97.0)), 28.0); // twinkle
    if (prog < 4.5) { float c = 0.5 + 0.5 * cos(6.2832 * (p.y * 2.5 - t / 3.2)); return 0.4 + 0.75 * c * c * c * c; } // cascade
    return 0.6 + 0.42 * (0.5 + 0.5 * sin(6.2832 * t / 5.5 + h * 0.6));                         // breathe
}

// The New Year's bulbs: each its colour, all stepping on to the next every 6 s (a 2 s fade).
vec3 hue(float i) {
    if (i < 0.5) return vec3(1.55, 0.32, 0.28);
    if (i < 1.5) return vec3(0.35, 1.40, 0.45);
    if (i < 2.5) return vec3(1.35, 1.05, 0.40);
    if (i < 3.5) return vec3(0.45, 0.70, 2.10);
    return vec3(1.50, 0.40, 1.35);
}
vec3 newYearColour(float h, float t) {
    float k = floor(h * 5.0) + floor(t / 6.0);
    float f = smoothstep(0.0, 1.0, fract(t / 6.0) * 3.0);
    return mix(hue(mod(k, 5.0)), hue(mod(k + 1.0, 5.0)), f);
}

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
        if (idv.b > 0.0) {
            // A string light's bulb and its glow: the installation's program on the light it adds.
            float bp = mix(pattern(u_bulbs.y, idv.b, uv, u_btime.y), pattern(u_bulbs.x, idv.b, uv, u_btime.x), u_bulbs.z);
            vec3 add = max(l - c.rgb, 0.0) * lv;
            vec3 now = add * bp;
            if (u_bulbs.w > 0.5) now = dot(add, vec3(0.3, 0.5, 0.2)) * bp * newYearColour(idv.b, u_btime.x);
            full += now - add;
        }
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
            if (inb > 0.0) full += (dot(addW, vec3(0.3, 0.5, 0.2)) * u_tv.rgb - addW) * inb * u_tv.w;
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
        // Snow catches the light: a few glints that come and go, only where snow lies (the ground, the roofs: the
        // plate's snow mask, ids' green), brighter under the lamps than in the moonlight.
        vec2 cell = floor(gl_FragCoord.xy / 3.0);
        float hsh = hash12(cell);
        if (hsh > 0.986 && u_haveIds > 0.5) {
            float snowM = idv.g;
            float glint = pow(max(0.0, sin(u_time * (0.6 + 1.7 * fract(hsh * 91.7)) + hsh * 60.0)), 24.0);
            float lit = dot(l, vec3(0.3, 0.5, 0.2)) * lv;
            full += vec3(0.85, 0.92, 1.0) * glint * snowM * (0.35 + 0.65 * smoothstep(0.12, 0.45, lit)) * 0.85;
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
out float v_a;
out float v_soft;
out vec2 v_uv;
out vec2 v_pic;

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
    v_pic = vec2(px, py);
    v_uv = vec2(u_map.x + px * u_map.y, u_map.z + py * u_map.w);
    float size = mix(u_lay.y, u_lay.z, r5 * r5) * (u_res.y / 720.0);
    gl_PointSize = size * (1.0 + u_streak);
    v_soft = clamp((size - 6.0) / 10.0, 0.0, 1.0);
    v_a = u_lay.w * (0.55 + 0.45 * r4) * visible;
    gl_Position = visible > 0.5 ? vec4(px * 2.0 - 1.0, 1.0 - py * 2.0, 0.0, 1.0) : vec4(4.0, 4.0, 4.0, 1.0);
}"""

        const val FS_SNOW = """#version 300 es
precision highp float;
in float v_a;
in float v_soft;
in vec2 v_uv;
in vec2 v_pic;
uniform sampler2D u_lit, u_col, u_dep;
uniform vec4 u_reg;
uniform vec2 u_have;   // light level of the plate behind (0 = none yet), full plate present
uniform float u_occ;
uniform vec3 u_dir;    // streaks: the flakes' way across the picture (x, y down), how much longer than wide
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
    vec3 col = vec3(0.80, 0.86, 0.95);
    float a = v_a * edge;
    if (u_have.x > 0.0 || u_have.y > 0.0) {
        vec2 rr = (v_uv - u_reg.xy) / u_reg.zw;
        if (rr.x >= 0.0 && rr.x <= 1.0 && rr.y >= 0.0 && rr.y <= 1.0) {
            // What the lights add behind the flake (lit photo minus the moonlit one): snow before a window glows warm.
            vec3 l = max(texture(u_lit, rr, 2.5).rgb - texture(u_col, rr, 2.5).rgb, 0.0);
            col += l * 1.8 * u_have.x;
            if (u_have.y > 0.5 && u_occ < 1.5) {
                float d = texture(u_dep, rr).r;
                a *= 1.0 - smoothstep(u_occ - 0.08, u_occ, d);
            }
        }
    }
    o = vec4(col * a, a);
}"""
    }
}
