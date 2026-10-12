// Polyorama web UI (plan web-ui W4, cluster plan C6): Preact + htm, no build step. Talks only to
// the unit that serves it; that unit relays calls for any other member (`/api/u/<unit>/…`) and
// streams every member's events (`/api/events?scope=cluster`), so one address configures them all.
import { html, render, useState, useEffect, useRef, useMemo, useCallback } from './vendor/preact-htm.js'
import { iconSvg } from './icons.js'

// ---- i18n: the launcher's strings.xml (EN/RO), turned into i18n.json at build time ------------

let STR = { en: {}, ro: {} }
let LANG = 'en'
const pickLang = pref => (pref === 'en' || pref === 'ro') ? pref : ((navigator.language || 'en').toLowerCase().startsWith('ro') ? 'ro' : 'en')
// The per-browser language choice is gone (settings cleanup v1): the page follows the walls' setting.
try { localStorage.removeItem('polyorama.lang') } catch (e) { /* private mode */ }
/** t('web_after_s', 3): Android-style %1$s / %1$d placeholders. */
const t = (key, ...args) => {
  const s = STR[LANG]?.[key] ?? STR.en?.[key] ?? key
  return s.replace(/%(\d)\$[sd]/g, (_, i) => String(args[+i - 1] ?? ''))
}
const has = key => STR[LANG]?.[key] != null || STR.en?.[key] != null

// ---- API ---------------------------------------------------------------------------------------

const SESSION = 'polyorama.session'
let session = localStorage.getItem(SESSION) || ''
let onUnauthorized = () => {}

async function api(path, { method = 'GET', body } = {}) {
  const headers = {}
  if (session) headers.Authorization = 'Bearer ' + session
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const r = await fetch(path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) })
  let data = null
  try { data = await r.json() } catch (e) { /* text or empty */ }
  if (r.status === 401) onUnauthorized()
  if (!r.ok && !(r.status === 409 && data)) throw new Error(data?.error || data?.result || `${r.status} ${r.statusText}`)
  return data
}
const post = (path, body = {}) => api(path, { method: 'POST', body })
/** The same API path on member [unit] (relayed by the unit serving this page; itself = direct). */
let SELF = ''
const on = (unit, path) => !unit || unit === SELF ? path : `/api/u/${unit}${path}`
const q = o => Object.entries(o).filter(([, v]) => v !== undefined && v !== '').map(([k, v]) => `${encodeURIComponent(k)}=${encodeURIComponent(v)}`).join('&')

/** A run result with one entry per wall -> a short line for the toast. */
function summarize(r) {
  if (!r) return ''
  const rs = r.results || []
  if (rs.length <= 1) return r.ok ? t('web_done') : (r.result || r.error || '?')
  const bad = rs.filter(x => !x.ok)
  return bad.length === 0 ? `${t('web_done')} · ${rs.length}/${rs.length}` : bad.map(x => `${x.unit === 'self' ? t('web_this_wall') : x.unit}: ${x.result}`).join(' · ')
}

// ---- Small pieces --------------------------------------------------------------------------------

const Icon = ({ name, size = 28, stroke = 6 }) => html`<span style="display:inline-flex" dangerouslySetInnerHTML=${{ __html: iconSvg(name, size, stroke) }} />`
const accentVar = wall => `var(--a${((wall % 5) + 5) % 5})`
const fmt = (v, d = 0) => v == null || Number.isNaN(v) ? '–' : Number(v).toFixed(d)
const dur = s => {
  if (s == null || s < 0) return '–'
  const d = Math.floor(s / 86400), h = Math.floor(s % 86400 / 3600), m = Math.floor(s % 3600 / 60)
  return d ? `${d}d ${h}h` : h ? `${h}h ${m}m` : `${m}m`
}

function Tile({ icon, label, hint, onClick, disabled, accent }) {
  const [busy, setBusy] = useState(false)
  const run = async () => { setBusy(true); try { await onClick() } finally { setBusy(false) } }
  return html`<button class=${'tile' + (busy ? ' busy' : '')} disabled=${disabled || busy} onClick=${run}
      style=${accent ? `--accent:${accent}` : ''}>
    <${Icon} name=${icon} size=${34} />
    <div><div class="lbl">${label}</div>${hint && html`<div class="hint">${hint}</div>`}</div>
  </button>`
}

function Seg({ value, options, onChange, disabled, small }) {
  return html`<div class=${'seg' + (small ? ' small' : '')}>${options.map(([v, l]) => html`<button class=${v === value ? 'on' : ''} disabled=${disabled}
    aria-pressed=${v === value} onClick=${() => v !== value && onChange(v)}>${l}</button>`)}</div>`
}

// ---- Login ---------------------------------------------------------------------------------------

function Login({ onDone }) {
  const [pin, setPin] = useState('')
  const [err, setErr] = useState('')
  const submit = async e => {
    e.preventDefault()
    setErr('')
    try {
      const r = await post('/api/auth/login', { pin })
      if (r?.session) { session = r.session; localStorage.setItem(SESSION, session) }
      onDone()
    } catch (x) { setErr(x.message.includes('wrong') ? t('web_wrong_pin') : x.message); setPin('') }
  }
  return html`<form class="login" onSubmit=${submit}><div class="box">
    <div class="brand"><${Bars} /><span class="name">Polyorama</span></div>
    <h1>${t('web_login_title')}</h1>
    <input type="password" inputmode="numeric" autocomplete="current-password" maxlength="8" autofocus
      value=${pin} onInput=${e => setPin(e.target.value.replace(/\D/g, ''))} />
    <div class="err-text">${err}</div>
    <button class="btn primary" disabled=${pin.length < 4}>${t('web_login')}</button>
  </div></form>`
}

const Bars = () => html`<span class="bars">${[0, 1, 2].map(i => html`<i style=${`background:${accentVar(i)}`} />`)}</span>`

// ---- Walls / cluster -----------------------------------------------------------------------------

function Walls({ cluster, reload, toast, unit, pick }) {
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
const guardOk = w => !w.guard || w.guard === 'ok' || w.guard === 'mode active'

function WallCard({ w, selected, onRun, onConfigure }) {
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

// ---- Show: presets, scenes, ambient, effects ----------------------------------------------------

function Show({ actions, presets, reload, toast, info }) {
  const [editing, setEditing] = useState(null) // preset being edited, or {} for a new one
  const byId = useMemo(() => Object.fromEntries((actions?.actions || []).map(a => [a.id, a])), [actions])
  const run = async (id, params = {}, target = 'all') => {
    const r = await post('/api/actions/run?' + q({ id, target, ...params })); toast(summarize(r), !r?.ok)
  }
  const runPreset = async p => { const r = await post('/api/presets/run?' + q({ id: p.id })); toast(`${p.name}: ${summarize(r)}`, !r?.ok) }
  const scenes = (actions?.actions || []).filter(a => a.kind === 'scene')
  const effects = (actions?.actions || []).filter(a => a.kind === 'effect')
  const savePresets = async list => {
    await post('/api/presets', { presets: list })
    setEditing(null); reload(); toast(t('web_done'))
  }
  if (editing) return html`<${PresetEditor} preset=${editing} presets=${presets} byId=${byId} actions=${actions}
    onCancel=${() => setEditing(null)} onSave=${savePresets} toast=${toast} />`
  return html`
    <div class="top"><h1>${t('page_show')}</h1></div>
    <h2>${t('web_presets')}</h2>
    <div class="grid">
      ${(presets?.presets || []).map(p => html`<div class="card preset">
        <div class="title" style="font-size:20px">${p.name}</div>
        <div class="meta">${p.steps.map(s => stepText(s, byId)).join(' → ')}</div>
        <div class="row"><button class="btn primary small" onClick=${() => runPreset(p)}>${t('web_run')}</button>
          <button class="btn small" onClick=${() => setEditing(p)}>${t('web_edit')}</button></div>
      </div>`)}
      <button class="tile" onClick=${() => setEditing({ name: '', steps: [{ action: 'wake', params: {}, walls: [], delay_ms: 0 }] })}>
        <span class="muted" style="font-size:34px;line-height:34px">+</span><div class="lbl">${t('web_new_preset')}</div></button>
    </div>

    <h2>${t('card_scenes')}</h2>
    <div class="grid">${scenes.map(s => html`<${SceneCard} a=${s} run=${run} />`)}
      <div class="card"><div class="row" style="justify-content:space-between">
        <div><div class="title" style="font-size:18px">${t('card_ambient')}</div><div class="muted" style="font-size:13px">${t('card_ambient_hint')}</div></div>
        <${Icon} name="WAVES" size=${34} /></div>
        <div class="row" style="margin-top:12px">
          <button class="btn small" onClick=${() => run('show_ambient')}>${t('web_run')}</button>
          <button class="btn small" onClick=${() => run('menu')}>${t('act_menu')}</button></div>
      </div>
    </div>

    <h2>${t('web_effects')}</h2>
    <div class="grid tiles">
      ${effects.map(e => html`<${Tile} icon=${e.icon} label=${t(e.label)} hint=${t('web_all_walls')} onClick=${() => run(e.id)} />`)}
      <${Tile} icon="FILM" label=${t('card_video')} hint=${t('web_coming')} disabled=${true} onClick=${() => {}} />
    </div>`
}

const optLabel = (p, o) => { const i = p.options.indexOf(o); const l = p.labels[i]; return l ? t(l) : o }
function stepText(s, byId) {
  const a = byId[s.action]
  let txt = a ? t(a.label) : s.action
  const ps = Object.entries(s.params || {})
  if (a && ps.length) txt += ' (' + ps.map(([k, v]) => { const p = a.params.find(x => x.key === k); return p ? optLabel(p, v) : v }).join(', ') + ')'
  if (s.walls?.length) txt += ' · ' + s.walls.map(w => w + 1).join(',')
  if (s.delay_ms) txt += ' · ' + t('web_after_s', s.delay_ms / 1000)
  return txt
}

function SceneCard({ a, run }) {
  const [vals, setVals] = useState(Object.fromEntries(a.params.map(p => [p.key, p.default])))
  return html`<div class="card"><div class="row" style="justify-content:space-between">
      <div class="title" style="font-size:18px">${t(a.label)}</div><${Icon} name=${a.icon} size=${34} /></div>
    <div class="form" style="margin:12px 0">${a.params.map(p => html`<label class="f">${t(p.label)}
      <select value=${vals[p.key]} onChange=${e => setVals({ ...vals, [p.key]: e.target.value })}>
        ${p.options.map(o => html`<option value=${o}>${optLabel(p, o)}</option>`)}</select></label>`)}</div>
    <div class="row"><button class="btn primary small" onClick=${() => run(a.id, vals)}>${t('web_run')}</button>
      <button class="btn small" onClick=${() => run('menu')}>${t('act_menu')}</button></div>
  </div>`
}

function PresetEditor({ preset, presets, byId, actions, onCancel, onSave, toast }) {
  const [name, setName] = useState(preset.name || '')
  const [steps, setSteps] = useState(preset.steps.map(s => ({ ...s, params: { ...(s.params || {}) }, walls: [...(s.walls || [])] })))
  const choices = (actions?.actions || []).filter(a => a.available !== 'coming')
  const set = (i, patch) => setSteps(steps.map((s, j) => j === i ? { ...s, ...patch } : s))
  const others = (presets?.presets || []).filter(p => p.id !== preset.id)
  const save = async () => {
    const mine = { ...(preset.id ? { id: preset.id } : {}), name: name.trim(), steps }
    try { await onSave([...others, mine]) } catch (e) { toast(e.message, true) }
  }
  const remove = async () => { try { await onSave(others) } catch (e) { toast(e.message, true) } }
  return html`
    <div class="top"><h1>${preset.id ? t('web_edit') : t('web_new_preset')}</h1></div>
    <div class="card">
      <label class="f">${t('web_name')}<input value=${name} maxlength="40" onInput=${e => setName(e.target.value)} /></label>
      <div class="steps">${steps.map((s, i) => {
        const a = byId[s.action]
        return html`<div class="step">
          <select value=${s.action} onChange=${e => {
            const na = byId[e.target.value]
            set(i, { action: e.target.value, params: Object.fromEntries((na?.params || []).filter(p => p.required).map(p => [p.key, p.default])) })
          }}>${choices.map(c => html`<option value=${c.id}>${t(c.label)}</option>`)}</select>
          <button class="btn small danger" onClick=${() => setSteps(steps.filter((_, j) => j !== i))}>×</button>
          <div class="opts">
            ${(a?.params || []).map(p => html`<select value=${s.params[p.key] ?? ''} onChange=${e => set(i, { params: { ...s.params, [p.key]: e.target.value } })}>
              ${!p.required && html`<option value="">${t(p.label)}: –</option>`}
              ${p.options.map(o => html`<option value=${o}>${t(p.label)}: ${optLabel(p, o)}</option>`)}</select>`)}
            <label class="muted" style="font-size:13px">${t('web_after_s', '')}
              <input type="number" min="0" max="600" step="0.5" value=${s.delay_ms / 1000}
                onInput=${e => set(i, { delay_ms: Math.round(Math.max(0, +e.target.value || 0) * 1000) })} /></label>
            <input placeholder=${t('web_every_wall')} style="width:120px" value=${s.walls.map(w => w + 1).join(',')}
              onChange=${e => set(i, { walls: e.target.value.split(',').map(x => parseInt(x, 10) - 1).filter(x => x >= 0 && x < 5) })} />
          </div>
        </div>`
      })}</div>
      <div class="row" style="justify-content:space-between">
        <button class="btn small" disabled=${steps.length >= 16} onClick=${() => setSteps([...steps, { action: 'effect.sweep', params: {}, walls: [], delay_ms: 0 }])}>+ ${t('web_add_step')}</button>
        <div class="row">
          ${preset.id && html`<button class="btn danger" onClick=${remove}>${t('web_delete')}</button>`}
          <button class="btn" onClick=${onCancel}>${t('web_cancel')}</button>
          <button class="btn primary" disabled=${!name.trim() || !steps.length} onClick=${save}>${t('web_save')}</button>
        </div>
      </div>
    </div>`
}

// ---- Status: live telemetry + 24 h history ---------------------------------------------------------

function Status({ tele, history, live }) {
  if (!tele) return html`<h1>${t('status_title')}</h1><p class="muted">${t('web_no_history')}</p>`
  const lvl = tele.alarm?.level
  const soc = Math.max(tele.temp?.cpu_c ?? 0, tele.temp?.gpu_c ?? 0)
  const c = tele.counters || {}
  const Card = (k, v, unit, cls = '') => html`<div class=${'card ' + cls}><div class="k">${k}</div><div class="v">${v}<small>${unit || ''}</small></div></div>`
  return html`
    <div class="top"><h1>${t('status_title')}</h1>
      <span class=${'live' + (live ? ' on' : '')}><i />${live ? t('web_live') : t('web_reconnecting')}</span></div>
    <div class="grid tiles" style="margin-top:14px">
      ${Card(t('st_temp') + ' SoC', fmt(soc, 1), '°C', lvl === 'critical' ? 'lit' : '')}
      ${Card(t('web_alarm'), html`<span class=${'pill' + (lvl === 'ok' ? ' on' : lvl === 'warning' ? ' warn' : ' alert')}>${lvl}</span>`, '')}
      ${Card(t('web_fan'), fmt(tele.fan?.tach), ' rpm')}
      ${Card('CPU', fmt(tele.cpu?.usage_pct), '%')}
      ${Card('RAM', fmt(tele.memory?.available_mb), ' MB')}
      ${Card('Wi-Fi', fmt(tele.wifi?.rssi_dbm), ' dBm')}
      ${Card(t('web_lamp_hours'), fmt(c.lamp_hours, 1), ' h')}
      ${Card(t('web_uptime'), dur(tele.uptime_s), '')}
      ${Card(t('st_guard'), tele.guard || tele.guard_mode || '?', '')}
      ${Card(t('web_awake'), tele.power?.lamp_on ? '●' : '○', '')}
    </div>
    <h2>${t('web_temp_chart')}</h2>
    <div class="card"><${Chart} h=${history} keys=${['cpu_c', 'gpu_c']} colors=${['var(--a0)', 'var(--a2)']} min=${30} max=${95}
      thresholds=${[[tele.alarm?.warn_c, 'var(--warn)'], [tele.alarm?.crit_c, 'var(--alert)']]} unit="°C" />
      <div class="legend"><span><i style="background:var(--a0)" />CPU</span><span><i style="background:var(--a2)" />GPU</span>
        <span><i style="background:var(--warn)" />${t('web_warn')} ${tele.alarm?.warn_c}°</span><span><i style="background:var(--alert)" />${t('web_crit')} ${tele.alarm?.crit_c}°</span></div></div>
    <h2>${t('web_fan')} · CPU</h2>
    <div class="card"><${Chart} h=${history} keys=${['fan']} colors=${['var(--a1)']} unit=" rpm" />
      <${Chart} h=${history} keys=${['cpu_pct']} colors=${['var(--a3)']} min=${0} max=${100} unit="%" small=${true} /></div>`
}

/** A minimal SVG line chart over /api/history (per-minute buckets, null = gap). */
function Chart({ h: full, keys, colors, min, max, thresholds = [], unit = '', small = false }) {
  const W = 720, H = small ? 110 : 190, P = 30
  if (!full || !full[keys[0]]?.length) return html`<p class="muted">${t('web_no_history')}</p>`
  // Start at the first sample (a fresh boot has hours of empty minutes), but show at least 1 h.
  const len = full[keys[0]].length
  let first = Math.min(...keys.map(k => { const i = full[k].findIndex(v => v != null); return i < 0 ? len : i }))
  first = Math.max(0, Math.min(first, len - 60))
  const h = Object.fromEntries(keys.map(k => [k, full[k].slice(first)]))
  const n = h[keys[0]].length
  const vals = keys.flatMap(k => h[k]).filter(v => v != null)
  const lo = min ?? Math.floor(Math.min(...vals) * 0.95), hi = max ?? Math.ceil(Math.max(...vals, lo + 1) * 1.05)
  const x = i => P + (W - P - 6) * (n <= 1 ? 1 : i / (n - 1))
  const y = v => H - 18 - (H - 26) * (Math.min(Math.max(v, lo), hi) - lo) / (hi - lo || 1)
  const path = k => {
    let d = '', pen = false
    h[k].forEach((v, i) => { if (v == null) { pen = false; return } d += (pen ? 'L' : 'M') + x(i).toFixed(1) + ' ' + y(v).toFixed(1); pen = true })
    return d
  }
  const ticks = [lo, (lo + hi) / 2, hi]
  const hours = n / 60
  return html`<svg class="chart" viewBox=${`0 0 ${W} ${H}`} preserveAspectRatio="none" style=${small ? 'height:110px' : ''}>
    ${ticks.map(v => html`<line class="gridl" x1=${P} x2=${W} y1=${y(v)} y2=${y(v)} /><text x="0" y=${y(v) + 4}>${Math.round(v)}${unit.trim() === '°C' ? '°' : ''}</text>`)}
    ${thresholds.filter(([v]) => v != null && v >= lo && v <= hi).map(([v, c]) => html`<line class="thr" x1=${P} x2=${W} y1=${y(v)} y2=${y(v)} stroke=${c} />`)}
    ${keys.map((k, i) => html`<path d=${path(k)} fill="none" stroke=${colors[i]} stroke-width="2" stroke-linejoin="round" vector-effect="non-scaling-stroke" />`)}
    <text x=${P} y=${H - 2}>−${hours >= 1 ? Math.round(hours) + ' h' : n + ' min'}</text><text x=${W - 30} y=${H - 2}>0</text>
  </svg>`
}

// ---- Light: the projector as a lamp (plan light-fixtures v3) ---------------------------------------

/** #RRGGBB <-> the API's decimal rgb. */
const toHex = n => '#' + (n & 0xFFFFFF).toString(16).padStart(6, '0')
const fromHex = s => parseInt(s.slice(1), 16)

function Light({ toast }) {
  const [l, setL] = useState(null)
  // The Sun/Moon lamp's look: cluster settings lamp_<scene>_<setting> (one value, every wall).
  const [looks, setLooks] = useState([])
  const loadLooks = () => api('/api/settings').then(r => setLooks((r?.settings || []).filter(d => d.key.startsWith('lamp_')))).catch(() => {})
  useEffect(() => { api('/api/light').then(setL).catch(() => {}); loadLooks() }, [])
  if (!l) return html`<div class="top"><h1>${t('light_title')}</h1></div><p class="muted">…</p>`
  const sceneLabel = id => id === 'sun' ? t('scene_sun') : (id === 'moon' || id === 'planets') ? t('scene_moon') : id
  const set = async patch => {
    const n = { ...l, ...patch }
    setL(n)
    try {
      const r = await post('/api/light?' + q({ on: n.on ? 1 : 0, brightness: n.brightness, rgb: n.rgb,
        mask: n.mask, fade: n.fade_ms, transition: n.transition, content: n.content }))
      setL(r)
    } catch (e) { toast(e.message, true) }
  }
  return html`
    <div class="top"><h1>${t('light_title')}</h1>
      <span class=${'live' + (l.on ? ' on' : '')}><i />${l.on ? t('light_on') : t('light_off')}</span></div>
    <p class="sub">${t('set_light_hint')}</p>
    <div class="card"><div class="form">
      <label class="f">${t('light_on')}
        <${Seg} value=${l.on ? 'on' : 'off'} options=${[['on', t('light_on')], ['off', t('light_off')]]} onChange=${v => set({ on: v === 'on' })} /></label>
      <label class="f">${t('light_brightness')} · ${Math.round(l.brightness * 100 / 255)}%
        <input type="range" min="0" max="255" value=${l.brightness} onInput=${e => set({ brightness: +e.target.value })} /></label>
      <label class="f">${t('light_color')}
        <input type="color" value=${toHex(l.rgb)} onInput=${e => set({ rgb: fromHex(e.target.value) })} /></label>
      <label class="f">${t('light_mask')}
        <select value=${l.mask} onChange=${e => set({ mask: e.target.value })}>
          ${(l.masks || []).map(m => html`<option value=${m.id}>${t('mask_' + m.id) !== 'mask_' + m.id ? t('mask_' + m.id) : m.name}</option>`)}</select></label>
      <label class="f">${t('light_transition')}
        <${Seg} value=${l.transition} options=${(l.transitions || []).map(x => [x, t('trans_' + x)])} onChange=${v => set({ transition: v })} /></label>
      <label class="f">${t('light_fade')} · ${l.fade_ms === 0 ? t('light_fade_instant') : l.fade_ms + ' ms'}
        <input type="range" min="0" max=${l.max_fade_ms || 5000} step="250" value=${l.fade_ms} onInput=${e => set({ fade_ms: +e.target.value })} /></label>
      <label class="f">${t('light_content')}
        <select value=${l.content} onChange=${e => set({ content: e.target.value })}>
          <option value="">${t('light_plain')}</option>
          ${(l.scenes || []).map(s => html`<option value=${s}>${sceneLabel(s)}</option>`)}</select></label>
      ${looks.filter(d => l.content && d.key.startsWith('lamp_' + (l.content === 'planets' ? 'moon' : l.content) + '_')).map(d => html`
        <${DefCard} d=${d} value=${d.value} onSet=${async v => {
          try { const r = await post('/api/settings', { [d.key]: v }); if (r?.error) throw new Error(r.error); loadLooks() }
          catch (e) { toast(e.message, true) } }} />`)}
    </div></div>
    <p class="muted" style="font-size:13px">${t('web_light_hint')}</p>`
}


// ---- Settings: one card per setting, built from GET /api/settings (schema + value + source) -------
// Every card: a leading line icon, a title, the control and a hint. Every change saves at once
// (choices on tap, sliders on release, text on Enter/blur, steppers after a short pause); the card
// shows ✓ and a toast says where it went. Cluster settings reach every wall; the projector block
// below is for the selected unit only (relayed via /api/u/<unit>).

/** One app's icon: our line icon for the apps we know, the app's real icon otherwise. */
function AppIcon({ app, unit, size = 34 }) {
  const [broken, setBroken] = useState(false)
  if (!app) return null
  if ((app.icon && app.icon !== 'real') || broken) return html`<${Icon} name=${broken ? 'APP' : app.icon.toUpperCase()} size=${size} />`
  return html`<img class="appic" width=${size} height=${size} alt="" decoding="async" onError=${() => setBroken(true)}
    src=${on(unit, '/api/apps/icon?' + q({ package: app.package, token: session }))} />`
}

/** The chooser for one slot: a sheet of every launchable app on the wall, with its icon. */
function AppPicker({ apps, current, unit, onPick, onClose }) {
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
function AppsSection({ toast, unit, wallName }) {
  const [data, setData] = useState(null)
  const [slots, setSlots] = useState([])
  const [picking, setPicking] = useState(null)
  const [failed, setFailed] = useState(false)
  useEffect(() => {
    setData(null); setFailed(false)
    api(on(unit, '/api/apps')).then(d => { setData(d); setSlots((d.slots || []).map(s => s.package || '')) }).catch(() => setFailed(true))
  }, [unit])
  const head = html`<${Sec} icon="GRID" title=${t('web_apps')} sub=${t('web_apps_hint')} />`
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
  return html`${head}
    <div class="slots">
      ${slots.map((pkg, i) => {
        const a = byPkg[pkg]
        return html`<button class=${'slot' + (a ? '' : ' empty')} onClick=${() => setPicking(i)}>
          <span class="ic">${a ? html`<${AppIcon} app=${a} unit=${unit} size=${40} />` : html`<span class="plus">+</span>`}</span>
          <span class="nm">${a ? a.label : (pkg || t('card_add_app'))}</span>
          <span class="idx">${t('web_app_slot', i + 1)}</span>
        </button>`
      })}
    </div>
    ${picking != null && html`<${AppPicker} apps=${apps} unit=${unit} current=${slots[picking]}
      onPick=${pkg => choose(picking, pkg)} onClose=${() => setPicking(null)} />`}`
}

/** A section header: line icon, title, an optional one-line explanation and something on the right. */
function Sec({ icon, title, sub, right }) {
  return html`<div class="sec">
    <h2><${Icon} name=${icon} size=${16} />${title}</h2>${right || ''}
    ${sub && html`<p class="secsub">${sub}</p>`}
  </div>`
}

/** Save state of one card: '' | 'busy' | 'ok' | 'err'. The mark fades by itself. */
function useSave() {
  const [st, setSt] = useState('')
  const timer = useRef(0)
  useEffect(() => () => clearTimeout(timer.current), [])
  const run = useCallback(async f => {
    clearTimeout(timer.current); setSt('busy')
    try { await f(); setSt('ok'); timer.current = setTimeout(() => setSt(''), 1800) }
    catch (e) { setSt('err'); timer.current = setTimeout(() => setSt(''), 4000) }
  }, [])
  return [st, run]
}

const SaveMark = ({ state }) => html`<span class=${'savemark ' + (state || '')} aria-live="polite">${state === 'ok' ? '✓' : state === 'err' ? '!' : ''}</span>`

/** One setting card. [inline]: the control sits in the header row (text, switch). */
function SettingCard({ icon, title, hint, state, inline = false, wide = false, chip, children }) {
  return html`<div class=${'card set' + (inline ? ' inline' : '') + (wide ? ' wide' : '')}>
    <div class="sethead">
      <span class="setic"><${Icon} name=${icon} size=${22} /></span>
      <div class="stitle">${title}</div>
      ${inline && children}
      <${SaveMark} state=${state} />
      ${chip}
    </div>
    ${hint && html`<div class="shint">${hint}</div>`}
    ${!inline && children && html`<div class="setbody">${children}</div>`}
  </div>`
}

function Switch({ on: isOn, disabled, onChange, label }) {
  return html`<button class=${'switch' + (isOn ? ' on' : '')} role="switch" aria-checked=${!!isOn} aria-label=${label}
    disabled=${disabled} onClick=${() => onChange(!isOn)} />`
}

/** A − value + stepper. */
function Stepper({ label, color, value, unit, onDec, onInc, decOff, incOff }) {
  return html`<div class="stepper">
    ${label && html`<span class="slbl" style=${color ? `color:${color}` : ''}>${label}</span>`}
    <div class="sctl">
      <button onClick=${onDec} disabled=${decOff} aria-label="−">−</button>
      <span class="sv">${value}${unit && html`<small>${unit}</small>`}</span>
      <button onClick=${onInc} disabled=${incOff} aria-label="+">+</button>
    </div>
  </div>`
}

/** Text saved on Enter or when the field loses focus; Escape puts the saved value back. */
function TextField({ value, max, placeholder, disabled, onSave }) {
  const [draft, setDraft] = useState(value ?? '')
  const esc = useRef(false)
  useEffect(() => setDraft(value ?? ''), [value])
  const commit = () => {
    if (esc.current) { esc.current = false; setDraft(value ?? ''); return }
    const v = draft.trim()
    if (v !== (value ?? '')) onSave(v); else setDraft(value ?? '')
  }
  return html`<input class="txt" value=${draft} maxlength=${max || 253} placeholder=${placeholder || ''} disabled=${disabled}
    onInput=${e => setDraft(e.target.value)} onBlur=${commit}
    onKeyDown=${e => { if (e.key === 'Enter') e.target.blur(); if (e.key === 'Escape') { esc.current = true; e.target.blur() } }} />`
}

/** A range slider that saves on release; the number follows the thumb. */
function Slider({ value, min, max, disabled, onSave }) {
  const [v, setV] = useState(value)
  useEffect(() => setV(value), [value])
  return html`<div class="slider">
    <input type="range" min=${min} max=${max} value=${v ?? min} disabled=${disabled || value == null}
      onInput=${e => setV(+e.target.value)} onChange=${e => onSave(e.target.value)} />
    <span class="sval">${v ?? '–'}</span></div>`
}

/** Minutes with sensible steps; 0 = never. Saved after a short pause, so a few taps make one change. */
const MIN_STEPS = [0, 1, 2, 3, 5, 10, 15, 20, 30, 45, 60, 90, 120, 180, 240]
function MinutesField({ d, value, onSave }) {
  const [v, setV] = useState(+value || 0)
  const timer = useRef(0)
  useEffect(() => setV(+value || 0), [value])
  useEffect(() => () => clearTimeout(timer.current), [])
  const steps = MIN_STEPS.filter(x => x >= d.min && x <= d.max)
  const move = dir => {
    const next = dir > 0 ? steps.find(x => x > v) : [...steps].reverse().find(x => x < v)
    if (next == null) return
    setV(next); clearTimeout(timer.current)
    timer.current = setTimeout(() => onSave(String(next)), 700)
  }
  return html`<${Stepper} value=${v === 0 ? t('idle_never') : v} unit=${v === 0 ? '' : ' min'}
    onDec=${() => move(-1)} onInc=${() => move(1)} decOff=${v <= d.min} incOff=${v >= d.max} />`
}

/** Temperature alarm: normal → warn → crit bands over the range, the current temperature, steppers. */
function AlarmBar({ warn, crit, now, lo, hi, onChange }) {
  const pct = v => Math.max(0, Math.min(100, (v - lo) / (hi - lo) * 100))
  const n = now == null ? null : Math.round(now)
  return html`<div class="alarm">
    <div class="bar">
      <div class="zone ok" style=${`left:0;width:${pct(warn)}%`} />
      <div class="zone warn" style=${`left:${pct(warn)}%;width:${Math.max(0, pct(crit) - pct(warn))}%`} />
      <div class="zone crit" style=${`left:${pct(crit)}%;right:0`} />
      ${n != null && html`<div class="nowmk" style=${`left:${pct(n)}%`} />`}
    </div>
    <div class="scale"><span>${lo}°C</span>
      ${n != null && html`<span class=${'now' + (n >= crit ? ' crit' : n >= warn ? ' warn' : '')}>${t('web_now')} <b>${n}°C</b></span>`}
      <span>${hi}°C</span></div>
    <div class="steppers">
      <${Stepper} label=${t('web_warn')} color="var(--warn)" value=${warn} unit="°C" decOff=${warn <= lo} incOff=${warn >= crit - 1}
        onDec=${() => onChange(warn - 1, crit)} onInc=${() => onChange(warn + 1, crit)} />
      <${Stepper} label=${t('web_crit')} color="var(--alert)" value=${crit} unit="°C" decOff=${crit <= warn + 1} incOff=${crit >= hi}
        onDec=${() => onChange(warn, crit - 1)} onInc=${() => onChange(warn, crit + 1)} />
    </div>
  </div>`
}

/**
 * The alarm pair is shared by the cluster with a per-wall override. The scope chip is that
 * choice: "All walls" edits the cluster value; "<wall> only" keeps an override on that wall.
 */
function AlarmCard({ sel, unit, wallName, now, setAt }) {
  const wd = (sel?.settings || []).find(d => d.key === 'alarm_warn_c')
  const cd = (sel?.settings || []).find(d => d.key === 'alarm_crit_c')
  const own = wd?.source === 'override' || cd?.source === 'override'
  const [scope, setScope] = useState(own ? 'wall' : 'all')
  const [warn, setWarn] = useState(+(wd?.value ?? 80))
  const [crit, setCrit] = useState(+(cd?.value ?? 85))
  const [st, run] = useSave()
  const timer = useRef(0)
  useEffect(() => setScope(own ? 'wall' : 'all'), [own, unit])
  useEffect(() => { setWarn(+(wd?.value ?? 80)); setCrit(+(cd?.value ?? 85)) }, [wd?.value, cd?.value])
  useEffect(() => () => clearTimeout(timer.current), [])
  if (!wd || !cd) return null
  const send = (w, c, sc) => sc === 'all'
    ? setAt('', { alarm_warn_c: String(w), alarm_crit_c: String(c) })
    : setAt(unit, { 'override.alarm_warn_c': String(w), 'override.alarm_crit_c': String(c) })
  const change = (w, c) => {
    setWarn(w); setCrit(c); clearTimeout(timer.current)
    timer.current = setTimeout(() => run(() => send(w, c, scope)), 600)
  }
  const toggle = () => {
    clearTimeout(timer.current)
    if (scope === 'all') { setScope('wall'); run(() => send(warn, crit, 'wall')) }
    else { setScope('all'); run(() => setAt(unit, { 'override.alarm_warn_c': '', 'override.alarm_crit_c': '' })) }
  }
  const chip = html`<button class=${'scope' + (scope === 'all' ? ' on' : ' own')} title=${t('web_scope_hint')} onClick=${toggle}>
    <${Icon} name=${scope === 'all' ? 'POWER_ALL' : 'POWER'} size=${14} />
    <span>${scope === 'all' ? t('web_all_walls') : t('web_only', wallName)}</span></button>`
  return html`<${SettingCard} icon="THERMO" title=${t('web_alarm')} state=${st} chip=${chip}
    hint=${scope === 'wall' ? t('web_alarm_own_hint', wd.cluster_value, cd.cluster_value) : t('web_alarm_hint')}>
    <${AlarmBar} warn=${warn} crit=${crit} now=${now} lo=${wd.min ?? 50} hi=${wd.max ?? 110} onChange=${change} />
  </${SettingCard}>`
}

/**
 * Security (cluster-wide): a normal card with the "Require PIN" switch. The PIN field only shows
 * while a PIN is being set or changed; paired clients fold into a closed list.
 */
function SecurityCard({ info, reload, toast, logout }) {
  const [pin, setPin] = useState('')
  const [editing, setEditing] = useState(false)
  const [auth, setAuth] = useState(null)
  const pinSet = !!info?.auth?.pin_set
  useEffect(() => { api('/api/auth').then(setAuth).catch(() => setAuth(null)) }, [pinSet])
  const cancel = () => { setEditing(false); setPin('') }
  const apply = async p => {
    if (!p && !confirm(t('web_pin_remove_confirm'))) return
    try { await post('/api/auth/pin', { pin: p }); cancel(); toast(t('web_done')); if (p) logout(); else reload() }
    catch (e) { toast(e.message, true) }
  }
  const sw = html`<${Switch} on=${pinSet || editing} label=${t('web_require_pin')}
    onChange=${v => v ? setEditing(true) : pinSet ? apply('') : cancel()} />`
  const tokens = auth?.tokens || []
  const body = editing
    ? html`<div class="pinrow">
        <input type="password" inputmode="numeric" maxlength="8" autofocus placeholder=${t('web_pin_new')} value=${pin}
          onInput=${e => setPin(e.target.value.replace(/\D/g, ''))}
          onKeyDown=${e => { if (e.key === 'Enter' && pin.length >= 4) apply(pin); if (e.key === 'Escape') cancel() }} />
        <button class="btn small primary" disabled=${pin.length < 4} onClick=${() => apply(pin)}>${t('web_save')}</button>
        <button class="btn small" onClick=${cancel}>${t('web_cancel')}</button></div>`
    : pinSet ? html`<div class="row"><button class="btn small" onClick=${() => setEditing(true)}>${t('web_change_pin')}</button>
        <button class="btn small" onClick=${logout}>${t('web_logout')}</button></div>` : null
  const list = tokens.length > 0 && html`<details class="tokens"><summary>${t('web_tokens')} (${tokens.length})</summary>
    ${tokens.map(k => html`<div class="tok">
      <span>${k.name} <span class="muted">· ${new Date(k.created_ms).toLocaleDateString()}</span></span>
      <button class="btn small danger" onClick=${async () => { await post('/api/auth/revoke?' + q({ id: k.id })); setAuth(await api('/api/auth')) }}>${t('web_revoke')}</button></div>`)}
  </details>`
  return html`<${SettingCard} icon="LOCK" title=${t('web_require_pin')} chip=${sw}
    hint=${pinSet || editing ? t('web_pin_hint') : t('web_pin_off_hint')}>${(body || list) && html`${body}${list}`}</${SettingCard}>`
}

/**
 * Time server: the field, then what every wall really uses and whether it is synced
 * (`GET /api/status` → `clock` of each member). The shared clock keeps the walls in step; it does
 * not set Android's own clock, so a large Android offset is only a warning.
 */
function NtpCard({ d, walls, onSet }) {
  const [st, run] = useSave()
  const [clocks, setClocks] = useState({})
  const list = walls.length ? walls : [{ unit_id: SELF, name: t('web_this_wall'), online: true }]
  const ids = list.map(w => w.unit_id + (w.online === false ? '-' : '')).join(',')
  useEffect(() => {
    let alive = true
    const load = () => Promise.all(list.map(w => (w.online === false ? Promise.resolve(null)
      : api(on(w.unit_id, '/api/status')).then(i => i?.clock || null).catch(() => null)).then(c => [w.unit_id, c])))
      .then(r => { if (alive) setClocks(Object.fromEntries(r)) })
    load()
    // A new server is picked up at the next poll of each wall: look again a little later too.
    const soon = setTimeout(load, 8000)
    const every = setInterval(load, 30_000)
    return () => { alive = false; clearTimeout(soon); clearInterval(every) }
  }, [ids, d.value])
  const src = c => c.ntp_source && c.ntp_source !== 'setting' && has('web_ntp_src_' + c.ntp_source) ? ` (${t('web_ntp_src_' + c.ntp_source)})` : ''
  const line = w => {
    const c = clocks[w.unit_id]
    const nm = html`<span class="nm">${w.name || w.addr || w.unit_id}</span>`
    if (!c) return html`<div class="bad">${nm} · <b>${w.online === false || w.unit_id in clocks ? t('web_ntp_offline') : '…'}</b></div>`
    const off = Math.abs(+c.system_minus_show_ms || 0)
    return html`<div class=${c.synced ? 'ok' : 'bad'}>${nm} · <b>${c.synced ? t('web_ntp_synced') : t('web_ntp_syncing')}</b>
      · ${c.ntp_host}${src(c)}${c.synced && c.rtt_ms != null ? ` · ${fmt(c.rtt_ms, 1)} ms` : ''}
      ${c.synced && off > 1000 && html`<div class="warn">${t('web_ntp_android_off', fmt(off / 1000, 1))}</div>`}</div>`
  }
  return html`<${SettingCard} icon="CLOCK" title=${uiTitle(d)} hint=${uiHint(d)} state=${st}>
    <${TextField} value=${d.value} max=${d.max} placeholder=${t('web_ntp_placeholder')} onSave=${v => run(() => onSet(d, v))} />
    <div class="ntpst">${list.map(line)}</div>
  </${SettingCard}>`
}

/**
 * The keystone the unit has now, drawn: the full frame dashed, the corrected picture lit. Auto
 * keystone is the switch in the header (an ongoing correction from the tilt sensor); "Correct now"
 * asks for one right away, like the projector's own menu. Neither touches the sensor's zero point.
 */
function KeystoneCard({ k, auto, accent, unit, toast, setUnit, refresh }) {
  const [st, run] = useSave()
  const isAuto = auto ? auto.value === 'true' : !!k.auto
  const sw = auto && html`<${Switch} on=${isAuto} disabled=${auto.value == null} label=${t('cs_auto_keystone')}
    onChange=${v => run(() => setUnit(auto, v ? 'true' : 'false'))} />`
  const correct = async () => {
    try { await post(on(unit, '/api/keystone/correct')); toast(t('web_keystone_corrected')); setTimeout(refresh, 2500) }
    catch (e) { toast(e.message, true) }
  }
  const W = 160, H = 90, s = k.scale || 0.001
  const c = k.corners || {}
  const pt = (n, right, bottom) => {
    const [x, y] = (c[n] || []).map(v => +v || 0)
    return `${(right ? W - x * s * W : x * s * W).toFixed(1)},${(bottom ? H - y * s * H : y * s * H).toFixed(1)}`
  }
  const quad = [pt('lt', 0, 0), pt('rt', 1, 0), pt('rb', 1, 1), pt('lb', 0, 1)].join(' ')
  const open = async () => {
    try { const r = await post(on(unit, '/api/actions/run?' + q({ id: 'geometry' }))); toast(summarize(r), !r?.ok) } catch (e) { toast(e.message, true) }
  }
  return html`<${SettingCard} icon="KEYSTONE" title=${t('web_keystone')} state=${st} chip=${sw}
    hint=${auto ? t('web_keystone_auto_hint') : t('web_keystone_ro')}>
    <div class="keystone" style=${`--accent:${accent}`}>
      <svg viewBox=${`-4 -4 ${W + 8} ${H + 8}`} aria-hidden="true">
        <rect class="frame" x="0" y="0" width=${W} height=${H} rx="3" />
        <polygon class="quad" points=${quad} />
      </svg>
      <div class="kmeta">
        ${Object.entries(c).map(([n, xy]) => html`<span><b>${n.toUpperCase()}</b> ${xy.map(v => v ?? '–').join(', ')}</span>`)}
        ${k.angle != null && html`<span><b>∠</b> ${k.angle}°</span>`}
        <div class="kbtns">
          ${auto && html`<button class="btn small primary" disabled=${!isAuto} onClick=${correct}>${t('web_keystone_correct')}</button>`}
          <button class="btn small" onClick=${open}><${Icon} name="KEYSTONE" size=${16} />${t('web_open_keystone')}</button>
        </div>
      </div>
    </div>
  </${SettingCard}>`
}

// How each registry key looks: icon, title/hint (strings.xml keys; the registry label is the fallback).
const UI = {
  cluster_name: { icon: 'TAG', hint: 'web_cluster_name_hint' },
  display: { icon: 'GRID', title: 'set_display', hint: 'set_display_hint' },
  idle: { icon: 'MOON', title: 'set_idle', hint: 'set_idle_hint' },
  idle_min: { icon: 'WAVES', title: 'set_idle_min', hint: 'set_idle_min_hint', minutes: true },
  standby_idle_min: { icon: 'POWER', title: 'web_standby_idle', minutes: true },
  lang: { icon: 'GLOBE', title: 'web_language' },
  tz: { icon: 'CLOCK' },
  ntp_host: { icon: 'CLOCK', title: 'web_ntp', placeholder: 'web_ntp_placeholder' },
  name: { icon: 'TAG', title: 'web_name', hint: 'web_name_hint' },
  wall: { icon: 'IDENTIFY', hint: 'set_wall_hint' },
  power_on: { icon: 'POWER', hint: 'web_power_on_hint' },
  pic_mode: { icon: 'SUN' },
  mirror: { icon: 'KEYSTONE' },
  lamp_sun_style: { icon: 'SUN' },
  lamp_moon_phase: { icon: 'MOON' },
}
// Order of the cards; keys a newer registry adds go after these, keys an old member still reports are hidden.
const CLUSTER_ORDER = ['display', 'idle', 'idle_min', 'standby_idle_min', 'lang', 'tz', 'ntp_host', 'cluster_name']
const UNIT_ORDER = ['name', 'wall', 'power_on']
const PICTURE = ['brightness', 'contrast', 'saturation', 'hue', 'sharpness']
// Retired settings an older member may still report (settings cleanup v1: ambient, remote).
const GONE = ['guard', 'ambient', 'remote']
const ordered = (list, order) => [...order.map(k => list.find(d => d.key === k)).filter(Boolean), ...list.filter(d => !order.includes(d.key))]

const label = d => has('cs_' + d.key) ? t('cs_' + d.key) : d.key
const optText = (d, o) => has(`cs_opt_${d.key}_${o}`) ? t(`cs_opt_${d.key}_${o}`) : has(`${d.key}_${o}`) ? t(`${d.key}_${o}`) : o
let ZONES = null
const zones = () => ZONES || (ZONES = (Intl.supportedValuesOf ? Intl.supportedValuesOf('timeZone') : []))
const uiTitle = d => { const k = UI[d.key]?.title; return k && has(k) ? t(k) : label(d) }
const uiHint = d => { const k = UI[d.key]?.hint; return k && has(k) ? t(k) : d.note && has(d.note) ? t(d.note) : '' }

/** The control for one registry setting, chosen from its type. Returns [control, inline]. */
function control(d, value, save, disabled) {
  const off = disabled || (value == null && d.type !== 'text' && d.type !== 'host')
  switch (d.type) {
    case 'bool': return [html`<${Switch} on=${value === 'true'} disabled=${off} label=${label(d)} onChange=${v => save(v ? 'true' : 'false')} />`, true]
    case 'text': case 'host': return [html`<${TextField} value=${value} max=${d.max} disabled=${disabled}
      placeholder=${UI[d.key]?.placeholder ? t(UI[d.key].placeholder) : ''} onSave=${save} />`, true]
    case 'enum': return [d.options.length <= 4
      ? html`<${Seg} value=${value} disabled=${off} options=${d.options.map(o => [o, optText(d, o)])} onChange=${save} />`
      : html`<select value=${value ?? ''} disabled=${off} onChange=${e => save(e.target.value)}>${d.options.map(o => html`<option value=${o}>${optText(d, o)}</option>`)}</select>`, false]
    case 'tz': return [zones().length
      ? html`<select value=${value ?? ''} disabled=${off} onChange=${e => save(e.target.value)}>
          ${value && !zones().includes(value) && html`<option value=${value}>${value}</option>`}${zones().map(z => html`<option value=${z}>${z.replace(/_/g, ' ')}</option>`)}</select>`
      : html`<${TextField} value=${value} onSave=${save} />`, false]
    case 'int':
      if (UI[d.key]?.minutes) return [html`<${MinutesField} d=${d} value=${value} onSave=${save} />`, false]
      if (d.max - d.min <= 4) {
        const opts = Array.from({ length: d.max - d.min + 1 }, (_, i) => String(d.min + i))
        return [html`<${Seg} value=${value} disabled=${off} options=${opts.map(o => [o, optText(d, o)])} onChange=${save} />`, false]
      }
      return [html`<${Slider} value=${value == null ? null : +value} min=${d.min} max=${d.max} disabled=${off} onSave=${save} />`, false]
    default: return [html`<${TextField} value=${value} onSave=${save} />`, true]
  }
}

/** A card for one registry setting. [render] replaces the default control. */
function DefCard({ d, value, onSet, disabled, render, wide }) {
  const [st, run] = useSave()
  const save = v => run(() => onSet(v))
  const [ctl, inline] = render ? [render(save), false] : control(d, value, save, disabled)
  return html`<${SettingCard} icon=${UI[d.key]?.icon || 'GEAR'} title=${uiTitle(d)} hint=${uiHint(d)} state=${st} inline=${inline} wide=${wide}>${ctl}</${SettingCard}>`
}

/** Picture adjustments in one card: a slider per value, colour temperature as a choice. */
function PictureCard({ defs, onSet }) {
  const [st, run] = useSave()
  const ct = defs.find(d => d.key === 'color_temp')
  return html`<${SettingCard} icon="SUN" title=${t('web_adjust')} hint=${t('web_pic_custom_hint')} state=${st} wide=${true}>
    <div class="pq">
      ${defs.filter(d => PICTURE.includes(d.key)).map(d => html`<label class="pqrow"><span>${label(d)}</span>
        <${Slider} value=${d.value == null ? null : +d.value} min=${d.min} max=${d.max} onSave=${v => run(() => onSet(d, v))} /></label>`)}
      ${ct && html`<div class="pqrow"><span>${t('web_color_temp')}</span>
        <${Seg} value=${ct.value} disabled=${ct.value == null} options=${['0', '1', '2'].map(o => [o, optText(ct, o)])} onChange=${v => run(() => onSet(ct, v))} /></div>`}
    </div>
  </${SettingCard}>`
}

function Settings({ info, cluster, unit, pick, toast, tele, logout, reload }) {
  const [own, setOwn] = useState(null)   // this page's unit: cluster values
  const [sel, setSel] = useState(null)   // the selected projector
  const load = useCallback(async () => {
    const [o, s] = await Promise.all([api('/api/settings').catch(() => null), api(on(unit, '/api/settings')).catch(e => { toast(e.message, true); return null })])
    setOwn(o); setSel(s)
  }, [unit])
  useEffect(() => { setSel(null); load() }, [unit])
  // Settings changed anywhere (event from any wall): reload quietly.
  useEffect(() => { const f = () => load(); addEventListener('polyorama-settings', f); return () => removeEventListener('polyorama-settings', f) }, [load])

  const walls = (cluster?.walls || []).slice().sort((a, b) => (a.wall ?? 99) - (b.wall ?? 99))
  const wall = walls.find(w => w.unit_id === unit)
  const wallName = wall?.name || sel?.settings?.find(d => d.key === 'name')?.value || t('web_this_wall')
  const wallNum = +(sel?.settings?.find(d => d.key === 'wall')?.value ?? wall?.wall ?? 0)

  /** POST to the page's unit ('') or to [target]; resolves with the new settings, rejects after a toast. */
  const setAt = async (target, args) => {
    try {
      const r = await api(on(target, '/api/settings'), { method: 'POST', body: args })
      if (r?.error) throw new Error(r.error)
      const at = target || SELF
      if (r?.settings) { if (at === SELF) setOwn(r); if (at === unit) setSel(r) }
      // Viewing another wall: its inherited values follow a cluster change, and the other way round.
      if (unit !== SELF) load()
      if ('name' in args || 'wall' in args) reload()
      const shared = Object.keys(args).some(k => !k.startsWith('override.') && (own?.settings || []).find(d => d.key === k)?.scope !== 'unit')
      toast(shared ? t('web_saved_all') : t('web_saved_on', wallName))
      return r
    } catch (e) { toast(e.message, true); load(); throw e }
  }
  const setShared = (d, v) => setAt('', { [d.key]: v })
  const setUnit = (d, v) => setAt(unit, { [d.key]: v })

  const shared = ordered((own?.settings || []).filter(d => d.scope === 'cluster' && !GONE.includes(d.key)), CLUSTER_ORDER)
  const mine = (sel?.settings || []).filter(d => d.scope === 'unit' && !GONE.includes(d.key))
  const identity = ordered(mine.filter(d => d.group === 'unit'), UNIT_ORDER)
  const picture = mine.filter(d => d.group === 'picture')
  // Auto keystone lives in the Keystone card (its switch), not in a card of its own.
  const autoKs = mine.find(d => d.key === 'auto_keystone')
  const geometry = mine.filter(d => d.group === 'geometry' && !(d.key === 'auto_keystone' && sel?.keystone))
  const other = mine.filter(d => !['unit', 'picture', 'geometry'].includes(d.group))
  const accent = accentVar(wallNum)
  const soc = tele?.temp ? Math.max(tele.temp.cpu_c ?? 0, tele.temp.gpu_c ?? 0) : null
  const card = (d, onSet) => html`<${DefCard} d=${d} value=${d.value} onSet=${v => onSet(d, v)} />`

  // Wall position: the five positions in their colours; 1-based like everywhere else, stored 0-based.
  const wallCard = d => html`<${DefCard} d=${d} value=${d.value} onSet=${v => setUnit(d, v)} render=${save => html`
    <div class="seg walls">${Array.from({ length: d.max - d.min + 1 }, (_, i) => d.min + i).map(i => {
      const other = walls.find(w => (w.wall ?? -1) === i && w.unit_id !== unit)
      return html`<button class=${String(i) === d.value ? 'on' : ''} style=${`--accent:${accentVar(i)}`}
        title=${other ? (other.name || other.addr) : ''} onClick=${() => String(i) !== d.value && save(String(i))}>
        ${i + 1}${other && html`<i class="taken" />`}</button>`
    })}</div>`} />`

  return html`
    <div class="top"><h1>${t('settings_title')}</h1></div>

    <${Sec} icon="POWER_ALL" title=${t('web_every_wall_scope')} sub=${t('web_every_wall_hint')} />
    ${!own ? html`<p class="muted">…</p>` : html`<div class="grid setgrid">
      ${shared.map(d => d.key === 'ntp_host' ? html`<${NtpCard} d=${d} walls=${walls} onSet=${setShared} />` : card(d, setShared))}
    </div>`}

    <div class="wallbadge" style=${`--accent:${accent}`}>
      <span class="wbnum">${wallNum + 1}</span>
      <div class="wbtext"><div class="wbname">${wallName}</div>
        <div class="wbmeta">${t('web_this_unit_hint')}${wall?.addr ? ' · ' + wall.addr : ''}${wall?.version ? ' · ' + wall.version.replace(/^0\.1-agent-?/, '') : ''}</div></div>
      ${walls.length > 1 && html`<${UnitPicker} cluster=${cluster} unit=${unit} pick=${pick} />`}
    </div>
    ${!sel ? html`<p class="muted">…</p>` : html`
      <div class="grid setgrid">
        ${identity.map(d => d.key === 'wall' ? wallCard(d) : card(d, setUnit))}
        ${other.map(d => card(d, setUnit))}
      </div>

      <${Sec} icon="THERMO" title=${t('web_alerts')} />
      <div class="grid setgrid"><${AlarmCard} sel=${sel} unit=${unit} wallName=${wallName} now=${soc} setAt=${setAt} /></div>

      ${picture.length > 0 && html`<${Sec} icon="SUN" title=${t('cs_grp_picture')} />
      <div class="grid setgrid">
        ${picture.filter(d => d.key === 'pic_mode').map(d => card(d, setUnit))}
        <${PictureCard} defs=${picture} onSet=${setUnit} />
      </div>`}

      ${(geometry.length > 0 || sel.keystone) && html`<${Sec} icon="KEYSTONE" title=${t('cs_grp_geometry')} />
      <div class="grid setgrid">
        ${geometry.map(d => card(d, setUnit))}
        ${sel.keystone && html`<${KeystoneCard} k=${sel.keystone} auto=${autoKs} accent=${accent} unit=${unit} toast=${toast}
          setUnit=${setUnit} refresh=${load} />`}
      </div>`}`}

    <${AppsSection} toast=${toast} unit=${unit} wallName=${wallName} />

    <${Sec} icon="LOCK" title=${t('web_security')} />
    <div class="grid setgrid"><${SecurityCard} info=${info} reload=${reload} toast=${toast} logout=${logout} /></div>

    <p class="muted" style="margin-top:28px;font-size:13px">${info?.app} · ${info?.version} · API v${info?.api_version}</p>`
}

function UnitPicker({ cluster, unit, pick }) {
  const walls = (cluster?.walls || []).slice().sort((a, b) => (a.wall ?? 99) - (b.wall ?? 99))
  return html`<span class="seg">${walls.map(w => html`<button class=${w.unit_id === unit ? 'on' : ''} disabled=${!w.online}
    style=${`--accent:${accentVar(w.wall ?? 0)}`} onClick=${() => pick(w.unit_id)}>${(w.wall ?? 0) + 1} · ${w.name || w.addr}</button>`)}</span>`
}

// ---- Members (cluster plan C6.4) --------------------------------------------------------------------

function Members({ toast, reload }) {
  const [m, setM] = useState(null)
  const [addr, setAddr] = useState('')
  const [step, setStep] = useState('ip')  // ip -> code
  const [code, setCode] = useState('')
  const [pin, setPin] = useState('')
  const [busy, setBusy] = useState(false)
  const load = useCallback(() => api('/api/cluster/members').then(setM).catch(e => toast(e.message, true)), [])
  useEffect(() => { load(); const i = setInterval(load, 10_000); return () => clearInterval(i) }, [])
  const busyDo = async f => { setBusy(true); try { await f() } catch (e) { toast(e.message, true) } finally { setBusy(false) } }
  const showCode = a => busyDo(async () => {
    const r = await post('/api/cluster/join?' + q({ addr: a }))
    setAddr(a); setStep('code')
    if (!r?.ok) toast(r?.error || '?', true)
  })
  const join = () => busyDo(async () => {
    const r = await post('/api/cluster/join?' + q({ addr, code, pin }))
    if (!r?.ok) throw new Error(r?.error || '?')
    toast(t('web_joined', r.name || r.unit_id) + (r.overwritten?.length ? ' · ' + t('web_overwritten', r.overwritten.join(', ')) : ''))
    setStep('ip'); setCode(''); setPin(''); setAddr(''); load(); reload()
  })
  const remove = x => { if (confirm(t('web_remove_confirm', x.name || x.unit_id))) busyDo(async () => { const r = await post('/api/cluster/remove?' + q({ unit: x.unit_id })); toast(r?.rekey ? `${t('web_done')} · ${r.rekey}` : t('web_done')); load(); reload() }) }
  const rekey = () => busyDo(async () => { const r = await post('/api/cluster/rekey'); toast(r?.result, r?.result !== 'ok') })
  const ago = ms => ms ? dur(Math.max(0, ((m?.show_ms || Date.now()) - ms) / 1000)) : '–'
  const versions = new Set((m?.members || []).map(x => x.version))
  return html`
    <div class="top"><div><h1>${t('web_members')}</h1><p class="sub">${t('web_cluster')} · ${m?.cluster_id || ''}</p></div></div>
    <div class="grid">${(m?.members || []).slice().sort((a, b) => a.wall - b.wall).map(x => html`<div class=${'card wall' + (x.online ? '' : ' off') + (x.self ? ' lit' : '')} style=${`--accent:${accentVar(x.wall)}`}>
      <div class="head"><div class="num">${x.wall + 1}</div><div><div class="title">${x.name}</div>
        <div class="meta">${x.addr} · ${x.unit_id}</div></div></div>
      <div class="row">${x.online ? html`<span class="pill on">online</span>` : html`<span class="pill alert">${t('web_offline')}</span>`}
        ${x.self ? html`<span class="pill">${t('web_this_wall')}</span>` : html`<span class="muted" style="font-size:13px">${t('web_last_seen', ago(x.last_seen_ms))}</span>`}</div>
      <div class="meta">${(x.version || '').replace(/^0\.1-agent-?/, '')}${versions.size > 1 ? html` <span class="pill warn">${t('web_version_mismatch')}</span>` : ''}</div>
      ${!x.self && html`<div class="row"><button class="btn small danger" disabled=${busy} onClick=${() => remove(x)}>${t('web_remove')}</button></div>`}
    </div>`)}</div>

    <h2>${t('web_add_unit')}</h2>
    <div class="card"><div class="form">
      ${(m?.candidates || []).length ? html`<div class="f">${t('web_candidates')}${m.candidates.map(c => html`<div class="row" style="justify-content:space-between">
          <span>${c.name || c.unit_id} <span class="muted">· ${c.addr}${c.joinable ? '' : ' · API v' + c.api_version}</span></span>
          <button class="btn small" disabled=${busy || !c.joinable} onClick=${() => showCode(c.addr)}>${t('web_add')}…</button></div>`)}</div>`
        : html`<p class="muted">${t('web_no_candidates')}</p>`}
      ${step === 'ip' ? html`<label class="f">${t('web_add_ip')}<div class="row" style="flex-wrap:nowrap">
          <input value=${addr} placeholder="192.168.0.x" onInput=${e => setAddr(e.target.value.trim())} style="flex:1;min-width:150px" />
          <button class="btn" disabled=${busy || !/^\d+\.\d+\.\d+\.\d+$/.test(addr)} onClick=${() => showCode(addr)}>${t('web_add_show_code')}</button></div></label>`
      : html`<div class="f">${addr}</div>
          <label class="f">${t('web_add_code')}<input inputmode="numeric" maxlength="6" autofocus value=${code} onInput=${e => setCode(e.target.value.replace(/\D/g, ''))} /></label>
          <label class="f">${t('web_add_pin')}<input type="password" inputmode="numeric" maxlength="8" value=${pin} onInput=${e => setPin(e.target.value.replace(/\D/g, ''))} /></label>
          <div class="row"><button class="btn" onClick=${() => { setStep('ip'); setCode(''); setPin('') }}>${t('web_cancel')}</button>
            <button class="btn primary" disabled=${busy || (code.length !== 6 && pin.length < 4)} onClick=${join}>${t('web_add')}</button></div>`}
    </div></div>

    ${(m?.legacy_peers || []).length > 0 && html`<p class="muted">${t('web_legacy')}: ${m.legacy_peers.join(', ')}</p>`}
    <div class="row" style="margin-top:18px"><button class="btn" disabled=${busy} title=${t('web_rekey_hint')} onClick=${rekey}>${t('web_rekey')}</button>
      <span class="muted" style="font-size:13px">${t('web_rekey_hint')}</span></div>`
}

// ---- App ---------------------------------------------------------------------------------------------

const TABS = [
  ['walls', 'POWER_ALL', 'web_nav_walls'],
  ['show', 'SPARK', 'page_show'],
  ['light', 'SUN', 'light_title'],
  ['status', 'PULSE', 'status_title'],
  ['settings', 'GEAR', 'settings_title'],
  ['members', 'IDENTIFY', 'web_nav_members'],
]
const UNIT_KEY = 'polyorama.unit'

function App() {
  const [ready, setReady] = useState(false)
  const [needLogin, setNeedLogin] = useState(false)
  const [tab, setTab] = useState(location.hash.slice(1) || 'walls')
  const [info, setInfo] = useState(null)
  const [cluster, setCluster] = useState(null)
  const [actions, setActions] = useState(null)
  const [presets, setPresets] = useState(null)
  const [launcher, setLauncher] = useState(null)
  const [tele, setTele] = useState(null)
  const [history, setHistory] = useState(null)
  const [live, setLive] = useState(false)
  const [toastMsg, setToast] = useState(null)
  // The projector the per-unit pages show (status, its settings). '' = the one serving the page.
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
  LANG = pickLang(launcher?.lang)
  document.documentElement.lang = LANG

  const reload = useCallback(async () => {
    const safe = p => p.catch(e => { console.warn(e); return null })
    const [i, c, a, p] = await Promise.all([api('/api/info'), safe(api('/api/cluster')), safe(api('/api/actions')), safe(api('/api/presets'))])
    setInfo(i); if (c) setCluster(c); if (a) setActions(a); if (p) setPresets(p)
    SELF = i?.unit_id || ''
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
  const loadHistory = useCallback(() => {
    const u = unitRef.current
    return api(on(u, '/api/history?minutes=1440')).then(h => { if (u === unitRef.current) setHistory(h) }).catch(() => {})
  }, [])

  const pick = useCallback((u, goTo) => {
    const v = u === SELF ? '' : (u || '')
    unitRef.current = v; setUnit(v)
    if (v) sessionStorage.setItem(UNIT_KEY, v); else sessionStorage.removeItem(UNIT_KEY)
    setTele(null); setHistory(null)
    loadUnit(); loadHistory()
    if (goTo) location.hash = goTo
  }, [])

  // Boot: strings, then whether a PIN is needed and whether our session still works.
  useEffect(() => {
    onUnauthorized = () => { session = ''; localStorage.removeItem(SESSION); setNeedLogin(true) }
    ;(async () => {
      try { STR = await (await fetch('i18n.json')).json() } catch (e) { /* keys as text */ }
      const i = await api('/api/info').catch(() => null)
      if (i?.auth?.pin_set) {
        const ok = session && await api('/api/auth').then(() => true).catch(() => false)
        if (!ok) { setNeedLogin(true); setReady(true); return }
      }
      await reload().catch(e => toast(e.message, true))
      loadUnit(); loadHistory()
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
    ev('telemetry', (d, u) => { if (mine(u)) setTele(d) })
    ev('launcher', (d, u) => { if (mine(u)) setLauncher(d); soon() })
    ev('presets', d => setPresets(d))
    ev('settings', () => { dispatchEvent(new Event('polyorama-settings')); soon() })
    for (const n of ['power', 'guard', 'action', 'status', 'member', 'members']) ev(n, soon)
    ev('alarm', (a, u) => {
      const w = (clusterRef.current?.walls || []).find(x => x.unit_id === u)
      if (a.level && a.level !== 'ok') toast(`${w?.name || u}: ${t('web_alarm')}: ${a.level}`, true)
    })
    const hist = setInterval(loadHistory, 60_000)
    const clus = setInterval(() => api('/api/cluster').then(setCluster).catch(() => {}), 20_000)
    return () => { es.close(); clearInterval(hist); clearInterval(clus); clearTimeout(pending) }
  }, [ready, needLogin])

  useEffect(() => { const f = () => setTab(location.hash.slice(1) || 'walls'); addEventListener('hashchange', f); return () => removeEventListener('hashchange', f) }, [])

  const logout = () => { session = ''; localStorage.removeItem(SESSION); setNeedLogin(true) }

  if (!ready) return html`<div class="boot">Polyorama</div>`
  if (needLogin) return html`<${Login} onDone=${async () => { setNeedLogin(false); await reload(); loadUnit(); loadHistory() }} />`

  const cur = unit || SELF
  const curWall = (cluster?.walls || []).find(w => w.unit_id === cur)
  const page = {
    walls: html`<${Walls} cluster=${cluster} reload=${reload} toast=${toast} unit=${cur} pick=${pick} />`,
    show: html`<${Show} actions=${actions} presets=${presets} reload=${reload} toast=${toast} info=${info} />`,
    light: html`<${Light} toast=${toast} />`,
    status: html`<div><div class="row" style="margin-bottom:6px"><${UnitPicker} cluster=${cluster} unit=${cur} pick=${pick} /></div>
      <${Status} tele=${tele} history=${history} live=${live} /></div>`,
    settings: html`<${Settings} info=${info} cluster=${cluster} unit=${cur} pick=${pick} toast=${toast} tele=${tele}
      logout=${logout} reload=${reload} />`,
    members: html`<${Members} toast=${toast} reload=${reload} />`,
  }[tab] || null

  return html`<div class="shell">
    <nav class="nav">
      <div class="brand"><${Bars} /><span class="name">Polyorama</span></div>
      ${TABS.map(([id, icon, label]) => html`<button class=${'tab' + (tab === id ? ' on' : '')} onClick=${() => { location.hash = id }}>
        <${Icon} name=${icon} size=${26} /><span>${t(label)}</span></button>`)}
      <div class="foot">
        <label class="unitpick">${t('web_unit')}
          <select value=${cur} onChange=${e => pick(e.target.value)}>
            ${(cluster?.walls || []).slice().sort((a, b) => (a.wall ?? 99) - (b.wall ?? 99)).map(w => html`<option value=${w.unit_id} disabled=${!w.online}>
              ${(w.wall ?? 0) + 1} · ${w.name || w.addr}${w.unit === 'self' ? ' ★' : ''}${w.online ? '' : ' (' + t('web_offline') + ')'}</option>`)}
          </select></label>
        ${curWall && curWall.unit !== 'self' && html`<div class="muted" style="font-size:12px">${t('web_viewing')}: ${curWall.addr} · via ${info?.name || ''}</div>`}
        <span class=${'live' + (live ? ' on' : '')}><i />${live ? t('web_live') : t('web_reconnecting')}</span></div>
    </nav>
    <main class="main">${page}</main>
    ${toastMsg && html`<div class=${'toast' + (toastMsg.err ? ' err' : '')} onClick=${() => setToast(null)}>${toastMsg.msg}</div>`}
  </div>`
}

render(html`<${App} />`, document.getElementById('app'))
