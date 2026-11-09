// Polyorama Planner – what the views draw (plan overlaps-objects D1-D3). Saved in this browser, not
// in the room document: it's a viewing preference, the same room can be looked at either way.
import { html } from '../vendor/preact-htm.js'
import { t } from './i18n.js'
import { Seg, Btn } from './ui.js'

// v2: reset once to the casual defaults (overlaps/cones off) for browsers that saved the old set.
const KEY = 'polyorama.planner.show.v2'
export const SHOW_ITEMS = ['outlines', 'beams', 'cones', 'dots', 'labels', 'overlaps']
// Casual by default: walls, openings, projectors and where each one lights. The diagnostic layers
// (overlaps, sensor cones, Kinect IR dots) are off until "Advanced" turns them on together.
export const DEFAULT_SHOW = { lines: 'auto', outlines: true, beams: true, cones: false, dots: false, labels: true, overlaps: false, hidden: [] }

export function loadShow() {
  try { const s = JSON.parse(localStorage.getItem(KEY) || '{}'); return { ...DEFAULT_SHOW, ...s, hidden: Array.isArray(s.hidden) ? s.hidden : [] } } catch (e) { return { ...DEFAULT_SHOW } }
}
export function saveShow(s) { try { localStorage.setItem(KEY, JSON.stringify(s)) } catch (e) { /* private mode */ } }

/** 'all' | 'selected' | 'none'; auto = all up to 4 devices, then only the selected one. */
export function linesMode(show, doc) {
  if (show.lines !== 'auto') return show.lines
  return doc.projectors.length + doc.sensors.length > 4 ? 'selected' : 'all'
}

/** Whether a device's lines (outline, beam, cone) are drawn. */
export function lineOn(show, doc, isSel, id) {
  if (!show || show.hidden.includes(id)) return false
  const m = linesMode(show, doc)
  return m === 'all' || (m === 'selected' && !!isSel)
}

/** The "Show ▾" menu (shared by the plan and the 3D view). */
export function ShowMenu({ show, setShow, open, setOpen, doc }) {
  const set = patch => setShow({ ...show, ...patch })
  const auto = linesMode({ ...show, lines: 'auto' }, doc)
  return html`<div class="menu showm">
    <${Btn} kind="sm" on=${open} onClick=${() => setOpen(!open)}>${t('show')} ▾<//>
    ${open && html`<div class="menu-bg" onClick=${() => setOpen(false)}></div><div class="menu-list">
      <span class="mh">${t('show_lines')}</span>
      <${Seg} small value=${show.lines} onChange=${v => set({ lines: v })} options=${[['auto', t('lines_auto', { m: t('lines_' + auto) })], ['all', t('lines_all')], ['selected', t('lines_selected')], ['none', t('lines_none')]]} />
      <hr/>
      ${SHOW_ITEMS.map(k => html`<label class="chk"><input type="checkbox" checked=${!!show[k]} onChange=${e => set({ [k]: e.target.checked })} /> ${t('show_' + k)}</label>`)}
      ${show.hidden.length > 0 && html`<hr/><button type="button" onClick=${() => set({ hidden: [] })}>👁 ${t('show_all_devices', { n: show.hidden.length })}</button>`}
      <p class="dim small">${t('show_tip')}</p>
    </div>`}
  </div>`
}
