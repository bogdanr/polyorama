// Ferestre / Windows (plan camera-windows v1, owner 2026-12-11): live cameras as windows on the walls. The home's
// cameras (from the NVR, the catalog, or typed in) and, for each projector, where its windows sit and how they look.
import { html, useState, useEffect, useRef, useCallback } from '../../vendor/preact-htm.js'
import { api, post, q, session, checked } from '../core/api.js'
import { t, LANG } from '../core/i18n.js'
import { Dialog, Icon, Seg, accentVar } from '../core/ui.js'

const MIN = 0.08
const n3 = v => Math.round(v * 1000) / 1000
const clamp = (v, a, b) => Math.min(b, Math.max(a, v))
// Every camera has one: the NVR's still, or a picture the projector takes from the stream (kept 10 minutes).
const stillOf = s => s ? '/api/windows/still?' + q({ source: s.id, token: session || undefined }) : ''
const wallName = w => t('win_wall_n', (w.wall ?? 0) + 1) + (w.name ? ' · ' + w.name : '')
// A pane's box on the wall preview, in % from the top left (the pane's x, y are its centre, -1..1, y up).
const boxOf = p => p.style === 'full' ? { left: 0, top: 0, width: 100, height: 100 }
  : { left: ((p.x + 1) / 2 - p.w / 2) * 100, top: ((1 - p.y) / 2 - p.h / 2) * 100, width: p.w * 100, height: p.h * 100 }

// The home's own: the NVR's, or typed in without a place in the world (Source.home).
const isHome = s => s.origin === 'nvr' || (s.origin === 'own' && !s.place && !s.tz)
// Home's order: the numbered ones first, then by name (HomeWindows.sorted).
const homeOrder = (a, b) => (a.order || 1e9) - (b.order || 1e9) || a.name.localeCompare(b.name)

export function WindowsPage({ cluster, toast, roomName }) {
  const walls = cluster?.walls || []
  const [data, setData] = useState(null), [error, setError] = useState(''), [scene, setScene] = useState(null)
  const [dialog, setDialog] = useState(null), [busy, setBusy] = useState(false)
  const load = useCallback(async () => {
    try { setData(checked(await api('/api/windows'))); setError('') } catch (e) { setError(e.message) }
    try { setScene(await api('/api/scene')) } catch (e) { /* the scene's state is a nicety */ }
  }, [])
  useEffect(() => {
    load()
    const f = () => load()
    addEventListener('polyorama-windows', f)
    return () => removeEventListener('polyorama-windows', f)
  }, [])
  if (!data) return html`<div class="empty-state"><p role="status">${error || t('win_loading')}</p><button class="btn" onClick=${load}>${t('win_retry')}</button></div>`
  const sources = data.sources || [], byId = Object.fromEntries(sources.map(s => [s.id, s]))
  const running = scene?.running && scene?.scene === 'windows'
  const start = async place => {
    setBusy(true)
    try { if (typeof place === 'string') checked(await post('/api/windows/place?' + q({ id: place })))
      if (running) return await load()
      const r = await post('/api/scene?' + q({ id: 'windows' })); if (r?.error) throw new Error(r.error); toast(t('win_started')); await load() }
    catch (e) { toast(e.message, true) } finally { setBusy(false) }
  }
  const stop = async () => { try { await post('/api/scene?stop=1'); await load() } catch (e) { toast(e.message, true) } }
  const places = data.places || [], anyOpen = !!(data.open_walls || []).length
  const panesOn = places.length || sources.some(isHome) || walls.filter(w => (data.walls?.[w.unit_id] || []).length).length
  return html`<div class="windowspage">
    <div class="top"><div><div class="eyebrow">${roomName || t('win_room')} / ${t('ux_library')}</div><h1>${t('scene_windows')}</h1>
      <p class="sub">${t('win_sub')}</p></div>
      <div class="row">${running && html`<button class="btn" onClick=${async () => {
          // Every wall's at once; OK on the remote opens only the active wall's.
          try { const r = checked(await post('/api/windows/open?' + q({ on: anyOpen ? 0 : 1, units: 'all' }))); setData({ ...data, open_walls: r.open ? r.units : [] }) } catch (e) { toast(e.message, true) }
        }}>${anyOpen ? t('win_shut') : t('win_open')}</button>`}
        ${running ? html`<button class="btn" onClick=${stop}>${t('win_stop')}</button>`
        : html`<button class="btn primary" disabled=${busy || !panesOn} onClick=${() => start()}><${Icon} name="WINDOW" size=${18}/> ${t('win_start')}</button>`}</div></div>
    ${!panesOn && html`<p class="medianotice">${t('win_none_yet')}</p>`}

    <${Places} data=${data} byId=${byId} walls=${walls} running=${running} busy=${busy} toast=${toast} onGo=${start} onSaved=${load}/>

    <section class="winsources"><div class="mediaheading"><div><h2>${t('win_cameras')} <span class="muted">${sources.length}</span></h2>
      <p class="muted small">${t('win_cameras_hint')}</p></div>
      <div class="row"><button class="btn small" onClick=${() => setDialog({ kind: 'frigate' })}>${t('win_add_nvr')}</button>
        <button class="btn small" onClick=${() => setDialog({ kind: 'catalog' })}>${t('win_add_catalog')}</button>
        <button class="btn small primary" onClick=${() => setDialog({ kind: 'edit', source: null })}>${t('win_add_own')}</button></div></div>
      ${!sources.length ? html`<p class="muted">${t('win_no_cameras')}</p>` : html`<div class="winsourcelist">${sources.map(s => html`<article class="winsource" key=${s.id}>
        <div class="winthumb"><${Icon} name="WINDOW" size=${34}/><img src=${stillOf(s)} alt="" loading="lazy" onError=${e => { e.target.style.display = 'none' }}/></div>
        <div class="winsourceinfo"><b>${s.name}</b><small class="muted">${[t('win_origin_' + s.origin), s.place].filter(Boolean).join(' · ')}${s.main ? ' · ' + t('win_has_main') : ''}${s.sound ? '' : ' · ' + t('win_silent')}</small>
          <code class="winaddr">${s.steps?.length ? t('win_found_by_steps') : s.url}</code></div>
        <div class="row"><button class="btn small" onClick=${() => setDialog({ kind: 'edit', source: s })}>${t('win_edit')}</button>
          <button class="btn small danger" onClick=${async () => {
            if (!confirm(t('win_delete_confirm', s.name))) return
            try { checked(await post('/api/windows/source?' + q({ id: s.id, delete: 1 }))); toast(t('win_deleted', s.name)); load() } catch (e) { toast(e.message, true) }
          }}>${t('win_delete')}</button></div></article>`)}</div>`}
    </section>

    <h2 class="wallsheading">${t('win_walls')}</h2>
    <p class="muted small wallssub">${places.length ? t('win_own_hint') + ' ' : ''}${t('win_walls_hint')}</p>
    <div class="winwalls">${walls.map(w => html`<${WallWindows} key=${w.unit_id} wall=${w} panes=${data.walls?.[w.unit_id] || []} sources=${sources} byId=${byId}
      max=${data.max_panes || 4} toast=${toast} onSaved=${load}/>`)}</div>

    <${OverlayTest} walls=${walls} sources=${sources} toast=${toast} here=${data.here}/>

    ${dialog?.kind === 'frigate' && html`<${FrigateDialog} url=${data.frigate} toast=${toast} onClose=${changed => { setDialog(null); if (changed) load() }}/>`}
    ${dialog?.kind === 'catalog' && html`<${CatalogDialog} toast=${toast} onClose=${changed => { setDialog(null); if (changed) load() }}/>`}
    ${dialog?.kind === 'edit' && html`<${SourceDialog} source=${dialog.source} toast=${toast} onClose=${changed => { setDialog(null); if (changed) load() }}/>`}
  </div>`
}

const SURFACES = ['front', 'left', 'right', 'back', 'ceiling', 'floor']

/** Where the whole room goes: a card for each place, and which projector shows its front, sides and ceiling. */
function Places({ data, byId, walls, running, busy, toast, onGo, onSaved }) {
  const places = data.places || [], own = (data.sources || []).some(isHome) || Object.values(data.walls || {}).some(p => p.length)
  const cams = (data.sources || []).filter(isHome).sort(homeOrder), off = data.home_off || [], lead1 = cams.find(s => !off.includes(s.id))
  const fromCatalog = async () => {
    try { const r = checked(await post('/api/windows/places?' + q({ catalog: 'all' }))); toast(t('win_places_added', (r.added || []).length)); onSaved() } catch (e) { toast(e.message, true) }
  }
  const role = async (s, unit) => { try { checked(await post('/api/windows/roles?' + q({ [s]: unit }))); onSaved() } catch (e) { toast(e.message, true) } }
  const why = p => !p.in_season ? t('win_place_season') : !p.lit ? t(p.light === 'day' ? 'win_place_dark' : 'win_place_day') : ''
  const used = SURFACES.filter(s => places.some(p => p.walls?.[s]))
  const nameOf = u => { const w = walls.find(x => x.unit_id === u); return w ? wallName(w) : '' }
  const here = id => running && data.place === id
  return html`<section class="winplaces"><div class="mediaheading"><div><h2>${t('win_places')}</h2><p class="muted small">${t('win_places_hint')}</p></div>
      ${!places.length && html`<button class="btn small primary" onClick=${fromCatalog}>${t('win_places_get')}</button>`}</div>
    ${(!!places.length || own) && html`<div class="winplacelist">${places.map(p => {
      const lead = (p.walls?.front || Object.values(p.walls || {})[0] || [])[0]
      return html`<button key=${p.id} class=${'winplace' + (here(p.id) ? ' on' : '')} aria-pressed=${here(p.id)} disabled=${busy} onClick=${() => onGo(p.id)}>
        <span class="winplacepic"><img src=${stillOf(byId[lead?.source])} alt="" loading="lazy" onError=${e => { e.target.style.display = 'none' }}/></span>
        <b>${LANG === 'ro' && p.name_ro ? p.name_ro : p.name}</b><small class="muted">${here(p.id) ? t('win_place_here') : why(p) || t('win_place_good')}</small></button>`
    })}
      ${own && html`<button class=${'winplace' + (here('own') ? ' on' : '')} aria-pressed=${here('own')} disabled=${busy} onClick=${() => onGo('own')}>
        <span class="winplacepic">${lead1 ? html`<img src=${stillOf(lead1)} alt="" loading="lazy" onError=${e => { e.target.style.display = 'none' }}/>` : html`<${Icon} name="WINDOW" size=${34}/>`}</span><b>${t('win_place_own')}</b><small class="muted">${here('own') ? t('win_place_here') : t('win_place_own_hint')}</small></button>`}</div>
    ${!!off.length && html`<p class="medianotice" role="status">${t('win_home_off', cams.filter(s => off.includes(s.id)).map(s => s.name).join(', '))}</p>`}
    <div class="row wrap winroles">${used.map(s => html`<label class="f" key=${s}>${t('win_role_' + s)}<select value=${data.roles_chosen?.[s] || ''} onChange=${e => role(s, e.target.value)}>
      <option value="">${t('win_role_auto')}${!data.roles_chosen?.[s] && data.roles?.[s] ? ' (' + nameOf(data.roles[s]) + ')' : ''}</option>
      <option value="-">${t('win_role_none')}</option>${walls.map(w => html`<option value=${w.unit_id}>${wallName(w)}</option>`)}</select></label>`)}</div>`}
  </section>`
}

/** One projector's windows: drag a window to move it, its corner to size it; below, the selected one's camera and look. */
function WallWindows({ wall, panes: saved, sources, byId, max, toast, onSaved }) {
  const [panes, setPanes] = useState(saved), [sel, setSel] = useState(0), [busy, setBusy] = useState(false)
  const box = useRef(null), drag = useRef(null), mine = useRef(false)
  // Somebody else's save (another page, another wall): taken unless this page is in the middle of its own.
  useEffect(() => { if (!drag.current && !mine.current) setPanes(saved) }, [JSON.stringify(saved)])
  const save = async next => {
    mine.current = true; setBusy(true)
    try { checked(await post('/api/windows/wall?' + q({ unit: wall.unit_id, panes: JSON.stringify(next.map(p => ({ ...p, x: n3(p.x), y: n3(p.y), w: n3(p.w), h: n3(p.h) }))) }))); onSaved?.() }
    catch (e) { toast(e.message, true); setPanes(saved) }
    finally { mine.current = false; setBusy(false) }
  }
  const change = (i, patch, now = true) => {
    const next = panes.map((p, k) => k === i ? { ...p, ...patch } : p)
    setPanes(next)
    if (now) save(next)
  }
  const at = e => { const b = box.current.getBoundingClientRect(); return [(e.clientX - b.left) / b.width, (e.clientY - b.top) / b.height] }
  const down = (e, i, how) => {
    if (e.button != null && e.button > 0) return
    e.preventDefault(); e.stopPropagation(); setSel(i)
    if (panes[i].style === 'full') return // the whole wall: nothing to move
    try { box.current.setPointerCapture(e.pointerId) } catch (x) { /* older browsers */ }
    drag.current = { i, how, p0: at(e), from: { ...panes[i] } }
  }
  const move = e => {
    const d = drag.current
    if (!d) return
    const [x, y] = at(e), f = d.from
    if (d.how === 'move') {
      const nx = clamp(f.x + (x - d.p0[0]) * 2, -1, 1), ny = clamp(f.y - (y - d.p0[1]) * 2, -1, 1)
      change(d.i, { x: nx, y: ny }, false)
    } else {
      // The corner pulls the bottom right; the top left stays.
      const left = (f.x + 1) / 2 - f.w / 2, top = (1 - f.y) / 2 - f.h / 2
      const w = clamp(x - left, MIN, 1 - left), h = clamp(y - top, MIN, 1 - top)
      change(d.i, { w, h, x: (left + w / 2) * 2 - 1, y: 1 - (top + h / 2) * 2 }, false)
    }
  }
  const up = () => { if (drag.current) { drag.current = null; save(panes) } }
  const add = id => {
    if (!id || panes.length >= max) return
    // An aquarium gets a porthole (square, so it is round), anything else a window.
    const under = byId[id]?.underwater
    const next = [...panes, { source: id, x: 0, y: 0.05, w: under ? 0.36 : 0.42, h: under ? 0.64 : 0.56, style: under ? 'porthole' : 'pvc', sound: true, quality: 'auto' }]
    setSel(next.length - 1); setPanes(next); save(next)
  }
  const remove = i => { const next = panes.filter((_, k) => k !== i); setSel(0); setPanes(next); save(next) }
  const p = panes[sel], src = p && byId[p.source]
  return html`<article class="winwall" style=${'--accent:' + accentVar(wall.wall ?? 0)}>
    <header><span class="eyebrow wallnum"><i/>${wallName(wall)}</span>${!wall.online && html`<span class="muted small">${t('win_offline')}</span>`}</header>
    <div class="placewall winbox" ref=${box} onPointerMove=${move} onPointerUp=${up} onPointerCancel=${up}>
      ${panes.map((pn, i) => {
        const b = boxOf(pn), s = byId[pn.source]
        return html`<div key=${i} class=${'winpane ' + pn.style + (i === sel ? ' sel' : '')} tabindex="0" role="group" aria-label=${s?.name || pn.source}
          onPointerDown=${e => down(e, i, 'move')} onFocus=${() => setSel(i)}
          style=${`left:${b.left}%;top:${b.top}%;width:${b.width}%;height:${b.height}%;${s ? `background-image:url(${stillOf(s)})` : ''}`}>
          <span>${s?.name || pn.source}</span>${pn.style !== 'full' && html`<i onPointerDown=${e => down(e, i, 'size')}/>`}</div>`
      })}
    </div>
    ${p ? html`<div class="winpaneedit">
      <label class="f">${t('win_camera')}<select value=${p.source} onChange=${e => change(sel, { source: e.target.value })}>${sources.map(s => html`<option value=${s.id}>${s.name}</option>`)}</select></label>
      <div class="f">${t('win_look')}<${Seg} small value=${p.style} options=${[['pvc', t('win_style_pvc')], ['porthole', t('win_style_porthole')], ['monitor', t('win_style_monitor')], ['full', t('win_style_full')]]} onChange=${v => change(sel, { style: v })}/></div>
      <label class="check"><input type="checkbox" checked=${p.sound} disabled=${src && !src.sound} onChange=${e => change(sel, { sound: e.target.checked })}/> ${t('win_sound')}</label>
      ${src?.main && html`<label class="f">${t('win_stream')}<select value=${p.quality} onChange=${e => change(sel, { quality: e.target.value })}>
        <option value="auto">${t('win_stream_auto')}</option><option value="sub">${t('win_stream_sub')}</option><option value="main">${t('win_stream_main')}</option></select></label>`}
      <button class="btn small danger" disabled=${busy} onClick=${() => remove(sel)}>${t('win_remove')}</button>
    </div>` : html`<p class="muted small">${t('win_wall_empty')}</p>`}
    ${panes.length < max && sources.length > 0 && html`<label class="f winadd">${t('win_add_window')}<select value="" disabled=${busy} onChange=${e => { add(e.target.value); e.target.value = '' }}>
      <option value="">${t('win_pick_camera')}</option>${sources.map(s => html`<option value=${s.id}>${s.name}</option>`)}</select></label>`}
  </article>`
}

/** The NVR's cameras (Frigate, the room's Cameras connection): pick and add; added ones get their new addresses. */
function FrigateDialog({ url, toast, onClose }) {
  const [d, setD] = useState(null), [pick, setPick] = useState({}), [busy, setBusy] = useState(false)
  useEffect(() => { api('/api/windows/frigate').then(r => { setD(r); setPick(Object.fromEntries((r.cameras || []).filter(c => !c.added).map(c => [c.name, true]))) }).catch(e => setD({ error: e.message })) }, [])
  const go = async () => {
    setBusy(true)
    try {
      const names = Object.keys(pick).filter(k => pick[k])
      const r = checked(await post('/api/windows/frigate?' + q({ names: names.join(',') })))
      toast(t('win_nvr_done', (r.added || []).length, (r.updated || []).length)); onClose(true)
    } catch (e) { toast(e.message, true); setBusy(false) }
  }
  const cams = d?.cameras || []
  return html`<${Dialog} title=${t('win_add_nvr')} onClose=${() => onClose(false)}>
    ${!d ? html`<p role="status">${t('win_loading')}</p>` : !d.ok ? html`<p class="medianotice" role="alert">${d.error}</p><p class="muted small">${t('win_nvr_where')}</p>` : html`
      <p class="muted small">${t('win_nvr_from', d.url || url || '')}</p>
      <div class="winpicklist">${cams.map(c => html`<label class="check"><input type="checkbox" checked=${!!pick[c.name]} onChange=${e => setPick({ ...pick, [c.name]: e.target.checked })}/>
        <b>${c.label}</b> <small class="muted">${c.main ? t('win_two_streams') : t('win_one_stream')}${c.added ? ' · ' + t('win_added') : ''}</small></label>`)}</div>
      <div class="row end"><button class="btn" onClick=${() => onClose(false)}>${t('win_cancel')}</button>
        <button class="btn primary" disabled=${busy || !Object.values(pick).some(Boolean)} onClick=${go}>${t('win_add')}</button></div>`}
  </${Dialog}>`
}

/** The public catalog: cameras from around the world chosen for how they look, not how sharp they are. */
function CatalogDialog({ toast, onClose }) {
  const [d, setD] = useState(null), [pick, setPick] = useState({}), [busy, setBusy] = useState(false)
  useEffect(() => { api('/api/windows/catalog').then(setD).catch(e => setD({ error: e.message })) }, [])
  const go = async () => {
    setBusy(true)
    try { const r = checked(await post('/api/windows/catalog?' + q({ ids: Object.keys(pick).filter(k => pick[k]).join(',') }))); toast(t('win_catalog_done', (r.added || []).length)); onClose(true) }
    catch (e) { toast(e.message, true); setBusy(false) }
  }
  return html`<${Dialog} title=${t('win_add_catalog')} onClose=${() => onClose(false)}>
    ${!d ? html`<p role="status">${t('win_loading')}</p>` : !d.ok ? html`<p class="medianotice">${t('win_catalog_none')}</p>` : html`
      <div class="winpicklist">${(d.sources || []).map(s => html`<label class="check"><input type="checkbox" disabled=${s.added} checked=${s.added || !!pick[s.id]} onChange=${e => setPick({ ...pick, [s.id]: e.target.checked })}/>
        <b>${s.name}</b> <small class="muted">${s.place}${s.added ? ' · ' + t('win_added') : ''}</small></label>`)}</div>
      <div class="row end"><button class="btn" onClick=${() => onClose(false)}>${t('win_cancel')}</button>
        <button class="btn primary" disabled=${busy || !Object.values(pick).some(Boolean)} onClick=${go}>${t('win_add')}</button></div>`}
  </${Dialog}>`
}

/** A camera typed in (an RTSP or HLS address), or one already here changed. A password stays hidden: saving it back keeps it. */
function SourceDialog({ source, toast, onClose }) {
  const s = source || {}
  const [f, setF] = useState({ name: s.name || '', url: s.url || '', main: s.main || '', place: s.place || '', sound: s.sound ?? true, order: s.order || '', look: s.look || '' })
  const [busy, setBusy] = useState(false)
  const set = k => e => setF({ ...f, [k]: e.target.type === 'checkbox' ? e.target.checked : e.target.value })
  const save = async e => {
    e?.preventDefault()
    setBusy(true)
    try {
      checked(await post('/api/windows/source', { id: s.id || undefined, name: f.name.trim(), url: s.steps?.length ? undefined : f.url.trim(), main: f.main.trim(), place: f.place.trim(), sound: f.sound ? 1 : 0, ...(source && isHome(s) ? { order: f.order || 0, look: f.look } : {}) }))
      toast(t('win_saved', f.name)); onClose(true)
    } catch (err) { toast(err.message, true); setBusy(false) }
  }
  return html`<${Dialog} title=${source ? t('win_edit_title', s.name) : t('win_add_own')} onClose=${() => onClose(false)}>
    <form class="winform" onSubmit=${save}>
      <label class="f">${t('win_f_name')}<input value=${f.name} maxlength="60" required onInput=${set('name')}/></label>
      ${s.steps?.length ? html`<p class="muted small">${t('win_found_by_steps')}</p>` : html`<label class="f">${t('win_f_url')}<input value=${f.url} required placeholder="rtsp://… / https://….m3u8" onInput=${set('url')}/></label>`}
      <label class="f">${t('win_f_main')}<input value=${f.main} placeholder=${t('win_f_optional')} onInput=${set('main')}/></label>
      <label class="f">${t('win_f_place')}<input value=${f.place} maxlength="60" placeholder=${t('win_f_optional')} onInput=${set('place')}/></label>
      ${source && isHome(s) && html`<div class="row wrap"><label class="f">${t('win_f_order')}<input type="number" min="0" max="99" value=${f.order} placeholder=${t('win_f_optional')} onInput=${set('order')}/></label>
        <label class="f">${t('win_f_look')}<select value=${f.look} onChange=${set('look')}><option value="">${t('win_look_auto')}</option>
          <option value="monitor">${t('win_style_monitor')}</option><option value="porthole">${t('win_style_porthole')}</option></select></label></div>
        <p class="muted small">${t('win_f_order_hint')}</p>`}
      <label class="check"><input type="checkbox" checked=${f.sound} onChange=${set('sound')}/> ${t('win_f_sound')}</label>
      <p class="muted small">${t('win_f_hint')}</p>
      <div class="row end"><button type="button" class="btn" onClick=${() => onClose(false)}>${t('win_cancel')}</button><button class="btn primary" disabled=${busy || !f.name.trim()}>${t('win_save')}</button></div>
    </form>
  </${Dialog}>`
}

/** What Home Assistant does on a ring: a camera over everything for 10 s. Tried from here on one wall. */
function OverlayTest({ walls, sources, toast, here }) {
  const [src, setSrc] = useState(''), [unit, setUnit] = useState(''), [busy, setBusy] = useState(false)
  const go = async () => {
    setBusy(true)
    try { const r = checked(await post('/api/windows/show?' + q({ source: src || sources[0]?.id, units: unit || walls[0]?.unit_id, s: 10 }))); toast(t('win_overlay_shown', (r.units || []).length)) }
    catch (e) { toast(e.message, true) } finally { setBusy(false) }
  }
  return html`<section class="winoverlay"><div class="mediaheading"><div><h2>${t('win_overlay_title')}</h2>
    <p class="muted small">${t('win_overlay_hint')}</p></div></div>
    <div class="row wrap"><label class="f">${t('win_camera')}<select value=${src} onChange=${e => setSrc(e.target.value)}>${sources.map(s => html`<option value=${s.id}>${s.name}</option>`)}</select></label>
      <label class="f">${t('win_on_wall')}<select value=${unit} onChange=${e => setUnit(e.target.value)}>${walls.map(w => html`<option value=${w.unit_id}>${wallName(w)}</option>`)}</select></label>
      <button class="btn" disabled=${busy || !sources.length} onClick=${go}>${t('win_overlay_try')}</button></div>
    <pre class="winyaml">action: polyorama.show_camera
data:
  camera: camera.intercom        # ${t('win_overlay_or')} source: backyard
  duration: 10
target:
  device_id: …                  # ${t('win_overlay_walls')}</pre>
  </section>`
}
