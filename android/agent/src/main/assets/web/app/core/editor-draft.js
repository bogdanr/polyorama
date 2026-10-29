import { useState, useEffect, useRef } from '../../vendor/preact-htm.js'
import { apiContext } from './api.js'

/** Local work survives navigation; it is never an instruction to change a projector. */
export function useEditorDraft(kind, id, initial) {
  const base = useRef(JSON.stringify(typeof initial === 'function' ? initial() : initial))
  const key = useRef('polyorama.editor.' + encodeURIComponent(JSON.stringify([apiContext().home || '', apiContext().room || '', kind, id])))
  const [value, setValue] = useState(() => {
    try { const draft = JSON.parse(localStorage.getItem(key.current)); if (draft?.base === base.current) return draft.value } catch (_) { /* private mode */ }
    return JSON.parse(base.current)
  })
  useEffect(() => {
    try {
      if (JSON.stringify(value) === base.current) localStorage.removeItem(key.current)
      else localStorage.setItem(key.current, JSON.stringify({ base: base.current, value }))
    } catch (_) { /* storage is full or private; the editor still works */ }
  }, [value])
  const clear = () => { try { localStorage.removeItem(key.current) } catch (_) { /* private mode */ } }
  return [value, setValue, clear]
}
