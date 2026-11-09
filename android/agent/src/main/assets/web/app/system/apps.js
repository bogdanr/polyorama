import { html, useState, useEffect } from '../../vendor/preact-htm.js'
import { session, api, on, q } from '../core/api.js'
import { t } from '../core/i18n.js'
import { Icon } from '../core/ui.js'

// ---- Settings: one card per setting, built from GET /api/settings (schema + value + source) -------
// Every card: a leading line icon, a title, the control and a hint. Every change saves at once
// (choices on tap, sliders on release, text on Enter/blur, steppers after a short pause); the card
// shows ✓ and a toast says where it went. Cluster settings reach every wall; the projector block
// below is for the selected unit only (relayed via /api/u/<unit>).

/** One app's icon: our line icon for the apps we know, the app's real icon otherwise. */
export function AppIcon({ app, unit, size = 34 }) {
  const [broken, setBroken] = useState(false)
  if (!app) return null
  if ((app.icon && app.icon !== 'real') || broken) return html`<${Icon} name=${broken ? 'APP' : app.icon.toUpperCase()} size=${size} />`
  return html`<img class="appic" width=${size} height=${size} alt="" decoding="async" onError=${() => setBroken(true)}
    src=${on(unit, '/api/apps/icon?' + q({ package: app.package, token: session }))} />`
}

/** The chooser for one slot: a sheet of every launchable app on the wall, with its icon. */
export function AppPicker({ apps, current, unit, onPick, onClose }) {
  useEffect(() => { const f = e => { if (e.key === 'Escape') onClose() }; addEventListener('keydown', f); return () => removeEventListener('keydown', f) }, [])
  return html`<div class="sheet" onClick=${onClose}>
    <div class="panel" onClick=${e => e.stopPropagation()}>
      <div class="hd"><h2 style="margin:0">${t('web_choose_app')}</h2>
        <button class="btn small" onClick=${onClose}>${t('web_cancel')}</button></div>
      <div class="apps">
        ${current && html`<button class="approw" onClick=${() => onPick('')}>
          <span class="rm">×</span><span class="nm">${t('app_picker_remove')}</span></button>`}
        ${apps.length === 0 ? html`<p class="muted" style="padding:10px 12px">${t('web_no_apps')}</p>`
          : apps.map(a => html`<button class=${'approw' + (a.package === current ? ' on' : '')} onClick=${() => onPick(a.package)}>
            <${AppIcon} app=${a} unit=${unit} size=${28} /><span class="nm">${a.label}</span></button>`)}
      </div>
    </div>
  </div>`
}

/** The Apps page slots of the selected wall: tap a slot, pick an app; saved at once. */
export function AppsSection({ toast, unit, wallName }) {
  const [data, setData] = useState(null)
  const [slots, setSlots] = useState([])
  const [picking, setPicking] = useState(null)
  const [failed, setFailed] = useState(false)
  useEffect(() => {
    setData(null); setFailed(false)
    api(on(unit, '/api/apps')).then(d => { setData(d); setSlots((d.slots || []).map(s => s.package || '')) }).catch(() => setFailed(true))
  }, [unit])
  // The tree already prints the section title ("Apps"), so this renders only the slots.
  const head = html`<p class="muted" style="margin:0 0 10px;font-size:13px">${t('web_apps_hint')}</p>`
  if (failed) return html`${head}<div class="card"><p class="muted" style="margin:0">${t('web_apps_error')}</p></div>`
  if (!data) return null
  const apps = data.apps || []
  const byPkg = Object.fromEntries(apps.map(a => [a.package, a]))
  const choose = async (i, pkg) => {
    const before = slots
    const next = slots.map((p, j) => j === i ? pkg : p)
    setSlots(next); setPicking(null)
    try { await api(on(unit, '/api/launcher'), { method: 'POST', body: { apps: next.join(',') } }); toast(`${t('web_apps_saved')} · ${wallName}`) }
    catch (e) { setSlots(before); toast(e.message, true) }
  }
  return html`<div class="wide appswrap">${head}
    <div class="applist">
      ${slots.map((pkg, i) => {
        const a = byPkg[pkg]
        return html`<div class=${'appitem' + (a ? '' : ' empty')}>
          <button class="appitem-main" onClick=${() => setPicking(i)} title=${a ? a.label : t('card_add_app')}>
            <span class="ic">${a ? html`<${AppIcon} app=${a} unit=${unit} size=${26} />` : html`<span class="plus">+</span>`}</span>
            <span class="nm">${a ? a.label : t('card_add_app')}</span>
            <span class="idx">${i + 1}</span>
          </button>
          ${a && html`<button class="appitem-rm" aria-label=${t('app_picker_remove')} title=${t('app_picker_remove')} onClick=${() => choose(i, '')}>×</button>`}
        </div>`
      })}
    </div></div>
    ${picking != null && html`<${AppPicker} apps=${apps} unit=${unit} current=${slots[picking]}
      onPick=${pkg => choose(picking, pkg)} onClose=${() => setPicking(null)} />`}`
}

/** A section header: line icon, title, an optional one-line explanation and something on the right. */
