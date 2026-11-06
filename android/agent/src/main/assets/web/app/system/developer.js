// System › Developer (one-app plan): versions, the MCP line for outside AI tools, the `poly` tool
// and where the Studio keeps its AI and asset keys.
import { html, useState, useEffect } from '../../vendor/preact-htm.js'
import { api, post } from '../core/api.js'
import { t } from '../core/i18n.js'
import { Sec } from '../core/controls.js'

export function Developer({ info, cluster, toast }) {
  const host = location.host
  const mcp = `claude mcp add --transport http polyorama http://${host}/mcp --header "Authorization: Bearer <token>"`
  const [copied, setCopied] = useState('')
  const copy = async (id, text) => {
    try { await navigator.clipboard.writeText(text); setCopied(id); setTimeout(() => setCopied(''), 1500) } catch (e) { toast(text) }
  }
  // Software update (plan updates-v1): this wall's state, Check now, Install now.
  const [upd, setUpd] = useState(null)
  const [updBusy, setUpdBusy] = useState(false)
  useEffect(() => { api('/api/update').then(setUpd).catch(() => {}) }, [])
  const updAct = async (what) => {
    setUpdBusy(true)
    try {
      const r = await post('/api/update/' + what)
      if (what === 'check') setUpd(r)
      else { toast(r?.error || (r?.result === 'confirm at the wall' ? t('web_upd_wall_confirm') : r?.result || 'ok')); api('/api/update').then(setUpd).catch(() => {}) }
    } catch (e) { toast(String(e.message || e)) }
    setUpdBusy(false)
  }
  const newer = upd?.available_code && upd.available_code > upd.installed_code
  const walls = (cluster?.walls || []).slice().sort((a, b) => (a.wall ?? 99) - (b.wall ?? 99))
  return html`
    <div class="top"><h1>${t('web_pg_developer')}</h1></div>

    <${Sec} icon="APP" title=${t('web_dev_versions')} />
    <div class="card"><table class="devtab"><tbody>
      ${walls.map(w => html`<tr><td>${(w.wall ?? 0) + 1} · ${w.name || w.addr}</td><td>${w.addr}</td>
        <td class="muted">${(w.version || '').replace(/^0\.1-agent-?/, '') || '–'}</td></tr>`)}
      <tr><td colspan="3" class="muted">${info?.app} · ${info?.version} · API v${info?.api_version}</td></tr>
    </tbody></table></div>

    <${Sec} icon="APP" title=${t('web_upd_title')} sub=${t('note_updates')} />
    <div class="card"><table class="devtab"><tbody>
      <tr><td>${t('web_upd_installed')}</td><td class="muted">${upd?.installed || '–'}</td></tr>
      <tr><td>${t('web_upd_available')}</td><td class="muted">${newer ? upd.available + (upd.why ? ' · ' + upd.why : '') : t('web_upd_none')}${upd?.error ? ' · ' + upd.error : ''}</td></tr>
      ${newer && (upd.notes || []).map(n => html`<tr><td></td><td class="muted">${n}</td></tr>`)}
    </tbody></table>
      <div class="row" style="margin-top:10px">
        <button class="btn small" disabled=${updBusy} onClick=${() => updAct('check')}>${t('web_upd_check')}</button>
        ${newer && html`<button class="btn small" disabled=${updBusy || !!upd.busy} onClick=${() => updAct('install')}>${t('web_upd_install')}</button>`}
        <a class="btn small" href="#/system/settings">${t('cs_updates')} ›</a></div></div>

    <${Sec} icon="GLOBE" title=${t('web_dev_mcp')} sub=${t('web_dev_mcp_hint')} />
    <div class="card"><code class="devcode">${mcp}</code>
      <div class="row" style="margin-top:10px">
        <button class="btn small" onClick=${() => copy('mcp', mcp)}>${copied === 'mcp' ? '✓' : t('web_dev_copy')}</button>
        <a class="btn small" href="#/system/security">${t('web_pg_security')} ›</a></div></div>

    <${Sec} icon="SPARK" title=${t('web_dev_studio')} sub=${t('web_dev_studio_hint')} />
    <div class="card"><a class="btn small" href="#/library/moods?drawer=connections">${t('web_dev_studio_open')} ›</a></div>

    <${Sec} icon="GRID" title=${t('web_dev_poly')} sub=${t('web_dev_poly_hint')} />
    <div class="card"><code class="devcode">android/tools/poly serve                       # ${t('web_dev_poly_auto')}
android/tools/poly serve --proxy http://${host} # ${t('web_dev_poly_proxy')}
android/tools/poly serve --offline              # ${t('web_dev_poly_offline')}</code></div>`
}
