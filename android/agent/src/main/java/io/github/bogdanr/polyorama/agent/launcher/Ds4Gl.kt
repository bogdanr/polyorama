package io.github.bogdanr.polyorama.agent.launcher

import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.core.gamepad.Ds4Lines
import io.github.bogdanr.polyorama.core.gamepad.Ds4Mesh
import io.github.bogdanr.polyorama.core.gamepad.PadCamera
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.opengles.GL10

/**
 * Draws the DualShock 4 of Controller Live (Controller Live plan, CL3, CL4) as light lines on black,
 * from the real 3D model ([Ds4Mesh]) and its lines ([Ds4Lines]): creases and part borders fixed on
 * the model, the outline found again each frame from where the camera is.
 *
 *  1. the parts, black (lit ones in the wall's accent), only to hide what is behind: depth, pushed a
 *     little back so the lines lying on a surface stay in front of it. The lightbar's window on the
 *     front is a part of its own, lit while the pad is;
 *  2. the lines, as thick segments placed on the GPU (one instance each), kept where nothing nearer
 *     hides them. The light strip's lines (the thin light along the touchpad's far edge) show only
 *     while it is lit, in the accent.
 * Both through 4× multisampling ([ConfigChooser]): edges are antialiased without an extra pass. The
 * HY300's Mali-G31 has one core and the system composes the screen on it too (keystone), so the work
 * is kept to drawing the model once and ~9000 short quads; a line shader over the screen's pixels ran
 * at 17 frames/s.
 *
 * The projection is [PadCamera]'s, so the Canvas overlay (numbers, finger rings, hold rings) lands on
 * the same spots. The UI thread fills a [Frame] and calls requestRender; the GL thread draws the
 * latest one. A bad frame is recorded and skipped; [onFail] runs after repeated failures.
 */
class Ds4Gl(private val mesh: Ds4Mesh, private val lines: Ds4Lines, private val onFail: () -> Unit) : GLSurfaceView.Renderer {
    /** What to draw: pose, per-part transforms (3×4) and lit levels (parts, then the spots), colours. */
    class Frame(parts: Int) {
        val view = FloatArray(9)
        val part = Array(parts) { FloatArray(12).also { Ds4Mesh.identity(it) } }
        val lit = FloatArray(LIT_N)
        var cx = 640f; var cy = 352f; var scale = 262f
        var accent = 0x3FD8E8
        var line = 0xD9D9D9
        fun copyTo(o: Frame) {
            System.arraycopy(view, 0, o.view, 0, 9)
            for (i in part.indices) System.arraycopy(part[i], 0, o.part[i], 0, 12)
            System.arraycopy(lit, 0, o.lit, 0, LIT_N)
            o.cx = cx; o.cy = cy; o.scale = scale; o.accent = accent; o.line = line
        }
    }

    /** RGB 888 with depth and 4× multisampling, or without the samples where there are none. */
    class ConfigChooser : GLSurfaceView.EGLConfigChooser {
        override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
            for (samples in intArrayOf(4, 0)) {
                val attrs = intArrayOf(
                    EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8,
                    EGL10.EGL_DEPTH_SIZE, 16, EGL10.EGL_RENDERABLE_TYPE, 0x40 /* EGL_OPENGL_ES3_BIT_KHR */,
                    EGL10.EGL_SAMPLE_BUFFERS, if (samples > 0) 1 else 0, EGL10.EGL_SAMPLES, samples,
                    EGL10.EGL_NONE,
                )
                val found = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
                if (egl.eglChooseConfig(display, attrs, found, 1, n) && n[0] > 0) return found[0]!!
            }
            throw IllegalStateException("no EGL config for the pad")
        }
    }

    private val n = mesh.parts.size
    private val shared = Frame(n)
    private val drawn = Frame(n)
    private var dirty = false

    /** Hands a new frame to the GL thread (the caller then requests a render). */
    fun submit(f: Frame) = synchronized(shared) { f.copyTo(shared); dirty = true }

    private var progF = 0
    private var progL = 0
    private val vao = IntArray(n)
    private val counts = IntArray(n)
    private val lineVao = IntArray(2)        // fixed lines, contours
    private val lineVbo = IntArray(3)        // the quad's corners, fixed lines, contours
    private val seg = FloatArray(7 * MAX_CONTOURS)
    private val segBuf: FloatBuffer = ByteBuffer.allocateDirect(seg.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val parts16 = FloatArray(16 * n)
    private var w = 0
    private var h = 0
    private var failures = 0

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        progF = program(VS_F, FS_F)
        progL = program(VS_L, FS_L)
        val vbo = IntArray(n); val ibo = IntArray(n)
        glGenVertexArrays(n, vao, 0); glGenBuffers(n, vbo, 0); glGenBuffers(n, ibo, 0)
        for ((i, p) in mesh.parts.withIndex()) {
            glBindVertexArray(vao[i])
            glBindBuffer(GL_ARRAY_BUFFER, vbo[i]); glBufferData(GL_ARRAY_BUFFER, p.pos.size * 4, floats(p.pos), GL_STATIC_DRAW)
            glEnableVertexAttribArray(0); glVertexAttribPointer(0, 3, GL_FLOAT, false, 12, 0)
            val ib = ByteBuffer.allocateDirect(p.idx.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer().put(p.idx).also { it.position(0) }
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, ibo[i]); glBufferData(GL_ELEMENT_ARRAY_BUFFER, p.idx.size * 2, ib, GL_STATIC_DRAW)
            counts[i] = p.idx.size
        }
        // lines: one quad (a strip of 4 corners) per segment instance: part, end A, end B
        glGenVertexArrays(2, lineVao, 0); glGenBuffers(3, lineVbo, 0)
        glBindBuffer(GL_ARRAY_BUFFER, lineVbo[0])
        glBufferData(GL_ARRAY_BUFFER, 8 * 4, floats(floatArrayOf(0f, -1f, 0f, 1f, 1f, -1f, 1f, 1f)), GL_STATIC_DRAW)
        glBindBuffer(GL_ARRAY_BUFFER, lineVbo[1])
        glBufferData(GL_ARRAY_BUFFER, lines.fixed.size * 4, floats(lines.fixed), GL_STATIC_DRAW)
        glBindBuffer(GL_ARRAY_BUFFER, lineVbo[2])
        glBufferData(GL_ARRAY_BUFFER, seg.size * 4, null, GL_STREAM_DRAW)
        for (k in 0..1) {
            glBindVertexArray(lineVao[k])
            glBindBuffer(GL_ARRAY_BUFFER, lineVbo[0])
            glEnableVertexAttribArray(0); glVertexAttribPointer(0, 2, GL_FLOAT, false, 8, 0)
            glBindBuffer(GL_ARRAY_BUFFER, lineVbo[1 + k])
            glEnableVertexAttribArray(1); glVertexAttribPointer(1, 1, GL_FLOAT, false, 28, 0)
            glEnableVertexAttribArray(2); glVertexAttribPointer(2, 3, GL_FLOAT, false, 28, 4)
            glEnableVertexAttribArray(3); glVertexAttribPointer(3, 3, GL_FLOAT, false, 28, 16)
            for (a in 1..3) glVertexAttribDivisor(a, 1)
        }
        glBindVertexArray(0)
        glBindBuffer(GL_ARRAY_BUFFER, 0)
    }

    private fun floats(a: FloatArray) = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(a).also { it.position(0) }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) { w = width; h = height }

    override fun onDrawFrame(gl: GL10?) {
        try {
            synchronized(shared) { if (dirty) { shared.copyTo(drawn); dirty = false } }
            frame()
            failures = 0
        } catch (e: Exception) {
            CrashLog.caught("ds4 gl", e)
            if (++failures >= 5) onFail()
        }
    }

    private fun frame() {
        val f = drawn
        val k = w / 1280f   // design px → surface px
        glViewport(0, 0, w, h)
        glClearColor(0f, 0f, 0f, 1f); glClearDepthf(0f)
        glDepthMask(true)
        glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        glEnable(GL_DEPTH_TEST)
        glDisable(GL_BLEND)
        for (i in 0 until n) {
            val p = f.part[i]
            for (r in 0..2) for (c in 0..3) parts16[16 * i + 4 * r + c] = p[4 * r + c]
            parts16[16 * i + 12] = 0f; parts16[16 * i + 13] = 0f; parts16[16 * i + 14] = 0f; parts16[16 * i + 15] = 1f
        }

        // ---- 1: the parts, black or lit, a little behind their own lines
        glDepthFunc(GL_GREATER)   // depth grows toward the viewer
        glEnable(GL_POLYGON_OFFSET_FILL); glPolygonOffset(-1.5f, -4f)
        glUseProgram(progF)
        common(progF, f, k)
        val spots = Ds4Mesh.SPOTS
        val sp = FloatArray(12); val on = FloatArray(3)
        for ((i, s) in spots.withIndex()) { sp[4 * i] = s.x; sp[4 * i + 1] = s.z; sp[4 * i + 2] = s.rx; sp[4 * i + 3] = s.rz; on[i] = f.lit[n + i] }
        glUniform4fv(glGetUniformLocation(progF, "uSpot"), 3, sp, 0)
        glUniform1fv(glGetUniformLocation(progF, "uSpotOn"), 3, on, 0)
        rgb(glGetUniformLocation(progF, "uAccent"), f.accent)
        val uPart = glGetUniformLocation(progF, "uPart"); val uFill = glGetUniformLocation(progF, "uFill"); val uSpots = glGetUniformLocation(progF, "uSpots")
        for (i in 0 until n) {
            glUniformMatrix4fv(uPart, 1, true, parts16, 16 * i)
            glUniform1f(uFill, f.lit[i])
            glUniform1i(uSpots, if (mesh.parts[i].role == Ds4Mesh.Role.SHELL_TOP) 1 else 0)
            glBindVertexArray(vao[i])
            glDrawElements(GL_TRIANGLES, counts[i], GL_UNSIGNED_SHORT, 0)
        }
        glDisable(GL_POLYGON_OFFSET_FILL)

        // ---- 2: the lines where nothing nearer hides them
        val nc = lines.contours(f.view, f.part, seg)
        segBuf.position(0); segBuf.put(seg, 0, 7 * nc); segBuf.position(0)
        glBindBuffer(GL_ARRAY_BUFFER, lineVbo[2])
        glBufferData(GL_ARRAY_BUFFER, seg.size * 4, null, GL_STREAM_DRAW)   // a fresh buffer, no wait on the last frame's
        if (nc > 0) glBufferSubData(GL_ARRAY_BUFFER, 0, 7 * nc * 4, segBuf)
        glDepthFunc(GL_GEQUAL); glDepthMask(false)
        glUseProgram(progL)
        common(progL, f, k)
        glUniformMatrix4fv(glGetUniformLocation(progL, "uParts"), n, true, parts16, 0)
        glUniform1fv(glGetUniformLocation(progL, "uLit"), LIT_N, f.lit, 0)
        glUniform1f(glGetUniformLocation(progL, "uHalf"), HALF_WIDTH * k)
        glUniform1i(glGetUniformLocation(progL, "uGlow"), mesh.parts.indexOfFirst { it.role == Ds4Mesh.Role.LIGHTSTRIP })
        rgb(glGetUniformLocation(progL, "uAccent"), f.accent)
        rgb(glGetUniformLocation(progL, "uLine"), f.line)
        glBindVertexArray(lineVao[0]); glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, lines.fixedCount)
        if (nc > 0) { glBindVertexArray(lineVao[1]); glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, nc) }
        glBindVertexArray(0)
        glDepthMask(true)
    }

    /** The projection both programs share ([PadCamera]). */
    private fun common(prog: Int, f: Frame, k: Float) {
        glUniformMatrix3fv(glGetUniformLocation(prog, "uView"), 1, true, f.view, 0)
        glUniform3f(glGetUniformLocation(prog, "uCentre"), PadCamera.CENTRE_X, PadCamera.CENTRE_Y, PadCamera.CENTRE_Z)
        glUniform4f(glGetUniformLocation(prog, "uScreen"), f.cx * k, f.cy * k, f.scale * k, PadCamera.CAMERA)
        glUniform2f(glGetUniformLocation(prog, "uSize"), w.toFloat(), h.toFloat())
    }

    private fun rgb(loc: Int, c: Int) = glUniform3f(loc, ((c shr 16) and 0xFF) / 255f, ((c shr 8) and 0xFF) / 255f, (c and 0xFF) / 255f)

    private fun program(vs: String, fs: String): Int {
        fun sh(type: Int, src: String): Int {
            val s = glCreateShader(type); glShaderSource(s, src); glCompileShader(s)
            val ok = IntArray(1); glGetShaderiv(s, GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) throw IllegalStateException("ds4 shader: ${glGetShaderInfoLog(s)}")
            return s
        }
        val p = glCreateProgram()
        glAttachShader(p, sh(GL_VERTEX_SHADER, vs)); glAttachShader(p, sh(GL_FRAGMENT_SHADER, fs))
        glLinkProgram(p)
        val ok = IntArray(1); glGetProgramiv(p, GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException("ds4 link: ${glGetProgramInfoLog(p)}")
        return p
    }

    companion object {
        /** Lit slots: one per part, then one per spot ([Ds4Mesh.SPOTS]). */
        const val LIT_N = 24
        /** Half a line's width, design px (lines ~3.5 px). */
        const val HALF_WIDTH = 1.75f
        /** The most outline segments a frame (~3500 seen from any side). */
        const val MAX_CONTOURS = 12_000

        /** Pad point → clip space, as [PadCamera.project] does it. */
        private const val PROJECT = """
uniform mat3 uView;
uniform vec3 uCentre;
uniform vec4 uScreen;   // cx, cy, px per unit (surface px), camera distance
uniform vec2 uSize;
vec3 toView(vec3 p) { return uView * (p - uCentre); }
// screen px (y down) of a view point, and its w
vec2 toScreen(vec3 v, out float w) {
    w = (uScreen.w - v.z) / uScreen.w;
    return vec2(uScreen.x + v.x * uScreen.z / w, uScreen.y - v.y * uScreen.z / w);
}
vec4 toClip(vec2 s, float z, float w) {
    vec2 ndc = vec2(s.x / uSize.x * 2.0 - 1.0, 1.0 - s.y / uSize.y * 2.0);
    return vec4(ndc * w, (z / 3.0) * w, w);
}
"""

        private const val VS_F = """#version 300 es
layout(location = 0) in vec3 aPos;
uniform mat4 uPart;
out vec3 vPad;
$PROJECT
void main() {
    vPad = aPos;
    vec3 v = toView((uPart * vec4(aPos, 1.0)).xyz);
    float w;
    vec2 s = toScreen(v, w);
    gl_Position = toClip(s, v.z, w);
}"""

        private const val FS_F = """#version 300 es
precision mediump float;
in vec3 vPad;
uniform float uFill;
uniform int uSpots;
uniform vec4 uSpot[3];
uniform float uSpotOn[3];
uniform vec3 uAccent;
layout(location = 0) out vec4 o;
void main() {
    float l = uFill;
    if (uSpots == 1 && vPad.y > 0.05) {
        for (int k = 0; k < 3; k++) {
            vec2 d = (vPad.xz - uSpot[k].xy) / uSpot[k].zw;
            if (dot(d, d) < 1.0) l = max(l, uSpotOn[k]);
        }
    }
    o = vec4(uAccent * (0.85 * l), 1.0);
}"""

        private const val VS_L = """#version 300 es
layout(location = 0) in vec2 aCorner;   // along (0 = end A, 1 = end B), across (-1, 1)
layout(location = 1) in float aPart;
layout(location = 2) in vec3 aA;
layout(location = 3) in vec3 aB;
uniform mat4 uParts[20];
uniform float uLit[24];
uniform float uHalf;
uniform int uGlow;      // the light strip: its lines are light, not edges
uniform vec3 uAccent;
uniform vec3 uLine;
out vec3 vCol;
$PROJECT
void main() {
    int i = int(aPart + 0.5);
    vec3 va = toView((uParts[i] * vec4(aA, 1.0)).xyz);
    vec3 vb = toView((uParts[i] * vec4(aB, 1.0)).xyz);
    float wa; float wb;
    vec2 sa = toScreen(va, wa);
    vec2 sb = toScreen(vb, wb);
    vec2 d = sb - sa;
    float len = length(d);
    d = len > 1e-4 ? d / len : vec2(1.0, 0.0);
    vec2 across = vec2(-d.y, d.x);
    // each end reaches half a width past its point: neighbouring segments overlap, no gaps at joins
    vec2 s = (aCorner.x < 0.5 ? sa - d * uHalf : sb + d * uHalf) + across * aCorner.y * uHalf;
    vec3 v = aCorner.x < 0.5 ? va : vb;
    gl_Position = toClip(s, v.z, aCorner.x < 0.5 ? wa : wb);
    vCol = mix(uLine, uAccent, min(1.0, uLit[i] * 2.0));
    if (i == uGlow) {
        vCol = uAccent * uLit[i];
        if (uLit[i] <= 0.0) gl_Position = vec4(2.0, 2.0, 2.0, 1.0);   // off: not there at all
    }
}"""

        private const val FS_L = """#version 300 es
precision mediump float;
in vec3 vCol;
layout(location = 0) out vec4 o;
void main() { o = vec4(vCol, 1.0); }"""
    }
}
