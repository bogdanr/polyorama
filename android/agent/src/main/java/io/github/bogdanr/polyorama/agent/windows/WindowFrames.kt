package io.github.bogdanr.polyorama.agent.windows

import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.scene.Gl
import io.github.bogdanr.polyorama.core.windows.Pane
import io.github.bogdanr.polyorama.core.windows.PaneFit
import io.github.bogdanr.polyorama.core.windows.Style
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The frames of Ferestre's windows, drawn by [WindowShaders] and kept: a real profile, its shadows and a marched handle
 * cost far more than the video (p2, 2026-12-22: 20 fps with one window), but a window at rest is the same picture every
 * frame. So: the shut windows once ([shut]), the frames without their sashes once ([bare]), every sash once as a picture
 * that is only laid down in perspective while it swings ([sashes]); only the handle is drawn live, while it turns.
 * What the outside's light adds is kept apart (each layer's second texture) and coloured by the picture as it is now.
 */
internal class WindowFrames(private val porthole: (PaneFit.Rect, Int, Int) -> Unit) {
    /** A kept picture: colour, and how much of the outside's light it takes. */
    private class Layer(val w: Int, val h: Int, val mips: Boolean) {
        val tex = IntArray(2)
        val fbo = IntArray(1)
        val ok: Boolean
        init {
            glGenTextures(2, tex, 0); glGenFramebuffers(1, fbo, 0)
            val levels = if (mips) 32 - Integer.numberOfLeadingZeros(max(w, h)) else 1
            for (i in 0..1) {
                glBindTexture(GL_TEXTURE_2D, tex[i])
                glTexStorage2D(GL_TEXTURE_2D, levels, if (i == 0) GL_RGBA8 else GL_R8, w, h)
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, if (mips) GL_LINEAR_MIPMAP_LINEAR else GL_NEAREST)
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, if (mips) GL_LINEAR else GL_NEAREST)
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
            }
            glBindTexture(GL_TEXTURE_2D, 0)
            glBindFramebuffer(GL_FRAMEBUFFER, fbo[0])
            for (i in 0..1) glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0 + i, GL_TEXTURE_2D, tex[i], 0)
            ok = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE
        }
        fun free() { glDeleteTextures(2, tex, 0); glDeleteFramebuffers(1, fbo, 0) }
    }

    /** The colours of what is behind a window's glass ([tex]: a tiny copy of its picture), as strong as the picture is faded in. */
    class Glow(val tex: Int, val k: Float)

    /**
     * A window's geometry: the frame [r] on the picture is set [depth] px into the wall; the eye looks at the wall's
     * middle from [dist] px away. Points are (x, y) on the picture and z towards the room (0 = the wall's face).
     */
    class Geo(val r: PaneFit.Rect, w: Int, h: Int) {
        val ex = w / 2.0
        val ey = h * 0.55
        val dist = w * 1.4
        val depth = dist * 0.08
        /** The lamp: up on the left, in front of the wall. */
        val light = doubleArrayOf(w * 0.10, h * 1.45, w * 0.48)
        val mm = PaneFit.profile(r, w) / (WindowShaders.FRAME_MM + WindowShaders.SASH_MM)
        /** The fixed frame's width (px); the picture and the sashes begin inside it. */
        val tf = WindowShaders.FRAME_MM * mm
        /** The frame's world size factor: it is [depth] behind the picture's plane. */
        val k = (dist + depth) / dist
        fun proj(x: Double, y: Double, z: Double): DoubleArray {
            val s = dist / (dist - z)
            return doubleArrayOf(ex + (x - ex) * s, ey + (y - ey) * s, (dist - z) / dist)
        }
        /** The world point behind picture point (px, py) at the frame's depth. */
        fun wx(px: Double) = ex + (px - ex) * k
        fun wy(py: Double) = ey + (py - ey) * k
    }

    /** One sash: picture x [l]..[r] of its window, hinged left or right, with the handle or not. */
    private class Sash(val l: Double, val r: Double, val right: Boolean, val handle: Boolean)

    private fun sashesOf(g: Geo): List<Sash> {
        val s = g.r.inset(g.tf)
        return if (PaneFit.sashes(g.r) == 2) listOf(Sash(s.l, s.cx, false, false), Sash(s.cx, s.r, true, true)) else listOf(Sash(s.l, s.r, false, true))
    }

    private var pAlu = 0; private var pSash = 0; private var pEdge = 0; private var pHandle = 0; private var pLayer = 0
    private val loc = HashMap<Long, Int>()
    private val names = HashMap<String, Int>()
    private fun u(p: Int, n: String): Int = loc.getOrPut(p.toLong() shl 32 or names.getOrPut(n) { names.size }.toLong()) { glGetUniformLocation(p, n) }

    fun created() {
        forget(); loc.clear()
        pAlu = Gl.program(WindowShaders.VS_QUAD4, WindowShaders.FS_ALU)
        pSash = Gl.program(WindowShaders.VS_QUAD4, WindowShaders.FS_SASH)
        pEdge = Gl.program(WindowShaders.VS_QUAD4, WindowShaders.FS_EDGE)
        pHandle = Gl.program(WindowShaders.VS_QUAD4, WindowShaders.FS_HANDLE)
        pLayer = Gl.program(WindowShaders.VS_QUAD4, WindowShaders.FS_LAYER)
    }

    private var key: Any? = null
    private var framed: List<Pair<Style, Geo>> = emptyList()
    /** Hand-placed windows on top of each other: one picture for all would show through; they are drawn as they are. */
    private var overlap = false
    private var shut: Layer? = null
    private var bare: Layer? = null
    /** The only window of the wall, wide open. */
    private var wide: Layer? = null
    private val sashes = HashMap<Int, Layer>()
    private class Knob(val layer: Layer, val x: Int, val y: Int)
    private val knobs = HashMap<Int, Knob>()
    private var broken = false

    /** The GL context is gone, and all of it with it. */
    fun forget() { shut = null; bare = null; wide = null; sashes.clear(); knobs.clear(); key = null; broken = false }

    fun free() {
        listOf(shut, bare, wide).forEach { it?.free() }
        sashes.values.forEach { it.free() }; knobs.values.forEach { it.layer.free() }
        forget()
    }

    /**
     * Before the frame's first drawing: makes what this frame needs, and ahead of time one thing a frame of what the next
     * press of OK will need (all at once would be felt). Changes the framebuffer and puts it back.
     */
    fun prepare(panes: List<Pane>, open: Double, w: Int, h: Int) {
        val list = panes.filter { it.style == Style.PVC || it.style == Style.PORTHOLE }.map { it.style to PaneFit.rect(it, w, h) }
        val now = listOf(list, w, h)
        if (now != key) {
            free(); key = now
            framed = list.map { (s, r) -> s to Geo(r, w, h) }
            overlap = list.indices.any { i -> (0 until i).any { j -> val a = list[i].second; val b = list[j].second; a.l < b.r && b.l < a.r && a.b < b.t && b.b < a.t } }
        }
        if (framed.isEmpty() || broken) return
        val was = IntArray(1).also { glGetIntegerv(GL_FRAMEBUFFER_BINDING, it, 0) }[0]
        var made = 0
        val todo = open > 0.0
        fun make(needed: Boolean, f: () -> Unit) { if (needed || made == 0) { f(); made++ } }
        if (!overlap && shut == null) make(true) { shut = layer(w, h) { all(w, h, open = false) } }
        for ((i, f) in framed.withIndex()) if (f.first == Style.PVC && i !in knobs) make(true) { knob(i, f.second, w, h) }
        if (framed.any { it.first == Style.PVC }) {
            if (!overlap && bare == null) make(todo) { bare = layer(w, h) { all(w, h, open = true) } }
            for ((i, f) in framed.withIndex()) if (f.first == Style.PVC) for ((n, s) in sashesOf(f.second).withIndex())
                if (i * 2 + n !in sashes) make(todo || overlap) { sash(i * 2 + n, f.second, s) }
            if (panes.size == 1 && open == 1.0 && wide == null && !broken) wide = layer(w, h) {
                val g = framed[0].second
                draw(bare ?: return@layer, null, 0f, g, w, h, everywhere = true)
                swing(0, g, 1.0, null, w, h, WindowShaders.FINE)
            }
        }
        glBindFramebuffer(GL_FRAMEBUFFER, was)
        glViewport(0, 0, w, h)
    }

    /** The [i]-th framed window (or porthole) of the wall over its picture. */
    fun draw(i: Int, open: Double, glow: Glow?, w: Int, h: Int) {
        val (style, g) = framed.getOrNull(i) ?: return
        val k = glow?.k ?: 0f
        if (style == Style.PORTHOLE) { shut?.let { draw(it, null, 0f, g, w, h) } ?: porthole(g.r, w, h); return }
        wide?.takeIf { open == 1.0 }?.let { draw(it, glow, k, g, w, h, everywhere = true); return }
        val turning = open <= TURN
        val flat = shut; val empty = bare
        if (turning) {
            if (flat != null) draw(flat, glow, k, g, w, h)
            else { alu(g, null, 0f, glow, w, h, WindowShaders.QUICK); for (s in sashesOf(g)) alu(g, s, 0f, glow, w, h, WindowShaders.QUICK) }
            val kn = knobs[i]
            if (open == 0.0 && kn != null) stamp(kn, w, h) else sashesOf(g).firstOrNull { it.handle }?.let { handle(g, it, 0.0, turn(open), w, h, WindowShaders.QUICK) }
        } else {
            if (empty != null) draw(empty, glow, k, g, w, h) else alu(g, null, 1f, glow, w, h, WindowShaders.QUICK)
            swing(i, g, open, glow, w, h, WindowShaders.QUICK)
        }
    }

    private fun turn(open: Double): Double { val t = (open / TURN).coerceIn(0.0, 1.0); return t * t * (3 - 2 * t) * Math.PI / 2 }

    // ---- making ------------------------------------------------------------------------------------------------------

    private fun layer(w: Int, h: Int, mips: Boolean = false, blend: Boolean = true, f: () -> Unit): Layer? {
        val l = Layer(w, h, mips)
        if (!l.ok) { l.free(); broken = true; return null }
        glDrawBuffers(2, BOTH, 0)
        glViewport(0, 0, w, h)
        glClearColor(0f, 0f, 0f, 0f); glClear(GL_COLOR_BUFFER_BIT)
        glEnable(GL_BLEND); glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        if (!blend) glDisable(GL_BLEND)
        f()
        glEnable(GL_BLEND)
        if (mips) { for (t in l.tex) { glBindTexture(GL_TEXTURE_2D, t); glGenerateMipmap(GL_TEXTURE_2D) }; glBindTexture(GL_TEXTURE_2D, 0) }
        return l
    }

    /** Every window's fixed frame, with its sashes shut in it or without them, and the portholes. */
    private fun all(w: Int, h: Int, open: Boolean) {
        for ((style, g) in framed) {
            if (style == Style.PORTHOLE) { glDrawBuffers(2, FIRST, 0); porthole(g.r, w, h); glDrawBuffers(2, BOTH, 0); continue }
            alu(g, null, if (open) 1f else 0f, null, w, h, WindowShaders.FINE)
            if (!open) for (s in sashesOf(g)) alu(g, s, 0f, null, w, h, WindowShaders.FINE)
        }
    }

    private fun knob(i: Int, g: Geo, w: Int, h: Int) {
        val s = sashesOf(g).firstOrNull { it.handle } ?: return
        val q = handleQuad(g, s, 0.0)
        val lw = q[2] - q[0]; val lh = q[3] - q[1]
        if (lw < 2 || lh < 2 || lw > w * 2 || lh > h * 2) return
        layer(lw, lh, blend = false) { handle(g, s, 0.0, 0.0, lw, lh, WindowShaders.FINE, q[0], q[1]) }?.let { knobs[i] = Knob(it, q[0], q[1]) }
    }

    private fun sash(at: Int, g: Geo, s: Sash) {
        val tw = (s.r - s.l).roundToInt().coerceAtLeast(2); val th = (g.r.h - 2 * g.tf).roundToInt().coerceAtLeast(2)
        layer(tw, th, mips = true, blend = false) { alu(g, s, 0f, null, tw, th, WindowShaders.FINE, own = true) }?.let { sashes[at] = it }
    }

    // ---- drawing -----------------------------------------------------------------------------------------------------

    private val pts = FloatArray(8)
    private val ws = FloatArray(4)

    private fun quad4(prog: Int, c: List<DoubleArray>, w: Int, h: Int) {
        for (i in 0 until 4) { pts[i * 2] = c[i][0].toFloat(); pts[i * 2 + 1] = c[i][1].toFloat(); ws[i] = (if (c[i].size > 2) c[i][2] else 1.0).toFloat() }
        glUniform2fv(u(prog, "u_p"), 4, pts, 0)
        glUniform1fv(u(prog, "u_w"), 4, ws, 0)
        glUniform2f(u(prog, "u_res"), w.toFloat(), h.toFloat())
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun box(l: Double, b: Double, r: Double, t: Double) = listOf(doubleArrayOf(l, b), doubleArrayOf(r, b), doubleArrayOf(l, t), doubleArrayOf(r, t))

    private fun bind(prog: Int, unit: Int, name: String, tex: Int) {
        glActiveTexture(GL_TEXTURE0 + unit); glBindTexture(GL_TEXTURE_2D, tex); glUniform1i(u(prog, name), unit)
    }

    /** A kept picture over the window [g] (or [everywhere]: an open sash reaches past its frame), lit by what is outside now. */
    private fun draw(l: Layer, glow: Glow?, k: Float, g: Geo, w: Int, h: Int, everywhere: Boolean = false) {
        glUseProgram(pLayer)
        bind(pLayer, 1, "u_spill", l.tex[1]); bind(pLayer, 2, "u_glowTex", glow?.tex ?: 0); bind(pLayer, 0, "u_tex", l.tex[0])
        glUniform2f(u(pLayer, "u_off"), 0f, 0f)
        glUniform1f(u(pLayer, "u_glow"), k)
        val gl = g.r.inset(g.tf)
        glUniform4f(u(pLayer, "u_glowMap"), (-gl.l / gl.w).toFloat(), (-gl.b / gl.h).toFloat(), (1 / gl.w).toFloat(), (1 / gl.h).toFloat())
        quad4(pLayer, if (everywhere) box(0.0, 0.0, w.toDouble(), h.toDouble()) else box(max(0.0, g.r.l - 2), max(0.0, g.r.b - 2), min(w.toDouble(), g.r.r + 2), min(h.toDouble(), g.r.t + 2)), w, h)
    }

    private fun stamp(k: Knob, w: Int, h: Int) {
        glUseProgram(pLayer)
        bind(pLayer, 1, "u_spill", k.layer.tex[1]); bind(pLayer, 2, "u_glowTex", 0); bind(pLayer, 0, "u_tex", k.layer.tex[0])
        glUniform2f(u(pLayer, "u_off"), k.x.toFloat(), k.y.toFloat())
        glUniform1f(u(pLayer, "u_glow"), 0f)
        quad4(pLayer, box(k.x.toDouble(), k.y.toDouble(), (k.x + k.layer.w).toDouble(), (k.y + k.layer.h).toDouble()), w, h)
    }

    /** The aluminium flat in the wall: the fixed frame ([s] null) or a shut sash; [own]: the sash alone, filling its own picture. */
    private fun alu(g: Geo, s: Sash?, open: Float, glow: Glow?, w: Int, h: Int, ss: Int, own: Boolean = false) {
        val r = g.r; val gl = r.inset(g.tf)
        val mir = if (s?.right == true) -1.0 else 1.0
        val ox = if (s == null) r.l else if (s.right) s.r else s.l
        val oy = if (s == null) r.b else gl.b
        val sx = if (s == null) r.w else s.r - s.l
        val sy = if (s == null) r.h else gl.h
        glUseProgram(pAlu)
        bind(pAlu, 0, "u_glowTex", glow?.tex ?: 0)
        glUniform2f(u(pAlu, "u_size"), sx.toFloat(), sy.toFloat())
        glUniform1f(u(pAlu, "u_mm"), g.mm.toFloat())
        glUniform1f(u(pAlu, "u_kind"), if (s == null) 0f else 1f)
        glUniform1f(u(pAlu, "u_open"), open)
        glUniform3f(u(pAlu, "u_eye"), ((g.ex - ox) * mir).toFloat(), (g.ey - oy).toFloat(), g.dist.toFloat())
        glUniform3f(u(pAlu, "u_light"), ((g.light[0] - ox) * mir).toFloat(), (g.light[1] - oy).toFloat(), g.light[2].toFloat())
        glUniform1f(u(pAlu, "u_glow"), glow?.k ?: 0f)
        glUniform1f(u(pAlu, "u_flip"), mir.toFloat())
        glUniform1i(u(pAlu, "u_ss"), ss)
        glUniform4f(u(pAlu, "u_glowMap"), ((ox - gl.l) / gl.w).toFloat(), ((oy - gl.b) / gl.h).toFloat(), (mir * sx / gl.w).toFloat(), (sy / gl.h).toFloat())
        val c = when {
            own -> box(0.0, 0.0, w.toDouble(), h.toDouble())
            s == null -> box(r.l, r.b, r.r, r.t)
            // from the hinge to the free edge
            else -> { val a = ox; val z = ox + mir * sx; listOf(doubleArrayOf(a, oy), doubleArrayOf(z, oy), doubleArrayOf(a, oy + sy), doubleArrayOf(z, oy + sy)) }
        }
        quad4(pAlu, c, w, h)
    }

    /** The sashes of window [i] swung into the room, each with its edge and the handle on it. */
    private fun swing(i: Int, g: Geo, open: Double, glow: Glow?, w: Int, h: Int, ss: Int) {
        val th = PaneFit.swing((open - TURN) / (1 - TURN))
        val gl = g.r.inset(g.tf)
        for ((n, s) in sashesOf(g).withIndex()) {
            val m = Hung(g, s, th)
            if (th > 0.02) {
                glUseProgram(pEdge)
                val d = WindowShaders.THICK_MM * g.mm * g.k
                glUniform2f(u(pEdge, "u_size"), ((m.wt - m.wb) / (g.mm * g.k)).toFloat(), WindowShaders.THICK_MM.toFloat())
                glUniform1f(u(pEdge, "u_light1"), 1.1f)
                quad4(pEdge, listOf(m.at(m.width, m.wb), m.at(m.width, m.wt), m.at(m.width, m.wb, d), m.at(m.width, m.wt, d)), w, h)
            }
            val l = sashes[i * 2 + n] ?: continue
            glUseProgram(pSash)
            bind(pSash, 1, "u_spill", l.tex[1]); bind(pSash, 2, "u_glowTex", glow?.tex ?: 0); bind(pSash, 0, "u_tex", l.tex[0])
            // how the lamp falls on the turned face
            val lx = g.light[0] - (m.hx + m.dir * m.width * 0.5 * m.c); val ly = g.light[1] - (m.wb + m.wt) / 2; val lz = g.light[2] - (-g.depth + m.width * 0.5 * m.s)
            val di = max(0.0, (-m.dir * m.s * lx + m.c * lz) / hypot(hypot(lx, ly), lz))
            glUniform1f(u(pSash, "u_shade"), (0.62 + 0.5 * di).toFloat())
            glUniform1f(u(pSash, "u_turn"), m.s.toFloat())
            glUniform1f(u(pSash, "u_glow"), glow?.k ?: 0f)
            val mir = m.dir; val ox = if (s.right) s.r else s.l
            glUniform4f(u(pSash, "u_glowMap"), ((ox - gl.l) / gl.w).toFloat(), 0f, (mir * (s.r - s.l) / gl.w).toFloat(), 1f)
            quad4(pSash, listOf(m.at(0.0, m.wb), m.at(m.width, m.wb), m.at(0.0, m.wt), m.at(m.width, m.wt)), w, h)
            if (s.handle) handle(g, s, th, turn(open), w, h, ss)
        }
    }

    /** A sash on its hinges, turned [th] into the room: local (from the hinge, up, behind its face) to the picture. */
    private class Hung(val g: Geo, sash: Sash, th: Double) {
        val dir = if (sash.right) -1.0 else 1.0
        val c = cos(th); val s = sin(th)
        val wb = g.wy(g.r.b + g.tf); val wt = g.wy(g.r.t - g.tf)
        val width = g.wx(sash.r) - g.wx(sash.l)
        val hx = g.wx(if (sash.right) sash.r else sash.l)
        fun at(q: Double, y: Double, back: Double = 0.0) = g.proj(hx + dir * (q * c + back * s), y, -g.depth + q * s - back * c)
        /** The handle's axis on the sash's face: in the middle of the flat of its free edge, at half its height. */
        val o = (width - WindowShaders.HANDLE_MM * g.mm * g.k).let { q -> doubleArrayOf(hx + dir * q * c, wb + (wt - wb) * 0.48, -g.depth + q * s) }
        val x = doubleArrayOf(dir * c, 0.0, s)
        val n = doubleArrayOf(-dir * s, 0.0, c)
        val scale = g.mm * g.k * WindowShaders.HANDLE_SCALE
        /** A direction or offset in the handle's space (mm). */
        fun local(v: DoubleArray) = doubleArrayOf((v[0] * x[0] + v[2] * x[2]) / scale, v[1] / scale, (v[0] * n[0] + v[2] * n[2]) / scale)
    }

    private fun handleQuad(g: Geo, s: Sash, th: Double): IntArray {
        val m = Hung(g, s, th)
        var l = 1e9; var b = 1e9; var r = -1e9; var t = -1e9
        for (lx in REACH_X) for (ly in REACH_Y) for (lz in REACH_Z) {
            val p = g.proj(m.o[0] + m.scale * (lx * m.x[0] + lz * m.n[0]), m.o[1] + m.scale * ly, m.o[2] + m.scale * (lx * m.x[2] + lz * m.n[2]))
            l = min(l, p[0]); r = max(r, p[0]); b = min(b, p[1]); t = max(t, p[1])
        }
        return intArrayOf(Math.floor(l).toInt(), Math.floor(b).toInt(), Math.ceil(r).toInt(), Math.ceil(t).toInt())
    }

    /** The handle on sash [s] at angle [th], its lever turned [turn] from hanging down; ([ox], [oy]): the picture's origin when it is not the wall's. */
    private fun handle(g: Geo, s: Sash, th: Double, turn: Double, w: Int, h: Int, ss: Int, ox: Int = 0, oy: Int = 0) {
        val m = Hung(g, s, th)
        val q = handleQuad(g, s, th)
        glUseProgram(pHandle)
        val eye = m.local(doubleArrayOf(g.ex - m.o[0], g.ey - m.o[1], g.dist - m.o[2]))
        val lamp = m.local(doubleArrayOf(g.light[0] - m.o[0], g.light[1] - m.o[1], g.light[2] - m.o[2]))
        glUniform3f(u(pHandle, "u_o"), eye[0].toFloat(), eye[1].toFloat(), eye[2].toFloat())
        glUniform3f(u(pHandle, "u_l"), lamp[0].toFloat(), lamp[1].toFloat(), lamp[2].toFloat())
        val rows = arrayOf(m.x, doubleArrayOf(0.0, 1.0, 0.0), m.n)
        val mat = FloatArray(9)
        for (i in 0..2) { val a = rows[i]; mat[i] = a[0].toFloat(); mat[3 + i] = a[1].toFloat(); mat[6 + i] = (-(a[0] * g.ex + a[1] * g.ey) - g.dist * a[2]).toFloat() }
        glUniformMatrix3fv(u(pHandle, "u_m"), 1, false, mat, 0)
        glUniform1f(u(pHandle, "u_turn"), (-turn).toFloat())
        glUniform1i(u(pHandle, "u_ss"), ss)
        glUniform4f(u(pHandle, "u_quad"), q[0].toFloat(), q[1].toFloat(), q[2].toFloat(), q[3].toFloat())
        quad4(pHandle, box((q[0] - ox).toDouble(), (q[1] - oy).toDouble(), (q[2] - ox).toDouble(), (q[3] - oy).toDouble()), w, h)
    }

    companion object {
        /** The part of an opening in which only the handle turns. */
        const val TURN = 0.3
        private val BOTH = intArrayOf(GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT1)
        private val FIRST = intArrayOf(GL_COLOR_ATTACHMENT0, GL_NONE)
        // The handle with its shadow, mm round its axis: hanging down, or pointing to the hinge.
        private val REACH_X = doubleArrayOf(-150.0, 70.0)
        private val REACH_Y = doubleArrayOf(-185.0, 60.0)
        private val REACH_Z = doubleArrayOf(0.0, 62.0)
    }
}
