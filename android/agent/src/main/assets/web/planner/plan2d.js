// Polyorama Planner – 2D plan editor (plan planner-3d v2, phase 2). Canvas 2D, imperative.
// Draws the room from the kernel, handles pan/zoom (wheel, pinch), drawing a new outline, corner /
// wall / curve handles, the palette (openings snap to walls, obstacles go on the floor), devices
// (drag to move, knob to turn) and the viewer point with its coverage ring.
//
// Projector images (plan image-drag phase 3): a wall image is a coloured bar just inside its wall,
// a floor / ceiling image its rectangle. Drag one to move the projector (it keeps its angles), drag
// the ends / corners of the selected image to resize it. Snapping and room limits are the kernel's
// (kernel/place.js), shared with the 3D view.
//
// Callbacks: live(doc) during a drag (no history), commit(doc, before) at the end, select(sel),
// aimAt(point) when the Aim tool is on, tool(name) to drop back to Select.

import { walls, outlinePolygon, pointAlong, segDist, dist, obstaclePolygon, obstacleContains, pointInPolygon, rad, deg, sub, dot, len } from './kernel/geom.js'
import { splitWall, withRoom, newId } from './kernel/doc.js'
import { projectorOutline, sensorOutline } from './kernel/outline.js'
import { heatCanvas, lightCanvas, DEVICE_COLORS, SENSOR_COLOR } from './heat.js'
import { imageRect, dragContext, dragStep, solvePose, surfacePoint, SNAP_CM } from './kernel/place.js'
import { t } from './i18n.js'
import { fmt } from './ui.js'
import { lineOn, DEFAULT_SHOW } from './show.js'
import { F_KINECT, F_IMAGE } from './kernel/overlap.js'

const devColor = (dv, type, i) => (type === 'projector' ? dv.color || DEVICE_COLORS[i % DEVICE_COLORS.length] : SENSOR_COLOR)
const CLUSTER_PX = 12

const OPENING_DEFAULTS = { door: { width: 90, sill: 0, height: 205 }, window: { width: 120, sill: 90, height: 130 }, passage: { width: 100, sill: 0, height: 210 }, zone: { width: 150, sill: 50, height: 120 } }
const OBSTACLE_DEFAULTS = {
  pillar: { shape: 'rect', w: 30, d: 30, zmin: 0, zmax: null },
  beam: { shape: 'rect', w: 200, d: 25, zmin: null, zmax: null },
  furniture: { shape: 'rect', w: 200, d: 90, zmin: 0, zmax: 80 },
  person: { shape: 'circle', r: 25, zmin: 0, zmax: 175 },
}
export const OPENING_TOOLS = Object.keys(OPENING_DEFAULTS)
export const OBSTACLE_TOOLS = Object.keys(OBSTACLE_DEFAULTS)

const clone = o => JSON.parse(JSON.stringify(o))
const round = (v, g) => Math.round(v / g) * g

export class Plan2D {
  constructor(canvas, cb) {
    this.c = canvas; this.g = canvas.getContext('2d'); this.cb = cb
    this.k = 0.1; this.ox = 0; this.oy = 0           // px per cm, screen offset of plan (0,0)
    this.st = { doc: null, sel: null, res: null, tool: 'select', snap: true, heat: 'none', scale: null }
    this.draft = null; this.hover = null; this.drag = null; this.ptrs = new Map(); this.lastTap = null
    this.fitted = false
    const on = (t, f, o) => canvas.addEventListener(t, f, o)
    on('pointerdown', e => this.down(e)); on('pointermove', e => this.move(e)); on('pointerup', e => this.up(e)); on('pointercancel', e => this.up(e, true))
    on('wheel', e => { e.preventDefault(); this.zoomAt(e.offsetX, e.offsetY, Math.exp(-e.deltaY * 0.0015)) }, { passive: false })
    on('dblclick', e => this.dbl(this.pos(e)))
    this.ro = new ResizeObserver(() => this.resize()); this.ro.observe(canvas)
    this.resize()
  }

  destroy() { this.ro.disconnect() }

  update(st) {
    const roomChanged = !this.st.doc || JSON.stringify(this.st.doc.room) !== JSON.stringify(st.doc.room)
    Object.assign(this.st, st)
    if (roomChanged) { this.ws = walls(st.doc.room); this.poly = outlinePolygon(this.ws) }
    if (st.res !== this._res || st.heat !== this._heat || st.scale !== this._scale) {
      this._res = st.res; this._heat = st.heat; this._scale = st.scale
      const f = st.res?.surfaces.find(s => s.kind === 'floor')
      const real = st.heat === 'none'
      this.floorImg = f && (!real || f.rgb) ? { canvas: real ? lightCanvas(f, true) : heatCanvas(f, st.heat, st.scale, true), light: real, bb: f.bb, cols: f.cols, rows: f.rows, du: f.du } : null
      this.litCols = st.res ? Object.fromEntries(st.res.surfaces.filter(s => s.kind === 'wall').map(s => {
        const lit = new Uint8Array(s.cols)
        for (let i = 0; i < s.count.length; i++) if (s.count[i]) lit[i % s.cols] = 1
        return [s.wall, { lit, du: s.du }]
      })) : null
    }
    if (this.ws && st.doc.room.corners.length >= 3 && st.doc !== this._rdoc) {
      this._rdoc = st.doc; this.rects = new Map()
      for (const p of st.doc.projectors) { try { const r = imageRect(st.doc, this.ws, p); if (r) this.rects.set(p.id, r) } catch (e) { /* degenerate */ } }
    }
    if (st.tool !== 'draw' && this.draft) this.draft = null
    if (!this.fitted && this.st.doc.room.corners.length >= 3) this.fit()
    this.draw()
  }

  // ---- view ----
  resize() {
    const r = this.c.getBoundingClientRect(), dpr = window.devicePixelRatio || 1
    this.w = r.width; this.h = r.height
    this.c.width = Math.max(1, Math.round(r.width * dpr)); this.c.height = Math.max(1, Math.round(r.height * dpr))
    this.g.setTransform(dpr, 0, 0, dpr, 0, 0)
    if (this.st.doc) { if (!this.fitted) this.fit(); this.draw() }
  }

  fit() {
    const cs = this.st.doc?.room.corners
    if (!this.w) return
    if (!cs || cs.length < 3) { this.k = Math.min(this.w, this.h) / 800; this.ox = this.w / 2 - 300 * this.k; this.oy = this.h / 2 + 250 * this.k; this.draw(); return }
    const pts = this.poly || cs
    const xs = pts.map(p => p.x), ys = pts.map(p => p.y)
    const x0 = Math.min(...xs), x1 = Math.max(...xs), y0 = Math.min(...ys), y1 = Math.max(...ys)
    // Room for the toolbar (left on desktop, top on a phone) and the hint (bottom).
    const phone = innerWidth <= 760, pl = phone ? 36 : 100, pr = 36, pt = phone ? 96 : 50, pb = 70
    this.k = Math.min((this.w - pl - pr) / Math.max(50, x1 - x0), (this.h - pt - pb) / Math.max(50, y1 - y0))
    this.ox = pl + (this.w - pl - pr) / 2 - (x0 + x1) / 2 * this.k; this.oy = pt + (this.h - pt - pb) / 2 + (y0 + y1) / 2 * this.k
    this.fitted = true
    this.draw()
  }

  zoomAt(sx, sy, f) {
    const k = Math.max(0.01, Math.min(20, this.k * f)), p = this.toPlan(sx, sy)
    this.k = k; this.ox = sx - p.x * k; this.oy = sy + p.y * k
    this.draw()
  }

  S(p) { return { x: this.ox + p.x * this.k, y: this.oy - p.y * this.k } }
  toPlan(sx, sy) { return { x: (sx - this.ox) / this.k, y: (this.oy - sy) / this.k } }
  pos(e) { const r = this.c.getBoundingClientRect(); return { sx: e.clientX - r.left, sy: e.clientY - r.top } }
  tol(e) { return e && e.pointerType === 'touch' ? 20 : 10 }

  snapPt(p, extra = []) {
    if (!this.st.snap) return { x: Math.round(p.x), y: Math.round(p.y) }
    const q = { x: round(p.x, 10), y: round(p.y, 10) }
    const t = 8 / this.k
    for (const o of extra) { if (Math.abs(p.x - o.x) < t) q.x = o.x; if (Math.abs(p.y - o.y) < t) q.y = o.y }
    return q
  }

  // ---- hit testing ----
  hit(sx, sy, e) {
    const d = this.st.doc, tol = this.tol(e), P = this.toPlan(sx, sy), sel = this.st.sel
    const near = (p, r = tol) => { const s = this.S(p); return Math.hypot(s.x - sx, s.y - sy) <= r }
    for (const c of this.chips || []) if (sx >= c.box[0] && sx <= c.box[2] && sy >= c.box[1] && sy <= c.box[3]) return { type: 'chip', dtype: c.type, id: c.id }
    const selDv = sel && (sel.type === 'projector' || sel.type === 'sensor') ? (sel.type === 'projector' ? d.projectors : d.sensors).find(x => x.id === sel.id) : null
    if (selDv) {
      const s = this.S(selDv), a = rad(selDv.yaw)
      if (Math.hypot(s.x + Math.cos(a) * 34 - sx, s.y - Math.sin(a) * 34 - sy) <= tol) return { type: 'knob', dtype: sel.type, id: selDv.id }
      const b = this.badgeBox(selDv)
      if (sx >= b[0] - 4 && sx <= b[2] + 4 && sy >= b[1] - 4 && sy <= b[3] + 4) return { type: 'height', dtype: sel.type, id: selDv.id }
    }
    // Devices under the pointer (a rig stacks several on one spot): the selected one wins, so a
    // drag moves it; a tap on an already selected stack cycles through it (see up()).
    const stack = []
    for (const [type, list] of [['projector', d.projectors], ['sensor', d.sensors]]) for (let i = list.length - 1; i >= 0; i--) if (near(list[i], tol + 4)) stack.push({ type, id: list[i].id })
    if (stack.length) {
      const cur = stack.find(x => sel && x.type === sel.type && x.id === sel.id)
      return { ...(cur || stack[0]), stack, wasSel: !!cur }
    }
    if (d.settings.viewer && near(d.settings.viewer, tol + 2)) return { type: 'viewer' }
    const img = this.hitImage(sx, sy, P, tol)
    if (img && img.type === 'imgzoom') return img
    // A bar sits just inside its wall, next to the wall's corner / curve handles: the closer wins.
    if (img && img.bar && this.ws) {
      const w = this.ws[+this.rects.get(img.id).surface.slice(1)]
      const dw = Math.min(...w.facets.map(f => segDist(P, f.a, f.b).d)) * this.k
      if (img.d < dw) return img
    }
    if (this.ws) {
      const ci = d.room.corners.findIndex(c => near(c))
      if (ci >= 0) return { type: 'corner', i: ci }
      for (const w of this.ws) if (near(pointAlong(w, w.length / 2), tol)) return { type: 'mid', i: w.i }
      for (const o of d.openings) {
        const w = this.ws[o.wall]
        if (!w) continue
        const a = pointAlong(w, o.offset), b = pointAlong(w, o.offset + o.width)
        if (segDist(P, a, b).d * this.k <= tol) return { type: 'opening', id: o.id }
      }
    }
    if (img && img.bar) return img
    for (let i = d.obstacles.length - 1; i >= 0; i--) if (obstacleContains(d.obstacles[i], P)) return { type: 'obstacle', id: d.obstacles[i].id }
    if (img) return img
    if (this.ws) for (const w of this.ws) for (const f of w.facets) if (segDist(P, f.a, f.b).d * this.k <= tol) return { type: 'wall', i: w.i, s: f.s0 + segDist(P, f.a, f.b).t * f.length }
    return null
  }

  /** Screen points of a wall image bar (just inside the wall): [start, end] for u0..u1. */
  barPts(r) {
    const w = this.ws[+r.surface.slice(1)]
    if (!w) return null
    const off = 13 / this.k, at = u => {
      const s = Math.max(0, Math.min(w.length, u)), p = pointAlong(w, s)
      const f = w.facets.find(x => s <= x.s1 + 1e-9) || w.facets[w.facets.length - 1]
      return this.S({ x: p.x + f.nin.x * off, y: p.y + f.nin.y * off })
    }
    return { w, at }
  }

  /** Image under the pointer: resize handles of the selected one first, then bars / rectangles. */
  hitImage(sx, sy, P, tol) {
    if (!this.rects || this.st.tool !== 'select') return null
    const sel = this.st.sel, ids = [...this.rects.keys()].reverse()
    if (sel?.type === 'projector') ids.sort((a, b) => (b === sel.id) - (a === sel.id))
    if (sel?.type === 'projector' && this.rects.has(sel.id)) {
      const r = this.rects.get(sel.id)
      if (r.kind === 'wall') {
        const b = this.barPts(r)
        if (b) for (const [k, u] of [[0, r.u0], [1, r.u1]]) { const q = b.at(u); if (Math.hypot(q.x - sx, q.y - sy) <= tol + 2) return { type: 'imgzoom', id: sel.id, corner: k } }
      } else for (let k = 0; k < 4; k++) {
        const q = this.S({ x: r.cornersUV[k].u, y: r.cornersUV[k].v })
        if (Math.hypot(q.x - sx, q.y - sy) <= tol + 2) return { type: 'imgzoom', id: sel.id, corner: k }
      }
    }
    for (const id of ids) {
      const r = this.rects.get(id)
      if (r.kind !== 'wall') continue
      const b = this.barPts(r)
      if (!b) continue
      for (let k = 0; k < 12; k++) {
        const a = b.at(r.u0 + (r.u1 - r.u0) * k / 12), c = b.at(r.u0 + (r.u1 - r.u0) * (k + 1) / 12)
        const dd = segDist({ x: sx, y: sy }, a, c).d
        if (dd <= Math.max(6, tol - 2)) return { type: 'img', id, bar: true, d: dd }
      }
    }
    for (const id of ids) {
      const r = this.rects.get(id)
      if (r.kind === 'wall') continue
      if (pointInPolygon(P, r.cornersUV.map(c => ({ x: c.u, y: c.v })))) return { type: 'img', id }
    }
    return null
  }

  /** Arc position of plan point P along wall w (nearest facet). */
  along(w, P) {
    let best = null
    for (const f of w.facets) { const sd = segDist(P, f.a, f.b); if (!best || sd.d < best.d) best = { d: sd.d, s: f.s0 + sd.t * f.length, f } }
    // Past the ends: extend along the end facets so a drag can leave the wall.
    const f0 = w.facets[0], f1 = w.facets[w.facets.length - 1]
    if (best.s <= 1e-6) return dot(sub(P, f0.a), f0.dir)
    if (best.s >= w.length - 1e-6) return w.length + dot(sub(P, f1.b), f1.dir)
    return best.s
  }

  /** Starts / restarts an image drag at plan point P (current pose from dr.cur). */
  imgStart(dr, P) {
    const before = dr.before, p = (dr.cur || before).projectors.find(x => x.id === dr.h.id)
    const rect = imageRect(before, this.ws, p)
    if (!rect) return false
    const mode = dr.h.type === 'imgzoom' ? 'zoom' : 'move'
    let anchor = null
    if (mode === 'zoom') anchor = rect.kind === 'wall' ? { u: dr.h.corner ? rect.u0 : rect.u1, v: rect.cv } : { ...rect.cornersUV[(dr.h.corner + 2) % 4] }
    const ctx = dragContext(before, this.ws, p, { rect, mode, anchor, threshold: Math.max(SNAP_CM, 10 / this.k) })
    if (!ctx) return false
    dr.img = { ctx, rect, p, P0: P, s0: rect.kind === 'wall' ? this.along(this.ws[+rect.surface.slice(1)], P) : 0 }
    return true
  }

  imgMove(dr, P, e) {
    if (!dr.img && !this.imgStart(dr, dr.P)) return
    const { ctx, rect } = dr.img
    ctx.snap = this.st.snap && !e.altKey
    let want
    if (dr.h.type === 'imgzoom') {
      if (rect.kind === 'wall') {
        const s = this.along(this.ws[+rect.surface.slice(1)], P)
        want = { width: Math.max(10, Math.abs(s - ctx.anchor.u)) }
      } else {
        const a = ctx.anchor, c = rect.cornersUV[dr.h.corner], dx = c.u - a.u, dy = c.v - a.v
        const k = ((P.x - a.u) * dx + (P.y - a.v) * dy) / (dx * dx + dy * dy || 1)
        want = { width: Math.max(10, rect.w * k) }
      }
    } else if (rect.kind === 'wall') {
      const w = this.ws[+rect.surface.slice(1)], du = this.along(w, P) - dr.img.s0, cu = rect.cu + du
      if (cu < -10 || cu > w.length + 10) {
        // Past a wall end: continue on the neighbouring wall, then restart from here.
        const n = this.ws.length, i = w.i, j = cu > w.length ? (i + 1) % n : (i - 1 + n) % n
        const u = cu > w.length ? cu - w.length : this.ws[j].length + cu
        const res = solvePose(dr.before, this.ws, dr.img.p, { surface: 'w' + j, u, v: rect.cv, width: rect.w })
        if (res.patch && !res.clamped) { dr.cur = dr.base = this.patched(dr.base || dr.before, dr.h.id, res.patch); this.imgStart(dr, P); this.cb.live(dr.cur) }
        this.fb = { res, sx: this.S(P).x, sy: this.S(P).y }
        return
      }
      want = { du, dv: 0 }
    } else want = { du: P.x - dr.img.P0.x, dv: P.y - dr.img.P0.y }
    const res = dragStep(ctx, want)
    if (res.patch) { dr.cur = this.patched(dr.base || dr.before, dr.h.id, res.patch); this.cb.live(dr.cur) }
    const q = this.S(P)
    this.fb = { res, sx: q.x, sy: q.y, rect: res.rect || rect }
    this.draw()
  }

  patched(doc, id, patch) { const d = clone(doc); Object.assign(d.projectors.find(x => x.id === id), patch); return d }

  /** Snap guides, the red limit outline and the readout of the image being dragged. */
  drawFeedback() {
    const fb = this.fb, d = this.st.doc
    if (!fb || !this.ws) return
    const g = this.g, r = fb.res.rect || fb.rect
    g.save()
    if (r) for (const gd of fb.res.guides || []) {
      g.strokeStyle = gd.kind === 'edge' ? '#9adfe8' : '#ffffff'; g.lineWidth = 1; g.setLineDash([5, 4]); g.beginPath()
      if (r.kind === 'wall') {
        if (gd.axis !== 'u') continue
        const p = surfacePoint(this.ws, d.room.height, r.surface, gd.at, 0), w = this.ws[+r.surface.slice(1)]
        const f = w.facets.find(x => gd.at <= x.s1 + 1e-9) || w.facets[w.facets.length - 1]
        const a = this.S({ x: p.x - f.nin.x * 8 / this.k, y: p.y - f.nin.y * 8 / this.k }), b = this.S({ x: p.x + f.nin.x * 30 / this.k, y: p.y + f.nin.y * 30 / this.k })
        g.moveTo(a.x, a.y); g.lineTo(b.x, b.y)
      } else {
        const a = gd.axis === 'u' ? this.S({ x: gd.at, y: gd.from }) : this.S({ x: gd.from, y: gd.at })
        const b = gd.axis === 'u' ? this.S({ x: gd.at, y: gd.to }) : this.S({ x: gd.to, y: gd.at })
        g.moveTo(a.x, a.y); g.lineTo(b.x, b.y)
      }
      g.stroke()
    }
    g.setLineDash([])
    if (fb.res.clamped && r && r.kind !== 'wall') {
      g.strokeStyle = '#ff4d4d'; g.lineWidth = 2; g.beginPath()
      r.cornersUV.forEach((c, k) => { const q = this.S({ x: c.u, y: c.v }); k ? g.lineTo(q.x, q.y) : g.moveTo(q.x, q.y) }); g.closePath(); g.stroke()
    }
    const lines = []
    if (r) lines.push(t('img_readout', { w: fmt(r.w / 100, 2), h: fmt(r.h / 100, 2), d: fmt(r.distance / 100, 2) }))
    if (fb.res.label) lines.push(t('snap_' + fb.res.label, { pct: d.settings.blend || 0 }))
    const pj = d.projectors.find(x => x.id === this.drag?.h?.id)
    if (fb.res.clamped) lines.push('⚠ ' + t('clamp_' + fb.res.clamped + (fb.res.clamped === 'floor' && pj?.mount !== 'hang' ? '_stand' : '')))
    g.font = '12px system-ui, sans-serif'; g.textAlign = 'left'; g.textBaseline = 'top'
    const wmax = Math.max(...lines.map(l => g.measureText(l).width)) + 14
    const x = Math.min(this.w - wmax - 4, fb.sx + 16), y = Math.max(4, fb.sy - 18 * lines.length - 16)
    g.fillStyle = 'rgba(10,10,12,.9)'; g.fillRect(x, y, wmax, 18 * lines.length + 6)
    lines.forEach((l, i) => { g.fillStyle = fb.res.clamped && i === lines.length - 1 ? '#ff8a80' : '#ddd'; g.fillText(l, x + 7, y + 4 + 18 * i) })
    g.restore()
  }

  /** Wall images as coloured bars just inside their wall; handles on the selected image. */
  drawImages() {
    if (!this.rects) return
    const g = this.g, d = this.st.doc, sel = this.st.sel
    d.projectors.forEach((p, i) => {
      const r = this.rects.get(p.id)
      if (!r) return
      const col = devColor(p, 'projector', i), isSel = sel?.type === 'projector' && sel.id === p.id
      if (r.kind === 'wall') {
        const b = this.barPts(r)
        if (!b) return
        g.strokeStyle = col + (isSel ? 'ff' : 'aa'); g.lineWidth = isSel ? 6 : 4; g.lineCap = 'butt'; g.beginPath()
        for (let k = 0; k <= 16; k++) { const q = b.at(r.u0 + (r.u1 - r.u0) * k / 16); k ? g.lineTo(q.x, q.y) : g.moveTo(q.x, q.y) }
        g.stroke()
        if (isSel) for (const u of [r.u0, r.u1]) { const q = b.at(u); g.fillStyle = '#fff'; g.fillRect(q.x - 4, q.y - 4, 8, 8) }
      } else if (isSel) {
        for (const c of r.cornersUV) { const q = this.S({ x: c.u, y: c.v }); g.fillStyle = '#fff'; g.fillRect(q.x - 4, q.y - 4, 8, 8) }
      }
    })
  }

  nearestWall(P) {
    let best = null
    for (const w of this.ws || []) for (const f of w.facets) {
      const sd = segDist(P, f.a, f.b)
      if (!best || sd.d < best.d) best = { d: sd.d, wall: w.i, s: f.s0 + sd.t * f.length, w }
    }
    return best
  }

  // ---- pointer ----
  down(e) {
    this.c.setPointerCapture(e.pointerId)
    const p = this.pos(e)
    this.ptrs.set(e.pointerId, p)
    if (this.ptrs.size === 2) {
      const [a, b] = [...this.ptrs.values()]
      this.drag = { type: 'pinch', d0: Math.hypot(a.sx - b.sx, a.sy - b.sy), k0: this.k, c: { sx: (a.sx + b.sx) / 2, sy: (a.sy + b.sy) / 2 }, ox: this.ox, oy: this.oy }
      return
    }
    const doc = this.st.doc, tool = this.st.tool
    const P = this.toPlan(p.sx, p.sy)
    const start = { ...p, P, moved: false, before: doc, e }
    if (tool === 'draw' || tool === 'aim' || tool === 'projector-place' || OPENING_TOOLS.includes(tool) || OBSTACLE_TOOLS.includes(tool) || e.button === 1) {
      this.drag = { type: e.button === 1 ? 'pan' : 'tool', ...start, ox: this.ox, oy: this.oy }
      return
    }
    const h = this.hit(p.sx, p.sy, e)
    if (h && h.type === 'chip') { this.cb.select({ type: h.dtype, id: h.id }); this.drag = null; return }
    this.drag = { ...start, type: h ? h.type : 'pan', h, ox: this.ox, oy: this.oy, work: clone(doc) }
    if (h && h.type !== 'mid' && h.type !== 'knob' && h.type !== 'height' && h.type !== 'imgzoom') this.cb.select(this.selOf(h))
    if (!h) this.cb.select(null)
  }

  selOf(h) {
    if (h.type === 'img' || h.type === 'imgzoom') return { type: 'projector', id: h.id }
    if (h.type === 'corner') return { type: 'corner', i: h.i }
    if (h.type === 'wall' || h.type === 'mid') return { type: 'wall', i: h.i }
    if (h.type === 'knob' || h.type === 'height') return { type: h.dtype, id: h.id }
    if (h.type === 'viewer') return { type: 'viewer' }
    return { type: h.type, id: h.id }
  }

  move(e) {
    const p = this.pos(e)
    if (this.ptrs.has(e.pointerId)) this.ptrs.set(e.pointerId, p)
    const dr = this.drag
    if (!dr) {
      if (this.st.tool === 'draw' && this.draft) { this.draftHover = this.draftSnap(this.toPlan(p.sx, p.sy)); this.draw() }
      else if (e.pointerType === 'mouse') {
        const h = this.st.tool === 'select' ? this.hit(p.sx, p.sy, e) : null
        const cur = h ? (h.type === 'wall' ? 'move' : h.type === 'mid' ? 'ns-resize' : h.type === 'imgzoom' ? 'nwse-resize' : 'grab') : (this.st.tool === 'select' ? 'default' : 'crosshair')
        this.c.style.cursor = cur
        if (this.st.tool === 'draw') { this.draftHover = this.draftSnap(this.toPlan(p.sx, p.sy)); this.draw() }
      }
      return
    }
    if (dr.type === 'pinch') {
      const [a, b] = [...this.ptrs.values()]
      const d1 = Math.hypot(a.sx - b.sx, a.sy - b.sy), c = { sx: (a.sx + b.sx) / 2, sy: (a.sy + b.sy) / 2 }
      const k = Math.max(0.01, Math.min(20, dr.k0 * d1 / dr.d0))
      const P0 = { x: (dr.c.sx - dr.ox) / dr.k0, y: (dr.oy - dr.c.sy) / dr.k0 }
      this.k = k; this.ox = c.sx - P0.x * k; this.oy = c.sy + P0.y * k
      this.draw(); return
    }
    if (!dr.moved && Math.hypot(p.sx - dr.sx, p.sy - dr.sy) < 4) return
    dr.moved = true
    const P = this.toPlan(p.sx, p.sy), dP = { x: P.x - dr.P.x, y: P.y - dr.P.y }
    if (dr.type === 'pan' || (dr.type === 'tool' && e.pointerType !== 'mouse' && this.st.tool !== 'draw')) {
      this.ox = dr.ox + (p.sx - dr.sx); this.oy = dr.oy + (p.sy - dr.sy); this.draw(); return
    }
    if (dr.type === 'tool') { if (this.st.tool === 'draw') { this.draftHover = this.draftSnap(P); this.draw() } return }
    if (dr.h.type === 'img' || dr.h.type === 'imgzoom') return this.imgMove(dr, P, e)
    const d = clone(dr.work), base = dr.work
    const h = dr.h
    if (h.type === 'corner') {
      const n = d.room.corners.length
      const nb = [base.room.corners[(h.i + n - 1) % n], base.room.corners[(h.i + 1) % n]]
      const q = this.snapPt({ x: base.room.corners[h.i].x + dP.x, y: base.room.corners[h.i].y + dP.y }, nb)
      d.room.corners[h.i].x = q.x; d.room.corners[h.i].y = q.y
    } else if (h.type === 'wall') {
      const n = d.room.corners.length, a = base.room.corners[h.i], b = base.room.corners[(h.i + 1) % n]
      const L = dist(a, b) || 1, nrm = { x: -(b.y - a.y) / L, y: (b.x - a.x) / L }
      let m = dot(dP, nrm)
      if (this.st.snap) m = round(m, 5)
      for (const j of [h.i, (h.i + 1) % n]) { d.room.corners[j].x = base.room.corners[j].x + nrm.x * m; d.room.corners[j].y = base.room.corners[j].y + nrm.y * m }
    } else if (h.type === 'mid') {
      const n = d.room.corners.length, a = base.room.corners[h.i], b = base.room.corners[(h.i + 1) % n]
      const L = dist(a, b) || 1, out = { x: (b.y - a.y) / L, y: -(b.x - a.x) / L }
      let s = dot(sub(P, { x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 }), out)
      if (Math.abs(s) * this.k < 8) s = 0
      s = Math.max(-L / 2 + 1, Math.min(L / 2 - 1, Math.round(s)))
      d.room.corners[h.i].bulge = s
    } else if (h.type === 'opening') {
      const o = d.openings.find(x => x.id === h.id), nw = this.nearestWall(P)
      if (o && nw) { o.wall = nw.wall; o.offset = Math.max(0, Math.min(nw.w.length - o.width, Math.round(nw.s - o.width / 2))) }
    } else if (h.type === 'obstacle') {
      const o = d.obstacles.find(x => x.id === h.id), o0 = base.obstacles.find(x => x.id === h.id)
      const q = this.snapPt({ x: o0.x + dP.x, y: o0.y + dP.y })
      o.x = q.x; o.y = q.y
      if (o.pts) o.pts = o0.pts.map(p => ({ x: p.x + q.x - o0.x, y: p.y + q.y - o0.y }))
    } else if (h.type === 'projector' || h.type === 'sensor') {
      const list = h.type === 'projector' ? d.projectors : d.sensors, b0 = (h.type === 'projector' ? base.projectors : base.sensors).find(x => x.id === h.id)
      const dv = list.find(x => x.id === h.id), q = this.st.snap ? { x: round(b0.x + dP.x, 5), y: round(b0.y + dP.y, 5) } : { x: Math.round(b0.x + dP.x), y: Math.round(b0.y + dP.y) }
      dv.x = q.x; dv.y = q.y
    } else if (h.type === 'knob') {
      const list = h.dtype === 'projector' ? d.projectors : d.sensors, dv = list.find(x => x.id === h.id)
      let yaw = deg(Math.atan2(P.y - dv.y, P.x - dv.x))
      yaw = this.st.snap ? round(yaw, 5) : Math.round(yaw * 10) / 10
      if (yaw <= -180) yaw += 360
      dv.yaw = yaw
    } else if (h.type === 'height') {
      // Drag up = higher: 1 screen px = 1 cm, whatever the zoom.
      const list = h.dtype === 'projector' ? d.projectors : d.sensors, dv = list.find(x => x.id === h.id)
      const b0 = (h.dtype === 'projector' ? base.projectors : base.sensors).find(x => x.id === h.id)
      let z = b0.height - (p.sy - dr.sy)
      if (this.st.snap) z = round(z, 5)
      dv.height = Math.max(5, Math.min(d.room.height - 5, Math.round(z)))
    } else if (h.type === 'viewer') {
      const v0 = base.settings.viewer
      d.settings.viewer = { ...v0, x: Math.round(v0.x + dP.x), y: Math.round(v0.y + dP.y) }
    }
    dr.cur = d
    this.cb.live(d)
  }

  up(e, cancel) {
    this.ptrs.delete(e.pointerId)
    const dr = this.drag
    if (!dr) return
    if (dr.type === 'pinch') { if (this.ptrs.size === 0) this.drag = null; return }
    this.drag = null
    if (this.fb) { this.fb = null; this.draw() }
    if (cancel) { if (dr.cur) this.cb.live(dr.before); return }
    if (dr.moved) { if (dr.cur) this.cb.commit(dr.cur, dr.before); return }
    // A tap.
    const P = this.toPlan(dr.sx, dr.sy), tool = this.st.tool
    if (dr.h?.stack?.length > 1 && dr.h.wasSel) {   // cycle through a stack of devices
      const k = dr.h.stack.findIndex(x => x.type === dr.h.type && x.id === dr.h.id)
      const nx = dr.h.stack[(k + 1) % dr.h.stack.length]
      this.cb.select({ type: nx.type, id: nx.id }); return
    }
    const now = Date.now()
    if (e.pointerType !== 'mouse' && this.lastTap && now - this.lastTap.t < 320 && Math.hypot(this.lastTap.sx - dr.sx, this.lastTap.sy - dr.sy) < 20) { this.lastTap = null; this.dbl(dr); return }
    this.lastTap = { t: now, sx: dr.sx, sy: dr.sy }
    if (tool === 'draw') return this.drawTap(P)
    if (tool === 'projector-place') { this.cb.place?.(P); return }
    if (tool === 'aim') { this.cb.aimAt({ x: P.x, y: P.y, z: 0 }); return }
    const doc = this.st.doc
    if (OPENING_TOOLS.includes(tool)) {
      const nw = this.nearestWall(P)
      if (!nw || nw.d * this.k > 60) return
      const def = OPENING_DEFAULTS[tool], width = Math.min(def.width, nw.w.length)
      const o = { id: newId('o'), kind: tool, wall: nw.wall, offset: Math.max(0, Math.min(nw.w.length - width, Math.round(nw.s - width / 2))), ...def, width }
      this.cb.commit({ ...doc, openings: [...doc.openings, o] }, doc)
      this.cb.select({ type: 'opening', id: o.id }); this.cb.tool('select')
      return
    }
    if (OBSTACLE_TOOLS.includes(tool)) {
      const def = OBSTACLE_DEFAULTS[tool], H = doc.room.height
      const q = this.snapPt(P)
      const o = { id: newId('b'), kind: tool, ...def, x: q.x, y: q.y, zmin: def.zmin ?? H - 30, zmax: def.zmax ?? H, rot: 0 }
      this.cb.commit({ ...doc, obstacles: [...doc.obstacles, o] }, doc)
      this.cb.select({ type: 'obstacle', id: o.id }); this.cb.tool('select')
    }
  }

  dbl(p) {
    if (this.st.tool !== 'select') return
    const h = this.hit(p.sx, p.sy, p.e)
    if (h && h.type === 'wall') {
      const d = splitWall(this.st.doc, h.i, h.s)
      if (d !== this.st.doc) { this.cb.commit(d, this.st.doc); this.cb.select({ type: 'corner', i: h.i + 1 }) }
    }
  }

  // ---- drawing a new outline ----
  draftSnap(P) {
    const pts = this.draft || []
    if (pts.length >= 3 && dist(this.S(P), this.S(pts[0])) < 14) return { ...pts[0], close: true }
    if (!this.st.snap) return { x: Math.round(P.x), y: Math.round(P.y) }
    if (!pts.length) return this.snapPt(P)
    const last = pts[pts.length - 1], v = sub(P, last), L = len(v)
    let a = Math.atan2(v.y, v.x)
    const a45 = Math.round(a / (Math.PI / 4)) * Math.PI / 4
    if (Math.abs(a - a45) < rad(7)) a = a45
    const Ls = round(L, 10)
    const q = { x: Math.round(last.x + Math.cos(a) * Ls), y: Math.round(last.y + Math.sin(a) * Ls) }
    if (pts.length >= 2) { const f = pts[0], t = 8 / this.k; if (Math.abs(q.x - f.x) < t) q.x = f.x; if (Math.abs(q.y - f.y) < t) q.y = f.y }
    return q
  }

  drawTap(P) {
    const q = this.draftSnap(P)
    this.draft = this.draft || []
    if (q.close) return this.closeDraft()
    const last = this.draft[this.draft.length - 1]
    if (last && dist(last, q) < 1) return
    this.draft.push({ x: q.x, y: q.y })
    this.cb.draft?.(this.draft.length)
    this.draw()
  }

  /** Typed length while drawing: a new corner `cm` away along the current rubber-band direction. */
  draftLength(cm) {
    if (!this.draft || !this.draft.length) return false
    const last = this.draft[this.draft.length - 1], h = this.draftHover || { x: last.x + 1, y: last.y }
    const v = sub(h, last), L = len(v) || 1
    this.draft.push({ x: Math.round(last.x + v.x / L * cm), y: Math.round(last.y + v.y / L * cm) })
    this.cb.draft?.(this.draft.length)
    this.draw()
    return true
  }

  closeDraft() {
    if (!this.draft || this.draft.length < 3) return false
    const doc = this.st.doc
    const d = withRoom(doc, this.draft.map(p => ({ x: p.x, y: p.y, bulge: 0 })))
    this.draft = null; this.fitted = false
    this.cb.commit(d, doc); this.cb.tool('select'); this.cb.draft?.(0)
    return true
  }

  cancelDraft() { this.draft = null; this.cb.draft?.(0); this.draw() }

  // ---- rendering ----
  draw() {
    const g = this.g, d = this.st.doc
    if (!d || !this.w) return
    g.clearRect(0, 0, this.w, this.h)
    this.drawGrid()
    const ws = this.ws
    if (ws && d.room.corners.length >= 3) {
      g.beginPath(); this.poly.forEach((p, i) => { const s = this.S(p); i ? g.lineTo(s.x, s.y) : g.moveTo(s.x, s.y) }); g.closePath()
      g.fillStyle = '#101214'; g.fill()
      if (this.floorImg) {
        const f = this.floorImg, a = this.S({ x: f.bb[0], y: f.bb[1] + f.rows * f.du })
        g.save(); g.clip(); g.imageSmoothingEnabled = true; g.globalAlpha = f.light ? 0.75 : 0.9
        g.drawImage(f.canvas, a.x, a.y, f.cols * f.du * this.k, f.rows * f.du * this.k)
        g.restore()
      }
      this.drawLit()
      for (const o of d.obstacles) this.drawObstacle(o)
      this.drawWalls()
      for (const o of d.openings) this.drawOpening(o)
      this.drawImages()
      this.drawOverlaps()
      this.drawLabels()
    }
    this.drawViewer()
    this.labels = []
    const items = [...d.sensors.map((s, i) => ['sensor', s, i]), ...d.projectors.map((p, i) => ['projector', p, i])]
    for (const [type, dv, i] of items) this.drawFootprint(dv, type, i)
    // Devices sharing a spot (a rig) are drawn as one icon with a count (U10).
    const clusters = []
    for (const it of items) {
      const s = this.S(it[1]), c = clusters.find(c => Math.hypot(c.s.x - s.x, c.s.y - s.y) < CLUSTER_PX)
      if (c) c.items.push(it); else clusters.push({ s, items: [it] })
    }
    const sl = this.st.sel
    for (const c of clusters) {
      if (c.items.length === 1) { const [type, dv, i] = c.items[0]; this.drawIcon(dv, type, i) }
      else this.drawCluster(c)
    }
    if (sl && (sl.type === 'projector' || sl.type === 'sensor')) {
      const list = sl.type === 'projector' ? d.projectors : d.sensors, i = list.findIndex(x => x.id === sl.id)
      if (i >= 0) this.drawIcon(list[i], sl.type, i)
    }
    this.drawChips(clusters)
    this.drawDraft()
    this.drawScale()
    this.drawFeedback()
  }

  /**
   * Live overlaps (V2): hatched cells on the floor, thick marks just inside the walls; red = Kinect
   * IR patterns, amber = projector images, grey = Kinect v2 (milder interference).
   */
  drawOverlaps() {
    const lv = this.st.live, show = this.st.show || DEFAULT_SHOW
    if (!lv || !show.overlaps) return
    const g = this.g, half = lv.step / 2
    const colOf = f => (f & F_KINECT ? '#ff4d4d' : f & F_IMAGE ? '#ffb54a' : '#9aa0a8')
    g.save()
    lv.surfs.forEach((sf, si) => {
      const base = lv.offs[si]
      for (let i = 0; i < sf.mask.length; i++) {
        const f = lv.flags[base + i]
        if (!f || sf.kind === 'ceiling') continue
        const x = sf.pos[i * 3], y = sf.pos[i * 3 + 1], col = colOf(f)
        if (sf.kind === 'floor') {
          const a = this.S({ x: x - half, y: y + half }), w = lv.step * this.k
          g.fillStyle = col + '30'; g.fillRect(a.x, a.y, w, w)
          g.strokeStyle = col + 'cc'; g.lineWidth = 1; g.beginPath(); g.moveTo(a.x, a.y + w); g.lineTo(a.x + w, a.y); g.stroke()
        } else {
          const n = { x: sf.nrm[i * 3], y: sf.nrm[i * 3 + 1] }, t = { x: -n.y, y: n.x }, off = 4 / this.k
          const a = this.S({ x: x + n.x * off - t.x * half, y: y + n.y * off - t.y * half }), b = this.S({ x: x + n.x * off + t.x * half, y: y + n.y * off + t.y * half })
          g.strokeStyle = col; g.lineWidth = 3; g.beginPath(); g.moveTo(a.x, a.y); g.lineTo(b.x, b.y); g.stroke()
        }
      }
    })
    g.restore()
  }

  /** "overlaps K-E · 0.4 m²" chips next to each overlapping device (or stack); tap one to select the partner. */
  drawChips(clusters) {
    this.chips = []
    const lv = this.st.live, show = this.st.show || DEFAULT_SHOW, d = this.st.doc
    if (!lv || !show.overlaps) return
    const g = this.g
    g.font = '11px system-ui, sans-serif'; g.textBaseline = 'middle'; g.textAlign = 'left'
    for (const c of clusters) {
      let row = 0
      // A stack of devices gets one summary chip (the list has the details); tap selects the first.
      const hits = c.items.filter(([, dv]) => lv.byDevice[dv.id]?.length)
      if (hits.length > 1) {
        const pairs = new Set()
        for (const [, dv] of hits) for (const o of lv.byDevice[dv.id]) pairs.add([dv.id, o.id].sort().join())
        const kin = hits.some(([ty]) => ty === 'sensor'), txt = t('ov_chip_stack', { n: pairs.size })
        const w = g.measureText(txt).width + 12, x = c.s.x + 16, y = c.s.y + 14, col = kin ? '#ff4d4d' : '#ffb54a'
        g.fillStyle = 'rgba(10,10,12,.88)'; g.strokeStyle = col; g.lineWidth = 1
        g.beginPath(); g.roundRect ? g.roundRect(x, y - 8, w, 16, 8) : g.rect(x, y - 8, w, 16); g.fill(); g.stroke()
        g.fillStyle = col; g.fillText(txt, x + 6, y + 0.5)
        this.chips.push({ box: [x, y - 8, x + w, y + 8], type: hits[0][0], id: hits[0][1].id })
        continue
      }
      for (const [type, dv] of c.items) {
        const list = lv.byDevice[dv.id]
        if (!list || !list.length) continue
        const top = [...list].sort((a, b) => b.area - a.area)[0]
        const txt = `${dv.name} ⟷ ${top.name} · ${fmt(top.area, 1)} m²${list.length > 1 ? ` +${list.length - 1}` : ''}`
        const w = g.measureText(txt).width + 12, x = c.s.x + 16, y = c.s.y + 14 + row * 18
        const col = type === 'sensor' ? (top.v2 ? '#9aa0a8' : '#ff4d4d') : '#ffb54a'
        g.fillStyle = 'rgba(10,10,12,.88)'; g.strokeStyle = col; g.lineWidth = 1
        g.beginPath(); g.roundRect ? g.roundRect(x, y - 8, w, 16, 8) : g.rect(x, y - 8, w, 16); g.fill(); g.stroke()
        g.fillStyle = col; g.fillText(txt, x + 6, y + 0.5)
        this.chips.push({ box: [x, y - 8, x + w, y + 8], type, id: top.id })
        if (++row >= 4) break
      }
    }
  }

  drawGrid() {
    const g = this.g
    for (const [step, col] of [[10, '#0c0c0c'], [100, '#1d1d1d']]) {
      if (step * this.k < 6) continue
      g.strokeStyle = col; g.lineWidth = 1; g.beginPath()
      const a = this.toPlan(0, this.h), b = this.toPlan(this.w, 0)
      for (let x = Math.floor(a.x / step) * step; x <= b.x; x += step) { const s = this.S({ x, y: 0 }).x; g.moveTo(s, 0); g.lineTo(s, this.h) }
      for (let y = Math.floor(a.y / step) * step; y <= b.y; y += step) { const s = this.S({ x: 0, y }).y; g.moveTo(0, s); g.lineTo(this.w, s) }
      g.stroke()
    }
  }

  drawLit() {
    if (!this.litCols) return
    const g = this.g
    g.strokeStyle = 'rgba(63,216,232,.85)'; g.lineWidth = 5; g.lineCap = 'butt'
    for (const w of this.ws) {
      const lc = this.litCols[w.i]
      if (!lc) continue
      g.beginPath()
      for (let c = 0; c < lc.lit.length; c++) {
        if (!lc.lit[c]) continue
        const p0 = pointAlong(w, c * lc.du), p1 = pointAlong(w, (c + 1) * lc.du)
        const f = w.facets[Math.min(w.facets.length - 1, Math.floor(c * lc.du / (w.length / w.facets.length)))]
        const off = 5 / this.k
        const a = this.S({ x: p0.x - f.nin.x * off, y: p0.y - f.nin.y * off }), b = this.S({ x: p1.x - f.nin.x * off, y: p1.y - f.nin.y * off })
        g.moveTo(a.x, a.y); g.lineTo(b.x, b.y)
      }
      g.stroke()
    }
  }

  drawWalls() {
    const g = this.g, sel = this.st.sel
    for (const w of this.ws) {
      const isSel = sel && sel.type === 'wall' && sel.i === w.i
      g.strokeStyle = isSel ? '#3FD8E8' : '#D9D9D9'; g.lineWidth = isSel ? 4 : 3; g.lineCap = 'round'
      g.beginPath()
      w.facets.forEach((f, k) => { const a = this.S(f.a), b = this.S(f.b); if (!k) g.moveTo(a.x, a.y); g.lineTo(b.x, b.y) })
      g.stroke()
      if (this.st.tool === 'select') {
        const m = this.S(pointAlong(w, w.length / 2))
        g.fillStyle = w.bulge ? '#FFB54A' : '#555'
        g.beginPath(); g.moveTo(m.x, m.y - 5); g.lineTo(m.x + 5, m.y); g.lineTo(m.x, m.y + 5); g.lineTo(m.x - 5, m.y); g.closePath(); g.fill()
      }
    }
    if (this.st.tool === 'select') this.st.doc.room.corners.forEach((c, i) => {
      const s = this.S(c), isSel = sel && sel.type === 'corner' && sel.i === i
      g.fillStyle = isSel ? '#3FD8E8' : '#000'; g.strokeStyle = isSel ? '#3FD8E8' : '#D9D9D9'; g.lineWidth = 2
      g.beginPath(); g.arc(s.x, s.y, isSel ? 6 : 5, 0, Math.PI * 2); g.fill(); g.stroke()
    })
  }

  drawLabels() {
    const g = this.g
    g.font = '11px system-ui, sans-serif'; g.textAlign = 'center'; g.textBaseline = 'middle'
    for (const w of this.ws) {
      if (w.length * this.k < 40) continue
      const m = pointAlong(w, w.length / 2), f = w.facets[Math.floor(w.facets.length / 2)]
      const s = this.S({ x: m.x + f.nin.x * 16 / this.k, y: m.y + f.nin.y * 16 / this.k })
      const t = (w.length / 100).toFixed(2) + ' m'
      g.fillStyle = 'rgba(0,0,0,.6)'; const tw = g.measureText(t).width + 8; g.fillRect(s.x - tw / 2, s.y - 8, tw, 16)
      g.fillStyle = '#9a9a9a'; g.fillText(t, s.x, s.y)
    }
  }

  drawOpening(o) {
    const w = this.ws[o.wall]
    if (!w) return
    const g = this.g, sel = this.st.sel, isSel = sel && sel.type === 'opening' && sel.id === o.id
    const pts = []
    for (let s = o.offset; s <= o.offset + o.width + 0.01; s += Math.max(2, o.width / 12)) pts.push(this.S(pointAlong(w, Math.min(s, o.offset + o.width))))
    const col = { door: '#B07A45', window: '#7FC8FF', passage: '#000', zone: '#FF8C28' }[o.kind]
    g.lineCap = 'butt'
    g.strokeStyle = '#000'; g.lineWidth = 6; g.beginPath(); pts.forEach((p, i) => i ? g.lineTo(p.x, p.y) : g.moveTo(p.x, p.y)); g.stroke()
    g.strokeStyle = isSel ? '#3FD8E8' : col; g.lineWidth = o.kind === 'passage' ? 1 : 4
    if (o.kind === 'passage' || o.kind === 'zone') g.setLineDash([4, 3])
    g.beginPath(); pts.forEach((p, i) => i ? g.lineTo(p.x, p.y) : g.moveTo(p.x, p.y)); g.stroke(); g.setLineDash([])
    if (o.kind === 'door') {
      const a = pointAlong(w, o.offset), f = w.facets[0], r = o.width * this.k, s = this.S(a)
      const ang = Math.atan2(-(f.dir.y), f.dir.x), angN = Math.atan2(-(f.nin.y), f.nin.x)
      g.strokeStyle = 'rgba(176,122,69,.5)'; g.lineWidth = 1
      g.beginPath(); g.moveTo(s.x, s.y); g.arc(s.x, s.y, r, ang, angN, ((angN - ang + 3 * Math.PI) % (2 * Math.PI)) - Math.PI < 0); g.stroke()
    }
  }

  drawObstacle(o) {
    const g = this.g, sel = this.st.sel, isSel = sel && sel.type === 'obstacle' && sel.id === o.id
    g.beginPath()
    if (o.shape === 'circle') { const s = this.S(o); g.arc(s.x, s.y, o.r * this.k, 0, Math.PI * 2) }
    else obstaclePolygon(o).forEach((p, i) => { const s = this.S(p); i ? g.lineTo(s.x, s.y) : g.moveTo(s.x, s.y) })
    if (o.kind === 'person') return this.drawPerson(o, isSel)
    g.closePath()
    g.fillStyle = o.kind === 'beam' ? 'rgba(140,140,160,.25)' : 'rgba(110,110,110,.55)'
    g.fill(); g.strokeStyle = isSel ? '#3FD8E8' : o.kind === 'beam' ? '#888' : '#999'; g.lineWidth = isSel ? 2 : 1
    if (o.kind === 'beam') g.setLineDash([5, 4])
    g.stroke(); g.setLineDash([])
  }

  /** Top view of a person (R5): shoulders, head and nose, turned to `facing`. */
  drawPerson(o, isSel) {
    const g = this.g, s = this.S(o), k = this.k, r = o.r * k, a = rad(o.facing || 0)
    g.save(); g.translate(s.x, s.y); g.rotate(-a)
    g.fillStyle = isSel ? 'rgba(120,150,190,.85)' : 'rgba(90,110,140,.75)'; g.strokeStyle = isSel ? '#3FD8E8' : '#9aa'
    g.lineWidth = isSel ? 2 : 1
    g.beginPath(); g.ellipse(-r * 0.05, 0, r * 0.42, r * 0.95, 0, 0, Math.PI * 2); g.fill(); g.stroke()
    g.fillStyle = '#d0ae92'; g.beginPath(); g.arc(r * 0.05, 0, r * 0.38, 0, Math.PI * 2); g.fill()
    g.beginPath(); g.moveTo(r * 0.4, -r * 0.12); g.lineTo(r * 0.6, 0); g.lineTo(r * 0.4, r * 0.12); g.closePath(); g.fill()
    g.restore()
  }

  /** Projector image traced onto the room / Kinect reach; only the selected one is bright. */
  drawFootprint(dv, type, i) {
    const g = this.g, d = this.st.doc, s = this.S(dv), sel = this.st.sel, isSel = sel && sel.type === type && sel.id === dv.id
    if (!this.ws || d.room.corners.length < 3) return
    const col = devColor(dv, type, i), real = this.st.heat === 'none', show = this.st.show || DEFAULT_SHOW
    if (show.hidden.includes(dv.id)) return
    const on = lineOn(show, d, isSel, dv.id)
    try {
      if (type === 'projector') {
        if (!show.outlines || !on) return
        const o = projectorOutline(d, this.ws, dv, 48)
        if (o.loop.length > 2) {
          g.beginPath(); o.loop.forEach((p, k) => { const q = this.S(p); k ? g.lineTo(q.x, q.y) : g.moveTo(q.x, q.y) }); g.closePath()
          if (!real || isSel) { g.fillStyle = col + (isSel ? '30' : '14'); g.fill() }
          g.strokeStyle = col + (isSel ? 'dd' : '55'); g.lineWidth = isSel ? 2 : 1; g.stroke()
          if (isSel) {
            g.strokeStyle = col + '88'; g.lineWidth = 1; g.beginPath()
            for (const c of o.corners) if (c) { const q = this.S(c); g.moveTo(s.x, s.y); g.lineTo(q.x, q.y) }
            g.stroke()
          }
        }
      } else if (show.cones && (on || this.st.heat === 'sensors')) {
        const o = sensorOutline(d, this.ws, dv, '')
        g.strokeStyle = isSel ? '#c9d2dc' : '#6c7580'; g.lineWidth = 1; g.setLineDash([3, 3]); g.beginPath()
        for (const p of o.ends) { const q = this.S(p); g.moveTo(s.x, s.y); g.lineTo(q.x, q.y) }
        o.ends.forEach((p, k) => { const q = this.S(p); k ? g.lineTo(q.x, q.y) : g.moveTo(q.x, q.y) }); g.closePath()
        g.stroke(); g.setLineDash([])
      }
    } catch (err) { /* degenerate geometry while drawing */ }
  }

  /** Screen box of the selected device's height badge (left of its heading). */
  badgeBox(dv) {
    const s = this.S(dv), a = rad(dv.yaw) + Math.PI / 2
    const cx = s.x + Math.cos(a) * 40, cy = s.y - Math.sin(a) * 40
    return [cx - 33, cy - 10, cx + 33, cy + 10]
  }

  drawIcon(dv, type, i) {
    const g = this.g, s = this.S(dv), sel = this.st.sel, isSel = sel && sel.type === type && sel.id === dv.id
    const col = devColor(dv, type, i)
    const a = rad(dv.yaw)
    g.save(); g.translate(s.x, s.y); g.rotate(-a)
    if (type === 'projector') { g.fillStyle = col; g.fillRect(-9, -7, 16, 14); g.beginPath(); g.arc(7, 0, 4, 0, Math.PI * 2); g.fillStyle = '#000'; g.fill(); g.strokeStyle = col; g.stroke() }
    else { g.fillStyle = '#111'; g.strokeStyle = col; g.lineWidth = 2; g.fillRect(-3, -11, 7, 22); g.strokeRect(-3, -11, 7, 22) }
    if (dv.mount === 'hang') { g.strokeStyle = '#fff8'; g.lineWidth = 1; g.beginPath(); g.arc(0, 0, 3, 0, Math.PI * 2); g.stroke() }
    if (isSel) { g.strokeStyle = '#fff'; g.lineWidth = 1.5; g.strokeRect(-13, -13, 26, 26) }
    g.restore()
    if (isSel) {
      const k = { x: s.x + Math.cos(a) * 34, y: s.y - Math.sin(a) * 34 }
      g.strokeStyle = '#fff'; g.lineWidth = 1; g.beginPath(); g.moveTo(s.x, s.y); g.lineTo(k.x, k.y); g.stroke()
      g.fillStyle = '#fff'; g.beginPath(); g.arc(k.x, k.y, 5, 0, Math.PI * 2); g.fill()
      // Height badge: drag it up/down to raise/lower the device (U2).
      const b = this.badgeBox(dv)
      g.fillStyle = 'rgba(0,0,0,.8)'; g.strokeStyle = '#fff'; g.lineWidth = 1
      g.beginPath(); g.roundRect ? g.roundRect(b[0], b[1], b[2] - b[0], b[3] - b[1], 10) : g.rect(b[0], b[1], b[2] - b[0], b[3] - b[1]); g.fill(); g.stroke()
      g.fillStyle = '#fff'; g.font = '11px system-ui, sans-serif'; g.textAlign = 'center'; g.textBaseline = 'middle'
      g.fillText(`↕ ${Math.round(dv.height)} cm`, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2 + 0.5)
    }
    if (isSel || (this.st.show || DEFAULT_SHOW).labels) this.label(dv.name, s, a, isSel ? '#fff' : col, isSel)
  }

  /** One icon for a stack of devices: a disc with the count, colour ticks for the projectors. */
  drawCluster(c) {
    const g = this.g, s = c.s, n = c.items.length, sel = this.st.sel
    if (c.items.some(([type, dv]) => sel && sel.type === type && sel.id === dv.id)) return this.clusterBadge(c, true)
    // Heading ticks (one per device, in its colour), so the rig still shows where things point.
    for (const [type, dv, i] of c.items) {
      const a = rad(dv.yaw), col = devColor(dv, type, i), r0 = type === 'projector' ? 13 : 13, r1 = type === 'projector' ? 22 : 18
      g.strokeStyle = col; g.lineWidth = type === 'projector' ? 3 : 1.5
      g.beginPath(); g.moveTo(s.x + Math.cos(a) * r0, s.y - Math.sin(a) * r0); g.lineTo(s.x + Math.cos(a) * r1, s.y - Math.sin(a) * r1); g.stroke()
    }
    this.clusterBadge(c, false)
    const nP = c.items.filter(x => x[0] === 'projector').length
    const names = c.items.map(x => x[1].name)
    let txt = names.join(', ')
    this.g.font = '11px system-ui, sans-serif'
    if (g.measureText(txt).width > 130) txt = `${nP} P + ${n - nP} K`
    if ((this.st.show || DEFAULT_SHOW).labels) this.label(txt, s, -Math.PI / 2, '#ccc', false, 26)
  }

  clusterBadge(c, dim) {
    const g = this.g, s = c.s
    g.fillStyle = dim ? 'rgba(20,20,20,.6)' : '#151515'; g.strokeStyle = '#ddd'; g.lineWidth = 1.5
    g.beginPath(); g.arc(s.x, s.y, 11, 0, Math.PI * 2); g.fill(); g.stroke()
    if (!dim) { g.fillStyle = '#fff'; g.font = 'bold 11px system-ui, sans-serif'; g.textAlign = 'center'; g.textBaseline = 'middle'; g.fillText(String(c.items.length), s.x, s.y + 0.5) }
  }

  /** Label behind the heading; skipped if it would overlap one already drawn (unless forced). */
  label(text, s, a, color, force, dist = 18) {
    const g = this.g
    g.font = '11px system-ui, sans-serif'; g.textAlign = 'center'; g.textBaseline = 'top'; g.fillStyle = color
    const lx = s.x - Math.cos(a) * dist, ly = s.y + Math.sin(a) * dist + 6, lw = g.measureText(text).width
    const box = [lx - lw / 2, ly, lx + lw / 2, ly + 12]
    const hitL = (this.labels || []).some(b => box[0] < b[2] && box[2] > b[0] && box[1] < b[3] && box[3] > b[1])
    if (!hitL || force) { g.fillText(text, lx, ly); (this.labels ||= []).push(box) }
  }

  drawViewer() {
    const v = this.st.doc.settings.viewer || this.st.res?.room.viewer
    if (!v) return
    const g = this.g, s = this.S(v), arcs = this.st.res?.room.arcs, R = 26
    if (arcs) {
      g.lineWidth = 4
      for (let k = 0; k < arcs.length; k++) {
        const a0 = 2 * Math.PI * k / arcs.length, a1 = 2 * Math.PI * (k + 1) / arcs.length
        g.strokeStyle = arcs[k] ? '#3FD8E8' : '#2a2a2a'
        g.beginPath(); g.arc(s.x, s.y, R, -a1, -a0); g.stroke()
      }
    }
    const sel = this.st.sel?.type === 'viewer'
    g.strokeStyle = sel ? '#3FD8E8' : '#ddd'; g.lineWidth = 1.5
    g.beginPath(); g.ellipse(s.x, s.y, 9, 5.5, 0, 0, Math.PI * 2); g.stroke()
    g.fillStyle = g.strokeStyle; g.beginPath(); g.arc(s.x, s.y, 2.5, 0, Math.PI * 2); g.fill()
  }

  drawDraft() {
    if (this.st.tool !== 'draw') return
    const g = this.g, pts = this.draft || [], h = this.draftHover
    g.strokeStyle = '#3FD8E8'; g.lineWidth = 2; g.fillStyle = '#3FD8E8'
    g.beginPath(); pts.forEach((p, i) => { const s = this.S(p); i ? g.lineTo(s.x, s.y) : g.moveTo(s.x, s.y) })
    if (h && pts.length) { const s = this.S(h); g.setLineDash([6, 4]); g.lineTo(s.x, s.y) }
    g.stroke(); g.setLineDash([])
    for (const p of pts) { const s = this.S(p); g.beginPath(); g.arc(s.x, s.y, 4, 0, Math.PI * 2); g.fill() }
    if (h) {
      const s = this.S(h)
      g.beginPath(); g.arc(s.x, s.y, h.close ? 9 : 4, 0, Math.PI * 2); g.strokeStyle = '#fff'; g.stroke()
      if (pts.length) {
        const L = dist(pts[pts.length - 1], h)
        g.font = '12px system-ui, sans-serif'; g.fillStyle = '#fff'; g.textAlign = 'left'; g.textBaseline = 'bottom'
        g.fillText((L / 100).toFixed(2) + ' m', s.x + 10, s.y - 6)
      }
    }
  }

  drawScale() {
    const g = this.g
    let L = 100
    for (const c of [10, 20, 50, 100, 200, 500, 1000]) { L = c; if (c * this.k >= 60) break }
    const x = 14, y = this.h - 16, px = L * this.k
    g.strokeStyle = '#888'; g.lineWidth = 1.5; g.beginPath(); g.moveTo(x, y - 4); g.lineTo(x, y); g.lineTo(x + px, y); g.lineTo(x + px, y - 4); g.stroke()
    g.fillStyle = '#888'; g.font = '11px system-ui, sans-serif'; g.textAlign = 'left'; g.textBaseline = 'bottom'
    g.fillText(L >= 100 ? `${L / 100} m` : `${L} cm`, x + px + 6, y + 2)
  }
}
