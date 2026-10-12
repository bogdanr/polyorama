package io.github.bogdanr.polyorama.probe

import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Native side of plan 0.3: the [Sketch] drawn with GLES 3.0. Trails live in a 1280x720 FBO
 * (fade quad, then additive point sprites), which is then copied to the screen. The same
 * passes are in the WebGL2 path of sketch.html.
 */
class GlSketchRenderer(n: Int, refreshHz: Float) : GLSurfaceView.Renderer {
    private val sketch = Sketch(n)
    private val meter = FrameMeter(refreshHz)
    private val verts = ByteBuffer.allocateDirect(n * 5 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val t0 = System.nanoTime()

    private var progSprite = 0
    private var progFade = 0
    private var progBlit = 0
    private var vao = 0
    private var vbo = 0
    private var fbo = 0
    private var tex = 0
    private var uRes = 0
    private var uSize = 0
    private var uFade = 0
    private var uTex = 0
    private var screenW = 0
    private var screenH = 0

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        progSprite = program(SPRITE_VS, SPRITE_FS)
        progFade = program(FULL_VS, FADE_FS)
        progBlit = program(FULL_VS, BLIT_FS)
        uRes = glGetUniformLocation(progSprite, "u_res")
        uSize = glGetUniformLocation(progSprite, "u_size")
        uFade = glGetUniformLocation(progFade, "u_fade")
        uTex = glGetUniformLocation(progBlit, "u_tex")

        val ids = IntArray(1)
        glGenVertexArrays(1, ids, 0); vao = ids[0]
        glGenBuffers(1, ids, 0); vbo = ids[0]
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        glBufferData(GL_ARRAY_BUFFER, verts.capacity() * 4, null, GL_DYNAMIC_DRAW)
        glEnableVertexAttribArray(0)
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 20, 0)
        glEnableVertexAttribArray(1)
        glVertexAttribPointer(1, 3, GL_FLOAT, false, 20, 8)
        glBindVertexArray(0)

        glGenTextures(1, ids, 0); tex = ids[0]
        glBindTexture(GL_TEXTURE_2D, tex)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, Sketch.W.toInt(), Sketch.H.toInt(), 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glGenFramebuffers(1, ids, 0); fbo = ids[0]
        glBindFramebuffer(GL_FRAMEBUFFER, fbo)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0)
        val status = glCheckFramebufferStatus(GL_FRAMEBUFFER)
        glClearColor(0f, 0f, 0f, 1f)
        glClear(GL_COLOR_BUFFER_BIT)
        glBindFramebuffer(GL_FRAMEBUFFER, 0)

        val range = FloatArray(2).also { glGetFloatv(GL_ALIASED_POINT_SIZE_RANGE, it, 0) }
        RenderStats.note(
            "gl: ${glGetString(GL_RENDERER)} / ${glGetString(GL_VERSION)} fbo=0x${status.toString(16)} " +
                "point_size_max=${range[1]}",
        )
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        screenW = width
        screenH = height
        RenderStats.note("gl: surface ${width}x$height")
    }

    override fun onDrawFrame(gl: GL10?) {
        val start = System.nanoTime()
        val dt = meter.frameStart(start).coerceAtMost(0.05f)
        sketch.step(dt, (start - t0) / 1e9)

        verts.clear()
        for (i in 0 until sketch.n) {
            val c = Sketch.HUES[sketch.hue[i]]
            verts.put(sketch.x[i]).put(sketch.y[i]).put(c[0]).put(c[1]).put(c[2])
        }
        verts.flip()
        meter.frameEnd(System.nanoTime(), start)

        // Pass 1: fade the trail buffer.
        glBindFramebuffer(GL_FRAMEBUFFER, fbo)
        glViewport(0, 0, Sketch.W.toInt(), Sketch.H.toInt())
        glEnable(GL_BLEND)
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
        glUseProgram(progFade)
        glUniform1f(uFade, Sketch.FADE)
        glDrawArrays(GL_TRIANGLES, 0, 3)

        // Pass 2: additive glowing sprites.
        glBlendFunc(GL_ONE, GL_ONE)
        glUseProgram(progSprite)
        glUniform2f(uRes, Sketch.W, Sketch.H)
        glUniform1f(uSize, Sketch.SPRITE)
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        // Orphan the buffer instead of glBufferSubData, so the driver never has to wait for the
        // GPU to finish reading the previous frame's vertices.
        glBufferData(GL_ARRAY_BUFFER, verts.limit() * 4, verts, GL_STREAM_DRAW)
        glDrawArrays(GL_POINTS, 0, sketch.n)
        glBindVertexArray(0)

        // Pass 3: copy to the screen.
        glDisable(GL_BLEND)
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
        glViewport(0, 0, screenW, screenH)
        glUseProgram(progBlit)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, tex)
        glUniform1i(uTex, 0)
        glDrawArrays(GL_TRIANGLES, 0, 3)
    }

    private fun shader(type: Int, src: String): Int {
        val s = glCreateShader(type)
        glShaderSource(s, src)
        glCompileShader(s)
        val ok = IntArray(1).also { glGetShaderiv(s, GL_COMPILE_STATUS, it, 0) }
        if (ok[0] == 0) RenderStats.note("gl: shader error: ${glGetShaderInfoLog(s)}")
        return s
    }

    private fun program(vs: String, fs: String): Int {
        val p = glCreateProgram()
        glAttachShader(p, shader(GL_VERTEX_SHADER, vs))
        glAttachShader(p, shader(GL_FRAGMENT_SHADER, fs))
        glLinkProgram(p)
        val ok = IntArray(1).also { glGetProgramiv(p, GL_LINK_STATUS, it, 0) }
        if (ok[0] == 0) RenderStats.note("gl: link error: ${glGetProgramInfoLog(p)}")
        return p
    }

    private companion object {
        const val SPRITE_VS = """#version 300 es
layout(location = 0) in vec2 a_pos;
layout(location = 1) in vec3 a_col;
uniform vec2 u_res;
uniform float u_size;
out vec3 v_col;
void main() {
    vec2 p = a_pos / u_res * 2.0 - 1.0;
    gl_Position = vec4(p.x, -p.y, 0.0, 1.0);
    gl_PointSize = u_size;
    v_col = a_col;
}"""
        const val SPRITE_FS = """#version 300 es
precision mediump float;
in vec3 v_col;
out vec4 o;
void main() {
    vec2 d = gl_PointCoord * 2.0 - 1.0;
    float r2 = dot(d, d);
    float a = exp(-r2 * 5.0) * (1.0 - smoothstep(0.7, 1.0, r2));
    o = vec4(v_col * a, 1.0);
}"""
        const val FULL_VS = """#version 300 es
out vec2 v_uv;
void main() {
    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    v_uv = p;
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}"""
        const val FADE_FS = """#version 300 es
precision mediump float;
uniform float u_fade;
out vec4 o;
void main() { o = vec4(0.0, 0.0, 0.0, u_fade); }"""
        const val BLIT_FS = """#version 300 es
precision mediump float;
in vec2 v_uv;
uniform sampler2D u_tex;
out vec4 o;
void main() { o = vec4(texture(u_tex, v_uv).rgb, 1.0); }"""
    }
}
