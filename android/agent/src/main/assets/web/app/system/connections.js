import { html, useState, useEffect, useRef } from '../../vendor/preact-htm.js'
import { api, post, on } from '../core/api.js'
import { t, has } from '../core/i18n.js'
import { Icon, Dialog, Seg, accentVar } from '../core/ui.js'
import { TextField } from '../core/controls.js'
import { AddDevice, icon, useBtEvents, useTest } from '../room/bluetooth.js'
import { MidiLive, MidiRemote } from './midilive.js'
import { Members } from './members.js'
import { Settings } from './settings.js'

// ---- Settings › Connections: what the room is connected to (owner 2026-12-03) ----------------------
// One rule on the web, the phone and the wall (core Connections, GET /api/connections): the home's
// Bluetooth devices are one list, each with the projector it is on; a service (photos, cameras,
// voice) always says whether it is connected. A tap on a row opens its one sheet. Nothing here is
// chosen per projector first: the projector is part of each row.

const SERVICE_ICON = { photos: 'FRAME', cameras: 'KINECT', voice: 'ENTITY', assistant: 'SPARK' }
/** Settings besides the services' addresses that change what this page shows. */
const CONN_KEYS = ['kinect_camera', 'frigate_camera', 'midi_remote', 'pad_lights', 'assistant']
/** Each provider of the assistant keeps its own model: assistant_model_<provider>. */
const isConnKey = k => CONN_KEYS.includes(k) || k.startsWith('assistant_model_')
/** State: [mark, tone]. The mark has its own shape, so a state never rests on a colour alone. */
const DEVICE_MARK = { connected: ['dot', 'good'], waiting: ['ring', 'busy'], pairing: ['ring', 'busy'], connecting: ['ring', 'busy'], failed: ['bang', 'bad'], off: ['hollow', ''], away: ['hollow', ''] }
const SERVICE_MARK = { connected: ['dot', 'good'], checking: ['ring', 'busy'], unreachable: ['bang', 'bad'], key_refused: ['bang', 'bad'], no_credit: ['bang', 'warn'], busy: ['ring', 'warn'], no_key: ['bang', 'warn'], not_set: ['dash', ''], unused: ['hollow', ''] }

const State = ({ mark, text }) => html`<span class=${'connstate ' + mark[1]}><i class=${'connmark ' + mark[0]} aria-hidden="true" />${text}</span>`

/** A projector, as the room knows it: its number in its own colour, and its name. */
const Chip = ({ p, unit }) => html`<span class=${'unitchip' + (p && !p.online ? ' off' : '')} style=${'--c:' + accentVar(p?.wall ?? 0)}><b>${p ? p.wall + 1 : '?'}</b><span>${p?.name || unit}</span></span>`

const deviceText = d => d.state === 'failed' ? t('conn_st_failed') : t({ connected: 'bt_st_connected', waiting: 'bt_st_waiting', pairing: 'bt_st_pairing', connecting: 'bt_st_connecting', off: 'bt_st_paired_off', away: 'bt_st_away' }[d.state] || 'bt_st_away')
const serviceText = s => t('conn_st_' + s.state) + (s.of > 1 && s.count < s.of && !['connected', 'checking'].includes(s.state) ? ' · ' + t('conn_some', s.count, s.of) : '')
  // It works without the key (fono's speech over Wyoming), and the key kept for the rest is refused.
  + (s.state === 'connected' && s.key_state === 'refused' ? ' · ' + t('conn_key_bad') : '')
/** Where a service answers (owner 2026-12-05: "I can't see what IP address it's connected to"), and how it got there. */
const whereText = s => !s.in_use ? '' : [t('conn_at', s.in_use), s.via === 'wyoming' && t('conn_via_wyoming'), s.found && t('conn_found')].filter(Boolean).join(' · ')
/** What was said about the key, and by whom; nothing when nobody was asked. */
const keyText = s => {
  const at = s.key_at || s.in_use || s.product
  return s.key_state === 'ok' ? t('conn_key_ok', at) : s.key_state === 'refused' ? t('conn_key_refused', at) : s.key_state === 'unknown' && s.via === 'wyoming' ? t('conn_key_unknown') : ''
}

export function Connections(props) {
  const { cluster, toast } = props
  const [data, setData] = useState(null), [error, setError] = useState('')
  const [open, setOpen] = useState(null)       // { device: addr } | { live: addr } | { service: id }
  const [adding, setAdding] = useState(false)
  const version = useRef(0)
  const load = async fresh => {
    const generation = ++version.current
    try { const d = await api('/api/connections' + (fresh ? '?fresh=1' : '')); if (generation === version.current) { setData(d); setError('') } }
    catch (e) { if (generation === version.current) setError(e.message) }
  }
  // Every 15 s while the page is in view (web load plan WL2: it polled hidden too); at once when it comes back.
  useEffect(() => {
    load()
    const id = setInterval(() => { if (!document.hidden) load() }, 15_000)
    const back = () => { if (!document.hidden) load() }
    document.addEventListener('visibilitychange', back)
    return () => { clearInterval(id); document.removeEventListener('visibilitychange', back); version.current++ }
  }, [])
  // A kept answer comes at once and a new one is on its way: take it a moment later (twice at most).
  const staleTries = useRef(0)
  useEffect(() => {
    if (!data?.stale) { staleTries.current = 0; return }
    if (++staleTries.current > 2) return
    const id = setTimeout(() => load(), 1500); return () => clearTimeout(id)
  }, [data])
  useEffect(() => { if (data) requestAnimationFrame(() => dispatchEvent(new Event('polyorama-page-ready'))) }, [!data])
  // A change somewhere: every projector asked again, once for a burst of changes.
  const soon = useRef(0)
  const later = (ms = 400) => { clearTimeout(soon.current); soon.current = setTimeout(() => load(true), ms) }
  useBtEvents(d => {
    if (d.what === 'found' || d.what === 'key' || d.what === 'ctl' || d.what === 'scan') return
    later()
    if (d.what === 'link' && d.device) toast(`${d.device.name}: ${t(d.up ? 'bt_st_connected' : 'bt_st_away')}`)
  })
  const servicesRef = useRef([])
  servicesRef.current = data?.services || []
  useEffect(() => {
    // Each projector asks its services every 5 minutes and says so: one fresh answer for the lot.
    const asked = () => later(1500)
    // Only a setting this page shows (a service's address, the Kinect as a camera, the pad) changes it.
    const set = e => {
      const keys = e.detail?.keys || []
      const mine = servicesRef.current.map(x => x.setting)
      if (!e.detail || keys.map(k => k.replace(/^override\./, '')).some(k => mine.includes(k) || isConnKey(k))) later()
    }
    addEventListener('polyorama-connections', asked); addEventListener('polyorama-settings', set)
    return () => { clearTimeout(soon.current); removeEventListener('polyorama-connections', asked); removeEventListener('polyorama-settings', set) }
  }, [])
  const [membersOpen, setMembersOpen] = useState(false)
  // A link from elsewhere (Photos: "Immich server") opens that service.
  useEffect(() => { const s = new URLSearchParams(location.hash.split('?')[1] || '').get('service'); if (s) setOpen({ service: s }) }, [])

  const projectors = data?.projectors || [], byUnit = Object.fromEntries(projectors.map(p => [p.unit, p]))
  const devices = data?.devices || [], services = data?.services || []
  const device = open?.device && devices.find(d => d.addr === open.device)
  const service = open?.service && services.find(s => s.id === open.service)
  const live = open?.live && devices.find(d => d.addr === open.live)
  // What stands between a projector and its devices: it is off, or its Bluetooth is.
  const notes = projectors.flatMap(p => !p.online ? [[p, t('conn_unit_off')]] : !p.answered ? [[p, t('conn_unit_silent')]]
    : p.bluetooth === 'off' ? [[p, t('conn_bt_off')]] : [])
  const walls = (cluster?.walls || [])
  const units = Object.fromEntries(projectors.map(p => [p.unit, { devices: devices.filter(d => d.unit === p.unit) }]))

  return html`<div class="connpage">
    <div class="top"><div><h1>${t('ux_connections')}</h1><p class="sub">${t('conn_sub')}</p></div>
      <button class="btn primary adddevice" disabled=${!data} onClick=${() => setAdding(true)}>＋ ${t('bt_add')}</button></div>
    ${error && !data ? html`<div class="empty-state" role="status"><p>${error}</p><button class="btn" onClick=${() => load()}>${t('ux_retry')}</button></div>` : html`
      <section class="conngroup devices" aria-busy=${!data}><h2>${t('conn_devices')}</h2>
        ${!data ? html`<div class="connlist" aria-label=${t('ux_loading')}>${[0, 1, 2].map(() => html`<div class="connrow skeleton" />`)}</div>`
          : !devices.length ? html`<div class="connempty"><${Icon} name="BT" size=${34} /><div><h3>${t('conn_no_devices')}</h3><p>${t('conn_no_devices_hint')}</p></div>
              <button class="btn primary" onClick=${() => setAdding(true)}>＋ ${t('bt_add')}</button></div>`
          : html`<div class="connlist">${devices.map(d => html`<${DeviceRow} key=${d.addr} d=${d} p=${byUnit[d.unit]} onOpen=${() => setOpen({ device: d.addr })} onLive=${() => setOpen({ live: d.addr })} />`)}</div>`}
        ${notes.map(([p, text]) => html`<p class="connnote" key=${p.unit}><${Chip} p=${p} unit=${p.unit} />${text}</p>`)}
      </section>
      <section class="conngroup services" aria-busy=${!data}><h2>${t('conn_services')}</h2>
        <div class="connlist">${!data ? [0, 1, 2].map(() => html`<div class="connrow skeleton" />`) : services.map(s => html`<button class=${'connrow service ' + s.state} key=${s.id} onClick=${() => setOpen({ service: s.id })}>
          <span class="connic"><${Icon} name=${SERVICE_ICON[s.id] || 'GLOBE'} size=${24} /></span>
          <span class="connname">${t('conn_svc_' + s.id)}<small>${s.product}${s.version ? ' ' + s.version : ''}${s.in_use ? ' · ' + s.in_use : ''}</small></span>
          <${State} mark=${SERVICE_MARK[s.state] || SERVICE_MARK.checking} text=${serviceText(s)} />
          <span class="connmore" aria-hidden="true">›</span></button>`)}</div>
      </section>
      <section class="conngroup network"><h2>${t('conn_network')}</h2>
        <details class="settingsgroup members" onToggle=${e => setMembersOpen(e.currentTarget.open)}><summary>${t('conn_projectors')}<span class="muted">${data ? t('conn_online', projectors.filter(p => p.online).length, projectors.length) : ''}</span></summary>
          ${membersOpen && html`<${Members} ...${props} connectionsOnly=${true} />`}</details>
        <${Settings} ...${props} categories=${['connection']} only=${['drops', 'diagnostics']} embedded=${true} />
      </section>`}
    ${device && html`<${DeviceSheet} d=${device} projectors=${projectors} byUnit=${byUnit} toast=${toast} reload=${() => load(true)} onLive=${() => setOpen({ live: device.addr })} onClose=${() => setOpen(null)} />`}
    ${live && html`<${MidiLive} d=${live} p=${byUnit[live.unit]} chip=${html`<${Chip} p=${byUnit[live.unit]} unit=${live.unit} />`} toast=${toast} onClose=${() => setOpen(null)} />`}
    ${service && service.id !== 'assistant' && html`<${ServiceSheet} s=${service} byUnit=${byUnit} toast=${toast} setData=${setData} reload=${() => load(true)} onClose=${() => setOpen(null)} />`}
    ${service && service.id === 'assistant' && html`<${AssistantSheet} s=${service} voice=${services.find(x => x.id === 'voice')} byUnit=${byUnit} toast=${toast} setData=${setData} reload=${() => load(true)} onClose=${() => setOpen(null)} />`}
    ${adding && html`<${AddDevice} walls=${walls} units=${units} close=${() => { setAdding(false); load(true) }} />`}
  </div>`
}

const TESTABLE = ['speaker', 'headphones', 'midi']

/**
 * One device in the list. The row opens its sheet; a connected speaker or keyboard has its test
 * on the row (owner 2026-12-03: "We used to have a button to test audio on the projector ... it
 * was showing the midi messages that it was receiving. We need both"), and what a keyboard sends
 * (note, knob, bend) shows next to its state as it plays. A MIDI device's button opens its live view
 * (SMC-PAD plan PD6), from where it can be shown on the wall.
 */
function DeviceRow({ d, p, onOpen, onLive }) {
  const [test, runTest] = useTest(d, d.unit)
  const can = d.state === 'connected' && TESTABLE.includes(d.kind)
  const midi = d.kind === 'midi'
  const label = t(midi ? 'midilive_view' : 'bt_test')
  const live = test === 'playing' ? t('bt_playing') : test === 'keys' ? t('bt_play_keys') : test === 'err' ? t('bt_not_playing') : test
  return html`<div class=${'connrow device ' + d.state} onClick=${onOpen}>
    <span class="connic"><${Icon} name=${icon(d.kind)} size=${24} /></span>
    <button class="connname connopen">${d.name}</button>
    <span class="connstatus"><${State} mark=${DEVICE_MARK[d.state] || DEVICE_MARK.away} text=${deviceText(d)} />
      ${live && html`<span class=${'connlive' + (test === 'err' ? ' bad' : '')} aria-live="polite">${live}</span>`}</span>
    ${can && html`<button class="conntry" title=${label} aria-label=${`${label}: ${d.name}`} onClick=${e => { e.stopPropagation(); midi ? onLive() : runTest() }}><${Icon} name=${midi ? 'PULSE' : 'WAVES'} size=${20} /></button>`}
    <${Chip} p=${p} unit=${d.unit} /><span class="connmore" aria-hidden="true">›</span></div>`
}

/** One device: where it is used, a test, its name, forgetting it. Every change is saved on the tap. */
function DeviceSheet({ d, projectors, byUnit, toast, reload, onLive, onClose }) {
  const [busy, setBusy] = useState(''), [forgetting, setForgetting] = useState(false)
  const [test, runTest] = useTest(d, d.unit)
  const here = byUnit[d.unit]
  // Every projector that has it: a name or a "forget" is the device's, not one projector's.
  const having = [d.unit, ...d.also].filter(u => byUnit[u]?.online)
  const act = async (id, f, done) => {
    setBusy(id)
    try { const r = await f(); if (r?.error) throw new Error(r.error); if (done) toast(done); await reload(); return true }
    catch (e) { toast(e.message, true); return false } finally { setBusy('') }
  }
  const useOn = to => act('use', () => post(on(to, '/api/bluetooth/use'), { addr: d.addr, unit: to }), `${d.name} → ${byUnit[to]?.name || to}`)
  const rename = name => act('name', () => Promise.all(having.map(u => post(on(u, '/api/bluetooth/rename'), { addr: d.addr, name }))).then(() => null))
  const forget = async () => { if (await act('forget', () => Promise.all(having.map(u => post(on(u, '/api/bluetooth/forget'), { addr: d.addr }))).then(() => null), t('bt_forgotten'))) onClose() }
  const testLine = test === 'playing' ? t('bt_playing') : test === 'keys' ? t('bt_play_keys') : test === 'err' ? t('bt_not_playing') : test
  const others = projectors.filter(p => p.bluetooth !== 'none')
  return html`<${Dialog} title=${d.name} onClose=${onClose} className="conndialog devicedialog">
    <div class="connhead"><span class=${'connic big ' + d.state}><${Icon} name=${icon(d.kind)} size=${40} /></span>
      <div><${State} mark=${DEVICE_MARK[d.state] || DEVICE_MARK.away} text=${deviceText(d)} />
        <p class="muted">${d.state === 'failed' && d.detail ? d.detail : d.state === 'waiting' ? t('bt_use_pairing') : t('bt_kind_' + d.kind)}</p></div></div>
    ${d.roams && others.length > 1 && html`<div class="connfield"><h3>${t('bt_use_on')}</h3>
      <div class="unitpick" role="group" aria-label=${t('bt_use_on')}>${others.map(p => html`<button class=${'unitchip pick' + (p.unit === d.unit ? ' on' : '')} key=${p.unit} aria-pressed=${p.unit === d.unit}
        disabled=${!!busy || !p.online || (p.unit === d.unit && d.state !== 'failed')} style=${'--c:' + accentVar(p.wall)} onClick=${() => useOn(p.unit)}><b>${p.wall + 1}</b><span>${p.name}</span></button>`)}</div>
      <p class="muted">${d.state === 'failed' ? t('conn_use_retry', here?.name || d.unit) : t('conn_use_hint')}</p></div>`}
    ${!d.roams && html`<div class="connfield"><h3>${t('conn_on')}</h3><${Chip} p=${here} unit=${d.unit} />
      ${d.also.length > 0 && html`<p class="muted">${t('conn_also', d.also.map(u => byUnit[u]?.name || u).join(', '))}</p>`}</div>`}
    ${d.kind === 'midi' && html`<${MidiRemote} d=${d} toast=${toast} />`}
    <label class="connfield"><h3>${t('bt_rename_prompt')}</h3><${TextField} value=${d.name} max=${40} disabled=${!!busy || !having.length} onSave=${rename} /></label>
    ${testLine && html`<p class=${'conntest' + (test === 'err' ? ' bad' : '')} aria-live="polite">${testLine}</p>`}
    ${forgetting ? html`<div class="connconfirm" role="alert"><p>${t('bt_forget_confirm', d.name)}</p>
        <div class="row end"><button class="btn" onClick=${() => setForgetting(false)}>${t('conn_keep')}</button>
          <button class="btn danger forgetnow" disabled=${!!busy} onClick=${forget}>${t('bt_forget')}</button></div></div>`
      : html`<div class="row end">
        ${d.state === 'connected' && d.kind === 'midi' && html`<button class="btn liveview" disabled=${!!busy} onClick=${onLive}>${t('midilive_view')}</button>`}
        ${d.state === 'connected' && ['speaker', 'headphones'].includes(d.kind) && html`<button class="btn testdevice" disabled=${!!busy} onClick=${runTest}>${t('bt_test')}</button>`}
        <button class="btn danger forgetdevice" disabled=${!!busy || d.protected || !having.length} title=${d.protected ? t('bt_protected_hint') : ''} onClick=${() => setForgetting(true)}>${t('bt_forget')}</button></div>`}
    ${d.protected && html`<p class="muted">${t('bt_protected_hint')}</p>`}
  </${Dialog}>`
}

/** One service: is it connected (and where not), its address, its key, asking it again. */
function ServiceSheet({ s, byUnit, toast, setData, reload, onClose }) {
  const [busy, setBusy] = useState(''), [key, setKey] = useState('')
  const act = async (id, f, done) => {
    setBusy(id)
    try { const r = await f(); if (r?.error) throw new Error(r.error); if (done) toast(done); return r }
    catch (e) { toast(e.message, true); return null } finally { setBusy('') }
  }
  const saveAddress = v => act('address', () => post('/api/settings', { [s.setting]: v }), t('web_saved_all')).then(reload)
  const test = () => act('test', () => post('/api/connections/test', { service: s.id })).then(r => { if (r?.services) setData(r) })
  const storeKey = clear => act('key', () => post('/api/connections/key', clear ? { service: s.id, clear: 1 } : { service: s.id, key: key.trim() })).then(r => {
    if (!r) return
    setKey('')
    const bad = Object.entries(r.units || {}).filter(([, v]) => v !== 'set' && v !== 'cleared')
    toast(bad.length ? bad.map(([u, v]) => `${byUnit[u]?.name || u}: ${v}`).join(' · ') : t(clear ? 'conn_key_cleared' : 'conn_key_saved'), bad.length > 0)
    return test()
  })
  const units = Object.entries(s.units || {}).filter(([, u]) => u.state !== 'unused')
  const differ = k => new Set(units.map(([, u]) => u[k]).filter(Boolean)).size > 1
  // Each projector's own answer when they differ: in state, in where they reach it, in what the key got.
  const mixed = new Set(units.map(([, u]) => u.state)).size > 1 || units.some(([, u]) => u.error) || differ('in_use') || differ('key_state')
  const hint = 'note_' + s.setting
  const where = whereText(s), keySaid = keyText(s)
  return html`<${Dialog} title=${t('conn_svc_' + s.id)} onClose=${onClose} className="conndialog servicedialog">
    <div class="connhead"><span class=${'connic big ' + s.state}><${Icon} name=${SERVICE_ICON[s.id] || 'GLOBE'} size=${40} /></span>
      <div><${State} mark=${SERVICE_MARK[s.state] || SERVICE_MARK.checking} text=${serviceText(s)} />
        <p class="muted">${s.product}${s.version ? ' ' + s.version : ''} · ${t('conn_what_' + s.id)}</p>
        ${where && html`<p class="connwhere">${where}</p>`}</div></div>
    ${mixed && html`<ul class="connunits">${units.map(([u, x]) => html`<li key=${u}><${Chip} p=${byUnit[u]} unit=${u} />
      <${State} mark=${SERVICE_MARK[x.state] || SERVICE_MARK.checking} text=${t('conn_st_' + x.state)} />${x.error ? html`<small>${x.error}</small>`
        : x.in_use && html`<small>${x.in_use}${x.key_state === 'refused' ? ' · ' + t('conn_key_bad') : ''}</small>`}</li>`)}</ul>`}
    ${!mixed && s.detail && html`<p class="conntest bad">${s.detail}</p>`}
    <label class="connfield"><h3>${t('conn_address')}</h3>
      <${TextField} value=${s.address || ''} max=${400} placeholder="http://192.168.…" disabled=${busy === 'address'} onSave=${saveAddress} />
      ${has(hint) && html`<p class="muted">${t(hint)}</p>`}</label>
    <div class="connfield"><h3>${t('photos_key')} · <span class="muted">${s.key_hint ? t('photos_key_set', s.key_hint) : s.via === 'wyoming' ? t('photos_key_none') : s.key_set ? t('photos_key_set', '') : t(s.key_needed ? 'photos_key_none' : 'conn_key_optional')}</span>${
        keySaid && html` · <span class=${'connkeysaid ' + s.key_state}>${keySaid}</span>`}</h3>
      ${s.via === 'wyoming' && html`<p class="connkeynote">${t('conn_key_speech')}</p>`}
      <div class="row"><input class="txt connkey" type="password" autocomplete="off" spellcheck="false" value=${key} aria-label=${t('photos_key')}
          placeholder=${t('photos_key_placeholder')} onInput=${e => setKey(e.target.value)} />
        <button class="btn primary savekey" disabled=${!!busy || key.trim().length < 8} onClick=${() => storeKey(false)}>${t('photos_key_save')}</button>
        ${s.key_set && !(s.via === 'wyoming' && !s.key_hint) && html`<button class="btn danger clearkey" disabled=${!!busy} onClick=${() => storeKey(true)}>${t('photos_key_clear')}</button>`}</div>
      <p class="muted">${t('conn_key_hint')}</p></div>
    <div class="row end"><button class="btn testservice" disabled=${!!busy || s.state === 'not_set'} onClick=${test}>${busy === 'test' ? t('conn_testing') : t('conn_test')}</button></div>
  </${Dialog}>`
}

/** Where each provider hands out its keys. */
const KEY_PAGE = { openrouter: 'https://openrouter.ai/settings/keys', groq: 'https://console.groq.com/keys', anthropic: 'https://console.anthropic.com/settings/keys', openai: 'https://platform.openai.com/api-keys', gemini: 'https://aistudio.google.com/apikey' }

/**
 * The room's assistant (plan studio-inputs v1, A; owner 2026-12-05: "connecting LLMs should be done in
 * the connection section in the settings ... and it should be reused from there"): which AI service
 * the home uses, chosen once here. fono, when the voice is already connected, is one tap; another
 * provider takes its key, kept on every projector like the other keys and never shown again.
 */
function AssistantSheet({ s, voice, byUnit, toast, setData, reload, onClose }) {
  const [busy, setBusy] = useState(''), [key, setKey] = useState('')
  const act = async (id, f, done) => {
    setBusy(id)
    try { const r = await f(); if (r?.error) throw new Error(r.error); if (done) toast(done); return r }
    catch (e) { toast(e.message, true); return null } finally { setBusy('') }
  }
  const providers = s.providers || [], cur = s.provider || 'none'
  // OpenRouter's log-in: this page goes there and comes back (agent AiConnect); [waiting]: one was begun, its code may be typed.
  const [waiting, setWaiting] = useState(false), [code, setCode] = useState('')
  useEffect(() => { api('/api/assistant').then(r => setWaiting(!!r?.login)).catch(() => {}) }, [])
  const connect = () => act('login', () => post('/api/assistant/login', {})).then(r => { if (r?.path) location.href = r.path })
  const useCode = () => act('code', () => post('/api/assistant/login/code', { code: code.trim() }), t('ai_login_done_title')).then(r => { if (r) { setCode(''); setWaiting(false); return reload().then(test) } })
  const p = providers.find(x => x.id === cur)
  const fonoReady = voice?.state === 'connected'
  const nameOf = id => id === 'none' ? t('assist_none') : providers.find(x => x.id === id)?.name || id
  const test = () => act('test', () => post('/api/connections/test', { service: s.id })).then(r => { if (r?.services) setData(r) })
  const choose = id => act('provider', () => post('/api/settings', { assistant: id }), t('assist_saved', nameOf(id))).then(r => r && reload()).then(() => id !== 'none' && test())
  // The model is this provider's own (owner 2026-12-05: "the model should be specific per provider").
  const saveModel = v => act('model', () => post('/api/settings', { [p.model_setting]: v }), t('web_saved_all')).then(reload)
  const saveAddress = v => act('address', () => post('/api/settings', { [s.setting]: v }), t('web_saved_all')).then(reload).then(test)
  const storeKey = clear => act('key', () => post('/api/connections/key', clear ? { service: s.id, clear: 1 } : { service: s.id, key: key.trim() })).then(r => {
    if (!r) return
    setKey('')
    const bad = Object.entries(r.units || {}).filter(([, v]) => v !== 'set' && v !== 'cleared')
    toast(bad.length ? bad.map(([u, v]) => `${byUnit[u]?.name || u}: ${v}`).join(' · ') : t(clear ? 'conn_key_cleared' : 'conn_key_saved'), bad.length > 0)
    return test()
  })
  const units = Object.entries(s.units || {}).filter(([, u]) => u.state !== 'unused')
  const mixed = new Set(units.map(([, u]) => u.state)).size > 1 || units.some(([, u]) => u.error)
  // fono is offered only when the voice connection works: its address and key are that connection's.
  const options = [['none', t('assist_none')], ...providers.filter(x => x.id !== 'fono' || fonoReady || cur === 'fono').map(x => [x.id, x.name])]
  return html`<${Dialog} title=${t('conn_svc_assistant')} onClose=${onClose} className="conndialog servicedialog assistantdialog">
    <div class="connhead"><span class=${'connic big ' + s.state}><${Icon} name="SPARK" size=${40} /></span>
      <div><${State} mark=${SERVICE_MARK[s.state] || SERVICE_MARK.checking} text=${serviceText(s)} />
        <p class="muted">${cur === 'none' ? '' : s.product + ' · '}${t('conn_what_assistant')}</p></div></div>
    ${fonoReady && cur !== 'fono' && html`<div class="connfield usefono"><p>${t('assist_fono_hint')}</p>
      <div class="row end"><button class="btn primary usefonobtn" disabled=${!!busy} onClick=${() => choose('fono')}>${t('assist_use_fono')}</button></div></div>`}
    ${(cur === 'openrouter' ? !s.key_set || s.state === 'key_refused' : cur === 'none' && !fonoReady) && html`<div class="connfield airouter"><p>${t('assist_connect_hint')}</p>
      <div class="row end"><button class="btn primary airouterbtn" disabled=${!!busy} onClick=${connect}>${t('assist_connect')}</button></div>
      ${waiting && html`<p class="muted">${t('assist_code')}</p><div class="row"><input class="txt aicode" autocomplete="off" spellcheck="false" value=${code} aria-label=${t('assist_code')} onInput=${e => setCode(e.target.value)} />
        <button class="btn aicodebtn" disabled=${!!busy || code.trim().length < 8} onClick=${useCode}>${t('assist_code_send')}</button></div>`}</div>`}
    ${mixed && html`<ul class="connunits">${units.map(([u, x]) => html`<li key=${u}><${Chip} p=${byUnit[u]} unit=${u} />
      <${State} mark=${SERVICE_MARK[x.state] || SERVICE_MARK.checking} text=${t('conn_st_' + x.state)} />${x.error && html`<small>${x.error}</small>`}</li>`)}</ul>`}
    ${!mixed && s.detail && html`<p class="conntest bad">${s.detail}</p>`}
    <div class="connfield"><h3>${t('assist_choose')}</h3>
      <${Seg} small value=${cur} onChange=${v => v !== cur && !busy && choose(v)} options=${options} />
      ${!fonoReady && cur !== 'fono' && html`<p class="muted">${t('assist_fono_missing')}</p>`}
      ${cur === 'fono' && !['connected', 'checking'].includes(s.state) && html`<p class="muted">${t('assist_fono_http')}</p>`}</div>
    ${p?.address && html`<label class="connfield"><h3>${t('conn_address')}</h3>
      <${TextField} value=${s.address || ''} max=${400} placeholder="http://192.168.…:11434" disabled=${busy === 'address'} onSave=${saveAddress} />
      <p class="muted">${t('assist_address_hint')}</p></label>`}
    ${p?.key && html`<div class="connfield"><h3>${t('photos_key')} · <span class="muted">${s.key_set ? t('photos_key_set', s.key_hint || '') : t('photos_key_none')}</span></h3>
      <div class="row"><input class="txt connkey" type="password" autocomplete="off" spellcheck="false" value=${key} aria-label=${t('photos_key')}
          placeholder=${t('photos_key_placeholder')} onInput=${e => setKey(e.target.value)} />
        <button class="btn primary savekey" disabled=${!!busy || key.trim().length < 16} onClick=${() => storeKey(false)}>${t('photos_key_save')}</button>
        ${s.key_set && html`<button class="btn danger clearkey" disabled=${!!busy} onClick=${() => storeKey(true)}>${t('photos_key_clear')}</button>`}</div>
      <p class="muted">${t('conn_key_hint')} ${KEY_PAGE[cur] && html`<a href=${KEY_PAGE[cur]} target="_blank" rel="noopener">${t('assist_get_key')} ↗</a>`}</p>
      <p class="muted">${t('assist_cost')}</p></div>`}
    ${p && html`<p class=${'connfield assistcan' + (s.can && !s.can.tools ? ' bad' : '')}>${t(!s.can ? 'assist_can_unknown' : !s.can.tools ? 'assist_can_none' : s.can.sees === false ? 'assist_can_blind' : 'assist_can_full')}</p>`}
    ${p?.model_setting && html`<label class="connfield assistmodel"><h3>${t('assist_model')}</h3>
      <${TextField} key=${cur} value=${s.model || ''} max=${120} placeholder=${p.model_default || ''} disabled=${busy === 'model'} onSave=${saveModel} />
      <p class="muted">${t('assist_model_hint')}</p></label>`}
    <div class="row end"><button class="btn testservice" disabled=${!!busy || s.state === 'not_set'} onClick=${test}>${busy === 'test' ? t('conn_testing') : t('conn_test')}</button></div>
  </${Dialog}>`
}
