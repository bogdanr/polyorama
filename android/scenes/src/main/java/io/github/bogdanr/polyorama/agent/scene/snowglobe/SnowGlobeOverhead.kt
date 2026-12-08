package io.github.bogdanr.polyorama.agent.scene.snowglobe

import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.scene.Gl
import io.github.bogdanr.polyorama.core.room.Cabin
import io.github.bogdanr.polyorama.core.scene.Rnd
import io.github.bogdanr.polyorama.core.snowglobe.Fireworks
import io.github.bogdanr.polyorama.core.snowglobe.SnowGlobe
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The Snow Globe overhead and underfoot (owner 2026-12-08: ceiling and floor projectors for the holidays, "it will
 * cover only a part of the floor and the ceiling, maybe 20%... you need to make it flexible").
 *
 * Nothing here is laid out for a picture: everything lives in the room, round the eye in the middle of it (the same
 * eye the walls are drawn for, [Cabin.View]), and each picture shows the part of it it looks at. Wherever a projector
 * lands, however many there are, they agree with each other and with the walls.
 *
 *  - **Overhead:** the night sky straight up: stars between thin drifting clouds (a blizzard's lamplit overcast),
 *    snow coming down towards you out of the dark (small and far at first, growing as it falls past), a shooting
 *    star now and then, the fireworks of the moments and of midnight bursting overhead.
 *  - **Underfoot:** a street lamp's pool of light on fresh snow (fading to black before the picture's edges), its
 *    drifts and grain; glints that come and go; flakes landing; now and then someone unseen walks across and their
 *    boot prints (a photograph, tools/snowglobe/bootprint.py) slowly fill with snow.
 *
 * The picture's edges fade on every side: a patch of the ceiling or the floor, not a screen.
 */
internal class SnowGlobeOverhead {
    /** The walls' sparkle renderer (points: a hot core and a halo, added). */
    interface Points {
        fun add(x: Double, y: Double, size: Float, r: Float, g: Float, b: Float, a: Float)
        fun flush()
    }

    private var groundProg = 0
    private var blitProg = 0
    private var printProg = 0
    private var cloudProg = 0
    private var overProg = 0
    private var flakeProg = 0
    private var cTex = 0
    private var cFbo = 0
    private var cW = 0; private var cH = 0
    private var flakeVao = 0
    private var flakeVbo = 0
    private val flakeBuf = java.nio.ByteBuffer.allocateDirect(MAX_FLAKES * 4 * 4).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer()
    private var flakeN = 0
    private val cU = HashMap<String, Int>()
    private var gTex = 0
    private var gFbo = 0
    private var gKey = ""
    private var vao = 0
    private val gU = HashMap<String, Int>()
    private val bU = HashMap<String, Int>()
    private val pU = HashMap<String, Int>()

    fun created(vaoShared: Int) {
        vao = vaoShared
        groundProg = Gl.program(VS_PIC, FS_GROUND)
        for (n in listOf("u_r", "u_u", "u_i", "u_v")) gU[n] = glGetUniformLocation(groundProg, n)
        blitProg = Gl.program(VS_PIC, FS_BLIT)
        for (n in listOf("u_tex", "u_edge", "u_gain")) bU[n] = glGetUniformLocation(blitProg, n)
        printProg = Gl.program(VS_PRINT, FS_PRINT)
        for (n in listOf("u_c", "u_ax", "u_size", "u_a", "u_asp", "u_left", "u_tex")) pU[n] = glGetUniformLocation(printProg, n)
        cloudProg = Gl.program(VS_PIC, FS_CLOUD)
        for (n in listOf("u_r", "u_u", "u_i", "u_v", "u_c")) cU[n] = glGetUniformLocation(cloudProg, n)
        overProg = Gl.program(VS_PIC, FS_OVER)
        flakeProg = Gl.program(VS_FLAKE, FS_FLAKE)
        flakeVao = IntArray(1).also { glGenVertexArrays(1, it, 0) }[0]
        flakeVbo = IntArray(1).also { glGenBuffers(1, it, 0) }[0]
        glBindVertexArray(flakeVao)
        glBindBuffer(GL_ARRAY_BUFFER, flakeVbo)
        glBufferData(GL_ARRAY_BUFFER, MAX_FLAKES * 4 * 4, null, GL_DYNAMIC_DRAW)
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 3, GL_FLOAT, false, 16, 0)
        glEnableVertexAttribArray(1); glVertexAttribPointer(1, 1, GL_FLOAT, false, 16, 12)
        glBindVertexArray(0)
        gTex = 0; gFbo = 0; gKey = ""; cTex = 0; cFbo = 0; cW = 0; cH = 0
    }

    fun stopped() {
        if (gFbo != 0) glDeleteFramebuffers(1, intArrayOf(gFbo), 0)
        if (gTex != 0) glDeleteTextures(1, intArrayOf(gTex), 0)
        if (cFbo != 0) glDeleteFramebuffers(1, intArrayOf(cFbo), 0)
        if (cTex != 0) glDeleteTextures(1, intArrayOf(cTex), 0)
        gFbo = 0; gTex = 0; gKey = ""; cFbo = 0; cTex = 0; cW = 0; cH = 0
    }

    // --- The eye and the picture ------------------------------------------------------------------------------

    private val b = DoubleArray(9)
    private var dist = 0.55; private var across = 0.0; private var rise = 0.0; private var asp = 0.5625
    private val q = DoubleArray(3)

    private fun look(v: Cabin.View, aspect: Double) {
        System.arraycopy(v.basis(), 0, b, 0, 9)
        dist = v.dist; across = v.across; rise = v.rise; asp = aspect
    }

    /**
     * A point of the room (eye at 0; x right, y up, z ahead; picture widths) on this picture: [q] = x, y (0..1, y
     * down), and picture widths per room unit there. False when it is behind the eye.
     */
    private fun project(x: Double, y: Double, z: Double): Boolean {
        val d = x * b[6] + y * b[7] + z * b[8]
        if (d <= 1e-4) return false
        val px = (x * b[0] + y * b[1] + z * b[2]) * dist / d - across
        val py = (x * b[3] + y * b[4] + z * b[5]) * dist / d - rise
        q[0] = px + 0.5
        q[1] = (asp / 2 - py) / asp
        q[2] = dist / d
        return true
    }

    private fun inside(m: Double = 0.05) = q[0] > -m && q[0] < 1 + m && q[1] > -m && q[1] < 1 + m

    // --- The frame --------------------------------------------------------------------------------------------

    fun draw(v: Cabin.View, up: Boolean, seed: Long, tS: Double, w: Int, h: Int, snow: Int, occ: SnowGlobe.Occasion,
             moment: SnowGlobe.Running?, cued: SnowGlobe.Cued?, sinceNewYear: Double, pts: Points, print: Int = 0): Int {
        look(v, h.toDouble() / w)
        glClearColor(0f, 0f, 0f, 1f)
        glClear(GL_COLOR_BUFFER_BIT)
        return if (up) sky(seed, tS, w, h, snow, occ, moment, cued, sinceNewYear, pts) else ground(seed, tS, w, h, snow, cued, pts, print)
    }

    private fun sky(seed: Long, tS: Double, w: Int, h: Int, snow: Int, occ: SnowGlobe.Occasion, moment: SnowGlobe.Running?,
                    cued: SnowGlobe.Cued?, sinceNewYear: Double, pts: Points): Int {
        val px = h / 720f
        val blizzard = snow == SnowGlobe.BLIZZARD
        // Stars between the clouds in light snow (none through a blizzard's overcast): the sky above 20 degrees, the
        // same stars wherever the picture looks, each its own colour, the faint ones many and the bright ones few.
        if (!blizzard) for (i in 0 until 700) {
            val ya = 0.34 + 0.66 * Rnd.unit(seed, 9801, i.toLong())
            val az = 2 * PI * Rnd.unit(seed, 9802, i.toLong())
            val r = sqrt(1 - ya * ya)
            if (!project(r * sin(az), ya, r * cos(az)) || !inside()) continue
            val mag = Rnd.unit(seed, 9803, i.toLong())
            val tw = (0.75 + 0.25 * sin(tS * (1.3 + 2.0 * mag) + i)).toFloat()
            val bright = (0.15 + 0.85 * mag * mag * mag * mag).toFloat()
            val hot = Rnd.unit(seed, 9804, i.toLong()).toFloat() // blue-white .. orange
            pts.add(q[0], q[1], (1.6f + 3.4f * bright) * px, 0.75f + 0.25f * hot, 0.82f + 0.06f * hot, 1f - 0.35f * hot, 0.6f * bright * tw)
        }
        pts.flush()
        clouds(seed, tS, w, h, blizzard)
        // A shooting star now and then: a streak across the top of the sky.
        val slot = floor(tS / 47.0).toLong()
        val st = tS - slot * 47.0 - 47.0 * 0.6 * Rnd.unit(seed, 9810, slot)
        if (!blizzard && st in 0.0..1.6) {
            val a0 = 2 * PI * Rnd.unit(seed, 9811, slot); val a1 = a0 + 0.5 + Rnd.unit(seed, 9812, slot)
            val e0 = 0.9 + 0.4 * Rnd.unit(seed, 9813, slot); val e1 = e0 - 0.35
            for (k in 0 until 28) {
                val p = (st / 1.6 - k * 0.012).coerceIn(0.0, 1.0)
                val az = a0 + (a1 - a0) * p; val el = e0 + (e1 - e0) * p
                if (!project(cos(el) * sin(az), sin(el), cos(el) * cos(az)) || !inside()) continue
                pts.add(q[0], q[1], (3.2f - k * 0.08f) * px, 0.9f, 0.95f, 1f, (sin(PI * st / 1.6) * (1 - k / 28.0)).toFloat())
            }
        }
        // Fireworks overhead: the moment's shells, someone's, and midnight's, burst high above the room.
        val shells = ArrayList<Fireworks.Shell>()
        if (moment?.moment == SnowGlobe.Moment.FIREWORKS) shells += Fireworks.shells(seed, moment)
        if (cued?.cue == SnowGlobe.Cue.FIREWORK) shells += Fireworks.cued(seed, cued.startS, cued.az)
        if (occ == SnowGlobe.Occasion.NEW_YEAR && sinceNewYear > -5 && sinceNewYear < SnowGlobe.FINALE_S + 5) {
            val mid = tS - sinceNewYear
            for (sh in Fireworks.finale(seed, sinceNewYear))
                shells += Fireworks.Shell(sh.id, sh.launchS + mid, sh.burstS + mid, sh.az, sh.el, sh.color, sh.color2, sh.size, sh.kind, sh.crackle)
        }
        for (sh in shells) burst(sh, tS, px, pts)
        pts.flush()
        // Snow coming down towards the eye.
        flakes(seed, tS, snow, px, w, cued)
        feather(w, h)
        return 3
    }

    /**
     * The cloud overhead, a layer high above the room drifting with the wind (drawn small and stretched: clouds are
     * soft). Light snow: thin broken cloud, silvered by the moon, the stars between. Blizzard: overcast, lit from
     * below by the village's lights (the warm grey of a snowy night sky).
     */
    private fun clouds(seed: Long, tS: Double, w: Int, h: Int, blizzard: Boolean) {
        val cw = max(64, w / 4); val ch = max(36, h / 4)
        if (cTex == 0 || cw != cW || ch != cH) {
            if (cTex == 0) {
                cTex = IntArray(1).also { glGenTextures(1, it, 0) }[0]
                cFbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
            }
            glBindTexture(GL_TEXTURE_2D, cTex)
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, cw, ch, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
            glBindFramebuffer(GL_FRAMEBUFFER, cFbo)
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, cTex, 0)
            cW = cw; cH = ch
        }
        glBindFramebuffer(GL_FRAMEBUFFER, cFbo)
        glViewport(0, 0, cw, ch)
        glDisable(GL_BLEND)
        glUseProgram(cloudProg)
        glUniform3f(cU.getValue("u_r"), b[0].toFloat(), b[1].toFloat(), b[2].toFloat())
        glUniform3f(cU.getValue("u_u"), b[3].toFloat(), b[4].toFloat(), b[5].toFloat())
        glUniform3f(cU.getValue("u_i"), b[6].toFloat(), b[7].toFloat(), b[8].toFloat())
        glUniform4f(cU.getValue("u_v"), dist.toFloat(), across.toFloat(), rise.toFloat(), asp.toFloat())
        val dir = io.github.bogdanr.polyorama.core.scene.Wind.dir(seed)
        val drift = tS * (if (blizzard) 0.06 else 0.012)
        // Kept small: a float uniform loses the drift's fine steps after hours of running.
        val ox = ((drift * dir) % 512.0).toFloat(); val oz = ((drift * 0.35) % 512.0).toFloat()
        glUniform4f(cU.getValue("u_c"), ox, oz, if (blizzard) 0.92f else 0.38f, if (blizzard) 1f else 0f)
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        Gl.bindTarget()
        glViewport(0, 0, w, h)
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        glUseProgram(overProg)
        glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, cTex)
        glUniform1i(glGetUniformLocation(overProg, "u_tex"), 0)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    }

    /** One shell seen from below: a sphere of stars opening high overhead, sinking as it burns. */
    private fun burst(sh: Fireworks.Shell, tS: Double, px: Float, pts: Points) {
        if (tS < sh.burstS || tS > sh.burstS + sh.lifeS) return
        val tau = tS - sh.burstS
        val el = 1.0 + 0.45 * Rnd.unit(sh.id, 9820, 0)
        val far = 14.0 // close enough overhead to fill a good part of the sky
        val cx = far * cos(el) * sin(sh.az); val cy = far * sin(el); val cz = far * cos(el) * cos(sh.az)
        val col = Fireworks.COLORS[sh.color]; val col2 = Fireworks.COLORS[sh.color2]
        val n = if (sh.kind == Fireworks.Kind.WILLOW) 70 else 110
        val radius = 5.5 * sh.size
        if (tau < 0.3 && project(cx, cy, cz) && inside(0.5))
            pts.add(q[0], q[1], (260f * (1 - tau.toFloat() / 0.3f)) * px, col[0], col[1], col[2], 0.3f * (1 - tau.toFloat() / 0.3f))
        val drag = if (sh.kind == Fireworks.Kind.WILLOW) 1.6 else 2.4
        val grav = if (sh.kind == Fireworks.Kind.WILLOW) 1.6 else 0.8
        for (i in 0 until n) {
            val u1 = Rnd.unit(sh.id, 1, i.toLong()); val u2 = Rnd.unit(sh.id, 2, i.toLong())
            val zz = 2 * u1 - 1; val ph = 2 * PI * u2; val rr = sqrt(1 - zz * zz)
            val dx = rr * cos(ph); val dy = zz; val dz = rr * sin(ph)
            for (k in 0 until 3) {
                val tt = (tau - k * 0.05).coerceAtLeast(0.0)
                val reach = (1 - kotlin.math.exp(-drag * tt)) / (1 - kotlin.math.exp(-drag * 1.2)) * radius
                if (!project(cx + dx * reach, cy + dy * reach - grav * tt * tt * 0.5, cz + dz * reach) || !inside()) continue
                val fade = (1 - tau / sh.lifeS).coerceIn(0.0, 1.0)
                val c = if (sh.kind == Fireworks.Kind.CROSSETTE && tau > 0.9) col2 else col
                val mixC = (tau / sh.lifeS).toFloat()
                pts.add(q[0], q[1], (8f - k * 2f) * px, c[0] * (1 - mixC * 0.3f) + 0.3f * mixC, c[1] * (1 - mixC * 0.55f), c[2] * (1 - mixC * 0.8f),
                    (Math.pow(fade, 1.4) * (1 - k / 3.0)).toFloat())
            }
        }
    }

    /**
     * Flakes in the air round the room, falling past the eye: far up they are dots near the middle of the sky, close
     * by they are soft discs sliding out towards the picture's edges. Blizzard: many more, blown sideways.
     */
    private fun flakes(seed: Long, tS: Double, snow: Int, px: Float, w: Int, cued: SnowGlobe.Cued?) {
        val blizzard = snow == SnowGlobe.BLIZZARD
        val n = if (blizzard) 1000 else 240
        flakeBuf.position(0); flakeN = 0
        // Mostly in the last metres above the eye: that is where a flake is big enough to tell from a star.
        val top = 2.6; val bottom = 0.12; val span = top - bottom
        val fall = if (blizzard) 0.55 else 0.22
        val wind = if (blizzard) 0.45 else 0.05
        val dir = io.github.bogdanr.polyorama.core.scene.Wind.dir(seed)
        val shake = if (cued?.cue == SnowGlobe.Cue.SHAKE) (1 - cued.p) else 0.0
        for (i in 0 until n) {
            val u = Rnd.unit(seed, 9830, i.toLong()); val v = Rnd.unit(seed, 9831, i.toLong()); val ph = Rnd.unit(seed, 9832, i.toLong())
            val sp = fall * (0.7 + 0.6 * Rnd.unit(seed, 9833, i.toLong()))
            val rBox = 0.5 + 1.6 * Rnd.unit(seed, 9834, i.toLong())
            val run = (tS * sp + ph * span) % span
            val y = top - run
            val age = run / sp
            var x = (u * 2 - 1) * rBox + dir * wind * age + 0.05 * sin(age * 1.3 + ph * 20)
            var z = (v * 2 - 1) * rBox + 0.05 * cos(age * 1.1 + ph * 30)
            if (shake > 0) { x += shake * 0.6 * sin(tS * 2 + ph * 40); z += shake * 0.6 * cos(tS * 2.3 + ph * 50) }
            x = ((x + rBox) % (2 * rBox) + 2 * rBox) % (2 * rBox) - rBox
            if (!project(x, y, z) || !inside()) continue
            // A flake 3 % of a picture width across where the picture is, as big as it looks from here; out of focus
            // (a soft disc) when it is close. Faded in at the top, out as it passes the eye and where the wind wraps it.
            val size = (0.03 * q[2] * w).toFloat().coerceIn(3.5f * px, 80f * px)
            val wrap = min(1.0, (rBox - kotlin.math.abs(x)) / (0.15 * rBox))
            val a = (min(1.0, (top - y) / 0.8) * min(1.0, (y - bottom) / 0.35) * wrap * 0.85).toFloat()
            if (a <= 0.01f || flakeN >= MAX_FLAKES) continue
            flakeBuf.put(q[0].toFloat() * 2 - 1).put(1 - q[1].toFloat() * 2).put(size).put(a)
            flakeN++
        }
        if (flakeN == 0) return
        flakeBuf.position(0)
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        glUseProgram(flakeProg)
        glUniform1f(glGetUniformLocation(flakeProg, "u_px"), px)
        glBindVertexArray(flakeVao)
        glBindBuffer(GL_ARRAY_BUFFER, flakeVbo)
        glBufferSubData(GL_ARRAY_BUFFER, 0, flakeN * 16, flakeBuf)
        glDrawArrays(GL_POINTS, 0, flakeN)
        glBindVertexArray(vao)
    }

    // --- Underfoot ---------------------------------------------------------------------------------------------

    private fun ground(seed: Long, tS: Double, w: Int, h: Int, snow: Int, cued: SnowGlobe.Cued?, pts: Points, print: Int): Int {
        // The snow itself: drawn once for this picture's place (it never moves), then copied every frame.
        val key = "$w|$h|${b.joinToString(",") { "%.4f".format(it) }}|$dist|$across|$rise"
        if (key != gKey || gTex == 0) {
            if (gTex == 0) {
                gTex = IntArray(1).also { glGenTextures(1, it, 0) }[0]
                gFbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
            }
            glBindTexture(GL_TEXTURE_2D, gTex)
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST)
            glBindFramebuffer(GL_FRAMEBUFFER, gFbo)
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, gTex, 0)
            glViewport(0, 0, w, h)
            glDisable(GL_BLEND)
            glUseProgram(groundProg)
            glUniform3f(gU.getValue("u_r"), b[0].toFloat(), b[1].toFloat(), b[2].toFloat())
            glUniform3f(gU.getValue("u_u"), b[3].toFloat(), b[4].toFloat(), b[5].toFloat())
            glUniform3f(gU.getValue("u_i"), b[6].toFloat(), b[7].toFloat(), b[8].toFloat())
            glUniform4f(gU.getValue("u_v"), dist.toFloat(), across.toFloat(), rise.toFloat(), asp.toFloat())
            glBindVertexArray(vao)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            Gl.bindTarget()
            glViewport(0, 0, w, h)
            gKey = key
        }
        glDisable(GL_BLEND)
        glUseProgram(blitProg)
        glUniform1i(bU.getValue("u_tex"), 0)
        glUniform1f(bU.getValue("u_edge"), EDGE)
        glUniform1f(bU.getValue("u_gain"), 1f)
        glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, gTex)
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        if (print != 0) footprints(seed, tS, snow, print)
        sparkles(seed, tS, snow, h, cued, pts)
        feather(w, h)
        return 4
    }

    /** Where the floor picture's corners fall on the ground (room units): its box, to place things in. */
    private fun footprintBox(): DoubleArray {
        var x0 = 1e9; var x1 = -1e9; var z0 = 1e9; var z1 = -1e9
        for (cx in doubleArrayOf(-0.5, 0.5)) for (cy in doubleArrayOf(-asp / 2, asp / 2)) {
            val x = b[6] * dist + b[0] * (cx + across) + b[3] * (cy + rise)
            val z = b[8] * dist + b[2] * (cx + across) + b[5] * (cy + rise)
            x0 = min(x0, x); x1 = max(x1, x); z0 = min(z0, z); z1 = max(z1, z)
        }
        return doubleArrayOf(x0, x1, z0, z1)
    }

    /** The lamp's pool at a point of the picture (as [FS_GROUND] lights it): 1 in the middle, 0 at its rim. */
    private fun poolAt(x: Double, y: Double): Double {
        val dx = (x - 0.5) / 1.5 / (0.42 * asp); val dy = (y - 0.5) * asp / (0.42 * asp)
        val r = sqrt(dx * dx + dy * dy)
        val t = ((r - 0.75) / 0.4).coerceIn(0.0, 1.0)
        return kotlin.math.exp(-r * r * 1.5) * (1 - t * t * (3 - 2 * t))
    }

    /** Glints that come and go on the snow, and flakes landing (more and faster in a blizzard, a flurry when shaken). */
    private fun sparkles(seed: Long, tS: Double, snow: Int, h: Int, cued: SnowGlobe.Cued?, pts: Points) {
        val px = h / 720f
        val box = footprintBox()
        val gy = -dist
        val cell = 0.018
        val i0 = floor(box[0] / cell).toLong(); val i1 = floor(box[1] / cell).toLong()
        val j0 = floor(box[2] / cell).toLong(); val j1 = floor(box[3] / cell).toLong()
        if ((i1 - i0) * (j1 - j0) < 400_000) for (i in i0..i1) for (j in j0..j1) {
            val k = i * 73856093L xor j * 19349663L
            val hs = Rnd.unit(seed, 9840, k)
            if (hs < 0.988) continue
            val tw = Math.pow(max(0.0, sin(tS * (0.5 + 1.5 * Rnd.unit(seed, 9841, k)) + hs * 300)), 20.0)
            if (tw < 0.02) continue
            if (!project((i + 0.5) * cell, gy, (j + 0.5) * cell) || !inside(0.0)) continue
            val lit = poolAt(q[0], q[1])
            if (lit < 0.05) continue
            pts.add(q[0], q[1], 4.5f * px, 1f, 0.95f, 0.85f, (0.9 * tw * lit).toFloat())
        }
        // Flakes settling: a soft dot that appears and fades.
        val blizzard = snow == SnowGlobe.BLIZZARD
        val n = if (blizzard) 90 else 24
        val life = 1.6
        val shake = if (cued?.cue == SnowGlobe.Cue.SHAKE) (1 - cued.p) * 3 else 0.0
        for (i in 0 until (n * (1 + shake)).toInt()) {
            val per = life * (0.7 + 0.6 * Rnd.unit(seed, 9850, i.toLong()))
            val slot = floor((tS + i * 0.37) / per).toLong()
            val age = (tS + i * 0.37) - slot * per
            val x = box[0] + (box[1] - box[0]) * Rnd.unit(seed, 9851, slot * 1000 + i)
            val z = box[2] + (box[3] - box[2]) * Rnd.unit(seed, 9852, slot * 1000 + i)
            if (!project(x, gy, z) || !inside(0.0)) continue
            val a = (sin(PI * age / per) * 0.45 * poolAt(q[0], q[1])).toFloat()
            pts.add(q[0], q[1], 3.2f * px, 1f, 0.95f, 0.88f, a)
        }
        pts.flush()
    }

    /**
     * Someone walks across now and then (every [WALK_EVERY_S], a straight line through this picture's patch of
     * ground); their footprints stay and slowly fill with snow (faster in a blizzard).
     */
    private fun footprints(seed: Long, tS: Double, snow: Int, print: Int) {
        val fillS = if (snow == SnowGlobe.BLIZZARD) 40.0 else 150.0
        val box = footprintBox()
        val cxw = (box[0] + box[1]) / 2; val czw = (box[2] + box[3]) / 2
        val reach = max(box[1] - box[0], box[3] - box[2]) * 0.8 + 0.5
        glEnable(GL_BLEND)
        glBlendFunc(GL_DST_COLOR, GL_SRC_COLOR) // dst * src * 2: the sprite holds what the print does to the snow, / 2
        glUseProgram(printProg)
        glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, print)
        glUniform1i(pU.getValue("u_tex"), 0)
        glBindVertexArray(vao)
        val s0 = floor((tS - fillS) / WALK_EVERY_S).toLong() - 1
        val s1 = floor(tS / WALK_EVERY_S).toLong()
        for (slot in s0..s1) {
            if (slot < 0) continue
            val start = slot * WALK_EVERY_S + WALK_EVERY_S * 0.5 * Rnd.unit(seed, 9860, slot)
            if (tS < start) continue
            val ang = 2 * PI * Rnd.unit(seed, 9861, slot)
            // Across the lit middle of the patch: a walk at its edge would be lost in the dark.
            val off = (Rnd.unit(seed, 9862, slot) - 0.5) * min(box[1] - box[0], box[3] - box[2]) * 0.5
            val dx = cos(ang); val dz = sin(ang)
            // The line through the patch, offset across it; walked from one end at a stroll.
            val ox = cxw - dx * reach - dz * off; val oz = czw - dz * reach + dx * off
            val step = 0.25; val speed = 0.6
            val steps = (2 * reach / step).toInt()
            for (k in 0 until steps) {
                val at = start + k * step / speed
                if (at > tS) break
                val left = if (k % 2 == 0) 1.0 else -1.0
                val fx = ox + dx * k * step - dz * 0.05 * left
                val fz = oz + dz * k * step + dx * 0.05 * left
                if (!project(fx, -dist, fz) || !inside(0.1)) continue
                val c = doubleArrayOf(q[0], q[1], q[2])
                if (!project(fx + dx * 0.1, -dist, fz + dz * 0.1)) continue
                val ax = (q[0] - c[0]).toFloat(); val ay = (q[1] - c[1]).toFloat()
                val a = (1 - (tS - at) / fillS).coerceIn(0.0, 1.0).toFloat()
                if (a <= 0.01f) continue
                glUniform2f(pU.getValue("u_c"), c[0].toFloat(), c[1].toFloat())
                glUniform2f(pU.getValue("u_ax"), ax, ay)
                // A boot about 11 cm long and 4 wide where a picture width is a couple of metres.
                // The sprite (the print and a margin round it, toe right) ~26 cm long: a print of ~23 cm.
                glUniform2f(pU.getValue("u_size"), 0.66f, 0.66f / PRINT_ASPECT)
                glUniform1f(pU.getValue("u_left"), if (left > 0) 1f else 0f)
                glUniform1f(pU.getValue("u_asp"), asp.toFloat())
                glUniform1f(pU.getValue("u_a"), a)
                glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            }
        }
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
    }

    /** Every edge fades: a patch of the ceiling or the floor, not a screen. */
    private fun feather(w: Int, h: Int) {
        glEnable(GL_BLEND)
        glBlendFunc(GL_ZERO, GL_SRC_COLOR)
        glUseProgram(blitProg)
        glUniform1f(bU.getValue("u_edge"), EDGE)
        glUniform1f(bU.getValue("u_gain"), -1f) // the edge mask alone
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
    }

    private companion object {
        const val EDGE = 0.05f
        const val MAX_FLAKES = 1400
        const val WALK_EVERY_S = 45.0
        /** The boot print sprite's width / height (tools/snowglobe/bootprint.py: 320 x 201). */
        const val PRINT_ASPECT = 320f / 201f

        const val VS_PIC = """#version 300 es
out vec2 v_p;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    v_p = vec2(c.x, 1.0 - c.y);
    gl_Position = vec4(c * 2.0 - 1.0, 0.0, 1.0);
}"""

        /**
         * Fresh snow on the ground at night, where this picture falls on the floor: soft drifts and a fine grain (value
         * noise in room units, so the snow is the same wherever a projector lands), lit by the moon low from the back.
         */
        const val FS_GROUND = """#version 300 es
precision highp float;
in vec2 v_p;
uniform vec3 u_r, u_u, u_i;
uniform vec4 u_v;   // dist, across, rise, picture h / w
out vec4 o;
// The snow is the room's (the same wherever a projector lands); the light is this picture's: a lamp above its
// middle makes a warm pool that fades into the moonlit dark at its edges (a patch of the floor, not a screen).
float hash(vec2 p) { vec3 p3 = fract(vec3(p.xyx) * 0.1031); p3 += dot(p3, p3.yzx + 33.33); return fract((p3.x + p3.y) * p3.z); }
float noise(vec2 p) {
    vec2 i = floor(p), f = fract(p);
    vec2 u = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + vec2(1, 0)), u.x), mix(hash(i + vec2(0, 1)), hash(i + vec2(1, 1)), u.x), u.y);
}
float fbm(vec2 p) { float s = 0.0, a = 0.5; for (int k = 0; k < 5; k++) { s += a * noise(p); p *= 2.03; a *= 0.5; } return s; }
float height(vec2 g) {
    // Fresh snow is smooth: soft drifts, and over them the faintest undulation.
    return fbm(g * 0.9) * 0.6 + fbm(g * 3.2 + 7.0) * 0.12 + noise(g * 14.0) * 0.01;
}
void main() {
    float x = v_p.x - 0.5;
    float y = u_v.w * 0.5 - v_p.y * u_v.w;
    vec3 p = u_i * u_v.x + u_r * (x + u_v.y) + u_u * (y + u_v.z);
    vec2 g = p.xz;
    float e = 0.004;
    float h0 = height(g);
    vec3 n = normalize(vec3(-(height(g + vec2(e, 0.0)) - h0) / e * 0.3, 1.0, -(height(g + vec2(0.0, e)) - h0) / e * 0.3));
    // The lamp hangs above the picture's middle; its pool fades to black before the picture's edges (a patch of lit
    // snow on the floor, never a lit rectangle), wider than tall like the picture.
    vec2 d = vec2((v_p.x - 0.5) / 1.5, (v_p.y - 0.5) * u_v.w) / (0.42 * u_v.w);
    float r = length(d);
    float pool = exp(-r * r * 1.5) * (1.0 - smoothstep(0.75, 1.15, r));
    vec3 c0 = u_i * u_v.x + u_r * u_v.y + u_u * u_v.z;
    vec3 lamp = vec3(c0.x, c0.y + u_v.x * 0.7, c0.z);
    vec3 toLamp = normalize(lamp - p);
    float lit = max(dot(n, toLamp), 0.0);
    lit = lit * lit;
    // Lamplit crests warm white, the hollows and the shadowed sides of the ripples the sky's blue.
    vec3 col = vec3(1.0, 0.91, 0.78) * pool * (0.12 + 0.88 * lit) * 0.78;
    col += vec3(0.30, 0.40, 0.66) * 0.12 * sqrt(pool) * (1.0 - lit * 0.7);
    // Its grain: crystals each catching the light a little differently, finer than a pixel (the moving glints are
    // drawn on top).
    col *= 0.975 + 0.05 * hash(floor(g * 700.0));
    o = vec4(col, 1.0);
}"""

        /**
         * The cloud layer [CLOUD_H] up, where this picture's ray meets it (so every ceiling projector sees the same
         * sky): rgb premultiplied, a = cover. u_c: drift x, z; cover; 0 moonlit broken cloud .. 1 lamplit overcast.
         */
        const val FS_CLOUD = """#version 300 es
precision highp float;
in vec2 v_p;
uniform vec3 u_r, u_u, u_i;
uniform vec4 u_v;
uniform vec4 u_c;
out vec4 o;
float hash(vec2 p) { vec3 p3 = fract(vec3(p.xyx) * 0.1031); p3 += dot(p3, p3.yzx + 33.33); return fract((p3.x + p3.y) * p3.z); }
float noise(vec2 p) {
    vec2 i = floor(p), f = fract(p);
    vec2 u = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + vec2(1, 0)), u.x), mix(hash(i + vec2(0, 1)), hash(i + vec2(1, 1)), u.x), u.y);
}
float fbm(vec2 p) { float s = 0.0, a = 0.5; for (int k = 0; k < 5; k++) { s += a * noise(p); p = p * 2.07 + vec2(1.7, 9.2); a *= 0.5; } return s; }
void main() {
    float x = v_p.x - 0.5;
    float y = u_v.w * 0.5 - v_p.y * u_v.w;
    vec3 p = u_i * u_v.x + u_r * (x + u_v.y) + u_u * (y + u_v.z);
    if (p.y < 0.02) { o = vec4(0.0); return; }
    vec2 g = p.xz / p.y * 6.0 * 0.22 + u_c.xy;
    float n = fbm(g);
    float detail = fbm(g * 3.1 + vec2(u_c.x * 0.6, 0.0));
    float cover = smoothstep(1.0 - u_c.z - 0.12, 1.0 - u_c.z + 0.28, n * 0.8 + detail * 0.35);
    // Light snow: thin cloud, its thick parts dark, its edges catching the moon. Blizzard: the snowstorm's low sky,
    // warm grey from the street lamps under it, darker where the cloud is thick.
    vec3 moon = vec3(0.16, 0.18, 0.24) * (0.5 + 0.9 * (1.0 - cover)) * (0.7 + 0.5 * detail);
    float bill = smoothstep(0.3, 0.85, n * 0.75 + detail * 0.45);
    vec3 town = vec3(0.19, 0.14, 0.10) * (0.3 + 0.95 * bill);
    vec3 col = mix(moon, town, u_c.w);
    // The cloud thins out towards the picture's sides and corners: a glimpse of the sky, not a lit rectangle.
    vec2 e = abs(v_p - 0.5) * 2.0;
    float vig = (1.0 - smoothstep(0.5, 1.0, e.x)) * (1.0 - smoothstep(0.4, 1.0, e.y));
    cover *= vig;
    o = vec4(col * cover, cover);
}"""

        /** The cloud layer laid over the sky (linear, premultiplied). */
        const val FS_OVER = """#version 300 es
precision mediump float;
in vec2 v_p;
uniform sampler2D u_tex;
out vec4 o;
void main() { o = texture(u_tex, vec2(v_p.x, 1.0 - v_p.y)); }"""

        /** A flake overhead: x, y (clip), size (px), alpha. */
        const val VS_FLAKE = """#version 300 es
layout(location = 0) in vec3 a_p;
layout(location = 1) in float a_a;
uniform float u_px;
out float v_a;
out float v_soft;
void main() {
    gl_Position = vec4(a_p.xy, 0.0, 1.0);
    gl_PointSize = a_p.z;
    v_a = a_a;
    v_soft = smoothstep(10.0 * u_px, 40.0 * u_px, a_p.z);
}"""

        /** Lit warm-white by the village under it; a crisp dot far up, a soft disc of out-of-focus snow close by. */
        const val FS_FLAKE = """#version 300 es
precision mediump float;
in float v_a;
in float v_soft;
out vec4 o;
void main() {
    vec2 c = gl_PointCoord * 2.0 - 1.0;
    float r = dot(c, c);
    float edge = mix(1.0 - smoothstep(0.35, 1.0, r), (1.0 - smoothstep(0.05, 1.0, r)) * 0.55, v_soft);
    if (edge <= 0.004) discard;
    float a = edge * v_a;
    o = vec4(vec3(0.95, 0.92, 0.87) * a, a);
}"""

        /** The cached ground (u_gain >= 0), or the edge fade alone as a multiplier (u_gain < 0). */
        const val FS_BLIT = """#version 300 es
precision mediump float;
in vec2 v_p;
uniform sampler2D u_tex;
uniform float u_edge, u_gain;
out vec4 o;
void main() {
    vec2 d = min(v_p, 1.0 - v_p) / u_edge;
    float k = smoothstep(0.0, 1.0, min(d.x / 0.5625, d.y));
    if (u_gain < 0.0) { o = vec4(k, k, k, 1.0); return; }
    o = vec4(texture(u_tex, vec2(v_p.x, 1.0 - v_p.y)).rgb * u_gain, 1.0);
}"""

        /** A boot print: the sprite laid along [u_ax] (picture units, y down), mirrored for the left foot. */
        const val VS_PRINT = """#version 300 es
uniform vec2 u_c, u_ax, u_size;
uniform float u_asp;   // picture h / w: the axis turned in square units
uniform float u_left;
out vec2 v_uv;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1)) * 2.0 - 1.0;
    vec2 ax = vec2(u_ax.x, u_ax.y * u_asp);
    vec2 side = vec2(-ax.y, ax.x);
    vec2 sq = ax * c.x * u_size.x + side * c.y * u_size.y;
    vec2 p = u_c + vec2(sq.x, sq.y / u_asp);
    v_uv = vec2(c.x * 0.5 + 0.5, mix(c.y * 0.5 + 0.5, 0.5 - c.y * 0.5, u_left));
    gl_Position = vec4(p.x * 2.0 - 1.0, 1.0 - p.y * 2.0, 0.0, 1.0);
}"""

        /** What the print does to the snow (/ 2), fading to nothing (0.5) as fresh snow fills it. */
        const val FS_PRINT = """#version 300 es
precision mediump float;
in vec2 v_uv;
uniform sampler2D u_tex;
uniform float u_a;
out vec4 o;
void main() {
    o = vec4(mix(vec3(0.5), texture(u_tex, v_uv).rgb, u_a), 1.0);
}"""
    }
}
