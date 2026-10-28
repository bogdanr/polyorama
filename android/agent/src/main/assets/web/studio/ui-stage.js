// Polyorama Studio: the stage. Wall (the walls side by side at the projector's real resolution),
// Room (the planner's room in 3D, each wall's picture on its wall) and Live (the real walls).

import { html, useEffect, useRef, useState } from '../vendor/preact-htm.js'
import { MoodGL, place } from './engine.js'

const fmtT = s => { s = Math.max(0, s); const m = Math.floor(s / 60); return `${m}:${String(Math.floor(s % 60)).padStart(2, '0')}` }
export { fmtT }

/** The clock the stage plays on: shared by Wall, Room and the timeline. */
export function useClock() {
  const [, force] = useState(0)
  const c = useRef({ t: 0, playing: true, speed: 1, last: performance.now() }).current
  c.tick = () => { const now = performance.now(); if (c.playing) c.t += (now - c.last) / 1000 * c.speed; c.last = now }
  c.set = t => { c.t = Math.max(0, t); c.last = performance.now(); force(x => x + 1) }
  c.toggle = () => { c.playing = !c.playing; c.last = performance.now(); force(x => x + 1) }
  c.setSpeed = s => { c.speed = s; force(x => x + 1) }
  return c
}

/** Fullscreen for a stage view: the button, double-click and the F key (Esc leaves). */
export function useFullscreen(host) {
  const [fs, setFs] = useState(false)
  useEffect(() => {
    const on = () => setFs(document.fullscreenElement === host.current)
    const key = e => { if ((e.key === 'f' || e.key === 'F') && !e.ctrlKey && !e.metaKey && !e.target.closest?.('textarea,input')) toggle() }
    document.addEventListener('fullscreenchange', on)
    addEventListener('keydown', key)
    return () => { document.removeEventListener('fullscreenchange', on); removeEventListener('keydown', key) }
  }, [])
  const toggle = () => {
    if (document.fullscreenElement) document.exitFullscreen?.()
    else host.current?.requestFullscreen?.({ navigationUI: 'hide' }).catch(() => {})
  }
  return { fs, toggle }
}
const FsButton = ({ toggle, children }) => html`<div class="fsbtn">${children}<button class="btn small" title="Full screen (F, or double-click the picture)" onClick=${toggle}>⛶ Full screen</button></div>`

/**
 * How n walls fill a box: in one row (to follow motion across the seams) or in the grid that
 * makes each wall biggest. Returns { cols, rows, w, h } (w, h: the picture's size in CSS px).
 */
export function fitWalls(n, bw, bh, mode = 'fit') {
  let best = null
  for (let rows = 1; rows <= (mode === 'row' ? 1 : n); rows++) {
    const cols = Math.ceil(n / rows), aspect = 16 * cols / (9 * rows)
    let w = bw, h = w / aspect
    if (h > bh) { h = bh; w = h * aspect }
    if (!best || w / cols > best.w / best.cols + 0.5) best = { cols, rows, w: Math.max(0, Math.floor(w)), h: Math.max(0, Math.floor(h)) }
  }
  return best
}
const FsHint = () => html`<div class="fshint">Esc or double-click to leave full screen</div>`

/** Walls side by side, one renderer, each wall drawn into its part of the canvas. */
export function WallView({ ws, clock, onFps }) {
  const host = useRef(), cv = useRef(), gl = useRef()
  const [box, setBox] = useState({ w: 0, h: 0, cols: 1, rows: 1 })
  const [err, setErr] = useState(null)
  const [mode, setMode] = useState(() => localStorage.getItem('studio.wallLayout') || 'fit')
  const [panelW, panelH] = (ws.panel || '1280x720').split('x').map(Number)
  const { fs, toggle } = useFullscreen(host)
  const pickMode = m => { setMode(m); try { localStorage.setItem('studio.wallLayout', m) } catch (e) {} }

  useEffect(() => {
    try { gl.current = new MoodGL(cv.current); ws.attach(gl.current) } catch (e) { setErr(e.message) }
    return () => { gl.current?.dispose(); if (ws.gl === gl.current) ws.gl = null }
  }, [])

  // Fit n walls (16:9 each, a seam between) into the view; edge to edge in full screen.
  useEffect(() => {
    const fit = () => {
      const r = host.current.getBoundingClientRect()
      const full = document.fullscreenElement === host.current
      setBox(fitWalls(ws.walls, r.width - (full ? 0 : 20), r.height - (full ? 0 : 32), mode))
    }
    const ro = new ResizeObserver(fit)
    ro.observe(host.current); fit()
    return () => ro.disconnect()
  }, [ws.walls, fs, mode])

  // Render loop. Each wall at its real panel resolution when one wall is shown, else at the
  // displayed size × devicePixelRatio (capped by the panel): what you see is what it renders.
  useEffect(() => {
    let raf, frames = 0, t0 = performance.now()
    const loop = () => {
      raf = requestAnimationFrame(loop)
      clock.tick()
      const g = gl.current
      if (!g || !box.w) return
      const n = ws.walls, { cols, rows } = box
      const dpr = Math.min(2, devicePixelRatio || 1)
      const wallW = Math.min(panelW, Math.round(box.w / cols * dpr)), wallH = Math.round(wallW * 9 / 16)
      const W = wallW * cols, H = wallH * rows
      if (cv.current.width !== W || cv.current.height !== H) { cv.current.width = W; cv.current.height = H }
      const params = ws.paramArray()
      // Wall i sits at (col, row) reading order; GL's y runs up, so row 0 is the top band.
      for (let i = 0; i < n; i++) {
        const c = i % cols, r = Math.floor(i / cols)
        g.draw({ t: clock.t, seed: ws.seed, params, ...place(i, n), viewport: [c * wallW, (rows - 1 - r) * wallH, wallW, wallH] })
      }
      frames++
      const now = performance.now()
      if (now - t0 > 1000) { onFps?.(Math.round(frames * 1000 / (now - t0))); frames = 0; t0 = now }
    }
    loop()
    return () => cancelAnimationFrame(raf)
  }, [box.w, box.h, box.cols, box.rows, ws.walls, panelW])

  const n = ws.walls, { cols, rows } = box
  // Clear (empty) cells in the last row of a grid stay black; seams only between walls in a band.
  const seams = [], labels = []
  for (let i = 0; i < n; i++) {
    const c = i % cols, r = Math.floor(i / cols)
    if (c > 0) seams.push(html`<div class="seam" style=${{ left: (c / cols * 100) + '%', top: (r / rows * 100) + '%', height: (100 / rows) + '%' }}></div>`)
    labels.push(html`<div class="walllabel in" style=${{ left: ((c + 0.5) / cols * 100) + '%', top: ((r + 1) / rows * 100) + '%' }}>${n > 1 ? 'Wall ' + (i + 1) : panelW + '×' + panelH}</div>`)
  }
  return html`<div class="view" ref=${host} onDblClick=${toggle}>
    ${err ? html`<div class="overlaymsg">${err}</div>` : null}
    <div class="walls" style=${{ width: box.w + 'px', height: box.h + 'px' }}>
      <canvas ref=${cv}></canvas>
      ${seams}${rows > 1 ? Array.from({ length: rows - 1 }, (_, r) => html`<div class="seam h" style=${{ top: ((r + 1) / rows * 100) + '%' }}></div>`) : null}
      ${labels}
    </div>
    <${FsButton} toggle=${toggle}>
      ${n > 2 ? html`<div class="seg" title="Biggest walls, or all in one row to follow motion across the seams" onDblClick=${e => e.stopPropagation()}>
        <button class=${mode === 'fit' ? 'on' : ''} onClick=${() => pickMode('fit')}>Big</button><button class=${mode === 'row' ? 'on' : ''} onClick=${() => pickMode('row')}>In a row</button></div>` : null}
    </${FsButton}>
    ${fs ? html`<${FsHint} />` : null}
  </div>`
}

/**
 * The room in 3D: a simple box room with the walls in a row around the viewer (1-6), each wall
 * showing its slice of the mood live. Dark, eye height, drag to look around.
 */
/**
 * The room as planned (Room › Plan): the projectors' Planner document from the projectors, or this
 * browser's copy when none answers. Null without a room or without a picture landing anywhere.
 * Returns { walls: [[x,y,z]×4 per wall facet], floor: [[x,y]], images: [[x,y,z]×4 BL,BR,TR,TL], eye, look } in metres (three.js axes).
 */
async function plannedRoom() {
  let doc = null
  try {
    const s = localStorage.getItem('polyorama.session')
    const r = await fetch('/api/room/plan', { headers: s ? { Authorization: 'Bearer ' + s } : {} })
    if (r.ok) doc = (await r.json())?.doc
  } catch (e) { /* no projector */ }
  if (!doc) try { doc = JSON.parse(localStorage.getItem('polyorama.planner.doc') || 'null') } catch (e) { doc = null }
  if (!doc?.room?.corners || doc.room.corners.length < 3 || !doc.projectors?.length) return null
  const [D, G, P] = await Promise.all([import('../planner/kernel/doc.js'), import('../planner/kernel/geom.js'), import('../planner/kernel/place.js')])
  doc = D.normalize(doc)
  const ws = G.walls(doc.room), H = doc.room.height
  const v = p => [p.x / 100, p.z / 100, -p.y / 100]
  const images = doc.projectors.map(p => { try { return P.imageRect(doc, ws, p) } catch (e) { return null } }).filter(Boolean).map(r => r.corners.map(v))
  if (!images.length) return null
  const walls = ws.flatMap(w => w.facets.map(f => [v({ ...f.a, z: 0 }), v({ ...f.b, z: 0 }), v({ ...f.b, z: H }), v({ ...f.a, z: H })]))
  const cs = doc.room.corners, cx = cs.reduce((a, c) => a + c.x, 0) / cs.length, cy = cs.reduce((a, c) => a + c.y, 0) / cs.length
  const vw = doc.settings.viewer || { x: cx, y: cy, z: 160 }
  const c0 = images[0].reduce((a, q) => [a[0] + q[0] / 4, a[1] + q[1] / 4, a[2] + q[2] / 4], [0, 0, 0])
  return { walls, floor: cs.map(c => [c.x / 100, -c.y / 100]), images, eye: v({ x: vw.x, y: vw.y, z: vw.z ?? 160 }), look: c0, height: H / 100, name: doc.name || '' }
}

export function RoomView({ ws, clock }) {
  const host = useRef(), outer = useRef()
  const [err, setErr] = useState(null)
  const [real, setReal] = useState(null)
  const { fs, toggle } = useFullscreen(outer)
  useEffect(() => {
    let alive = true, raf, cleanup = () => {}
    ;(async () => {
      try {
        const THREE = await import('three')
        const { OrbitControls } = await import('three/addons/OrbitControls.js')
        if (!alive) return
        const el = host.current
        const renderer = new THREE.WebGLRenderer({ antialias: true })
        renderer.setPixelRatio(Math.min(2, devicePixelRatio || 1))
        renderer.outputColorSpace = THREE.SRGBColorSpace
        el.appendChild(renderer.domElement)
        const scene = new THREE.Scene()
        scene.background = new THREE.Color(0x000000)
        const cam = new THREE.PerspectiveCamera(70, 1, 0.05, 100)
        const plan = await plannedRoom().catch(() => null)
        if (!alive) return
        setReal(plan ? { n: plan.images.length, name: plan.name } : null)
        cam.position.set(0, 1.6, 0.01)
        const ctl = new OrbitControls(cam, renderer.domElement)
        ctl.target.set(0, 1.6, -1)
        if (plan) {
          // Stand where the viewer stands in the plan, a step back, looking at the first picture.
          const [ex, ey, ez] = plan.eye, [lx, ly, lz] = plan.look
          const d = Math.hypot(lx - ex, lz - ez) || 1
          cam.position.set(ex - (lx - ex) / d * 0.01, ey, ez - (lz - ez) / d * 0.01)
          ctl.target.set(ex, ey, ez)
          ctl.maxDistance = 8
        }
        ctl.enablePan = false; ctl.enableZoom = true; ctl.minDistance = 0.01; ctl.maxDistance = 4
        ctl.rotateSpeed = -0.35
        // Offscreen mood canvas: n walls side by side, then sliced into textures.
        const off = document.createElement('canvas')
        const mg = new MoodGL(off)
        await mg.load(ws.files)
        let lastRev = ws.rev
        const n = plan ? plan.images.length : ws.walls
        const wallW = 640, wallH = 360
        off.width = wallW * n; off.height = wallH
        const tex = new THREE.CanvasTexture(off)
        tex.colorSpace = THREE.SRGBColorSpace
        // Your room: its walls dark, each projector's picture where it lands (mood wall i = projector i).
        if (plan) {
          const quad = (pts, mat, uv) => {
            const g = new THREE.BufferGeometry()
            g.setAttribute('position', new THREE.Float32BufferAttribute(pts.flat(), 3))
            if (uv) g.setAttribute('uv', new THREE.Float32BufferAttribute(uv, 2))
            g.setIndex([0, 1, 2, 0, 2, 3])
            scene.add(new THREE.Mesh(g, mat))
          }
          const wallMat = new THREE.MeshBasicMaterial({ color: 0x0c0c0e, side: THREE.DoubleSide })
          for (const w of plan.walls) quad(w, wallMat)
          const edge = new THREE.LineBasicMaterial({ color: 0x26262b })
          for (const w of plan.walls) scene.add(new THREE.Line(new THREE.BufferGeometry().setFromPoints([...w, w[0]].map(p => new THREE.Vector3(...p))), edge))
          plan.images.forEach((im, i) => {
            // Lifted a hair off the wall so the picture never fights with it for depth.
            const c = im.reduce((a, q) => [a[0] + q[0] / 4, a[1] + q[1] / 4, a[2] + q[2] / 4], [0, 0, 0]), e = plan.eye
            const k = 0.004 / (Math.hypot(e[0] - c[0], e[1] - c[1], e[2] - c[2]) || 1)
            const lift = im.map(q => [q[0] + (e[0] - c[0]) * k, q[1] + (e[1] - c[1]) * k, q[2] + (e[2] - c[2]) * k])
            quad(lift, new THREE.MeshBasicMaterial({ map: tex, toneMapped: false, side: THREE.DoubleSide }), [i / n, 0, (i + 1) / n, 0, (i + 1) / n, 1, i / n, 1])
          })
        }
        // Walls on an arc around the viewer: 1 wall ahead, 6 walls almost all round.
        const R = 3.2, span = Math.min(Math.PI * 1.75, 0.95 * n)
        const ww = 2 * R * Math.sin(span / n / 2) * 0.98, wh = ww * 9 / 16
        for (let i = 0; i < (plan ? 0 : n); i++) {
          const a = -span / 2 + span * (i + 0.5) / n
          const g = new THREE.PlaneGeometry(ww, wh)
          const uv = g.attributes.uv
          for (let k = 0; k < uv.count; k++) uv.setX(k, (i + uv.getX(k)) / n)
          const mesh = new THREE.Mesh(g, new THREE.MeshBasicMaterial({ map: tex, toneMapped: false }))
          mesh.position.set(Math.sin(a) * R, 1.6, -Math.cos(a) * R)
          mesh.lookAt(0, 1.6, 0)
          scene.add(mesh)
        }
        // A faint floor so the room reads as a room (lit by the walls' average colour).
        const floor = plan
          ? new THREE.Mesh(new THREE.ShapeGeometry(new THREE.Shape(plan.floor.map(([x, z]) => new THREE.Vector2(x, -z)))), new THREE.MeshBasicMaterial({ color: 0x050506, side: THREE.DoubleSide }))
          : new THREE.Mesh(new THREE.CircleGeometry(R * 1.05, 64), new THREE.MeshBasicMaterial({ color: 0x050506 }))
        floor.rotation.x = -Math.PI / 2
        scene.add(floor)
        const px = new Uint8Array(4)
        const resize = () => { const r = el.getBoundingClientRect(); renderer.setSize(r.width, r.height, false); cam.aspect = r.width / Math.max(1, r.height); cam.updateProjectionMatrix() }
        const ro = new ResizeObserver(resize); ro.observe(el); resize()
        const loop = async () => {
          raf = requestAnimationFrame(loop)
          clock.tick()
          if (ws.rev !== lastRev) { lastRev = ws.rev; mg.load(ws.files) }
          const params = ws.paramArray()
          for (let i = 0; i < n; i++) mg.draw({ t: clock.t, seed: ws.seed, params, ...place(i, n), viewport: [i * wallW, 0, wallW, wallH] })
          mg.gl.readPixels(wallW * n / 2, wallH / 2, 1, 1, mg.gl.RGBA, mg.gl.UNSIGNED_BYTE, px)
          floor.material.color.setRGB(px[0] / 255 * 0.08, px[1] / 255 * 0.08, px[2] / 255 * 0.08)
          tex.needsUpdate = true
          ctl.update()
          renderer.render(scene, cam)
        }
        loop()
        cleanup = () => { ro.disconnect(); ctl.dispose(); renderer.dispose(); mg.dispose(); tex.dispose(); el.innerHTML = '' }
      } catch (e) { setErr(e.message) }
    })()
    return () => { alive = false; cancelAnimationFrame(raf); cleanup() }
  }, [ws.walls])
  return html`<div class="view" ref=${outer}><div class="room3d" ref=${host}></div>
    ${err ? html`<div class="overlaymsg">${err}</div>` : html`<div class="hint3d">${real ? `${real.name || 'Your room'} · ${real.n} projector${real.n === 1 ? '' : 's'} as planned · ` : 'No room planned yet (Room › Plan) · '}Drag to look around · scroll to step back</div>`}
    <${FsButton} toggle=${toggle} />${fs ? html`<${FsHint} />` : null}</div>`
}

/** The real walls: try the draft on them, see a photo of what one shows. */
export function LiveView({ ws, toast }) {
  const [img, setImg] = useState(null)
  const [busy, setBusy] = useState('')
  const [on, setOn] = useState(false)
  const p = ws.projector
  const shot = async () => {
    try { const b = await p.shot(); if (b instanceof Blob) setImg(u => { if (u) URL.revokeObjectURL(u); return URL.createObjectURL(b) }) } catch (e) { toast(e.message, true) }
  }
  useEffect(() => { if (!on) return; const t = setInterval(shot, 2500); return () => clearInterval(t) }, [on])
  if (!p) return html`<div class="view"><div class="live"><p style="color:var(--dim)">No projector here: this Studio runs on the dev server. Open it from a projector (http://&lt;projector&gt;:8400/studio/) to play moods on the walls.</p></div></div>`
  const run = async (label, f) => { setBusy(label); try { await f() } catch (e) { toast(e.message, true) } finally { setBusy('') } }
  return html`<div class="view"><div class="live">
    <img src=${img || ''} alt="" />
    <div class="row">
      <button class="btn primary" disabled=${!!busy || !ws.result.ok} onClick=${() => run('Sending…', async () => { const r = await p.trial(ws.files, { all: true, settings: ws.knobValues() }); if (r?.ok === false) throw new Error(r.error || 'the projector refused it'); toast('Playing on all walls for 15 minutes'); setOn(true); setTimeout(shot, 1500) })}>Play on all walls</button>
      <button class="btn" disabled=${!!busy || !ws.result.ok} onClick=${() => run('Sending…', async () => { await p.trial(ws.files, { all: false, settings: ws.knobValues() }); toast('Playing on this wall'); setOn(true); setTimeout(shot, 1500) })}>Only this wall</button>
      <button class="btn" disabled=${!!busy} onClick=${() => run('Stopping…', async () => { await p.stop(); setOn(false); toast('Back to the normal scene') })}>Stop</button>
      <button class=${'btn' + (on ? ' lit' : '')} onClick=${() => { setOn(!on); if (!on) shot() }}>${on ? 'Live photo on' : 'Live photo'}</button>
    </div>
    ${busy ? html`<div class="busy">${busy}</div>` : null}
  </div></div>`
}
