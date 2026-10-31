import { html, useState, useEffect } from '../vendor/preact-htm.js'
import { t } from './i18n.js'
import { Btn } from './ui.js'
import { matchProjector, projectorColor, projectorLabel } from './identity.js'
import { call, easyLayout } from './roomlink.js'
import * as D from './kernel/doc.js'

function MatchRow({ unit, doc, units, commit, select, selected, place, disabled, predicted, activeUnit }) {
  const linked = doc.projectors.filter(p => p.unit === unit.unit_id)
  const current = linked[0]?.id || ''
  const [choice, setChoice] = useState(current), [confirm, setConfirm] = useState(false)
  const [error, setError] = useState(''), [identifying, setIdentifying] = useState(false)
  useEffect(() => { setChoice(current); setConfirm(false) }, [current])
  const marker = doc.projectors.find(p => p.id === choice)
  const other = marker?.unit && marker.unit !== unit.unit_id ? units.find(u => u.unit_id === marker.unit) : null
  const duplicate = linked.length > 1
  const needsMove = !!(current && choice !== current || marker?.unit && marker.unit !== unit.unit_id || duplicate)
  const apply = () => {
    try {
      commit(matchProjector(doc, choice, unit.unit_id, units, true))
      select({ type: 'projector', id: choice }); setConfirm(false); setError('')
    } catch (e) { setError(e.message) }
  }
  const identify = async () => {
    setIdentifying(true); setError('')
    try {
      const r = await call('/api/actions/run?' + new URLSearchParams({ id: 'identify', target: 'unit:' + unit.unit_id }), {})
      if (r.ok === false) throw new Error(r.error || r.result || t('match_identify_failed'))
    } catch (e) { setError(e.message) }
    finally { setIdentifying(false) }
  }
  return html`<section class=${'matchrow' + (activeUnit === unit.unit_id || selected?.id === current && current ? ' active' : '')} style=${'--identity:' + projectorColor(unit.number)}>
    <div class="matchhead"><button type="button" class="matchunit" disabled=${!current} onClick=${() => select({ type: 'projector', id: current })}>
      <b class="matchnumber">${unit.number}</b><span><strong>${unit.name}</strong><small>${t(current ? 'match_linked' : 'match_not_placed')} · ${t(unit.online ? 'match_online' : 'match_offline')}</small></span></button>
      <${Btn} kind="sm" disabled=${disabled || !unit.online || identifying} onClick=${identify}>${t(identifying ? 'match_identifying' : 'match_identify')}<//></div>
    <label class="f"><span>${t('match_marker')}</span><select value=${choice} disabled=${disabled} onChange=${e => { setChoice(e.target.value); setConfirm(false) }}>
      <option value="">${t('match_choose')}</option>${doc.projectors.map(p => {
        const u = units.find(u => u.unit_id === p.unit)
        return html`<option value=${p.id}>${p.name} · ${u ? projectorLabel(u) : t(p.unit ? 'match_unavailable' : 'match_unassigned')}</option>`
      })}</select></label>
    <div class="btns">
      <${Btn} kind="pri sm" disabled=${disabled || !choice || choice === current && !duplicate} onClick=${() => needsMove ? setConfirm(true) : apply()}>${t('match_link')}<//>
      ${current && html`<${Btn} kind="sm" disabled=${disabled} onClick=${() => { let next = doc; for (const p of linked) next = matchProjector(next, p.id, '', units); commit(next) }}>${t('match_unlink')}<//>`}
      ${!current && place && html`<${Btn} kind="sm" disabled=${disabled || doc.projectors.length >= D.MAX_PROJECTORS || doc.room.corners.length < 3} onClick=${() => place(unit.unit_id)}>＋ ${t('match_add')}<//>`}
    </div>
    ${confirm && html`<div class="matchconfirm"><p>${t('match_move', { from: linked.map(p => p.name).join(', ') || '—', to: marker?.name || '', other: other ? projectorLabel(other) : '—' })}</p><div class="btns"><${Btn} kind="pri sm" onClick=${apply}>${t('match_move_link')}<//><${Btn} kind="sm" onClick=${() => setConfirm(false)}>${t('cancel')}<//></div></div>`}
    ${current && html`<p class="dim small">${t('match_destination')}: ${t('surf_' + unit.surface)}${predicted ? html` · ${t('match_predicts')}: ${t('surf_' + predicted.surface)}` : ''}</p>`}
    ${duplicate && html`<p class="warn small">${t('match_duplicate')}</p>`}
    ${error && html`<p class="warn" role="alert">${error}</p>`}
  </section>`
}

export function MatchingPanel({ doc, room, commit, sel, setSel, place, open, setOpen, disabled, stale, activeUnit }) {
  const units = room?.projectors || []
  let predicted = []
  try { predicted = easyLayout(doc).spots } catch (_) { /* no complete physical room yet */ }
  const missing = doc.projectors.filter(p => p.unit && !units.some(u => u.unit_id === p.unit))
  const unassigned = doc.projectors.filter(p => !p.unit)
  const matched = units.filter(u => doc.projectors.some(p => p.unit === u.unit_id)).length
  return html`<details class="matchpanel" open=${open} onToggle=${e => setOpen?.(e.currentTarget.open)}>
    <summary>${t('match_title')} <span class="dim">${matched}/${units.length}</span></summary>
    <p class="dim small">${t('match_hint')}</p>
    ${!room && html`<p role="status">${t('match_loading')}</p>`}
    ${stale && html`<p class="warn small" role="status">${t('match_stale')}</p>`}
    ${[...units].sort((a,b) => a.number-b.number).map(u => html`<${MatchRow} key=${u.unit_id} activeUnit=${activeUnit} unit=${u} units=${units} doc=${doc} commit=${commit} select=${setSel} selected=${sel} place=${place} disabled=${disabled || stale} predicted=${predicted.find(p => p.unit === u.unit_id)}/>`)}
    ${unassigned.length > 0 && html`<p class="dim small">${t('match_unassigned')}: ${unassigned.map(p => html`<button type="button" class="lnk" onClick=${() => setSel({ type: 'projector', id: p.id })}>${p.name} </button>`)}</p>`}
    ${missing.map(p => html`<div class="matchrow"><strong>${p.name}</strong><p class="warn small">${t('match_unavailable')}</p><${Btn} kind="sm" disabled=${disabled || stale} onClick=${() => commit(matchProjector(doc, p.id, '', units))}>${t('match_unlink')}<//></div>`)}
  </details>`
}
