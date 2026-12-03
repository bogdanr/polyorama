import { html, useState, useEffect, useRef } from '../../vendor/preact-htm.js'
import { api, post, on, q, session } from '../core/api.js'
import { t } from '../core/i18n.js'
import { Icon, Dialog, Seg } from '../core/ui.js'

// ---- Apps: open an app on one projector, and say which apps are where (owner 2026-12-03) ----------
// One rule everywhere (core AppSync.row): a projector's apps are the ones every projector has, then
// its own. The projector is the one chosen in the top bar. One click on a tile opens the app; the
// "⋯" of a tile says where the app is; "Add app" is one sheet. Nothing is ever uninstalled.

/** One app's icon: our line icon for the apps we know, the app's real icon from [unit] otherwise. */
export function AppIcon({ app, unit, size = 34 }) {
  const [broken, setBroken] = useState(false)
  if ((app.icon && app.icon !== 'real') || broken) return html`<${Icon} name=${broken ? 'APP' : app.icon.toUpperCase()} size=${size} />`
  return html`<img class="appic" width=${size} height=${size} alt="" decoding="async" onError=${() => setBroken(true)}
    src=${on(unit, '/api/apps/icon?' + q({ package: app.package, token: session }))} />`
}

const wallLabel = w => w ? `${(w.wall ?? 0) + 1} · ${w.name}` : ''

export function Apps({ cluster, unit, toast }) {
  const [data, setData] = useState(null), [error, setError] = useState('')
  const [busy, setBusy] = useState(''), [manage, setManage] = useState(null), [adding, setAdding] = useState(false)
  const version = useRef(0)
  const walls = (cluster?.walls || []).filter(w => w.online)
  const wall = (cluster?.walls || []).find(w => w.unit_id === unit), name = wall?.name || ''
  const load = async () => {
    const generation = ++version.current
    try { const d = await api(on(unit, '/api/apps')); if (generation === version.current) { setData(d); setError('') } }
    catch (e) { if (generation === version.current) setError(e.message) }
  }
  useEffect(() => { setData(null); setManage(null); setAdding(false); load(); return () => { version.current++ } }, [unit])
  // An install shows by itself: look again every few seconds while an app is on its way.
  const waiting = data?.pending?.length > 0
  useEffect(() => { if (!waiting) return; const id = setInterval(load, 5000); return () => clearInterval(id) }, [waiting, unit])
  useEffect(() => { if (data) requestAnimationFrame(() => dispatchEvent(new Event('polyorama-page-ready'))) }, [data])

  /** Run [f], then show what the projector has now; a failure is said, never silent. */
  const act = async (id, f, done) => {
    setBusy(id)
    try { const r = await f(); if (r?.ok === false || r?.error) throw new Error(r.error || t('ux_unavailable')); if (done) toast(done); await load() }
    catch (e) { toast(e.message, true) } finally { setBusy('') }
  }
  const open = a => act(a.package, () => post(on(unit, '/api/apps/launch?' + q({ package: a.package }))), t('apps_opened', a.label, name))
    .then(() => dispatchEvent(new Event('polyorama-playback')))
  const close = () => act('close', () => post(on(unit, '/api/apps/close'))).then(() => dispatchEvent(new Event('polyorama-playback')))
  const own = (pkg, add) => post(on(unit, '/api/launcher?' + q(add ? { app_add: pkg } : { app_remove: pkg })))
  // On every projector: the list is the room's; each projector then installs without waiting to be idle.
  const everywhere = async pkg => {
    await post('/api/apps/wanted?' + q({ package: pkg }))
    await Promise.all(walls.map(w => post(on(w.unit_id, '/api/apps/sync?now=1')).catch(() => null)))
  }
  const onlyHere = async a => { await post('/api/apps/wanted?' + q({ package: a.package, on: 0 })); if (!a.state) await own(a.package, true) }
  const remove = async a => { if (a.shared || a.state) await post('/api/apps/wanted?' + q({ package: a.package, on: 0 })); if (!a.state) await own(a.package, false) }

  const row = data?.row || [], pending = data?.pending || []
  const shared = [...row.filter(a => a.shared), ...pending], mine = row.filter(a => !a.shared)
  const tile = a => html`<article key=${a.package} class=${'apptile' + (a.state ? ' pending' : '') + (data.open === a.package ? ' open' : '')}>
    <button class="appopen" disabled=${!!busy} aria-label=${a.state ? a.label + ' · ' + t('apps_state_' + a.state) : t('apps_open', a.label)}
      onClick=${() => a.state ? setManage(a) : open(a)}>
      <span class="appart"><${AppIcon} app=${a} unit=${unit} size=${60} /></span>
      <span class="appname">${a.label}</span>
      ${a.state ? html`<span class="appnote">${t('apps_state_' + a.state)}</span>` : data.open === a.package && html`<span class="appnote on">${t('apps_open_now')}</span>`}
    </button>
    ${data.open === a.package && html`<button class="btn small appclose" disabled=${!!busy} onClick=${close}>${t('ux_close')}</button>`}
    <button class="appmore" aria-label=${a.label + ' · ' + t('ux_options')} title=${t('ux_options')} onClick=${() => setManage(a)}>⋯</button>
  </article>`
  const current = manage && [...row, ...pending].find(a => a.package === manage.package)

  return html`<div class="librarypage appspage">
    <div class="top"><div><h1>${t('ux_apps')}</h1><p class="sub">${name && t('apps_on', wallLabel(wall))}</p></div>
      <button class="btn primary addapp" disabled=${!data} onClick=${() => setAdding(true)}>＋ ${t('card_add_app')}</button></div>
    ${error && !data ? html`<div class="empty-state" role="status"><p>${error}</p><button class="btn" onClick=${load}>${t('ux_retry')}</button></div>`
      : !data ? html`<div class="appgrid" aria-label=${t('ux_loading')}>${[0, 1, 2, 3].map(() => html`<div class="apptile skeleton" />`)}</div>`
      : !shared.length && !mine.length ? html`<div class="empty-state"><${Icon} name="APP" size=${40} /><h2>${t('apps_empty')}</h2><p>${t('apps_empty_hint')}</p>
          <button class="btn primary" onClick=${() => setAdding(true)}>＋ ${t('card_add_app')}</button></div>`
      : html`${shared.length > 0 && html`<section class="appsection shared"><h2>${t('apps_everywhere')}</h2><div class="appgrid">${shared.map(tile)}</div></section>`}
          ${mine.length > 0 && html`<section class="appsection mine"><h2>${t('apps_only', name)}</h2><div class="appgrid">${mine.map(tile)}</div></section>`}`}
    ${current && html`<${Manage} app=${current} unit=${unit} name=${name} busy=${!!busy} onClose=${() => setManage(null)}
      onScope=${all => act('scope', () => all ? everywhere(current.package) : onlyHere(current))}
      onInstall=${() => act('install', () => post(on(unit, '/api/apps/sync?now=1')))}
      onRemove=${() => { setManage(null); act('remove', () => remove(current)) }} />`}
    ${adding && html`<${AddApp} data=${data} unit=${unit} name=${name} walls=${walls} toast=${toast} onClose=${() => setAdding(false)}
      add=${async (a, all) => { all ? await everywhere(a.package) : await own(a.package, true); await load() }} />`}
  </div>`
}

/** One app's place: on every projector or only on this one, or off the list. Saved on tap. */
function Manage({ app, unit, name, busy, onScope, onInstall, onRemove, onClose }) {
  const all = !!(app.shared || app.state)
  return html`<${Dialog} title=${app.label} onClose=${onClose} className="appdialog">
    <div class="appwhere"><span class="appart"><${AppIcon} app=${app} unit=${unit} size=${60} /></span>
      <div><${Seg} value=${all ? 'all' : 'one'} disabled=${busy || !!app.state} options=${[['all', t('apps_scope_all')], ['one', t('apps_scope_one', name)]]} onChange=${v => onScope(v === 'all')} />
        <p class="muted">${app.state ? t('apps_state_' + app.state) : t(all ? 'apps_all_hint' : 'apps_one_hint', name)}</p></div></div>
    <div class="row end">${app.state && app.state !== 'installing' && html`<button class="btn installnow" disabled=${busy} onClick=${onInstall}>${t('apps_install_now')}</button>`}
      <button class="btn removeapp" disabled=${busy} title=${t('apps_remove_hint')} onClick=${onRemove}>${t('apps_remove')}</button></div>
  </${Dialog}>`
}

/** The one place to add an app: for every projector (the suggestions and what any projector has) or for this one. */
function AddApp({ data, unit, name, walls, add, toast, onClose }) {
  const [scope, setScope] = useState('all'), [done, setDone] = useState([]), [busy, setBusy] = useState(''), [others, setOthers] = useState([])
  // The lists are the ones the sheet opened with: an added app stays in its place, ticked.
  const [was] = useState(data)
  // What the other projectors of the room have and this one doesn't: it can be on every projector too.
  useEffect(() => {
    let live = true
    Promise.all(walls.filter(w => w.unit_id !== unit).map(w => api(on(w.unit_id, '/api/apps')).then(d => (d.apps || []).map(a => ({ ...a, from: w.unit_id }))).catch(() => [])))
      .then(lists => { if (live) setOthers(lists.flat()) })
    return () => { live = false }
  }, [unit])
  const listed = new Set([...(was.row || []), ...(was.pending || [])].map(a => a.package))
  const here = (was.apps || []).filter(a => !listed.has(a.package)), have = new Set((was.apps || []).map(a => a.package))
  const suggested = (was.suggested || []).filter(a => !listed.has(a.package) && !have.has(a.package))
  const taken = new Set([...listed, ...have, ...suggested.map(a => a.package)])
  const elsewhere = others.filter((a, i) => !a.system && !taken.has(a.package) && others.findIndex(b => b.package === a.package) === i)
    .sort((a, b) => a.label.localeCompare(b.label))
  const pick = async a => {
    setBusy(a.package)
    try { await add(a, scope === 'all'); setDone(d => [...d, a.package]) } catch (e) { toast(e.message, true) } finally { setBusy('') }
  }
  const group = (title, apps, cls) => apps.length > 0 && html`<h3>${title}</h3><div class=${'apps ' + cls}>${apps.map(a => {
    const added = done.includes(a.package)
    return html`<button key=${a.package} class=${'approw' + (added ? ' on' : '')} disabled=${added || !!busy} onClick=${() => pick(a)}>
      <${AppIcon} app=${a} unit=${a.from || unit} size=${34} /><span class="nm">${a.label}</span><span class="mark" aria-hidden="true">${added ? '✓' : '＋'}</span>
      ${added && html`<span class="sr-only">${t('apps_added')}</span>`}</button>`
  })}</div>`
  const lists = scope === 'all' ? [group(t('apps_suggested'), suggested, 'suggested'), group(t('apps_here'), here, 'here'), group(t('apps_elsewhere'), elsewhere, 'elsewhere')]
    : [group(t('apps_here'), here, 'here')]
  return html`<${Dialog} title=${t('card_add_app')} onClose=${onClose} className="addappdialog">
    <${Seg} value=${scope} options=${[['all', t('apps_scope_all')], ['one', t('apps_scope_one', name)]]} onChange=${setScope} />
    <p class="muted">${t(scope === 'all' ? 'apps_all_hint' : 'apps_one_hint', name)}</p>
    ${lists.some(Boolean) ? lists : html`<p class="muted nothing">${t('apps_nothing_more')}</p>`}
  </${Dialog}>`
}
