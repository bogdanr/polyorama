package io.github.bogdanr.polyorama.agent.entity

import io.github.bogdanr.polyorama.agent.scene.SceneHost
import android.content.Context
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.entity.AvatarGeometry
import io.github.bogdanr.polyorama.core.entity.AvatarLook
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * What a drawn god shows next (plan entity-v1, E5b): its [AvatarLook]'s values, by name. The main
 * thread [put]s, the GL thread draws the latest.
 */
class AvatarFrame(val look: AvatarLook) {
    private val v = FloatArray(look.names.size)
    private val geo = look.geometry?.twin()
    private var visible = false
    var cx = Design.W / 2
    var cy = look.centreY

    /** [values] by the look's names, and its [AvatarLook.geometry] (copied). */
    @Synchronized fun put(values: FloatArray) {
        System.arraycopy(values, 0, v, 0, v.size)
        look.geometry?.let { g -> geo?.let { g.copyTo(it) } }
        visible = true
    }
    @Synchronized fun hide() { visible = false }
    @Synchronized fun take(out: FloatArray, outGeo: AvatarGeometry?): Boolean {
        System.arraycopy(v, 0, out, 0, v.size)
        if (outGeo != null) geo?.copyTo(outGeo)
        return visible
    }
}

/**
 * The drawn gods (plan entity-v1, E5b). Their shaders are assets (`assets/entity/common.glsl` + the
 * look's own), the same files the host look-dev harness renders. Per surface: the studio is baked
 * once into an env atlas (`bake.glsl`: one texture read per reflection instead of four softboxes
 * per pixel, the Mali-G31's budget). Per frame: the veil is cleared over the whole surface and the
 * avatar drawn only inside its box (scissor), premultiplied over the veil.
 */
/** [before] runs on the GL thread right before each frame (the stage poses the god for the time it is drawn). */
class AvatarRenderer(ctx: Context, private val frame: AvatarFrame, private val broken: () -> Unit, private val before: () -> Unit = {}) : GLSurfaceView.Renderer {
    private val look = frame.look
    private val common = asset(ctx, "common")
    private val bakeSrc = asset(ctx, "bake")
    private val avatarSrc = if (look.shader.isEmpty()) null else asset(ctx, look.shader)
    private val meshSrc = if (look.needsDepth && (look.geometry?.mesh?.verts?.size ?: 0) > 0) asset(ctx, "mesh_v") to asset(ctx, "mesh_f") else null
    // a rigged god: skinned on the GPU from buffers uploaded once
    private val model = look.model
    private val skinSrc = if (model != null) asset(ctx, "skin_v") to asset(ctx, "skin_f") else null
    private var skinProg = 0
    private var skinVbo = 0; private var skinJbo = 0; private var skinIbo = 0
    private var bonesTex = 0; private var baseTex = 0; private var normalTex = 0
    private var bonesBuf: FloatBuffer? = null
    private var skinLocs = IntArray(0)
    private var uPlace = -1
    private val placeM = FloatArray(16)
    /** Few bones go in uniforms (cheap on the Mali), many in a float texture. */
    private val bonesU = model != null && model.bones <= MAX_UNIFORM_BONES
    private val cull = "CULL" in look.defines
    private var uBoneU = -1
    private var meshProg = 0
    private var ibo = 0
    private var ibuf: java.nio.ShortBuffer? = null
    private val bakeSrcs = look.bakes.map { asset(ctx, it.shader) }
    private var baked = IntArray(0)
    private var bakedLocs = IntArray(0)
    private val vals = FloatArray(look.names.size)
    // ribbons and points (the Deep One's tentacles, lights, snow), when the look has them
    private val geo = look.geometry?.twin()
    private val ribbonSrc = if (geo != null) asset(ctx, "ribbon_v") to asset(ctx, "ribbon_f") else null
    private val pointSrc = if (geo != null) asset(ctx, "point_v") to asset(ctx, "point_f") else null
    private var ribbonProg = 0
    private var pointProg = 0
    private var vbo = 0
    private var buf: FloatBuffer? = null
    private val iVeil = look.names.indexOf("uVeil")
    private val iZoom = look.names.indexOf("uZoom")
    private var prog = 0
    private var env = 0
    private var w = 0
    private var h = 0
    private var locs = IntArray(0)
    private var uC = -1; private var uScale = -1; private var uH = -1; private var uEnv = -1
    private var fails = 0
    private var frames = 0
    private var since = 0L
    private var logged = 0
    private val label = "entity ${look.avatar.id}"

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        prog = if (avatarSrc != null) program(common + avatarSrc) else 0
        if (meshSrc != null) {
            meshProg = program(common + meshSrc.second, meshSrc.first)
            val b = IntArray(1); glGenBuffers(1, b, 0); ibo = b[0]
            ibuf = ByteBuffer.allocateDirect(geo!!.mesh.tris.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        }
        if (ribbonSrc != null && pointSrc != null) {
            ribbonProg = program(common + ribbonSrc.second, ribbonSrc.first)
            pointProg = program(common + pointSrc.second, pointSrc.first)
            val b = IntArray(1); glGenBuffers(1, b, 0); vbo = b[0]
            val n = maxOf(geo!!.back.ribbon.size, geo.back.points.size, geo.mesh.verts.size)
            buf = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        }
        if (skinSrc != null && model != null) skinSetup(model, skinSrc)
        locs = IntArray(look.names.size) { if (prog != 0) glGetUniformLocation(prog, look.names[it]) else -1 }
        uC = glGetUniformLocation(prog, "uC"); uScale = glGetUniformLocation(prog, "uScale")
        uH = glGetUniformLocation(prog, "uH"); uEnv = glGetUniformLocation(prog, "uEnv")
        // the studio: four 256x256 roughness tiles in one RGBA8 texture
        env = bake(bakeSrc, ENV_W, ENV_H, GL_CLAMP_TO_EDGE)
        baked = IntArray(look.bakes.size) { bake(bakeSrcs[it], look.bakes[it].w, look.bakes[it].h, GL_REPEAT) }
        bakedLocs = IntArray(look.bakes.size) { if (prog != 0) glGetUniformLocation(prog, look.bakes[it].uniform) else -1 }
    }

    /** The rigged body's buffers (interleaved floats, u16 bones, indices), its textures, its bone texture. */
    private fun skinSetup(m: io.github.bogdanr.polyorama.core.entity.GodModel, src: Pair<String, String>) {
        // the look's switches, after each source's #version line
        val defs = (look.defines + (if (bonesU) listOf("BONES_U ${m.bones}") else emptyList())).joinToString("") { "#define $it\n" }
        fun withDefs(x: String) = x.indexOf('\n').let { x.substring(0, it + 1) + defs + x.substring(it + 1) }
        skinProg = program(withDefs(common + src.second), withDefs(src.first))
        val b = IntArray(3); glGenBuffers(3, b, 0); skinVbo = b[0]; skinJbo = b[1]; skinIbo = b[2]
        val v = m.vertices
        val f = ByteBuffer.allocateDirect(v * SKIN_STRIDE * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (i in 0 until v) {
            f.put(m.pos, 3 * i, 3); f.put(m.nrm, 3 * i, 3); f.put(m.tan, 4 * i, 4); f.put(m.uv, 2 * i, 2)
            f.put(m.wgt, 4 * i, 4); f.put(m.partOf(i).toFloat())
        }
        f.flip()
        glBindBuffer(GL_ARRAY_BUFFER, skinVbo); glBufferData(GL_ARRAY_BUFFER, v * SKIN_STRIDE * 4, f, GL_STATIC_DRAW)
        val j = ByteBuffer.allocateDirect(v * 8).order(ByteOrder.nativeOrder()).asShortBuffer(); j.put(m.jnt); j.flip()
        glBindBuffer(GL_ARRAY_BUFFER, skinJbo); glBufferData(GL_ARRAY_BUFFER, v * 8, j, GL_STATIC_DRAW)
        glBindBuffer(GL_ARRAY_BUFFER, 0)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, skinIbo)
        if (m.index32) {
            val ib = ByteBuffer.allocateDirect(m.triangles * 12).order(ByteOrder.nativeOrder()).asIntBuffer(); ib.put(m.tri32!!); ib.flip()
            glBufferData(GL_ELEMENT_ARRAY_BUFFER, m.triangles * 12, ib, GL_STATIC_DRAW)
        } else {
            val ib = ByteBuffer.allocateDirect(m.triangles * 6).order(ByteOrder.nativeOrder()).asShortBuffer(); ib.put(m.tri16!!); ib.flip()
            glBufferData(GL_ELEMENT_ARRAY_BUFFER, m.triangles * 6, ib, GL_STATIC_DRAW)
        }
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0)
        // the bones: 64 a row, 3 RGBA32F texels each (Rig.palette's layout, uploaded as is)
        uBoneU = glGetUniformLocation(skinProg, "uBoneU")
        val rows = if (bonesU) 0 else (m.bones + 63) / 64
        bonesBuf = ByteBuffer.allocateDirect(rows * 64 * 12 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        if (!bonesU) {
            val t = IntArray(1); glGenTextures(1, t, 0); bonesTex = t[0]
            glBindTexture(GL_TEXTURE_2D, bonesTex)
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA32F, 192, rows, 0, GL_RGBA, GL_FLOAT, null)
            for (p in intArrayOf(GL_TEXTURE_MIN_FILTER, GL_TEXTURE_MAG_FILTER)) glTexParameteri(GL_TEXTURE_2D, p, GL_NEAREST)
        }
        baseTex = image(m.texture("base"))
        normalTex = image(m.texture("normal"))
        skinLocs = IntArray(look.names.size) { glGetUniformLocation(skinProg, look.names[it]) }
        uPlace = glGetUniformLocation(skinProg, "uPlace")
    }

    /** A JPEG/PNG into a mipmapped texture (0 when there is none). */
    private fun image(bytes: ByteArray?): Int {
        if (bytes == null) return 0
        val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return 0
        val t = IntArray(1); glGenTextures(1, t, 0)
        glBindTexture(GL_TEXTURE_2D, t[0])
        android.opengl.GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0)
        bmp.recycle()
        glGenerateMipmap(GL_TEXTURE_2D)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_REPEAT)
        return t[0]
    }

    /** The rigged body: skinned on the GPU, depth-tested and written. */
    private fun skin(sk: AvatarGeometry.Skin, s: Float, zoom: Float) {
        val m = model ?: return; val bb = bonesBuf
        if (sk.boneN < 1) return
        glEnable(GL_DEPTH_TEST); glDepthFunc(GL_LEQUAL); glDepthMask(true)
        use(skinProg, s, zoom)
        for (i in skinLocs.indices) if (skinLocs[i] >= 0) glUniform1f(skinLocs[i], vals[i])
        // the place, 3x4 row major -> a column-major mat4
        val p = sk.place
        placeM[0] = p[0]; placeM[1] = p[4]; placeM[2] = p[8]; placeM[3] = 0f
        placeM[4] = p[1]; placeM[5] = p[5]; placeM[6] = p[9]; placeM[7] = 0f
        placeM[8] = p[2]; placeM[9] = p[6]; placeM[10] = p[10]; placeM[11] = 0f
        placeM[12] = p[3]; placeM[13] = p[7]; placeM[14] = p[11]; placeM[15] = 1f
        glUniformMatrix4fv(uPlace, 1, false, placeM, 0)
        if (bonesU) glUniform4fv(uBoneU, sk.boneN * 3, sk.palette, 0)
        else {
            bb!!.clear(); bb.put(sk.palette, 0, sk.boneN * 12); bb.position(0)
            glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, bonesTex)
            glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 192, (sk.boneN + 63) / 64, GL_RGBA, GL_FLOAT, bb)
            glUniform1i(glGetUniformLocation(skinProg, "uBones"), 0)
        }
        glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D, baseTex); glUniform1i(glGetUniformLocation(skinProg, "uBase"), 1)
        glActiveTexture(GL_TEXTURE2); glBindTexture(GL_TEXTURE_2D, if (normalTex != 0) normalTex else baseTex); glUniform1i(glGetUniformLocation(skinProg, "uNormal"), 2)
        glUniform1f(glGetUniformLocation(skinProg, "uHasNormal"), if (normalTex != 0) 1f else 0f)
        glActiveTexture(GL_TEXTURE3); glBindTexture(GL_TEXTURE_2D, env); glUniform1i(glGetUniformLocation(skinProg, "uEnv"), 3)
        glActiveTexture(GL_TEXTURE0)
        val stride = SKIN_STRIDE * 4
        glBindBuffer(GL_ARRAY_BUFFER, skinVbo)
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 3, GL_FLOAT, false, stride, 0)
        glEnableVertexAttribArray(1); glVertexAttribPointer(1, 3, GL_FLOAT, false, stride, 12)
        glEnableVertexAttribArray(2); glVertexAttribPointer(2, 4, GL_FLOAT, false, stride, 24)
        glEnableVertexAttribArray(3); glVertexAttribPointer(3, 2, GL_FLOAT, false, stride, 40)
        glEnableVertexAttribArray(5); glVertexAttribPointer(5, 4, GL_FLOAT, false, stride, 48)
        glEnableVertexAttribArray(6); glVertexAttribPointer(6, 1, GL_FLOAT, false, stride, 64)
        glBindBuffer(GL_ARRAY_BUFFER, skinJbo)
        glEnableVertexAttribArray(4); glVertexAttribIPointer(4, 4, GL_UNSIGNED_SHORT, 8, 0)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, skinIbo)
        if (cull) { glEnable(GL_CULL_FACE); glCullFace(GL_BACK); glFrontFace(GL_CCW) }
        glDrawElements(GL_TRIANGLES, m.triangles * 3, if (m.index32) GL_UNSIGNED_INT else GL_UNSIGNED_SHORT, 0)
        glDisable(GL_CULL_FACE)
        for (a in 0..6) glDisableVertexAttribArray(a)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0); glBindBuffer(GL_ARRAY_BUFFER, 0)
        glDisable(GL_DEPTH_TEST)
    }

    /** Draws [src] once into a new [tw] x [th] RGBA8 texture. */
    private fun bake(src: String, tw: Int, th: Int, wrapS: Int): Int {
        val p = program(common + src)
        val t = IntArray(1); glGenTextures(1, t, 0)
        glBindTexture(GL_TEXTURE_2D, t[0])
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, tw, th, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, wrapS)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        val fb = IntArray(1); glGenFramebuffers(1, fb, 0)
        glBindFramebuffer(GL_FRAMEBUFFER, fb[0])
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, t[0], 0)
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) throw IllegalStateException("env framebuffer incomplete")
        glViewport(0, 0, tw, th)
        glDisable(GL_BLEND); glDisable(GL_SCISSOR_TEST)
        glUseProgram(p)
        glDrawArrays(GL_TRIANGLES, 0, 3)
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
        glDeleteFramebuffers(1, fb, 0); glDeleteProgram(p)
        return t[0]
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) { w = width; h = height; glViewport(0, 0, w, h) }

    override fun onDrawFrame(gl: GL10?) {
        try {
            before()
            draw()
            fails = 0
        } catch (t: Throwable) {
            fails++
            if (fails == 1 || fails % 100 == 0) SceneHost.current.caught("$label frame ($fails in a row)", t)
            runCatching { glDisable(GL_SCISSOR_TEST); glClearColor(0f, 0f, 0f, veil()); glClear(GL_COLOR_BUFFER_BIT) }
            if (fails == MAX_FAILS) broken()
        }
    }

    private fun veil() = if (iVeil >= 0) vals[iVeil] else 0f

    private fun draw() {
        val shown = frame.take(vals, geo)
        glViewport(0, 0, w, h)
        glDisable(GL_SCISSOR_TEST)
        glDisable(GL_BLEND)
        glClearColor(0f, 0f, 0f, veil())
        glClearDepthf(1f)
        glClear(GL_COLOR_BUFFER_BIT or (if (look.needsDepth) GL_DEPTH_BUFFER_BIT else 0))
        if (!shown || w == 0) return
        val s = w / Design.W
        val zoom = if (iZoom >= 0) vals[iZoom] else 1f
        // every pass: premultiplied light over the veil
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        geo?.let { layer(it.back, s, zoom) }
        // the body only where it can draw: its box, else a square of its radius
        var bx0 = -look.radius; var by0 = -look.radius; var bx1 = look.radius; var by1 = look.radius
        geo?.let { bx0 = it.box[0]; by0 = it.box[1]; bx1 = it.box[2]; by1 = it.box[3] }
        val x0 = ((frame.cx + bx0 * zoom) * s - 4).toInt().coerceIn(0, w)
        val x1 = ((frame.cx + bx1 * zoom) * s + 4).toInt().coerceIn(0, w)
        val y0 = (h - ((frame.cy + by1 * zoom) * s + 4)).toInt().coerceIn(0, h)
        val y1 = (h - ((frame.cy + by0 * zoom) * s - 4)).toInt().coerceIn(0, h)
        geo?.let { if (meshProg != 0) mesh(it.mesh, s, zoom) }
        geo?.let { if (skinProg != 0) skin(it.skin, s, zoom) }
        if (prog != 0 && x1 > x0 && y1 > y0) {
        glEnable(GL_SCISSOR_TEST)
        glScissor(x0, y0, x1 - x0, y1 - y0)
        glUseProgram(prog)
        glUniform2f(uC, frame.cx, frame.cy)
        glUniform1f(uScale, s)
        glUniform1f(uH, h.toFloat())
        for (i in locs.indices) if (locs[i] >= 0) glUniform1f(locs[i], vals[i])
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, env)
        glUniform1i(uEnv, 0)
        for (i in baked.indices) {
            glActiveTexture(GL_TEXTURE1 + i); glBindTexture(GL_TEXTURE_2D, baked[i]); glUniform1i(bakedLocs[i], 1 + i)
        }
        glDrawArrays(GL_TRIANGLES, 0, 3)
        glDisable(GL_SCISSOR_TEST)
        }
        // the front layer: depth-tested against the body (a light on its far side is hidden), never writing depth
        if (look.needsDepth) { glEnable(GL_DEPTH_TEST); glDepthFunc(GL_LEQUAL); glDepthMask(false) }
        geo?.let { layer(it.front, s, zoom) }
        glDisable(GL_DEPTH_TEST); glDepthMask(true)
        glDisable(GL_BLEND)
        frames++
        val now = SystemClock.elapsedRealtime()
        if (since == 0L) since = now
        if (now - since >= 10_000) {
            if (logged++ < 3) SceneHost.current.log("$label: ${frames * 1000 / (now - since)} fps")
            frames = 0; since = now
        }
    }

    /** The 3D body: depth-tested and written, so it hides what is behind it. */
    private fun mesh(m: AvatarGeometry.Mesh, s: Float, zoom: Float) {
        val b = buf ?: return; val ib = ibuf ?: return
        if (m.vertN < 3 || m.triN < 1) return
        glEnable(GL_DEPTH_TEST); glDepthFunc(GL_LEQUAL); glDepthMask(true)
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        b.clear(); b.put(m.verts, 0, m.vertN * AvatarGeometry.MESH); b.flip()
        glBufferData(GL_ARRAY_BUFFER, m.vertN * AvatarGeometry.MESH * 4, b, GL_STREAM_DRAW)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, ibo)
        ib.clear(); ib.put(m.tris, 0, m.triN * 3); ib.flip()
        glBufferData(GL_ELEMENT_ARRAY_BUFFER, m.triN * 3 * 2, ib, GL_STREAM_DRAW)
        use(meshProg, s, zoom)
        val stride = AvatarGeometry.MESH * 4
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 3, GL_FLOAT, false, stride, 0)
        glEnableVertexAttribArray(1); glVertexAttribPointer(1, 4, GL_FLOAT, false, stride, 12)
        glDrawElements(GL_TRIANGLES, m.triN * 3, GL_UNSIGNED_SHORT, 0)
        glDisableVertexAttribArray(0); glDisableVertexAttribArray(1)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0); glBindBuffer(GL_ARRAY_BUFFER, 0)
        glDisable(GL_DEPTH_TEST)
    }

    /** One layer of ribbons, then its points. */
    private fun layer(l: AvatarGeometry.Layer, s: Float, zoom: Float) {
        val b = buf ?: return
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        if (l.ribbonN >= 3) {
            b.clear(); b.put(l.ribbon, 0, l.ribbonN * AvatarGeometry.RIBBON); b.flip()
            glBufferData(GL_ARRAY_BUFFER, l.ribbonN * AvatarGeometry.RIBBON * 4, b, GL_STREAM_DRAW)
            use(ribbonProg, s, zoom)
            val stride = AvatarGeometry.RIBBON * 4
            glEnableVertexAttribArray(0); glVertexAttribPointer(0, 2, GL_FLOAT, false, stride, 0)
            glEnableVertexAttribArray(1); glVertexAttribPointer(1, 4, GL_FLOAT, false, stride, 8)
            glEnableVertexAttribArray(2); glVertexAttribPointer(2, 1, GL_FLOAT, false, stride, 24)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, l.ribbonN)
        }
        if (l.pointN > 0) {
            b.clear(); b.put(l.points, 0, l.pointN * AvatarGeometry.POINT); b.flip()
            glBufferData(GL_ARRAY_BUFFER, l.pointN * AvatarGeometry.POINT * 4, b, GL_STREAM_DRAW)
            use(pointProg, s, zoom)
            val stride = AvatarGeometry.POINT * 4
            glEnableVertexAttribArray(0); glVertexAttribPointer(0, 3, GL_FLOAT, false, stride, 0)
            glEnableVertexAttribArray(1); glVertexAttribPointer(1, 4, GL_FLOAT, false, stride, 12)
            glDisableVertexAttribArray(2)
            glDrawArrays(GL_POINTS, 0, l.pointN)
        }
        glDisableVertexAttribArray(0); glDisableVertexAttribArray(1); glDisableVertexAttribArray(2)
        glBindBuffer(GL_ARRAY_BUFFER, 0)
    }

    private fun use(p: Int, s: Float, zoom: Float) {
        glUseProgram(p)
        glUniform2f(glGetUniformLocation(p, "uC"), frame.cx, frame.cy)
        glUniform1f(glGetUniformLocation(p, "uScale"), s)
        glUniform1f(glGetUniformLocation(p, "uH"), h.toFloat())
        glUniform1f(glGetUniformLocation(p, "uW"), w.toFloat())
        glUniform1f(glGetUniformLocation(p, "uZoom"), zoom)
        for (n in GEO_UNIFORMS) { val i = look.names.indexOf(n); if (i >= 0) glUniform1f(glGetUniformLocation(p, n), vals[i]) }
    }

    private fun program(fs: String, vs: String = VERT): Int {
        fun shader(type: Int, src: String): Int {
            val s = glCreateShader(type)
            glShaderSource(s, src); glCompileShader(s)
            val ok = IntArray(1); glGetShaderiv(s, GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) throw IllegalStateException("shader: " + glGetShaderInfoLog(s))
            return s
        }
        val p = glCreateProgram()
        glAttachShader(p, shader(GL_VERTEX_SHADER, vs)); glAttachShader(p, shader(GL_FRAGMENT_SHADER, fs))
        glLinkProgram(p)
        val ok = IntArray(1); glGetProgramiv(p, GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException("link: " + glGetProgramInfoLog(p))
        return p
    }

    companion object {
        private const val MAX_FAILS = 30
        /** Floats per vertex of a rigged body: pos 3, normal 3, tangent 4, uv 2, weights 4, part 1. */
        private const val SKIN_STRIDE = 17
        /** Up to this many bones in uniforms (3 vec4 each; GLES 3 guarantees 256 vertex vec4s). */
        private const val MAX_UNIFORM_BONES = 64
        private const val ENV_W = 1024
        private const val ENV_H = 256
        /** What the ribbon and point passes share with the body. */
        private val GEO_UNIFORMS = listOf("uFade", "uT", "uLight", "uRim", "uVeil", "uPersp")

        private const val VERT = """#version 300 es
void main() {
    vec2 p = vec2(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0);
    gl_Position = vec4(p, 0.0, 1.0);
}"""

        /** A shader: the asset, or on a debug build a look-dev override pushed to `files/entity/<name>.glsl`. */
        private fun asset(ctx: Context, name: String): String {
            if (ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                val f = java.io.File(ctx.filesDir, "entity/$name.glsl")
                if (f.isFile) return f.readText().also { SceneHost.current.log("entity: shader $name from files (look-dev)") }
            }
            return ctx.assets.open("entity/$name.glsl").use { String(it.readBytes(), Charsets.UTF_8) }
        }
    }
}
