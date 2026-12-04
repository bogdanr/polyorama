package io.github.bogdanr.polyorama.agent.scene

import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.scene.gfx2d.LineBatch
import io.github.bogdanr.polyorama.core.room.Cabin
import io.github.bogdanr.polyorama.core.stereo.Chroma
import io.github.bogdanr.polyorama.core.stereo.City
import io.github.bogdanr.polyorama.core.stereo.Layers
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max

/**
 * Prism's city at night ([City]): its buildings on the GPU, as a game draws its world. The city
 * does not move, so each block's buildings are made once, when it comes into sight, into three
 * buffers: solid faces (walls, shop windows, signs, awnings, neon), lines (edges, ledges, glass
 * fins, spires, the cross streets' lamps; never thinner than [MIN_LINE_PX] on the picture) and
 * windows (one instance each; its flat's light is worked out on the GPU from the time, the same
 * rule as [City.window], so a flat lights up on its own, as the owner asked). A frame is three
 * draws, the depth buffer sorting what hides what; each pixel is coloured by its distance on the
 * GPU ([CityDraw.ramp]'s colours, red near to blue far, smoothly).
 *
 * Why (2026-12-04): drawn on the processor, point by point, the avenue's front picture took ~55 ms
 * on an HY300 (17 fps); a tower has hundreds of windows and a city hundreds of towers.
 *
 * Everything else (the sky first; then the pavements, the kerb, the road, the traffic, the
 * tram's median, all nearer than any building) stays with [CityDraw].
 */
class CityGl {
    private var solidProg = 0
    private var winProg = 0
    private var lineProg = 0
    private val vao = IntArray(3)
    private val vbo = IntArray(3)
    private val uSolid = Uniforms()
    private val uWin = Uniforms()
    private val uLine = Uniforms()
    private var made = false
    private val query = IntArray(1)
    private var depthRb = 0
    private var depthW = 0
    private var depthH = 0
    private var lentTo = 0

    /** Takes the lent depth buffer back from the wall's buffer (another shape or scene: they draw without one). GL thread. */
    fun release() {
        if (lentTo == 0) return
        if (android.opengl.EGL14.eglGetCurrentContext() != android.opengl.EGL14.EGL_NO_CONTEXT) {
            glBindFramebuffer(GL_FRAMEBUFFER, lentTo)
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, 0)
            glBindFramebuffer(GL_FRAMEBUFFER, Gl.target)
        }
        lentTo = 0
    }

    // the blocks made, by block number; what is on the GPU, and the z it is relative to
    private val blocks = HashMap<Int, Geo>()
    // the chunks on the GPU (a block's side each, in order): where each starts in the three buffers, how many
    private var chunks = 0
    private val chunkKey = IntArray(MAX_CHUNKS)
    private val cS = IntArray(MAX_CHUNKS); private val nS = IntArray(MAX_CHUNKS)
    private val cW = IntArray(MAX_CHUNKS); private val nW = IntArray(MAX_CHUNKS)
    private val cL = IntArray(MAX_CHUNKS); private val nL = IntArray(MAX_CHUNKS)
    private val seen = BooleanArray(MAX_CHUNKS)
    private var gpuFirst = Int.MIN_VALUE
    private var gpuLast = Int.MIN_VALUE
    private var anchor = 0.0
    private var solidCount = 0
    private var winCount = 0
    private var lineCount = 0

    /** On every new GL context (the buffers are made again at the next frame). */
    fun created() {
        solidProg = Gl.program(SOLID_VS, FS)
        winProg = Gl.program(WIN_VS, FS)
        lineProg = Gl.program(LINE_VS, LINE_FS)
        uSolid.find(solidProg); uWin.find(winProg); uLine.find(lineProg)
        glGenVertexArrays(3, vao, 0)
        glGenBuffers(3, vbo, 0)
        // solid: x, y, z, then k, kind, bias, 0 as bytes
        glBindVertexArray(vao[0]); glBindBuffer(GL_ARRAY_BUFFER, vbo[0])
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 3, GL_FLOAT, false, SOLID_STRIDE, 0)
        glEnableVertexAttribArray(1); glVertexAttribPointer(1, 4, GL_UNSIGNED_BYTE, true, SOLID_STRIDE, 12)
        // windows, one instance each: x, y, z, half width (negative: along x), flat, flat + column
        glBindVertexArray(vao[1]); glBindBuffer(GL_ARRAY_BUFFER, vbo[1])
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 4, GL_FLOAT, false, WIN_STRIDE, 0); glVertexAttribDivisor(0, 1)
        glEnableVertexAttribArray(1); glVertexAttribIPointer(1, 2, GL_INT, WIN_STRIDE, 16); glVertexAttribDivisor(1, 1)
        // lines, one instance each: a, b, then width, k, kind, bias
        glBindVertexArray(vao[2]); glBindBuffer(GL_ARRAY_BUFFER, vbo[2])
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 3, GL_FLOAT, false, LINE_STRIDE, 0); glVertexAttribDivisor(0, 1)
        glEnableVertexAttribArray(1); glVertexAttribPointer(1, 3, GL_FLOAT, false, LINE_STRIDE, 12); glVertexAttribDivisor(1, 1)
        glEnableVertexAttribArray(2); glVertexAttribPointer(2, 4, GL_FLOAT, false, LINE_STRIDE, 24); glVertexAttribDivisor(2, 1)
        glBindVertexArray(0); glBindBuffer(GL_ARRAY_BUFFER, 0)
        gpuFirst = Int.MIN_VALUE; gpuLast = Int.MIN_VALUE
        depthRb = 0; depthW = 0; depthH = 0; lentTo = 0
        made = true
    }

    /**
     * Draws the buildings seen from the tram at [tS] on this picture ([CityDraw.draw]'s
     * projection), into the bound target, over the sky. Returns the instances drawn.
     */
    fun draw(tS: Double, cab: Cabin.View, unit: Float, cx: Float, cy: Float, view: LineBatch.View, light: Chroma.Light): Int {
        if (!made || solidProg == 0) return 0
        val ez = City.eyeZ(tS)
        val bEye = floor(ez / City.CELL).toInt()
        val first = bEye - BLOCKS_BACK; val last = bEye + BLOCKS_AHEAD
        if (first != gpuFirst || last != gpuLast) upload(first, last)

        // the projection, as CityDraw.proj, in clip space (w = depth into the picture)
        val basis = cab.basis()
        val dist = cab.dist
        val W = view.targetW.toFloat(); val H = view.targetH.toFloat()
        val s = view.scale
        val a = (dist * unit * s * 2 / W).toFloat()
        val bx = ((cx - cab.across.toFloat() * unit) * s + view.offX) * 2 / W - 1
        val ay = (dist * unit * s * 2 / H).toFloat()
        val by = 1 - ((cy + cab.rise.toFloat() * unit) * s + view.offY) * 2 / H
        val zA = (FAR_CLIP + NEAR_CLIP) / (FAR_CLIP - NEAR_CLIP)
        val zB = -2 * FAR_CLIP * NEAR_CLIP / (FAR_CLIP - NEAR_CLIP)
        val mpp = (1.0 / (dist * unit)).toFloat()
        cull(basis, dist, cab.across, cab.rise, (view.targetW / 2.0 / view.scale) / unit, (view.targetH / 2.0 / view.scale) / unit, ez)

        val tgt = Gl.target
        glBindFramebuffer(GL_FRAMEBUFFER, tgt)
        glViewport(0, 0, view.targetW, view.targetH)
        // a wall drawn through a buffer (a turned or warped picture) has no depth buffer of its
        // own: lend it one, and leave it there while the city runs (attached in the middle of a
        // frame, it split the GPU's pass: 13 ms a frame on an HY300)
        if (tgt != 0 && (tgt != lentTo || depthW != view.targetW || depthH != view.targetH)) {
            if (lentTo != 0 && tgt != lentTo) release()
            glBindFramebuffer(GL_FRAMEBUFFER, tgt)
            glGetFramebufferAttachmentParameteriv(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE, query, 0)
            if (query[0] == GL_NONE || tgt == lentTo) {
                if (depthRb == 0) depthRb = IntArray(1).also { glGenRenderbuffers(1, it, 0) }[0]
                if (depthW != view.targetW || depthH != view.targetH) {
                    glBindRenderbuffer(GL_RENDERBUFFER, depthRb)
                    glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT16, view.targetW, view.targetH)
                    glBindRenderbuffer(GL_RENDERBUFFER, 0)
                    depthW = view.targetW; depthH = view.targetH
                }
                glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, depthRb)
                lentTo = tgt
            }
        }
        glClearDepthf(1f); glDepthMask(true)
        glClear(GL_DEPTH_BUFFER_BIT)
        glEnable(GL_DEPTH_TEST); glDepthFunc(GL_LEQUAL)
        glDisable(GL_BLEND); glDisable(GL_CULL_FACE)

        fun common(u: Uniforms, p: Int) {
            glUseProgram(p)
            glUniform3f(u.r, basis[0].toFloat(), basis[1].toFloat(), basis[2].toFloat())
            glUniform3f(u.u, basis[3].toFloat(), basis[4].toFloat(), basis[5].toFloat())
            glUniform3f(u.f, basis[6].toFloat(), basis[7].toFloat(), basis[8].toFloat())
            glUniform3f(u.eye, 0f, City.EYE.toFloat(), (ez - anchor).toFloat())
            glUniform4f(u.xy, a, bx, ay, by)
            glUniform3f(u.z, zA, zB, BIAS)
            glUniform1f(u.mpp, mpp)
            glUniform1f(u.t, (tS % 100_000.0).toFloat())
            glUniform3f(u.light, light.red, light.green, light.blue)
            glUniform3fv(u.steps, 5, STEP_RGB, 0)
            glUniform1fv(u.places, 5, PLACE_F, 0)
            glUniform2f(u.ramp, (City.NEAR * City.NEAR).toFloat(), (1 / ln(City.FAR / City.NEAR)).toFloat())
        }
        // solids first: the windows and lines on them then lose their hidden parts early
        common(uSolid, solidProg)
        glBindVertexArray(vao[0])
        var drawn = 0
        val sk = GpuTimer.skip
        if ("city:solid" !in sk) runs(cS, nS) { a0, n -> glDrawArrays(GL_TRIANGLES, a0, n); drawn += n / 6 }
        common(uWin, winProg)
        glUniform2f(uWin.win, WIN_H.toFloat(), WINDOW_K)
        glBindVertexArray(vao[1]); glBindBuffer(GL_ARRAY_BUFFER, vbo[1])
        if ("city:win" !in sk) runs(cW, nW) { a0, n ->
            glVertexAttribPointer(0, 4, GL_FLOAT, false, WIN_STRIDE, a0 * WIN_STRIDE)
            glVertexAttribIPointer(1, 2, GL_INT, WIN_STRIDE, a0 * WIN_STRIDE + 16)
            glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, n); drawn += n
        }
        common(uLine, lineProg)
        glUniform1f(uLine.minPx, MIN_LINE_PX)
        glBindVertexArray(vao[2]); glBindBuffer(GL_ARRAY_BUFFER, vbo[2])
        if ("city:lines" !in sk) runs(cL, nL) { a0, n ->
            glVertexAttribPointer(0, 3, GL_FLOAT, false, LINE_STRIDE, a0 * LINE_STRIDE)
            glVertexAttribPointer(1, 3, GL_FLOAT, false, LINE_STRIDE, a0 * LINE_STRIDE + 12)
            glVertexAttribPointer(2, 4, GL_FLOAT, false, LINE_STRIDE, a0 * LINE_STRIDE + 24)
            glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, n); drawn += n
        }
        glBindVertexArray(0); glBindBuffer(GL_ARRAY_BUFFER, 0)
        glInvalidateFramebuffer(GL_FRAMEBUFFER, 1, intArrayOf(if (tgt == 0) GL_DEPTH else GL_DEPTH_ATTACHMENT), 0)
        glDisable(GL_DEPTH_TEST)
        return drawn
    }

    /** Makes the chunks of the blocks from [first] to [last] not made yet, forgets the others, and sends them all to the GPU. */
    private fun upload(first: Int, last: Int) {
        chunks = 0
        for (b in first..last) for (si in 0..1) {
            val key = b * 2 + si
            if (key !in blocks) blocks[key] = Geo().also { make(b, SIDES[si], it) }
            chunkKey[chunks++] = key
        }
        blocks.keys.retainAll { Math.floorDiv(it, 2) in first..last }
        anchor = first * City.CELL
        var ns = 0; var nw = 0; var nl = 0
        for (c in 0 until chunks) {
            val g = blocks[chunkKey[c]]!!
            cS[c] = ns; nS[c] = g.solid.n; cW[c] = nw; nW[c] = g.win.n; cL[c] = nl; nL[c] = g.line.n
            ns += g.solid.n; nw += g.win.n; nl += g.line.n
        }
        val sb = direct(ns * SOLID_STRIDE); val wb = direct(nw * WIN_STRIDE); val lb = direct(nl * LINE_STRIDE)
        for (c in 0 until chunks) {
            val g = blocks[chunkKey[c]]!!
            val dz = (Math.floorDiv(chunkKey[c], 2) * City.CELL - anchor).toFloat()
            g.solid.copyTo(sb, SOLID_WORDS, intArrayOf(2), dz)
            g.win.copyTo(wb, WIN_WORDS, intArrayOf(2), dz)
            g.line.copyTo(lb, LINE_WORDS, intArrayOf(2, 5), dz)
        }
        fun send(i: Int, buf: ByteBuffer) {
            buf.flip()
            glBindBuffer(GL_ARRAY_BUFFER, vbo[i])
            glBufferData(GL_ARRAY_BUFFER, maxOf(buf.limit(), 16), if (buf.limit() > 0) buf else null, GL_STATIC_DRAW)
        }
        send(0, sb); send(1, wb); send(2, lb)
        glBindBuffer(GL_ARRAY_BUFFER, 0)
        solidCount = ns; winCount = nw; lineCount = nl
        gpuFirst = first; gpuLast = last
    }

    /**
     * Which chunks can be on this picture: a chunk's box (its block, its side of the avenue, as high
     * as a tower) not wholly outside one of the picture's edges or behind the eye.
     */
    private fun cull(basis: DoubleArray, dist: Double, across: Double, rise: Double, halfW: Double, halfH: Double, ez: Double) {
        for (c in 0 until chunks) {
            val blk = Math.floorDiv(chunkKey[c], 2); val side = SIDES[Math.floorMod(chunkKey[c], 2)]
            val xa = side * (City.FRONT - 3); val xb = side * City.SEE
            val za = blk * City.CELL - 1; val zb = (blk + 1) * City.CELL + 1
            var outR = true; var outL = true; var outT = true; var outB = true; var outN = true
            for (i in 0 until 8) {
                val x = if (i and 1 == 0) xa else xb
                val y = (if (i and 2 == 0) 0.0 else TALLEST) - City.EYE
                val z = (if (i and 4 == 0) za else zb) - ez
                val r = x * basis[0] + y * basis[1] + z * basis[2]
                val u = x * basis[3] + y * basis[4] + z * basis[5]
                val d = x * basis[6] + y * basis[7] + z * basis[8]
                if (d >= NEAR_CLIP) outN = false
                if (dist * r - (across + halfW) * d <= 0) outR = false
                if (dist * r - (across - halfW) * d >= 0) outL = false
                if (dist * u - (rise + halfH) * d <= 0) outT = false
                if (dist * u - (rise - halfH) * d >= 0) outB = false
            }
            seen[c] = !(outR || outL || outT || outB || outN)
        }
    }

    /** Calls [draw] with (first, count) for each run of seen chunks, the starts and counts from [st] and [n]. */
    private inline fun runs(st: IntArray, n: IntArray, draw: (Int, Int) -> Unit) {
        var c = 0
        while (c < chunks) {
            if (!seen[c]) { c++; continue }
            val a = st[c]; var cnt = 0
            while (c < chunks && seen[c]) { cnt += n[c]; c++ }
            if (cnt > 0) draw(a, cnt)
        }
    }

    private fun direct(bytes: Int): ByteBuffer = ByteBuffer.allocateDirect(maxOf(bytes, 16)).order(ByteOrder.nativeOrder())

    // ---- making a block: z relative to the block's start

    /** One block's geometry, as ints (floats as their bits) in the GPU's layout. */
    private class Geo {
        val solid = Words(SOLID_WORDS)
        val win = Words(WIN_WORDS)
        val line = Words(LINE_WORDS)
    }

    private class Words(val per: Int) {
        var a = IntArray(per * 256)
        var n = 0
        var at = 0
        fun begin() { if ((n + 1) * per > a.size) a = a.copyOf(a.size * 2); at = n * per; n++ }
        fun f(v: Float) { a[at++] = java.lang.Float.floatToRawIntBits(v) }
        fun f(v: Double) = f(v.toFloat())
        fun i(v: Int) { a[at++] = v }
        /** Into [buf], the words at [zWords] of each record (z, as float bits) moved by [dz]. */
        fun copyTo(buf: ByteBuffer, per: Int, zWords: IntArray, dz: Float) {
            if (dz != 0f) for (r in 0 until n) for (w in zWords) {
                val o = r * per + w
                a[o] = java.lang.Float.floatToRawIntBits(java.lang.Float.intBitsToFloat(a[o]) + dz)
            }
            buf.asIntBuffer().put(a, 0, n * per)
            buf.position(buf.position() + n * per * 4)
            if (dz != 0f) for (r in 0 until n) for (w in zWords) {
                val o = r * per + w
                a[o] = java.lang.Float.floatToRawIntBits(java.lang.Float.intBitsToFloat(a[o]) - dz)
            }
        }
    }

    private var g = Geo()
    private var z0 = 0.0
    private val b = City.Building()

    private fun make(block: Int, side: Int, geo: Geo) {
        g = geo; z0 = block * City.CELL
        for (row in 0 until City.ROWS) {
            if (City.rowU0(row) > City.SEE) break
            for (k in 0 until City.LOTS_ALONG) {
                City.building(side, row, block, k, b)
                if (b.tiers == 0) continue
                building()
            }
            // the cross street's lamps, in rows away from the avenue, on both its sides
            if (row == 0) for (end in 0..1) {
                val z = if (end == 0) City.blockEnd(block) + 1.0 else City.blockStart(block + 1) - 1.0
                var u = City.FRONT + 8.0
                while (u < 330.0) { lamp(side * u, z, if (end == 0) 1.0 else -1.0); u += City.LAMP }
            }
        }
    }

    // pack 4 bytes: k, kind, bias, 0
    private fun meta(k: Double, kind: Int, bias: Int): Int {
        val kb = (k.coerceIn(0.0, 1.0) * 255 + 0.5).toInt()
        val bytes = intArrayOf(kb, kind, bias, 0)
        return if (LITTLE) bytes[0] or (bytes[1] shl 8) or (bytes[2] shl 16) or (bytes[3] shl 24)
        else (bytes[0] shl 24) or (bytes[1] shl 16) or (bytes[2] shl 8) or bytes[3]
    }

    private fun vert(x: Double, y: Double, z: Double, m: Int) {
        g.solid.begin(); g.solid.f(x); g.solid.f(y); g.solid.f(z - z0); g.solid.i(m)
    }

    /** A quad through four points in order round it. */
    private fun quad(
        x0: Double, y0: Double, zA: Double, x1: Double, y1: Double, zB: Double,
        x2: Double, y2: Double, zC: Double, x3: Double, y3: Double, zD: Double, k: Double, kind: Int = 0, bias: Int = 0,
    ) {
        val m = meta(k, kind, bias)
        vert(x0, y0, zA, m); vert(x1, y1, zB, m); vert(x2, y2, zC, m)
        vert(x0, y0, zA, m); vert(x2, y2, zC, m); vert(x3, y3, zD, m)
    }

    private fun wallX(x: Double, za: Double, zb: Double, ya: Double, yb: Double, k: Double, kind: Int = 0, bias: Int = 0) =
        quad(x, yb, za, x, ya, za, x, ya, zb, x, yb, zb, k, kind, bias)

    private fun wallZ(z: Double, xa: Double, xb: Double, ya: Double, yb: Double, k: Double, kind: Int = 0, bias: Int = 0) =
        quad(xa, yb, z, xa, ya, z, xb, ya, z, xb, yb, z, k, kind, bias)

    private fun line(x1: Double, y1: Double, zA: Double, x2: Double, y2: Double, zB: Double, w: Double, k: Double, bias: Int = 1, kind: Int = 0) {
        g.line.begin()
        g.line.f(x1); g.line.f(y1); g.line.f(zA - z0); g.line.f(x2); g.line.f(y2); g.line.f(zB - z0)
        g.line.f(w); g.line.f(k); g.line.f(kind.toFloat()); g.line.f(bias.toFloat())
    }

    /** A round light of radius [r] (never under [MIN_LINE_PX]); [kind] 2 blinks as a beacon. */
    private fun dot(x: Double, y: Double, z: Double, r: Double, k: Double, bias: Int, kind: Int = 1) = line(x, y, z, x, y, z, r, k, bias, kind)

    private fun window(x: Double, y: Double, z: Double, half: Double, alongZ: Boolean, flat: Int, flatCol: Int) {
        g.win.begin()
        g.win.f(x); g.win.f(y); g.win.f(z - z0); g.win.f(if (alongZ) half else -half); g.win.i(flat); g.win.i(flatCol)
    }

    private fun building() {
        if (b.spire > 0) {
            val mx = (b.x0[0] + b.x1[0]) / 2; val mz = (b.z0[0] + b.z1[0]) / 2
            line(mx, b.y1[0], mz, mx, b.spire, mz, 0.6, SPIRE)
            dot(mx, b.spire, mz, 1.2, 0.0, 1)
            dot(mx, b.spire, mz, 0.9, 1.0, 2, kind = 2)
        }
        for (t in 0 until b.tiers) tier(t)
    }

    private fun tier(t: Int) {
        val x0 = b.x0[t]; val x1 = b.x1[t]; val za = b.z0[t]; val zb = b.z1[t]; val y0 = b.y0[t]; val y1 = b.y1[t]
        val near = if (x0 > 0) x0 else x1          // the face turned to the avenue
        val far = if (x0 > 0) x1 else x0
        val out = if (x0 > 0) 1.0 else -1.0        // away from the avenue
        val shopRow = b.front && t == b.tiers - 1
        val wy0 = if (shopRow) SHOP_TOP + 1.4 else y0 + 1.0
        // the faces the avenue can see: its own and the two along the cross streets (dark)
        wallX(near, za, zb, y0, y1, FACE)
        wallZ(za, x0, x1, y0, y1, FACE)
        wallZ(zb, x0, x1, y0, y1, FACE)
        // windows: the flats' own lights
        windows(near, za, near, zb, wy0, y1, 0, true)
        windows(x0, za, x1, za, wy0, y1, 2, false)
        windows(x0, zb, x1, zb, wy0, y1, 3, false)
        // ledges every few storeys
        if (b.style == 0) {
            var y = wy0 - 0.6 + 4 * City.STOREY
            while (y < y1 - 2) {
                line(near, y, za, near, y, zb, 0.22, LEDGE)
                line(near, y, za, far, y, za, 0.22, LEDGE)
                line(near, y, zb, far, y, zb, 0.22, LEDGE)
                y += 4 * City.STOREY
            }
        }
        if (shopRow) shops(near, out, za, zb)
        // edges: the roof's line and the corners, bright: the outline the glasses work with
        line(near, y1, za, near, y1, zb, EDGE_W, ROOF_EDGE)
        line(near, y1, za, far, y1, za, EDGE_W, ROOF_EDGE)
        line(near, y1, zb, far, y1, zb, EDGE_W, ROOF_EDGE)
        line(near, y0, za, near, y1, za, EDGE_W, SIDE_EDGE)
        line(near, y0, zb, near, y1, zb, EDGE_W, SIDE_EDGE)
        line(far, y0, za, far, y1, za, EDGE_W, SIDE_EDGE)
        line(far, y0, zb, far, y1, zb, EDGE_W, SIDE_EDGE)
        // offices: glass fins up the face, a lit crown at the top
        if (b.style == 1) {
            var z = za + City.WIN_X
            while (z < zb - 0.5) { line(near, y0, z, near, y1, z, 0.18, FIN); z += City.WIN_X }
            var x = minOf(x0, x1) + City.WIN_X
            while (x < maxOf(x0, x1) - 0.5) {
                line(x, y0, za, x, y1, za, 0.18, FIN); line(x, y0, zb, x, y1, zb, 0.18, FIN); x += City.WIN_X
            }
            if (t == 0) {
                wallX(near - out * 0.02, za + 0.6, zb - 0.6, y1 - 2.2, y1 - 1.0, CROWN_LIGHT, bias = 1)
                wallZ(za - 0.02, x0 + 0.6, x1 - 0.6, y1 - 2.2, y1 - 1.0, CROWN_LIGHT, bias = 1)
                wallZ(zb + 0.02, x0 + 0.6, x1 - 0.6, y1 - 2.2, y1 - 1.0, CROWN_LIGHT, bias = 1)
            }
        }
    }

    /** A face's windows from ([xa], [za]) to ([xb], [zb]), storeys from [ya] to [yb]. */
    private fun windows(xa: Double, za: Double, xb: Double, zb: Double, ya: Double, yb: Double, face: Int, alongZ: Boolean) {
        val len = if (alongZ) zb - za else abs(xb - xa)
        val cols = ((len - 1.0) / City.WIN_X).toInt()
        val margin = (len - cols * City.WIN_X) / 2
        val rows = ((yb - ya - 1.0) / City.STOREY).toInt()
        if (cols <= 0 || rows <= 0) return
        val half = if (b.style == 1) 1.2 else 0.6
        val lo = minOf(xa, xb)
        // a little off the wall, towards the eye's side of it
        val off = if (alongZ) (if (xa > 0) -0.03 else 0.03) else (if (face == 2) -0.03 else 0.03)
        for (c in 0 until cols) {
            val m = margin + City.WIN_X * (c + 0.5)
            val xc = if (alongZ) xa + off else lo + m
            val zc = if (alongZ) za + m else za + off
            for (r in 0 until rows) {
                val flat = b.seed * 7919 + face * 104729 + (c / 2) * 131 + r * 17
                window(xc, ya + r * City.STOREY, zc, half, alongZ, flat, flat + c)
            }
        }
    }

    /**
     * Shops along the avenue at [x], the street at -[out]: lit windows in panes with a door, things
     * inside black against the light, a sign board with a black bar of letters, a striped awning
     * standing out over the pavement, and here and there a neon sign standing out from the wall
     * (it reaches towards the street, so it runs through the colours: a sign in depth).
     */
    private fun shops(x: Double, out: Double, za0: Double, zb0: Double) {
        var z = za0 + 0.6
        var n = 0
        val sx = x - out * 0.03
        val ix = x - out * 0.06
        while (z + SHOP_W <= zb0 - 0.4) {
            val s = b.seed * 31 + n
            val za = z; val zb = z + SHOP_W
            if (Layers.hash(s, 51) < 0.82) {
                val k = SHOP * (0.55 + 0.45 * Layers.hash(s, 53))
                val door = if (Layers.hash(s, 54) < 0.5) za + 0.3 else zb - 1.5
                var p = za + 0.25
                while (p < zb - 0.3) {
                    val pe = minOf(p + 1.25, zb - 0.25)
                    if (abs(p - door) > 0.2) wallX(sx, p, pe - 0.12, 0.5, SHOP_TOP - 0.3, k, bias = 1)
                    else wallX(sx, p, pe - 0.12, 0.05, SHOP_TOP - 0.3, SHOP * 0.45, bias = 1)
                    p = pe
                }
                // inside: shelves, or a counter with people, or a café's tables and people
                val inside = Layers.hash(s, 59)
                if (inside < 0.35) {
                    for (y in doubleArrayOf(1.2, 2.0, 2.8)) wallX(ix, za + 0.4, zb - 0.4, y - 0.06, y + 0.06, 0.0, bias = 2)
                } else {
                    val people = 1 + (3 * Layers.hash(s, 60)).toInt()
                    for (q in 0 until people) {
                        val zq = za + (zb - za) * (0.2 + 0.6 * Layers.hash(s, 61 + q))
                        val hq = 1.6 + 0.25 * Layers.hash(s, 65 + q)
                        wallX(ix, zq - 0.21, zq + 0.21, 0.5, hq - 0.3, 0.0, bias = 2)
                        dot(ix, hq - 0.12, zq, 0.15, 0.0, 2)
                    }
                    if (inside < 0.7) wallX(ix, za + 0.6, zb - 0.6, 0.5, 1.1, 0.0, bias = 2)
                    else for (q in 0..1) dot(ix, 0.85, za + (zb - za) * (0.3 + 0.4 * q), 0.4, 0.0, 2)
                }
                for (q in 0..1) dot(ix, SHOP_TOP - 0.7, za + (zb - za) * (0.3 + 0.4 * q), 0.12, 1.0, 3)
                if (Layers.hash(s, 52) < 0.7) {
                    wallX(sx, za + 0.3, zb - 0.3, SHOP_TOP + 0.15, SHOP_TOP + 1.0, SIGN, bias = 1)
                    val l0 = za + 0.6 + 0.8 * Layers.hash(s, 55)
                    wallX(ix, l0, l0 + (zb - za) * 0.5, SHOP_TOP + 0.45, SHOP_TOP + 0.7, 0.0, bias = 2)
                }
                if (Layers.hash(s, 56) < 0.55) awning(x, out, za + 0.15, zb - 0.15)
            } else {
                // shut: a dark shutter with a dim line
                line(sx, 1.6, za + 0.3, sx, 1.6, zb - 0.3, 0.1, 0.25)
            }
            if (Layers.hash(s, 57) < 0.3) neon(x, out, zb)
            z += SHOP_W + 0.4; n++
        }
        // the ground floor's cornice
        line(sx, SHOP_TOP + 1.15, za0, sx, SHOP_TOP + 1.15, zb0, 0.25, AWNING)
    }

    private fun awning(x: Double, out: Double, za: Double, zb: Double) {
        val yt = SHOP_TOP + 0.05; val yb = SHOP_TOP - 0.55
        val xo = x - out * 1.6
        var z = za; var on = true
        while (z < zb - 0.01) {
            val ze = minOf(zb, z + 0.55)
            quad(x, yt, z, xo, yb, z, xo, yb, ze, x, yt, ze, if (on) AWNING else AWNING * 0.35)
            z = ze; on = !on
        }
        line(xo, yb, za, xo, yb, zb, 0.08, 0.0)
    }

    private fun neon(x: Double, out: Double, z: Double) {
        val y0 = SHOP_TOP + 1.6; val y1 = y0 + 3.5 + 3.0 * Layers.hash(b.seed * 31 + z.toInt(), 58)
        val xa = x - out * 0.4; val xb = x - out * 1.5
        // a black frame, then the lit face in pieces (black bars between: letters), flickering now and then
        wallZ(z, minOf(xa, xb) - 0.12, maxOf(xa, xb) + 0.12, y0 - 0.12, y1 + 0.12, 0.0)
        val steps = maxOf(2, ((y1 - y0) / 1.2).toInt())
        val h = (y1 - y0) / steps
        var y = y0
        for (i in 0 until steps) {
            wallZ(z - 0.04, minOf(xa, xb), maxOf(xa, xb), y + 0.18, y + h - 0.18, NEON, kind = 1, bias = 1)
            wallZ(z + 0.04, minOf(xa, xb), maxOf(xa, xb), y + 0.18, y + h - 0.18, NEON, kind = 1, bias = 1)
            y += h
        }
        line(x, y1 - 0.3, z, xb, y1 - 0.3, z, 0.08, POLE)
    }

    /** A street lamp in a cross street at ([x], [z]), its arm out over [az] along z. */
    private fun lamp(x: Double, z: Double, az: Double) {
        val hz = z + az * 2.2
        line(x, 0.0, z, x, City.LAMP_Y, z, 0.2, POLE)
        line(x, City.LAMP_Y, z, x, City.LAMP_Y + 0.25, hz, 0.14, POLE)
        dot(x, City.LAMP_Y, hz, 0.55, 0.0, 1)
        dot(x, City.LAMP_Y, hz, 0.4, 1.0, 2)
    }

    private class Uniforms {
        var r = -1; var u = -1; var f = -1; var eye = -1; var xy = -1; var z = -1; var mpp = -1; var t = -1
        var light = -1; var steps = -1; var places = -1; var ramp = -1; var win = -1; var minPx = -1
        fun find(p: Int) {
            r = glGetUniformLocation(p, "u_r"); u = glGetUniformLocation(p, "u_u"); f = glGetUniformLocation(p, "u_f")
            eye = glGetUniformLocation(p, "u_eye"); xy = glGetUniformLocation(p, "u_xy"); z = glGetUniformLocation(p, "u_z")
            mpp = glGetUniformLocation(p, "u_mpp"); t = glGetUniformLocation(p, "u_t"); light = glGetUniformLocation(p, "u_light")
            steps = glGetUniformLocation(p, "u_steps"); places = glGetUniformLocation(p, "u_places"); ramp = glGetUniformLocation(p, "u_ramp")
            win = glGetUniformLocation(p, "u_win"); minPx = glGetUniformLocation(p, "u_minPx")
        }
    }

    companion object {
        private val SIDES = intArrayOf(1, -1)
        private val LITTLE = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN
        /** Blocks kept made behind and ahead of the eye's (City.SEE is under seven blocks). */
        private const val BLOCKS_BACK = 7
        private const val BLOCKS_AHEAD = 7
        private const val MAX_CHUNKS = 2 * (BLOCKS_BACK + BLOCKS_AHEAD + 1)
        /** No building is taller (the city's tallest: a tower and its spire). */
        private const val TALLEST = 300.0
        private const val SOLID_WORDS = 4
        private const val SOLID_STRIDE = SOLID_WORDS * 4
        private const val WIN_WORDS = 6
        private const val WIN_STRIDE = WIN_WORDS * 4
        private const val LINE_WORDS = 10
        private const val LINE_STRIDE = LINE_WORDS * 4

        /** Depth: nothing of a building is nearer than the pavement; a decal's step forward in the depth buffer (16 bits on the walls). */
        private const val NEAR_CLIP = 6f
        private const val FAR_CLIP = 700f
        private const val BIAS = 1.5e-4f
        private const val MIN_LINE_PX = 2f

        private const val SHOP_TOP = 4.0
        private const val SHOP_W = 5.2
        private const val WIN_H = 1.8

        // how much of its colour's light each part gets: solids dark, outlines and lights bright
        private const val FACE = 0.1875
        private const val ROOF_EDGE = 1.0
        private const val SIDE_EDGE = 0.75
        private const val SPIRE = 0.75
        private const val FIN = 0.375
        private const val LEDGE = 0.5
        private const val CROWN_LIGHT = 0.875
        private const val WINDOW_K = 1f
        private const val SHOP = 0.875
        private const val SIGN = 1.0
        private const val NEON = 1.0
        private const val AWNING = 0.75
        private const val POLE = 0.375
        private const val EDGE_W = 0.3

        private val STEP_RGB = FloatArray(15).also {
            for (i in 0 until 5) {
                val c = PrismDraw.STEPS[i]
                it[i * 3] = ((c shr 16) and 0xFF) / 255f; it[i * 3 + 1] = ((c shr 8) and 0xFF) / 255f; it[i * 3 + 2] = (c and 0xFF) / 255f
            }
        }
        private val PLACE_F = FloatArray(5) { PrismDraw.PLACES[it].toFloat() }

        private val COMMON = """
uniform vec3 u_r; uniform vec3 u_u; uniform vec3 u_f; uniform vec3 u_eye;
uniform vec4 u_xy; uniform vec3 u_z; uniform float u_mpp; uniform float u_t;
out vec3 v_rel; out float v_k;
vec4 clip(vec3 p, float bias) {
    vec3 rel = p - u_eye;
    v_rel = rel;
    float d = dot(rel, u_f);
    return vec4(u_xy.x * dot(rel, u_r) + u_xy.y * d, u_xy.z * dot(rel, u_u) + u_xy.w * d, u_z.x * d + u_z.y - bias * u_z.z * d, d);
}
"""

        val SOLID_VS = """#version 300 es
layout(location = 0) in vec3 a_p;
layout(location = 1) in vec4 a_m;
$COMMON
float rnd(vec3 p, float s) { return fract(sin(dot(floor(p * 0.5), vec3(12.9898, 78.233, 37.719)) + s * 1.7) * 43758.5453); }
void main() {
    float k = a_m.x;
    float kind = a_m.y * 255.0;
    // neon: now and then a flicker
    if (kind > 0.5 && rnd(vec3(0.0, 0.0, a_p.z * 4.0), floor(u_t * 3.0)) < 0.04) k *= 0.3;
    v_k = k;
    gl_Position = clip(a_p, a_m.z * 255.0);
}"""

        val WIN_VS = """#version 300 es
layout(location = 0) in vec4 a_c;
layout(location = 1) in ivec2 a_id;
uniform vec2 u_win;
$COMMON
uint hu(int a, int b) { uint h = uint(a) * 374761393u + uint(b) * 668265263u; h = (h ^ (h >> 13u)) * 1274126177u; return h ^ (h >> 16u); }
float hf(int a, int b) { return float(hu(a, b) & 0xFFFFFFu) / 16777216.0; }
void main() {
    // the flat's light, as City.window: on and off on its own, now and then a television
    int fl = a_id.x;
    float period = 120.0 + 360.0 * hf(fl, 1);
    float phase = hf(fl, 2) * period;
    int slot = int(floor((u_t + phase) / period));
    float v = 0.0;
    if (hf(fl, slot) < 0.36 && hf(a_id.y, slot + 7) >= 0.18) {
        float level = hf(fl, 3);
        v = level < 0.3 ? 0.45 : (level < 0.75 ? 0.7 : 0.95);
        if (hf(fl, 4) < 0.06) v *= 0.72 + 0.28 * sin(u_t * 9.0 + float(fl & 1023)) * sin(u_t * 3.7 + float(fl & 511));
    }
    if (v <= 0.0) { v_k = 0.0; v_rel = vec3(0.0); gl_Position = vec4(2.0, 2.0, 2.0, 1.0); return; }
    float sx = (gl_VertexID & 2) != 0 ? 1.0 : -1.0;
    float sy = (gl_VertexID & 1) != 0 ? 1.0 : 0.0;
    vec3 p = a_c.xyz;
    float h = abs(a_c.w);
    if (a_c.w >= 0.0) p.z += sx * h; else p.x += sx * h;
    p.y += sy * u_win.x;
    v_k = v * u_win.y;
    gl_Position = clip(p, 1.0);
}"""

        val LINE_VS = """#version 300 es
layout(location = 0) in vec3 a_a;
layout(location = 1) in vec3 a_b;
layout(location = 2) in vec4 a_m;
uniform float u_minPx;
$COMMON
out vec2 v_uv;
void main() {
    float e = (gl_VertexID & 2) != 0 ? 1.0 : 0.0;
    float s = (gl_VertexID & 1) != 0 ? 1.0 : -1.0;
    float kind = a_m.z;
    vec3 p = mix(a_a, a_b, e);
    float d = max(dot(p - u_eye, u_f), 0.5);
    float k = a_m.y;
    if (kind > 0.5) {
        // a round light: a square facing the picture, cut round
        float r = max(a_m.x, 0.5 * u_minPx * 1.3 * d * u_mpp);
        if (kind > 1.5 && mod(u_t + fract(a_a.x * 0.37 + a_a.z * 0.11) * 7.0, 1.6) >= 0.35) k = 0.0;
        float sx = e * 2.0 - 1.0;
        p += (u_r * sx + u_u * s) * r;
        v_uv = vec2(sx, s);
    } else {
        float w = max(a_m.x, u_minPx * d * u_mpp);
        vec3 dir = a_b - a_a;
        vec3 n = cross(dir, p - u_eye);
        float ln = length(n);
        n = ln > 1e-6 ? n / ln : u_r;
        p += n * s * w * 0.5;
        v_uv = vec2(0.0);
    }
    v_k = k;
    gl_Position = clip(p, a_m.w);
}"""

        private val RAMP = """
uniform vec3 u_light; uniform vec3 u_steps[5]; uniform float u_places[5]; uniform vec2 u_ramp;
out vec4 o;
vec3 depthColour() {
    float d2 = dot(v_rel, v_rel);
    float t = d2 <= u_ramp.x ? 1.0 : max(0.0, 1.0 - 0.5 * log(d2 / u_ramp.x) * u_ramp.y);
    vec3 c;
    if (t <= u_places[1]) c = mix(u_steps[0], u_steps[1], clamp((t - u_places[0]) / (u_places[1] - u_places[0]), 0.0, 1.0));
    else if (t <= u_places[2]) c = mix(u_steps[1], u_steps[2], (t - u_places[1]) / (u_places[2] - u_places[1]));
    else if (t <= u_places[3]) c = mix(u_steps[2], u_steps[3], (t - u_places[2]) / (u_places[3] - u_places[2]));
    else c = mix(u_steps[3], u_steps[4], clamp((t - u_places[3]) / (u_places[4] - u_places[3]), 0.0, 1.0));
    return c * u_light * v_k;
}
"""

        val FS = """#version 300 es
precision highp float;
in vec3 v_rel; in float v_k;
$RAMP
void main() { o = vec4(depthColour(), 1.0); }"""

        val LINE_FS = """#version 300 es
precision highp float;
in vec3 v_rel; in float v_k; in vec2 v_uv;
$RAMP
void main() {
    if (dot(v_uv, v_uv) > 1.0) discard;
    o = vec4(depthColour(), 1.0);
}"""
    }
}
