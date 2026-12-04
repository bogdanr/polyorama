import { html, useState, useEffect, useRef } from '../../vendor/preact-htm.js'
import { api, post, on } from '../core/api.js'
import { t, has } from '../core/i18n.js'
import { Dialog, accentVar } from '../core/ui.js'
import { Switch } from '../core/controls.js'

// ---- Pad Live on the web (SMC-PAD plan PD6) -------------------------------------------------------
// The sibling of the wall's Pad Live (agent launcher/MidiLiveActivity): a MIDI device drawn from its
// profile's layout (GET /api/midi/state), live from the `midi` events (relayed by app.js as
// `polyorama-midi`). Pads fill to the velocity they were hit with and fade out, knobs show their arc
// and number, buttons light while held, PAD BANK shows the bank. Beside it, as on the wall: the
// checklist (from the moment the sheet opened), the pad lights' status and the last six messages,
// decoded and in hex, the ones no element explains in the alert colour with their count. "Show on
// the wall" opens Pad Live on the device's projector (POST /api/midi/live), where its pads also play.

const FADE_MS = 600      // a pad's fill fades out over this after its release (wall: FILL_FADE_MS)
const FLASH_MS = 140     // a hit shorter than a frame still shows
const LOG = 6
const NOTES = ['C', 'C♯', 'D', 'D♯', 'E', 'F', 'F♯', 'G', 'G♯', 'A', 'A♯', 'B']
const noteName = n => NOTES[n % 12] + (Math.floor(n / 12) - 1)
const ROLE = { prev: 'midilive_b_prev', next: 'midilive_b_next', play: 'midilive_b_play', stop: 'midilive_b_stop', record: 'midilive_b_record' }
const STATUS = { note_on: 0x90, note_off: 0x80, poly_pressure: 0xA0, cc: 0xB0, program: 0xC0, pressure: 0xD0, bend: 0xE0 }

/** Live `midi` events: f(data, unit). */
export function useMidiEvents(f) {
  const ref = useRef(f)
  ref.current = f
  useEffect(() => {
    const h = e => ref.current(e.detail.data, e.detail.unit)
    addEventListener('polyorama-midi', h)
    return () => removeEventListener('polyorama-midi', h)
  }, [])
}

const stateOf = d => api(on(d.unit, '/api/midi/state?addr=' + encodeURIComponent(d.addr)))
const numOf = (e, bank) => Array.isArray(e.num) ? (e.num[bank] ?? e.num[0]) : e.num
/** A pad's colour is its row's accent (pads 1-4 cyan, 5-8 amber, …, wall D12); the rest take the projector's. */
const colourOf = (e, wall) => e.kind === 'pad' ? `var(--a${Math.floor(e.slot / 4) % 6})` : wall

/** The bytes as sent; an older wall's event has no `hex`: rebuilt from what it says. */
function hexOf(m) {
  if (m.hex) return m.hex
  const st = STATUS[m.kind], h = b => b.toString(16).toUpperCase().padStart(2, '0')
  if (st == null) return { start: 'FA', continue: 'FB', stop: 'FC' }[m.kind] || ''
  const s = h(st | ((m.ch || 1) - 1))
  if (m.kind === 'bend') return `${s} ${h(m.value & 127)} ${h(m.value >> 7)}`
  if (m.kind === 'program' || m.kind === 'pressure') return `${s} ${h(m.num >= 0 ? m.num : m.value)}`
  return `${s} ${h(m.num)} ${h(m.value)}`
}

/** "Pad 5 · note 40 · vel 100 · ch 10", "Knob 3 · CC 32 = 64 · ch 1", "Unknown · CC 99 = 1 · ch 1" (the wall's words). */
function describe(m, el) {
  const who = !el && !m.unknown ? null : !el ? t('midilive_unknown')
    : el.kind === 'pad' ? t('midilive_pad', el.slot + 1) : el.kind === 'knob' ? t('midilive_knob', el.slot + 1)
      : el.kind === 'key' ? noteName(m.num) : ROLE[el.role] ? t(ROLE[el.role]) : el.label
  const v = m.value - 8192
  const what = m.kind === 'note_on' ? t('midilive_note_on', m.num, m.value) : m.kind === 'note_off' ? t('midilive_note_off', m.num)
    : m.kind === 'cc' ? t('midilive_cc', m.num, m.value) : m.kind === 'program' ? t('midilive_program', m.num)
      : m.kind === 'bend' ? t('midilive_bend').replace('%1$+d', (v > 0 ? '+' : '') + v)
        : m.kind === 'pressure' || m.kind === 'poly_pressure' ? t('midilive_pressure', m.value)
          : ['start', 'continue', 'stop'].includes(m.kind) ? t('midilive_' + m.kind) : m.kind === 'sysex' ? (m.text || 'sysex') : m.kind
  const ch = m.ch > 0 ? ' · ' + t('midilive_ch', m.ch) : ''
  return who == null ? what + ch : `${who} · ${what}${ch}`
}

// ---- the device, drawn from its profile --------------------------------------------------------------

function Pad({ e, i, s, tried, now, wall, banks }) {
  const c = colourOf(e, wall)
  const lit = !!s && (s.down || now - s.at < FLASH_MS)
  const m = Math.min(e.w, e.h), r = m * 0.1, fs = m * (e.kind === 'key' ? 0.3 : 0.24)
  const vel = s?.vel ? Math.max(s.vel, 8) : 0
  const top = e.y + e.h - e.h * vel / 127
  const pad = m * 0.08
  const bank = s?.bank || 0
  const num = numOf(e, tried ? bank : 0)
  const ink = tried ? 'var(--text)' : 'var(--dim)'
  // the velocity while the pad is held or fading, as on the wall
  const showVel = s?.vel > 0 && (s.down || now - s.at < FADE_MS)
  // the lines printed on the pad (the SMC-PAD's SHIFT functions), small at its top-left, as on the case
  const pr = e.print || [], pfs = m * 0.105
  const texts = (fill, printFill) => e.kind === 'key'
    ? fs * 2 < e.w && html`<text x=${e.x + e.w / 2} y=${e.y + e.h - fs * 0.7} text-anchor="middle" font-size=${fs} fill=${fill}>${noteName(num)}</text>`
    : html`<text x=${e.x + pad} y=${e.y + e.h - pad} font-size=${fs} fill=${fill}>${num}</text>
      ${tried && bank > 0 && banks.length > 1 && html`<text x=${e.x + e.w - pad} y=${e.y + pad + fs * 0.8} text-anchor="end" font-size=${fs} fill=${fill}>${banks[bank] || ''}</text>`}
      ${showVel && html`<text x=${e.x + e.w - pad} y=${e.y + e.h - pad} text-anchor="end" font-size=${fs} fill=${fill}>${s.vel}</text>`}
      ${pr.map((l, k) => html`<text class="mlprint" x=${e.x + pad} y=${e.y + pad + pfs * (0.9 + k * 1.25)} font-size=${pfs} fill=${printFill}>${l}</text>`)}`
  return html`<g class=${'mlpad' + (lit ? ' down' : '')} data-id=${e.id}>
    <rect class="mlline mlpadrest" x=${e.x + 0.5} y=${e.y + 0.5} width=${e.w - 1} height=${e.h - 1} rx=${r}
      stroke=${s?.down ? c : tried ? 'var(--lit)' : 'var(--rest)'} />
    ${texts(ink, 'var(--printed)')}
    ${vel > 0 && html`<g class="mlfill" style=${{ opacity: lit ? 1 : 0, transition: lit ? 'none' : `opacity ${FADE_MS}ms ease-out` }}>
      <clipPath id=${'mlc' + i}><rect x=${e.x} y=${top} width=${e.w} height=${e.y + e.h - top} /></clipPath>
      <g clip-path=${`url(#mlc${i})`}><rect x=${e.x} y=${e.y} width=${e.w} height=${e.h} rx=${r} fill=${c} />${texts('#000', 'rgba(0,0,0,.5)')}</g></g>`}
  </g>`
}

/** A point on a knob's ring: 0 at 135° (bottom-left), 127 at 405° (bottom-right), clockwise as on the wall. */
const onRing = (cx, cy, rad, v) => { const a = (135 + 270 * v) * Math.PI / 180; return [cx + rad * Math.cos(a), cy + rad * Math.sin(a)] }
const arc = (cx, cy, rad, v) => {
  const [x0, y0] = onRing(cx, cy, rad, 0), [x1, y1] = onRing(cx, cy, rad, v)
  return `M${x0.toFixed(2)} ${y0.toFixed(2)}A${rad} ${rad} 0 ${270 * v > 180 ? 1 : 0} 1 ${x1.toFixed(2)} ${y1.toFixed(2)}`
}

/** A knob: a dark cap in its value ring (0 bottom-left, 127 bottom-right), its printed number in the cap, its value while turned. */
function Knob({ e, s, tried, now, wall }) {
  const cx = e.x + e.w / 2, cy = e.y + e.h / 2, rad = Math.min(e.w, e.h) / 2
  const known = s != null && s.value != null
  const v = known ? Math.min(127, Math.max(0, s.value)) / 127 : 0
  const moving = known && now - s.at < FADE_MS
  const [px, py] = onRing(cx, cy, rad, v)
  const label = known ? String(s.value) : e.label || String(e.slot + 1)
  // three digits or a short label inside the cap
  const fs = Math.min(Math.min(e.w, e.h) * 0.34, rad * 1.3 / (Math.max(3, label.length) * 0.56))
  return html`<g class=${'mlknob' + (moving ? ' moving' : '')} data-id=${e.id}>
    <circle class="mlcap" cx=${cx} cy=${cy} r=${rad * 0.74} />
    <path class="mlline" d=${arc(cx, cy, rad, 1)} stroke="var(--faint)" />
    ${known && v > 0 && html`<path class="mlline mlarc" d=${arc(cx, cy, rad, v)} stroke=${moving ? wall : tried ? 'var(--lit)' : 'var(--dim)'} />`}
    ${known && html`<circle cx=${px} cy=${py} r=${rad * 0.15} fill=${moving ? wall : tried ? 'var(--text)' : 'var(--dim)'} />`}
    <text x=${cx} y=${cy + fs * 0.36} text-anchor="middle" font-size=${fs} fill=${tried ? 'var(--text)' : 'var(--dim)'}>${label}</text>
  </g>`
}

/** What is printed on the case under a knob (RATE, SWING, TEMPO, LATCH on the SMC-PAD), boxed as it is printed. */
function Caption({ e }) {
  const fs = Math.min(e.w, e.h) * 0.2, w = e.caption.length * fs * 0.66 + fs * 1.1, h = fs * 1.5
  const cx = e.x + e.w / 2, y = e.y + e.h + fs * 0.55
  return html`<g class="mlcaption" aria-hidden="true">
    <rect x=${cx - w / 2} y=${y} width=${w} height=${h} rx=${fs * 0.35} />
    <text x=${cx} y=${y + h * 0.72} text-anchor="middle" font-size=${fs}>${e.caption}</text>
  </g>`
}

/** A button's words as printed, in at most two lines ("KNOB" "BANK"). */
const lines = label => { const w = label.split(' '); return w.length < 2 ? [label] : [w.slice(0, Math.ceil(w.length / 2)).join(' '), w.slice(Math.ceil(w.length / 2)).join(' ')] }

function Button({ e, s, tried, wall, bankName }) {
  const testable = e.type !== 'none'
  const held = !!s?.down
  const h = e.h, y = e.y
  const cx = e.x + e.w / 2, cy = y + h / 2, u = Math.min(h, e.w) * 0.26, rx = Math.min(h, e.w) * 0.22
  const ink = held ? '#000' : !testable ? 'var(--dim)' : tried ? 'var(--text)' : 'var(--dim)'
  const fs = Math.min(h, e.w) * 0.55
  // printed words where they fit: SHIFT, NOTE REPEAT, KNOB BANK, BT (an icon for the transport)
  const words = (ls, size) => html`<text class="mlbtntext" x=${cx} y=${cy - (ls.length - 1) * size * 0.55 + size * 0.36} text-anchor="middle" font-size=${size} fill=${ink}>${
    ls.map((l, k) => html`<tspan x=${cx} dy=${k ? size * 1.1 : 0}>${l}</tspan>`)}</text>`
  const printed = ls => { const longest = Math.max(...ls.map(l => l.length)); return words(ls, Math.min(h * 0.34, e.w * 0.84 / (longest * 0.62))) }
  const icon = {
    prev: html`<path class="mlline" d=${`M${cx + u * 0.5} ${cy - u}L${cx - u * 0.5} ${cy}L${cx + u * 0.5} ${cy + u}`} stroke=${ink} />`,
    next: html`<path class="mlline" d=${`M${cx - u * 0.5} ${cy - u}L${cx + u * 0.5} ${cy}L${cx - u * 0.5} ${cy + u}`} stroke=${ink} />`,
    play: html`<path d=${`M${cx - u * 0.7} ${cy - u}L${cx + u} ${cy}L${cx - u * 0.7} ${cy + u}Z`} fill=${ink} />`,
    // printed on the pad as two bars
    stop: html`<rect x=${cx - u * 0.8} y=${cy - u} width=${u * 0.55} height=${u * 2} rx=${u * 0.1} fill=${ink} /><rect x=${cx + u * 0.25} y=${cy - u} width=${u * 0.55} height=${u * 2} rx=${u * 0.1} fill=${ink} />`,
    record: html`<circle cx=${cx} cy=${cy} r=${u} fill=${held ? '#000' : 'var(--alert)'} />`,
    bank: html`<text x=${cx} y=${cy + fs * 0.36} text-anchor="middle" font-size=${fs} fill="var(--text)">${bankName}</text>`,
  }[e.role] || (e.label && printed(lines(e.label)))
  return html`<g class=${'mlbtn' + (held ? ' down' : '')} data-id=${e.id}>
    <rect class="mlline mlbtnrest" x=${e.x + 0.4} y=${y + 0.4} width=${e.w - 0.8} height=${h - 0.8} rx=${rx}
      style=${held ? `fill:${wall}` : ''} stroke=${held ? wall : !testable ? 'var(--faint)' : tried ? 'var(--lit)' : 'var(--rest)'} />
    ${icon}
  </g>`
}

/** The device's case under its elements: a dark plate with rounded corners, its model's name small at the top-left. */
function Plate({ body, W, H }) {
  if (!body) return null
  const fs = Math.min(W, H) * 0.03, m = Math.max(body.radius * 0.8, fs)
  return html`<g class="mlplate" aria-hidden="true">
    <rect x="0" y="0" width=${W} height=${H} rx=${body.radius || 0} />
    ${body.label && html`<text x=${m} y=${m + fs * 0.6} font-size=${fs}>${body.label}</text>`}
  </g>`
}

function Device({ lay, M, now, wall, name }) {
  const [W, H] = lay.size || [100, 100]
  const bankName = (lay.banks || ['A'])[M.bank] || 'A'
  return html`<svg class="mlsvg" viewBox=${`-1 -1 ${W + 2} ${H + 2}`} role="img" aria-label=${name}>
    <${Plate} body=${lay.body} W=${W} H=${H} />
    ${lay.elements.filter(e => e.caption).map(e => html`<${Caption} key=${'cap' + e.id} e=${e} />`)}
    ${lay.elements.map((e, i) => {
      const s = M.els[e.id], tried = M.tried.has(e.id)
      return e.kind === 'knob' ? html`<${Knob} key=${e.id} e=${e} s=${s} tried=${tried} now=${now} wall=${wall} />`
        : e.kind === 'button' ? html`<${Button} key=${e.id} e=${e} s=${s} tried=${tried} wall=${wall} bankName=${bankName} />`
          : html`<${Pad} key=${e.id} e=${e} i=${i} s=${s} tried=${tried} now=${now} wall=${wall} banks=${lay.banks || ['A']} />`
    })}
  </svg>`
}

// ---- beside it -------------------------------------------------------------------------------------

function Checklist({ lay, M, now, wall }) {
  const testable = lay.elements.filter(e => e.type !== 'none')
  const tested = testable.filter(e => M.tried.has(e.id)).length
  const all = !lay.generic && tested === testable.length && tested > 0
  const text = lay.generic ? t('midilive_seen', lay.elements.filter(e => e.kind === 'key' || e.kind === 'pad').length, lay.elements.filter(e => e.kind === 'knob').length)
    : all ? t('midilive_all', testable.length) : tested === 0 ? t('midilive_try') : t('midilive_tested', tested, testable.length)
  // a dot per element that sends something, a gap between the kinds (knobs, buttons, pads), as on the wall
  const groups = []
  for (const e of testable) { if (!groups.length || groups[groups.length - 1][0].kind !== e.kind) groups.push([]); groups[groups.length - 1].push(e) }
  return html`<div class=${'mlcheck' + (all ? ' all' : '')}>
    <p class="mlcount" aria-live="polite">${text}</p>
    ${!lay.generic && html`<div class="mldots" aria-hidden="true">${groups.map(g => html`<span>${g.map(e => {
      const s = M.els[e.id], hot = s && M.tried.has(e.id) && (s.down || now - s.at < 200)
      return html`<i key=${e.id} class=${(M.tried.has(e.id) ? 'on' : '') + (hot ? ' hot' : '')} style=${hot ? `background:${wall}` : ''} />`
    })}</span>`)}</div>`}
  </div>`
}

function Log({ lay, M, wall }) {
  const byId = Object.fromEntries(lay.elements.map(e => [e.id, e]))
  return html`<div class="mllog">
    <h3>${t('midilive_messages')}${M.unknown > 0 && html`<span class="mlunknown">${t('midilive_unknown_n', M.unknown)}</span>`}</h3>
    ${M.log.length === 0 ? html`<p class="muted mlempty">${t('midilive_empty')}</p>`
      : html`<ol>${M.log.map((m, k) => {
        const el = m.element && byId[m.element]
        return html`<li key=${m.seq} class=${(m.unknown ? 'bad' : '') + (k === 0 ? ' new' : '')}>
          <i style=${`background:${m.unknown ? 'var(--alert)' : el ? colourOf(el, wall) : 'var(--dim)'}`} />
          <span class="mltext">${describe(m, el)}</span><code>${hexOf(m)}</code></li>`
      })}</ol>`}
  </div>`
}

/** The pad lights (PD7): off, connecting, on, or unavailable and why (a reason code, its words in the strings). */
const lights = led => {
  const st = led?.status || 'off'
  if (st === 'unavailable') {
    const why = led.reason && has('midilive_led_reason_' + led.reason) ? t('midilive_led_reason_' + led.reason) : (led.reason || '?')
    return t('midilive_lights', t('midilive_led_unavailable', why))
  }
  if (st === 'off' && led?.reason === 'setting') return t('midilive_lights', t('midilive_led_off_setting'))
  return t('midilive_lights', t('midilive_led_' + (['off', 'connecting', 'on'].includes(st) ? st : 'off')))
}

const fresh = () => ({ els: {}, tried: new Set(), bank: 0, unknown: 0, log: [], seq: 0 })

/**
 * The live sheet of MIDI device [d] (a Connections device: addr, unit, name), on projector [p];
 * [chip] is that projector as Connections draws it.
 */
export function MidiLive({ d, p, chip, toast, onClose }) {
  const [st, setSt] = useState(null)          // GET /api/midi/state for this device
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const [, setTick] = useState(0)
  const M = useRef(fresh())
  const dev = st?.devices?.[0] || null
  const devRef = useRef(null)
  devRef.current = dev
  const frame = useRef(0), settle = useRef(0), again = useRef(0)
  const redraw = () => {
    if (!frame.current) frame.current = requestAnimationFrame(() => { frame.current = 0; setTick(x => x + 1) })
    // once the flash and the fades are over, once more, so they end where they should
    clearTimeout(settle.current); settle.current = setTimeout(() => setTick(x => x + 1), FADE_MS + 30)
  }
  const load = async () => {
    try {
      const s = await stateOf(d)
      const first = !devRef.current && s?.devices?.[0]
      if (first) {
        // what the hub already knows: the knobs' positions, the bank (the checklist counts from now)
        const x = s.devices[0]
        for (const [id, v] of Object.entries(x.values || {})) M.current.els[id] = { value: v, vel: 0, down: false, at: -1e9, bank: 0 }
        M.current.bank = x.bank || 0
        api(on(d.unit, '/api/midi/log?addr=' + encodeURIComponent(d.addr) + '&n=' + LOG)).then(r => {
          if (M.current.log.length) return
          const lines = (r?.lines || []).slice(-LOG).reverse()
          M.current.log = lines.map(l => ({ ...l, unknown: !l.element && !x.generic && l.kind !== 'sysex', seq: ++M.current.seq }))
          redraw()
        }).catch(() => {})
      }
      setSt(s); setError('')
    } catch (e) { setError(e.status === 404 ? t('midilive_no_api') : e.message) }
  }
  useEffect(() => {
    load()
    const id = setInterval(load, 5000)   // Pad Live on the wall, the link, a profile that grew
    return () => { clearInterval(id); clearTimeout(settle.current); clearTimeout(again.current); cancelAnimationFrame(frame.current) }
  }, [d.addr, d.unit])

  useMidiEvents((m, u) => {
    if (u !== d.unit || m.addr !== d.addr) return
    const x = devRef.current, lay = x?.layout
    // the pad's pressure (aftertouch: one value for every pad held) is known but no element: it fills the pads held
    const after = m.element === 'aftertouch'
    const el = m.element && !after && lay?.elements.find(e => e.id === m.element)
    // a device the hub had not drawn yet, or a generic one that learnt a key: its layout again
    if (!x || (m.element && !el && !after)) { clearTimeout(again.current); again.current = setTimeout(load, 150) }
    const S = M.current, now = performance.now()
    if (after) { for (const s of Object.values(S.els)) if (s.down) { s.vel = m.value; s.at = performance.now() } }
    else if (m.element) {
      const s = S.els[m.element] || (S.els[m.element] = { value: 0, vel: 0, down: false, at: 0, bank: 0 })
      s.at = now
      if (m.kind === 'note_on') { s.down = true; s.vel = m.value; s.value = m.value; s.bank = m.bank || 0; if ((el?.kind || 'pad') === 'pad') S.bank = m.bank || 0 }
      else if (m.kind === 'note_off') { s.down = false; s.value = 0 }
      else if (el?.kind === 'button') { s.down = m.value > 0; s.value = m.value }
      else s.value = m.value
      S.tried.add(m.element)
    }
    // only a written profile has unknowns: a generic device's bend is no element, not a fault (D18)
    const unknown = !m.element && x != null && !x.generic
    if (unknown) S.unknown++
    S.log = [{ ...m, unknown, seq: ++S.seq }, ...S.log].slice(0, LOG)
    redraw()
  })

  const wall = accentVar(p?.wall ?? 0)
  const show = async open => {
    setBusy(true)
    try {
      await post(on(d.unit, '/api/midi/live'), open ? { addr: d.addr } : { open: 0 })
      if (open) toast?.(t('midilive_shown'))
      await load()
    } catch (e) { toast?.(e.message, true) } finally { setBusy(false) }
  }
  const lay = dev?.layout
  const aspect = lay?.size ? lay.size[0] / lay.size[1] : 1
  // a written landscape device (an SMC-PAD) large beside the list; a keyboard drawn from what it sent (a row of keys) above it
  const side = aspect > 1.2 && !lay?.generic, wide = aspect > 1.2 && !side
  const now = performance.now()
  const link = !dev ? '' : t({ ble: 'pad_link_bt', usb: 'pad_link_usb' }[dev.transport] || 'midilive_link_test')
  const sub = !dev ? '' : !dev.connected ? t('midilive_off') : lay?.banks?.length > 1 ? t('midilive_bank', lay.banks[M.current.bank] || 'A') : ''
  return html`<${Dialog} title=${d.name} onClose=${onClose} className="mldialog">
    <div class="mlbar">
      <div class="mlwhere">${chip}<span class=${'mlsub' + (dev && !dev.connected ? ' bad' : '')}>${[link, sub].filter(Boolean).join(' · ')}</span></div>
      <div class="mlactions">${dev?.live
        ? html`<span class="mlonwall"><i aria-hidden="true" />${t('midilive_on_wall')}</span>
          <button class="btn mlclose" disabled=${busy} onClick=${() => show(false)}>${t('midilive_close_wall')}</button>`
        : html`<button class="btn primary mlshow" disabled=${busy || !!error || (dev && !dev.connected)} title=${t('midilive_wall_hint')} onClick=${() => show(true)}>${t('midilive_show_wall')}</button>`}</div>
    </div>
    ${error ? html`<p class="conntest bad mlerror">${error}</p>`
      : !st ? html`<div class="mlbody"><div class="mldev skeleton" /></div>`
        : !lay ? html`<div class="mlwait"><p>${t('midilive_empty')}</p></div>`
          : html`<div class=${'mlbody' + (wide ? ' wide' : side ? ' side' : '')}>
            <div class="mldev"><${Device} lay=${lay} M=${M.current} now=${now} wall=${wall} name=${d.name} /></div>
            <div class="mlside">
              <${Checklist} lay=${lay} M=${M.current} now=${now} wall=${wall} />
              ${!lay.generic && html`<p class="mllights">${lights(dev.led)}</p>`}
              ${!lay.generic && lay.elements.some(e => e.role === 'prev') && lay.elements.some(e => e.role === 'next') && html`<p class="mllights mlhelp">${t('pad_help_hint')}</p>`}
              <${Log} lay=${lay} M=${M.current} wall=${wall} />
            </div>
          </div>`}
  </${Dialog}>`
}

/**
 * "Use as remote" in a MIDI device's sheet: the projector's `midi_remote` setting (a pad with a written
 * profile moves through the menu when no instrument is open, PD2). Only for such a device. An SMC-PAD also
 * gets "Pad lights", the projector's `pad_lights` setting (PD7: its pads in Polyorama's colours).
 */
export function MidiRemote({ d, toast }) {
  const [s, setS] = useState(null)
  useEffect(() => { let alive = true; stateOf(d).then(r => alive && setS(r)).catch(() => {}); return () => { alive = false } }, [d.addr, d.unit])
  const dev = s?.devices?.[0]
  if (!dev || dev.generic) return null
  const set = key => async v => {
    const was = s
    setS({ ...s, [key]: v })
    try { await post(on(d.unit, '/api/settings'), { [key]: v ? 'true' : 'false' }) } catch (e) { setS(was); toast?.(e.message, true) }
  }
  const lit = dev.profile === 'smc-pad' && 'pad_lights' in s
  return html`<div class="connfield mlremote">
    <div class="mlswitch"><span id="mlremote">${t('midilive_use_remote')}</span><${Switch} on=${s.midi_remote !== false} label=${t('midilive_use_remote')} onChange=${set('midi_remote')} /></div>
    <p class="muted">${t('note_midi_remote')}</p>
    ${lit && html`<div class="mlswitch"><span id="mlpadlights">${t('cs_pad_lights')}</span><${Switch} on=${s.pad_lights !== false} label=${t('cs_pad_lights')} onChange=${set('pad_lights')} /></div>
    <p class="muted">${t('note_pad_lights')}</p>`}</div>`
}
