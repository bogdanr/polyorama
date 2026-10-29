import { html, useState, useEffect, useRef, useCallback } from '../../vendor/preact-htm.js'
import { api, post, pinPath } from '../core/api.js'
import { Sec } from '../core/controls.js'
import { t } from '../core/i18n.js'
import { Seg, accentVar } from '../core/ui.js'
import { Advanced } from './finetune.js'

// ---- Room (room plan v7): one screen, drag each projector to where it points ------------------------
//
// The room drawn unfolded (walls in a row, ceiling above the front wall, floor below), from
// GET /api/room. Every change is one POST /api/room edit, saved at once; the walls follow live
// (setup tags while this screen is open). No steps, no Save button.

export const SURF_KEY = { left: 'room_s_left', front: 'room_s_front', right: 'room_s_right', back: 'room_s_back', ceiling: 'room_s_ceiling', floor: 'room_s_floor' }
export const KIND_SURF = { wall: 'front', ceiling: 'ceiling', floor: 'floor' }
export const surfKind = s => s === 'ceiling' || s === 'floor' ? s : 'wall'
export const Pin = () => html`<svg viewBox="0 0 24 24" width="14" height="14" fill="currentColor" aria-hidden="true"><path d="M14 2l8 8-3 1-4 4 1 5-2 2-5-5-5 5-1-1 5-5-5-5 2-2 5 1 4-4z"/></svg>`

/**
 * Where a tile dropped with its centre at (ux, uy) (room units) lands: the edit to send and the
 * hint to draw. Dropping onto another projector never trades places (that moved the other one to
 * this one's old wall): it joins it, beside it on the side of the half it was dropped on, or
 * stacked only when the tile's centre is clearly above / below it. Reordering on one wall is the
 * same gesture (drop on the other's right half to go after it).
 */
export function dropAt(room, unit, ux, uy) {
  const surfs = Object.entries(room.surfaces)
  const dist = r => Math.hypot(Math.max(r.x - ux, 0, ux - r.x - r.w), Math.max(r.y - uy, 0, uy - r.y - r.h))
  const [surface, box] = surfs.reduce((a, b) => dist(b[1]) < dist(a[1]) ? b : a)
  if (dist(box) > 6) return null
  const others = room.projectors.filter(p => p.surface === surface && p.unit_id !== unit)
  if (!others.length) return { args: { op: 'place', unit, surface, row: 0, col: 0 }, hint: { box: surface } }
  const near = others.reduce((a, b) => Math.hypot(b.net.x + b.net.w / 2 - ux, b.net.y + b.net.h / 2 - uy) <
    Math.hypot(a.net.x + a.net.w / 2 - ux, a.net.y + a.net.h / 2 - uy) ? b : a)
  const n = near.net, dx = (ux - (n.x + n.w / 2)) / n.w, dy = (uy - (n.y + n.h / 2)) / n.h
  if (Math.abs(dy) <= 0.5 || Math.abs(dx) >= Math.abs(dy)) {
    const right = dx > 0
    return { args: { op: 'place', unit, surface, row: near.row, col: right ? near.col + 1 : near.col },
      hint: { bar: { x: right ? n.x + n.w : n.x, y: n.y, w: 0, h: n.h } } }
  }
  const below = dy > 0
  return { args: { op: 'place', unit, surface, row: below ? near.row + 1 : near.row, col: 0, new_row: 1 },
    hint: { bar: { x: n.x, y: below ? n.y + n.h : n.y, w: n.w, h: 0 } } }
}

export function Room({ toast, mode = 'easy' }) {
  const [room, setRoom] = useState(null)
  const [sel, setSel] = useState('')
  const [drag, setDrag] = useState(null) // { unit, px, py, ox, oy, moved, drop }
  const [undo, setUndo] = useState([])
  const [busy, setBusy] = useState(false)
  const [bw, setBw] = useState(0)
  const [align, setAlign] = useState(false) // Advanced fine-tuning: every wall shows the grid
  const boardRef = useRef(null)
  const selRef = useRef('')
  selRef.current = drag?.unit || sel
  const alignRef = useRef(false)
  alignRef.current = mode === 'adv' && align
  // Easy is Room › Projectors (quick layout), Advanced is Room › Fine-tune: the route picks the mode.
  const pickMode = m => { location.hash = m === 'adv' ? '#/room/advanced' : '#/room/easy' }
  // Back in Easy: the whole room again, nothing selected (Advanced always has one projector picked).
  useEffect(() => { if (mode === 'easy') setSel('') }, [mode])

  const load = useCallback(() => api('/api/room').then(r => { setRoom(r); return r }).catch(e => toast(e.message, true)), [])

  // The board's width (the drawing scales to it). The board only exists in Easy, and a fresh one
  // is made each time Easy comes back, so watch the current element; a removed one reports 0.
  useEffect(() => {
    const el = boardRef.current
    if (!el) return
    const ro = new ResizeObserver(() => { if (el.isConnected && el.clientWidth > 0) setBw(el.clientWidth) })
    ro.observe(el); if (el.clientWidth > 0) setBw(el.clientWidth)
    return () => ro.disconnect()
  }, [room != null, mode])

  // Live: the room changed elsewhere (another phone, the remote, a sensor) -> reload, debounced.
  useEffect(() => {
    load()
    let tmo = 0
    const f = () => { clearTimeout(tmo); tmo = setTimeout(load, 250) }
    addEventListener('polyorama-room', f)
    return () => { removeEventListener('polyorama-room', f); clearTimeout(tmo) }
  }, [])

  // Setup tags on every wall while this screen is open; the selected projector glows.
  useEffect(() => {
    const setupPath = pinPath('/api/room/setup')
    const ping = () => post(setupPath, { on: '1', unit: selRef.current || '', align: alignRef.current ? '1' : '0' }).catch(() => {})
    ping()
    const iv = setInterval(ping, 20_000)
    return () => { clearInterval(iv); post(setupPath, { on: '0' }).catch(() => {}) }
  }, [])
  const focusUnit = drag?.unit || sel
  const aligning = mode === 'adv' && align
  useEffect(() => { post('/api/room/setup', { on: '1', unit: focusUnit || '', align: aligning ? '1' : '0' }).catch(() => {}) }, [focusUnit, aligning])

  const edit = async args => {
    if (!room || busy) return
    const before = room.encoded
    setBusy(true)
    try {
      const r = await post('/api/room', { ...args, rev: String(room.rev) })
      if (r?.error) { toast(t('room_conflict')); setRoom(r) }
      else { setRoom(r); if (args.op !== 'restore') setUndo(u => [...u.slice(-19), before]) }
    } catch (e) { toast(e.message, true) } finally { setBusy(false) }
  }
  const doUndo = async () => {
    const prev = undo[undo.length - 1]
    if (!prev) return
    setUndo(u => u.slice(0, -1))
    await edit({ op: 'restore', room: prev })
  }

  if (!room) return html`<div class="muted">…</div>`

  // Room units -> board pixels.
  const rects = Object.values(room.surfaces)
  const minX = Math.min(...rects.map(r => r.x)), minY = Math.min(...rects.map(r => r.y))
  const W = Math.max(...rects.map(r => r.x + r.w)) - minX, H = Math.max(...rects.map(r => r.y + r.h)) - minY
  const pad = 8
  const k = bw ? Math.min((bw - 2 * pad) / W, 9) : 0
  const px = r => ({ left: pad + (r.x - minX) * k, top: pad + (r.y - minY) * k, width: r.w * k, height: r.h * k })
  const toUnits = (x, y) => [(x - pad) / k + minX, (y - pad) / k + minY]
  const style = o => Object.entries(o).map(([a, v]) => `${a}:${typeof v === 'number' ? v.toFixed(1) + 'px' : v}`).join(';')

  const local = e => { const b = boardRef.current.getBoundingClientRect(); return [e.clientX - b.left, e.clientY - b.top] }
  const down = (e, p) => {
    if (busy) return
    e.preventDefault()
    e.currentTarget.setPointerCapture(e.pointerId)
    const [x, y] = local(e), r = px(p.net)
    setDrag({ unit: p.unit_id, px: x, py: y, ox: x - r.left, oy: y - r.top, moved: false, drop: null })
  }
  const move = e => {
    if (!drag) return
    const [x, y] = local(e)
    const moved = drag.moved || Math.hypot(x - drag.px, y - drag.py) > 6
    // The tile's centre decides where it lands (not the finger, which may hold it by a corner).
    const me = room.projectors.find(p => p.unit_id === drag.unit), r = px(me.net)
    const [ux, uy] = toUnits(x - drag.ox + r.width / 2, y - drag.oy + r.height / 2)
    setDrag({ ...drag, px: x, py: y, moved, drop: moved ? dropAt(room, drag.unit, ux, uy) : null })
  }
  const up = () => {
    if (!drag) return
    const d = drag
    setDrag(null)
    if (!d.moved) { setSel(s => s === d.unit ? '' : d.unit); return }
    setSel(d.unit)
    if (d.drop) edit(d.drop.args)
  }

  const hint = drag?.drop?.hint
  const selP = room.projectors.find(p => p.unit_id === sel)
  const name = p => p.name || `${t('web_unit')} ${p.number}`

  if (mode === 'easy' && room.workspace?.active === 'detailed') return html`<section class="empty-state"><h1>${t('ux_layout_detailed')}</h1><p>${t('ux_advanced_saved')}</p>
    <button class="btn" onClick=${() => edit({ op: 'layout_simple' })}>${t('ux_use_simple')}</button><a href="#/room/overview">${t('ux_overview')}</a></section>`

  const summary = room.advanced?.summary
  if (mode === 'adv') return html`<div class="roompage">
    <${Sec} icon="ROOM" title=${t('room_title')} sub=${t('adv_hint')} right=${html`<a class="btn small" href="#/room/plan">${t('web_pg_plan3d')} ›</a>`} />
    <${Advanced} room=${room} setRoom=${setRoom} toast=${toast} sel=${sel} setSel=${setSel} setAlign=${setAlign} />
  </div>`

  return html`<div class="roompage">
    <${Sec} icon="ROOM" title=${t('room_title')} sub=${t('room_hint')} right=${html`<div class="row">
      <a class="btn small" href="#/room/plan" title=${t('web_planner_hint')}>${t('web_pg_plan3d')} ›</a>
      <button class="btn small" disabled=${!undo.length || busy} onClick=${doUndo}>${t('room_undo')}</button>
      <button class="btn small danger" disabled=${busy} onClick=${() => confirm(t('room_reset') + '?') && edit({ op: 'reset' })}>${t('room_reset')}</button></div>`} />
    ${summary && html`<button class="advsum" onClick=${() => pickMode('adv')}>${t('adv_summary', summary)}</button>`}
    <div class="roomboard" ref=${boardRef} style=${style({ height: H * k + 2 * pad })}
      onPointerMove=${move} onPointerUp=${up} onPointerCancel=${() => setDrag(null)}>
      ${Object.entries(room.surfaces).map(([s, r]) => html`<div class=${'surf' + (surfKind(s) !== 'wall' ? ' ' + s : '') + (hint?.box === s ? ' target' : '')}
        style=${style(px(r))}><span>${t(SURF_KEY[s])}</span></div>`)}
      ${room.projectors.map(p => {
        const dragging = drag?.moved && drag.unit === p.unit_id
        const r = px(p.net)
        const pos = dragging ? { ...r, left: drag.px - drag.ox, top: drag.py - drag.oy } : r
        const pinned = p.pin_kind || p.pin_rotation
        const cls = 'proj' + (sel === p.unit_id ? ' sel' : '') + (dragging ? ' drag' : '') + (hint?.swap === p.unit_id ? ' swap' : '') +
          (p.online ? '' : ' off') + (p.rotation ? ' tall' : '')
        return html`<div class=${cls} style=${style({ ...pos, '--c': accentVar((p.number ?? 1) - 1) })}
          onPointerDown=${e => down(e, p)} title=${name(p)}>
          <b>${p.number}</b>${k * 9 > 46 && html`<small>${name(p)}</small>`}
          ${pinned && html`<i class="pin" title=${t('room_pinned')}><${Pin} /></i>`}</div>`
      })}
      ${hint?.bar && html`<div class="dropbar" style=${style(hint.bar.w ? { ...px(hint.bar), height: 4, top: px(hint.bar).top - 2 } : { ...px(hint.bar), width: 4, left: px(hint.bar).left - 2 })} />`}
    </div>
    ${selP && html`<${RoomDetails} p=${selP} name=${name(selP)} busy=${busy} edit=${edit} />`}
    <${PictureHeight} toast=${toast} />
  </div>`
}

/**
 * Room-wide: how tall a picture is on the wall when its width isn't measured (setting
 * `picture_h_cm`). Art collections size their works from it (art gallery, owner 2026-10-29).
 */
function PictureHeight({ toast }) {
  const [v, setV] = useState(null)
  useEffect(() => { api('/api/settings').then(r => setV(r?.settings?.find(d => d.key === 'picture_h_cm')?.value ?? '150')).catch(() => {}) }, [])
  if (v == null) return null
  const save = async e => {
    const n = Math.max(60, Math.min(400, Math.round(+e.target.value || 150)))
    try { const r = await post('/api/settings', { picture_h_cm: String(n) }); if (r?.error) throw new Error(r.error); setV(String(n)) }
    catch (err) { toast(err.message, true) }
  }
  return html`<div class="roomsel roompic">
    <label class="roomwidth">${t('room_picture_h')}
      <input type="number" min="60" max="400" step="5" value=${v} onChange=${save} /> cm</label>
    <span class="muted">${t('room_picture_h_hint')}</span>
  </div>`
}

/**
 * The selected projector, one compact row: number, name, where it points, Rotate, and the measured
 * width of its picture (art at real size, art gallery plan). A pin chip
 * appears only when you overrode the sensor (tap = automatic again). The "detect" switch is not
 * here: moving a tile already overrides the sensor; it lives in Settings and Home Assistant.
 */
export function RoomDetails({ p, name, busy, edit }) {
  const vertical = p.rotation === 90 || p.rotation === 270
  const det = p.detected
  // Pinned somewhere the sensor disagrees with: offer to follow it (one tap).
  const suggest = det && p.pin_kind && det.kind !== surfKind(p.surface) ? KIND_SURF[det.kind] : null
  const pinned = (p.pin_kind || p.pin_rotation) && p.detect
  return html`<div class="roomsel" style=${'--c:' + accentVar((p.number ?? 1) - 1)}>
    <span class="roomnum">${p.number}</span>
    <div class="roomwho"><b>${name}</b><span class="muted">${t(SURF_KEY[p.surface])} · ${t(vertical ? 'room_vertical' : 'room_horizontal')}${p.online ? '' : ' · ' + t('room_offline')}</span></div>
    ${pinned && !suggest && html`<button class="btn small" title=${t('room_pinned')} disabled=${busy} onClick=${() => edit({ op: 'unpin', unit: p.unit_id })}><${Pin} /></button>`}
    ${suggest && html`<button class="btn small primary" disabled=${busy} onClick=${() => edit({ op: 'unpin', unit: p.unit_id })}>${t('room_suggest', t(SURF_KEY[suggest]))} ${t('room_suggest_ok')}</button>`}
    <button class="btn small" disabled=${busy} onClick=${() => edit({ op: 'rotate', unit: p.unit_id })}>
      <span class=${'turnicon' + (vertical ? ' v' : '')} />${t('room_turn')}</button>
    <label class="roomwidth" title=${t('room_width_hint')}>${t('room_width')}
      <input type="number" min="0" max="1000" step="1" placeholder="—" value=${p.width_cm || ''} disabled=${busy}
        onChange=${e => { const v = Math.max(0, Math.min(1000, Math.round(+e.target.value || 0))); if (v !== (p.width_cm || 0)) edit({ op: 'width', unit: p.unit_id, width_cm: String(v) }) }} /> cm</label>
    <label class="roomwidth" title=${t('room_bottom_hint')}>${t('room_bottom')}
      <input type="number" min="0" max="1000" step="1" placeholder="—" value=${p.bottom_cm || ''} disabled=${busy}
        onChange=${e => { const v = Math.max(0, Math.min(1000, Math.round(+e.target.value || 0))); if (v !== (p.bottom_cm || 0)) edit({ op: 'width', unit: p.unit_id, bottom_cm: String(v) }) }} /> cm</label>
  </div>`
}
