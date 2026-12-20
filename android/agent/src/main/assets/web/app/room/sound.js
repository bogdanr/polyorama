import { html, useState, useEffect, useRef, useCallback } from '../../vendor/preact-htm.js'
import { api, post } from '../core/api.js'
import { Sec, Switch, Stepper } from '../core/controls.js'
import { t } from '../core/i18n.js'
import { Seg, fmt } from '../core/ui.js'

// ---- Room › Sound (plan room-sound-v2, RS1) --------------------------------------------------------
//
// The room seen from above, its speakers round the seat: tap one and it says its name. Under it,
// five steps, each one task: Connect (which output the amplifier hangs on, which speakers exist),
// Match (every output plays in turn, you tap the speaker you hear), Balance (levels by ear against a
// reference, distances), Bass, Listen. A change is sent at once (GET/POST /api/audio/room) and Undo
// takes it back; the numbers behind it all are under Details.

const CHS = ['FL', 'FR', 'C', 'LFE', 'RL', 'RR']
const MAINS = ['FL', 'FR', 'C', 'RL', 'RR']
const WALLS = ['front', 'right', 'back', 'left']
const STEPS = ['connect', 'match', 'balance', 'bass', 'listen']
const LAYOUTS = {
  '2.0': ['FL', 'FR'], '2.1': ['FL', 'FR', 'LFE'], '4.0': ['FL', 'FR', 'RL', 'RR'], '4.1': ['FL', 'FR', 'LFE', 'RL', 'RR'],
  '5.0': ['FL', 'FR', 'C', 'RL', 'RR'], '5.1': CHS,
}
const CROSSOVERS = [60, 80, 100, 120, 150, 180]
const FX = ['thunder', 'boom', 'whoosh', 'heartbeat', 'chime']

const sp = (s, ch) => s.speakers.find(x => x.ch === ch)
const onChs = s => CHS.filter(ch => sp(s, ch)?.on)
const layoutOf = s => Object.keys(LAYOUTS).find(k => LAYOUTS[k].length === onChs(s).length && LAYOUTS[k].every(c => sp(s, c)?.on)) || ''
const withSpeakers = (s, f) => ({ ...s, speakers: s.speakers.map(f) })
const sameFeed = (a, b) => !!a && !!b && a.unit === b.unit && a.out === b.out && a.index === b.index
const clamp = (v, lo, hi) => Math.min(hi, Math.max(lo, v))
const signed = (v, d = 1) => (v > 0 ? '+' : '') + fmt(v, d)
/** What the server adds on a save (who, when) is not a change. */
const bare = s => JSON.stringify({ ...s, by: '', ms: 0 })

const usbOf = u => (u?.outputs || []).find(o => o.usable_as === 'usb')
/** Outputs of a unit's USB card (6 when it does not say). */
const usbCount = u => { const c = usbOf(u)?.channels || []; return c.length ? clamp(Math.max(...c), 2, 8) : 6 }

/** Where the amplifier hangs, read from the speakers' feeds: one USB card, or some units' jacks. */
function sourceOf(s) {
  const feeds = s.speakers.filter(x => x.on && x.feed).map(x => x.feed)
  if (!feeds.length) return null
  if (feeds.every(f => f.out === 'usb')) return { kind: 'usb', units: [feeds[0].unit] }
  return { kind: 'jack', units: [...new Set(feeds.map(f => f.unit))] }
}
/**
 * A call for one projector, whichever the page is looking at. Sound calls go to a projector that drives the
 * speakers: it is the one that plays, and while the room is being updated it is the one sure to know them
 * (2026-12-19: a sweep sent to the projector chosen in the top bar, on an older build, was refused).
 */
const onUnit = (unit, path) => '/api/u/' + encodeURIComponent(unit) + path
const feedUnit = (s, units) => (sourceOf(s)?.units || []).find(u => (units || []).some(x => x.unit === u && x.online)) || ''

/** Every output a speaker can hang on. */
const socketsOf = (src, units) => !src ? [] : src.kind === 'usb'
  ? Array.from({ length: usbCount(units.find(u => u.unit === src.units[0])) }, (_, i) => ({ unit: src.units[0], out: 'usb', index: i }))
  : src.units.flatMap(u => [0, 1].map(i => ({ unit: u, out: 'jack', index: i })))

/** All speakers on one USB card, in the card's own order unless they were already matched on a card. */
const feedUsb = (s, unit) => withSpeakers(s, x => ({ ...x, feed: { unit, out: 'usb', index: x.feed?.out === 'usb' ? x.feed.index : CHS.indexOf(x.ch) } }))
/** Pairs over the jacks: front, centre + sub, rear, on up to three units in turn; a pair without a unit goes. */
const feedJacks = (s, units) => withSpeakers(s, x => {
  const u = units[{ FL: 0, FR: 0, C: 1, LFE: 1, RL: 2, RR: 2 }[x.ch]]
  return { ...x, on: x.on && !!u, feed: u ? { unit: u, out: 'jack', index: ['FL', 'C', 'RL'].includes(x.ch) ? 0 : 1 } : null }
})
/** Two speakers on one output would play each other's sound: the later one loses its output. */
function dedupe(s) {
  const seen = []
  return withSpeakers(s, x => {
    if (!x.on || !x.feed) return x
    if (seen.some(f => sameFeed(f, x.feed))) return { ...x, feed: null }
    seen.push(x.feed); return x
  })
}

/** Where a sweep is now (Hz; 0 = not sounding). [lagMs]: how long ago the ear heard what the finger now marks. */
const hzAt = (sw, lagMs = 0) => {
  if (!sw || sw.from === sw.to) return 0
  const u = (performance.now() - lagMs - sw.t0) / (sw.dur * 1000)
  return u < 0 || u > 1 ? 0 : sw.from * Math.pow(sw.to / sw.from, u)
}
/** The frequency a sweep is at, while it runs. */
function HzNow({ sweep }) {
  const [, tick] = useState(0)
  useEffect(() => { const iv = setInterval(() => tick(x => x + 1), 100); return () => clearInterval(iv) }, [sweep])
  const hz = hzAt(sweep)
  return html`<b class="sndhz" aria-live="off">${hz ? t('snd_hz', Math.round(hz)) : '…'}</b>`
}
/** The crossover for front speakers that fade at [hz]: the next step above, with a little room. */
const suggest = hz => [60, 80, 100, 120, 150, 180, 200].find(v => v >= hz * 1.1) || 200

/**
 * Where a speaker stands in the picture (percent; the front wall on top, the seat at 50/60). A plan to find
 * a speaker on, not a drawing of the angles: front and rear stand in one column each side, the sub on the left.
 */
const PLACE = { FL: [20, 21], C: [50, 15], FR: [80, 21], LFE: [20, 51], RL: [20, 81], RR: [80, 81] }
const place = x => ({ left: PLACE[x.ch][0], top: PLACE[x.ch][1] })

function Room({ setup, live, picking, socketName, onTap }) {
  return html`<div class=${'sndroom' + (picking ? ' pick' : '')}>
    <div class="sndwall"><span>${t('snd_front_wall')}</span></div>
    <div class="sndseat"><i /><span>${t('snd_seat')}</span></div>
    ${setup.speakers.map(x => {
      const p = place(x)
      const cls = 'sndsp' + (x.ch === 'LFE' ? ' sub' : '') + (!x.on ? ' off' : !x.feed ? ' unset' : '') + (live === x.ch ? ' live' : '')
      return html`<button key=${x.ch} class=${cls} style=${`left:${p.left}%;top:${p.top}%`} disabled=${!x.on}
          aria-label=${t('snd_ch_' + x.ch)} aria-pressed=${live === x.ch} data-ch=${x.ch} onClick=${() => onTap(x.ch)}>
        <span class="dot">${x.on ? (x.feed ? socketName(x.feed, true) : '?') : ''}</span>
        <span class="nm">${t('snd_ch_' + x.ch)}</span>
      </button>`
    })}
  </div>`
}

export function Sound({ toast }) {
  const [data, setData] = useState(null)
  const [setup, setSetup] = useState(null)
  const [hist, setHist] = useState([])
  const [step, setStep] = useState('')
  const [live, setLive] = useState(null)
  const [pick, setPick] = useState(null)      // a source chosen on the page, before any speaker hangs on it
  const [match, setMatch] = useState(null)    // { i, got: { socket index: ch | null } } | { done, missing }
  const [fxWall, setFxWall] = useState('front')
  const [sweep, setSweep] = useState(null)    // the gliding tone playing: { kind, t0, from, to, dur }
  const [weak, setWeak] = useState(0)         // where the front speakers were heard to fade (Hz)
  const [busy, setBusy] = useState('')        // the test playing, by its button: that button is Stop meanwhile
  const cur = useRef(null)
  const saveTimer = useRef(0)
  const saving = useRef(Promise.resolve())
  const editedAt = useRef(0)
  const timers = useRef([])
  const unitsRef = useRef([])
  /** [path] on the projector that drives the speakers of [s] (the page's own projector while there is none). */
  const to = (path, s = cur.current) => { const u = s && feedUnit(s, unitsRef.current); return u ? onUnit(u, path) : path }

  const load = useCallback(async () => {
    let r = await api(to('/api/audio/room')).catch(e => { if (!cur.current) throw e; return api('/api/audio/room') })
    unitsRef.current = r.units || []
    // Answered by another projector than the one with the speakers: ask that one (it lists the room first).
    const u = feedUnit(r.setup, r.units)
    if (u && r.units?.[0]?.unit !== u) { r = await api(onUnit(u, '/api/audio/room')); unitsRef.current = r.units || unitsRef.current }
    setData(r)
    // Somebody else's change (or the first load) is taken, unless this page has one on its way.
    if (!cur.current || (Date.now() - editedAt.current > 4000 && bare(r.setup) !== bare(cur.current))) { cur.current = r.setup; setSetup(r.setup) }
    return r
  }, [])
  useEffect(() => {
    load().then(r => setStep(s => s || (!r.stored || !sourceOf(r.setup) ? 'connect' : onChs(r.setup).some(c => !sp(r.setup, c).feed) ? 'match' : 'listen')))
      .catch(e => toast(e.message, true))
    const iv = setInterval(() => load().catch(() => {}), 5000)
    return () => { clearInterval(iv); timers.current.forEach(clearTimeout) }
  }, [])

  if (!data || !setup) return html`<div class="muted">…</div>`
  const units = data.units || []
  const online = units.filter(u => u.online)
  const nameOf = id => units.find(u => u.unit === id)?.name || id
  const source = sourceOf(setup) || pick
  /** Films and other apps on the projector that drives the speakers: its receiver's state. */
  const receiver = units.find(u => u.unit === feedUnit(setup, units))?.receiver?.state || 'off'
  const sockets = socketsOf(source, units)
  const active = onChs(setup)
  const unset = active.filter(c => !sp(setup, c).feed)
  const ref = MAINS.find(c => sp(setup, c)?.on)
  const sub = sp(setup, 'LFE')
  /** An output's name: its number on a USB card, left or right on a jack ([short]: for the picture). */
  const socketName = (f, short) => f.out === 'usb' ? (short ? String(f.index + 1) : t('snd_out_n', f.index + 1))
    : short ? t(f.index ? 'snd_right' : 'snd_left').slice(0, 1) : `${nameOf(f.unit)} · ${t(f.index ? 'snd_right' : 'snd_left')}`

  // ---- changes: sent at once, taken back with Undo -------------------------------------------------

  const send = next => {
    const p = saving.current.catch(() => {}).then(() => post(to('/api/audio/room', next), { setup: JSON.stringify(next) }))
      .then(() => setData(d => d && { ...d, stored: true }))
    saving.current = p
    return p.catch(e => toast(e.message, true))
  }
  /** [quick]: a level under the finger, heard while it changes. */
  const apply = (next, { quick = false, undo = true } = {}) => {
    next = dedupe(next)
    if (undo) setHist(h => [...h.slice(-29), cur.current])
    cur.current = next; setSetup(next); editedAt.current = Date.now()
    clearTimeout(saveTimer.current)
    saveTimer.current = setTimeout(() => { saveTimer.current = 0; send(next) }, quick ? 120 : 300)
  }
  /** The last change is on the projectors (before anything is played on it). */
  const flush = () => {
    if (saveTimer.current) { clearTimeout(saveTimer.current); saveTimer.current = 0; return send(cur.current) }
    return saving.current.catch(() => {})
  }
  const undo = () => { const last = hist[hist.length - 1]; if (!last) return; setHist(h => h.slice(0, -1)); apply(last, { undo: false }) }
  const setSp = (ch, patch, opts) => apply(withSpeakers(setup, x => x.ch === ch ? { ...x, ...patch } : x), opts)

  // ---- sounds -------------------------------------------------------------------------------------

  const quiet = () => { timers.current.forEach(clearTimeout); timers.current = []; setLive(null); setSweep(null); setBusy('') }
  /** Lights each speaker of a test when it sounds. */
  const flash = (r, key = '') => {
    quiet()
    const steps = r?.steps || [], t0 = r?.in_ms ?? 400, each = r?.step_ms ?? 2500
    if (r?.ok) setBusy(key)
    steps.forEach((ch, i) => timers.current.push(setTimeout(() => setLive(ch), t0 + i * each)))
    timers.current.push(setTimeout(() => { setLive(null); setBusy('') }, t0 + steps.length * each))
  }
  const run = async (path, body) => {
    try {
      await flush()
      const r = await post(to(path), body)
      const bad = Object.entries(r.units || {}).filter(([, v]) => v !== 'ok' && !/^\d+$/.test(v) && v !== 'stopped')
      if (bad.length) toast(bad.map(([u, v]) => `${nameOf(u)}: ${v}`).join(' · '), true)
      else if (r.units && !Object.keys(r.units).length) toast(t('snd_no_units'), true)
      return r
    } catch (e) { toast(e.message, true) }
  }
  const say = ch => run('/api/audio/test', { ch, signal: 'voice' }).then(r => flash(r, ch === 'all' ? 'say' : ''))
  /** Sound made as a film's player makes it (a plain Android track), each channel saying its name. */
  const film = surround => run('/api/audio/test', { ch: 'film', signal: 'film', ...(surround ? { layout: '5.1' } : {}) }).then(r => flash(r, surround ? 'film6' : 'film2'))
  const compare = ch => run('/api/audio/test', { ch, vs: ref, rounds: 6 }).then(r => flash(r, 'cmp' + ch))
  /** A tone (gliding or steady); [kind] names the tool it belongs to, which then shows where it is and stops it. */
  const tone = async (kind, body) => {
    quiet()
    const r = await run('/api/audio/test', body)
    if (!r?.ok) return
    setBusy(kind)
    // What is heard trails what was asked: the lead, and the output's own delay.
    setSweep({ kind, t0: performance.now() + (r.in_ms ?? 400) + 90, from: r.from, to: r.to, dur: r.dur })
    timers.current.push(setTimeout(() => { setSweep(null); setBusy('') }, (r.in_ms ?? 400) + r.dur * 1000 + 300))
  }
  const silence = () => { quiet(); if (data.stored) post(to('/api/audio/test'), { ch: 'off' }).catch(() => {}) }
  const cuts = setup.sub_cuts || []
  const setCuts = list => apply({ ...setup, sub_cuts: [...list].sort((a, b) => a.hz - b.hz) })
  const weakHere = () => { const hz = Math.round(hzAt(sweep, 300)); silence(); if (hz) setWeak(hz) }
  /** The note sounding now booms: the sub plays it softer from here on (the sweep goes on, so the cut is heard). */
  const badHere = () => {
    const hz = Math.round(hzAt(sweep, 300))
    if (!hz || cuts.length >= 8 || cuts.some(c => Math.abs(c.hz - hz) / hz < 0.08)) return
    setCuts([...cuts, { hz, db: -6, q: 5 }])
  }
  const stopProbe = () => Promise.all([...new Set(sockets.map(s => s.unit))].map(u => post(onUnit(u, '/api/audio/probe'), { stop: 1 }).catch(() => {})))
  const stop = () => { quiet(); if (match && !match.done) setMatch(null); stopProbe(); if (data.stored) post(to('/api/audio/test'), { ch: 'off' }).catch(() => {}) }

  // ---- Connect ------------------------------------------------------------------------------------

  const useUsb = unit => { setPick({ kind: 'usb', units: [unit] }); apply(feedUsb(setup, unit)) }
  const useJacks = list => {
    setPick({ kind: 'jack', units: list })
    apply(feedJacks(list.length ? withSpeakers(setup, x => ({ ...x, on: true })) : setup, list))
    // A unit's own sound has to leave by its jack for the amplifier to get it.
    list.forEach(u => { if (units.find(x => x.unit === u)?.route !== 'headphone') post(onUnit(u, '/api/audio'), { route: 'headphone' }).catch(e => toast(e.message, true)) })
  }
  const toggleJack = u => { const have = source?.kind === 'jack' ? source.units : []; useJacks(have.includes(u) ? have.filter(x => x !== u) : [...have, u].slice(0, 3)) }
  const setLayout = k => apply(withSpeakers(setup, x => ({ ...x, on: LAYOUTS[k].includes(x.ch) })))

  // ---- Match --------------------------------------------------------------------------------------

  const playSocket = k => { const so = sockets[k]; return post(onUnit(so.unit, '/api/audio/probe'), { out: so.out, index: so.index, dur: 30 }).catch(e => toast(e.message, true)) }
  const startMatch = async () => { quiet(); await flush(); setMatch({ i: 0, got: {} }); playSocket(0) }
  const finishMatch = got => {
    stopProbe()
    const next = withSpeakers(setup, x => {
      const k = Object.keys(got).find(k => got[k] === x.ch)
      return { ...x, feed: x.on && k != null ? { ...sockets[k] } : null }
    })
    apply(next)
    const missing = onChs(next).filter(c => !sp(next, c).feed)
    setMatch({ done: true, missing })
    if (missing.length < onChs(next).length) setTimeout(() => say('all'), 600)
  }
  /** The output playing is [ch]'s (or nobody's: null). The next one plays, or the result is kept. */
  const answer = ch => {
    const got = { ...match.got, [match.i]: ch }
    if (ch) for (const k in got) if (+k !== match.i && got[k] === ch) got[k] = null
    const left = active.filter(c => !Object.values(got).includes(c))
    if (match.i + 1 >= sockets.length || !left.length) return finishMatch(got)
    setMatch({ i: match.i + 1, got }); playSocket(match.i + 1)
  }
  const matching = !!match && !match.done
  const StopBtn = (small = false) => html`<button class=${'btn sndstop' + (small ? ' small' : '')} onClick=${stop}>■ ${t('snd_stop')}</button>`
  /** A test's button: Stop while that test plays, so whatever sounds can be ended where it was started. */
  const Play = (key, label, start, cls = 'btn', off = false) => busy === key ? StopBtn(cls.includes('small'))
    : html`<button class=${cls} disabled=${off} onClick=${start}>▶ ${label}</button>`

  const tap = ch => {
    if (matching) return answer(ch)
    if (!data.stored || !source) { setStep('connect'); return }
    if (!sp(setup, ch).feed) { setStep('match'); return }
    say(ch)
  }

  const go = s => { if (matching) stop(); setStep(s) }
  const stepDone = { connect: !!source && data.stored, match: !!source && !unset.length && data.stored }
  const master = setup.master

  return html`<div class="snd">
    <${Sec} icon="WAVES" title=${t('snd_title')} sub=${t('snd_sub')} />
    <div class="sndbar">
      <label class="sndvol"><span>${t('snd_volume')}</span>
        <input type="range" min="-40" max="0" step="1" value=${clamp(master, -40, 0)} aria-label=${t('snd_volume')}
          onInput=${e => apply({ ...setup, master: +e.target.value }, { quick: true, undo: false })} />
        <b>${fmt(master, 0)} dB</b></label>
      <button class="btn small" disabled=${!hist.length} onClick=${undo}>↶ ${t('snd_undo')}</button>
      <button class="btn small" onClick=${stop}>■ ${t('snd_stop')}</button>
    </div>
    <div class="sndgrid"><div class="sndpic">
    <${Room} setup=${setup} live=${live} picking=${matching} socketName=${socketName} onTap=${tap} />
    <p class="muted sndhint center">${matching ? t('snd_match_now', match.i + 1, sockets.length) : t('snd_tap_hint')}</p>
    </div><div class="sndwork">
    <div class="sndsteps" role="tablist">${STEPS.map((s, i) => html`<button role="tab" aria-selected=${step === s} class=${(step === s ? 'on' : '') + (stepDone[s] ? ' done' : '')}
      data-step=${s} onClick=${() => go(s)}><i>${stepDone[s] ? '✓' : i + 1}</i>${t('snd_step_' + s)}</button>`)}</div>

    ${step === 'connect' && html`<div class="card sndpanel">
      <h3>${t('snd_connect_q')}</h3>
      <div class="sndchoices">
        ${online.filter(usbOf).map(u => html`<button class=${'sndchoice' + (source?.kind === 'usb' && source.units[0] === u.unit ? ' on' : '')} onClick=${() => useUsb(u.unit)}>
          <b>${t('snd_src_usb', u.name || u.unit)}</b><span>${t('snd_src_usb_sub', usbOf(u).name || 'USB', usbCount(u))}</span></button>`)}
        ${!online.some(usbOf) && html`<p class="muted sndhint">${t('snd_src_none')}</p>`}
        <div class=${'sndchoice' + (source?.kind === 'jack' ? ' on' : '')}>
          <b>${t('snd_src_jacks')}</b><span>${t('snd_src_jacks_sub')}</span>
          <div class="row" style="margin-top:8px">${online.map(u => html`<button class=${'btn small' + (source?.kind === 'jack' && source.units.includes(u.unit) ? ' primary' : '')}
            aria-pressed=${source?.kind === 'jack' && source.units.includes(u.unit)} onClick=${() => toggleJack(u.unit)}>${u.name || u.unit}</button>`)}</div>
        </div>
      </div>
      <h3>${t('snd_layout_q')}</h3>
      <${Seg} value=${layoutOf(setup)} onChange=${setLayout} options=${Object.keys(LAYOUTS).map(k => [k, k])} />
      <div class="row end sndnext"><button class="btn primary" disabled=${!source} onClick=${() => go('match')}>${t('snd_next')}</button></div>
    </div>`}

    ${step === 'match' && html`<div class="card sndpanel">
      ${!source ? html`<p class="muted">${t('snd_match_first')}</p>`
        : matching ? html`
          <h3>${t('snd_match_now', match.i + 1, sockets.length)}</h3>
          <p class="muted sndhint">${socketName(sockets[match.i])}</p>
          <div class="row"><button class="btn" onClick=${() => answer(null)}>${t('snd_match_none')}</button>
            <button class="btn" onClick=${() => playSocket(match.i)}>↻ ${t('snd_match_again')}</button>
            ${StopBtn()}</div>`
        : html`
          <p>${match?.done ? t('snd_match_done') : t('snd_match_intro')}</p>
          ${unset.length > 0 && data.stored && html`<p class="sndwarn">${t('snd_match_missing', unset.map(c => t('snd_ch_' + c)).join(', '))}</p>`}
          <div class="row"><button class=${'btn' + (match?.done && !unset.length ? '' : ' primary')} onClick=${startMatch}>▶ ${t(match?.done ? 'snd_match_restart' : 'snd_match_start')}</button>
            ${!unset.length && Play('say', t('snd_say_all'), () => say('all'))}
            ${match?.done && !unset.length && html`<button class="btn primary" onClick=${() => go('balance')}>${t('snd_next')}</button>`}</div>`}
    </div>`}

    ${step === 'balance' && html`<div class="card sndpanel">
      <p>${t('snd_bal_intro', t('snd_ch_' + ref))}</p>
      <div class="sndrows">${MAINS.filter(c => sp(setup, c).on).map(c => { const x = sp(setup, c); return html`<div class=${'sndrow' + (live === c ? ' live' : '')} key=${c}>
        <b>${t('snd_ch_' + c)}</b>
        ${c === ref ? html`<span class="muted sndref">${t('snd_reference')}</span>`
          : html`${Play('cmp' + c, t('snd_compare'), () => compare(c), 'btn small', !x.feed)}
            <${Stepper} value=${signed(x.trim)} unit="dB" decOff=${x.trim <= -20} incOff=${x.trim >= 10}
              onDec=${() => setSp(c, { trim: clamp(x.trim - 0.5, -20, 10) }, { quick: true })} onInc=${() => setSp(c, { trim: clamp(x.trim + 0.5, -20, 10) }, { quick: true })} />`}
      </div>` })}</div>
      <h3>${t('snd_dist_q')}</h3>
      <p class="muted sndhint">${t('snd_dist_hint')}</p>
      <div class="sndfields">${active.map(c => html`<label key=${c}>${t('snd_ch_' + c)}
        <span><input type="number" min="0.3" max="15" step="0.1" value=${sp(setup, c).dist} onChange=${e => setSp(c, { dist: clamp(+e.target.value || 2.5, 0.3, 15) })} /> m</span></label>`)}</div>
    </div>`}

    ${step === 'bass' && html`<div class="card sndpanel">
      ${!sub?.on ? html`<p class="muted">${t('snd_bass_none')}</p>` : html`
        <div class=${'sndrow' + (live === 'LFE' ? ' live' : '')}><b>${t('snd_sub_level')}</b>
          ${Play('cmpLFE', t('snd_compare'), () => compare('LFE'), 'btn small', !sub.feed || !ref)}
          <${Stepper} value=${signed(setup.lfe, 0)} unit="dB" decOff=${setup.lfe <= -20} incOff=${setup.lfe >= 10}
            onDec=${() => apply({ ...setup, lfe: clamp(setup.lfe - 1, -20, 10) }, { quick: true })} onInc=${() => apply({ ...setup, lfe: clamp(setup.lfe + 1, -20, 10) }, { quick: true })} /></div>

        <h3>${t('snd_bass_cross_t')}</h3>
        <p class="muted sndhint">${t('snd_bass_cross_p')}</p>
        <div class="row sndtool">
          ${busy === 'fronts' && html`<button class="btn primary" onClick=${weakHere}>${t('snd_weak_here')}</button>`}
          ${Play('fronts', t('snd_sweep_fronts'), () => tone('fronts', { ch: 'front', signal: 'sweep', from: 300, to: 40, dur: 14, raw: 1 }))}
          ${sweep?.kind === 'fronts' && html`<${HzNow} sweep=${sweep} />`}
        </div>
        ${weak > 0 && html`<p class="sndfound">${t('snd_cross_suggest', weak, suggest(weak))}
          ${setup.crossover !== suggest(weak) && html` <button class="btn small primary" onClick=${() => apply({ ...setup, crossover: suggest(weak) })}>${t('snd_use', suggest(weak))}</button>`}</p>`}
        <${Seg} value=${setup.crossover} onChange=${v => apply({ ...setup, crossover: v })}
          options=${[...new Set([...CROSSOVERS, setup.crossover])].sort((a, b) => a - b).map(v => [v, t('snd_hz', v)])} />
        <div class="row sndtool">${Play('hand', t('snd_handover'), () => tone('hand', { ch: 'front', signal: 'sweep', from: 40, to: 300, dur: 10 }))}
          ${sweep?.kind === 'hand' && html`<${HzNow} sweep=${sweep} />`}</div>
        <p class="muted sndhint">${t('snd_handover_hint')}</p>

        <h3>${t('snd_pol_t')}</h3>
        <div class="sndrow">${Play('pol', t('snd_pol_play'), () => tone('pol', { ch: 'front', signal: 'sine', from: setup.crossover, dur: 20 }))}
          <b />${t('snd_invert_sub')}<${Switch} on=${sub.invert} label=${t('snd_invert_sub')} onChange=${v => setSp('LFE', { invert: v })} /></div>
        <p class="muted sndhint">${t('snd_invert_hint')}</p>

        <h3>${t('snd_bad_t')}</h3>
        <p class="muted sndhint">${t('snd_bad_p')}</p>
        <div class="row sndtool">
          ${busy === 'sub' && html`<button class="btn primary" disabled=${cuts.length >= 8} onClick=${badHere}>${t('snd_bad_here')}</button>`}
          ${Play('sub', t('snd_sweep_sub'), () => tone('sub', { ch: 'LFE', signal: 'sweep', from: 20, to: 160, dur: 24, raw: 1 }), 'btn', !sub.feed)}
          ${sweep?.kind === 'sub' && html`<${HzNow} sweep=${sweep} />`}
        </div>
        <div class="sndrows">${cuts.map((c, i) => html`<div class="sndrow sndcut" key=${c.hz}>
          <b>${t('snd_hz', c.hz)}</b>
          ${Play('cut' + c.hz, t('snd_cut_play'), () => tone('cut' + c.hz, { ch: 'LFE', signal: 'sine', from: c.hz, dur: 6, raw: 1 }), 'btn small')}
          <${Seg} small value=${c.db} onChange=${v => setCuts(cuts.map((x, k) => k === i ? { ...x, db: v } : x))} options=${[-3, -6, -9, -12].map(v => [v, v + ' dB'])} />
          <button class="btn small danger" aria-label=${t('snd_cut_remove')} onClick=${() => setCuts(cuts.filter((_, k) => k !== i))}>✕</button>
        </div>`)}</div>

        <h3>${t('snd_low_t')}</h3>
        <${Seg} value=${setup.sub_low || 0} onChange=${v => apply({ ...setup, sub_low: v })} options=${[0, 25, 30, 35, 40].map(v => [v, v ? t('snd_hz', v) : t('snd_low_off')])} />
        <p class="muted sndhint">${t('snd_low_hint')}</p>`}
    </div>`}

    ${step === 'listen' && html`<div class="card sndpanel">
      <div class="row">${Play('say', t('snd_say_all'), () => say('all'), 'btn primary', !stepDone.match)}</div>
      ${!stepDone.match && html`<p class="muted sndhint">${t('snd_match_first')}</p>`}
      <h3>${t('snd_fx_title')}</h3>
      <div class="row"><span class="muted">${t('snd_from')}</span>
        <${Seg} small value=${fxWall} onChange=${setFxWall} options=${WALLS.map(w => [w, t('room_s_' + w)])} /></div>
      <div class="row" style="margin-top:10px">${FX.map(s => html`<button class="btn" disabled=${!stepDone.match} onClick=${() => run('/api/audio/fx', { sound: s, wall: fxWall })}>▶ ${t('snd_fx_' + s)}</button>`)}
        <button class="btn" disabled=${!stepDone.match} onClick=${() => run('/api/audio/fx', { sound: 'whoosh', wall: 'left', to_wall: 'right', dur: '2.5' })}>▶ ${t('snd_fly')}</button></div>
      <h3>${t('snd_own_title')}</h3>
      <div class="row"><button class="btn" disabled=${!stepDone.match} onClick=${() => run('/api/audio/test', { ch: 'synth', signal: 'synth' })}>▶ ${t('snd_synth')}</button></div>
      <p class="muted sndhint">${t('snd_own_hint')}</p>
      <h3>${t('snd_film_title')}</h3>
      <div class="row">${Play('film2', t('snd_film_stereo'), () => film(false), 'btn', !stepDone.match)}
        ${Play('film6', t('snd_film_51'), () => film(true), 'btn', !stepDone.match)}</div>
      <p class="muted sndhint" data-receiver=${receiver}>${t('snd_film_' + (receiver === 'on' ? 'on' : /^(preparing|waiting|restarting|starting|not checked|ready at)/.test(receiver) ? 'wait' : receiver === 'no root' ? 'noroot' : 'off'))}</p>
      <h3>${t('snd_music')}</h3>
      <${Seg} value=${setup.music} onChange=${v => apply({ ...setup, music: v })} options=${['stereo', 'wide', 'matrix'].map(m => [m, t('snd_music_' + m)])} />
      <p class="muted sndhint">${t('snd_music_hint')}</p>
    </div>`}

    <details class="snddetails">
      <summary>${t('snd_details')}</summary>
      <div class="sndtable">
        <div class="sndtr head"><span /><span>${t('snd_output')}</span><span>${t('snd_angle')}</span><span>${t('snd_dist')}</span><span>${t('snd_trim')}</span><span>${t('snd_invert')}</span></div>
        ${active.map(c => { const x = sp(setup, c); const k = sockets.findIndex(s => sameFeed(s, x.feed)); return html`<div class="sndtr" key=${c}>
          <b>${t('snd_ch_' + c)}</b>
          <select value=${k} aria-label=${t('snd_output')} onChange=${e => setSp(c, { feed: +e.target.value < 0 ? null : { ...sockets[+e.target.value] } })}>
            <option value="-1">–</option>${sockets.map((s, i) => html`<option value=${i}>${socketName(s)}</option>`)}</select>
          ${c === 'LFE' ? html`<span />` : html`<input type="number" min="-180" max="180" step="5" value=${x.az} aria-label=${t('snd_angle')} onChange=${e => setSp(c, { az: clamp(+e.target.value || 0, -180, 180) })} />`}
          <input type="number" min="0.3" max="15" step="0.1" value=${x.dist} aria-label=${t('snd_dist')} onChange=${e => setSp(c, { dist: clamp(+e.target.value || 2.5, 0.3, 15) })} />
          <input type="number" min="-20" max="10" step="0.5" value=${x.trim} aria-label=${t('snd_trim')} onChange=${e => setSp(c, { trim: clamp(+e.target.value || 0, -20, 10) })} />
          <input type="checkbox" checked=${x.invert} aria-label=${t('snd_invert')} onChange=${e => setSp(c, { invert: e.target.checked })} />
        </div>` })}
      </div>
      <p class="muted sndhint">${t('snd_amp_hint')}</p>
      ${units.map(u => { const e = u.engine || {}; return html`<div class="sndunit" key=${u.unit}>
        <b>${u.name || u.unit}</b>${!u.online ? html`<span class="pill">${t('snd_offline')}</span>` : html`
          <span class="muted">${(u.feeds || []).map(f => t('snd_ch_' + f.ch)).join(', ') || t('snd_no_feeds')}</span>
          <span class="muted">${t('snd_usb')}: ${usbOf(u) ? `${usbOf(u).name} · ${usbCount(u)}` : t('snd_usb_none')}</span>
          <span class="muted">${t('snd_engine')}: ${e.state || 'off'}${e.device ? ` · ${e.device} · ${e.channels} ch` : ''}${e.state === 'playing' ? ` · ${fmt(e.latency_ms, 0)} ms` : ''}${e.underruns ? ` · ${e.underruns} underruns` : ''}</span>
          ${u.receiver && u.receiver.state !== 'off' && html`<span class="muted">${t('snd_receiver')}: ${u.receiver.state}${u.receiver.state === 'on' && u.receiver.cycles ? ` · ${fmt(u.receiver.cpu_pct, 1)} %` : ''}</span>`}
          ${e.error && html`<span class="err-text">${e.error}</span>`}`}
      </div>` })}
      <div class="row end"><button class="btn small danger" disabled=${!data.stored} onClick=${() => {
        stop(); post(to('/api/audio/room'), { setup: '' }).then(() => { setHist([]); setPick(null); setMatch(null); cur.current = null; return load() }).then(() => setStep('connect')).catch(e => toast(e.message, true))
      }}>${t('snd_remove')}</button></div>
    </details>
    </div></div>
  </div>`
}
