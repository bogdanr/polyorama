import { html } from '../../vendor/preact-htm.js'
import { t } from './i18n.js'
const size = n => n >= 1073741824 ? (n / 1073741824).toFixed(1) + ' GB' : Math.round(n / 1048576) + ' MB'
export function DiskUsage({ storage, compact = false }) {
  if (!storage) return html`<span class="muted small">${t('disk_unavailable')}</span>`
  const b = storage.breakdown, full = b?.status === 'ok'
  const total = full ? b.total_bytes : storage.total_mb * 1048576
  const free = full ? b.free_bytes : storage.free_mb * 1048576
  if (!(total > 0) || !Number.isFinite(free)) return html`<span class="muted small">${t('disk_unavailable')}</span>`
  const entries = full ? [['disk_polyorama', b.polyorama_bytes, '#63c9c2'], ['disk_apps', b.other_apps_bytes, '#7899c8'], ['disk_other', b.os_other_bytes, '#777d88'], ['disk_free', free, '#292e38']]
    : [['disk_used', total - free, '#7899c8'], ['disk_free', free, '#292e38']]
  const label = entries.map(([k, n]) => t(k) + ': ' + size(n)).join(' · ')
  const stale = full && Date.now() - b.sampled_ms > 120000
  return html`<div class=${'diskusage mediastorage' + (compact ? ' diskcompact' : '')}><div class="diskcaption"><span>${size(free)} ${t('disk_free').toLocaleLowerCase()}</span><span>${size(total)}</span></div>
    <div class="disksegments" role="img" aria-label=${label} title=${label}>${entries.map(([k, n, color]) => html`<i style=${`width:${Math.max(0, n / total * 100)}%;background:${color}`} />`)}</div>
    <div class="disklegend">${entries.map(([k, n, color]) => html`<span><i style=${`background:${color}`}/>${t(k)} ${size(n)}</span>`)}</div>
    ${(!full || stale) && html`<small class="muted">${t(stale ? 'disk_last_known' : 'disk_breakdown_unavailable')}</small>`}</div>`
}
