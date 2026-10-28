// Frames in the browser (art gallery plan, realistic frames): the walls' own shader
// (gallery/frame.frag) through WebGL2, so the web preview shows the frame the walls draw. The work
// itself is drawn underneath on a 2D canvas (museum images rarely allow WebGL to read them), and
// the shader only darkens it where the frame casts its shadow (u_window).

/** Frame styles, in the shader's order (core ArtLook.STYLES). */
export const FRAME_STYLES = ['black', 'oak', 'white', 'gold', 'flat', 'none', 'walnut', 'silver', 'shadowbox', 'baroque', 'ebony', 'cassetta', 'whitegold', 'vignette']
export const SLIP_STYLES = ['none', 'linen', 'gilt', 'black']
/** Tone per collection (core ArtLook.TONES): [toe, saturation]. */
export const TONES = { museum: [0.85, 1.0], natural: [1.0, 1.0], vivid: [0.8, 1.12] }

const VS = `#version 300 es
uniform vec2 u_res;
uniform vec4 u_quad;
out vec2 v_uv;
void main() {
    vec2 q = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    v_uv = q;
    gl_Position = vec4((u_quad.xy + q * u_quad.zw) / u_res * 2.0 - 1.0, 0.0, 1.0);
}`

let source = null
const asset = name => new URL('../../gallery/' + name, import.meta.url).href
const frag = () => source || (source = fetch(asset('frame.frag')).then(r => { if (!r.ok) throw new Error('frame.frag ' + r.status); return r.text() }))

const rgb = hex => { const n = parseInt(String(hex || '#000000').slice(1), 16) || 0; return [(n >> 16 & 255) / 255, (n >> 8 & 255) / 255, (n & 255) / 255] }

export class FrameGL {
  /** [canvas] gets a transparent WebGL2 context; [ready] resolves once the shader and woods are in. */
  constructor(canvas) {
    this.c = canvas
    const gl = this.gl = canvas.getContext('webgl2', { alpha: true, premultipliedAlpha: true, antialias: true, preserveDrawingBuffer: true })
    if (!gl) { this.ready = Promise.reject(new Error('no WebGL2')); return }
    this.ready = frag().then(fs => {
      const sh = (type, src) => {
        const s = gl.createShader(type); gl.shaderSource(s, src); gl.compileShader(s)
        if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) throw new Error(gl.getShaderInfoLog(s))
        return s
      }
      const p = this.p = gl.createProgram()
      gl.attachShader(p, sh(gl.VERTEX_SHADER, VS)); gl.attachShader(p, sh(gl.FRAGMENT_SHADER, fs)); gl.linkProgram(p)
      if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error(gl.getProgramInfoLog(p))
      this.u = n => gl.getUniformLocation(p, n)
      this.vao = gl.createVertexArray()
      this.blank = this.tex(null)
      return Promise.all([this.wood(asset('wood-oak.jpg')), this.wood(asset('wood-walnut.jpg'))]).then(([oak, walnut]) => { this.oak = oak; this.walnut = walnut })
    })
  }

  tex(img) {
    const gl = this.gl, t = gl.createTexture()
    gl.bindTexture(gl.TEXTURE_2D, t)
    if (img) gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, img)
    else gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, 1, 1, 0, gl.RGBA, gl.UNSIGNED_BYTE, new Uint8Array([60, 60, 60, 255]))
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, img ? gl.LINEAR_MIPMAP_LINEAR : gl.LINEAR)
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.REPEAT)
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE)
    if (img) gl.generateMipmap(gl.TEXTURE_2D)
    return t
  }

  wood(url) {
    return new Promise(res => { const i = new Image(); i.onload = () => res(this.tex(i)); i.onerror = () => res(this.blank); i.src = url })
  }

  /**
   * Draws [frames] ({ outer: {x, y, w, h} in canvas px, y down; mould, mat, slip in px; style;
   * slipStyle; frameColor; matColor; fade: the vignette in px }) over a cleared canvas. The works are left out (only their shadows).
   */
  draw(frames) {
    const gl = this.gl
    if (!this.p) return
    const W = this.c.width, H = this.c.height
    gl.viewport(0, 0, W, H)
    gl.clearColor(0, 0, 0, 0); gl.clear(gl.COLOR_BUFFER_BIT)
    gl.enable(gl.BLEND); gl.blendFunc(gl.ONE, gl.ONE_MINUS_SRC_ALPHA)
    gl.useProgram(this.p); gl.bindVertexArray(this.vao)
    gl.activeTexture(gl.TEXTURE0); gl.bindTexture(gl.TEXTURE_2D, this.blank)
    gl.activeTexture(gl.TEXTURE1); gl.bindTexture(gl.TEXTURE_2D, this.blank)
    gl.activeTexture(gl.TEXTURE2); gl.bindTexture(gl.TEXTURE_2D, this.oak)
    gl.activeTexture(gl.TEXTURE3); gl.bindTexture(gl.TEXTURE_2D, this.walnut)
    const u = this.u
    gl.uniform1i(u('u_tex0'), 0); gl.uniform1i(u('u_tex1'), 1); gl.uniform1i(u('u_oak'), 2); gl.uniform1i(u('u_walnut'), 3)
    gl.uniform2f(u('u_res'), W, H)
    for (const f of frames) {
      const o = f.outer
      const y = H - (o.y + o.h)
      gl.uniform4f(u('u_quad'), o.x, y, o.w, o.h)
      gl.uniform4f(u('u_rect'), o.x, y, o.w, o.h)
      gl.uniform2f(u('u_inset'), f.mould, f.mat)
      gl.uniform1f(u('u_slip'), f.slip || 0)
      gl.uniform1i(u('u_slipStyle'), Math.max(0, SLIP_STYLES.indexOf(f.slipStyle || 'none')))
      gl.uniform2f(u('u_gain'), 1, 1); gl.uniform1f(u('u_toe'), 1); gl.uniform1f(u('u_sat'), 1)
      gl.uniform1i(u('u_style'), Math.max(0, FRAME_STYLES.indexOf(f.style)))
      gl.uniform3f(u('u_frameColor'), ...rgb(f.frameColor))
      gl.uniform3f(u('u_matColor'), ...rgb(f.matColor))
      gl.uniform1f(u('u_edge'), f.mould + f.mat > 0 ? 1 : 0)
      gl.uniform1f(u('u_light'), f.light ?? 1); gl.uniform1f(u('u_alpha'), 1); gl.uniform1f(u('u_mix'), 1)
      gl.uniform1f(u('u_window'), 1)
      gl.uniform1f(u('u_fade'), f.fade || 0)
      gl.uniform4f(u('u_crop0'), 0, 0, 1, 1); gl.uniform4f(u('u_crop1'), 0, 0, 1, 1)
      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4)
    }
  }
}
