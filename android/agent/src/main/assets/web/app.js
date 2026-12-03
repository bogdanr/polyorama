// Polyorama web UI (plan web-ui W4, cluster plan C6, one-app plan): Preact + htm, no build step.
// Talks only to the unit that serves it; that unit relays calls for any other member
// (`/api/u/<unit>/…`) and streams every member's events (`/api/events?scope=cluster`), so one
// address configures them all. This file is the shell: five sections (Now, Play, Library, Room,
// System), hash routes `#/<section>/<page>`, the header and the event stream. Each page is its
// own module under app/, loaded the first time it is opened.
import { html, render, useState, useEffect, useRef, useCallback } from './vendor/preact-htm.js'
import { t, pickLang, setLang, setStr, LANG } from './app/core/i18n.js'
import { api, on, q, post, session, setSession, setSelf, setOnUnauthorized, SELF, authHeaders, setApiContext } from './app/core/api.js'
import { isOffline, drafts, applyDraft, discardDraft, forgetRestricted } from './app/core/offline.js'
import { Icon, Bars, accentVar, setWallColors } from './app/core/ui.js'
import { Login } from './app/shell/login.js'
import { normHistory } from './app/system/status.js'
import { loadColls } from './app/library/photos.js'
import { loadArts } from './app/library/art.js'
import { kinectShown } from './app/room/sensors.js'
import { AdultButton, loadAdult } from './app/core/adult.js'

// ---- Routes ------------------------------------------------------------------------------------
// One entry per page: [id, icon, label key, module, export, extra props]. `kinect: true` pages only
// show when some member has a Kinect.

import { SECTIONS, LEGACY, HOME, parseRoute } from './app/shell/routes.js'
import { NowPlaying } from './app/now/home.js'
import { Dialog } from './app/core/ui.js'
export const go = path => { location.hash = '#/' + path }
const OFFLINE_OK = ['room/plan', 'room/setup', 'studio/workspace', 'studio/organize', 'library/browse', 'library/scenes', 'library/art', 'library/shows', 'library/light', 'library/music', 'library/instruments', 'settings/developer']

// Page modules, loaded on first visit and kept.
const MODS = {}
function usePageModule(file) {
  const [mod, setMod] = useState(MODS[file] || null)
  const [err, setErr] = useState(null)
  useEffect(() => {
    if (!file) { setMod(null); return }
    if (MODS[file]) { setMod(MODS[file]); return }
    setMod(null); setErr(null)
    let dead = false
    import('./app/' + file).then(m => { MODS[file] = m; if (!dead) setMod(m) }).catch(e => { console.error(e); if (!dead) setErr(e) })
    return () => { dead = true }
  }, [file])
  return [mod, err]
}

function Page({ route, props }) {
  const [, , , file, name, extra = {}] = route.page
  const [mod, err] = usePageModule(file)
  useEffect(() => { if (mod) requestAnimationFrame(() => dispatchEvent(new Event('polyorama-page-ready'))) }, [mod, route.path])
  if (err) return html`<div class="muted">${err.message}</div>`
  if (!mod) return html`<div class="muted">…</div>`
  const C = mod[name]
  const { kinect, titleKey, wide, ...rest } = extra
  return html`<${C} key=${route.path + ":" + props.roomId} ...${props} ...${rest} title=${titleKey ? t(titleKey) : undefined} query=${route.query} />`
}

// ---- Offline: what you see, and what waits for a projector (core/offline.js) ---------------------

const DRAFT_LABEL = { plan: 'web_draft_plan', presets: 'web_draft_presets', art: 'web_draft_art', settings: 'web_draft_settings', fav: 'web_draft_fav', mood: 'web_draft_mood' }

function Pending({ list, toast, refresh }) {
  const [open, setOpen] = useState(false)
  const [busy, setBusy] = useState(false)
  if (!list.length) return null
  const name = d => t(DRAFT_LABEL[d.label] || d.label) + (d.name ? ` · ${d.name}` : '')
  const one = async d => {
    const r = await applyDraft(d, authHeaders())
    if (r === 'conflict') { toast(t('web_draft_conflict'), true); location.hash = '#/room/plan' }
    return r
  }
  const all = async () => {
    setBusy(true)
    try { for (const d of list) if (await one(d) === 'conflict') break; toast(t('web_done')) }
    catch (e) { toast(e.message, true) } finally { setBusy(false); refresh() }
  }
  return html`<div class="pending" role="region" aria-label=${t('web_pending')}>
    <div class="prow"><b>${t('web_pending_n', list.length)}</b><span class="muted">${list.map(name).join(' · ')}</span>
      <span class="grow" /><button class="btn small" onClick=${() => setOpen(!open)}>${open ? t('web_pending_hide') : t('web_pending_review')}</button>
      <button class="btn small primary" disabled=${busy} onClick=${all}>${t('web_pending_apply')}</button></div>
    ${open && html`<ul class="plist">${list.map(d => html`<li><span>${name(d)}</span>
      <button class="btn small" disabled=${busy} onClick=${async () => { try { await one(d); toast(t('web_done')) } catch (e) { toast(e.message, true) } refresh() }}>${t('web_pending_apply_one')}</button>
      <button class="btn small danger" disabled=${busy} onClick=${() => { if (confirm(t('web_pending_discard') + '?')) { discardDraft(d); refresh() } }}>${t('web_pending_discard')}</button></li>`)}</ul>`}
  </div>`
}

// ---- App ---------------------------------------------------------------------------------------

const UNIT_KEY = 'polyorama.unit'

function App() {
  const [ready, setReady] = useState(false)
  const [needLogin, setNeedLogin] = useState(false)
  const [route, setRoute] = useState(parseRoute)
  const [info, setInfo] = useState(null)
  const [cluster, setCluster0] = useState(null)
  const setCluster = c => { if (c) setWallColors(c.colors); setCluster0(c) }
  const [rooms, setRooms] = useState(null)
  const [selectedRoom, setSelectedRoom] = useState(() => sessionStorage.getItem('polyorama.room') || '')
  const [moreOpen, setMoreOpen] = useState(false)
  const [searchOpen, setSearchOpen] = useState(false)
  // Add a room straight from the room picker: choosing "＋ Add room" swaps the select for a name field.
  const [addingRoom, setAddingRoom] = useState(false)
  const [newRoomName, setNewRoomName] = useState('')
  // Fold the sidebar to an icon rail for more room (desktop; remembered).
  const [navMin, setNavMin] = useState(() => { try { return localStorage.getItem('polyorama.nav') === 'min' } catch (e) { return false } })
  const toggleNav = () => setNavMin(v => { const n = !v; try { localStorage.setItem('polyorama.nav', n ? 'min' : 'full') } catch (e) {} return n })
  const [toolQuery, setToolQuery] = useState('')
  const [actions, setActions] = useState(null)
  const [presets, setPresets] = useState(null)
  const [launcher, setLauncher] = useState(null)
  const [tele, setTele] = useState(null)
  // Status page v1: every member's latest telemetry and normalised history, by unit id.
  const [teles, setTeles] = useState({})
  const [hists, setHists] = useState({})
  const [nets, setNets] = useState({})
  const [live, setLive] = useState(false)
  // Kinect lab: every member's `kinect` summary, by unit id (cluster state, then events).
  const [kinects, setKinects] = useState({})
  const [toastMsg, setToast] = useState(null)
  // No projector answers (core/offline.js): last-known pages, design work as drafts.
  const [off, setOff] = useState(isOffline())
  const [pending, setPending] = useState(drafts())
  // Focus: the big editors (3D plan, Studio) without the navigation, full screen where allowed.
  const [focus, setFocusS] = useState(false)
  const setFocus = v => {
    setFocusS(v)
    const d = document
    if (v) d.documentElement.requestFullscreen?.().catch(() => {})
    else if (d.fullscreenElement) d.exitFullscreen?.().catch(() => {})
  }
  useEffect(() => {
    const f = () => { if (!document.fullscreenElement) setFocusS(false) }
    document.addEventListener('fullscreenchange', f)
    return () => document.removeEventListener('fullscreenchange', f)
  }, [])
  // The projector the per-unit pages show (its settings). '' = the one serving the page.
  const [unit, setUnit] = useState(sessionStorage.getItem(UNIT_KEY) || '')
  const unitRef = useRef(unit)
  const clusterRef = useRef(null)
  clusterRef.current = cluster
  const toastTimer = useRef(0)
  const roomId = selectedRoom || rooms?.self_room || ''
  const roomWalls = (cluster?.walls || []).filter(w => !roomId || (w.room || rooms?.self_room) === roomId)
  const chosen = roomWalls.find(w => w.unit_id === (unit || SELF))
  const roomUnit = chosen?.online ? chosen.unit_id : roomWalls.find(w => w.online)?.unit_id || ''
  setApiContext({ home: info?.cluster_id, room: roomId, unit: roomUnit, unavailable: !!rooms && !roomUnit })
  const roomName = rooms?.rooms?.find(r => r.id === roomId)?.name || ''
  const selectRoom = id => {
    sessionStorage.setItem('polyorama.room', id); setSelectedRoom(id)
    const next = (cluster?.walls || []).find(w => w.room === id && w.online)
    unitRef.current = next?.unit_id || ''; setUnit(next?.unit_id || '')
    sessionStorage.removeItem(UNIT_KEY)
  }
  const createRoom = async () => {
    const nm = newRoomName.trim(); if (!nm) return
    try {
      await post('/api/rooms?' + q({ op: 'create', name: nm }))
      const r = await api('/api/rooms'); setRooms(r)
      setAddingRoom(false); setNewRoomName('')
      const made = r.rooms.find(x => x.name === nm)
      if (made) selectRoom(made.id)
      toast(t('web_done'))
    } catch (e) { toast(e.message, true) }
  }


  const toast = useCallback((msg, err = false) => {
    clearTimeout(toastTimer.current)
    setToast({ msg, err })
    toastTimer.current = setTimeout(() => setToast(null), err ? 7000 : 3500)
  }, [])

  // The page speaks the walls' language; "auto" there = this browser's language.
  setLang(pickLang(launcher?.lang))
  document.documentElement.lang = LANG

  const reload = useCallback(async () => {
    const safe = p => p.catch(e => { console.warn(e); return null })
    const [i, c, a, p, r] = await Promise.all([api('/api/info'), safe(api('/api/cluster')), safe(api('/api/actions')), safe(api('/api/presets')), safe(api('/api/rooms'))])
    setInfo(i); if (c) setCluster(c); if (a) setActions(a); if (p) setPresets(p); if (r) setRooms(r)
    loadColls().catch(() => {}) // collection names for the gallery's scene options
    loadArts().catch(() => {}) // and the art collections' titles
    loadAdult().catch(() => {}) // the 18+ lock (adult lock plan v3)
    setSelf(i?.unit_id)
    // A stored choice that left the cluster: back to this unit.
    if (c && unitRef.current && !c.walls.some(w => w.unit_id === unitRef.current)) pick('')
    return i
  }, [])

  // Per-unit data of the selected projector (through the relay when it isn't this one).
  const loadUnit = useCallback(async () => {
    const u = unitRef.current
    const [l, tl] = await Promise.all([api(on(u, '/api/launcher')).catch(() => null), api(on(u, '/api/telemetry')).catch(() => null)])
    if (u !== unitRef.current) return
    setLauncher(l); setTele(tl)
    document.documentElement.style.setProperty('--accent', accentVar(l?.wall ?? 0))
  }, [])
  // Status page: every member's cached telemetry (one call), then each one's history through the
  // relay. A member that doesn't answer keeps what it had (its lines end where it went away).
  const loadStatus = useCallback(async () => {
    if (document.hidden) return
    const st = await api('/api/cluster/state').catch(() => null)
    if (!st) return
    const ms = st.members || []
    setTeles(m => { const o = { ...m }; for (const x of ms) if (x.telemetry) o[x.unit_id] = x.telemetry; return o })
    const got = await Promise.all(ms.filter(x => x.online).map(async x => {
      const t0 = Date.now()
      try {
        const h = await api(on(x.unit_id, '/api/history?minutes=1440'))
        // Unit clock -> this browser's, taken at the middle of the round trip.
        const off = h?.now_ms ? (t0 + Date.now()) / 2 - h.now_ms : 0
        return [x.unit_id, normHistory(h, off)]
      } catch (e) { return [x.unit_id, undefined] }
    }))
    setHists(m => { const o = { ...m }; for (const [u, h] of got) if (h !== undefined) o[u] = h; return o })
    // Connection state of every wall (plan connection-diagnostics 4.1); live updates come as `net` events.
    const ns = await Promise.all(ms.filter(x => x.online).map(x => api(on(x.unit_id, '/api/net')).then(n => [x.unit_id, n]).catch(() => [x.unit_id, undefined])))
    setNets(m => { const o = { ...m }; for (const [u, n] of ns) if (n) o[u] = n; return o })
  }, [])

  const pick = useCallback((u, goTo) => {
    const v = u === SELF ? '' : (u || '')
    unitRef.current = v; setUnit(v)
    if (v) sessionStorage.setItem(UNIT_KEY, v); else sessionStorage.removeItem(UNIT_KEY)
    setTele(null)
    loadUnit()
    if (goTo) location.hash = LEGACY[goTo] ? '#/' + LEGACY[goTo] : goTo
  }, [])

  // Boot: strings, then whether a PIN is needed and whether our session still works.
  useEffect(() => {
    setOnUnauthorized(() => { setSession(''); setNeedLogin(true) })
    ;(async () => {
      try { setStr(await (await fetch('i18n.json')).json()) } catch (e) { /* keys as text */ }
      const i = await api('/api/info').catch(() => null)
      if (i?.auth?.pin_set) {
        const ok = session && await api('/api/auth').then(() => true).catch(() => false)
        if (!ok) { setNeedLogin(true); setReady(true); return }
      }
      await reload().catch(e => { if (!e.offline) toast(e.message, true) })
      loadUnit()
      api('/api/cluster/state').then(st => setKinects(Object.fromEntries((st?.members || []).filter(x => x.kinect).map(x => [x.unit_id, x.kinect])))).catch(() => {})
      setReady(true)
    })()
  }, [])

  // Live: one cluster-wide event stream ({unit_id, data}); reconnects by itself (retry: 5000).
  useEffect(() => {
    if (!ready || needLogin) return
    const es = new EventSource('/api/events?' + q({ scope: 'cluster', token: session }))
    es.onopen = () => setLive(true)
    es.onerror = () => setLive(false)
    const mine = u => u === (unitRef.current || SELF)
    const ev = (name, f) => es.addEventListener(name, e => { try { const m = JSON.parse(e.data); f(m.data, m.unit_id) } catch (x) { console.warn(x) } })
    let pending = 0
    const soon = () => { clearTimeout(pending); pending = setTimeout(() => reload().catch(() => {}), 600) }
    ev('telemetry', (d, u) => { if (mine(u)) setTele(d); setTeles(m => ({ ...m, [u]: d })) })
    ev('launcher', (d, u) => { if (mine(u)) setLauncher(d); soon() })
    ev('presets', d => setPresets(d))
    ev('settings', () => { dispatchEvent(new Event('polyorama-settings')); soon() })
    ev('room', () => dispatchEvent(new Event('polyorama-room')))
    ev('kinect', (d, u) => setKinects(m => ({ ...m, [u]: d })))
    ev('pong', (d, u) => dispatchEvent(new CustomEvent('polyorama-pong', { detail: { data: d, unit: u } })))
    ev('net', (d, u) => setNets(m => ({ ...m, [u]: d })))
    ev('bluetooth', (d, u) => dispatchEvent(new CustomEvent('polyorama-bluetooth', { detail: { data: d, unit: u } })))
    // A projector asked a service again (Connections): its state may have changed.
    ev('connections', () => dispatchEvent(new Event('polyorama-connections')))
    ev('net_incident', () => dispatchEvent(new Event('polyorama-net-incident')))
    ev('mood_session', d => dispatchEvent(new CustomEvent('polyorama-mood-session', { detail: d })))
    // 18+ locked, unlocked or a label changed: the lists change (adult lock plan v3).
    ev('adult', () => { forgetRestricted(); setActions(null); loadAdult().catch(() => {}); dispatchEvent(new Event('polyorama-adult')); soon() })
    // A clip's shared edit changed (room video library): the video page and an open editor follow.
    ev('video', d => dispatchEvent(new CustomEvent('polyorama-video', { detail: d })))
    for (const n of ['power', 'guard', 'action', 'status', 'member', 'members']) ev(n, soon)
    ev('alarm', (a, u) => {
      const w = (clusterRef.current?.walls || []).find(x => x.unit_id === u)
      if (a.level && a.level !== 'ok') toast(`${w?.name || u}: ${t('web_alarm')}: ${a.level}`, true)
    })
    const clus = setInterval(() => api('/api/cluster').then(setCluster).catch(() => {}), 20_000)
    return () => { es.close(); clearInterval(clus); clearTimeout(pending) }
  }, [ready, needLogin])

  // Offline and back: the pages reload from the projectors, the drafts wait for "Apply".
  useEffect(() => {
    const f = e => { setOff(e.detail === 'offline'); setPending(drafts()); if (e.detail === 'online' && ready) { reload().catch(() => {}); loadUnit() } }
    const d = () => setPending(drafts())
    addEventListener('polyorama-offline', f); addEventListener('polyorama-drafts', d); addEventListener('focus', d)
    return () => { removeEventListener('polyorama-offline', f); removeEventListener('polyorama-drafts', d); removeEventListener('focus', d) }
  }, [ready])

  // History only while the Status page is open (N projectors x up to 24 h each, once a minute).
  const onStatus = route.path === 'room/monitor'
  useEffect(() => {
    if (!ready || needLogin || !onStatus) return
    loadStatus()
    const i = setInterval(loadStatus, 60_000)
    const vis = () => { if (!document.hidden) loadStatus() }
    document.addEventListener('visibilitychange', vis)
    return () => { clearInterval(i); document.removeEventListener('visibilitychange', vis) }
  }, [ready, needLogin, onStatus])

  useEffect(() => {
    const f = () => { scrolls.current[currentPath.current] = window.scrollY; setRoute(parseRoute()) }
    addEventListener('hashchange', f); return () => removeEventListener('hashchange', f)
  }, [])
  useEffect(() => { document.title = `${t(route.page[2])} · Polyorama` }, [route, ready])

  const logout = () => { setSession(''); setNeedLogin(true) }
  // The Planner frame lives in the shell while the Room section is open (room/plan.js).
  const seenPlan = useRef(false), seenStudio = useRef(false), seenSetup = useRef(false)
  const setupQuery = useRef(route.query)
  if (route.path === 'room/setup') { seenSetup.current = true; setupQuery.current = route.query }
  if (route.path === 'room/plan') seenPlan.current = true
  if (route.path === 'studio/workspace') seenStudio.current = true
  const [planMod] = usePageModule(ready && seenPlan.current ? 'room/plan.js' : null)
  const [setupMod, setupError] = usePageModule(ready && seenSetup.current ? 'room/setup.js' : null)
  const [studioMod] = usePageModule(ready && seenStudio.current ? 'library/moods.js' : null)
  const scrolls = useRef({})
  const currentPath = useRef(route.path)
  useEffect(() => {
    const restore = () => { window.scrollTo(0, scrolls.current[currentPath.current] || 0) }
    addEventListener('polyorama-page-ready', restore)
    return () => { removeEventListener('polyorama-page-ready', restore) }
  }, [])
  useEffect(() => { currentPath.current = route.path; window.scrollTo(0, scrolls.current[route.path] || 0); setMoreOpen(false); setSearchOpen(false) }, [route.path])

  if (!ready) return html`<div class="boot">Polyorama</div>`
  if (needLogin) return html`<${Login} onDone=${async () => { setNeedLogin(false); await reload(); loadUnit() }} />`

  const cur = roomUnit || unit || SELF
  // Pages that need a Kinect only when a member has one (or while one is open).
  const anyKinect = Object.values(kinects).some(kinectShown)
  const shown = s => s.pages.filter(p => !p[5]?.hidden && (!p[5]?.kinect || anyKinect || route.page === p))
  const props = { toast, cluster: cluster && { ...cluster, walls: roomWalls }, reload, info, actions, presets, unit: cur, rawUnit: unit, pick, tele, logout, kinects, teles, hists, live, nets, rooms, roomId, roomName }
  const onPlan = route.path === 'room/plan'
  const onStudio = route.path === 'studio/workspace'
  const wide = onPlan || !!route.page[5]?.wide
  const focusable = route.path === 'room/setup' || wide || route.sec.id === 'studio' || (route.sec.id === 'library' && !['browse', 'scenes', 'apps', 'music'].includes(route.page[0]))
  if (focus && !focusable) setFocusS(false)

  return html`<div class=${'shell section-' + route.sec.id + (wide ? ' wide' : '') + (focus && focusable ? ' focus' : '') + (navMin ? ' navmin' : '')}>
    <a class="skiplink" href="#workspace-main" onClick=${e => { e.preventDefault(); document.getElementById('workspace-main')?.focus() }}>${t('ux_skip')}</a>
    <header class="topbar">
      <a class="brand" href="#/${HOME}"><${Bars} /><span class="name">Polyorama</span></a>
      ${addingRoom
        ? html`<form class="roomadd" onSubmit=${e => { e.preventDefault(); createRoom() }}>
            <input autofocus value=${newRoomName} maxlength="40" placeholder=${t('web_new_room')} aria-label=${t('web_new_room')}
              onInput=${e => setNewRoomName(e.target.value)} onKeyDown=${e => { if (e.key === 'Escape') { setAddingRoom(false); setNewRoomName('') } }} />
            <button class="btn small primary" disabled=${!newRoomName.trim()}>${t('web_add')}</button>
            <button type="button" class="btn small" onClick=${() => { setAddingRoom(false); setNewRoomName('') }}>${t('web_cancel')}</button>
          </form>`
        : roomName && html`<label class="roomname"><span class="sr-only">${t('ux_room_pick')}</span><select value=${roomId}
            onChange=${e => { if (e.target.value === '__add__') { setAddingRoom(true); setNewRoomName('') } else selectRoom(e.target.value) }}>
          ${rooms.rooms.map(r => html`<option value=${r.id}>${r.name}</option>`)}
          <option value="__add__">${t('setup_add_room')}</option></select></label>`}
      ${(['room', 'settings'].includes(route.sec.id) || route.page[5]?.pills) && !addingRoom && roomWalls.length > 0 && html`<div class="toppills" role="group" aria-label=${t('setup_projectors')}>
        ${roomWalls.slice().sort((a, b) => a.wall - b.wall).map(w => html`<button class=${'toppill' + (w.unit_id === (unit || SELF) ? ' on' : '') + (w.online ? '' : ' off')}
          aria-pressed=${w.unit_id === (unit || SELF)} title=${w.name} onClick=${() => pick(w.unit_id)} style=${'--c:' + accentVar(w.wall)}><b>${w.wall + 1}</b><span>${w.name}</span></button>`)}
        <a class="toppill addpill" href="#/settings/connections" title=${t('web_add_unit')} aria-label=${t('web_add_unit')}>＋</a>
      </div>`}
      <span class="grow" />
      <${AdultButton} toast=${toast} />
      ${focusable && html`<button class="btn small focusbtn" aria-pressed=${focus} title=${t(focus ? 'web_focus_exit' : 'web_focus_tip')}
        onClick=${() => setFocus(!focus)}>${focus ? '⤡ ' + t('web_focus_exit') : '⤢ ' + t('web_focus')}</button>`}
      <button class="btn small toolsearch" aria-label=${t('ux_tools_search')} title=${t('ux_tools_search')} onClick=${() => setSearchOpen(true)}><${Icon} name="IDENTIFY" size=${18} /><span>${t('ux_tools_search')}</span></button>
      ${off && html`<span class="live off" title=${t('web_offline_tip')}><i />${t('web_offline_mode')}</span>`}
    </header>
    <nav class="nav" aria-label="Sections">
      <a class="brand navbrand" href="#/${HOME}"><${Bars} /><span class="name">Polyorama</span></a>
      <button class="navfold" aria-label=${t(navMin ? 'nav_expand' : 'nav_collapse')} title=${t(navMin ? 'nav_expand' : 'nav_collapse')} onClick=${toggleNav}>${navMin ? '»' : '«'}</button>
      ${SECTIONS.map(s => html`<div class=${'navsec nav-' + s.id + (s === route.sec ? ' on' : '')}>
        <a class=${'tab' + (s === route.sec ? ' on' : '')} href=${'#/' + s.id + '/' + shown(s)[0][0]}
          aria-current=${s === route.sec ? 'true' : undefined}><${Icon} name=${s.icon} size=${24} /><span>${t(s.label)}</span></a>
        ${s === route.sec && html`<div class="subnav">${shown(s).map(p => html`<a class=${'navsub' + (p === route.page ? ' on' : '')}
          href=${'#/' + s.id + '/' + p[0]} aria-current=${p === route.page ? 'page' : undefined}>${t(p[2])}</a>`)}</div>`}
      </div>`)}
      <button class=${'tab moretab' + (['remote', 'settings'].includes(route.sec.id) ? ' on' : '')} aria-expanded=${moreOpen} onClick=${() => setMoreOpen(true)}><${Icon} name="GEAR" size=${24} /><span>${t('ux_more')}</span></button>
    </nav>
    <div class="pagetabs" role="tablist">${shown(route.sec).map(p => html`<a role="tab" class=${'navsub' + (p === route.page ? ' on' : '')}
      aria-selected=${p === route.page} href=${'#/' + route.sec.id + '/' + p[0]}>${t(p[2])}</a>`)}</div>
    <div class="notices">
      ${off && !wide && OFFLINE_OK.includes(route.path) && html`<div class="offbar" role="status">${t('web_offline_tip')}</div>`}
      ${!off && pending.length > 0 && html`<${Pending} list=${pending} toast=${toast} refresh=${() => setPending(drafts())} />`}
    </div>
    <main class="main" id="workspace-main" tabindex="-1">
      ${planMod ? html`<${planMod.PlannerFrame} hidden=${!onPlan} roomId=${roomId} frameUnit=${roomUnit === SELF ? '' : roomUnit} homeId=${info?.cluster_id} unavailable=${!roomUnit} tab=${onPlan ? route.query.get('tab') : null} />` : null}
      ${off && !OFFLINE_OK.includes(route.path) && html`<div class="card needsunit" role="status">
        <b>${t('web_needs_unit')}</b><p class="muted">${t('web_needs_unit_tip')}</p></div>`}
      ${studioMod && html`<div class="plannerwrap studiowrap" hidden=${!onStudio}><${studioMod.Moods} roomId=${roomId} frameUnit=${roomUnit === SELF ? '' : roomUnit} homeId=${info?.cluster_id} unavailable=${!roomUnit} query=${onStudio ? route.query : undefined} /></div>`}
      ${setupMod && html`<${setupMod.Setup} key=${roomId} ...${props} query=${setupQuery.current} visible=${route.path === 'room/setup'} />`}
      ${route.path === 'room/setup' && !setupMod && html`<div class="muted">${setupError?.message || '…'}</div>`}
      ${!onStudio && route.path !== 'room/setup' && html`<${Page} route=${route} props=${props} />`}
    </main>
    ${!focus && !['home', 'room', 'remote', 'settings'].includes(route.sec.id) && !wide && html`<${NowPlaying} unit=${cur} roomName=${roomName} toast=${toast} />`}
    ${moreOpen && html`<${Dialog} title=${t('ux_more')} onClose=${() => setMoreOpen(false)}><div class="morelinks">${SECTIONS.slice(4).map(s => html`<a class="workspaceentry" href=${'#/' + s.id + '/' + s.pages[0][0]}><${Icon} name=${s.icon} size=${28} /><span>${t(s.label)}</span></a>`)}</div></${Dialog}>`}
    ${searchOpen && html`<${Dialog} title=${t('ux_tools_search')} onClose=${() => setSearchOpen(false)}>
      <input type="search" class="txt" aria-label=${t('ux_tools_search')} placeholder=${t('ux_tools_search')} value=${toolQuery} onInput=${e => setToolQuery(e.target.value)} />
      <div class="toolresults">${SECTIONS.filter(s => ['room', 'studio', 'settings', 'remote'].includes(s.id)).flatMap(s => s.pages.map(p => ({ sec: s, page: p })))
        .filter(({ page }) => (!page[5]?.hidden || page[5]?.searchable)).filter(({ sec, page }) => (t(sec.label) + ' ' + t(page[2]) + ' ' + (page[5]?.searchKey ? t(page[5].searchKey) : '')).toLocaleLowerCase().includes(toolQuery.toLocaleLowerCase()))
        .map(({ sec, page }) => html`<a class="toolresult" href=${'#/' + sec.id + '/' + page[0]}><${Icon} name=${page[1]} size=${20} /><span>${t(page[2])}<small>${t(sec.label)}</small></span></a>`)}</div>
    </${Dialog}>`}
    ${toastMsg && html`<div role="status" aria-live="polite" class=${'toast' + (toastMsg.err ? ' err' : '')} onClick=${() => setToast(null)}>${toastMsg.msg}</div>`}
  </div>`
}

render(html`<${App} />`, document.getElementById('app'))
