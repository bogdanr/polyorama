// Polyorama Planner – place a projector by its image (plan planner-image-drag v1, phase 1).
// The pose stays the only truth: these helpers measure the image a pose produces, and solve the
// pose that produces a requested image (centre on a surface + width), never outside the room.
//
// Surface coordinates: wall i → u = arc length from the wall's start corner, v = height (cm);
// floor / ceiling → u = x, v = y. The image is measured on the tangent plane of the surface at the
// image centre, so a keystoned or spilling image still gives one rectangle to drag and snap.
//
// Key fact used by the solver: moving the lens along the image-centre ray scales the image about
// its centre (a homothety), and moving it parallel to a plane translates the image on that plane.
// So for a plane, "centre at T, width W" has a closed form: O = T − c·t with t ∝ W.

import { castRay, pointInPolygon, segDist, pointAlong, obstacleContains, outlinePolygon, dist, walls as wallsOfRoom } from './geom.js'
import { projectorFrame } from './sim.js'

/** Lens clearance from walls / floor / ceiling (cm). */
export const CLEARANCE = 10
/** Snap threshold in cm (the UI may pass a larger one derived from screen pixels). */
export const SNAP_CM = 15

const clamp = (v, a, b) => Math.max(a, Math.min(b, v))
const dot3 = (a, b) => a.x * b.x + a.y * b.y + a.z * b.z
const r1 = v => Math.round(v * 10) / 10
const norm3 = v => { const l = Math.hypot(v.x, v.y, v.z) || 1; return { x: v.x / l, y: v.y / l, z: v.z / l } }

const dirOf = (fr, u, v) => norm3({ x: fr.F.x + fr.R.x * u + fr.U.x * v, y: fr.F.y + fr.R.y * u + fr.U.y * v, z: fr.F.z + fr.R.z * u + fr.U.z * v })

/** Image-centre ray and the 4 corner rays (bottom-left, bottom-right, top-right, top-left). */
export function frameRays(fr) {
  const L = -fr.tw / 2, R = fr.tw / 2, B = fr.vlo, T = fr.vlo + fr.th
  return { c: dirOf(fr, 0, fr.vlo + fr.th / 2), corners: [dirOf(fr, L, B), dirOf(fr, R, B), dirOf(fr, R, T), dirOf(fr, L, T)] }
}

/** Kind of a surface id: 'w3' → wall 3. */
export function surfaceKind(id) { return id === 'floor' || id === 'ceiling' ? id : 'wall' }
const wallIndex = id => +String(id).slice(1)

/** Surface coordinates of a castRay hit (walls, floor, ceiling). Obstacles → null. */
export function toSurface(hit) {
  if (!hit) return null
  if (hit.surface === 'wall') return { surface: 'w' + hit.wall, u: hit.facet.s0 + dist(hit.facet.a, hit.point), v: hit.point.z }
  if (hit.surface === 'floor' || hit.surface === 'ceiling') return { surface: hit.surface, u: hit.point.x, v: hit.point.y }
  return null
}

/**
 * Point and local frame of a surface at (u, v): {P, n (inward normal), tu, tv (tangents), len?}.
 * On a wall u is clamped to the wall and v to the room height.
 */
export function fromSurface(ws, H, surface, u, v) {
  if (surface === 'floor' || surface === 'ceiling') {
    return { P: { x: u, y: v, z: surface === 'floor' ? 0 : H }, n: { x: 0, y: 0, z: surface === 'floor' ? 1 : -1 }, tu: { x: 1, y: 0, z: 0 }, tv: { x: 0, y: 1, z: 0 } }
  }
  const w = ws[wallIndex(surface)]
  if (!w) return null
  const s = clamp(u, 0, w.length)
  const f = w.facets.find(x => s <= x.s1 + 1e-9) || w.facets[w.facets.length - 1]
  const p = pointAlong(w, s)
  return { P: { x: p.x, y: p.y, z: clamp(v, 0, H) }, n: { x: f.nin.x, y: f.nin.y, z: 0 }, tu: { x: f.dir.x, y: f.dir.y, z: 0 }, tv: { x: 0, y: 0, z: 1 }, len: w.length, u: s }
}

/** (u, v) of a 3D point on the tangent plane `pl` (from fromSurface) at surface coords (u0, ·). */
function planeUV(pl, surface, u0, Q) {
  if (surface === 'floor' || surface === 'ceiling') return { u: Q.x, v: Q.y }
  return { u: u0 + dot3({ x: Q.x - pl.P.x, y: Q.y - pl.P.y, z: Q.z - pl.P.z }, pl.tu), v: Q.z }
}

/** Ray O + t·d against the plane (P, n) seen from the front; t or null. */
function rayPlane(O, d, pl) {
  const den = dot3(d, pl.n)
  if (den > -1e-6) return null
  const t = dot3({ x: pl.P.x - O.x, y: pl.P.y - O.y, z: pl.P.z - O.z }, pl.n) / den
  return t > 0 ? t : null
}

/** Rectangle of the image of frame `fr` on plane `pl` (surface coords around u0), or null. */
function rectOnPlane(fr, rays, pl, surface, u0) {
  const O = fr.O, uv = [], pts = []
  for (const d of rays.corners) {
    const t = rayPlane(O, d, pl)
    if (t == null) return null
    const Q = { x: O.x + d.x * t, y: O.y + d.y * t, z: O.z + d.z * t }
    pts.push(Q); uv.push(planeUV(pl, surface, u0, Q))
  }
  const tc = rayPlane(O, rays.c, pl)
  if (tc == null) return null
  const C = { x: O.x + rays.c.x * tc, y: O.y + rays.c.y * tc, z: O.z + rays.c.z * tc }
  const cuv = planeUV(pl, surface, u0, C)
  const us = uv.map(p => p.u), vs = uv.map(p => p.v)
  const u0b = Math.min(...us), u1b = Math.max(...us), v0b = Math.min(...vs), v1b = Math.max(...vs)
  return {
    surface, kind: surfaceKind(surface), cu: cuv.u, cv: cuv.v, centre: C, tc,
    u0: u0b, u1: u1b, v0: v0b, v1: v1b, w: u1b - u0b, h: v1b - v0b, corners: pts, cornersUV: uv,
    distance: dot3({ x: O.x - pl.P.x, y: O.y - pl.P.y, z: O.z - pl.P.z }, pl.n),
  }
}

/**
 * The image of projector `p` as one rectangle on the surface its centre lands on:
 * {surface, kind, cu, cv, u0..u1, v0..v1, w, h, corners (3D), distance (lens ⟂ plane), spill}.
 * `surface` forces the surface to measure on (drags keep their surface). Null when the centre
 * ray misses the room or the image is too oblique to measure.
 */
export function imageRect(doc, ws, p, surface) {
  const fr = projectorFrame(doc, p), rays = frameRays(fr), H = doc.room.height
  let at
  if (surface) {
    // Where the centre ray meets the forced surface (its tangent plane at the current hit, or the
    // plane of the wall's nearest facet).
    const h = castRay(ws, H, [], fr.O, rays.c), s0 = toSurface(h)
    if (s0 && s0.surface === surface) at = s0
    else {
      const k = surfaceKind(surface)
      if (k !== 'wall') {
        const pl = fromSurface(ws, H, surface, 0, 0), t = rayPlane(fr.O, rays.c, pl)
        if (t == null) return null
        at = { surface, u: fr.O.x + rays.c.x * t, v: fr.O.y + rays.c.y * t }
      } else {
        const w = ws[wallIndex(surface)]
        let best = null
        for (const f of w.facets) {
          const pl = { P: { x: f.a.x, y: f.a.y, z: 0 }, n: { x: f.nin.x, y: f.nin.y, z: 0 } }, t = rayPlane(fr.O, rays.c, pl)
          if (t == null) continue
          const Q = { x: fr.O.x + rays.c.x * t, y: fr.O.y + rays.c.y * t }
          const s = f.s0 + (Q.x - f.a.x) * f.dir.x + (Q.y - f.a.y) * f.dir.y
          if (!best || t < best.t) best = { t, u: s, v: fr.O.z + rays.c.z * t }
        }
        if (!best) return null
        at = { surface, u: best.u, v: best.v }
      }
    }
  } else {
    let h = castRay(ws, H, doc.obstacles, fr.O, rays.c)
    if (h && h.surface === 'obstacle') h = castRay(ws, H, [], fr.O, rays.c)
    at = toSurface(h)
    if (!at) return null
  }
  const pl = fromSurface(ws, H, at.surface, at.u, at.v)
  if (!pl) return null
  if (at.surface !== 'floor' && at.surface !== 'ceiling') pl.P = { x: pl.P.x, y: pl.P.y, z: 0 }
  const uBase = at.surface === 'floor' || at.surface === 'ceiling' ? 0 : (pl.u ?? at.u)
  const r = rectOnPlane(fr, rays, pl, at.surface, uBase)
  if (!r) return null
  // Spill: a corner whose real hit is on another surface.
  r.spill = rays.corners.some(d => { const s = toSurface(castRay(ws, H, [], fr.O, d)); return !s || s.surface !== at.surface })
  if (r.kind === 'wall') r.length = ws[wallIndex(at.surface)].length
  return r
}

// ---- Feasibility ----------------------------------------------------------------------------------

/** Why a lens position is not allowed: null (ok) | 'wall' | 'floor' | 'ceiling' | 'obstacle'. */
export function infeasible(doc, ws, poly, O) {
  const H = doc.room.height
  if (O.z < CLEARANCE) return 'floor'
  if (O.z > H - CLEARANCE) return 'ceiling'
  if (!pointInPolygon(O, poly)) return 'wall'
  for (const w of ws) for (const f of w.facets) if (segDist(O, f.a, f.b).d < CLEARANCE) return 'wall'
  for (const o of doc.obstacles) if (o.kind !== 'person' && O.z >= o.zmin - CLEARANCE && O.z <= o.zmax + CLEARANCE && obstacleContains(o, O)) return 'obstacle'
  return null
}

/** True when a projector's lens position is allowed. */
export function feasible(doc, p, ws = null) {
  ws = ws || wallsOf(doc)
  return !infeasible(doc, ws, outlinePolygon(ws), { x: p.x, y: p.y, z: p.height })
}

const wallsOf = doc => wallsOfRoom(doc.room)

// ---- Inverse solve --------------------------------------------------------------------------------

/**
 * Pose that puts the image centre at `target = {surface, u, v, width?}` and gives it `width`
 * (keeps the current size when omitted), keeping the orientation. Crossing to another wall turns
 * the projector by the angle between the two walls, so it keeps its pose relative to the wall.
 *
 * `opt.mode`: 'move' (default, the projector moves) | 'zoom' (it stays; digital/optical zoom).
 * Returns {patch, rect, clamped: null|'max_size'|'min_size'|'wall'|'floor'|'ceiling'|'obstacle'
 * |'angle'|'zoom_limit'} where `patch` holds the changed pose fields (null = keep the old pose).
 */
export function solvePose(doc, ws, p, target, opt = {}) {
  const H = doc.room.height, poly = opt.poly || outlinePolygon(ws)
  const cur = opt.rect || imageRect(doc, ws, p)
  if (opt.mode === 'zoom') return zoomInPlace(doc, ws, p, target, cur)
  let q = { ...p }
  const patch = {}
  // Wall → wall: carry the orientation relative to the wall.
  if (cur && cur.kind === 'wall' && surfaceKind(target.surface) === 'wall' && cur.surface !== target.surface) {
    const a = fromSurface(ws, H, cur.surface, cur.cu, cur.cv), b = fromSurface(ws, H, target.surface, target.u, target.v)
    if (a && b) {
      const da = Math.atan2(b.n.y, b.n.x) - Math.atan2(a.n.y, a.n.x)
      q.yaw = wrap(q.yaw + da * 180 / Math.PI); patch.yaw = r1(q.yaw)
      q.yaw = patch.yaw
    }
  }
  const pl = fromSurface(ws, H, target.surface, target.u, target.v)
  if (!pl) return { patch: null, rect: cur, clamped: 'angle' }
  const T = pl.P
  const fr0 = projectorFrame(doc, q), rays = frameRays(fr0), c = rays.c
  if (dot3(c, pl.n) > -0.05) return { patch: null, rect: cur, clamped: 'angle' }
  const planeAt = { ...pl, P: target.surface === 'floor' || target.surface === 'ceiling' ? T : { x: T.x, y: T.y, z: 0 } }
  const uBase = pl.u ?? target.u
  // Width of the image with the lens 100 cm before T along the centre ray.
  const probe = t => ({ ...fr0, O: { x: T.x - c.x * t, y: T.y - c.y * t, z: T.z - c.z * t } })
  const r100 = rectOnPlane(probe(100), rays, planeAt, target.surface, uBase)
  if (!r100 || !(r100.w > 0)) return { patch: null, rect: cur, clamped: 'angle' }
  const want = target.width > 0 ? target.width : (cur && cur.surface === target.surface ? cur.w : (cur ? cur.w : r100.w * 3))
  const tWant = 100 * want / r100.w
  const ok = t => { const O = probe(t).O; return infeasible(doc, ws, poly, O) }
  let t = tWant, clamped = null
  const why = ok(tWant)
  if (why) {
    // Nearest feasible distance along the centre ray (2 cm steps, then bisection).
    const step = 2, maxT = 5000
    let lo = null, hi = null
    for (let k = 1; k * step < maxT; k++) {
      const a = tWant - k * step, b = tWant + k * step
      if (lo == null && a > 1 && !ok(a)) lo = a
      if (hi == null && b < maxT && !ok(b)) hi = b
      if (lo != null || hi != null) break
    }
    if (lo == null && hi == null) return { patch: null, rect: cur, clamped: why }
    const refine = (good, bad) => { for (let i = 0; i < 12; i++) { const m = (good + bad) / 2; if (ok(m)) bad = m; else good = m } return good }
    if (lo != null && (hi == null || tWant - lo <= hi - tWant)) { t = refine(lo, lo + step); clamped = why === 'wall' ? 'max_size' : why }
    else { t = refine(hi, hi - step); clamped = why === 'wall' ? 'min_size' : why }
  }
  const O = probe(t).O
  patch.x = r1(O.x); patch.y = r1(O.y); patch.height = r1(O.z)
  // Rounding must not step outside: fall back to the unrounded position if it does.
  if (infeasible(doc, ws, poly, { x: patch.x, y: patch.y, z: patch.height })) { patch.x = O.x; patch.y = O.y; patch.height = O.z }
  const np = { ...q, ...patch }
  const rect = imageRect(doc, ws, np, target.surface)
  return { patch, rect, clamped }
}

/** Resize without moving: digital zoom (flux ∝ zoom²) or the model's optical throw range. */
function zoomInPlace(doc, ws, p, target, cur) {
  if (!cur || !(cur.w > 0)) return { patch: null, rect: cur, clamped: 'angle' }
  const fr = projectorFrame(doc, p), m = fr.model, k = target.width / cur.w
  const patch = {}
  let clamped = null
  if (m.throw_range) {
    const [a, b] = m.throw_range, t0 = p.throw || m.throw_ratio, t1 = t0 / k
    patch.throw = Math.round(clamp(t1, a, b) * 1000) / 1000
    if (Math.abs(patch.throw - t1) > 1e-3) clamped = 'zoom_limit'
  } else {
    const zmin = m.digital_zoom || 1, z0 = p.zoom || 1, z1 = z0 * k
    patch.zoom = Math.round(clamp(z1, zmin, 1) * 1000) / 1000
    if (Math.abs(patch.zoom - z1) > 1e-3) clamped = 'zoom_limit'
  }
  const rect = imageRect(doc, ws, { ...p, ...patch }, cur.surface)
  return { patch, rect, clamped }
}

const wrap = a => ((a + 540) % 360) - 180

/** Can this projector resize without moving (digital zoom or an optical zoom range)? */
export function canZoomInPlace(model) { return !!(model.throw_range || (model.digital_zoom && model.digital_zoom < 1)) }

/**
 * Turn the projector square to the surface under its image centre (no keystone): facing the
 * wall level, or straight down / up for floor / ceiling, then re-solve so centre and width stay.
 */
export function squarePose(doc, ws, p) {
  const H = doc.room.height, cur = imageRect(doc, ws, p)
  if (!cur) return { patch: null, rect: null, clamped: 'angle' }
  const pl = fromSurface(ws, H, cur.surface, cur.cu, cur.cv)
  const q = { ...p, roll: 0 }
  if (cur.kind === 'wall') { q.yaw = r1(Math.atan2(-pl.n.y, -pl.n.x) * 180 / Math.PI); q.pitch = 0 }
  else q.pitch = cur.kind === 'floor' ? -90 : 90
  const res = solvePose(doc, ws, q, { surface: cur.surface, u: cur.cu, v: cur.cv, width: cur.w }, { rect: imageRect(doc, ws, q, cur.surface) || cur })
  if (!res.patch) return res
  res.patch = { yaw: q.yaw, pitch: q.pitch, roll: 0, ...res.patch }
  return res
}

/** Move/resize helpers for the UI: target for "centre moved by (du, dv)" / "width × k". */
export function moved(rect, du, dv) { return { surface: rect.surface, u: rect.cu + du, v: rect.cv + dv, width: rect.w } }
export function resized(rect, width) { return { surface: rect.surface, u: rect.cu, v: rect.cv, width } }

// ---- Snapping -------------------------------------------------------------------------------------

/**
 * Image rectangles of every projector on `surface` except `skip` (computed once per drag).
 */
export function rectsOn(doc, ws, surface, skip) {
  const out = []
  for (const p of doc.projectors) {
    if (p.id === skip) continue
    const r = imageRect(doc, ws, p)
    if (r && r.surface === surface) out.push({ id: p.id, name: p.name, ...r })
  }
  return out
}

/** Fixed lines of a surface: wall ends, opening edges, floor / ceiling lines; floor corners. */
export function surfaceLines(doc, ws, surface) {
  const U = [], V = []
  if (surfaceKind(surface) === 'wall') {
    const i = wallIndex(surface), w = ws[i]
    U.push(0, w.length); V.push(0, doc.room.height)
    for (const o of doc.openings) if (o.wall === i) { U.push(o.offset, o.offset + o.width); V.push(o.sill, o.sill + o.height) }
  } else for (const c of doc.room.corners) { U.push(c.x); V.push(c.y) }
  return { U, V }
}

/**
 * Snap a moving or resizing image rectangle. `rect` = {cu, cv, u0, u1, v0, v1, w, h} (proposed).
 * mode 'move': the rect translates; 'zoom': it scales about `anchor` = {u, v} (a corner, or the
 * centre for wheel / pinch). Candidates: other images (abut, abut with blend overlap, align,
 * stack, equal size) and the surface's own lines. Abut beats align at equal distance.
 * Returns {du, dv, width (zoom), guides: [{axis: 'u'|'v', at, from, to, kind}], label}.
 */
export function snap(rect, others, lines, opt = {}) {
  const thr = opt.threshold || SNAP_CM, blend = opt.blend || 0
  const guides = []
  if (opt.mode === 'zoom') return snapZoom(rect, others, lines, thr, opt.anchor || { u: rect.cu, v: rect.cv })
  const best = { u: null, v: null }
  const offer = (axis, delta, at, kind, pri) => {
    if (Math.abs(delta) > thr) return
    const b = best[axis], score = Math.abs(delta) - pri * 0.5
    if (!b || score < b.score) best[axis] = { delta, at, kind, score }
  }
  for (const o of others) {
    const ovU = blend * Math.min(rect.w, o.w), ovV = blend * Math.min(rect.h, o.h)
    const nearV = rect.v1 > o.v0 - thr && rect.v0 < o.v1 + thr, nearU = rect.u1 > o.u0 - thr && rect.u0 < o.u1 + thr
    if (nearV) {
      offer('u', o.u1 - ovU - rect.u0, o.u1 - ovU, ovU ? 'blend' : 'abut', 3)        // my left to its right
      offer('u', o.u0 + ovU - rect.u1, o.u0 + ovU, ovU ? 'blend' : 'abut', 3)        // my right to its left
      offer('u', o.u0 - rect.u0, o.u0, 'align', 1); offer('u', o.u1 - rect.u1, o.u1, 'align', 1)
      offer('u', o.cu - rect.cu, o.cu, 'stack', 2)
    }
    if (nearU) {
      offer('v', o.v1 - ovV - rect.v0, o.v1 - ovV, ovV ? 'blend' : 'abut', 3)
      offer('v', o.v0 + ovV - rect.v1, o.v0 + ovV, ovV ? 'blend' : 'abut', 3)
    }
    if (nearV || nearU) {
      offer('v', o.v0 - rect.v0, o.v0, 'align', 1); offer('v', o.v1 - rect.v1, o.v1, 'align', 1)
      offer('v', o.cv - rect.cv, o.cv, 'stack', 2)
    }
  }
  for (const a of lines.U) { offer('u', a - rect.u0, a, 'edge', 0); offer('u', a - rect.u1, a, 'edge', 0) }
  for (const a of lines.V) { offer('v', a - rect.v0, a, 'edge', 0); offer('v', a - rect.v1, a, 'edge', 0) }
  const du = best.u ? best.u.delta : 0, dv = best.v ? best.v.delta : 0
  if (best.u) guides.push({ axis: 'u', at: best.u.at, from: rect.v0 + dv - 20, to: rect.v1 + dv + 20, kind: best.u.kind })
  if (best.v) guides.push({ axis: 'v', at: best.v.at, from: rect.u0 + du - 20, to: rect.u1 + du + 20, kind: best.v.kind })
  // A full stack: centres match on both axes and the sizes match.
  let label = best.u?.kind || best.v?.kind || null
  if (best.u?.kind === 'stack' && best.v?.kind === 'stack') label = 'stack'
  else if ([best.u?.kind, best.v?.kind].includes('blend')) label = 'blend'
  else if ([best.u?.kind, best.v?.kind].includes('abut')) label = 'abut'
  return { du, dv, guides, label }
}

function snapZoom(rect, others, lines, thr, anchor) {
  const aspect = rect.w / rect.h
  // Which sides move: away from the anchor.
  const su = rect.cu >= anchor.u ? 1 : -1, sv = rect.cv >= anchor.v ? 1 : -1
  const centred = Math.abs(anchor.u - rect.cu) < 1e-6 && Math.abs(anchor.v - rect.cv) < 1e-6
  const edgeU = su > 0 ? rect.u1 : rect.u0, edgeV = sv > 0 ? rect.v1 : rect.v0
  let best = null
  const offer = (width, at, axis, kind) => {
    if (!(width > 10)) return
    const d = Math.abs(width - rect.w) * (axis === 'v' ? 1 / aspect : 1)
    if (d > thr) return
    if (!best || d < best.d) best = { d, width, at, axis, kind }
  }
  const fromEdgeU = a => centred ? 2 * Math.abs(a - rect.cu) : Math.abs(a - anchor.u)
  const fromEdgeV = a => (centred ? 2 * Math.abs(a - rect.cv) : Math.abs(a - anchor.v)) * aspect
  const Us = [...lines.U], Vs = [...lines.V]
  for (const o of others) { Us.push(o.u0, o.u1); Vs.push(o.v0, o.v1); offer(o.w, null, 'size', 'size') }
  for (const a of Us) if (Math.sign(a - (centred ? rect.cu : anchor.u)) === su || centred) offer(fromEdgeU(a), a, 'u', 'edge')
  for (const a of Vs) if (Math.sign(a - (centred ? rect.cv : anchor.v)) === sv || centred) offer(fromEdgeV(a), a, 'v', 'edge')
  if (!best) return { width: rect.w, guides: [], label: null }
  const guides = best.axis === 'u' ? [{ axis: 'u', at: best.at, from: rect.v0 - 20, to: rect.v1 + 20, kind: 'edge' }]
    : best.axis === 'v' ? [{ axis: 'v', at: best.at, from: rect.u0 - 20, to: rect.u1 + 20, kind: 'edge' }] : []
  void edgeU; void edgeV
  return { width: best.width, guides, label: best.kind }
}

/** Rect after scaling `rect` to `width` about `anchor` (u, v); keeps the aspect. */
export function scaleRect(rect, width, anchor) {
  const k = width / rect.w, a = anchor || { u: rect.cu, v: rect.cv }
  const S = x => ({ u: a.u + (x.u - a.u) * k, v: a.v + (x.v - a.v) * k })
  const c = S({ u: rect.cu, v: rect.cv }), p0 = S({ u: rect.u0, v: rect.v0 }), p1 = S({ u: rect.u1, v: rect.v1 })
  return { ...rect, cu: c.u, cv: c.v, u0: p0.u, v0: p0.v, u1: p1.u, v1: p1.v, w: p1.u - p0.u, h: p1.v - p0.v }
}

/** Rect translated by (du, dv). */
export function shiftRect(rect, du, dv) {
  return { ...rect, cu: rect.cu + du, cv: rect.cv + dv, u0: rect.u0 + du, u1: rect.u1 + du, v0: rect.v0 + dv, v1: rect.v1 + dv }
}

/** 3D point of surface coordinates (for drawing guides): on a wall follows the arc. */
export function surfacePoint(ws, H, surface, u, v) {
  const k = surfaceKind(surface)
  if (k !== 'wall') return { x: u, y: v, z: k === 'floor' ? 0 : H }
  const w = ws[wallIndex(surface)], p = pointAlong(w, clamp(u, 0, w.length))
  return { x: p.x, y: p.y, z: clamp(v, 0, H) }
}

/**
 * One full interaction step, shared by the 3D and 2D views: proposed rect → snap → solve.
 * `ctx` = {doc, ws, p (pose at drag start), rect0, others, lines, mode: 'move'|'zoom',
 * resize: 'move'|'zoom' (how a size change is made), anchor, blend, threshold, snap (bool)}.
 * `want` = {du, dv} for a move, {width} for a zoom (relative to rect0).
 */
export function dragStep(ctx, want) {
  const { doc, ws, p, rect0 } = ctx
  let rect = ctx.mode === 'zoom' ? scaleRect(rect0, Math.max(10, want.width), ctx.anchor) : shiftRect(rect0, want.du || 0, want.dv || 0)
  let sn = { guides: [], label: null }
  if (ctx.snap !== false) {
    sn = snap(rect, ctx.others, ctx.lines, { mode: ctx.mode, anchor: ctx.anchor, blend: ctx.blend, threshold: ctx.threshold })
    rect = ctx.mode === 'zoom' ? scaleRect(rect0, sn.width, ctx.anchor) : shiftRect(rect, sn.du, sn.dv)
  }
  const target = { surface: ctx.surface || rect0.surface, u: rect.cu, v: rect.cv, width: rect.w }
  const opt = { mode: ctx.mode === 'zoom' && ctx.resize === 'zoom' ? 'zoom' : 'move', rect: rect0, poly: ctx.poly }
  let res = solvePose(doc, ws, p, target, opt)
  // A move that hits a limit keeps the image size: go as far as possible in the dragged direction
  // (bisection on the fraction of the move) instead of letting the solver shrink / grow it.
  if (ctx.mode === 'move' && res.clamped && res.clamped !== 'angle') {
    const du = rect.cu - rect0.cu, dv = rect.cv - rect0.cv
    const at = f => solvePose(doc, ws, p, { ...target, u: rect0.cu + du * f, v: rect0.cv + dv * f }, opt)
    let lo = 0, hi = 1, best = null
    for (let i = 0; i < 14; i++) {
      const m = (lo + hi) / 2, r = at(m)
      if (r.patch && !r.clamped) { lo = m; best = r } else hi = m
    }
    if (best) res = { ...best, clamped: res.clamped }
    else if (!at(0).clamped) res = { patch: null, rect: rect0, clamped: res.clamped }
    return { ...res, guides: [], label: null }
  }
  return { ...res, guides: sn.guides, label: sn.label }
}

/** Context for dragStep at the start of a drag. */
export function dragContext(doc, ws, p, opt = {}) {
  const rect0 = opt.rect || imageRect(doc, ws, p)
  if (!rect0) return null
  return {
    doc, ws, p, rect0, poly: outlinePolygon(ws), others: rectsOn(doc, ws, rect0.surface, p.id), lines: surfaceLines(doc, ws, rect0.surface),
    blend: (doc.settings.blend || 0) / 100, snap: doc.settings.snap !== false, threshold: opt.threshold || SNAP_CM,
    mode: opt.mode || 'move', resize: p.resize === 'zoom' ? 'zoom' : 'move', anchor: opt.anchor || null,
  }
}
