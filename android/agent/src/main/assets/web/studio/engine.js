// Polyorama Studio: the mood engine in the browser (WebGL2). A one-to-one port of the projector's
// MoodShaders.kt (assembly) and MoodRenderer.kt (passes), reading the very same asset files
// (../engine/prelude.glsl, look.glsl, passes.glsl, grades.json), the same noise bytes and the same
// uniforms. GLSL ES 3.00 on both sides: what compiles and looks right here does so on the wall.

export const ENGINE = 1
export const WALL_ASPECT = 16 / 9
const WRAP_S = 21600
export const BG_SCALE = 0.5
export const GRADES = ['neutral', 'moonlight', 'ember', 'abyss', 'aurora']
const EXPOSURE = { dim: 0.6, normal: 0.85, bright: 1.0 }
const ROWS = ['calm', 'discover', 'create', 'play', 'party']

let shared = null
/** The engine's shared files, fetched once (relative to this module). */
/**
 * The level under which a colour ends black in the look's grade whatever its hue (u_look_cut):
 * the same rule as the projector's MoodShaders.lookCut (core), where the reasoning is.
 */
export function lookCut(shadow, high, sat, exposure, black) {
  const tint = Math.max(...shadow, ...high)
  const grow = Math.max(1, sat) * tint * exposure
  if (!(grow > 0) || !(black > 0) || sat < 0 || !isFinite(grow)) return 0
  return black / grow * 0.98
}

/** Entries along each side of the look's table, and the looks kept as tables at once (MoodShaders.LUT_N, MoodRenderer.LUTS). */
export const LUT_N = 32
const LUTS = 6
const panel = v => { const x = v >= 0.7 ? 0.7 + 0.3 * (1 - Math.exp(-(v - 0.7) / 0.3)) : v; return Math.min(1, Math.max(0, Math.pow(x, 1 / 2.2))) }
/**
 * The look for one linear colour: grade, true black, shoulder, gamma; the panel's value, 0..1. The
 * look's definition, as the projector's MoodShaders.lookColour (core) has it; the shader works out
 * the saturation and the black level and reads the rest from lookLut.
 */
export function lookColour(c, shadow, high, sat, exposure, black) {
  const l = 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2]
  let t = Math.min(1, Math.max(0, l / 0.5)); t = t * t * (3 - 2 * t)
  return [0, 1, 2].map(i => panel(Math.max(Math.max(l + (c[i] - l) * sat, 0) * (shadow[i] + (high[i] - shadow[i]) * t) * exposure - black, 0) / (1 - black)))
}
/** The black level where each channel meets it (u_look_black.rgb): MoodShaders.lookBlack. */
export const lookBlack = (shadow, exposure, black) => shadow.map(s => s * exposure > 0 && black > 0 ? black / (s * exposure) : 0)
/** The most a colour can be when it reaches the table: MoodShaders.lookMax. */
export const lookMax = (sat, bloom) => (1 + Math.max(0, bloom)) * Math.max(1, sat)
/** The shader's u_look_at for a table of n entries over colours up to max. */
export const lookAt = (max, n = LUT_N) => [1 / max, (n - 1) / n, 0.5 / n]
/** The smooth part of the look as a table for the GPU: n^3 RGBA8 entries, red fastest (MoodShaders.lookLut, the same bytes). */
export function lookLut(shadow, high, exposure, black, max, n = LUT_N) {
  const out = new Uint8Array(n * n * n * 4)
  const lin = Array.from({ length: n }, (_, i) => (i / (n - 1)) ** 2 * max)
  const b = lookBlack(shadow, exposure, black)
  let o = 0
  for (let k = 0; k < n; k++) for (let j = 0; j < n; j++) for (let i = 0; i < n; i++) {
    const c = [lin[i], lin[j], lin[k]]
    const l = 0.2126 * (c[0] + b[0]) + 0.7152 * (c[1] + b[1]) + 0.0722 * (c[2] + b[2])
    let t = Math.min(1, Math.max(0, l / 0.5)); t = t * t * (3 - 2 * t)
    for (let q = 0; q < 3; q++) {
      const tint = shadow[q] + (high[q] - shadow[q]) * t
      const x = c[q] <= 0 ? 0 : Math.max(c[q] * tint * exposure + (shadow[q] > 0 ? black * (tint / shadow[q] - 1) : 0), 0) / (1 - black)
      out[o++] = Math.round(panel(x) * 255)
    }
    out[o++] = 255
  }
  return out
}

export async function loadEngine(base = new URL('../engine/', import.meta.url).href) {
  if (shared) return shared
  const get = async n => { const r = await fetch(base + n, { cache: 'no-cache' }); if (!r.ok) throw new Error(`${n}: HTTP ${r.status}`); return r.text() }
  const [prelude, look, passes, grades, contract] = await Promise.all(['prelude.glsl', 'look.glsl', 'passes.glsl', 'grades.json', 'CONTRACT.md'].map(get))
  const g = JSON.parse(grades)
  shared = { prelude, look, passes, contract, grades: Object.fromEntries(Object.entries(g).filter(([k]) => !k.startsWith('_'))) }
  return shared
}

// ---- mood.json (mirror of MoodManifest.parse: same errors, same defaults) ------------------------

const ID = /^[a-z][a-z0-9-]{1,31}$/
const KEY = /^[a-z][a-z0-9_]{0,23}$/
const texts = v => typeof v === 'string' ? { en: v } : (v && typeof v === 'object' ? Object.fromEntries(Object.entries(v).filter(([, x]) => typeof x === 'string')) : {})

export function parseManifest(text) {
  const issues = []
  const err = message => issues.push({ level: 'error', file: 'mood.json', message })
  const warn = message => issues.push({ level: 'warn', file: 'mood.json', message })
  let o
  try { o = JSON.parse(text) } catch (e) { err(e.message); return { m: null, issues } }
  if (!o || typeof o !== 'object' || Array.isArray(o)) { err('mood.json: an object'); return { m: null, issues } }
  if (typeof o.id !== 'string' || !ID.test(o.id)) err('"id": 2-32 characters, a-z, 0-9 and \'-\', starting with a letter')
  const engine = typeof o.engine === 'number' ? Math.trunc(o.engine) : ENGINE
  if (engine > ENGINE) err(`needs engine ${engine}; this Studio has engine ${ENGINE}`)
  const name = texts(o.name)
  if (!Object.keys(name).length) warn('"name": add {"en": "…"} so the menu shows a real title')
  let row = String(o.row ?? 'calm').toLowerCase()
  if (!ROWS.includes(row)) { warn(`"row": one of ${ROWS.join(', ')}; using calm`); row = 'calm' }
  let fps = typeof o.fps === 'number' ? Math.trunc(o.fps) : 20
  if (fps < 5 || fps > 60) { warn(`"fps": ${fps} is outside 5..60`); fps = Math.min(60, Math.max(5, fps)) }
  const settings = []
  ;(Array.isArray(o.settings) ? o.settings : []).forEach((x, i) => {
    if (!x || typeof x !== 'object') return err(`settings[${i}]: an object {"key", "options", …}`)
    if (typeof x.key !== 'string' || !KEY.test(x.key)) return err(`settings[${i}].key: a-z, 0-9, '_' (it becomes the uniform s_<key>)`)
    const options = (Array.isArray(x.options) ? x.options : []).map(String)
    if (options.length < 2) return err(`settings.${x.key}: at least two options`)
    if (options.some(s => !s || /[ ,]/.test(s))) return err(`settings.${x.key}: options without spaces or commas`)
    const d = x.default == null ? 0 : typeof x.default === 'number' ? Math.trunc(x.default) : typeof x.default === 'string' ? options.indexOf(x.default) : -1
    if (d < 0 || d >= options.length) return err(`settings.${x.key}.default: an option or its index`)
    let values = Array.isArray(x.values) ? x.values : null
    if (values && (values.length !== options.length || values.some(v => typeof v !== 'number'))) { warn(`settings.${x.key}.values: one number per option; using the option index instead`); values = null }
    const labels = {}
    for (const [k, l] of Object.entries(x.labels || {})) if (Array.isArray(l) && l.length === options.length) labels[k] = l.map(String)
    settings.push({ key: x.key, options, default: d, label: texts(x.label), labels, values })
  })
  if (new Set(settings.map(s => s.key)).size !== settings.length) err('"settings": two settings share a key')
  if (settings.length > 12) warn(`${settings.length} settings: more than ~8 is hard to use with a remote`)
  let look = { grade: 'neutral', bloom: 0.35, exposure: 0.85, off: false }
  if (o.look === 'none' || o.look === false) look = { grade: 'neutral', bloom: 0, exposure: 1, off: true }
  else if (o.look && typeof o.look === 'object') {
    const g = o.look.grade ?? 'neutral'
    if (!GRADES.includes(g)) warn(`look.grade: one of ${GRADES.join(', ')}; using neutral`)
    let e = 0.85
    if (typeof o.look.exposure === 'number') e = Math.min(2, Math.max(0.1, o.look.exposure))
    else if (typeof o.look.exposure === 'string') { e = EXPOSURE[o.look.exposure] ?? (warn('look.exposure: dim, normal, bright or a number'), 0.85) }
    look = { grade: GRADES.includes(g) ? g : 'neutral', bloom: Math.min(2, Math.max(0, typeof o.look.bloom === 'number' ? o.look.bloom : 0.35)), exposure: e, off: false }
  } else if (o.look != null) warn('look: an object {grade, bloom, exposure} or "none"')
  let sprites = null
  if (o.sprites && typeof o.sprites === 'object') {
    const n = typeof o.sprites.count === 'number' ? Math.trunc(o.sprites.count) : 32
    const grid = Array.isArray(o.sprites.grid) ? o.sprites.grid : []
    const blend = String(o.sprites.blend ?? 'add').toLowerCase()
    if (!['add', 'alpha'].includes(blend)) warn('sprites.blend: add or alpha')
    const c = (v, lo, hi, d) => typeof v === 'number' ? Math.min(hi, Math.max(lo, Math.trunc(v))) : d
    sprites = { count: c(n, 1, 4096, 32), atlas: typeof o.sprites.atlas === 'string' ? o.sprites.atlas : null, cols: c(grid[0], 1, 64, 1), rows: c(grid[1], 1, 64, 1), blend: blend === 'alpha' ? 'alpha' : 'add' }
  }
  const audio = o.audio && typeof o.audio === 'object' ? { loop: String(o.audio.loop || ''), volume: Math.min(1, Math.max(0, o.audio.volume ?? 0.7)), spread: o.audio.spread || 'all' } : null
  let scale = typeof o.scale === 'number' ? o.scale : null
  if (scale != null && (scale < 0.25 || scale > 1)) { warn('"scale": 0.25..1'); scale = Math.min(1, Math.max(0.25, scale)) }
  if (issues.some(i => i.level === 'error')) return { m: null, issues }
  return { m: { id: o.id, engine, version: String(o.version ?? '1'), name, hint: texts(o.hint), row, fps, settings, look, sprites, audio, scale, credits: o.credits || [], raw: o }, issues }
}

export const title = (m, lang = 'en') => m?.name?.[lang] || m?.name?.en || Object.values(m?.name || {})[0] || m?.id || ''
export const settingValue = (s, i) => s.values?.[i] ?? (Number.isFinite(Number(s.options[i])) ? Number(s.options[i]) : i)
export const defaults = m => (m?.settings || []).map(s => s.default)

// ---- Pack-level checks (mirror of MoodPack / MoodLint: entry points; the rest is advice) ---------

const BG_ENTRY = /\bvec3\s+bg\s*\(\s*vec2\s+\w+\s*,\s*vec2\s+\w+\s*,\s*vec2\s+\w+\s*,\s*float\s+\w+\s*\)/
const SPRITE_ENTRY = /\bSprite\s+sprite\s*\(\s*int\s+\w+\s*,\s*float\s+\w+\s*\)/
/** sprites.glsl calls behind(...): its sprites show the background through them (MoodLint.BEHIND). */
export const BEHIND = /\bbehind\s*\(/
const noComments = s => String(s || '').replace(/\/\*[\s\S]*?\*\/|\/\/.*$/gm, '')
export const LOOK_ENTRY = /\bvec4\s+look\s*\(\s*vec2\s+\w+\s*,\s*Sprite\s+\w+\s*\)/
const MAIN = /\bvoid\s+main\s*\(\s*\)/

/** Fast checks before compiling: which files are there, entry points, a few hints. */
export function lintPack(files) {
  const issues = []
  const txt = n => typeof files[n] === 'string' ? files[n] : null
  if (txt('mood.json') == null) { issues.push({ level: 'error', file: 'mood.json', message: 'missing mood.json' }); return { m: null, issues } }
  const { m, issues: mi } = parseManifest(txt('mood.json'))
  issues.push(...mi)
  const bg = txt('bg.glsl'), sp = txt('sprites.glsl'), raw = txt('raw.glsl')
  if (!bg && !sp && !raw) issues.push({ level: 'error', file: 'mood.json', message: 'add bg.glsl, sprites.glsl or raw.glsl' })
  if (bg && !BG_ENTRY.test(bg)) issues.push({ level: 'error', file: 'bg.glsl', message: 'needs vec3 bg(vec2 uv, vec2 p, vec2 w, float t)' })
  if (sp && !SPRITE_ENTRY.test(sp)) issues.push({ level: 'error', file: 'sprites.glsl', message: 'needs Sprite sprite(int i, float t)' })
  if (raw && !MAIN.test(raw)) issues.push({ level: 'error', file: 'raw.glsl', message: 'needs void main() writing o_frag' })
  if (raw && bg) issues.push({ level: 'warn', file: 'bg.glsl', message: 'raw.glsl replaces bg.glsl; bg.glsl is ignored' })
  for (const [n, s] of [['bg.glsl', bg], ['sprites.glsl', sp], ['raw.glsl', raw]]) {
    if (!s) continue
    // The code alone: a comment that says "a while" has no loop in it (seen 2026-12-06, in every result of a session).
    const code = s.replace(/\/\*[\s\S]*?\*\/|\/\/.*$/gm, '')
    // smoothstep's edges the wrong way round: undefined in GLSL. The projector's GPU draws it as meant, a browser's
    // may draw blocks (2026-12-06: an example that was right on the wall and bricks in the preview).
    const edges = [...code.matchAll(/\bsmoothstep\(\s*(-?\d*\.?\d+)\s*,\s*(-?\d*\.?\d+)\s*,/g)].filter(e => +e[1] >= +e[2]).length
      + [...code.matchAll(/\bsmoothstep\(\s*(\w+)\s*,\s*\1\s*\*\s*(0?\.\d+)\s*,/g)].length
    if (edges) issues.push({ level: 'warn', file: n, message: `smoothstep(a, b, x) needs a < b, ${edges} here ${edges > 1 ? 'have' : 'has'} them the other way round: undefined, some GPUs draw blocks. For a falling edge write 1.0 - smoothstep(b, a, x)` })
    if (/\bwhile\b/.test(code)) issues.push({ level: 'warn', file: n, message: 'while loops can hang the Mali GPU if they never end; prefer a fixed for loop' })
    if (s.length > 16384) issues.push({ level: 'warn', file: n, message: `${(s.length / 1024).toFixed(0)} KB of GLSL: long shaders compile slowly on the projector` })
    const fb = (s.match(/\bfbm\s*\(/g) || []).length
    if (fb > 4) issues.push({ level: 'warn', file: n, message: `${fb} fbm() calls: each is 4 texture fetches per pixel; 2-3 is comfortable on the Mali-G31` })
  }
  if (sp && !bg && !raw && BEHIND.test(noComments(sp))) issues.push({ level: 'error', file: 'sprites.glsl', message: 'behind() shows the background through a sprite: add bg.glsl for it to show' })
  if (m?.sprites && !sp) issues.push({ level: 'warn', file: 'mood.json', message: '"sprites" is set but there is no sprites.glsl' })
  if (m?.sprites?.atlas && files[m.sprites.atlas] == null) issues.push({ level: 'warn', file: 'mood.json', message: `sprites.atlas "${m.sprites.atlas}" is not in the pack: drawing soft glows` })
  if (m?.audio?.loop && files[m.audio.loop] == null) issues.push({ level: 'warn', file: 'mood.json', message: `audio.loop "${m.audio.loop}" is not in the pack` })
  return { m, issues }
}

// ---- Shader assembly (mirror of MoodShaders.source) ----------------------------------------------

const ascii = s => s.replace(/[^\n\t\x20-\x7e]/g, ' ')

export function assemble(pass, m = null, pack = null, atlas = false) {
  const E = shared
  const vertex = pass === 'VS_FULL' || pass === 'VS_SPRITE'
  let b = '#version 300 es\nprecision highp float;\nprecision highp int;\n'
  b += `#define POLY_${pass}\n`
  if (atlas) b += '#define POLY_ATLAS\n'
  if (pass === 'SPRITE' && pack && LOOK_ENTRY.test(pack)) b += '#define POLY_HAS_LOOK\n'
  if (!vertex) b += pass === 'SPRITE' ? 'out vec4 o_frag;\n' : 'in vec2 v_uv;\nout vec4 o_frag;\n'
  b += E.prelude + '\n' + E.look + '\n'
  for (const s of m?.settings || []) b += `uniform float s_${s.key};\n`
  if (pack != null) b += '#line 1 1\n' + ascii(pack) + '\n#line 1 2\n'
  b += E.passes + '\n'
  return b
}

const PACK_FILE = { BG: 'bg.glsl', RAW: 'raw.glsl', VS_SPRITE: 'sprites.glsl', SPRITE: 'sprites.glsl' }

/** Compiler log -> issues on the pack's own lines (string 1 = the pack's file). */
export function logIssues(log, packFile) {
  const out = []
  for (const l of String(log || '').split('\n')) {
    if (!l.trim()) continue
    const mm = /(ERROR|WARNING):\s*(\d+):(\d+):\s*(.*)/.exec(l)
    if (!mm) { if (!/compilation errors?/i.test(l)) out.push({ level: 'error', file: packFile || 'engine', message: l.trim() }); continue }
    const src = +mm[2]
    out.push({ level: mm[1] === 'WARNING' ? 'warn' : 'error', file: src === 1 && packFile ? packFile : 'engine', line: src === 1 ? +mm[3] : undefined, message: mm[4].trim() })
  }
  return out
}

/** The engine's 256x256 RGBA noise: xorshift32, identical to MoodEngine.noiseBytes(). */
export function noiseBytes() {
  const out = new Uint8Array(256 * 256 * 4)
  let x = 0x9E3779B9 | 0
  for (let i = 0; i < out.length; i++) {
    x ^= x << 13; x ^= x >>> 17; x ^= x << 5
    out[i] = x >>> 24
  }
  return out
}

// ---- The renderer --------------------------------------------------------------------------------

/**
 * Draws moods into a canvas (or offscreen) with WebGL2, pass for pass like MoodRenderer:
 * background at [bgScale], instanced sprites, 1/8 bloom, the look.
 */
export class MoodGL {
  constructor(canvas) {
    const gl = canvas.getContext('webgl2', { antialias: false, alpha: false, premultipliedAlpha: false, preserveDrawingBuffer: true })
    if (!gl) throw new Error('WebGL2 is not available in this browser')
    this.gl = gl
    this.canvas = canvas
    this.progCache = new Map()
    this.fbos = {}
    this.bgFront = {}
    this.mp = null
    this.bloomOn = true
    this.luts = new Map()
    this.vao = gl.createVertexArray()
    this.noise = gl.createTexture()
    gl.bindTexture(gl.TEXTURE_2D, this.noise)
    gl.pixelStorei(gl.UNPACK_ALIGNMENT, 1)
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, 256, 256, 0, gl.RGBA, gl.UNSIGNED_BYTE, noiseBytes())
    this._tex(gl.LINEAR, gl.REPEAT)
    const vs = assemble('VS_FULL')
    const p = pass => { const r = this._prog(vs, assemble(pass), null); if (!r.prog) throw new Error(`engine ${pass}: ${r.issues.map(i => i.message).join('; ')}`); return r.prog }
    this.copy = p('COPY'); this.bright = p('BRIGHT'); this.blur = p('BLUR'); this.final = p('FINAL')
  }

  _tex(filter, wrap) {
    const gl = this.gl
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, filter)
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, filter === gl.LINEAR_MIPMAP_LINEAR ? gl.LINEAR : filter)
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, wrap)
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, wrap)
  }

  _shader(type, src, packFile) {
    const gl = this.gl
    const s = gl.createShader(type)
    gl.shaderSource(s, src)
    gl.compileShader(s)
    if (gl.getShaderParameter(s, gl.COMPILE_STATUS)) return { s, issues: [] }
    const issues = logIssues(gl.getShaderInfoLog(s), packFile)
    gl.deleteShader(s)
    return { s: null, issues: issues.length ? issues : [{ level: 'error', file: packFile || 'engine', message: 'did not compile' }] }
  }

  /** Compiles and links (cached by source, like ProgramCache on the projector). */
  _prog(vsSrc, fsSrc, packFile) {
    const key = vsSrc.length + ':' + fsSrc.length + ':' + hash(vsSrc + '\u0000' + fsSrc)
    const c = this.progCache.get(key)
    if (c) return c
    const gl = this.gl
    const v = this._shader(gl.VERTEX_SHADER, vsSrc, packFile)
    const f = this._shader(gl.FRAGMENT_SHADER, fsSrc, packFile)
    let r
    if (!v.s || !f.s) r = { prog: null, issues: [...v.issues, ...f.issues] }
    else {
      const p = gl.createProgram()
      gl.attachShader(p, v.s); gl.attachShader(p, f.s)
      gl.linkProgram(p)
      gl.deleteShader(v.s); gl.deleteShader(f.s)
      if (gl.getProgramParameter(p, gl.LINK_STATUS)) r = { prog: p, issues: [], locs: new Map() }
      else { r = { prog: null, issues: [{ level: 'error', file: packFile || 'engine', message: 'link: ' + gl.getProgramInfoLog(p) }] }; gl.deleteProgram(p) }
    }
    if (this.progCache.size > 64) this.progCache.clear()
    this.progCache.set(key, r)
    return r
  }

  _loc(p, n) {
    let r = this._locs || (this._locs = new Map())
    let m = r.get(p)
    if (!m) r.set(p, m = new Map())
    if (!m.has(n)) m.set(n, this.gl.getUniformLocation(p, n))
    return m.get(n)
  }

  /**
   * Loads a pack: {files: {name: text | Uint8Array | ImageBitmap}}. Returns {ok, issues, m}.
   * The previous mood stays drawn when this one does not build.
   */
  async load(files) {
    const gl = this.gl
    const lint = lintPack(files)
    const issues = [...lint.issues]
    const m = lint.m
    if (!m || issues.some(i => i.level === 'error')) return { ok: false, issues, m }
    const t0 = performance.now()
    const vsFull = assemble('VS_FULL')
    const mp = { m, bg: null, raw: null, sprite: null, atlas: null, frameAspect: 1, behind: typeof files['sprites.glsl'] === 'string' && BEHIND.test(files['sprites.glsl']) }
    const prog = (vs, fs, file) => { const r = this._prog(vs, fs, file); issues.push(...r.issues); return r.prog }
    if (files['raw.glsl']) mp.raw = prog(vsFull, assemble('RAW', m, files['raw.glsl']), 'raw.glsl')
    else if (files['bg.glsl']) mp.bg = prog(vsFull, assemble('BG', m, files['bg.glsl']), 'bg.glsl')
    const sp = files['sprites.glsl']
    if (sp) {
      const an = m.sprites?.atlas
      const img = an ? await toBitmap(files[an], an) : null
      mp.sprite = prog(assemble('VS_SPRITE', m, sp, !!img), assemble('SPRITE', m, sp, !!img), 'sprites.glsl')
      if (img) {
        mp.frameAspect = (img.width / m.sprites.cols) / (img.height / m.sprites.rows)
        mp.atlas = gl.createTexture()
        gl.bindTexture(gl.TEXTURE_2D, mp.atlas)
        gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false)
        gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false)
        gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, img)
        gl.generateMipmap(gl.TEXTURE_2D)
        this._tex(gl.LINEAR_MIPMAP_LINEAR, gl.CLAMP_TO_EDGE)
      }
    }
    const ok = !issues.some(i => i.level === 'error') && !!(mp.bg || mp.raw || mp.sprite)
    if (ok) {
      if (this.mp?.atlas && this.mp.atlas !== mp.atlas) gl.deleteTexture(this.mp.atlas)
      this.mp = mp
    } else if (mp.atlas) gl.deleteTexture(mp.atlas)
    return { ok, issues, m, compileMs: Math.round(performance.now() - t0) }
  }

  _fbo(name, w, h) {
    const gl = this.gl
    let f = this.fbos[name]
    if (f && f.w === w && f.h === h) return f
    if (!f) { f = this.fbos[name] = { fbo: gl.createFramebuffer(), tex: gl.createTexture(), w: 0, h: 0 } }
    gl.bindTexture(gl.TEXTURE_2D, f.tex)
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, w, h, 0, gl.RGBA, gl.UNSIGNED_BYTE, null)
    this._tex(gl.LINEAR, gl.CLAMP_TO_EDGE)
    gl.bindFramebuffer(gl.FRAMEBUFFER, f.fbo)
    gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, f.tex, 0)
    gl.viewport(0, 0, w, h)
    gl.clearColor(0, 0, 0, 1)
    gl.clear(gl.COLOR_BUFFER_BIT)
    f.w = w; f.h = h
    return f
  }

  _bind(f) { const gl = this.gl; gl.bindFramebuffer(gl.FRAMEBUFFER, f ? f.fbo : null); gl.viewport(0, 0, f ? f.w : this.canvas.width, f ? f.h : this.canvas.height) }

  /**
   * One frame into the canvas (or a [vx, vy, vw, vh] part of it).
   * f = {t, seed, params, x0, span, total, alpha, bgScale, viewport}
   */
  draw(f) {
    const mp = this.mp
    if (!mp) return 0
    const gl = this.gl
    const m = mp.m
    const look = m.look
    const [vx, vy, w, h] = f.viewport || [0, 0, this.canvas.width, this.canvas.height]
    if (w <= 0 || h <= 0) return 0
    gl.disable(gl.DEPTH_TEST); gl.disable(gl.BLEND); gl.disable(gl.SCISSOR_TEST)
    gl.bindVertexArray(this.vao)
    const bgProg = mp.raw || mp.bg
    const scale = Math.min(1, Math.max(0.2, m.scale ?? f.bgScale ?? BG_SCALE))
    const full = scale >= 0.999
    const sceneDirect = bgProg && full && !mp.raw && !mp.behind
    // With nothing drawn over it, a background in its own buffer goes to the look from there (MoodRenderer).
    const bgOnly = bgProg && !mp.sprite && !sceneDirect
    const scene = bgOnly ? null : this._fbo('scene', w, h)
    let picture = scene?.tex, back = null
    // raw.glsl feedback: each wall keeps its own previous frame (as each projector does).
    const wk = mp.raw ? 'w' + (f.x0 ?? 0) + '/' : ''
    if (bgProg) {
      const bw = full ? w : Math.max(1, Math.floor(w * scale)), bh = full ? h : Math.max(1, Math.floor(h * scale))
      let target
      const front = mp.raw ? (this.bgFront[wk] = 1 - (this.bgFront[wk] || 0)) : 0
      if (sceneDirect) target = scene
      else target = this._fbo('bg' + wk + front, bw, bh)
      this._bind(target)
      gl.useProgram(bgProg)
      this._common(mp, bgProg, f, bw, bh)
      if (mp.raw) {
        gl.activeTexture(gl.TEXTURE2)
        gl.bindTexture(gl.TEXTURE_2D, this._fbo('bg' + wk + (1 - front), bw, bh).tex)
        gl.uniform1i(this._loc(bgProg, 'u_prev'), 2)
        this._bind(target)
      }
      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4)
      if (!sceneDirect) back = target.tex
      if (bgOnly) picture = target.tex
      else if (!sceneDirect) {
        this._bind(scene)
        gl.useProgram(this.copy)
        gl.activeTexture(gl.TEXTURE0)
        gl.bindTexture(gl.TEXTURE_2D, target.tex)
        gl.uniform1i(this._loc(this.copy, 'u_src'), 0)
        gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4)
      }
    } else {
      this._bind(scene)
      gl.clearColor(0, 0, 0, 1)
      gl.clear(gl.COLOR_BUFFER_BIT)
    }
    let n = 0
    if (mp.sprite) {
      const sp = m.sprites
      n = sp?.count ?? 32
      gl.enable(gl.BLEND)
      if (sp?.blend === 'alpha') gl.blendFunc(gl.ONE, gl.ONE_MINUS_SRC_ALPHA); else gl.blendFunc(gl.ONE, gl.ONE)
      gl.useProgram(mp.sprite)
      this._common(mp, mp.sprite, f, w, h)
      gl.uniform1f(this._loc(mp.sprite, 'u_count'), n)
      if (mp.atlas) {
        gl.activeTexture(gl.TEXTURE1)
        gl.bindTexture(gl.TEXTURE_2D, mp.atlas)
        gl.uniform1i(this._loc(mp.sprite, 'u_atlas'), 1)
      }
      if (mp.behind) {
        // What the sprites show through them: the background in its own buffer (texture unit 4).
        gl.activeTexture(gl.TEXTURE4)
        gl.bindTexture(gl.TEXTURE_2D, back)
        gl.uniform1i(this._loc(mp.sprite, 'u_back'), 4)
      }
      gl.uniform3f(this._loc(mp.sprite, 'u_grid'), sp?.cols ?? 1, sp?.rows ?? 1, mp.atlas ? mp.frameAspect : 1)
      gl.drawArraysInstanced(gl.TRIANGLE_STRIP, 0, 4, n)
      gl.disable(gl.BLEND)
    }
    const bloomK = !look.off && this.bloomOn && look.bloom > 0.001 ? look.bloom : 0
    let bloomA = null
    if (bloomK > 0) {
      const sw = Math.max(1, Math.floor(w / 8)), sh = Math.max(1, Math.floor(h / 8))
      bloomA = this._fbo('bloomA', sw, sh)
      const bloomB = this._fbo('bloomB', sw, sh)
      this._bind(bloomA)
      gl.useProgram(this.bright)
      gl.activeTexture(gl.TEXTURE0)
      gl.bindTexture(gl.TEXTURE_2D, picture)
      gl.uniform1i(this._loc(this.bright, 'u_src'), 0)
      gl.uniform2f(this._loc(this.bright, 'u_texel'), 2 / w, 2 / h)
      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4)
      gl.useProgram(this.blur)
      gl.uniform1i(this._loc(this.blur, 'u_src'), 0)
      this._bind(bloomB)
      gl.bindTexture(gl.TEXTURE_2D, bloomA.tex)
      gl.uniform2f(this._loc(this.blur, 'u_dir'), 1 / sw, 0)
      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4)
      this._bind(bloomA)
      gl.bindTexture(gl.TEXTURE_2D, bloomB.tex)
      gl.uniform2f(this._loc(this.blur, 'u_dir'), 0, 1 / sh)
      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4)
    }
    gl.bindFramebuffer(gl.FRAMEBUFFER, null)
    gl.viewport(vx, vy, w, h)
    gl.useProgram(this.final)
    gl.activeTexture(gl.TEXTURE0)
    gl.bindTexture(gl.TEXTURE_2D, picture)
    gl.uniform1i(this._loc(this.final, 'u_src'), 0)
    gl.activeTexture(gl.TEXTURE1)
    gl.bindTexture(gl.TEXTURE_2D, bloomA ? bloomA.tex : picture)
    gl.uniform1i(this._loc(this.final, 'u_bloom'), 1)
    gl.uniform1f(this._loc(this.final, 'u_bloom_k'), bloomK)
    gl.uniform1f(this._loc(this.final, 'u_alpha'), Math.min(1, Math.max(0, f.alpha ?? 1)))
    const g = this._grade(look.grade)
    gl.uniform1i(this._loc(this.final, 'u_look_on'), look.off ? 0 : 1)
    // The look's smooth part is a table on texture unit 3 (look.glsl).
    const max = lookMax(g.sat, bloomK)
    gl.activeTexture(gl.TEXTURE3)
    gl.bindTexture(gl.TEXTURE_3D, this._lut(look.grade, g, look.exposure, max))
    gl.uniform1i(this._loc(this.final, 'u_look_lut'), 3)
    gl.uniform3fv(this._loc(this.final, 'u_look_at'), lookAt(max))
    gl.uniform4f(this._loc(this.final, 'u_look_black'), ...lookBlack(g.shadow, look.exposure, g.black), g.sat)
    gl.uniform2f(this._loc(this.final, 'u_look_dither'), 0.7548776662 * w, 0.56984029 * h)
    // Pixels that end black are answered at once (look.glsl). `lookCut = false` (tests) does all the work for every pixel.
    gl.uniform1f(this._loc(this.final, 'u_look_cut'), this.lookCut === false ? -1 : lookCut(g.shadow, g.high, g.sat, look.exposure, g.black))
    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4)
    gl.bindVertexArray(null)
    gl.activeTexture(gl.TEXTURE0)
    return n
  }

  _grade(name) { const G = shared.grades; return G[name] || G.neutral }

  /** The look's table for a grade at an exposure, for colours up to max: made once, the last few kept (MoodRenderer.lut). */
  _lut(name, g, exposure, max) {
    const gl = this.gl
    const key = `${name}|${exposure}|${max}`
    let t = this.luts.get(key)
    if (t) { this.luts.delete(key); this.luts.set(key, t); return t }
    if (this.luts.size >= LUTS) { const [old, tex] = this.luts.entries().next().value; gl.deleteTexture(tex); this.luts.delete(old) }
    t = gl.createTexture()
    gl.bindTexture(gl.TEXTURE_3D, t)
    gl.pixelStorei(gl.UNPACK_ALIGNMENT, 1)
    gl.texImage3D(gl.TEXTURE_3D, 0, gl.RGBA8, LUT_N, LUT_N, LUT_N, 0, gl.RGBA, gl.UNSIGNED_BYTE, lookLut(g.shadow, g.high, exposure, g.black, max))
    for (const p of [gl.TEXTURE_MIN_FILTER, gl.TEXTURE_MAG_FILTER]) gl.texParameteri(gl.TEXTURE_3D, p, gl.LINEAR)
    for (const p of [gl.TEXTURE_WRAP_S, gl.TEXTURE_WRAP_T, gl.TEXTURE_WRAP_R]) gl.texParameteri(gl.TEXTURE_3D, p, gl.CLAMP_TO_EDGE)
    this.luts.set(key, t)
    return t
  }

  _common(mp, p, f, rw, rh) {
    const gl = this.gl
    gl.uniform2f(this._loc(p, 'u_res'), rw, rh)
    gl.uniform1f(this._loc(p, 'u_time'), (f.t ?? 0) % WRAP_S)
    gl.uniform3f(this._loc(p, 'u_place'), f.x0 ?? 0, f.span ?? 1, f.total ?? 1)
    gl.uniform1f(this._loc(p, 'u_seed'), ((Number(f.seed ?? 7) % 1000) + 1000) % 1000)
    gl.activeTexture(gl.TEXTURE0)
    gl.bindTexture(gl.TEXTURE_2D, this.noise)
    gl.uniform1i(this._loc(p, 'u_noise'), 0)
    const pal = this._grade(mp.m.look.grade).pal
    if (pal?.length === 4) gl.uniform3fv(this._loc(p, 'u_pal'), pal.flat())
    const params = f.params || defaults(mp.m)
    mp.m.settings.forEach((s, i) => {
      const k = params[i] >= 0 && params[i] < s.options.length ? params[i] : s.default
      gl.uniform1f(this._loc(p, 's_' + s.key), settingValue(s, k))
    })
  }

  /** GPU time of one frame (ms), averaged over [frames]: a rough cost on this computer. */
  measure(f, frames = 20) {
    const gl = this.gl
    const px = new Uint8Array(4)
    this.draw(f); gl.readPixels(0, 0, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, px)
    const t0 = performance.now()
    for (let i = 0; i < frames; i++) this.draw({ ...f, t: (f.t ?? 0) + i / 20 })
    gl.readPixels(0, 0, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, px)
    return (performance.now() - t0) / frames
  }

  dispose() {
    const gl = this.gl
    for (const r of this.progCache.values()) if (r.prog) gl.deleteProgram(r.prog)
    for (const f of Object.values(this.fbos)) { gl.deleteFramebuffer(f.fbo); gl.deleteTexture(f.tex) }
    this.progCache.clear(); this.fbos = {}
    gl.getExtension('WEBGL_lose_context')?.loseContext()
  }
}

function hash(s) { let h = 2166136261; for (let i = 0; i < s.length; i++) { h ^= s.charCodeAt(i); h = Math.imul(h, 16777619) } return (h >>> 0).toString(36) }

const MIME = { png: 'image/png', webp: 'image/webp', jpg: 'image/jpeg', jpeg: 'image/jpeg', ogg: 'audio/ogg', opus: 'audio/ogg', mp3: 'audio/mpeg', m4a: 'audio/mp4', wav: 'audio/wav' }
export const mimeOf = n => MIME[n.split('.').pop().toLowerCase()] || 'application/octet-stream'
export const isText = n => /\.(json|glsl|md|txt)$/i.test(n)

async function toBitmap(v, name) {
  if (!v) return null
  if (typeof ImageBitmap !== 'undefined' && v instanceof ImageBitmap) return v
  const blob = v instanceof Blob ? v : new Blob([v], { type: mimeOf(name) })
  try { return await createImageBitmap(blob, { premultiplyAlpha: 'none', colorSpaceConversion: 'none' }) } catch (e) { return null }
}

/** Where wall [i] of [n] sits in the world strip (what SceneView gives each projector). */
export const place = (i, n) => ({ x0: i, span: 1, total: n })
