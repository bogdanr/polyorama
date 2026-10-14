// Polyorama Planner – heat-map colouring shared by the 2D plan and the 3D view (plan 3.5 / 6.1).
import { M_NONE, M_WINDOW, M_PASSAGE, M_ZONE } from './kernel/sim.js'
export { DEVICE_COLORS } from './kernel/doc.js'

/** 'none' = the realistic view; the others are the "Analyse" layers. */
export const HEAT_MODES = ['none', 'lux', 'lum', 'px', 'count', 'shadow', 'sensors']
export const SENSOR_COLOR = '#9AA4B0'
export const SCALE_KINDS = ['wall', 'floor', 'ceiling']

/** Perceptual-ish ramp (dark blue → cyan → green → yellow → red → white), t ∈ [0, 1]. */
const STOPS = [[0, [20, 30, 90]], [0.2, [30, 110, 200]], [0.4, [40, 200, 190]], [0.6, [140, 220, 70]], [0.8, [250, 200, 50]], [0.93, [250, 90, 50]], [1, [255, 235, 235]]]
export function ramp(t) {
  t = Math.max(0, Math.min(1, t))
  for (let i = 1; i < STOPS.length; i++) {
    if (t <= STOPS[i][0]) {
      const [t0, a] = STOPS[i - 1], [t1, b] = STOPS[i], k = (t - t0) / (t1 - t0)
      return [a[0] + (b[0] - a[0]) * k, a[1] + (b[1] - a[1]) * k, a[2] + (b[2] - a[2]) * k]
    }
  }
  return STOPS[STOPS.length - 1][1]
}
export const DISCRETE = { 1: [70, 200, 90], 2: [240, 200, 60], 3: [240, 80, 60] }
export const SENSOR_DISCRETE = { 1: [70, 200, 120], 2: [60, 170, 240], 3: [170, 120, 255] }

const nice = v => { if (!(v > 0)) return 1; const e = Math.pow(10, Math.floor(Math.log10(v))); const m = v / e; return (m <= 1 ? 1 : m <= 2 ? 2 : m <= 5 ? 5 : 10) * e }

const p95 = vals => { if (!vals.length) return 0; vals.sort((a, b) => a - b); return vals[Math.floor(vals.length * 0.95)] || vals[vals.length - 1] }

/**
 * Legend scale for a continuous mode: one scale per surface kind (walls, floor, ceiling), each the
 * 95th percentile of its lit cells rounded up, so a bright floor projector doesn't flatten the
 * walls. `max` is the overall one (2D plan legend fallback).
 */
export function heatScale(res, mode) {
  if (!res || !['lux', 'lum', 'px'].includes(mode)) return null
  const by = {}, all = []
  for (const k of SCALE_KINDS) {
    const vals = []
    for (const s of res.surfaces) { if (s.kind !== k) continue; const a = s[mode]; if (a) for (let i = 0; i < a.length; i += 2) if (a[i] > 0) vals.push(a[i]) }
    if (vals.length) { by[k] = nice(p95(vals)); all.push(...vals) }
  }
  return { max: all.length ? nice(p95(all)) : 1, byKind: by }
}
const maxFor = (scale, kind) => scale?.byKind?.[kind] || scale?.max || 1

/**
 * RGBA pixels (rows × cols, row 0 = v 0, i.e. bottom of a wall / south of the floor) for one
 * surface. Alpha 0 where nothing is shown, so the base colour of the surface stays visible.
 * `holes` = true also returns alpha 0 for windows/passages (the 3D view cuts them out).
 */
export function heatPixels(s, mode, scale) {
  const n = s.cols * s.rows, px = new Uint8ClampedArray(n * 4)
  for (let i = 0; i < n; i++) {
    const m = s.mask[i]
    if (m === M_NONE || m === M_WINDOW || m === M_PASSAGE) continue
    let c = null, a = 225
    if (mode === 'lux' || mode === 'lum' || mode === 'px') {
      const v = s[mode]?.[i]
      if (v > 0) c = ramp(v / maxFor(scale, s.kind))
    } else if (mode === 'count') {
      const v = s.count?.[i]
      if (v) c = DISCRETE[Math.min(3, v)]
    } else if (mode === 'shadow') {
      if (s.shadow?.[i]) c = [235, 60, 60]
      else if (s.count?.[i]) { c = [120, 120, 120]; a = 140 }
    } else if (mode === 'sensors') {
      const v = s.sensor?.[i]
      if (v) c = SENSOR_DISCRETE[Math.min(3, v)]
    }
    if (m === M_ZONE && !c && mode !== 'none') { c = [255, 140, 40]; a = 70 }
    if (!c) continue
    px[i * 4] = c[0]; px[i * 4 + 1] = c[1]; px[i * 4 + 2] = c[2]; px[i * 4 + 3] = a
  }
  return px
}

/** Paints a surface's heat pixels into a canvas (any size), flipping rows when `flipY`. */
export function heatCanvas(s, mode, scale, flipY) { return toCanvas(s, heatPixels(s, mode, scale), flipY) }

export function legendStops(mode, scale, kind) {
  if (mode === 'count') return [[1, DISCRETE[1]], [2, DISCRETE[2]], [3, DISCRETE[3]]]
  if (mode === 'sensors') return [[1, SENSOR_DISCRETE[1]], [2, SENSOR_DISCRETE[2]], [3, SENSOR_DISCRETE[3]]]
  if (!scale) return []
  const max = kind ? maxFor(scale, kind) : scale.max
  return [0, 0.25, 0.5, 0.75, 1].map(t => [Math.round(t * max * 10) / 10, ramp(t)])
}

/** Exposure of the realistic view: this luminance (cd/m², cinema white) maps to near white. */
export const WHITE_CD = 48

/**
 * RGBA pixels of the projected light for the realistic view (rows × cols, row 0 = v 0): `rgb`
 * (linear cd/m²) through a filmic curve with a fixed exposure, so brightness differences stay
 * visible (no auto-exposure). Alpha 0 where nothing lands.
 */
export function lightPixels(s) {
  const n = s.cols * s.rows, px = new Uint8ClampedArray(n * 4), rgb = s.rgb
  if (!rgb) return px
  const tone = x => { x = x / WHITE_CD * 1.6; const y = x / (1 + x); return 255 * Math.pow(y, 1 / 2.2) }
  for (let i = 0; i < n; i++) {
    const r = rgb[i * 3], g = rgb[i * 3 + 1], b = rgb[i * 3 + 2]
    if (!(r + g + b > 0)) continue
    px[i * 4] = tone(r); px[i * 4 + 1] = tone(g); px[i * 4 + 2] = tone(b); px[i * 4 + 3] = 255
  }
  return px
}

/** Light pixels into a canvas (any size), flipping rows when `flipY`. */
export function lightCanvas(s, flipY) { return toCanvas(s, lightPixels(s), flipY) }

function toCanvas(s, px, flipY) {
  const c = document.createElement('canvas')
  c.width = s.cols; c.height = s.rows
  const g = c.getContext('2d'), img = g.createImageData(s.cols, s.rows)
  if (!flipY) img.data.set(px)
  else for (let r = 0; r < s.rows; r++) img.data.set(px.subarray(r * s.cols * 4, (r + 1) * s.cols * 4), (s.rows - 1 - r) * s.cols * 4)
  g.putImageData(img, 0, 0)
  return c
}
