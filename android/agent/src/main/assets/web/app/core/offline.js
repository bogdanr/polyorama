// Working with the projectors off (one-app plan P4). Every answer of the pages' main GETs is kept
// in this browser; when no projector answers (all off, out of reach, `poly serve` without
// --proxy), the pages get the last answer instead, and the design work becomes drafts:
//
//   room plan    the Planner keeps its own draft (planner/sync.js); listed here, applied from here
//   presets      POST /api/presets, the whole book
//   art          POST /api/art/install, one collection file each
//   settings     POST /api/settings, the shared (cluster) ones: the lamp's looks, names, …
//
// Anything else (power, keys, live views, per-projector settings) needs a projector and says so.
// When one answers again, the shell lists the drafts (Pending changes) to apply or discard.

const CACHE_KEY = 'polyorama.cache', DRAFTS_KEY = 'polyorama.drafts'
const PLAN_DOC = 'polyorama.planner.doc', PLAN_REV = 'polyorama.planner.rev', PLAN_DIRTY = 'polyorama.planner.dirty'
// GETs worth keeping: what the shell boots on and what the offline-editable pages read.
const CACHED = ['/api/info', '/api/cluster', '/api/cluster/state', '/api/cluster/members', '/api/rooms', '/api/actions', '/api/presets',
  '/api/art', '/api/catalog', '/api/room', '/api/settings', '/api/launcher', '/api/immich/collections', '/api/moods', '/api/light', '/api/music']

const ls = {
  get(k) { try { return JSON.parse(localStorage.getItem(k) || 'null') } catch (e) { return null } },
  set(k, v) { try { v == null ? localStorage.removeItem(k) : localStorage.setItem(k, JSON.stringify(v)) } catch (e) { /* full or private */ } },
  raw(k) { try { return localStorage.getItem(k) } catch (e) { return null } },
}

/** Why a call failed when no projector is there (the caller shows it). */
export class OfflineError extends Error { constructor(msg) { super(msg); this.offline = true } }

let state = 'online'
let probe = 0
const emit = () => dispatchEvent(new CustomEvent('polyorama-offline', { detail: state }))

export const isOffline = () => state === 'offline'
/** An answer from the dev server itself (built-in content), not from a projector. */
export const devAnswer = () => go('offline')

/** A fetch that no projector answered: network error, or the dev server / a relay saying so. */
export const noUnit = (r, data) => r.status === 502 || r.status === 503 || (r.status === 404 && /no projector/.test(data?.error || ''))

function go(next) {
  if (state === next) return
  state = next
  clearInterval(probe)
  // Offline: look for a projector every 15 s (the first answer brings the pages back).
  if (next === 'offline') probe = setInterval(async () => {
    try {
      const r = await fetch('/api/info', { cache: 'no-store' })
      if (r.ok) go('online')
    } catch (e) { /* still off */ }
  }, 15_000)
  emit()
}

/** A call that a projector answered: keep GETs we may need later; we are online. */
export function answered(path, method, status, data) {
  if (state !== 'online' && status !== 401) go('online')
  if (method !== 'GET' || status !== 200 || !CACHED.includes(path.replace(/^\/api\/u\/[^/]+/, '').split('?')[0])) return
  const c = ls.get(CACHE_KEY) || {}
  c[path] = data
  ls.set(CACHE_KEY, c)
}

const DRAFTABLE = {
  '/api/presets': (body) => ({ key: 'presets', label: 'presets', after: () => updateCache('/api/presets', { presets: body.presets || [] }) }),
  // Shared settings (not one projector's: those go through /api/u/<unit>/…). Edits add up.
  '/api/settings': (body, prev) => {
    const merged = { ...(prev?.body || {}), ...body }
    return { key: 'settings', label: 'settings', name: Object.keys(merged).join(', '), body: merged, after: () => {
      const c = ls.get(CACHE_KEY) || {}, cur = c['/api/settings']
      if (cur?.settings) { cur.settings = cur.settings.map(d => (d.key in merged ? { ...d, value: String(merged[d.key]) } : d)); updateCache('/api/settings', cur) }
    }, answer: () => (ls.get(CACHE_KEY) || {})['/api/settings'] }
  },
  // Music visuals: a favourite toggled, a visual moved to another mood (every wall's catalogue).
  '/api/music/fav': (body, prev, path) => { const p = new URLSearchParams(path.split('?')[1]); return { key: 'fav:' + p.get('file'), label: 'fav', name: p.get('file') } },
  '/api/music/mood': (body, prev, path) => { const p = new URLSearchParams(path.split('?')[1]); return { key: 'mood:' + p.get('file'), label: 'mood', name: `${p.get('file')} → ${p.get('mood')}` } },
  '/api/art/install': (body) => {
    let id = 'new'
    try { const j = typeof body === 'string' ? JSON.parse(body) : body; id = j.id || j.slot || j.title?.en || j.title || 'new' } catch (e) { /* a URL install */ }
    return { key: 'art:' + id, label: 'art', name: String(id) }
  },
}

function updateCache(path, data) { const c = ls.get(CACHE_KEY) || {}; c[path] = data; ls.set(CACHE_KEY, c) }

/**
 * A call no projector answered. GET: the last answer (or an OfflineError when there is none).
 * POST: a draft for the editable things (an optimistic answer), an OfflineError for the rest.
 */
export function unanswered(path, method, body, why) {
  go('offline')
  const base = path.split('?')[0]
  if (method === 'GET') {
    const c = ls.get(CACHE_KEY) || {}
    if (path in c) return c[path]
    if (base in c) return c[base]
    throw new OfflineError(why || 'no projector')
  }
  const d = DRAFTABLE[base]
  if (!d || path.includes('?url=')) throw new OfflineError(why || 'no projector')
  const all = ls.get(DRAFTS_KEY) || []
  const meta = d(body, all.find(x => x.key === (base === '/api/settings' ? 'settings' : null)), path)
  const list = all.filter(x => x.key !== meta.key)
  const b = meta.body ?? body
  list.push({ key: meta.key, label: meta.label, name: meta.name || '', path, body: b, text: typeof b === 'string', at: Date.now() })
  ls.set(DRAFTS_KEY, list)
  meta.after?.()
  dispatchEvent(new Event('polyorama-drafts'))
  return { ok: true, draft: true, issues: [], ...(meta.answer?.() || {}) }
}

/** Drafts waiting for a projector: the stored ones plus the Planner's own. */
export function drafts() {
  const out = (ls.get(DRAFTS_KEY) || []).slice()
  const home = (ls.get(CACHE_KEY) || {})['/api/info']?.cluster_id || ''
  const keys = [PLAN_DOC]
  try { for (let i = 0; i < localStorage.length; i++) { const k = localStorage.key(i); if (k.startsWith(PLAN_DOC + '.')) keys.push(k) } } catch (_) { /* private mode */ }
  for (const docKey of keys) {
    const suffix = docKey.slice(PLAN_DOC.length), dirtyKey = PLAN_DIRTY + suffix
    let room = ''
    if (suffix) {
      try { const scope = JSON.parse(decodeURIComponent(suffix.slice(1))); if (scope[0] !== home) continue; room = scope[1] } catch (_) { continue }
    }
    if (ls.raw(dirtyKey) !== '1' || !ls.raw(docKey)) continue
    let name = ''
    try { name = JSON.parse(ls.raw(docKey)).name || '' } catch (_) { /* unnamed */ }
    out.unshift({ key: 'plan' + suffix, label: 'plan', name, at: 0, docKey, dirtyKey, revKey: PLAN_REV + suffix, room })
  }
  return out
}

/**
 * Sends one draft. Resolves 'ok', or 'conflict' (the room plan changed meanwhile: the Planner
 * resolves it), or rejects with the projector's error.
 */
export async function applyDraft(d, headers) {
  if (d.label === 'plan') {
    const doc = JSON.parse(ls.raw(d.docKey || PLAN_DOC))
    const r = await fetch('/api/room/plan', { method: 'POST', headers: { ...headers, 'Content-Type': 'application/json' },
      body: JSON.stringify({ doc, rev: ls.raw(d.revKey || PLAN_REV) || '0', ...(d.room ? { room: d.room } : {}) }) })
    const data = await r.json().catch(() => null)
    if (r.status === 409) return 'conflict'
    if (!r.ok) throw new Error(data?.error || r.statusText)
    try { localStorage.setItem(d.revKey || PLAN_REV, String(data.rev)); localStorage.removeItem(d.dirtyKey || PLAN_DIRTY) } catch (e) { /* private */ }
    return 'ok'
  }
  const r = await fetch(d.path, { method: 'POST', headers: { ...headers, 'Content-Type': 'application/json' }, body: d.text ? d.body : JSON.stringify(d.body ?? {}) })
  const data = await r.json().catch(() => null)
  if (!r.ok && r.status !== 422) throw new Error(data?.error || r.statusText)
  if (data && data.ok === false) throw new Error(data.error || '?')
  discardDraft(d)
  return 'ok'
}

export function discardDraft(d) {
  if (d.label === 'plan') { try { localStorage.removeItem(d.dirtyKey || PLAN_DIRTY) } catch (e) { /* private */ } }
  else ls.set(DRAFTS_KEY, (ls.get(DRAFTS_KEY) || []).filter(x => x.key !== d.key))
  dispatchEvent(new Event('polyorama-drafts'))
}

/** Adult visibility can change on any wall. Cached lists must not outlive that decision. */
export function forgetRestricted() {
  const c = ls.get(CACHE_KEY) || {}
  for (const key of Object.keys(c)) if (/\/api\/(catalog|actions|art|immich|moods|video|journey)(?:[/?]|$)/.test(key)) delete c[key]
  ls.set(CACHE_KEY, c)
}
