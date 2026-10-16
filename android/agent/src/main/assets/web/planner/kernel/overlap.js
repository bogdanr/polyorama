// Polyorama Planner – live overlaps and Kinect IR dots (plan overlaps-objects V1-V5, I1-I3).
//
// Cheap enough to follow a drag: a coarse 20 cm grid on the walls, floor and ceiling (the same
// sampler as the simulation, kernel/sim.js prepare), one bitmap per device, cached by pose so only
// the device being moved is recomputed. Kinect pairs overlap where both IR patterns land and at
// least one of them can measure (inside its range); projector pairs where both images land.

import { castRay } from './geom.js'
import { prepare, geometryKey, projectorFrame, sensorFrame, M_SURF, M_DOOR, M_ZONE } from './sim.js'

export const LIVE_STEP = 20
export const F_KINECT = 1, F_IMAGE = 2, F_KINECT_V2 = 4

let ctx = null
const cache = new Map()
const remember = (k, v) => { cache.set(k, v); if (cache.size > 80) cache.delete(cache.keys().next().value); return v }

function context(doc) {
  const gk = geometryKey(doc)
  if (ctx && ctx.gk === gk) return ctx
  cache.clear()
  const c = prepare(doc, { step: LIVE_STEP })
  // Only the room's own surfaces (not object faces): that's where images and IR patterns land.
  const surfs = c.surfaces.filter(s => s.kind === 'wall' || s.kind === 'floor' || s.kind === 'ceiling')
  const offs = []
  let n = 0
  for (const s of surfs) { offs.push(n); n += s.mask.length }
  ctx = { ...c, gk, surfs, offs, n }
  return ctx
}

const okMask = m => m === M_SURF || m === M_DOOR || m === M_ZONE

/** Per-cell class for one device: 0 = not reached; Kinect 1 = measured, 2 = pattern only. */
function deviceMap(c, doc, type, dv) {
  const key = type + JSON.stringify(dv) + (type === 'projector' ? JSON.stringify(doc.custom_models) : '')
  if (cache.has(key)) return cache.get(key)
  const out = new Uint8Array(c.n)
  const fr = type === 'projector' ? projectorFrame(doc, dv) : sensorFrame(dv, '')
  const { O, F, R, U } = fr
  c.surfs.forEach((s, si) => {
    const base = c.offs[si], pos = s.pos, nrm = s.nrm
    for (let i = 0; i < s.mask.length; i++) {
      if (!okMask(s.mask[i])) continue
      const px = pos[i * 3], py = pos[i * 3 + 1], pz = pos[i * 3 + 2]
      const dx = px - O.x, dy = py - O.y, dz = pz - O.z
      if (dx * nrm[i * 3] + dy * nrm[i * 3 + 1] + dz * nrm[i * 3 + 2] >= 0) continue   // seen from behind
      const z = dx * F.x + dy * F.y + dz * F.z
      if (z <= 1) continue
      const x = (dx * R.x + dy * R.y + dz * R.z) / z, y = (dx * U.x + dy * U.y + dz * U.z) / z
      let cls
      if (type === 'projector') {
        if (Math.abs(x) > fr.tw / 2 || y < fr.vlo || y > fr.vlo + fr.th) continue
        cls = 1
      } else {
        if (Math.abs(x) > fr.th || Math.abs(y) > fr.tv) continue
        cls = z >= fr.model.range[0] && z <= fr.model.range[1] ? 1 : 2
      }
      if (c.occ.blocked(O, { x: px, y: py, z: pz }, null)) continue
      out[base + i] = cls
    }
  })
  return remember(key, out)
}

/**
 * Live overlaps: {kinect: [{a, b, ids, area, v2}], image: [...], byDevice: {id: [{id, name, area}]},
 * flags: Uint8Array per sample (F_* bits), surfs, offs, step}. Hidden devices are skipped.
 */
export function liveOverlaps(doc, hidden = []) {
  if (!doc || doc.room.corners.length < 3) return null
  const c = context(doc)
  const flags = new Uint8Array(c.n), cellA = new Float32Array(c.n)
  c.surfs.forEach((s, si) => cellA.fill(s.cellArea / 1e4, c.offs[si], c.offs[si] + s.mask.length))
  const byDevice = {}, out = { kinect: [], image: [] }
  const pairs = (type, list) => {
    const maps = list.filter(d => !hidden.includes(d.id)).map(d => ({ d, m: deviceMap(c, doc, type, d) }))
    for (let a = 0; a < maps.length; a++) for (let b = a + 1; b < maps.length; b++) {
      const A = maps[a].m, B = maps[b].m
      const v2 = type === 'sensor' && (maps[a].d.model === 'kinect_v2' || maps[b].d.model === 'kinect_v2')
      const bit = type === 'projector' ? F_IMAGE : v2 ? F_KINECT_V2 : F_KINECT
      let area = 0
      for (let i = 0; i < c.n; i++) {
        if (!A[i] || !B[i]) continue
        if (type === 'sensor' && A[i] !== 1 && B[i] !== 1) continue
        area += cellA[i]; flags[i] |= bit
      }
      if (area < 0.02) continue
      const da = maps[a].d, db = maps[b].d
      const o = { a: da.name, b: db.name, ids: [da.id, db.id], area, v2 }
      ;(type === 'projector' ? out.image : out.kinect).push(o)
      ;(byDevice[da.id] ||= []).push({ id: db.id, name: db.name, area, v2 })
      ;(byDevice[db.id] ||= []).push({ id: da.id, name: da.name, area, v2 })
    }
  }
  pairs('sensor', doc.sensors)
  pairs('projector', doc.projectors)
  out.kinect.sort((x, y) => y.area - x.area); out.image.sort((x, y) => y.area - x.area)
  return { ...out, byDevice, flags, surfs: c.surfs, offs: c.offs, step: LIVE_STEP, height: c.height }
}

/** Kinect overlap area (m²) of one sensor against all others, for a trial pose. */
function sensorOverlap(doc, s, trial) {
  const c = context(doc), me = deviceMap(c, doc, 'sensor', { ...s, ...trial })
  let area = 0
  for (const o of doc.sensors) {
    if (o.id === s.id) continue
    const m = deviceMap(c, doc, 'sensor', o)
    for (let i = 0; i < c.n; i++) if (me[i] && m[i] && (me[i] === 1 || m[i] === 1)) area += cellArea(c, i)
  }
  return area
}

function cellArea(c, i) {
  for (let k = c.surfs.length - 1; k >= 0; k--) if (i >= c.offs[k]) return c.surfs[k].cellArea / 1e4
  return 0
}

/** Floor area (m²) one sensor measures, for a trial pose (keeps "Spread" from just looking away). */
function sensorFloor(doc, s, trial) {
  const c = context(doc), me = deviceMap(c, doc, 'sensor', { ...s, ...trial })
  const fi = c.surfs.findIndex(x => x.kind === 'floor'), f = c.surfs[fi], o = c.offs[fi]
  let n = 0
  for (let i = 0; i < f.mask.length; i++) if (me[o + i] === 1) n++
  return n * f.cellArea / 1e4
}

/**
 * Smallest turn / tilt change (yaw ±30°, pitch ±15°, 1° steps) that brings Kinect `id` to "just
 * touching" its neighbours (overlap ≤ 0.02 m²) while keeping ≥ 80 % of the floor it measures.
 * Returns {yaw, pitch, area} or null if no such pose exists nearby.
 */
export function separateSensor(doc, id) {
  const s = doc.sensors.find(x => x.id === id)
  if (!s) return null
  const floor0 = sensorFloor(doc, s, {})
  if (sensorOverlap(doc, s, {}) <= 0.02) return { yaw: s.yaw, pitch: s.pitch, area: 0 }
  const tries = []
  for (let r = 1; r <= 30; r++) for (const dy of [r, -r]) tries.push([dy, 0])
  for (let r = 1; r <= 15; r++) for (const dp of [r, -r]) tries.push([0, dp])
  tries.sort((a, b) => Math.hypot(a[0], a[1] * 2) - Math.hypot(b[0], b[1] * 2))
  for (const [dy, dp] of tries) {
    const trial = { yaw: ((s.yaw + dy + 540) % 360) - 180, pitch: Math.max(-90, Math.min(90, s.pitch + dp)) }
    if (sensorOverlap(doc, s, trial) <= 0.02 && sensorFloor(doc, s, trial) >= 0.8 * floor0) return { ...trial, area: 0 }
  }
  return null
}

/** "Spread Kinects": separates each overlapping Kinect in turn; returns a patched doc (or null). */
export function spreadSensors(doc) {
  let d = doc, changed = false
  for (const s of doc.sensors) {
    const r = separateSensor(d, s.id)
    if (!r || (r.yaw === s.yaw && r.pitch === s.pitch)) continue
    d = { ...d, sensors: d.sensors.map(x => (x.id === s.id ? { ...x, yaw: r.yaw, pitch: r.pitch } : x)) }
    changed = true
  }
  return changed ? d : null
}

// ---- IR dots (I1-I3) ----------------------------------------------------------------------------

const dotCache = new Map()

/**
 * Kinect v1 projects a fixed pseudo-random dot pattern (~30 000 dots); we cast a thinned copy
 * (`n` dots, same seed for every unit so two patterns look alike) onto the room. Returns
 * Float32Array [x, y, z, …] of the dots that land (objects included), or for Kinect v2 (no dots,
 * a flood of modulated IR) a coarse even grid flagged `glow`.
 */
export function irDots(doc, ws, s, n = 2500) {
  const key = JSON.stringify([geometryKey(doc), s, n])
  if (dotCache.has(key)) return dotCache.get(key)
  const fr = sensorFrame(s, ''), glow = fr.model.id === 'kinect_v2'
  let seed = 0x2545F491
  const rnd = () => ((seed = (seed * 1664525 + 1013904223) >>> 0) / 4294967296)
  const pts = []
  const N = glow ? 900 : n
  const side = Math.ceil(Math.sqrt(N))
  for (let k = 0; k < N; k++) {
    const u = glow ? ((k % side) + 0.5) / side * 2 - 1 : rnd() * 2 - 1
    const v = glow ? (Math.floor(k / side) + 0.5) / side * 2 - 1 : rnd() * 2 - 1
    const x = fr.F.x + fr.R.x * u * fr.th + fr.U.x * v * fr.tv, y = fr.F.y + fr.R.y * u * fr.th + fr.U.y * v * fr.tv, z = fr.F.z + fr.R.z * u * fr.th + fr.U.z * v * fr.tv
    const l = Math.hypot(x, y, z)
    const h = castRay(ws, doc.room.height, doc.obstacles.filter(o => o.kind !== 'person'), fr.O, { x: x / l, y: y / l, z: z / l })
    if (!h || h.t > fr.model.range[1] * 1.6) continue   // too far: the dots are too faint to matter
    // Nudge towards the device so the dots sit just in front of the surface.
    pts.push(h.point.x - x / l * 0.8, h.point.y - y / l * 0.8, h.point.z - z / l * 0.8)
  }
  const out = { pts: new Float32Array(pts), glow }
  dotCache.set(key, out)
  if (dotCache.size > 40) dotCache.delete(dotCache.keys().next().value)
  return out
}
