import { html, useState, useEffect, useRef, useCallback } from '../../vendor/preact-htm.js'
import { SELF, api, authHeaders, on, post, q } from '../core/api.js'
import { Sec } from '../core/controls.js'
import { LANG, t } from '../core/i18n.js'
import { accentVar, dur, fmt } from '../core/ui.js'
import { guardOk } from '../now/walls.js'

// ---- Status: every projector on one page, graphs + state timelines (status page v1) --------------

export const MIN_MS = 60_000
export const SPAN_MIN = 10 * MIN_MS, SPAN_MAX = 24 * 60 * MIN_MS
/** Empty minutes a line or band bridges (a 60 s standby sample misses a minute now and then). */
export const BRIDGE = 2
export const HIST_KEYS = ['temp_c', 'cpu_pct', 'mem_avail_mb', 'fan', 'wifi_dbm', 'lamp', 'alarm', 'gw_ms', 'peer_loss']

/** The projector's temperature: the agent's `temp.c` (hotter of CPU and GPU); older agents send only both. */
export const tempOf = tl => {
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
export function normHistory(h, offMs) {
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
export function points(h, k, t0, t1) {
  const a = h?.ch?.[k]
  if (!a || !h.n) return []
  const out = []
  const i0 = Math.max(0, Math.floor((t0 - h.start) / h.step)), i1 = Math.min(h.n - 1, Math.floor((t1 - h.start) / h.step))
  for (let i = i0; i <= i1; i++) if (a[i] != null) out.push({ i, t: h.start + (i + 0.5) * h.step, v: a[i] })
  return out
}

/** Channel [k] at time [t] (a missing minute takes the one before, up to BRIDGE). */
export function valueAt(h, k, t) {
  const a = h?.ch?.[k]
  if (!a || !h.n) return null
  const i = Math.floor((t - h.start) / h.step)
  if (i < 0 || i >= h.n) return null
  for (let j = i; j >= Math.max(0, i - BRIDGE); j--) if (a[j] != null) return a[j]
  return null
}

/** Runs of equal state in [t0, t1]: {from, to, s}; [of] maps a value to {id, label, color, op}. */
export function runs(h, k, t0, t1, of) {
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
export function useWidth() {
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

export const hhmm = ms => new Date(ms).toLocaleTimeString(LANG, { hour: '2-digit', minute: '2-digit', hour12: false })
export const TICK_MIN = [1, 2, 5, 10, 15, 30, 60, 120, 180, 360, 720]

/** Clock-aligned time ticks (local time) for a [t0, t1] window drawn [px] wide. */
export function timeTicks(t0, t1, px) {
  const want = Math.max(2, Math.floor(px / 80))
  const step = (TICK_MIN.find(m => (t1 - t0) / (m * MIN_MS) <= want) || 720) * MIN_MS
  const off = new Date(t0).getTimezoneOffset() * MIN_MS
  const out = []
  for (let t = Math.ceil((t0 - off) / step) * step + off; t <= t1; t += step) out.push(t)
  return out
}

/** Round value ticks covering [lo, hi]. */
export function niceTicks(lo, hi, count = 4) {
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

export const CH_H = 170, CH_L = 44, CH_R = 10, CH_T = 8, CH_B = 20

/** Pointer -> the shared hover time (null outside the plot). */
export const hoverFrom = (e, L, R, W, [t0, t1], setHover) => {
  const b = e.currentTarget.getBoundingClientRect()
  const f = (e.clientX - b.left - L) / (W - L - R)
  setHover(f < 0 || f > 1 ? null : t0 + f * (t1 - t0))
}

export function TimeAxis({ win, x, y, W, L, R }) {
  return timeTicks(win[0], win[1], W - L - R).map(t => html`
    <line class="gridl" x1=${x(t)} x2=${x(t)} y1=${CH_T} y2=${y} />
    <text x=${x(t)} y=${y + 14} text-anchor="middle">${hhmm(t)}</text>`)
}

/** One metric, one line per projector in its wall colour; the legend reads the hover minute or live. */
export function TimeChart({ m, rows, win, hover, setHover, thresholds = [] }) {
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

export const TL_ROW = 18, TL_GAP = 10

/** A state as coloured bands, one row per projector (like Home Assistant's history timeline). */
export function Timeline({ title, state, rows, win, hover, setHover }) {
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

export const LAMP = {
  key: 'lamp',
  of: (v, r) => v > 0 ? { id: 'on', label: t('web_lamp_on'), color: r.color } : { id: 'off', label: t('web_lamp_off'), color: 'var(--faint)', text: 'var(--dim)' },
  live: (tl, r) => tl?.power ? LAMP.of(tl.power.lamp_on ? 1 : 0, r) : null,
}
export const ALARM = {
  key: 'alarm',
  of: v => v >= 2 ? { id: 'crit', label: t('web_crit'), color: 'var(--alert)' }
    : v >= 1 ? { id: 'warn', label: t('web_warn'), color: 'var(--warn)' }
    : { id: 'ok', label: t('web_alarm_ok'), color: 'var(--a3)', op: 0.35 },
  live: tl => { const l = tl?.alarm?.level; return l ? ALARM.of(l === 'critical' ? 2 : l === 'warn' ? 1 : 0) : null },
}

/** The graphs, in the owner's order: temperature, CPU, fan, RAM, Wi-Fi. */
export const METRICS = [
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
export const clock = s => {
  s = Math.max(0, Math.floor(s || 0))
  const h = Math.floor(s / 3600), m = Math.floor(s % 3600 / 60), ss = String(s % 60).padStart(2, '0')
  return h ? `${h}:${String(m).padStart(2, '0')}:${ss}` : `${m}:${ss}`
}
export const NET_SELF = { no_wifi: 'net_no_wifi', no_ip: 'net_no_ip', no_router: 'net_no_router', isolated: 'net_isolated', slow: 'net_slow' }
export const NET_PEER = { ok: 'net_st_ok', asleep: 'net_st_asleep', slow: 'net_st_slow', frozen: 'net_st_frozen', silent: 'net_st_silent', lost: 'net_st_lost', unknown: 'net_st_unknown' }
export const NET_CAUSE = { network: 'net_cause_network', reboot: 'net_cause_reboot', app_restart: 'net_cause_app_restart' }

/** The diagnosis line, as the wall draws it: [wall it is about or null, rest]. */
export function netHeadline(p) {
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
export function netNumbers(n) {
  const l = n.link || {}
  const wifi = !l.connected || n.self === 'no_wifi' ? t('net_n_no_wifi') : [l.rssi_dbm != null && `${l.rssi_dbm} dBm`, l.band].filter(Boolean).join(' · ') || t('net_k_wifi')
  const r = n.router || {}
  const router = r.rtt_ms == null || n.self === 'no_router' || r.loss_pct === 100 ? t('net_n_router_none')
    : t('net_n_router', `${r.rtt_ms} ms` + (r.loss_pct > 0 ? ` ${r.loss_pct} %` : ''))
  const parts = [wifi, router]
  if (n.walls_other) parts.push(t('net_n_walls', n.walls_reached, n.walls_other))
  return parts.join(' · ')
}

export const incKind = i => NET_SELF[i.kind] ? t(NET_SELF[i.kind]) : NET_PEER[i.kind] ? t(NET_PEER[i.kind]) : i.kind

export function Connection({ rows, nets, toast }) {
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
export function UnitStrip({ rows }) {
  return html`<div class="ustrip">${rows.map(r => html`<div class=${'card ucard' + (r.online ? '' : ' off')} style=${'--accent:' + r.color}>
    <div class="num">${(r.wall ?? 0) + 1}</div>
    <div><div class="title">${r.name}</div>
      <div class="meta">${!r.online || !r.tele ? html`<span class="pill alert">${t('web_offline')}</span>` : html`
        <span>${t('web_uptime')} <b>${dur(r.tele.uptime_s)}</b></span>
        <span>${t('web_lamp_hours')} <b>${fmt(r.tele.counters?.lamp_hours, 1)} h</b></span>
        <span>${t('st_guard')} <b class=${guardOk({ guard: r.tele.guard }) ? '' : 'bad'} title=${r.tele.guard}>${guardOk({ guard: r.tele.guard }) ? 'ok' : '!'}</b></span>`}</div></div>
  </div>`)}</div>`
}

export function Status({ cluster, teles, hists, live, nets, toast }) {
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
    </div>
    <${Logs} rows=${rows} toast=${toast} />`
}

/** A projector's own log and crash reports, on request (what Settings › Logs used to send you to the wall for). */
function Logs({ rows, toast }) {
  const [unit, setUnit] = useState('')
  const [kind, setKind] = useState('')
  const [text, setText] = useState('')
  const show = async (u, k) => {
    setUnit(u); setKind(k); setText('…')
    try {
      if (k === 'log') {
        const r = await fetch(on(u, '/api/log'), { headers: authHeaders() })
        if (!r.ok) throw new Error(`${r.status} ${r.statusText}`)
        setText((await r.text()).split('\n').slice(-400).join('\n'))
      } else {
        const c = await api(on(u, '/api/crashes'))
        const lines = [...(c?.crashes || []).map(x => `${new Date(x.t).toLocaleString()}  ${x.fatal ? 'FATAL' : 'caught'}  ${x.process} / ${x.thread}  ${x.version}\n  ${x.error}\n${(x.trace || '').split('\n').slice(0, 12).map(l => '    ' + l).join('\n')}`),
          ...(c?.exits || []).map(x => `${new Date(x.t).toLocaleString()}  exit: ${x.reason}${x.description ? ' · ' + x.description : ''}`)]
        setText(lines.join('\n\n') || t('web_logs_none'))
      }
    } catch (e) { setText(''); toast(e.message, true) }
  }
  return html`<h2 id="logs">${t('web_logs')}</h2>
    <div class="card"><div class="row" style="gap:8px;flex-wrap:wrap">
      ${rows.map(r => html`<span class="row" style="gap:4px"><b style=${`color:${r.color}`}>${(r.wall ?? 0) + 1}</b> ${r.name}
        <button class=${'btn small' + (unit === r.id && kind === 'log' ? ' primary' : '')} disabled=${!r.online} onClick=${() => show(r.id, 'log')}>${t('web_logs_log')}</button>
        <button class=${'btn small' + (unit === r.id && kind === 'crash' ? ' primary' : '')} disabled=${!r.online} onClick=${() => show(r.id, 'crash')}>${t('web_logs_crashes')}</button></span>`)}
    </div>
    ${text && html`<pre class="logtext">${text}</pre>`}</div>`
}
