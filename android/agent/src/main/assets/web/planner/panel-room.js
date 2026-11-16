// Polyorama Planner – Room tab and the selection editor (plan phase 2 / 4.3).
import { html, useState } from '../vendor/preact-htm.js'
import * as D from './kernel/doc.js'
import { walls } from './kernel/geom.js'
import { DeviceEditor } from './inspector.js'
import { t } from './i18n.js'
import { Num, Text, Sel, Card, Btn, Seg, fmt } from './ui.js'

/** Clone → edit → normalise: every edit is a fresh document (undo keeps the old one). */
export const edit = (doc, fn) => { const d = JSON.parse(JSON.stringify(doc)); fn(d); return D.normalize(d) }

const matOptions = (doc, withDefault) => [
  ...(withDefault ? [['', t('mat_default')]] : []),
  ...Object.keys(doc.materials).map(k => [k, t('mat_' + k) === 'mat_' + k ? `${k} (${doc.materials[k]})` : t('mat_' + k)]),
]

export function surfaceName(id) {
  if (id === 'floor') return t('floor')
  if (id === 'ceiling') return t('ceiling')
  return t('wall_n', { n: +id.slice(1) + 1 })
}

export function RoomPanel({ doc, commit, setTool, tool, plan }) {
  const [w, setW] = useState(600), [dd, setD] = useState(500), [h, setH] = useState(doc.room.height || 250)
  const [showNew, setShowNew] = useState(false)
  const has = doc.room.corners.length >= 3
  const make = corners => {
    if (has && !confirm(t('confirm_replace'))) return
    plan && (plan.fitted = false)
    commit(D.withRoom(doc, corners, h)); setShowNew(false)
  }
  const shapes = html`
    <div class="row3">
      <${Num} label=${t('width')} value=${w} unit="cm" min=${100} max=${5000} step=${10} onChange=${setW} />
      <${Num} label=${t('depth')} value=${dd} unit="cm" min=${100} max=${5000} step=${10} onChange=${setD} />
      <${Num} label=${t('height')} value=${h} unit="cm" min=${100} max=${1500} step=${5} onChange=${setH} />
    </div>
    <div class="btns">
      <${Btn} kind="pri" onClick=${() => make(D.rectRoom(w, dd))}>▭ ${t('rect')}<//>
      <${Btn} onClick=${() => make(D.lRoom(w, dd))}>⌐ ${t('lshape')}<//>
      <${Btn} onClick=${() => make(D.uRoom(w, dd))}>⊔ ${t('ushape')}<//>
      <${Btn} on=${tool === 'draw'} onClick=${() => { setTool('draw'); setShowNew(false) }}>✎ ${t('draw_own')}<//>
    </div>`
  if (!has) return html`<${Card} title=${t('start_title')} cls="start">${shapes}<p class="dim">${t('hint_empty')}</p><//>`
  const st = D.roomStats(doc), ws = walls(doc.room)
  const set = fn => commit(edit(doc, fn))
  return html`
    <${Card} title=${t('tab_room')} actions=${html`<${Btn} kind="sm" on=${showNew} onClick=${() => setShowNew(!showNew)}>${t('new_shape')}<//>`}>
      ${showNew && html`<div class="sub">${shapes}</div>`}
      <${Text} label=${t('room_name')} value=${doc.name} onChange=${v => set(d => { d.name = v })} />
      <${Num} label=${t('room_height')} value=${doc.room.height} unit="cm" min=${100} max=${1500} step=${5} onChange=${v => set(d => { d.room.height = v })} />
      <p class="dim">${t('stats', { per: +(st.perimeter / 100).toFixed(2), wall: +(st.wall / 1e4).toFixed(1), floor: +(st.floor / 1e4).toFixed(1) })}</p>
    <//>
    <${Card} title=${t('materials')}>
      <${Sel} label=${t('mat_walls')} value=${doc.room.wall_mat} options=${matOptions(doc)} onChange=${v => set(d => { d.room.wall_mat = v })} />
      <${Sel} label=${t('mat_floor')} value=${doc.room.floor_mat} options=${matOptions(doc)} onChange=${v => set(d => { d.room.floor_mat = v })} />
      <${Sel} label=${t('mat_ceiling')} value=${doc.room.ceiling_mat} options=${matOptions(doc)} onChange=${v => set(d => { d.room.ceiling_mat = v })} />
    <//>
    <${Card} title=${t('walls_list')}>
      <ul class="list">${ws.map(w => html`<li><span>${t('wall_n', { n: w.i + 1 })}</span><span class="dim">${fmt(w.length / 100, 2)} m${w.bulge ? ' ⌒' : ''}</span></li>`)}</ul>
    <//>
    <${Card} title=${t('openings')}>
      ${doc.openings.length ? html`<ul class="list">${doc.openings.map(o => html`<li><span>${t('kind_' + o.kind)}</span><span class="dim">${t('wall_n', { n: o.wall + 1 })} · ${o.width} × ${o.height} cm</span></li>`)}</ul>` : html`<p class="dim">${t('none_yet')}</p>`}
    <//>
    <${Card} title=${t('obstacles')}>
      ${doc.obstacles.length ? html`<ul class="list">${doc.obstacles.map(o => html`<li><span>${t('kind_' + o.kind)}</span><span class="dim">${o.zmin}–${o.zmax} cm</span></li>`)}</ul>` : html`<p class="dim">${t('none_yet')}</p>`}
    <//>`
}

/** The editor for whatever is selected (shown above every tab). */
export function SelectionPanel({ doc, sel, setSel, commit, live, aim, setAim, res, openModels, identities, openMatching, differ, follow }) {
  if (!sel) return null
  const set = fn => commit(edit(doc, fn))
  const close = html`<${Btn} kind="sm ghost" title="Esc" onClick=${() => setSel(null)}>✕<//>`
  if (sel.type === 'corner') {
    const c = doc.room.corners[sel.i]
    if (!c) return null
    return html`<${Card} cls="selc" title=${t('sel_corner', { n: sel.i + 1 })} actions=${close}>
      <div class="row2">
        <${Num} label="x" value=${c.x} unit="cm" onChange=${v => set(d => { d.room.corners[sel.i].x = v })} />
        <${Num} label="y" value=${c.y} unit="cm" onChange=${v => set(d => { d.room.corners[sel.i].y = v })} />
      </div>
      <div class="btns"><${Btn} kind="danger" disabled=${doc.room.corners.length <= 3} onClick=${() => { commit(D.deleteCorner(doc, sel.i)); setSel(null) }}>${t('delete')}<//></div>
    <//>`
  }
  if (sel.type === 'wall') {
    const ws = walls(doc.room), w = ws[sel.i]
    if (!w) return null
    const c = doc.room.corners[sel.i]
    return html`<${Card} cls="selc" title=${t('sel_wall', { n: sel.i + 1 })} actions=${close}>
      <div class="row2">
        <${Num} label=${t('length')} value=${Math.round(w.length * 10) / 10} unit="cm" min=${1} disabled=${!!w.bulge} onChange=${v => commit(D.setWallLength(doc, sel.i, v))} />
        <${Num} label=${t('curve')} title=${t('curve_tip')} value=${c.bulge || 0} unit="cm" onChange=${v => set(d => { d.room.corners[sel.i].bulge = v })} />
      </div>
      <${Sel} label=${t('material')} value=${c.mat || ''} options=${matOptions(doc, true)} onChange=${v => set(d => { if (v) d.room.corners[sel.i].mat = v; else delete d.room.corners[sel.i].mat })} />
      <div class="btns">
        <${Btn} onClick=${() => commit(D.splitWall(doc, sel.i, w.length / 2))}>${t('split')}<//>
        ${!!w.bulge && html`<${Btn} onClick=${() => set(d => { d.room.corners[sel.i].bulge = 0 })}>${t('straight')}<//>`}
      </div>
    <//>`
  }
  if (sel.type === 'opening') {
    const i = doc.openings.findIndex(o => o.id === sel.id), o = doc.openings[i]
    if (!o) return null
    const ws = walls(doc.room)
    const up = fn => set(d => fn(d.openings[i]))
    return html`<${Card} cls="selc" title=${t('kind_' + o.kind)} actions=${close}>
      <${Sel} label=${t('kind')} value=${o.kind} options=${D.OPENING_KINDS.map(k => [k, t('kind_' + k)])} onChange=${v => up(x => { x.kind = v })} />
      <${Sel} label=${t('wall')} value=${String(o.wall)} options=${ws.map(w => [String(w.i), t('wall_n', { n: w.i + 1 })])} onChange=${v => up(x => { x.wall = +v; x.offset = 0 })} />
      <div class="row2">
        <${Num} label=${t('offset')} value=${o.offset} unit="cm" min=${0} onChange=${v => up(x => { x.offset = v })} />
        <${Num} label=${t('width')} value=${o.width} unit="cm" min=${5} onChange=${v => up(x => { x.width = v })} />
        <${Num} label=${t('sill')} value=${o.sill} unit="cm" min=${0} onChange=${v => up(x => { x.sill = v })} />
        <${Num} label=${t('height')} value=${o.height} unit="cm" min=${5} onChange=${v => up(x => { x.height = v })} />
      </div>
      <div class="btns"><${Btn} kind="danger" onClick=${() => { set(d => { d.openings.splice(i, 1) }); setSel(null) }}>${t('delete')}<//></div>
    <//>`
  }
  if (sel.type === 'obstacle') {
    const i = doc.obstacles.findIndex(o => o.id === sel.id), o = doc.obstacles[i]
    if (!o) return null
    const up = fn => set(d => fn(d.obstacles[i]))
    return html`<${Card} cls="selc" title=${t('kind_' + o.kind)} actions=${close}>
      <div class="row2">
        <${Sel} label=${t('kind')} value=${o.kind} options=${D.OBSTACLE_KINDS.map(k => [k, t('kind_' + k)])} onChange=${v => up(x => { x.kind = v })} />
        <${Sel} label=${t('shape')} value=${o.shape === 'circle' ? 'circle' : 'rect'} options=${[['rect', t('shape_rect')], ['circle', t('shape_circle')]]} onChange=${v => up(x => { x.shape = v; delete x.pts })} />
        <${Num} label="x" value=${o.x} unit="cm" onChange=${v => up(x => { x.x = v })} />
        <${Num} label="y" value=${o.y} unit="cm" onChange=${v => up(x => { x.y = v })} />
        ${o.shape === 'circle' ? html`<${Num} label=${t('radius')} value=${o.r} unit="cm" min=${1} onChange=${v => up(x => { x.r = v })} />` : html`
          <${Num} label=${t('width')} value=${o.w} unit="cm" min=${1} onChange=${v => up(x => { x.w = v })} />
          <${Num} label=${t('depth')} value=${o.d} unit="cm" min=${1} onChange=${v => up(x => { x.d = v })} />
          <${Num} label=${t('rotation')} value=${o.rot} unit="°" step=${5} onChange=${v => up(x => { x.rot = v })} />`}
        <${Num} label=${t('zmin')} value=${o.zmin} unit="cm" min=${0} max=${doc.room.height} onChange=${v => up(x => { x.zmin = v })} />
        <${Num} label=${o.kind === 'person' ? t('person_height') : t('zmax')} value=${o.zmax} unit="cm" min=${0} max=${doc.room.height} onChange=${v => up(x => { x.zmax = v })} />
        ${o.kind === 'person' && html`<${Num} label=${t('facing')} title=${t('facing_tip')} value=${o.facing || 0} unit="°" step=${15} onChange=${v => up(x => { x.facing = ((v + 540) % 360) - 180 })} />`}
      </div>
      ${o.kind !== 'person' && html`<div class="fh"><label class="dim small">${t('role')}</label>
        <${Seg} small value=${o.role || 'continue'} onChange=${v => up(x => { if (v === 'continue') delete x.role; else x.role = v })} options=${D.ROLES.map(r => [r, t('role_' + r)])} />
        <p class="help">${t('role_tip_' + (o.role || 'continue'))}</p></div>`}
      ${o.kind === 'person' && html`<div class="btns">${[[90, '↑'], [0, '→'], [-90, '↓'], [180, '←']].map(([a, l]) => html`<${Btn} kind="sm" on=${(o.facing || 0) === a} title=${t('facing')} onClick=${() => up(x => { x.facing = a })}>${l}<//>`)}</div>`}
      <div class="btns">
        <${Btn} onClick=${() => { const id = D.newId('b'); set(d => { d.obstacles.push({ ...o, id, x: o.x + 40, y: o.y + 40 }) }); setSel({ type: 'obstacle', id }) }}>${t('duplicate')}<//>
        <${Btn} kind="danger" onClick=${() => { set(d => { d.obstacles.splice(i, 1) }); setSel(null) }}>${t('delete')}<//>
      </div>
    <//>`
  }
  if (sel.type === 'viewer') {
    const v = doc.settings.viewer || res?.room.viewer || { x: 0, y: 0, z: 160 }
    const up = fn => set(d => { d.settings.viewer = { ...v }; fn(d.settings.viewer) })
    return html`<${Card} cls="selc" title=${t('sel_viewer')} actions=${close}>
      <div class="row3">
        <${Num} label="x" value=${v.x} unit="cm" onChange=${x => up(o => { o.x = x })} />
        <${Num} label="y" value=${v.y} unit="cm" onChange=${x => up(o => { o.y = x })} />
        <${Num} label=${t('height')} value=${v.z} unit="cm" min=${0} max=${doc.room.height} onChange=${x => up(o => { o.z = x })} />
      </div>
      <div class="btns"><${Btn} onClick=${() => set(d => { d.settings.viewer = null })}>${t('viewer_reset')}<//></div>
    <//>`
  }
  if (sel.type === 'surface') {
    const key = sel.id === 'floor' ? 'floor_mat' : 'ceiling_mat'
    return html`<${Card} cls="selc" title=${surfaceName(sel.id)} actions=${close}>
      <${Sel} label=${t('material')} value=${doc.room[key]} options=${matOptions(doc)} onChange=${v => set(d => { d.room[key] = v })} />
    <//>`
  }
  if (sel.type === 'projector' || sel.type === 'sensor') return html`<${DeviceEditor} ...${{ doc, sel, setSel, commit, live, aim, setAim, res, openModels, close, identities, openMatching, differ, follow }} />`
  return null
}
