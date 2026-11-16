// Polyorama Planner – the `polyorama.room3d` document (plan planner-3d v2, D2 / 1.1).
// One JSON document describes a room, its openings, obstacles, projectors and Kinects. Every
// edit produces a new document (undo = keep the old one). Pure JS: page, worker and tests.

import { walls, outlinePolygon, signedArea, selfIntersects, pointInPolygon, perimeter, dist, lerp, pointAlong, rad } from './geom.js'

export const FORMAT = 'polyorama.room3d'
export const VERSION = 2
export const MAX_PROJECTORS = 10
export const MAX_SENSORS = 10

/** Identification colours of the projectors (same order as the web UI accents). */
export const DEVICE_COLORS = ['#3FD8E8', '#FFB54A', '#FF5CA8', '#A6E86B', '#A88BFF', '#5A9BFF', '#FF8A5C', '#5CFFC8', '#E8E05C', '#C8C8C8']
export const EXAMPLES = ['rig', 'lroom', 'basement']
/** A hung device sits this far below the ceiling (lens height) when it is first hung. */
export const HANG_GAP = 25
export const STAND_HEIGHT = 120
const isColor = c => typeof c === 'string' && /^#[0-9a-f]{6}$/i.test(c)

/** First palette colour not used by another projector. */
export function nextColor(projectors) {
  const used = new Set(projectors.map(p => (p.color || '').toUpperCase()))
  return DEVICE_COLORS.find(c => !used.has(c)) || DEVICE_COLORS[projectors.length % DEVICE_COLORS.length]
}

/**
 * Mount drives the orientation (plan UX D1): hanging from the ceiling turns the device upside
 * down and lifts it to `ceiling − 25 cm`; back on a tripod it stands upright at 120 cm. Mutates.
 */
export function setMount(dv, mount, roomHeight) {
  if (dv.mount === mount) return dv
  dv.mount = mount
  if (mount === 'hang') { dv.flip = true; dv.height = Math.max(0, roomHeight - HANG_GAP) }
  else { dv.flip = false; dv.height = Math.min(STAND_HEIGHT, roomHeight - 1) }
  return dv
}

/** Reflectance presets (fraction of light a matte surface sends back). Editable per document. */
export const MATERIALS = {
  white: 0.80, light_grey: 0.60, beige: 0.55, wood_floor: 0.30, tiles_light: 0.50, carpet_dark: 0.10, dark: 0.10,
}

export const OPENING_KINDS = ['door', 'window', 'passage', 'zone']
export const OBSTACLE_KINDS = ['pillar', 'beam', 'furniture', 'person']
export const ROLES = ['continue', 'black', 'dim', 'outline']

let seq = 0
export const newId = p => `${p}${Date.now().toString(36)}${(seq++).toString(36)}`

export function emptyDoc() {
  return normalize({
    format: FORMAT, version: VERSION, name: '',
    room: { height: 250, corners: [], floor_mat: 'wood_floor', ceiling_mat: 'white', wall_mat: 'white' },
    openings: [], obstacles: [], projectors: [], sensors: [], custom_models: [],
    materials: { ...MATERIALS },
    settings: { lumens: 'estimate', ambient_lux: 0, viewer: null },
  })
}

const num = (v, d) => (typeof v === 'number' && isFinite(v) ? v : (v != null && v !== '' && isFinite(+v) ? +v : d))

/** Fills defaults, coerces numbers, makes the outline counter-clockwise. Never throws. */
export function normalize(input) {
  const d = migrate(JSON.parse(JSON.stringify(input || {})))
  d.format = FORMAT; d.version = VERSION
  d.name = typeof d.name === 'string' ? d.name : ''
  const r = d.room = d.room || {}
  r.height = num(r.height, 250)
  r.wall_mat = r.wall_mat || 'white'; r.floor_mat = r.floor_mat || 'wood_floor'; r.ceiling_mat = r.ceiling_mat || 'white'
  r.corners = (r.corners || []).map(c => ({ x: num(c.x, 0), y: num(c.y, 0), bulge: num(c.bulge, 0), ...(c.mat ? { mat: c.mat } : {}) }))
  d.materials = { ...MATERIALS, ...(d.materials || {}) }
  d.openings = (d.openings || []).map(o => ({
    id: o.id || newId('o'), kind: OPENING_KINDS.includes(o.kind) ? o.kind : 'door', wall: num(o.wall, 0) | 0,
    offset: num(o.offset, 0), width: num(o.width, 90), sill: num(o.sill, 0), height: num(o.height, 205),
  }))
  d.obstacles = (d.obstacles || []).map(o => ({
    id: o.id || newId('b'), kind: OBSTACLE_KINDS.includes(o.kind) ? o.kind : 'furniture', name: o.name || '',
    shape: ['rect', 'circle', 'polygon'].includes(o.shape) ? o.shape : 'rect',
    x: num(o.x, 0), y: num(o.y, 0), w: num(o.w, 40), d: num(o.d, 40), r: num(o.r, 20), rot: num(o.rot, 0),
    zmin: num(o.zmin, 0), zmax: num(o.zmax, 100), ...(o.pts ? { pts: o.pts.map(p => ({ x: num(p.x, 0), y: num(p.y, 0) })) } : {}),
    ...(o.kind === 'person' ? { facing: num(o.facing, 0) } : {}),
    ...(o.mat ? { mat: String(o.mat) } : {}),
    // Projection role of the object's faces (plan overlaps-objects B4): continue the picture across
    // it, black it out, dim it, or outline it (projection mapping).
    ...(o.kind !== 'person' && ROLES.includes(o.role) && o.role !== 'continue' ? { role: o.role } : {}),
  }))
  const ps = (d.projectors || []).slice(0, MAX_PROJECTORS)
  const used = []
  d.projectors = ps.map((p, i) => {
    const color = isColor(p.color) ? p.color.toUpperCase() : nextColor([...used, ...ps.slice(i + 1).filter(q => isColor(q.color))])
    used.push({ color })
    return {
      id: p.id || newId('p'), name: p.name || `P${i + 1}`, model: p.model || 'hy300', color,
      x: num(p.x, 0), y: num(p.y, 0), height: num(p.height, 120), mount: p.mount === 'hang' ? 'hang' : 'stand',
      yaw: num(p.yaw, 0), pitch: num(p.pitch, 0), roll: num(p.roll, 0), flip: !!p.flip, portrait: !!p.portrait,
      gain: Math.max(0, Math.min(1, num(p.gain, 1))),
      // Unit this projector stands for in the real cluster (Apply to my room, L1).
      ...(typeof p.unit === 'string' && /^[A-Za-z0-9_-]{1,64}$/.test(p.unit) ? { unit: p.unit } : {}),
      // What its unit's own sensors filled in already, once per link (room-auto RA3, measured.js).
      // `at`: where it was put by itself, from the wall its picture is on (RA5): a guess until it is moved.
      ...(p.auto && typeof p.auto === 'object' && p.auto.unit === p.unit && (p.auto.tilt || p.auto.side || Array.isArray(p.auto.at))
        ? { auto: { unit: p.unit, ...(p.auto.tilt ? { tilt: 1 } : {}), ...(p.auto.side ? { side: 1 } : {}),
          ...(Array.isArray(p.auto.at) && p.auto.at.length === 2 && p.auto.at.every(v => typeof v === 'number' && isFinite(v)) ? { at: p.auto.at } : {}) } } : {}),
      // Image drag (plan image-drag 1.6): how a resize is made, digital zoom, optical throw.
      ...(p.resize === 'zoom' ? { resize: 'zoom' } : {}),
      ...(num(p.zoom, 1) < 1 ? { zoom: Math.max(0.25, num(p.zoom, 1)) } : {}),
      ...(num(p.throw, 0) > 0 ? { throw: num(p.throw, 0) } : {}),
    }
  })
  d.sensors = (d.sensors || []).slice(0, MAX_SENSORS).map((s, i) => ({
    id: s.id || newId('k'), name: s.name || `K${i + 1}`, model: s.model || 'kinect_v1',
    x: num(s.x, 0), y: num(s.y, 0), height: num(s.height, 120), mount: s.mount === 'hang' ? 'hang' : 'stand',
    yaw: num(s.yaw, 0), pitch: num(s.pitch, 0), roll: num(s.roll, 0), flip: !!s.flip,
    // Unit whose Kinect this is (Apply to walls sets that unit's Kinect placement).
    ...(typeof s.unit === 'string' && /^[A-Za-z0-9_-]{1,64}$/.test(s.unit) ? { unit: s.unit } : {}),
  }))
  d.custom_models = (d.custom_models || []).filter(m => m && m.id).map(cleanModel)
  const st = d.settings = d.settings || {}
  st.lumens = ['claimed', 'estimate', 'measured'].includes(st.lumens) ? st.lumens : 'estimate'
  st.ambient_lux = Math.max(0, num(st.ambient_lux, 0))
  st.viewer = st.viewer && isFinite(st.viewer.x) ? { x: +st.viewer.x, y: +st.viewer.y, z: num(st.viewer.z, 160) } : null
  delete st.sensor_model
  st.snap = st.snap !== false
  st.blend = Math.max(0, Math.min(30, num(st.blend, 0)))
  // Wall that is "front" for the Easy layout (index; null = the wall with most images).
  st.front = Number.isInteger(st.front) && st.front >= 0 ? st.front : null
  // Real projectors that were given a marker by themselves once (room-auto RA5): one deleted on purpose stays deleted.
  const placed = Array.isArray(st.placed) ? [...new Set(st.placed.filter(u => typeof u === 'string' && /^[A-Za-z0-9_-]{1,64}$/.test(u)))].slice(0, 64) : []
  if (placed.length) st.placed = placed; else delete st.placed
  if (r.corners.length >= 3 && signedArea(r.corners) < 0) reverseOutline(d)
  return d
}

/**
 * Version hook. v1 → v2: sensors gain roll/flip (default upright), projectors gain a colour
 * (assigned in palette order by normalize), the global "Kinects as" override
 * (`settings.sensor_model`) is dropped without touching any device, people gain `facing`.
 */
export function migrate(d) {
  if (!d || typeof d !== 'object') return {}
  if (d.version && d.version > VERSION) d._newer = true
  if ((d.version || 1) < 2 && d.settings) delete d.settings.sensor_model
  return d
}

export function cleanModel(m) {
  return {
    id: String(m.id), kind: 'projector', name: String(m.name || 'Custom').slice(0, 60), custom: true,
    res: [Math.max(1, num(m.res?.[0], 1920) | 0), Math.max(1, num(m.res?.[1], 1080) | 0)],
    throw_ratio: Math.max(0.1, num(m.throw_ratio, 1.2)), offset: Math.max(-100, Math.min(200, num(m.offset, 100))),
    lumens: { claimed: Math.max(0, num(m.lumens?.claimed, 300)), estimate: Math.max(0, num(m.lumens?.estimate ?? m.lumens?.claimed, 300)), measured: m.lumens?.measured ?? null },
    uniformity: Math.max(0.3, Math.min(1, num(m.uniformity, 0.8))),
    ...(Array.isArray(m.throw_range) && num(m.throw_range[0], 0) > 0 && num(m.throw_range[1], 0) > num(m.throw_range[0], 0)
      ? { throw_range: [num(m.throw_range[0], 0), num(m.throw_range[1], 0)], throw_ratio: Math.max(num(m.throw_range[0], 0), Math.min(num(m.throw_range[1], 0), Math.max(0.1, num(m.throw_ratio, 1.2)))) } : {}),
  }
}

/** Reverses a clockwise outline; edge properties and openings follow their wall. */
function reverseOutline(d) {
  const cs = d.room.corners, n = cs.length
  const ws = walls(d.room)
  const lens = ws.map(w => w.length)
  // New corner order: c0, c(n-1), ..., c1. New wall j (c'_j → c'_{j+1}) is old wall (n-1-j) reversed.
  const nc = [cs[0], ...cs.slice(1).reverse()].map(c => ({ x: c.x, y: c.y }))
  for (let j = 0; j < n; j++) {
    const old = cs[(n - 1 - j + n) % n]
    nc[j].bulge = old.bulge || 0              // outward stays outward (sign is relative to the interior)
    if (old.mat) nc[j].mat = old.mat
  }
  for (const o of d.openings) {
    const ow = o.wall, j = (n - 1 - ow + n) % n
    o.offset = Math.max(0, lens[ow] - o.offset - o.width); o.wall = j
  }
  d.room.corners = nc
}

/** Readable problems that block simulation (errors) or deserve a note (warnings). */
export function validate(d) {
  const errors = [], warnings = []
  const r = d.room
  if (r.corners.length < 3) errors.push({ key: 'err_corners' })
  if (r.height < 100 || r.height > 1500) errors.push({ key: 'err_height' })
  if (r.corners.length >= 3) {
    const ws = walls(r)
    if (selfIntersects(outlinePolygon(ws))) errors.push({ key: 'err_self' })
    for (const w of ws) if (w.length < 1) errors.push({ key: 'err_short_wall', n: w.i + 1 })
    for (const o of d.openings) {
      const w = ws[o.wall]
      if (!w) { errors.push({ key: 'err_opening_wall' }); continue }
      if (o.offset < -0.5 || o.offset + o.width > w.length + 0.5) warnings.push({ key: 'warn_opening_outside', n: o.wall + 1 })
      if (o.sill + o.height > r.height + 0.5) warnings.push({ key: 'warn_opening_tall', n: o.wall + 1 })
    }
    const poly = outlinePolygon(ws)
    for (const dv of [...d.projectors, ...d.sensors]) {
      if (!pointInPolygon(dv, poly) || dv.height < 0 || dv.height > r.height) warnings.push({ key: 'warn_outside', name: dv.name })
    }
  }
  if (d.projectors.length > MAX_PROJECTORS) errors.push({ key: 'err_max_projectors' })
  if (d.sensors.length > MAX_SENSORS) errors.push({ key: 'err_max_sensors' })
  if (d._newer) warnings.push({ key: 'warn_newer' })
  return { errors, warnings }
}

// ---- Room templates -----------------------------------------------------------------------------

const corner = (x, y) => ({ x, y, bulge: 0 })

export function rectRoom(w, d) { return [corner(0, 0), corner(w, 0), corner(w, d), corner(0, d)] }

/** L: a w×d rectangle without its north-east cw×cd corner. */
export function lRoom(w, d, cw = Math.round(w * 0.4), cd = Math.round(d * 0.4)) {
  return [corner(0, 0), corner(w, 0), corner(w, d - cd), corner(w - cw, d - cd), corner(w - cw, d), corner(0, d)]
}

/** U: a w×d rectangle with a cw×cd notch in the middle of the north wall. */
export function uRoom(w, d, cw = Math.round(w * 0.34), cd = Math.round(d * 0.45)) {
  const x0 = Math.round((w - cw) / 2)
  return [corner(0, 0), corner(w, 0), corner(w, d), corner(x0 + cw, d), corner(x0 + cw, d - cd), corner(x0, d - cd), corner(x0, d), corner(0, d)]
}

export function withRoom(doc, corners, height) {
  return normalize({ ...doc, room: { ...doc.room, corners, height: height ?? doc.room.height }, openings: [] })
}

/**
 * Examples used by the docs, the tests and the screenshots:
 *  - `rig`: the owner's room from plan 360-rig v1, option C (6 × 5 m, a central box 2 m from the
 *    north wall: 4 inverted HY300 on the walls, an HY450 Max on the floor, 4 + 1 Kinect v1);
 *  - `lroom`: an L-room with a door, a window, a pillar, two projectors on one wall, a corner Kinect.
 */
export function example(name) {
  if (name === 'basement') return basementExample()
  if (name === 'lroom') {
    return normalize({
      name: 'L-room',
      room: { height: 250, corners: lRoom(600, 500, 220, 180) },
      openings: [
        { kind: 'door', wall: 0, offset: 60, width: 90, sill: 0, height: 205 },
        { kind: 'window', wall: 5, offset: 140, width: 160, sill: 90, height: 130 },
      ],
      projectors: [
        { name: 'P1', model: 'hy300', x: 120, y: 120, height: 110, mount: 'stand', yaw: 90, pitch: 6 },
        { name: 'P2', model: 'hy300', x: 260, y: 120, height: 110, mount: 'stand', yaw: 90, pitch: 6 },
        { name: 'P3', model: 'hy450max', x: 330, y: 160, height: 120, mount: 'stand', yaw: -90, pitch: -8 },
      ],
      sensors: [{ name: 'K1', model: 'kinect_v1', x: 20, y: 20, height: 220, mount: 'hang', flip: true, yaw: 45, pitch: -35 }],
      obstacles: [
        { kind: 'pillar', shape: 'rect', x: 250, y: 240, w: 30, d: 30, zmin: 0, zmax: 250 },
        { kind: 'person', shape: 'circle', x: 190, y: 300, r: 25, zmin: 0, zmax: 175, facing: 90 },
      ],
      settings: { viewer: { x: 200, y: 200, z: 160 } },
    })
  }
  // rig: x 0..600 (W→E), y 0..500 (S→N). Box at (300, 300): 2 m to N, 3 m to S/E/W.
  const bx = 300, by = 300, h = 225
  const proj = (name, yaw) => ({ name, model: 'hy300', x: bx, y: by, height: h, mount: 'hang', yaw, pitch: 0, flip: true })
  const kin = (name, yaw, pitch) => ({ name, model: 'kinect_v1', x: bx, y: by, height: 212, mount: 'hang', flip: true, yaw, pitch })
  return normalize({
    name: '360° rig (option C)',
    room: { height: 260, corners: rectRoom(600, 500) },
    projectors: [proj('N', 90), proj('E', 0), proj('S', -90), proj('W', 180),
      { name: 'Floor', model: 'hy450max', x: bx, y: by, height: h, mount: 'hang', yaw: 90, pitch: -90 }],
    sensors: [kin('K-N', 90, -45), kin('K-E', 0, -45), kin('K-S', -90, -45), kin('K-W', 180, -45), kin('K-down', 90, -90)],
    settings: { viewer: { x: bx, y: by, z: 160 } },
  })
}

/**
 * A large basement room (owner's floor plan, A3 1:50, read from the printed dimensions; geometry
 * only). Interior 4.80 m (north part) / 5.22 m (south strip) × 6.40 m: the west wall is a 15 cm
 * partition with a 90 cm door to the stair landing; the 90 cm strip along the south wall opens
 * west onto the stair. One free-standing 30 × 30 cm column at the axis crossing, ceiling beams
 * along both axes (30 cm drop assumed). Ceiling height not on the plan: 250 cm assumed. The
 * skylight along the east wall (in the ceiling) is not modelled.
 * x 0 = the stair edge, y 0 = the south wall.
 */
function basementExample() {
  const H = 250, bx = 282, by = 320, h = H - 45     // the box hangs below the 30 cm beams
  const proj = (name, yaw) => ({ name, model: 'hy300', x: bx, y: by, height: h, mount: 'hang', flip: true, yaw, pitch: 0 })
  const kin = (name, yaw, pitch) => ({ name, model: 'kinect_v1', x: bx, y: by, height: h - 13, mount: 'hang', flip: true, yaw, pitch })
  return normalize({
    name: 'Large basement room',
    room: {
      height: H, floor_mat: 'tiles_light',
      corners: [corner(0, 0), corner(522, 0), corner(522, 640), corner(42, 640), corner(42, 90), corner(0, 90)],
    },
    openings: [
      { kind: 'door', wall: 3, offset: 410, width: 90, sill: 0, height: 205 },
      { kind: 'passage', wall: 5, offset: 0, width: 90, sill: 0, height: H },
    ],
    obstacles: [
      { kind: 'pillar', shape: 'rect', x: 384, y: 245, w: 30, d: 30, zmin: 0, zmax: H },
      { kind: 'beam', shape: 'rect', x: 282, y: 245, w: 480, d: 25, zmin: H - 30, zmax: H },
      { kind: 'beam', shape: 'rect', x: 384, y: 320, w: 25, d: 640, zmin: H - 30, zmax: H },
      { kind: 'person', shape: 'circle', x: 200, y: 160, r: 25, zmin: 0, zmax: 175, facing: -90 },
    ],
    projectors: [proj('N', 90), proj('E', 0), proj('S', -90), proj('W', 180),
      { name: 'Floor', model: 'hy450max', x: bx, y: by, height: h, mount: 'hang', flip: true, yaw: 90, pitch: -90 }],
    sensors: [kin('K-N', 90, -45), kin('K-E', 0, -45), kin('K-S', -90, -45), kin('K-W', 180, -45), kin('K-down', 90, -90)],
    settings: { viewer: { x: bx, y: by, z: 160 } },
  })
}

// ---- Wall edits (corners, lengths, splits) --------------------------------------------------------

/** Splits wall i at arc length s; openings beyond the split move to the new wall. */
export function splitWall(doc, i, s) {
  const d = JSON.parse(JSON.stringify(doc))
  const ws = walls(d.room), w = ws[i]
  if (!w || s <= 1 || s >= w.length - 1) return doc
  const p = pointAlong(w, s)
  const cs = d.room.corners
  cs.splice(i + 1, 0, { x: Math.round(p.x * 10) / 10, y: Math.round(p.y * 10) / 10, bulge: 0, ...(cs[i].mat ? { mat: cs[i].mat } : {}) })
  cs[i].bulge = 0
  for (const o of d.openings) {
    if (o.wall > i) o.wall++
    else if (o.wall === i && o.offset >= s) { o.wall = i + 1; o.offset -= s }
  }
  return normalize(d)
}

/** Deletes corner i (walls i-1 and i merge); refused below 3 corners. */
export function deleteCorner(doc, i) {
  const n = doc.room.corners.length
  if (n <= 3) return doc
  const d = JSON.parse(JSON.stringify(doc))
  const prev = (i - 1 + n) % n
  const ws = walls(d.room)
  const prevLen = ws[prev].length
  d.room.corners.splice(i, 1)
  d.room.corners[(prev > i ? prev - 1 : prev)].bulge = 0
  d.openings = d.openings.flatMap(o => {
    if (o.wall === i) return [{ ...o, wall: prev > i ? prev - 1 : prev, offset: o.offset + prevLen }]
    if (o.wall > i) return [{ ...o, wall: o.wall - 1 }]
    return [o]
  })
  return normalize(d)
}

/** Sets the length of straight wall i by moving its end corner along the wall's direction. */
export function setWallLength(doc, i, L) {
  const d = JSON.parse(JSON.stringify(doc)), cs = d.room.corners, n = cs.length
  const a = cs[i], b = cs[(i + 1) % n]
  const cur = dist(a, b)
  if (cur < 1e-6 || L < 1) return doc
  const nb = lerp(a, b, L / cur)
  b.x = Math.round(nb.x * 10) / 10; b.y = Math.round(nb.y * 10) / 10
  return normalize(d)
}

export function roomStats(doc) {
  const ws = walls(doc.room), poly = outlinePolygon(ws)
  const per = perimeter(ws), area = Math.abs(signedArea(poly))
  const openArea = doc.openings.filter(o => o.kind === 'window' || o.kind === 'passage').reduce((s, o) => s + o.width * o.height, 0)
  return { perimeter: per, floor: area, wall: per * doc.room.height - openArea }
}

/** Device basis: yaw (deg, 0 = +x, CCW), pitch (deg, up > 0), roll (deg) → forward/right/up. */
export function basis(yaw, pitch, roll = 0) {
  const y = rad(yaw), p = rad(pitch), r = rad(roll)
  const f = { x: Math.cos(p) * Math.cos(y), y: Math.cos(p) * Math.sin(y), z: Math.sin(p) }
  const r0 = { x: Math.sin(y), y: -Math.cos(y), z: 0 }
  const u0 = { x: r0.y * f.z - r0.z * f.y, y: r0.z * f.x - r0.x * f.z, z: r0.x * f.y - r0.y * f.x }
  const c = Math.cos(r), s = Math.sin(r)
  const rr = { x: r0.x * c + u0.x * s, y: r0.y * c + u0.y * s, z: r0.z * c + u0.z * s }
  const uu = { x: u0.x * c - r0.x * s, y: u0.y * c - r0.y * s, z: u0.z * c - r0.z * s }
  return { f, r: rr, u: uu }
}

// ---- Share links (state in the URL hash) ----------------------------------------------------------

const b64u = bytes => btoa(String.fromCharCode(...bytes)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')
const unb64u = s => Uint8Array.from(atob(s.replace(/-/g, '+').replace(/_/g, '/') + '==='.slice((s.length + 3) % 4)), c => c.charCodeAt(0))

async function pipe(bytes, stream) {
  const out = new Response(new Blob([bytes]).stream().pipeThrough(stream))
  return new Uint8Array(await out.arrayBuffer())
}

/** `d=<deflate-raw, base64url>` when CompressionStream exists, else `j=<base64url JSON>`. */
export async function encodeShare(doc) {
  const json = new TextEncoder().encode(JSON.stringify(strip(doc)))
  if (typeof CompressionStream === 'function') return 'd=' + b64u(await pipe(json, new CompressionStream('deflate-raw')))
  return 'j=' + b64u(json)
}

export async function decodeShare(s) {
  if (s.startsWith('d=')) {
    if (typeof DecompressionStream !== 'function') throw new Error('no DecompressionStream')
    return normalize(JSON.parse(new TextDecoder().decode(await pipe(unb64u(s.slice(2)), new DecompressionStream('deflate-raw')))))
  }
  if (s.startsWith('j=')) return normalize(JSON.parse(new TextDecoder().decode(unb64u(s.slice(2)))))
  throw new Error('unknown share format')
}

/** The document without defaults that add nothing (smaller exports and links). */
export function strip(doc) {
  const d = JSON.parse(JSON.stringify(doc))
  const same = Object.keys(MATERIALS).every(k => d.materials[k] === MATERIALS[k]) && Object.keys(d.materials).length === Object.keys(MATERIALS).length
  if (same) delete d.materials
  return d
}
