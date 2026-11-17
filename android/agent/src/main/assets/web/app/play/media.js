import { useState, useEffect, useCallback, useRef } from '../../vendor/preact-htm.js'
import { api, session, q } from '../core/api.js'

// Always pin the member, including the serving member: room context must not redirect it.
export const memberPath = (id, path) => '/api/u/' + encodeURIComponent(id) + path
// [v]: the file's size when known. A clip's file can be cut down under the same name, and the browser keeps posters for an hour.
export const mediaPoster = (id, file, at = 0, v) => memberPath(id, '/api/video/poster?' + q({ name: file, at, v: v || undefined, token: session || undefined }))
export const bytes = n => n == null || !Number.isFinite(n) ? 'Unknown' : n >= 1073741824 ? (n / 1073741824).toFixed(1) + ' GB' : (n / 1048576).toFixed(n < 10485760 ? 1 : 0) + ' MB'
export const wallLabel = w => `Wall ${(w.wall ?? 0) + 1} · ${w.name || 'Projector'}`
export const checked = d => { if (!d || d.error || d.ok === false) throw new Error(d?.error || 'The projector could not complete this change.'); return d }

/** Independent answers per member. Failed and offline members never borrow another wall's data. */
export function useWallMedia(walls, kind) {
  const [records, setRecords] = useState({})
  const [refreshing, setRefreshing] = useState(true)
  // Video: each clip's edit, shared by the room ({file: edit}), and what the Video scene adds on the walls.
  const [shared, setShared] = useState({ edits: null, scene: null })
  const generation = useRef(0), loading = useRef(false), again = useRef(false)
  const signature = walls.map(w => w.unit_id + ':' + !!w.online).join('|')
  const load = useCallback(async () => {
    if (loading.current) { again.current = true; return }
    loading.current = true
    const gen = generation.current
    setRefreshing(true)
    // Video: every projector in one answer from the projector serving this page (GET /api/video/room),
    // not two relayed calls per projector; walls it doesn't list are asked one by one below.
    let room = null, stale = false
    if (kind === 'video') {
      try {
        const r = await api('/api/video/room'); room = r?.walls || null; stale = !!r?.stale
        if (r?.edits && generation.current === gen) setShared({ edits: Object.fromEntries(r.edits.map(e => [e.file, e])), scene: r.scene || null })
      } catch (e) { room = null }
    }
    await Promise.allSettled(walls.map(async w => {
      let record
      if (!w.online) record = { error: 'Projector offline' }
      else if (room?.[w.unit_id]) {
        const x = room[w.unit_id]
        record = x.data ? { data: x.data, storage: x.storage || null } : { error: x.error || 'Projector not answering', storage: x.storage || null }
      } else {
        try {
          if (kind === 'storage') {
            record = { storage: (await api(memberPath(w.unit_id, '/api/telemetry')))?.storage }
          } else if (kind === 'video') {
            const [v, t] = await Promise.allSettled([api(memberPath(w.unit_id, '/api/video')).then(checked), api(memberPath(w.unit_id, '/api/telemetry'))])
            const storage = t.status === 'fulfilled' ? t.value?.storage : null
            record = v.status === 'fulfilled' ? { data: v.value, storage } : { error: v.reason.message, storage }
          } else {
            const results = await Promise.allSettled(['pong', 'fight', 'paint'].map(g => api(memberPath(w.unit_id, '/api/games/' + g)).then(checked)))
            record = Object.fromEntries(results.map((r, i) => [['pong', 'fight', 'paint'][i], r.status === 'fulfilled' ? r.value : { error: r.reason.message }]))
          }
        } catch (e) { record = { error: e.message } }
      }
      if (generation.current === gen) setRecords(old => ({ ...old, [w.unit_id]: record }))
    }))
    if (generation.current === gen) { loading.current = false; setRefreshing(false) }
    // Something changed while this answer was on its way: ask once more.
    if (again.current && generation.current === gen) { again.current = false; load() }
    // A list kept from a moment ago was shown at once; the fresh one is being asked for.
    if (stale && generation.current === gen) setTimeout(() => { if (generation.current === gen) load() }, 1200)
  }, [signature, kind])
  useEffect(() => {
    generation.current++; loading.current = false; setRecords({}); load()
    const tick = setInterval(() => { if (!document.hidden) load() }, kind === 'games' ? 3000 : 15000)
    const adult = () => { generation.current++; loading.current = false; setRecords({}); load() }
    addEventListener('polyorama-adult', adult)
    // A clip was edited somewhere in the room (the `video` event): the lists show it at once.
    const edited = () => { if (kind === 'video') load() }
    addEventListener('polyorama-video', edited)
    return () => { generation.current++; clearInterval(tick); removeEventListener('polyorama-adult', adult); removeEventListener('polyorama-video', edited) }
  }, [load])
  return { records, refreshing, load, edits: shared.edits, scene: shared.scene }
}
