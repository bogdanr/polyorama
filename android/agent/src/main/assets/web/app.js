// Polyorama web UI (plan web-ui W4, cluster plan C6, one-app plan): Preact + htm, no build step.
// Talks only to the unit that serves it; that unit relays calls for any other member
// (`/api/u/<unit>/…`) and streams every member's events (`/api/events?scope=cluster`), so one
// address configures them all. This file is the shell: five sections (Now, Play, Library, Room,
// System), hash routes `#/<section>/<page>`, the header and the event stream. Each page is its
// own module under app/, loaded the first time it is opened.
import { html, render, useState, useEffect, useRef, useCallback } from './vendor/preact-htm.js'
import { t, pickLang, setLang, setStr, LANG } from './app/core/i18n.js'
import { api, on, q, session, setSession, setSelf, setOnUnauthorized, SELF, authHeaders } from './app/core/api.js'
import { isOffline, drafts, applyDraft, discardDraft } from './app/core/offline.js'
import { Icon, Bars, accentVar } from './app/core/ui.js'
import { Login } from './app/shell/login.js'
import { normHistory } from './app/system/status.js'
import { loadColls } from './app/library/photos.js'
import { loadArts } from './app/library/art.js'
import { kinectShown } from './app/room/sensors.js'

// ---- Routes ------------------------------------------------------------------------------------
// One entry per page: [id, icon, label key, module, export, extra props]. `kinect: true` pages only
// show when some member has a Kinect.

const SECTIONS = [
  { id: 'now', icon: 'PLAY', label: 'web_sec_now', pages: [
    ['remote', 'PLAY', 'web_nav_remote', 'now/remote.js', 'Remote'],
    ['walls', 'POWER_ALL', 'web_nav_walls', 'now/walls.js', 'Walls'],
  ] },
  { id: 'play', icon: 'SPARK', label: 'web_sec_play', pages: [
    ['scenes', 'SPARK', 'page_show', 'play/show.js', 'Show'],
    ['music', 'WAVES', 'scene_music', 'play/music.js', 'Music'],
    ['light', 'SUN', 'light_title', 'play/light.js', 'Light'],
    ['journey', 'SPARK', 'scene_constellation', 'play/journey.js', 'Journey'],
    ['games', 'PONG', 'web_games_title', 'play/games.js', 'Games', { kinect: true }],
  ] },
  { id: 'library', icon: 'EASEL', label: 'web_sec_library', pages: [
    ['moods', 'MOON', 'web_pg_moods', 'library/moods.js', 'Moods', { wide: true }],
    ['art', 'EASEL', 'art_title_page', 'library/art.js', 'Art'],
    ['photos', 'FRAME', 'photos_title', 'library/photos.js', 'Photos'],
  ] },
  { id: 'room', icon: 'ROOM', label: 'web_sec_room', pages: [
    ['plan', 'ROOM', 'web_pg_plan3d', 'room/plan.js', 'PlanPage'],
    ['easy', 'POWER', 'adv_mode_easy', 'room/quick.js', 'Room', { mode: 'easy' }],
    ['advanced', 'KEYSTONE', 'adv_mode_adv', 'room/quick.js', 'Room', { mode: 'adv' }],
    ['sensors', 'KINECT', 'web_pg_sensors', 'room/sensors.js', 'Kinect'],
    ['sound', 'WAVES', 'snd_title', 'room/sound.js', 'Sound'],
  ] },
  { id: 'system', icon: 'GEAR', label: 'web_sec_system', pages: [
    ['status', 'PULSE', 'status_title', 'system/status.js', 'Status'],
    ['units', 'IDENTIFY', 'web_pg_units', 'system/members.js', 'Members'],
    ['settings', 'GEAR', 'settings_title', 'system/settings.js', 'Settings'],
    ['security', 'LOCK', 'web_pg_security', 'system/settings.js', 'Settings', { only: ['access'], titleKey: 'web_pg_security' }],
    ['developer', 'APP', 'web_pg_developer', 'system/developer.js', 'Developer'],
  ] },
]
// Pages that work without a projector (from this browser, the dev server or drafts); the others
// say so while none answers, above whatever the projectors said last.
const OFFLINE_OK = ['room/plan', 'library/moods', 'library/art', 'play/scenes', 'play/light', 'play/music', 'system/developer']

// Hashes of the one-page UI before sections, and the old Planner / Studio addresses.
const LEGACY = {
  remote: 'now/remote', walls: 'now/walls', show: 'play/scenes', games: 'play/games', photos: 'library/photos',
  art: 'library/art', journey: 'play/journey', light: 'play/light', music: 'play/music', room: 'room/easy',
  status: 'system/status', kinect: 'room/sensors', settings: 'system/settings', members: 'system/units',
  planner: 'room/plan', studio: 'library/moods',
  // Room pages before Easy / Advanced got their names back.
  'room/projectors': 'room/easy', 'room/finetune': 'room/advanced', 'room/check': 'room/plan?tab=results',
}
const HOME = 'now/remote'

/** location.hash -> { sec, page, path, query }; unknown or legacy hashes are rewritten. */
function parseRoute() {
  const raw = location.hash.replace(/^#\/?/, '')
  const [path, q0 = ''] = raw.split('?')
  const [target, q1 = ''] = (LEGACY[path] || path).split('?')
  const query = [q1, q0].filter(Boolean).join('&')
  const [sid, pid] = target.split('/')
  const sec = SECTIONS.find(s => s.id === sid)
  const page = sec && (sec.pages.find(p => p[0] === pid) || sec.pages[0])
  if (!sec) { history.replaceState(null, '', '#/' + HOME); return parseRoute.home() }
  const full = `${sec.id}/${page[0]}`
  if (full !== path) history.replaceState(null, '', '#/' + full + (query ? '?' + query : ''))
  return { sec, page, path: full, query: new URLSearchParams(query) }
}
parseRoute.home = () => { const sec = SECTIONS[0]; return { sec, page: sec.pages[0], path: HOME, query: new URLSearchParams() } }
export const go = path => { location.hash = '#/' + path }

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
  if (err) return html`<div class="muted">${err.message}</div>`
  if (!mod) return html`<div class="muted">…</div>`
  const C = mod[name]
  const { kinect, titleKey, wide, ...rest } = extra
  return html`<${C} key=${route.path} ...${props} ...${rest} title=${titleKey ? t(titleKey) : undefined} query=${route.query} />`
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
  const [cluster, setCluster] = useState(null)
  const [rooms, setRooms] = useState(null)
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
    ev('net_incident', () => dispatchEvent(new Event('polyorama-net-incident')))
    ev('mood_session', d => dispatchEvent(new CustomEvent('polyorama-mood-session', { detail: d })))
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
  const onStatus = route.path === 'system/status'
  useEffect(() => {
    if (!ready || needLogin || !onStatus) return
    loadStatus()
    const i = setInterval(loadStatus, 60_000)
    const vis = () => { if (!document.hidden) loadStatus() }
    document.addEventListener('visibilitychange', vis)
    return () => { clearInterval(i); document.removeEventListener('visibilitychange', vis) }
  }, [ready, needLogin, onStatus])

  useEffect(() => {
    const f = () => { setRoute(parseRoute()) }
    addEventListener('hashchange', f); return () => removeEventListener('hashchange', f)
  }, [])
  useEffect(() => { document.title = `${t(route.page[2])} · Polyorama` }, [route, ready])

  const logout = () => { setSession(''); setNeedLogin(true) }
  // The Planner frame lives in the shell while the Room section is open (room/plan.js).
  const [planMod] = usePageModule(ready && route.sec.id === 'room' ? 'room/plan.js' : null)

  if (!ready) return html`<div class="boot">Polyorama</div>`
  if (needLogin) return html`<${Login} onDone=${async () => { setNeedLogin(false); await reload(); loadUnit() }} />`

  const cur = unit || SELF
  // Pages that need a Kinect only when a member has one (or while one is open).
  const anyKinect = Object.values(kinects).some(kinectShown)
  const shown = s => s.pages.filter(p => !p[5]?.kinect || anyKinect || route.page === p)
  const props = { toast, cluster, reload, info, actions, presets, unit: cur, pick, tele, logout, kinects, teles, hists, live, nets, rooms }
  const roomName = rooms?.rooms?.find(r => r.id === rooms.self_room)?.name
  const onPlan = route.path === 'room/plan'
  const wide = onPlan || !!route.page[5]?.wide
  if (focus && !wide) setFocusS(false)

  return html`<div class=${'shell' + (wide ? ' wide' : '') + (focus && wide ? ' focus' : '')}>
    <header class="topbar">
      <a class="brand" href="#/${HOME}"><${Bars} /><span class="name">Polyorama</span></a>
      ${roomName && (rooms.rooms.length > 1 || roomName !== 'Room') && html`<span class="roomname" title=${t('web_room_pick')}>${roomName}</span>`}
      <span class="grow" />
      ${wide && html`<button class="btn small focusbtn" aria-pressed=${focus} title=${t(focus ? 'web_focus_exit' : 'web_focus_tip')}
        onClick=${() => setFocus(!focus)}>${focus ? '⤡ ' + t('web_focus_exit') : '⤢ ' + t('web_focus')}</button>`}
      ${off ? html`<span class="live off" title=${t('web_offline_tip')}><i />${t('web_offline_mode')}</span>`
        : html`<span class=${'live' + (live ? ' on' : '')}><i />${live ? t('web_live') : t('web_reconnecting')}</span>`}
    </header>
    <nav class="nav" aria-label="Sections">
      <a class="brand navbrand" href="#/${HOME}"><${Bars} /><span class="name">Polyorama</span></a>
      ${SECTIONS.map(s => html`<div class=${'navsec' + (s === route.sec ? ' on' : '')}>
        <a class=${'tab' + (s === route.sec ? ' on' : '')} href=${'#/' + s.id + '/' + shown(s)[0][0]}
          aria-current=${s === route.sec ? 'true' : undefined}><${Icon} name=${s.icon} size=${24} /><span>${t(s.label)}</span></a>
        ${s === route.sec && html`<div class="subnav">${shown(s).map(p => html`<a class=${'navsub' + (p === route.page ? ' on' : '')}
          href=${'#/' + s.id + '/' + p[0]} aria-current=${p === route.page ? 'page' : undefined}>${t(p[2])}</a>`)}</div>`}
      </div>`)}
    </nav>
    <div class="pagetabs" role="tablist">${shown(route.sec).map(p => html`<a role="tab" class=${'navsub' + (p === route.page ? ' on' : '')}
      aria-selected=${p === route.page} href=${'#/' + route.sec.id + '/' + p[0]}>${t(p[2])}</a>`)}</div>
    <div class="notices">
      ${off && !wide && OFFLINE_OK.includes(route.path) && html`<div class="offbar" role="status">${t('web_offline_tip')}</div>`}
      ${!off && pending.length > 0 && html`<${Pending} list=${pending} toast=${toast} refresh=${() => setPending(drafts())} />`}
    </div>
    <main class="main">
      ${planMod ? html`<${planMod.PlannerFrame} hidden=${!onPlan} tab=${onPlan ? route.query.get('tab') : null} />` : null}
      ${off && !OFFLINE_OK.includes(route.path) && html`<div class="card needsunit" role="status">
        <b>${t('web_needs_unit')}</b><p class="muted">${t('web_needs_unit_tip')}</p></div>`}
      <${Page} route=${route} props=${props} />
    </main>
    ${toastMsg && html`<div class=${'toast' + (toastMsg.err ? ' err' : '')} onClick=${() => setToast(null)}>${toastMsg.msg}</div>`}
  </div>`
}

render(html`<${App} />`, document.getElementById('app'))
