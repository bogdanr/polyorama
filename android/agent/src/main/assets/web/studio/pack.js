// Polyorama Studio: packs (files in memory), the .polypack zip (stored, like MoodPack.zip()),
// and the client for the projector's /api/moods (works the same against `poly serve`).

import { isText, mimeOf } from './engine.js'

export const EXAMPLES = ['firefly-meadow', 'northern-lights', 'deep-sea', 'starfield', 'rainy-window', 'ink-garden']
const EX_BASE = new URL('./examples/', import.meta.url).href
const EX_FILES = ['mood.json', 'bg.glsl', 'sprites.glsl', 'raw.glsl']

/** examples/files.json: {id: [file, …]} so we don't probe for files an example doesn't have. */
const listings = {}
function listing(base) {
  return (listings[base] ??= fetch(base + 'files.json', { cache: 'no-cache' }).then(r => r.ok ? r.json() : {}).catch(() => ({})))
}

/** An example pack: {files: {name: text}} (only the files it has). */
export async function packFromExample(id, base = EX_BASE) {
  const files = {}
  const names = (await listing(base))[id] || EX_FILES
  await Promise.all(names.map(async n => {
    const r = await fetch(`${base}${id}/${n}`, { cache: 'no-cache' })
    if (r.ok) files[n] = await r.text()
  }))
  return { files }
}

export function examplesIndex(base = EX_BASE) {
  return fetch(base + 'index.json').then(r => r.json()).catch(() => EXAMPLES)
}

// ---- zip (stored) --------------------------------------------------------------------------------

const CRC = (() => { const t = new Uint32Array(256); for (let n = 0; n < 256; n++) { let c = n; for (let k = 0; k < 8; k++) c = c & 1 ? 0xEDB88320 ^ (c >>> 1) : c >>> 1; t[n] = c >>> 0 } return t })()
function crc32(b) { let c = 0xFFFFFFFF; for (let i = 0; i < b.length; i++) c = CRC[(c ^ b[i]) & 0xFF] ^ (c >>> 8); return (c ^ 0xFFFFFFFF) >>> 0 }
const enc = new TextEncoder()
const dec = new TextDecoder()
export const bytesOf = v => typeof v === 'string' ? enc.encode(v) : v instanceof Uint8Array ? v : new Uint8Array(v)

/** {name: text | Uint8Array} -> a .polypack (zip, stored). */
export function zip(files) {
  const parts = [], central = []
  let off = 0
  for (const [name, v] of Object.entries(files)) {
    const nb = enc.encode(name), data = bytesOf(v), crc = crc32(data)
    const h = new DataView(new ArrayBuffer(30))
    h.setUint32(0, 0x04034b50, true); h.setUint16(4, 20, true); h.setUint16(6, 0x0800, true); h.setUint16(8, 0, true)
    h.setUint16(10, 0, true); h.setUint16(12, 0x21, true); h.setUint32(14, crc, true)
    h.setUint32(18, data.length, true); h.setUint32(22, data.length, true); h.setUint16(26, nb.length, true); h.setUint16(28, 0, true)
    parts.push(new Uint8Array(h.buffer), nb, data)
    const c = new DataView(new ArrayBuffer(46))
    c.setUint32(0, 0x02014b50, true); c.setUint16(4, 20, true); c.setUint16(6, 20, true); c.setUint16(8, 0x0800, true); c.setUint16(10, 0, true)
    c.setUint16(12, 0, true); c.setUint16(14, 0x21, true); c.setUint32(16, crc, true); c.setUint32(20, data.length, true); c.setUint32(24, data.length, true)
    c.setUint16(28, nb.length, true); c.setUint32(42, off, true)
    central.push(new Uint8Array(c.buffer), nb)
    off += 30 + nb.length + data.length
  }
  const csize = central.reduce((s, p) => s + p.length, 0)
  const e = new DataView(new ArrayBuffer(22))
  e.setUint32(0, 0x06054b50, true); e.setUint16(8, Object.keys(files).length, true); e.setUint16(10, Object.keys(files).length, true)
  e.setUint32(12, csize, true); e.setUint32(16, off, true)
  return new Blob([...parts, ...central, new Uint8Array(e.buffer)], { type: 'application/zip' })
}

/** A .polypack (stored or deflated entries) -> {name: text | Uint8Array}. */
export async function unzip(buf) {
  const b = new Uint8Array(buf), v = new DataView(b.buffer, b.byteOffset, b.byteLength)
  let e = b.length - 22
  while (e >= 0 && v.getUint32(e, true) !== 0x06054b50) e--
  if (e < 0) throw new Error('not a zip')
  const n = v.getUint16(e + 10, true)
  let p = v.getUint32(e + 16, true)
  const files = {}
  for (let i = 0; i < n; i++) {
    const method = v.getUint16(p + 10, true), csize = v.getUint32(p + 20, true)
    const nl = v.getUint16(p + 28, true), xl = v.getUint16(p + 30, true), cl = v.getUint16(p + 32, true), lo = v.getUint32(p + 42, true)
    const name = dec.decode(b.subarray(p + 46, p + 46 + nl)).split('/').pop()
    p += 46 + nl + xl + cl
    if (!name) continue
    const start = lo + 30 + v.getUint16(lo + 26, true) + v.getUint16(lo + 28, true)
    let data = b.slice(start, start + csize)
    if (method === 8) data = new Uint8Array(await new Response(new Blob([data]).stream().pipeThrough(new DecompressionStream('deflate-raw'))).arrayBuffer())
    files[name] = isText(name) ? dec.decode(data) : data
  }
  return files
}

/** Pack -> the JSON body the projector takes: text as text, binaries as data URLs. */
export function packBody(files) {
  const out = {}
  for (const [n, v] of Object.entries(files)) {
    if (typeof v === 'string') out[n] = v
    else { let s = ''; const b = bytesOf(v); for (let i = 0; i < b.length; i += 0x8000) s += String.fromCharCode.apply(null, b.subarray(i, i + 0x8000)); out[n] = `data:${mimeOf(n)};base64,${btoa(s)}` }
  }
  return { files: out }
}

/** Files a user drops / picks -> pack entries (zip = a whole pack). */
export async function readDropped(fileList) {
  const out = {}
  for (const f of fileList) {
    const buf = await f.arrayBuffer()
    if (/\.(polypack|zip)$/i.test(f.name)) Object.assign(out, await unzip(buf))
    else out[f.name.replace(/[^A-Za-z0-9._-]/g, '-')] = isText(f.name) ? dec.decode(buf) : new Uint8Array(buf)
  }
  return out
}

// ---- the projector (or `poly serve`) -------------------------------------------------------------

function session() { try { return localStorage.getItem('polyorama.session') || '' } catch (e) { return '' } }

export class Projector {
  constructor(base = '') { this.base = base }
  headers(extra = {}) { const s = session(); return s ? { ...extra, Authorization: 'Bearer ' + s } : extra }

  async json(path, { method = 'GET', body, raw } = {}) {
    const init = { method, headers: this.headers(body !== undefined && !raw ? { 'Content-Type': 'application/json' } : {}) }
    if (body !== undefined) init.body = raw ? body : JSON.stringify(body)
    const r = await fetch(this.base + path, init)
    let data = null
    const ct = r.headers.get('content-type') || ''
    if (ct.startsWith('image/')) data = await r.blob()
    else { try { data = await r.json() } catch (e) { data = null } }
    if (r.status === 401) throw Object.assign(new Error('Sign in to the projector first (open the web UI on this address).'), { status: 401 })
    if (!r.ok && !(data && typeof data === 'object' && !(data instanceof Blob))) throw Object.assign(new Error(`${r.status} ${r.statusText}`), { status: r.status })
    return { status: r.status, data }
  }

  info() { return this.json('/api/moods').then(r => r.data) }
  check(files, measure = true) { return this.json('/api/moods/check' + (measure ? '?measure=1' : ''), { method: 'POST', body: packBody(files) }).then(r => r.data) }
  install(files) { return this.json('/api/moods/install', { method: 'POST', body: packBody(files) }).then(r => r.data) }
  trial(files, { all = true, minutes = 15, settings = {}, seed } = {}) {
    const q = new URLSearchParams({ target: all ? 'all' : 'self', ttl: String(Math.round(minutes * 60)), ...settings })
    if (seed != null) q.set('seed', String(seed))
    return this.json('/api/moods/trial?' + q, { method: 'POST', body: packBody(files) }).then(r => r.data)
  }
  stop() { return this.json('/api/moods/trial?stop=1&target=all', { method: 'POST', body: '', raw: true }).then(r => r.data) }
  frame(files, { t = 10, seed = 7, w = 960, wall = 0, walls = 1, settings = {} } = {}) {
    const q = new URLSearchParams({ t: String(t), seed: String(seed), w: String(w), wall: String(wall), walls: String(walls), ...settings })
    return this.json('/api/moods/frame?' + q, { method: 'POST', body: packBody(files) }).then(r => r.data)
  }
  shot(unit) { return this.json('/api/moods/shot' + (unit ? '?unit=' + encodeURIComponent(unit) : '')).then(r => r.data) }
  remove(id) { return this.json(`/api/moods/${id}/delete`, { method: 'POST', body: '', raw: true }).then(r => r.data) }
  async load(id) {
    const r = await fetch(`${this.base}/api/moods/${id}/pack`, { headers: this.headers() })
    if (!r.ok) throw new Error(`${id}: HTTP ${r.status}`)
    return { files: await unzip(await r.arrayBuffer()) }
  }
  /** A call to an AI/asset service through the projector (services that refuse browsers). */
  relay(req) { return fetch(this.base + '/api/moods/relay', { method: 'POST', headers: this.headers({ 'Content-Type': 'application/json' }), body: JSON.stringify(req) }) }

  // ---- the room's assistant (Settings › Connections; plan studio-inputs v1, A) ----

  /** Which AI service the room uses and whether it is ready ({provider, name, format, model, model_default, ready, host}); no secrets. Null: none here. */
  assistantInfo() { return this.json('/api/assistant').then(r => (r.status === 200 ? r.data : null)).catch(() => null) }
  /** A chat in the provider's own format: the projector adds the address and the key, and streams the answer. */
  assistantChat(body, { model, signal } = {}) {
    return fetch(this.base + '/api/assistant/chat' + (model ? '?model=' + encodeURIComponent(model) : ''), { method: 'POST', headers: this.headers({ 'Content-Type': 'application/json' }), body, signal })
  }
  /** Another call to the assistant's own host with the room's key (the image and voice tools of the same account). */
  assistantRelay(req, signal) { return fetch(this.base + '/api/assistant/relay', { method: 'POST', headers: this.headers({ 'Content-Type': 'application/json' }), body: JSON.stringify(req), signal }) }
  /** Makes a key typed in this browser the room's assistant (one tap; the key then lives on the projectors). */
  async assistantAdopt(provider, key, model, url) {
    // Each provider keeps its own model (assistant_model_<provider>).
    const set = { assistant: provider, ['assistant_model_' + provider]: model || '' }
    if (url) set.assistant_url = url
    let r = await this.json('/api/settings', { method: 'POST', body: set })
    if (r.status !== 200) throw new Error(r.data?.error || `settings: HTTP ${r.status}`)
    if (key) {
      r = await this.json('/api/connections/key', { method: 'POST', body: { service: 'assistant', key } })
      if (r.status !== 200) throw new Error(r.data?.error || `key: HTTP ${r.status}`)
    }
    return this.assistantInfo()
  }
  room() { return this.json('/api/room').then(r => r.data).catch(() => null) }

  // ---- mood sessions: a draft kept on the projector between calls (an MCP agent works on one) ----

  sessions() { return this.json('/api/moods/sessions').then(r => r.data?.sessions || []) }
  async sessionInfo(id) {
    const r = await this.json(`/api/moods/sessions/${encodeURIComponent(id)}`)
    if (r.status !== 200) throw Object.assign(new Error(r.data?.error || `session ${id}: HTTP ${r.status}`), { status: r.status })
    return r.data
  }
  async sessionFile(id, name) {
    const r = await fetch(`${this.base}/api/moods/sessions/${encodeURIComponent(id)}/files/${encodeURIComponent(name)}`, { headers: this.headers() })
    if (!r.ok) throw Object.assign(new Error(`${name}: HTTP ${r.status}`), { status: r.status })
    const b = await r.arrayBuffer()
    return isText(name) ? dec.decode(b) : new Uint8Array(b)
  }
  /** Write (v = text or bytes) or delete (v = null) one session file; returns the new meta (rev). */
  async sessionPut(id, name, v, by) {
    const q = new URLSearchParams({ by, ...(v === null ? { delete: '1' } : {}) })
    const body = v === null ? '' : bytesOf(v)
    const r = await this.json(`/api/moods/sessions/${encodeURIComponent(id)}/files/${encodeURIComponent(name)}?${q}`, { method: 'POST', body, raw: true })
    if (r.status !== 200) throw Object.assign(new Error(r.data?.error || `${name}: HTTP ${r.status}`), { status: r.status })
    return r.data
  }
  async sessionSettings(id, settings, by) {
    const r = await this.json(`/api/moods/sessions/${encodeURIComponent(id)}/settings?${new URLSearchParams({ ...settings, by })}`, { method: 'POST', body: '', raw: true })
    if (r.status !== 200) throw Object.assign(new Error(r.data?.error || `settings: HTTP ${r.status}`), { status: r.status })
    return r.data
  }
  /** Live `mood_session` events (SSE). onReopen runs after a reconnect (events may have been missed). Returns close(). */
  events(onSession, onReopen) {
    const t = session()
    const es = new EventSource(this.base + '/api/events' + (t ? '?token=' + encodeURIComponent(t) : ''))
    let opened = false
    es.addEventListener('mood_session', e => { try { onSession(JSON.parse(e.data)) } catch (x) { console.warn('mood_session', x) } })
    es.onopen = () => { if (opened) onReopen?.(); opened = true }
    return () => es.close()
  }
}
