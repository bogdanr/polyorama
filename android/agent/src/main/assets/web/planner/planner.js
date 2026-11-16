import { plannerStorageKey } from '../app/core/frame-context.js'
// Polyorama Planner – app shell (plan planner-3d v2). State, undo/redo, autosave, share links,
// the simulation worker, the 2D plan and the 3D view, toolbars and keyboard shortcuts.
import { html, render, useState, useEffect, useRef, useMemo, useCallback } from '../vendor/preact-htm.js'
import * as D from './kernel/doc.js'
import { deg } from './kernel/geom.js'
import { projectorFrame } from './kernel/sim.js'
import { Plan2D, OPENING_TOOLS, OBSTACLE_TOOLS } from './plan2d.js'
import { heatScale } from './heat.js'
import { t, getLang, setLang } from './i18n.js'
import { Btn, Seg, download, pickFile } from './ui.js'
import { RoomPanel, SelectionPanel } from './panel-room.js'
import { DevicesPanel, newDevice } from './panel-devices.js'
import { ModelPicker, CustomModelDialog, storeModel, zoomImage, applyImage } from './inspector.js'
import { ResultsPanel, groupWarnings } from './panel-results.js'
import { ShowMenu, loadShow, saveShow } from './show.js'
import { liveOverlaps } from './kernel/overlap.js'
import { PlanSync } from './sync.js'
import { MatchingPanel } from './matching.js'
import { displayDoc, authoredDoc, displayWarnings } from './identity.js'

const SAVE_KEY = plannerStorageKey('doc'), HINT_KEY = 'polyorama.planner.hints', VIEW_KEY = 'polyorama.planner.view'
const store = { get: k => { try { return localStorage.getItem(k) } catch (e) { return null } }, set: (k, v) => { try { localStorage.setItem(k, v) } catch (e) { /* private mode */ } } }
const params = new URLSearchParams(location.hash.slice(1))
// Inside the web UI (Room › Plan / Projectors / Check): the shell has the navigation, the title and
// the language; the Planner shows the panel the shell asks for (postMessage) and no header links.
const EMBED = new URLSearchParams(location.search).get('embed') === '1'
const sync = new PlanSync()
/** Unit ids of the room's projectors without a marker that were never given one (measured.js `lacking`, without loading it). */
const unplaced = (doc, room) => !room?.projectors?.length || doc.room.corners.length < 3 || doc.settings.front == null ? []
  : room.projectors.filter(u => u.unit_id && !(doc.settings.placed || []).includes(u.unit_id) && !doc.projectors.some(p => p.unit === u.unit_id)).map(u => u.unit_id)

async function initialDoc() {
  const h = location.hash.slice(1)
  try {
    if (h.startsWith('d=') || h.startsWith('j=')) return await D.decodeShare(h.split('&')[0])
  } catch (e) { console.warn('share link', e) }
  if (params.has('reset')) return D.emptyDoc()
  if (params.get('example')) return D.example(params.get('example'))
  let local = null
  const saved = store.get(SAVE_KEY)
  if (saved) try { local = D.normalize(JSON.parse(saved)) } catch (e) { /* ignore a broken autosave */ }
  // The room's plan as the projectors keep it (or this copy, as a draft, while none answers).
  try { const b = await sync.boot(local); if (b.doc) return b.doc } catch (e) { console.warn('plan sync', e) }
  return local || D.emptyDoc()
}

/** Simulation in a module worker; falls back to the main thread when workers can't load modules. */
function makeSim(onResult) {
  let worker = null, seq = 0, fallback = null
  try {
    worker = new Worker(new URL('./sim.worker.js', import.meta.url), { type: 'module' })
    worker.onmessage = e => { if (e.data.id === seq) onResult(e.data.error ? null : e.data.res, e.data.error) }
    worker.onerror = e => { console.warn('sim worker', e.message); worker = null }
  } catch (e) { worker = null }
  return doc => {
    const id = ++seq
    if (worker) { worker.postMessage({ id, doc }); return }
    (fallback ||= import('./kernel/sim.js')).then(m => { if (id === seq) { try { onResult(m.simulate(doc)) } catch (err) { onResult(null, String(err)) } } })
  }
}

function App({ init }) {
  const [doc, setDocState] = useState(init)
  const docRef = useRef(init), hist = useRef({ past: [], future: [] })
  const [, force] = useState(0)
  const [sel, setSel] = useState(null)
  const [identityRoom, setIdentityRoom] = useState(() => { try { return JSON.parse(store.get(plannerStorageKey('identities'))) } catch (_) { return null } })
  const [identityStale, setIdentityStale] = useState(true)
  const [matching, setMatching] = useState(false)
  const [placing, setPlacing] = useState('')
  const [focusedUnit, setFocusedUnit] = useState('')
  const placingRef = useRef('')
  const identityRef = useRef(identityRoom); identityRef.current = identityRoom
  const viewDoc = useMemo(() => displayDoc(doc, identityRoom?.projectors || []), [doc, identityRoom])
  useEffect(() => {
    let dead = false
    const refresh = async () => {
      if (document.hidden) return
      try {
        const m = await import('./roomlink.js'), room = await m.fetchRoom()
        if (!dead) { setIdentityRoom(room); setIdentityStale(false); store.set(plannerStorageKey('identities'), JSON.stringify(room)) }
      } catch (_) { if (!dead) setIdentityStale(true) }
      // With nothing unsaved here, the page follows the plan the projectors have (sync.js).
      if (!dead && !liveRef.current) sync.refresh()
    }
    refresh()
    const timer = setInterval(refresh, 12000)
    document.addEventListener('visibilitychange', refresh)
    const message = e => {
      if (e.origin === location.origin && e.source === parent && e.data?.polyorama === 'planner' && Array.isArray(e.data.projectors)) {
        setIdentityRoom(old => ({ ...old, projectors: e.data.projectors })); setIdentityStale(false)
      }
    }
    addEventListener('message', message)
    return () => { dead = true; clearInterval(timer); document.removeEventListener('visibilitychange', refresh); removeEventListener('message', message) }
  }, [])
  const [tool, setTool] = useState('select')
  const [aim, setAim] = useState(false)
  const [snap, setSnap] = useState(true)
  // Casual by default: the drawing palette (walls, doors, furniture…) is hidden behind "Edit room".
  const [editRoom, setEditRoom] = useState(false)
  const toggleEdit = () => { const v = !editRoom; setEditRoom(v); if (!v) setTool('select') }
  const [tab, setTab] = useState(params.get('tab') || (init.room.corners.length < 3 ? 'room' : 'devices'))
  // Embedded: the shell can open a panel (#/room/plan?tab=results).
  useEffect(() => {
    if (!EMBED) return
    const f = e => { if (e.origin === location.origin && e.data?.polyorama === 'planner' && e.data.tab) setTab(e.data.tab) }
    addEventListener('message', f)
    return () => removeEventListener('message', f)
  }, [])
  // The room's plan on the projectors (sync.js): saved / saving / draft / conflict.
  const [, syncTick] = useState(0)
  useEffect(() => { const f = () => syncTick(x => x + 1); sync.addEventListener('change', f); return () => sync.removeEventListener('change', f) }, [])
  const [heat, setHeat] = useState(params.get('heat') || 'none')
  // What the views draw (D1-D3); #dots=1 / #lines=all|selected|none for headless shots.
  const [show, setShowS] = useState(() => {
    const s = loadShow()
    if (params.get('dots')) s.dots = params.get('dots') === '1'
    if (['all', 'selected', 'none', 'auto'].includes(params.get('lines'))) s.lines = params.get('lines')
    return s
  })
  const setShow = v => { setShowS(v); saveShow(v) }
  // One switch for the diagnostic layers (overlaps + sensor cones + Kinect IR dots); off = the casual plan.
  const advOn = show.overlaps || show.cones || show.dots
  const toggleAdv = () => setShow({ ...show, overlaps: !advOn, cones: !advOn, dots: !advOn })
  const [showOpen, setShowOpen] = useState(false)
  const [res, setRes] = useState(null)
  const [busy, setBusy] = useState(false)
  // Embedded in Room Setup: open on the single big 2D plan, not the half-width split. The toggle still switches.
  // The view last used comes back after a reload (it always started in 2D inside Room setup).
  const [view, setView] = useState(params.get('view') || (['plan', '3d', 'split'].includes(store.get(VIEW_KEY)) ? store.get(VIEW_KEY) : EMBED ? 'plan' : innerWidth < 760 ? '3d' : 'split'))
  useEffect(() => { store.set(VIEW_KEY, view) }, [view])
  const [cam, setCam] = useState('orbit')
  const [tmode, setTmode] = useState('translate')
  const [lang, setL] = useState(getLang())
  const [no3d, setNo3d] = useState(false)
  const [models, setModels] = useState(null)       // {kind: projector|sensor|custom|edit, target: 'new'|id}
  const [fileOpen, setFileOpen] = useState(false)
  // The side panel folds away for a bigger plan / 3D view (wide screens; remembered). Embedded in Room
  // Setup it starts folded so the plan fills the frame, unless the user has chosen otherwise before.
  const [panelOff, setPanelOff] = useState(() => { const sp = store.get('polyorama.planner.panel.v2'); return sp ? sp === 'off' : EMBED })
  const togglePanel = () => { const v = !panelOff; setPanelOff(v); store.set('polyorama.planner.panel.v2', v ? 'off' : 'on'); requestAnimationFrame(() => { plan.current?.resize(); scene.current?.resize() }) }
  // Room link (L1-L5), loaded on first use: Apply dialog + "Open my room" from the unit.
  const [link, setLink] = useState(null)       // { mod, open: bool }
  const [onUnitOk, setOnUnitOk] = useState(false)
  useEffect(() => { import('./roomlink.js').then(m => m.onUnit()).then(v => setOnUnitOk(!!v)).catch(() => {}) }, [])
  // Quick layout (or a sensor) moved projectors on the walls after this plan: offer to follow.
  const [differ, setDiffer] = useState(null)   // { room, diff }
  const checkWalls = useCallback(async () => {
    if (!onUnitOk || sync.state === 'conflict') return
    try {
      const mod = await import('./roomlink.js'), room = await mod.fetchRoom(), d = docRef.current
      if (!d.projectors.some(p => p.unit)) { setDiffer(null); return }
      const diff = mod.wallsDiffer(d, room).filter(x => !x.missing)
      setDiffer(diff.length ? { room, diff, mod } : null)
    } catch (e) { setDiffer(null) }
  }, [onUnitOk])
  useEffect(() => { checkWalls() }, [onUnitOk])
  useEffect(() => {
    const f = e => { if (e.origin === location.origin && e.data?.polyorama === 'planner') checkWalls() }
    const v = () => { if (!document.hidden) checkWalls() }
    addEventListener('message', f); document.addEventListener('visibilitychange', v)
    return () => { removeEventListener('message', f); document.removeEventListener('visibilitychange', v) }
  }, [checkWalls])
  const openApply = async () => { const mod = await import('./roomlink.js'); setLink({ mod, open: true }) }
  const openMyRoom = async () => {
    try { const mod = await import('./roomlink.js'); const r = await mod.fetchRoom(); loadDoc(D.normalize(mod.docFromRoom(r))); setTab('devices') }
    catch (e) { alert(t('not_on_unit') + '\n' + (e.message || e)) }
  }
  const [draftN, setDraftN] = useState(0)
  const [hints, setHints] = useState(() => store.get(HINT_KEY) !== 'off')
  const liveRef = useRef(false)
  const planEl = useRef(null), sceneEl = useRef(null), plan = useRef(null), scene = useRef(null)
  const lenRef = useRef(null)

  const setDoc = d => { docRef.current = d; setDocState(d) }
  const commit = useCallback((next, before = docRef.current) => {
    liveRef.current = false
    if (JSON.stringify(next) === JSON.stringify(before)) { setDoc(next); return }
    const h = hist.current
    h.past.push(before); if (h.past.length > 100) h.past.shift(); h.future = []
    setDoc(next)
  }, [])
  const live = useCallback(next => { liveRef.current = true; setDoc(next) }, [])
  // A change the page made by itself (room-auto), not the person: it gives way if the plan was saved elsewhere meanwhile.
  const autoRef = useRef(false)
  // The projectors' plan was saved from elsewhere and replaces this page's (sync.js): no undo step, nothing to save.
  useEffect(() => {
    const f = e => { liveRef.current = false; setDoc(e.doc); setSel(s => s && !['projectors', 'sensors', 'obstacles', 'openings'].some(k => e.doc[k].some(x => x.id === s.id)) ? null : s) }
    sync.addEventListener('theirs', f)
    return () => sync.removeEventListener('theirs', f)
  }, [])
  // Room auto (RA3): linked projectors take their tilt and sideways angle from their own unit, once,
  // by themselves (measured.js). One undo step; nothing while a drag is live or the saved plan conflicts.
  const autoKey = doc.projectors.map(p => p.unit ? `${p.unit}${p.auto?.unit === p.unit ? (p.auto.tilt ? 't' : '') + (p.auto.side ? 's' : '') : ''}` : '').join(',')
  // RA5: in the plan the projectors keep (not a plain copy of the Planner), every projector of the room
  // that has no marker gets one by itself, in front of the wall its picture is on.
  const lackKey = unplaced(doc, identityRoom).join(',')
  // Picture arrangement as the projectors have it: a change there moves the projectors that are still guesses.
  const arrKey = (identityRoom?.projectors || []).map(u => `${u.unit_id}:${u.surface}:${u.row}:${u.col}:${u.rotation}`).join(',')
  useEffect(() => {
    if (!identityRoom || identityStale || !/[0-9a-zA-Z]/.test(autoKey + lackKey)) return
    let dead = false, busy = false
    const fill = async () => {
      if (busy || document.hidden || liveRef.current || sync.state === 'conflict') return
      busy = true
      try {
        const m = await import('./measured.js'), room = identityRef.current
        const lack = sync.state === 'local' ? [] : m.lacking(docRef.current, room)
        const records = await m.fetchMeasured(docRef.current, room?.projectors || [], lack)
        if (dead || liveRef.current || sync.state === 'conflict') return
        let next = lack.length && sync.state !== 'local' ? m.placeReal(docRef.current, room, records) : docRef.current
        if (sync.state !== 'local') next = m.followGuesses(next, room, records)
        next = m.applyMeasured(next, records)
        if (next !== docRef.current) { autoRef.current = true; commit(next) }
        checkWalls()
      } catch (_) { /* best effort */ } finally { busy = false }
    }
    fill()
    const timer = setInterval(fill, 60000)
    // The plan turns out to be the projectors' (not a plain copy) only once they answered.
    const synced = () => { if (lackKey) fill() }
    sync.addEventListener('change', synced)
    return () => { dead = true; clearInterval(timer); sync.removeEventListener('change', synced) }
  }, [autoKey, lackKey, arrKey, !!identityRoom, identityStale])
  const canvasCommit = (next, before) => commit(authoredDoc(next, docRef.current), authoredDoc(before || docRef.current, docRef.current))
  const canvasLive = next => live(authoredDoc(next, docRef.current))
  const canvasCallbacks = useRef(null); canvasCallbacks.current = { commit: canvasCommit, live: canvasLive }
  const undo = () => { const h = hist.current; if (!h.past.length) return; h.future.push(docRef.current); setDoc(h.past.pop()); force(x => x + 1) }
  const redo = () => { const h = hist.current; if (!h.future.length) return; h.past.push(docRef.current); setDoc(h.future.pop()); force(x => x + 1) }

  // Kinect model from the URL (#kinect=v2): switches every Kinect (headless comparison shots).
  useEffect(() => { const k = params.get('kinect'); if (k === 'v1' || k === 'v2') setDoc(D.normalize({ ...docRef.current, sensors: docRef.current.sensors.map(s => ({ ...s, model: 'kinect_' + k })) })) }, [])

  // Headless shots: #sel=<device name> selects it, #pick=projector|sensor opens the model picker.
  useEffect(() => {
    const n = params.get('sel'), p = params.get('pick')
    if (n) { const d = docRef.current, x = d.projectors.find(v => v.name === n), k = d.sensors.find(v => v.name === n); if (x || k) setSel({ type: x ? 'projector' : 'sensor', id: (x || k).id }) }
    if (p === 'projector' || p === 'sensor') setModels({ kind: p, target: 'new' })
  }, [])

  const viewRes = useMemo(() => {
    if (!res) return res
    return { ...res, projectors: res.projectors.map(p => ({ ...p, name: viewDoc.projectors.find(d => d.id === p.id)?.name || p.name })), warnings: displayWarnings(res.warnings || [], doc, viewDoc) }
  }, [res, viewDoc])
  const validation = useMemo(() => D.validate(doc), [doc])
  const viewValidation = useMemo(() => ({ ...validation, warnings: displayWarnings(validation.warnings, doc, viewDoc) }), [validation, viewDoc])
  const scale = useMemo(() => heatScale(res, heat), [res, heat])

  // Simulation: after edits (not during drags), debounced.
  const sim = useMemo(() => makeSim((r, err) => { if (err) console.error('simulation', err); setRes(r); setBusy(false) }), [])
  useEffect(() => {
    if (liveRef.current) return
    if (validation.errors.length || doc.room.corners.length < 3) { setRes(null); setBusy(false); return }
    setBusy(true)
    const h = setTimeout(() => sim(doc), 120)
    return () => clearTimeout(h)
  }, [doc, validation])

  // Autosave.
  const firstDoc = useRef(true)
  useEffect(() => {
    const h = setTimeout(() => store.set(SAVE_KEY, JSON.stringify(D.strip(doc))), 400)
    if (firstDoc.current) firstDoc.current = false
    else if (!liveRef.current) sync.queue(doc, undefined, { auto: autoRef.current })
    autoRef.current = false
    return () => clearTimeout(h)
  }, [doc])

  // Aim: turn the selected device to a point (projectors aim the image centre, not the lens axis).
  const aimAt = useCallback(pt => {
    const d0 = docRef.current, s = sel
    if (!s || (s.type !== 'projector' && s.type !== 'sensor')) return
    const key = s.type === 'projector' ? 'projectors' : 'sensors'
    const next = JSON.parse(JSON.stringify(d0)), dv = next[key].find(x => x.id === s.id)
    const dx = pt.x - dv.x, dy = pt.y - dv.y, dz = (pt.z ?? 0) - dv.height
    let pitch = deg(Math.atan2(dz, Math.hypot(dx, dy)))
    if (s.type === 'projector' && !dv.portrait) {
      const fr = projectorFrame(d0, dv), vc = Math.atan(fr.vlo + fr.th / 2)
      pitch += (dv.flip ? 1 : -1) * deg(vc)
    }
    dv.yaw = Math.round(deg(Math.atan2(dy, dx)) * 10) / 10
    dv.pitch = Math.round(Math.max(-90, Math.min(90, pitch)) * 10) / 10
    commit(D.normalize(next), d0); setAim(false)
  }, [sel])

  // 2D plan.
  useEffect(() => {
    plan.current = new Plan2D(planEl.current, {
      live: d => canvasCallbacks.current.live(d), commit: (d, b) => canvasCallbacks.current.commit(D.normalize(d), b), place: p => placeRef.current(p), select: s => setSel(s), aimAt: p => aimRef.current(p),
      tool: x => setTool(x), draft: n => setDraftN(n),
    })
    return () => plan.current.destroy()
  }, [])
  const aimRef = useRef(aimAt); aimRef.current = aimAt
  const placeRef = useRef(null)
  placeRef.current = point => {
    const unit = identityRef.current?.projectors?.find(u => u.unit_id === placingRef.current)
    const current = docRef.current
    if (!unit || current.projectors.some(p => p.unit === unit.unit_id) || current.projectors.length >= D.MAX_PROJECTORS) return
    const marker = { ...newDevice(current, 'projector', 'hy300'), x: Math.round(point.x), y: Math.round(point.y), unit: unit.unit_id, name: unit.name }
    commit(D.normalize({ ...current, projectors: [...current.projectors, marker] }))
    placingRef.current = ''; setPlacing(''); setTool('select'); setSel({ type: 'projector', id: marker.id })
  }
  const placeUnit = unit => { placingRef.current = unit; setPlacing(unit); setView('plan'); setTool('projector-place'); setAim(false) }
  const openMatching = () => { setMatching(true); setPanelOff(false); setTab('devices'); requestAnimationFrame(() => document.querySelector('.matchpanel')?.scrollIntoView({ block: 'nearest' })) }
  // Live overlaps (V1): recomputed on every doc change, drags included (cached per device pose).
  const liveOv = useMemo(() => { try { return liveOverlaps(viewDoc, show.hidden) } catch (e) { console.warn(e); return null } }, [viewDoc, show.hidden])
  useEffect(() => { plan.current.update({ doc: viewDoc, sel, res, tool: aim ? 'aim' : tool, snap, heat, scale, show, live: liveOv }) }, [viewDoc, sel, res, tool, aim, snap, heat, scale, show, liveOv])

  // 3D view (lazy: three.js loads only here; no WebGL 2 → plan only).
  useEffect(() => {
    let dead = false
    import('./scene3d.js').then(m => {
      if (dead) return
      if (!m.webgl2Available()) { setNo3d(true); window.__planner3d = 'none'; return }
      scene.current = new m.Scene3D(sceneEl.current, { select: s => setSel(s), aimAt: p => aimRef.current(p), live: d => canvasCallbacks.current.live(d), commit: (d, b) => canvasCallbacks.current.commit(D.normalize(d), b) })
      force(x => x + 1)
    }).catch(e => { console.warn('3D view', e); setNo3d(true) })
    return () => { dead = true; scene.current?.destroy() }
  }, [])
  useEffect(() => { scene.current?.update({ doc: viewDoc, sel, res, heat, scale, aim, tmode, show, live: liveOv }) })
  useEffect(() => { scene.current?.setView(cam) }, [cam, scene.current])
  useEffect(() => { requestAnimationFrame(() => { plan.current?.resize(); scene.current?.resize() }) }, [view])

  // Ready/idle flags for the headless screenshots.
  useEffect(() => {
    window.__planner = { plan: plan.current, scene: scene.current, doc: () => docRef.current, commit: d => commit(D.normalize(d)), undoDepth: () => hist.current.past.length, selected: () => sel, select: s => setSel(s) }   // headless UI tests
    window.__plannerReady = !!(scene.current || no3d)
    window.__plannerIdle = !busy && (validation.errors.length > 0 || doc.room.corners.length < 3 || !!res)
  })

  useEffect(() => { if (!sel || (sel.type !== 'projector' && sel.type !== 'sensor')) setAim(false) }, [sel])

  const requestedUnit = useRef('')
  // Setup and the physical plan select the same linked projector. No geometry is edited here.
  useEffect(() => {
    if (!EMBED) return
    const f = e => {
      if (e.origin !== location.origin || e.source !== parent || e.data?.polyorama !== 'planner') return
      if (e.data.unit && e.data.unit !== requestedUnit.current) { requestedUnit.current = e.data.unit; setFocusedUnit(e.data.unit); const p = docRef.current.projectors.find(p => p.unit === e.data.unit); setSel(p ? { type: 'projector', id: p.id } : null); if (!p) setMatching(true) }
    }
    addEventListener('message', f); return () => removeEventListener('message', f)
  }, [])
  useEffect(() => {
    if (!EMBED || sel?.type !== 'projector') return
    const p = doc.projectors.find(p => p.id === sel.id)
    if (p?.unit) { requestedUnit.current = p.unit; setFocusedUnit(p.unit); parent.postMessage({ polyorama: 'planner-selected', unit: p.unit }, location.origin) }
  }, [sel?.id, doc.projectors])
  useEffect(() => {
    if (!EMBED || !requestedUnit.current) return
    const p = doc.projectors.find(p => p.unit === requestedUnit.current)
    if (p && (sel?.type !== 'projector' || sel?.id !== p.id)) setSel({type:'projector',id:p.id})
  }, [doc.projectors.map(p => p.id + ':' + (p.unit || '')).join('|')])
  useEffect(() => { if (EMBED) parent.postMessage({polyorama:'planner-ready'},location.origin) }, [])
  // Keyboard shortcuts.
  useEffect(() => {
    const onKey = e => {
      const typing = /INPUT|SELECT|TEXTAREA/.test(document.activeElement?.tagName)
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'z') { e.preventDefault(); e.shiftKey ? redo() : undo(); return }
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'y') { e.preventDefault(); redo(); return }
      if (typing) return
      if (e.key === 'Escape') { if (models) { setModels(null); return } if (fileOpen) { setFileOpen(false); return } if (tool === 'draw') plan.current.cancelDraft(); setAim(false); setTool('select'); placingRef.current = ''; setPlacing(''); setSel(null) }
      else if (devSel && nudge(e)) e.preventDefault()
      else if ((e.key === 'Delete' || e.key === 'Backspace') && sel) { e.preventDefault(); deleteSel() }
      else if (e.key === 'd') setTool(tool === 'draw' ? 'select' : 'draw')
      else if (e.key === 'a' && sel && (sel.type === 'projector' || sel.type === 'sensor')) setAim(!aim)
      else if (e.key === 'f') plan.current.fit()
      else if (e.key === 'Enter' && tool === 'draw') plan.current.closeDraft()
    }
    addEventListener('keydown', onKey)
    return () => removeEventListener('keydown', onKey)
  })

  /** Device keys: arrows move 10 cm (Shift 1), PgUp/PgDn height ±5 cm, Q/E turn ±5°, W/S tilt ±5°. */
  const nudge = e => {
    const key = sel.type === 'projector' ? 'projectors' : 'sensors', step = e.shiftKey ? 1 : 10, a = e.shiftKey ? 1 : 5
    const fns = {
      ArrowLeft: x => { x.x -= step }, ArrowRight: x => { x.x += step }, ArrowUp: x => { x.y += step }, ArrowDown: x => { x.y -= step },
      PageUp: x => { x.height = Math.min(docRef.current.room.height, x.height + step / 2) }, PageDown: x => { x.height = Math.max(0, x.height - step / 2) },
      q: x => { x.yaw = ((x.yaw + a + 540) % 360) - 180 }, e: x => { x.yaw = ((x.yaw - a + 540) % 360) - 180 },
      w: x => { x.pitch = Math.min(90, x.pitch + a) }, s: x => { x.pitch = Math.max(-90, x.pitch - a) },
    }
    // Projector image: +/− zoom 10 % (Shift 2 %), Alt+arrows move the image 10 cm (Shift 1).
    if (sel.type === 'projector') {
      const zk = { '+': 1, '=': 1, '-': -1, '_': -1 }[e.key]
      const ad = e.altKey && { ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, 1], ArrowDown: [0, -1] }[e.key]
      if (zk || ad) {
        const o = zk ? zoomImage(docRef.current, sel.id, Math.pow(e.shiftKey ? 1.02 : 1.1, zk))
          : applyImage(docRef.current, sel.id, r => ({ target: { surface: r.surface, u: r.cu + ad[0] * step, v: r.cv + ad[1] * step, width: r.w }, mode: 'move' }))
        if (o.doc) commit(o.doc)
        return true
      }
    }
    const fn = fns[e.key.length === 1 ? e.key.toLowerCase() : e.key]
    if (!fn) return false
    const d = JSON.parse(JSON.stringify(docRef.current)), dv = d[key].find(x => x.id === sel.id)
    if (!dv) return false
    fn(dv); commit(D.normalize(d))
    return true
  }

  // Model picker / custom-model dialog (U7). target 'new' adds a device; an id changes its model.
  const openModels = useCallback((kind, target) => setModels({ kind, target }), [])
  const pickModel = m => {
    const { kind, target } = models, d0 = docRef.current
    let d = d0
    if (kind === 'projector' && m.custom && !d0.custom_models.some(x => x.id === m.id)) d = storeModel(d0, m)
    if (target === 'new') {
      const dv = newDevice(d, kind, m.id)
      d = D.normalize({ ...d, [kind === 'projector' ? 'projectors' : 'sensors']: [...d[kind === 'projector' ? 'projectors' : 'sensors'], dv] })
      commit(d, d0); setSel({ type: kind, id: dv.id }); setTab('devices')
    } else {
      const key = kind === 'projector' ? 'projectors' : 'sensors'
      commit(D.normalize({ ...d, [key]: d[key].map(x => (x.id === target ? { ...x, model: m.id } : x)) }), d0)
    }
    setModels(null)
  }
  /** Custom model saved: store it; from the picker also add the projector / switch its model. */
  const saveCustom = m => {
    const fp = models.forProjector, d0 = docRef.current
    let d = storeModel(d0, m)
    if (fp === 'new') {
      const dv = newDevice(d, 'projector', m.id)
      d = D.normalize({ ...d, projectors: [...d.projectors, dv] }); setSel({ type: 'projector', id: dv.id })
    } else if (fp) d = D.normalize({ ...d, projectors: d.projectors.map(x => (x.id === fp ? { ...x, model: m.id } : x)) })
    commit(d, d0); setModels(null)
  }

  const deleteSel = () => {
    const d = docRef.current, s = sel
    if (!s) return
    const drop = (key, id) => commit(D.normalize({ ...d, [key]: d[key].filter(x => x.id !== id) }))
    if (s.type === 'corner') commit(D.deleteCorner(d, s.i))
    else if (s.type === 'opening') drop('openings', s.id)
    else if (s.type === 'obstacle') drop('obstacles', s.id)
    else if (s.type === 'projector') drop('projectors', s.id)
    else if (s.type === 'sensor') drop('sensors', s.id)
    else return
    setSel(null)
  }

  // File menu.
  const loadDoc = (d, replace = true) => { if (replace) plan.current.fitted = false; commit(d); setSel(null); scene.current && (scene.current.framed = false) }
  const onExample = v => { if (!v) return; if (docRef.current.room.corners.length >= 3 && !confirm(t('confirm_replace'))) return; loadDoc(v === 'empty' ? D.emptyDoc() : D.example(v)); setTab(v === 'empty' ? 'room' : 'results') }
  const onExport = () => download(`${(doc.name || 'room').replace(/[^\w.-]+/g, '_')}.room3d.json`, JSON.stringify(D.strip(doc), null, 2))
  const onImport = async () => {
    const txt = await pickFile()
    if (!txt) return
    try { const j = JSON.parse(txt); if (j.format !== D.FORMAT) throw new Error('format'); loadDoc(D.normalize(j)) } catch (e) { alert(t('import_bad')) }
  }
  const onShare = async () => {
    const url = location.origin + location.pathname + '#' + await D.encodeShare(doc)
    try { await navigator.clipboard.writeText(url); alert(t('share_copied')) } catch (e) { prompt(t('share_copy'), url) }
  }
  const toggleLang = async () => { const l = lang === 'ro' ? 'en' : 'ro'; await setLang(l); setL(l) }

  const hasRoom = doc.room.corners.length >= 3
  const devSel = sel && (sel.type === 'projector' || sel.type === 'sensor')
  const hintKey = tool === 'draw' ? 'draw_hint' : aim ? 'hint_aim' : tool !== 'select' ? 'hint_place' : devSel ? 'hint_device' : 'hint_select'
  const showHint = hasRoom && (hints || tool === 'draw' || aim || tool !== 'select')
  const toolBtn = (id, icon) => html`<${Btn} kind="tb" on=${tool === id && !aim} title=${t('tool_' + id)} onClick=${() => { setAim(false); setTool(tool === id ? 'select' : id) }}>${icon}<span>${t('tool_' + id)}</span><//>`
  const nWarn = useMemo(() => groupWarnings([...validation.warnings, ...(res?.warnings || [])]).length, [res, validation])
  const startCards = !hasRoom && tool !== 'draw' && html`<div class="start">
    <h2>${t('start_big')}</h2>
    <div class="scards">
      <button type="button" onClick=${() => { loadDoc(D.withRoom(D.emptyDoc(), D.rectRoom(500, 400), 250)); setTab('devices') }}><i class="sh-rect"></i><b>${t('rect')}</b><span>5 × 4 m</span></button>
      <button type="button" onClick=${() => { loadDoc(D.withRoom(D.emptyDoc(), D.lRoom(600, 500), 250)); setTab('devices') }}><i class="sh-l"></i><b>${t('lshape')}</b><span>6 × 5 m</span></button>
      <button type="button" onClick=${() => { setView(v => (v === '3d' ? 'plan' : v)); setTab('room'); setTool('draw') }}><i class="sh-draw"></i><b>${t('draw_own')}</b><span>${t('draw_own_tip')}</span></button>
      <button type="button" onClick=${() => onExample('rig')}><i class="sh-ex"></i><b>${t('ex_open')}</b><span>${t('ex_rig')}</span></button>
    </div>
    <p class="dim small">${t('start_tip')}</p>
  </div>`
  const editModel = models?.kind === 'edit' ? doc.custom_models.find(m => m.id === models.target) : null
  const curModel = models && models.target !== 'new' && (models.kind === 'projector' || models.kind === 'sensor')
    ? doc[models.kind === 'projector' ? 'projectors' : 'sensors'].find(x => x.id === models.target)?.model : null
  const fileItem = (label, fn) => html`<button type="button" onClick=${() => { setFileOpen(false); fn() }}>${label}</button>`

  return html`<div class=${'app view-' + view + (panelOff ? ' nopanel' : '')}>
    <header class="top">
      ${!EMBED && html`<a class="back" href="../index.html#/room/plan" title="Polyorama">‹ ${t('back')}</a>
      <h1>${t('title')}${doc.name ? html` <span class="dim">· ${doc.name}</span>` : ''}</h1>`}
      <${SyncChip} />
      <div class="acts">
        ${identityRoom && (doc.projectors.some(p => !p.unit) || (identityRoom.projectors || []).some(u => !doc.projectors.some(p => p.unit === u.unit_id))) && html`<${Btn} kind="sm" onClick=${openMatching}>${t('match_title')}<//>`}
        ${onUnitOk && hasRoom && html`<${Btn} kind="pri sm" title=${t('apply_tip_short')} onClick=${openApply}>${t('apply_walls_btn')}<//>`}
        <${Btn} kind="ic" title=${t('undo') + ' (Ctrl+Z)'} disabled=${!hist.current.past.length} onClick=${undo}>↶<//>
        <${Btn} kind="ic" title=${t('redo') + ' (Ctrl+Y)'} disabled=${!hist.current.future.length} onClick=${redo}>↷<//>
        <div class="menu">
          <${Btn} kind="sm" on=${fileOpen} onClick=${() => setFileOpen(!fileOpen)}>${t('file')} ▾<//>
          ${fileOpen && html`<div class="menu-bg" onClick=${() => setFileOpen(false)}></div><div class="menu-list">
            ${fileItem(t('ex_empty'), () => onExample('empty'))}
            <hr/><span class="mh">${t('examples')}</span>
            ${D.EXAMPLES.map(x => fileItem(t('ex_' + x), () => onExample(x)))}
            <hr/>
            ${fileItem('🔗 ' + t('share'), onShare)}
            ${fileItem('⤓ ' + t('export'), onExport)}
            ${fileItem('⤒ ' + t('import'), onImport)}
            <hr/><span class="mh">${t('my_room')}</span>
            ${onUnitOk ? html`${fileItem(t('open_my_room'), openMyRoom)}${fileItem(t('apply_menu'), openApply)}` : html`<span class="mh" style="text-transform:none;letter-spacing:0">${t('not_on_unit')}</span>`}
          </div>`}
        </div>
        ${!EMBED && html`<${Btn} kind="ic" title="EN / RO" onClick=${toggleLang}>${t('lang')}<//>`}
        <${Btn} kind="sm paneltoggle" on=${!panelOff} title=${t(panelOff ? 'panel_show' : 'panel_hide')} onClick=${togglePanel}>${panelOff ? '⇤ ' + t('panel') : t('panel') + ' ⇥'}<//>
      </div>
    </header>
    <div class="views">
      <div class="vswitch"><${Seg} small value=${view} onChange=${setView} options=${[['plan', t('view_plan')], ['3d', t('view_3d')], ['split', t('view_split')]]} />
        ${hasRoom && html`<${Btn} kind="sm" on=${advOn} title=${t('show_advanced_tip')} onClick=${toggleAdv}>${t('show_advanced')}<//>`}
        ${hasRoom && html`<${ShowMenu} show=${show} setShow=${setShow} open=${showOpen} setOpen=${setShowOpen} doc=${doc} />`}
        ${hasRoom && show.overlaps && liveOv && (liveOv.kinect.length + liveOv.image.length > 0) && html`<button type="button" class="ovpill" title=${t('ov_pill_tip')}
          onClick=${() => { const o = liveOv.kinect[0] || liveOv.image[0]; const typ = liveOv.kinect[0] ? 'sensor' : 'projector'; setSel({ type: typ, id: o.ids[0] }) }}>
          ${liveOv.kinect.length ? html`<b class="k">${t('ov_pill_k', { n: liveOv.kinect.length })}</b>` : ''}${liveOv.kinect.length && liveOv.image.length ? ' · ' : ''}${liveOv.image.length ? html`<b class="i">${t('ov_pill_i', { n: liveOv.image.length })}</b>` : ''}
        </button>`}
      </div>
      <section class="pane plan">
        <canvas ref=${planEl}></canvas>
        ${hasRoom && html`<div class="planlegend" aria-label=${t('legend')}>
          <span><i class="lg lg-proj"></i>${t('leg_projector')}</span>
          <span><i class="lg lg-cov"></i>${t('leg_coverage')}</span>
          <span><i class="lg lg-wall"></i>${t('leg_wall')}</span>
          <span><i class="lg lg-door"></i>${t('leg_door')}</span>
          ${advOn && html`<span><i class="lg lg-ovk"></i>${t('leg_ov_kinect')}</span><span><i class="lg lg-ovi"></i>${t('leg_ov_image')}</span>`}
        </div>`}
        ${hasRoom || tool === 'draw' ? html`<div class="tools">
          ${hasRoom && html`<${Btn} kind="tb" on=${editRoom} title=${t('plan_edit_room_tip')} onClick=${toggleEdit}>✎<span>${t('plan_edit_room')}</span><//>`}
          <span class="tg">${toolBtn('select', '↖')}</span>
          ${(editRoom || !hasRoom) && html`<span class="tg">${toolBtn('draw', '✎')}</span>`}
          ${(editRoom || !hasRoom) && hasRoom && html`<span class="tg"><em>${t('grp_walls')}</em>${toolBtn('door', '🚪')}${toolBtn('window', '▭')}${toolBtn('passage', '⇢')}${toolBtn('zone', '⊘')}</span>
          <span class="tg"><em>${t('grp_floor')}</em>${toolBtn('pillar', '■')}${toolBtn('beam', '═')}${toolBtn('furniture', '▬')}${toolBtn('person', '☺')}</span>`}
          <span class="tg">
            ${devSel && html`<${Btn} kind="tb" on=${aim} title=${t('tool_aim') + ' (A)'} onClick=${() => setAim(!aim)}>⌖<span>${t('tool_aim')}</span><//>`}
            <${Btn} kind="tb" on=${snap} title=${t('snap_tip')} onClick=${() => setSnap(!snap)}>#<span>${t('snap')}</span><//>
            <${Btn} kind="tb" title=${t('fit') + ' (F)'} onClick=${() => plan.current.fit()}>⤢<span>${t('fit')}</span><//>
          </span>
        </div>` : ''}
        ${tool === 'draw' && html`<form class="drawbar" onSubmit=${e => { e.preventDefault(); const v = parseFloat(lenRef.current.value); if (v > 0 && plan.current.draftLength(v)) lenRef.current.value = '' }}>
          <span class="dim">${t('draw_corners', { n: draftN })}</span>
          <input ref=${lenRef} type="number" inputmode="decimal" placeholder=${t('draw_len') + ' (cm)'} />
          <${Btn} kind="pri sm" disabled=${draftN < 3} onClick=${() => plan.current.closeDraft()}>${t('draw_close')}<//>
          <${Btn} kind="sm" onClick=${() => { plan.current.cancelDraft(); setTool('select') }}>${t('draw_cancel')}<//>
        </form>`}
        ${placing && html`<div class="hint" role="status">${t('match_place')} <${Btn} kind="sm" onClick=${() => { placingRef.current = ''; setPlacing(''); setTool('select') }}>${t('cancel')}<//></div>`}
        ${showHint && !placing && html`<div class="hint">${t(hintKey)}${tool === 'select' && !aim && html` <button class="lnk" onClick=${() => { setHints(false); store.set(HINT_KEY, 'off') }}>${t('dismiss')}</button>`}</div>`}
        ${startCards}
      </section>
      <section class="pane three">
        <div class="scene" ref=${sceneEl}></div>
        ${no3d ? html`<div class="no3d">${t('no_webgl')}</div>` : hasRoom && html`<div class="tools t3">
          <${Seg} small value=${cam} onChange=${v => { setCam(v); scene.current?.setView(v) }} options=${[['orbit', t('cam_orbit')], ['top', t('cam_top')], ['viewer', t('cam_viewer')]]} />
          ${devSel && html`<${Seg} small value=${tmode} onChange=${setTmode} options=${[['translate', '✥ ' + t('gizmo_move')], ['rotate', '⟳ ' + t('gizmo_rotate')]]} />`}
          ${devSel && html`<${Btn} kind="tb" on=${aim} onClick=${() => setAim(!aim)}>⌖<span>${t('tool_aim')}</span><//>`}
        </div>`}
        ${!no3d && hasRoom && html`<div class="hint3">${devSel ? (tmode === 'rotate' ? t('hint3_rotate') : t('hint3_move')) : cam === 'viewer' ? t('hint3_viewer') : t('hint3_orbit')}</div>`}
        ${!no3d && !hasRoom && view === '3d' && startCards}
      </section>
    </div>
    <aside class="panel">
      <nav class="tabs"><${Seg} value=${tab} onChange=${setTab} options=${[['room', t('tab_room')], ['devices', t('tab_devices')], ['results', html`${t('tab_results')}${nWarn ? html` <b class="wcount">${nWarn} ⚠</b>` : ''}`]]} /></nav>

      <div class="scroll">
        <${MatchingPanel} activeUnit=${focusedUnit} doc=${doc} room=${identityRoom} commit=${commit} sel=${sel} setSel=${setSel} place=${placeUnit} open=${matching} setOpen=${setMatching} disabled=${sync.state === 'conflict'} stale=${identityStale}/>
        <${SelectionPanel} identities=${identityRoom?.projectors || []} differ=${differ} follow=${unit => { const x = differ?.diff.filter(d => d.unit === unit); if (x?.length) { commit(differ.mod.followWalls(docRef.current, differ.room, x)); checkWalls() } }} openMatching=${openMatching} doc=${doc} sel=${sel} setSel=${setSel} commit=${commit} live=${live} aim=${aim} setAim=${setAim} res=${res} openModels=${openModels} />
        ${tab === 'room' && html`<${RoomPanel} doc=${doc} commit=${commit} tool=${tool} setTool=${setTool} plan=${plan.current} />`}
        ${tab === 'devices' && html`<${DevicesPanel} identities=${identityRoom?.projectors || []} doc=${doc} commit=${commit} sel=${sel} setSel=${setSel} openModels=${openModels} show=${show} setShow=${setShow} live=${liveOv} />`}
        ${tab === 'results' && html`<${ResultsPanel} doc=${viewDoc} res=${viewRes} busy=${busy} validation=${viewValidation} heat=${heat} setHeat=${setHeat} scale=${scale} setSel=${setSel} commit=${canvasCommit} />`}
      </div>
    </aside>
    ${models && (models.kind === 'projector' || models.kind === 'sensor') && html`<${ModelPicker} kind=${models.kind} doc=${doc} current=${curModel}
      title=${models.target === 'new' ? null : t('change_model')}
      onPick=${pickModel} onCustom=${() => setModels({ ...models, kind: 'custom', forProjector: models.target })} onClose=${() => setModels(null)} />`}
    ${link?.open && html`<${link.mod.ApplyDialog} doc=${doc} commit=${commit} sync=${sync} onClose=${() => setLink(null)} />`}
    ${models && (models.kind === 'custom' || models.kind === 'edit') && html`<${CustomModelDialog} model=${editModel}
      onSave=${saveCustom} onClose=${() => setModels(null)} />`}
  </div>`
}

/** Where the plan stands with the projectors (sync.js), next to the title. */
function SyncChip() {
  const s = sync.state
  if (s === 'local') return null
  const label = { saved: t('sync_saved'), saving: t('sync_saving'), draft: t('sync_draft'), offline: t('sync_offline'), conflict: t('sync_conflict'), signin: t('sync_signin'), error: t('sync_error') }[s]
  const tip = { draft: t('sync_draft_tip'), offline: t('sync_offline_tip'), error: sync.error, signin: t('sync_signin_tip') }[s] || ''
  return html`<span class=${'syncchip ' + s} title=${tip} role="status"><i></i>${label}</span>`
}

const init = await initialDoc()
if (location.hash.startsWith('#d=') || location.hash.startsWith('#j=') || params.has('example') || params.has('reset')) history.replaceState(null, '', location.pathname)
const urlLang = new URLSearchParams(location.search).get('lang')
if (EMBED && (urlLang === 'en' || urlLang === 'ro') && urlLang !== getLang()) await setLang(urlLang)
if (EMBED) document.documentElement.classList.add('embed')
document.documentElement.lang = getLang()
render(html`<${App} init=${init} />`, document.getElementById('app'))
