// Planner kernel tests (plan planner-3d v2, 1.3 and 5.5). Run by run.py in headless Chromium.
const K = '/main/assets/web/planner/kernel/'
const geom = await import(K + 'geom.js')
const D = await import(K + 'doc.js')
const C = await import(K + 'catalog.js')
const S = await import(K + 'sim.js')

const lines = []
let passed = 0, failed = 0
const ok = (name, cond, info = '') => {
  if (cond) passed++; else failed++
  lines.push(`${cond ? 'ok  ' : 'FAIL'} ${name}${info ? '  — ' + info : ''}`)
}
const near = (name, got, want, tol = 0.01) => ok(name, Math.abs(got - want) <= Math.abs(want) * tol + 1e-9, `got ${(+got).toFixed(3)}, want ${want} ±${tol * 100}%`)
const test = async (name, fn) => { try { await fn() } catch (e) { failed++; lines.push(`FAIL ${name}  — threw ${e && e.stack || e}`) } }

const box = (w, d, h, extra = {}) => D.normalize({ room: { height: h, corners: D.rectRoom(w, d) }, ...extra })

// ---- 1.3 geometry ----
await test('geometry', () => {
  const d = box(600, 500, 260)
  const st = D.roomStats(d)
  near('600×500 perimeter 22 m', st.perimeter, 2200)
  near('600×500×260 wall 57.2 m²', st.wall / 1e4, 57.2)
  near('600×500 floor 30 m²', st.floor / 1e4, 30)
  const L = D.normalize({ room: { height: 250, corners: D.lRoom(600, 500, 220, 180) } })
  near('L-room area 30 − 3.96 m²', D.roomStats(L).floor / 1e4, 30 - 2.2 * 1.8)
  const win = D.normalize({ ...d, openings: [{ kind: 'window', wall: 0, offset: 100, width: 150, sill: 90, height: 120 }] })
  near('a window subtracts its area', D.roomStats(win).wall / 1e4, 57.2 - 1.8)
  // Arc: chord 400, sagitta 100 → r = 250, half-angle asin(0.8), length = 2·250·asin(0.8).
  const arc = geom.arcOf({ x: 0, y: 0 }, { x: 400, y: 0 }, 100)
  near('arc radius', arc.r, 250)
  near('arc length', arc.length, 2 * 250 * Math.asin(0.8))
  const ws = geom.walls({ corners: [{ x: 0, y: 0, bulge: 100 }, { x: 400, y: 0 }, { x: 400, y: 300 }, { x: 0, y: 300 }] })
  const apex = geom.pointAlong(ws[0], ws[0].length / 2)
  near('outward bulge apex below the south wall', apex.y, -100)
  ok('arc faceted ≤ 10 cm', ws[0].facets.every(f => f.length <= geom.ARC_FACET + 1e-6))
  // Clockwise input gets reversed, openings follow their wall.
  const cw = D.normalize({ room: { height: 250, corners: [{ x: 0, y: 0 }, { x: 0, y: 500 }, { x: 600, y: 500 }, { x: 600, y: 0 }] },
    openings: [{ kind: 'door', wall: 0, offset: 50, width: 100 }] })
  ok('clockwise outline normalised to CCW', geom.signedArea(cw.room.corners) > 0)
  const w = geom.walls(cw.room)[cw.openings[0].wall]
  ok('door stays on the west wall', Math.abs(w.a.x) < 1e-6 && Math.abs(w.b.x) < 1e-6, JSON.stringify(cw.openings[0]))
  near('door offset mirrored (500 − 50 − 100)', cw.openings[0].offset, 350)
  ok('self-intersection detected', D.validate(D.normalize({ room: { height: 250, corners: [{ x: 0, y: 0 }, { x: 100, y: 100 }, { x: 100, y: 0 }, { x: 0, y: 100 }] } })).errors.some(e => e.key === 'err_self'))
  const sp = D.splitWall(win, 0, 300)
  ok('split adds a corner', sp.room.corners.length === 5)
  ok('split keeps the window on its piece', sp.openings[0].wall === 0 && sp.openings[0].offset === 100)
  const dc = D.deleteCorner(sp, 1)
  ok('delete corner merges back', dc.room.corners.length === 4 && dc.openings[0].wall === 0)
  const occ = geom.occluders(geom.walls(L.room), [])
  ok('concave corner blocks a ray', occ.blocked({ x: 550, y: 250, z: 100 }, { x: 300, y: 450, z: 100 }))
  ok('open ray is not blocked', !occ.blocked({ x: 100, y: 100, z: 100 }, { x: 300, y: 300, z: 100 }))
})

await test('share', async () => {
  const d = D.example('lroom')
  const s = await D.encodeShare(d)
  const back = await D.decodeShare(s)
  ok('share link round-trip', JSON.stringify(D.strip(back)) === JSON.stringify(D.strip(d)), `${s.length} chars`)
  const again = D.normalize(JSON.parse(JSON.stringify(d)))
  ok('export → import identical', JSON.stringify(again) === JSON.stringify(d))
})

// ---- 5.5 simulation ----
const one = (room, proj, extra = {}) => D.normalize({ room, projectors: [proj], ...extra })

await test('light', () => {
  // HY300 perpendicular to a wall at 300 cm: 250 × 141 cm, ~43 lux (150 lm / 3.52 m²).
  const room = { height: 300, corners: D.rectRoom(600, 600) }
  const d = one(room, { model: 'hy300', x: 300, y: 300, height: 60, yaw: 0, pitch: 0 })
  d.custom_models = []
  const flat = { ...C.PROJECTORS[0] }
  const r = S.simulate(D.normalize({ ...d, projectors: [{ ...d.projectors[0], model: 'flat' }], custom_models: [{ ...flat, id: 'flat', uniformity: 1, lumens: { claimed: 150, estimate: 150 } }] }), { step: 5 })
  const p = r.projectors[0]
  near('HY300 image width at 300 cm', p.image.w, 250, 0.02)
  near('HY300 image height at 300 cm', p.image.h, 140.6, 0.02)
  near('HY300 lux at 300 cm', p.luxAvg, 150 / (2.5 * 1.40625), 0.02)
  ok('all flux on the east wall', p.main === 'w1' && p.hitFrac > 0.97, `${p.main} ${p.hitFrac.toFixed(3)}`)
  near('image bottom on the axis (offset 100 %)', lowestLit(r, 'w1'), 60, 0.06)
  // HY450 Max at 200 cm, 600 lm → ~267 lux.
  const h = S.simulate(D.normalize({ room, projectors: [{ model: 'f450', x: 400, y: 300, height: 60, yaw: 0 }],
    custom_models: [{ ...C.PROJECTORS[1], id: 'f450', uniformity: 1, lumens: { claimed: 600, estimate: 600 } }] }), { step: 5 })
  near('HY450 Max lux at 200 cm', h.projectors[0].luxAvg, 600 / (2 * 1.125), 0.02)
  // Uniformity keeps the mean.
  const u = S.simulate(D.normalize({ room, projectors: [{ model: 'hy300', x: 300, y: 300, height: 60, yaw: 0 }] }), { step: 5 })
  near('uniformity keeps the mean lux', u.projectors[0].luxAvg, 150 / (2.5 * 1.40625), 0.02)
  // Inverted (ceiling) mount: image hangs below the lens.
  const f = S.simulate(D.normalize({ room, projectors: [{ model: 'hy300', x: 300, y: 300, height: 225, yaw: 0, flip: true }] }), { step: 5 })
  near('inverted: top edge at the lens height', highestLit(f, 'w1'), 225, 0.03)
  near('inverted: bottom edge at 225 − 141', lowestLit(f, 'w1'), 225 - 140.6, 0.06)
  // A 30 cm pillar half-way (150 cm from the lens) shadows ~60 cm of the wall at 300 cm.
  const sh = S.simulate(D.normalize({ room, projectors: [{ model: 'hy300', x: 300, y: 300, height: 60, yaw: 0 }],
    obstacles: [{ kind: 'pillar', shape: 'rect', x: 450, y: 300, w: 30, d: 30, zmin: 0, zmax: 300 }] }), { step: 5 })
  near('pillar shadow width (corners at 135 cm → 2·15·300/135)', shadowWidth(sh, 'w1'), 66.7, 0.1)
  // A window inside the image loses its share of the light.
  const wd = S.simulate(D.normalize({ room, projectors: [{ model: 'flat', x: 300, y: 300, height: 60, yaw: 0 }],
    custom_models: [{ ...flat, id: 'flat', uniformity: 1, lumens: { claimed: 150, estimate: 150 } }],
    openings: [{ kind: 'window', wall: 1, offset: 250, width: 100, sill: 60, height: 140 }] }), { step: 5 })
  near('window loses 100/250 of the flux', wd.projectors[0].lostFrac, 0.4, 0.04)
})

await test('sensors', () => {
  const room = { height: 260, corners: D.rectRoom(800, 800) }
  const k = model => S.simulate(D.normalize({ room, sensors: [{ model, x: 100, y: 400, height: 225, yaw: 0, pitch: -45 }] }), { step: 5 }).sensors[0]
  const v1 = k('kinect_v1'), v2 = k('kinect_v2')
  near('Kinect v1 at 225 cm, −45°: floor from ~98 cm', v1.floorNear, 225 / Math.tan(66.5 * Math.PI / 180), 0.06)
  near('Kinect v2 same pose: floor from ~60 cm', v2.floorNear, 225 / Math.tan(75 * Math.PI / 180), 0.08)
  ok('v2 sees more floor than v1', v2.floor > v1.floor, `${v1.floor.toFixed(2)} vs ${v2.floor.toFixed(2)} m²`)
  ok('v1 motor ±27° exceeded at −45°', v1.motorExceeded && !v2.motorExceeded)
  ok('v2 marked unsupported', v1.supported && !v2.supported)
})

await test('owner rig (option C)', () => {
  const r = S.simulate(D.example('rig'))
  near('perimeter ~42 %', r.room.perimeterPct, 0.417, 0.04)
  near('angle ~181° from the centre', r.room.angle, 181, 0.03)
  const fl = r.projectors.find(p => p.name === 'Floor')
  near('floor image ~2.85 m²', fl.area, 2.85, 0.04)
  ok('rig warns about v1 IR overlap or motor', r.warnings.some(w => w.key === 'w_motor'))
  ok('v1/v2 comparison present', r.compare.kinect_v1 && r.compare.kinect_v2 && r.compare.kinect_v2.floor >= r.compare.kinect_v1.floor)
  const t0 = performance.now(); S.simulate(D.example('rig')); const cachedMs = performance.now() - t0
  ok('cached re-run is fast', cachedMs < 150, `${cachedMs.toFixed(0)} ms (full run ${r.ms} ms)`)
  const big = D.example('rig')
  for (let i = 0; i < 5; i++) { big.projectors.push({ ...big.projectors[i], id: 'x' + i, yaw: big.projectors[i].yaw + 20 }); big.sensors.push({ ...big.sensors[i], id: 'y' + i, yaw: big.sensors[i].yaw + 20 }) }
  big.obstacles = [0, 1, 2, 3, 4].map(i => ({ kind: 'pillar', shape: 'circle', x: 100 + i * 100, y: 100, r: 15, zmin: 0, zmax: 260 }))
  S.clearCache()
  const t1 = performance.now(); S.simulate(D.normalize(big)); const bigMs = performance.now() - t1
  ok('10 + 10 devices + 5 obstacles full run', bigMs < 1500, `${bigMs.toFixed(0)} ms on the host (software)`)
})

// helpers
function surf(r, id) { return r.surfaces.find(s => s.id === id) }
function lowestLit(r, id) { const s = surf(r, id); let z = Infinity; for (let i = 0; i < s.lux.length; i++) if (s.count[i]) z = Math.min(z, (Math.floor(i / s.cols)) * s.dv); return z }
function highestLit(r, id) { const s = surf(r, id); let z = 0; for (let i = 0; i < s.lux.length; i++) if (s.count[i]) z = Math.max(z, (Math.floor(i / s.cols) + 1) * s.dv); return z }
function shadowWidth(r, id) { const s = surf(r, id); const cols = new Set(); for (let i = 0; i < s.shadow.length; i++) if (s.shadow[i]) cols.add(i % s.cols); return cols.size * s.du }

document.getElementById('out').textContent = lines.join('\n') + `\n\n${passed} passed, ${failed} failed`
window.__report = { lines, passed, failed }
window.__done = true
