// Polyorama Planner – Results tab (plan phase 6): heat-map modes with a legend, room metrics,
// per-device tables, the "What if these were Kinect v2?" card and plain-language warnings that
// select the device they name (planner-ux U6, U13).
import { html } from '../vendor/preact-htm.js'
import { t } from './i18n.js'
import { Card, Seg, Btn, fmt, pct } from './ui.js'
import { legendStops, HEAT_MODES, SCALE_KINDS } from './heat.js'
import { surfaceName, edit } from './panel-room.js'

const rgb = c => `rgb(${c.map(Math.round).join(',')})`

/** "Realistic" (the projectors' coloured light) or "Analyse" with one of the analysis layers. */
export function HeatPicker({ heat, setHeat, scale }) {
  const analyse = heat !== 'none'
  const unit = { lux: 'lux', lum: 'cd/m²', px: 'px/cm' }[heat]
  const bar = stops => html`<div class="bar" style=${'background:linear-gradient(90deg,' + stops.map(([, c]) => rgb(c)).join(',') + ')'}></div>
    <div class="ticks">${stops.map(([v]) => html`<span>${v}</span>`)}<em>${unit}</em></div>`
  const kinds = unit && scale ? SCALE_KINDS.filter(k => scale.byKind[k]) : []
  const stops = legendStops(heat, scale)
  return html`<div class="heat">
    <${Seg} value=${analyse ? 'analyse' : 'real'} onChange=${v => setHeat(v === 'real' ? 'none' : (analyse ? heat : 'lux'))} options=${[['real', t('mode_real')], ['analyse', t('mode_analyse')]]} />
    ${!analyse && html`<p class="dim small">${t('real_tip')}</p>`}
    ${analyse && html`<${Seg} small value=${heat} onChange=${setHeat} options=${HEAT_MODES.filter(m => m !== 'none').map(m => [m, t('heat_' + m)])} />
      <p class="dim small">${t('heat_tip_' + heat)}</p>`}
    ${kinds.length > 0 && html`<div class="legend">${kinds.map(k => html`<div class="lk"><span class="dim">${t('scale_' + k)}</span>${bar(legendStops(heat, scale, k))}</div>`)}</div>`}
    ${analyse && !unit && stops.length > 0 && html`<div class="legend"><div class="chips">${stops.map(([v, c]) => html`<span><i style=${'background:' + rgb(c)}></i>${v}${v === 3 ? '+' : ''}</span>`)}<em>${t(heat === 'count' ? 'legend_count' : 'legend_sensors')}</em></div></div>`}
    ${heat === 'shadow' && html`<div class="legend"><em>${t('legend_shadow')}</em></div>`}
  </div>`
}

function warnText(w) {
  const p = { ...w }
  if (p.surfaces) p.surfaces = p.surfaces.map(surfaceName)
  if (p.kind) p.kind = t('kind_' + p.kind)
  for (const k of ['area', 'ratio', 'lum']) if (typeof p[k] === 'number') p[k] = +p[k].toFixed(k === 'area' ? 2 : 1)
  return t(w.key, p)
}

/** One line per kind of problem: "K-N, K-E, K-S: …" instead of the same sentence per device. */
export function groupWarnings(list) {
  const out = [], byKey = new Map()
  for (const w of list) {
    if (w.name == null) { out.push(w); continue }
    const { name, ...rest } = w
    const k = JSON.stringify(rest)
    const g = byKey.get(k)
    if (g) { g.names.push(name); continue }
    const e = { ...w, names: [name] }
    byKey.set(k, e); out.push(e)
  }
  for (const e of out) if (e.names) { e.name = e.names.join(', '); delete e.names }
  return out
}

/** Device names a warning talks about (name may be "A, B" after grouping; a/b for pairs). */
function namesOf(w) { return [...(w.name ? String(w.name).split(', ') : []), w.a, w.b].filter(Boolean) }

export function ResultsPanel({ doc, res, busy, validation, heat, setHeat, scale, setSel, commit }) {
  const errs = validation.errors
  const head = html`<${Card} title=${t('heat')}><${HeatPicker} heat=${heat} setHeat=${setHeat} scale=${scale} />
    <p class="dim small">${busy ? t('computing') : res ? t('sim_ms', { ms: res.ms, step: res.step }) : ''}</p><//>`
  if (errs.length) return html`${head}<${Card} title=${t('invalid_room')}><ul class="warns">${errs.map(e => html`<li class="err">${t(e.key, e)}</li>`)}</ul><//>`
  if (!res) return head
  if (!doc.projectors.length && !doc.sensors.length) return html`${head}<${Card}><p class="dim">${t('no_devices')}</p><//>`
  const r = res.room
  const W = groupWarnings([...validation.warnings, ...res.warnings])
  const find = n => { const p = doc.projectors.find(x => x.name === n); if (p) return { type: 'projector', id: p.id }; const k = doc.sensors.find(x => x.name === n); return k ? { type: 'sensor', id: k.id } : null }
  const pick = w => { const s = namesOf(w).map(find).find(Boolean); if (s) setSel(s) }
  const allV2 = doc.sensors.length > 0 && doc.sensors.every(s => s.model === 'kinect_v2')
  const switchAll = m => commit(edit(doc, d => { for (const s of d.sensors) s.model = m }))
  return html`${head}
    <${Card} title=${t('warnings') + (W.length ? ` · ${W.length}` : '')} cls=${W.length ? 'has-warn' : ''}>
      ${W.length ? html`<ul class="warns">${W.map(w => { const can = namesOf(w).some(find); return html`<li class=${can ? 'click' : ''} title=${can ? t('warn_click') : ''} onClick=${() => can && pick(w)}>${warnText(w)}</li>` })}</ul>` : html`<p class="dim">${t('no_warnings')}</p>`}
    <//>
    ${doc.projectors.length > 0 && html`<${Card} title=${t('r_room')}>
      <div class="kpis">
        <div><b>${Math.round(r.angle)}°</b><span>${t('r_angle')}</span></div>
        <div><b>${pct(r.perimeterPct)}</b><span>${t('r_perimeter')}</span></div>
        <div><b>${pct(r.wallPct)}</b><span>${t('r_walls')} · ${fmt(r.wallLit, 1)} m²</span></div>
        <div><b>${pct(r.floorPct)}</b><span>${t('r_floor')} · ${fmt(r.floorLit, 2)} m²</span></div>
        ${r.ceilingLit > 0.01 && html`<div><b>${fmt(r.ceilingLit, 2)} m²</b><span>${t('r_ceiling')}</span></div>`}
        <div><b>${fmt(r.overlap, 2)} m²</b><span>${t('r_overlap')}</span></div>
        ${r.objectLit > 0.005 && html`<div><b>${fmt(r.objectLit, 2)} m²</b><span>${t('r_objects')}</span></div>`}
        <div><b>${fmt(r.shadow, 2)} m²</b><span>${t('r_shadow')}</span></div>
      </div>
    <//>
    ${doc.projectors.length > 1 && html`<${Card} title=${t('r_overlaps') + (res.overlaps?.length ? ` · ${res.overlaps.length}` : '')}>
      <p class="dim small">${t('overlaps_tip')}</p>
      ${res.overlaps?.length ? html`<ul class="warns info">${res.overlaps.map(o => html`<li class="click" title=${t('warn_click')} onClick=${() => { const s = find(o.a); if (s) setSel(s) }}>${o.stacked ? t('ov_stacked', { a: o.a, b: o.b, ratio: fmt(o.ratio, 1) }) : t('ov_pair', { a: o.a, b: o.b, area: fmt(o.area, 2), ratio: fmt(o.ratio, 1), where: surfaceName(o.surface) })}</li>`)}</ul>` : html`<p class="dim">${t('ov_none')}</p>`}
      <div class="row"><label class="dim small">${t('blend')}</label>
        <input type="range" min="0" max="30" step="1" value=${doc.settings.blend || 0} onChange=${e => commit(edit(doc, x => { x.settings.blend = +e.target.value }))} />
        <span class="small">${doc.settings.blend || 0} %</span></div>
      <p class="dim small">${t('blend_tip')}</p>
    <//>`}
    <${Card} title=${t('r_projectors')}>
      <div class="tbl"><table>
        <thead><tr><th></th><th>${t('c_image')}</th><th>${t('c_lux')}</th><th>cd/m²</th><th>px/cm</th><th>${t('c_lost')}</th><th>${t('c_gain')}</th></tr></thead>
        <tbody>${res.projectors.map(p => html`<tr onClick=${() => setSel({ type: 'projector', id: p.id })}>
          <td><b>${p.name}</b><br/><span class="dim">${p.modelName} · ${p.main ? surfaceName(p.main) : '–'}</span></td>
          <td>${p.area ? `${Math.round(p.image.w)}×${Math.round(p.image.h)}` : '–'}<br/><span class="dim">${fmt(p.area, 2)} m²</span></td>
          <td>${p.area ? `${Math.round(p.luxMin)} / ${Math.round(p.luxAvg)} / ${Math.round(p.luxMax)}` : '–'}</td>
          <td>${fmt(p.lum, 1)}</td><td>${fmt(p.pxcm, 1)}</td>
          <td>${pct(p.lostFrac + p.blockedFrac)}</td><td>${p.suggestedGain != null ? Math.round(p.suggestedGain * 100) + ' %' : '–'}</td>
        </tr>`)}</tbody>
      </table></div>
    <//>`}
    ${doc.sensors.length > 0 && html`<${Card} title=${t('r_sensors')}>
      <div class="tbl"><table>
        <thead><tr><th></th><th>${t('c_floor')}</th><th>${t('c_body')}</th><th>${t('c_close')}</th></tr></thead>
        <tbody>${res.sensors.map(s => html`<tr onClick=${() => setSel({ type: 'sensor', id: s.id })}>
          <td><b>${s.name}</b><br/><span class="dim">${s.modelName}</span></td>
          <td>${fmt(s.floor, 1)} m²</td>
          <td>${s.slices.map(x => fmt(x.seen, 1)).join(' / ')} m²</td>
          <td>${fmt(s.slices.find(x => x.z === 170)?.close ?? 0, 2)} m²</td>
        </tr>`)}</tbody>
      </table></div>
    <//>
    <${Card} title=${allV2 ? t('r_compare_back') : t('r_compare')}>
      <p class="dim small">${t('compare_tip')}</p>
      <div class="tbl"><table>
        <thead><tr><th></th><th>Kinect v1</th><th>Kinect v2</th></tr></thead>
        <tbody>
          <tr><td>${t('cmp_floor')}</td>${['kinect_v1', 'kinect_v2'].map(k => html`<td>${fmt(res.compare[k]?.floor, 1)} m² (${pct(res.compare[k]?.floorPct)})</td>`)}</tr>
          <tr><td>${t('cmp_volume')}</td>${['kinect_v1', 'kinect_v2'].map(k => html`<td>${pct(res.compare[k]?.volume)}</td>`)}</tr>
          ${[0, 1, 2].map(j => html`<tr><td class="dim">${t('cmp_body', { z: res.compare.kinect_v1?.slices[j]?.z ?? '' })}</td>${['kinect_v1', 'kinect_v2'].map(k => html`<td>${pct(res.compare[k]?.slices[j]?.pct)}</td>`)}</tr>`)}
          <tr><td>${t('cmp_overlap')}</td>${['kinect_v1', 'kinect_v2'].map(k => html`<td>${fmt(res.compare[k]?.slices.find(s => s.z === 100)?.overlap ?? 0, 2)} m²</td>`)}</tr>
        </tbody>
      </table></div>
      <p class="dim small">${t('v2_badge')}</p>
      <div class="btns"><${Btn} kind="sm" onClick=${() => switchAll(allV2 ? 'kinect_v1' : 'kinect_v2')}>${allV2 ? t('switch_v1') : t('switch_v2')}<//></div>
    <//>`}
    <p class="dim small keys">${t('keys')}</p>`
}
