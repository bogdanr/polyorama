import { html } from '../../vendor/preact-htm.js'
import { on, post, q, summarize } from '../core/api.js'
import { t } from '../core/i18n.js'
import { Icon, Tile, accentVar } from '../core/ui.js'

// ---- Walls / cluster -----------------------------------------------------------------------------

export function Walls({ cluster, reload, toast, unit, pick }) {
  const group = async (action) => { const r = await post('/api/cluster?' + q({ action })); toast(summarize(r), !r?.ok); reload() }
  const one = async (w, id) => {
    try { const r = await post(on(w.unit_id, '/api/actions/run?' + q({ id }))); toast(`${w.name}: ${summarize(r)}`, !r?.ok) } catch (e) { toast(e.message, true) }
    reload()
  }
  const walls = (cluster?.walls || []).slice().sort((a, b) => (a.wall ?? 99) - (b.wall ?? 99))
  return html`
    <div class="top"><div><h1>${t('web_nav_walls')}</h1>
      <p class="sub">${t('web_cluster')} · ${walls.filter(w => w.online).length}/${walls.length} · ${cluster?.cluster_id?.slice(0, 6) || ''}</p></div></div>
    <h2>${t('web_all_walls')}</h2>
    <div class="grid tiles">
      <${Tile} icon="SUN" label=${t('card_wake_all')} hint=${t('card_wake_all_hint')} onClick=${() => group('wake')} />
      <${Tile} icon="POWER_ALL" label=${t('card_standby_all')} hint=${t('web_guard_hint')} onClick=${() => group('standby')} />
      <${Tile} icon="IDENTIFY" label=${t('card_identify')} hint=${t('card_identify_hint')} onClick=${() => group('identify')} />
    </div>
    <h2>${t('st_wall')}</h2>
    <div class="grid">${walls.map(w => html`<${WallCard} w=${w} selected=${w.unit_id === unit} onRun=${id => one(w, id)}
      onConfigure=${() => pick(w.unit_id, 'settings')} />`)}</div>`
}

// Standby plan v3: the guard has no modes; `ok` or the problem (members older than v3 say "mode <m>").
export const guardOk = w => !w.guard || w.guard === 'ok' || w.guard === 'mode active'

export function WallCard({ w, selected, onRun, onConfigure }) {
  const me = w.unit === 'self'
  const awake = w.interactive
  return html`<div class=${'card wall' + (w.online ? '' : ' off') + (selected ? ' lit' : '')} style=${`--accent:${accentVar(w.wall ?? 0)}`}>
    <div class="head">
      <div class="num">${w.online ? (w.wall ?? 0) + 1 : '–'}</div>
      <div><div class="title">${w.name || w.addr || w.unit}</div>
        <div class="meta">${me ? t('web_this_wall') + ' · ' : ''}${w.addr || ''}${w.version ? ' · ' + w.version.replace(/^0\.1-agent-?/, '') : ''}</div></div>
    </div>
    <div class="row">
      ${!w.online ? html`<span class="pill alert">${t('web_offline')}</span>`
        : html`${awake != null && html`<span class=${'pill' + (awake ? ' on' : '')}>${awake ? t('web_awake') : t('web_asleep')}</span>`}
               ${w.guard && html`<span class=${'pill' + (guardOk(w) ? ' on' : ' alert')} title=${w.guard}>${t('st_guard')}: ${guardOk(w) ? 'ok' : '!'}</span>`}`}
    </div>
    ${w.online && html`<div class="row">
        <button class="btn small" onClick=${() => onRun('wake')}><${Icon} name="SUN" size=${18} />${t('act_wake')}</button>
        <button class="btn small" disabled=${!guardOk(w)} title=${guardOk(w) ? t('web_guard_hint') : w.guard} onClick=${() => onRun('standby')}><${Icon} name="POWER" size=${18} />${t('act_standby')}</button>
        <button class="btn small" onClick=${() => onRun('identify')}><${Icon} name="IDENTIFY" size=${18} />${t('card_identify')}</button>
        <button class="btn small primary" onClick=${onConfigure}><${Icon} name="GEAR" size=${18} />${t('web_configure')}</button>
      </div>`}
  </div>`
}
