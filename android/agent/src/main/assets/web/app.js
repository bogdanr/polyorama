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
const accentVar = wall => `var(--a${((wall % 6) + 6) % 6})`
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

function Show({ actions, presets, reload, toast, info, unit }) {
  const [editing, setEditing] = useState(null) // preset being edited, or {} for a new one
  const [videoOpen, setVideoOpen] = useState(false)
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
  if (videoOpen) return html`<${VideoEditor} unit=${unit} toast=${toast} onClose=${() => setVideoOpen(false)} />`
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
      <${Tile} icon="FILM" label=${t('card_video')} hint=${t('card_video_hint')} onClick=${() => setVideoOpen(true)} />
    </div>`
}

// ---- Ambient video editor (plan curtain-shadows v1, B0.12) --------------------------------------
// One wall's playlist and each clip's crop / in-out / look. The player applies all of it live, so
// every control posts to /api/video/clip and the wall changes at once: no re-encode, no host step.

const vtime = s => {
  if (s == null || s < 0 || Number.isNaN(s)) return '–'
  const m = Math.floor(s / 60), x = Math.floor(s % 60)
  return `${m}:${String(x).padStart(2, '0')}`
}

function VideoEditor({ unit, toast, onClose }) {
  const [data, setData] = useState(null)
  const [sel, setSel] = useState(0)
  const [busy, setBusy] = useState(false)
  const base = on(unit, '/api/video')
  const clipBase = on(unit, '/api/video/clip')

  const load = useCallback(async () => {
    try {
      const d = await api(base)
      setData(d)
      setSel(i => Math.min(i, Math.max(0, (d.clips?.length || 1) - 1)))
    } catch (e) { toast(e.message, true) }
  }, [base])
  useEffect(() => { load() }, [load])

  const send = async params => {
    setBusy(true)
    try { const d = await post(base + '?' + q(params)); setData(d); return d }
    catch (e) { toast(e.message, true) }
    finally { setBusy(false) }
  }
  const edit = async params => {
    setBusy(true)
    try { const d = await post(clipBase + '?' + q({ index: sel, ...params })); setData(d) }
    catch (e) { toast(e.message, true) }
    finally { setBusy(false) }
  }

  if (!data) return html`<div class="top"><button class="btn small" onClick=${onClose}>‹</button><h1>${t('video_title')}</h1></div>`

  const clips = data.clips || []
  const files = data.files || []
  const clip = clips[sel] || null
  const inPlaylist = f => clips.findIndex(c => c.file === f)
  const poster = (file, at) => on(unit, '/api/video/poster?' + q({ name: file, at: at ?? 0 }))

  return html`<div class="videoed">
    <div class="top">
      <button class="btn small" onClick=${onClose}>‹ ${t('video_back')}</button>
      <h1>${t('video_title')}</h1>
      <div class="row" style="margin-left:auto">
        <button class="btn small ${data.running ? '' : 'primary'}" disabled=${busy} onClick=${() => send({ action: 'play' })}>${t('video_play')}</button>
        <button class="btn small" disabled=${busy || !data.running} onClick=${() => send({ action: 'stop' })}>${t('video_stop')}</button>
        ${data.running && html`<span class="pill on">${t('video_running')}</span>`}
      </div>
    </div>

    <h2>${t('video_library')}</h2>
    ${files.length === 0 ? html`<div class="muted">${t('video_no_files')}</div>` : html`
      <div class="vstrip">${files.map(f => html`<button class=${'vthumb' + (inPlaylist(f.file) >= 0 ? ' in' : '')} disabled=${busy}
        onClick=${() => inPlaylist(f.file) >= 0 ? send({ action: 'select', index: inPlaylist(f.file) }) : send({ action: 'add', file: f.file })}>
        <img src=${poster(f.file, 0)} loading="lazy" alt="" />
        <span>${f.file}</span><small>${vtime(f.duration)}</small></button>`)}</div>`}

    <h2>${t('video_playlist')}</h2>
    ${clips.length === 0 ? html`<div class="muted">${t('video_no_clips')}</div>` : html`
      <div class="vstrip">${clips.map((c, i) => html`<button class=${'vthumb' + (i === sel ? ' on' : '')} disabled=${busy}
        onClick=${() => setSel(i)}>
        <img src=${poster(c.file, c.start)} loading="lazy" alt="" />
        <span>${c.title || c.name}</span><small>${vtime(c.duration)}</small></button>`)}</div>`}

    ${clip && html`<${VideoClipEditor} key=${clip.file + ':' + sel} clip=${clip} index=${sel} busy=${busy}
        unit=${unit} toast=${toast} edit=${edit} send=${send} poster=${poster} count=${clips.length} />`}
  </div>`
}

function VideoClipEditor({ clip, index, busy, unit, toast, edit, send, poster, count }) {
  const durS = clip.duration || 0
  const endVal = clip.end > 0 ? clip.end : durS
  const look = clip.look || {}
  const [start, setStart] = useState(clip.start)
  const [end, setEnd] = useState(endVal)
  useEffect(() => { setStart(clip.start); setEnd(clip.end > 0 ? clip.end : durS) }, [clip.file, clip.start, clip.end, durS])
  const loopLen = Math.max(0, (end > start ? end : durS) - start)

  const slider = (key, label, min, max, step, val, show) => html`<label class="vslider">
    <span>${label} <b>${show ? show(val) : val}</b></span>
    <input type="range" min=${min} max=${max} step=${step} value=${val} disabled=${busy}
      onChange=${e => edit({ [key]: +e.target.value })} />
  </label>`

  const preview = () => post(on(unit, '/api/scene/trial?' + q({ id: 'video', ttl: 120 })))
    .then(() => toast(t('video_preview_on'))).catch(e => toast(e.message, true))

  return html`<div class="vclip">
    <div class="row" style="justify-content:space-between;align-items:center">
      <div class="title" style="font-size:18px">${clip.title || clip.name}</div>
      <div class="row">
        <button class="btn small" disabled=${busy || index <= 0} onClick=${() => send({ action: 'move', from: index, to: index - 1 })}>↑</button>
        <button class="btn small" disabled=${busy || index >= count - 1} onClick=${() => send({ action: 'move', from: index, to: index + 1 })}>↓</button>
        <button class="btn small danger" disabled=${busy} onClick=${() => send({ action: 'remove', file: clip.file })}>${t('video_remove')}</button>
      </div>
    </div>

    <h3>${t('video_crop')}</h3>
    <${VideoCrop} clip=${clip} busy=${busy} edit=${edit} poster=${poster} />

    <h3>${t('video_inout')}</h3>
    <div class="vinout">
      <label class="vslider"><span>${t('video_start')} <b>${vtime(start)}</b></span>
        <input type="range" min="0" max=${durS} step="0.1" value=${start} disabled=${busy}
          onInput=${e => setStart(+e.target.value)}
          onChange=${e => { const v = +e.target.value; edit({ start: v, end: end > v ? end : 0 }) }} /></label>
      <label class="vslider"><span>${t('video_end')} <b>${vtime(end)}</b></span>
        <input type="range" min="0" max=${durS} step="0.1" value=${end} disabled=${busy}
          onInput=${e => setEnd(+e.target.value)}
          onChange=${e => { const v = +e.target.value; edit({ end: v >= durS - 0.05 ? 0 : v }) }} /></label>
      <div class="muted">${t('video_loop_len', vtime(loopLen))}</div>
    </div>

    <h3>${t('video_look')}</h3>
    <div class="row vpresets">
      <button class="btn small" disabled=${busy} onClick=${() => edit({ preset: 'curtain' })}>${t('video_preset_curtain')}</button>
      <button class="btn small" disabled=${busy} onClick=${() => edit({ preset: 'ambient' })}>${t('video_preset_ambient')}</button>
      <button class="btn small" disabled=${busy} onClick=${() => edit({ preset: 'plain' })}>${t('video_preset_plain')}</button>
    </div>
    ${slider('desaturate', t('video_desaturate'), 0, 1, 0.01, look.desaturate, v => (+v).toFixed(2))}
    ${slider('contrast', t('video_contrast'), 0.2, 3, 0.01, look.contrast, v => (+v).toFixed(2))}
    ${slider('brightness', t('video_brightness'), 0.1, 2, 0.01, look.brightness, v => (+v).toFixed(2))}
    ${slider('gamma', t('video_gamma'), 0.3, 3, 0.01, look.gamma, v => (+v).toFixed(2))}
    ${slider('tint', t('video_tint'), -1, 1, 0.01, look.tint, v => (+v).toFixed(2))}
    ${slider('threshold', t('video_threshold'), 0, 1, 0.01, look.threshold, v => (+v).toFixed(2))}
    ${slider('vignette', t('video_vignette'), 0, 1, 0.01, look.vignette, v => (+v).toFixed(2))}
    ${slider('fade', t('video_fade'), 0, 30, 0.5, look.fade, v => (+v).toFixed(1) + 's')}
    ${slider('scale', t('video_scale'), 0.2, 3, 0.01, clip.placement?.scale ?? 1, v => (+v).toFixed(2))}

    <div class="row" style="margin-top:12px">
      <label class="f">${t('video_loop')}
        <select value=${clip.loop} disabled=${busy} onChange=${e => edit({ loop: e.target.value })}>
          <option value="freeze">${t('video_loop_freeze')}</option>
          <option value="cut">${t('video_loop_cut')}</option>
          <option value="off">${t('video_loop_off')}</option>
        </select></label>
      <label class="f"><input type="checkbox" checked=${clip.audio} disabled=${busy}
        onChange=${e => edit({ audio: e.target.checked ? 1 : 0 })} /> ${t('video_audio')}</label>
      <button class="btn small primary" disabled=${busy} onClick=${preview}>${t('video_preview')}</button>
    </div>
  </div>`
}

/** The poster frame with a draggable, resizable crop rectangle; the outside dims. */
function VideoCrop({ clip, busy, edit, poster }) {
  const ref = useRef(null)
  const [r, setR] = useState(clip.crop)
  const drag = useRef(null)
  useEffect(() => { setR(clip.crop) }, [clip.file, clip.crop.x0, clip.crop.y0, clip.crop.x1, clip.crop.y1])

  const norm = e => { const b = ref.current.getBoundingClientRect(); return [(e.clientX - b.left) / b.width, (e.clientY - b.top) / b.height] }
  const down = (e, mode) => {
    e.preventDefault(); e.stopPropagation()
    try { ref.current.setPointerCapture(e.pointerId) } catch (x) { /* older webview */ }
    drag.current = { mode, p0: norm(e), r0: { ...r } }
  }
  const move = e => {
    const d = drag.current
    if (!d) return
    const p = norm(e)
    const dx = p[0] - d.p0[0], dy = p[1] - d.p0[1]
    const MIN = 0.05
    let { x0, y0, x1, y1 } = d.r0
    if (d.mode === 'move') {
      const w = x1 - x0, h = y1 - y0
      x0 = Math.min(Math.max(0, x0 + dx), 1 - w); x1 = x0 + w
      y0 = Math.min(Math.max(0, y0 + dy), 1 - h); y1 = y0 + h
    } else {
      if (d.mode.includes('w')) x0 = Math.min(Math.max(0, d.r0.x0 + dx), x1 - MIN)
      if (d.mode.includes('e')) x1 = Math.max(Math.min(1, d.r0.x1 + dx), x0 + MIN)
      if (d.mode.includes('n')) y0 = Math.min(Math.max(0, d.r0.y0 + dy), y1 - MIN)
      if (d.mode.includes('s')) y1 = Math.max(Math.min(1, d.r0.y1 + dy), y0 + MIN)
    }
    setR({ x0, y0, x1, y1 })
  }
  const up = () => {
    if (!drag.current) return
    drag.current = null
    edit({ x0: r.x0, y0: r.y0, x1: r.x1, y1: r.y1 })
  }
  const aspect = clip.width && clip.height
    ? ((r.x1 - r.x0) * clip.width) / ((r.y1 - r.y0) * clip.height) : 1
  return html`<div class="vcrop">
    <div class="vcropbox" ref=${ref} onPointerMove=${move} onPointerUp=${up} onPointerCancel=${up}>
      <img src=${poster(clip.file, clip.start)} alt="" draggable=${false} />
      <div class="vrect" style=${`left:${r.x0 * 100}%;top:${r.y0 * 100}%;width:${(r.x1 - r.x0) * 100}%;height:${(r.y1 - r.y0) * 100}%`}
        onPointerDown=${e => down(e, 'move')}>
        ${['nw', 'ne', 'sw', 'se'].map(m => html`<i class=${'vh ' + m} onPointerDown=${e => down(e, m)} />`)}
      </div>
    </div>
    <div class="row"><span class="muted">${t('video_aspect', aspect.toFixed(2))}</span>
      <button class="btn small" disabled=${busy} onClick=${() => edit({ reset_crop: 1 })}>${t('video_reset')}</button></div>
  </div>`
}

const optLabel = (p, o) => {
  if (/^c[1-8]$/.test(o) && p.key === 'collection') return COLLS[o] || t('opt_gallery_slot', +o.slice(1))
  if (o === 'all' && p.key === 'collection') return t('opt_gallery_all')
  const i = p.options.indexOf(o); const l = p.labels[i]
  if (l && !has(l) && has('opt_frame_' + o)) return t('opt_frame_' + o)
  return l ? t(l) : o
}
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
              onChange=${e => set(i, { walls: e.target.value.split(',').map(x => parseInt(x, 10) - 1).filter(x => x >= 0 && x < 6) })} />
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

// ---- Status: every projector on one page, graphs + state timelines (status page v1) --------------

const MIN_MS = 60_000
const SPAN_MIN = 10 * MIN_MS, SPAN_MAX = 24 * 60 * MIN_MS
/** Empty minutes a line or band bridges (a 60 s standby sample misses a minute now and then). */
const BRIDGE = 2
const HIST_KEYS = ['temp_c', 'cpu_pct', 'mem_avail_mb', 'fan', 'wifi_dbm', 'lamp', 'alarm', 'gw_ms', 'peer_loss']

/** The projector's temperature: the agent's `temp.c` (hotter of CPU and GPU); older agents send only both. */
const tempOf = tl => {
  const c = tl?.temp?.c
  if (c != null && c > 0) return c
  const v = Math.max(tl?.temp?.cpu_c ?? -1, tl?.temp?.gpu_c ?? -1)
  return v > 0 ? v : null
}

/**
 * One unit's /api/history on this browser's clock ([offMs] = browser − unit clock), leading empty
 * minutes dropped. Agents before status page v1 send cpu_c/gpu_c (folded into temp_c) and no
 * wifi/alarm.
 */
function normHistory(h, offMs) {
  if (!h?.step_ms) return null
  const ch = Object.fromEntries(HIST_KEYS.map(k => [k, h[k] || null]))
  if (!ch.temp_c && h.cpu_c) ch.temp_c = h.cpu_c.map((c, i) => { const g = h.gpu_c?.[i]; return c == null ? (g ?? null) : g == null ? c : Math.max(c, g) })
  const n = Math.max(0, ...HIST_KEYS.map(k => ch[k]?.length || 0))
  let first = 0
  while (first < n && !HIST_KEYS.some(k => ch[k]?.[first] != null)) first++
  if (first) for (const k of HIST_KEYS) if (ch[k]) ch[k] = ch[k].slice(first)
  return { start: h.start_ms + first * h.step_ms + offMs, step: h.step_ms, n: n - first, ch }
}

/** Non-empty buckets of channel [k] inside [t0, t1]: bucket index, centre time, value. */
function points(h, k, t0, t1) {
  const a = h?.ch?.[k]
  if (!a || !h.n) return []
  const out = []
  const i0 = Math.max(0, Math.floor((t0 - h.start) / h.step)), i1 = Math.min(h.n - 1, Math.floor((t1 - h.start) / h.step))
  for (let i = i0; i <= i1; i++) if (a[i] != null) out.push({ i, t: h.start + (i + 0.5) * h.step, v: a[i] })
  return out
}

/** Channel [k] at time [t] (a missing minute takes the one before, up to BRIDGE). */
function valueAt(h, k, t) {
  const a = h?.ch?.[k]
  if (!a || !h.n) return null
  const i = Math.floor((t - h.start) / h.step)
  if (i < 0 || i >= h.n) return null
  for (let j = i; j >= Math.max(0, i - BRIDGE); j--) if (a[j] != null) return a[j]
  return null
}

/** Runs of equal state in [t0, t1]: {from, to, s}; [of] maps a value to {id, label, color, op}. */
function runs(h, k, t0, t1, of) {
  const a = h?.ch?.[k]
  if (!a || !h.n) return []
  const out = []
  let cur = null, last = -99
  const i0 = Math.max(0, Math.floor((t0 - h.start) / h.step)), i1 = Math.min(h.n - 1, Math.floor((t1 - h.start) / h.step))
  for (let i = i0; i <= i1; i++) {
    if (a[i] == null) { if (cur && i - last > BRIDGE) cur = null; continue }
    const s = of(a[i])
    const from = h.start + i * h.step, to = Math.min(t1, h.start + (i + 1) * h.step)
    if (cur && cur.s.id === s.id && i - last <= BRIDGE + 1) cur.to = to
    else { cur = { from: Math.max(t0, from), to, s }; out.push(cur) }
    last = i
  }
  return out
}

/** Width of an element's content box, kept up to date (charts draw at real pixels: no stretched text). */
function useWidth() {
  const ref = useRef(null)
  const [w, setW] = useState(0)
  useEffect(() => {
    const el = ref.current
    if (!el) return
    const ro = new ResizeObserver(([e]) => setW(Math.floor(e.contentRect.width)))
    ro.observe(el)
    return () => ro.disconnect()
  }, [])
  return [ref, w]
}

const hhmm = ms => new Date(ms).toLocaleTimeString(LANG, { hour: '2-digit', minute: '2-digit', hour12: false })
const TICK_MIN = [1, 2, 5, 10, 15, 30, 60, 120, 180, 360, 720]

/** Clock-aligned time ticks (local time) for a [t0, t1] window drawn [px] wide. */
function timeTicks(t0, t1, px) {
  const want = Math.max(2, Math.floor(px / 80))
  const step = (TICK_MIN.find(m => (t1 - t0) / (m * MIN_MS) <= want) || 720) * MIN_MS
  const off = new Date(t0).getTimezoneOffset() * MIN_MS
  const out = []
  for (let t = Math.ceil((t0 - off) / step) * step + off; t <= t1; t += step) out.push(t)
  return out
}

/** Round value ticks covering [lo, hi]. */
function niceTicks(lo, hi, count = 4) {
  const span = hi - lo || 1
  const mag = 10 ** Math.floor(Math.log10(span / count))
  const step = [1, 2, 2.5, 5, 10].map(m => m * mag).find(s => span / s <= count) || 10 * mag
  const a = Math.floor(lo / step) * step, b = Math.ceil(hi / step) * step
  const ticks = []
  for (let v = a; v <= b + step / 2; v += step) ticks.push(+v.toFixed(6))
  // Label decimals follow the step, so 0.5-steps never print as repeated whole numbers.
  const digits = step >= 1 ? 0 : Math.min(2, Math.ceil(-Math.log10(step) - 1e-9))
  return { lo: a, hi: b, ticks, digits }
}

const CH_H = 170, CH_L = 44, CH_R = 10, CH_T = 8, CH_B = 20

/** Pointer -> the shared hover time (null outside the plot). */
const hoverFrom = (e, L, R, W, [t0, t1], setHover) => {
  const b = e.currentTarget.getBoundingClientRect()
  const f = (e.clientX - b.left - L) / (W - L - R)
  setHover(f < 0 || f > 1 ? null : t0 + f * (t1 - t0))
}

function TimeAxis({ win, x, y, W, L, R }) {
  return timeTicks(win[0], win[1], W - L - R).map(t => html`
    <line class="gridl" x1=${x(t)} x2=${x(t)} y1=${CH_T} y2=${y} />
    <text x=${x(t)} y=${y + 14} text-anchor="middle">${hhmm(t)}</text>`)
}

/** One metric, one line per projector in its wall colour; the legend reads the hover minute or live. */
function TimeChart({ m, rows, win, hover, setHover, thresholds = [] }) {
  const [ref, W] = useWidth()
  const [t0, t1] = win
  const lines = rows.map(r => ({ r, pts: points(r.h, m.k, t0, t1) }))
  const vals = lines.flatMap(l => l.pts.map(p => p.v))
  let lo = 0, hi = 1, ticks = [], digits = 0
  if (vals.length) {
    lo = Math.min(...vals); hi = Math.max(...vals)
    // Alarm lines join the scale when they are near the data (a far one would flatten the lines).
    for (const [v] of thresholds) if (v != null && v > hi && v - hi <= Math.max(10, hi - lo)) hi = v
    if (m.fixed) [lo, hi] = m.fixed
    else {
      const pad = Math.max((hi - lo) * 0.08, m.minPad ?? 1)
      lo -= pad; hi += pad
      if (m.floor != null && lo < m.floor) lo = m.floor
    }
    ;({ lo, hi, ticks, digits } = niceTicks(lo, hi))
  }
  const x = t => CH_L + (W - CH_L - CH_R) * (Math.min(Math.max(t, t0), t1) - t0) / (t1 - t0)
  const y = v => CH_T + (CH_H - CH_T - CH_B) * (1 - (v - lo) / (hi - lo || 1))
  const path = pts => pts.map((p, j) => {
    const X = x(p.t).toFixed(1), Y = y(p.v).toFixed(1)
    return j === 0 || p.i - pts[j - 1].i > BRIDGE + 1 ? `M${X} ${Y}h0.01` : `L${X} ${Y}`
  }).join('')
  const show = v => v == null ? '–' : fmt(v, m.digits ?? 0) + m.unit
  return html`<div class=${'card chartcard' + (m.wide ? ' wide' : '')}>
    <div class="chead"><h3>${m.title()}</h3>${hover != null && html`<span class="when">${hhmm(hover)}</span>`}</div>
    <div ref=${ref}>${W > 0 && (!vals.length ? html`<p class="muted">${t('web_no_history')}</p>` : html`
      <svg class="chart" width=${W} height=${CH_H} viewBox=${`0 0 ${W} ${CH_H}`}
        onPointerMove=${e => hoverFrom(e, CH_L, CH_R, W, win, setHover)} onPointerDown=${e => hoverFrom(e, CH_L, CH_R, W, win, setHover)}
        onPointerLeave=${() => setHover(null)}>
        ${ticks.map(v => html`<line class="gridl" x1=${CH_L} x2=${W - CH_R} y1=${y(v)} y2=${y(v)} />
          <text x=${CH_L - 6} y=${y(v) + 4} text-anchor="end">${fmt(v, digits)}</text>`)}
        <${TimeAxis} win=${win} x=${x} y=${CH_H - CH_B} W=${W} L=${CH_L} R=${CH_R} />
        ${thresholds.filter(([v]) => v != null && v >= lo && v <= hi).map(([v, c]) => html`<line class="thr" x1=${CH_L} x2=${W - CH_R} y1=${y(v)} y2=${y(v)} style=${'stroke:' + c} />`)}
        ${lines.map(({ r, pts }) => html`<path d=${path(pts)} fill="none" style=${'stroke:' + r.color} stroke-width="2" stroke-linejoin="round" stroke-linecap="round" />`)}
        ${hover != null && html`<line class="hov" x1=${x(hover)} x2=${x(hover)} y1=${CH_T} y2=${CH_H - CH_B} />
          ${rows.map(r => { const v = valueAt(r.h, m.k, hover); return v != null && html`<circle cx=${x(hover)} cy=${y(Math.min(Math.max(v, lo), hi))} r="4" style=${'fill:' + r.color} />` })}`}
      </svg>`)}</div>
    <div class="legend">${rows.map(r => html`<span><i style=${'background:' + r.color} />${m.label ? m.label(r) : r.name}
      <b class="val">${show(hover != null ? valueAt(r.h, m.k, hover) : (r.online ? m.live(r.tele, r) : null))}</b></span>`)}
      ${thresholds.filter(([v]) => v != null).map(([v, c, label]) => html`<span><i class="dash" style=${'border-color:' + c} />${label} ${v}°</span>`)}</div>
  </div>`
}

const TL_ROW = 18, TL_GAP = 10

/** A state as coloured bands, one row per projector (like Home Assistant's history timeline). */
function Timeline({ title, state, rows, win, hover, setHover }) {
  const [ref, W] = useWidth()
  const [t0, t1] = win
  const L = Math.round(Math.min(130, Math.max(64, W * 0.2)))
  const x = t => L + (W - L - CH_R) * (Math.min(Math.max(t, t0), t1) - t0) / (t1 - t0)
  const yAxis = rows.length * (TL_ROW + TL_GAP)
  const H = yAxis + CH_B
  const bands = rows.map(r => runs(r.h, state.key, t0, t1, v => state.of(v, r)))
  const has = bands.some(b => b.length)
  // What the legend says per projector: the run under the pointer, or the current one.
  const info = (r, b) => {
    if (hover != null) {
      const run = b.find(x => x.from <= hover && hover < x.to + MIN_MS / 2)
      return run ? [run.s, run] : [null, null]
    }
    const s = r.online ? state.live(r.tele, r) : null
    const lastRun = b[b.length - 1]
    return [s, lastRun && s && lastRun.s.id === s.id && t1 - lastRun.to < 3 * MIN_MS ? lastRun : null]
  }
  return html`<div class="card chartcard wide">
    <div class="chead"><h3>${title}</h3>${hover != null && html`<span class="when">${hhmm(hover)}</span>`}</div>
    <div ref=${ref}>${W > 0 && (!has ? html`<p class="muted">${t('web_no_history')}</p>` : html`
      <svg class="chart timeline" width=${W} height=${H} viewBox=${`0 0 ${W} ${H}`}
        onPointerMove=${e => hoverFrom(e, L, CH_R, W, win, setHover)} onPointerDown=${e => hoverFrom(e, L, CH_R, W, win, setHover)}
        onPointerLeave=${() => setHover(null)}>
        <${TimeAxis} win=${win} x=${x} y=${yAxis} W=${W} L=${L} R=${CH_R} />
        ${rows.map((r, i) => {
          const top = i * (TL_ROW + TL_GAP) + TL_GAP / 2
          return html`<text class="rowname" x="0" y=${top + TL_ROW / 2 + 4}>${r.name.length > 14 ? r.name.slice(0, 13) + '…' : r.name}</text>
            <rect class="band-bg" x=${L} y=${top} width=${W - L - CH_R} height=${TL_ROW} rx="3" />
            ${bands[i].map(b => html`<rect x=${x(b.from)} y=${top} width=${Math.max(1, x(b.to) - x(b.from))} height=${TL_ROW}
              style=${'fill:' + b.s.color + ';opacity:' + (b.s.op ?? 1)}><title>${r.name}: ${b.s.label} · ${hhmm(b.from)}–${hhmm(b.to)} (${dur((b.to - b.from) / 1000)})</title></rect>`)}`
        })}
        ${hover != null && html`<line class="hov" x1=${x(hover)} x2=${x(hover)} y1="0" y2=${yAxis} />`}
      </svg>`)}</div>
    <div class="legend">${rows.map((r, i) => { const [s, run] = info(r, bands[i]); return html`<span>
      <i style=${'background:' + r.color} />${r.name}
      <b class="val" style=${s ? 'color:' + (s.text || s.color) : ''}>${s ? s.label : t('web_no_data')}</b>
      ${run && html`<small>${t('web_since', hhmm(run.from))} · ${dur((Math.min(run.to, hover ?? t1) - run.from) / 1000)}</small>`}</span>` })}</div>
  </div>`
}

const LAMP = {
  key: 'lamp',
  of: (v, r) => v > 0 ? { id: 'on', label: t('web_lamp_on'), color: r.color } : { id: 'off', label: t('web_lamp_off'), color: 'var(--faint)', text: 'var(--dim)' },
  live: (tl, r) => tl?.power ? LAMP.of(tl.power.lamp_on ? 1 : 0, r) : null,
}
const ALARM = {
  key: 'alarm',
  of: v => v >= 2 ? { id: 'crit', label: t('web_crit'), color: 'var(--alert)' }
    : v >= 1 ? { id: 'warn', label: t('web_warn'), color: 'var(--warn)' }
    : { id: 'ok', label: t('web_alarm_ok'), color: 'var(--a3)', op: 0.35 },
  live: tl => { const l = tl?.alarm?.level; return l ? ALARM.of(l === 'critical' ? 2 : l === 'warn' ? 1 : 0) : null },
}

/** The graphs, in the owner's order: temperature, CPU, fan, RAM, Wi-Fi. */
const METRICS = [
  { k: 'temp_c', title: () => t('web_temp_chart'), unit: ' °C', digits: 1, wide: true, live: tempOf, label: r => t('web_temp_of', r.name) },
  { k: 'cpu_pct', title: () => t('web_cpu_chart'), unit: ' %', fixed: [0, 100], live: tl => tl?.cpu?.usage_pct },
  { k: 'fan', title: () => t('web_fan'), unit: ' rpm', minPad: 50, floor: 0, live: tl => tl?.power?.interactive && tl?.fan?.tach >= 0 ? tl.fan.tach : null },
  { k: 'mem_avail_mb', title: () => t('web_ram_chart'), unit: ' MB', minPad: 10, floor: 0, live: tl => tl?.memory?.available_mb },
  { k: 'wifi_dbm', title: () => t('web_wifi_chart'), unit: ' dBm', minPad: 3, live: tl => { const v = tl?.wifi?.rssi_dbm; return v < 0 && v > -127 ? v : null } },
  // Connection diagnostics (plan connection-diagnostics v1, 4.1): router round trip, worst wall-to-wall loss.
  { k: 'gw_ms', title: () => t('web_gw_chart'), unit: ' ms', minPad: 5, floor: 0, live: (tl, r) => r.net?.router?.rtt_ms ?? null },
  { k: 'peer_loss', title: () => t('web_loss_chart'), unit: ' %', fixed: [0, 100], live: (tl, r) => {
    const ps = r.net?.peers || []; if (!ps.length) return null
    return Math.max(...ps.map(p => p.state === 'silent' || p.state === 'lost' ? 100 : (p.loss_pct ?? 0)))
  } },
]

// ---- Connection (plan connection-diagnostics v1, 4.1) -------------------------------------------

/** 0:42, 12:05, 1:02:03 (as on the walls). */
const clock = s => {
  s = Math.max(0, Math.floor(s || 0))
  const h = Math.floor(s / 3600), m = Math.floor(s % 3600 / 60), ss = String(s % 60).padStart(2, '0')
  return h ? `${h}:${String(m).padStart(2, '0')}:${ss}` : `${m}:${ss}`
}
const NET_SELF = { no_wifi: 'net_no_wifi', no_ip: 'net_no_ip', no_router: 'net_no_router', isolated: 'net_isolated', slow: 'net_slow' }
const NET_PEER = { ok: 'net_st_ok', asleep: 'net_st_asleep', slow: 'net_st_slow', frozen: 'net_st_frozen', silent: 'net_st_silent', lost: 'net_st_lost', unknown: 'net_st_unknown' }
const NET_CAUSE = { network: 'net_cause_network', reboot: 'net_cause_reboot', app_restart: 'net_cause_app_restart' }

/** The diagnosis line, as the wall draws it: [wall it is about or null, rest]. */
function netHeadline(p) {
  if (!p) return [null, t('web_net_ok')]
  if (NET_SELF[p.kind]) return [null, t(NET_SELF[p.kind])]
  const w = t('net_wall', p.wall + 1)
  const rest = {
    peer_lost: () => t('net_peer_lost', clock(p.for_s)), peer_silent: () => t('net_peer_silent', clock(p.for_s)),
    peer_frozen: () => t('net_peer_frozen'), peer_slow: () => t('net_peer_slow'),
    peer_back: () => t('net_back', clock(p.for_s)) + (NET_CAUSE[p.cause] ? ' · ' + t(NET_CAUSE[p.cause]) : ''),
  }[p.kind]
  return [w, ' · ' + (rest ? rest() : p.kind)]
}

/** The numbers line: `-67 dBm · 5 GHz · router 240 ms 15 % · walls 1/2`. */
function netNumbers(n) {
  const l = n.link || {}
  const wifi = !l.connected || n.self === 'no_wifi' ? t('net_n_no_wifi') : [l.rssi_dbm != null && `${l.rssi_dbm} dBm`, l.band].filter(Boolean).join(' · ') || t('net_k_wifi')
  const r = n.router || {}
  const router = r.rtt_ms == null || n.self === 'no_router' || r.loss_pct === 100 ? t('net_n_router_none')
    : t('net_n_router', `${r.rtt_ms} ms` + (r.loss_pct > 0 ? ` ${r.loss_pct} %` : ''))
  const parts = [wifi, router]
  if (n.walls_other) parts.push(t('net_n_walls', n.walls_reached, n.walls_other))
  return parts.join(' · ')
}

const incKind = i => NET_SELF[i.kind] ? t(NET_SELF[i.kind]) : NET_PEER[i.kind] ? t(NET_PEER[i.kind]) : i.kind

function Connection({ rows, nets, toast }) {
  const [incs, setIncs] = useState(null)
  const [busy, setBusy] = useState(false)
  const [, tick] = useState(0)
  const ids = rows.map(r => r.id).join(',')
  const load = useCallback(async () => {
    const all = await Promise.all(rows.filter(r => r.online || r.id === SELF).map(r =>
      api(on(r.id, '/api/net/incidents?limit=30')).then(d => [...(d.open || []), ...(d.incidents || [])].map(i => ({ ...i, from: r.id }))).catch(() => [])))
    // Both points of view of one drop: keep the dropped wall's own record, else one per wall + start.
    const seen = new Set()
    const list = all.flat().sort((a, b) => b.start_ms - a.start_ms).filter(i => {
      const k = `${i.self ? i.from : i.wall}:${Math.round(i.start_ms / 30_000)}:${i.end_ms ? 1 : 0}`
      if (seen.has(k)) return false
      seen.add(k); return true
    })
    setIncs(list.slice(0, 30))
  }, [ids])
  useEffect(() => { load() }, [load])
  useEffect(() => {
    let p = 0
    const f = () => { clearTimeout(p); p = setTimeout(load, 800) }
    addEventListener('polyorama-net-incident', f)
    const i = setInterval(() => tick(n => n + 1), 1000)
    return () => { removeEventListener('polyorama-net-incident', f); clearTimeout(p); clearInterval(i) }
  }, [load])
  const tryIt = async () => {
    setBusy(true)
    try { const r = await post('/api/net/simulate?' + q({ kind: 'preview', seconds: 20 })); if (r?.error) throw new Error(r.error); toast(t('web_net_tried')) }
    catch (e) { toast(e.message, true) } finally { setBusy(false) }
  }
  const byWall = Object.fromEntries(rows.map(r => [r.wall, r]))
  const when = ms => new Date(ms).toLocaleString(LANG, { hour: '2-digit', minute: '2-digit', day: 'numeric', month: 'short' })
  return html`
    <${Sec} icon="PULSE" title=${t('web_net_title')} sub=${t('web_net_hint')}
      right=${html`<button class="btn small" disabled=${busy} onClick=${tryIt}>${t('web_net_try')}</button>`} />
    <div class="ustrip">${rows.map(r => {
      const n = nets[r.id]
      const p = n?.problem
      const [who, rest] = netHeadline(p)
      const bad = p && !['slow', 'peer_slow', 'peer_back'].includes(p.kind)
      return html`<div class=${'card ucard' + (r.online ? '' : ' off')} style=${'--accent:' + r.color}>
        <div class="num">${(r.wall ?? 0) + 1}</div>
        <div style="min-width:0"><div class="title">${!n ? html`<span class="muted">${r.online ? '…' : t('web_net_unreachable')}</span>`
          : html`<span class=${'pill ' + (bad ? 'alert' : p ? 'warn' : 'on')}>${who && html`<b style=${'color:' + accentVar(p.wall)}>${who}</b>`}${rest}</span>`}</div>
          ${n && html`<div class="meta"><span>${netNumbers(n)}</span>
            <span>${t('net_counts', (n.counters?.link_drops || 0) + (n.counters?.peer_drops || 0), n.counters?.blips || 0, n.counters?.cmd_fail || 0)}</span>
            ${n.wifi_lock && html`<span>${t('cs_wifi_keepalive')}</span>`}</div>`}</div>
      </div>`
    })}</div>
    <div class="card chartcard">
      <div class="muted" style="margin-bottom:6px;font-size:13px">${t('net_full_recent')}</div>
      ${incs == null ? html`<p class="muted">…</p>` : incs.length === 0 ? html`<p class="muted">${t('net_full_none')}</p>` : html`
        <table class="inctab"><tbody>${incs.map(i => {
          const fromRow = rows.find(r => r.id === i.from)
          const wall = i.self ? fromRow?.wall ?? i.wall : i.wall
          const name = (byWall[wall]?.name) || i.name || t('net_wall', wall + 1)
          const len = i.end_ms ? i.duration_s : (Date.now() - i.start_ms) / 1000
          const bits = [i.rssi_dbm != null && `${i.rssi_dbm} dBm`, i.router_rtt_ms != null && t('net_n_router', `${i.router_rtt_ms} ms` + (i.router_loss_pct > 0 ? ` ${i.router_loss_pct} %` : ''))].filter(Boolean).join(' · ')
          return html`<tr class=${i.end_ms ? '' : 'open'}>
            <td class="muted">${when(i.start_ms)}</td>
            <td><span class="dot" style=${'background:' + accentVar(wall)} />${name}</td>
            <td>${incKind(i)}${i.self ? html` <span class="muted small">(${t('net_full_this').toLowerCase()})</span>` : ''}</td>
            <td class="num">${i.end_ms ? clock(len) : html`<span class="pill alert">${t('web_net_open')} ${clock(len)}</span>`}</td>
            <td class="muted">${NET_CAUSE[i.cause] ? t(NET_CAUSE[i.cause]) : ''}</td>
            <td class="muted small">${bits}${i.simulated ? ' · ' + t('net_full_preview') : ''}</td></tr>`
        })}</tbody></table>`}
    </div>`
}

/** What has no graph: uptime, lamp hours, guard (one small card per projector). */
function UnitStrip({ rows }) {
  return html`<div class="ustrip">${rows.map(r => html`<div class=${'card ucard' + (r.online ? '' : ' off')} style=${'--accent:' + r.color}>
    <div class="num">${(r.wall ?? 0) + 1}</div>
    <div><div class="title">${r.name}</div>
      <div class="meta">${!r.online || !r.tele ? html`<span class="pill alert">${t('web_offline')}</span>` : html`
        <span>${t('web_uptime')} <b>${dur(r.tele.uptime_s)}</b></span>
        <span>${t('web_lamp_hours')} <b>${fmt(r.tele.counters?.lamp_hours, 1)} h</b></span>
        <span>${t('st_guard')} <b class=${guardOk({ guard: r.tele.guard }) ? '' : 'bad'} title=${r.tele.guard}>${guardOk({ guard: r.tele.guard }) ? 'ok' : '!'}</b></span>`}</div></div>
  </div>`)}</div>`
}

function Status({ cluster, teles, hists, live, nets, toast }) {
  const [hover, setHover] = useState(null)
  const [, tick] = useState(0)
  useEffect(() => { const i = setInterval(() => tick(n => n + 1), 30_000); return () => clearInterval(i) }, [])
  const rows = (cluster?.walls || []).slice().sort((a, b) => (a.wall ?? 99) - (b.wall ?? 99)).map(w => ({
    id: w.unit_id, name: w.name || w.addr || w.unit_id, wall: w.wall, color: accentVar(w.wall ?? 0),
    online: w.online, tele: teles[w.unit_id], h: hists[w.unit_id], net: nets?.[w.unit_id],
  }))
  // The window follows the data: from the oldest sample of any projector to now, 10 min to 24 h.
  const now = Date.now()
  const firsts = rows.map(r => r.h?.n ? r.h.start : null).filter(v => v != null)
  const span = Math.min(SPAN_MAX, Math.max(SPAN_MIN, Math.ceil((now - Math.min(now, ...firsts)) / MIN_MS) * MIN_MS))
  const win = [now - span, now]
  const uniq = (key, color, label) => [...new Set(rows.map(r => r.tele?.alarm?.[key]).filter(v => v != null))].map(v => [v, color, label])
  const thresholds = [...uniq('warn_c', 'var(--warn)', t('web_warn')), ...uniq('crit_c', 'var(--alert)', t('web_crit'))]
  const hv = { rows, win, hover, setHover }
  return html`
    <div class="top"><div><h1>${t('status_title')}</h1>
      <p class="sub">${t('web_span', dur(span / 1000))} · ${t('web_status_hint')}</p></div>
      <span class=${'live' + (live ? ' on' : '')}><i />${live ? t('web_live') : t('web_reconnecting')}</span></div>
    <${UnitStrip} rows=${rows} />
    <${Connection} rows=${rows} nets=${nets || {}} toast=${toast} />
    <div class="charts" style="margin-top:var(--gap)">
      ${METRICS.map(m => html`<${TimeChart} m=${m} ...${hv} thresholds=${m.k === 'temp_c' ? thresholds : []} />`)}
      <${Timeline} title=${t('web_alarm')} state=${ALARM} ...${hv} />
      <${Timeline} title=${t('web_lamp')} state=${LAMP} ...${hv} />
    </div>`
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
      // content always goes out, even empty: q() drops '' and "plain light" IS the empty content
      // (left out, the server keeps the Sun/Moon; HA sends content= explicitly).
      const r = await post('/api/light?' + q({ on: n.on ? 1 : 0, brightness: n.brightness, rgb: n.rgb,
        mask: n.mask, fade: n.fade_ms, transition: n.transition }) + '&content=' + encodeURIComponent(n.content || ''))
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


// ---- Music visuals (plan kinect-instruments-v5 M1.3): the same picker as on the wall --------------
// GET /api/music lists this unit's visuals (every wall has the same set), POST /api/music/play shows
// one on every wall, /api/music/fav toggles the shared favourites. Thumbnails: /api/music/thumb.

const MUSIC_GROUPS = { all: 'music_group_all', favs: 'music_group_favs', calm: 'music_group_calm', flow: 'music_group_flow', energetic: 'music_group_energetic', dark: 'music_group_dark', strobe: 'music_group_strobe' }
const MUSIC_MOOD_BG = { calm: 'var(--a4)', flow: 'var(--a2)', energetic: 'var(--a0)', dark: '#111', strobe: 'var(--a1)' }

function Music({ toast }) {
  const [m, setM] = useState(null)
  const [group, setGroup] = useState(null)
  const [find, setFind] = useState('')
  const [busy, setBusy] = useState('')
  const load = () => api('/api/music').then(r => { setM(r); setGroup(g => g ?? r.group) }).catch(e => toast(e.message, true))
  useEffect(() => { load(); const id = setInterval(load, 5000); return () => clearInterval(id) }, [])
  if (!m) return html`<div class="top"><h1>${t('scene_music')}</h1></div><p class="muted">…</p>`
  const g = group || 'all'
  const needle = find.trim().toLowerCase()
  const list = m.visuals
    .filter(v => g === 'all' || (g === 'favs' ? v.fav : v.mood === g))
    .filter(v => !needle || v.title.toLowerCase().includes(needle))
    .sort((a, b) => a.title.localeCompare(b.title))
  const play = async (file, extra = {}) => {
    setBusy(file || 'x')
    try { await post('/api/music/play?' + q({ file, group: g, ...extra })); await load() }
    catch (e) { toast(e.message, true) } finally { setBusy('') }
  }
  const fav = async (v, e) => {
    e.stopPropagation()
    try { await post('/api/music/fav?' + q({ file: v.file, on: v.fav ? 0 : 1 })); await load() }
    catch (err) { toast(err.message, true) }
  }
  const stop = async () => { try { await post('/api/scene?stop=1'); await load() } catch (e) { toast(e.message, true) } }
  const cur = m.visuals.find(v => v.file === m.current)
  return html`
    <div class="top"><h1>${t('scene_music')}</h1>
      <span class=${'live' + (m.running ? ' on' : '')}><i />${m.running ? (cur ? cur.title : t('music_now')) : t('light_off')}</span></div>
    <p class="sub">${t('web_music_hint')}</p>
    <div class="card"><div class="form">
      <label class="f">${t('set_music_group')}
        <${Seg} value=${g} onChange=${setGroup} options=${m.groups.map(x => [x, t(MUSIC_GROUPS[x] || x)])} /></label>
      <label class="f">${t('set_music_change')}
        <${Seg} value=${m.change} onChange=${v => play(m.running ? m.current : undefined, { change: v })}
          options=${m.changes.map(x => [x, t('opt_' + x)])} /></label>
      <div class="row" style="gap:8px;flex-wrap:wrap">
        <input type="search" placeholder=${t('web_music_find')} value=${find} onInput=${e => setFind(e.target.value)} style="flex:1;min-width:160px" />
        <button class="btn" disabled=${!list.length} onClick=${() => play(list[Math.floor(Math.random() * list.length)].file)}>${t('web_music_random')}</button>
        ${m.running && html`<button class="btn" onClick=${stop}>${t('web_music_stop')}</button>`}
      </div>
    </div></div>
    ${!m.visuals.length ? html`<p class="muted">${t('web_music_none')}</p>`
      : !list.length ? html`<p class="muted">${g === 'favs' ? t('music_no_favs') : '–'}</p>`
      : html`<div class="mviz">${list.map(v => html`
        <button class=${'mv' + (v.file === m.current ? ' on' : '') + (busy === v.file ? ' busy' : '')} onClick=${() => play(v.file)} title=${v.file}>
          ${v.thumb ? html`<img loading="lazy" src=${'/api/music/thumb?' + q({ file: v.file })} alt="" />`
            : html`<span class="ph" style=${`background:${MUSIC_MOOD_BG[v.mood] || 'var(--faint)'}`} />`}
          <span class="nm">${v.title}</span>
          <span class="md">${t(MUSIC_GROUPS[v.mood] || v.mood)}</span>
          <span class=${'st' + (v.fav ? ' on' : '')} onClick=${e => fav(v, e)} title=${t('music_group_favs')}>★</span>
        </button>`)}</div>`}`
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
 * One inherit setting (cluster value + per-wall override), e.g. Connection alerts (plan
 * connection-diagnostics 2.3): the same scope chip as the alarm card.
 */
function InheritCard({ d, unit, wallName, setAt, icon }) {
  const own = d.source === 'override'
  const [scope, setScope] = useState(own ? 'wall' : 'all')
  const [st, run] = useSave()
  useEffect(() => setScope(own ? 'wall' : 'all'), [own, unit])
  const save = v => run(() => scope === 'all' ? setAt('', { [d.key]: v }) : setAt(unit, { ['override.' + d.key]: v }))
  const toggle = () => {
    if (scope === 'all') { setScope('wall'); run(() => setAt(unit, { ['override.' + d.key]: d.value ?? d.default })) }
    else { setScope('all'); run(() => setAt(unit, { ['override.' + d.key]: '' })) }
  }
  const chip = html`<button class=${'scope' + (scope === 'all' ? ' on' : ' own')} title=${t('web_scope_hint')} onClick=${toggle}>
    <${Icon} name=${scope === 'all' ? 'POWER_ALL' : 'POWER'} size=${14} />
    <span>${scope === 'all' ? t('web_all_walls') : t('web_only', wallName)}</span></button>`
  const [ctl] = control(d, d.value, save)
  return html`<${SettingCard} icon=${icon} title=${label(d)} state=${st} chip=${chip} hint=${uiHint(d)}>${ctl}</${SettingCard}>`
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
  menu_bar: { icon: 'GRID', title: 'set_menu_bar', hint: 'set_menu_bar_hint' },
  idle: { icon: 'MOON', title: 'set_idle', hint: 'set_idle_hint' },
  idle_min: { icon: 'WAVES', title: 'set_idle_min', hint: 'set_idle_min_hint', minutes: true },
  standby_idle_min: { icon: 'POWER', title: 'web_standby_idle', minutes: true },
  presence_on: { icon: 'SUN' },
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
  pong_difficulty: { icon: 'PONG' },
  pong_points: { icon: 'TAG' },
  pong_colors: { icon: 'SPARK' },
  pong_bot: { icon: 'GRID' },
}
// Order of the cards; keys a newer registry adds go after these, keys an old member still reports are hidden.
const CLUSTER_ORDER = ['menu_bar', 'display', 'idle', 'idle_min', 'standby_idle_min', 'presence_on', 'lang', 'tz', 'ntp_host', 'cluster_name']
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
  const off = disabled || (value == null && d.type !== 'text' && d.type !== 'host' && d.type !== 'urls')
  switch (d.type) {
    case 'bool': return [html`<${Switch} on=${value === 'true'} disabled=${off} label=${label(d)} onChange=${v => save(v ? 'true' : 'false')} />`, true]
    case 'text': case 'host': case 'urls': return [html`<${TextField} value=${value} max=${d.max} disabled=${disabled}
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

  // Game settings live on the Games page.
  const shared = ordered((own?.settings || []).filter(d => d.scope === 'cluster' && !GONE.includes(d.key) && d.group !== 'games'), CLUSTER_ORDER)
  const mine = (sel?.settings || []).filter(d => d.scope === 'unit' && !GONE.includes(d.key))
  const identity = ordered(mine.filter(d => d.group === 'unit'), UNIT_ORDER)
  const picture = mine.filter(d => d.group === 'picture')
  // Auto keystone lives in the Keystone card (its switch), not in a card of its own.
  const autoKs = mine.find(d => d.key === 'auto_keystone')
  const geometry = mine.filter(d => d.group === 'geometry' && !(d.key === 'auto_keystone' && sel?.keystone))
  const other = mine.filter(d => !['unit', 'picture', 'geometry', 'kinect', 'network'].includes(d.group))
  // Connection diagnostics: alerts and Wi-Fi keep-awake (inherit), the alert corner (this wall).
  const netDefs = ['net_diag', 'net_diag_corner', 'wifi_keepalive'].map(k => (sel?.settings || []).find(d => d.key === k)).filter(Boolean)
  const accent = accentVar(wallNum)
  const soc = tempOf(tele)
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

      ${netDefs.length > 0 && html`<${Sec} icon="PULSE" title=${t('cs_grp_network')} />
      <div class="grid setgrid">
        ${netDefs.map(d => d.scope === 'inherit'
          ? html`<${InheritCard} d=${d} unit=${unit} wallName=${wallName} setAt=${setAt} icon="PULSE" />`
          : card(d, setUnit))}
      </div>`}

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

// ---- Room (room plan v7): one screen, drag each projector to where it points ------------------------
//
// The room drawn unfolded (walls in a row, ceiling above the front wall, floor below), from
// GET /api/room. Every change is one POST /api/room edit, saved at once; the walls follow live
// (setup tags while this screen is open). No steps, no Save button.

const SURF_KEY = { left: 'room_s_left', front: 'room_s_front', right: 'room_s_right', back: 'room_s_back', ceiling: 'room_s_ceiling', floor: 'room_s_floor' }
const KIND_SURF = { wall: 'front', ceiling: 'ceiling', floor: 'floor' }
const surfKind = s => s === 'ceiling' || s === 'floor' ? s : 'wall'
const Pin = () => html`<svg viewBox="0 0 24 24" width="14" height="14" fill="currentColor" aria-hidden="true"><path d="M14 2l8 8-3 1-4 4 1 5-2 2-5-5-5 5-1-1 5-5-5-5 2-2 5 1 4-4z"/></svg>`

/**
 * Where a tile dropped with its centre at (ux, uy) (room units) lands: the edit to send and the
 * hint to draw. Dropping onto another projector never trades places (that moved the other one to
 * this one's old wall): it joins it, beside it on the side of the half it was dropped on, or
 * stacked only when the tile's centre is clearly above / below it. Reordering on one wall is the
 * same gesture (drop on the other's right half to go after it).
 */
function dropAt(room, unit, ux, uy) {
  const surfs = Object.entries(room.surfaces)
  const dist = r => Math.hypot(Math.max(r.x - ux, 0, ux - r.x - r.w), Math.max(r.y - uy, 0, uy - r.y - r.h))
  const [surface, box] = surfs.reduce((a, b) => dist(b[1]) < dist(a[1]) ? b : a)
  if (dist(box) > 6) return null
  const others = room.projectors.filter(p => p.surface === surface && p.unit_id !== unit)
  if (!others.length) return { args: { op: 'place', unit, surface, row: 0, col: 0 }, hint: { box: surface } }
  const near = others.reduce((a, b) => Math.hypot(b.net.x + b.net.w / 2 - ux, b.net.y + b.net.h / 2 - uy) <
    Math.hypot(a.net.x + a.net.w / 2 - ux, a.net.y + a.net.h / 2 - uy) ? b : a)
  const n = near.net, dx = (ux - (n.x + n.w / 2)) / n.w, dy = (uy - (n.y + n.h / 2)) / n.h
  if (Math.abs(dy) <= 0.5 || Math.abs(dx) >= Math.abs(dy)) {
    const right = dx > 0
    return { args: { op: 'place', unit, surface, row: near.row, col: right ? near.col + 1 : near.col },
      hint: { bar: { x: right ? n.x + n.w : n.x, y: n.y, w: 0, h: n.h } } }
  }
  const below = dy > 0
  return { args: { op: 'place', unit, surface, row: below ? near.row + 1 : near.row, col: 0, new_row: 1 },
    hint: { bar: { x: n.x, y: below ? n.y + n.h : n.y, w: n.w, h: 0 } } }
}

function Room({ toast }) {
  const [room, setRoom] = useState(null)
  const [sel, setSel] = useState('')
  const [drag, setDrag] = useState(null) // { unit, px, py, ox, oy, moved, drop }
  const [undo, setUndo] = useState([])
  const [busy, setBusy] = useState(false)
  const [bw, setBw] = useState(0)
  const [mode, setMode] = useState(sessionStorage.getItem('polyorama.roommode') || 'easy')
  const [align, setAlign] = useState(false) // Advanced fine-tuning: every wall shows the grid
  const boardRef = useRef(null)
  const selRef = useRef('')
  selRef.current = drag?.unit || sel
  const alignRef = useRef(false)
  alignRef.current = mode === 'adv' && align
  const pickMode = m => {
    sessionStorage.setItem('polyorama.roommode', m)
    // Back in Easy: the whole room again, nothing selected (Advanced always has one projector picked).
    if (m === 'easy') setSel('')
    setMode(m)
  }

  const load = useCallback(() => api('/api/room').then(r => { setRoom(r); return r }).catch(e => toast(e.message, true)), [])

  // The board's width (the drawing scales to it). The board only exists in Easy, and a fresh one
  // is made each time Easy comes back, so watch the current element; a removed one reports 0.
  useEffect(() => {
    const el = boardRef.current
    if (!el) return
    const ro = new ResizeObserver(() => { if (el.isConnected && el.clientWidth > 0) setBw(el.clientWidth) })
    ro.observe(el); if (el.clientWidth > 0) setBw(el.clientWidth)
    return () => ro.disconnect()
  }, [room != null, mode])

  // Live: the room changed elsewhere (another phone, the remote, a sensor) -> reload, debounced.
  useEffect(() => {
    load()
    let tmo = 0
    const f = () => { clearTimeout(tmo); tmo = setTimeout(load, 250) }
    addEventListener('polyorama-room', f)
    return () => { removeEventListener('polyorama-room', f); clearTimeout(tmo) }
  }, [])

  // Setup tags on every wall while this screen is open; the selected projector glows.
  useEffect(() => {
    const ping = () => post('/api/room/setup', { on: '1', unit: selRef.current || '', align: alignRef.current ? '1' : '0' }).catch(() => {})
    ping()
    const iv = setInterval(ping, 20_000)
    return () => { clearInterval(iv); post('/api/room/setup', { on: '0' }).catch(() => {}) }
  }, [])
  const focusUnit = drag?.unit || sel
  const aligning = mode === 'adv' && align
  useEffect(() => { post('/api/room/setup', { on: '1', unit: focusUnit || '', align: aligning ? '1' : '0' }).catch(() => {}) }, [focusUnit, aligning])

  const edit = async args => {
    if (!room || busy) return
    const before = room.encoded
    setBusy(true)
    try {
      const r = await post('/api/room', { ...args, rev: String(room.rev) })
      if (r?.error) { toast(t('room_conflict')); setRoom(r) }
      else { setRoom(r); if (args.op !== 'restore') setUndo(u => [...u.slice(-19), before]) }
    } catch (e) { toast(e.message, true) } finally { setBusy(false) }
  }
  const doUndo = async () => {
    const prev = undo[undo.length - 1]
    if (!prev) return
    setUndo(u => u.slice(0, -1))
    await edit({ op: 'restore', room: prev })
  }

  if (!room) return html`<div class="muted">…</div>`

  // Room units -> board pixels.
  const rects = Object.values(room.surfaces)
  const minX = Math.min(...rects.map(r => r.x)), minY = Math.min(...rects.map(r => r.y))
  const W = Math.max(...rects.map(r => r.x + r.w)) - minX, H = Math.max(...rects.map(r => r.y + r.h)) - minY
  const pad = 8
  const k = bw ? Math.min((bw - 2 * pad) / W, 9) : 0
  const px = r => ({ left: pad + (r.x - minX) * k, top: pad + (r.y - minY) * k, width: r.w * k, height: r.h * k })
  const toUnits = (x, y) => [(x - pad) / k + minX, (y - pad) / k + minY]
  const style = o => Object.entries(o).map(([a, v]) => `${a}:${typeof v === 'number' ? v.toFixed(1) + 'px' : v}`).join(';')

  const local = e => { const b = boardRef.current.getBoundingClientRect(); return [e.clientX - b.left, e.clientY - b.top] }
  const down = (e, p) => {
    if (busy) return
    e.preventDefault()
    e.currentTarget.setPointerCapture(e.pointerId)
    const [x, y] = local(e), r = px(p.net)
    setDrag({ unit: p.unit_id, px: x, py: y, ox: x - r.left, oy: y - r.top, moved: false, drop: null })
  }
  const move = e => {
    if (!drag) return
    const [x, y] = local(e)
    const moved = drag.moved || Math.hypot(x - drag.px, y - drag.py) > 6
    // The tile's centre decides where it lands (not the finger, which may hold it by a corner).
    const me = room.projectors.find(p => p.unit_id === drag.unit), r = px(me.net)
    const [ux, uy] = toUnits(x - drag.ox + r.width / 2, y - drag.oy + r.height / 2)
    setDrag({ ...drag, px: x, py: y, moved, drop: moved ? dropAt(room, drag.unit, ux, uy) : null })
  }
  const up = () => {
    if (!drag) return
    const d = drag
    setDrag(null)
    if (!d.moved) { setSel(s => s === d.unit ? '' : d.unit); return }
    setSel(d.unit)
    if (d.drop) edit(d.drop.args)
  }

  const hint = drag?.drop?.hint
  const selP = room.projectors.find(p => p.unit_id === sel)
  const name = p => p.name || `${t('web_unit')} ${p.number}`

  const modeSeg = html`<${Seg} small value=${mode} onChange=${pickMode} options=${[['easy', t('adv_mode_easy')], ['adv', t('adv_mode_adv')]]} />`
  const summary = room.advanced?.summary
  if (mode === 'adv') return html`<div class="roompage">
    <${Sec} icon="ROOM" title=${t('room_title')} sub=${t('adv_hint')} right=${modeSeg} />
    <${Advanced} room=${room} setRoom=${setRoom} toast=${toast} sel=${sel} setSel=${setSel} setAlign=${setAlign} />
  </div>`

  return html`<div class="roompage">
    <${Sec} icon="ROOM" title=${t('room_title')} sub=${t('room_hint')} right=${html`<div class="row">
      ${modeSeg}
      <a class="btn small" href="planner/index.html" title=${t('web_planner_hint')}>${t('web_planner')}</a>
      <button class="btn small" disabled=${!undo.length || busy} onClick=${doUndo}>${t('room_undo')}</button>
      <button class="btn small danger" disabled=${busy} onClick=${() => confirm(t('room_reset') + '?') && edit({ op: 'reset' })}>${t('room_reset')}</button></div>`} />
    ${summary && html`<button class="advsum" onClick=${() => pickMode('adv')}>${t('adv_summary', summary)}</button>`}
    <div class="roomboard" ref=${boardRef} style=${style({ height: H * k + 2 * pad })}
      onPointerMove=${move} onPointerUp=${up} onPointerCancel=${() => setDrag(null)}>
      ${Object.entries(room.surfaces).map(([s, r]) => html`<div class=${'surf' + (surfKind(s) !== 'wall' ? ' ' + s : '') + (hint?.box === s ? ' target' : '')}
        style=${style(px(r))}><span>${t(SURF_KEY[s])}</span></div>`)}
      ${room.projectors.map(p => {
        const dragging = drag?.moved && drag.unit === p.unit_id
        const r = px(p.net)
        const pos = dragging ? { ...r, left: drag.px - drag.ox, top: drag.py - drag.oy } : r
        const pinned = p.pin_kind || p.pin_rotation
        const cls = 'proj' + (sel === p.unit_id ? ' sel' : '') + (dragging ? ' drag' : '') + (hint?.swap === p.unit_id ? ' swap' : '') +
          (p.online ? '' : ' off') + (p.rotation ? ' tall' : '')
        return html`<div class=${cls} style=${style({ ...pos, '--c': accentVar((p.number ?? 1) - 1) })}
          onPointerDown=${e => down(e, p)} title=${name(p)}>
          <b>${p.number}</b>${k * 9 > 46 && html`<small>${name(p)}</small>`}
          ${pinned && html`<i class="pin" title=${t('room_pinned')}><${Pin} /></i>`}</div>`
      })}
      ${hint?.bar && html`<div class="dropbar" style=${style(hint.bar.w ? { ...px(hint.bar), height: 4, top: px(hint.bar).top - 2 } : { ...px(hint.bar), width: 4, left: px(hint.bar).left - 2 })} />`}
    </div>
    ${selP && html`<${RoomDetails} p=${selP} name=${name(selP)} busy=${busy} edit=${edit} />`}
  </div>`
}

/**
 * The selected projector, one compact row: number, name, where it points, Rotate. A pin chip
 * appears only when you overrode the sensor (tap = automatic again). The "detect" switch is not
 * here: moving a tile already overrides the sensor; it lives in Settings and Home Assistant.
 */
function RoomDetails({ p, name, busy, edit }) {
  const vertical = p.rotation === 90 || p.rotation === 270
  const det = p.detected
  // Pinned somewhere the sensor disagrees with: offer to follow it (one tap).
  const suggest = det && p.pin_kind && det.kind !== surfKind(p.surface) ? KIND_SURF[det.kind] : null
  const pinned = (p.pin_kind || p.pin_rotation) && p.detect
  return html`<div class="roomsel" style=${'--c:' + accentVar((p.number ?? 1) - 1)}>
    <span class="roomnum">${p.number}</span>
    <div class="roomwho"><b>${name}</b><span class="muted">${t(SURF_KEY[p.surface])} · ${t(vertical ? 'room_vertical' : 'room_horizontal')}${p.online ? '' : ' · ' + t('room_offline')}</span></div>
    ${pinned && !suggest && html`<button class="btn small" title=${t('room_pinned')} disabled=${busy} onClick=${() => edit({ op: 'unpin', unit: p.unit_id })}><${Pin} /></button>`}
    ${suggest && html`<button class="btn small primary" disabled=${busy} onClick=${() => edit({ op: 'unpin', unit: p.unit_id })}>${t('room_suggest', t(SURF_KEY[suggest]))} ${t('room_suggest_ok')}</button>`}
    <button class="btn small" disabled=${busy} onClick=${() => edit({ op: 'rotate', unit: p.unit_id })}>
      <span class=${'turnicon' + (vertical ? ' v' : '')} />${t('room_turn')}</button>
  </div>`
}

// ---- Room, Advanced (room plan v8/v9): the real building on each projector's picture ----------------
//
// One projector at a time. "Objects" (window, beam, pillar…) sit on its upright picture; each face
// shows the picture, dark, dimmed or an outline. "Fine-tune" drags the picture's corners (or a grid
// of points) on the panel while every wall shows the alignment grid (POST /api/room/setup align=1).
// Every change is one POST /api/room op, saved at once; a drag sends at most one request at a time
// (the last position always lands). Easy and Advanced edit the same room: nothing is lost either way.

const SHAPES = ['surface', 'box']
const MORE_ROLES = ['dim', 'outline']
/** Points per face the editors offer, as cells per side: 4, 9, 16, 25, 49 points (core Grid.DENSITIES). */
const DENSITIES = [[1, 4], [2, 9], [3, 16], [4, 25], [6, 49]]
/** Where the upright picture's corners land on the panel (core Warp.defaultCorners). */
const defaultCorners = rot => rot === 90 ? [[1, 0], [1, 1], [0, 1], [0, 0]] : rot === 270 ? [[0, 1], [0, 0], [1, 0], [1, 1]] : [[0, 0], [1, 0], [1, 1], [0, 1]]
const bbox = pts => { const xs = pts.map(p => p[0]), ys = pts.map(p => p[1]); const x = Math.min(...xs), y = Math.min(...ys); return { x, y, w: Math.max(...xs) - x, h: Math.max(...ys) - y } }
const poly = (pts, s = 1000) => pts.map(p => `${(p[0] * s).toFixed(1)},${(p[1] * s).toFixed(1)}`).join(' ')
const near = (a, b) => a.length === b.length && a.every((p, i) => Math.abs(p[0] - b[i][0]) < 2e-3 && Math.abs(p[1] - b[i][1]) < 2e-3)
/** A preview outline from corners alone (TL, TR, BR, BL); the server's outline has the bends. */
const quadOutline = (q, oval) => {
  if (!oval) return q
  const at = (a, b) => [0, 1].map(k => (1 - a) * (1 - b) * q[0][k] + a * (1 - b) * q[1][k] + a * b * q[2][k] + (1 - a) * b * q[3][k])
  return Array.from({ length: 48 }, (_, i) => { const t = 2 * Math.PI * i / 48; return at(0.5 + 0.5 * Math.cos(t), 0.5 + 0.5 * Math.sin(t)) })
}

function useLiveSend(setRoom, toast) {
  const inflight = useRef(false), pending = useRef(null)
  const send = useCallback(async args => {
    if (inflight.current) { pending.current = args; return }
    inflight.current = true
    try {
      const r = await post('/api/room', args) // no rev: a drag is last-writer-wins
      if (r?.error) toast(r.error, true); else setRoom(r)
    } catch (e) { toast(e.message, true) }
    inflight.current = false
    const p = pending.current
    if (p) { pending.current = null; send(p) }
  }, [])
  return send
}

function Advanced({ room, setRoom, toast, sel, setSel, setAlign }) {
  const send = useLiveSend(setRoom, toast)
  const projs = [...room.projectors].sort((a, b) => (a.number ?? 99) - (b.number ?? 99))
  const p = projs.find(x => x.unit_id === sel) || projs[0]
  const [tab, setTab] = useState('objects')
  const [pick, setPick] = useState(null)   // { id, face }
  const [hist, setHist] = useState(null)
  useEffect(() => { if (p && p.unit_id !== sel) setSel(p.unit_id) }, [p?.unit_id])
  // The walls show the alignment grid (white outlines on every face) while something is being
  // placed; tap the empty picture to see the real result.
  useEffect(() => { setAlign(tab === 'tune' || !!pick) }, [tab, !!pick])
  useEffect(() => () => setAlign(false), [])
  if (!p) return null
  const adv = room.advanced || { features: [], calibs: [], faces_on: {} }
  const name = x => x.name || `${t('web_unit')} ${x.number}`
  const showHistory = () => api('/api/room/history').then(h => setHist(h.entries || [])).catch(e => toast(e.message, true))

  return html`<div class="adv">
    <div class="advpick">${projs.map(x => html`<button class=${'chip' + (x.unit_id === p.unit_id ? ' on' : '')}
      style=${'--c:' + accentVar((x.number ?? 1) - 1)} onClick=${() => { setSel(x.unit_id); setPick(null) }}>
      <b>${x.number}</b> ${name(x)} <${AlignBadge} a=${x.alignment} /></button>`)}</div>
    <${Seg} value=${tab} onChange=${v => { setTab(v); setPick(null) }} options=${[['objects', t('adv_add')], ['tune', t('adv_tune')]]} />
    ${tab === 'objects'
      ? html`<${AdvObjects} key=${p.unit_id} room=${room} adv=${adv} p=${p} send=${send} pick=${pick} setPick=${setPick} />`
      : html`<${AdvTune} adv=${adv} p=${p} send=${send} />`}
    <div class="row advfoot">
      <button class="btn small" onClick=${showHistory}>${t('adv_history')}</button>
      <button class="btn small danger" disabled=${!adv.features.length && !adv.calibs.length}
        onClick=${() => confirm(t('adv_clear_confirm')) && (send({ op: 'advanced_clear' }), setPick(null))}>${t('adv_clear')}</button>
    </div>
    ${hist && html`<div class="advhist">
      ${!hist.length && html`<div class="muted">${t('adv_history_empty')}</div>`}
      ${hist.map(e => html`<div class="histrow"><span><b>${new Date(e.time).toLocaleTimeString()}</b>
        <span class="muted"> · ${e.projectors} · ${e.summary || t('adv_st_easy')}${e.label ? ' · ' + e.label : ''}</span></span>
        <button class="btn small" onClick=${() => { send({ op: 'history', id: e.id }); setHist(null); setPick(null) }}>${t('adv_restore')}</button></div>`)}
    </div>`}
  </div>`
}

const AlignBadge = ({ a }) => !a || a === 'easy' ? null : html`<span class=${'abadge ' + a}>${t('adv_st_' + a)}</span>`

/**
 * The projector's upright picture with the shapes on it. Drags never build on the server's answers:
 * a drag keeps the shape as it was when grabbed and previews from that, so it stays under the finger;
 * after release the preview holds until the server agrees (or 2 s pass).
 */
function AdvObjects({ room, adv, p, send, pick, setPick }) {
  const ref = useRef(null)
  const [drag, setDrag] = useState(null)   // { kind: 'move'|'pt'|'grid', id, face?, i?, start, pts0, pts, gp?, moved }
  const [ghost, setGhost] = useState(null) // { id, pts }
  const [gdot, setGdot] = useState(null)   // { id, face, i, gp }: a released grid point until the server agrees
  const pic = p.picture
  const U = ([x, y]) => [x / pic.w, y / pic.h]
  const mine = adv.features.filter(f => f.anchor === p.unit_id)
  // Others' faces that fall on this picture (another projector's shape overlapping): shown faint.
  const foreign = (adv.faces_on?.[p.unit_id] || []).filter(x => !mine.some(f => x.face.startsWith(f.id + '.')))
  const units = e => { const r = ref.current.getBoundingClientRect(); return [(e.clientX - r.left) / r.width * pic.w, (e.clientY - r.top) / r.height * pic.h] }

  useEffect(() => {
    if (!ghost) return
    const f = adv.features.find(x => x.id === ghost.id)
    if (!f || near(f.pts, ghost.pts)) { setGhost(null); return }
    const tm = setTimeout(() => setGhost(null), 2000)
    return () => clearTimeout(tm)
  }, [adv, ghost])
  useEffect(() => {
    if (!gdot) return
    const g = adv.features.find(x => x.id === gdot.id)?.faces.find(x => x.name === gdot.face)?.grid?.[gdot.i]
    if (!g || near([g], [gdot.gp])) { setGdot(null); return }
    const tm = setTimeout(() => setGdot(null), 2000)
    return () => clearTimeout(tm)
  }, [adv, gdot])

  const ptsOf = f => drag && drag.id === f.id && drag.kind !== 'grid' ? drag.pts : ghost && ghost.id === f.id ? ghost.pts : f.pts
  const live = f => ptsOf(f) === f.pts
  const outlineOf = (f, x) => {
    if (live(f)) return x.outline
    const pts = ptsOf(f)
    if (drag?.kind === 'move' && drag.id === f.id || ghost?.id === f.id && ghost.move) {
      const d = [pts[0][0] - f.pts[0][0], pts[0][1] - f.pts[0][1]] // a pure move: the exact outline, shifted
      return x.outline.map(q => [q[0] + d[0], q[1] + d[1]])
    }
    return quadOutline(x.idx.map(i => pts[i]), f.oval)
  }

  const down = (e, d) => {
    e.preventDefault(); e.stopPropagation()
    e.currentTarget.setPointerCapture(e.pointerId)
    const f = adv.features.find(x => x.id === d.id)
    if (!f) return
    // A grid point starts where it is drawn now (never undefined: the dot renders from it).
    const gp = d.kind === 'grid' ? (f.faces.find(x => x.name === d.face)?.grid?.[d.i] || units(e)) : undefined
    setDrag({ ...d, start: units(e), pts0: f.pts, pts: f.pts, gp, gp0: gp, moved: false })
  }
  const opFor = d => {
    const f3 = v => v.toFixed(3)
    if (d.kind === 'move') { const b = bbox(d.pts); return { op: 'feature_place', id: d.id, x: f3(b.x), y: f3(b.y) } }
    if (d.kind === 'pt') return { op: 'feature_point', id: d.id, index: d.i, x: f3(d.pts[d.i][0]), y: f3(d.pts[d.i][1]) }
    if (d.kind === 'edge') { const [a, b] = d.e; return { op: 'feature_edge', id: d.id, a, b, ax: f3(d.pts[a][0]), ay: f3(d.pts[a][1]), bx: f3(d.pts[b][0]), by: f3(d.pts[b][1]) } }
    return { op: 'grid_point', id: d.id, face: d.face, index: d.i, x: f3(d.gp[0]), y: f3(d.gp[1]) }
  }
  const move = e => {
    if (!drag) return
    const q = units(e), dx = q[0] - drag.start[0], dy = q[1] - drag.start[1]
    const moved = drag.moved || Math.hypot(dx / pic.w, dy / pic.h) * 300 > 4
    if (!moved) return
    let next
    if (drag.kind === 'move') next = { ...drag, moved, pts: drag.pts0.map(([x, y]) => [x + dx, y + dy]) }
    else if (drag.kind === 'pt') next = { ...drag, moved, pts: drag.pts0.map((p0, i) => i === drag.i ? q : p0) }
    else if (drag.kind === 'edge') next = { ...drag, moved, pts: drag.pts0.map(([x, y], i) => drag.e.includes(i) ? [x + dx, y + dy] : [x, y]) }
    else next = { ...drag, moved, gp: [drag.gp0[0] + dx, drag.gp0[1] + dy] }
    setDrag(next)
    send(opFor(next))
  }
  const up = () => {
    if (!drag) return
    if (drag.moved) {
      send(opFor(drag))
      if (drag.kind !== 'grid') setGhost({ id: drag.id, pts: drag.pts, move: drag.kind === 'move' })
      else setGdot({ id: drag.id, face: drag.face, i: drag.i, gp: drag.gp })
    } else if (drag.kind === 'move') setPick({ id: drag.id, face: drag.face })
    setDrag(null)
  }

  const add = shape => send({ op: 'feature_add', shape, unit: p.unit_id })
  // Select what was just added: the newest feature on this projector.
  const count = useRef(mine.length)
  useEffect(() => {
    if (mine.length > count.current) { const f = mine[mine.length - 1]; setPick({ id: f.id, face: f.faces[f.faces.length > 1 ? 1 : 0].name }) }
    count.current = mine.length
  }, [mine.length])

  const selF = pick && mine.find(f => f.id === pick.id)
  const selFace = selF && (selF.faces.find(x => x.name === pick.face) || selF.faces[0])
  const handles = selF ? ptsOf(selF) : []
  // Edges of the selected shape (a box: 6 outline + 3 from the near corner): drag one to move
  // both its points together; shared corners carry the neighbouring faces along.
  const edges = selF ? (selF.edges || []) : []
  const edgeOn = e => drag?.kind === 'edge' && drag.e[0] === e[0] && drag.e[1] === e[1]
  const gridDots = selF && selFace && selFace.n > 1 && live(selF)
    ? selFace.grid.map((g, i) => ({
      g: drag?.kind === 'grid' && drag.id === selF.id && drag.face === selFace.name && drag.i === i ? drag.gp
        : gdot && gdot.id === selF.id && gdot.face === selFace.name && gdot.i === i ? gdot.gp : g, i }))
      .filter(({ i }) => { const c = i % (selFace.n + 1), r = Math.floor(i / (selFace.n + 1)); return !((c === 0 || c === selFace.n) && (r === 0 || r === selFace.n)) })
    : []
  const dot = (q, cls, onDown) => { const u = U(q); return html`<i class=${cls} style=${`left:${u[0] * 100}%;top:${u[1] * 100}%`} onPointerDown=${onDown} />` }

  return html`<div style=${`--c:${accentVar((p.number ?? 1) - 1)}`}>
    <div class="advkinds">${SHAPES.map(s => html`<button class="btn" onClick=${() => add(s)}>
      <span class=${'kicon k-' + s} />+ ${t('adv_add_' + s)}</button>`)}</div>
    <div class="advpic" ref=${ref} style=${`aspect-ratio:${pic.w}/${pic.h}`}
      onPointerMove=${move} onPointerUp=${up} onPointerCancel=${() => setDrag(null)} onPointerDown=${() => setPick(null)}>
      <svg viewBox="0 0 1000 1000" preserveAspectRatio="none">
        ${[1, 2, 3].map(i => html`<line class="g" x1=${i * 250} y1="0" x2=${i * 250} y2="1000" /><line class="g" x1="0" y1=${i * 250} x2="1000" y2=${i * 250} />`)}
        ${foreign.map(x => html`<polygon class=${'face foreign r-' + x.role} points=${poly(x.uv)} />`)}
        ${mine.map(f => f.faces.map(x => html`<polygon
          class=${'face r-' + x.role + (selF?.id === f.id ? ' mine' : '') + (selF?.id === f.id && selFace?.name === x.name ? ' sel' : '')}
          points=${poly(outlineOf(f, x).map(U))} onPointerDown=${e => down(e, { kind: 'move', id: f.id, face: x.name })} />`))}
        ${edges.map(e => { const a = U(handles[e[0]]), b = U(handles[e[1]]); return html`<g class=${'edge' + (edgeOn(e) ? ' on' : '')}
          onPointerDown=${ev => down(ev, { kind: 'edge', id: selF.id, e })}>
          <line class="eline" x1=${a[0] * 1000} y1=${a[1] * 1000} x2=${b[0] * 1000} y2=${b[1] * 1000} />
          <line class="ehit" x1=${a[0] * 1000} y1=${a[1] * 1000} x2=${b[0] * 1000} y2=${b[1] * 1000} /></g>` })}
      </svg>
      ${!gridDots.length && edges.map(e => { const a = handles[e[0]], b = handles[e[1]]
        return dot([(a[0] + b[0]) / 2, (a[1] + b[1]) / 2], 'edot' + (edgeOn(e) ? ' on' : ''), ev => down(ev, { kind: 'edge', id: selF.id, e })) })}
      ${handles.map((q, i) => dot(q, 'handle' + (drag?.kind === 'pt' && drag.i === i ? ' on' : ''), e => down(e, { kind: 'pt', id: selF.id, i })))}
      ${gridDots.map(({ g, i }) => dot(g, 'gdot' + (drag?.kind === 'grid' && drag.i === i ? ' on' : ''), e => down(e, { kind: 'grid', id: selF.id, face: selFace.name, i })))}
      ${!mine.length && !foreign.length && html`<div class="advempty muted">${t('adv_none')}</div>`}
    </div>
    <div class="muted small">${t('adv_drag_hint')}</div>
    ${selF && selFace && html`<${AdvFace} f=${selF} face=${selFace} send=${send} setFace=${n => setPick({ id: selF.id, face: n })}
      remove=${() => { send({ op: 'feature_remove', id: selF.id }); setPick(null) }} />`}
  </div>`
}

/** The selected shape: which face, its light, its points, round, name. */
function AdvFace({ f, face, send, setFace, remove }) {
  const [more, setMore] = useState(MORE_ROLES.includes(face.role))
  const [label, setLabel] = useState(f.label || '')
  useEffect(() => setLabel(f.label || ''), [f.id, f.label])
  const role = r => send({ op: 'face_role', id: f.id, face: face.name, role: r })
  return html`<div class="roomsel advface">
    <div class="row advfacehead">
      <b>${t('adv_s_' + f.shape)}</b>
      <input class="advlabel" placeholder=${t('adv_label_ph')} value=${label} maxlength="24"
        onInput=${e => setLabel(e.target.value)} onBlur=${() => label !== (f.label || '') && send({ op: 'feature_label', id: f.id, label })} />
      <button class="btn small danger" onClick=${remove}>${t('adv_remove')}</button>
    </div>
    ${f.faces.length > 1 && html`<${Seg} small value=${face.name} onChange=${setFace} options=${f.faces.map(x => [x.name, t('adv_f_' + x.name)])} />`}
    <div class="row advlight">
      <span>${t('adv_light')}</span>
      <${Switch} on=${face.role !== 'black'} onChange=${on => role(on ? 'continue' : 'black')} />
      <button class="btn small link" onClick=${() => setMore(!more)}>${t('adv_more')} ${more ? '▴' : '▾'}</button>
    </div>
    ${more && html`<div class="seg small">${['continue', 'black', ...MORE_ROLES].map(r => html`<button class=${face.role === r ? 'on' : ''}
      title=${r === 'black' ? t('adv_r_black_hint') : ''} onClick=${() => role(r)}>${t('adv_r_' + r)}</button>`)}</div>`}
    <div class="row advpoints">
      <span title=${t('adv_points_hint')}>${t('adv_points')}</span>
      <${Seg} small value=${String(face.n)} onChange=${v => send({ op: 'face_grid', id: f.id, face: face.name, n: v })}
        options=${DENSITIES.map(([n, pts]) => [String(n), String(pts)])} />
      ${f.shape === 'surface' && html`<label class="advoval"><input type="checkbox" checked=${f.oval}
        onChange=${e => send({ op: 'feature_oval', id: f.id, on: e.target.checked ? '1' : '0' })} /> ${t('adv_oval')}</label>`}
    </div>
  </div>`
}

/** The whole picture's 4 corners on the panel (pin order TL, TR, BL, BR). */
function AdvTune({ adv, p, send }) {
  const ref = useRef(null)
  const [drag, setDrag] = useState(null) // { i, pt }
  const calib = adv.calibs.find(c => c.unit_id === p.unit_id)
  const tuned = !!calib?.tuned
  const pin = calib?.pins.find(x => x.face === '*')
  const c0 = defaultCorners(p.rotation)
  const all = pin ? pin.pts : [c0[0], c0[1], c0[3], c0[2]]
  const n = pin ? pin.cols : 1
  const corners = [all[0], all[n], all[all.length - 1 - n], all[all.length - 1]]
  const pts = corners.map((q, i) => drag?.i === i ? drag.pt : q)
  // The board shows the panel (16:9) with a margin: corners may go a little outside it.
  const M = 0.12
  const toPanel = e => { const r = ref.current.getBoundingClientRect(); return [((e.clientX - r.left) / r.width) * (1 + 2 * M) - M, ((e.clientY - r.top) / r.height) * (1 + 2 * M) - M] }
  const S = q => [((q[0] + M) / (1 + 2 * M)), ((q[1] + M) / (1 + 2 * M))]
  const down = (e, i) => { e.preventDefault(); e.currentTarget.setPointerCapture(e.pointerId); setDrag({ i, pt: pts[i] }) }
  const op = d => ({ op: 'corner', unit: p.unit_id, index: d.i, x: d.pt[0].toFixed(4), y: d.pt[1].toFixed(4) })
  const move = e => {
    if (!drag) return
    const next = { ...drag, pt: toPanel(e).map(v => Math.max(-0.5, Math.min(1.5, v))) }
    setDrag(next); send(op(next))
  }
  const up = () => { if (drag) send(op(drag)); setDrag(null) }
  const outline = [pts[0], pts[1], pts[3], pts[2]]

  return html`<div>
    <div class="row advtunebar">
      <${AlignBadge} a=${p.alignment} />
      <button class="btn small" disabled=${!pin} onClick=${() => send({ op: 'corners_reset', unit: p.unit_id })}>${t('adv_reset_shape')}</button>
      ${calib && html`<button class="btn small" onClick=${() => send({ op: 'tune', unit: p.unit_id, on: tuned ? '0' : '1' })}>${t(tuned ? 'adv_tune_off' : 'adv_tune_on')}</button>`}
    </div>
    ${p.alignment === 'stale' && html`<div class="roomsel advstale"><span class="muted">${t('adv_stale_hint')}</span>
      <button class="btn small primary" onClick=${() => send({ op: 'accept', unit: p.unit_id })}>${t('adv_accept')}</button></div>`}
    <div class="advpanel" ref=${ref} style=${`--c:${accentVar((p.number ?? 1) - 1)}`} onPointerMove=${move} onPointerUp=${up} onPointerCancel=${() => setDrag(null)}>
      <svg viewBox="0 0 1000 1000" preserveAspectRatio="none">
        <rect class="pnl" x=${S([0, 0])[0] * 1000} y=${S([0, 0])[1] * 1000} width=${(S([1, 1])[0] - S([0, 0])[0]) * 1000} height=${(S([1, 1])[1] - S([0, 0])[1]) * 1000} />
        <polygon class="pinline" points=${poly(outline.map(S))} />
      </svg>
      ${pts.map((q, i) => { const s = S(q); return html`<i class=${'pt' + (drag?.i === i ? ' on' : '')} style=${`left:${s[0] * 100}%;top:${s[1] * 100}%`}
        onPointerDown=${e => down(e, i)} />` })}
    </div>
    <div class="muted small">${t('adv_tune_hint')}</div>
  </div>`
}

// ---- Kinect lab (plan kinect-lab v1, D6) -----------------------------------------------------------
// One card per projector with a Kinect. Frames come from /api/kinect/frame.jpg (relayed for other
// members), fetched with the session header, one at a time, paused while the page is hidden; the
// probe closes the Kinect ~15 s after the last frame. State and settings arrive as `kinect` events.

const sleep = ms => new Promise(r => setTimeout(r, ms))
const kinectShown = k => !!k?.present
const KSTATUS_PILL = { streaming: 'on', blocked: 'alert', error: 'alert', no_probe: 'warn', disabled: 'warn' }

/** The live view: depth or IR JPEGs at [fps]; errors show in place of the picture and retry. */
function KinectView({ unit, kind, fps, overlay }) {
  const [src, setSrc] = useState('')
  const [err, setErr] = useState('')
  useEffect(() => {
    let stop = false, last = ''
    ;(async () => {
      while (!stop) {
        if (document.hidden) { await sleep(1000); continue }
        const t0 = performance.now()
        try {
          const r = await fetch(on(unit, '/api/kinect/frame.jpg') + '?' + q({ kind, w: 320, q: 70, overlay: overlay ? 1 : 0 }),
            { headers: session ? { Authorization: 'Bearer ' + session } : {} })
          if (r.status === 401) { onUnauthorized(); return }
          if (!r.ok) { const j = await r.json().catch(() => null); setErr(j?.error || `${r.status}`); await sleep(2500); continue }
          const u = URL.createObjectURL(await r.blob())
          if (stop) { URL.revokeObjectURL(u); break }
          setSrc(u); setErr('')
          if (last) URL.revokeObjectURL(last)
          last = u
        } catch (e) { setErr(e.message); await sleep(2500); continue }
        await sleep(Math.max(60, 1000 / fps - (performance.now() - t0)))
      }
    })()
    return () => { stop = true; if (last) URL.revokeObjectURL(last); setSrc('') }
  }, [unit, kind, fps, overlay])
  return html`<div class="kview">
    ${src ? html`<img src=${src} alt=${kind} />` : html`<div class="kwait">${err || t('kinect_waiting')}</div>`}
    ${src && html`<span class="kbadge"><i />${t('kinect_live')}</span>`}
    ${src && err && html`<div class="kerr">${err}</div>`}
  </div>`
}

/** Polls a JSON endpoint every [ms] while the page is visible (null on errors). */
function usePoll(url, ms, enabled = true) {
  const [v, setV] = useState(null)
  useEffect(() => {
    if (!enabled) { setV(null); return }
    let stop = false
    ;(async () => {
      while (!stop) {
        if (!document.hidden) { const r = await api(url).catch(() => null); if (!stop) setV(r) }
        await sleep(ms)
      }
    })()
    return () => { stop = true }
  }, [url, ms, enabled])
  return v
}

const wallName = w => has('wall_' + w) ? t('wall_' + w) : w

function KinectPeople({ unit, posture, walls }) {
  const p = usePoll(on(unit, '/api/kinect/people'), 1000)
  const room = usePoll(on(unit, '/api/kinect/room'), 1000, walls)
  const list = p?.list || []
  const near = id => room?.people?.find(r => r.id === id)
  return html`<div class="kpeople">
    <div class="kbig">${p ? p.count : '–'}<small>${t('kinect_people')}</small></div>
    ${list.length > 0 && html`<table class="ktable"><tbody>${list.map(x => { const r = walls && near(x.id); return html`<tr>
      <td>#${x.id}</td><td>${t('kinect_distance')} ${fmt(x.dist, 2)} m</td>
      <td>${x.head_h != null ? `${t('kinect_height')} ${fmt(x.head_h, 2)} m` : `${fmt(x.top - x.bottom, 2)} m`}</td>
      ${posture && html`<td>${t('posture_' + (x.posture || 'unknown'))}</td>`}
      ${walls && html`<td>${r ? `${wallName(r.nearest)} ${fmt(r.nearest_m, 2)} m` : t('kinect_unplaced')}</td>`}</tr>` })}</tbody></table>`}
  </div>`
}

/** Microphones (plan kinect-microphone K1/K2): 4 mic levels, beam level, direction. Levels only, no audio. */
function KinectMic({ unit, run, toast }) {
  const [open, setOpen] = useState(false)
  const a = usePoll(on(unit, '/api/kinect/audio'), 500)
  const live = !!a?.streaming
  useEffect(() => { if (a) setOpen(live) }, [live])
  const toggle = v => run(async () => {
    try {
      const r = await post(on(unit, v ? '/api/kinect/audio/open' : '/api/kinect/audio/close'))
      if (r?.error) throw new Error(r.error)
      if (v && !r?.streaming) throw new Error(r?.result || 'audio')
      setOpen(v)
    } catch (e) { toast(e.message, true); throw e }
  })
  const bar = db => Math.max(0, Math.min(100, (db + 90) * 100 / 90))
  const dir = a?.direction_deg
  return html`
    <div class="kexp"><${Switch} on=${open} label=${t('kinect_mic')} onChange=${toggle} />
      <div><div>${t('kinect_mic')}</div><div class="muted small">${a && !a.firmware_file && !live ? t('kinect_mic_nofw') : t('kinect_mic_hint')}</div></div></div>
    ${live && html`<div class="kmic">
      ${a.mics_dbfs.map((db, i) => html`<div class="kmicrow"><span class="muted small">${i + 1}</span>
        <div class="kmicbar"><i style=${`width:${bar(db)}%`} /></div><span class="small">${fmt(db)} dB</span></div>`)}
      <div class="muted small">${a.rate_hz} Hz · peak ${fmt(a.peak_dbfs)} dBFS · ${t('kinect_mic_dir')}
        ${dir != null ? `${dir < 0 ? '◀' : '▶'} ${fmt(Math.abs(dir))}°` : '–'}</div>
    </div>`}
    ${live && html`<${KinectHear} unit=${unit} />`}`
}

/**
 * What the mics hear (plan kinect-sound 1.4): claps, voices and (optionally) other sounds with their
 * direction, from /api/kinect/audio/events. A fan seen from above with the Kinect at the bottom: the
 * last few seconds as fading dots, plus a short list (a voice = one row from start to end). Grey =
 * flagged `source` (a busy direction: probably a TV/music speaker). Only events, never audio.
 */
const HEAR_FADE_MS = 6000
const median = a => { if (!a.length) return null; const s = [...a].sort((x, y) => x - y); return s[s.length >> 1] }
const azText = az => az == null ? '–' : `${az < 0 ? '◀' : '▶'} ${fmt(Math.abs(az))}°`

function KinectHear({ unit }) {
  const [view, setView] = useState({ items: [], dots: [], front: null })
  const [others, setOthers] = useState(false)
  useEffect(() => {
    let stop = false, since = 0, cur = null
    let items = [], dots = []
    ;(async () => {
      while (!stop) {
        if (!document.hidden) {
          const r = await api(on(unit, '/api/kinect/audio/events') + '?since=' + since).catch(() => null)
          if (stop) break
          if (r && Array.isArray(r.events)) {
            if (r.last_seq != null && r.last_seq < since) { since = 0; cur = null; continue } // agent restarted
            const now = Date.now()
            for (const e of r.events) {
              const ev = { ...e, at: now - (e.age_ms || 0) }
              const az = e.no_dir ? null : e.az_deg ?? null
              if (e.kind === 'voice_start' || (e.kind === 'voice' && !cur)) {
                cur = { kind: 'voice', at: ev.at, az: [], n: 0, src: 0, live: true }
                items = [cur, ...items]
              }
              if (e.kind === 'voice') {
                cur.n++
                if (e.source) cur.src++
                if (az != null) cur.az.push(az)
                dots.push({ ...ev, az })
              } else if (e.kind === 'voice_end') {
                if (cur) { cur.live = false; cur.end = ev.at; cur = null }
              } else if (e.kind === 'clap' || e.kind === 'onset') {
                items = [{ ...ev, az }, ...items]
                dots.push({ ...ev, az })
              }
            }
            since = r.seq ?? since
            items = items.slice(0, 40)
            dots = dots.filter(d => now - d.at < HEAR_FADE_MS)
            setView({ items: [...items], dots: [...dots], front: r.front || null, now })
          }
        }
        await sleep(400)
      }
    })()
    return () => { stop = true }
  }, [unit])

  const { items, dots, front, now = Date.now() } = view
  const shown = items.filter(i => others || i.kind !== 'onset').slice(0, 12)
  // fan: Kinect at (0,0), az 0 straight ahead (up), negative az to the left like the arrow above
  const P = (az, r) => [r * Math.sin(az * Math.PI / 180), -r * Math.cos(az * Math.PI / 180)]
  const R = { clap: 88, voice: 62, onset: 38 }
  const c = front?.counts || {}
  return html`
    <div class="ksec">${t('kinect_hear')}</div>
    <div class="muted small">${t('kinect_hear_hint')}</div>
    <div class="khear">
      <svg class="khearfan" viewBox="-108 -104 216 112" aria-hidden="true">
        <path class="kfan" d="M0 0 L-100 0 A100 100 0 0 1 100 0 Z" />
        ${[-45, 0, 45].map(a => { const [x, y] = P(a, 100); return html`<line class="kfanline" x1="0" y1="0" x2=${x} y2=${y} />` })}
        ${[-45, 45].map(a => { const [x, y] = P(a, 104); return html`<text class="kfantxt" x=${x} y=${y} text-anchor="middle">${azText(a)}</text>` })}
        ${dots.filter(d => d.az != null && (others || d.kind !== 'onset')).map(d => {
          const [x, y] = P(d.az, R[d.kind] || 50)
          const op = Math.max(0, 1 - (now - d.at) / HEAR_FADE_MS)
          return html`<circle class=${'kdot k' + d.kind + (d.source ? ' ksrc' : '')} cx=${x} cy=${y}
            r=${d.kind === 'clap' ? 7 : d.kind === 'voice' ? 4 : 3} style=${`opacity:${op.toFixed(2)}`} />`
        })}
        <rect class="kbox" x="-14" y="-5" width="28" height="9" rx="3" />
      </svg>
      <div class="khearside">
        <div class=${'pill' + (front?.voice ? ' on' : '')}>${front?.voice ? t('kinect_hear_speaking') : t('kinect_hear_quiet')}</div>
        ${front?.level_db != null && front?.floor_db != null && html`<div class="muted small">
          ${t('kinect_hear_level', fmt(front.level_db - front.floor_db))}</div>`}
        <div class="muted small">${t('kinect_hear_counts', c.clap ?? 0, c.voice_start ?? 0)}</div>
        <div class="kexp"><${Switch} on=${others} label=${t('kinect_hear_others')} onChange=${setOthers} />
          <div class="small">${t('kinect_hear_others')}</div></div>
      </div>
    </div>
    <div class="kheartab">
      ${shown.length === 0 && html`<div class="muted small">${t('kinect_hear_none')}</div>`}
      ${shown.map(i => {
        const ago = Math.max(0, Math.round((now - i.at) / 1000))
        if (i.kind === 'voice') {
          const src = i.n > 0 && i.src * 2 > i.n
          const dur = ((i.live ? now : i.end) - i.at) / 1000
          return html`<div class=${'kheardrow' + (src ? ' ksrc' : '')}>
            <span class="kvoice">${t('kinect_hear_voice')}</span><span>${azText(median(i.az))}</span>
            <span class="muted small">${i.live ? t('kinect_hear_now') : fmt(dur, 1) + ' s'}${src ? ' · ' + t('kinect_hear_speaker') : ''}</span>
            <span class="muted small">${t('kinect_hear_ago', ago)}</span></div>`
        }
        return html`<div class=${'kheardrow' + (i.source ? ' ksrc' : '')}>
          <span class=${i.kind === 'clap' ? 'kclap' : 'muted'}>${t(i.kind === 'clap' ? 'kinect_hear_clap' : 'kinect_hear_onset')}</span>
          <span>${azText(i.az)}</span>
          <span class="muted small">${fmt(i.peak_dbfs)} dBFS · ${fmt(i.score, 2)}${i.source ? ' · ' + t('kinect_hear_speaker') : ''}</span>
          <span class="muted small">${t('kinect_hear_ago', ago)}</span></div>`
      })}
    </div>`
}

/** Kinect -> projector calibration: automatic (projected stripes), or dots + a hand on each (fallback). */
function KinectCalib({ unit, run, toast }) {
  const c = usePoll(on(unit, '/api/kinect/calibrate'), 1000)
  const ses = c?.session
  const active = ses && ses.phase !== 'done' && ses.phase !== 'failed'
  const call = (arg, okMsg) => run(async () => {
    try { const r = await post(on(unit, '/api/kinect/calibrate') + arg); if (r?.error) throw new Error(r.error); if (okMsg) toast(okMsg) }
    catch (e) { toast(e.message, true); throw e }
  })
  const mdl = c?.model
  return html`
    <div class="ksec">${t('kinect_calib')}</div>
    <div class="muted small">${t('kinect_calib_hint')}</div>
    <div class="muted small">${mdl ? t('kinect_calib_ok', fmt(mdl.error_pct, 1), fmt(mdl.points))
      + (mdl.projector_m ? ` · ${t('kinect_calib_proj')} ${fmt(mdl.projector_m, 2)} m` : mdl.kind === 'kinect_beside_projector' ? ` · ${t('kinect_calib_beside')}` : '')
      : t('kinect_calib_none')}</div>
    ${mdl && html`<div class=${c.stale ? 'kerr' : 'muted small'}>${t(c.stale ? 'kinect_calib_row_stale' : 'kinect_calib_row_ok')}${c.check?.verdict
      ? ` · ${t('kinect_calib_last_check')}: ${c.check.verdict}${c.check.median_pct != null ? ` (${fmt(c.check.median_pct, 1)} %, ${c.check.spots})` : ''}` : ''}</div>`}
    ${active && html`<div class="small">${t('kinect_calib_phase_' + ses.phase)}${ses.progress ? ` · ${Math.round(ses.progress * 100)} %` : ''}${ses.signal != null ? ` · ${t('kinect_calib_signal')} ${fmt(ses.signal, 0)}` : ''}</div>`}
    ${ses?.phase === 'failed' && ses.error && html`<div class="kerr">${ses.error}</div>`}
    ${ses?.phase === 'done' && ses.error_cm != null && html`<div class="muted small">${t('kinect_calib_auto_ok', fmt(ses.error_cm, 1))}</div>`}
    ${ses?.phase === 'done' && ses.note && html`<div class="muted small">${ses.note}</div>`}
    <div class="row">
      ${active ? html`<button class="btn small" onClick=${() => call('?cancel=1')}>${t('kinect_calib_cancel')}</button>`
        : html`<button class="btn small" onClick=${() => call('', t('kinect_calib_started'))}>${t('kinect_calib_start')}</button>`}
      ${mdl && !active && html`<button class="btn small" onClick=${() => call('?clear=1')}>${t('kinect_calib_clear')}</button>`}
    </div>`
}

/** D4 placement: wall, position along it, yaw, mirror (cluster keys kinect.<unit>). */
function KinectPlace({ unit, k, run, toast }) {
  const sp = k.spot
  const place = args => run(async () => {
    try { const r = await post(on(unit, '/api/kinect/place') + '?' + q(args)); if (r?.error) throw new Error(r.error) }
    catch (e) { toast(e.message, true); throw e }
  })
  return html`
    <div class="ksec">${t('kinect_place')}</div>
    <div class="muted small">${t('kinect_place_hint')}</div>
    <${Seg} small value=${sp?.wall || ''} onChange=${w => place({ wall: w })}
      options=${['left', 'front', 'right', 'back'].map(w => [w, wallName(w)])} />
    ${sp ? html`
      <label class="pqrow"><span>${t('kinect_along')} %</span>
        <${Slider} value=${Math.round(sp.pos * 100)} min=${0} max=${100} onSave=${v => place({ pos: v / 100 })} /></label>
      <label class="pqrow"><span>${t('kinect_yaw')} °</span>
        <${Slider} value=${Math.round(sp.yaw)} min=${-90} max=${90} onSave=${v => place({ yaw: v })} /></label>
      <div class="kexp"><${Switch} on=${!!sp.mirror} label=${t('kinect_mirror')} onChange=${v => place({ mirror: v ? 1 : 0 })} />
        <div>${t('kinect_mirror')}</div></div>`
      : html`<div class="muted small">${t('kinect_unplaced')}</div>`}`
}

function KinectCard({ unit, k, wall, toast }) {
  const [kind, setKind] = useState('depth')
  const [fps, setFps] = useState(2)
  const [overlay, setOverlay] = useState(true)
  const [st, run] = useSave()
  const name = wall?.name || unit
  const s = k.settings || {}
  const people = !!s.kinect_exp_people || !!s.kinect_exp_posture
  const blocked = k.status === 'blocked'
  const usable = !blocked && k.enabled && k.status !== 'no_service' && k.status !== 'no_probe'
  const set = args => run(async () => {
    const r = await api(on(unit, '/api/settings'), { method: 'POST', body: args })
    if (r?.error) { toast(r.error, true); throw new Error(r.error) }
  })
  const act = (path, okMsg) => run(async () => {
    try { const r = await post(on(unit, path)); if (r?.error) throw new Error(r.error); toast(okMsg || (r?.mount_h_m ? `${t('kinect_mount_h')}: ${r.mount_h_m} m` : t('web_done'))) }
    catch (e) { toast(e.message, true); throw e }
  })
  const m = k.mount
  const pill = KSTATUS_PILL[k.status] || ''
  return html`<div class="card kcard wide" style=${`--accent:${accentVar(wall?.wall ?? 0)}`}>
    <div class="khead">
      <span class="wbnum">${(wall?.wall ?? 0) + 1}</span>
      <div class="kname"><div>${name}</div><div class="muted small">Kinect ${k.model || ''}${k.audio_fw ? ' · audio ' + k.audio_fw : ''}</div></div>
      <span class=${'pill ' + pill}>${has('kinect_st_' + k.status) ? t('kinect_st_' + k.status) : k.status}</span>
      <${SaveMark} state=${st} />
      <${Switch} on=${!!k.enabled} label=${t('cs_kinect_enabled')} onChange=${v => set({ kinect_enabled: v ? 'true' : 'false' })} />
    </div>

    ${blocked && html`<div class="kblock">
      <b>${t('kinect_blocked_title')}</b>
      <p>${t('kinect_blocked_text')}</p>
      <pre>adb shell setprop persist.sys.usb0device 0</pre>
      <p class="muted small">${t('kinect_blocked_cost')}</p>
    </div>`}
    ${k.error && !blocked && html`<div class="kerr">${k.error}</div>`}
    ${k.manual && html`<div class="row"><span class="muted small">kinect_test.sh / manual session</span>
      <button class="btn small" onClick=${() => act('/api/kinect/release')}>release</button></div>`}

    ${usable && html`<div class="kbody">
      <div class="kleft">
        <div class="row">
          <${Seg} small value=${kind} onChange=${setKind} options=${[['depth', t('kinect_view_depth')], ['ir', t('kinect_view_ir')], ['rgb', t('kinect_view_rgb')], ['off', t('kinect_view_off')]]} />
          <${Seg} small value=${fps} onChange=${setFps} options=${[[1, '1'], [2, '2'], [5, '5']]} />
          <span class="muted small">fps</span>
          ${people && html`<label class="row small"><${Switch} on=${overlay} label=${t('kinect_overlay')} onChange=${setOverlay} />${t('kinect_overlay')}</label>`}
        </div>
        ${kind !== 'off' ? html`<${KinectView} unit=${unit} kind=${kind} fps=${fps} overlay=${overlay && people} />`
          : html`<div class="kview"><div class="kwait">${t('kinect_view_off')}</div></div>`}
      </div>

      <div class="kright">
        <div class="ksec">${t('kinect_health')}</div>
        <div class="kstats">
          <div><span class="k">depth</span><span class="v">${fmt(k.depth_fps, 1)}<small>fps</small></span></div>
          ${k.video && k.video !== 'none' ? html`<div><span class="k">${k.video === 'ir' ? t('kinect_view_ir') : k.video === 'rgb' ? t('kinect_view_rgb') : k.video}</span><span class="v">${fmt(k.video_fps, 1)}<small>fps</small></span></div>`
            : html`<div><span class="k">${t('kinect_people')}</span><span class="v">${k.people ? fmt(k.people.count) : '–'}</span></div>`}
          <div><span class="k">CPU</span><span class="v">${fmt(k.cpu_pct)}<small>%</small></span></div>
          <div><span class="k">°C</span><span class="v">${fmt(k.cpu_c)}</span></div>
        </div>
        <div class="muted small">USB ${k.usb_role || '?'}${k.reopens ? ` · reopened ${fmt(k.reopens)}×` : ''} · ${t('kinect_coverage')} ${k.coverage ? k.coverage.valid_pct + ' %' : '–'}</div>

        <div class="ksec">${t('kinect_mount')}</div>
        <label class="pqrow"><span>${t('cs_kinect_tilt')}</span>
          <${Slider} value=${s.kinect_tilt ?? 0} min=${-27} max=${27} onSave=${v => set({ kinect_tilt: v })} /></label>
        <div class="muted small">${t('kinect_pitch')} ${m ? fmt(m.pitch_deg, 1) + '°' : '–'} · ${t('kinect_roll')} ${m ? fmt(m.roll_deg, 1) + '°' : '–'}
          · ${t('kinect_mount_h')} ${k.people?.mount_h_m > 0.5 ? fmt(k.people.mount_h_m, 2) + ' m' : '–'}</div>
        <div class="muted small">${t('kinect_bg_' + (k.people?.background || 'none'))} · ${t('kinect_learn_hint')}</div>
        <div class="row">
          <button class="btn small" title=${t('kinect_learn_hint')} onClick=${() => act('/api/kinect/learn', t('kinect_learn_hint'))}>${t('kinect_learn')}</button>
          <button class="btn small" onClick=${() => act('/api/kinect/forget')}>${t('kinect_forget')}</button>
          <button class="btn small" onClick=${() => act('/api/kinect/floor')}>${t('kinect_floor')}</button>
        </div>

        <div class="ksec">${t('kinect_lab')}</div>
        ${[['kinect_exp_people', 'note_kinect_exp_people'], ['kinect_exp_posture', 'note_kinect_exp_posture'],
          ['kinect_exp_walls', 'note_kinect_exp_walls']].map(([key, note]) => html`
          <div class="kexp"><${Switch} on=${!!s[key]} label=${t('cs_' + key)} onChange=${v => set({ [key]: v ? 'true' : 'false' })} />
            <div><div>${t('cs_' + key)}</div><div class="muted small">${t(note)}</div></div></div>`)}
        ${people && html`
          <${KinectPeople} unit=${unit} posture=${!!s.kinect_exp_posture} walls=${!!s.kinect_exp_walls} />`}
        ${s.kinect_exp_walls && k.near && Object.keys(k.near).length > 0 && html`<div class="muted small">${t('kinect_near')}:
          ${Object.entries(k.near).map(([w, n]) => `${wallName(w)} ${n}`).join(' · ')}</div>`}
        <div class="ksec">${t('kinect_fx')}</div>
        <label class="pqrow"><span>${t('cs_kinect_interactive')}</span>
          <${Seg} small value=${s.kinect_interactive || 'off'} options=${['off', 'costumes', 'mirror', 'fire', 'snow', 'jump', 'area', 'debug'].map(o => [o, t('kinect_interactive_' + o)])}
            onChange=${v => set({ kinect_interactive: v })} /></label>
        <div class="muted small">${t('note_kinect_interactive')}</div>
        ${(s.kinect_interactive === 'debug' || s.kinect_interactive === 'area') && html`<div class="muted small">${t('kinect_lab_legend')}</div>`}
        <${KinectCalib} unit=${unit} run=${run} toast=${toast} />
        ${[['kinect_costume_all', 'note_kinect_costume_all'], ['kinect_gestures', 'note_kinect_gestures'],
          ['kinect_presence', 'note_kinect_presence'], ['kinect_calib_check', 'note_kinect_calib_check']].map(([key, note]) => html`
          <div class="kexp"><${Switch} on=${s[key] === true || s[key] === 'true'} label=${t('cs_' + key)} onChange=${v => set({ [key]: v ? 'true' : 'false' })} />
            <div><div>${t('cs_' + key)}</div><div class="muted small">${t(note)}</div></div></div>`)}
        ${k.presence && html`<div class="muted small">${t('cs_kinect_presence')}: ${k.presence.present ? t('kinect_present') + ' (' + fmt(k.presence.count) + ')' : t('kinect_absent')}</div>`}
        <${KinectMic} unit=${unit} run=${run} toast=${toast} />

        <${KinectPlace} unit=${unit} k=${k} run=${run} toast=${toast} />
      </div>
    </div>`}
  </div>`
}

// ---- Merged view (D6, plan 6.1): the room from above, people from every placed Kinect ----------------
// Floor frame as in core/kinect/KinectPlace.kt: front wall y = 0 (drawn at the top), x from the left
// wall to the right wall, metres. Driven by small JSON polls (/api/kinect/room per unit), no images.

const KIN = { front: [0, 1], back: [0, -1], left: [1, 0], right: [-1, 0] }
function onWall(R, wall, pos) {
  return wall === 'front' ? [pos * R.w, 0] : wall === 'right' ? [R.w, pos * R.d]
    : wall === 'back' ? [R.w - pos * R.w, R.d] : [0, R.d - pos * R.d]
}
function facing(sp) {
  const n = KIN[sp.wall], r = [-n[1], n[0]], a = sp.yaw * Math.PI / 180
  return [n[0] * Math.cos(a) + r[0] * Math.sin(a), n[1] * Math.cos(a) + r[1] * Math.sin(a)]
}
function mergePts(pts) {
  const g = []
  for (const p of pts) {
    const h = g.find(x => x.some(o => Math.hypot(o.x - p.x, o.y - p.y) < 0.4))
    h ? h.push(p) : g.push([p])
  }
  return g.map(x => ({ x: x.reduce((s, o) => s + o.x, 0) / x.length, y: x.reduce((s, o) => s + o.y, 0) / x.length, n: x.length,
    units: [...new Set(x.map(o => o.unit))], o: x[0] }))
}

function RoomPoll({ unit, onData }) {
  const r = usePoll(on(unit, '/api/kinect/room'), 1000)
  useEffect(() => { onData(unit, r) }, [r])
  return null
}

function KinectMerged({ units, kinects, walls, toast }) {
  const R = units.map(u => kinects[u]?.room).find(Boolean) || { w: 4, d: 4 }
  const [data, setData] = useState({})
  const onData = useCallback((u, r) => setData(d => ({ ...d, [u]: r })), [])
  const placed = units.filter(u => kinects[u]?.spot)
  const live = placed.filter(u => kinects[u]?.experiments?.includes?.('people') || kinects[u]?.settings?.kinect_exp_people || kinects[u]?.settings?.kinect_exp_walls)
  const pts = live.flatMap(u => (data[u]?.people || []).map(p => ({ ...p, unit: u })))
  const merged = mergePts(pts)
  const [st, run] = useSave()
  const setRoom = args => run(async () => {
    const u = units[0]
    try { const r = await post(on(u, '/api/kinect/place') + '?' + q(args)); if (r?.error) throw new Error(r.error) }
    catch (e) { toast(e.message, true); throw e }
  })
  const M = 0.4, S = 100
  const vb = `${-M * S} ${-M * S} ${(R.w + 2 * M) * S} ${(R.d + 2 * M) * S}`
  const color = u => accentVar(walls.find(w => w.unit_id === u)?.wall ?? 0)
  const roomDoc = usePoll('/api/room', 15000)
  const projOn = w => (roomDoc?.projectors || []).filter(x => x.surface === w)
    .map(x => (walls.find(y => y.unit_id === x.unit_id)?.wall ?? 0) + 1)
  const labels = { front: [R.w / 2, -0.15], back: [R.w / 2, R.d + 0.28], left: [-0.28, R.d / 2], right: [R.w + 0.28, R.d / 2] }
  return html`<div class="card wide kmerged">
    <div class="khead"><div class="kname"><div>${t('kinect_merged')}</div><div class="muted small">${t('kinect_merged_hint')}</div></div>
      <${SaveMark} state=${st} /></div>
    ${live.map(u => html`<${RoomPoll} key=${u} unit=${u} onData=${onData} />`)}
    <div class="row">
      <label class="pqrow"><span>${t('kinect_room_w')} (m)</span>
        <input type="number" min="1" max="20" step="0.1" value=${R.w} onChange=${e => setRoom({ room_w: e.target.value })} /></label>
      <label class="pqrow"><span>${t('kinect_room_d')} (m)</span>
        <input type="number" min="1" max="20" step="0.1" value=${R.d} onChange=${e => setRoom({ room_d: e.target.value })} /></label>
    </div>
    <svg class="kmap" viewBox=${vb}>
      <rect class="floor" x="0" y="0" width=${R.w * S} height=${R.d * S} />
      ${Object.entries(labels).map(([w, [x, y]]) => html`<text class="wl" x=${x * S} y=${y * S} text-anchor="middle"
        transform=${w === 'left' || w === 'right' ? `rotate(-90 ${x * S} ${y * S})` : ''}>${wallName(w)}${projOn(w).length ? ' · ' + projOn(w).join(', ') : ''}</text>`)}
      ${placed.map(u => { const sp = kinects[u].spot, o = onWall(R, sp.wall, sp.pos), f = facing(sp)
        const h = 28.5 * Math.PI / 180, L = 4.0
        const rot = (v, a) => [v[0] * Math.cos(a) - v[1] * Math.sin(a), v[0] * Math.sin(a) + v[1] * Math.cos(a)]
        const a1 = rot(f, h), a2 = rot(f, -h)
        return html`<g style=${`--c:${color(u)}`}>
          <polygon class="cone" points=${`${o[0] * S},${o[1] * S} ${(o[0] + a1[0] * L) * S},${(o[1] + a1[1] * L) * S} ${(o[0] + a2[0] * L) * S},${(o[1] + a2[1] * L) * S}`} />
          <rect class="kin" x=${o[0] * S - 12} y=${o[1] * S - 12} width="24" height="24" rx="5" />
          <text class="kn" x=${o[0] * S} y=${o[1] * S + 5} text-anchor="middle">${(walls.find(w => w.unit_id === u)?.wall ?? 0) + 1}</text></g>` })}
      ${merged.map(p => { const near = p.o.nearest, d = p.o.walls?.[near]
        const w = near === 'front' ? [p.x, 0] : near === 'back' ? [p.x, R.d] : near === 'left' ? [0, p.y] : [R.w, p.y]
        return html`<g style=${`--c:${color(p.units[0])}`}>
          ${near && html`<line class="dl" x1=${p.x * S} y1=${p.y * S} x2=${w[0] * S} y2=${w[1] * S} />
            <text class="dt" x=${(p.x + w[0]) / 2 * S + 6} y=${(p.y + w[1]) / 2 * S - 6}>${fmt(d, 2)} m</text>`}
          <circle class=${'pp' + (p.units.length > 1 ? ' both' : '')} cx=${p.x * S} cy=${p.y * S} r="16" />
          ${p.o.posture && html`<text class="dt" x=${p.x * S} y=${p.y * S + 34} text-anchor="middle">${t('posture_' + p.o.posture)}</text>`}</g>` })}
    </svg>
    <div class="muted small">${t('kinect_people')}: ${merged.length}${placed.length < units.length ? ` · ${units.length - placed.length} ${t('kinect_unplaced')}` : ''}</div>
  </div>`
}

function Kinect({ cluster, kinects, toast }) {
  const walls = (cluster?.walls || []).slice().sort((a, b) => (a.wall ?? 99) - (b.wall ?? 99))
  const units = walls.map(w => w.unit_id).filter(u => kinectShown(kinects[u]))
  return html`
    <div class="top"><h1>${t('kinect_title')}</h1></div>
    <p class="muted">${t('kinect_hint')}</p>
    ${units.length === 0 ? html`<p class="muted">${t('kinect_none')}</p>`
      : html`<div class="grid setgrid">
          <${KinectMerged} units=${units} kinects=${kinects} walls=${walls} toast=${toast} />
          ${units.map(u => html`<${KinectCard} key=${u} unit=${u} k=${kinects[u]}
          wall=${walls.find(w => w.unit_id === u)} toast=${toast} />`)}</div>`}`
}

// ---- Photos (photo gallery plan v1 phase 3): Immich server, key, collections ----------------------
// The key is write-only here: the unit answers with a hint (…ab12), never the key. People names
// come live from Immich; the cluster stores only their ids and the collection's own name.

/** Collection names by slot, for the gallery's scene option labels (loaded by App and Photos). */
let COLLS = {}
const loadColls = () => api('/api/immich/collections').then(r => {
  COLLS = Object.fromEntries((r?.collections || []).map(c => [c.slot, c.name])); return r
})
const faceUrl = id => '/api/immich/person.jpg?' + q({ id, token: session })

function Face({ p, on: isOn, onClick, small }) {
  return html`<button class=${'face' + (isOn ? ' on' : '') + (small ? ' small' : '')} onClick=${onClick} title=${p.name} aria-pressed=${!!isOn}>
    <img src=${faceUrl(p.id)} loading="lazy" alt="" /><span>${p.name}</span></button>`
}

function ImmichServerCard({ st, urlDef, reload, toast }) {
  const [urlSt, saveUrl] = useSave()
  const [keySt, saveKey] = useSave()
  const [key, setKey] = useState('')
  const [all, setAll] = useState(true)
  const [tests, setTests] = useState(null)
  const [testing, setTesting] = useState(false)
  const setUrl = v => saveUrl(async () => {
    try { const r = await post('/api/settings', { immich_url: v }); if (r?.error) throw new Error(r.error); reload() }
    catch (e) { toast(e.message, true); throw e }
  })
  const storeKey = clear => saveKey(async () => {
    try {
      const r = await post('/api/immich/key', clear ? { clear: '1', target: all ? 'all' : 'self' } : { key: key.trim(), target: all ? 'all' : 'self' })
      setKey('')
      const bad = Object.entries(r?.units || {}).filter(([, v]) => v !== 'set' && v !== 'cleared')
      toast(bad.length ? bad.map(([u, v]) => `${u}: ${v}`).join(' · ') : t('web_done'), bad.length > 0)
      reload()
    } catch (e) { toast(e.message, true); throw e }
  })
  const test = async () => {
    setTesting(true)
    try { setTests((await post('/api/immich/test'))?.results || []) } catch (e) { toast(e.message, true) } finally { setTesting(false) }
  }
  return html`<${SettingCard} icon="GLOBE" title=${t('photos_server')} hint=${t('photos_url_hint')} state=${urlSt || keySt} wide=${true}>
    <div class="form" style="grid-template-columns:1fr">
      <label class="f">${t('cs_immich_url')}
        <${TextField} value=${urlDef?.value || ''} max=${urlDef?.max || 400} placeholder="http://… https://…" onSave=${setUrl} /></label>
      <label class="f">${t('photos_key')} · ${st?.key_set ? t('photos_key_set', st.key_hint || '') : t('photos_key_none')}
        <div class="row">
          <input class="txt" type="password" autocomplete="off" spellcheck="false" style="flex:1;min-width:200px" value=${key}
            placeholder=${t('photos_key_placeholder')} onInput=${e => setKey(e.target.value)} />
          <button class="btn small primary" disabled=${key.trim().length < 20} onClick=${() => storeKey(false)}>${t('photos_key_save')}</button>
          ${st?.key_set && html`<button class="btn small danger" onClick=${() => storeKey(true)}>${t('photos_key_clear')}</button>`}
        </div></label>
      <div class="row muted" style="font-size:13px">
        <${Switch} on=${all} onChange=${setAll} label=${t('photos_key_all')} />${t('photos_key_all')}</div>
      <div class="muted" style="font-size:12px">${t('photos_key_hint')}</div>
      <div class="row">
        <button class="btn small" disabled=${testing} onClick=${test}>${t('photos_test')}</button>
        ${tests && tests.map(r => html`<span class=${'pill ' + (r.ok && r.key_ok ? 'on' : 'alert')}>${r.url}: ${
          r.ok && r.key_ok ? t('photos_test_ok', r.version || '?', r.ms ?? 0) : r.ok ? t('photos_test_nokey') : (r.error || '?')}</span>`)}
      </div>
    </div>
  </${SettingCard}>`
}

function CollectionEditor({ c, people, onCancel, onSave }) {
  const [name, setName] = useState(c.name || '')
  const [mode, setMode] = useState(c.mode || 'any')
  const [sel, setSel] = useState(c.people || [])
  const [fav, setFav] = useState(!!c.fav)
  const [otd, setOtd] = useState(!!c.otd)
  const [from, setFrom] = useState(c.from ?? '')
  const [to, setTo] = useState(c.to ?? '')
  const [find, setFind] = useState('')
  const [busy, setBusy] = useState(false)
  const toggle = id => setSel(s => s.includes(id) ? s.filter(x => x !== id) : s.length >= 10 ? s : [...s, id])
  const shown = (people || []).filter(p => !find || p.name.toLowerCase().includes(find.toLowerCase()))
  const ok = name.trim() && sel.length > 0
  const save = async () => {
    setBusy(true)
    try {
      await onSave({ slot: c.slot, name: name.trim(), mode, people: sel.join(','), fav: fav ? '1' : '0', otd: otd ? '1' : '0',
        from: String(from || ''), to: String(to || '') })
    } finally { setBusy(false) }
  }
  return html`<div class="card wide coll-edit">
    <div class="form">
      <label class="f">${t('photos_name')}<input class="txt" maxlength="40" value=${name} onInput=${e => setName(e.target.value)} /></label>
      <label class="f">${t('photos_people')}
        <${Seg} value=${mode} onChange=${setMode} options=${[['any', t('photos_mode_any')], ['all', t('photos_mode_all')]]} /></label>
      <label class="f">${t('photos_from')}<input class="txt" type="number" min="1900" max="2100" value=${from} onInput=${e => setFrom(e.target.value)} /></label>
      <label class="f">${t('photos_to')}<input class="txt" type="number" min="1900" max="2100" value=${to} onInput=${e => setTo(e.target.value)} /></label>
    </div>
    <div class="row" style="margin:12px 0">
      <${Switch} on=${fav} onChange=${setFav} label=${t('photos_fav')} /><span>${t('photos_fav')}</span>
      <span style="width:16px" />
      <${Switch} on=${otd} onChange=${setOtd} label=${t('photos_otd')} /><span>${t('photos_otd')}</span>
    </div>
    <div class="muted" style="font-size:13px">${t('photos_people_hint')} (${sel.length}/10)</div>
    ${sel.length > 0 && html`<div class="faces" style="margin:8px 0">${sel.map(id => (people || []).find(p => p.id === id) || { id, name: '?' })
      .map(p => html`<${Face} key=${p.id} p=${p} on=${true} small=${true} onClick=${() => toggle(p.id)} />`)}</div>`}
    <input class="txt" placeholder=${t('photos_search')} value=${find} onInput=${e => setFind(e.target.value)} style="margin:8px 0;max-width:320px" />
    <div class="faces">${shown.map(p => html`<${Face} key=${p.id} p=${p} on=${sel.includes(p.id)} onClick=${() => toggle(p.id)} />`)}</div>
    <div class="row end" style="margin-top:14px">
      <button class="btn small" onClick=${onCancel}>${t('web_cancel')}</button>
      <button class="btn small primary" disabled=${!ok || busy} onClick=${save}>${t('web_save')}</button></div>
  </div>`
}

function CollectionCard({ c, people, onEdit, onDelete, onShow }) {
  const [n, setN] = useState(null)
  useEffect(() => { api('/api/immich/collection?' + q({ slot: c.slot })).then(r => setN(r?.photos ?? null)).catch(() => setN(null)) }, [c])
  const who = c.people.map(id => (people || []).find(p => p.id === id) || { id, name: '?' })
  return html`<div class="card coll">
    <div class="row" style="justify-content:space-between">
      <div><div class="title" style="font-size:18px">${c.name}</div>
        <div class="muted" style="font-size:13px">${[c.people.length > 1 ? t(c.mode === 'all' ? 'photos_mode_all' : 'photos_mode_any') : null,
          c.fav ? t('photos_fav') : null, c.otd ? t('photos_otd') : null, c.from || c.to ? `${c.from || '…'}–${c.to || '…'}` : null,
          n != null ? t('photos_count', n) : null].filter(Boolean).join(' · ')}</div></div>
      <${Icon} name="FRAME" size=${30} /></div>
    <div class="faces" style="margin:10px 0">${who.map(p => html`<${Face} key=${p.id} p=${p} small=${true} onClick=${onEdit} />`)}</div>
    <div class="row"><button class="btn small primary" onClick=${onShow}>${t('photos_show')}</button>
      <button class="btn small" onClick=${onEdit}>${t('web_edit')}</button>
      <button class="btn small danger" onClick=${onDelete}>${t('web_delete')}</button></div>
  </div>`
}

function Photos({ toast }) {
  const [st, setSt] = useState(null)
  const [urlDef, setUrlDef] = useState(null)
  const [people, setPeople] = useState(null)
  const [book, setBook] = useState(null)
  const [editing, setEditing] = useState(null)
  const [exSt, saveEx] = useSave()
  const load = useCallback(async () => {
    const [s, defs] = await Promise.all([api('/api/immich').catch(() => null), api('/api/settings').catch(() => null)])
    setSt(s); setUrlDef((defs?.settings || []).find(d => d.key === 'immich_url') || null)
    loadColls().then(setBook).catch(() => {})
    if (s?.configured && s?.key_set) {
      api('/api/immich/people').then(r => setPeople((r?.people || []).filter(p => p.name).sort((a, b) => a.name.localeCompare(b.name))))
        .catch(e => { setPeople(null); toast(e.message, true) })
    }
  }, [])
  useEffect(() => { load() }, [])
  const ready = st?.configured && st?.key_set
  const colls = book?.collections || []
  const freeSlot = (book?.slots || ['c1', 'c2', 'c3', 'c4', 'c5', 'c6', 'c7', 'c8']).find(s => !colls.some(c => c.slot === s))
  const saveColl = async body => {
    try { const r = await post('/api/immich/collections', body); COLLS = Object.fromEntries((r?.collections || []).map(c => [c.slot, c.name])); setBook(r); setEditing(null); toast(t('web_done')) }
    catch (e) { toast(e.message, true) }
  }
  const del = async c => {
    if (!confirm(t('photos_delete_confirm', c.name))) return
    await saveColl({ slot: c.slot, delete: '1' })
  }
  const show = async c => {
    const r = await post('/api/actions/run?' + q({ id: 'scene.gallery', target: 'all', collection: c.slot })).catch(e => ({ ok: false, error: e.message }))
    toast(`${c.name}: ${summarize(r)}`, !r?.ok)
  }
  const ex = book?.exclude_people || []
  const toggleEx = id => saveEx(async () => {
    const next = ex.includes(id) ? ex.filter(x => x !== id) : [...ex, id]
    try { const r = await post('/api/immich/collections', { exclude_people: next.join(',') }); setBook(r) } catch (e) { toast(e.message, true); throw e }
  })
  return html`
    <div class="top"><h1>${t('photos_title')}</h1></div>
    <p class="muted">${t('photos_hint')}</p>
    <div class="grid setgrid"><${ImmichServerCard} st=${st} urlDef=${urlDef} reload=${load} toast=${toast} /></div>

    <${Sec} icon="FRAME" title=${t('photos_collections')} sub=${t('photos_collections_hint')} />
    ${!ready ? html`<p class="muted">${t('photos_not_ready')}</p>` : html`
      <div class="grid setgrid">
        ${editing && html`<${CollectionEditor} key=${editing.slot} c=${editing} people=${people} onCancel=${() => setEditing(null)} onSave=${saveColl} />`}
        ${colls.filter(c => c.slot !== editing?.slot).map(c => html`<${CollectionCard} key=${c.slot} c=${c} people=${people}
          onEdit=${() => setEditing(c)} onDelete=${() => del(c)} onShow=${() => show(c)} />`)}
        ${!editing && (freeSlot
          ? html`<button class="tile" onClick=${() => setEditing({ slot: freeSlot, name: '', mode: 'any', people: [] })}>
              <span class="muted" style="font-size:34px;line-height:34px">+</span><div class="lbl">${t('photos_new')}</div></button>`
          : html`<p class="muted">${t('photos_full')}</p>`)}
      </div>
      <details class="card" style="margin-top:var(--gap)">
        <summary>${t('photos_exclude')} (${ex.length}) <${SaveMark} state=${exSt} /></summary>
        <div class="muted" style="font-size:13px;margin:8px 0">${t('photos_exclude_hint')}</div>
        <div class="faces">${(people || []).map(p => html`<${Face} key=${p.id} p=${p} on=${ex.includes(p.id)} small=${true} onClick=${() => toggleEx(p.id)} />`)}</div>
      </details>`}`
}

// ---- Constellation (plan life-journey v4, 3.1) --------------------------------------------------------

const JR_NEEDS = ['listener', 'app', 'immich']
const mmss = ms => ms == null ? '-' : `${Math.floor(ms / 60000)}:${String(Math.floor(ms / 1000) % 60).padStart(2, '0')}`

/** What the middle wall still needs (2.3): one line each, with a Fix button where Android has a screen. */
function JourneyReady({ r, hero, toast }) {
  if (!r) return null
  const fix = async what => {
    try { await post(on(hero, '/api/journey/fix?' + q({ what }))); toast(t('jr_fix_opened')) } catch (e) { toast(e.message, true) }
  }
  const rows = [
    !r.silent && !r.listener && ['listener', t('jr_need_listener'), true],
    !r.silent && r.link_ok !== false && !r.app && ['app', t('jr_need_app'), false],
    !r.immich && ['immich', t('jr_need_immich'), false],
    !r.silent && !r.loudness && ['loudness', t('jr_opt_loudness'), true],
  ].filter(Boolean)
  if (!rows.length) return html`<div class="row"><span class="pill on">${t('jr_ready_ok')}</span>
    ${r.player && html`<span class="muted" style="font-size:13px">${t('jr_player', r.player)}</span>`}</div>`
  return html`<div class="card wide" style="border-color:var(--warn,#c90)">
    <div class="title" style="font-size:16px">${t('jr_ready_title')}</div>
    ${rows.map(([k, text, canFix]) => html`<div class="row" style="justify-content:space-between;margin-top:8px">
      <span class=${JR_NEEDS.includes(k) ? '' : 'muted'}>${text}</span>
      ${canFix && html`<button class="btn small" onClick=${() => fix(k)}>${t('jr_fix')}</button>`}</div>`)}
    <div class="muted" style="font-size:12px;margin-top:8px">${t('jr_fix_hint')}</div>
  </div>`
}

function Journey({ toast }) {
  const [ov, setOv] = useState(null)
  const [people, setPeople] = useState(null)
  const [sel, setSel] = useState([])
  const [link, setLink] = useState('')
  // Minutes of a silent story, used when no link is given (no link = no song).
  const [mins, setMins] = useState(3)
  const [find, setFind] = useState('')
  const [ready, setReady] = useState(null)
  const [busy, setBusy] = useState(false)
  const hero = ov?.hero_unit || ''
  const load = useCallback(async () => {
    const o = await api('/api/journey').catch(e => { toast(e.message, true); return null })
    setOv(o)
    return o
  }, [])
  useEffect(() => {
    load()
    api('/api/immich/people').then(r => setPeople((r?.people || []).filter(p => p.name).sort((a, b) => a.name.localeCompare(b.name)))).catch(() => setPeople([]))
    const i = setInterval(() => { if (!document.hidden) load() }, 3000)
    return () => clearInterval(i)
  }, [])
  // The middle wall answers for the song (its music app, its media access).
  const quiet = link.trim() ? 0 : mins
  useEffect(() => {
    if (!ov) return
    const song = quiet ? 'quiet:' + quiet * 60 : link.trim()
    const h = setTimeout(() => api(on(hero, '/api/journey/ready?' + q({ song }))).then(setReady).catch(() => setReady(ov.ready)), 400)
    return () => clearTimeout(h)
  }, [hero, link, quiet, !!ov])
  const toggle = id => setSel(s => s.includes(id) ? s.filter(x => x !== id) : s.length >= 10 ? s : [...s, id])
  const shown = (people || []).filter(p => !find || p.name.toLowerCase().includes(find.toLowerCase()))
  const byId = id => (people || []).find(p => p.id === id) || { id, name: '?' }
  const run = ov?.run
  const okToPlay = ready ? ready.ok : true
  const play = async body => {
    setBusy(true)
    try {
      const r = await post('/api/journey/play', body)
      if (r?.error) throw new Error(r.error)
      toast(t('jr_starting')); setSel([]); setLink(''); load()
    } catch (e) { toast(e.message, true) } finally { setBusy(false) }
  }
  const forget = async s => {
    if (!confirm(t('jr_forget_confirm'))) return
    try { setOv(await post('/api/journey/forget', { id: s.id })) } catch (e) { toast(e.message, true) }
  }
  const pause = async () => { try { await post('/api/journey/pause'); load() } catch (e) { toast(e.message, true) } }
  const stop = async () => {
    const r = await post('/api/actions/run?' + q({ id: 'show_ambient', target: 'all' })).catch(e => ({ ok: false, error: e.message }))
    toast(summarize(r), !r?.ok); load()
  }
  const linkBad = !quiet && !!link.trim() && ready?.link_ok === false
  return html`
    <div class="top"><h1>${t('scene_constellation')}</h1></div>
    <p class="muted">${t('jr_hint')}</p>

    ${run && html`<div class="card wide">
      <div class="row" style="justify-content:space-between">
        <div><div class="title" style="font-size:18px">${run.title || t('jr_now')}</div>
          <div class="muted" style="font-size:13px">${[
            run.problem ? null : `${mmss(run.pos_ms)} / ${mmss(run.song_ms)}`,
            run.photos != null ? t('jr_photos', run.photos) : null,
            run.paused ? t('journey_msg_paused') : null, run.ended ? t('jr_ended') : null,
          ].filter(Boolean).join(' · ')}</div>
          ${run.problem && html`<div class="pill alert" style="margin-top:6px;white-space:pre-line">${has('journey_msg_' + run.problem) ? t('journey_msg_' + run.problem) : run.problem}</div>`}
        </div>
        <div class="row">
          ${!run.problem && !run.ended && html`<button class="btn small" onClick=${pause}>${run.paused ? t('jr_resume') : t('jr_pause')}</button>`}
          <button class="btn small danger" onClick=${stop}>${t('jr_stop')}</button></div>
      </div></div>`}

    <${Sec} icon="SPARK" title=${t('jr_new')} sub=${t('jr_new_hint')} />
    <div class="grid setgrid">
      <${JourneyReady} r=${ready} hero=${hero} toast=${toast} />
      <div class="card wide">
        <label class="f">${t('jr_song')}
          <input class="txt" type="url" inputmode="url" autocomplete="off" spellcheck="false" maxlength="500" value=${link}
            placeholder="https://music.youtube.com/watch?v=..." onInput=${e => setLink(e.target.value)} /></label>
        <div class="muted" style="font-size:12px;margin-top:6px">${t('jr_song_hint')}</div>
        ${quiet ? html`<label class="f" style="margin-top:10px">${t('jr_length')}
          <select class="txt" value=${mins} onChange=${e => setMins(+e.target.value)}>
            ${[1, 2, 3, 4, 5, 7, 10].map(m => html`<option value=${m}>${t('jr_minutes', m)}</option>`)}</select></label>
          <div class="muted" style="font-size:12px;margin-top:6px">${t('jr_no_song_hint')}</div>` : ''}
        ${linkBad && html`<div class="pill alert" style="margin-top:6px">${t('jr_bad_link')}</div>`}
        <div class="muted" style="font-size:13px;margin-top:14px">${t('jr_people_hint')} (${sel.length}/10)</div>
        ${sel.length > 0 && html`<div class="faces" style="margin:8px 0">${sel.map(byId).map(p => html`<${Face} key=${p.id} p=${p} on=${true} small=${true} onClick=${() => toggle(p.id)} />`)}</div>`}
        ${people == null ? html`<p class="muted">...</p>` : people.length === 0 ? html`<p class="muted">${t('photos_not_ready')}</p>` : html`
          <input class="txt" placeholder=${t('photos_search')} value=${find} onInput=${e => setFind(e.target.value)} style="margin:8px 0;max-width:320px" />
          <div class="faces">${shown.map(p => html`<${Face} key=${p.id} p=${p} on=${sel.includes(p.id)} onClick=${() => toggle(p.id)} />`)}</div>`}
        <div class="row end" style="margin-top:14px">
          <span class="muted" style="font-size:12px;flex:1">${quiet ? '' : t('jr_premium')}</span>
          <button class="btn primary" disabled=${busy || !sel.length || linkBad || !okToPlay}
            onClick=${() => play(quiet ? { people: sel.join(','), quiet: quiet * 60 } : { people: sel.join(','), song: link.trim() })}>${t('jr_play')}</button></div>
      </div>
    </div>

    <${Sec} icon="FRAME" title=${t('jr_stories')} sub=${t('jr_stories_hint')} />
    ${!(ov?.stories || []).length ? html`<p class="muted">${t('jr_stories_none')}</p>` : html`<div class="grid setgrid">
      ${ov.stories.map(s => html`<div class="card coll" key=${s.id}>
        <div class="title" style="font-size:16px">${s.title || (s.song.startsWith('quiet:') ? t('jr_no_song') : s.song)}</div>
        <div class="muted" style="font-size:13px">${[s.song_ms ? mmss(s.song_ms) : null, s.loudness ? t('jr_learned') : null,
          s.played_ms ? new Date(s.played_ms).toLocaleDateString(LANG) : null].filter(Boolean).join(' · ')}</div>
        <div class="faces" style="margin:10px 0">${s.people.map(byId).map(p => html`<${Face} key=${p.id} p=${p} small=${true} />`)}</div>
        <div class="row"><button class="btn small primary" disabled=${busy || (ready && !((ready.listener || s.song.startsWith('quiet:')) && ready.immich))} onClick=${() => play({ id: s.id })}>${t('jr_replay')}</button>
          <button class="btn small" onClick=${() => {
            const qs = s.song.startsWith('quiet:') ? Math.round(+s.song.slice(6) / 60) || 3 : 0
            setSel(s.people); if (qs) setMins(qs); setLink(qs ? '' : (s.link || '')); scrollTo(0, 0) }}>${t('web_edit')}</button>
          <button class="btn small danger" onClick=${() => forget(s)}>${t('jr_forget')}</button></div>
      </div>`)}</div>`}`
}

// ---- Games (plan kinect-pong-game v4, 5.3) ------------------------------------------------------------

const PONG_PHASE = { join: 'web_pong_join', countdown: 'web_pong_countdown', play: 'web_pong_play', point: 'web_pong_play', won: 'web_pong_won' }

/**
 * Pong runs only on the wall with the Kinect: this page finds that wall, shows the live score and
 * the reach bands, opens/closes the game and starts a new one. Settings are cluster settings.
 */
function Games({ cluster, toast }) {
  const [host, setHost] = useState(undefined) // unit id of the Kinect wall ('' = this one), null = none
  const [g, setG] = useState(null)
  const [defs, setDefs] = useState([])
  const walls = cluster?.walls || []
  const find = async () => {
    try {
      const mine = await api('/api/games/pong')
      if (mine?.here) { setHost(''); setG(mine); return }
      for (const w of walls.filter(w => w.unit !== 'self' && w.online)) {
        const r = await api(on(w.unit_id, '/api/games/pong')).catch(() => null)
        if (r?.here) { setHost(w.unit_id); setG(r); return }
      }
      setHost(null)
    } catch (e) { setHost(null) }
  }
  const loadDefs = () => api('/api/settings').then(r => setDefs((r?.settings || []).filter(d => d.group === 'games'))).catch(() => {})
  useEffect(() => { find(); loadDefs() }, [walls.length])
  // Live: the Kinect wall publishes a `pong` event on every phase change and point.
  useEffect(() => {
    const f = e => { const d = e.detail; if (host !== undefined && host !== null && (d.unit === host || (host === '' && d.unit === SELF))) setG(o => ({ ...(o || {}), ...d.data })) }
    addEventListener('polyorama-pong', f)
    const i = setInterval(() => { if (host !== undefined && host !== null) api(on(host, '/api/games/pong')).then(setG).catch(() => {}) }, 3000)
    return () => { removeEventListener('polyorama-pong', f); clearInterval(i) }
  }, [host])
  useEffect(() => { const f = () => loadDefs(); addEventListener('polyorama-settings', f); return () => removeEventListener('polyorama-settings', f) }, [])
  const act = async a => {
    try {
      const r = await post(on(host ?? '', '/api/games/pong?' + q({ action: a })))
      if (r?.error) throw new Error(r.error)
      if (a === 'open' && r?.wall) toast(t('web_pong_opened', r.wall))
      setTimeout(() => api(on(host ?? '', '/api/games/pong')).then(setG).catch(() => {}), 800)
    } catch (e) { toast(e.message, true) }
  }
  const setShared = async (d, v) => {
    const r = await api('/api/settings', { method: 'POST', body: { [d.key]: v } })
    if (r?.error) { toast(r.error, true); throw new Error(r.error) }
    toast(t('web_saved_all')); loadDefs()
  }
  const hostWall = host === null || host === undefined ? null : walls.find(w => host === '' ? w.unit === 'self' : w.unit_id === host)
  // "Adult · 170–180 cm" (seats plan v3), "≈ Kid" without a floor, "measuring…" until steady.
  const heightLabel = s => {
    if (!s?.class) return s?.seat === 'human' ? t('pong_measuring') : ''
    if (!s.steady) return t('pong_measuring')
    const cls = t(s.class === 'kid' ? 'pong_class_kid' : 'pong_class_adult')
    return s.height_cm ? t('pong_height_label', cls, s.height_cm[0], s.height_cm[1]) : t('pong_height_approx', cls)
  }
  const side = (i, name) => {
    const s = g?.sides?.[i]
    const hl = heightLabel(s)
    const st = g?.stats
    return html`<div class="card" style=${s?.color ? `border-top:4px solid ${s.color}` : ''}>
      <div class="row" style="justify-content:space-between"><b>${name}</b>
        <span style=${`font-size:32px;font-weight:700;color:${s?.color || 'inherit'}`}>${g?.score?.[i] ?? 0}</span></div>
      <div class="muted small">${s?.player ? t('web_pong_player') : s?.bot ? t('pong_bot') : t('pong_step_in')}
        ${hl ? ` · ${hl}` : ''}
        ${s?.range_m ? ` · ${t('pong_range', s.range_m[0].toFixed(2), s.range_m[1].toFixed(2))}` : ''}
        ${s?.waiting ? ` · ${t(s.bot ? 'pong_bot_next' : 'pong_next_game')}` : ''}</div>
      ${st && html`<div class="muted small">${t('pong_board_hits', st.hits?.[i] ?? 0)}
        · ${t('pong_board_best', (st.best_speed?.[i] ?? 0).toFixed(2))}</div>`}
    </div>`
  }
  return html`
    <div class="top"><h1>${t('web_games_title')}</h1>
      ${g && html`<span class=${'live' + (g.open ? ' on' : '')}><i />${g.open ? t(PONG_PHASE[g.phase] || 'web_pong_play') : t('web_pong_closed')}</span>`}</div>
    <${Sec} icon="PONG" title=${t('item_pong')} sub=${t('item_pong_hint')} />
    ${host === undefined ? html`<p class="muted">…</p>` : host === null ? html`<p class="muted">${t('web_pong_no_kinect')}</p>` : html`
      <p class="sub">${t('web_pong_on_wall', (hostWall?.wall ?? 0) + 1, hostWall?.name || '')}</p>
      <p class="muted small">${t('pong_how')}: ${t('pong_how_detail')}</p>
      <div class="row" style="gap:8px;margin:8px 0 16px">
        ${!g?.open ? html`<button class="btn primary" onClick=${() => act('open')}><${Icon} name="PLAY" size=${18} />${t('web_pong_open')}</button>`
          : html`<button class="btn primary" onClick=${() => act('new')}>${t('web_pong_new')}</button>
            <button class="btn" onClick=${() => act('close')}>${t('web_pong_close')}</button>`}
      </div>
      ${g?.open && html`<div class="grid">${side(0, t('pong_left'))}${side(1, t('pong_right'))}</div>
        <div class="muted small" style="margin-top:8px">${t('web_pong_speed', (g.speed ?? 1).toFixed(2), (g.boost ?? 1).toFixed(1))}
          ${g.winner ? ` · ${t('pong_wins', t(g.winner === 'left' ? 'pong_left' : 'pong_right'))}` : ''}
          ${g.next_game_in_ms != null ? ` · ${t('pong_next_game_in', Math.max(1, Math.ceil(g.next_game_in_ms / 1000)))}` : ''}</div>
        ${g.stats && html`<div class="muted small">${t('pong_board_rally', g.stats.rally ?? 0, g.stats.longest_rally ?? 0)}
          · ${t('pong_board_top', (g.stats.top_speed ?? 0).toFixed(2))}
          ${g.stats.games_won ? ` · ${t('pong_board_session', g.stats.games_won[0] ?? 0, g.stats.games_won[1] ?? 0)}` : ''}</div>`}`}`}
    <${Sec} icon="GEAR" title=${t('web_pong_settings')} sub=${t('web_pong_settings_hint')} />
    <div class="grid setgrid">${defs.map(d => html`<${DefCard} d=${d} value=${d.value} onSet=${v => setShared(d, v)} />`)}</div>`
}

// ---- Adult (adult plan v2, 6.x/8.x) -------------------------------------------------------------------
// The lock (per boot, every wall), the three scenes, the live reading and the simulated partner. The
// simulator runs on the wall with the Kinect (else this one): its reading reaches the other walls.

const ADULT_SCENES = [['embers', 'scene_embers', 'item_embers_hint'], ['skin', 'scene_skin', 'item_skin_hint'], ['crescendo', 'scene_crescendo', 'item_crescendo_hint']]
const SIM_SCRIPTS = ['still', 'approach', 'tease', 'follow', 'embrace', 'hands', 'lie', 'energy', 'kid']
// Running-scene controls (owner 2026-10-19: colour + brightness on the body light): colour and
// brightness first, the scene's own settings after; labels fall back adult → generic → frame → raw.
const ADULT_FIRST = ['palette', 'brightness']
const ADULT_SWATCH = { ember: '#ff5a1f', rose: '#e0457b', violet: '#b026c9', gold: '#d47a12', candle: '#ffc99a' }
const adultKey = k => [k === 'palette' ? 'web_adult_colour' : '', 'set_adult_' + k, 'set_' + k].find(x => x && has(x))
const adultOpt = o => { const k = ['opt_adult_' + o, 'opt_' + o, 'opt_frame_' + o].find(has); return k ? t(k) : (/^\d+$/.test(o) ? t('opt_adult_minutes', +o) : o) }

/** Top-down room map: the Kinect at the bottom centre, x -3..3 m, z 0.6..6 m. Click = put the partner there. */
function SimMap({ sim, onPick }) {
  const W = 300, H = 270, sx = x => (x + 3) / 6 * W, sz = z => H - (z / 6) * H
  const click = e => {
    const r = e.currentTarget.getBoundingClientRect()
    const x = ((e.clientX - r.left) / r.width) * 6 - 3, z = (1 - (e.clientY - r.top) / r.height) * 6
    onPick(Math.max(-3, Math.min(3, x)).toFixed(2), Math.max(0.6, Math.min(6, z)).toFixed(2))
  }
  return html`<svg viewBox=${`0 0 ${W} ${H}`} style="width:100%;max-width:420px;background:#0b0507;border-radius:12px;cursor:crosshair" onClick=${click}>
    <path d=${`M${W / 2} ${H} L${sx(-3)} ${sz(5.2)} M${W / 2} ${H} L${sx(3)} ${sz(5.2)}`} stroke="#4a2030" stroke-dasharray="4 4" />
    ${[1, 2, 3, 4, 5].map(m => html`<text x="4" y=${sz(m) + 4} fill="#5a3a44" font-size="10">${m} m</text>`)}
    <rect x=${W / 2 - 8} y=${H - 6} width="16" height="6" fill="#888" />
    ${(sim?.people || []).map(p => html`<g>
      <circle cx=${sx(p.x)} cy=${sz(p.z)} r=${p.posture === 'lying' ? 14 : 10} fill=${p.sim ? '#d0306a' : '#ff9a3c'} opacity=${0.35 + 0.6 * (p.energy || 0)} />
      <text x=${sx(p.x) + 13} y=${sz(p.z) + 4} fill="#e8c8d0" font-size="10">${p.sim ? 'sim' : 'you'} · ${p.height} m</text></g>`)}
  </svg>`
}

function Adult({ cluster, kinects, toast }) {
  const [a, setA] = useState(null)
  const [sim, setSim] = useState(null)
  const [defs, setDefs] = useState([])
  const walls = cluster?.walls || []
  // The simulator's unit: the Kinect wall when there is one, else the unit serving this page.
  const kin = Object.keys(kinects || {}).find(u => kinectShown(kinects[u]))
  const host = kin && kin !== SELF ? kin : ''
  const load = () => api('/api/adult').then(setA).catch(e => toast(e.message, true))
  const loadSim = () => api(on(host, '/api/adult/sim')).then(setSim).catch(() => setSim(null))
  const loadDefs = () => api('/api/settings').then(r => setDefs((r?.settings || []).filter(d => d.group === 'adult'))).catch(() => {})
  useEffect(() => { load() }, [])
  useEffect(() => { if (a?.unlocked) { loadSim(); loadDefs() } }, [a?.unlocked, host])
  useEffect(() => {
    const f = e => setA(e.detail)
    addEventListener('polyorama-adult', f)
    const i = setInterval(() => { if (a?.unlocked && !document.hidden) loadSim() }, 1000)
    return () => { removeEventListener('polyorama-adult', f); clearInterval(i) }
  }, [a?.unlocked, host])
  const lock = async on_ => {
    try { const r = await post('/api/adult?' + q({ action: on_ ? 'unlock' : 'lock' })); setA(r) }
    catch (e) { toast(e.message, true) }
  }
  const scene = async id => {
    try {
      const r = await post('/api/scene?' + q(id ? { id } : { stop: '1' }))
      if (r?.error) throw new Error(r.error)
      setTimeout(load, 500)
    } catch (e) { toast(e.message, true) }
  }
  const setS = async o => {
    try { setSim(await post(on(host, '/api/adult/sim?' + q(o)))) } catch (e) { toast(e.message, true) }
  }
  // Change one setting of the running scene (no id = keep the scene, change its params).
  const tune = async (k, v) => {
    try {
      const r = await post('/api/scene?' + q({ [k]: v }))
      if (r?.error) throw new Error(r.error)
      setA(x => x && ({ ...x, settings: { ...(x.settings || {}), [k]: v } }))
      setTimeout(load, 400)
    } catch (e) { toast(e.message, true) }
  }
  const setShared = async (d, v) => {
    const r = await api('/api/settings', { method: 'POST', body: { [d.key]: v } })
    if (r?.error) { toast(r.error, true); throw new Error(r.error) }
    toast(t('web_saved_all')); loadDefs()
  }
  const st = a?.state
  const hostWall = walls.find(w => host ? w.unit_id === host : w.unit === 'self')
  if (!a) return html`<p class="muted">…</p>`
  return html`
    <div class="top"><h1>${t('mood_adult')}</h1>
      <span class=${'live' + (a.unlocked ? ' on' : '')}><i />${a.unlocked ? t('web_adult_unlocked') : t('web_adult_locked')}</span></div>
    <p class="muted">${t('adult_unlock_hint')}</p>
    <div class="row" style="gap:8px;margin:8px 0 16px">
      ${a.unlocked ? html`<button class="btn" onClick=${() => lock(false)}><${Icon} name="LOCK" size=${18} />${t('adult_lock')}</button>`
        : html`<button class="btn primary" onClick=${() => lock(true)}><${Icon} name="LOCK" size=${18} />${t('adult_unlock')}</button>`}
    </div>
    ${a.unlocked && html`
      <${Sec} icon="SPARK" title=${t('web_adult_scenes')} />
      <div class="grid">${ADULT_SCENES.map(([id, l, h]) => html`<${Tile} icon=${a.running === id ? 'PLAY' : 'SPARK'} label=${t(l)} hint=${t(h)}
        accent=${a.running === id ? '#d0306a' : ''} onClick=${() => scene(a.running === id ? null : id)} />`)}</div>
      ${a.running && html`<div class="card" style="margin-top:12px;border-top:4px solid #d0306a">
        <div class="row" style="justify-content:space-between"><b>${t('scene_' + a.running)}</b>
          <span style="font-size:28px;font-weight:700;color:#ff6a3c">${st?.level_pct ?? 0} %</span></div>
        <div style="height:8px;border-radius:4px;background:#2a1018;margin:8px 0"><div style=${`height:8px;border-radius:4px;width:${st?.level_pct ?? 0}%;background:linear-gradient(90deg,#5a0010,#d0306a,#ffb060)`} /></div>
        <div class="muted small">${t('web_adult_reading', st?.phase ?? '–', st?.people ?? 0, fmt(st?.distance_m, 2), fmt(st?.tension, 2), fmt(st?.energy, 2), st?.bpm ?? '–')}
          ${st?.touch ? ' · ' + t('web_adult_touch') : ''}${st?.kid_blackout ? ' · ' + t('web_adult_kid') : ''} · ${a.source}</div>
        ${a.options && html`<div style="margin-top:10px">${[...ADULT_FIRST.filter(k => a.options[k]), ...Object.keys(a.options).filter(k => !ADULT_FIRST.includes(k))].map(k => html`
          <div class="row" style="gap:8px;margin:6px 0;flex-wrap:wrap;align-items:center">
            <span class="muted small" style="min-width:110px">${adultKey(k) ? t(adultKey(k)) : k}</span>
            ${k === 'palette' ? a.options[k].map(o => html`<button class=${'btn' + (a.settings?.[k] === o ? ' primary' : '')} onClick=${() => tune(k, o)}>
                <span style=${`display:inline-block;width:12px;height:12px;border-radius:6px;margin-right:6px;background:${ADULT_SWATCH[o] || '#888'}`} />${adultOpt(o)}</button>`)
              : html`<${Seg} small value=${a.settings?.[k]} options=${a.options[k].map(o => [o, adultOpt(o)])} onChange=${v => tune(k, v)} />`}
          </div>`)}</div>`}
        <button class="btn" style="margin-top:8px" onClick=${() => scene(null)}>${t('web_adult_stop')}</button></div>`}

      <${Sec} icon="KINECT" title=${t('web_adult_sim')} sub=${t('web_adult_sim_hint', (hostWall?.wall ?? 0) + 1, hostWall?.name || '')} />
      ${sim ? html`<div class="grid setgrid">
        <div class="card">
          <${Seg} value=${sim.mode} options=${[['off', t('web_adult_sim_off')], ['partner', t('web_adult_sim_partner')], ['two', t('web_adult_sim_two')]]} onChange=${v => setS({ mode: v })} />
          <div class="muted small" style="margin:10px 0 4px">${t('web_adult_sim_script')}</div>
          <div class="row" style="flex-wrap:wrap;gap:6px">${SIM_SCRIPTS.map(s => html`<button class=${'btn' + (sim.script === s ? ' primary' : '')} onClick=${() => setS({ script: s })}>${t('web_adult_script_' + s)}</button>`)}</div>
          <label class="f" style="margin-top:10px">${t('web_adult_gap', fmt(sim.gap, 2))}
            <input type="range" min="-0.2" max="2" step="0.05" value=${sim.gap} onChange=${e => setS({ gap: e.target.value })} /></label>
          <label class="f">${t('web_adult_energy', sim.energy < 0 ? t('web_adult_auto') : fmt(sim.energy, 2))}
            <input type="range" min="-0.05" max="1" step="0.05" value=${sim.energy} onChange=${e => setS({ energy: +e.target.value < 0 ? -1 : e.target.value })} /></label>
          <label class="f">${t('web_adult_speed', fmt(sim.speed, 2))}
            <input type="range" min="0.25" max="4" step="0.25" value=${sim.speed} onChange=${e => setS({ speed: e.target.value })} /></label>
          <div class="row" style="gap:6px;margin-top:8px;flex-wrap:wrap">
            <${Seg} small value=${sim.posture} options=${['auto', 'standing', 'sitting', 'lying'].map(p => [p, t('web_adult_posture_' + p)])} onChange=${v => setS({ posture: v })} />
            <${Seg} small value=${sim.side} options=${[['left', t('pong_left')], ['right', t('pong_right')]]} onChange=${v => setS({ side: v })} />
            <button class="btn" onClick=${() => setS({ restart: '1' })}>${t('web_adult_restart')}</button>
            <button class="btn" onClick=${() => setS({ x: 'auto' })}>${t('web_adult_place_auto')}</button></div>
        </div>
        <div class="card"><${SimMap} sim=${sim} onPick=${(x, z) => setS({ x, z })} />
          <div class="muted small">${t('web_adult_map_hint')}</div></div>
      </div>` : html`<p class="muted">…</p>`}

      <${Sec} icon="GEAR" title=${t('web_adult_settings')} />
      <div class="grid setgrid">${defs.map(d => html`<${DefCard} d=${d} value=${d.value} onSet=${v => setShared(d, v)} />`)}</div>`}`
}

// ---- App ---------------------------------------------------------------------------------------------

const TABS = [
  ['walls', 'POWER_ALL', 'web_nav_walls'],
  ['show', 'SPARK', 'page_show'],
  ['games', 'PONG', 'web_games_title'],
  ['photos', 'FRAME', 'photos_title'],
  ['journey', 'SPARK', 'scene_constellation'],
  ['light', 'SUN', 'light_title'],
  ['music', 'WAVES', 'scene_music'],
  ['room', 'ROOM', 'room_title'],
  ['status', 'PULSE', 'status_title'],
  ['kinect', 'KINECT', 'kinect_title'],
  ['adult', 'LOCK', 'mood_adult'],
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
  // Status page v1: every member's latest telemetry and normalised history, by unit id.
  const [teles, setTeles] = useState({})
  const [hists, setHists] = useState({})
  const [nets, setNets] = useState({})
  const [live, setLive] = useState(false)
  // Kinect lab: every member's `kinect` summary, by unit id (cluster state, then events).
  const [kinects, setKinects] = useState({})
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
    loadColls().catch(() => {}) // collection names for the gallery's scene options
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
    ev('adult', d => dispatchEvent(new CustomEvent('polyorama-adult', { detail: d })))
    ev('net', (d, u) => setNets(m => ({ ...m, [u]: d })))
    ev('net_incident', () => dispatchEvent(new Event('polyorama-net-incident')))
    for (const n of ['power', 'guard', 'action', 'status', 'member', 'members']) ev(n, soon)
    ev('alarm', (a, u) => {
      const w = (clusterRef.current?.walls || []).find(x => x.unit_id === u)
      if (a.level && a.level !== 'ok') toast(`${w?.name || u}: ${t('web_alarm')}: ${a.level}`, true)
    })
    const clus = setInterval(() => api('/api/cluster').then(setCluster).catch(() => {}), 20_000)
    return () => { es.close(); clearInterval(clus); clearTimeout(pending) }
  }, [ready, needLogin])

  // History only while the Status page is open (N projectors x up to 24 h each, once a minute).
  useEffect(() => {
    if (!ready || needLogin || tab !== 'status') return
    loadStatus()
    const i = setInterval(loadStatus, 60_000)
    const vis = () => { if (!document.hidden) loadStatus() }
    document.addEventListener('visibilitychange', vis)
    return () => { clearInterval(i); document.removeEventListener('visibilitychange', vis) }
  }, [ready, needLogin, tab])

  useEffect(() => { const f = () => setTab(location.hash.slice(1) || 'walls'); addEventListener('hashchange', f); return () => removeEventListener('hashchange', f) }, [])

  const logout = () => { session = ''; localStorage.removeItem(SESSION); setNeedLogin(true) }

  if (!ready) return html`<div class="boot">Polyorama</div>`
  if (needLogin) return html`<${Login} onDone=${async () => { setNeedLogin(false); await reload(); loadUnit() }} />`

  const cur = unit || SELF
  const curWall = (cluster?.walls || []).find(w => w.unit_id === cur)
  const page = {
    walls: html`<${Walls} cluster=${cluster} reload=${reload} toast=${toast} unit=${cur} pick=${pick} />`,
    show: html`<${Show} actions=${actions} presets=${presets} reload=${reload} toast=${toast} info=${info} unit=${cur} />`,
    photos: html`<${Photos} toast=${toast} />`,
    journey: html`<${Journey} toast=${toast} />`,
    light: html`<${Light} toast=${toast} />`,
    music: html`<${Music} toast=${toast} />`,
    room: html`<${Room} toast=${toast} />`,
    status: html`<${Status} cluster=${cluster} teles=${teles} hists=${hists} live=${live} nets=${nets} toast=${toast} />`,
    settings: html`<${Settings} info=${info} cluster=${cluster} unit=${cur} pick=${pick} toast=${toast} tele=${tele}
      logout=${logout} reload=${reload} />`,
    members: html`<${Members} toast=${toast} reload=${reload} />`,
    kinect: html`<${Kinect} cluster=${cluster} kinects=${kinects} toast=${toast} />`,
    games: html`<${Games} cluster=${cluster} toast=${toast} />`,
    adult: html`<${Adult} cluster=${cluster} kinects=${kinects} toast=${toast} />`,
  }[tab] || null
  // The Kinect tab only when a member has one (or while it is open).
  const anyKinect = Object.values(kinects).some(kinectShown)
  const tabs = TABS.filter(([id]) => (id !== 'kinect' && id !== 'games') || anyKinect || tab === id)

  return html`<div class="shell">
    <nav class="nav">
      <div class="brand"><${Bars} /><span class="name">Polyorama</span></div>
      ${tabs.map(([id, icon, label]) => html`<button class=${'tab' + (tab === id ? ' on' : '')} onClick=${() => { location.hash = id }}>
        <${Icon} name=${icon} size=${26} /><span>${t(label)}</span></button>`)}
      <div class="foot">
        <a class="plannerlink" href="planner/index.html" title=${t('web_planner_hint')}>${t('web_planner')} ›</a>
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
