// Room auto (plan room-auto RA3): a projector linked to a real unit takes, once, what that unit can
// say about how it sits: lens tilt, roll and hung upside down from its tilt sensor, and for a unit
// with a camera the sideways angle to the wall it faces. Nobody is asked anything; what a unit cannot
// say (where along the wall, how high, which wall) stays as it was drawn.
//
// Each group is filled once per link (`p.auto = {unit, tilt, side}`): after that the fields are the
// user's again, so a value changed by hand is never overwritten. Unlink and link again to fill anew.
import { walls, deg, rad } from './kernel/geom.js'
import { call, wallsDiffer, followWalls } from './roomlink.js'
import { PROJECTORS, projectorModel } from './kernel/catalog.js'
import * as D from './kernel/doc.js'

/** A projector aimed further than this (deg) off square is aimed across the room on purpose: its direction is left alone. */
export const MAX_OFF = 20
const r1 = v => Math.round(v * 10) / 10
/** The catalog entry a unit says it is (`plan_model`; a unit that doesn't say: its family's). */
const modelOf = m => PROJECTORS.some(x => x.id === m.plan_model) ? m.plan_model : m.model === 'hy450' ? 'hy450max' : 'hy300'
const wrap = a => { const w = ((a + 180) % 360 + 360) % 360 - 180; return w === -180 ? 180 : w }

/** The yaw (deg) square to the wall projector `p` looks at, or null when it looks at none within MAX_OFF. */
export function squareYaw(doc, p) {
  const f = { x: Math.cos(rad(p.yaw)), y: Math.sin(rad(p.yaw)) }
  let best = null
  for (const w of walls(doc.room)) for (const fc of w.facets) {
    const d = -(f.x * fc.nin.x + f.y * fc.nin.y)
    if (!best || d > best.d) best = { d, yaw: deg(Math.atan2(-fc.nin.y, -fc.nin.x)) }
  }
  return best && best.d >= Math.cos(rad(MAX_OFF)) ? best.yaw : null
}

/**
 * `records`: {unit id: GET /api/room/measured}. Returns `doc` itself when nothing is new.
 *  - tilt (plain wall pose only): pitch = the lens axis above the horizon, roll, flip = hung upside
 *    down (then drawn hanging; the height stays as set), and a HY450 Max or HY350 Max drawn as the
 *    default HY300 becomes its own model, with its measured lens.
 *  - side: yaw = square to the wall it looks at, minus the camera's angle (the unit: + = aimed to the
 *    right of square; plan yaw turns left).
 */
export function applyMeasured(doc, records) {
  let changed = false
  const projectors = doc.projectors.map(p => {
    const m = p.unit && records[p.unit]
    if (!m || m.unit !== p.unit) return p
    const had = p.auto?.unit === p.unit ? p.auto : { unit: p.unit }
    let q = p, a = had
    if (!a.tilt && m.pose?.kind === 'wall' && m.pose.rotation === 0 && Number.isFinite(m.tilt?.pitch_deg)) {
      const up = !!m.pose.upside_down
      q = { ...q, pitch: r1(m.tilt.pitch_deg), roll: r1(+m.tilt.roll_deg || 0), flip: up, ...(up ? { mount: 'hang' } : {}),
        ...(q.model === 'hy300' && modelOf(m) !== 'hy300' ? { model: modelOf(m) } : {}) }
      a = { ...a, tilt: 1 }
    }
    if (!a.side && Number.isFinite(m.camera?.yaw_deg)) {
      const sq = squareYaw(doc, q)
      if (sq != null) { q = { ...q, yaw: r1(wrap(sq - m.camera.yaw_deg)) }; a = { ...a, side: 1 } }
    }
    if (a === had) return p
    changed = true
    return { ...q, auto: a }
  })
  return changed ? { ...doc, projectors } : doc
}

const asked = new Set()

/**
 * What the linked, reachable units measured, for those not filled yet. A unit on an older build, off,
 * or anything that is not a unit (the test mock answers {}) gives nothing. A camera unit that has no
 * sideways angle at the pose it has now is asked once per visit to measure it by itself (about 45 s of
 * patterns on its wall; it refuses with the lamp off or an alignment open).
 */
export async function fetchMeasured(doc, units = [], more = []) {
  const out = {}
  const todo = [...doc.projectors.filter(p => p.unit && !(p.auto?.unit === p.unit && p.auto.tilt && p.auto.side)), ...more.map(unit => ({ unit }))]
    .filter(p => units.find(u => u.unit_id === p.unit)?.online !== false)
  await Promise.all(todo.map(async p => {
    try {
      const m = await call(`/api/u/${p.unit}/api/room/measured`)
      if (!m || m.unit !== p.unit) return
      out[p.unit] = m
      if (m.model === 'hy450' && m.tilt && !m.camera && !asked.has(p.unit)) {
        asked.add(p.unit)
        call(`/api/u/${p.unit}/api/room/measure`, {}).catch(() => {})
      }
    } catch (_) { /* nothing known about this one */ }
  }))
  return out
}

// ---- The room's real projectors appear in the plan by themselves (room-auto RA5) ----------------
//
// A plan kept by the projectors is the plan of their room, so every projector of the room has a
// marker in it: its number, name and colour come from the projector (identity.js), and it starts in
// front of the wall its picture is on (Picture arrangement), beside the others of that wall, at the
// distance where its picture is as wide as a hung projector's usually is. Tilt, upside down and the
// lens are its own sensors' (`records`), so the height follows from where the picture lands. Where it
// really stands nothing can measure: the marker is moved by hand, once. A marker deleted on purpose
// is not put back (`settings.placed`). Which wall of the drawing is the room's front wall nothing can
// measure either: until the plan says (`settings.front`), nobody is placed (a guess would put every
// projector at the wrong wall).

/** A picture's height as a share of the room's: the owner's three taped walls give 0.62 (155 of 250 cm). */
const PICTURE_SHARE = 0.62

/** Unit ids of the room's projectors that have no marker and were never given one. */
export function lacking(doc, room) {
  if (!room?.projectors?.length || doc.room.corners.length < 3 || doc.settings.front == null) return []
  const done = new Set(doc.settings.placed || [])
  return room.projectors.filter(u => u.unit_id && !done.has(u.unit_id) && !doc.projectors.some(p => p.unit === u.unit_id)).map(u => u.unit_id)
}

/** What is known about a projector before it is put in front of its wall: its own model, tilt and mounting (`records`). */
const seedFrom = (doc, records) => (u, { H, rows }) => {
  const m = records[u.unit_id], wall = m?.unit === u.unit_id && m.pose?.kind === 'wall' && m.pose.rotation === 0
  const pitch = wall && Number.isFinite(m.tilt?.pitch_deg) ? m.tilt.pitch_deg : 0, up = wall && !!m.pose.upside_down
  const have = doc.projectors.find(p => p.unit === u.unit_id)
  const model = m?.unit === u.unit_id && (!have || have.model === 'hy300') ? modelOf(m) : have?.model || 'hy300', throwRatio = projectorModel(doc, model).throw_ratio
  // The picture's middle: 0.6 of the room's height (two rows: 0.72 and 0.32), lower when a lens that
  // looks down that steeply would otherwise have to hang above the ceiling.
  const mid = rows > 1 ? H * (0.72 - 0.4 * Math.min(1, u.row / (rows - 1))) : H * 0.6
  const v = width => Math.max(40, Math.min(mid, H - 20 + width * throwRatio * Math.tan(rad(pitch))))
  // Two rows on a wall: the pictures of a row overlap a little, so each one clearly sits under or over
  // its neighbour of the other row (that is how the plan tells rows apart).
  return { pose: { model, pitch, flip: up, mount: up ? 'hang' : 'stand' }, width: 16 / 9 * PICTURE_SHARE * H, v, pack: rows > 1 ? 0.85 : 1 }
}
const placedAt = p => ({ ...p, x: Math.round(p.x), y: Math.round(p.y), height: Math.round(p.height) })

/**
 * Picture arrangement moved a picture to another wall or place: a projector that still stands where it was
 * put by itself (a guess, never moved by hand) follows, with nobody asked. One that was placed by hand
 * stays: the plan then only says so on that projector (inspector).
 */
export function followGuesses(doc, room, records = {}) {
  if (!room?.projectors?.length || doc.room.corners.length < 3 || doc.settings.front == null) return doc
  const guess = new Set(doc.projectors.filter(isGuess).map(p => p.unit))
  const diff = wallsDiffer(doc, room).filter(x => !x.missing && guess.has(x.unit))
  if (!diff.length) return doc
  const ids = diff.map(x => x.unit)
  const next = followWalls(doc, room, diff, seedFrom(doc, records))
  // The direction is square to the new wall again: the camera's sideways angle is filled anew.
  return D.normalize({ ...next, projectors: next.projectors.map(p => { if (!ids.includes(p.unit)) return p; const q = placedAt(p); return { ...q, auto: { unit: p.unit, at: [q.x, q.y], ...(p.auto?.tilt ? { tilt: 1 } : {}) } } }) })
}

/** `doc` with a marker for each real projector it lacks (see above); `doc` itself when there is none to add. */
export function placeReal(doc, room, records = {}) {
  const ids = lacking(doc, room).slice(0, Math.max(0, D.MAX_PROJECTORS - doc.projectors.length))
  if (!ids.length) return doc
  const diff = room.projectors.filter(u => ids.includes(u.unit_id)).map(u => ({ unit: u.unit_id, name: u.name, now: u, plan: null, missing: true }))
  let next = followWalls(doc, room, diff, seedFrom(doc, records))
  next = { ...next, projectors: next.projectors.map(p => { if (!ids.includes(p.unit)) return p; const q = placedAt(p); return { ...q, auto: { unit: p.unit, at: [q.x, q.y] } } }),
    settings: { ...next.settings, placed: [...(doc.settings.placed || []), ...ids] } }
  return D.normalize(next)
}

/** Still where it was put by itself (a guess), not moved by hand yet? */
export const isGuess = p => !!p.auto?.at && p.auto.unit === p.unit && Math.abs(p.x - p.auto.at[0]) < 1 && Math.abs(p.y - p.auto.at[1]) < 1
