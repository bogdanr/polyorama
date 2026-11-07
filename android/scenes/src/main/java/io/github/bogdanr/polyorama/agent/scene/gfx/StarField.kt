package io.github.bogdanr.polyorama.agent.scene.gfx

import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.scene.Gl

/**
 * Stars at infinity (plan light-fixtures v7, D5 `StarField`), procedural in world space so every
 * wall shows its own part of one sky and a star on a seam continues across it: a hash per 24 px
 * cell picks, places, sizes and colours its star. Most stars are faint, a few bright, coloured by
 * temperature; none twinkle (there is no air in this sky).
 *
 * Drawn as one small instanced quad per cell in view, clipped to the cell and to where the star's
 * light drops below one output step (5.3 sigma), so only star pixels are shaded (snappy plan v1:
 * the old full-screen pass cost ~80 ms a frame at 1080p on the HY450's Mali-G31, ~20 ms at 720p; the
 * same hashes give the same sky). [glare] dims stars near a bright body (the Sun's or Moon's glow
 * washes them out, as in photos); its soft halo is a quad around that body only.
 */
class StarField {
    private var prog = 0
    private var haloProg = 0
    private var vao = 0
    private var uLeft = 0
    private var uDensity = 0
    private var uDrift = 0
    private var uGlare = 0
    private var uGain = 0
    private var uCell0 = 0
    private var uNx = 0
    private var hBody = 0
    private var hHalf = 0
    private var hHalo = 0

    fun created() {
        prog = Gl.program(VS, FS)
        haloProg = Gl.program(Glsl.VS_BODY, FS_HALO)
        vao = Gfx.vao()
        uLeft = glGetUniformLocation(prog, "u_left")
        uDensity = glGetUniformLocation(prog, "u_density")
        uDrift = glGetUniformLocation(prog, "u_drift")
        uGlare = glGetUniformLocation(prog, "u_glare")
        uGain = glGetUniformLocation(prog, "u_gain")
        uCell0 = glGetUniformLocation(prog, "u_cell0")
        uNx = glGetUniformLocation(prog, "u_nx")
        hBody = glGetUniformLocation(haloProg, "u_body")
        hHalf = glGetUniformLocation(haloProg, "u_half")
        hHalo = glGetUniformLocation(haloProg, "u_halo")
    }

    /**
     * Additive. [left] = this wall's world x; [density] 0..1 (0 = no stars, halo only);
     * [glareX]/[glareY]/[glareR] = the bright body in this wall's px (y up) and its radius px;
     * [halo] = its halo colour (linear, premultiplied strength); [gain] = overall level.
     */
    fun draw(left: Float, density: Float, driftX: Float, driftY: Float,
             glareX: Float, glareY: Float, glareR: Float, halo: FloatArray, gain: Float) {
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE)
        glBindVertexArray(vao)
        if (density > 0f) {
            // Every cell that can light this wall: one cell of margin on each side.
            val x0 = kotlin.math.floor((left + driftX) / CELL) - 1f
            val y0 = kotlin.math.floor(driftY / CELL) - 1f
            glUseProgram(prog)
            glUniform1f(uLeft, left)
            glUniform1f(uDensity, density)
            glUniform2f(uDrift, driftX, driftY)
            glUniform3f(uGlare, glareX, glareY, glareR)
            glUniform1f(uGain, gain)
            glUniform2f(uCell0, x0, y0)
            glUniform1f(uNx, NX.toFloat())
            glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, NX * NY)
        }
        if (glareR > 0f && (halo[0] > 0f || halo[1] > 0f || halo[2] > 0f)) {
            glUseProgram(haloProg)
            glUniform3f(hBody, glareX, glareY, glareR)
            glUniform1f(hHalf, 1.8f) // the halo is exactly 0 from 1.8 radii
            // The halo's colour already in output space (sRGB of halo x gain, tone curve linear there):
            // the shader only scales it by the falloff's own sRGB, exp(x)^(1/2.2) = exp(x / 2.2).
            fun s(c: Float) = Math.pow(maxOf(0f, c * gain).toDouble(), 1.0 / 2.2).toFloat()
            glUniform3f(hHalo, s(halo[0]), s(halo[1]), s(halo[2]))
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        }
        glBindVertexArray(0)
        glDisable(GL_BLEND)
    }

    private companion object {
        const val CELL = 24f
        /** Cells across and down one wall (1280 x 720 design px), plus margins. */
        const val NX = 57
        const val NY = 33

        const val VS = """#version 300 es
precision highp float;
uniform float u_left;
uniform float u_density;
uniform vec2 u_drift;
uniform vec2 u_cell0;
uniform float u_nx;
out vec2 v_w;
flat out vec2 v_at;
flat out float v_b;
flat out float v_sig;
flat out vec3 v_tint;
""" + Glsl.LIB + """
const float CELL = 24.0;

void main() {
    float i = float(gl_InstanceID);
    vec2 cell = u_cell0 + vec2(mod(i, u_nx), floor(i / u_nx));
    v_w = vec2(0.0); v_at = vec2(0.0); v_b = 0.0; v_sig = 1.0; v_tint = vec3(0.0);
    if (hash12(cell) >= u_density * 0.55) { gl_Position = vec4(2.0, 2.0, 2.0, 1.0); return; } // no star here
    // The star sits away from the cell edge: only this cell can light its pixels.
    vec2 at = (cell + 0.15 + 0.7 * vec2(hash12(cell + 3.7), hash12(cell + 9.1))) * CELL;
    float m = hash12(cell + 21.3);
    float mag = m * m * m * m * m;               // many faint, few bright
    float sigma = 0.55 + 0.9 * mag;
    // Colour by temperature: red dwarfs and K giants to blue-white B stars.
    float tmp = hash12(cell + 41.9);
    v_tint = tmp < 0.15 ? vec3(1.0, 0.72, 0.52) : tmp < 0.55 ? vec3(1.0, 0.93, 0.85) : tmp < 0.9 ? vec3(0.92, 0.95, 1.0) : vec3(0.75, 0.84, 1.0);
    v_b = 0.035 + 1.1 * mag;
    v_sig = sigma;
    v_at = at;
    vec2 lo = max(cell * CELL, at - 5.3 * sigma);
    vec2 hi = min((cell + 1.0) * CELL, at + 5.3 * sigma);
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    vec2 w = mix(lo, hi, c);
    v_w = w;
    vec2 wp = w - u_drift - vec2(u_left, 0.0);
    gl_Position = vec4(wp / vec2(1280.0, 720.0) * 2.0 - 1.0, 0.0, 1.0);
}"""

        const val FS = """#version 300 es
precision highp float;
in vec2 v_w;
flat in vec2 v_at;
flat in float v_b;
flat in float v_sig;
flat in vec3 v_tint;
uniform float u_left;
uniform vec2 u_drift;
uniform vec3 u_glare;
uniform float u_gain;
out vec4 o;
""" + Glsl.LIB + """
void main() {
    float d2 = dot(v_w - v_at, v_w - v_at);
    vec3 col = v_tint * v_b * exp(-d2 / (2.0 * v_sig * v_sig));
    // Glare: a bright body washes the stars out near it.
    vec2 wp = v_w - u_drift - vec2(u_left, 0.0);
    float r = u_glare.z > 0.0 ? max(length(wp - u_glare.xy) / u_glare.z, 1.0) : 1e3;
    col *= smoothstep(1.2, 3.5, r);
    o = vec4(finish(col * u_gain, gl_FragCoord.xy), 1.0);
}"""

        /**
         * The body's halo, on its quad only; it reaches exactly 0 by 1.8 radii (plan v8, 8.1).
         * `finish(halo * f(r))` with the colour pre-converted ([draw]): the tone curve is linear at
         * these levels and toSrgb(c * f) = toSrgb(c) * f^(1/2.2), so one exp per pixel instead of
         * three pow, three exp and the tone curve (it covered most of a 1080p wall around the Moon).
         */
        const val FS_HALO = """#version 300 es
precision highp float;
in vec2 v_p;
uniform vec3 u_halo;
out vec4 o;
""" + Glsl.LIB + """
void main() {
    float r = max(length(v_p), 1.0);
    if (r >= 1.8) discard;
    float f = exp(-(r - 1.0) * (7.0 / 2.2)) * pow(1.0 - smoothstep(1.3, 1.8, r), 1.0 / 2.2);
    vec3 c = u_halo * f;
    float lit = smoothstep(0.5 / 255.0, 3.0 / 255.0, max(c.r, max(c.g, c.b)));
    o = vec4(max(c + dither(gl_FragCoord.xy) * lit, 0.0), 1.0);
}"""
    }
}
