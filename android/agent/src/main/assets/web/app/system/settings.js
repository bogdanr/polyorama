import { html, render, useState, useEffect, useRef, useCallback } from '../../vendor/preact-htm.js'
import { SELF, api, on, post, q, summarize, isUnitOff, checked } from '../core/api.js'
import { MinutesField, SaveMark, Sec, SettingCard, Slider, Stepper, Switch, TextField, useSave } from '../core/controls.js'
import { has, t } from '../core/i18n.js'
import { Icon, Seg, accentVar, fmt, tempOf } from '../core/ui.js'
import { AdultPinCard, AdultNightCard } from '../core/adult.js'

/** Rooms: add, rename and delete (empty) rooms. Lives here in Settings, not on the Room Setup page. */
function RoomsManager({ toast, reload }) {
  const [rooms, setRooms] = useState(null)
  const [busy, setBusy] = useState(false)
  const [name, setName] = useState('')
  const load = () => api('/api/rooms').then(setRooms).catch(() => {})
  useEffect(() => { load(); addEventListener('polyorama-room', load); return () => removeEventListener('polyorama-room', load) }, [])
  const run = async task => { setBusy(true); try { await task(); load(); reload?.() } catch (e) { toast(e.message, true) } finally { setBusy(false) } }
  return html`<section class="setuprooms"><h2>${t('setup_rooms')}</h2>
    ${(rooms?.rooms || []).map(r => html`<${RoomRow} key=${r.id} room=${r} run=${run} busy=${busy} />`)}
    <form class="row" onSubmit=${e => { e.preventDefault(); const nm = name.trim(); if (!nm) return; run(async () => { checked(await post('/api/rooms?' + q({ op: 'create', name: nm }))); setName('') }) }}>
      <input aria-label=${t('web_new_room')} placeholder=${t('web_new_room')} value=${name} onInput=${e => setName(e.target.value)} />
      <button class="btn small" disabled=${busy || !name.trim()}>${t('web_add')}</button></form></section>`
}
function RoomRow({ room, run, busy }) {
  const [name, setName] = useState(room.name)
  useEffect(() => setName(room.name), [room.name])
  return html`<form class="row" onSubmit=${e => { e.preventDefault(); const nm = name.trim(); if (!nm || nm === room.name) return; run(async () => checked(await post('/api/rooms?' + q({ op: 'rename', id: room.id, name: nm })))) }}>
    <input aria-label=${t('web_room_rename')} value=${name} onInput=${e => setName(e.target.value)} />
    <button class="btn small" disabled=${busy || !name.trim() || name === room.name}>${t('web_save')}</button>
    ${room.projectors === 0 && html`<button type="button" class="btn small danger" disabled=${busy} onClick=${() => { if (confirm(t('web_room_delete') + ': ' + room.name)) run(async () => checked(await post('/api/rooms?' + q({ op: 'delete', id: room.id })))) }}>${t('web_room_delete')}</button>`}</form>`
}

/** Usage statistics, under their switch: the report as it goes out, and deleting what was sent (for the whole home). */
function StatsCard({ on: enabled, unit, toast, reload }) {
  const [s, setS] = useState(null)
  const load = () => api(on(unit, '/api/stats')).then(setS).catch(() => setS({}))
  useEffect(() => { load() }, [unit, enabled])
  const del = async () => {
    if (!confirm(t('web_stats_delete_confirm'))) return
    try { checked(await post('/api/stats/forget')); toast(t('web_done')); reload(); load() } catch (e) { toast(e.message, true) }
  }
  if (!s) return null
  const report = s.report && JSON.stringify(s.report, null, 1).replace(/\[\s+(\d+),\s+(\d+)\s+\]/g, '[$1, $2]')
  return html`<div class="card statscard">
    <details><summary>${t('web_stats_what')}</summary>
      <p class="muted">${t(s.on === false ? 'web_stats_off' : report ? 'web_stats_what_hint' : 'web_stats_none')}</p>
      ${report && html`<pre class="devcode" tabindex="0">${report}</pre>`}
    </details>
    ${s.deleting && html`<p class="muted" role="status">${t('web_stats_deleting')}</p>`}
    <button type="button" class="btn small danger" onClick=${del}>${t('web_stats_delete')}</button></div>`
}

/** Temperature alarm: normal → warn → crit bands over the range, the current temperature, steppers. */
export function AlarmBar({ warn, crit, now, lo, hi, onChange, labels = [t('web_warn'), t('web_crit')] }) {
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
      <${Stepper} label=${labels[0]} color="var(--warn)" value=${warn} unit="°C" decOff=${warn <= lo} incOff=${warn >= crit - 1}
        onDec=${() => onChange(warn - 1, crit)} onInc=${() => onChange(warn + 1, crit)} />
      <${Stepper} label=${labels[1]} color="var(--alert)" value=${crit} unit="°C" decOff=${crit <= warn + 1} incOff=${crit >= hi}
        onDec=${() => onChange(warn, crit - 1)} onInc=${() => onChange(warn, crit + 1)} />
    </div>
  </div>`
}

/**
 * The alarm pair is shared by the cluster with a per-wall override. The scope chip is that
 * choice: "All walls" edits the cluster value; "<wall> only" keeps an override on that wall.
 */
export function AlarmCard({ sel, unit, wallName, now, setAt, flat = false }) {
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
  // Room setup's flat list: the scope is a plain switch row (on = the cluster's limits, off = this wall's own).
  if (flat) return html`<div class="psalarm">
    <p class="pshint">${t('web_alarm_hint')} <${SaveMark} state=${st} /></p>
    <${AlarmBar} warn=${warn} crit=${crit} now=${now} lo=${wd.min ?? 50} hi=${wd.max ?? 110} onChange=${change} labels=${[t('web_warn_at'), t('web_crit_at')]} />
    <div class="psrow"><div class="pslabel"><span>${t('web_same_limits')}</span>
      <small>${scope === 'wall' ? t('web_alarm_own_hint', wd.cluster_value, cd.cluster_value) : t('web_same_limits_hint')}</small></div>
      <${Switch} on=${scope === 'all'} label=${t('web_same_limits')} onChange=${toggle} /></div>
  </div>`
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
export function InheritCard({ d, unit, wallName, setAt, icon }) {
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
export function SecurityCard({ info, reload, toast, logout }) {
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
  // The camera export's own token (plan kinect-nvr-camera v4 1.4): revocable without touching HA's.
  const add = pinSet && auth && html`<div class="row"><button class="btn small" onClick=${async () => {
    try {
      const r = await post('/api/auth/token?name=camera')
      setAuth(await api('/api/auth'))
      prompt(t('web_camera_token_once'), r.token)
    } catch (e) { toast(e.message, true) }
  }}>${t('web_camera_token_add')}</button></div>`
  return html`<${SettingCard} icon="LOCK" title=${t('web_require_pin')} chip=${sw}
    hint=${pinSet || editing ? t('web_pin_hint') : t('web_pin_off_hint')}>${(body || list || add) && html`${body}${list}${add}`}</${SettingCard}>`
}

/**
 * Time server: the field, then what every wall really uses and whether it is synced
 * (`GET /api/status` → `clock` of each member). The shared clock keeps the walls in step; it does
 * not set Android's own clock, so a large Android offset is only a warning.
 */
export function NtpCard({ d, walls, onSet }) {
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
export function KeystoneCard({ k, auto, accent, unit, toast, setUnit, refresh }) {
  const [st, run] = useSave()
  const isAuto = auto ? auto.value === 'true' : !!k.auto
  // Auto = ours from the tilt sensor on both models (plan alignment-keystone-v1 A2).
  const hy = k.model === 'hy450'
  const off = async () => {
    if (!hy && k.on && !confirm(t('pj_ks_black'))) return
    try { const r = await post(on(unit, '/api/keystone/off')); if (r?.error) throw new Error(r.error); toast(t('pj_ks_done')); refresh() }
    catch (e) { toast(e.message, true) }
  }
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
          ${(k.on || isAuto) && html`<button class="btn small primary" onClick=${off}>${t('pj_ks_off')}</button>`}
          <button class="btn small" onClick=${open}><${Icon} name="KEYSTONE" size=${16} />${t('web_open_keystone')}</button>
        </div>
      </div>
    </div>
  </${SettingCard}>`
}

// How each registry key looks: icon, title/hint (strings.xml keys; the registry label is the fallback).
export const UI = {
  cluster_name: { icon: 'TAG', hint: 'web_cluster_name_hint' },
  display: { icon: 'GRID', title: 'set_display', hint: 'set_display_hint' },
  menu_bar: { icon: 'GRID', title: 'set_menu_bar', hint: 'set_menu_bar_hint' },
  idle: { icon: 'MOON', title: 'set_idle', hint: 'set_idle_hint' },
  idle_min: { icon: 'WAVES', title: 'set_idle_min', hint: 'set_idle_min_hint', minutes: true },
  standby_idle_min: { icon: 'POWER', title: 'web_standby_idle', minutes: true },
  presence_on: { icon: 'SUN' },
  presence_max_light: { icon: 'SUN' },
  lang: { icon: 'GLOBE', title: 'web_language' },
  tz: { icon: 'CLOCK' },
  ntp_host: { icon: 'CLOCK', title: 'web_ntp', placeholder: 'web_ntp_placeholder' },
  name: { icon: 'TAG', title: 'web_name', hint: 'web_name_hint' },
  power_on: { icon: 'POWER', hint: 'web_power_on_hint' },
  pic_mode: { icon: 'SUN' },
  mirror: { icon: 'KEYSTONE' },
  keystone_off: { icon: 'KEYSTONE' },
  light_edge: { icon: 'LAMP' },
  light_boost: { icon: 'LAMP' },
  lamp_sun_style: { icon: 'SUN' },
  lamp_moon_phase: { icon: 'MOON' },
  pong_difficulty: { icon: 'PONG' },
  pong_points: { icon: 'TAG' },
  pong_colors: { icon: 'SPARK' },
  pong_bot: { icon: 'GRID' },
}
// Order of the cards; keys a newer registry adds go after these, keys an old member still reports are hidden.
export const CLUSTER_ORDER = ['menu_bar', 'display', 'idle', 'idle_min', 'standby_idle_min', 'presence_on', 'presence_max_light', 'lang', 'tz', 'ntp_host', 'cluster_name']
export const UNIT_ORDER = ['name', 'power_on']
export const PICTURE = ['brightness', 'contrast', 'saturation', 'hue', 'sharpness']
// Retired settings an older member may still report (settings cleanup v1: ambient, remote).
export const GONE = ['guard', 'ambient', 'remote']
export const ordered = (list, order) => [...order.map(k => list.find(d => d.key === k)).filter(Boolean), ...list.filter(d => !order.includes(d.key))]

export const label = d => has('cs_' + d.key) ? t('cs_' + d.key) : d.key
export const optText = (d, o) => has(`cs_opt_${d.key}_${o}`) ? t(`cs_opt_${d.key}_${o}`) : has(`${d.key}_${o}`) ? t(`${d.key}_${o}`) : o
export let ZONES = null
export const zones = () => ZONES || (ZONES = (Intl.supportedValuesOf ? Intl.supportedValuesOf('timeZone') : []))
/** The line under a section's heading (the 3D glasses sections), in the page's language. */
export const secHint = s => has('sec_hint_' + s.id) ? t('sec_hint_' + s.id) : (s.hint || '')
export const uiTitle = d => { const k = UI[d.key]?.title; return k && has(k) ? t(k) : label(d) }
export const uiHint = d => { const k = UI[d.key]?.hint; return k && has(k) ? t(k) : d.note && has(d.note) ? t(d.note) : '' }

/** The control for one registry setting, chosen from its type. Returns [control, inline]. */
export function control(d, value, save, disabled) {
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
      return [html`<${Slider} value=${value == null ? null : +value} min=${d.min} max=${d.max} step=${d.step || 1} disabled=${off} onSave=${save} />`, false]
    default: return [html`<${TextField} value=${value} onSave=${save} />`, true]
  }
}

/** A card for one registry setting. [render] replaces the default control. */
export function DefCard({ d, value, onSet, disabled, render, wide }) {
  const [st, run] = useSave()
  const save = v => run(() => onSet(v))
  const [ctl, inline] = render ? [render(save), false] : control(d, value, save, disabled)
  return html`<${SettingCard} icon=${UI[d.key]?.icon || 'GEAR'} title=${uiTitle(d)} hint=${uiHint(d)} state=${st} inline=${inline} wide=${wide}>${ctl}</${SettingCard}>`
}

/** One registry setting as a flat row: label + one-line hint on the left, the control on the right. */
export function FlatRow({ d, value, onSet, disabled }) {
  const [st, run] = useSave()
  const [ctl] = control(d, value, v => run(() => onSet(v)), disabled)
  const hint = uiHint(d)
  return html`<div class="psrow"><div class="pslabel"><span>${uiTitle(d)} <${SaveMark} state=${st} /></span>${hint && html`<small>${hint}</small>`}</div>${ctl}</div>`
}

/** Picture adjustments in one card: a slider per value, colour temperature as a choice. */
export function PictureCard({ defs, mode, onSet, flat = false }) {
  const [st, run] = useSave()
  const ct = defs.find(d => d.key === 'color_temp')
  if (flat) {
    // Custom is not picked: any slider change makes it. It is a state line; a mode tap goes back.
    const custom = mode?.value === 'custom'
    return html`<div class="pspic">
      <p class="pshint">${t('web_pic_custom_hint')} <${SaveMark} state=${st} /></p>
      ${mode && html`<div class="psrow"><div class="pslabel"><span>${label(mode)}</span>${custom && html`<small>${t('pic_custom_now')}</small>`}</div>
        <${Seg} value=${mode.value} options=${(mode.options || []).filter(o => o !== 'custom').map(o => [o, optText(mode, o)])} onChange=${v => run(() => onSet(mode, v))} /></div>`}
      <div class="pq">${defs.filter(d => PICTURE.includes(d.key)).map(d => html`<label class="pqrow"><span>${label(d)}</span>
        <${Slider} value=${d.value == null ? null : +d.value} min=${d.min} max=${d.max} onSave=${v => run(() => onSet(d, v))} /></label>`)}</div>
      ${ct && html`<div class="psrow"><div class="pslabel"><span>${t('web_color_temp')}</span></div>
        <${Seg} value=${ct.value} disabled=${ct.value == null} options=${['0', '1', '2'].map(o => [o, optText(ct, o)])} onChange=${v => run(() => onSet(ct, v))} /></div>`}
    </div>`
  }
  return html`<${SettingCard} icon="SUN" title=${t('web_adjust')} hint=${t('web_pic_custom_hint')} state=${st} wide=${true}>
    <div class="pq">
      ${mode && html`<div class="pqrow pqmode"><span>${label(mode)}</span>
        <${Seg} value=${mode.value} options=${(mode.options || []).map(o => [o, optText(mode, o)])} onChange=${v => run(() => onSet(mode, v))} /></div>`}
      ${defs.filter(d => PICTURE.includes(d.key)).map(d => html`<label class="pqrow"><span>${label(d)}</span>
        <${Slider} value=${d.value == null ? null : +d.value} min=${d.min} max=${d.max} onSave=${v => run(() => onSet(d, v))} /></label>`)}
      ${ct && html`<div class="pqrow"><span>${t('web_color_temp')}</span>
        <${Seg} value=${ct.value} disabled=${ct.value == null} options=${['0', '1', '2'].map(o => [o, optText(ct, o)])} onChange=${v => run(() => onSet(ct, v))} /></div>`}
    </div>
  </${SettingCard}>`
}

// The 3D glasses sections and the scene that calibrates each (plan 3d-glasses v1).
const CALIBRATION = { red_blue: 'stereo', chromadepth: 'chroma' }

/**
 * While a glasses calibration runs: which page the walls show, picked here (owner 2026-11-28: "zi-mi
 * de unde selectez toate astea din interfața web"), and Stop. Nothing while it doesn't run.
 */
function CalibrationCard({ scene, toast }) {
  const [now, setNow] = useState(null)
  const load = useCallback(() => api('/api/scene').then(setNow).catch(() => {}), [])
  useEffect(() => {
    load()
    const every = setInterval(load, 4000)
    addEventListener('polyorama-settings', load)
    return () => { clearInterval(every); removeEventListener('polyorama-settings', load) }
  }, [load])
  if (!now?.running || now.scene !== scene) return null
  const page = (now.described || []).find(s => s.key === 'page')
  if (!page) return null
  const pick = async v => {
    try { const r = await post('/api/scene?' + q({ if_scene: scene, page: v })); if (r?.error) throw new Error(r.error); load() }
    catch (e) { toast(e.message, true) }
  }
  const stop = async () => { try { await post('/api/scene?stop=1'); load() } catch (e) { toast(e.message, true) } }
  return html`<div class="calcard">
    <div class="pslabel"><span>${page.name}</span><small>${t('web_calibration_running')}</small></div>
    <div class="calpages">${page.shown.map(o => html`<button class=${'btn small' + (o === page.value ? ' primary' : '')}
      aria-pressed=${o === page.value} onClick=${() => pick(o)}>${page.labels?.[o] || o}</button>`)}</div>
    <button class="btn small" onClick=${stop}>${t('ux_stop')}</button></div>`
}

// Sections with a page of their own (System › Security, System › Projectors & rooms).
const SKIP = ['access']
// The wall's `screen:` tools that the web UI has a page for.
const WEB_SCREEN = { camera: '#/room/sensors', calibrate: '#/room/sensors', nettest: '#/system/status', status: '#/system/status',
  logs: '#/system/status', pin: '#/system/security', tokens: '#/system/security', members: '#/system/units', about: '#/system/developer',
  bluetooth: '#/settings/connections', keystone: '#/room/setup?view=align' }

// Room setup's flat list: group headings by section id (the registry label is the fallback).
const FLAT_TITLE = { identity: 'ps_power', picture: 'pj_picture' }

/** [flat] (with [only]): Room setup's projector list: plain group headings, label | control rows, no counts. */
export function Settings({ info, cluster, unit, pick, toast, tele, logout, reload, only = null, skip = SKIP, title = null, categories = null, embedded = false, excludeKeys = [], flat = false }) {
  const [find, setFind] = useState('')
  const [own, setOwn] = useState(null)   // this page's unit: cluster values
  const [sel, setSel] = useState(null)   // the selected projector
  // This wall's answer serves both when the page shows this wall (it was fetched twice, 64 KB each);
  // a wall that is off is not asked (it reads "off" below, not as an error).
  const shownRef = useRef(null)   // the setting keys this page shows
  const self = !unit || unit === SELF
  const off = !self && isUnitOff(unit)
  const load = useCallback(async () => {
    const [o, s] = await Promise.all([api('/api/settings').catch(() => null),
      self || isUnitOff(unit) ? null : api(on(unit, '/api/settings')).catch(e => { if (!e.unitOff) toast(e.message, true); return null })])
    setOwn(o); setSel(self ? o : s)
  }, [unit])
  useEffect(() => { setSel(null); load() }, [unit])
  // Settings changed (event from any wall): reload quietly, once for a burst, and only for a change
  // that shows here (a shared setting, or one of the wall this page is about).
  useEffect(() => {
    let id = 0
    const later = () => { clearTimeout(id); id = setTimeout(load, 500) }
    const f = e => {
      const d = e.detail
      if (d && d.scope !== 'cluster' && d.unit !== (unit || SELF) && d.unit !== SELF) return
      // Only a key this page shows (a volume knob turning sent a few a second: 64 KB each time).
      const keys = (d?.keys || []).map(k => k.replace(/^override\./, ''))
      if (keys.length && shownRef.current && !keys.some(k => shownRef.current.has(k))) return
      later()
    }
    addEventListener('polyorama-settings', f); addEventListener('polyorama-adult', later)
    return () => { clearTimeout(id); removeEventListener('polyorama-settings', f); removeEventListener('polyorama-adult', later) }
  }, [load])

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

  // The structure (categories, sections, order, titles) comes from the wall's registry
  // (SettingsRegistry.layout). This page only decides which widget draws a row, so the
  // phone, the web and the wall's own Settings all show the same tree.
  // The selected projector's own tree (camera-aware CH3): only the rows its cameras can serve, and one line
  // (c.note) where the rest would be. This wall's tree until the selected one answered.
  const tree = ((!self && sel?.tree ? sel : own)?.tree || []).filter(c => !categories || categories.includes(c.id)).map(c => ({ ...c, sections: c.sections.filter(s => only ? only.includes(s.id) : !skip.includes(s.id)) })).filter(c => c.sections.length)
  const tools = own?.tools || []
  shownRef.current = own ? new Set(tree.flatMap(c => c.sections.flatMap(s => s.rows.map(r => r.id))).concat(['keystone', 'auto_keystone'])) : null
  const CAT_ICON = { room: 'ROOM', projectors: 'POWER', cameras: 'KINECT', connection: 'GLOBE', system: 'GEAR' }
  const accent = accentVar(wallNum)
  const soc = tempOf(tele)
  const card = (d, onSet) => flat ? html`<${FlatRow} d=${d} value=${d.value} onSet=${v => onSet(d, v)} />` : html`<${DefCard} d=${d} value=${d.value} onSet=${v => onSet(d, v)} />`
  const defFor = r => (r.scope === 'cluster' ? own?.settings : sel?.settings || []).find(d => d.key === r.id)

  /** A tool row: a POST for /api/… actions, otherwise a pointer to the wall's own screen. */
  const toolRow = x => {
    const action = x.action || ''
    const onWall = !!x.unit
    const go = async () => {
      // `screen:` rows the web has its own page for open it; the rest exist on the wall only.
      const page = WEB_SCREEN[action.slice(7)]
      if (page) { location.hash = page; return }
      if (!action.startsWith('/api/')) { toast(t('web_open_on_wall')); return }
      try {
        const r = await api(on(onWall ? unit : '', action), { method: 'POST' })
        if (r?.error) throw new Error(r.error)
        toast(t('web_done')); load()
      } catch (e) { toast(e.message, true) }
    }
    return html`<button class="toolrow" onClick=${go}>
      <${Icon} name=${UI[x.id]?.icon || 'GEAR'} size=${16} /><span>${x.title}</span><span class="chev">›</span></button>`
  }

  /** One section's rows, in registry order. Whole-section widgets replace their rows. */
  const sectionRows = s => {
    if (s.id === 'picture') {
      const defs = s.rows.map(defFor).filter(Boolean)
      const mode = defs.find(d => d.key === 'pic_mode')
      return [defs.length > 0 && html`<${PictureCard} defs=${defs} mode=${mode} onSet=${setUnit} flat=${flat} />`]
    }
    if (s.id === 'safety') return [html`<${AlarmCard} sel=${sel} unit=${unit} wallName=${wallName} now=${soc} setAt=${setAt} flat=${flat} />`]
    if (s.id === 'apps') return [html`<p class="muted" style="margin:0 0 10px;font-size:13px">${t('apps_settings_hint')}</p>`, html`<a class="btn" href="#/library/apps">${t('ux_apps')} ›</a>`]
    if (s.id === 'access') return [html`<${SecurityCard} info=${info} reload=${reload} toast=${toast} logout=${logout} />`]
    if (s.id === 'members') return [html`<${RoomsManager} toast=${toast} reload=${reload} />`, html`<a class="btn" href="#/settings/connections">${t('setup_connections')}</a>`]
    const out = []
    // 18+ (adult lock plan v3): the section is listed only while unlocked; its PIN goes first.
    if (s.id === 'adult') out.push(html`<${AdultPinCard} toast=${toast} Card=${SettingCard} />`, html`<${AdultNightCard} toast=${toast} Card=${SettingCard} cluster=${cluster} />`)
    for (const r of s.rows) {
      // Switched off for now (the Kinect is off): greyed, can't be changed, why in plain text (CH3).
      const offWrap = (v) => r.off_why ? html`<div class="offrow"><div class="offrow-body" aria-disabled="true" inert>${v}</div><p class="small">${r.off_why}</p></div>` : v
      if (r.kind === 'tool') {
        if (excludeKeys.includes(r.id)) continue
        out.push(offWrap(toolRow(tools.find(x => x.id === r.id) || r)))
        if (CALIBRATION[s.id]) out.push(html`<${CalibrationCard} scene=${CALIBRATION[s.id]} toast=${toast} />`)
        continue
      }
      const d = defFor(r)
      if (d && excludeKeys.includes(d.key)) continue
      if (!d) continue
      if (d.key === 'wall') continue   // the number is identity, not placement: edit it in Room Setup, not here
      if (d.key === 'ntp_host') { out.push(html`<${NtpCard} d=${d} walls=${walls} onSet=${setShared} />`); continue }
      if (d.scope === 'inherit') {
        out.push(offWrap(html`<${InheritCard} d=${d} unit=${unit} wallName=${wallName} setAt=${setAt} icon=${UI[d.key]?.icon || 'GEAR'} />`))
        continue
      }
      out.push(offWrap(card(d, d.scope === 'cluster' ? setShared : setUnit)))
      if (d.key === 'usage_stats') out.push(html`<${StatsCard} on=${d.value} unit=${unit} toast=${toast} reload=${load} />`)
    }
    // Auto keystone is the Keystone card's own switch; the card follows its rows.
    if (s.id === 'position' && sel?.keystone) {
      const autoKs = (sel.settings || []).find(d => d.key === 'auto_keystone')
      out.push(html`<${KeystoneCard} k=${sel.keystone} auto=${autoKs} accent=${accent} unit=${unit} toast=${toast}
        setUnit=${setUnit} refresh=${load} />`)
    }
    return out
  }

  if (flat && only) return html`<div class="psbody" style=${`--accent:${accent}`}>${!own ? html`<p class="muted">${t('ux_loading')}</p>`
    : tree.flatMap(c => c.sections).sort((a, b) => only.indexOf(a.id) - only.indexOf(b.id)).map(s => html`<section class="psgroup" key=${s.id}>
      <h3>${FLAT_TITLE[s.id] ? t(FLAT_TITLE[s.id]) : s.label}</h3>${secHint(s) && html`<p class="pshint">${secHint(s)}</p>`}${sectionRows(s)}</section>`)}</div>`

  return html`
    ${!embedded && title && html`<div class="top"><h1>${title}</h1></div>`}

    ${off && html`<p class="muted unitoff" role="status">${t('web_unit_is_off', wallName)}</p>`}
    ${!only && html`<label class="searchfield"><span class="sr-only">${t('ux_tools_search')}</span><input type="search" placeholder=${t('ux_tools_search')} value=${find} onInput=${e => setFind(e.target.value)} /></label>`}
    ${!own ? html`<p class="muted">${t('ux_loading')}</p>` : tree.map(c => html`
      ${!only && html`<${Sec} icon=${CAT_ICON[c.id] || 'GEAR'} title=${c.label} />`}
      ${c.note && html`<p class="muted camnote" role="note">${c.note}</p>`}
      ${c.sections.filter(s => !find || (c.label + ' ' + s.label + ' ' + s.rows.map(r => { const d = defFor(r); return d ? uiTitle(d) : r.title || r.id }).join(' ')).toLocaleLowerCase().includes(find.toLocaleLowerCase())).map(s => html`
        <details class="settingsgroup" open=${!!only || !!find} key=${s.id}>
          <summary>${s.id === 'members' ? t('setup_rooms') : embedded && s.id === 'identity' ? t('setup_startup') : s.label}<span class="muted">${s.id === 'members' ? '' : s.rows.length || ''}</span></summary>
          ${secHint(s) && html`<p class="sechint">${secHint(s)}</p>`}
          <div class="grid setgrid">${sectionRows(s)}</div></details>`)}`)}

    ${!only && html`<p class="muted" style="margin-top:28px;font-size:13px">${info?.app} · ${info?.version} · API v${info?.api_version}</p>`}`
}

