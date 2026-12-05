// Polyorama Studio: the workspace (content packs v5). One mood being made: its files, the preview
// settings, compile results, versions, and the hooks the AI tools use (agent.js STUDIO_TOOLS).
// The UI (studio.js) listens to `change` and redraws; nothing here knows about the DOM layout.

import { loadEngine, MoodGL, lintPack, parseManifest, title, place, isText } from './engine.js'
import { packFromExample, Projector } from './pack.js'

const DRAFT_DB = 'polyorama-studio'

/** Tiny IndexedDB key/value (drafts survive a reload; binaries included). */
function idb() {
  return new Promise((res, rej) => {
    const r = indexedDB.open(DRAFT_DB, 1)
    r.onupgradeneeded = () => r.result.createObjectStore('kv')
    r.onsuccess = () => res(r.result)
    r.onerror = () => rej(r.error)
  })
}
async function kv(op, key, val) {
  try {
    const db = await idb()
    return await new Promise((res, rej) => {
      const tx = db.transaction('kv', op === 'get' ? 'readonly' : 'readwrite')
      const st = tx.objectStore('kv')
      const q = op === 'get' ? st.get(key) : op === 'del' ? st.delete(key) : st.put(val, key)
      q.onsuccess = () => res(q.result)
      q.onerror = () => rej(q.error)
    })
  } catch (e) { return undefined }
}

const sameText = (a, b) => {
  const ka = Object.keys(a), kb = Object.keys(b)
  if (ka.length !== kb.length) return false
  return ka.every(k => k in b && (typeof a[k] === 'string' ? a[k] === b[k] : a[k] === b[k] || a[k]?.length === b[k]?.length))
}

export class Workspace extends EventTarget {
  constructor() {
    super()
    this.files = {}
    this.walls = 3
    this.panel = '1280x720'
    this.lang = (navigator.language || 'en').toLowerCase().startsWith('ro') ? 'ro' : 'en'
    this.projector = null
    this.info = null           // GET /api/moods (null in the dev server without a projector)
    this.needLogin = false
    this.params = {}           // setting key -> option index (the stage's knobs)
    this.result = { ok: false, issues: [], m: null }
    this.versions = []
    this.vi = -1
    this.cards = []
    this.seed = 7
    this.check = null          // the projector's last verdict
    this.rev = 0
    this._compiling = null
    this._dirty = false
    this.live = null           // the projector session followed live: {id, label, by, rev, closed, error}
    this.by = 'studio-' + Math.random().toString(36).slice(2, 8) // who we are in its events (ours are skipped)
    this._synced = {}          // the session's files as last seen (what differs gets pushed)
    this._liveQ = Promise.resolve()
    this._liveSettings = null  // session settings (values) to apply once the manifest is compiled
  }

  async init() {
    this.engine = await loadEngine()
    const p = new Projector('')
    try {
      const info = await p.info()
      if (!info || info.ok === false) throw new Error(info?.error || 'no projector')
      this.info = info
      this.projector = p
      if (this.info?.panel) this.panel = this.info.panel
    } catch (e) {
      if (e.status === 401) { this.projector = p; this.needLogin = true }
      else this.projector = null // dev server / file: no projector
    }
    const saved = await kv('get', 'draft')
    if (saved?.files && Object.keys(saved.files).length) { this.files = saved.files; this.params = saved.params || {}; this.walls = saved.walls || this.walls }
    return this
  }

  emit(what = 'change') { this.rev++; this.dispatchEvent(new Event(what)) }

  get m() { return this.result.m }
  get id() { return this.m?.id || this._manifestId() }
  get name() { return this.m ? title(this.m, this.lang) : (this.id || 'Untitled mood') }
  get empty() { return !Object.keys(this.files).length }
  _manifestId() { try { return JSON.parse(this.files['mood.json']).id } catch (e) { return null } }

  // ---- files ----------------------------------------------------------------------------------

  setFile(name, v) { this.files = { ...this.files, [name]: v }; this._changed() }
  deleteFile(name) { const f = { ...this.files }; delete f[name]; this.files = f; this._changed() }
  replace(files, label) {
    this.unfollow()
    this.files = { ...files }
    this.params = {}
    this.check = null
    this.cards = []
    this.versions = []
    this.vi = -1
    this._changed()
    this.snapshot(label || 'Start')
  }
  clear() { this.unfollow(); this.files = {}; this.versions = []; this.vi = -1; this.cards = []; this.check = null; this.result = { ok: false, issues: [], m: null }; kv('del', 'draft'); this.emit() }

  /** A binary asset from a tool, credited in mood.json. */
  addFile(name, bytes, credit) {
    this.files = { ...this.files, [name]: bytes }
    if (credit) this._editManifest(o => { o.credits = [...(Array.isArray(o.credits) ? o.credits : []).filter(c => c.file !== name), credit] })
    this._changed()
  }

  card(c) { this.cards = [...this.cards, { ...c, at: Date.now() }]; this.dispatchEvent(new CustomEvent('card', { detail: c })) }

  _editManifest(fn) {
    let o
    try { o = JSON.parse(this.files['mood.json']) } catch (e) { return false }
    fn(o)
    this.files = { ...this.files, 'mood.json': JSON.stringify(o, null, 2) + '\n' }
    return true
  }

  _changed() {
    this._dirty = true
    this.check = null
    clearTimeout(this._saveT)
    this._saveT = setTimeout(() => kv('put', 'draft', { files: this.files, params: this.params, walls: this.walls }), 400)
    if (this.live && !this.live.closed) { clearTimeout(this._pushT); this._pushT = setTimeout(() => this._push(), 300) }
    this.emit()
  }

  // ---- compile --------------------------------------------------------------------------------

  /** Lint + compile into the stage's renderer. Serialised; returns {ok, issues, m}. */
  async compile() {
    while (this._compiling) await this._compiling
    if (!this._dirty && this.result.m) return this.result
    this._dirty = false
    this._compiling = (async () => {
      if (!this.gl) { this.result = lintPack(this.files); return }
      const r = await this.gl.load(this.files)
      if (!r.ok && r.m === null) { const l = lintPack(this.files); r.m = l.m }
      this.result = r
      // Keep the preview knobs valid for the (new) settings.
      const ps = {}
      for (const s of r.m?.settings || []) ps[s.key] = this.params[s.key] != null && this.params[s.key] < s.options.length ? this.params[s.key] : s.default
      for (const s of r.m && this._liveSettings ? r.m.settings : []) { const i = s.options.indexOf(String(this._liveSettings[s.key])); if (i >= 0) ps[s.key] = i }
      if (r.m) this._liveSettings = null
      this.params = ps
    })()
    try { await this._compiling } finally { this._compiling = null }
    this.emit('compiled')
    return this.result
  }

  /** The renderer that draws the stage (set by the Stage once it has a canvas). */
  attach(gl) { this.gl = gl; this._dirty = true; return this.compile() }

  // ---- knobs ----------------------------------------------------------------------------------

  paramArray(m = this.m, over = null) {
    return (m?.settings || []).map(s => {
      if (over && over[s.key] != null) { const i = s.options.indexOf(String(over[s.key])); if (i >= 0) return i }
      return this.params[s.key] ?? s.default
    })
  }
  knobValues() { const o = {}; for (const s of this.m?.settings || []) o[s.key] = s.options[this.params[s.key] ?? s.default]; return o }
  setParam(key, idx) { this.params = { ...this.params, [key]: idx }; kv('put', 'draft', { files: this.files, params: this.params, walls: this.walls }); this._pushSettings(); this.emit() }

  /** AI/knob panel: preview settings and/or the look (written into mood.json). */
  setKnobs(settings = {}, look) {
    for (const [k, v] of Object.entries(settings)) {
      const s = this.m?.settings.find(x => x.key === k)
      const i = s ? s.options.indexOf(String(v)) : -1
      if (i >= 0) this.params = { ...this.params, [k]: i }
    }
    if (Object.keys(settings).length) this._pushSettings()
    if (look && Object.keys(look).length) {
      this._editManifest(o => { o.look = { ...(o.look && typeof o.look === 'object' ? o.look : {}), ...look } })
      this._changed()
    } else this.emit()
  }

  setWalls(n) { this.walls = Math.min(6, Math.max(1, n | 0)); this.emit() }

  // ---- rendering for the AI -------------------------------------------------------------------

  /**
   * A contact sheet: rows = times, columns = walls side by side (with a dark seam), each wall
   * [w] px wide. Rendered with a separate renderer so the stage keeps playing. A JPEG data URL;
   * with [numbers], `{url, numbers, advice}`: the same picture measured ([sheetNumbers]).
   */
  async sheet({ times = [5, 60, 600], walls, settings, w = 384, numbers = false } = {}) {
    const n = Math.min(6, Math.max(1, walls || this.walls))
    const h = Math.round(w * 9 / 16)
    if (!this._sheetCanvas) { this._sheetCanvas = document.createElement('canvas'); this._sheetGL = new MoodGL(this._sheetCanvas) }
    const cv = this._sheetCanvas
    cv.width = w * n; cv.height = h
    const r = await this._sheetGL.load(this.files)
    if (!r.ok) throw new Error(r.issues.filter(i => i.level === 'error').map(i => `${i.file}${i.line ? ':' + i.line : ''} ${i.message}`).join('; ') || 'does not compile')
    const gap = 4, pad = 18
    const out = document.createElement('canvas')
    out.width = w * n + gap * (n - 1)
    out.height = times.length * (h + pad)
    const g = out.getContext('2d')
    g.fillStyle = '#000'; g.fillRect(0, 0, out.width, out.height)
    g.font = '12px system-ui, sans-serif'
    const params = this.paramArray(r.m, settings)
    const rows = []
    // Small copies to measure: the picture at each moment, and the first one a second later (does it move?).
    const mw = MEASURE_W * n, mh = MEASURE_H
    const small = numbers ? Object.assign(document.createElement('canvas'), { width: mw, height: mh }).getContext('2d', { willReadFrequently: true }) : null
    const grab = () => { small.drawImage(cv, 0, 0, w * n, h, 0, 0, mw, mh); return small.getImageData(0, 0, mw, mh).data }
    times.forEach((t, row) => {
      for (let i = 0; i < n; i++) this._sheetGL.draw({ t, seed: this.seed, params, ...place(i, n), viewport: [i * w, 0, w, h] })
      for (let i = 0; i < n; i++) g.drawImage(cv, i * w, 0, w, h, i * (w + gap), row * (h + pad) + pad, w, h)
      if (small) rows.push({ t, px: grab() })
      g.fillStyle = '#8a8a92'
      g.fillText(`t = ${t}s`, 4, row * (h + pad) + 13)
    })
    const url = out.toDataURL('image/jpeg', 0.85)
    if (!numbers) return url
    for (let i = 0; i < n; i++) this._sheetGL.draw({ t: times[0] + 1, seed: this.seed, params, ...place(i, n), viewport: [i * w, 0, w, h] })
    return { url, ...sheetNumbers(rows, grab(), n) }
  }

  /** A rough frame cost in this browser (ms at 1280x720, one wall). */
  localCost() {
    if (!this._sheetGL) return null
    const cv = this._sheetCanvas
    cv.width = 1280; cv.height = 720
    return Math.round(this._sheetGL.measure({ t: 30, seed: this.seed, params: this.paramArray(), ...place(0, 1) }, 12) * 10) / 10
  }

  example(id) { return packFromExample(id) }

  // ---- the projector --------------------------------------------------------------------------

  async projectorCheck() {
    if (!this.projector) return null
    this.check = { pending: true }
    this.emit()
    try { this.check = await this.projector.check(this.files, true) } catch (e) { this.check = { ok: false, error: e.message } }
    this.emit()
    return this.check
  }

  // ---- following a projector session ---------------------------------------------------------
  // An outside agent (MCP) works on a session kept on the projector. The Studio opens it and
  // follows it live: each `mood_session` event names the one file that changed, and only that file
  // is fetched. Edits made here (chat, code, knobs, undo) go back to the session, so the agent
  // reads what the user sees. Last write wins; everything runs in one queue, in order.

  async follow(id) {
    const p = this.projector
    if (!p || this.needLogin) throw new Error('Open the Studio from a projector (signed in) to follow a session.')
    const meta = await p.sessionInfo(id)
    const files = await this._fetchAll(id, meta)
    this.replace(files, 'Session ' + meta.label)
    this.live = { id, label: meta.label, by: meta.by, rev: meta.rev, closed: false, error: null }
    this._synced = { ...files }
    this._liveSettings = meta.settings || null
    this._dirty = true
    this.watch()
    this.emit()
    this.compile()
    return this.live
  }

  unfollow() {
    if (!this.live) return
    clearTimeout(this._pushT)
    this.live = null
    this._synced = {}
    this.emit()
  }

  /** Listen to session events (also used by the Start screen's list). Dispatches `session`. */
  watch() {
    if (this._unwatch || !this.projector || this.needLogin) return
    this._unwatch = this.projector.events(e => this.onSessionEvent(e), () => this._run(() => this._resync()))
  }

  onSessionEvent(e) {
    this.dispatchEvent(new CustomEvent('session', { detail: e }))
    const L = this.live
    if (!L || e.id !== L.id || e.by === this.by) return
    this._run(async () => {
      if (this.live !== L) return // (no rev check: our own push may have moved rev past a change still queued here)
      if (e.op === 'close') { L.closed = true; this.emit(); return }
      if (e.op === 'settings') this._liveSettings = e.settings
      else if (e.op === 'put' && e.file) {
        let v
        try { v = await this.projector.sessionFile(L.id, e.file) } catch (x) { if (x.status !== 404) throw x; return } // deleted since
        if (this.live !== L) return
        this._synced[e.file] = v
        this.files = { ...this.files, [e.file]: v }
      } else if (e.op === 'delete' && e.file) {
        delete this._synced[e.file]
        const f = { ...this.files }; delete f[e.file]; this.files = f
      }
      L.rev = Math.max(L.rev, e.rev)
      this._remote(e)
    })
  }

  /** A change from outside: recompile, tell the UI, and make a version once the burst settles. */
  _remote(e) {
    this._changed()
    this.compile()
    this.dispatchEvent(new CustomEvent('remote', { detail: e }))
    clearTimeout(this._snapT)
    this._snapT = setTimeout(() => this.snapshot(`${e.by}: ${e.file || 'knobs'}`), 1500)
  }

  _run(fn) {
    this._liveQ = this._liveQ.then(fn).catch(x => {
      if (!this.live) return
      if (x.status === 404) this.live.closed = true
      this.live.error = x.message
      this.emit()
    })
    return this._liveQ
  }

  async _fetchAll(id, meta) {
    const files = {}
    await Promise.all(meta.files.map(async f => { files[f.name] = await this.projector.sessionFile(id, f.name) }))
    return files
  }

  /** After a reconnect events may be missing: reload everything if the session moved on. */
  async _resync() {
    const L = this.live
    if (!L || L.closed) return
    const meta = await this.projector.sessionInfo(L.id)
    if (meta.rev === L.rev) return
    const files = await this._fetchAll(L.id, meta)
    if (this.live !== L) return
    this.files = files
    this._synced = { ...files }
    this._liveSettings = meta.settings || null
    L.rev = meta.rev
    this._remote({ id: L.id, by: meta.by, op: 'resync', rev: meta.rev })
  }

  /** Sends what differs from the session (our edits). */
  _push() {
    return this._run(async () => {
      const L = this.live
      if (!L || L.closed) return
      const s = this._synced
      const ops = Object.entries(this.files).filter(([n, v]) => s[n] !== v)
      for (const n of Object.keys(s)) if (!(n in this.files)) ops.push([n, null])
      for (const [n, v] of ops) {
        const meta = await this.projector.sessionPut(L.id, n, v, this.by)
        if (v === null) delete s[n]; else s[n] = v
        L.rev = Math.max(L.rev, meta.rev)
      }
      if (ops.length && L.error) { L.error = null; this.emit() }
    })
  }

  _pushSettings() {
    const L = this.live
    if (!L || L.closed) return
    const v = this.knobValues()
    this._run(async () => { const meta = await this.projector.sessionSettings(L.id, v, this.by); L.rev = Math.max(L.rev, meta.rev) })
  }

  // ---- versions -------------------------------------------------------------------------------

  snapshot(label) {
    const cur = this.versions[this.vi]
    if (cur && sameText(cur.files, this.files)) return
    this.versions = [...this.versions.slice(0, this.vi + 1), { label, at: Date.now(), files: { ...this.files }, params: { ...this.params } }].slice(-60)
    this.vi = this.versions.length - 1
    this.emit()
  }
  restore(i) {
    const v = this.versions[i]
    if (!v) return
    this.files = { ...v.files }
    this.params = { ...v.params }
    this.vi = i
    this._changed()
    this.compile()
  }
  undo() { if (this.vi > 0) this.restore(this.vi - 1) }
  redo() { if (this.vi < this.versions.length - 1) this.restore(this.vi + 1) }

  textFiles() { return Object.keys(this.files).filter(isText).sort(fileOrder) }
  binaryFiles() { return Object.keys(this.files).filter(n => !isText(n)).sort() }
}

const ORDER = ['mood.json', 'bg.glsl', 'sprites.glsl', 'raw.glsl']
const fileOrder = (a, b) => ((ORDER.indexOf(a) + 1 || 99) - (ORDER.indexOf(b) + 1 || 99)) || a.localeCompare(b)

/** A starting pack for "blank" (the AI fills it in, or the user writes it). */
export function blankPack(id = 'my-mood') {
  return {
    'mood.json': JSON.stringify({ id, engine: 1, name: { en: 'My mood' }, row: 'calm', fps: 20, look: { grade: 'moonlight', bloom: 0.4, exposure: 'dim' }, settings: [] }, null, 2) + '\n',
    'bg.glsl': '// A slow, dark gradient that flows across every wall.\nvec3 bg(vec2 uv, vec2 p, vec2 w, float t) {\n    float n = fbm(w * 1.2 + vec2(t * 0.01, 0.0));\n    return pal(n) * 0.08 * frame(uv, 0.0001);\n}\n',
  }
}

export { parseManifest }

// ---- A render in numbers ---------------------------------------------------------------------------
// What a contact sheet shows, measured (plan studio-inputs v1, A6): a model that cannot see pictures
// works from these, and one that can gets a second opinion that does not depend on its eyes. Plain
// code says what plain code can decide: too dark to see, too bright for a dark room, blown out,
// an empty wall, nothing moving.

/** One wall of the copy a render is measured on, in pixels. */
const MEASURE_W = 96, MEASURE_H = 54

const HUES = [[15, 'red'], [45, 'orange'], [70, 'yellow'], [160, 'green'], [200, 'cyan'], [255, 'blue'], [290, 'violet'], [345, 'magenta'], [361, 'red']]

/** One picture (RGBA bytes, [n] walls side by side): its light, how much is black or blown out, its colours, each wall's light. */
function pictureNumbers(px, n) {
  const count = px.length / 4, perWall = count / n
  let sum = 0, black = 0, bright = 0, lit = 0
  const wallSum = new Array(n).fill(0), hue = {}
  const cols = MEASURE_W * n, wallCols = MEASURE_W
  for (let i = 0, p = 0; i < px.length; i += 4, p++) {
    const r = px[i] / 255, g = px[i + 1] / 255, b = px[i + 2] / 255
    const l = 0.2126 * r + 0.7152 * g + 0.0722 * b
    sum += l
    wallSum[Math.min(n - 1, Math.floor((p % cols) / wallCols))] += l
    if (l < 0.04) { black++; continue }
    if (l > 0.8) bright++
    const mx = Math.max(r, g, b), mn = Math.min(r, g, b), d = mx - mn
    let name = 'white'
    if (mx > 0 && d / mx >= 0.18) {
      let h = mx === r ? ((g - b) / d) % 6 : mx === g ? (b - r) / d + 2 : (r - g) / d + 4
      h = (h * 60 + 360) % 360
      name = HUES.find(([to]) => h < to)[1]
    }
    hue[name] = (hue[name] || 0) + mx
    lit += mx
  }
  const r2 = x => Math.round(x * 100) / 100
  return {
    light: r2(sum / count), black: r2(black / count), blown_out: r2(bright / count),
    // By light, not by area: a few bright accents on a dark wall are what a mood is made of, so they are named too.
    colours: Object.entries(hue).map(([k, v]) => [k, v / (lit || 1)]).filter(([, v]) => v >= 0.03).sort((a, b) => b[1] - a[1]).slice(0, 4).map(([k, v]) => `${k} ${Math.round(v * 100)}%`),
    walls: wallSum.map(v => r2(v / perWall)),
  }
}

/** Mean difference of two pictures' light, 0..1. */
function difference(a, b) {
  let d = 0
  for (let i = 0; i < a.length; i += 4) d += Math.abs((0.2126 * a[i] + 0.7152 * a[i + 1] + 0.0722 * a[i + 2]) - (0.2126 * b[i] + 0.7152 * b[i + 1] + 0.0722 * b[i + 2])) / 255
  return d / (a.length / 4)
}

/**
 * [rows]: {t, px} per moment; [later]: the first moment one second on. Returns
 * {numbers: {moments: [{t, light, black, blown_out, colours, walls}], moves_in_1s, changes_over_time}, advice: [...]}.
 * light = mean brightness 0..1; black / blown_out = share of the picture; walls = each wall's light.
 */
export function sheetNumbers(rows, later, n) {
  const moments = rows.map(r => ({ t: r.t, ...pictureNumbers(r.px, n) }))
  const r3 = x => Math.round(x * 1000) / 1000
  const moves = r3(difference(rows[0].px, later))
  const changes = rows.length > 1 ? r3(Math.max(...rows.slice(1).map(r => difference(rows[0].px, r.px)))) : null
  const advice = []
  const first = moments[0], light = moments.reduce((s, m) => s + m.light, 0) / moments.length
  if (moments.every(m => m.light < 0.004)) advice.push('The picture is black at every moment: nothing can be seen. Check that the shader returns light (values above ~0.05) and that sprites have a size.')
  else if (light < 0.012) advice.push('Very dark: only a trace of light. A dark room wants small bright accents; raise the brightest parts to 0.6-1.0.')
  if (light > 0.35) advice.push(`Bright for a dark room (mean light ${Math.round(light * 100)}%): a full wash reads as a screen, not a place. Keep most of the wall near black.`)
  if (moments.some(m => m.blown_out > 0.06)) advice.push('Large blown-out areas (over 6% of the picture at full brightness): surfaces should stay under ~0.8; keep full brightness for small lights.')
  if (n > 1 && first.light > 0.012) {
    const empty = first.walls.map((v, i) => (v < first.light * 0.08 ? i + 1 : 0)).filter(Boolean)
    if (empty.length && empty.length < n) advice.push(`Wall ${empty.join(', ')} is almost empty while the others are lit: draw in world coordinates (w) so the whole room is used.`)
  }
  if (first.light >= 0.012 && moves < 0.0015) advice.push('Nothing moves within one second: it will look like a still picture. Add slow motion driven by t.')
  if (moves > 0.12) advice.push('It changes a lot within one second: fast motion feels like a screensaver. Slow it down.')
  if (changes !== null && first.light >= 0.012 && changes < 0.003) advice.push('It looks the same after minutes: add slow variation over time (drift, seasons of the scene) so it stays alive.')
  return { numbers: { moments, moves_in_1s: moves, changes_over_time: changes }, advice }
}
