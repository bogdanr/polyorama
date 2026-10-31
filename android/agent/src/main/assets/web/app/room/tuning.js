import { html, useState, useEffect } from '../../vendor/preact-htm.js'
import { api, post, setTuningSession } from '../core/api.js'
import { t } from '../core/i18n.js'
import { Icon } from '../core/ui.js'
import { Room } from './quick.js'
import { ProjectorCalib } from './projector.js'

// Snapshot/ownership lives on the projector, not in the tab. Refreshing is recoverable.
export function Tuning(props) {
  const [session, setSession] = useState(null), [error, setError] = useState(''), [busy, setBusy] = useState(false)
  const load = () => api('/api/room/tuning').then(s => { setSession(s); setTuningSession(s.active ? s.session : '') }).catch(e => setError(e.status === 404 ? t('ux_live_required') : e.message))
  useEffect(() => { load(); return () => setTuningSession('') }, [props.roomId])
  const change = async action => {
    setBusy(true); setError('')
    try { const s = await post('/api/room/tuning', { action, session: session?.session, source: props.embedded && props.query?.get('source') !== 'plan' ? 'current' : undefined }); if (s?.error) throw new Error(s.error); if (action === 'keep' && s.result === 'draft') props.toast(t('ux_tuning_draft')); setSession(s); props.onSession?.(s); setTuningSession(s.active ? s.session : ''); dispatchEvent(new Event('polyorama-room')) }
    catch (e) { setError(e.message) } finally { setBusy(false) }
  }
  // Placing the projectors (tilt, keystone off, focus) comes before and during the live session: always shown, above the room.
  const projectors = html`<section class="pjsection"><h2>${t('pj_title')}</h2><p class="muted">${t('pj_hint')}</p>
    <div class="calibrationgrid">${(props.cluster?.walls || []).filter(w => w.online).map(w => html`<${ProjectorCalib} key=${w.unit_id} w=${w} toast=${props.toast} />`)}</div></section>`
  return html`<div class=${'tuningworkspace' + (props.embedded ? ' embedded' : '')}><div class="top"><div><p class="eyebrow">${props.roomName}</p><h1>${t('ux_alignment')}</h1><p class="sub">${t('ux_live_hint')}</p></div></div>
    ${error && html`<p role="alert" class="err-text">${error}</p>`}
    ${session?.active ? html`<div class="tuningbanner" role="status"><${Icon} name="KEYSTONE" size=${24} /><b>${t('ux_live_active')}</b><span class="grow" />
      <button class="btn small" disabled=${busy} onClick=${() => change('revert')}>${t('ux_revert')}</button><button class="btn small primary" disabled=${busy} onClick=${() => change('keep')}>${t('ux_keep')}</button></div>
      ${projectors}<p class="muted">${t('ux_plan_hint')} ${t('ux_advanced_saved')}</p><${Room} ...${props} mode="adv" alignmentPatterns=${true} />`
      : html`<section class="empty-state"><${Icon} name="KEYSTONE" size=${48} /><p>${t(props.query?.get('source') === 'plan' ? 'setup_from_plan' : 'ux_live_hint')}</p>
        ${session?.detailed_saved && html`<p>${t('ux_saved')} · ${t('ux_detailed')}</p>`}
        <button class="btn primary" disabled=${busy || !session} onClick=${() => change('start')}>${t('ux_live_start')}</button></section>${projectors}`}
  </div>`
}
