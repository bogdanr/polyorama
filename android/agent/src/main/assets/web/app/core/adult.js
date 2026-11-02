import { html, useState, useEffect } from '../../vendor/preact-htm.js'
import { api, post, on, q, session } from './api.js'
import { t } from './i18n.js'
import { forgetRestricted } from './offline.js'

// ---- 18+ lock (adult lock plan v3) ---------------------------------------------------------------
// One state for the page (`GET /api/adult`): the shell loads it and refreshes it on every `adult`
// event; pages read it with useAdult(). While locked the projectors list nothing 18+, so a page
// only has to show the badge and, while unlocked, the 18+ toggle.

let state = null
const subs = new Set()
export const adultState = () => state
export const setAdult = s => { if (JSON.stringify(state) === JSON.stringify(s)) return; forgetRestricted(); state = s; for (const f of subs) f(s); dispatchEvent(new Event('polyorama-adult')) }
export const loadAdult = () => api('/api/adult').then(s => { setAdult(s); return s })

export function useAdult() {
  const [s, set] = useState(state)
  useEffect(() => { subs.add(set); set(state); return () => subs.delete(set) }, [])
  return s
}

/** The 18+ badge of a labelled item (shown only while unlocked: locked, the item isn't listed). */
export const R18 = ({ on }) => on ? html`<span class="r18" title=${t('web_r18_mark')}>${t('web_r18')}</span>` : null

/**
 * The 18+ switch of one item: `scene:<id>`, `video:<file>` or `gallery:<slot>`. Only while unlocked
 * (a locked page can't see 18+ items, so it can't un-mark them either).
 */
export function R18Toggle({ k, on, toast, after }) {
  const a = useAdult()
  const [busy, setBusy] = useState(false)
  if (!a?.unlocked || (a.built_in || []).includes(k)) return null
  const flip = async () => {
    setBusy(true)
    try { setAdult(await post('/api/adult?action=label&' + new URLSearchParams({ key: k, on: on ? '0' : '1' }))); after && after() }
    catch (e) { toast && toast(e.message, true) } finally { setBusy(false) }
  }
  return html`<label class="r18toggle" title=${t('web_r18_mark_hint')}>
    <input type="checkbox" checked=${!!on} disabled=${busy} onChange=${flip} /> ${t('web_r18_mark')}</label>`
}

const why = e => {
  const m = e.message || ''
  if (m === 'pin_wrong') return t('pin_wrong')
  if (m.startsWith('pin_wait:')) return t('pin_wait', m.slice(9))
  if (m === 'pin_format') return t('pin_hint')
  return m
}
const digits = v => v.replace(/\D/g, '').slice(0, 6)

/**
 * The lock in the top bar: one click locks while 18+ is shown; while hidden it opens the PIN panel.
 * Changing the PIN lives in Settings → Room → Adult ([AdultPinCard]).
 */
export function AdultButton({ toast }) {
  const a = useAdult()
  const [open, setOpen] = useState(false)
  const [busy, setBusy] = useState(false)
  if (!a) return null
  const lock = async () => {
    setBusy(true)
    try { setAdult(await post('/api/adult', { action: 'lock' })); toast(t('flash_adult_locked')) }
    catch (e) { toast(e.message, true) } finally { setBusy(false) }
  }
  return html`<button class=${'btn small adultbtn' + (a.unlocked ? ' on' : '')} aria-pressed=${!!a.unlocked} disabled=${busy}
      title=${t(a.unlocked ? 'web_adult_lock_now' : 'web_adult_unlock')} onClick=${() => a.unlocked ? lock() : setOpen(true)}>
      ${a.unlocked ? '🔓' : '🔒'} ${t('web_r18')}</button>
    ${open && !a.unlocked && html`<${UnlockPanel} a=${a} onClose=${() => setOpen(false)} />`}`
}

const pinField = (v, set, label, autofocus = false) => html`<label class="adultfield"><span class="muted">${label}</span>
  <input type="password" inputmode="numeric" autocomplete="off" maxlength="6" autofocus=${autofocus} value=${v} onInput=${e => set(digits(e.target.value))} /></label>`

function UnlockPanel({ a, onClose }) {
  const [pin, setPin] = useState('')
  const [pin2, setPin2] = useState('')
  const [err, setErr] = useState('')
  const [busy, setBusy] = useState(false)
  const create = !a.pin_set
  const unlock = async e => {
    e.preventDefault()
    if (create && pin !== pin2) { setErr(t('pin_mismatch')); return }
    setBusy(true); setErr('')
    try { setAdult(await post('/api/adult', { action: 'unlock', pin })); onClose() }
    catch (x) { setErr(why(x)); setPin(''); setPin2('') } finally { setBusy(false) }
  }
  return html`<div class="sheet" onClick=${onClose}><div class="panel adultpanel" onClick=${e => e.stopPropagation()}>
    <div class="hd"><b>${t('web_adult_title')}</b><button class="btn small" onClick=${onClose}>✕</button></div>
    <form class="adultbody" onSubmit=${unlock}>
      <p class="muted">${t('web_adult_unlock_tip')}</p>
      ${create && html`<p class="muted">${t('web_adult_pin_create_tip')}</p>`}
      ${pinField(pin, setPin, t(create ? 'pin_create' : 'pin_enter'), true)}
      ${create && pinField(pin2, setPin2, t('pin_again'))}
      <div class="err-text">${err}</div>
      <button class="btn primary" disabled=${busy || !pin}>${t('web_adult_unlock')}</button>
    </form>
  </div></div>`
}

/** Settings → Room → Adult (listed only while 18+ is unlocked): change the 18+ PIN. */
export function AdultPinCard({ toast, Card }) {
  const a = useAdult()
  const [old, setOld] = useState('')
  const [pin, setPin] = useState('')
  const [pin2, setPin2] = useState('')
  const [err, setErr] = useState('')
  const [busy, setBusy] = useState(false)
  const change = async e => {
    e.preventDefault()
    if (pin !== pin2) { setErr(t('pin_mismatch')); return }
    setBusy(true); setErr('')
    try {
      setAdult(await post('/api/adult', { action: 'pin', old, pin }))
      toast(t('web_adult_pin_done')); setOld(''); setPin(''); setPin2('')
    } catch (x) { setErr(why(x)) } finally { setBusy(false) }
  }
  if (!a?.unlocked) return null
  return html`<${Card} icon="LOCK" title=${t('web_adult_pin_change')} hint=${t('web_adult_open_tip')}>
    <form class="adultbody" style="padding:0" onSubmit=${change}>
      ${pinField(old, setOld, t('web_adult_pin_old'))}
      ${pinField(pin, setPin, t('web_adult_pin_new'))}
      ${pinField(pin2, setPin2, t('pin_again'))}
      <div class="err-text">${err}</div>
      <div><button class="btn small primary" disabled=${busy || !pin || !old}>${t('web_adult_pin_change')}</button></div>
    </form>
  </${Card}>`
}

// ---- The night: headband + microphones readiness, the afterglow pictures (adult-muse plan v1) ----
// Settings → Room → Adult, for the owner only (nobody at the wall sets anything). Readiness says
// what is connected, never numbers about her. Pictures stay on the unit that read the room.

export function AdultNightCard({ toast, Card, cluster }) {
  const a = useAdult()
  const [units, setUnits] = useState([])
  const [busy, setBusy] = useState(false)
  const walls = (cluster?.walls || []).filter(w => w.online)
  const load = async () => {
    const out = []
    for (const w of walls) {
      try {
        const [s, p] = await Promise.all([api(on(w.unit_id, '/api/adult')), api(on(w.unit_id, '/api/adult/afterglow'))])
        out.push({ w, ready: s?.ready, pictures: p?.pictures || [] })
      } catch (e) { /* an older build or a locked member: nothing to show */ }
    }
    setUnits(out)
  }
  useEffect(() => { if (a?.unlocked) load() }, [a?.unlocked, walls.map(w => w.unit_id).join()])
  if (!a?.unlocked) return null
  const del = async (u, name) => {
    setBusy(true)
    try { await post(on(u, '/api/adult/afterglow' + (name ? '/' + name : '') + '?action=delete')) }
    catch (e) { toast(e.message, true) } finally { setBusy(false) }
  }
  const delAll = async () => {
    if (!confirm(t('web_adult_night_delete_all_q'))) return
    for (const u of units.filter(u => u.pictures.length)) await del(u.w.unit_id, null)
    await load()
  }
  const ready = units.filter(u => u.ready && (u.ready.headband !== 'no_headband' || u.ready.microphones))
  const pics = units.flatMap(u => u.pictures.map(p => ({ ...p, unit: u.w.unit_id })))
  const src = p => on(p.unit, '/api/adult/afterglow/' + p.name + '?' + q({ token: session }))
  const yes = (v, k) => html`<span class=${'chip' + (v ? ' on' : '')}>${t(k)}${v ? ' ✓' : ' –'}</span>`
  return html`<${Card} icon="HEADBAND" title=${t('web_adult_night')} hint=${t('web_adult_night_hint')}>
    ${ready.length === 0 && html`<p class="muted">${t('web_adult_night_none')}</p>`}
    ${ready.map(u => html`<div class="adultready">
      <b>${(u.w.wall ?? 0) + 1} · ${u.w.name}</b>
      ${yes(u.ready.headband === 'streaming' || u.ready.headband === 'idle', 'web_adult_night_band')}
      ${u.ready.headband_unit && html`<span class="chip">${t('web_adult_night_band_on', (cluster?.walls || []).find(w => w.unit_id === u.ready.headband_unit)?.name || u.ready.headband_unit)}</span>`}
      ${u.ready.battery_pct != null && html`<span class="chip">${t('web_adult_night_battery', u.ready.battery_pct + '%')}</span>`}
      ${yes(u.ready.pulse, 'web_adult_night_pulse')}
      ${yes(u.ready.microphones, 'web_adult_night_mics')}
      ${yes(u.ready.mic_side_known, 'web_adult_night_side')}
    </div>`)}
    ${pics.length > 0 && html`<div class="adultpics">${pics.map(p => html`<figure>
      <a href=${src(p)} target="_blank" rel="noopener"><img loading="lazy" alt="" src=${src(p)} /></a>
      <figcaption>${new Date(p.time_ms).toLocaleString()}
        <button class="btn small" disabled=${busy} onClick=${async () => { await del(p.unit, p.name); await load() }}>${t('web_adult_night_delete')}</button></figcaption>
    </figure>`)}</div>`}
    ${pics.length > 0 && html`<div><button class="btn small" disabled=${busy} onClick=${delAll}>${t('web_adult_night_delete_all')}</button></div>`}
  </${Card}>`
}
