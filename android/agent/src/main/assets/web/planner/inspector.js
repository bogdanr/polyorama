// Polyorama Planner – device inspector, model picker and custom-model dialog (plan planner-ux v1,
// U3–U7). The inspector is grouped by what people want to do: where it stands (Placement), where
// it points (Direction), what it is (Model), with the raw numbers folded under "Exact values".
import { html, useState, useRef } from '../vendor/preact-htm.js'
import * as D from './kernel/doc.js'
import { projectorColor, projectorLabel } from './identity.js'
import { projectorModels, projectorModel, SENSORS, CUSTOM_TEMPLATE } from './kernel/catalog.js'
import { t } from './i18n.js'
import { Num, Text, Check, Slider, Card, Btn, Seg, fmt } from './ui.js'
import { walls } from './kernel/geom.js'
import { imageRect, solvePose, squarePose, resized, canZoomInPlace } from './kernel/place.js'

/** Clone → edit → normalise: every edit is a fresh document (undo keeps the old one). */
const edit = (doc, fn) => { const d = JSON.parse(JSON.stringify(doc)); fn(d); return D.normalize(d) }
const wrapYaw = v => { v = ((v + 540) % 360) - 180; return v <= -180 ? v + 360 : v }

// ---- model facts shown on cards / previews ----------------------------------------------------

export const resLabel = m => (m.res[0] === 1920 && m.res[1] === 1080 ? '1080p' : m.res[0] === 1280 && m.res[1] === 720 ? '720p' : `${m.res[0]}×${m.res[1]}`)
/** Image at 3 m on a square wall: width/height (m) and lux from the real (estimated) lumens. */
export function at3m(m) {
  const w = 300 / m.throw_ratio, h = w * m.res[1] / m.res[0]
  const lm = m.lumens.measured || m.lumens.estimate || m.lumens.claimed || 0
  return { w: w / 100, h: h / 100, lux: lm / (w * h / 1e4) }
}
const specLine = m => `${resLabel(m)} · ${fmt(m.throw_ratio, 2)}:1 · ~${m.lumens.measured || m.lumens.estimate} lm`

export function loadLibrary() { try { return (JSON.parse(localStorage.getItem('polyorama.planner.models')) || []).map(D.cleanModel) } catch (e) { return [] } }
export function saveLibrary(list) { try { localStorage.setItem('polyorama.planner.models', JSON.stringify(list)) } catch (e) { /* private mode */ } }

// ---- modal ------------------------------------------------------------------------------------

export function Modal({ title, onClose, children, wide }) {
  return html`<div class="modal-bg" onClick=${e => { if (e.target === e.currentTarget) onClose() }}>
    <div class=${'modal' + (wide ? ' wide' : '')} role="dialog" aria-label=${title}>
      <header><h3>${title}</h3><${Btn} kind="sm ghost" title="Esc" onClick=${onClose}>✕<//></header>
      <div class="mbody">${children}</div>
    </div>
  </div>`
}

/**
 * Model cards (U7). Projectors: built-ins, this room's custom models, this browser's library, and
 * "Define your own…". Kinects: v1 (supported) and v2 (simulation only). onPick(model) gets the
 * whole model (a library model is not in the room yet: the caller adds it).
 */
export function ModelPicker({ kind, doc, current, onPick, onCustom, onClose, title }) {
  const lib = loadLibrary().filter(m => !doc.custom_models.some(x => x.id === m.id))
  if (kind === 'sensor') {
    return html`<${Modal} title=${title || t('pick_sensor')} onClose=${onClose}>
      <div class="cards">${SENSORS.map(m => html`<button type="button" class=${'mcard' + (m.id === current ? ' on' : '')} onClick=${() => onPick(m)}>
        <b>${m.name}</b>
        <span>${t('fov')} ${m.fov[0]}° × ${m.fov[1]}° · ${fmt(m.range[0] / 100, 1)}–${fmt(m.range[1] / 100, 1)} m</span>
        <span>${m.motor ? t('motor_range', { m: m.motor }) : t('no_motor')} · USB ${m.usb}</span>
        <em class=${m.supported ? 'ok' : 'warnc'}>${m.supported ? t('supported') : t('sim_only')}</em>
      </button>`)}</div>
    <//>`
  }
  const card = (m, tag) => {
    const a = at3m(m)
    return html`<button type="button" class=${'mcard' + (m.id === current ? ' on' : '')} onClick=${() => onPick(m)}>
      <b>${m.name}${tag ? html` <small>${tag}</small>` : ''}</b>
      <span>${specLine(m)}</span>
      <span>${t('at3m', { w: +a.w.toFixed(2), h: +a.h.toFixed(2), lux: Math.round(a.lux) })}</span>
    </button>`
  }
  const builtIn = projectorModels(doc).filter(m => !m.custom), mine = projectorModels(doc).filter(m => m.custom)
  return html`<${Modal} title=${title || t('pick_projector')} onClose=${onClose} wide>
    <div class="cards">
      ${builtIn.map(m => card(m))}
      ${mine.map(m => card(m, t('tag_room')))}
      ${lib.map(m => card(m, t('tag_browser')))}
      <button type="button" class="mcard add" onClick=${onCustom}><b>＋ ${t('define_own')}</b><span>${t('define_own_tip')}</span></button>
    </div>
    <p class="dim small">${t('catalog_note')}</p>
  <//>`
}

/** Custom projector form with a plain-words explanation per field and a live preview (U7). */
export function CustomModelDialog({ model, onSave, onClose }) {
  const [f, setF] = useState(() => JSON.parse(JSON.stringify(model || { ...CUSTOM_TEMPLATE, id: '', name: t('my_projector') })))
  const upd = fn => setF(old => { const n = JSON.parse(JSON.stringify(old)); fn(n); return n })
  const a = at3m(f)
  const field = (input, help) => html`<div class="fh">${input}<p class="help">${help}</p></div>`
  return html`<${Modal} title=${model?.id ? t('edit_model') : t('define_own')} onClose=${onClose} wide>
    <div class="cform">
      <div>
        ${field(html`<${Text} label=${t('m_name')} value=${f.name} onChange=${v => upd(m => { m.name = v.slice(0, 40) })} />`, t('h_name'))}
        ${field(html`<div class="row2">
          <${Num} label=${t('m_res') + ' W'} value=${f.res[0]} unit="px" min=${160} max=${7680} onChange=${v => upd(m => { m.res[0] = v })} />
          <${Num} label=${t('m_res') + ' H'} value=${f.res[1]} unit="px" min=${120} max=${4320} onChange=${v => upd(m => { m.res[1] = v })} /></div>`, t('h_res'))}
        ${field(html`<${Num} label=${t('m_tr')} value=${f.throw_ratio} step=${0.01} min=${0.1} max=${10} onChange=${v => upd(m => { m.throw_ratio = v })} />`, t('h_tr'))}
        ${field(html`<${Num} label=${t('m_offset')} value=${f.offset} unit="%" step=${5} min=${-100} max=${200} onChange=${v => upd(m => { m.offset = v })} />`, t('h_offset'))}
        ${field(html`<div class="row2">
          <${Num} label=${t('m_lumens')} value=${f.lumens.claimed} unit="lm" min=${0} step=${10} onChange=${v => upd(m => { m.lumens.claimed = v })} />
          <${Num} label=${t('m_lumens_est')} value=${f.lumens.estimate} unit="lm" min=${0} step=${10} onChange=${v => upd(m => { m.lumens.estimate = v })} /></div>`, t('h_lumens'))}
        ${field(html`<${Num} label=${t('m_uniformity')} value=${Math.round(f.uniformity * 100)} unit="%" min=${30} max=${100} step=${5} onChange=${v => upd(m => { m.uniformity = v / 100 })} />`, t('h_uniformity'))}
      </div>
      <aside class="preview">
        <h4>${t('preview')}</h4>
        <div class="pv-img" style=${`aspect-ratio:${f.res[0]}/${f.res[1]}`}><span>${+a.w.toFixed(2)} × ${+a.h.toFixed(2)} m</span></div>
        <p>${t('pv_at3', { w: +a.w.toFixed(2), h: +a.h.toFixed(2) })}</p>
        <p>${t('pv_lux', { lux: Math.round(a.lux), cd: Math.round(a.lux * 0.8 / Math.PI) })}</p>
        <p class="dim">${resLabel(f)} · ${t('pv_px', { px: +(f.res[0] / (a.w * 100)).toFixed(1) })}</p>
      </aside>
    </div>
    <div class="btns end">
      <${Btn} onClick=${onClose}>${t('cancel')}<//>
      <${Btn} kind="pri" disabled=${!f.name.trim()} onClick=${() => onSave(D.cleanModel({ ...f, id: f.id || 'c_' + D.newId('') }))}>${t('save_use')}<//>
    </div>
  <//>`
}

/** Saves a custom model in the room and the browser library; returns the new document. */
export function storeModel(doc, m) {
  const lib = loadLibrary()
  saveLibrary([...lib.filter(x => x.id !== m.id), m])
  return edit(doc, d => { d.custom_models = [...d.custom_models.filter(x => x.id !== m.id), m] })
}

// ---- compass dial -----------------------------------------------------------------------------

/** Top-view compass: drag the needle to turn (yaw 0 = east/right, 90 = north/up). */
function Dial({ value, onLive, onCommit, color }) {
  const ref = useRef(null), start = useRef(null)
  const at = e => {
    const r = ref.current.getBoundingClientRect()
    let v = Math.atan2(-(e.clientY - r.top - r.height / 2), e.clientX - r.left - r.width / 2) * 180 / Math.PI
    if (!e.shiftKey) v = Math.round(v / 5) * 5
    return wrapYaw(v)
  }
  const a = value * Math.PI / 180, R = 34
  return html`<svg ref=${ref} class="dial" viewBox="-44 -44 88 88" width="88" height="88" title=${t('dial_tip')}
    onPointerDown=${e => { e.currentTarget.setPointerCapture(e.pointerId); start.current = value; onLive(at(e)) }}
    onPointerMove=${e => { if (start.current != null) onLive(at(e)) }}
    onPointerUp=${e => { if (start.current == null) return; const s = start.current; start.current = null; onCommit(at(e), s) }}>
    <circle r="40" class="ring" />
    ${[0, 90, 180, 270].map(d => html`<line x1=${Math.cos(d * Math.PI / 180) * 34} y1=${-Math.sin(d * Math.PI / 180) * 34} x2=${Math.cos(d * Math.PI / 180) * 40} y2=${-Math.sin(d * Math.PI / 180) * 40} class="tick" />`)}
    <text y="-27" class="nl">N</text>
    <line x1="0" y1="0" x2=${Math.cos(a) * R} y2=${-Math.sin(a) * R} stroke=${color} stroke-width="3" stroke-linecap="round" />
    <circle cx=${Math.cos(a) * R} cy=${-Math.sin(a) * R} r="5" fill=${color} />
    <circle r="4" fill="#ddd" />
  </svg>`
}

// ---- image section (plan image-drag phase 4) -----------------------------------------------------

const surfName = id => (id === 'floor' ? t('floor') : id === 'ceiling' ? t('ceiling') : t('wall_n', { n: +id.slice(1) + 1 }))

/**
 * Applies an image target (surface coords + width) to projector `id`; returns {doc, clamped}.
 * Used by the inspector fields and the +/− keys (planner.js).
 */
export function applyImage(doc, id, fn) {
  const ws = walls(doc.room), p = doc.projectors.find(x => x.id === id), r = p && imageRect(doc, ws, p)
  if (!r) return { doc: null, clamped: 'angle' }
  const tgt = fn(r, p)
  const res = tgt === 'square' ? squarePose(doc, ws, p) : solvePose(doc, ws, p, tgt.target, { mode: tgt.mode, rect: r })
  if (!res.patch) return { doc: null, clamped: res.clamped }
  return { doc: edit(doc, d => { Object.assign(d.projectors.find(x => x.id === id), res.patch) }), clamped: res.clamped }
}

/** Zoom step: width × k, by moving the projector or, if chosen, by zooming in place. */
export function zoomImage(doc, id, k) {
  return applyImage(doc, id, (r, p) => ({ target: resized(r, r.w * k), mode: p.resize === 'zoom' ? 'zoom' : 'move' }))
}

function ImageSection({ doc, dv, commit, m }) {
  const [note, setNote] = useState(null)
  const ws = walls(doc.room), r = imageRect(doc, ws, dv)
  if (!r) return html`<h4>${t('sec_image')}</h4><p class="dim small">${t('no_hit')}</p>`
  const go = fn => { const o = applyImage(doc, dv.id, fn); if (o.doc) commit(o.doc); setNote(o.clamped || null) }
  const mode = dv.resize === 'zoom' ? 'zoom' : 'move'
  const setW = w => go(() => ({ target: resized(r, w), mode }))
  const wall = r.kind === 'wall'
  const p = doc.projectors.find(x => x.id === dv.id)
  return html`<h4>${t('sec_image')}</h4>
    <p class="small">${t('img_where', { s: surfName(r.surface), w: fmt(r.w / 100, 2), h: fmt(r.h / 100, 2), d: fmt(r.distance / 100, 2) })}${dv.zoom ? ' · ' + t('img_zoomed', { z: Math.round(dv.zoom * 100) }) : ''}</p>
    <div class="row">
      <${Btn} kind="sm" title="−" onClick=${() => setW(r.w / 1.1)}>−<//>
      <${Num} label=${t('img_width')} value=${Math.round(r.w)} unit="cm" min=${10} onChange=${v => setW(v)} />
      <${Btn} kind="sm" title="+" onClick=${() => setW(r.w * 1.1)}>+<//>
    </div>
    <div class="row2">
      <${Num} label=${wall ? t('img_along') : 'x'} value=${Math.round(r.cu)} unit="cm" onChange=${v => go(() => ({ target: { surface: r.surface, u: v, v: r.cv, width: r.w }, mode: 'move' }))} />
      <${Num} label=${wall ? t('img_height') : 'y'} value=${Math.round(r.cv)} unit="cm" onChange=${v => go(() => ({ target: { surface: r.surface, u: r.cu, v, width: r.w }, mode: 'move' }))} />
    </div>
    ${canZoomInPlace(m) && html`<div class="fh"><${Seg} small value=${mode} onChange=${v => commit(edit(doc, d => { const x = d.projectors.find(y => y.id === dv.id); if (v === 'zoom') x.resize = 'zoom'; else delete x.resize }))}
      options=${[['move', t('resize_move')], ['zoom', m.throw_range ? t('resize_optical') : t('resize_digital')]]} />
      <p class="help">${mode === 'zoom' ? (m.throw_range ? t('resize_optical_tip') : t('resize_digital_tip')) : t('resize_move_tip')}</p></div>`}
    <div class="btns">
      <${Btn} kind="sm" onClick=${() => go(() => 'square')}>${t('square')}<//>
      ${dv.zoom && html`<${Btn} kind="sm" onClick=${() => commit(edit(doc, d => { delete d.projectors.find(y => y.id === dv.id).zoom }))}>${t('zoom_reset')}<//>`}
    </div>
    ${note && html`<p class="warn small">⚠ ${t('clamp_' + note + (note === 'floor' && p?.mount !== 'hang' ? '_stand' : ''))}</p>`}
    <p class="dim small">${t('img_tip')}</p>`
}

// ---- inspector --------------------------------------------------------------------------------

export function DeviceEditor({ doc, sel, setSel, commit, live, aim, setAim, res, openModels, close, identities = [], openMatching, differ, follow }) {
  const isP = sel.type === 'projector', key = isP ? 'projectors' : 'sensors'
  const i = doc[key].findIndex(x => x.id === sel.id), dv = doc[key][i]
  if (!dv) return null
  const H = doc.room.height
  const set = fn => commit(edit(doc, d => fn(d[key][i])))
  const liveSet = fn => live(edit(doc, d => fn(d[key][i])))
  /** Slider/dial release: one undo step from the value at the start of the drag. */
  const commitField = (field, v, before) => commit(edit(doc, d => { d[key][i][field] = v }), edit(doc, d => { d[key][i][field] = before }))
  const st = isP ? res?.projectors.find(p => p.id === dv.id) : res?.sensors.find(s => s.id === dv.id)
  const m = isP ? projectorModel(doc, dv.model) : SENSORS.find(x => x.id === dv.model) || SENSORS[0]
  const full = doc[key].length >= (isP ? D.MAX_PROJECTORS : D.MAX_SENSORS)
  const identity = isP && identities.find(u => u.unit_id === dv.unit)
  const color = identity ? projectorColor(identity.number) : isP ? dv.color : '#9AA4B0'
  const below = H - dv.height
  const motor = !isP && m.motor > 0
  const tiltWord = dv.pitch > 1 ? t('tilt_up', { d: Math.round(dv.pitch) }) : dv.pitch < -1 ? t('tilt_down', { d: Math.round(-dv.pitch) }) : t('tilt_level')
  return html`<${Card} cls="selc insp" title=${html`<span class="ttl">${isP ? html`<label class="swatch" title=${t('color')} style=${'background:' + color}><input type="color" disabled=${!!dv.unit} value=${color} onChange=${e => set(x => { x.color = e.target.value.toUpperCase() })} /></label>` : html`<i class="kicon"></i>`}${identity ? projectorLabel(identity) : dv.name}</span>`} actions=${close}>
    ${isP && openMatching && html`<p class="dim small">${t(dv.unit ? 'match_name_hint' : 'match_unassigned')}</p><${Btn} kind="sm" onClick=${openMatching}>${t('match_title')}<//>`}
    ${isP && dv.unit && (differ?.diff || []).filter(x => x.unit === dv.unit).map(x => html`<p class="warn small">${t('walls_differ_one', { now: t('surf_' + x.now.surface), plan: x.plan ? t('surf_' + x.plan.surface) : '—' })} <a href="../index.html#/room/setup?view=pictures" target="_top">${t('match_picture_link')}</a></p>
      <${Btn} kind="sm" onClick=${() => follow?.(dv.unit)}>${t('walls_follow_one')}<//>`)}
    ${isP && dv.unit && dv.auto?.unit === dv.unit && dv.auto.at && Math.abs(dv.x - dv.auto.at[0]) < 1 && Math.abs(dv.y - dv.auto.at[1]) < 1 && html`<p class="warn small">${t('auto_note_place')}</p>`}
    ${isP && dv.unit && dv.auto?.unit === dv.unit && (dv.auto.tilt || dv.auto.side) && html`<p class="dim small">${t(dv.auto.side ? 'auto_note_side' : 'auto_note')}</p>`}
    <button type="button" class="model" onClick=${() => openModels(isP ? 'projector' : 'sensor', dv.id)} title=${t('change_model')}>
      <span><b>${m.name}</b> <span class="dim">${isP ? specLine(m) : `${m.fov[0]}° × ${m.fov[1]}° · ${fmt(m.range[0] / 100, 1)}–${fmt(m.range[1] / 100, 1)} m`}</span></span>
      <em>${t('change')}</em>
    </button>
    ${!isP && !m.supported && html`<p class="badge">${t('v2_badge')}</p>`}

    <h4>${t(isP ? 'match_physical' : 'sec_place')}</h4>
    <div class="mounts">
      ${[['stand', 'mt-stand', t('stand')], ['hang', 'mt-hang', t('hang')]].map(([v, cls, label]) => html`
        <button type="button" class=${'mt ' + cls + (dv.mount === v ? ' on' : '')} onClick=${() => set(x => { D.setMount(x, v, H) })}><i></i>${label}</button>`)}
    </div>
    <p class="dim small">${dv.mount === 'hang' ? t('hang_note') : t('stand_note')}</p>
    <${Slider} label=${t('height_lens')} value=${dv.height} min=${0} max=${H} unit="cm"
      onLive=${v => liveSet(x => { x.height = v })} onCommit=${(v, b) => commitField('height', v, b)} />
    <div class="marks"><span>${t('floor')} 0</span><span>${dv.mount === 'hang' ? t('below_ceiling', { d: Math.round(below) }) : ''}</span><span>${t('ceiling')} ${H}</span></div>

    ${isP && html`<${ImageSection} doc=${doc} dv=${dv} commit=${commit} m=${m} />`}

    <h4>${t('sec_dir')}</h4>
    <div class="dir">
      <${Dial} value=${dv.yaw} color=${color} onLive=${v => liveSet(x => { x.yaw = v })} onCommit=${(v, b) => commitField('yaw', v, b)} />
      <div class="dirr">
        <${Btn} kind=${'pri wide' + (aim ? ' on' : '')} title="A" onClick=${() => setAim(!aim)}>⌖ ${aim ? t('aim_cancel') : t('aim')}<//>
        <p class="dim small">${aim ? t('hint_aim') : t('aim_tip')}</p>
        <${Slider} label=${t('pitch') + ' · ' + tiltWord} value=${dv.pitch} min=${-90} max=${90} unit="°"
          onLive=${v => liveSet(x => { x.pitch = v })} onCommit=${(v, b) => commitField('pitch', v, b)} />
        ${motor && html`<div class=${'motorbar' + (Math.abs(dv.pitch) > m.motor ? ' bad' : '')}><i style=${`left:${(90 - m.motor) / 180 * 100}%;width:${m.motor / 90 * 100}%`}></i></div>
          <p class=${Math.abs(dv.pitch) > m.motor ? 'warn small' : 'dim small'}>${Math.abs(dv.pitch) > m.motor ? t('motor_bad', { m: m.motor, b: Math.round(Math.abs(dv.pitch) - m.motor) * Math.sign(dv.pitch) }) : t('motor_ok', { m: m.motor })}</p>`}
      </div>
    </div>
    <div class="cks">
      <${Check} label=${t('flip')} value=${dv.flip} onChange=${v => set(x => { x.flip = v })} />
      ${isP && html`<${Check} label=${t('portrait')} value=${dv.portrait} onChange=${v => set(x => { x.portrait = v })} />`}
    </div>

    ${isP && html`<${Slider} label=${t('gain')} value=${Math.round(dv.gain * 100)} min=${0} max=${100} step=${5} unit="%"
      onLive=${v => liveSet(x => { x.gain = v / 100 })} onCommit=${(v, b) => commitField('gain', v / 100, b / 100)} />`}
    ${isP && st && html`<p class="dim">${st.area ? t('img_info', { w: Math.round(st.image.w), h: Math.round(st.image.h), d: +(st.image.depth / 100).toFixed(2), lux: Math.round(st.luxAvg), px: +st.pxcm.toFixed(1) }) : t('no_hit')}</p>`}
    ${!isP && st && html`<p class="dim">${t('sensor_info', { floor: +st.floor.toFixed(1), near: st.floorNear == null ? '–' : +(st.floorNear / 100).toFixed(2) })}</p>`}

    <details class="exact">
      <summary>${t('exact')}</summary>
      <div class="row3">
        <${Text} disabled=${isP && !!dv.unit} label=${t('name')} value=${identity ? identity.name : dv.name} onChange=${v => set(x => { x.name = v.slice(0, 24) || x.name })} />
        <${Num} label="x" value=${dv.x} unit="cm" onChange=${v => set(x => { x.x = v })} />
        <${Num} label="y" value=${dv.y} unit="cm" onChange=${v => set(x => { x.y = v })} />
        <${Num} label=${t('height')} value=${dv.height} unit="cm" min=${0} max=${H} onChange=${v => set(x => { x.height = v })} />
        <${Num} label=${t('yaw')} value=${dv.yaw} unit="°" onChange=${v => set(x => { x.yaw = wrapYaw(v) })} />
        <${Num} label=${t('pitch')} value=${dv.pitch} unit="°" min=${-90} max=${90} onChange=${v => set(x => { x.pitch = v })} />
        <${Num} label=${t('roll')} value=${dv.roll || 0} unit="°" min=${-180} max=${180} onChange=${v => set(x => { x.roll = v })} />
      </div>
    </details>
    <p class="dim small keys">${t('dev_keys')}</p>
    <div class="btns">
      <${Btn} disabled=${full} onClick=${() => { const id = D.newId(isP ? 'p' : 'k'); commit(edit(doc, d => { const c = { ...dv, id, name: dv.name + '′', x: dv.x + 30, y: dv.y + 30 }; if (isP) { delete c.color; delete c.unit; } d[key].push(c) })); setSel({ type: sel.type, id }) }}>${t('duplicate')}<//>
      <${Btn} kind="danger" onClick=${() => { commit(edit(doc, d => { d[key].splice(i, 1) })); setSel(null) }}>${t('delete')}<//>
    </div>
  <//>`
}
