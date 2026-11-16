// Planner kernel tests (plan planner-3d v2, 1.3 and 5.5). Run by run.py in headless Chromium.
const K = '/main/assets/web/planner/kernel/'
const geom = await import(K + 'geom.js')
const D = await import(K + 'doc.js')
const C = await import(K + 'catalog.js')
const S = await import(K + 'sim.js')
const PL = await import(K + 'place.js')
const OV = await import(K + 'overlap.js')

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
  // HY450 Max at 200 cm, 600 lm, measured throw 0.98 → a 204 × 115 cm picture, ~256 lux.
  const h = S.simulate(D.normalize({ room, projectors: [{ model: 'f450', x: 400, y: 300, height: 60, yaw: 0 }],
    custom_models: [{ ...C.PROJECTORS[1], id: 'f450', uniformity: 1, lumens: { claimed: 600, estimate: 600 } }] }), { step: 5 })
  near('HY450 Max lux at 200 cm', h.projectors[0].luxAvg, 600 / ((2 / 0.98) * (2 / 0.98) * 9 / 16), 0.02)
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
  near('floor image ~3.0 m² (measured HY450 lens: throw 0.98)', fl.area, 3.0, 0.04)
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

// ---- image drag (plan image-drag 1.9) ----
await test('image drag', () => {
  const d = D.example('rig'), ws = geom.walls(d.room), N = d.projectors.find(p => p.name === 'N')
  const r0 = PL.imageRect(d, ws, N)
  ok('N image lands on the north wall (w2)', r0 && r0.surface === 'w2', r0 && r0.surface)
  near('N distance 200 cm', r0.distance, 200)
  near('N image width 200/1.2', r0.w, 200 / 1.2)
  // Move 1 m along the wall: projector moves 1 m, distance unchanged.
  const m = PL.solvePose(d, ws, N, PL.moved(r0, 100, 0))
  ok('move: no clamp', !m.clamped, m.clamped)
  near('move: projector moved 100 cm', Math.hypot(m.patch.x - N.x, m.patch.y - N.y), 100, 0.02)
  near('move: distance kept', m.rect.distance, 200, 0.01)
  near('move: centre at target', m.rect.cu, r0.cu + 100, 0.01)
  // Zoom to 2.0 m: projector 2.40 m from the wall (HY300 1.2:1).
  const z = PL.solvePose(d, ws, N, PL.resized(r0, 200))
  near('zoom 2.0 m → 240 cm from the wall', z.rect.distance, 240, 0.01)
  near('zoom keeps the centre', z.rect.cu, r0.cu, 0.005)
  // Perpendicular HY300, width 250 → 300 cm.
  const b = box(600, 500, 260), P = { id: 'p', name: 'P', model: 'hy300', x: 300, y: 300, height: 100, yaw: 90, pitch: 0 }
  const bd = D.normalize({ ...b, projectors: [P] }), bws = geom.walls(bd.room), br = PL.imageRect(bd, bws, bd.projectors[0])
  const s250 = PL.solvePose(bd, bws, bd.projectors[0], PL.moved({ ...br, w: 250 }, 0, 0))
  near('width 250 → 300 cm', s250.rect.distance, 300, 0.004)
  // Too large for the room: clamped, lens ≥ 10 cm from the opposite wall.
  const hi = D.normalize({ ...b, projectors: [{ ...P, height: 180 }] }), hr = PL.imageRect(hi, bws, hi.projectors[0])
  const big = PL.solvePose(hi, bws, hi.projectors[0], PL.resized(hr, 450))
  ok('too wide → clamped max_size', big.clamped === 'max_size', big.clamped)
  near('max size: lens 10 cm from the south wall', big.patch.y, 10, 0.05)
  // Floor image from a hung HY450 Max: height = width × throw.
  const fl = d.projectors.find(p => p.name === 'Floor'), fr = PL.imageRect(d, ws, fl)
  ok('floor image on the floor', fr && fr.surface === 'floor')
  const f2 = PL.solvePose(d, ws, fl, PL.resized(fr, 200))
  near('floor 200 wide → lens 196 cm high (throw 0.98)', f2.patch.height, 200 * 0.98, 0.01)
  const f3 = PL.solvePose(d, ws, fl, PL.resized(fr, 400))
  ok('floor too wide → capped below the ceiling', f3.clamped === 'ceiling' && f3.patch.height <= 250 + 1e-6, `${f3.clamped} ${f3.patch && f3.patch.height}`)
  // A tilted projector keeps its angles.
  const tilt = { ...P, pitch: 15, yaw: 80 }, td = D.normalize({ ...b, projectors: [tilt] }), tr = PL.imageRect(td, bws, td.projectors[0])
  const ts = PL.solvePose(td, bws, td.projectors[0], PL.moved(tr, -50, 20))
  ok('tilted: yaw/pitch kept', ts.patch && ts.patch.yaw === undefined && ts.patch.pitch === undefined)
  near('tilted: centre moved along u', ts.rect.cu, tr.cu - 50, 0.01)
  // Square to the wall removes the keystone, keeps the centre.
  const sq = PL.squarePose(td, bws, td.projectors[0])
  ok('square: yaw 90, pitch 0', sq.patch.yaw === 90 && sq.patch.pitch === 0, JSON.stringify(sq.patch))
  near('square: centre kept', sq.rect.cu, tr.cu, 0.01)
  // Curved wall: centre preserved along the arc.
  const cv = D.normalize({ room: { height: 260, corners: [{ x: 0, y: 0 }, { x: 600, y: 0 }, { x: 600, y: 500, bulge: 80 }, { x: 0, y: 500 }] }, projectors: [{ ...P, x: 300, y: 250 }] })
  const cws = geom.walls(cv.room), cr = PL.imageRect(cv, cws, cv.projectors[0])
  const cm = PL.solvePose(cv, cws, cv.projectors[0], PL.moved(cr, 60, 0))
  const cr2 = PL.imageRect(cv, cws, { ...cv.projectors[0], ...cm.patch })
  ok('curved: same wall', cr.surface === 'w2' && cr2.surface === 'w2', cr.surface + ' ' + cr2.surface)
  near('curved: centre moved 60 cm along the arc', cr2.cu - cr.cu, 60, 0.08)
  // Crossing a corner onto the next wall turns the projector with the wall.
  const x = PL.solvePose(d, ws, N, { surface: 'w1', u: 300, v: r0.cv, width: r0.w })
  ok('wall → wall: turned 90°', x.patch && Math.abs(x.patch.yaw - 0) < 0.2, JSON.stringify(x.patch))
  // Digital zoom: half the width at the same position, same lux.
  const dz = PL.solvePose(d, ws, N, PL.resized(r0, r0.w / 2), { mode: 'zoom' })
  near('digital zoom 0.5', dz.patch.zoom, 0.5)
  near('digital zoom halves the width', dz.rect.w, r0.w / 2, 0.01)
  S.clearCache()
  const a = S.simulate(d).projectors.find(p => p.name === 'N')
  const zd = D.normalize({ ...d, projectors: d.projectors.map(p => (p.name === 'N' ? { ...p, zoom: 0.5 } : p)) })
  const bz = S.simulate(zd).projectors.find(p => p.name === 'N')
  near('digital zoom keeps lux', bz.luxAvg, a.luxAvg, 0.06)
  near('digital zoom quarter area', bz.area, a.area / 4, 0.12)
})

await test('snapping', () => {
  const o = { u0: 100, u1: 300, v0: 100, v1: 212, cu: 200, cv: 156, w: 200, h: 112 }
  const lines = { U: [], V: [] }
  const mk = (u0, v0) => ({ u0, u1: u0 + 200, v0, v1: v0 + 112, cu: u0 + 100, cv: v0 + 56, w: 200, h: 112 })
  const a = PL.snap(mk(315, 100), [o], lines)
  ok('15 cm gap → abut (gap 0)', a.du === -15 && a.label === 'abut', JSON.stringify(a))
  const b = PL.snap(mk(320, 140), [o], lines)
  ok('20 cm gap → no u snap', b.du === 0, JSON.stringify(b))
  const c = PL.snap(mk(290, 100), [o], lines, { blend: 0.1 })
  ok('blend 10 % → overlap 20 cm', Math.abs(290 + c.du - 280) < 1e-9 && c.label === 'blend', JSON.stringify(c))
  const st = PL.snap(mk(108, 106), [o], lines)
  ok('near-equal → stacked', st.du === -8 && st.dv === -6 && st.label === 'stack', JSON.stringify(st))
  const e = PL.snap(mk(8, 400), [], { U: [0, 600], V: [0, 260] })
  ok('wall end snaps', e.du === -8 && e.label === 'edge', JSON.stringify(e))
  const z = PL.snap({ ...mk(310, 100), u1: 503, w: 193, cu: 406.5, h: 108.08, v1: 208.08, cv: 154.04 }, [o], lines, { mode: 'zoom', anchor: { u: 310, v: 100 } })
  ok('zoom snaps to equal size', Math.abs(z.width - 200) < 1e-9, JSON.stringify(z))
  // Two images on the rig's north wall, 40 cm apart; dragged to 15 cm and released → touching.
  const rg = D.example('rig'), N0 = rg.projectors.find(p => p.name === 'N')
  const d = D.normalize({ ...rg, projectors: [...rg.projectors, { ...N0, id: 'n2', name: 'N2', color: '#FF5CA8', x: N0.x - (200 / 1.2 + 40) }] })
  const ws = geom.walls(d.room), p1 = d.projectors.find(p => p.name === 'N'), p2 = d.projectors.find(p => p.name === 'N2')
  const ctx = PL.dragContext(d, ws, p2)
  const r1 = PL.imageRect(d, ws, p1)
  ok('N and N2 on the same wall', r1.surface === ctx.rect0.surface, r1.surface + ' ' + ctx.rect0.surface)
  const right = ctx.rect0.cu > r1.cu, gapOf = r => (right ? r.u0 - r1.u1 : r1.u0 - r.u1)
  const gap = gapOf(ctx.rect0), want = right ? -(gap - 15) : gap - 15
  const st2 = PL.dragStep(ctx, { du: want, dv: 0 })
  const r2 = PL.imageRect(d, ws, { ...p2, ...st2.patch }, ctx.rect0.surface)
  ok('drag-released 15 cm apart → touching', Math.abs(gapOf(r2)) < 1, `gap ${gapOf(r2).toFixed(2)} (was ${gap.toFixed(1)}, ${st2.label})`)
  ctx.snap = false
  const st3 = PL.dragStep(ctx, { du: want, dv: 0 })
  ok('snap off → no snap', st3.label === null)
})

await test('room limits (randomised)', () => {
  let rnd = 12345
  const R = () => ((rnd = (rnd * 1103515245 + 12345) & 0x7fffffff) / 0x7fffffff)
  let bad = 0, n = 0, solved = 0
  for (const ex of ['rig', 'lroom', 'basement']) {
    const d = D.example(ex), ws = geom.walls(d.room), poly = geom.outlinePolygon(ws)
    for (let i = 0; i < 340; i++) {
      const p = d.projectors[i % d.projectors.length], r = PL.imageRect(d, ws, p)
      if (!r) continue
      const tgt = { surface: r.surface, u: r.cu + (R() - 0.5) * 600, v: r.cv + (R() - 0.5) * 400, width: 30 + R() * 600 }
      const res = PL.solvePose(d, ws, p, tgt)
      n++
      if (!res.patch) continue
      solved++
      const O = { x: res.patch.x, y: res.patch.y, z: res.patch.height }
      if (PL.infeasible(d, ws, poly, O)) bad++
    }
  }
  ok('1,000+ random targets never leave the room', bad === 0 && n >= 1000, `${bad} bad of ${solved} solved / ${n}`)
  const d = D.example('basement'), ws = geom.walls(d.room), p = d.projectors[0]
  const ctx = PL.dragContext(d, ws, p)
  const t0 = performance.now()
  let last
  for (let i = 0; i < 50; i++) last = PL.dragStep(ctx, { du: i * 2, dv: 0 })
  const ms = (performance.now() - t0) / 50
  ok('basement drag step solves', last && last.patch && !last.clamped, JSON.stringify(last && [last.patch, last.clamped]))
  ok('drag step < 8 ms', ms < 8, `${ms.toFixed(2)} ms`)
})

await test('overlaps are info', () => {
  const d = D.example('rig')
  const st = D.normalize({ ...d, projectors: [...d.projectors, { ...d.projectors[0], id: 'dup', name: 'N2', color: '#FF5CA8' }] })
  S.clearCache()
  const r = S.simulate(st)
  ok('no overlap warning', !r.warnings.some(w => w.key === 'w_overlap'))
  const o = (r.overlaps || []).find(x => [x.a, x.b].includes('N2'))
  ok('stacked pair listed', o && o.stacked, JSON.stringify(o))
  near('stacked → ~2× brighter', o.ratio, 2, 0.05)
  ok('no mismatch for a stack', !r.warnings.some(w => w.key === 'w_mismatch' && [w.a, w.b].includes('N2')))
})

await test('light on objects', () => {
  const b = box(600, 500, 260)
  const P = { id: 'p', name: 'P', model: 'hy300', x: 300, y: 150, height: 80, yaw: 90, pitch: 0 }
  const pil = { id: 'pil', kind: 'pillar', shape: 'rect', x: 300, y: 350, w: 30, d: 30, zmin: 0, zmax: 260 }
  S.clearCache()
  const r0 = S.simulate(D.normalize({ ...b, projectors: [P] }))
  const d1 = D.normalize({ ...b, projectors: [P], obstacles: [pil] })
  S.clearCache()
  const r1 = S.simulate(d1)
  const side = r1.surfaces.find(s => s.id === 'ob:pil:side')
  ok('pillar has a side surface', side && side.kind === 'object')
  const lit = side ? Array.from(side.lux).filter(v => v > 0).length : 0
  ok('pillar face is lit', lit > 3, lit)
  ok('room metrics: on objects > 0', r1.room.objectLit > 0.02, r1.room.objectLit)
  const p1 = r1.projectors[0]
  ok('light on the pillar is not counted as blocked', p1.blockedFrac < 0.06 && p1.objectFrac > 0.1, `${p1.blockedFrac} ${p1.objectFrac}`)
  ok('wall area excludes the pillar', p1.area < r0.projectors[0].area, `${p1.area} vs ${r0.projectors[0].area}`)
  // Front face lux ≈ wall lux scaled by (distance)² ratio: pillar front at 335 − 150 = 185 cm vs wall 350 cm.
  const wl = r0.projectors[0].luxMax, front = Math.max(...Array.from(side.lux))
  near('pillar front ≈ (350/185)² × wall lux (maxima)', front / wl, (350 / 185) ** 2, 0.1)
  // Roles: black emits nothing there, dim 30 %.
  S.clearCache()
  const rb = S.simulate(D.normalize({ ...d1, obstacles: [{ ...pil, role: 'black' }] }))
  ok('black role: pillar dark', Math.max(...Array.from(rb.surfaces.find(s => s.id === 'ob:pil:side').lux)) === 0)
  S.clearCache()
  const rd = S.simulate(D.normalize({ ...d1, obstacles: [{ ...pil, role: 'dim' }] }))
  near('dim role: 30 %', Math.max(...Array.from(rd.surfaces.find(s => s.id === 'ob:pil:side').lux)) / front, 0.3, 0.02)
  // A beam's underside gets light from a projector aimed up.
  const beam = { id: 'bm', kind: 'beam', shape: 'rect', x: 300, y: 250, w: 600, d: 120, zmin: 230, zmax: 260 }
  S.clearCache()
  const ru = S.simulate(D.normalize({ ...b, projectors: [{ ...P, y: 250, height: 100, pitch: 90 }], obstacles: [beam] }))
  const und = ru.surfaces.find(s => s.id === 'ob:bm:bottom')
  ok('beam underside lit', und && Array.from(und.lux).some(v => v > 0))
  ok('person has no faces', !S.simulate(D.normalize({ ...b, obstacles: [{ kind: 'person', shape: 'circle', x: 100, y: 100, r: 25, zmin: 0, zmax: 175 }] })).surfaces.some(s => s.kind === 'object'))
})

await test('live overlaps', () => {
  const b = box(600, 500, 260)
  const k = (id, x, yaw, extra = {}) => ({ id, name: id, model: 'kinect_v1', x, y: 250, height: 120, yaw, pitch: -10, ...extra })
  // Two Kinects side by side looking the same way: their patterns overlap on the north wall + floor.
  const d = D.normalize({ ...b, sensors: [k('A', 250, 90), k('B', 350, 90)] })
  const t0 = performance.now(), ov = OV.liveOverlaps(d), ms = performance.now() - t0
  ok('same direction → Kinect overlap', ov.kinect.length === 1 && ov.kinect[0].area > 1, JSON.stringify(ov.kinect))
  ok('byDevice lists the partner', ov.byDevice.A?.[0]?.name === 'B')
  // Back to back: no overlap.
  const d2 = D.normalize({ ...b, sensors: [k('A', 300, 90), k('B', 300, -90)] })
  ok('back to back → none', OV.liveOverlaps(d2).kinect.length === 0)
  // Hidden devices are ignored.
  ok('hidden ignored', OV.liveOverlaps(d, ['B']).kinect.length === 0)
  // Rig: drag cost after the first call (only one device changes) stays small.
  const rig = D.example('rig')
  OV.liveOverlaps(rig)
  const moved = D.normalize({ ...rig, sensors: rig.sensors.map((s, i) => (i ? s : { ...s, yaw: s.yaw + 3 })) })
  const t1 = performance.now(); OV.liveOverlaps(moved); const ms2 = performance.now() - t1
  ok('live update after one move < 40 ms', ms2 < 40, `${ms2.toFixed(1)} ms (first ${ms.toFixed(1)})`)
  // Projector images: two stacked HY300 → image overlap.
  const P = { id: 'p1', name: 'P1', model: 'hy300', x: 300, y: 150, height: 100, yaw: 90, pitch: 0 }
  const dp = D.normalize({ ...b, projectors: [P, { ...P, id: 'p2', name: 'P2', x: 320 }] })
  ok('overlapping images listed', OV.liveOverlaps(dp).image.length === 1)
  // Separate: a small turn brings them to just touching, keeping most of the floor.
  const dc = D.normalize({ ...b, sensors: [k('A', 300, 70), k('B', 300, 20)] })
  ok('50° apart (57° FOV) → overlap', OV.liveOverlaps(dc).kinect.length === 1)
  const sep = OV.separateSensor(dc, 'B')
  ok('separate finds a small turn', sep && Math.abs(sep.yaw - 20) <= 12, JSON.stringify(sep))
  if (sep) {
    const d3 = D.normalize({ ...dc, sensors: dc.sensors.map(x => (x.name === 'B' ? { ...x, yaw: sep.yaw, pitch: sep.pitch } : x)) })
    ok('after separate: no Kinect overlap', OV.liveOverlaps(d3).kinect.length === 0, JSON.stringify(OV.liveOverlaps(d3).kinect))
  }
  ok('impossible case → null (no wild turns)', OV.separateSensor(d, 'B') === null)
  const sp = OV.spreadSensors(dc)
  ok('spread returns a changed doc', sp && OV.liveOverlaps(D.normalize(sp)).kinect.length === 0)
  // IR dots land inside the room, v2 gives a glow grid.
  const ws = geom.walls(d.room), dots = OV.irDots(d, ws, d.sensors[0])
  ok('IR dots cast', dots.pts.length / 3 > 1500 && !dots.glow, dots.pts.length / 3)
  let inside = true
  for (let i = 0; i < dots.pts.length; i += 3) if (dots.pts[i] < -1 || dots.pts[i] > 601 || dots.pts[i + 1] < -1 || dots.pts[i + 1] > 501 || dots.pts[i + 2] < -1 || dots.pts[i + 2] > 261) inside = false
  ok('IR dots inside the room', inside)
  ok('Kinect v2 → glow', OV.irDots(d, ws, { ...d.sensors[0], model: 'kinect_v2' }).glow)
})

await test('room link', async () => {
  const RL = await import(K + '../roomlink.js')
  const d = D.example('rig'), { spots } = RL.easyLayout(d)
  const by = Object.fromEntries(spots.map(x => [x.name, x]))
  ok('rig: 5 spots', spots.length === 5, JSON.stringify(spots))
  ok('rig: Floor → floor', by.Floor && by.Floor.surface === 'floor', JSON.stringify(by.Floor))
  ok('rig: 4 different walls', new Set(['N', 'E', 'S', 'W'].map(n => by[n]?.surface)).size === 4, JSON.stringify(spots.map(x => x.name + ':' + x.surface)))
  ok('rig: E and W are left/right', ['left', 'right'].includes(by.E?.surface) && ['left', 'right'].includes(by.W?.surface))
  const unitOf = Object.fromEntries(d.projectors.map((p, i) => [p.id, 'u' + i]))
  const body = RL.applyBody(d, unitOf, 3)
  ok('apply body: op + 5 spot lines', body.op === 'planner' && body.spots.split('\n').length === 5 && body.rev === '3', JSON.stringify(body))
  // A pillar in front of N's picture becomes an Advanced seed of N.
  const N = d.projectors.find(p => p.name === 'N'), ws = geom.walls(d.room), r = PL.imageRect(d, ws, N)
  const dp = D.normalize({ ...d, obstacles: [{ id: 'pl', kind: 'pillar', shape: 'rect', x: r.centre.x, y: r.centre.y - 40, w: 30, d: 30, zmin: 0, zmax: 250, role: 'black' }] })
  const seeds = RL.advancedSeeds(dp, ws).filter(x => x.id === N.id)
  ok('pillar → black seed in N', seeds.length === 1 && seeds[0].role === 'black' && seeds[0].x > 0.3 && seeds[0].x + seeds[0].w < 0.7, JSON.stringify(seeds))
  // Reverse: an Easy room with 2 front + 1 floor → 3 projectors whose images land there.
  const back = RL.docFromRoom({ projectors: [{ unit_id: 'a', name: 'A', surface: 'front', row: 0, col: 0, rotation: 0 }, { unit_id: 'b', name: 'B', surface: 'front', row: 0, col: 1, rotation: 0 }, { unit_id: 'c', name: 'C', surface: 'floor', row: 0, col: 0, rotation: 0 }] })
  const round = RL.easyLayout(back).spots
  const rb = Object.fromEntries(round.map(x => [x.unit, x]))
  ok('reverse → same surfaces', rb.a?.surface === 'front' && rb.b?.surface === 'front' && rb.c?.surface === 'floor', JSON.stringify(round))
  ok('reverse → same order', rb.a?.col === 0 && rb.b?.col === 1, JSON.stringify(round))
})

await test('room auto: the room\'s real projectors appear in the plan by themselves', async () => {
  const M = await import('/main/assets/web/planner/measured.js')
  const G = await import(K + 'geom.js'), RL = await import('/main/assets/web/planner/roomlink.js')
  // The owner's room (2026-11-16): the basement outline, front = the south wall (the door wall is to its
  // right), eight projectors as Picture arrangement has them, the sample rig's markers gone.
  const base = D.example('basement')
  const d = D.normalize({ ...base, projectors: [], sensors: [], settings: { ...base.settings, front: 0 } })
  const U = (unit_id, number, name, surface, row, col) => ({ unit_id, number, name, surface, row, col, rotation: 0, online: true })
  const room = { projectors: [U('u1', 1, 'Stânga', 'left', 0, 1), U('u2', 2, 'Dreapta', 'right', 0, 0), U('u3', 3, 'Față', 'front', 0, 0), U('u4', 4, 'Dreapta', 'right', 0, 1),
    U('u5', 5, 'Stânga', 'left', 0, 0), U('u6', 6, 'Spate', 'back', 1, 1), U('u7', 7, 'Wall 7', 'back', 1, 0), U('u8', 8, 'Spate', 'back', 0, 0)] }
  const hung = unit => ({ unit, model: 'hy450', plan_model: 'hy450max', pose: { kind: 'wall', rotation: 0, upside_down: true }, tilt: { pitch_deg: -9.8, roll_deg: 0.2 }, lens: { throw_ratio: 0.98, center: 0 }, camera: { yaw_deg: 1.3, runs: 3 } })
  const rec = { u1: hung('u1'), u2: hung('u2'), u7: { unit: 'u7', model: 'hy450', plan_model: 'hy350max', pose: { kind: 'wall', rotation: 0, upside_down: false }, tilt: { pitch_deg: -29, roll_deg: 0.4 }, camera: null } }
  ok('eight lack a marker', M.lacking(d, room).length === 8)
  const nofront = D.normalize({ ...d, settings: { ...d.settings, front: null } })
  ok('front wall not known: nobody is placed by a guess', M.lacking(nofront, room).length === 0 && M.placeReal(nofront, room, rec) === nofront)
  ok('no room drawn: nothing to place', M.placeReal(D.emptyDoc(), room, rec) === D.emptyDoc() || M.lacking(D.emptyDoc(), room).length === 0)
  const t1 = M.applyMeasured(M.placeReal(d, room, rec), rec), by = Object.fromEntries(t1.projectors.map(p => [p.unit, p]))
  ok('each real projector has its marker', t1.projectors.length === 8 && room.projectors.every(u => by[u.unit_id]))
  const poly = d.room.corners
  ok('all stand inside the room', t1.projectors.every(p => G.pointInPolygon(p, poly)), JSON.stringify(t1.projectors.map(p => [p.unit, p.x, p.y])))
  const diff = RL.wallsDiffer(t1, room)
  ok('the plan sends each picture where Picture arrangement has it', diff.length === 0, JSON.stringify(diff.map(x => [x.unit, x.now.surface, x.now.row, x.now.col, x.plan && [x.plan.surface, x.plan.row, x.plan.col]])))
  const p1 = by.u1, p7 = by.u7, p3 = by.u3
  ok('a hung HY450 Max: its model, upside down, its tilt, facing its wall (east = left)', p1.model === 'hy450max' && p1.flip && p1.mount === 'hang' && p1.pitch === -9.8 && Math.abs(p1.yaw - -1.3) < 0.01, JSON.stringify(p1))
  ok('about where the tape found it: 2.5-2.9 m from its wall, lens 1.8-2.2 m up', 522 - p1.x > 250 && 522 - p1.x < 290 && p1.height > 180 && p1.height < 220, JSON.stringify([522 - p1.x, p1.height]))
  ok('a HY350 Max looking 29° down sits high, below the ceiling', p7.model === 'hy350max' && !p7.flip && p7.pitch === -29 && p7.height > 150 && p7.height <= 230, JSON.stringify(p7))
  ok('one that says nothing: a level HY300 facing the front wall (south)', p3.model === 'hy300' && p3.pitch === 0 && p3.yaw === -90 && p3.y > 100, JSON.stringify(p3))
  ok('no two markers on one spot', t1.projectors.every(a => t1.projectors.every(b => a === b || Math.hypot(a.x - b.x, a.y - b.y) > 20)), JSON.stringify(t1.projectors.map(p => [p.unit, p.x, p.y])))
  ok('marked as a guess until moved', M.isGuess(p1) && !M.isGuess({ ...p1, x: p1.x + 30 }))
  ok('placed once: nothing more to do', M.lacking(t1, room).length === 0 && M.placeReal(t1, room, rec) === t1)
  const gone = D.normalize({ ...t1, projectors: t1.projectors.filter(p => p.unit !== 'u3') })
  ok('a marker deleted on purpose is not put back', M.lacking(gone, room).length === 0 && M.placeReal(gone, room, rec) === gone)
  ok('a new projector joining the room gets its marker', M.placeReal(t1, { projectors: [...room.projectors, U('u9', 9, 'Nou', 'front', 0, 1)] }, rec).projectors.length === 9)
})

await test('room auto: nobody is asked whose plan wins or where a guessed projector goes', async () => {
  const M = await import('/main/assets/web/planner/measured.js'), RL = await import('/main/assets/web/planner/roomlink.js')
  const { PlanSync } = await import('/main/assets/web/planner/sync.js')
  // -- Picture arrangement changes: a projector still standing where it was put by itself follows.
  const base = D.example('basement')
  const d = D.normalize({ ...base, projectors: [], sensors: [], settings: { ...base.settings, front: 0 } })
  const U = (unit_id, number, name, surface, row, col) => ({ unit_id, number, name, surface, row, col, rotation: 0, online: true })
  const room = { projectors: [U('u1', 1, 'Stânga', 'left', 0, 0), U('u2', 2, 'Dreapta', 'right', 0, 0), U('u3', 3, 'Față', 'front', 0, 0)] }
  const rec = { u1: { unit: 'u1', model: 'hy450', plan_model: 'hy450max', pose: { kind: 'wall', rotation: 0, upside_down: true }, tilt: { pitch_deg: -9.8, roll_deg: 0.2 }, camera: { yaw_deg: 1.3, runs: 3 } } }
  const t1 = M.applyMeasured(M.placeReal(d, room, rec), rec)
  ok('nothing differs: the very same plan', M.followGuesses(t1, room, rec) === t1)
  const moved = { projectors: [U('u1', 1, 'Stânga', 'back', 0, 0), room.projectors[1], room.projectors[2]] }
  ok('the plan sees the difference', RL.wallsDiffer(t1, moved).some(x => x.unit === 'u1'))
  const t2 = M.applyMeasured(M.followGuesses(t1, moved, rec), rec), q1 = t2.projectors.find(p => p.unit === 'u1')
  ok('a guessed projector follows Picture arrangement by itself', RL.wallsDiffer(t2, moved).length === 0 && M.isGuess(q1), JSON.stringify(RL.wallsDiffer(t2, moved)))
  ok('it keeps its model, tilt and mounting, and takes the sideways angle again', q1.model === 'hy450max' && q1.flip && q1.mount === 'hang' && q1.pitch === -9.8 && Math.abs(q1.yaw - 88.7) < 0.01 && q1.auto.side === 1, JSON.stringify(q1))
  const hand = { ...t1, projectors: t1.projectors.map(p => p.unit === 'u1' ? { ...p, x: p.x - 40 } : p) }
  ok('one placed by hand stays where it was put', M.followGuesses(hand, moved, rec) === hand)

  // -- The plan's sync: the projectors' plan is the plan, no "keep mine / take theirs".
  const realFetch = window.fetch
  const unit = { rev: 5, doc: D.strip(t1), posts: [] }
  window.fetch = async (path, init = {}) => {
    const json = (status, data) => ({ status, ok: status === 200, json: async () => data })
    if (!init.method || init.method === 'GET') return json(200, { rev: unit.rev, doc: unit.doc })
    const b = JSON.parse(init.body); unit.posts.push(b)
    if (b.rev != null && +b.rev !== unit.rev) return json(409, { error: 'changed', rev: unit.rev, doc: unit.doc })
    unit.rev++; unit.doc = b.doc
    return json(200, { ok: true, rev: unit.rev })
  }
  const wait = ms => new Promise(r => setTimeout(r, ms))
  try {
    const edit = (doc, dx) => D.normalize({ ...doc, projectors: doc.projectors.map((p, i) => i ? p : { ...p, x: p.x + dx }) })
    // Unsaved changes from an earlier visit, and the plan was saved elsewhere since: theirs opens.
    let s = new PlanSync(); s.dirty = true; s.rev = 3
    let b = await s.boot(edit(t1, 7))
    ok('a stale local copy gives way to the saved plan', s.state === 'saved' && b.from === 'unit' && b.doc.projectors[0].x === t1.projectors[0].x && s.rev === 5, s.state)
    // Unsaved changes on top of what the projectors still have: they go up.
    s = new PlanSync(); s.dirty = true; s.rev = 5
    b = await s.boot(edit(t1, 7)); await s.flush()
    ok('an offline draft on the same revision is saved', s.state === 'saved' && unit.rev === 6 && unit.doc.projectors[0].x === t1.projectors[0].x + 7, s.state + ' ' + unit.rev)
    // The plan just opened is not saved back.
    const n = unit.posts.length
    s = new PlanSync(); b = await s.boot(null); s.queue(b.doc)
    ok('opening the plan saves nothing', unit.posts.length === n && s.state === 'saved' && !s.pending)
    // The page's own change collides with a save from elsewhere: it gives way, theirs opens.
    let theirs = null; s.addEventListener('theirs', e => { theirs = e.doc })
    s.queue(edit(b.doc, 3), undefined, { auto: true }); unit.rev++; unit.doc = D.strip(edit(b.doc, 50))
    await s.flush()
    ok('an automatic change gives way to a plan saved meanwhile', s.state === 'saved' && theirs && theirs.projectors[0].x === b.doc.projectors[0].x + 50 && s.rev === unit.rev, s.state)
    // A change by hand collides: it is saved over.
    const mine = edit(theirs, 11); s.queue(mine); unit.rev++; unit.doc = D.strip(edit(theirs, 60))
    theirs = null; await s.flush(); await wait(20)
    ok('a change made by hand is saved over it, nobody asked', s.state === 'saved' && !theirs && unit.doc.projectors[0].x === mine.projectors[0].x, s.state + ' ' + s.error)
    // An open, clean page follows the plan.
    unit.rev++; unit.doc = D.strip(edit(mine, 5)); await s.refresh()
    ok('a clean open page follows a plan saved elsewhere', theirs && theirs.projectors[0].x === mine.projectors[0].x + 5 && s.rev === unit.rev)
    theirs = null; s.queue(edit(mine, 9)); unit.rev++; unit.doc = D.strip(edit(mine, 70)); await s.refresh()
    ok('but not while something is unsaved here', !theirs && !!s.pending)
    clearTimeout(s.timer)
    ok('no state ever asks whose copy wins', typeof s.keepMine === 'undefined' && s.state !== 'conflict')
  } finally { window.fetch = realFetch }
})

await test('room auto: a linked projector takes its own measurements once', async () => {
  const M = await import('/main/assets/web/planner/measured.js')
  // A 500 x 400 room; the projector looks at the east wall (yaw 0), drawn standing and level as a HY300.
  const d = box(500, 400, 250, { projectors: [{ id: 'a', x: 250, y: 200, height: 204, yaw: 0, unit: 'unit-1' }, { id: 'b', x: 250, y: 200, yaw: 90 }] })
  const rec = { 'unit-1': { unit: 'unit-1', model: 'hy450', pose: { kind: 'wall', rotation: 0, upside_down: true },
    tilt: { pitch_deg: -9.8, roll_deg: 0.3 }, lens: { throw_ratio: 0.98, center: 0 }, camera: null } }
  ok('nothing measured: the very same document', M.applyMeasured(d, {}) === d)
  ok('a mock answer ({}) changes nothing', M.applyMeasured(d, { 'unit-1': {} }) === d)
  const t1 = M.applyMeasured(d, rec), a1 = t1.projectors[0]
  ok('tilt, roll, hung and the HY450 lens are filled', a1.pitch === -9.8 && a1.roll === 0.3 && a1.flip === true && a1.mount === 'hang' && a1.model === 'hy450max')
  ok('a HY350 Max becomes its own model', M.applyMeasured(d, { 'unit-1': { ...rec['unit-1'], plan_model: 'hy350max' } }).projectors[0].model === 'hy350max')
  ok('a model this plan does not know: the family lens', M.applyMeasured(d, { 'unit-1': { ...rec['unit-1'], plan_model: 'hy999' } }).projectors[0].model === 'hy450max')
  ok('the HY350 Max is drawn with throw 1.0 on the lens axis', C.projectorModel(d, 'hy350max').known && C.projectorModel(d, 'hy350max').throw_ratio === 1 && C.projectorModel(d, 'hy350max').offset === 0)
  ok('place, height and direction stay as drawn', a1.x === 250 && a1.y === 200 && a1.height === 204 && a1.yaw === 0)
  ok('the unlinked projector is untouched', t1.projectors[1] === d.projectors[1])
  ok('the fill survives normalize', JSON.stringify(D.normalize(t1).projectors[0].auto) === JSON.stringify({ unit: 'unit-1', tilt: 1 }))
  const byHand = { ...t1, projectors: [{ ...a1, pitch: -12 }, t1.projectors[1]] }
  ok('a tilt changed by hand is not filled again', M.applyMeasured(byHand, rec) === byHand)
  // The camera: aimed 1.5 deg to the right of square. Facing east, right is south: plan yaw turns left, so -1.5.
  const cam = { 'unit-1': { ...rec['unit-1'], camera: { yaw_deg: 1.5, runs: 3 } } }
  const t2 = M.applyMeasured(byHand, cam), a2 = t2.projectors[0]
  ok('the sideways angle turns it off square, the right way', a2.yaw === -1.5 && a2.pitch === -12 && a2.auto.side === 1)
  ok('and only once', M.applyMeasured({ ...t2, projectors: [{ ...a2, yaw: 3 }, t2.projectors[1]] }, cam).projectors[0].yaw === 3)
  // Facing north (yaw 90) and drawn 5 deg off: square is 90, right of square is east, so 90 - 1.5.
  const n = box(500, 400, 250, { projectors: [{ id: 'a', x: 250, y: 200, yaw: 95, unit: 'unit-1' }] })
  ok('square is taken from the wall it looks at', M.applyMeasured(n, cam).projectors[0].yaw === 88.5)
  const across = box(500, 400, 250, { projectors: [{ id: 'a', x: 250, y: 200, yaw: 45, unit: 'unit-1' }] })
  const t3 = M.applyMeasured(across, cam)
  ok('aimed across the room: the direction is left alone', t3.projectors[0].yaw === 45 && !t3.projectors[0].auto.side && t3.projectors[0].auto.tilt === 1)
  const relinked = D.normalize({ ...t2, projectors: [{ ...a2, unit: 'unit-9' }] })
  ok('another unit starts anew', !relinked.projectors[0].auto)
  const side = { 'unit-1': { ...rec['unit-1'], pose: { kind: 'ceiling', rotation: 0, upside_down: false }, tilt: null } }
  ok('aimed at the ceiling: the tilt sensor says nothing usable', M.applyMeasured(d, side) === d)
})

await test('stable real projector identities', async () => {
  const I = await import('/main/assets/web/planner/identity.js')
  const units = [1,2,3,4].map(n => ({unit_id:'unit-'+n,number:n,name:'Projector '+n,surface:'back'}))
  const original = D.example('rig'), before = JSON.stringify(original)
  const id = original.projectors[0].id, second = original.projectors[1].id
  const linked = I.matchProjector(original,id,'unit-3',units)
  ok('matching never mutates original',JSON.stringify(original) === before)
  ok('matching only adds stable unit id',JSON.stringify(linked) === JSON.stringify({...original,projectors:original.projectors.map(p => p.id === id ? {...p,unit:'unit-3'} : p)}))
  const display = I.displayDoc(linked,units)
  ok('identity uses real number, name and palette',display.projectors[0].name === '#3 Projector 3' && display.projectors[0].color === '#FF5CA8')
  ok('display never changes saved document',linked.projectors[0].name === original.projectors[0].name)
  ok('offline display retains authored fallback',I.displayDoc(linked,[]).projectors[0].name === original.projectors[0].name)
  let rejected = false
  try { I.matchProjector(linked,second,'unit-3',units) } catch (_) { rejected = true }
  ok('duplicate link requires explicit reassignment',rejected)
  const moved = I.matchProjector(linked,second,'unit-3',units,true)
  ok('explicit move has exactly one matching marker',!moved.projectors[0].unit && moved.projectors[1].unit === 'unit-3')
  const unlinked = I.matchProjector(linked,id,'',units)
  ok('unlink restores original geometry and metadata',JSON.stringify(unlinked) === before)
  const renamed = I.displayDoc(linked,units.map(u => ({...u,name:'Renamed',number:4})))
  ok('rename and renumber update display without remapping',renamed.projectors[0].name === '#4 Renamed' && renamed.projectors[0].color === '#A6E86B' && linked.projectors[0].unit === 'unit-3')
  const drag = {...display,projectors:display.projectors.map(p => p.id === id ? {...p,x:p.x+10} : p)}
  const saved = I.authoredDoc(drag,linked)
  ok('canvas edit saves pose but preserves authored fallback',saved.projectors[0].x === linked.projectors[0].x+10 && saved.projectors[0].name === linked.projectors[0].name && saved.projectors[0].color === linked.projectors[0].color)
  rejected = false; try { I.matchProjector(original,id,'foreign-room',units) } catch (_) { rejected = true }
  ok('cannot match another room unit',rejected)
  const RL = await import('/main/assets/web/planner/roomlink.js')
  const reversed = RL.docFromRoom({projectors:[units[2],units[0]]})
  ok('generated plan colors follow unit numbers, not list order',reversed.projectors.find(p => p.unit === 'unit-3').color === '#FF5CA8' && reversed.projectors.find(p => p.unit === 'unit-1').color === '#3FD8E8')
})

// helpers
function surf(r, id) { return r.surfaces.find(s => s.id === id) }
function lowestLit(r, id) { const s = surf(r, id); let z = Infinity; for (let i = 0; i < s.lux.length; i++) if (s.count[i]) z = Math.min(z, (Math.floor(i / s.cols)) * s.dv); return z }
function highestLit(r, id) { const s = surf(r, id); let z = 0; for (let i = 0; i < s.lux.length; i++) if (s.count[i]) z = Math.max(z, (Math.floor(i / s.cols) + 1) * s.dv); return z }
function shadowWidth(r, id) { const s = surf(r, id); const cols = new Set(); for (let i = 0; i < s.shadow.length; i++) if (s.shadow[i]) cols.add(i % s.cols); return cols.size * s.du }

document.getElementById('out').textContent = lines.join('\n') + `\n\n${passed} passed, ${failed} failed`
window.__report = { lines, passed, failed }
window.__done = true
