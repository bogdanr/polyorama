// Planner ⇄ the agent's Room setup (plan overlaps-objects L1-L5). Loaded only when used.
//
// Easy:     each projector's image → a surface (left/front/right/back/ceiling/floor), its row and
//           column on it and its rotation (portrait = 90).
// Advanced: every object / opening that falls inside a projector's picture → a seed rectangle in
//           fractions of that picture, with the object's role (continue/black/dim/outline).
// Apply:    one POST /api/room {op: 'planner', spots, features} (undoable from the Room history).
// Reverse:  GET /api/room → a 6 × 5 m room with one projector per unit, images on their surfaces.
import { html } from '../vendor/preact-htm.js'
import { useState, useEffect } from '../vendor/preact-htm.js'
import * as D from './kernel/doc.js'
import { walls, pointAlong, deg } from './kernel/geom.js'
import { imageRect, solvePose } from './kernel/place.js'
import { projectorFrame, obstacleOutline, outlineAt } from './kernel/sim.js'
import { t } from './i18n.js'
import { Btn } from './ui.js'

const WALL_IDS = ['front', 'left', 'back', 'right']   // by outward-normal angle from front, CCW

/** Mean inward normal of wall w. */
function inward(w) {
  let x = 0, y = 0
  for (const f of w.facets) { x += f.nin.x * f.length; y += f.nin.y * f.length }
  const L = Math.hypot(x, y) || 1
  return { x: x / L, y: y / L }
}

/** Front wall index: settings.front, else the wall with the most images (ties: the longest). */
export function frontWall(doc, ws, rects) {
  if (doc.settings.front != null && doc.settings.front < ws.length) return doc.settings.front
  const n = ws.map(() => 0)
  for (const r of rects.values()) if (r.kind === 'wall') n[+r.surface.slice(1)]++
  let best = 0
  ws.forEach((w, i) => { if (n[i] > n[best] || (n[i] === n[best] && w.length > ws[best].length)) best = i })
  return best
}

/** Easy surface of each wall: by the angle of its outward normal relative to the front wall's. */
export function wallSurfaces(ws, front) {
  const nf = inward(ws[front]), af = Math.atan2(-nf.y, -nf.x)
  return ws.map(w => {
    const n = inward(w), a = Math.atan2(-n.y, -n.x)
    const k = Math.round((((a - af) * 180 / Math.PI) % 360 + 360) % 360 / 90) % 4
    return WALL_IDS[k]
  })
}

/** Spots {id, name, unit, surface, row, col, rotation} for every projector whose image lands. */
export function easyLayout(doc) {
  const ws = walls(doc.room), rects = new Map()
  for (const p of doc.projectors) { const r = imageRect(doc, ws, p); if (r) rects.set(p.id, r) }
  if (!rects.size) return { spots: [], front: 0, ws, rects }
  const front = frontWall(doc, ws, rects), surf = wallSurfaces(ws, front)
  const nf = inward(ws[front]), right = { x: nf.y, y: -nf.x }   // viewer faces the front wall
  const items = doc.projectors.filter(p => rects.has(p.id)).map(p => {
    const r = rects.get(p.id), surface = r.kind === 'wall' ? surf[+r.surface.slice(1)] : r.surface
    // Horizontal key: walls run right→left as seen from inside (CCW), so −u; floor / ceiling by the
    // viewer's right; vertical key: centre height on walls, distance from front on the floor.
    const h = r.kind === 'wall' ? -r.cu : r.centre.x * right.x + r.centre.y * right.y
    const v = r.kind === 'wall' ? -r.cv : -(r.centre.x * nf.x + r.centre.y * nf.y) * -1
    return { p, r, surface, h, v }
  })
  const spots = []
  for (const s of new Set(items.map(i => i.surface))) {
    const on = items.filter(i => i.surface === s)
    // Rows: images whose horizontal spans overlap by > half go into separate rows (top first).
    const rows = []
    for (const it of [...on].sort((a, b) => a.v - b.v)) {
      const row = rows.find(rw => rw.every(o => Math.abs(o.h - it.h) > Math.min(o.r.w, it.r.w) / 2))
      row ? row.push(it) : rows.push([it])
    }
    rows.forEach((rw, ri) => rw.sort((a, b) => a.h - b.h).forEach((it, ci) => spots.push({
      id: it.p.id, name: it.p.name, unit: it.p.unit || null, surface: s, row: ri, col: ci, rotation: it.p.portrait ? 90 : 0,
    })))
  }
  return { spots, front, ws, rects }
}

/** Picture fraction (x from left, y from top) of world point P for projector frame fr, or null. */
function toPicture(fr, P) {
  const d = { x: P.x - fr.O.x, y: P.y - fr.O.y, z: P.z - fr.O.z }
  const z = d.x * fr.F.x + d.y * fr.F.y + d.z * fr.F.z
  if (z <= 1) return null
  const ux = (d.x * fr.R.x + d.y * fr.R.y + d.z * fr.R.z) / z, vy = (d.x * fr.U.x + d.y * fr.U.y + d.z * fr.U.z) / z
  return { x: (ux + fr.tw / 2) / fr.tw, y: (fr.vlo + fr.th - vy) / fr.th }
}

/** Bounding box (clipped to 0..1) of the points inside the picture; null if < 2 % of it. */
function boxOf(fr, pts) {
  // Bounding box of every point in front of the lens, then clipped to the picture (a pillar taller
  // than the picture still gives its full height inside it).
  let x0 = Infinity, y0 = Infinity, x1 = -Infinity, y1 = -Infinity, n = 0
  for (const P of pts) {
    const q = toPicture(fr, P)
    if (!q) continue
    n++; x0 = Math.min(x0, q.x); y0 = Math.min(y0, q.y); x1 = Math.max(x1, q.x); y1 = Math.max(y1, q.y)
  }
  x0 = Math.max(0, x0); y0 = Math.max(0, y0); x1 = Math.min(1, x1); y1 = Math.min(1, y1)
  if (n < 2 || (x1 - x0) * (y1 - y0) < 0.002) return null
  return { x: x0, y: y0, w: x1 - x0, h: y1 - y0 }
}

const OPENING_ROLE = { door: 'continue', window: 'black', passage: 'black', zone: 'black' }

/** Advanced seeds: [{id (projector), name, role, x, y, w, h, label}]. */
export function advancedSeeds(doc, ws) {
  const H = doc.room.height, objs = []
  for (const o of doc.obstacles) {
    if (o.kind === 'person') continue
    const ol = obstacleOutline(o), pts = [], z0 = Math.max(0, o.zmin), z1 = Math.min(H, o.zmax)
    for (let k = 0; k < 24; k++) { const { p } = outlineAt(o, ol, ol.length * k / 24); for (const z of [z0, (z0 + z1) / 2, z1]) pts.push({ x: p.x, y: p.y, z }) }
    objs.push({ pts, role: o.role || 'continue', label: o.name || t('kind_' + o.kind) })
  }
  for (const o of doc.openings) {
    const w = ws[o.wall]
    if (!w) continue
    const pts = []
    for (const s of [o.offset, o.offset + o.width / 2, o.offset + o.width]) {
      const p = pointAlong(w, Math.max(0, Math.min(w.length, s)))
      for (const z of [o.sill, o.sill + o.height / 2, Math.min(H, o.sill + o.height)]) pts.push({ x: p.x, y: p.y, z })
    }
    objs.push({ pts, role: OPENING_ROLE[o.kind] || 'continue', label: t('tool_' + o.kind) })
  }
  const out = []
  for (const p of doc.projectors) {
    let fr
    try { fr = projectorFrame(doc, p) } catch (e) { continue }
    for (const ob of objs) { const b = boxOf(fr, ob.pts); if (b) out.push({ id: p.id, name: p.name, role: ob.role, ...b, label: ob.label }) }
  }
  return out
}

/** Request body for POST /api/room, given unit ids per projector id. Throws on unmapped units. */
export function applyBody(doc, unitOf, rev) {
  const { spots, ws } = easyLayout(doc)
  const used = spots.filter(s => unitOf[s.id])
  const seeds = advancedSeeds(doc, ws).filter(s => unitOf[s.id])
  const f = v => (Math.round(v * 1e4) / 1e4).toString()
  return {
    op: 'planner', ...(rev != null ? { rev: String(rev) } : {}),
    spots: used.map(s => `${unitOf[s.id]} ${s.surface} ${s.row} ${s.col} ${s.rotation}`).join('\n'),
    features: seeds.map(s => `${unitOf[s.id]} ${s.role} ${f(s.x)} ${f(s.y)} ${f(s.w)} ${f(s.h)} ${s.label.replace(/\s+/g, ' ').slice(0, 40)}`).join('\n'),
  }
}

/** Reverse (L5): a 6 × 5 m room with one HY300 per Easy spot, its image on that surface. */
export function docFromRoom(room) {
  let d = D.withRoom(D.emptyDoc(), D.rectRoom(600, 500), 250)
  d = D.normalize({ ...d, name: t('my_room') })
  const ws = walls(d.room), front = ws.findIndex(w => inward(w).y < -0.9)   // north wall
  const surf = wallSurfaces(ws, front < 0 ? 2 : front)
  const groups = {}
  for (const p of room.projectors || []) (groups[p.surface] = groups[p.surface] || []).push(p)
  const projectors = []
  for (const [s, list] of Object.entries(groups)) {
    list.sort((a, b) => a.row - b.row || a.col - b.col)
    const wi = surf.indexOf(s)
    list.forEach((u, k) => {
      const n = list.length, color = D.nextColor(projectors)
      const base = { id: D.newId('p'), name: u.name || ('P' + (projectors.length + 1)), unit: u.unit_id, model: 'hy300', roll: 0, portrait: u.rotation === 90 || u.rotation === 270, gain: 1, color }
      if (wi >= 0) {
        const w = ws[wi], ni = inward(w), mid = pointAlong(w, w.length / 2)
        const p = { ...base, x: Math.round(mid.x + ni.x * 250), y: Math.round(mid.y + ni.y * 250), height: 100, mount: 'stand', flip: false, pitch: 0, yaw: Math.round(deg(Math.atan2(-ni.y, -ni.x))) }
        // Viewer's left→right = wall's end→start: col 0 sits nearest the wall's end.
        const width = Math.min(220, (w.length - 40) / n), u0 = w.length - (w.length - width * n) / 2 - width * (k + 0.5)
        const res = solvePose({ ...d, projectors: [p] }, ws, p, { surface: 'w' + wi, u: u0, v: 150, width })
        projectors.push(res.patch ? { ...p, ...res.patch } : p)
      } else {
        const hang = s === 'floor'
        projectors.push({ ...base, x: 300 + (k - (n - 1) / 2) * 120, y: 250, height: hang ? 225 : 100, mount: hang ? 'hang' : 'stand', flip: hang, pitch: hang ? -90 : 90, yaw: 90 })
      }
    })
  }
  return D.normalize({ ...d, projectors, settings: { ...d.settings, front: front < 0 ? null : front } })
}

// ---- dialog ----------------------------------------------------------------------------------

function session() { try { return localStorage.getItem('polyorama.session') || '' } catch (e) { return '' } }

async function call(path, body) {
  const headers = {}
  const s = session()
  if (s) headers.Authorization = 'Bearer ' + s
  if (body) headers['Content-Type'] = 'application/json'
  const r = await fetch(path, { method: body ? 'POST' : 'GET', headers, body: body ? JSON.stringify(body) : undefined })
  let data = null
  try { data = await r.json() } catch (e) { /* empty */ }
  if (!r.ok) throw new Error(data?.error || `${r.status} ${r.statusText}`)
  return data
}

/** True when the Planner is served by a unit (its /api/room answers). */
export async function onUnit() {
  try { const r = await fetch('/api/room', { headers: session() ? { Authorization: 'Bearer ' + session() } : {} }); return r.status === 200 || r.status === 401 } catch (e) { return false }
}

export async function fetchRoom() { return call('/api/room') }

/**
 * "Apply to my room": pick a unit for each projector (preset from p.unit, else by order), preview
 * the Easy spots and the Advanced seeds, then send them as one edit.
 */
export function ApplyDialog({ doc, commit, onClose }) {
  const [room, setRoom] = useState(null)
  const [err, setErr] = useState(null)
  const [done, setDone] = useState(false)
  const [map, setMap] = useState({})
  const lay = easyLayout(doc), seeds = advancedSeeds(doc, lay.ws)
  useEffect(() => {
    fetchRoom().then(r => {
      setRoom(r)
      const ids = (r.projectors || []).map(p => p.unit_id), m = {}, free = ids.filter(u => !doc.projectors.some(p => p.unit === u))
      for (const s of lay.spots) m[s.id] = s.unit && ids.includes(s.unit) ? s.unit : free.shift() || ''
      setMap(m)
    }).catch(e => setErr(e.message))
  }, [])
  const units = room?.projectors || []
  const nameOf = u => { const p = units.find(x => x.unit_id === u); return p ? (p.name || u) + (p.number ? ` (#${p.number})` : '') : u }
  const dup = Object.values(map).filter(Boolean).some((u, i, a) => a.indexOf(u) !== i)
  const apply = async () => {
    setErr(null)
    try {
      await call('/api/room', applyBody(doc, map, room?.rev))
      // Remember the mapping in the Planner document.
      commit(D.normalize({ ...doc, projectors: doc.projectors.map(p => (map[p.id] ? { ...p, unit: map[p.id] } : p)) }))
      setDone(true)
    } catch (e) { setErr(e.message) }
  }
  return html`<div class="modal-bg" onClick=${e => e.target === e.currentTarget && onClose()}><div class="modal wide">
    <header><h3>${t('apply_title')}</h3><${Btn} kind="ic" onClick=${onClose}>✕<//></header>
    <div class="mbody">
      ${!room && !err && html`<p class="dim">${t('computing')}</p>`}
      ${room && !done && html`
        <p class="dim small">${t('apply_tip')}</p>
        ${lay.spots.length ? html`<div class="tbl"><table>
          <thead><tr><th>${t('tab_devices')}</th><th>${t('apply_unit')}</th><th>${t('apply_spot')}</th></tr></thead>
          <tbody>${lay.spots.map(s => html`<tr><td>${s.name}</td>
            <td><select value=${map[s.id] || ''} onChange=${e => setMap({ ...map, [s.id]: e.target.value })}>
              <option value="">${t('apply_skip')}</option>${units.map(u => html`<option value=${u.unit_id}>${nameOf(u.unit_id)}</option>`)}</select></td>
            <td>${t('surf_' + s.surface)} · ${t('apply_rowcol', { r: s.row + 1, c: s.col + 1 })}${s.rotation ? ' · ' + t('portrait') : ''}</td></tr>`)}</tbody>
        </table></div>` : html`<p class="warn">${t('apply_none')}</p>`}
        <p class="small">${t('apply_seeds', { n: seeds.filter(s => map[s.id]).length })}</p>
        ${lay.ws.length !== 4 && html`<p class="warn small">${t('apply_walls', { n: lay.ws.length })}</p>`}
        ${dup && html`<p class="warn small">${t('apply_dup')}</p>`}`}
      ${done && html`<p>${t('apply_done')}</p>`}
      ${err && html`<p class="warn">⚠ ${err}</p>`}
      <div class="btns end">
        ${done ? html`<a class="btn pri sm" href="../index.html#room">${t('apply_open_room')}</a>` : html`<${Btn} kind="pri sm" disabled=${!room || dup || !Object.values(map).some(Boolean)} onClick=${apply}>${t('apply_go')}<//>`}
        <${Btn} kind="sm" onClick=${onClose}>${done ? 'OK' : t('cancel')}<//>
      </div>
    </div>
  </div></div>`
}
