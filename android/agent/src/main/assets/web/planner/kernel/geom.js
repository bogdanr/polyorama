// Polyorama Planner – geometry kernel (plan planner-3d v2, 1.2). Pure JS, no three.js, no DOM:
// used by the page, the Web Worker and the tests alike.
//
// Units: centimetres. Plan coordinates x (east) and y (north); z is the height above the floor.
// The room outline is a closed list of corners, counter-clockwise (normalised by doc.js), so the
// room's interior is on the LEFT of every wall a→b. Wall i runs from corner i to corner i+1 and
// carries the edge properties stored on corner i (`bulge`, `mat`). A positive bulge (sagitta, cm)
// curves the wall outwards, a negative one inwards.

export const ARC_FACET = 10           // arcs become straight facets of at most this many cm

export const sub = (a, b) => ({ x: a.x - b.x, y: a.y - b.y })
export const add = (a, b) => ({ x: a.x + b.x, y: a.y + b.y })
export const mul = (a, k) => ({ x: a.x * k, y: a.y * k })
export const dot = (a, b) => a.x * b.x + a.y * b.y
export const cross = (a, b) => a.x * b.y - a.y * b.x
export const len = a => Math.hypot(a.x, a.y)
export const dist = (a, b) => Math.hypot(a.x - b.x, a.y - b.y)
export const lerp = (a, b, t) => ({ x: a.x + (b.x - a.x) * t, y: a.y + (b.y - a.y) * t })
export const deg = r => r * 180 / Math.PI
export const rad = d => d * Math.PI / 180

/** Signed area (cm²) of a polygon [{x,y}]: > 0 when counter-clockwise. */
export function signedArea(pts) {
  let s = 0
  for (let i = 0, n = pts.length; i < n; i++) s += cross(pts[i], pts[(i + 1) % n])
  return s / 2
}

export function pointInPolygon(p, pts) {
  let inside = false
  for (let i = 0, j = pts.length - 1; i < pts.length; j = i++) {
    const a = pts[i], b = pts[j]
    if ((a.y > p.y) !== (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) inside = !inside
  }
  return inside
}

/** Distance from p to segment ab, and the parameter t (0..1) of the closest point. */
export function segDist(p, a, b) {
  const ab = sub(b, a), l2 = dot(ab, ab)
  const t = l2 ? Math.max(0, Math.min(1, dot(sub(p, a), ab) / l2)) : 0
  return { d: dist(p, lerp(a, b, t)), t }
}

/** Intersection of segments p→q and a→b: {t (on pq), u (on ab)} or null. */
export function segInter(p, q, a, b) {
  const r = sub(q, p), s = sub(b, a), den = cross(r, s)
  if (Math.abs(den) < 1e-12) return null
  const ap = sub(a, p)
  return { t: cross(ap, s) / den, u: cross(ap, r) / den }
}

/** Arc geometry for a wall a→b with sagitta s (≠ 0): centre, radius, start angle, sweep, length. */
export function arcOf(a, b, s) {
  const c = dist(a, b)
  const r = (c * c / 4 + s * s) / (2 * Math.abs(s))
  const d = mul(sub(b, a), 1 / c)
  const out = { x: d.y, y: -d.x }                         // right of a→b = outwards (CCW room)
  const m = lerp(a, b, 0.5)
  const centre = add(m, mul(out, s - Math.sign(s) * r))
  const a0 = Math.atan2(a.y - centre.y, a.x - centre.x)
  const a1 = Math.atan2(b.y - centre.y, b.x - centre.x)
  // Sweep that passes through the apex (m + out·s).
  const apex = add(m, mul(out, s))
  let sweep = a1 - a0
  while (sweep <= -Math.PI * 2) sweep += Math.PI * 2
  while (sweep > Math.PI * 2) sweep -= Math.PI * 2
  const mid = a0 + sweep / 2
  const pm = { x: centre.x + r * Math.cos(mid), y: centre.y + r * Math.sin(mid) }
  if (dist(pm, apex) > 1e-6 * Math.max(1, r)) sweep = sweep > 0 ? sweep - Math.PI * 2 : sweep + Math.PI * 2
  return { centre, r, a0, sweep, length: r * Math.abs(sweep) }
}

/** Point at arc length `s` (0..length) along wall `w` (from walls()). */
export function pointAlong(w, s) {
  if (!w.arc) return lerp(w.a, w.b, w.length ? s / w.length : 0)
  const { centre, r, a0, sweep } = w.arc
  const ang = a0 + sweep * (w.length ? s / w.length : 0)
  return { x: centre.x + r * Math.cos(ang), y: centre.y + r * Math.sin(ang) }
}

/**
 * Walls of a room: [{i, a, b, bulge, mat, length, arc, facets: [{a, b, s0, s1, length, dir, nin}]}].
 * `nin` is the inward unit normal of a facet; `s0..s1` its arc-length range on the wall.
 */
export function walls(room) {
  const cs = room.corners, n = cs.length, out = []
  for (let i = 0; i < n; i++) {
    const a = { x: cs[i].x, y: cs[i].y }, b = { x: cs[(i + 1) % n].x, y: cs[(i + 1) % n].y }
    const bulge = +cs[i].bulge || 0
    const chord = dist(a, b)
    const arc = Math.abs(bulge) >= 0.5 && chord > 1 ? arcOf(a, b, bulge) : null
    const length = arc ? arc.length : chord
    const w = { i, a, b, bulge: arc ? bulge : 0, mat: cs[i].mat || null, length, arc, facets: [] }
    const nf = arc ? Math.max(2, Math.ceil(length / ARC_FACET)) : 1
    for (let k = 0; k < nf; k++) {
      const s0 = length * k / nf, s1 = length * (k + 1) / nf
      const fa = pointAlong(w, s0), fb = pointAlong(w, s1)
      const fl = dist(fa, fb) || 1e-9
      const dir = mul(sub(fb, fa), 1 / fl)
      w.facets.push({ wall: i, k, a: fa, b: fb, s0, s1, length: fl, dir, nin: { x: -dir.y, y: dir.x } })
    }
    out.push(w)
  }
  return out
}

/** The outline as a polygon (arcs faceted), counter-clockwise. */
export function outlinePolygon(ws) {
  const pts = []
  for (const w of ws) for (const f of w.facets) pts.push(f.a)
  return pts
}

export function perimeter(ws) { return ws.reduce((s, w) => s + w.length, 0) }

/** Every facet of every wall, flattened (for occlusion tests). */
export function allFacets(ws) { return ws.flatMap(w => w.facets) }

/** True if two non-adjacent walls of the polygon cross (a self-intersecting outline). */
export function selfIntersects(pts) {
  const n = pts.length
  for (let i = 0; i < n; i++) for (let j = i + 1; j < n; j++) {
    if (j === i + 1 || (i === 0 && j === n - 1)) continue
    const x = segInter(pts[i], pts[(i + 1) % n], pts[j], pts[(j + 1) % n])
    if (x && x.t > 1e-9 && x.t < 1 - 1e-9 && x.u > 1e-9 && x.u < 1 - 1e-9) return true
  }
  return false
}

// ---- Obstacles (prisms: a footprint extruded from zmin to zmax) ---------------------------------

/** Footprint polygon of a rect/polygon obstacle (circles are handled analytically). */
export function obstaclePolygon(o) {
  if (o.shape === 'polygon') return o.pts
  if (o.shape === 'circle') {
    const n = 24, r = o.r
    return Array.from({ length: n }, (_, k) => ({ x: o.x + r * Math.cos(2 * Math.PI * k / n), y: o.y + r * Math.sin(2 * Math.PI * k / n) }))
  }
  const c = Math.cos(rad(o.rot || 0)), s = Math.sin(rad(o.rot || 0)), hw = o.w / 2, hd = o.d / 2
  return [[-hw, -hd], [hw, -hd], [hw, hd], [-hw, hd]].map(([u, v]) => ({ x: o.x + u * c - v * s, y: o.y + u * s + v * c }))
}

export function obstacleContains(o, p) {
  if (o.shape === 'circle') return dist(p, o) <= o.r
  return pointInPolygon(p, obstaclePolygon(o))
}

/** Parameter intervals [t0, t1] where the 2D segment p→q is inside the obstacle footprint. */
function insideIntervals(o, p, q) {
  if (o.shape === 'circle') {
    const d = sub(q, p), f = sub(p, o)
    const A = dot(d, d), B = 2 * dot(f, d), C = dot(f, f) - o.r * o.r
    if (A < 1e-12) return C <= 0 ? [[0, 1]] : []
    const disc = B * B - 4 * A * C
    if (disc <= 0) return []
    const sq = Math.sqrt(disc)
    return [[(-B - sq) / (2 * A), (-B + sq) / (2 * A)]]
  }
  const poly = o._poly || obstaclePolygon(o)
  const ts = [0, 1]
  for (let i = 0; i < poly.length; i++) {
    const x = segInter(p, q, poly[i], poly[(i + 1) % poly.length])
    if (x && x.u >= 0 && x.u <= 1 && x.t > 0 && x.t < 1) ts.push(x.t)
  }
  ts.sort((a, b) => a - b)
  const out = []
  for (let i = 0; i + 1 < ts.length; i++) {
    if (ts[i + 1] - ts[i] < 1e-9) continue
    if (pointInPolygon(lerp(p, q, (ts[i] + ts[i + 1]) / 2), poly)) out.push([ts[i], ts[i + 1]])
  }
  return out
}

/**
 * Prepared occluders for fast ray tests: wall facets (full height) and obstacle prisms.
 * `blocked(P, S)` is true when the open segment P→S (3D) crosses a wall or an obstacle.
 */
export function occluders(ws, obstacles) {
  const facets = allFacets(ws)
  const obs = (obstacles || []).map(o => ({ ...o, _poly: o.shape === 'circle' ? null : obstaclePolygon(o) }))
  // Bounding boxes for a cheap reject.
  for (const o of obs) {
    if (o.shape === 'circle') { o._bb = [o.x - o.r, o.y - o.r, o.x + o.r, o.y + o.r]; continue }
    const xs = o._poly.map(p => p.x), ys = o._poly.map(p => p.y)
    o._bb = [Math.min(...xs), Math.min(...ys), Math.max(...xs), Math.max(...ys)]
  }
  const T_END = 1 - 1e-4
  return {
    facets, obs,
    blocked(P, S, skip) {
      const p = { x: P.x, y: P.y }, q = { x: S.x, y: S.y }
      for (let i = 0; i < facets.length; i++) {
        const f = facets[i]
        if (f === skip) continue
        const x = segInter(p, q, f.a, f.b)
        if (x && x.t > 1e-6 && x.t < T_END && x.u >= -1e-9 && x.u <= 1 + 1e-9) return true
      }
      const minx = Math.min(p.x, q.x), maxx = Math.max(p.x, q.x), miny = Math.min(p.y, q.y), maxy = Math.max(p.y, q.y)
      for (let i = 0; i < obs.length; i++) {
        const o = obs[i], bb = o._bb
        if (bb[0] > maxx || bb[2] < minx || bb[1] > maxy || bb[3] < miny) continue
        for (const [t0, t1] of insideIntervals(o, p, q)) {
          // z(t) is linear along the segment; intersect [t0,t1] with the obstacle's z range.
          const a = Math.max(t0, 1e-6), b = Math.min(t1, T_END)
          if (b <= a) continue
          const za = P.z + (S.z - P.z) * a, zb = P.z + (S.z - P.z) * b
          if (Math.max(za, zb) >= o.zmin && Math.min(za, zb) <= o.zmax) return true
        }
      }
      return false
    },
  }
}

// ---- Ray casting (frustum outlines, "Aim at" fallbacks) ------------------------------------------

/**
 * First hit of the ray origin + t·dir (3D, t > 0) against the room: walls, floor, ceiling and
 * obstacles. Returns {t, point, surface: 'wall'|'floor'|'ceiling'|'obstacle', wall?} or null.
 */
export function castRay(ws, height, obstacles, origin, dir) {
  let best = null
  const take = (t, surface, extra) => { if (t > 1e-6 && (!best || t < best.t)) best = { t, surface, ...extra } }
  const o2 = { x: origin.x, y: origin.y }, d2 = { x: dir.x, y: dir.y }
  if (Math.hypot(d2.x, d2.y) > 1e-9) {
    const far = add(o2, mul(d2, 1e6))
    for (const w of ws) for (const f of w.facets) {
      const x = segInter(o2, far, f.a, f.b)
      if (x && x.t > 0 && x.u >= -1e-9 && x.u <= 1 + 1e-9) {
        const t = x.t * 1e6, z = origin.z + dir.z * t
        if (z >= 0 && z <= height) take(t, 'wall', { wall: w.i, facet: f })
      }
    }
  }
  if (dir.z < -1e-12) take(-origin.z / dir.z, 'floor')
  if (dir.z > 1e-12) take((height - origin.z) / dir.z, 'ceiling')
  for (const ob of obstacles || []) {
    // Top/bottom caps and sides, approximated by sampling the footprint intervals along the ray.
    const far = add(o2, mul(d2, 1e6))
    const ivs = Math.hypot(d2.x, d2.y) > 1e-9 ? insideIntervals(ob, o2, far).map(([a, b]) => [a * 1e6, b * 1e6])
      : (obstacleContains(ob, o2) ? [[0, Infinity]] : [])
    for (const [a, b] of ivs) {
      // Within [a,b] the ray is above the footprint; find where z enters [zmin, zmax].
      let lo = Math.max(a, 1e-6), hi = b
      if (Math.abs(dir.z) > 1e-12) {
        const tz0 = (ob.zmin - origin.z) / dir.z, tz1 = (ob.zmax - origin.z) / dir.z
        lo = Math.max(lo, Math.min(tz0, tz1)); hi = Math.min(hi, Math.max(tz0, tz1))
      } else if (origin.z < ob.zmin || origin.z > ob.zmax) continue
      if (hi >= lo) take(lo, 'obstacle', { obstacle: ob.id })
    }
  }
  if (best) best.point = { x: origin.x + dir.x * best.t, y: origin.y + dir.y * best.t, z: origin.z + dir.z * best.t }
  return best
}
