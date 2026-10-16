// Polyorama Planner – simulation kernel (plan planner-3d v2, D4 / phase 5). Pure JS: runs in the
// Web Worker (sim.worker.js), and in the tests directly.
//
// Projector model: a pinhole frustum. In the device frame (R right, U up, F forward) a point at
// depth z = d·F lands at image coordinates x/z ∈ [−tw/2, tw/2], y/z ∈ [vlo, vlo + th], where
// tw = 1/throw_ratio, th = tw·aspect, vlo = th·(offset/200 − ½). Flux is spread evenly over the
// image (times a centre-bright profile whose mean is 1), so on the plane perpendicular to the axis
// at depth z: E⊥ = Φ / (tw·th·z²). A tilted surface at the same point gets E = E⊥·cos θ / cos α
// (θ = incidence on the surface, α = angle off the axis), i.e. D4's Φ·cos θ / (w·h·d²·cos³ α).
// Luminance of a matte surface: L = ρ·E/π.

import { walls, outlinePolygon, pointInPolygon, occluders, castRay, obstacleContains, obstaclePolygon, signedArea, pointAlong, perimeter, dist, deg } from './geom.js'
import { basis } from './doc.js'
import { projectorModel, sensorModel, lumensOf } from './catalog.js'

// Sample mask codes.
export const M_NONE = 0, M_SURF = 1, M_DOOR = 2, M_WINDOW = 3, M_PASSAGE = 4, M_ZONE = 5
const OPEN_MASK = { door: M_DOOR, window: M_WINDOW, passage: M_PASSAGE, zone: M_ZONE }
const isSurf = m => m === M_SURF || m === M_DOOR || m === M_ZONE
const isLost = m => m === M_WINDOW || m === M_PASSAGE
// How much of the picture a projector sends onto an object face, by its role (B4): black masks it
// out (the light is simply not emitted), dim keeps 30 %, outline only a faint fill (the 3D view
// draws the edges).
export const ROLE_GAIN = { continue: 1, black: 0, dim: 0.3, outline: 0.1 }

export const BODY_SLICES = [30, 100, 170]
export const TARGET_SAMPLES = 20000
const WALL_INSET = 0.5               // wall samples sit this far inside the room (cm)

const clamp = (v, a, b) => Math.max(a, Math.min(b, v))
const neg = v => ({ x: -v.x, y: -v.y, z: -v.z })

// ---- Sampling (prepared once per room geometry) ---------------------------------------------------

export function geometryKey(doc) {
  return JSON.stringify([doc.room, doc.openings, doc.obstacles, doc.materials])
}

/**
 * Surface samples: one grid per wall (columns along the wall's arc length, rows up its height),
 * one for the floor and one for the ceiling (over the outline's bounding box, masked).
 */
export function prepare(doc, opt = {}) {
  const room = doc.room, H = room.height
  const ws = walls(room), poly = outlinePolygon(ws)
  const per = perimeter(ws), floorArea = Math.abs(signedArea(poly))
  const step = opt.step || clamp(Math.round(Math.sqrt((per * H + 2 * floorArea) / TARGET_SAMPLES) * 2) / 2, 5, 10)
  const occ = occluders(ws, doc.obstacles)
  const mats = doc.materials
  const rho = k => mats[k] ?? 0.8
  const surfaces = []

  for (const w of ws) {
    const cols = Math.max(1, Math.round(w.length / step)), rows = Math.max(1, Math.round(H / step))
    const ds = w.length / cols, dz = H / rows, n = cols * rows
    const pos = new Float32Array(n * 3), nrm = new Float32Array(n * 3), mask = new Uint8Array(n)
    const facet = new Array(cols)
    const ops = doc.openings.filter(o => o.wall === w.i)
    let fi = 0
    for (let c = 0; c < cols; c++) {
      const s = (c + 0.5) * ds
      while (fi < w.facets.length - 1 && s > w.facets[fi].s1) fi++
      const f = facet[c] = w.facets[fi]
      const p = pointAlong(w, s)
      for (let r = 0; r < rows; r++) {
        const z = (r + 0.5) * dz, i = r * cols + c
        pos[i * 3] = p.x + f.nin.x * WALL_INSET; pos[i * 3 + 1] = p.y + f.nin.y * WALL_INSET; pos[i * 3 + 2] = z
        nrm[i * 3] = f.nin.x; nrm[i * 3 + 1] = f.nin.y
        let m = M_SURF
        for (const o of ops) if (s >= o.offset && s <= o.offset + o.width && z >= o.sill && z <= o.sill + o.height) m = OPEN_MASK[o.kind]
        mask[i] = m
      }
    }
    surfaces.push({ id: 'w' + w.i, kind: 'wall', wall: w.i, cols, rows, du: ds, dv: dz, length: w.length, height: H,
      cellArea: ds * dz, pos, nrm, mask, facet, rho: rho(w.mat || room.wall_mat) })
  }

  const xs = poly.map(p => p.x), ys = poly.map(p => p.y)
  const bb = [Math.min(...xs), Math.min(...ys), Math.max(...xs), Math.max(...ys)]
  for (const kind of ['floor', 'ceiling']) {
    const cols = Math.max(1, Math.ceil((bb[2] - bb[0]) / step)), rows = Math.max(1, Math.ceil((bb[3] - bb[1]) / step))
    const n = cols * rows, z = kind === 'floor' ? 0 : H
    const pos = new Float32Array(n * 3), nrm = new Float32Array(n * 3), mask = new Uint8Array(n)
    for (let r = 0; r < rows; r++) for (let c = 0; c < cols; c++) {
      const i = r * cols + c, p = { x: bb[0] + (c + 0.5) * step, y: bb[1] + (r + 0.5) * step }
      pos[i * 3] = p.x; pos[i * 3 + 1] = p.y; pos[i * 3 + 2] = z; nrm[i * 3 + 2] = kind === 'floor' ? 1 : -1
      let m = pointInPolygon(p, poly) ? M_SURF : M_NONE
      if (m) for (const o of doc.obstacles) {
        const touches = kind === 'floor' ? o.zmin <= 1 : o.zmax >= H - 1
        if (touches && obstacleContains(o, p)) { m = M_NONE; break }
      }
      mask[i] = m
    }
    surfaces.push({ id: kind, kind, cols, rows, du: step, dv: step, bb, cellArea: step * step, pos, nrm, mask,
      rho: rho(kind === 'floor' ? room.floor_mat : room.ceiling_mat) })
  }

  // Object faces (plan overlaps-objects B1): pillars, beams and furniture receive light too.
  for (const o of doc.obstacles) if (o.kind !== 'person') surfaces.push(...objectSurfaces(o, step, H, poly, rho(o.mat || (o.kind === 'furniture' ? 'beige' : 'light_grey'))))

  // Body slices for the sensors: floor-plan grid at 30 / 100 / 170 cm, outside obstacles.
  const sstep = Math.max(10, step)
  const scols = Math.max(1, Math.ceil((bb[2] - bb[0]) / sstep)), srows = Math.max(1, Math.ceil((bb[3] - bb[1]) / sstep))
  const slices = BODY_SLICES.filter(z => z < H).map(z => {
    const pts = []
    for (let r = 0; r < srows; r++) for (let c = 0; c < scols; c++) {
      const p = { x: bb[0] + (c + 0.5) * sstep, y: bb[1] + (r + 0.5) * sstep }
      if (!pointInPolygon(p, poly)) continue
      if (doc.obstacles.some(o => o.kind !== 'person' && z >= o.zmin && z <= o.zmax && obstacleContains(o, p))) continue
      pts.push(p.x, p.y)
    }
    return { z, pts: new Float32Array(pts), cellArea: sstep * sstep }
  })

  return { key: geometryKey(doc), step, ws, poly, per, floorArea, height: H, occ, surfaces, slices, bb }
}

/** Unwrapped footprint outline of an obstacle: segments with outward normals and arc offsets. */
export function obstacleOutline(o) {
  if (o.shape === 'circle') return { circle: true, length: 2 * Math.PI * o.r }
  let pts = obstaclePolygon(o)
  if (signedArea(pts) < 0) pts = [...pts].reverse()
  const segs = []
  let s0 = 0
  for (let i = 0; i < pts.length; i++) {
    const a = pts[i], b = pts[(i + 1) % pts.length], L = Math.hypot(b.x - a.x, b.y - a.y)
    if (L < 1e-6) continue
    const d = { x: (b.x - a.x) / L, y: (b.y - a.y) / L }
    segs.push({ a, b, d, n: { x: d.y, y: -d.x }, s0, s1: s0 + L }); s0 += L
  }
  return { segs, length: s0 }
}

/** Point and outward normal at arc position s along an obstacle outline. */
export function outlineAt(o, ol, s) {
  if (ol.circle) { const a = s / o.r; return { p: { x: o.x + o.r * Math.cos(a), y: o.y + o.r * Math.sin(a) }, n: { x: Math.cos(a), y: Math.sin(a) } } }
  const g = ol.segs.find(x => s <= x.s1 + 1e-9) || ol.segs[ol.segs.length - 1]
  return { p: { x: g.a.x + g.d.x * (s - g.s0), y: g.a.y + g.d.y * (s - g.s0) }, n: g.n }
}

/** Faces of one obstacle: its sides (unwrapped like a wall), its underside if raised, its top if below the ceiling. */
function objectSurfaces(o, step, H, poly, rho) {
  const out = [], z0 = Math.max(0, o.zmin), z1 = Math.min(H, o.zmax), h = z1 - z0
  if (h <= 0) return out
  const ol = obstacleOutline(o), base = { kind: 'object', obstacle: o.id, rho, role: o.role || 'continue' }
  {
    const cols = Math.max(4, Math.round(ol.length / step)), rows = Math.max(1, Math.round(h / step))
    const ds = ol.length / cols, dz = h / rows, n = cols * rows
    const pos = new Float32Array(n * 3), nrm = new Float32Array(n * 3), mask = new Uint8Array(n)
    for (let c = 0; c < cols; c++) {
      const { p, n: nn } = outlineAt(o, ol, (c + 0.5) * ds)
      const q = { x: p.x + nn.x * WALL_INSET, y: p.y + nn.y * WALL_INSET }
      const inside = pointInPolygon(q, poly)
      for (let r = 0; r < rows; r++) {
        const i = r * cols + c
        pos[i * 3] = q.x; pos[i * 3 + 1] = q.y; pos[i * 3 + 2] = z0 + (r + 0.5) * dz
        nrm[i * 3] = nn.x; nrm[i * 3 + 1] = nn.y
        mask[i] = inside ? M_SURF : M_NONE
      }
    }
    out.push({ ...base, id: 'ob:' + o.id + ':side', part: 'side', cols, rows, du: ds, dv: dz, length: ol.length, height: h, z0, cellArea: ds * dz, pos, nrm, mask })
  }
  const fp = o.shape === 'circle' ? null : obstaclePolygon(o)
  const xs = fp ? fp.map(p => p.x) : [o.x - o.r, o.x + o.r], ys = fp ? fp.map(p => p.y) : [o.y - o.r, o.y + o.r]
  const bb = [Math.min(...xs), Math.min(...ys), Math.max(...xs), Math.max(...ys)]
  const cstep = Math.max(2, Math.min(step, (bb[2] - bb[0]) / 2, (bb[3] - bb[1]) / 2))
  for (const [part, z, nz, show] of [['bottom', z0 - WALL_INSET, -1, z0 > 1], ['top', z1 + WALL_INSET, 1, z1 < H - 1]]) {
    if (!show) continue
    const cols = Math.max(1, Math.ceil((bb[2] - bb[0]) / cstep)), rows = Math.max(1, Math.ceil((bb[3] - bb[1]) / cstep)), n = cols * rows
    const pos = new Float32Array(n * 3), nrm = new Float32Array(n * 3), mask = new Uint8Array(n)
    for (let r = 0; r < rows; r++) for (let c = 0; c < cols; c++) {
      const i = r * cols + c, p = { x: bb[0] + (c + 0.5) * cstep, y: bb[1] + (r + 0.5) * cstep }
      pos[i * 3] = p.x; pos[i * 3 + 1] = p.y; pos[i * 3 + 2] = z; nrm[i * 3 + 2] = nz
      mask[i] = obstacleContains(o, p) && pointInPolygon(p, poly) ? M_SURF : M_NONE
    }
    out.push({ ...base, id: 'ob:' + o.id + ':' + part, part, cols, rows, du: cstep, dv: cstep, bb, cellArea: cstep * cstep, pos, nrm, mask })
  }
  return out
}

// ---- Projectors -----------------------------------------------------------------------------------

/** Device frame of a projector: origin, forward F, image right R and image up U, frustum extents. */
export function projectorFrame(doc, p) {
  const m = projectorModel(doc, p.model)
  const B = basis(p.yaw, p.pitch, p.roll)
  let R = B.r, U = B.u
  if (p.flip) { R = neg(R); U = neg(U) }
  if (p.portrait) { const t = R; R = U; U = neg(t) }
  // Optical zoom (custom models with a throw range) changes the throw; digital zoom shrinks the
  // image and the flux with it (zoom², see evalProjector), so lux and px/cm stay the same.
  const tr = m.throw_range && p.throw ? Math.max(m.throw_range[0], Math.min(m.throw_range[1], p.throw)) : m.throw_ratio
  const zoom = m.throw_range ? 1 : Math.max(m.digital_zoom || 1, Math.min(1, p.zoom || 1))
  const tw = zoom / tr, th = tw * m.res[1] / m.res[0]
  const vlo = th * (m.offset / 200 - 0.5)
  return { model: m, O: { x: p.x, y: p.y, z: p.height }, F: B.f, R, U, tw, th, vlo, zoom }
}

function evalProjector(ctx, doc, p) {
  const fr = projectorFrame(doc, p), m = fr.model
  const { O, F, R, U, tw, th, vlo } = fr
  const flux = lumensOf(m, doc.settings.lumens) * p.gain * fr.zoom * fr.zoom
  const k = flux * 1e4 / (tw * th)                    // lux at depth 1 cm on the perpendicular plane
  const kpx = m.res[0] * m.res[1] * fr.zoom * fr.zoom / (tw * th)         // pixels per cm² at depth 1 cm
  const U1 = 1 - m.uniformity, norm = 1 / (1 - U1 / 3)
  const per = {}
  const st = { obj: 0, objArea: 0, hit: 0, lost: 0, zone: 0, area: 0, min: Infinity, max: 0, pxSum: 0, cosSum: 0, bySurf: {}, depthSum: 0 }
  for (const s of ctx.surfaces) {
    const n = s.mask.length
    let lux = null, px = null, shadow = null, fluxS = 0, areaS = 0
    const gk = s.kind === 'object' ? ROLE_GAIN[s.role] ?? 1 : 1
    for (let i = 0; i < n; i++) {
      const m0 = s.mask[i]
      if (!m0) continue
      const P = { x: s.pos[i * 3], y: s.pos[i * 3 + 1], z: s.pos[i * 3 + 2] }
      const dx = P.x - O.x, dy = P.y - O.y, dz = P.z - O.z
      const z = dx * F.x + dy * F.y + dz * F.z
      if (z <= 1) continue
      const ux = (dx * R.x + dy * R.y + dz * R.z) / z
      if (ux < -tw / 2 || ux > tw / 2) continue
      const vy = (dx * U.x + dy * U.y + dz * U.z) / z
      if (vy < vlo || vy > vlo + th) continue
      const d = Math.hypot(dx, dy, dz)
      const cosT = -(dx * s.nrm[i * 3] + dy * s.nrm[i * 3 + 1] + dz * s.nrm[i * 3 + 2]) / d
      if (cosT <= 1e-4) continue
      if (ctx.occ.blocked(O, P, s.kind === 'wall' ? s.facet[i % s.cols] : null)) {
        if (isSurf(m0)) { shadow = shadow || new Uint8Array(n); shadow[i] = 1 }
        continue
      }
      const cosA = z / d
      const a = ux / tw, b = (vy - vlo) / th - 0.5
      const prof = (1 - U1 * (a * a + b * b) * 2) * norm
      const E0 = k * prof / (z * z) * cosT / cosA, E = E0 * gk
      const cellM2 = s.cellArea / 1e4
      if (isLost(m0)) { st.lost += E * cellM2; continue }
      lux = lux || new Float32Array(n); px = px || new Float32Array(n)
      lux[i] = E; px[i] = Math.sqrt(kpx / (z * z) * cosT / cosA)
      if (s.kind === 'object') { st.obj += E0 * cellM2; st.objArea += s.cellArea; continue }
      if (m0 === M_ZONE) st.zone += s.cellArea
      fluxS += E * cellM2; areaS += s.cellArea
      st.min = Math.min(st.min, E); st.max = Math.max(st.max, E)
      st.pxSum += px[i] * s.cellArea; st.cosSum += cosT * s.cellArea; st.depthSum += z * s.cellArea
    }
    if (lux || shadow) per[s.id] = { lux, px, shadow }
    if (areaS) { st.bySurf[s.id] = { flux: fluxS, area: areaS }; st.hit += fluxS; st.area += areaS }
  }
  const main = Object.entries(st.bySurf).sort((a, b) => b[1].flux - a[1].flux)[0]
  const out = {
    id: p.id, name: p.name, model: m.id, modelName: m.name, known: m.known, flux,
    hitFrac: flux ? st.hit / flux : 0, lostFrac: flux ? st.lost / flux : 0,
    objectFrac: flux ? st.obj / flux : 0, objectArea: st.objArea / 1e4,
    blockedFrac: flux ? Math.max(0, 1 - (st.hit + st.lost + st.obj) / flux) : 0,
    area: st.area / 1e4, zoneArea: st.zone / 1e4,
    luxMin: st.area ? st.min : 0, luxAvg: st.area ? st.hit / (st.area / 1e4) : 0, luxMax: st.max,
    pxcm: st.area ? st.pxSum / st.area : 0, cosAvg: st.area ? st.cosSum / st.area : 0,
    main: main ? main[0] : null,
    surfaces: Object.fromEntries(Object.entries(st.bySurf).map(([k, v]) => [k, { flux: v.flux, area: v.area / 1e4, share: flux ? v.flux / flux : 0 }])),
  }
  const depth = st.area ? st.depthSum / st.area : 0
  out.image = { w: depth * tw, h: depth * th, depth }
  if (main) {
    const s = ctx.surfaces.find(x => x.id === main[0])
    out.mainKind = s.kind
    out.lum = s.rho * out.surfaces[main[0]].flux / out.surfaces[main[0]].area / Math.PI
  } else { out.mainKind = null; out.lum = 0 }
  return { stats: out, per }
}

// ---- Sensors --------------------------------------------------------------------------------------

/**
 * Sensor frame. Upside down (`flip`) turns the image 180° about the optical axis: the field of
 * view is symmetric, so the coverage is the same; the depth image is rotated in software.
 */
export function sensorFrame(s, override) {
  const m = sensorModel(s.model, override)
  const B = basis(s.yaw, s.pitch, s.roll || 0)
  const R = s.flip ? neg(B.r) : B.r, U = s.flip ? neg(B.u) : B.u
  return { model: m, O: { x: s.x, y: s.y, z: s.height }, F: B.f, R, U,
    th: Math.tan(m.fov[0] * Math.PI / 360), tv: Math.tan(m.fov[1] * Math.PI / 360) }
}

/** 0 = outside the frustum or blocked, 1 = seen, 2 = too close, 3 = too far. */
function classify(fr, occ, P) {
  const dx = P.x - fr.O.x, dy = P.y - fr.O.y, dz = P.z - fr.O.z
  const z = dx * fr.F.x + dy * fr.F.y + dz * fr.F.z
  if (z <= 1) return 0
  if (Math.abs((dx * fr.R.x + dy * fr.R.y + dz * fr.R.z) / z) > fr.th) return 0
  if (Math.abs((dx * fr.U.x + dy * fr.U.y + dz * fr.U.z) / z) > fr.tv) return 0
  if (occ.blocked(fr.O, P, null)) return 0
  if (z < fr.model.range[0]) return 2
  if (z > fr.model.range[1]) return 3
  return 1
}

function evalSensor(ctx, s, override) {
  const fr = sensorFrame(s, override)
  const floor = ctx.surfaces.find(x => x.kind === 'floor')
  const fl = new Uint8Array(floor.mask.length)
  let floorSeen = 0, floorClose = 0, floorNear = Infinity
  for (let i = 0; i < fl.length; i++) {
    if (floor.mask[i] !== M_SURF) continue
    const P = { x: floor.pos[i * 3], y: floor.pos[i * 3 + 1], z: 0 }
    const c = fl[i] = classify(fr, ctx.occ, P)
    if (c === 1) { floorSeen += floor.cellArea; floorNear = Math.min(floorNear, dist(P, fr.O)) }
    else if (c === 2) floorClose += floor.cellArea
  }
  const slices = ctx.slices.map(sl => {
    const n = sl.pts.length / 2, cls = new Uint8Array(n)
    let seen = 0, close = 0
    for (let i = 0; i < n; i++) {
      const c = cls[i] = classify(fr, ctx.occ, { x: sl.pts[i * 2], y: sl.pts[i * 2 + 1], z: sl.z })
      if (c === 1) seen += sl.cellArea; else if (c === 2) close += sl.cellArea
    }
    return { z: sl.z, cls, seen: seen / 1e4, close: close / 1e4 }
  })
  const m = fr.model
  return {
    stats: {
      id: s.id, name: s.name, model: m.id, modelName: m.name, supported: m.supported,
      motorExceeded: m.motor > 0 && Math.abs(s.pitch) > m.motor,
      floor: floorSeen / 1e4, floorClose: floorClose / 1e4, /* horizontal distance (cm) to the nearest floor point seen */ floorNear: isFinite(floorNear) ? floorNear : null,
      slices: slices.map(({ z, seen, close }) => ({ z, seen, close })),
    },
    floor: fl, slices: slices.map(x => x.cls),
  }
}

// ---- Whole document (with a per-device cache for incremental recomputes) --------------------------

const cache = new Map()
let ctxCache = null
const remember = (k, v) => { cache.set(k, v); if (cache.size > 64) cache.delete(cache.keys().next().value); return v }

export function clearCache() { cache.clear(); ctxCache = null }

/**
 * Runs the whole simulation. Returns plain data (typed arrays per surface) for the heat-maps, and
 * stats/metrics/warnings for the panel. Devices whose pose/model didn't change come from the cache.
 */
export function simulate(doc, opt = {}) {
  const t0 = Date.now()
  const gk = geometryKey(doc) + '|' + (opt.step || '')
  const ctx = ctxCache && ctxCache.gk === gk ? ctxCache : (cache.clear(), ctxCache = Object.assign(prepare(doc, opt), { gk }))
  let hits = 0
  const dev = (kind, d, extra, fn) => {
    const k = kind + JSON.stringify([d, extra])
    if (cache.has(k)) { hits++; return cache.get(k) }
    return remember(k, fn())
  }
  const P = doc.projectors.map(p => dev('p', { ...p, name: '' }, [projectorModel(doc, p.model), doc.settings.lumens], () => evalProjector(ctx, doc, p)))
  P.forEach((r, i) => { r.stats = { ...r.stats, name: doc.projectors[i].name, id: doc.projectors[i].id } })
  const override = ''
  const runSensors = ov => doc.sensors.map(s => {
    const r = dev('s', { ...s, name: '' }, ov, () => evalSensor(ctx, s, ov))
    return { ...r, stats: { ...r.stats, name: s.name, id: s.id } }
  })
  const S = runSensors(override)
  const fields = combineLight(ctx, doc, P)
  const sens = combineSensors(ctx, S)
  const compare = {}
  if (doc.sensors.length) for (const v of ['kinect_v1', 'kinect_v2']) compare[v] = override === v ? sens.summary : combineSensors(ctx, runSensors(v)).summary
  const overlaps = fields.__overlaps
  delete fields.__overlaps
  const room = roomMetrics(ctx, doc, fields, P)
  const res = {
    step: ctx.step, ms: 0, cached: hits,
    room, overlaps, projectors: P.map(r => r.stats), sensors: S.map(r => r.stats), sensorSummary: sens.summary, compare,
    surfaces: ctx.surfaces.map(s => ({
      id: s.id, kind: s.kind, wall: s.wall, cols: s.cols, rows: s.rows, du: s.du, dv: s.dv, bb: s.bb, length: s.length,
      height: s.height, rho: s.rho, mask: s.mask, obstacle: s.obstacle, part: s.part, z0: s.z0, ...fields[s.id], sensor: s.kind === 'floor' ? sens.floor : null,
    })),
    slices: ctx.slices.map((sl, j) => ({ z: sl.z, pts: sl.pts, count: sens.slices[j], ir: sens.ir[j] })),
  }
  res.warnings = warnings(ctx, doc, res)
  res.ms = Date.now() - t0
  return res
}

/** '#RRGGBB' → linear RGB (sRGB transfer removed), so coloured light adds up physically. */
export function linearRGB(hex) {
  const v = parseInt((hex || '#ffffff').slice(1), 16)
  return [(v >> 16) & 255, (v >> 8) & 255, v & 255].map(c => { c /= 255; return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4) })
}

/**
 * Per-surface fields. `rgb` (3 floats per sample) is the coloured luminance: Σ over projectors of
 * its identification colour (linear, normalised to luma 1) × its luminance in cd/m². Shadows are
 * already per projector, overlaps add (cyan + amber → whitish): the realistic 3D view paints it.
 */
function combineLight(ctx, doc, P) {
  const out = {}, pairs = {}
  const cols = P.map((r, j) => {
    const c = linearRGB(doc.projectors[j]?.color), Y = 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2]
    return Y > 0 ? c.map(x => x / Y) : [1, 1, 1]
  })
  for (const s of ctx.surfaces) {
    const n = s.mask.length, k = s.rho / Math.PI
    const lux = new Float32Array(n), lum = new Float32Array(n), px = new Float32Array(n), rgb = new Float32Array(n * 3)
    const count = new Uint8Array(n), shadow = new Uint8Array(n)
    P.forEach((r, j) => {
      const f = r.per[s.id]
      if (!f) return
      const c = cols[j]
      if (f.lux) for (let i = 0; i < n; i++) {
        const e = f.lux[i]
        if (!(e > 0)) continue
        lux[i] += e; count[i]++; if (f.px[i] > px[i]) px[i] = f.px[i]
        const L = k * e
        rgb[i * 3] += c[0] * L; rgb[i * 3 + 1] += c[1] * L; rgb[i * 3 + 2] += c[2] * L
      }
      if (f.shadow) for (let i = 0; i < n; i++) if (f.shadow[i]) shadow[i] = 1
    })
    for (let i = 0; i < n; i++) { lum[i] = k * lux[i]; if (count[i]) shadow[i] = 0 }
    out[s.id] = { lux, lum, px, count, shadow, rgb }
    // Pairwise overlaps (plan image-drag 5.1): area and how much brighter the overlap is than the
    // brighter of the two alone.
    const L = P.map(r => r.per[s.id]?.lux || null)
    for (let i = 0; i < n; i++) {
      if (count[i] < 2 || !isSurf(s.mask[i])) continue
      for (let a = 0; a < L.length; a++) {
        const ea = L[a] ? L[a][i] : 0
        if (!(ea > 0)) continue
        for (let b = a + 1; b < L.length; b++) {
          const eb = L[b] ? L[b][i] : 0
          if (!(eb > 0)) continue
          const key = a + ',' + b, o = pairs[key] || (pairs[key] = { a, b, area: 0, ratio: 0, surf: {} })
          o.area += s.cellArea; o.ratio += (ea + eb) / Math.max(ea, eb) * s.cellArea; o.surf[s.id] = (o.surf[s.id] || 0) + s.cellArea
        }
      }
    }
  }
  out.__overlaps = Object.values(pairs).map(o => {
    const A = P[o.a].stats, B = P[o.b].stats, area = o.area / 1e4
    return { a: A.name, b: B.name, area, ratio: o.ratio / o.area, surface: Object.entries(o.surf).sort((x, y) => y[1] - x[1])[0][0],
      stacked: area > 0.9 * Math.min(A.area || Infinity, B.area || Infinity) }
  }).filter(o => o.area > 0.005).sort((x, y) => y.area - x.area)
  return out
}

function combineSensors(ctx, S) {
  const floor = ctx.surfaces.find(x => x.kind === 'floor')
  const fcount = new Uint8Array(floor.mask.length)
  let floorArea = 0, floorSeen = 0
  for (let i = 0; i < fcount.length; i++) {
    if (floor.mask[i] !== M_SURF) continue
    floorArea += floor.cellArea
    for (const r of S) if (r.floor[i] === 1) fcount[i]++
    if (fcount[i]) floorSeen += floor.cellArea
  }
  const ir = [], slices = [], sliceSummary = []
  ctx.slices.forEach((sl, j) => {
    const n = sl.pts.length / 2, cnt = new Uint8Array(n), irc = new Uint8Array(n)
    let seen = 0, close = 0, overlap = 0
    for (let i = 0; i < n; i++) {
      let interf = 0, anyClose = false
      for (const r of S) {
        const c = r.slices[j][i]
        if (c === 1) { cnt[i]++; if (sensorModel(r.stats.model).interferes) interf++ }
        else if (c === 2) anyClose = true
      }
      if (cnt[i]) seen++
      else if (anyClose) close++
      if (interf >= 2) { irc[i] = 1; overlap++ }
    }
    slices.push(cnt); ir.push(irc)
    sliceSummary.push({ z: sl.z, pct: n ? seen / n : 0, close: close * sl.cellArea / 1e4, overlap: overlap * sl.cellArea / 1e4 })
  })
  const vol = sliceSummary.length ? sliceSummary.reduce((a, b) => a + b.pct, 0) / sliceSummary.length : 0
  // Pairwise IR overlap (structured light only) at body height (100 cm when present).
  const pairs = []
  const j100 = ctx.slices.findIndex(s => s.z === 100)
  if (j100 >= 0) for (let a = 0; a < S.length; a++) for (let b = a + 1; b < S.length; b++) {
    const ma = sensorModel(S[a].stats.model), mb = sensorModel(S[b].stats.model)
    let n = 0
    const A = S[a].slices[j100], B = S[b].slices[j100]
    for (let i = 0; i < A.length; i++) if (A[i] === 1 && B[i] === 1) n++
    if (n) pairs.push({ a: S[a].stats.name, b: S[b].stats.name, area: n * ctx.slices[j100].cellArea / 1e4, strong: ma.interferes && mb.interferes })
  }
  return {
    floor: fcount, slices, ir,
    summary: { floor: floorSeen / 1e4, floorPct: floorArea ? floorSeen / floorArea : 0, slices: sliceSummary, volume: vol, pairs },
  }
}

function roomMetrics(ctx, doc, fields, P) {
  let wallArea = 0, wallLit = 0, perLit = 0, floorArea = 0, floorLit = 0, ceilLit = 0, overlap = 0, shadow = 0, objLit = 0
  let lostWindowFlux = 0
  for (const r of P) lostWindowFlux += r.stats.lostFrac * r.stats.flux
  const colLit = {}
  for (const s of ctx.surfaces) {
    const f = fields[s.id]
    if (s.kind === 'wall') {
      const lit = colLit[s.wall] = new Uint8Array(s.cols)
      for (let i = 0; i < s.mask.length; i++) {
        if (!isSurf(s.mask[i])) continue
        wallArea += s.cellArea
        if (f.count[i]) { wallLit += s.cellArea; lit[i % s.cols] = 1 }
      }
      for (let c = 0; c < s.cols; c++) if (lit[c]) perLit += s.du
    } else if (s.kind === 'object') {
      for (let i = 0; i < s.mask.length; i++) if (f.count[i]) objLit += s.cellArea
      continue
    } else {
      for (let i = 0; i < s.mask.length; i++) {
        if (!isSurf(s.mask[i])) continue
        if (s.kind === 'floor') { floorArea += s.cellArea; if (f.count[i]) floorLit += s.cellArea }
        else if (f.count[i]) ceilLit += s.cellArea
      }
    }
    for (let i = 0; i < s.mask.length; i++) {
      if (f.count[i] >= 2) overlap += s.cellArea
      if (f.shadow[i]) shadow += s.cellArea
    }
  }
  // Angle covered as seen from the viewer: 0.5° steps, horizontal rays to the walls.
  const v = viewerPoint(ctx, doc)
  let covered = 0
  const steps = 720
  const arcs = []
  for (let k = 0; k < steps; k++) {
    const a = 2 * Math.PI * k / steps
    const hit = castRay(ctx.ws, ctx.height, [], v, { x: Math.cos(a), y: Math.sin(a), z: 0 })
    let on = false
    if (hit && hit.surface === 'wall') {
      const s = ctx.surfaces[hit.wall], fct = hit.facet
      const sAlong = fct.s0 + dist(fct.a, hit.point)
      const c = Math.min(s.cols - 1, Math.max(0, Math.floor(sAlong / s.du)))
      on = !!colLit[hit.wall][c]
    }
    if (on) covered++
    arcs.push(on ? 1 : 0)
  }
  return {
    perimeter: ctx.per / 100, wallArea: wallArea / 1e4, floorArea: floorArea / 1e4,
    perimeterPct: ctx.per ? perLit / ctx.per : 0, wallPct: wallArea ? wallLit / wallArea : 0,
    floorPct: floorArea ? floorLit / floorArea : 0, wallLit: wallLit / 1e4, floorLit: floorLit / 1e4, ceilingLit: ceilLit / 1e4,
    overlap: overlap / 1e4, shadow: shadow / 1e4, angle: covered * 360 / steps, arcs, viewer: v,
    lostWindow: lostWindowFlux, objectLit: objLit / 1e4,
  }
}

/** The viewer point: the document's, else the outline's centroid (if inside), at 160 cm. */
export function viewerPoint(ctx, doc) {
  if (doc.settings.viewer) return { ...doc.settings.viewer }
  let cx = 0, cy = 0, a = 0
  const p = ctx.poly
  for (let i = 0; i < p.length; i++) {
    const q = p[(i + 1) % p.length], c = p[i].x * q.y - q.x * p[i].y
    a += c; cx += (p[i].x + q.x) * c; cy += (p[i].y + q.y) * c
  }
  const c = a ? { x: cx / (3 * a), y: cy / (3 * a) } : { x: 0, y: 0 }
  if (!pointInPolygon(c, p)) { c.x = p[0].x; c.y = p[0].y }
  return { x: c.x, y: c.y, z: Math.min(160, ctx.height - 1) }
}

// ---- Warnings (keys + parameters; the page translates them) ---------------------------------------

function warnings(ctx, doc, res) {
  const W = []
  const P = res.projectors, S = res.sensors
  for (const p of doc.projectors) {
    if (!pointInPolygon(p, ctx.poly) || p.height <= 0 || p.height >= ctx.height) W.push({ key: 'w_proj_outside', name: p.name })
  }
  for (const p of P) {
    if (!p.known) W.push({ key: 'w_unknown_model', name: p.name })
    if (!p.area) { W.push({ key: 'w_no_hit', name: p.name }); continue }
    if (p.lostFrac > 0.05) W.push({ key: 'w_window', name: p.name, pct: Math.round(p.lostFrac * 100) })
    if (p.blockedFrac > 0.1) W.push({ key: 'w_blocked', name: p.name, pct: Math.round(p.blockedFrac * 100) })
    if (p.zoneArea > 0.01) W.push({ key: 'w_zone', name: p.name, area: p.zoneArea })
    const spill = Object.entries(p.surfaces).filter(([k, v]) => k !== p.main && v.share > 0.1)
    if (spill.length) W.push({ key: 'w_spill', name: p.name, surfaces: spill.map(([k]) => k) })
    if (p.cosAvg < 0.6) W.push({ key: 'w_oblique', name: p.name, deg: Math.round(deg(Math.acos(p.cosAvg))) })
    if (p.lum < 10) W.push({ key: 'w_dim', name: p.name, lum: p.lum })
    if (doc.settings.ambient_lux > 0 && p.luxAvg / doc.settings.ambient_lux < 3) W.push({ key: 'w_washed', name: p.name, ratio: (p.luxAvg + doc.settings.ambient_lux) / doc.settings.ambient_lux })
  }
  // Brightness mismatch among projectors whose main surface is of the same kind.
  for (const kind of ['wall', 'floor', 'ceiling']) {
    const g = P.filter(p => p.mainKind === kind && p.lum > 0)
    if (g.length < 2) continue
    const lo = g.reduce((a, b) => (b.lum < a.lum ? b : a)), hi = g.reduce((a, b) => (b.lum > a.lum ? b : a))
    const stacked = (res.overlaps || []).some(o => o.stacked && [o.a, o.b].includes(hi.name) && [o.a, o.b].includes(lo.name))
    if (hi.lum / lo.lum > 1.3 && !stacked) W.push({ key: 'w_mismatch', a: hi.name, b: lo.name, ratio: hi.lum / lo.lum, kind })
  }
  for (const p of P) {
    const g = P.filter(q => q.mainKind === p.mainKind && q.lum > 0)
    const lo = g.length ? Math.min(...g.map(q => q.lum)) : 0
    const dp = doc.projectors.find(x => x.id === p.id)
    p.suggestedGain = p.lum > 0 && lo > 0 ? Math.round(dp.gain * lo / p.lum * 100) / 100 : dp.gain
  }
  for (const s of doc.sensors) if (!pointInPolygon(s, ctx.poly) || s.height <= 0 || s.height >= ctx.height) W.push({ key: 'w_sensor_outside', name: s.name })
  if (S.some(s => !s.supported)) W.push({ key: 'w_v2_unsupported' })
  for (const s of S) {
    if (s.motorExceeded) W.push({ key: 'w_motor', name: s.name, pitch: doc.sensors.find(x => x.id === s.id).pitch })
    const head = s.slices.find(x => x.z === 170)
    if (head && head.close > 0.1) W.push({ key: 'w_head_close', name: s.name, area: head.close })
    if (!s.floor && !s.slices.some(x => x.seen > 0)) W.push({ key: 'w_sensor_blind', name: s.name })
  }
  for (const pr of res.sensorSummary.pairs) if (pr.area > 0.05) W.push({ key: pr.strong ? 'w_ir' : 'w_ir_soft', a: pr.a, b: pr.b, area: pr.area })
  if (doc.sensors.length > Math.max(doc.projectors.length, 0)) W.push({ key: 'w_usb', k: doc.sensors.length, p: doc.projectors.length })
  return W
}
