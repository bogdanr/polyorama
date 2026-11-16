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
import { projectorColor } from './identity.js'
import { MatchingPanel } from './matching.js'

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

/**
 * Kinect placement for the walls (core/kinect/KinectPlace.kt) from the plan: each sensor's nearest
 * wall, where along it (0..1, left to right facing that wall), its turn from straight into the room
 * (+ = to its right) and the room box (width along the front wall, depth into the room, metres).
 */
export function kinectPlaces(doc) {
  const ws = walls(doc.room)
  if (!ws.length || !doc.sensors.length) return { box: null, spots: [] }
  const lay = easyLayout(doc), front = lay.spots.length ? lay.front : (doc.settings.front ?? 0)
  const surf = wallSurfaces(ws, front), nf = inward(ws[front]), right = { x: nf.y, y: -nf.x }
  const along = doc.room.corners.map(c => c.x * right.x + c.y * right.y), into = doc.room.corners.map(c => c.x * nf.x + c.y * nf.y)
  const m = v => Math.round(Math.max(1, Math.min(20, v / 100)) * 100) / 100
  const box = { w: m(Math.max(...along) - Math.min(...along)), d: m(Math.max(...into) - Math.min(...into)) }
  const spots = doc.sensors.map(k => {
    // Nearest point of every wall (sampled every ~2 %), then the closest wall.
    let best = null
    ws.forEach((w, i) => {
      if (!['left', 'front', 'right', 'back'].includes(surf[i])) return
      for (let j = 0; j <= 50; j++) {
        const s = w.length * j / 50, p = pointAlong(w, s), d = Math.hypot(p.x - k.x, p.y - k.y)
        if (!best || d < best.d) best = { d, i, s }
      }
    })
    if (!best) return null
    const w = ws[best.i], ni = inward(w)
    let rel = k.yaw - deg(Math.atan2(ni.y, ni.x))
    rel = ((rel + 540) % 360) - 180
    return { id: k.id, name: k.name, unit: k.unit || null, wall: surf[best.i], pos: Math.round((1 - best.s / w.length) * 1000) / 1000, yaw: Math.round(Math.max(-90, Math.min(90, -rel))) }
  }).filter(Boolean)
  return { box, spots }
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
      const n = list.length, color = projectorColor(u.number)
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

/**
 * Projectors the walls place differently from this plan (Quick layout edits, a sensor, another
 * phone): [{ unit, name, now: {surface,row,col,rotation}, plan: {…} | null }]. Only units the plan
 * links (p.unit) or that the plan lacks are compared.
 */
export function wallsDiffer(doc, room) {
  const mine = new Map(easyLayout(doc).spots.filter(s => s.unit).map(s => [s.unit, s]))
  const out = []
  for (const u of room?.projectors || []) {
    const m = mine.get(u.unit_id), linked = doc.projectors.some(p => p.unit === u.unit_id)
    const rot = r => (r === 90 || r === 270 ? 90 : 0)
    if (!m && linked) out.push({ unit: u.unit_id, name: u.name, now: u, plan: null })
    else if (!m) out.push({ unit: u.unit_id, name: u.name, now: u, plan: null, missing: true })
    else if (m.surface !== u.surface || m.row !== u.row || m.col !== u.col || rot(m.rotation) !== rot(u.rotation)) out.push({ unit: u.unit_id, name: u.name, now: u, plan: m })
  }
  return out
}

/**
 * The plan with the projectors in [diff] moved to where the walls have them: on the plan's own
 * walls (same room, same furniture), spread along the wall in column order, at a typical distance.
 * Projectors the walls don't mention stay as they are.
 */
export function followWalls(doc, room, diff, seed = null) {
  if (!diff.length) return doc
  const ws = walls(doc.room)
  if (!ws.length) return doc
  const lay = easyLayout(doc)
  const surf = wallSurfaces(ws, lay.spots.length ? lay.front : (doc.settings.front ?? 0))
  const units = room.projectors || []
  let projectors = doc.projectors.slice()
  const H = doc.room.height
  // A surface's wall: the longest one that faces that way (an L-shaped room has two "back" walls).
  const wallOf = s => surf.reduce((best, x, i) => x === s && (best < 0 || ws[i].length > ws[best].length) ? i : best, -1)
  for (const d of diff) {
    const u = d.now, wi = wallOf(u.surface)
    // `seed(u)`: what is known about this projector already (room-auto: its own sensors): `pose`
    // fields to start from, the picture `width` to aim for and the height `v` of its middle.
    const sd = seed?.(u, { H, rows: new Set(units.filter(x => x.surface === u.surface).map(x => x.row)).size }) || {}
    let p = projectors.find(x => x.unit === u.unit_id)
    if (!p) p = { id: D.newId('p'), name: u.name || ('P' + u.number), unit: u.unit_id, model: 'hy300', roll: 0, gain: 1, color: projectorColor(u.number), x: 0, y: 0, height: 100, mount: 'stand', flip: false, pitch: 0, yaw: 0 }
    p = { ...p, portrait: u.rotation === 90 || u.rotation === 270 }
    const same = units.filter(x => x.surface === u.surface && x.row === u.row).sort((a, b) => a.col - b.col)
    const k = Math.max(0, same.findIndex(x => x.unit_id === u.unit_id)), n = Math.max(1, same.length)
    if (wi >= 0) {
      const w = ws[wi], ni = inward(w), mid = pointAlong(w, w.length / 2)
      p = { ...p, x: Math.round(mid.x + ni.x * 250), y: Math.round(mid.y + ni.y * 250), height: Math.min(H - 20, 100), mount: 'stand', flip: false, pitch: 0, ...sd.pose, yaw: Math.round(deg(Math.atan2(-ni.y, -ni.x))) }
      // Side by side around the wall's middle (`pack` < 1: overlapping a little).
      const width = Math.min(sd.width || 220, (w.length - 40) / n), u0 = w.length / 2 + width * (sd.pack || 1) * ((n - 1) / 2 - k)
      const v = sd.v ? sd.v(width) : Math.min(H - 60, 150 + 120 * u.row)
      const res = solvePose({ ...doc, projectors: [p] }, ws, p, { surface: 'w' + wi, u: u0, v, width })
      if (res.patch) p = { ...p, ...res.patch }
    } else {
      const hang = u.surface === 'floor', cx = doc.room.corners.reduce((a, c) => a + c.x, 0) / doc.room.corners.length, cy = doc.room.corners.reduce((a, c) => a + c.y, 0) / doc.room.corners.length
      p = { ...p, x: Math.round(cx + (k - (n - 1) / 2) * 120), y: Math.round(cy), height: hang ? H - 25 : 100, mount: hang ? 'hang' : 'stand', flip: hang, pitch: hang ? -90 : 90 }
    }
    const i = projectors.findIndex(x => x.id === p.id)
    if (i >= 0) projectors[i] = p; else projectors.push(p)
  }
  return D.normalize({ ...doc, projectors })
}

// ---- dialog ----------------------------------------------------------------------------------

function session() { try { return localStorage.getItem('polyorama.session') || '' } catch (e) { return '' } }

export async function call(path, body) {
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
 * "Apply to my room": pick a unit for each projector (only from explicit p.unit links), preview
 * the Easy spots and the Advanced seeds, then send them as one edit.
 */
export function ApplyDialog({ doc, commit, onClose, sync }) {
  const [room, setRoom] = useState(null)
  const [err, setErr] = useState(null)
  const [done, setDone] = useState(false)
  const map = Object.fromEntries(doc.projectors.map(p => [p.id, room?.projectors?.some(u => u.unit_id === p.unit) ? p.unit : '']))
  const [matching, setMatching] = useState(true)
  const [kmap, setKmap] = useState({})
  const lay = easyLayout(doc), seeds = advancedSeeds(doc, lay.ws), kin = kinectPlaces(doc)
  useEffect(() => {
    fetchRoom().then(r => {
      setRoom(r)
      const ids = (r.projectors || []).map(p => p.unit_id)
      setKmap(Object.fromEntries(kin.spots.map(k => [k.id, k.unit && ids.includes(k.unit) ? k.unit : ''])))
    }).catch(e => setErr(e.message))
  }, [])
  const units = room?.projectors || []
  const nameOf = u => { const p = units.find(x => x.unit_id === u); return p ? (p.name || u) + (p.number ? ` (#${p.number})` : '') : u }
  const dup = Object.values(map).filter(Boolean).some((u, i, a) => a.indexOf(u) !== i)
  const apply = async () => {
    setErr(null)
    try {
      if (sync && !['saved', 'local'].includes(sync.state)) throw new Error(t(sync.state === 'conflict' ? 'sync_conflict' : 'sync_saving'))
      // Remember the mapping in the Planner document.
      const next = D.normalize({ ...doc, projectors: doc.projectors.map(p => (map[p.id] ? { ...p, unit: map[p.id] } : p)),
        sensors: doc.sensors.map(k => (kmap[k.id] ? { ...k, unit: kmap[k.id] } : (({ unit, ...rest }) => rest)(k))) })
      const body = applyBody(doc, map, room?.rev)
      if (sync && sync.state !== 'local') {
        // One call: the plan is saved and the walls follow it (undoable from the room history).
        const walls = Object.values(map).some(Boolean)
        const r = await call('/api/room/plan', { doc: D.strip(next), rev: String(sync.rev), ...(walls ? { stage: '1', room_rev: body.rev, spots: body.spots, features: body.features } : {}) })
        sync.applied(r.rev)
      } else if (Object.values(map).some(Boolean)) await call('/api/room', { ...body, op: 'planner_stage' })
      // Sensor placement is retained in the plan. It must not alter live tracking while the
      // projection layout is still a draft; sensor calibration is a separate explicit workflow.
      commit(next)
      setDone(true)
    } catch (e) { setErr(e.message) }
  }
  return html`<div class="modal-bg" onClick=${e => e.target === e.currentTarget && onClose()}><div class="modal wide">
    <header><h3>${t('apply_title')}</h3><${Btn} kind="ic" onClick=${onClose}>✕<//></header>
    <div class="mbody">
      ${!room && !err && html`<p class="dim">${t('computing')}</p>`}
      ${room && !done && html`
        <p class="dim small">${t('apply_tip')}</p>
        <${MatchingPanel} doc=${doc} room=${room} commit=${commit} setSel=${()=>{}} open=${matching} setOpen=${setMatching} disabled=${sync?.state === 'conflict'}/>
        ${lay.spots.length ? html`<div class="tbl"><table>
          <thead><tr><th>${t('tab_devices')}</th><th>${t('apply_unit')}</th><th>${t('apply_spot')}</th></tr></thead>
          <tbody>${lay.spots.map(s => html`<tr><td>${s.name}</td>
            <td>${map[s.id] ? nameOf(map[s.id]) : t('match_unassigned')}</td>
            <td>${t('surf_' + s.surface)} · ${t('apply_rowcol', { r: s.row + 1, c: s.col + 1 })}${s.rotation ? ' · ' + t('portrait') : ''}</td></tr>`)}</tbody>
        </table></div>` : html`<p class="warn">${t('apply_none')}</p>`}
        ${kin.spots.length > 0 && html`<div class="tbl"><table>
          <thead><tr><th>${t('sensors')}</th><th>${t('apply_unit')}</th><th>${t('apply_spot')}</th></tr></thead>
          <tbody>${kin.spots.map(k => html`<tr><td>${k.name}</td>
            <td><select value=${kmap[k.id] || ''} onChange=${e => setKmap({ ...kmap, [k.id]: e.target.value })}>
              <option value="">${t('apply_skip')}</option>${units.map(u => html`<option value=${u.unit_id}>${nameOf(u.unit_id)}</option>`)}</select></td>
            <td>${t('surf_' + k.wall)} · ${Math.round(k.pos * 100)} % · ${k.yaw > 0 ? '+' : ''}${k.yaw}°</td></tr>`)}</tbody>
        </table></div>`}
        <p class="small">${t('apply_seeds', { n: seeds.filter(s => map[s.id]).length })}</p>
        ${lay.ws.length !== 4 && html`<p class="warn small">${t('apply_walls', { n: lay.ws.length })}</p>`}
        ${dup && html`<p class="warn small">${t('apply_dup')}</p>`}`}
      ${done && html`<p>${t('apply_done')}</p>`}
      ${err && html`<p class="warn">⚠ ${err}</p>`}
      <div class="btns end">
        ${done ? html`<a class="btn pri sm" href="../index.html#/room/setup?view=align&source=plan" target="_top">${t('apply_open_room')}</a>` : html`<${Btn} kind="pri sm" disabled=${!room || dup || sync && !['saved', 'local'].includes(sync.state) || !(Object.values(map).some(Boolean) || Object.values(kmap).some(Boolean))} onClick=${apply}>${t('apply_go')}<//>`}
        <${Btn} kind="sm" onClick=${onClose}>${done ? 'OK' : t('cancel')}<//>
      </div>
    </div>
  </div></div>`
}
