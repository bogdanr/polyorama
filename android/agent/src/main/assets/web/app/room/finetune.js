import { html, useState, useEffect, useRef, useCallback } from '../../vendor/preact-htm.js'
import { api, post, postTo } from '../core/api.js'
import { Switch } from '../core/controls.js'
import { t } from '../core/i18n.js'
import { Seg, accentVar } from '../core/ui.js'

// ---- Room, Advanced (room plan v8/v9): the real building on each projector's picture ----------------
//
// One projector at a time. "Objects" (window, beam, pillar…) sit on its upright picture; each face
// shows the picture, dark, dimmed or an outline. "Fine-tune" drags the picture's corners (or a grid
// of points) on the panel while every wall shows the alignment grid (POST /api/room/setup align=1).
// Every change is one POST /api/room op, saved at once; a drag sends at most one request at a time
// (the last position always lands). Easy and Advanced edit the same room: nothing is lost either way.

export const SHAPES = ['surface', 'box']
export const MORE_ROLES = ['dim', 'outline']
/** Points per face the editors offer, as cells per side: 4, 9, 16, 25, 49 points (core Grid.DENSITIES). */
export const DENSITIES = [[1, 4], [2, 9], [3, 16], [4, 25], [6, 49]]
/** Where the upright picture's corners land on the panel (core Warp.defaultCorners). */
export const defaultCorners = rot => rot === 90 ? [[1, 0], [1, 1], [0, 1], [0, 0]] : rot === 270 ? [[0, 1], [0, 0], [1, 0], [1, 1]] : [[0, 0], [1, 0], [1, 1], [0, 1]]
export const bbox = pts => { const xs = pts.map(p => p[0]), ys = pts.map(p => p[1]); const x = Math.min(...xs), y = Math.min(...ys); return { x, y, w: Math.max(...xs) - x, h: Math.max(...ys) - y } }
export const poly = (pts, s = 1000) => pts.map(p => `${(p[0] * s).toFixed(1)},${(p[1] * s).toFixed(1)}`).join(' ')
export const near = (a, b) => a.length === b.length && a.every((p, i) => Math.abs(p[0] - b[i][0]) < 2e-3 && Math.abs(p[1] - b[i][1]) < 2e-3)
/** A preview outline from corners alone (TL, TR, BR, BL); the server's outline has the bends. */
export const quadOutline = (q, oval) => {
  if (!oval) return q
  const at = (a, b) => [0, 1].map(k => (1 - a) * (1 - b) * q[0][k] + a * (1 - b) * q[1][k] + a * b * q[2][k] + (1 - a) * b * q[3][k])
  return Array.from({ length: 48 }, (_, i) => { const t = 2 * Math.PI * i / 48; return at(0.5 + 0.5 * Math.cos(t), 0.5 + 0.5 * Math.sin(t)) })
}

export function useLiveSend(setRoom, toast, room, before) {
  const latest = useRef(room)
  latest.current = room
  const inflight = useRef(false), pending = useRef(null)
  const send = useCallback(async args => {
    if (!inflight.current) before?.(latest.current, args)
    if (inflight.current) { pending.current = args; return }
    inflight.current = true
    try {
      const r = await post('/api/room', { ...args, rev: latest.current?.rev })
      if (r?.error) { toast(r.error, true); if (r.projectors) { latest.current = r; setRoom(r) }; pending.current = null } else { latest.current = r; setRoom(r) }
    } catch (e) { toast(e.message, true) }
    inflight.current = false
    const p = pending.current
    if (p) { pending.current = null; send(p) }
  }, [])
  return send
}

export function Advanced({ room, setRoom, toast, sel, setSel, grid, setGrid }) {
  // Undo goes back one change (a drag is one, however many steps it sent); "Back to how it was" to
  // the room as this page found it. Both are ordinary edits, so another page's change is never lost
  // unseen: only a room still as this page left it is put back.
  const [undo, setUndo] = useState([])
  const first = useRef(null), last = useRef({ at: 0, key: '' })
  if (!first.current && room?.encoded) first.current = room.encoded
  const strip = e => (e || '').split('\n').filter(l => !l.startsWith('rev ')).join('\n')
  const before = (r, args) => {
    setGrid?.(true)
    const key = [args.op, args.unit, args.id, args.face, args.index, args.a, args.b].join('.'), now = Date.now()
    // A shape's drag saves every step; a corner's saves once, when it is let go.
    const same = /^(feature_|grid_)/.test(args.op) && key === last.current.key && now - last.current.at < 1500
    last.current = { at: now, key }
    if (!same && args.op !== 'restore' && r?.encoded) setUndo(u => [...u.slice(-29), r.encoded])
  }
  const send = useLiveSend(setRoom, toast, room, before)
  const goBack = () => { const e = undo[undo.length - 1]; if (!e) return; setUndo(undo.slice(0, -1)); last.current.key = ''; send({ op: 'restore', room: e }) }
  const changed = first.current && strip(first.current) !== strip(room.encoded)
  const asItWas = () => { setUndo(u => [...u, room.encoded]); send({ op: 'restore', room: first.current }) }
  const projs = [...room.projectors].sort((a, b) => (a.number ?? 99) - (b.number ?? 99))
  const p = projs.find(x => x.unit_id === sel) || projs[0]
  const [tab, setTab] = useState('tune')
  const [pick, setPick] = useState(null)   // { id, face }
  const [hist, setHist] = useState(null)
  useEffect(() => { if (p && p.unit_id !== sel) setSel(p.unit_id) }, [p?.unit_id])
  if (!p) return null
  const adv = room.advanced || { features: [], calibs: [], faces_on: {} }
  const name = x => x.name || `${t('web_unit')} ${x.number}`
  const showHistory = () => api('/api/room/history').then(h => setHist(h.entries || [])).catch(e => toast(e.message, true))

  return html`<div class="adv">
    <div class="advpick">${projs.map(x => html`<button class=${'chip' + (x.unit_id === p.unit_id ? ' on' : '')}
      style=${'--c:' + accentVar((x.number ?? 1) - 1)} onClick=${() => { setSel(x.unit_id); setPick(null) }}>
      <b>${x.number}</b> ${name(x)} <${AlignBadge} a=${x.alignment} /></button>`)}</div>
    <${Seg} value=${tab} onChange=${v => { setTab(v); setPick(null) }} options=${[['tune', t('adv_tune')], ['objects', t('adv_add')]]} />
    ${tab === 'objects'
      ? html`<${AdvObjects} key=${p.unit_id} room=${room} adv=${adv} p=${p} send=${send} pick=${pick} setPick=${setPick} />`
      : html`<${AdvTune} adv=${adv} p=${p} send=${send} started=${() => setGrid?.(true)} />`}
    <div class="row advfoot">
      <button class="btn small" disabled=${!undo.length} onClick=${goBack}>${t('room_undo')}</button>
      <button class="btn small" disabled=${!changed} onClick=${asItWas}>${t('adv_as_it_was')}</button>
      <button class=${'btn small' + (grid ? ' on' : '')} aria-pressed=${!!grid} onClick=${() => setGrid?.(!grid)}>${t(grid ? 'setup_stop_grid' : 'setup_show_grid')}</button>
      <button class="btn small" onClick=${showHistory}>${t('adv_history')}</button>
      <button class="btn small danger" disabled=${!adv.features.length && !adv.calibs.length}
        onClick=${() => confirm(t('adv_clear_confirm')) && (send({ op: 'advanced_clear' }), setPick(null))}>${t('adv_clear')}</button>
    </div>
    ${hist && html`<div class="advhist">
      ${!hist.length && html`<div class="muted">${t('adv_history_empty')}</div>`}
      ${hist.map(e => html`<div class="histrow"><span><b>${new Date(e.time).toLocaleTimeString()}</b>
        <span class="muted"> · ${e.projectors} · ${e.summary || t('adv_st_easy')}${e.label ? ' · ' + e.label : ''}</span></span>
        <button class="btn small" onClick=${() => { send({ op: 'history', id: e.id }); setHist(null); setPick(null) }}>${t('adv_restore')}</button></div>`)}
    </div>`}
  </div>`
}

export const AlignBadge = ({ a }) => !a || a === 'easy' ? null : html`<span class=${'abadge ' + a}>${t('adv_st_' + a)}</span>`

/**
 * The projector's upright picture with the shapes on it. Drags never build on the server's answers:
 * a drag keeps the shape as it was when grabbed and previews from that, so it stays under the finger;
 * after release the preview holds until the server agrees (or 2 s pass).
 */
export function AdvObjects({ room, adv, p, send, pick, setPick }) {
  const ref = useRef(null)
  const [drag, setDrag] = useState(null)   // { kind: 'move'|'pt'|'grid', id, face?, i?, start, pts0, pts, gp?, moved }
  const [ghost, setGhost] = useState(null) // { id, pts }
  const [gdot, setGdot] = useState(null)   // { id, face, i, gp }: a released grid point until the server agrees
  const pic = p.picture
  const U = ([x, y]) => [x / pic.w, y / pic.h]
  const mine = adv.features.filter(f => f.anchor === p.unit_id)
  // Others' faces that fall on this picture (another projector's shape overlapping): shown faint.
  const foreign = (adv.faces_on?.[p.unit_id] || []).filter(x => !mine.some(f => x.face.startsWith(f.id + '.')))
  const units = e => { const r = ref.current.getBoundingClientRect(); return [(e.clientX - r.left) / r.width * pic.w, (e.clientY - r.top) / r.height * pic.h] }

  useEffect(() => {
    if (!ghost) return
    const f = adv.features.find(x => x.id === ghost.id)
    if (!f || near(f.pts, ghost.pts)) { setGhost(null); return }
    const tm = setTimeout(() => setGhost(null), 2000)
    return () => clearTimeout(tm)
  }, [adv, ghost])
  useEffect(() => {
    if (!gdot) return
    const g = adv.features.find(x => x.id === gdot.id)?.faces.find(x => x.name === gdot.face)?.grid?.[gdot.i]
    if (!g || near([g], [gdot.gp])) { setGdot(null); return }
    const tm = setTimeout(() => setGdot(null), 2000)
    return () => clearTimeout(tm)
  }, [adv, gdot])

  const ptsOf = f => drag && drag.id === f.id && drag.kind !== 'grid' ? drag.pts : ghost && ghost.id === f.id ? ghost.pts : f.pts
  const live = f => ptsOf(f) === f.pts
  const outlineOf = (f, x) => {
    if (live(f)) return x.outline
    const pts = ptsOf(f)
    if (drag?.kind === 'move' && drag.id === f.id || ghost?.id === f.id && ghost.move) {
      const d = [pts[0][0] - f.pts[0][0], pts[0][1] - f.pts[0][1]] // a pure move: the exact outline, shifted
      return x.outline.map(q => [q[0] + d[0], q[1] + d[1]])
    }
    return quadOutline(x.idx.map(i => pts[i]), f.oval)
  }

  const down = (e, d) => {
    e.preventDefault(); e.stopPropagation()
    e.currentTarget.setPointerCapture(e.pointerId)
    const f = adv.features.find(x => x.id === d.id)
    if (!f) return
    // A grid point starts where it is drawn now (never undefined: the dot renders from it).
    const gp = d.kind === 'grid' ? (f.faces.find(x => x.name === d.face)?.grid?.[d.i] || units(e)) : undefined
    setDrag({ ...d, start: units(e), pts0: f.pts, pts: f.pts, gp, gp0: gp, moved: false })
  }
  const opFor = d => {
    const f3 = v => v.toFixed(3)
    if (d.kind === 'move') { const b = bbox(d.pts); return { op: 'feature_place', id: d.id, x: f3(b.x), y: f3(b.y) } }
    if (d.kind === 'pt') return { op: 'feature_point', id: d.id, index: d.i, x: f3(d.pts[d.i][0]), y: f3(d.pts[d.i][1]) }
    if (d.kind === 'edge') { const [a, b] = d.e; return { op: 'feature_edge', id: d.id, a, b, ax: f3(d.pts[a][0]), ay: f3(d.pts[a][1]), bx: f3(d.pts[b][0]), by: f3(d.pts[b][1]) } }
    return { op: 'grid_point', id: d.id, face: d.face, index: d.i, x: f3(d.gp[0]), y: f3(d.gp[1]) }
  }
  const move = e => {
    if (!drag) return
    const q = units(e), dx = q[0] - drag.start[0], dy = q[1] - drag.start[1]
    const moved = drag.moved || Math.hypot(dx / pic.w, dy / pic.h) * 300 > 4
    if (!moved) return
    let next
    if (drag.kind === 'move') next = { ...drag, moved, pts: drag.pts0.map(([x, y]) => [x + dx, y + dy]) }
    else if (drag.kind === 'pt') next = { ...drag, moved, pts: drag.pts0.map((p0, i) => i === drag.i ? q : p0) }
    else if (drag.kind === 'edge') next = { ...drag, moved, pts: drag.pts0.map(([x, y], i) => drag.e.includes(i) ? [x + dx, y + dy] : [x, y]) }
    else next = { ...drag, moved, gp: [drag.gp0[0] + dx, drag.gp0[1] + dy] }
    setDrag(next)
    send(opFor(next))
  }
  const up = () => {
    if (!drag) return
    if (drag.moved) {
      send(opFor(drag))
      if (drag.kind !== 'grid') setGhost({ id: drag.id, pts: drag.pts, move: drag.kind === 'move' })
      else setGdot({ id: drag.id, face: drag.face, i: drag.i, gp: drag.gp })
    } else if (drag.kind === 'move') setPick({ id: drag.id, face: drag.face })
    setDrag(null)
  }

  const add = shape => send({ op: 'feature_add', shape, unit: p.unit_id })
  // Select what was just added: the newest feature on this projector.
  const count = useRef(mine.length)
  useEffect(() => {
    if (mine.length > count.current) { const f = mine[mine.length - 1]; setPick({ id: f.id, face: f.faces[f.faces.length > 1 ? 1 : 0].name }) }
    count.current = mine.length
  }, [mine.length])

  const selF = pick && mine.find(f => f.id === pick.id)
  const selFace = selF && (selF.faces.find(x => x.name === pick.face) || selF.faces[0])
  const handles = selF ? ptsOf(selF) : []
  // Edges of the selected shape (a box: 6 outline + 3 from the near corner): drag one to move
  // both its points together; shared corners carry the neighbouring faces along.
  const edges = selF ? (selF.edges || []) : []
  const edgeOn = e => drag?.kind === 'edge' && drag.e[0] === e[0] && drag.e[1] === e[1]
  const gridDots = selF && selFace && selFace.n > 1 && live(selF)
    ? selFace.grid.map((g, i) => ({
      g: drag?.kind === 'grid' && drag.id === selF.id && drag.face === selFace.name && drag.i === i ? drag.gp
        : gdot && gdot.id === selF.id && gdot.face === selFace.name && gdot.i === i ? gdot.gp : g, i }))
      .filter(({ i }) => { const c = i % (selFace.n + 1), r = Math.floor(i / (selFace.n + 1)); return !((c === 0 || c === selFace.n) && (r === 0 || r === selFace.n)) })
    : []
  const dot = (q, cls, onDown) => { const u = U(q); return html`<i class=${cls} style=${`left:${u[0] * 100}%;top:${u[1] * 100}%`} onPointerDown=${onDown} />` }

  return html`<div style=${`--c:${accentVar((p.number ?? 1) - 1)}`}>
    <div class="advkinds">${SHAPES.map(s => html`<button class="btn" onClick=${() => add(s)}>
      <span class=${'kicon k-' + s} />+ ${t('adv_add_' + s)}</button>`)}</div>
    <div class="advpic" ref=${ref} style=${`aspect-ratio:${pic.w}/${pic.h}`}
      onPointerMove=${move} onPointerUp=${up} onPointerCancel=${() => setDrag(null)} onPointerDown=${() => setPick(null)}>
      <svg viewBox="0 0 1000 1000" preserveAspectRatio="none">
        ${[1, 2, 3].map(i => html`<line class="g" x1=${i * 250} y1="0" x2=${i * 250} y2="1000" /><line class="g" x1="0" y1=${i * 250} x2="1000" y2=${i * 250} />`)}
        ${foreign.map(x => html`<polygon class=${'face foreign r-' + x.role} points=${poly(x.uv)} />`)}
        ${mine.map(f => f.faces.map(x => html`<polygon
          class=${'face r-' + x.role + (selF?.id === f.id ? ' mine' : '') + (selF?.id === f.id && selFace?.name === x.name ? ' sel' : '')}
          points=${poly(outlineOf(f, x).map(U))} onPointerDown=${e => down(e, { kind: 'move', id: f.id, face: x.name })} />`))}
        ${edges.map(e => { const a = U(handles[e[0]]), b = U(handles[e[1]]); return html`<g class=${'edge' + (edgeOn(e) ? ' on' : '')}
          onPointerDown=${ev => down(ev, { kind: 'edge', id: selF.id, e })}>
          <line class="eline" x1=${a[0] * 1000} y1=${a[1] * 1000} x2=${b[0] * 1000} y2=${b[1] * 1000} />
          <line class="ehit" x1=${a[0] * 1000} y1=${a[1] * 1000} x2=${b[0] * 1000} y2=${b[1] * 1000} /></g>` })}
      </svg>
      ${!gridDots.length && edges.map(e => { const a = handles[e[0]], b = handles[e[1]]
        return dot([(a[0] + b[0]) / 2, (a[1] + b[1]) / 2], 'edot' + (edgeOn(e) ? ' on' : ''), ev => down(ev, { kind: 'edge', id: selF.id, e })) })}
      ${handles.map((q, i) => dot(q, 'handle' + (drag?.kind === 'pt' && drag.i === i ? ' on' : ''), e => down(e, { kind: 'pt', id: selF.id, i })))}
      ${gridDots.map(({ g, i }) => dot(g, 'gdot' + (drag?.kind === 'grid' && drag.i === i ? ' on' : ''), e => down(e, { kind: 'grid', id: selF.id, face: selFace.name, i })))}
      ${!mine.length && !foreign.length && html`<div class="advempty muted">${t('adv_none')}</div>`}
    </div>
    <div class="muted small">${t('adv_drag_hint')}</div>
    ${selF && selFace && html`<${AdvFace} f=${selF} face=${selFace} send=${send} setFace=${n => setPick({ id: selF.id, face: n })}
      remove=${() => { send({ op: 'feature_remove', id: selF.id }); setPick(null) }} />`}
  </div>`
}

/** The selected shape: which face, its light, its points, round, name. */
export function AdvFace({ f, face, send, setFace, remove }) {
  const [more, setMore] = useState(MORE_ROLES.includes(face.role))
  const [label, setLabel] = useState(f.label || '')
  useEffect(() => setLabel(f.label || ''), [f.id, f.label])
  const role = r => send({ op: 'face_role', id: f.id, face: face.name, role: r })
  return html`<div class="roomsel advface">
    <div class="row advfacehead">
      <b>${t('adv_s_' + f.shape)}</b>
      <input class="advlabel" placeholder=${t('adv_label_ph')} value=${label} maxlength="24"
        onInput=${e => setLabel(e.target.value)} onBlur=${() => label !== (f.label || '') && send({ op: 'feature_label', id: f.id, label })} />
      <button class="btn small danger" onClick=${remove}>${t('adv_remove')}</button>
    </div>
    ${f.faces.length > 1 && html`<${Seg} small value=${face.name} onChange=${setFace} options=${f.faces.map(x => [x.name, t('adv_f_' + x.name)])} />`}
    <div class="row advlight">
      <span>${t('adv_light')}</span>
      <${Switch} on=${face.role !== 'black'} onChange=${on => role(on ? 'continue' : 'black')} />
      <button class="btn small link" onClick=${() => setMore(!more)}>${t('adv_more')} ${more ? '▴' : '▾'}</button>
    </div>
    ${more && html`<div class="seg small">${['continue', 'black', ...MORE_ROLES].map(r => html`<button class=${face.role === r ? 'on' : ''}
      title=${r === 'black' ? t('adv_r_black_hint') : ''} onClick=${() => role(r)}>${t('adv_r_' + r)}</button>`)}</div>`}
    <div class="row advpoints">
      <span title=${t('adv_points_hint')}>${t('adv_points')}</span>
      <${Seg} small value=${String(face.n)} onChange=${v => send({ op: 'face_grid', id: f.id, face: face.name, n: v })}
        options=${DENSITIES.map(([n, pts]) => [String(n), String(pts)])} />
      ${f.shape === 'surface' && html`<label class="advoval"><input type="checkbox" checked=${f.oval}
        onChange=${e => send({ op: 'feature_oval', id: f.id, on: e.target.checked ? '1' : '0' })} /> ${t('adv_oval')}</label>`}
    </div>
  </div>`
}

/**
 * One coordinate of a dragged corner, { v, pull }, moved by d (core EdgeAxis, the phone's too). The panel's
 * edge holds it: past the edge there is no light, and going there takes a pull of PULL beyond it.
 */
export const PULL = 0.06
export const edge = ({ v, pull }, d) => {
  const out = v === 0 ? -d : d
  if ((v === 0 || v === 1) && out > 0) {
    pull += out
    return pull <= PULL ? { v, pull } : { v: v === 0 ? PULL - pull : 1 + pull - PULL, pull: 0 }
  }
  const to = v + d, inside = v >= 0 && v <= 1
  if (inside && v > 0 && to <= 0) return { v: 0, pull: Math.min(-to, PULL / 2) }
  if (inside && v < 1 && to >= 1) return { v: 1, pull: Math.min(to - 1, PULL / 2) }
  return { v: Math.max(-0.5, Math.min(1.5, to)), pull: 0 }
}

/** One arrow step, in panel widths (about two pixels of a 1920-wide panel; vertical steps are as long). */
const STEP = 0.001

/** The whole picture's 4 corners on the panel (pin order TL, TR, BL, BR), dragged or nudged with the arrows beside each. */
export function AdvTune({ adv, p, send, started }) {
  const ref = useRef(null)
  const [drag, setDrag] = useState(null) // { i, pt }
  const calib = adv.calibs.find(c => c.unit_id === p.unit_id)
  const tuned = !!calib?.tuned
  const pin = calib?.pins.find(x => x.face === '*')
  const c0 = defaultCorners(p.rotation)
  const all = pin ? pin.pts : [c0[0], c0[1], c0[3], c0[2]]
  const n = pin ? pin.cols : 1
  const corners = [all[0], all[n], all[all.length - 1 - n], all[all.length - 1]]
  // A corner nudged with its arrows: shown from here until the saved corner comes back from the room.
  const [held, setHeld] = useState(null) // { i, pt }
  useEffect(() => {
    if (!held || nudge.current.saveTm) return
    if (near([corners[held.i]], [held.pt])) { setHeld(null); return }
    const tm = setTimeout(() => setHeld(null), 2000)
    return () => clearTimeout(tm)
  }, [adv, held])
  const pts = corners.map((q, i) => drag?.i === i ? drag.pt : held?.i === i ? held.pt : q)
  const ptsRef = useRef(pts)
  ptsRef.current = pts
  // The board shows the panel (16:9) with a margin: corners may go a little outside it.
  const M = 0.12
  const toPanel = e => { const r = ref.current.getBoundingClientRect(); return [((e.clientX - r.left) / r.width) * (1 + 2 * M) - M, ((e.clientY - r.top) / r.height) * (1 + 2 * M) - M] }
  const S = q => [((q[0] + M) / (1 + 2 * M)), ((q[1] + M) / (1 + 2 * M))]
  const grab = useRef(null) // the corner in hand: { i, ax: x and y as [edge] keeps them, at: the pointer }
  const show = () => { const g = grab.current, d = { i: g.i, pt: g.ax.map(a => a.v) }; setDrag(d); return d }
  const down = (e, i) => { e.preventDefault(); e.currentTarget.setPointerCapture(e.pointerId); started?.(); grab.current = { i, ax: pts[i].map(v => ({ v, pull: 0 })), at: toPanel(e), moved: false }; show() }
  const op = d => ({ op: 'corner', unit: p.unit_id, index: d.i, x: d.pt[0].toFixed(4), y: d.pt[1].toFixed(4) })
  // While dragging, only that projector redraws (unsaved, one request at a time, the newest wins,
  // straight to it when the page can reach it); letting go saves the corner once.
  const pv = useRef({ busy: false, next: null })
  const preview = async d => {
    const s = pv.current
    if (s.busy) { s.next = d; return }
    s.busy = true
    try { await postTo(p.unit_id, p.addr, '/api/room/preview', { unit: p.unit_id, index: d.i, x: d.pt[0].toFixed(4), y: d.pt[1].toFixed(4) }) } catch (e) {}
    s.busy = false
    if (s.next) { const n = s.next; s.next = null; preview(n) }
  }
  const move = e => {
    const g = grab.current
    if (!g) return
    // By the pointer's travel, not to the pointer; Shift is four times finer.
    const q = toPanel(e), k = e.shiftKey ? 0.25 : 1
    g.ax = g.ax.map((a, n) => edge(a, (q[n] - g.at[n]) * k)); g.at = q; g.moved = true
    preview(show())
  }
  const up = () => { const g = grab.current; grab.current = null; if (g?.moved) { const d = { i: g.i, pt: g.ax.map(a => a.v) }; setHeld(d); send(op(d)) } setDrag(null) }
  const outline = [pts[0], pts[1], pts[3], pts[2]]
  // Fine adjustment (owner 2026-11-28): arrows beside each corner. A tap moves it one step (about two
  // of the panel's pixels), holding keeps moving; the projector follows live and the corner is saved
  // once the arrows rest for half a second (one history entry, not one per step).
  const nudge = useRef({ rep: null, saveTm: null, last: null })
  const step = (i, dx, dy) => {
    started?.()
    const q = ptsRef.current[i]
    const d = { i, pt: [Math.max(-0.5, Math.min(1.5, q[0] + dx * STEP)), Math.max(-0.5, Math.min(1.5, q[1] + dy * STEP * 16 / 9))] }
    ptsRef.current = ptsRef.current.map((x, k) => k === i ? d.pt : x)
    setHeld(d); preview(d)
    const n = nudge.current
    n.last = d; clearTimeout(n.saveTm)
    n.saveTm = setTimeout(() => { n.saveTm = null; send(op(n.last)) }, 500)
  }
  const stopRep = () => { clearTimeout(nudge.current.rep); clearInterval(nudge.current.rep); nudge.current.rep = null }
  const startRep = (e, i, dx, dy) => {
    e.preventDefault(); e.stopPropagation(); stopRep(); step(i, dx, dy)
    nudge.current.rep = setTimeout(() => { nudge.current.rep = setInterval(() => step(i, dx, dy), 70) }, 400)
  }
  useEffect(() => () => { stopRep(); const n = nudge.current; if (n.saveTm) { clearTimeout(n.saveTm); send(op(n.last)) } }, [])
  const arrow = (i, dx, dy, cls, glyph, label) => html`<button type="button" class=${'nb ' + cls} aria-label=${label}
    onPointerDown=${e => startRep(e, i, dx, dy)} onPointerUp=${stopRep} onPointerLeave=${stopRep} onPointerCancel=${stopRep}
    onKeyDown=${e => { if ((e.key === 'Enter' || e.key === ' ') && !e.repeat) startRep(e, i, dx, dy) }} onKeyUp=${stopRep}>${glyph}</button>`

  return html`<div>
    <div class="row advtunebar">
      <${AlignBadge} a=${p.alignment} />
      <button class="btn small" disabled=${!pin} onClick=${() => send({ op: 'corners_reset', unit: p.unit_id })}>${t('adv_reset_shape')}</button>
      ${calib && html`<button class="btn small" onClick=${() => send({ op: 'tune', unit: p.unit_id, on: tuned ? '0' : '1' })}>${t(tuned ? 'adv_tune_off' : 'adv_tune_on')}</button>`}
    </div>
    ${p.alignment === 'stale' && html`<div class="roomsel advstale"><span class="muted">${t('adv_stale_hint')}</span>
      <button class="btn small primary" onClick=${() => send({ op: 'accept', unit: p.unit_id })}>${t('adv_accept')}</button></div>`}
    <div class="advpanel" ref=${ref} style=${`--c:${accentVar((p.number ?? 1) - 1)}`} onPointerMove=${move} onPointerUp=${up} onPointerCancel=${() => { grab.current = null; setDrag(null) }}>
      <svg viewBox="0 0 1000 1000" preserveAspectRatio="none">
        <rect class="pnl" x=${S([0, 0])[0] * 1000} y=${S([0, 0])[1] * 1000} width=${(S([1, 1])[0] - S([0, 0])[0]) * 1000} height=${(S([1, 1])[1] - S([0, 0])[1]) * 1000} />
        <polygon class="pinline" points=${poly(outline.map(S))} />
      </svg>
      ${pts.map((q, i) => { const s = S(q); return html`<i class=${'pt' + (drag?.i === i ? ' on' : '')} style=${`left:${s[0] * 100}%;top:${s[1] * 100}%`}
        onPointerDown=${e => down(e, i)} />` })}
      ${pts.map((q, i) => { const s = S(q); return html`<div class=${'nudge n' + i} style=${`left:${s[0] * 100}%;top:${s[1] * 100}%`}
        onPointerDown=${e => e.stopPropagation()} role="group" aria-label=${t('adv_nudge_' + i)}>
        ${arrow(i, 0, -1, 'u', '▲', t('adv_nudge_' + i) + ' ↑')}${arrow(i, -1, 0, 'l', '◀', t('adv_nudge_' + i) + ' ←')}
        ${arrow(i, 1, 0, 'r', '▶', t('adv_nudge_' + i) + ' →')}${arrow(i, 0, 1, 'd', '▼', t('adv_nudge_' + i) + ' ↓')}</div>` })}
    </div>
    <div class="muted small">${t('adv_tune_hint')}</div>
  </div>`
}
