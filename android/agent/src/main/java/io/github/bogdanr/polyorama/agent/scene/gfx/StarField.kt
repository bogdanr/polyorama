package io.github.bogdanr.polyorama.agent.scene.gfx

import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.scene.Gl

/**
 * Stars at infinity (plan light-fixtures v7, D5 `StarField`), procedural in world space so every
 * wall shows its own part of one sky and a star on a seam continues across it. One full-screen
 * pass, a hash per 24 px cell: no textures, no per-star CPU work. Most stars are faint, a few
 * bright, coloured by temperature; none twinkle (there is no air in this sky).
 *
 * [glare] dims stars near a bright body (the Sun's or Moon's glow washes them out, as in photos)
 * and adds that body's soft halo.
 */
class StarField {
    private var prog = 0
    private var vao = 0
    private var uLeft = 0
    private var uDensity = 0
    private var uDrift = 0
    private var uGlare = 0
    private var uHalo = 0
    private var uGain = 0

    fun created() {
        prog = Gl.program(Glsl.VS_FULL, FS)
        vao = Gfx.vao()
        uLeft = glGetUniformLocation(prog, "u_left")
        uDensity = glGetUniformLocation(prog, "u_density")
        uDrift = glGetUniformLocation(prog, "u_drift")
        uGlare = glGetUniformLocation(prog, "u_glare")
        uHalo = glGetUniformLocation(prog, "u_halo")
        uGain = glGetUniformLocation(prog, "u_gain")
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
        glUseProgram(prog)
        glUniform1f(uLeft, left)
        glUniform1f(uDensity, density)
        glUniform2f(uDrift, driftX, driftY)
        glUniform3f(uGlare, glareX, glareY, glareR)
        glUniform3f(uHalo, halo[0], halo[1], halo[2])
        glUniform1f(uGain, gain)
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBindVertexArray(0)
        glDisable(GL_BLEND)
    }

    private companion object {
        const val FS = """#version 300 es
precision highp float;
in vec2 v_wp;
uniform float u_left;
uniform float u_density;
uniform vec2 u_drift;
uniform vec3 u_glare;
uniform vec3 u_halo;
uniform float u_gain;
out vec4 o;
""" + Glsl.LIB + """
const float CELL = 24.0;

void main() {
    vec3 col = vec3(0.0);
    if (u_density > 0.0) {
        vec2 w = vec2(v_wp.x + u_left, v_wp.y) + u_drift;
        vec2 cell = floor(w / CELL);
        float pick = hash12(cell);
        if (pick < u_density * 0.55) {
            // The star sits away from the cell edge: only this cell can light this pixel.
            vec2 at = (cell + 0.15 + 0.7 * vec2(hash12(cell + 3.7), hash12(cell + 9.1))) * CELL;
            float m = hash12(cell + 21.3);
            float mag = m * m * m * m * m;               // many faint, few bright
            float sigma = 0.55 + 0.9 * mag;
            float d2 = dot(w - at, w - at);
            float b = (0.035 + 1.1 * mag) * exp(-d2 / (2.0 * sigma * sigma));
            // Colour by temperature: red dwarfs and K giants to blue-white B stars.
            float tmp = hash12(cell + 41.9);
            vec3 tint = tmp < 0.15 ? vec3(1.0, 0.72, 0.52) : tmp < 0.55 ? vec3(1.0, 0.93, 0.85) : tmp < 0.9 ? vec3(0.92, 0.95, 1.0) : vec3(0.75, 0.84, 1.0);
            col = tint * b;
        }
    }
    // Glare: a bright body washes the stars out near it and wears a soft halo.
    float r = u_glare.z > 0.0 ? max(length(v_wp - u_glare.xy) / u_glare.z, 1.0) : 1e3;
    col *= smoothstep(1.2, 3.5, r);
    // A tight halo that reaches exactly 0 by 1.8 radii: the old wide term greyed the whole wall
    // around the Moon (20-36/255 on p2, plan v8 8.1).
    col += u_halo * exp(-(r - 1.0) * 7.0) * (1.0 - smoothstep(1.3, 1.8, r));
    o = vec4(finish(col * u_gain, gl_FragCoord.xy), 1.0);
}"""
    }
}
