// Polyorama Planner – Devices tab: add / list devices, simulation settings and custom projector
// models (plan 4.1–4.3, planner-ux U6/U7). Adding opens the model picker (model cards); custom
// models live in the document and in this browser's library.
import { html } from '../vendor/preact-htm.js'
import * as D from './kernel/doc.js'
import { displayDoc } from './identity.js'
import { walls, outlinePolygon, segDist, pointInPolygon, deg } from './kernel/geom.js'
import { SENSORS, projectorModel } from './kernel/catalog.js'
import { t } from './i18n.js'
import { Num, Sel, Card, Btn, download, pickFile, fmt } from './ui.js'
import { edit } from './panel-room.js'
import { SENSOR_COLOR } from './heat.js'
import { loadLibrary, saveLibrary } from './inspector.js'
import { spreadSensors } from './kernel/overlap.js'

export { loadLibrary }

/** A new device in the room centre, on a tripod at 120 cm, facing the nearest wall. */
export function newDevice(doc, type, model) {
  const ws = walls(doc.room), poly = outlinePolygon(ws)
  let cx = poly.reduce((s, p) => s + p.x, 0) / poly.length, cy = poly.reduce((s, p) => s + p.y, 0) / poly.length
  if (!pointInPolygon({ x: cx, y: cy }, poly)) { cx = poly[0].x + 50; cy = poly[0].y + 50 }
  const n = doc[type === 'projector' ? 'projectors' : 'sensors'].length
  const c = { x: Math.round(cx + (n % 3) * 20 - 20), y: Math.round(cy + Math.floor(n / 3) * 20) }
  let best = null
  for (const w of ws) for (const f of w.facets) { const s = segDist(c, f.a, f.b); if (!best || s.d < best.d) best = { d: s.d, p: { x: f.a.x + (f.b.x - f.a.x) * s.t, y: f.a.y + (f.b.y - f.a.y) * s.t } } }
  const yaw = best ? Math.round(deg(Math.atan2(best.p.y - c.y, best.p.x - c.x))) : 0
  const base = { id: D.newId(type === 'projector' ? 'p' : 'k'), x: c.x, y: c.y, height: D.STAND_HEIGHT, mount: 'stand', yaw, roll: 0, flip: false }
  if (type === 'projector') return { ...base, name: 'P' + (n + 1), model, pitch: 0, portrait: false, gain: 1, color: D.nextColor(doc.projectors) }
  return { ...base, name: 'K' + (n + 1), model, pitch: -10 }
}

/** Eye toggle (D3): hides a device's lines, light and IR dots in both views (viewing preference). */
function Eye({ id, show, setShow }) {
  if (!show) return ''
  const off = show.hidden.includes(id)
  return html`<button type="button" class=${'eye' + (off ? ' off' : '')} title=${off ? t('eye_show') : t('eye_hide')}
    onClick=${e => { e.stopPropagation(); setShow({ ...show, hidden: off ? show.hidden.filter(x => x !== id) : [...show.hidden, id] }) }}>${off ? '◌' : '👁'}</button>`
}

/** "overlaps K-E · 0.4 m²" under a device row (V3); click selects the partner. */
function OvNote({ dv, type, live, setSel }) {
  const list = live?.byDevice[dv.id]
  if (!list?.length) return ''
  return html`<span class=${'ovnote ' + (type === 'sensor' ? 'k' : 'i')}>${list.map(o => html`<a onClick=${e => { e.stopPropagation(); setSel({ type, id: o.id }) }}>${t('ov_with', { n: o.name, a: fmt(o.area, 1) })}</a>`)}</span>`
}

export function DevicesPanel({ doc, commit, sel, setSel, openModels, show, setShow, live, identities = [] }) {
  const shown = displayDoc(doc, identities)
  const has = doc.room.corners.length >= 3
  const setS = fn => commit(edit(doc, d => fn(d.settings)))
  const fullP = doc.projectors.length >= D.MAX_PROJECTORS, fullS = doc.sensors.length >= D.MAX_SENSORS
  const mountTag = dv => (dv.mount === 'hang' ? t('hang') : t('stand')).toLowerCase()
  return html`
    <${Card} title=${t('projectors') + ` (${doc.projectors.length}/${D.MAX_PROJECTORS})`}>
      <${Btn} kind="pri wide" disabled=${!has || fullP} title=${!has ? t('need_room') : fullP ? t('max_reached', { n: D.MAX_PROJECTORS }) : ''} onClick=${() => openModels('projector', 'new')}>＋ ${t('add_projector')}<//>
      <ul class="list devs">${shown.projectors.map(p => html`
        <li class=${sel?.id === p.id ? 'on' : ''} onClick=${() => setSel({ type: 'projector', id: p.id })}>
          <i class="dot" style=${'background:' + p.color}></i><span>${p.name}${!p.unit ? html` <small class="dim">· ${t('match_unassigned')}</small>` : !identities.some(u => u.unit_id === p.unit) ? html` <small class="warn">· ${t('match_unavailable')}</small>` : ''}</span>
          <span class="dim">${projectorModel(doc, p.model).name} · ${mountTag(p)} ${p.height} cm</span>
          <${Eye} id=${p.id} show=${show} setShow=${setShow} />
          <${OvNote} dv=${p} type="projector" live=${live} setSel=${setSel} /></li>`)}</ul>
    <//>
    <${Card} title=${t('sensors') + ` (${doc.sensors.length}/${D.MAX_SENSORS})`}>
      <${Btn} kind="pri wide" disabled=${!has || fullS} title=${!has ? t('need_room') : fullS ? t('max_reached', { n: D.MAX_SENSORS }) : ''} onClick=${() => openModels('sensor', 'new')}>＋ ${t('add_sensor')}<//>
      <ul class="list devs">${doc.sensors.map(s => html`
        <li class=${sel?.id === s.id ? 'on' : ''} onClick=${() => setSel({ type: 'sensor', id: s.id })}>
          <i class="dot" style=${'background:' + SENSOR_COLOR}></i><span>${s.name}</span>
          <span class="dim">${SENSORS.find(m => m.id === s.model)?.name} · ${mountTag(s)} ${s.height} cm · ${s.pitch}°</span>
          <${Eye} id=${s.id} show=${show} setShow=${setShow} />
          <${OvNote} dv=${s} type="sensor" live=${live} setSel=${setSel} /></li>`)}</ul>
      ${live?.kinect.length > 0 && html`<div class="btns"><${Btn} kind="sm" title=${t('spread_tip')} onClick=${() => { const d = spreadSensors(doc); if (d) commit(D.normalize(d)); else alert(t('spread_none')) }}>${t('spread')}<//></div>`}
    <//>
    <${Card} title=${t('settings')}>
      <${Sel} label=${t('lumens_mode')} value=${doc.settings.lumens} options=${[['estimate', t('lm_estimate')], ['claimed', t('lm_claimed')], ['measured', t('lm_measured')]]} onChange=${v => setS(s => { s.lumens = v })} />
      <${Num} label=${t('ambient')} title=${t('ambient_tip')} value=${doc.settings.ambient_lux} unit="lux" min=${0} step=${5} onChange=${v => setS(s => { s.ambient_lux = v })} />
      <p class="dim small">${t('catalog_note')}</p>
    <//>
    <${CustomModels} doc=${doc} commit=${commit} openModels=${openModels} />`
}

/** The room's custom models (edit opens the same dialog as "Define your own…"), plus model files. */
function CustomModels({ doc, commit, openModels }) {
  const lib = loadLibrary()
  const importModels = async () => {
    const txt = await pickFile()
    if (!txt) return
    try {
      const j = JSON.parse(txt), list = (Array.isArray(j) ? j : j.custom_models || j.models || []).filter(m => m && m.id).map(D.cleanModel)
      if (!list.length) throw new Error('empty')
      saveLibrary([...lib.filter(x => !list.some(m => m.id === x.id)), ...list])
      commit(edit(doc, d => { d.custom_models = [...d.custom_models.filter(x => !list.some(m => m.id === x.id)), ...list] }))
    } catch (e) { alert(t('import_bad')) }
  }
  return html`<${Card} title=${t('custom_models')}>
    <p class="dim small">${t('custom_hint')}</p>
    ${doc.custom_models.length > 0 && html`<ul class="list">${doc.custom_models.map(m => html`<li>
      <span>${m.name}</span><span class="dim">${m.res[0]}×${m.res[1]} · ${m.throw_ratio}:1 · ${m.lumens.estimate} lm</span>
      <${Btn} kind="sm ghost" onClick=${() => openModels('edit', m.id)}>${t('edit')}<//></li>`)}</ul>`}
    <div class="btns">
      <${Btn} kind="sm" onClick=${() => openModels('custom', 'new')}>＋ ${t('define_own')}<//>
      <${Btn} kind="sm" disabled=${!doc.custom_models.length && !lib.length} onClick=${() => download('polyorama-projectors.json', JSON.stringify({ format: 'polyorama.models', custom_models: [...lib, ...doc.custom_models.filter(m => !lib.some(x => x.id === m.id))] }, null, 2))}>${t('export_models')}<//>
      <${Btn} kind="sm" onClick=${importModels}>${t('import_models')}<//>
    </div>
  <//>`
}
