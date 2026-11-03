package io.github.bogdanr.polyorama.agent.scene.gfx

import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.scene.Gl
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Constellation's flight through the stars (plan life-journey v1, S6): [N] layers of hashed stars
 * that grow towards the viewer as `z` runs, over a faint blue sky, one picture across the strip.
 *
 * Snappy plan v1: this was one full-screen pass with all five layers per pixel (~30 hashes, five
 * exp and the colour pipeline each): ~110 ms a frame at 720p on the HY300, ~270 ms at 1080p on the
 * HY450. Now the sky is a cheap full-screen pass (its colour pre-converted, one pow per pixel) and
 * the stars are small instanced quads, one per cell in view and layer, clipped to the cell and to
 * where the star's light drops below one output step. The cells, positions, sizes and colours come
 * from the same hashes on the GPU; the CPU only bounds which cells can be on screen (with margin).
 */
class FlyStars {
    private var skyProg = 0
    private var starProg = 0
    private var vao = 0
    private val us = HashMap<String, Int>()
    private val ut = HashMap<String, Int>()
    private val cell0 = FloatArray(2 * N)
    private val nx = FloatArray(N)
    private val start = FloatArray(N + 1)

    fun created() {
        skyProg = Gl.program(Glsl.VS_FULL, FS_SKY)
        starProg = Gl.program(VS_STAR, FS_STAR)
        vao = Gfx.vao()
        for (n in listOf("u_res", "u_strip", "u_sky")) us[n] = glGetUniformLocation(skyProg, n)
        for (n in listOf("u_res", "u_strip", "u_z", "u_density", "u_k", "u_gain", "u_cell0", "u_nx", "u_start")) ut[n] = glGetUniformLocation(starProg, n)
    }

    /** Opaque (it is the bottom layer). [x0]/[span]/[total]: this picture's place in the strip. */
    fun draw(resW: Float, resH: Float, x0: Float, span: Float, total: Float, z: Float, density: Float, gain: Float, pull: Float) {
        glBindVertexArray(vao)
        // The sky: vec3(0.004, 0.005, 0.012) * (1 - 0.5 |P|) in linear light; its sRGB is
        // toSrgb(c) * k^(1/2.2) (the tone curve is linear at this level).
        glDisable(GL_BLEND)
        glUseProgram(skyProg)
        glUniform2f(us.getValue("u_res"), resW, resH)
        glUniform3f(us.getValue("u_strip"), x0, span, total)
        fun s(c: Float) = Math.pow((c * gain).toDouble().coerceAtLeast(0.0), 1.0 / 2.2).toFloat()
        glUniform3f(us.getValue("u_sky"), s(0.004f), s(0.005f), s(0.012f))
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)

        // The stars, additive on the sky.
        val pxMinX = x0 - total * 0.5f
        val pxMaxX = pxMinX + span
        val halfY = 0.5f * resH * span / resW
        var n = 0
        for (i in 0 until N) {
            val fi = i.toFloat() / N
            val d = (fi + z) - floor(fi + z)
            val layer = floor(fi + z) * N + i
            val scale = 10f + (0.45f - 10f) * d
            val k = scale * 3f
            val ox = hash11(layer) * 97f
            val oy = hash11(layer + 3.7f) * 61f
            val cx0 = floor(pxMinX * k + ox) - 2f
            val cx1 = ceil(pxMaxX * k + ox) + 2f
            val cy0 = floor(-halfY * k + oy) - 2f
            val cy1 = ceil(halfY * k + oy) + 2f
            val w = (cx1 - cx0).toInt().coerceIn(1, 4096)
            val h = (cy1 - cy0).toInt().coerceIn(1, 4096)
            cell0[2 * i] = cx0; cell0[2 * i + 1] = cy0
            nx[i] = w.toFloat()
            start[i] = n.toFloat()
            n += w * h
        }
        start[N] = n.toFloat()
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE)
        glUseProgram(starProg)
        glUniform2f(ut.getValue("u_res"), resW, resH)
        glUniform3f(ut.getValue("u_strip"), x0, span, total)
        glUniform1f(ut.getValue("u_z"), z)
        glUniform1f(ut.getValue("u_density"), density)
        glUniform1f(ut.getValue("u_k"), gain * (1f + 0.4f * pull))
        glUniform1f(ut.getValue("u_gain"), gain)
        glUniform2fv(ut.getValue("u_cell0"), N, cell0, 0)
        glUniform1fv(ut.getValue("u_nx"), N, nx, 0)
        glUniform1fv(ut.getValue("u_start"), N + 1, start, 0)
        glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, n)
        glBindVertexArray(0)
    }

    /** GLSL's hash11 (only to bound the cells: the shader recomputes it exactly). */
    private fun hash11(x: Float): Float {
        fun fract(v: Double) = v - floor(v)
        var px = fract(x * 0.1031); var py = fract((x * 0.618 + 3.1) * 0.1031); var pz = px
        val d = px * (py + 33.33) + py * (pz + 33.33) + pz * (px + 33.33)
        px += d; py += d; pz += d
        return fract((px + py) * pz).toFloat()
    }

    private companion object {
        const val N = 5

        const val FS_SKY = """#version 300 es
precision highp float;
uniform vec2 u_res;
uniform vec3 u_strip;
uniform vec3 u_sky;
out vec4 o;
""" + Glsl.LIB + """
void main() {
    vec2 uv = gl_FragCoord.xy / u_res;
    vec2 P = vec2(u_strip.x + uv.x * u_strip.y - u_strip.z * 0.5, (uv.y - 0.5) * u_res.y * u_strip.y / u_res.x);
    float k = max(1.0 - 0.5 * length(P), 0.0);
    vec3 c = u_sky * pow(k, 1.0 / 2.2);
    float lit = smoothstep(0.5 / 255.0, 3.0 / 255.0, max(c.r, max(c.g, c.b)));
    o = vec4(max(c + dither(gl_FragCoord.xy) * lit, 0.0), 1.0);
}"""

        const val VS_STAR = """#version 300 es
precision highp float;
uniform vec2 u_res;
uniform vec3 u_strip;
uniform float u_z;
uniform float u_density;
uniform vec2 u_cell0[5];
uniform float u_nx[5];
uniform float u_start[6];
out vec2 v_q;
out vec2 v_P;
flat out vec2 v_star;
flat out float v_b;
flat out float v_rq;
flat out vec3 v_tint;
""" + Glsl.LIB + """
void main() {
    float id = float(gl_InstanceID);
    int i = 0;
    for (int j = 1; j < 5; j++) if (id >= u_start[j]) i = j;
    float local = id - u_start[i];
    vec2 cell = u_cell0[i] + vec2(mod(local, u_nx[i]), floor(local / u_nx[i]));
    v_q = vec2(0.0); v_P = vec2(0.0); v_star = vec2(0.0); v_b = 0.0; v_rq = 1.0; v_tint = vec3(0.0);
    const float N = 5.0;
    float fi = float(i) / N;
    float d = fract(fi + u_z);
    float layer = floor(fi + u_z) * N + float(i);
    float hs = hash12(cell + layer * 13.1);
    float fade = smoothstep(0.0, 0.3, d) * (1.0 - smoothstep(0.82, 1.0, d));
    if (step(1.0 - u_density, hs) < 0.5 || fade <= 0.0) { gl_Position = vec4(2.0, 2.0, 2.0, 1.0); return; }
    float scale = mix(10.0, 0.45, d);
    float k = scale * 3.0;
    vec2 off = vec2(hash11(layer) * 97.0, hash11(layer + 3.7) * 61.0);
    vec2 sp = (vec2(hash12(cell + 1.3), hash12(cell + 7.7)) - 0.5) * 0.7;
    float pxPerUnit = u_res.x / u_strip.y;
    float cellPx = pxPerUnit / k;
    float r = mix(0.55, 2.6, d * d);                 // px
    v_b = fade * (0.35 + 0.65 * hash12(cell + 5.1));
    v_tint = mix(vec3(0.75, 0.82, 1.0), vec3(1.0, 0.88, 0.72), hash12(cell + 9.3));
    v_star = cell + 0.5 + sp;                        // q units
    v_rq = r / cellPx;                               // the radius in q units
    // Only this cell lights its pixels; the light is below one output step past 3.8 radii.
    vec2 lo = max(cell, v_star - 3.8 * v_rq);
    vec2 hi = min(cell + 1.0, v_star + 3.8 * v_rq);
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    vec2 q = mix(lo, hi, c);
    v_q = q;
    vec2 P = (q - off) / k;
    v_P = P;
    vec2 uv = vec2((P.x - u_strip.x + u_strip.z * 0.5) / u_strip.y, P.y * u_res.x / (u_res.y * u_strip.y) + 0.5);
    gl_Position = vec4(uv * 2.0 - 1.0, 0.0, 1.0);
}"""

        const val FS_STAR = """#version 300 es
precision highp float;
in vec2 v_q;
in vec2 v_P;
flat in vec2 v_star;
flat in float v_b;
flat in float v_rq;
flat in vec3 v_tint;
uniform float u_k;
uniform float u_gain;
out vec4 o;
""" + Glsl.LIB + """
void main() {
    vec2 dq = (v_q - v_star) / v_rq;
    vec3 star = v_tint * v_b * exp(-dot(dq, dq)) * u_k;
    // Added on the sky pass: exactly what the star adds to the sky's output, so sky + this is the
    // old single pass's finish(sky + star) (sRGB is not additive).
    vec3 sky = vec3(0.004, 0.005, 0.012) * u_gain * max(1.0 - 0.5 * length(v_P), 0.0);
    vec3 c = toSrgb(tone(sky + star)) - toSrgb(tone(sky));
    float lit = smoothstep(0.5 / 255.0, 3.0 / 255.0, max(c.r, max(c.g, c.b)));
    o = vec4(max(c + dither(gl_FragCoord.xy) * lit, 0.0), 1.0);
}"""
    }
}
