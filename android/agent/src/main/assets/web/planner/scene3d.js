// Polyorama Planner – 3D view (plan planner-3d v2 phase 3, plan planner-ux v1 R1–R6, U1, U8).
// three.js r180, vendored. Room meshes come from the kernel geometry: walls are faceted quads with
// a canvas texture, floor and ceiling are shapes, obstacles are extrusions.
//
// Two looks:
//  - realistic (heat 'none'): a dark room lit only by the projectors. Each projector paints its
//    identification colour; the kernel adds the coloured light per sample (shadows included), so
//    overlaps blend. Fixed exposure: 48 cd/m² (cinema white) ≈ white. Faint light beams.
//  - analyse (any other heat mode): neutral lighting and the heat-map on every surface.
// Dollhouse is always on: walls between the camera and the room fade instead of hiding the room.

import * as THREE from 'three'
import { OrbitControls } from 'three/addons/OrbitControls.js'
import { TransformControls } from 'three/addons/TransformControls.js'
import { walls, outlinePolygon, obstaclePolygon, deg, rad } from './kernel/geom.js'
import { geometryKey } from './kernel/sim.js'
import { projectorFrame, sensorFrame } from './kernel/sim.js'
import { projectorOutline, sensorOutline } from './kernel/outline.js'
import { heatCanvas, lightCanvas, DEVICE_COLORS } from './heat.js'

const PX_PER_CM = 0.5
const V = p => new THREE.Vector3(p.x, p.y, p.z)
const FADE = 0.13

export function webgl2Available() {
  try { return !!document.createElement('canvas').getContext('webgl2') } catch (e) { return false }
}

const lambert = (color, extra) => new THREE.MeshLambertMaterial({ color, ...extra })
const std = (color, extra) => new THREE.MeshStandardMaterial({ color, roughness: 0.55, metalness: 0.05, ...extra })
/** Capsule/cylinder along +z between z0 and z1 at (x, y). */
function limb(mat, r, x, y, z0, z1) {
  const m = new THREE.Mesh(new THREE.CapsuleGeometry(r, Math.max(0.1, z1 - z0 - 2 * r), 4, 10), mat)
  m.rotation.x = Math.PI / 2; m.position.set(x, y, (z0 + z1) / 2)
  return m
}

/** A simple human figure (R5) facing +x in its own frame, feet at z 0, `h` tall. */
export function personFigure(h, highlight) {
  const g = new THREE.Group()
  const skin = std('#d0ae92', { emissive: highlight ? '#332211' : '#000' })
  const shirt = std('#4d6280', { emissive: highlight ? '#1a2233' : '#000' })
  const pants = std('#2f343d', { emissive: highlight ? '#111' : '#000' })
  const k = h / 175
  const legR = 6.5 * k, hip = 0.5 * h, sh = 0.81 * h
  g.add(limb(pants, legR, 0, 9 * k, 0, hip + legR), limb(pants, legR, 0, -9 * k, 0, hip + legR))
  for (const s of [1, -1]) {   // shoes, pointing forward
    const shoe = new THREE.Mesh(new THREE.BoxGeometry(26 * k, 10 * k, 7 * k), pants)
    shoe.position.set(5 * k, s * 9 * k, 3.5 * k); g.add(shoe)
  }
  const torso = new THREE.Mesh(new THREE.CapsuleGeometry(13 * k, sh - hip - 18 * k, 4, 14), shirt)
  torso.rotation.x = Math.PI / 2; torso.scale.set(0.8, 1.45, 1); torso.position.z = (hip + sh) / 2 + 2 * k
  g.add(torso)
  for (const s of [1, -1]) {
    const arm = limb(shirt, 4.6 * k, 0, 0, -0.36 * h, 0)
    const pivot = new THREE.Group(); pivot.position.set(0, s * 24 * k, sh - 4 * k); pivot.rotation.x = s * 0.12
    pivot.add(arm); g.add(pivot)
    const hand = new THREE.Mesh(new THREE.SphereGeometry(5 * k, 10, 8), skin); hand.position.z = -0.38 * h; pivot.add(hand)
  }
  g.add(limb(skin, 5 * k, 0, 0, sh, sh + 10 * k))   // neck
  const head = new THREE.Mesh(new THREE.SphereGeometry(10.5 * k, 20, 14), skin)
  head.scale.set(1.1, 0.95, 1.18); head.position.z = h - 12 * k; g.add(head)
  const nose = new THREE.Mesh(new THREE.ConeGeometry(2.2 * k, 5 * k, 8), skin)
  nose.rotation.z = -Math.PI / 2; nose.position.set(12 * k, 0, h - 12 * k); g.add(nose)
  return g
}

export class Scene3D {
  constructor(el, cb) {
    this.el = el; this.cb = cb
    const r = this.renderer = new THREE.WebGLRenderer({ antialias: true, preserveDrawingBuffer: true })
    r.setPixelRatio(Math.min(2, window.devicePixelRatio || 1))
    r.toneMapping = THREE.NoToneMapping
    el.appendChild(r.domElement)
    r.domElement.style.display = 'block'; r.domElement.style.touchAction = 'none'
    const sc = this.scene = new THREE.Scene()
    sc.background = new THREE.Color('#050506')
    this.camera = new THREE.PerspectiveCamera(50, 1, 5, 1e5)
    this.camera.up.set(0, 0, 1)
    this.amb = new THREE.AmbientLight(0xffffff, 1.6); sc.add(this.amb)
    this.dl = new THREE.DirectionalLight(0xffffff, 1.2); this.dl.position.set(0.4, -0.8, 1.5); sc.add(this.dl)
    this.roomG = new THREE.Group(); this.devG = new THREE.Group(); this.lineG = new THREE.Group(); this.sliceG = new THREE.Group()
    this.beamG = new THREE.Group(); this.mountG = new THREE.Group()
    sc.add(this.roomG, this.devG, this.lineG, this.sliceG, this.beamG, this.mountG)
    this.controls = new OrbitControls(this.camera, r.domElement)
    this.controls.addEventListener('change', () => this.req())
    this.tc = new TransformControls(this.camera, r.domElement)
    this.tc.setSize(0.8)
    sc.add(this.tc.getHelper())
    this.tc.addEventListener('change', () => this.req())
    this.tc.addEventListener('dragging-changed', e => this.dragChanged(e.value))
    this.tc.addEventListener('objectChange', () => this.dragMove())
    this.roots = new Map()          // device id → root group (kept across updates)
    this.st = {}; this.view = 'orbit'; this.gkey = null
    this.ray = new THREE.Raycaster()
    r.domElement.addEventListener('pointerdown', e => { this.downAt = { x: e.clientX, y: e.clientY, t: Date.now() } })
    r.domElement.addEventListener('pointerup', e => this.click(e))
    this.ro = new ResizeObserver(() => this.resize()); this.ro.observe(el)
    this.resize()
  }

  destroy() { this.ro.disconnect(); this.renderer.dispose(); this.renderer.domElement.remove() }

  req() { if (!this.raf) this.raf = requestAnimationFrame(() => { this.raf = 0; this.fade(); this.renderer.render(this.scene, this.camera) }) }

  resize() {
    const w = this.el.clientWidth || 1, h = this.el.clientHeight || 1
    this.renderer.setSize(w, h, false)
    this.renderer.domElement.style.width = w + 'px'; this.renderer.domElement.style.height = h + 'px'
    this.camera.aspect = w / h; this.camera.updateProjectionMatrix(); this.req()
  }

  get realistic() { return (this.st.heat || 'none') === 'none' }

  /** st: {doc, sel, res, heat, scale, aim, tmode} */
  update(st) {
    const prev = this.st
    this.st = st
    const d = st.doc
    if (d.room.corners.length < 3) { this.clearRoom(); this.req(); return }
    const gk = geometryKey(d)
    const geomChanged = gk !== this.gkey
    if (geomChanged) { this.gkey = gk; this.buildRoom(d); if (!this.framed) this.setView(this.view) }
    if (geomChanged || st.res !== prev.res || st.heat !== prev.heat || st.scale !== prev.scale) this.paint()
    const ok = JSON.stringify(d.obstacles) + JSON.stringify(st.sel || null)
    if (geomChanged || ok !== this.obsKey) { this.obsKey = ok; this.buildObstacles(d, st.sel) }
    this.buildDevices(d, st.sel)
    this.buildSlices()
    this.req()
  }

  // ---- room ----
  clearRoom() {
    for (const o of [...this.roomG.children]) { this.roomG.remove(o); o.traverse(x => { x.geometry?.dispose(); x.material?.map?.dispose(); x.material?.dispose() }) }
    this.wallMeshes = []; this.surfMeshes = {}; this.obsG = null
  }

  buildRoom(d) {
    this.clearRoom()
    const H = d.room.height
    this.ws = walls(d.room); this.poly = outlinePolygon(this.ws)
    for (const w of this.ws) {
      const pos = [], uv = []
      for (const f of w.facets) {
        const A0 = [f.a.x, f.a.y, 0], B0 = [f.b.x, f.b.y, 0], A1 = [f.a.x, f.a.y, H], B1 = [f.b.x, f.b.y, H]
        const u0 = f.s0 / w.length, u1 = f.s1 / w.length
        pos.push(...A0, ...B1, ...B0, ...A0, ...A1, ...B1)
        uv.push(u0, 0, u1, 1, u1, 0, u0, 0, u0, 1, u1, 1)
      }
      const g = new THREE.BufferGeometry()
      g.setAttribute('position', new THREE.Float32BufferAttribute(pos, 3)); g.setAttribute('uv', new THREE.Float32BufferAttribute(uv, 2)); g.computeVertexNormals()
      const m = new THREE.Mesh(g, new THREE.MeshLambertMaterial({ alphaTest: 0.5, side: THREE.DoubleSide }))
      // Fade test: the middle facet's inward normal (walls run CCW, the room is on the left).
      const f = w.facets[Math.floor(w.facets.length / 2)]
      const dx = f.b.x - f.a.x, dy = f.b.y - f.a.y, l = Math.hypot(dx, dy) || 1
      m.userData = { surface: 'w' + w.i, wall: w, canvas: this.wallCanvas(w, H),
        mid: new THREE.Vector3((f.a.x + f.b.x) / 2, (f.a.y + f.b.y) / 2, H / 2), n: new THREE.Vector3(-dy / l, dx / l, 0) }
      this.roomG.add(m); this.wallMeshes.push(m); this.surfMeshes['w' + w.i] = m
    }
    const xs = this.poly.map(p => p.x), ys = this.poly.map(p => p.y)
    const bb = this.bb = { x0: Math.min(...xs), y0: Math.min(...ys), x1: Math.max(...xs), y1: Math.max(...ys) }
    for (const kind of ['floor', 'ceiling']) {
      const shape = new THREE.Shape(this.poly.map(p => new THREE.Vector2(p.x, p.y)))
      const g = new THREE.ShapeGeometry(shape)
      const p = g.attributes.position, uv = g.attributes.uv
      for (let i = 0; i < p.count; i++) { uv.setXY(i, (p.getX(i) - bb.x0) / (bb.x1 - bb.x0), (p.getY(i) - bb.y0) / (bb.y1 - bb.y0)); if (kind === 'ceiling') p.setZ(i, H) }
      if (kind === 'ceiling') { const ix = g.index.array; for (let i = 0; i < ix.length; i += 3) { const t = ix[i + 1]; ix[i + 1] = ix[i + 2]; ix[i + 2] = t } }
      g.computeVertexNormals()
      const m = new THREE.Mesh(g, new THREE.MeshLambertMaterial({ side: THREE.FrontSide }))
      m.userData = { surface: kind }
      this.roomG.add(m); this.surfMeshes[kind] = m
    }
  }

  buildObstacles(d, sel) {
    if (this.obsG) { this.roomG.remove(this.obsG); this.obsG.traverse(x => { x.geometry?.dispose(); x.material?.dispose() }) }
    const G = this.obsG = new THREE.Group()
    for (const o of d.obstacles) {
      const isSel = sel && sel.type === 'obstacle' && sel.id === o.id
      const hgt = Math.max(1, o.zmax - o.zmin)
      let mesh
      if (o.kind === 'person') {
        mesh = personFigure(hgt, isSel)
        mesh.position.set(o.x, o.y, o.zmin); mesh.rotation.z = rad(o.facing || 0)
      } else {
        const pts = o.shape === 'circle' ? null : obstaclePolygon(o)
        const shape = pts ? new THREE.Shape(pts.map(p => new THREE.Vector2(p.x, p.y))) : new THREE.Shape().absarc(o.x, o.y, o.r, 0, Math.PI * 2)
        const col = o.kind === 'furniture' ? '#6b5d4c' : o.kind === 'beam' ? '#8a8a8e' : '#9a9aa0'
        mesh = new THREE.Mesh(new THREE.ExtrudeGeometry(shape, { depth: hgt, bevelEnabled: false, curveSegments: 24 }),
          lambert(col, { emissive: isSel ? '#333' : '#000' }))
        mesh.position.z = o.zmin
      }
      mesh.traverse(x => { x.userData.obstacle = o.id })
      G.add(mesh)
    }
    this.roomG.add(G)
  }

  wallCanvas(w, H) {
    const c = document.createElement('canvas')
    c.width = Math.max(4, Math.min(2048, Math.round(w.length * PX_PER_CM))); c.height = Math.max(4, Math.min(2048, Math.round(H * PX_PER_CM)))
    return c
  }

  /** Repaints every surface texture: base colour, openings, then light (realistic) or heat (analyse). */
  paint() {
    const d = this.st.doc, res = this.st.res, heat = this.st.heat || 'none', real = this.realistic
    if (!this.wallMeshes) return
    this.amb.intensity = real ? 0.55 : 1.6; this.dl.intensity = real ? 0.35 : 1.2
    const H = d.room.height, mats = d.materials
    // Realistic: the room's own lights are off, only a little spill shows the walls.
    const base = (rho, tint = [1, 1, 1.03]) => {
      const v = real ? 10 + rho * 26 : 30 + rho * 110
      return `rgb(${tint.map(t => Math.round(v * t)).join(',')})`
    }
    const surf = id => (res ? res.surfaces.find(s => s.id === id) : null)
    const overlay = (g, s, x, y, w, h) => {
      if (!s || !s.cols || !s.rows) return
      g.imageSmoothingEnabled = true
      if (real) { if (!s.rgb) return; g.globalCompositeOperation = 'lighter'; g.drawImage(lightCanvas(s, true), x, y, w, h); g.globalCompositeOperation = 'source-over' }
      else g.drawImage(heatCanvas(s, heat, this.st.scale, true), x, y, w, h)
    }
    for (const m of this.wallMeshes) {
      const w = m.userData.wall, c = m.userData.canvas, g = c.getContext('2d'), kx = c.width / w.length, kz = c.height / H
      g.clearRect(0, 0, c.width, c.height)
      g.fillStyle = base(mats[w.mat || d.room.wall_mat] ?? 0.8); g.fillRect(0, 0, c.width, c.height)
      const s = surf('w' + w.i)
      overlay(g, s, 0, 0, c.width, c.height)
      for (const o of d.openings.filter(o => o.wall === w.i)) {
        const x = o.offset * kx, y = c.height - (o.sill + o.height) * kz, ww = o.width * kx, hh = o.height * kz
        if (o.kind === 'window' || o.kind === 'passage') g.clearRect(x, y, ww, hh)
        else if (o.kind === 'door') {
          g.strokeStyle = real ? '#3a2818' : '#8a5a30'; g.lineWidth = 3; g.strokeRect(x + 1.5, y + 1.5, ww - 3, hh - 1.5)
          if (real || heat === 'none') { g.fillStyle = 'rgba(74,52,34,.45)'; g.fillRect(x + 3, y + 3, ww - 6, hh - 3) }
          g.fillStyle = real ? '#665' : '#ccb'; g.fillRect(x + ww * 0.82, y + hh * 0.5, 3, 3)   // handle
        } else if (o.kind === 'zone') { g.strokeStyle = '#ff8c28'; g.lineWidth = 2; g.setLineDash([6, 4]); g.strokeRect(x + 1, y + 1, ww - 2, hh - 2); g.setLineDash([]) }
      }
      this.setTex(m, c, real)
    }
    const bb = this.bb
    for (const kind of ['floor', 'ceiling']) {
      const m = this.surfMeshes[kind]
      const c = m.userData.canvas || (m.userData.canvas = document.createElement('canvas'))
      c.width = Math.max(4, Math.min(2048, Math.round((bb.x1 - bb.x0) * PX_PER_CM))); c.height = Math.max(4, Math.min(2048, Math.round((bb.y1 - bb.y0) * PX_PER_CM)))
      const g = c.getContext('2d'), k = c.width / (bb.x1 - bb.x0), kk = c.height / (bb.y1 - bb.y0)
      if (kind === 'floor') {
        const v = mats[d.room.floor_mat] ?? 0.3
        g.fillStyle = real ? base(v, [1.15, 1, 0.82]) : heat === 'none' ? '#3a3026' : '#26221d'
        if (!real) g.fillStyle = `rgb(${Math.round(40 + v * 140)},${Math.round(32 + v * 120)},${Math.round(24 + v * 100)})`
      } else g.fillStyle = base(mats[d.room.ceiling_mat] ?? 0.8)
      g.fillRect(0, 0, c.width, c.height)
      const s = surf(kind)
      if (s) overlay(g, s, 0, c.height - s.rows * s.du * kk, s.cols * s.du * k, s.rows * s.du * kk)
      if (kind === 'floor') {   // 1 m grid on the floor
        g.strokeStyle = real ? 'rgba(255,255,255,.035)' : 'rgba(255,255,255,.07)'; g.lineWidth = 1; g.beginPath()
        for (let x = Math.ceil(bb.x0 / 100) * 100; x < bb.x1; x += 100) { g.moveTo((x - bb.x0) * k, 0); g.lineTo((x - bb.x0) * k, c.height) }
        for (let y = Math.ceil(bb.y0 / 100) * 100; y < bb.y1; y += 100) { g.moveTo(0, c.height - (y - bb.y0) * kk); g.lineTo(c.width, c.height - (y - bb.y0) * kk) }
        g.stroke()
      }
      this.setTex(m, c, real)
    }
    this.req()
  }

  /** Realistic surfaces are unlit (the texture is the light); analyse surfaces are Lambert-shaded. */
  setTex(m, c, real) {
    const want = real ? 'basic' : 'lambert'
    if (m.userData.matKind !== want) {
      const old = m.material
      m.material = real ? new THREE.MeshBasicMaterial({ alphaTest: old.alphaTest, side: old.side }) : new THREE.MeshLambertMaterial({ alphaTest: old.alphaTest, side: old.side })
      old.map?.dispose(); old.dispose()
      m.userData.matKind = want; m.userData.faded = undefined
    }
    if (m.material.map && m.material.map.image !== c) { m.material.map.dispose(); m.material.map = null }
    const tex = m.material.map || new THREE.CanvasTexture(c)
    tex.colorSpace = THREE.SRGBColorSpace; tex.needsUpdate = true; tex.anisotropy = 4
    m.material.map = tex; m.material.needsUpdate = true
  }

  /** Dollhouse (U8): walls whose room side faces away from the camera become see-through. */
  fade() {
    const cam = this.camera.position
    for (const m of this.wallMeshes || []) {
      const { mid, n } = m.userData
      const faded = this.view !== 'viewer' && n.x * (cam.x - mid.x) + n.y * (cam.y - mid.y) < 0
      if (m.userData.faded === faded) continue
      m.userData.faded = faded
      const mt = m.material
      mt.transparent = faded; mt.opacity = faded ? FADE : 1; mt.depthWrite = !faded; mt.alphaTest = faded ? 0.01 : 0.5
      mt.needsUpdate = true
    }
  }

  // ---- devices ----
  projectorBody(model, col, isSel) {
    const b = new THREE.Group(), big = model === 'hy450max'
    const L = big ? 24 : 17, W = big ? 21 : 13, Ht = big ? 11 : 14
    const shell = std(big ? '#3b3d42' : '#e9e9ec', { emissive: isSel ? '#333' : '#000' })
    const box = new THREE.Mesh(new THREE.BoxGeometry(L, W, Ht), shell); box.position.x = -L / 2 + 1; b.add(box)
    const top = new THREE.Mesh(new THREE.BoxGeometry(L * 0.98, W * 0.98, 1.2), std(col)); top.position.set(-L / 2 + 1, 0, Ht / 2 + 0.3); b.add(top)
    const ring = new THREE.Mesh(new THREE.CylinderGeometry(4.2, 4.2, 2.4, 24), std('#15161a', { roughness: 0.3 }))
    ring.rotation.z = Math.PI / 2; ring.position.set(1.8, 0, big ? 0 : 1.5); b.add(ring)
    const glass = new THREE.Mesh(new THREE.CircleGeometry(3.2, 24), new THREE.MeshBasicMaterial({ color: col }))
    glass.rotation.y = Math.PI / 2; glass.position.set(3.05, 0, big ? 0 : 1.5); b.add(glass)
    for (const s of [1, -1]) {   // feet, on the -U side
      const f = new THREE.Mesh(new THREE.CylinderGeometry(1.4, 1.4, 1, 10), std('#222'))
      f.rotation.x = Math.PI / 2; f.position.set(-L / 2 + 1, s * W * 0.32, -Ht / 2 - 0.5); b.add(f)
    }
    return b
  }

  kinectBody(model, isSel) {
    const b = new THREE.Group(), v2 = model === 'kinect_v2'
    const black = std('#141416', { roughness: 0.25, emissive: isSel ? '#3a3a3a' : '#000' })
    const bar = new THREE.Mesh(new THREE.BoxGeometry(v2 ? 6.6 : 6.4, v2 ? 25 : 28, v2 ? 6.6 : 4), black)
    bar.position.x = -3; b.add(bar)
    const lensMat = std('#050608', { roughness: 0.1, metalness: 0.4 })
    for (const y of v2 ? [-5, 2, 8] : [-7.5, -2, 2.5]) {
      const l = new THREE.Mesh(new THREE.CylinderGeometry(v2 ? 1.6 : 1.1, v2 ? 1.6 : 1.1, 0.6, 14), lensMat)
      l.rotation.z = Math.PI / 2; l.position.set(0.3, y, 0); b.add(l)
    }
    const led = new THREE.Mesh(new THREE.SphereGeometry(0.5, 8, 6), new THREE.MeshBasicMaterial({ color: '#4c4' })); led.position.set(0.3, 0, -1.2); b.add(led)
    if (!v2) {   // neck + base (the motorised stand)
      const neck = new THREE.Mesh(new THREE.CylinderGeometry(1.4, 1.4, 4, 10), black); neck.rotation.x = Math.PI / 2; neck.position.set(-3, 0, -4); b.add(neck)
      const base = new THREE.Mesh(new THREE.BoxGeometry(7, 17, 2), black); base.position.set(-3, 0, -7); b.add(base)
    } else {
      const foot = new THREE.Mesh(new THREE.BoxGeometry(7, 9, 1.6), black); foot.position.set(-3, 0, -4.4); b.add(foot)
    }
    return b
  }

  buildDevices(d, sel) {
    for (const g of [this.lineG, this.beamG, this.mountG]) for (const o of [...g.children]) { g.remove(o); o.traverse(x => { x.geometry?.dispose(); x.material?.dispose() }) }
    const keep = new Set()
    const all = [...d.projectors.map((p, i) => ['projector', p, i]), ...d.sensors.map((s, i) => ['sensor', s, i])]
    for (const [type, dv, i] of all) {
      keep.add(dv.id)
      let root = this.roots.get(dv.id)
      if (!root) { root = new THREE.Group(); root.rotation.order = 'ZYX'; this.roots.set(dv.id, root); this.devG.add(root) }
      const dragging = this.dragging && this.dragging.id === dv.id
      if (!dragging) { root.position.set(dv.x, dv.y, dv.height); root.rotation.set(0, -rad(dv.pitch || 0), rad(dv.yaw || 0)) }
      root.updateMatrixWorld(true)
      for (const c of [...root.children]) { root.remove(c); c.traverse(x => { x.geometry?.dispose(); x.material?.dispose() }) }
      const isSel = sel && sel.type === type && sel.id === dv.id
      const col = type === 'projector' ? (dv.color || DEVICE_COLORS[i % DEVICE_COLORS.length]) : '#9AA4B0'
      root.userData = { type, id: dv.id }
      // Body in the root's frame: the root carries yaw/pitch (for the rotate gizmo), the body the rest.
      const fr = type === 'projector' ? projectorFrame(d, dv) : sensorFrame(dv, '')
      const L = { x: -fr.R.x, y: -fr.R.y, z: -fr.R.z }
      const world = new THREE.Matrix4().makeBasis(V(fr.F), V(L), V(fr.U))
      const rootRot = new THREE.Matrix4().makeRotationFromEuler(new THREE.Euler(0, -rad(dv.pitch || 0), rad(dv.yaw || 0), 'ZYX'))
      const body = type === 'projector' ? this.projectorBody(dv.model, col, isSel) : this.kinectBody(fr.model.id, isSel)
      body.matrix.copy(rootRot.invert().multiply(world)); body.matrixAutoUpdate = false
      root.add(body)
      if (type === 'projector') this.drawProjector(d, dv, col, isSel)
      else this.drawSensor(d, dv, isSel)
      this.drawMount(d, dv, isSel)
      root.traverse(x => { x.userData.device = { type, id: dv.id } })
    }
    for (const [id, root] of this.roots) if (!keep.has(id)) { this.devG.remove(root); this.roots.delete(id) }
    // Transform gizmo on the selected device: move = x/y + height, turn = yaw + tilt.
    const target = sel && (sel.type === 'projector' || sel.type === 'sensor') ? this.roots.get(sel.id) : null
    if (target && !this.st.aim) {
      if (this.tc.object !== target) this.tc.attach(target)
      const rot = this.st.tmode === 'rotate'
      this.tc.setMode(rot ? 'rotate' : 'translate')
      this.tc.setSpace(rot ? 'local' : 'world')
      this.tc.showX = !rot; this.tc.showY = true; this.tc.showZ = true
    } else if (this.tc.object && !this.dragging) this.tc.detach()
  }

  /** Tripod (pole + three legs) or ceiling rod + plate, drawn in world space. */
  drawMount(d, dv, isSel) {
    const H = d.room.height, mat = std(isSel ? '#d8d8d8' : '#6c6c70', { metalness: 0.5, roughness: 0.4 })
    const add = m => { m.userData.device = { type: d.projectors.includes(dv) ? 'projector' : 'sensor', id: dv.id }; this.mountG.add(m) }
    if (dv.mount === 'hang') {
      const len = Math.max(1, H - dv.height - 8)
      const rod = new THREE.Mesh(new THREE.CylinderGeometry(1.1, 1.1, len, 8), mat)
      rod.rotation.x = Math.PI / 2; rod.position.set(dv.x, dv.y, H - len / 2); add(rod)
      const plate = new THREE.Mesh(new THREE.CylinderGeometry(6, 6, 1, 16), mat)
      plate.rotation.x = Math.PI / 2; plate.position.set(dv.x, dv.y, H - 0.5); add(plate)
    } else {
      const top = Math.max(2, dv.height - 8), knee = Math.min(top, Math.max(20, top * 0.45))
      const pole = new THREE.Mesh(new THREE.CylinderGeometry(1.1, 1.3, top - knee, 8), mat)
      pole.rotation.x = Math.PI / 2; pole.position.set(dv.x, dv.y, (top + knee) / 2); add(pole)
      const spread = Math.min(40, 18 + knee * 0.25)
      for (let k = 0; k < 3; k++) {
        const a = k * 2 * Math.PI / 3 + 0.3
        const A = new THREE.Vector3(dv.x, dv.y, knee), B = new THREE.Vector3(dv.x + Math.cos(a) * spread, dv.y + Math.sin(a) * spread, 0)
        const leg = new THREE.Mesh(new THREE.CylinderGeometry(0.8, 0.8, A.distanceTo(B), 6), mat)
        leg.position.copy(A).add(B).multiplyScalar(0.5)
        leg.quaternion.setFromUnitVectors(new THREE.Vector3(0, 1, 0), B.clone().sub(A).normalize()); add(leg)
      }
    }
  }

  line(pts, color, opacity = 1, loop = false, dashed = false) {
    const g = new THREE.BufferGeometry().setFromPoints(pts.map(V))
    const m = dashed ? new THREE.LineDashedMaterial({ color, transparent: true, opacity, dashSize: 8, gapSize: 6 }) : new THREE.LineBasicMaterial({ color, transparent: opacity < 1, opacity })
    const l = loop ? new THREE.LineLoop(g, m) : new THREE.Line(g, m)
    if (dashed) l.computeLineDistances()
    this.lineG.add(l)
  }

  drawProjector(d, p, col, isSel) {
    if (!this.ws) return
    const o = projectorOutline(d, this.ws, p, 96)
    const real = this.realistic
    // Outline: always for the selected one; in the realistic look the light itself shows the rest.
    if (o.loop.length > 2 && (isSel || !real)) this.line(o.loop, col, isSel ? 1 : 0.8, true)
    if (!real) { for (const c of o.corners) if (c) this.line([o.O, c], col, isSel ? 0.8 : 0.3); return }
    // Light beam (R3): a fan from the lens to the image outline, additive and faint.
    if (o.loop.length < 3) return
    const pos = []
    for (let k = 0; k < o.loop.length; k++) {
      const a = o.loop[k], b = o.loop[(k + 1) % o.loop.length]
      pos.push(o.O.x, o.O.y, o.O.z, a.x, a.y, a.z, b.x, b.y, b.z)
    }
    const g = new THREE.BufferGeometry(); g.setAttribute('position', new THREE.Float32BufferAttribute(pos, 3))
    const m = new THREE.MeshBasicMaterial({ color: col, transparent: true, opacity: isSel ? 0.09 : 0.035, side: THREE.DoubleSide, depthWrite: false, blending: THREE.AdditiveBlending })
    this.beamG.add(new THREE.Mesh(g, m))
  }

  drawSensor(d, s, isSel) {
    if (!this.ws) return
    const real = this.realistic, analyse = this.st.heat === 'sensors'
    if (real && !isSel) return   // realistic look: only the selected Kinect shows its field of view
    const o = sensorOutline(d, this.ws, s, '')
    const col = isSel ? '#c9d2dc' : '#7d8794', a = isSel ? 0.8 : analyse ? 0.5 : 0.3
    for (const e of o.ends) this.line([o.O, e], col, a, false, true)
    this.line(o.ends, col, a, true, true)
    this.line(o.nearRect, '#d06060', isSel ? 0.7 : 0.3, true)
  }

  buildSlices() {
    for (const o of [...this.sliceG.children]) { this.sliceG.remove(o); o.geometry.dispose(); o.material.dispose() }
    const res = this.st.res
    if (!res || this.st.heat !== 'sensors') return
    const sl = res.slices.find(s => s.z === 100)
    if (!sl) return
    const pos = [], colr = []
    for (let i = 0; i < sl.count.length; i++) {
      if (!sl.count[i]) continue
      pos.push(sl.pts[i * 2], sl.pts[i * 2 + 1], sl.z)
      if (sl.ir[i]) colr.push(0.95, 0.3, 0.25); else colr.push(0.3, 0.85, 0.5)
    }
    if (!pos.length) return
    const g = new THREE.BufferGeometry()
    g.setAttribute('position', new THREE.Float32BufferAttribute(pos, 3)); g.setAttribute('color', new THREE.Float32BufferAttribute(colr, 3))
    this.sliceG.add(new THREE.Points(g, new THREE.PointsMaterial({ size: 3, vertexColors: true, transparent: true, opacity: 0.7, sizeAttenuation: false })))
  }

  // ---- drag with the gizmo ----
  dragChanged(on) {
    this.controls.enabled = !on
    const o = this.tc.object
    if (on && o) {
      const { type, id } = o.userData
      this.dragging = { type, id, before: this.st.doc, cur: null }
    } else if (!on && this.dragging) {
      const dr = this.dragging
      this.dragging = null
      if (dr.cur) this.cb.commit(dr.cur, dr.before)
    }
  }

  dragMove() {
    const dr = this.dragging, o = this.tc.object
    if (!dr || !o) return
    const d = JSON.parse(JSON.stringify(dr.before))
    const dv = (dr.type === 'projector' ? d.projectors : d.sensors).find(x => x.id === dr.id)
    if (this.tc.mode === 'rotate') {
      o.rotation.reorder('ZYX')
      dv.yaw = Math.round(((deg(o.rotation.z) + 540) % 360 - 180) * 10) / 10
      dv.pitch = Math.round(Math.max(-90, Math.min(90, -deg(o.rotation.y))) * 10) / 10
      o.rotation.set(0, -rad(dv.pitch), rad(dv.yaw))   // drop any roll the ring may add
    } else {
      const H = d.room.height
      o.position.z = Math.max(5, Math.min(H - 5, o.position.z))
      dv.x = Math.round(o.position.x); dv.y = Math.round(o.position.y); dv.height = Math.round(o.position.z)
    }
    dr.cur = d
    this.cb.live(d)
  }

  // ---- picking ----
  click(e) {
    const a = this.downAt
    if (!a || Math.hypot(e.clientX - a.x, e.clientY - a.y) > 6 || this.tc.dragging) return
    const r = this.renderer.domElement.getBoundingClientRect()
    const ndc = new THREE.Vector2(((e.clientX - r.left) / r.width) * 2 - 1, -((e.clientY - r.top) / r.height) * 2 + 1)
    this.ray.setFromCamera(ndc, this.camera)
    const hits = this.ray.intersectObjects([...this.devG.children, ...this.mountG.children, ...this.roomG.children], true)
      .filter(h => h.object.visible && !h.object.userData.faded
        && !(h.object.material?.side === THREE.FrontSide && h.face && h.face.normal.clone().transformDirection(h.object.matrixWorld).dot(this.ray.ray.direction) > 0))
    const h = hits.find(x => this.alphaOk(x))
    if (this.st.aim) {
      const surf = hits.find(x => !x.object.userData.device && this.alphaOk(x))
      if (surf) this.cb.aimAt({ x: surf.point.x, y: surf.point.y, z: surf.point.z })
      return
    }
    if (!h) { this.cb.select(null); return }
    const dv = h.object.userData.device
    if (dv) return this.cb.select({ type: dv.type, id: dv.id })
    if (h.object.userData.obstacle) return this.cb.select({ type: 'obstacle', id: h.object.userData.obstacle })
    let o = h.object
    while (o && !o.userData.surface) o = o.parent
    if (o?.userData.surface) {
      const sid = o.userData.surface
      if (sid[0] === 'w') return this.cb.select({ type: 'wall', i: +sid.slice(1) })
      return this.cb.select({ type: 'surface', id: sid })
    }
  }

  /** Ignores hits in the cut-out part of a wall texture (windows/passages). */
  alphaOk(h) {
    const c = h.object.userData.canvas
    if (!c || !h.uv || !h.object.userData.wall) return true
    const x = Math.floor(h.uv.x * c.width), y = Math.floor((1 - h.uv.y) * c.height)
    try { return c.getContext('2d').getImageData(Math.min(c.width - 1, x), Math.min(c.height - 1, y), 1, 1).data[3] > 127 } catch (e) { return true }
  }

  // ---- cameras ----
  setView(view) {
    this.view = view
    const d = this.st.doc
    if (!d || !this.bb) return
    const bb = this.bb, H = d.room.height, cx = (bb.x0 + bb.x1) / 2, cy = (bb.y0 + bb.y1) / 2
    const size = Math.max(bb.x1 - bb.x0, bb.y1 - bb.y0, H)
    const c = this.controls
    c.enableZoom = true; c.enablePan = true; c.rotateSpeed = 1; c.minDistance = 0; c.maxDistance = Infinity
    if (view === 'viewer') {
      const v = this.st.res?.room.viewer || d.settings.viewer || { x: cx, y: cy, z: 160 }
      this.camera.fov = 75
      this.camera.position.set(v.x, v.y, v.z)
      c.target.set(v.x + 1, v.y + 0.001, v.z)
      c.enableZoom = false; c.enablePan = false; c.rotateSpeed = -0.35
    } else if (view === 'top') {
      this.camera.fov = 50
      this.camera.position.set(cx, cy - 1, H + size * 1.25)
      c.target.set(cx, cy, 0)
    } else {
      this.camera.fov = 50
      this.camera.position.set(cx - size * 0.75, cy - size * 1.45, H + size * 1.2)
      c.target.set(cx, cy, H * 0.3)
    }
    this.camera.updateProjectionMatrix()
    c.update()
    this.framed = true
    this.req()
  }
}
