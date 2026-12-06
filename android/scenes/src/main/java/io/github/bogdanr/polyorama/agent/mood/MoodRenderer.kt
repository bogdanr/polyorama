package io.github.bogdanr.polyorama.agent.mood

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES30.*
import android.opengl.GLUtils
import io.github.bogdanr.polyorama.core.mood.MiniJson
import io.github.bogdanr.polyorama.core.mood.MoodIssue
import io.github.bogdanr.polyorama.core.mood.MoodLook
import io.github.bogdanr.polyorama.core.mood.MoodManifest
import io.github.bogdanr.polyorama.core.mood.MoodPack
import io.github.bogdanr.polyorama.core.mood.MoodShaders
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The engine's shared GLSL and looks (agent assets `web/engine/`), read once per process. The
 * Studio fetches the very same files over HTTP.
 */
class MoodEngine private constructor(val shaders: MoodShaders, val grades: Map<String, Grade>) {
    class Grade(val shadow: FloatArray, val high: FloatArray, val sat: Float, val black: Float, val pal: FloatArray)

    fun grade(name: String) = grades[name] ?: grades.getValue("neutral")

    companion object {
        @Volatile private var inst: MoodEngine? = null

        fun get(ctx: Context): MoodEngine = inst ?: synchronized(this) {
            inst ?: load(ctx).also { inst = it }
        }

        private fun load(ctx: Context): MoodEngine {
            fun asset(n: String) = ctx.assets.open("web/engine/$n").use { String(it.readBytes(), Charsets.UTF_8) }
            val sh = MoodShaders(asset("prelude.glsl"), asset("look.glsl"), asset("passes.glsl"))
            val o = MiniJson.obj(asset("grades.json"))
            fun vec(v: Any?): FloatArray = (v as? List<*>).orEmpty().map { (it as? Double)?.toFloat() ?: 0f }.toFloatArray()
            val grades = o.filterKeys { !it.startsWith("_") }.mapValues { (_, v) ->
                val g = v as Map<*, *>
                Grade(vec(g["shadow"]), vec(g["high"]), (g["sat"] as? Double)?.toFloat() ?: 1f, (g["black"] as? Double)?.toFloat() ?: 0f,
                    (g["pal"] as? List<*>).orEmpty().flatMap { vec(it).toList() }.toFloatArray())
            }
            return MoodEngine(sh, grades)
        }

        /**
         * The engine's 256x256 RGBA noise: xorshift32 from a fixed seed, the top byte of every
         * step. `studio/engine.js` makes the identical bytes, so `vnoise`/`fbm` match exactly.
         */
        fun noiseBytes(): ByteArray {
            val n = 256 * 256 * 4
            val out = ByteArray(n)
            var x = 0x9E3779B9.toInt()
            for (i in 0 until n) {
                x = x xor (x shl 13); x = x xor (x ushr 17); x = x xor (x shl 5)
                out[i] = (x ushr 24).toByte()
            }
            return out
        }
    }
}

/** Where and when a mood frame is: the same inputs on every wall, plus this wall's place. */
class MoodFrame(
    val tS: Double, val seed: Long, val params: List<Int>,
    val x0: Double, val span: Double, val total: Double,
    /** 0..1: the whole picture's strength (crossfades). */
    val alpha: Float = 1f,
)

/**
 * One mood ready to draw in the current GL context: its programs (from [ProgramCache]: a binary
 * load when it was compiled at install) and its atlas. Built on the GL thread; the atlas bitmap
 * may be decoded beforehand on any thread ([decode]).
 */
class MoodProgram(val sha: String, val pack: MoodPack) {
    val m: MoodManifest = pack.manifest!!
    var bg = 0; private set
    var raw = 0; private set
    var sprite = 0; private set
    var atlas = 0; private set
    var issues: List<MoodIssue> = emptyList(); private set
    /** Its sprites show the background through them (`behind()`): the background keeps a buffer of its own. */
    val behind: Boolean = pack.sprites?.let { io.github.bogdanr.polyorama.core.mood.MoodLint.BEHIND.containsMatchIn(it) } == true
    /** One atlas frame's width / height (1 without an atlas). */
    var frameAspect = 1f; private set
    val ok get() = issues.none { it.level == MoodIssue.Level.ERROR } && (bg != 0 || raw != 0 || sprite != 0)
    /** True when every program came from the binary cache (no compile happened now). */
    var cached = true; private set
    @Volatile private var bitmap: Bitmap? = null

    /** Decodes the atlas image (any thread; cheap to call twice). */
    fun decode() {
        val name = m.sprites?.atlas ?: return
        if (bitmap != null) return
        val b = pack.files[name] ?: return
        bitmap = BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inScaled = false; inPremultiplied = false })
    }

    /** Compiles / loads everything (GL thread). */
    fun build(eng: MoodEngine, cache: ProgramCache) {
        val sh = eng.shaders
        val list = mutableListOf<MoodIssue>()
        val vsFull = sh.source(MoodShaders.Pass.VS_FULL)
        fun prog(vs: MoodShaders.Source, fs: MoodShaders.Source): Int {
            val r = cache.get(vs, fs)
            if (!r.fromCache) cached = false
            list += r.issues
            return r.program
        }
        val rawSrc = pack.raw
        val bgSrc = pack.bg
        if (rawSrc != null) raw = prog(vsFull, sh.source(MoodShaders.Pass.RAW, m, rawSrc))
        else if (bgSrc != null) bg = prog(vsFull, sh.source(MoodShaders.Pass.BG, m, bgSrc))
        val sp = pack.sprites
        if (sp != null) {
            val hasAtlas = m.sprites?.atlas?.let { pack.files.containsKey(it) } == true
            val atlasName = m.sprites?.atlas
            if (atlasName != null && !hasAtlas) list += MoodIssue.warn(MoodManifest.FILE, "sprites.atlas \"$atlasName\" is not in the pack: drawing soft glows")
            sprite = prog(sh.source(MoodShaders.Pass.VS_SPRITE, m, sp, hasAtlas), sh.source(MoodShaders.Pass.SPRITE, m, sp, hasAtlas))
            if (hasAtlas) {
                decode()
                bitmap?.let { bmp ->
                    val cols = m.sprites?.cols ?: 1
                    val rows = m.sprites?.rows ?: 1
                    if (bmp.width > 0 && bmp.height > 0) frameAspect = (bmp.width.toFloat() / cols) / (bmp.height.toFloat() / rows)
                    atlas = IntArray(1).also { glGenTextures(1, it, 0) }[0]
                    glBindTexture(GL_TEXTURE_2D, atlas)
                    GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0)
                    glGenerateMipmap(GL_TEXTURE_2D)
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR)
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
                    bmp.recycle()
                }
                bitmap = null
            }
        }
        issues = list
    }

    /** Frees the GL objects (the context must be current). */
    fun release() {
        for (p in intArrayOf(bg, raw, sprite)) if (p != 0) glDeleteProgram(p)
        if (atlas != 0) glDeleteTextures(1, intArrayOf(atlas), 0)
        bg = 0; raw = 0; sprite = 0; atlas = 0
        bitmap?.recycle(); bitmap = null
    }

    /** Uniform locations per program, looked up once. */
    internal val locs = HashMap<Int, HashMap<String, Int>>()
    internal fun loc(p: Int, name: String): Int = locs.getOrPut(p) { HashMap() }.getOrPut(name) { glGetUniformLocation(p, name) }
}

/**
 * Draws moods (content packs v5): the pack's background (bg.glsl or raw.glsl) at a reduced
 * resolution, its instanced sprites at full resolution, a small bloom, and the shared Polyorama
 * look, into the current draw target. One per GL context (the wall's, the lab's).
 *
 * Buffers: background (scale of the panel, two for raw.glsl's previous frame), scene (panel
 * size, only when there are sprites, or a background drawn at full size), two bloom buffers (1/8).
 * The look is a small 3D table per grade and exposure ([lut]).
 */
class MoodRenderer(ctx: Context) {
    val engine = MoodEngine.get(ctx)
    private val cache = ProgramCache(ctx)

    private var vao = 0
    private var noise = 0
    private var copy = 0
    private var bright = 0
    private var blur = 0
    private var final = 0
    private val bgBuf = arrayOf(Fbo(), Fbo())
    private var bgFront = 0
    private val scene = Fbo()
    private val bloomA = Fbo()
    private val bloomB = Fbo()
    private val engLocs = HashMap<Int, HashMap<String, Int>>()
    /** The look's tables in this context, by what they were made from; the last few used (a crossfade draws two looks a frame). */
    private val luts = LinkedHashMap<String, Int>(8, 0.75f, true)

    /** Turn bloom off (hot SoC): the look stays, the glow goes. */
    @Volatile var bloomOn = true

    /** Engine programs and the noise texture; call on every new context. */
    fun created() {
        bgBuf.forEach { it.reset() }; scene.reset(); bloomA.reset(); bloomB.reset()
        engLocs.clear()
        luts.clear()
        vao = IntArray(1).also { glGenVertexArrays(1, it, 0) }[0]
        noise = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, noise)
        val nb = ByteBuffer.allocateDirect(256 * 256 * 4).order(ByteOrder.nativeOrder())
        nb.put(MoodEngine.noiseBytes()).position(0)
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 256, 256, 0, GL_RGBA, GL_UNSIGNED_BYTE, nb)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_REPEAT)
        val sh = engine.shaders
        val vs = sh.source(MoodShaders.Pass.VS_FULL)
        fun p(pass: MoodShaders.Pass): Int {
            val r = cache.get(vs, sh.source(pass))
            if (r.program == 0) throw IllegalStateException("engine pass $pass: ${r.issues.joinToString()}")
            return r.program
        }
        copy = p(MoodShaders.Pass.COPY)
        bright = p(MoodShaders.Pass.BRIGHT)
        blur = p(MoodShaders.Pass.BLUR)
        final = p(MoodShaders.Pass.FINAL)
    }

    /** Loads [pack] for drawing (GL thread). Check [MoodProgram.ok] / issues. */
    fun load(pack: MoodPack, sha: String = pack.sha): MoodProgram = MoodProgram(sha, pack).also { it.build(engine, cache) }

    private fun eloc(p: Int, n: String) = engLocs.getOrPut(p) { HashMap() }.getOrPut(n) { glGetUniformLocation(p, n) }

    /**
     * Draws one frame of [mp] into framebuffer [out] ([w] x [h]). [bgScale] = the background's
     * share of the panel (the bench may lower it). Returns the number of sprites asked for.
     */
    fun draw(mp: MoodProgram, f: MoodFrame, out: Int, w: Int, h: Int, bgScale: Float): Int {
        if (w <= 0 || h <= 0) return 0
        val m = mp.m
        val look = m.look
        glDisable(GL_DEPTH_TEST)
        glDisable(GL_BLEND)
        glBindVertexArray(vao)
        val bgProg = if (mp.raw != 0) mp.raw else mp.bg
        val sprites = mp.sprite != 0
        val scale = (m.scale?.toFloat() ?: bgScale).coerceIn(0.2f, 1f)
        val full = scale >= 0.999f
        // Background straight into the scene buffer when nothing would be gained by a copy.
        val sceneDirect = bgProg != 0 && full && mp.raw == 0 && !mp.behind
        // With nothing drawn over it, a background in its own buffer goes to the look from there: no copy
        // to a panel-sized buffer first (2.3 ms of a frame on a Mali-G31 at 1280x720, and the buffer itself).
        val bgOnly = bgProg != 0 && !sprites && !sceneDirect
        if (!bgOnly) scene.ensure(w, h)
        var picture = scene.tex
        var back = 0
        if (bgProg != 0) {
            val bw = if (full) w else maxOf(1, (w * scale).toInt())
            val bh = if (full) h else maxOf(1, (h * scale).toInt())
            val target: Fbo
            if (sceneDirect) target = scene else {
                bgFront = if (mp.raw != 0) 1 - bgFront else 0
                target = bgBuf[bgFront]
                target.ensure(bw, bh)
            }
            target.bind()
            glUseProgram(bgProg)
            common(mp, bgProg, f, bw.toFloat(), bh.toFloat())
            if (mp.raw != 0) {
                glActiveTexture(GL_TEXTURE2)
                glBindTexture(GL_TEXTURE_2D, bgBuf[1 - bgFront].also { it.ensure(bw, bh) }.tex)
                glUniform1i(mp.loc(bgProg, "u_prev"), 2)
            }
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            if (!sceneDirect) back = target.tex
            if (bgOnly) picture = target.tex
            else if (!sceneDirect) {
                scene.bind()
                glUseProgram(copy)
                glActiveTexture(GL_TEXTURE0)
                glBindTexture(GL_TEXTURE_2D, target.tex)
                glUniform1i(eloc(copy, "u_src"), 0)
                glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            }
        } else {
            scene.bind()
            glClearColor(0f, 0f, 0f, 1f)
            glClear(GL_COLOR_BUFFER_BIT)
        }
        var n = 0
        if (sprites) {
            val sp = m.sprites
            n = sp?.count ?: 32
            glEnable(GL_BLEND)
            if (sp?.blend == "alpha") glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA) else glBlendFunc(GL_ONE, GL_ONE)
            glUseProgram(mp.sprite)
            common(mp, mp.sprite, f, w.toFloat(), h.toFloat())
            glUniform1f(mp.loc(mp.sprite, "u_count"), n.toFloat())
            if (mp.atlas != 0) {
                glActiveTexture(GL_TEXTURE1)
                glBindTexture(GL_TEXTURE_2D, mp.atlas)
                glUniform1i(mp.loc(mp.sprite, "u_atlas"), 1)
            }
            if (mp.behind) {
                // What the sprites show through them: the background in its own buffer (texture unit 4), never the buffer being drawn to.
                glActiveTexture(GL_TEXTURE4)
                glBindTexture(GL_TEXTURE_2D, back)
                glUniform1i(mp.loc(mp.sprite, "u_back"), 4)
            }
            val cols = sp?.cols ?: 1
            val rows = sp?.rows ?: 1
            glUniform3f(mp.loc(mp.sprite, "u_grid"), cols.toFloat(), rows.toFloat(), if (mp.atlas != 0) mp.frameAspect else 1f)
            glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, n)
            glDisable(GL_BLEND)
        }
        // Bloom on a 1/8 copy: bright parts, blurred both ways.
        val bloomK = if (!look.off && bloomOn && look.bloom > 0.001) look.bloom.toFloat() else 0f
        if (bloomK > 0f) {
            val sw = maxOf(1, w / 8)
            val sh = maxOf(1, h / 8)
            bloomA.ensure(sw, sh); bloomB.ensure(sw, sh)
            bloomA.bind()
            glUseProgram(bright)
            glActiveTexture(GL_TEXTURE0)
            glBindTexture(GL_TEXTURE_2D, picture)
            glUniform1i(eloc(bright, "u_src"), 0)
            glUniform2f(eloc(bright, "u_texel"), 2f / w, 2f / h)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            glUseProgram(blur)
            glUniform1i(eloc(blur, "u_src"), 0)
            bloomB.bind()
            glBindTexture(GL_TEXTURE_2D, bloomA.tex)
            glUniform2f(eloc(blur, "u_dir"), 1f / sw, 0f)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            bloomA.bind()
            glBindTexture(GL_TEXTURE_2D, bloomB.tex)
            glUniform2f(eloc(blur, "u_dir"), 0f, 1f / sh)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        }
        // The look, onto the target.
        glBindFramebuffer(GL_FRAMEBUFFER, out)
        glViewport(0, 0, w, h)
        glUseProgram(final)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, picture)
        glUniform1i(eloc(final, "u_src"), 0)
        glActiveTexture(GL_TEXTURE1)
        glBindTexture(GL_TEXTURE_2D, if (bloomK > 0f) bloomA.tex else picture)
        glUniform1i(eloc(final, "u_bloom"), 1)
        glUniform1f(eloc(final, "u_bloom_k"), bloomK)
        glUniform1f(eloc(final, "u_alpha"), f.alpha.coerceIn(0f, 1f))
        lookUniforms(final, look, bloomK, w, h)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBindVertexArray(0)
        glActiveTexture(GL_TEXTURE0)
        return n
    }

    /** Uniforms every pack pass has (prelude + settings). */
    private fun common(mp: MoodProgram, p: Int, f: MoodFrame, rw: Float, rh: Float) {
        glUniform2f(mp.loc(p, "u_res"), rw, rh)
        glUniform1f(mp.loc(p, "u_time"), (f.tS % WRAP_S).toFloat())
        glUniform3f(mp.loc(p, "u_place"), f.x0.toFloat(), f.span.toFloat(), f.total.toFloat())
        glUniform1f(mp.loc(p, "u_seed"), Math.floorMod(f.seed, 1000L).toFloat())
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, noise)
        glUniform1i(mp.loc(p, "u_noise"), 0)
        val g = engine.grade(mp.m.look.grade)
        if (g.pal.size >= 12) glUniform3fv(mp.loc(p, "u_pal"), 4, g.pal, 0)
        for ((name, v) in mp.m.uniforms(f.params)) glUniform1f(mp.loc(p, name), v)
    }

    /** The look for the last pass [p]: where black starts, the saturation, and its table ([lut]) on texture unit 3. */
    private fun lookUniforms(p: Int, look: MoodLook, bloomK: Float, w: Int, h: Int) {
        val g = engine.grade(look.grade)
        val exposure = look.exposure.toFloat()
        val max = MoodShaders.lookMax(g.sat, bloomK)
        glUniform1i(eloc(p, "u_look_on"), if (look.off) 0 else 1)
        glActiveTexture(GL_TEXTURE3)
        glBindTexture(GL_TEXTURE_3D, lut(look.grade, g, exposure, max))
        glUniform1i(eloc(p, "u_look_lut"), 3)
        glUniform3fv(eloc(p, "u_look_at"), 1, MoodShaders.lookAt(max), 0)
        val b = MoodShaders.lookBlack(g.shadow, exposure, g.black)
        glUniform4f(eloc(p, "u_look_black"), b[0], b[1], b[2], g.sat)
        glUniform2f(eloc(p, "u_look_dither"), 0.7548776662f * w, 0.56984029f * h)
        // Pixels that end black are answered at once (most of a mood): see look.glsl, MoodShaders.lookCut.
        glUniform1f(eloc(p, "u_look_cut"), MoodShaders.lookCut(g.shadow, g.high, g.sat, exposure, g.black))
    }

    /**
     * The look's table for a grade at an exposure, for colours up to [max] ([MoodShaders.lookLut]):
     * made the first time it is asked for in this context (32^3 entries, a few ms), then kept;
     * [LUTS] of them, the least recently used goes first.
     */
    private fun lut(name: String, g: MoodEngine.Grade, exposure: Float, max: Float): Int {
        val key = "$name|$exposure|$max"
        luts[key]?.let { return it }
        if (luts.size >= LUTS) {
            val old = luts.entries.first()
            glDeleteTextures(1, intArrayOf(old.value), 0)
            luts.remove(old.key)
        }
        val n = MoodShaders.LUT_N
        val bytes = MoodShaders.lookLut(g.shadow, g.high, exposure, g.black, max, n)
        val buf = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        buf.put(bytes).position(0)
        val t = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_3D, t)
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
        glTexImage3D(GL_TEXTURE_3D, 0, GL_RGBA8, n, n, n, 0, GL_RGBA, GL_UNSIGNED_BYTE, buf)
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_R, GL_CLAMP_TO_EDGE)
        luts[key] = t
        return t
    }

    /** Frees the buffers (big at 1080p) when no mood runs; programs stay in the cache. */
    fun trim() {
        bgBuf.forEach { it.free() }; scene.free(); bloomA.free(); bloomB.free()
        for (t in luts.values) glDeleteTextures(1, intArrayOf(t), 0)
        luts.clear()
    }

    fun clearCache() = cache.clear()

    /** One colour buffer (RGBA8, linear filtering, clamped). */
    private class Fbo {
        var fbo = 0; var tex = 0; var w = 0; var h = 0
        fun reset() { fbo = 0; tex = 0; w = 0; h = 0 }
        fun ensure(nw: Int, nh: Int) {
            if (fbo != 0 && nw == w && nh == h) return
            if (fbo == 0) {
                fbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
                tex = IntArray(1).also { glGenTextures(1, it, 0) }[0]
            }
            glBindTexture(GL_TEXTURE_2D, tex)
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, nw, nh, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
            glBindFramebuffer(GL_FRAMEBUFFER, fbo)
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0)
            glClearColor(0f, 0f, 0f, 1f)
            glViewport(0, 0, nw, nh)
            glClear(GL_COLOR_BUFFER_BIT)
            w = nw; h = nh
        }
        fun bind() { glBindFramebuffer(GL_FRAMEBUFFER, fbo); glViewport(0, 0, w, h) }
        fun free() {
            if (fbo != 0) { glDeleteFramebuffers(1, intArrayOf(fbo), 0); glDeleteTextures(1, intArrayOf(tex), 0) }
            reset()
        }
    }

    companion object {
        /** Show time wraps (float precision on the GPU): 6 h, as the prelude says. */
        const val WRAP_S = 21600.0
        /** The looks kept as tables at once. */
        const val LUTS = 6
        /** Background share of the panel by default (like the light shapes). */
        const val BG_SCALE = 0.5f
    }
}
