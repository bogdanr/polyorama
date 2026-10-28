// Play › Light, the preview (light offline plan): what one wall shows for a lamp setting, drawn in
// the browser with the projector's own shaders (agent/scene/LightDraw.kt for glow, wash, beam,
// panel and image masks; agent/scene/ShapeDraw.kt for the animated shapes, assets/shapes/*.glsl),
// so the lamp can be designed with the projectors off. "Play" runs the entrance transition.
import { html, useEffect, useRef, useState } from '../../vendor/preact-htm.js'
import { SHAPES } from '../../studio/library.js'

/** What the lamp offers when no projector says it (core/light/Masks.kt, Transitions.kt, LightState.kt). */
export const OFFLINE_LIGHT = {
  on: true, brightness: 200, rgb: 0xFFB54A, mask: 'glow', fade_ms: 1200, transition: 'fade', content: '',
  masks: [
    { id: 'glow', name: 'Glow', kind: 'procedural' }, { id: 'wash', name: 'Wash', kind: 'procedural' },
    { id: 'beam', name: 'Beam', kind: 'procedural' }, { id: 'panel', name: 'Panel', kind: 'procedural' },
    { id: 'honeycomb', name: 'Honeycomb', kind: 'image' },
    ...SHAPES.map(s => ({ id: s.id, name: s.name, kind: 'shader', animated: true })),
  ],
  transitions: ['fade', 'sweep', 'wave'], max_fade_ms: 5000, scenes: ['sun', 'moon'],
}

const VS = `#version 300 es
out vec2 v_uv;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    v_uv = c;
    gl_Position = vec4(c * 2.0 - 1.0, 0.0, 1.0);
}`

// LightDraw.FS, unchanged.
const LAMP_FS = `#version 300 es
precision highp float;
in vec2 v_uv;
uniform vec3 u_color;
uniform float u_level;
uniform float u_alpha;
uniform int u_kind;
uniform int u_trans;
uniform float u_wipe;
uniform sampler2D u_mask;
out vec4 o;
float ell(vec2 p, vec2 c, vec2 r) { return length((p - c) / r); }
float rrect(vec2 p, vec2 c, vec2 h, float r) {
    vec2 q = abs(p - c) - h + r;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}
void main() {
    vec2 p = v_uv;
    float m;
    if (u_kind == 0) {
        m = pow(smoothstep(1.0, 0.0, ell(p, vec2(0.5, 0.5), vec2(0.42, 0.42))), 1.4);
    } else if (u_kind == 1) {
        m = 0.1 + 0.9 * smoothstep(0.0, 1.0, 1.0 - p.y);
    } else if (u_kind == 2) {
        m = smoothstep(0.0, 1.4, p.x * 0.7 + (1.0 - p.y) * 0.7);
    } else if (u_kind == 3) {
        m = smoothstep(0.02, -0.02, rrect(p, vec2(0.5, 0.5), vec2(0.44, 0.42), 0.12));
    } else {
        m = texture(u_mask, vec2(p.x, 1.0 - p.y)).a;
    }
    float wipe = 1.0;
    if (u_trans == 1) wipe = 1.0 - smoothstep(u_wipe - 0.06, u_wipe + 0.06, p.x);
    else if (u_trans == 2) {
        float x = p.x + 0.12 * sin(p.y * 12.0);
        wipe = 1.0 - smoothstep(u_wipe - 0.08, u_wipe + 0.08, x);
    }
    float a = m * u_level * u_alpha * wipe;
    o = vec4(u_color * a, 1.0);
}`

// ShapeDraw.PRELUDE + the shape + ShapeDraw.MAIN, then COMPOSITE (colour, level, transition).
const SHAPE_PRELUDE = `#version 300 es
precision highp float;
in vec2 v_uv;
out vec4 o_frag;
uniform vec2 u_res;
uniform float u_time;
uniform vec2 u_wall;
uniform sampler2D u_noise;
const float PI = 3.14159265;
const float TAU = 6.28318531;
float hash1(vec2 p) { p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
vec2 hash2(vec2 p) { float n = hash1(p); return vec2(n, hash1(p + n + 17.17)); }
float vnoise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return texture(u_noise, (i + f + 0.5) / 256.0).r;
}
vec4 rnd4(vec2 cell) { return texture(u_noise, (floor(cell) + 0.5) / 256.0); }
float fbm(vec2 p) {
    float s = 0.5 * vnoise(p);
    p = mat2(1.6, 1.2, -1.2, 1.6) * p;
    s += 0.25 * vnoise(p);
    p = mat2(1.6, 1.2, -1.2, 1.6) * p;
    s += 0.125 * vnoise(p);
    p = mat2(1.6, 1.2, -1.2, 1.6) * p;
    s += 0.0625 * vnoise(p);
    return s / 0.9375;
}
mat2 rot(float a) { float c = cos(a); float s = sin(a); return mat2(c, s, -s, c); }
float sat(float x) { return clamp(x, 0.0, 1.0); }
float frame(vec2 uv, float k) {
    vec2 e = smoothstep(vec2(0.0), vec2(k), uv) * smoothstep(vec2(0.0), vec2(k), 1.0 - uv);
    return e.x * e.y;
}
`
const SHAPE_MAIN = `
void main() {
    vec2 uv = v_uv;
    float asp = u_res.x / u_res.y;
    vec2 p = (uv - 0.5) * vec2(asp, 1.0);
    vec2 w = vec2((u_wall.x + uv.x - u_wall.y * 0.5) * asp, uv.y - 0.5);
    o_frag = vec4(clamp(shape(uv, p, w, u_time), 0.0, 1.0), 1.0);
}`
const COMPOSITE = `#version 300 es
precision highp float;
in vec2 v_uv;
uniform sampler2D u_tex;
uniform vec3 u_color;
uniform float u_level;
uniform float u_alpha;
uniform int u_trans;
uniform float u_wipe;
out vec4 o;
void main() {
    vec3 m = texture(u_tex, v_uv).rgb;
    float wipe = 1.0;
    if (u_trans == 1) wipe = 1.0 - smoothstep(u_wipe - 0.06, u_wipe + 0.06, v_uv.x);
    else if (u_trans == 2) {
        float x = v_uv.x + 0.12 * sin(v_uv.y * 12.0);
        wipe = 1.0 - smoothstep(u_wipe - 0.08, u_wipe + 0.08, x);
    }
    float a = u_level * u_alpha * wipe;
    o = vec4(u_color * m * a, 1.0);
}`

const shapeSrc = {}
const loadShapeSrc = id => (shapeSrc[id] ??= fetch(new URL(`../../shapes/${id}.glsl`, import.meta.url)).then(r => { if (!r.ok) throw new Error(r.statusText); return r.text() }))

/** A small GL renderer for one canvas: the lamp program, and one program per shape (cached). */
function makeGL(canvas) {
  const gl = canvas.getContext('webgl2', { antialias: false, premultipliedAlpha: false, preserveDrawingBuffer: true })
  if (!gl) return null
  const prog = (fs) => {
    const p = gl.createProgram()
    for (const [type, src] of [[gl.VERTEX_SHADER, VS], [gl.FRAGMENT_SHADER, fs]]) {
      const s = gl.createShader(type)
      gl.shaderSource(s, src); gl.compileShader(s)
      if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) throw new Error(gl.getShaderInfoLog(s))
      gl.attachShader(p, s)
    }
    gl.linkProgram(p)
    if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error(gl.getProgramInfoLog(p))
    const u = new Proxy({}, { get: (c, k) => (c[k] ??= gl.getUniformLocation(p, k)) })
    return { p, u }
  }
  const vao = gl.createVertexArray()
  const tex = (w, h, data, filter = gl.LINEAR, wrap = gl.CLAMP_TO_EDGE) => {
    const t = gl.createTexture()
    gl.bindTexture(gl.TEXTURE_2D, t)
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, w, h, 0, gl.RGBA, gl.UNSIGNED_BYTE, data)
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, filter); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, filter)
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, wrap); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, wrap)
    return t
  }
  // ShapeDraw's noise: 256x256 random bytes, REPEAT + LINEAR.
  const rnd = new Uint8Array(256 * 256 * 4)
  for (let i = 0; i < rnd.length; i += 65536) crypto.getRandomValues(rnd.subarray(i, i + 65536)) // 64 KB per call at most
  const noise = tex(256, 256, rnd, gl.LINEAR, gl.REPEAT)
  const empty = tex(1, 1, new Uint8Array(4))
  // Shapes render at a third of the size, then stretch (as on the projector, for the Mali-G31).
  const sw = 320, sh = 180
  const shapeTex = tex(sw, sh, null)
  const fbo = gl.createFramebuffer()
  gl.bindFramebuffer(gl.FRAMEBUFFER, fbo)
  gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, shapeTex, 0)
  gl.bindFramebuffer(gl.FRAMEBUFFER, null)
  const lamp = prog(LAMP_FS), comp = prog(COMPOSITE), shapes = {}
  let mask = null
  return {
    async shape(id) { if (!shapes[id]) shapes[id] = prog(SHAPE_PRELUDE + (await loadShapeSrc(id)) + '\n' + SHAPE_MAIN); return shapes[id] },
    setMask(img) { mask = tex(img.width, img.height, img) },
    draw({ kind, shape, rgb, level, alpha, trans, wipe, t }) {
      const c = [(rgb >> 16 & 255) / 255, (rgb >> 8 & 255) / 255, (rgb & 255) / 255]
      gl.bindVertexArray(vao)
      if (shape) {
        gl.bindFramebuffer(gl.FRAMEBUFFER, fbo); gl.viewport(0, 0, sw, sh)
        gl.useProgram(shape.p)
        gl.uniform2f(shape.u.u_res, sw, sh); gl.uniform1f(shape.u.u_time, t); gl.uniform2f(shape.u.u_wall, 0, 1)
        gl.activeTexture(gl.TEXTURE0); gl.bindTexture(gl.TEXTURE_2D, noise); gl.uniform1i(shape.u.u_noise, 0)
        gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4)
        gl.bindFramebuffer(gl.FRAMEBUFFER, null); gl.viewport(0, 0, canvas.width, canvas.height)
        gl.useProgram(comp.p)
        gl.bindTexture(gl.TEXTURE_2D, shapeTex); gl.uniform1i(comp.u.u_tex, 0)
        gl.uniform3f(comp.u.u_color, ...c); gl.uniform1f(comp.u.u_level, level); gl.uniform1f(comp.u.u_alpha, alpha)
        gl.uniform1i(comp.u.u_trans, trans); gl.uniform1f(comp.u.u_wipe, wipe)
      } else {
        gl.viewport(0, 0, canvas.width, canvas.height)
        gl.useProgram(lamp.p)
        gl.activeTexture(gl.TEXTURE0); gl.bindTexture(gl.TEXTURE_2D, kind === 4 && mask ? mask : empty); gl.uniform1i(lamp.u.u_mask, 0)
        gl.uniform3f(lamp.u.u_color, ...c); gl.uniform1f(lamp.u.u_level, level); gl.uniform1f(lamp.u.u_alpha, alpha)
        gl.uniform1i(lamp.u.u_kind, kind); gl.uniform1i(lamp.u.u_trans, trans); gl.uniform1f(lamp.u.u_wipe, wipe)
      }
      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4)
    },
  }
}

const KIND = { glow: 0, wash: 1, beam: 2, panel: 3 }

/**
 * One wall, 16:9. [l]: the lamp state as /api/light has it. [play]: bumped to run the entrance
 * transition again. Off shows the look dimmed with a label (it is a design preview).
 */
export function LightPreview({ l, play = 0, offLabel }) {
  const ref = useRef(null)
  const state = useRef({ l, start: performance.now() })
  const [err, setErr] = useState(null)
  state.current.l = l
  useEffect(() => { state.current.start = performance.now() }, [play])
  useEffect(() => {
    const canvas = ref.current
    let g
    try { g = makeGL(canvas) } catch (e) { setErr(e.message); return }
    if (!g) { setErr('WebGL 2 is not available in this browser'); return }
    const img = new Image()
    img.onload = () => g.setMask(img)
    img.src = new URL('../../masks/honeycomb.png', import.meta.url).href
    let raf = 0, alive = true, cur = null
    const t0 = performance.now()
    const loop = async now => {
      if (!alive) return
      const L = state.current.l, def = (L.masks || OFFLINE_LIGHT.masks).find(m => m.id === L.mask)
      let shape = null
      if (def?.kind === 'shader') {
        try { shape = await g.shape(L.mask); setErr(null) } catch (e) { if (cur !== L.mask) setErr(`${L.mask}: ${e.message}`) }
        cur = L.mask
      }
      // Entrance: fade ramps alpha; sweep / wave wipe across (LightDraw.draw).
      const k = Math.min(1, (now - state.current.start) / Math.max(1, L.fade_ms || 0))
      const wiped = L.transition !== 'fade'
      const r = Math.max(canvas.clientWidth, 1) * Math.min(2, devicePixelRatio || 1)
      if (canvas.width !== Math.round(r)) { canvas.width = Math.round(r); canvas.height = Math.round(r * 9 / 16) }
      g.draw({
        kind: KIND[L.mask] ?? (def?.kind === 'image' ? 4 : 0), shape, rgb: L.rgb, level: (L.brightness ?? 200) / 255 * (L.on ? 1 : 0.35),
        alpha: wiped ? 1 : k, trans: wiped ? (L.transition === 'sweep' ? 1 : 2) : 0, wipe: wiped ? k : 1, t: (now - t0) / 1000,
      })
      raf = requestAnimationFrame(loop)
    }
    raf = requestAnimationFrame(loop)
    return () => { alive = false; cancelAnimationFrame(raf) }
  }, [])
  return html`<div class="lightpreview">
    <canvas ref=${ref} />
    ${!l.on && html`<span class="lpoff">${offLabel}</span>`}
    ${err && html`<span class="lperr">${err}</span>`}
  </div>`
}
