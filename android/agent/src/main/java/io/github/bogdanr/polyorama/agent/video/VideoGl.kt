package io.github.bogdanr.polyorama.agent.video

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.view.Surface
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.core.video.VideoClip
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * MediaCodec -> SurfaceTexture -> GLES for the ambient video player (plan curtain-shadows v1, B0).
 *
 * One decoder per unit: a wall plays one clip at a time. The decoder runs on its own thread and
 * renders into a [SurfaceTexture]; the GL thread calls [update] once per drawn frame and then
 * [draw]. Frames the GL thread cannot keep up with are dropped by the buffer queue, which is the
 * behaviour we want on this SoC.
 *
 * Nothing here knows about scenes: [VideoDraw] owns the playlist and the timing.
 */
internal class VideoGl {

    // --- shader ---------------------------------------------------------------------------

    private val vs = """
        attribute vec2 a_pos;
        attribute vec2 a_uv;
        uniform mat4 u_st;
        varying vec2 v_uv;
        void main() {
            gl_Position = vec4(a_pos, 0.0, 1.0);
            v_uv = (u_st * vec4(a_uv, 0.0, 1.0)).xy;
        }
    """.trimIndent()

    private val fs = """
        #extension GL_OES_EGL_image_external : require
        precision mediump float;
        varying vec2 v_uv;
        uniform samplerExternalOES u_tex;
        uniform float u_desat, u_contrast, u_bright, u_gamma, u_tint;
        uniform float u_thresh, u_invert, u_vig, u_alpha;

        void main() {
            vec4 src = texture2D(u_tex, v_uv);
            vec3 c = src.rgb;
            float l = dot(c, vec3(0.299, 0.587, 0.114));
            c = mix(c, vec3(l), u_desat);
            c = (c - 0.5) * u_contrast + 0.5;
            c = pow(max(c, 0.0), vec3(1.0 / max(u_gamma, 0.05)));
            c *= u_bright;
            c += vec3(0.06, 0.02, -0.05) * u_tint;
            if (u_thresh > 0.001) {
                // soft step: the live silhouette matte (replaces the offline key)
                float m = smoothstep(u_thresh - 0.14, u_thresh + 0.14, l);
                if (u_invert > 0.5) m = 1.0 - m;
                c = vec3(m);
            }
            if (u_vig > 0.001) {
                // rounded-corner falloff, the same shape as FrameFade
                vec2 q = abs(v_uv * 2.0 - 1.0);
                vec2 d = max(q - vec2(0.80), 0.0);
                float e = length(d) / 0.30;
                c *= 1.0 - u_vig * smoothstep(0.0, 1.0, e);
            }
            gl_FragColor = vec4(c * u_alpha, 1.0);
        }
    """.trimIndent()

    private var prog = 0
    private var aPos = 0
    private var aUv = 0
    private var uSt = 0
    private var uTex = 0
    private var uDesat = 0
    private var uContrast = 0
    private var uBright = 0
    private var uGamma = 0
    private var uTint = 0
    private var uThresh = 0
    private var uInvert = 0
    private var uVig = 0
    private var uAlpha = 0

    // Freeze-frame crossfade (plan curtain-shadows v1, B0.4): the last frame of a loop is copied
    // into a plain 2D texture and faded out over the restarted stream, so a loop has no seam and
    // only one decoder is ever open.
    private var freezeTex = 0
    private var freezeW = 0
    private var freezeH = 0
    private var freezeProg = 0
    private var fPos = 0
    private var fUv = 0
    private var fAlpha = 0

    private val quadVerts: FloatBuffer = floats(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val quadUv: FloatBuffer = floats(floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f))

    // --- decoder --------------------------------------------------------------------------

    private var texId = 0
    private var surfaceTexture: SurfaceTexture? = null
    private var surface: Surface? = null
    private var codec: MediaCodec? = null
    private var extractor: MediaExtractor? = null
    private var feeder: Thread? = null

    @Volatile private var running = false
    @Volatile private var frameReady = false
    @Volatile private var startUs = 0L
    @Volatile private var endUs = 0L
    @Volatile private var loop = true
    @Volatile private var clipFile: String? = null
    /** Set when the decoder gives up (unsupported file, codec error): the wall shows black. */
    @Volatile var failed: Boolean = false
        private set

    private val stMatrix = FloatArray(16)

    // --- lifecycle (GL thread) ------------------------------------------------------------

    fun created() {
        if (prog != 0) return
        prog = build(vs, fs)
        aPos = GLES20.glGetAttribLocation(prog, "a_pos")
        aUv = GLES20.glGetAttribLocation(prog, "a_uv")
        uSt = GLES20.glGetUniformLocation(prog, "u_st")
        uTex = GLES20.glGetUniformLocation(prog, "u_tex")
        uDesat = GLES20.glGetUniformLocation(prog, "u_desat")
        uContrast = GLES20.glGetUniformLocation(prog, "u_contrast")
        uBright = GLES20.glGetUniformLocation(prog, "u_bright")
        uGamma = GLES20.glGetUniformLocation(prog, "u_gamma")
        uTint = GLES20.glGetUniformLocation(prog, "u_tint")
        uThresh = GLES20.glGetUniformLocation(prog, "u_thresh")
        uInvert = GLES20.glGetUniformLocation(prog, "u_invert")
        uVig = GLES20.glGetUniformLocation(prog, "u_vig")
        uAlpha = GLES20.glGetUniformLocation(prog, "u_alpha")

        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        texId = t[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)

        val st = SurfaceTexture(texId)
        st.setOnFrameAvailableListener { frameReady = true }
        surfaceTexture = st
        surface = Surface(st)
    }

    /** Stop the decoder and free the surface (GL thread, on scene stop or clip change). */
    fun release() {
        stopDecoder()
        surface?.release(); surface = null
        surfaceTexture?.release(); surfaceTexture = null
        if (texId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(texId), 0)
            texId = 0
        }
        if (freezeTex != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(freezeTex), 0)
            freezeTex = 0
            freezeW = 0
            freezeH = 0
        }
        if (freezeProg != 0) {
            GLES20.glDeleteProgram(freezeProg)
            freezeProg = 0
        }
        if (prog != 0) {
            GLES20.glDeleteProgram(prog)
            prog = 0
        }
    }

    // --- playback control (any thread) ----------------------------------------------------

    /** Start [clip] from [path]; no-op when that exact window is already playing. */
    fun play(path: String, clip: VideoClip, durationS: Double) {
        val s = (clip.startS * 1_000_000).toLong()
        val e = if (clip.endS > 0.0) (clip.endS * 1_000_000).toLong() else (durationS * 1_000_000).toLong()
        val key = "$path|$s|$e"
        if (key == clipFile && running) return
        stopDecoder()
        clipFile = key
        startUs = s
        endUs = e
        loop = clip.loop != io.github.bogdanr.polyorama.core.video.LoopMode.OFF
        failed = false
        val surf = surface ?: run { failed = true; return }
        running = true
        feeder = Thread({ feed(path, surf) }, "video-decode").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        stopDecoder()
        clipFile = null
    }

    private fun stopDecoder() {
        running = false
        feeder?.let { t -> try { t.join(600) } catch (_: InterruptedException) {} }
        feeder = null
        try { codec?.stop() } catch (_: Exception) {}
        try { codec?.release() } catch (_: Exception) {}
        codec = null
        try { extractor?.release() } catch (_: Exception) {}
        extractor = null
        frameReady = false
    }

    // --- decoder thread -------------------------------------------------------------------

    private fun feed(path: String, surf: Surface) {
        val info = MediaCodec.BufferInfo()
        try {
            val ex = MediaExtractor()
            ex.setDataSource(path)
            var track = -1
            var mime = ""
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val m = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (m.startsWith("video/")) { track = i; mime = m; break }
            }
            if (track < 0) { AgentLog.add("video: no video track in $path"); failed = true; return }
            ex.selectTrack(track)
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            extractor = ex

            val c = MediaCodec.createDecoderByType(mime)
            c.configure(ex.getTrackFormat(track), surf, null, 0)
            c.start()
            codec = c

            var sawEos = false
            while (running) {
                if (!sawEos) {
                    val iIdx = c.dequeueInputBuffer(10_000)
                    if (iIdx >= 0) {
                        val buf = c.getInputBuffer(iIdx)
                        val n = if (buf != null) ex.readSampleData(buf, 0) else -1
                        if (n < 0) {
                            c.queueInputBuffer(iIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sawEos = true
                        } else {
                            c.queueInputBuffer(iIdx, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oIdx = c.dequeueOutputBuffer(info, 10_000)
                if (oIdx >= 0) {
                    val pts = info.presentationTimeUs
                    // drop the frames before the in-point that a keyframe seek lands on
                    val show = pts >= startUs - 1000 && (endUs <= 0L || pts < endUs)
                    c.releaseOutputBuffer(oIdx, show)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        if (!loop || !running) break
                        // restart at the in-point: flush, seek, decode again
                        try { c.flush() } catch (_: Exception) {}
                        ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                        sawEos = false
                    }
                } else if (oIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    // nothing to do: the SurfaceTexture is already sized by the decoder
                }
            }
        } catch (e: Exception) {
            if (running) {
                AgentLog.add("video: decode failed: ${e.message}")
                failed = true
            }
        } finally {
            running = false
        }
    }

    // --- drawing (GL thread) --------------------------------------------------------------

    /** Pull the newest decoded frame into the texture. Returns true when a frame was taken. */
    fun update(): Boolean {
        val st = surfaceTexture ?: return false
        if (!frameReady) return false
        frameReady = false
        try {
            st.updateTexImage()
            st.getTransformMatrix(stMatrix)
            return true
        } catch (e: Exception) {
            return false
        }
    }

    /**
     * Draw the current frame as a quad at [cx],[cy] (NDC) with half-extents [hw],[hh], cropped to
     * [u0,v0,u1,v1] of the source, through [look], at [alpha].
     */
    fun draw(cx: Float, cy: Float, hw: Float, hh: Float,
             u0: Float, v0: Float, u1: Float, v1: Float,
             look: io.github.bogdanr.polyorama.core.video.VideoLook, alpha: Float) {
        if (prog == 0 || texId == 0) return
        // quad vertices in NDC, then the crop applied to the texture coordinates
        val v = floatArrayOf(
            cx - hw, cy - hh, cx + hw, cy - hh, cx - hw, cy + hh, cx + hw, cy + hh,
        )
        val t = floatArrayOf(u0, v1, u1, v1, u0, v0, u1, v0)
        val vb = floats(v)
        val tb = floats(t)

        GLES20.glUseProgram(prog)
        GLES20.glUniformMatrix4fv(uSt, 1, false, stMatrix, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES20.glUniform1i(uTex, 0)
        GLES20.glUniform1f(uDesat, look.desaturate.toFloat())
        GLES20.glUniform1f(uContrast, look.contrast.toFloat())
        GLES20.glUniform1f(uBright, look.brightness.toFloat())
        GLES20.glUniform1f(uGamma, look.gamma.toFloat())
        GLES20.glUniform1f(uTint, look.tint.toFloat())
        GLES20.glUniform1f(uThresh, look.threshold.toFloat())
        GLES20.glUniform1f(uInvert, if (look.invert) 1f else 0f)
        GLES20.glUniform1f(uVig, look.vignette.toFloat())
        GLES20.glUniform1f(uAlpha, alpha.coerceIn(0f, 1f))

        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, vb)
        GLES20.glEnableVertexAttribArray(aUv)
        GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 0, tb)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aUv)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
    }

    // --- helpers --------------------------------------------------------------------------

    /**
     * Copy what is on the wall right now into the freeze texture (GL thread, target still bound).
     * Called just before a loop wrap so the seam is covered by the frame the viewer just saw.
     */
    fun capture(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        if (freezeTex == 0) {
            val t = IntArray(1)
            GLES20.glGenTextures(1, t, 0)
            freezeTex = t[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, freezeTex)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            freezeW = 0
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, freezeTex)
        if (w != freezeW || h != freezeH) {
            GLES20.glCopyTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGB, 0, 0, w, h, 0)
            freezeW = w
            freezeH = h
        } else {
            GLES20.glCopyTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, 0, 0, w, h)
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    /** Draw the frozen frame over the wall at [alpha] (1 = the old frame, 0 = gone). */
    fun drawFreeze(alpha: Float) {
        if (freezeTex == 0 || freezeW == 0) return
        if (freezeProg == 0) {
            freezeProg = build(
                "attribute vec2 a_pos; attribute vec2 a_uv; varying vec2 v_uv;" +
                    "void main(){ gl_Position = vec4(a_pos, 0.0, 1.0); v_uv = a_uv; }",
                "precision mediump float; varying vec2 v_uv; uniform sampler2D u_tex; uniform float u_alpha;" +
                    "void main(){ vec4 c = texture2D(u_tex, v_uv); gl_FragColor = vec4(c.rgb * u_alpha, 1.0); }",
            )
            fPos = GLES20.glGetAttribLocation(freezeProg, "a_pos")
            fUv = GLES20.glGetAttribLocation(freezeProg, "a_uv")
            fAlpha = GLES20.glGetUniformLocation(freezeProg, "u_alpha")
        }
        GLES20.glUseProgram(freezeProg)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, freezeTex)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(freezeProg, "u_tex"), 0)
        GLES20.glUniform1f(fAlpha, alpha.coerceIn(0f, 1f))
        GLES20.glEnableVertexAttribArray(fPos)
        GLES20.glVertexAttribPointer(fPos, 2, GLES20.GL_FLOAT, false, 0, quadVerts)
        GLES20.glEnableVertexAttribArray(fUv)
        GLES20.glVertexAttribPointer(fUv, 2, GLES20.GL_FLOAT, false, 0, quadUv)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(fPos)
        GLES20.glDisableVertexAttribArray(fUv)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    private fun build(v: String, f: String): Int {
        val p = GLES20.glCreateProgram()
        val a = shader(GLES20.GL_VERTEX_SHADER, v)
        val b = shader(GLES20.GL_FRAGMENT_SHADER, f)
        GLES20.glAttachShader(p, a)
        GLES20.glAttachShader(p, b)
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            AgentLog.add("video: link failed: ${GLES20.glGetProgramInfoLog(p)}")
        }
        GLES20.glDeleteShader(a)
        GLES20.glDeleteShader(b)
        return p
    }

    private fun shader(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) AgentLog.add("video: shader failed: ${GLES20.glGetShaderInfoLog(s)}")
        return s
    }

    private fun floats(a: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(a); position(0)
        }
}
