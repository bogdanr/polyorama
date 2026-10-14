// Polyorama Planner – live frustum outlines (plan 3.4). A few dozen rays per device, cheap enough
// to follow a drag in real time (the heat-map waits for the drag to end).
import { castRay } from './geom.js'
import { projectorFrame, sensorFrame } from './sim.js'

const dirOf = (fr, u, v) => {
  const x = fr.F.x + fr.R.x * u + fr.U.x * v, y = fr.F.y + fr.R.y * u + fr.U.y * v, z = fr.F.z + fr.R.z * u + fr.U.z * v
  const l = Math.hypot(x, y, z)
  return { x: x / l, y: y / l, z: z / l }
}

/** Image boundary of a projector traced onto the room: {O, loop: [pts], corners: [4 pts], centre}. */
export function projectorOutline(doc, ws, p, n = 64) {
  const fr = projectorFrame(doc, p)
  const { O, tw, th, vlo } = fr
  const hit = (u, v) => {
    const h = castRay(ws, doc.room.height, doc.obstacles, O, dirOf(fr, u, v))
    return h ? h.point : null
  }
  const per = Math.max(2, Math.round(n / 4))
  const loop = []
  const edge = (u0, v0, u1, v1) => { for (let k = 0; k < per; k++) { const t = k / per; const pt = hit(u0 + (u1 - u0) * t, v0 + (v1 - v0) * t); if (pt) loop.push(pt) } }
  const L = -tw / 2, Rr = tw / 2, B = vlo, T = vlo + th
  edge(L, B, Rr, B); edge(Rr, B, Rr, T); edge(Rr, T, L, T); edge(L, T, L, B)
  const corners = [hit(L, B), hit(Rr, B), hit(Rr, T), hit(L, T)]
  return { O, loop, corners, centre: hit(0, vlo + th / 2), frame: fr }
}

/** Sensor frustum: near rectangle, far rectangle (clipped by the room) and the 4 edge ends. */
export function sensorOutline(doc, ws, s, override) {
  const fr = sensorFrame(s, override)
  const [near, far] = fr.model.range
  const ends = [], nearRect = [], farRect = []
  for (const [u, v] of [[-1, -1], [1, -1], [1, 1], [-1, 1]]) {
    const d = dirOf(fr, u * fr.th, v * fr.tv)
    const cosA = d.x * fr.F.x + d.y * fr.F.y + d.z * fr.F.z
    const h = castRay(ws, doc.room.height, doc.obstacles, fr.O, d)
    const tFar = far / cosA, tNear = near / cosA
    const t = h ? Math.min(h.t, tFar) : tFar
    const at = k => ({ x: fr.O.x + d.x * k, y: fr.O.y + d.y * k, z: fr.O.z + d.z * k })
    ends.push(at(t)); farRect.push(at(tFar)); nearRect.push(at(Math.min(tNear, t)))
  }
  return { O: fr.O, ends, nearRect, farRect, frame: fr }
}
