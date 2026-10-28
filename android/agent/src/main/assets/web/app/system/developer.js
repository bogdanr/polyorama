// System › Developer (one-app plan): versions, the MCP line for outside AI tools, the `poly` tool
// and where the Studio keeps its AI and asset keys.
import { html, useState } from '../../vendor/preact-htm.js'
import { t } from '../core/i18n.js'
import { Sec } from '../core/controls.js'

export function Developer({ info, cluster, toast }) {
  const host = location.host
  const mcp = `claude mcp add --transport http polyorama http://${host}/mcp --header "Authorization: Bearer <token>"`
  const [copied, setCopied] = useState('')
  const copy = async (id, text) => {
    try { await navigator.clipboard.writeText(text); setCopied(id); setTimeout(() => setCopied(''), 1500) } catch (e) { toast(text) }
  }
  const walls = (cluster?.walls || []).slice().sort((a, b) => (a.wall ?? 99) - (b.wall ?? 99))
  return html`
    <div class="top"><h1>${t('web_pg_developer')}</h1></div>

    <${Sec} icon="APP" title=${t('web_dev_versions')} />
    <div class="card"><table class="devtab"><tbody>
      ${walls.map(w => html`<tr><td>${(w.wall ?? 0) + 1} · ${w.name || w.addr}</td><td>${w.addr}</td>
        <td class="muted">${(w.version || '').replace(/^0\.1-agent-?/, '') || '–'}</td></tr>`)}
      <tr><td colspan="3" class="muted">${info?.app} · ${info?.version} · API v${info?.api_version}</td></tr>
    </tbody></table></div>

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
