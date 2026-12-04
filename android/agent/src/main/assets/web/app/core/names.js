// ---- Names of the gallery's collections, for the scene option labels ----------------------------
// The art collections' titles (a1..a32) and the photo collections' names (c1..c8). The shell used to
// fetch both (and import the Art and Photos pages for it) on every reload; now a page that shows a
// scene's options asks for them (useNames), at most every 30 s (web load plan WL2).
import { useState, useEffect } from '../../vendor/preact-htm.js'
import { api } from './api.js'

/** Art collection titles by gallery slot (a1..a32). */
export let ARTS = {}
/** Photo collection names by slot (c1..c8). */
export let COLLS = {}
export const setArts = r => { ARTS = Object.fromEntries((r?.collections || []).filter(c => c.slot).map(c => [c.slot, c.title])); bump(); return r }
export const setColls = r => { COLLS = Object.fromEntries((r?.collections || []).map(c => [c.slot, c.name])); bump(); return r }
export const loadArts = () => api('/api/art').then(setArts)
export const loadColls = () => api('/api/immich/collections').then(setColls)

/** Empty art slots are not offered in the scene's collection list. */
export const optShown = (p, o) => !(p.key === 'collection' && /^a\d+$/.test(o) && !ARTS[o])
/** The options a setting offers, in menu order: the gallery lists the art first, the photo server's last (Scenes.GALLERY). */
export const optList = p => {
  const o = p.options.filter(o => optShown(p, o)); const art = x => /^a\d+$/.test(x)
  return p.key === 'collection' ? [...o.filter(art), ...o.filter(x => !art(x))] : o
}

const subs = new Set()
function bump() { for (const f of subs) f(n => n + 1) }
let at = 0, inflight = null
/** Both name lists, fetched again when older than 30 s. */
export function loadNames(force = false) {
  if (inflight) return inflight
  if (!force && Date.now() - at < 30_000) return Promise.resolve()
  inflight = Promise.all([loadArts().catch(() => null), loadColls().catch(() => null)]).finally(() => { inflight = null; at = Date.now() })
  return inflight
}
/** A component that labels scene options: loads the names and draws again when they come. */
export function useNames() {
  const [, set] = useState(0)
  useEffect(() => { subs.add(set); loadNames(); return () => subs.delete(set) }, [])
}
