import { t } from './i18n.js'
import { answered, unanswered, noUnit, devAnswer } from './offline.js'

// ---- API ---------------------------------------------------------------------------------------

export const SESSION = 'polyorama.session'
export let session = localStorage.getItem(SESSION) || ''
export let onUnauthorized = () => {}

// The selected room is served through one of its members. Explicit /api/u routes stay explicit.
let context = { room: '', unit: '', unavailable: false }
export const setApiContext = next => { context = next }
export const apiContext = () => context
// A cleanup must still address the room it began in after the shell selects another room.
export const pinPath = path => /^\/api\/u\//.test(path) ? path : '/api/u/' + encodeURIComponent(context.unit || SELF) + path
let tuningSession = ''
export const setTuningSession = id => { tuningSession = id || '' }
const scoped = /^\/api\/(games(?:\/|$)|catalog(?:\/|$)|remote(?:\/|$)|room(?:\/|$|\?)|kinect(?:\/|$)|music(?:\/|$)|video(?:\/|$)|light(?:\/|$)|journey(?:\/|$)|scene(?:\/|$|\?)|audio(?:\/|$))/
export function contextPath(path, method = 'GET') {
  if (scoped.test(path.split('?')[0]) || /^\/api\/art\/preview(?:\/|\?|$)/.test(path)) {
    if (context.unavailable) throw new Error(t('ux_offline_room'))
    return on(context.unit, path)
  }
  // These legacy endpoints default to all members. A web action always has an explicit room.
  if (method === 'POST' && /^\/api\/(actions\/run|presets\/run)(?:\?|$)/.test(path) && context.room) {
    const [base, query = ''] = path.split('?'), p = new URLSearchParams(query)
    if (!p.has('target') || p.get('target') === 'all') p.set('target', 'room:' + context.room)
    return base + '?' + p
  }
  return path
}

export async function api(path, { method = 'GET', body, text, background = false } = {}) {
  path = contextPath(path, method)
  if (method === 'POST' && tuningSession && /\/api\/room(?:\?|$)/.test(path)) {
    path += (path.includes('?') ? '&' : '?') + q({ session: tuningSession })
  }
  const headers = {}
  if (session) headers.Authorization = 'Bearer ' + session
  // A repeat sent by an open screen, not a person: it must not hold the lamp on (lamp failsafes v1).
  if (background) headers['X-Polyorama-Background'] = '1'
  if (body !== undefined || text !== undefined) headers['Content-Type'] = 'application/json'
  let r
  // No projector answers: the last answer, or a draft (core/offline.js).
  try { r = await fetch(path, { method, headers, body: text !== undefined ? text : body === undefined ? undefined : JSON.stringify(body) }) }
  catch (e) { return unanswered(path, method, text ?? body, e.message) }
  let data = null
  try { data = await r.json() } catch (e) { /* text or empty */ }
  if (noUnit(r, data)) return unanswered(path, method, text ?? body, data?.error)
  if (r.headers.get('X-Polyorama-Offline')) { devAnswer(); return data }
  answered(path, method, r.status, data)
  if (r.status === 401) onUnauthorized()
  if (!r.ok && !(r.status === 409 && data)) throw Object.assign(new Error(data?.error || data?.result || `${r.status} ${r.statusText}`), { status: r.status, data })
  return data
}
export const post = (path, body = {}) => api(path, { method: 'POST', body })
/** A POST an open screen repeats by itself: it does not count as someone using the walls. */
export const postBackground = (path, body = {}) => api(path, { method: 'POST', body, background: true })
/**
 * POST a File as the raw request body (the clip upload, plan curtain-shadows B0.13). XHR rather
 * than fetch: a 20 MB clip over WiFi needs a progress bar, and `upload.onprogress` is the only
 * portable way to get one. The unit streams the body straight to disk.
 */
export function uploadFile(path, file, onProgress) {
  return new Promise((resolve, reject) => {
    const x = new XMLHttpRequest()
    x.open('POST', path)
    if (session) x.setRequestHeader('Authorization', 'Bearer ' + session)
    x.setRequestHeader('Content-Type', 'application/octet-stream')
    x.upload.onprogress = e => { if (e.lengthComputable && onProgress) onProgress(e.loaded / e.total) }
    x.onload = () => {
      let d = null
      try { d = JSON.parse(x.responseText) } catch (e) { /* not JSON */ }
      if (x.status === 401) onUnauthorized()
      if (x.status >= 200 && x.status < 300) resolve(d)
      else reject(new Error(d?.error || `${x.status} ${x.statusText}`))
    }
    x.onerror = () => reject(Object.assign(new Error('upload failed'), { network: true }))
    x.send(file)
  })
}
/**
 * A clip upload to member [unit] at [addr]: straight to that projector when the page can reach it
 * (the relay through the wall serving the page crossed the Wi-Fi twice, one leg after the other),
 * else through the relay. [path] is the API path with its query.
 */
export async function uploadTo(unit, addr, path, file, onProgress) {
  if (!unit || unit === SELF) return uploadFile(path, file, onProgress)
  if (addr && location.protocol === 'http:') {
    const host = addr.includes(':') ? addr : addr + ':' + (location.port || 8400) // a page opened on port 80 has no port: the other projectors are on 8400
    try { return await uploadFile('http://' + host + path, file, onProgress) }
    catch (e) { if (!e.network) throw e; onProgress?.(0) } // a projector this page can't reach directly: the relay
  }
  return uploadFile('/api/u/' + encodeURIComponent(unit) + path, file, onProgress)
}
/** The same API path on member [unit] (relayed by the unit serving this page; itself = direct). */
export let SELF = ''
export const on = (unit, path) => !unit || unit === SELF ? path : `/api/u/${unit}${path}`
export const q = o => Object.entries(o).filter(([, v]) => v !== undefined && v !== '').map(([k, v]) => `${encodeURIComponent(k)}=${encodeURIComponent(v)}`).join('&')

/** A run result with one entry per wall -> a short line for the toast. */
export function summarize(r) {
  if (!r) return ''
  const rs = r.results || []
  if (rs.length <= 1) return r.ok ? t('web_done') : (r.result || r.error || '?')
  const bad = rs.filter(x => !x.ok)
  return bad.length === 0 ? `${t('web_done')} · ${rs.length}/${rs.length}` : bad.map(x => `${x.unit === 'self' ? t('web_this_wall') : x.unit}: ${x.result}`).join(' · ')
}

// The shell owns these; modules read the live bindings above.
export const setSession = s => { session = s || ''; try { s ? localStorage.setItem(SESSION, s) : localStorage.removeItem(SESSION) } catch (e) { /* private mode */ } }
export const setSelf = u => { SELF = u || '' }
export const setOnUnauthorized = f => { onUnauthorized = f }
/** Headers of an API call made outside api() (drafts, the Planner). */
export const authHeaders = () => session ? { Authorization: 'Bearer ' + session } : {}
