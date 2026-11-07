package io.github.bogdanr.polyorama.agent.scene.gfx

import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.scene.Gl

/**
 * Plan light-fixtures v8, 8.1: the projected rectangle must never show. After a scene has drawn,
 * this darkens a band along the frame edges (a multiply blend) from 1 inside to exactly 0 at the
 * edge, with rounded corners, so the picture fades into the dark wall instead of ending at a
 * grey panel. Only the four edge strips are drawn: the inside costs nothing.
 */
class FrameFade {
    private var prog = 0
    private var vao = 0
    private var uM = 0

    fun created() {
        prog = Gl.program(VS, FS)
        vao = Gfx.vao()
        uM = glGetUniformLocation(prog, "u_m")
    }

    /** [marginPx] = band width in design px (one wall is 1280 x 720). */
    fun draw(marginPx: Float = MARGIN) {
        glEnable(GL_BLEND)
        glBlendFunc(GL_ZERO, GL_SRC_COLOR)
        glUseProgram(prog)
        glUniform1f(uM, marginPx)
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLES, 0, 24)
        glBindVertexArray(0)
        glDisable(GL_BLEND)
    }

    companion object {
        /** ~5.5% of the wall height: enough to lose the frame, small enough to keep the body whole. */
        const val MARGIN = 40f

        private const val VS = """#version 300 es
uniform float u_m;
out vec2 v_wp;
const vec2 C[6] = vec2[6](vec2(0.0, 0.0), vec2(1.0, 0.0), vec2(0.0, 1.0), vec2(1.0, 0.0), vec2(1.0, 1.0), vec2(0.0, 1.0));
void main() {
    int q = gl_VertexID / 6;
    vec2 c = C[gl_VertexID - q * 6];
    vec2 W = vec2(1280.0, 720.0);
    vec2 lo, hi;
    if (q == 0) { lo = vec2(0.0); hi = vec2(W.x, u_m); }                       // bottom
    else if (q == 1) { lo = vec2(0.0, W.y - u_m); hi = W; }                   // top
    else if (q == 2) { lo = vec2(0.0, u_m); hi = vec2(u_m, W.y - u_m); }      // left
    else { lo = vec2(W.x - u_m, u_m); hi = vec2(W.x, W.y - u_m); }            // right
    v_wp = mix(lo, hi, c);
    gl_Position = vec4(v_wp / W * 2.0 - 1.0, 0.0, 1.0);
}"""

        private const val FS = """#version 300 es
precision highp float;
in vec2 v_wp;
uniform float u_m;
out vec4 o;
void main() {
    vec2 d = min(v_wp, vec2(1280.0, 720.0) - v_wp);
    // The outermost 2 px are exactly black; a product of the two edges rounds the corners.
    float f = smoothstep(2.0, u_m, d.x) * smoothstep(2.0, u_m, d.y);
    o = vec4(vec3(f), 1.0);
}"""
    }
}
