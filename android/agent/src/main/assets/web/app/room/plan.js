// Room › 3D plan (one-app plan, phase 2): the Planner, the room's one plan (walls, openings,
// furniture, projectors, Kinects, and what they light), kept by the projectors. It runs in a frame
// the shell keeps alive while the Room section is open, so a trip to Easy, Advanced or Sensors and
// back keeps its 3D view, selection and undo history. `#/room/plan?tab=devices|results` opens a
// panel directly.
import { html, useEffect, useRef } from '../../vendor/preact-htm.js'
import { t, LANG } from '../core/i18n.js'

export function PlannerFrame({ tab, hidden, roomId, frameUnit, homeId, unavailable, selectedUnit, onSelectUnit, projectors }) {
  const ref = useRef(null)
  const first = useRef(tab)
  // The unit the frame's calls go through: one of the room's, kept for as long as it answers. It was
  // the selected projector, so picking another one (in the plan or on the top bar) gave the frame a new
  // address: the Planner started over, in its 2D view, without its undo history (owner, 2026-11-16).
  const via = useRef({ room: roomId, unit: frameUnit })
  const gone = !!via.current.unit && Array.isArray(projectors) && projectors.length > 0 && !projectors.some(p => p.unit_id === via.current.unit && p.online !== false)
  if (via.current.room !== roomId || gone || (!via.current.unit && frameUnit)) via.current = { room: roomId, unit: frameUnit }
  const latest = useRef(null); latest.current = { selectedUnit, tab, projectors, onSelectUnit }
  useEffect(() => {
    const w = ref.current?.contentWindow
    if (tab && w) w.postMessage({ polyorama: 'planner', tab }, location.origin)
  }, [tab])
  // Back on the page: the Planner looks again whether the walls moved meanwhile (Easy edits).
  useEffect(() => { if (!hidden) ref.current?.contentWindow?.postMessage({ polyorama: 'planner' }, location.origin) }, [hidden])
  const select = () => { const v = latest.current; ref.current?.contentWindow?.postMessage({ polyorama: 'planner', unit: v.selectedUnit, tab: v.tab, projectors: v.projectors }, location.origin) }
  useEffect(() => { if (!hidden) select() }, [hidden, selectedUnit, tab])
  // Metadata refresh must not echo a stale selection while the shell changes its route.
  useEffect(() => { if (!hidden) ref.current?.contentWindow?.postMessage({ polyorama: 'planner', projectors }, location.origin) }, [hidden, projectors])
  useEffect(() => {
    const f = e => { if (e.origin !== location.origin || e.source !== ref.current?.contentWindow) return; if (e.data?.polyorama === 'planner-ready') select(); if (e.data?.polyorama === 'planner-selected' && e.data.unit) latest.current.onSelectUnit?.(e.data.unit) }
    addEventListener('message', f); return () => removeEventListener('message', f)
  }, [])
  return html`<div class="plannerwrap" hidden=${hidden}>
    <iframe ref=${ref} onLoad=${select} class="plannerframe" title=${t('web_pg_plan3d')}
      src=${`planner/index.html?${new URLSearchParams({ embed: 1, lang: LANG, room: roomId || '', unit: via.current.unit || '', home: homeId || '', unavailable: unavailable ? 1 : 0 })}${first.current ? '#tab=' + first.current : ''}`} />
  </div>`
}

// The route's own content next to the frame (the frame is the page).
export const PlanPage = () => null
