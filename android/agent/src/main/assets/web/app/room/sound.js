import { html, useState, useEffect, useCallback } from '../../vendor/preact-htm.js'
import { api, post, on } from '../core/api.js'
import { Sec, Switch } from '../core/controls.js'
import { t } from '../core/i18n.js'
import { Seg, fmt } from '../core/ui.js'

// ---- Room › Sound (room sound plan, phases 0–2) ----------------------------------------------------
//
// The 5.1 speakers: which unit output drives each one, where it stands (angle and distance from the
// listening spot), trims; bass management and how music spreads; speaker tests and effects; and
// what every unit's outputs look like (is the USB card there, how many channels). One setup per
// room, GET/POST /api/audio/room; edits stay on the page until Save.

const CHS = ['FL', 'FR', 'C', 'LFE', 'RL', 'RR']
const WALLS = ['front', 'right', 'back', 'left']

/** All six on one USB card on [unit], FL FR C LFE RL RR (the card's own order). */
const onUsb = (s, unit) => ({ ...s, speakers: s.speakers.map(x => ({ ...x, on: true, feed: { unit, out: 'usb', index: CHS.indexOf(x.ch) } })) })
/** Pairs over the jacks: front, centre + sub, rear, on up to three units in turn. */
const onJacks = (s, units) => ({
  ...s, speakers: s.speakers.map(x => {
    const pair = { FL: 0, FR: 0, C: 1, LFE: 1, RL: 2, RR: 2 }[x.ch], u = units[pair]
    return { ...x, on: !!u, feed: u ? { unit: u, out: 'jack', index: ['FL', 'C', 'RL'].includes(x.ch) ? 0 : 1 } : null }
  }),
})

function SpeakerRow({ s, units, onChange, onTest, saved }) {
  const set = patch => onChange({ ...s, ...patch })
  const feed = s.feed || { unit: '', out: 'usb', index: CHS.indexOf(s.ch) }
  const setFeed = patch => {
    const f = { ...feed, ...patch }
    set({ feed: f.unit ? { ...f, index: Math.min(f.index, f.out === 'jack' ? 1 : 7) } : null })
  }
  const lfe = s.ch === 'LFE'
  return html`<div class=${'spk' + (s.on ? '' : ' off')}>
    <div class="spkhead">
      <${Switch} on=${s.on} label=${t('snd_ch_' + s.ch)} onChange=${v => set({ on: v })} />
      <b>${t('snd_ch_' + s.ch)}</b><span class="muted">${s.ch}</span>
      <button class="btn small" disabled=${!s.on || !saved} title=${saved ? '' : t('snd_save_first')} onClick=${() => onTest(s.ch)}>▶ ${t('snd_test')}</button>
    </div>
    ${s.on && html`<div class="spkbody">
      <label>${t('snd_unit')}<select value=${feed.unit} onChange=${e => setFeed({ unit: e.target.value })}>
        <option value="">–</option>${units.map(u => html`<option value=${u.unit}>${u.name || u.unit}</option>`)}</select></label>
      <label>${t('snd_out')}<select value=${feed.out} disabled=${!feed.unit} onChange=${e => setFeed({ out: e.target.value })}>
        <option value="usb">${t('snd_out_usb')}</option><option value="jack">${t('snd_out_jack')}</option></select></label>
      <label>${t('snd_index')}<select value=${feed.index} disabled=${!feed.unit} onChange=${e => setFeed({ index: +e.target.value })}>
        ${(feed.out === 'jack' ? [0, 1] : [0, 1, 2, 3, 4, 5, 6, 7]).map(i => html`<option value=${i}>${feed.out === 'jack' ? t(i ? 'snd_right' : 'snd_left') : i + 1}</option>`)}</select></label>
      ${!lfe && html`<label>${t('snd_angle')}<input type="number" min="-180" max="180" step="5" value=${s.az} onChange=${e => set({ az: +e.target.value })} /></label>`}
      <label>${t('snd_dist')}<input type="number" min="0.3" max="15" step="0.1" value=${s.dist} onChange=${e => set({ dist: +e.target.value })} /></label>
      <label>${t('snd_trim')}<input type="number" min="-20" max="10" step="0.5" value=${s.trim} onChange=${e => set({ trim: +e.target.value })} /></label>
      <label class="spkinv"><input type="checkbox" checked=${s.invert} onChange=${e => set({ invert: e.target.checked })} />${t('snd_invert')}</label>
    </div>`}
  </div>`
}

function UnitCard({ u, onJack }) {
  const e = u.engine || {}
  const usb = (u.outputs || []).filter(o => o.usable_as === 'usb')
  const jackFeed = (u.feeds || []).some(f => f.out === 'jack')
  return html`<div class="card">
    <div class="row"><b>${u.name || u.unit}</b>${!u.online && html`<span class="pill">${t('snd_offline')}</span>`}
      ${u.online && html`<span class="muted">${(u.feeds || []).map(f => f.ch).join(' ') || t('snd_no_feeds')}</span>`}</div>
    ${u.online && html`
      <div class="muted" style="margin-top:6px">${t('snd_usb')}: ${usb.length ? usb.map(o => `${o.name} · ${o.channels.length ? o.channels.join('/') : '?'} ch`).join(', ') : t('snd_usb_none')}</div>
      <div class="muted">${t('snd_route')}: ${u.route}${jackFeed && u.route !== 'headphone' ? ' · ' : ''}
        ${jackFeed && u.route !== 'headphone' && html`<button class="btn small" onClick=${() => onJack(u.unit)}>${t('snd_route_jack')}</button>`}</div>
      <div class="muted">${t('snd_engine')}: ${e.state || 'off'}${e.device ? ` · ${e.device} · ${e.channels} ch` : ''}${e.state === 'playing' ? ` · ${fmt(e.latency_ms, 0)} ms · ±${fmt(Math.abs(e.clock_err_ms), 1)} ms` : ''}${e.underruns ? ` · ${e.underruns} underruns` : ''}</div>
      ${e.error && html`<div class="err-text">${e.error}</div>`}`}
  </div>`
}

export function Sound({ toast }) {
  const [data, setData] = useState(null)
  const [draft, setDraft] = useState(null)
  const [signal, setSignal] = useState('pink')
  const [fx, setFx] = useState({ sound: 'thunder', wall: 'front' })
  const [busy, setBusy] = useState(false)

  const load = useCallback(() => api('/api/audio/room').then(r => { setData(r); setDraft(d => d || r.setup) }).catch(e => toast(e.message, true)), [])
  useEffect(() => { load(); const iv = setInterval(() => api('/api/audio/room').then(setData).catch(() => {}), 5000); return () => clearInterval(iv) }, [])

  if (!data || !draft) return html`<div class="muted">…</div>`
  const units = data.units || []
  const dirty = JSON.stringify(draft) !== JSON.stringify(data.setup) || !data.stored
  const saved = data.stored && !dirty
  const setSp = (ch, s) => setDraft(d => ({ ...d, speakers: d.speakers.map(x => x.ch === ch ? s : x) }))

  const save = async () => {
    setBusy(true)
    try { const r = await post('/api/audio/room', { setup: JSON.stringify(draft) }); setData(d => ({ ...d, ...r, units: d.units })); setDraft(r.setup); toast(t('web_done')) }
    catch (e) { toast(e.message, true) } finally { setBusy(false) }
  }
  const run = async (path, body) => {
    try {
      const r = await post(path, body)
      const bad = Object.entries(r.units || {}).filter(([, v]) => v !== 'ok' && !/^\d+$/.test(v) && v !== 'stopped')
      if (bad.length) toast(bad.map(([u, v]) => `${units.find(x => x.unit === u)?.name || u}: ${v}`).join(' · '), true)
      else if (r.units && !Object.keys(r.units).length) toast(t('snd_no_units'), true)
    } catch (e) { toast(e.message, true) }
  }
  const test = ch => run('/api/audio/test', { ch, signal })
  const jack = unit => post(on(unit, '/api/audio'), { route: 'headphone' }).then(load).catch(e => toast(e.message, true))
  const online = units.filter(u => u.online)

  return html`
    <${Sec} icon="WAVES" title=${t('snd_title')} sub=${t('snd_sub')} />
    <div class="card">
      <div class="row"><b>${t('snd_quick')}</b></div>
      <div class="row" style="margin-top:8px">${online.map(u => html`<button class="btn small" onClick=${() => setDraft(d => onUsb(d, u.unit))}>${t('snd_quick_usb', u.name || u.unit)}</button>`)}
        ${online.length >= 2 && html`<button class="btn small" onClick=${() => setDraft(d => onJacks(d, online.slice(0, 3).map(u => u.unit)))}>${t('snd_quick_jacks', Math.min(3, online.length))}</button>`}</div>
      <p class="muted sndhint">${t('snd_quick_hint')}</p>
    </div>
    <div class="grid setgrid" style="margin-top:var(--gap)">
      ${CHS.map(ch => draft.speakers.find(s => s.ch === ch)).filter(Boolean).map(s => html`<${SpeakerRow} key=${s.ch} s=${s} units=${units} saved=${saved}
        onChange=${v => setSp(s.ch, v)} onTest=${test} />`)}
    </div>
    <div class="card" style="margin-top:var(--gap)">
      <div class="spkbody">
        <label>${t('snd_crossover')}<input type="number" min="40" max="250" step="10" value=${draft.crossover} onChange=${e => setDraft(d => ({ ...d, crossover: +e.target.value }))} /></label>
        <label>${t('snd_lfe')}<input type="number" min="-20" max="10" step="0.5" value=${draft.lfe} onChange=${e => setDraft(d => ({ ...d, lfe: +e.target.value }))} /></label>
        <label>${t('snd_master')}<input type="number" min="-60" max="0" step="1" value=${draft.master} onChange=${e => setDraft(d => ({ ...d, master: +e.target.value }))} /></label>
      </div>
      <div class="row" style="margin-top:10px"><span class="muted">${t('snd_music')}</span>
        <${Seg} small value=${draft.music} onChange=${v => setDraft(d => ({ ...d, music: v }))}
          options=${['stereo', 'wide', 'matrix'].map(m => [m, t('snd_music_' + m)])} /></div>
      <p class="muted sndhint">${t('snd_amp_hint')}</p>
      <div class="row end" style="margin-top:10px">
        ${dirty && data.stored && html`<button class="btn small" onClick=${() => setDraft(data.setup)}>${t('web_cancel')}</button>`}
        <button class="btn small primary" disabled=${busy || !dirty} onClick=${save}>${t('snd_save')}</button></div>
    </div>
    <${Sec} icon="PLAY" title=${t('snd_try')} />
    <div class="card">
      <div class="row"><button class="btn small primary" disabled=${!saved} onClick=${() => test('all')}>▶ ${t('snd_walk')}</button>
        <${Seg} small value=${signal} onChange=${setSignal} options=${[['pink', t('snd_sig_pink')], ['tone', t('snd_sig_tone')]]} />
        <button class="btn small" disabled=${!saved} onClick=${() => test('off')}>■ ${t('snd_stop')}</button></div>
      <div class="row" style="margin-top:12px">
        <select style="width:auto" value=${fx.sound} onChange=${e => setFx(f => ({ ...f, sound: e.target.value }))}>
          ${(data.sounds || []).filter(s => s !== 'pink' && s !== 'tone').map(s => html`<option value=${s}>${t('snd_fx_' + s)}</option>`)}</select>
        <${Seg} small value=${fx.wall} onChange=${w => setFx(f => ({ ...f, wall: w }))} options=${WALLS.map(w => [w, t('room_s_' + w)])} />
        <button class="btn small" disabled=${!saved} onClick=${() => run('/api/audio/fx', fx)}>▶ ${t('snd_play')}</button>
        <button class="btn small" disabled=${!saved} onClick=${() => run('/api/audio/fx', { sound: 'whoosh', wall: 'left', to_wall: 'right', dur: '2.5' })}>${t('snd_fly')}</button></div>
      ${!saved && html`<p class="muted sndhint">${t('snd_save_first')}</p>`}
    </div>
    <${Sec} icon="IDENTIFY" title=${t('snd_units')} sub=${t('snd_units_sub')} />
    <div class="grid">${units.map(u => html`<${UnitCard} key=${u.unit} u=${u} onJack=${jack} />`)}</div>`
}
