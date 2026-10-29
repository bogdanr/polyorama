// Room › 3D plan (one-app plan, phase 2): the Planner, the room's one plan (walls, openings,
// furniture, projectors, Kinects, and what they light), kept by the projectors. It runs in a frame
// the shell keeps alive while the Room section is open, so a trip to Easy, Advanced or Sensors and
// back keeps its 3D view, selection and undo history. `#/room/plan?tab=devices|results` opens a
// panel directly.
import { html, useEffect, useRef } from '../../vendor/preact-htm.js'
import { t, LANG } from '../core/i18n.js'

export function PlannerFrame({ tab, hidden, roomId, frameUnit, homeId, unavailable }) {
  const ref = useRef(null)
  const first = useRef(tab)
  useEffect(() => {
    const w = ref.current?.contentWindow
    if (tab && w) w.postMessage({ polyorama: 'planner', tab }, location.origin)
  }, [tab])
  // Back on the page: the Planner looks again whether the walls moved meanwhile (Easy edits).
  useEffect(() => { if (!hidden) ref.current?.contentWindow?.postMessage({ polyorama: 'planner' }, location.origin) }, [hidden])
  return html`<div class="plannerwrap" hidden=${hidden}>
    <iframe ref=${ref} class="plannerframe" title=${t('web_pg_plan3d')}
      src=${`planner/index.html?${new URLSearchParams({ embed: 1, lang: LANG, room: roomId || '', unit: frameUnit || '', home: homeId || '', unavailable: unavailable ? 1 : 0 })}${first.current ? '#tab=' + first.current : ''}`} />
  </div>`
}

// The route's own content next to the frame (the frame is the page).
export const PlanPage = () => null
