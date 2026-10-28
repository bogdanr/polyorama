package io.github.bogdanr.polyorama.agent.video

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLES30
import android.view.Surface
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.scene.gfx.Gfx
import io.github.bogdanr.polyorama.core.video.VideoClip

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
    //
    // Attribute-less geometry (gl_VertexID), the same pattern as FrameFade and the other scenes.
    // Client-side vertex arrays (glVertexAttribPointer with a Buffer) do not rasterise on this
    // Mali driver inside an ES 3.0 context: glDrawArrays returned GL_NO_ERROR and the wall stayed
    // black, even with a solid-colour fragment shader.

    private val vs = """
        #version 300 es
        uniform vec4 u_rect;   // cx, cy, halfW, halfH in NDC
        uniform vec4 u_crop;   // u0, v0, u1, v1 (v0 = top of the source)
        uniform mat4 u_st;
        out vec2 v_uv;
        const vec2 C[4] = vec2[4](vec2(0.0, 0.0), vec2(1.0, 0.0), vec2(0.0, 1.0), vec2(1.0, 1.0));
        void main() {
            vec2 c = C[gl_VertexID];
            gl_Position = vec4(u_rect.xy + (c * 2.0 - 1.0) * u_rect.zw, 0.0, 1.0);
            // Source coordinate, y down from the top of the crop.
            float sy = mix(u_crop.y, u_crop.w, 1.0 - c.y);
            // The decoder's texture is stored bottom-up (v = 0 is the bottom row) and
            // getTransformMatrix() returns the identity on this SoC (checked on p2: all 16
            // values 1/0), so the flip has to happen here. Without it the picture is upside down.
            vec2 uv = vec2(mix(u_crop.x, u_crop.z, c.x), 1.0 - sy);
            v_uv = (u_st * vec4(uv, 0.0, 1.0)).xy;
        }
    """.trimIndent()

    private val fs = """
        #version 300 es
        #extension GL_OES_EGL_image_external_essl3 : require
        precision mediump float;
        in vec2 v_uv;
        uniform samplerExternalOES u_tex;
        uniform float u_desat, u_contrast, u_bright, u_gamma, u_tint;
        uniform float u_thresh, u_invert, u_vig, u_alpha;
        out vec4 o;

        void main() {
            vec4 src = texture(u_tex, v_uv);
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
            o = vec4(c, u_alpha);
        }
    """.trimIndent()

    private var prog = 0
    private var vao = 0
    private var uRect = 0
    private var uCrop = 0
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
    private var freezeVao = 0
    private var fAlpha = 0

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

    /** Diagnostics for `/api/video`: frames pulled into the texture, and the last GL error. */
    @Volatile var frames: Long = 0L
        private set
    /** Frames the decoder actually handed to the surface (output buffers released for display). */
    @Volatile var decoded: Long = 0L
        private set
    /** `updateTexImage` calls that brought a *new* image (the SurfaceTexture timestamp moved). */
    @Volatile var newFrames: Long = 0L
        private set
    /** Last SurfaceTexture timestamp in ns (0 = the surface never received a frame). */
    @Volatile var lastTs: Long = 0L
        private set
    @Volatile var lastError: String = ""
        private set

    init {
        VideoLibrary.glFrames = 0L
        VideoLibrary.glDecoded = 0L
        VideoLibrary.glNew = 0L
        VideoLibrary.glError = ""
    }

    private val stMatrix = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
    private var stLogged = false

    // --- lifecycle (GL thread) ------------------------------------------------------------

    fun created() {
        if (prog != 0) return
        prog = build(vs, fs)
        vao = Gfx.vao()
        uRect = GLES20.glGetUniformLocation(prog, "u_rect")
        uCrop = GLES20.glGetUniformLocation(prog, "u_crop")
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
        // The GL thread has no Looper, so a listener with no Handler would never fire. Post it on
        // the main looper (the flag is only an optimisation; update() pulls every frame anyway).
        st.setOnFrameAvailableListener({ frameReady = true }, android.os.Handler(android.os.Looper.getMainLooper()))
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
        if (freezeVao != 0) {
            GLES30.glDeleteVertexArrays(1, intArrayOf(freezeVao), 0)
            freezeVao = 0
        }
        if (prog != 0) {
            GLES20.glDeleteProgram(prog)
            prog = 0
        }
        if (vao != 0) {
            GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
            vao = 0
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
            // Presentation clock: the pts of the first frame shown in this pass, and the wall
            // time it was due. Without it the decoder runs flat out (measured on p2: ~230 fps
            // for a 12 fps clip, ~19x) and the wall shows a blur of dropped frames.
            var baseUs = -1L
            var baseNs = 0L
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
                    var show = pts >= startUs - 1000 && (endUs <= 0L || pts < endUs)
                    if (show) {
                        // Hold the frame until its pts is due. The decoder otherwise releases
                        // buffers as fast as it can (measured ~19x real time on p2), so the wall
                        // shows a fast-forward blur instead of the clip.
                        if (baseUs < 0L) { baseUs = pts; baseNs = System.nanoTime() }
                        val dueNs = baseNs + (pts - baseUs) * 1000L
                        val waitMs = (dueNs - System.nanoTime()) / 1_000_000L
                        if (waitMs > 0L) {
                            try { Thread.sleep(minOf(waitMs, 250L)) } catch (_: InterruptedException) {}
                        } else if (waitMs < -500L) {
                            // more than half a second behind (a slow first frame, a GC pause):
                            // re-base the clock instead of racing to catch up.
                            baseUs = pts; baseNs = System.nanoTime()
                        }
                        show = running
                    }
                    c.releaseOutputBuffer(oIdx, show)
                    if (show) {
                        decoded++
                        VideoLibrary.glDecoded = decoded
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        if (!loop || !running) break
                        // restart at the in-point: flush, seek, decode again
                        try { c.flush() } catch (_: Exception) {}
                        ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                        sawEos = false
                        baseUs = -1L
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
        // Do not gate on the listener: on this SoC the GL thread has no Looper and the callback
        // can be missed. updateTexImage() is a cheap no-op when no new frame is pending.
        try {
            st.updateTexImage()
            st.getTransformMatrix(stMatrix)
            if (!stLogged) {
                stLogged = true
                AgentLog.add("video: st=" + stMatrix.joinToString(",") { "%.3f".format(it) })
            }
            val ts = st.timestamp
            if (ts != lastTs) { lastTs = ts; newFrames++; VideoLibrary.glNew = newFrames }
            frameReady = false
            frames++
            VideoLibrary.glFrames = frames
            return true
        } catch (e: Exception) {
            if (lastError.isEmpty()) {
                lastError = e.message ?: e.javaClass.simpleName
                VideoLibrary.glError = lastError
            }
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
        // Own the GL state: the scene drawn before this one may have left blending, scissor,
        // depth test or a colour mask behind, and a multiply blend (GL_ZERO, GL_SRC_COLOR, used
        // by FrameFade and the adult scenes) turns this quad black on a black wall.
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glColorMask(true, true, true, true)
        while (GLES20.glGetError() != GLES20.GL_NO_ERROR) { /* drop stale errors */ }

        GLES20.glUseProgram(prog)
        GLES20.glUniform4f(uRect, cx, cy, hw, hh)
        GLES20.glUniform4f(uCrop, u0, v0, u1, v1)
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

        // No attributes: the vertex shader builds the quad from gl_VertexID, so the empty VAO is
        // all the draw needs (the same pattern as FrameFade).
        GLES30.glBindVertexArray(vao)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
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
            freezeProg = build(FREEZE_VS, FREEZE_FS)
            fAlpha = GLES20.glGetUniformLocation(freezeProg, "u_alpha")
            freezeVao = Gfx.vao()
        }
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glUseProgram(freezeProg)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, freezeTex)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(freezeProg, "u_tex"), 0)
        GLES20.glUniform1f(fAlpha, alpha.coerceIn(0f, 1f))
        GLES30.glBindVertexArray(freezeVao)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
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

    private companion object {
        // Attribute-less, like the main quad: client-side vertex arrays do not rasterise on this
        // Mali driver inside an ES 3.0 context (see the note at the top of the class).
        const val FREEZE_VS = """#version 300 es
            out vec2 v_uv;
            const vec2 C[4] = vec2[4](vec2(0.0, 0.0), vec2(1.0, 0.0), vec2(0.0, 1.0), vec2(1.0, 1.0));
            void main() {
                vec2 c = C[gl_VertexID];
                gl_Position = vec4(c * 2.0 - 1.0, 0.0, 1.0);
                v_uv = c;
            }"""
        const val FREEZE_FS = """#version 300 es
            precision mediump float;
            in vec2 v_uv;
            uniform sampler2D u_tex;
            uniform float u_alpha;
            out vec4 o;
            void main() { o = vec4(texture(u_tex, v_uv).rgb * u_alpha, 1.0); }"""
    }
}
