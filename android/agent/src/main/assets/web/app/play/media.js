import { useState, useEffect, useCallback, useRef } from '../../vendor/preact-htm.js'
import { api, session, q } from '../core/api.js'

// Always pin the member, including the serving member: room context must not redirect it.
export const memberPath = (id, path) => '/api/u/' + encodeURIComponent(id) + path
export const mediaPoster = (id, file, at = 0) => memberPath(id, '/api/video/poster?' + q({ name: file, at, token: session || undefined }))
export const bytes = n => n == null || !Number.isFinite(n) ? 'Unknown' : n >= 1073741824 ? (n / 1073741824).toFixed(1) + ' GB' : (n / 1048576).toFixed(n < 10485760 ? 1 : 0) + ' MB'
export const wallLabel = w => `Wall ${(w.wall ?? 0) + 1} · ${w.name || 'Projector'}`
export const checked = d => { if (!d || d.error || d.ok === false) throw new Error(d?.error || 'The projector could not complete this change.'); return d }

/** Independent answers per member. Failed and offline members never borrow another wall's data. */
export function useWallMedia(walls, kind) {
  const [records, setRecords] = useState({})
  const [refreshing, setRefreshing] = useState(true)
  const generation = useRef(0), loading = useRef(false)
  const signature = walls.map(w => w.unit_id + ':' + !!w.online).join('|')
  const load = useCallback(async () => {
    if (loading.current) return
    loading.current = true
    const gen = generation.current
    setRefreshing(true)
    await Promise.allSettled(walls.map(async w => {
      let record
      if (!w.online) record = { error: 'Projector offline' }
      else {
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
  }, [signature, kind])
  useEffect(() => {
    generation.current++; loading.current = false; setRecords({}); load()
    const tick = setInterval(() => { if (!document.hidden) load() }, kind === 'games' ? 3000 : 15000)
    const adult = () => { generation.current++; loading.current = false; setRecords({}); load() }
    addEventListener('polyorama-adult', adult)
    return () => { generation.current++; clearInterval(tick); removeEventListener('polyorama-adult', adult) }
  }, [load])
  return { records, refreshing, load }
}
