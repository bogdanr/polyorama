import { html, useState, useEffect, useRef, useCallback } from '../../vendor/preact-htm.js'
import { api, post, on } from '../core/api.js'
import { t } from '../core/i18n.js'
import { Icon, Dialog, accentVar } from '../core/ui.js'

// ---- Room › Bluetooth (Bluetooth devices plan v1, BT2) --------------------------------------------
//
// Every projector's Bluetooth devices in one place, and a guided "Add a device": pick what it is,
// put it in pairing mode, every projector listens at once and the closest one is suggested, one
// tap pairs it, then a test (a chime, a key). Live through the cluster event stream (`bluetooth`
// events, relayed by app.js as `polyorama-bluetooth`), with slow polling as the fallback.

const KINDS = {
  speaker: 'SPEAKER', headphones: 'HEADPHONES', gamepad: 'GAMEPAD', midi: 'KEYS',
  headband: 'HEADBAND', keyboard: 'KEYBOARD', remote: 'REMOTE', other: 'BT',
}
/** What "Add a device" offers: audio (speakers and headphones alike), controllers, MIDI, headband; "other" is a link. */
const PICK = ['speaker', 'gamepad', 'midi', 'headband']
const NOTES = ['C', 'C♯', 'D', 'D♯', 'E', 'F', 'F♯', 'G', 'G♯', 'A', 'A♯', 'B']
const noteName = n => NOTES[n % 12] + (Math.floor(n / 12) - 1)
const icon = k => KINDS[k] || 'BT'

/** Same rule as core BtKinds.closestUnit: the strongest, but keep the current one unless beaten by 6 dB. */
function closest(rssi, current) {
  const xs = Object.entries(rssi)
  if (!xs.length) return null
  const [best, v] = xs.reduce((a, b) => b[1] > a[1] ? b : a)
  if (current == null || rssi[current] == null) return best
  return v - rssi[current] >= 6 ? best : current
}

const bars = rssi => rssi >= -60 ? 3 : rssi >= -75 ? 2 : 1
const Signal = ({ rssi }) => html`<span class="btsig" title=${rssi + ' dBm'}>${[1, 2, 3].map(i => html`<i class=${i <= bars(rssi) ? 'on' : ''} style=${`height:${4 + i * 4}px`} />`)}</span>`

/** Live `bluetooth` events: f(data, unit). */
function useBtEvents(f) {
  const ref = useRef(f)
  ref.current = f
  useEffect(() => {
    const h = e => ref.current(e.detail.data, e.detail.unit)
    addEventListener('polyorama-bluetooth', h)
    return () => removeEventListener('polyorama-bluetooth', h)
  }, [])
}

function stateLine(d) {
  if (d.state === 'waiting') return [t('bt_st_waiting'), 'warn']
  if (d.state === 'bonding') return [t('bt_st_pairing'), 'warn']
  if (d.state === 'connecting') return [t('bt_st_connecting'), 'warn']
  if (d.state?.startsWith('failed')) return [t('bt_st_failed'), 'alert']
  if (d.connected) return [t('bt_st_connected'), 'on']
  if (d.state === 'paired') return [t('bt_st_paired_off'), '']
  return [t('bt_st_away'), '']
}

/**
 * Test in place. Audio: the chime. MIDI: "Play sounds" lets the device play the projector's synth
 * until it has been quiet for a minute; the row always shows what the device sends (notes, pads, knobs).
 */
function useTest(d, unit) {
  const [test, setTest] = useState(null)   // null | 'playing' | 'keys' | 'err' | note name
  const timer = useRef(0)
  const until = (v, ms) => { setTest(v); clearTimeout(timer.current); timer.current = setTimeout(() => setTest(null), ms) }
  useEffect(() => () => clearTimeout(timer.current), [])
  useBtEvents((e, u) => {
    if (u !== unit || e.addr !== d.addr) return
    if (e.what === 'key' && e.note != null) until(noteName(e.note), 60_000)
    else if (e.what === 'ctl') until(e.cc < 0 ? `${t('bt_bend')} ${e.value}` : `${t('bt_knob')} ${e.cc} · ${e.value}`, 60_000)
  })
  const run = () => {
    until(d.kind === 'midi' ? 'keys' : 'playing', d.kind === 'midi' ? 60_000 : 2500)
    post(on(unit, '/api/bluetooth/test'), { addr: d.addr }).catch(() => until('err', 8000))
  }
  return [test, run]
}

function DeviceRow({ d, unit, walls, toast, reload }) {
  const [menu, setMenu] = useState(false)
  const [test, runTest] = useTest(d, unit)
  const [line, cls] = stateLine(d)
  const testLine = test === 'playing' ? t('bt_playing') : test === 'keys' ? t('bt_play_keys') : test === 'err' ? null : test
  const rename = async () => {
    setMenu(false)
    const name = prompt(t('bt_rename_prompt'), d.name)
    if (name == null) return
    try { await post(on(unit, '/api/bluetooth/rename'), { addr: d.addr, name }); reload() } catch (e) { toast(e.message, true) }
  }
  const forget = async () => {
    setMenu(false)
    if (!confirm(t('bt_forget_confirm', d.name))) return
    try { await post(on(unit, '/api/bluetooth/forget'), { addr: d.addr }); toast(t('bt_forgotten')); reload() } catch (e) { toast(e.message, true) }
  }
  // Room devices (speakers, headband) are used on one projector at a time: move it from here.
  const useOn = async to => {
    try { await post(on(unit, '/api/bluetooth/use'), { addr: d.addr, unit: to }); toast(`${d.name} → ${walls.find(w => w.unit_id === to)?.name || to}`); reload() } catch (e) { toast(e.message, true) }
  }
  return html`<div class=${'btrow' + (d.connected ? ' up' : '')}>
    <span class="btic"><${Icon} name=${icon(d.kind)} size=${26} /></span>
    <div class="btname"><b>${d.name}</b><span class=${'pill ' + cls}>${line}</span>
      ${d.protected && html`<span class="pill" title=${t('bt_protected_hint')}>${t('bt_protected')}</span>`}
      ${testLine && html`<span class="pill on" aria-live="polite">${testLine}</span>`}
      ${test === 'err' && html`<span class="bterr">${t('bt_not_playing')}</span>`}
      ${d.roams && walls.length > 1 && html`<label class="btto">${t('bt_use_on')}<select value=${d.on || unit} onChange=${e => useOn(e.target.value)}>
        ${walls.map(w => html`<option value=${w.unit_id} disabled=${!w.online}>${(w.wall ?? 0) + 1} · ${w.name}</option>`)}</select></label>`}
      ${d.roams && d.state === 'waiting' && html`<span class="bterr">${t('bt_use_pairing')}</span>`}
      ${d.roams && d.on === unit && d.state?.startsWith('failed') && html`<button class="btn small" onClick=${() => useOn(unit)}>${t('bt_try_again')}</button>`}</div>
    <div class="btacts">
      ${d.connected && ['speaker', 'headphones', 'midi'].includes(d.kind) && html`<button class="btn small" onClick=${runTest}>${t(d.kind === 'midi' ? 'bt_play_sounds' : 'bt_test')}</button>`}
      <button class="btn small" aria-label=${t('bt_more')} aria-expanded=${menu} onClick=${() => setMenu(!menu)}>⋯</button>
      ${menu && html`<div class="btmenu" role="menu">
        <button role="menuitem" onClick=${rename}>${t('bt_rename')}</button>
        <button role="menuitem" class="danger" disabled=${d.protected} title=${d.protected ? t('bt_protected_hint') : ''} onClick=${forget}>${t('bt_forget')}</button>
      </div>`}
    </div>
  </div>`
}

function WallCard({ w, walls, data, toast, reload }) {
  // A room device shows on the card of the projector that uses it (or wherever it is, undecided).
  const devs = (data?.devices || []).filter(d => !d.roams || (d.on ? d.on === w.unit_id : d.here))
  const probs = (data?.problems || []).map(p => p.split(':')[0])
  return html`<div class=${'card wall btwall' + (w.online ? '' : ' off')} style=${`--accent:${accentVar(w.wall ?? 0)}`}>
    <div class="head"><div class="num">${(w.wall ?? 0) + 1}</div>
      <div><div class="title">${w.name}</div>
        <div class="meta">${!w.online ? t('ux_offline') : data?.error ? data.error
          : html`${t('bt_sound_out')}: <b>${t(data?.audio_out === 'bluetooth' ? 'bt_out_bt' : 'bt_out_builtin')}</b>`}</div></div></div>
    ${probs.map(p => html`<div class="btprob">${t('bt_prob_' + p)}</div>`)}
    ${devs.length ? devs.map(d => html`<${DeviceRow} key=${d.addr} d=${d} unit=${w.unit_id} walls=${walls} toast=${toast} reload=${reload} />`)
      : w.online && data && !data.error && html`<div class="muted btnone">${t('bt_none')}</div>`}
  </div>`
}

// ---- Add a device ----------------------------------------------------------------------------------

function Steps({ at }) {
  const names = ['bt_step_what', 'bt_step_find', 'bt_step_pair', 'bt_step_try']
  return html`<ol class="btsteps">${names.map((n, i) => html`<li class=${i < at ? 'done' : i === at ? 'now' : ''}>${t(n)}</li>`)}</ol>`
}

function PickKind({ choose }) {
  return html`<div>
    <p class="sub">${t('bt_what_sub')}</p>
    <div class="grid tiles btkinds">${PICK.map(k => html`<button class="tile" onClick=${() => choose(k)}>
      <${Icon} name=${icon(k)} size=${40} /><div><div class="lbl">${t('bt_kind_' + k)}</div></div></button>`)}</div>
    <button class="btn link" onClick=${() => choose('other')}>${t('bt_kind_other')} →</button>
  </div>`
}

function Find({ kind, walls, units, pairWith, back }) {
  const online = walls.filter(w => w.online)
  const [found, setFound] = useState({})       // addr -> {name, kind, ble, rssi: {unit: dBm}}
  const [left, setLeft] = useState(40)
  const [all, setAll] = useState(kind === 'other')
  const sug = useRef({})
  const secs = useRef(0)
  const [pick, setPick] = useState({})         // addr -> unit chosen by hand

  const merge = (unit, list) => setFound(f => {
    const n = { ...f }
    for (const d of list) {
      const o = n[d.addr] || { name: d.name, kind: d.kind, ble: d.ble, rssi: {} }
      n[d.addr] = { ...o, name: d.name || o.name, kind: d.kind !== 'other' ? d.kind : o.kind, known: o.known || d.known, rssi: { ...o.rssi, [unit]: d.rssi } }
    }
    return n
  })
  // Speakers and pads are classic-only: a BLE scan beside them starves inquiry on this chip.
  const ble = ['speaker', 'headphones', 'gamepad'].includes(kind) ? 0 : 1
  const scan = useCallback(() => {
    for (const w of online) post(on(w.unit_id, '/api/bluetooth/scan'), { s: 40, ble }).then(r => merge(w.unit_id, r.found || [])).catch(() => {})
  }, [walls])
  useEffect(() => {
    scan()
    // Keep listening while the step is open (a speaker can take a minute to show); 3 min at most.
    const tick = setInterval(() => { const n = ++secs.current; if (n % 35 === 0 && n < 180) scan(); setLeft(n < 180 ? 1 : 0) }, 1000)
    // Fallback when the event stream is down: the scan results, every 3 s.
    const poll = setInterval(() => online.forEach(w => api(on(w.unit_id, '/api/bluetooth')).then(r => merge(w.unit_id, r.found || [])).catch(() => {})), 3000)
    return () => {
      clearInterval(tick); clearInterval(poll)
      for (const w of online) post(on(w.unit_id, '/api/bluetooth/scan'), { stop: 1 }).catch(() => {})
    }
  }, [])
  useBtEvents((d, unit) => { if (d.what === 'found' && d.device) merge(unit, [d.device]) })

  const list = Object.entries(found)
    .filter(([, d]) => all || d.kind === kind || (kind === 'headphones' && d.kind === 'speaker') || (kind === 'speaker' && d.kind === 'headphones'))
    .map(([addr, d]) => { sug.current[addr] = closest(d.rssi, sug.current[addr]); return { addr, ...d, best: Math.max(...Object.values(d.rssi)) } })
    .sort((a, b) => b.best - a.best)
  const name = u => { const w = walls.find(x => x.unit_id === u); return w ? `${(w.wall ?? 0) + 1} · ${w.name}` : u }
  const speakerOn = u => (units[u]?.devices || []).find(x => x.kind === 'speaker' && x.connected)

  return html`<div>
    <div class="bthint"><${Icon} name=${icon(kind)} size=${48} /><p>${t('bt_hint_' + kind)}</p></div>
    <div class="btscan">${left > 0
      ? html`<span class="btradar" aria-hidden="true"><i /><i /></span><span>${t('bt_listening', online.length)}</span>`
      : html`<span class="muted">${t('bt_scan_done')}</span><button class="btn small" onClick=${() => { secs.current = 0; setLeft(1); scan() }}>${t('bt_scan_again')}</button>`}</div>
    <div class="btfound" aria-live="polite">
      ${list.length === 0 && html`<div class="muted btnone">${left > 0 ? t('bt_found_none_yet') : t('bt_found_none')}</div>`}
      ${list.map(d => {
        const target = pick[d.addr] || sug.current[d.addr]
        const busy = kind === 'speaker' && speakerOn(target)
        return html`<div class="btrow found" key=${d.addr}>
          <span class="btic"><${Icon} name=${icon(d.kind)} size=${26} /></span>
          <div class="btname"><b>${d.name}</b>${d.best > -99 && html`<${Signal} rssi=${d.best} />`}
            ${d.known && html`<span class="pill" title=${t('bt_known_hint')}>${t('bt_known')}</span>`}
            <label class="btto">${t('bt_to')}<select value=${target} onChange=${e => setPick(p => ({ ...p, [d.addr]: e.target.value }))}>
              ${Object.keys(d.rssi).map(u => html`<option value=${u}>${name(u)}${u === sug.current[d.addr] ? ' · ' + t('bt_closest') : ''}</option>`)}</select></label>
            ${busy && html`<span class="muted btwarn">${t('bt_replaces', busy.name)}</span>`}</div>
          <button class="btn primary" onClick=${() => pairWith({ addr: d.addr, name: d.name, kind: d.kind === 'other' ? kind : d.kind, unit: target })}>${t('bt_pair')}</button>
        </div>`
      })}
    </div>
    <div class="btfoot"><button class="btn link" onClick=${back}>← ${t('bt_back')}</button>
      ${kind !== 'other' && html`<label class="muted"><input type="checkbox" checked=${all} onChange=${e => setAll(e.target.checked)} /> ${t('bt_show_all')}</label>`}</div>
  </div>`
}

function Pairing({ dev, wallName, done, retry }) {
  const [st, setSt] = useState('starting')
  useEffect(() => {
    let alive = true
    post(on(dev.unit, '/api/bluetooth/pair'), { addr: dev.addr, kind: dev.kind }).catch(e => alive && setSt('failed: ' + e.message))
    // The event stream says it first; this catches a missed event.
    const poll = setInterval(() => api(on(dev.unit, '/api/bluetooth')).then(r => {
      const d = (r.devices || []).find(x => x.addr === dev.addr)
      if (!alive || !d) return
      if (d.connected && !d.state?.startsWith('failed')) setSt('connected')
      else if (d.state) setSt(d.state)
    }).catch(() => {}), 1500)
    return () => { alive = false; clearInterval(poll) }
  }, [])
  useBtEvents((d, unit) => { if (unit === dev.unit && d.addr === dev.addr && d.what === 'state' && d.state && d.state !== 'forgotten') setSt(d.state) })
  useEffect(() => { if (st === 'connected') { const k = setTimeout(done, 900); return () => clearTimeout(k) } }, [st])

  const failed = st.startsWith('failed')
  const at = st === 'connected' ? 3 : st === 'connecting' || st === 'paired' ? 2 : 1
  return html`<div class="btpairing">
    <div class=${'btbig' + (failed ? ' bad' : st === 'connected' ? ' good' : '')}><${Icon} name=${icon(dev.kind)} size=${64} /></div>
    <h3>${dev.name}</h3><p class="muted">→ ${wallName}</p>
    <ul class="btprogress">
      <li class=${at > 1 ? 'done' : at === 1 && !failed ? 'now' : ''}>${t('bt_st_pairing')}</li>
      <li class=${at > 2 ? 'done' : at === 2 && !failed ? 'now' : ''}>${t('bt_st_connecting')}</li>
      <li class=${at === 3 ? 'done' : ''}>${t('bt_st_connected')}</li>
    </ul>
    ${st === 'paired' && html`<p class="btprob">${t('bt_paired_cycle')}</p>`}
    ${failed && html`<p class="btprob">${st.replace(/^failed:\s*/, '')}</p><p class="muted">${t('bt_hint_' + dev.kind)}</p>
      <button class="btn primary" onClick=${retry}>${t('bt_try_again')}</button>`}
  </div>`
}

function TryIt({ dev, wallName, close }) {
  const [note, setNote] = useState(null)
  const [count, setCount] = useState(0)
  const [err, setErr] = useState(false)
  const test = () => { setErr(false); post(on(dev.unit, '/api/bluetooth/test'), { addr: dev.addr }).catch(() => setErr(true)) }
  useEffect(() => { if (['speaker', 'headphones', 'midi'].includes(dev.kind)) test() }, [])
  useBtEvents((d, unit) => { if (unit === dev.unit && d.what === 'key' && d.addr === dev.addr) { setNote(d.note); setCount(c => c + 1) } })
  const body = {
    speaker: html`<p>${t('bt_try_speaker')}</p><div class="row"><button class="btn primary" onClick=${close}>${t('bt_done')}</button><button class="btn" onClick=${test}>${t('bt_play_again')}</button></div>`,
    midi: html`<p>${t('bt_try_midi')}</p><div class="btnote">${note == null ? '–' : noteName(note)}</div>
      <div class="row"><button class="btn primary" onClick=${close}>${count ? t('bt_works') : t('bt_done')}</button></div>`,
  }[dev.kind === 'headphones' ? 'speaker' : dev.kind]
  return html`<div class="btpairing">
    <div class="btbig good"><${Icon} name=${icon(dev.kind)} size=${64} /></div>
    <h3>${t('bt_ready', dev.name)}</h3><p class="muted">→ ${wallName}</p>
    ${err && html`<p class="bterr">${t('bt_not_playing')}</p>`}
    ${body || html`<p>${t('bt_try_' + (dev.kind === 'gamepad' ? 'gamepad' : dev.kind === 'headband' ? 'headband' : 'other'))}</p>
      <div class="row"><button class="btn primary" onClick=${close}>${t('bt_done')}</button></div>`}
  </div>`
}

function AddDevice({ walls, units, close }) {
  const [kind, setKind] = useState(null)
  const [dev, setDev] = useState(null)
  const [phase, setPhase] = useState('what')
  const wallName = u => { const w = walls.find(x => x.unit_id === u); return w ? `${(w.wall ?? 0) + 1} · ${w.name}` : u }
  const at = { what: 0, find: 1, pair: 2, try: 3 }[phase]
  return html`<${Dialog} title=${t('bt_add')} onClose=${close} className="btdialog">
    <${Steps} at=${at} />
    ${phase === 'what' && html`<${PickKind} choose=${k => { setKind(k); setPhase('find') }} />`}
    ${phase === 'find' && html`<${Find} kind=${kind} walls=${walls} units=${units} back=${() => setPhase('what')}
      pairWith=${d => { setDev(d); setPhase('pair') }} />`}
    ${phase === 'pair' && html`<${Pairing} dev=${dev} wallName=${wallName(dev.unit)} done=${() => setPhase('try')} retry=${() => setPhase('find')} />`}
    ${phase === 'try' && html`<${TryIt} dev=${dev} wallName=${wallName(dev.unit)} close=${close} />`}
  </${Dialog}>`
}

// ---- Page ------------------------------------------------------------------------------------------

export function Bluetooth({ toast, cluster }) {
  const walls = cluster?.walls || []
  const [units, setUnits] = useState({})
  const [adding, setAdding] = useState(null)
  const load = useCallback(() => Promise.all(walls.filter(w => w.online).map(w =>
    api(on(w.unit_id, '/api/bluetooth')).then(r => [w.unit_id, r]).catch(e => [w.unit_id, { error: e.message }])))
    .then(xs => setUnits(u => ({ ...u, ...Object.fromEntries(xs) }))), [walls.map(w => w.unit_id + w.online).join()])
  useEffect(() => { load(); const iv = setInterval(load, 15_000); return () => clearInterval(iv) }, [load])
  const soon = useRef(0)
  useBtEvents(d => {
    if (d.what === 'found' || d.what === 'key' || d.what === 'scan') return
    clearTimeout(soon.current); soon.current = setTimeout(load, 400)
    if (d.what === 'link' && d.device) toast(`${d.device.name}: ${t(d.up ? 'bt_st_connected' : 'bt_st_away')}`)
  })

  return html`<div class="btpage">
    <div class="top"><div><h1>${t('bt_title')}</h1><p class="sub">${t('bt_sub')}</p></div>
      <button class="btn primary" onClick=${() => setAdding({})}><${Icon} name="BT" size=${18} /> ${t('bt_add')}</button></div>
    <div class="grid btwalls">${walls.map(w => html`<${WallCard} key=${w.unit_id} w=${w} walls=${walls} data=${units[w.unit_id]} toast=${toast} reload=${load} />`)}</div>
    ${adding && html`<${AddDevice} walls=${walls} units=${units} close=${() => { setAdding(null); load() }} />`}
  </div>`
}
