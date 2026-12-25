import { html, useState, useEffect, useRef } from '../../vendor/preact-htm.js'
import { api, on, post, session, onUnauthorized } from '../core/api.js'
import { t } from '../core/i18n.js'
import { Icon } from '../core/ui.js'

// ---- Room › Muse (Muse plan v1, MU2): the headband live, the same picture as the wall ------------
//
// Finds the projector whose Muse is paired, reads its `/api/muse/stream` (NDJSON, ~30 lines a
// second: new wave samples + readings) and draws the wall's overview on a canvas: four waves,
// the band flower, the heart, a head horizon, calm and focus. Same colour rules as the wall: neutral
// waves, bands violet (slow) to amber (fast), heart magenta.

const EEG = ['TP9', 'AF7', 'AF8', 'TP10']
const BANDS = ['delta', 'theta', 'alpha', 'beta', 'gamma']
const GLYPH = ['δ', 'θ', 'α', 'β', 'γ']
const css = v => getComputedStyle(document.documentElement).getPropertyValue(v).trim()
const N = 512   // 4 s of EEG at 128 Hz (the stream sends every second sample)
const P = 256   // 4 s of pulse at 64 Hz

/** Ring buffers fed by the stream; the canvas reads them every animation frame. */
function makeBuf() {
  return { eeg: EEG.map(() => new Float32Array(N)), eegPos: [0, 0, 0, 0], pulse: new Float32Array(P), pulsePos: 0, s: null, beatAt: 0 }
}

function push(ring, pos, xs) {
  for (const v of xs) { ring[pos] = v; pos = (pos + 1) % ring.length }
  return pos
}

/** Reads the NDJSON stream of [unit] into [buf] until [stop]; returns an error text or ''. */
async function stream(unit, buf, stop) {
  const r = await fetch(on(unit, '/api/muse/stream'), { headers: session ? { Authorization: 'Bearer ' + session } : {} })
  if (r.status === 401) { onUnauthorized(); return '401' }
  if (!r.ok || !r.body) return (await r.json().catch(() => null))?.error || String(r.status)
  const rd = r.body.getReader(), dec = new TextDecoder()
  let rest = ''
  while (!stop.v) {
    const { value, done } = await rd.read()
    if (done) break
    rest += dec.decode(value, { stream: true })
    let i
    while ((i = rest.indexOf('\n')) >= 0) {
      const ln = rest.slice(0, i); rest = rest.slice(i + 1)
      if (!ln) continue
      let d; try { d = JSON.parse(ln) } catch (e) { continue }
      for (let c = 0; c < 4; c++) buf.eegPos[c] = push(buf.eeg[c], buf.eegPos[c], d.eeg?.[c] || [])
      buf.pulsePos = push(buf.pulse, buf.pulsePos, d.pulse || [])
      if (buf.s && d.heart?.locked && d.beat_phase < (buf.s.beat_phase ?? 1) - 0.5) buf.beatAt = performance.now()
      buf.s = d
    }
  }
  rd.cancel().catch(() => {})
  return ''
}

function draw(cv, buf, now) {
  const dpr = devicePixelRatio || 1, W = cv.clientWidth, H = cv.clientHeight
  if (cv.width !== Math.round(W * dpr)) { cv.width = Math.round(W * dpr); cv.height = Math.round(H * dpr) }
  const g = cv.getContext('2d')
  g.setTransform(dpr, 0, 0, dpr, 0, 0)
  g.fillStyle = '#000'; g.fillRect(0, 0, W, H)
  const s = buf.s
  if (!s) return
  const text = css('--text'), dim = css('--dim'), faint = css('--faint')
  const band = [css('--a4'), css('--a5'), css('--a0'), css('--a3'), css('--a1')], heart = css('--a2')
  const narrow = W < 640
  g.lineJoin = g.lineCap = 'round'
  g.font = '300 14px sans-serif'

  // Waves: left 60 % (all width when narrow).
  const wx = 44, wy = 8, ww = (narrow ? W : W * 0.6) - wx - 8, wh = narrow ? H * 0.5 : H - 70
  const lane = wh / 4
  for (let c = 0; c < 4; c++) {
    const ring = buf.eeg[c], pos = buf.eegPos[c], fit = s.fit?.[c]?.fit
    const sc = Math.max(20, Math.min(400, 3 * (s.fit?.[c]?.spread_uv || 20)))
    const mid = wy + lane * (c + 0.5), k = lane * 0.46 / sc
    g.strokeStyle = fit === 'off' ? faint : fit === 'poor' ? dim : text
    g.lineWidth = 1.5
    g.beginPath()
    for (let x = 0; x < ww; x++) {
      const v = ring[(pos + Math.floor(x * N / ww)) % N]
      const y = mid - Math.max(-lane / 2, Math.min(lane / 2, v * k))
      x ? g.lineTo(wx + x, y) : g.moveTo(wx + x, y)
    }
    g.stroke()
    g.fillStyle = fit === 'off' ? faint : dim
    g.fillText(EEG[c], 0, mid + 5)
  }

  // Flower and heart: right column, or below the waves when narrow.
  const fx = narrow ? W * 0.27 : W * 0.8, fy = narrow ? H * 0.5 + 110 : H * 0.36, fr = Math.min(narrow ? W * 0.2 : W * 0.15, H * 0.26)
  BANDS.forEach((b, i) => {
    const a = -Math.PI / 2 + i * 2 * Math.PI / 5, rel = Math.max(0, Math.min(1, s.bands?.[b] || 0))
    const len = 12 + (fr - 12) * Math.sqrt(rel), w = 0.3
    g.beginPath(); g.moveTo(fx, fy)
    g.quadraticCurveTo(fx + Math.cos(a - w) * len * 0.55, fy + Math.sin(a - w) * len * 0.55, fx + Math.cos(a) * len, fy + Math.sin(a) * len)
    g.quadraticCurveTo(fx + Math.cos(a + w) * len * 0.55, fy + Math.sin(a + w) * len * 0.55, fx, fy)
    g.globalAlpha = 0.22; g.fillStyle = band[i]; g.fill(); g.globalAlpha = 1
    g.strokeStyle = band[i]; g.lineWidth = 2; g.stroke()
    g.fillStyle = band[i]; g.textAlign = 'center'
    g.fillText(GLYPH[i], fx + Math.cos(a) * (fr + 14), fy + Math.sin(a) * (fr + 14) + 5)
  })
  g.textAlign = 'left'

  const hx = narrow ? W * 0.62 : W * 0.66, hy = narrow ? H * 0.5 + 80 : H * 0.8
  const b = s.heart?.locked ? Math.exp(-(now - buf.beatAt) / 1000 * 6) : 0
  g.strokeStyle = s.heart?.locked ? heart : faint; g.lineWidth = 2 + 2 * b
  g.beginPath(); g.arc(hx, hy, 20 + 5 * b, 0, 2 * Math.PI); g.stroke()
  g.fillStyle = s.heart?.locked ? text : faint
  g.font = '100 40px sans-serif'
  const bpm = s.heart?.bpm ? String(Math.round(s.heart.bpm)) : '–'
  g.fillText(bpm, hx + 34, hy + 14)
  const bw = g.measureText(bpm).width
  g.font = '300 14px sans-serif'; g.fillStyle = dim
  g.fillText(t('muse_bpm'), hx + 40 + bw, hy + 14)
  // breathing, the pulse against the start, the oxygen's direction (Muse lab plan MS5; never a %)
  if (s.ppg_live) {
    const br = s.breath?.rate != null ? t('muse_breath', Math.round(s.breath.rate)) : t('muse_breath_finding')
    const o = s.heart?.oxygen_trend
    const ox = t(o == null ? 'muse_oxygen_learning' : o > 0.06 ? 'muse_oxygen_up' : o < -0.06 ? 'muse_oxygen_down' : 'muse_oxygen_steady')
    const pr = s.heart?.pulse_rel != null ? t('muse_pulse_rel', Math.round(s.heart.pulse_rel * 100)) + '  ·  ' : ''
    g.fillText(br, hx - 20, hy - 46)
    g.fillText(pr + ox, hx - 20, hy - 28)
  }
  // pulse wave
  const px = narrow ? W * 0.5 : W * 0.66, py = hy + 30, pw = W - px - 8, ph = 30
  let lo = Infinity, hi = -Infinity
  for (const v of buf.pulse) { lo = Math.min(lo, v); hi = Math.max(hi, v) }
  if (hi - lo > 1e-6) {
    g.strokeStyle = s.heart?.locked ? heart : dim; g.lineWidth = 1.5; g.beginPath()
    for (let i = 0; i < P; i++) {
      const v = buf.pulse[(buf.pulsePos + i) % P], x = px + pw * i / (P - 1), y = py + ph - (v - lo) / (hi - lo) * ph
      i ? g.lineTo(x, y) : g.moveTo(x, y)
    }
    g.stroke()
  }

  // Bottom: horizon, calm, focus.
  const by = H - 30, learning = s.baseline_left_s > 0
  const ox = 22
  g.strokeStyle = dim; g.lineWidth = 2; g.beginPath(); g.arc(ox, by, 16, 0, 2 * Math.PI); g.stroke()
  g.save(); g.beginPath(); g.arc(ox, by, 14, 0, 2 * Math.PI); g.clip()
  g.translate(ox, by); g.rotate(-(s.pose?.roll || 0) * Math.PI / 180)
  const dy = Math.max(-16, Math.min(16, (s.pose?.pitch || 0) / 45 * 16))
  g.strokeStyle = css('--a5'); g.beginPath(); g.moveTo(-30, dy); g.lineTo(30, dy); g.stroke(); g.restore()
  const gauge = (label, v, x, w) => {
    g.fillStyle = dim; g.fillText(label, x, by - 8)
    g.fillStyle = faint; g.fillRect(x, by + 2, w, 3)
    g.fillStyle = learning ? dim : text
    g.fillRect(x, by + 1, w * (learning ? 1 - s.baseline_left_s / 30 : v), 5)
  }
  const gw = Math.min(180, (W - 80) / 2 - 30)
  gauge(t('muse_calm'), s.calm || 0, 56, gw)
  gauge(t('muse_focus'), s.focus || 0, 56 + gw + 30, gw)
}

/** The fit row above the canvas: one dot per electrode, lit when its contact is good. */
const FitRow = ({ s }) => html`<div class="musefit">${EEG.map((n, i) => {
  const f = s?.fit?.[i]?.fit || 'off'
  return html`<span class=${'f-' + f}><i />${n}</span>`
})}${s?.battery_pct != null && html`<span class="bat">${Math.round(s.battery_pct)}%</span>`}</div>`

// ---- Unwind's profiles (Muse plan v2, MU3): names on the wall, history per person --------------

const LENGTHS = ['adaptive', '5', '8', '12']
const lengthText = l => l === 'adaptive' ? t('relax_length_adaptive', 12) : t('relax_length_fixed', +l)
const day = ms => new Date(ms).toLocaleDateString(undefined, { weekday: 'short', day: 'numeric', month: 'short' })
const n1 = v => v == null ? '–' : (Math.round(v * 10) / 10).toString()

function Profiles({ unit, toast }) {
  const [book, setBook] = useState(null)
  const [name, setName] = useState('')
  const [open, setOpen] = useState(null)
  const [hist, setHist] = useState([])
  const load = () => api(on(unit, '/api/muse/profiles')).then(setBook).catch(e => toast(e.message))
  useEffect(() => { if (unit) load() }, [unit])
  useEffect(() => {
    if (!open) { setHist([]); return }
    api(on(unit, '/api/muse/sessions?' + new URLSearchParams({ profile: open, app: 'unwind', limit: 30 })))
      .then(r => setHist((r.sessions || []).slice().reverse())).catch(e => toast(e.message))
  }, [open, book])
  const act = async (path, args) => {
    try { setBook(await post(on(unit, path + '?' + new URLSearchParams(args)))) } catch (e) { toast(e.message) }
  }
  const add = () => { if (name.trim()) { act('/api/muse/profiles/add', { name: name.trim() }); setName('') } }
  const rename = p => { const n = prompt(t('relax_rename'), p.name); if (n && n.trim() && n !== p.name) act('/api/muse/profiles/rename', { id: p.id, name: n.trim() }) }
  const del = p => { if (confirm(t('relax_delete_confirm', p.name))) { act('/api/muse/profiles/delete', { id: p.id }); if (open === p.id) setOpen(null) } }
  const start = async id => { try { await post(on(unit, '/api/muse/relax?' + new URLSearchParams({ profile: id }))); toast(t('muse_shown')) } catch (e) { toast(e.message) } }
  if (!book) return null
  const ps = book.profiles || []
  return html`<section class="museprofiles">
    <h2>${t('relax_profiles')}</h2>
    <p class="sub">${t('relax_profiles_sub')}</p>
    ${ps.map(p => html`<div class="mprof">
      <div class="mprow">
        <i class="dot" style=${`background: var(--a${p.accent})`} />
        <button class="link" onClick=${() => setOpen(open === p.id ? null : p.id)}>${p.name}</button>
        <span class="sub">${p.sessions ? t('relax_sessions_web', p.sessions, day(p.last_ms)) : t('relax_never')}</span>
        <span class="grow" />
        <select value=${p.length} onChange=${e => act('/api/muse/profiles/set', { id: p.id, length: e.target.value })}>
          ${LENGTHS.map(l => html`<option value=${l}>${lengthText(l)}</option>`)}</select>
        <select value=${p.look || 'ferro'} onChange=${e => act('/api/muse/profiles/set', { id: p.id, look: e.target.value })}>
          <option value="ferro">${t('relax_look_ferro')}</option><option value="chrome">${t('relax_look_chrome')}</option><option value="ink">${t('relax_look_ink')}</option></select>
        <select value=${p.accent} onChange=${e => act('/api/muse/profiles/set', { id: p.id, accent: e.target.value })}
          style=${`color: var(--a${p.accent})`}>
          ${[0, 1, 2, 3, 4, 5].map(a => html`<option value=${a} style=${`color: var(--a${a})`}>●</option>`)}</select>
        <button class="btn" onClick=${() => start(p.id)}>${t('relax_start_wall')}</button>
        <button class="btn" onClick=${() => rename(p)}>${t('relax_rename')}</button>
        <button class="btn" onClick=${() => del(p)}>${t('relax_delete')}</button>
      </div>
      ${open === p.id && html`<table class="mhist">
        <tr><th>${t('relax_col_when')}</th><th>${t('relax_col_min')}</th><th>${t('relax_heart')}</th><th>${t('relax_tension')}</th>
          <th>${t('relax_sync')}</th><th>${t('relax_deep')}</th></tr>
        ${hist.map(h => html`<tr><td>${day(h.start)}</td><td>${n1(h.dur_s / 60)}</td>
          <td>${h.hr_start != null && h.hr_end != null ? `${Math.round(h.hr_start)} → ${Math.round(h.hr_end)}` : '–'}</td>
          <td>${h.tension_drop != null ? `${-Math.round(h.tension_drop * 100)} %` : '–'}</td><td>${n1(h.sync_min)}</td><td>${n1(h.deep_min)}</td></tr>`)}
        ${!hist.length && html`<tr><td colspan="6" class="sub">${t('relax_never')}</td></tr>`}
      </table>`}
    </div>`)}
    ${ps.length < (book.max || 12) && html`<div class="mprow">
      <input value=${name} maxlength="24" placeholder=${t('relax_name_hint')} onInput=${e => setName(e.target.value)}
        onKeyDown=${e => e.key === 'Enter' && add()} />
      <button class="btn" disabled=${!name.trim()} onClick=${add}>${t('relax_add')}</button>
      <span class="grow" />
      <button class="btn" onClick=${() => start('guest')}>${t('relax_start_guest')}</button>
    </div>`}
  </section>`
}

export function Muse({ toast, cluster }) {
  const walls = cluster?.walls || []
  const [unit, setUnit] = useState(null)
  const [found, setFound] = useState(false)
  const [scan, setScan] = useState(0)
  const [s, setS] = useState(null)
  const [err, setErr] = useState('')
  const cv = useRef(null)
  const buf = useRef(makeBuf())

  // Which projector has the headband: the first that is streaming or connected, else the first paired.
  useEffect(() => {
    let live = true
    Promise.all(walls.filter(w => w.online).map(w => api(on(w.unit_id, '/api/muse')).then(r => [w.unit_id, r]).catch(() => null)))
      .then(xs => {
        if (!live) return
        const ok = xs.filter(Boolean).filter(([, r]) => r.state && r.state !== 'no_headband')
        const rank = st => ({ streaming: 0, idle: 1, connecting: 2 })[st] ?? 3
        ok.sort((a, b) => rank(a[1].state) - rank(b[1].state))
        setUnit(ok[0]?.[0] || null); setFound(true)
      })
    return () => { live = false }
  }, [walls.map(w => w.unit_id + w.online).join(), scan])

  useEffect(() => {
    if (!unit) return
    const stop = { v: false }
    buf.current = makeBuf()
    ;(async () => {
      while (!stop.v) {
        if (document.hidden) { await new Promise(r => setTimeout(r, 1000)); continue }
        try { const e = await stream(unit, buf.current, stop); if (e) setErr(e) } catch (e) { setErr(e.message) }
        if (!stop.v) await new Promise(r => setTimeout(r, 2000))
      }
    })()
    let raf = 0, last = 0
    const frame = now => {
      if (cv.current) draw(cv.current, buf.current, now)
      if (now - last > 500) { last = now; setS(buf.current.s) }
      raf = requestAnimationFrame(frame)
    }
    raf = requestAnimationFrame(frame)
    return () => { stop.v = true; cancelAnimationFrame(raf) }
  }, [unit])

  const act = async (path, msg, u = unit) => { try { await post(on(u, path)); if (msg) toast(msg) } catch (e) { toast(e.message) } }
  // No band anywhere: a pretend one on the first wall that answers (same pipeline as the real band).
  const demoOn = async () => { const w = walls.find(x => x.online); if (!w) return; await act('/api/muse/demo?on=1', '', w.unit_id); setScan(x => x + 1) }
  const demoOff = async () => { await act('/api/muse/demo?on=0'); setUnit(null); setS(null); setScan(x => x + 1) }
  // Unwind's people live on the unit with the headband; without one found, on the first wall that answers
  const home = walls.find(w => w.online)?.unit_id
  // `?me` = the code on a wall's "Who is wearing the band?": the name goes to that wall, the one serving this page
  const me = new URLSearchParams(location.hash.split('?')[1] || '').has('me') && walls.find(w => w.unit === 'self')?.unit_id
  const people = me || unit || home
  const state = s?.state
  const note = !found ? '' : !unit ? t('muse_no_headband')
    : state === 'connecting' ? t('muse_connecting') : state === 'unsupported' ? t('muse_unsupported')
    : s && !s.eeg_live ? t('muse_waiting') : s?.upside_down ? t('muse_upside_down') : s?.humming ? t('muse_humming') : err

  return html`<div class="musepage">
    <div class="top"><div><h1>${t('muse_title')}</h1><p class="sub">${t('muse_sub')}</p></div>
      ${unit && html`<div class="row">
        <button class="btn" onClick=${() => act('/api/muse/open', t('muse_shown'))}><${Icon} name="HEADBAND" size=${18} /> ${t('muse_show_wall')}</button>
        <button class="btn" disabled=${!s?.eeg_live} onClick=${() => s?.recording ? act('/api/muse/stop', t('muse_rec_saved')) : act('/api/muse/record?s=600', t('muse_rec_started_web'))}>
          ${s?.recording ? t('muse_stop') : t('muse_record')}</button>
        <button class="btn" disabled=${!s?.eeg_live} onClick=${() => act('/api/muse/baseline')}>${t('muse_rebaseline')}</button>
        ${s?.demo && html`<button class="btn" onClick=${demoOff}>${t('muse_demo_off')}</button>`}
      </div>`}
      ${found && !unit && html`<button class="btn" onClick=${demoOn}>${t('muse_demo_on')}</button>`}</div>
    ${people && html`<${Profiles} unit=${people} toast=${toast} />`}
    ${unit && html`<${FitRow} s=${s} />`}
    ${note && html`<p class="sub">${note}</p>`}
    ${unit && html`<canvas ref=${cv} class="musecv" />`}
  </div>`
}
