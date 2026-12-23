package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.opengl.GLES30.*
import android.opengl.GLUtils
import io.github.bogdanr.polyorama.core.timemachine.film.Glint
import io.github.bogdanr.polyorama.core.timemachine.film.PackCatalog
import io.github.bogdanr.polyorama.core.timemachine.film.Shot
import io.github.bogdanr.polyorama.core.timemachine.film.Shown
import io.github.bogdanr.polyorama.core.timemachine.film.Spot
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Draws one view of the time machine's film ([Shot]) on this wall (plan time-machine v3): the picture with its depth
 * (`film.glsl`), then who is about, real animated models lit by the picture itself and hidden by whatever in it is nearer.
 */
class TimeMachineFilm(ctx: Context) {
    private val store = TimeMachineStore.of(ctx)
    private val loader = Executors.newSingleThreadExecutor { r -> Thread(r, "tm-film").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 } }

    /** A picture on its way to, or on, the GPU. */
    private class Plate(val pack: String) {
        @Volatile var plate: Bitmap? = null; @Volatile var aux: ByteBuffer? = null; @Volatile var auxW = 0; @Volatile var auxH = 0
        @Volatile var failed = false
        var tex = 0; var auxTex = 0
        var shown = 0.0
        var used = 0L
        /** What of [PARTS] its picture always needs. */
        @Volatile var parts = 0
    }

    class Clip(val name: String, val frames: Int, val seconds: Float, val stride: Float, val first: Int)

    /** A creature: every frame of its clips lies in one buffer, two of them are read and mixed. */
    private class Beast(val pack: String) {
        @Volatile var data: ByteBuffer? = null; @Volatile var skin: Bitmap? = null; @Volatile var failed = false
        var verts = 0; var count = 0; var clips: List<Clip> = emptyList()
        val lo = FloatArray(3); val hi = FloatArray(3)
        var idxAt = 0; var uvAt = 0; var framesAt = 0
        var vao = 0; var vbo = 0; var ibo = 0; var tex = 0
        var used = 0L
        fun clip(n: String) = clips.firstOrNull { it.name == n } ?: clips.first()
    }

    /** Where creatures are drawn, with a depth of their own and smooth outlines, before they are laid over the picture. */
    private inner class Cast {
        var fbo = 0; var depth = 0; var tex = 0; var w = 0; var h = 0
        fun begin(w: Int, h: Int) {
            if (fbo == 0 || this.w != w || this.h != h) {
                free(); this.w = w; this.h = h
                depth = IntArray(1).also { glGenRenderbuffers(1, it, 0) }[0]
                glBindRenderbuffer(GL_RENDERBUFFER, depth); glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT16, w, h)
                glActiveTexture(GL_TEXTURE4)
                tex = texture(false); glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, w, h)
                fbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
                glBindFramebuffer(GL_FRAMEBUFFER, fbo)
                glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0)
                glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, depth)
            }
            glBindFramebuffer(GL_FRAMEBUFFER, fbo)
        }
        fun done() = glInvalidateFramebuffer(GL_FRAMEBUFFER, 1, intArrayOf(GL_DEPTH_ATTACHMENT), 0)
        fun free() {
            if (fbo != 0) { glDeleteFramebuffers(1, intArrayOf(fbo), 0); glDeleteRenderbuffers(1, intArrayOf(depth), 0); glDeleteTextures(1, intArrayOf(tex), 0) }
            forget()
        }
        fun forget() { fbo = 0; depth = 0; tex = 0; w = 0; h = 0 }
    }
    private val cast = Cast()

    /** What is soft in the picture (mist, the light round each place, flicker), drawn small: `filmair.glsl`. */
    private class Soft {
        var fbo = 0; val tex = IntArray(2)
        fun begin() {
            if (fbo == 0) {
                glGenTextures(2, tex, 0)
                fbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
                glBindFramebuffer(GL_FRAMEBUFFER, fbo)
                for (i in 0..1) {
                    glActiveTexture(GL_TEXTURE5 + i); glBindTexture(GL_TEXTURE_2D, tex[i])
                    glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, W, H)
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
                    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0 + i, GL_TEXTURE_2D, tex[i], 0)
                }
                glDrawBuffers(2, intArrayOf(GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT1), 0)
            }
            glBindFramebuffer(GL_FRAMEBUFFER, fbo)
            glInvalidateFramebuffer(GL_FRAMEBUFFER, 2, intArrayOf(GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT1), 0)
            glViewport(0, 0, W, H)
        }
        fun free() { if (fbo != 0) { glDeleteFramebuffers(1, intArrayOf(fbo), 0); glDeleteTextures(2, tex, 0) }; fbo = 0 }
        companion object { const val W = 320; const val H = 180 }
    }
    private val soft = Soft()
    /** Whose [soft] it is; it is drawn again every other frame. */
    private var softOf: Plate? = null
    private var softAt = 0

    private val plates = HashMap<String, Plate>()
    private val beasts = HashMap<String, Beast>()
    private var tick = 0L
    private val was = IntArray(1); private val port = IntArray(4)
    private val films = IntArray(16); private var make: ((Int) -> Int)? = null; private var airs = 0; private var body = 0; private var glint = 0; private var lay = 0
    private var vao = 0; private var gVao = 0; private var gVbo = 0
    private val locs = HashMap<String, Int>()
    private val glints = ByteBuffer.allocateDirect(MAX_GLINTS * 6 * 8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    private fun loc(p: Int, n: String) = locs.getOrPut("$p/$n") { glGetUniformLocation(p, n) }

    /** [filmFs] makes the picture's shader with some of its parts ([PARTS]). */
    fun created(filmFs: (String) -> String, airFs: String, vs: String, program: (String, String) -> Int) {
        // a new context: nothing of the old one is left
        plates.clear(); beasts.clear(); locs.clear(); cast.forget(); soft.fbo = 0
        films.fill(0)
        make = { k -> program(vs, filmFs(PARTS.filterIndexed { b, _ -> k shr b and 1 == 1 }.joinToString("") { "#define $it\n" })) }
        films[0] = make!!(0); airs = program(vs, airFs); body = program(BVS, BFS); glint = program(GVS, GFS); lay = program(vs, LFS)
        val ids = IntArray(2); glGenVertexArrays(2, ids, 0); vao = ids[0]; gVao = ids[1]
        gVbo = IntArray(1).also { glGenBuffers(1, it, 0) }[0]
        glBindVertexArray(gVao); glBindBuffer(GL_ARRAY_BUFFER, gVbo)
        glBufferData(GL_ARRAY_BUFFER, MAX_GLINTS * 6 * 8 * 4, null, GL_STREAM_DRAW)
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 4, GL_FLOAT, false, 32, 0)
        glEnableVertexAttribArray(1); glVertexAttribPointer(1, 4, GL_FLOAT, false, 32, 16)
        glBindVertexArray(0)
    }

    fun stopped(live: Boolean) {
        if (live) { plates.values.forEach(::free); beasts.values.forEach(::free); cast.free(); soft.free() }
        cast.forget(); soft.fbo = 0
        plates.clear(); beasts.clear()
        store.want(this, emptyList())
    }

    private fun free(p: Plate) { if (p.tex != 0) glDeleteTextures(2, intArrayOf(p.tex, p.auxTex), 0); p.plate?.recycle(); p.plate = null }
    private fun free(b: Beast) {
        if (b.vao != 0) { glDeleteVertexArrays(1, intArrayOf(b.vao), 0); glDeleteBuffers(2, intArrayOf(b.vbo, b.ibo), 0); glDeleteTextures(1, intArrayOf(b.tex), 0) }
        b.skin?.recycle(); b.skin = null; b.data = null
    }

    /** This wall shows (or will show) [packs] of the film now, and [later] one day: fetched in that order; [has] = the first of them is here. */
    fun want(packs: List<String>, later: List<String>) = store.want(this, packs + later)
    fun has(pack: String) = store.has(pack)

    /** Gets [pack]'s picture and [creatures] ready, a little a frame; what was not asked for lately is let go. */
    fun prepare(pack: String, creatures: Collection<String>) {
        if (!store.has(pack)) return
        val p = plates.getOrPut(pack) { Plate(pack).also(::load) }
        p.used = ++tick
        // its shader, with the lights on and with them going out, before anybody sees it
        if (p.tex != 0) for (k in intArrayOf(p.parts, p.parts or DARK)) if (films[k] == 0) { films[k] = make?.invoke(k) ?: 0; return }
        if (p.tex == 0 && p.aux != null) { upload(p); return }
        for (c in creatures) {
            if (!store.has(PackCatalog.creature(c))) continue
            val b = beasts.getOrPut(c) { Beast(PackCatalog.creature(c)).also(::load) }
            b.used = tick
            if (b.vao == 0 && b.data != null) { upload(b); return }
        }
    }

    /** Lets go of everything not used in the last frames (called once a frame, after [prepare]). */
    fun sweep() {
        val old = tick - 6
        plates.entries.removeAll { (_, p) -> (p.used < old).also { if (it) free(p) } }
        beasts.entries.removeAll { (_, b) -> (b.used < old).also { if (it) free(b) } }
    }

    fun ready(pack: String) = plates[pack]?.tex.let { it != null && it != 0 }

    private fun load(p: Plate) { loader.submit { try {
        val aux = BitmapFactory.decodeFile(store.file(p.pack, PackCatalog.AUX).path)!!
        val w = aux.width; val h = aux.height / 3
        val px = IntArray(w * h * 3); aux.getPixels(px, 0, w, 0, 0, w, h * 3); aux.recycle()
        val n = w * h
        val b = ByteBuffer.allocateDirect(n * 4)
        var wet = 0
        for (i in 0 until n) if ((px[i + n] shr 8 and 255) > 12) wet++
        p.parts = (if (wet > n / 400) WATER else 0) or (if (p.pack.startsWith("interwar")) RAIN else 0)
        for (i in 0 until n) { b.put((px[i] shr 8).toByte()); b.put((px[i + n] shr 8).toByte()); b.put((px[i + 2 * n] shr 8).toByte()); b.put(-1) }
        b.position(0)
        p.plate = BitmapFactory.decodeFile(store.file(p.pack, PackCatalog.PLATE).path)!!
        p.auxW = w; p.auxH = h; p.aux = b
    } catch (t: Throwable) { p.failed = true; SceneHost.current.caught("time machine view ${p.pack}", t) } } }

    private fun load(b: Beast) { loader.submit { try {
        val f = File(store.file(b.pack, PackCatalog.MESH).path).readBytes()
        val d = ByteBuffer.allocateDirect(f.size).order(ByteOrder.LITTLE_ENDIAN); d.put(f); d.position(0)
        val magic = ByteArray(4); d.get(magic); require(String(magic) == "TMA1") { "not a creature" }
        b.verts = d.int; b.count = d.int
        val clips = ArrayList<Clip>(); var first = 0
        repeat(d.int) {
            val name = ByteArray(16); d.get(name)
            val frames = d.int
            clips += Clip(String(name).trimEnd('\u0000'), frames, d.float, d.float, first); first += frames
        }
        for (i in 0..2) b.lo[i] = d.float
        for (i in 0..2) b.hi[i] = d.float
        b.idxAt = d.position(); b.uvAt = (b.idxAt + b.count * 2 + 3) / 4 * 4; b.framesAt = b.uvAt + b.verts * 4
        require(b.framesAt + first * b.verts * 8 <= f.size) { "cut short" }
        b.clips = clips
        b.skin = BitmapFactory.decodeFile(store.file(b.pack, PackCatalog.SKIN).path)!!
        b.data = d
    } catch (t: Throwable) { b.failed = true; SceneHost.current.caught("time machine creature ${b.pack}", t) } } }

    private fun texture(mips: Boolean): Int {
        val id = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, id)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, if (mips) GL_LINEAR_MIPMAP_LINEAR else GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        return id
    }

    private fun upload(p: Plate) {
        glActiveTexture(GL_TEXTURE0)
        p.auxTex = texture(false)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, p.auxW, p.auxH, 0, GL_RGBA, GL_UNSIGNED_BYTE, p.aux)
        p.tex = texture(true)
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, p.plate, 0)
        glGenerateMipmap(GL_TEXTURE_2D)
        p.plate?.recycle(); p.plate = null; p.aux = null
    }

    private fun upload(b: Beast) {
        val d = b.data ?: return
        glActiveTexture(GL_TEXTURE0)
        b.tex = texture(true)
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, b.skin, 0); glGenerateMipmap(GL_TEXTURE_2D)
        val ids = IntArray(2); glGenBuffers(2, ids, 0); b.vbo = ids[0]; b.ibo = ids[1]
        b.vao = IntArray(1).also { glGenVertexArrays(1, it, 0) }[0]
        glBindVertexArray(b.vao)
        glBindBuffer(GL_ARRAY_BUFFER, b.vbo)
        d.position(b.uvAt); glBufferData(GL_ARRAY_BUFFER, d.limit() - b.uvAt, d.slice(), GL_STATIC_DRAW)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, b.ibo)
        d.position(b.idxAt); glBufferData(GL_ELEMENT_ARRAY_BUFFER, b.count * 2, d.slice(), GL_STATIC_DRAW)
        for (i in 0..4) glEnableVertexAttribArray(i)
        glVertexAttribPointer(4, 2, GL_UNSIGNED_SHORT, true, 4, 0)
        glBindVertexArray(0)
        b.data = null; b.skin?.recycle(); b.skin = null
    }

    /** Draws [shot] of [spot]'s picture [pack] at strength [alpha]; false = not ready. [common] sets the shared uniforms. */
    fun draw(pack: String, spot: Spot, shot: Shot, alpha: Double, settle: Double, dt: Double, tS: Double, w: Int, h: Int, fire: Int, common: (Int) -> Unit): Boolean {
        val p = plates[pack] ?: return false
        if (p.tex == 0 || films[0] == 0 || airs == 0) return false
        p.shown = minOf(1.0, p.shown + dt / 1.2)
        val k = (alpha * p.shown).toFloat()
        // the picture covers the wall's (a little larger, so its edges never slide into sight)
        val want = w.toDouble() / h / (16.0 / 9.0)
        val cw = minOf(1.0, want) * ZOOM; val ch = minOf(1.0, 1 / want) * ZOOM
        val flip = spot.mirrored
        val m = shot.mood
        val sway = 0.0075 * sin(tS * 0.13) + 0.0035 * sin(tS * 0.31 + 1.0)
        val rise = 0.0030 * sin(tS * 0.17 + 2.0) + 0.006 * m.tremor * sin(tS * 34.0)
        val crop = floatArrayOf((if (flip) 0.5 + cw / 2 else 0.5 - cw / 2).toFloat(), (0.5 - ch / 2).toFloat(), (if (flip) -cw else cw).toFloat(), ch.toFloat())
        glGetIntegerv(GL_FRAMEBUFFER_BINDING, was, 0); glGetIntegerv(GL_VIEWPORT, port, 0)
        glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D, p.tex)
        glActiveTexture(GL_TEXTURE2); glBindTexture(GL_TEXTURE_2D, p.auxTex)
        glDisable(GL_BLEND); glDisable(GL_DEPTH_TEST)

        fun picture(g: Int) {
            glUseProgram(g)
            common(g)
            glUniform4f(loc(g, "u_crop"), crop[0], crop[1], crop[2], crop[3])
            glUniform2f(loc(g, "u_pan"), sway.toFloat(), rise.toFloat())
            glUniform1f(loc(g, "u_push"), ((1 - settle) * 0.22).toFloat())
            glUniform4f(loc(g, "u_light"), m.dim.toFloat(), m.glow.toFloat(), m.flicker.toFloat(), m.mist.toFloat())
            glUniform1i(loc(g, "u_plate"), 1); glUniform1i(loc(g, "u_aux"), 2)
        }
        // everything soft, small
        if (softOf !== p || ++softAt and 1 == 0) {
        softOf = p
        soft.begin()
        picture(airs)
        glUniform1f(loc(airs, "u_wind"), m.wind.toFloat())
        glUniform2f(loc(airs, "u_res"), Soft.W.toFloat(), Soft.H.toFloat())
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        }

        glActiveTexture(GL_TEXTURE5); glBindTexture(GL_TEXTURE_2D, soft.tex[0])
        glActiveTexture(GL_TEXTURE6); glBindTexture(GL_TEXTURE_2D, soft.tex[1])

        // who is about, on a sheet of their own, only as large as they are
        val here = shot.who.filter { it.alpha > 0.004 && (beasts[it.creature]?.vao ?: 0) != 0 }
        var box: IntArray? = null
        for (o in here) { val b = beasts[o.creature]!!; box = join(box, reach(b, o, flip, crop, w, h, false)); if (o.mirror) box = join(box, reach(b, o, flip, crop, w, h, true)) }
        if (box != null) {
            cast.begin(w, h)
            glViewport(0, 0, w, h)
            glEnable(GL_SCISSOR_TEST); glScissor(box[0], box[1], box[2] - box[0], box[3] - box[1])
            glClearColor(0f, 0f, 0f, 0f); glDepthMask(true); glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
            glUseProgram(body)
            glUniform2f(loc(body, "u_res"), w.toFloat(), h.toFloat())
            glUniform4f(loc(body, "u_crop"), crop[0], crop[1], crop[2], crop[3])
            glUniform1i(loc(body, "u_plate"), 1); glUniform1i(loc(body, "u_aux"), 2); glUniform1i(loc(body, "u_skin"), 3); glUniform1i(loc(body, "u_soft"), 5)
            glUniform1f(loc(body, "u_k"), k)
            glUniform4f(loc(body, "u_light"), m.dim.toFloat(), m.glow.toFloat(), m.flicker.toFloat(), 0f)
            rgb(body, "u_night", m.night); rgb(body, "u_fire", fire)
            glUniform1f(loc(body, "u_time"), (tS % 3600).toFloat())
            glEnable(GL_DEPTH_TEST); glDepthFunc(GL_LEQUAL)
            for (o in here) {
                val b = beasts[o.creature]!!
                b.used = tick
                if (o.mirror) one(b, o, tS, flip, true)
                one(b, o, tS, flip, false)
            }
            glDisable(GL_DEPTH_TEST); glDepthMask(false)
            cast.done()
            glDisable(GL_SCISSOR_TEST)
        }

        glBindFramebuffer(GL_FRAMEBUFFER, was[0]); glViewport(port[0], port[1], port[2], port[3])
        var parts = p.parts and RAIN.inv() or (if (m.rain > 0) RAIN else 0)
        if (m.dim < 0.995 || m.glow < 0.995) parts = parts or DARK
        if (m.seamA > 0.002 && m.seam != null || m.keep != null || m.crack > 0) parts = parts or MORE or DARK
        if (films[parts] == 0) films[parts] = make?.invoke(parts) ?: 0
        val film = films[parts]
        picture(film)
        glUniform1f(loc(film, "u_alpha"), k)
        rgb(film, "u_night", m.night)
        val kp = m.keep
        glUniform4f(loc(film, "u_keep"), (kp?.get(0) ?: 0.0).toFloat(), (kp?.get(1) ?: 0.0).toFloat(), (kp?.get(2) ?: 1.0).toFloat(), if (kp == null) 0f else 1f)
        val se = m.seam
        glUniform4f(loc(film, "u_seam"), (se?.get(0) ?: 0.0).toFloat(), (se?.get(1) ?: 0.0).toFloat(), (se?.get(2) ?: 0.0).toFloat(), (se?.get(3) ?: 0.0).toFloat())
        glUniform1f(loc(film, "u_seamA"), if (se == null) 0f else m.seamA.toFloat())
        glUniform4f(loc(film, "u_water"), m.tremor.toFloat(), m.wave.toFloat(), m.crack.toFloat(), m.rain.toFloat())
        glUniform1f(loc(film, "u_wind"), m.wind.toFloat())
        glUniform1i(loc(film, "u_soft"), 5); glUniform1i(loc(film, "u_two"), 6)
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        if (box != null) {
            glUseProgram(lay)
            glActiveTexture(GL_TEXTURE4); glBindTexture(GL_TEXTURE_2D, cast.tex); glUniform1i(loc(lay, "u_t"), 4)
            glUniform2f(loc(lay, "u_res"), w.toFloat(), h.toFloat())
            glEnable(GL_SCISSOR_TEST); glScissor(box[0], box[1], box[2] - box[0], box[3] - box[1])
            glEnable(GL_BLEND); glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            glDisable(GL_BLEND); glDisable(GL_SCISSOR_TEST)
        }
        if (shot.lights.isNotEmpty()) glints(shot.lights, crop, w, h, k)
        glActiveTexture(GL_TEXTURE0)
        glBindVertexArray(0)
        return true
    }

    /** How [s] stands (columns): rolled about its length, then nose up, then to the right and towards us by its turn; a mirrored one walks the other way round. */
    private fun heading(s: Shown, dir: Int): DoubleArray {
        val yaw = (if (dir > 0) -s.turn else 180 + s.turn) * PI / 180
        val pit = s.pitch * PI / 180; val rol = s.roll * PI / 180
        val cy = cos(yaw); val sy = sin(yaw); val cp = cos(pit); val sp = sin(pit); val cr = cos(rol); val sr = sin(rol)
        return doubleArrayOf(
            cy * cp, sp, -sy * cp,
            -cy * sp * cr + sy * sr, cp * cr, sy * sp * cr + cy * sr,
            cy * sp * sr + sy * cr, -cp * sr, -sy * sp * sr + cy * cr)
    }

    /** The pixels [s] can touch (left, bottom, right, top; the same sums as [BVS] on the corners of its box, and room for a turned head); null = out of the picture. */
    private fun reach(b: Beast, s: Shown, flip: Boolean, crop: FloatArray, w: Int, h: Int, mirror: Boolean): IntArray? {
        val size = s.h / (b.hi[1] - b.lo[1]).coerceAtLeast(0.01f)
        val m = heading(s, if (flip) -s.dir else s.dir)
        val x = if (flip) 1 - s.x else s.x
        val mid = (b.lo[0] + b.hi[0]) / 2
        var x0 = 9.0; var y0 = 9.0; var x1 = -9.0; var y1 = -9.0
        val left = if (crop[2] < 0) 1.0 - crop[0] else crop[0].toDouble()
        for (c in 0..7) {
            val px = ((if (c and 1 == 0) b.lo[0] else b.hi[0]) - mid).toDouble(); val py = (if (c and 2 == 0) b.lo[1] else b.hi[1]).toDouble()
            val pz = (if (c and 4 == 0) b.lo[2] else b.hi[2]).toDouble()
            val vx = m[0] * px + m[3] * py + m[6] * pz; val vy = m[1] * px + m[4] * py + m[7] * pz; val vz = m[2] * px + m[5] * py + m[8] * pz
            val k = size / (1 - (vz * size * 0.45).coerceIn(-0.7, 0.6))
            val qx = (x + vx * k * 9 / 16 - left) / kotlin.math.abs(crop[2]); val qy = (s.y + vy * k * (if (mirror) -1 else 1) - crop[1]) / crop[3]
            x0 = minOf(x0, qx); x1 = maxOf(x1, qx); y0 = minOf(y0, qy); y1 = maxOf(y1, qy)
        }
        val more = 0.02 + 0.10 * maxOf((x1 - x0) * 0.6, y1 - y0)
        val r = intArrayOf(((x0 - more) * w).toInt().coerceIn(0, w), ((y0 - more) * h).toInt().coerceIn(0, h), ((x1 + more) * w).toInt().coerceIn(0, w), ((y1 + more) * h).toInt().coerceIn(0, h))
        return if (r[2] - r[0] < 2 || r[3] - r[1] < 2) null else r
    }
    private fun join(a: IntArray?, b: IntArray?) = if (a == null) b else if (b == null) a else intArrayOf(minOf(a[0], b[0]), minOf(a[1], b[1]), maxOf(a[2], b[2]), maxOf(a[3], b[3]))

    private fun one(b: Beast, s: Shown, tS: Double, flip: Boolean, mirror: Boolean) {
        val c = b.clip(s.clip)
        val tall = (b.hi[1] - b.lo[1]).coerceAtLeast(0.01f)
        val size = s.h / tall                                            // picture heights a metre
        // (a tram, a car or a drone has one pose and no time of its own)
        val ph = (if (c.frames < 2 || c.seconds <= 0f) 0.0 else if (!s.phase.isNaN()) s.phase else if (c.stride > 0.01f) s.path / (c.stride * size) else tS / c.seconds).let { it - floor(it) }
        val at = ph * c.frames
        val i = floor(at).toInt() % c.frames; val j = (i + 1) % c.frames
        glClear(GL_DEPTH_BUFFER_BIT)
        glBindVertexArray(b.vao)
        glBindBuffer(GL_ARRAY_BUFFER, b.vbo)
        for ((n, fr) in intArrayOf(i, j).withIndex()) {
            val o = b.verts * 4 + (c.first + fr) * b.verts * 8
            glVertexAttribPointer(n * 2, 3, GL_UNSIGNED_SHORT, true, 8, o)
            glVertexAttribPointer(n * 2 + 1, 2, GL_BYTE, true, 8, o + 6)
        }
        glUniform1f(loc(body, "u_mix"), (at - floor(at)).toFloat())
        glUniform3fv(loc(body, "u_lo"), 1, b.lo, 0)
        glUniform3f(loc(body, "u_ext"), b.hi[0] - b.lo[0], b.hi[1] - b.lo[1], b.hi[2] - b.lo[2])
        val dir = if (flip) -s.dir else s.dir
        val x = if (flip) 1 - s.x else s.x
        val m = heading(s, dir)
        glUniformMatrix3fv(loc(body, "u_rot"), 1, false, FloatArray(9) { m[it].toFloat() }, 0)
        glUniform4f(loc(body, "u_at"), x.toFloat(), s.y.toFloat(), size.toFloat(), if (mirror) -1f else 1f)
        // the head turns with the front quarter of its length
        val len = b.hi[0] - b.lo[0]
        glUniform3f(loc(body, "u_look"), b.lo[0] + len * 0.62f, b.lo[0] + len * 0.92f, ((if (dir > 0) -1 else 1) * s.look * PI / 180).toFloat())
        glUniform4f(loc(body, "u_how"), s.near.toFloat(), s.fog.toFloat(), s.key.toFloat(), (s.alpha * (if (mirror) 0.42 else 1.0)).toFloat())
        glUniform2f(loc(body, "u_mode"), if (mirror) 1f else 0f, if (s.under) 1f else 0f)
        glActiveTexture(GL_TEXTURE3); glBindTexture(GL_TEXTURE_2D, b.tex)
        glDrawElements(GL_TRIANGLES, b.count, GL_UNSIGNED_SHORT, 0)
    }

    private fun glints(l: List<Glint>, crop: FloatArray, w: Int, h: Int, k: Float) {
        glints.clear(); var n = 0
        for (g in l) {
            if (n >= MAX_GLINTS || g.a <= 0.004) continue
            val px = ((g.x - crop[0]) / crop[2] * w).toFloat(); val py = ((g.y - crop[1]) / crop[3] * h).toFloat()
            val r = maxOf(g.r * h, 1.5).toFloat(); val out = if (g.soft) r * 5 else r + 1
            val a = (g.a * k).toFloat()
            fun put(dx: Float, dy: Float) {
                glints.put((px + dx * out) / w * 2 - 1).put((py + dy * out) / h * 2 - 1).put(dx * out).put(dy * out)
                glints.put(Color.red(g.color) / 255f * a).put(Color.green(g.color) / 255f * a).put(Color.blue(g.color) / 255f * a).put(if (g.soft) -r else r)
            }
            put(-1f, -1f); put(1f, -1f); put(-1f, 1f); put(1f, -1f); put(1f, 1f); put(-1f, 1f); n++
        }
        if (n == 0) return
        glints.flip()
        glUseProgram(glint)
        glEnable(GL_BLEND); glBlendFunc(GL_ONE, GL_ONE)
        glBindVertexArray(gVao); glBindBuffer(GL_ARRAY_BUFFER, gVbo)
        glBufferSubData(GL_ARRAY_BUFFER, 0, n * 6 * 8 * 4, glints)
        glDrawArrays(GL_TRIANGLES, 0, n * 6)
        glDisable(GL_BLEND)
    }

    private fun rgb(p: Int, n: String, c: Int) = glUniform3f(loc(p, n), Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f)

    private companion object {
        const val ZOOM = 0.965
        /** What `film.glsl` can be compiled with, by bit. */
        val PARTS = listOf("WATER", "RAIN", "DARK", "MORE")
        const val WATER = 1; const val RAIN = 2; const val DARK = 4; const val MORE = 8
        const val MAX_GLINTS = 64
        const val BVS = """#version 300 es
layout(location = 0) in vec3 a_p0;
layout(location = 1) in vec2 a_n0;
layout(location = 2) in vec3 a_p1;
layout(location = 3) in vec2 a_n1;
layout(location = 4) in vec2 a_uv;
uniform vec3 u_lo, u_ext, u_look;
uniform float u_mix;
uniform mat3 u_rot;
uniform vec4 u_at;      // x, y of the feet, picture heights a metre, -1 = mirrored in water
uniform vec4 u_crop;
uniform vec2 u_res;
out vec2 v_uv;
out vec3 v_n;
vec3 oct(vec2 e) {
    vec3 v = vec3(e, 1.0 - abs(e.x) - abs(e.y));
    float t = max(-v.z, 0.0);
    v.xy += vec2(v.x >= 0.0 ? -t : t, v.y >= 0.0 ? -t : t);
    return normalize(v);
}
void main() {
    vec3 p = u_lo + mix(a_p0, a_p1, u_mix) * u_ext;
    vec3 n = mix(oct(a_n0), oct(a_n1), u_mix);
    // the head and the neck turn, more towards the nose
    float t = smoothstep(u_look.x, u_look.y, p.x) * u_look.z;
    float c = cos(t), s = sin(t);
    vec3 o = vec3(u_look.x, 0.0, 0.0);
    vec3 r = p - o;
    p = o + vec3(c * r.x + s * r.z, r.y, -s * r.x + c * r.z);
    n = vec3(c * n.x + s * n.z, n.y, -s * n.x + c * n.z);
    vec3 v = u_rot * (p - vec3(u_lo.x + u_ext.x * 0.5, 0.0, 0.0));
    v_n = u_rot * n;
    v_uv = a_uv;
    float k = u_at.z / (1.0 - clamp(v.z * u_at.z * 0.45, -0.7, 0.6));
    vec2 q = vec2(u_at.x, u_at.y) + vec2(v.x * k * 9.0 / 16.0, v.y * k * u_at.w);
    vec2 w = vec2((q.x - (u_crop.z < 0.0 ? 1.0 - u_crop.x : u_crop.x)) / abs(u_crop.z), (q.y - u_crop.y) / u_crop.w);
    gl_Position = vec4(w * 2.0 - 1.0, clamp(-v.z * u_at.z * 0.3, -0.98, 0.98), 1.0);
}"""
        const val BFS = """#version 300 es
precision highp float;
uniform sampler2D u_plate, u_aux, u_skin;
uniform mediump sampler2D u_soft;
uniform vec2 u_res;
uniform vec4 u_crop;
uniform vec4 u_how;     // nearness that hides it, fog, firelight, alpha
uniform vec2 u_mode;    // mirrored in water, under the ice
uniform vec4 u_light;
uniform vec3 u_night, u_fire;
uniform float u_k, u_time;
in vec2 v_uv;
in vec3 v_n;
out vec4 o;
vec2 T(vec2 q) { return vec2(q.x, 1.0 - q.y); }
void main() {
    vec2 s = gl_FragCoord.xy / u_res;
    vec2 q = u_crop.xy + s * u_crop.zw;
    vec4 ax = texture(u_aux, T(q));
    float cover = 1.0 - smoothstep(u_how.x - 0.03, u_how.x + 0.03, ax.r);
    if (u_mode.x + u_mode.y > 0.5) cover = ax.g;
    float a = cover * u_how.w;
    if (a < 0.01) discard;
    vec3 n = normalize(v_n);
    if (!gl_FrontFacing && u_mode.x < 0.5) n = n.z < 0.0 ? -n : n;
    float side = sign(u_crop.z);
    // the picture's own light: what is behind it, and what falls on it from where each part of it faces
    vec3 air = texture(u_soft, s).rgb;
    vec3 from = textureLod(u_plate, T(q + vec2(n.x * side, n.y) * vec2(0.13, 0.22)), 4.5).rgb;
    vec3 skin = texture(u_skin, v_uv).rgb;
    float up = n.y * 0.5 + 0.5;
    float rim = pow(1.0 - min(abs(n.z), 1.0), 2.2);
    vec3 c = skin * (air * 0.30 + from * (0.30 + 0.55 * up)) + from * rim * (0.35 + 0.65 * up) * 0.85;
    float fl = 0.88 + 0.12 * sin(u_time * 9.0) * sin(u_time * 5.3 + 1.0);
    c += skin * u_fire * u_how.z * fl * max(0.0, 0.35 - 0.35 * n.y + 0.55 * n.z) * u_light.y;
    c = mix(c, air * 0.92, u_how.y);
    c = mix(u_night * dot(c, vec3(0.3, 0.55, 0.15)), c, u_light.x);
    if (u_mode.y > 0.5) c = air * vec3(0.05, 0.10, 0.16) + from * rim * 0.10;
    // the last pixels of its outline melt into the light behind it
    a *= smoothstep(-0.10, 0.12, abs(n.z));
    o = vec4(c * a * u_k, a);
}"""
        const val LFS = """#version 300 es
precision mediump float;
uniform sampler2D u_t;
uniform highp vec2 u_res;
out vec4 o;
void main() {
    // two looks between four pixels each: outlines without steps
    highp vec2 p = gl_FragCoord.xy / u_res;
    highp vec2 d = vec2(0.5, 0.0) / u_res.x;
    o = 0.5 * (texture(u_t, p - d) + texture(u_t, p + d + vec2(0.0, 0.5 / u_res.y)));
}"""
        const val GVS = """#version 300 es
layout(location = 0) in vec4 a_p;
layout(location = 1) in vec4 a_c;
out vec2 v_d;
out vec4 v_c;
void main() { v_d = a_p.zw; v_c = a_c; gl_Position = vec4(a_p.xy, 0.0, 1.0); }"""
        const val GFS = """#version 300 es
precision mediump float;
in vec2 v_d;
in vec4 v_c;
out vec4 o;
void main() {
    float d = length(v_d); float r = abs(v_c.a);
    float a = clamp(r + 0.5 - d, 0.0, 1.0);
    if (v_c.a < 0.0) a += 0.35 * exp(-d / r * 1.1) * clamp(1.0 - d / (r * 5.0), 0.0, 1.0);
    o = vec4(v_c.rgb * a, 0.0);
}"""
    }
}
