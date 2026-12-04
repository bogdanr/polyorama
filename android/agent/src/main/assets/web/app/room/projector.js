import { memberPath as on } from '../play/media.js'
import { html, useState, useEffect, useRef } from '../../vendor/preact-htm.js'
import { post, q } from '../core/api.js'
import { Switch } from '../core/controls.js'
import { t } from '../core/i18n.js'
import { Icon, Seg, fmt } from '../core/ui.js'
import { usePoll } from './sensors.js'

/**
 * One wall's projector while it is being placed: position (tilt sensor live: tilt, roll, a level
 * line), picture (Auto align: measured size, what it is level with; the keystone state) and, on a
 * wall with a focus motor (HY450 family, HY350), focus (press and hold; its count is relative and
 * resets on reboot, so it is not shown) and, with a camera, Auto focus and the vendor's refocus after a
 * move. Three blocks side by side, stacked on a phone.
 */
export function ProjectorCalib({ w, toast }) {
  const unit = w.unit_id
  const [tick, setTick] = useState(0)
  const p = usePoll(on(unit, '/api/projector') + '#' + tick, 1000, !!w.online)
  const [busy, setBusy] = useState(false)
  const k = p?.keystone || {}, f = p?.focus
  const ksOff = async () => {
    // The HY300 reloads its corners by restarting the display: say so first.
    if (p?.model === 'hy300' && k.on && !confirm(t('pj_ks_black'))) return
    setBusy(true)
    try { const r = await post(on(unit, '/api/keystone/off')); if (r?.error) throw new Error(r.error); toast(t('pj_ks_done')); setTick(x => x + 1) }
    catch (e) { toast(e.message, true) } finally { setBusy(false) }
  }
  // The HY300's corners belong to its own menu (on = null): only its auto keystone is known here.
  const ksText = k.synced ? (k.follows === 'tilt' ? 'pj_ks_tilt' : 'pj_ks_synced') : k.on ? 'pj_ks_on' : k.auto ? 'pj_ks_auto' : k.on === false ? 'pj_ks_off_state' : null
  return html`<section class="card projcalib">
    ${!p ? html`<p class="muted">–</p>` : html`<div class="pjgrid">
      <div class="pjblock">
        <h3>${t('pj_picture')}</h3>
        <${AlignResult} unit=${unit} tick=${tick} />
        <${Compare} unit=${unit} tick=${tick} toast=${toast} />
        ${ksText && html`<p class="muted small">${t(ksText)}</p>`}
        ${(k.on || k.auto) && !k.synced && html`<button class="btn small" disabled=${busy} onClick=${ksOff}><${Icon} name="KEYSTONE" size=${16} />${t('pj_ks_off')}</button>`}
        ${!f && w.online && html`<${AutoAlign} unit=${unit} toast=${toast} onDone=${() => setTick(x => x + 1)} />`}
      </div>
      ${f && html`<div class="pjblock"><h3>${t('pj_focus')}</h3><${Focus} unit=${unit} f=${f} toast=${toast}
        align=${w.online && html`<${AutoAlign} unit=${unit} toast=${toast} inline=${true} onDone=${() => setTick(x => x + 1)} />`} /></div>`}
    </div>`}
  </section>`
}

/**
 * Room setup's "Projector settings" first group, flat (no card): the alignment state (Auto align beside
 * it only without a focus motor; else beside the focus buttons), the keystone sentence as its hint, Yours/Auto, and with a focus motor a Focus row.
 * Same calls as ProjectorCalib; the level gauge already sits beside the view tabs.
 */
export function ProjectorAlignRows({ w, alignment, toast, onDone }) {
  const unit = w.unit_id
  const [tick, setTick] = useState(0)
  const p = usePoll(on(unit, '/api/projector') + '#' + tick, 1000, !!w.online)
  const [busy, setBusy] = useState(false)
  const k = p?.keystone || {}, f = p?.focus
  const ksOff = async () => {
    if (p?.model === 'hy300' && k.on && !confirm(t('pj_ks_black'))) return
    setBusy(true)
    try { const r = await post(on(unit, '/api/keystone/off')); if (r?.error) throw new Error(r.error); toast(t('pj_ks_done')); setTick(x => x + 1) }
    catch (e) { toast(e.message, true) } finally { setBusy(false) }
  }
  const ksText = k.synced ? (k.follows === 'tilt' ? 'pj_ks_tilt' : 'pj_ks_synced') : k.on ? 'pj_ks_on' : k.auto ? 'pj_ks_auto' : k.on === false ? 'pj_ks_off_state' : null
  const aligned = () => { setTick(x => x + 1); onDone?.() }
  return html`<section class="psgroup psalign">
    <h3>${t('ps_alignment')}</h3>
    <div class="psrow"><div class="pslabel"><${AlignResult} unit=${unit} tick=${tick} flat=${true} byHand=${alignment === 'fine_tuned' || alignment === 'stale'} />
      ${ksText && html`<small>${t(ksText)}</small>`}</div>
      <div class="psctl">
        ${(k.on || k.auto) && !k.synced && html`<button class="btn small" disabled=${busy} onClick=${ksOff}>${t('pj_ks_off')}</button>`}
        ${w.online && !f && html`<${AutoAlign} unit=${unit} toast=${toast} onDone=${aligned} />`}</div></div>
    <${Compare} unit=${unit} tick=${tick} toast=${toast} flat=${true} />
    ${f && html`<${Focus} unit=${unit} f=${f} toast=${toast} flat=${true} align=${w.online && html`<${AutoAlign} unit=${unit} toast=${toast} inline=${true} onDone=${aligned} />`} />`}
  </section>`
}

/** The live tilt/level gauge on its own, to sit beside the view tabs. Polls the wall's IMU. */
export function ProjectorLevel({ unit }) {
  const p = usePoll(on(unit, '/api/projector'), 1500, true)
  const imu = p?.imu
  if (!imu) return null
  const moving = imu.g != null && Math.abs(imu.g - 1) > 0.08
  // The level line: roll 0 is level, ±90 on a side, ±180 upside down; show the offset from the nearest.
  const off = imu.roll == null ? 0 : ((imu.roll % 90) + 135) % 90 - 45
  const level = Math.abs(off) < 0.5 && Math.abs(imu.elevation ?? 99) < 0.5
  const pose = imu.pose && [t('pj_pose_' + imu.pose.kind), imu.pose.upside_down && t('pj_upside'), (imu.pose.rotation === 90 || imu.pose.rotation === 270) && t('pj_vertical')].filter(Boolean).join(' · ')
  return html`<div class="pjlevel" title=${t('pj_position')}>
    <div class="pjimu">
      <svg viewBox="-50 -50 100 100" aria-hidden="true">
        <circle class="ring" r="44" />
        <line class="ref" x1="-44" y1="0" x2="44" y2="0" />
        <line class=${'lvl' + (level ? ' ok' : '')} x1="-40" y1="0" x2="40" y2="0" transform=${`rotate(${(-off).toFixed(1)})`} />
      </svg>
      <dl class="pjnums">
        <dt>${t('pj_tilt')}</dt><dd>${fmt(imu.elevation, 1)}°</dd>
        <dt>${t('pj_roll')}</dt><dd>${fmt(off, 1)}°</dd>
      </dl>
    </div>
    <span class=${'pjstate' + (level ? ' ok' : '')}>${moving ? t('pj_moving') : level ? t('pj_level') : pose || ''}</span>
  </div>`
}

/** "Auto align": measure the wall, level by the room's lines, the largest level picture (POST /api/align/auto, ~20 s).
 *  compact: a small button for the identity bar that hides itself unless the wall has a Kinect or camera.
 *  inline: a small button beside Auto focus (owner 2026-11-09: the two belong together), its reason under it. */
export function AutoAlign({ unit, toast, onDone, compact = false, inline = false }) {
  const st = usePoll(on(unit, '/api/align/auto'), 5000, true)
  const [busy, setBusy] = useState(false)
  // In the identity bar, show nothing until we know a Kinect/camera makes auto align possible.
  if (compact && !st?.available && !st?.running) return null
  const run = async () => {
    setBusy(true)
    try {
      const r = await post(on(unit, '/api/align/auto?' + q({ apply: 1 })))
      if (r?.error) throw new Error(t('pj_align_failed', r.error))
      // Without a Kinect the projector's own camera keystone squares it: no size measured then.
      // No camera could measure: the tilt sensor made the sides vertical (owner 2026-11-28), said as such.
      toast(r.after ? t('pj_align_done', `${fmt(r.after.width_m, 2)} × ${fmt(r.after.height_m, 2)} m`) : t(r.source === 'tilt sensor' ? 'pj_align_done_tilt' : 'pj_align_done_cam')); onDone?.()
    } catch (e) { toast(e.message, true) } finally { setBusy(false) }
  }
  const why = st && !st.available ? (st.why_not === 'needs the Kinect for now' ? t('pj_align_kinect') : st.why_not === 'no projector camera' ? t('pj_align_nocam') : st.why_not) : null
  return html`<div class="pjalign">
    <button class=${'btn ' + (compact || inline ? 'small' : 'primary')} disabled=${busy || st?.running || !st?.available} title=${why || t('pj_align_hint')} onClick=${run}>
      <${Icon} name="KEYSTONE" size=${compact ? 16 : 18} />${busy || st?.running ? t('pj_aligning') : t('pj_auto_align')}</button>
    ${!compact && why && html`<small class="muted">${why}</small>`}
  </div>`
}

/** Yours vs auto: puts either alignment on the wall to judge them (inside an open session it is a step of it). */
function Compare({ unit, tick, toast, flat = false }) {
  const [n, setN] = useState(0)
  const st = usePoll(on(unit, '/api/align/compare') + '#' + tick + '.' + n, 5000, true)
  const [busy, setBusy] = useState(false)
  if (!st?.mine || !st?.auto) return null
  const show = async v => {
    setBusy(true)
    try { const r = await post(on(unit, '/api/align/compare?' + q({ show: v }))); if (r?.error) throw new Error(r.error); setN(x => x + 1) }
    catch (e) { toast(e.message, true) } finally { setBusy(false) }
  }
  if (flat) return html`<div class="psrow"><div class="pslabel"><span>${t('ps_compare')}</span><small>${t('ps_compare_hint')}</small></div>
    <${Seg} small value=${st.showing} disabled=${busy} onChange=${show} options=${[['mine', t('pj_compare_mine')], ['auto', t('pj_compare_auto')]]} /></div>`
  return html`<div class="pjcompare"><span class="muted small">${t('pj_compare')}</span>
    <${Seg} small value=${st.showing} disabled=${busy} onChange=${show} options=${[['mine', t('pj_compare_mine')], ['auto', t('pj_compare_auto')]]} /></div>`
}

/** The last auto align's result on this unit: the picture's size and what it is level with. */
function AlignResult({ unit, tick, flat = false, byHand = false }) {
  const st = usePoll(on(unit, '/api/align/auto') + '#' + tick, 10000, true)
  const r = st?.last
  // The last run failed: say why, where the button is (a toast alone was missed, owner 2026-11-28 on p3).
  if (r?.error) return flat ? html`<span>${t(byHand ? 'ps_by_hand' : 'ps_not_measured')}</span><small class="err-text">${t('pj_align_failed', r.error)}</small>`
    : html`<p class="err-text small">${t('pj_align_failed', r.error)}</p>`
  // No auto align yet: a wall aligned by hand says so (the header's "Fine-tuned" must not contradict it).
  if (!r) return flat ? html`<span>${t(byHand ? 'ps_by_hand' : 'ps_not_measured')}</span><small>${t(byHand ? 'ps_by_hand_hint' : 'ps_not_measured_hint')}</small>` : html`<p class="muted">${t('pj_align_none')}</p>`
  const when = r.at ? new Date(r.at).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }) : ''
  // Applied: the picture it made; measured only: the picture as it was.
  // The projector's own camera keystone (no Kinect) squares the picture without measuring its size.
  if (!r.after && !r.before) {
    const what = t(r.source === 'tilt sensor' ? 'pj_align_done_tilt' : 'pj_align_done_cam')
    return flat ? html`<span>${what}</span><small>${t('pj_align_applied', when)}</small>` : html`<div class="pjresult"><p class="muted small">${what} · ${t('pj_align_applied', when)}</p></div>`
  }
  const s = r.applied ? r.after : { ...r.before, aspect: r.before.width_m / r.before.height_m }
  return html`<div class="pjresult">
    <p class="pjsize">${fmt(s.width_m, 2)} × ${fmt(s.height_m, 2)} m <span class="muted">· ${fmt(s.aspect, 2)}</span></p>
    <p class="muted small">${t(r.level_reference === 'room lines' ? 'pj_level_room' : 'pj_level_gravity')} · ${t(r.applied ? 'pj_align_applied' : 'pj_align_measured', when)}</p>
  </div>`
}

/**
 * The Focus card (plan focus-v1 FX4, owner 2026-12-04: one row « − + », coarse outside, Auto focus to the right
 * with Auto align beside it, a status line, the hint, the vendor's refocus under More).
 * − / + are one motor step, « » ten (coarse=1); holding repeats, one request at a time, at the firmware's
 * key-repeat pace. The motor's count is relative and resets at reboot, so it is never shown. Auto focus runs on
 * the projector in the background: the status line follows it (GET /api/focus/auto progress) with a Stop, then
 * says what the last run did. Without a camera (f.autofocus null, the H713 HY350) only the buttons show.
 */
function Focus({ unit, f, toast, flat = false, align = null }) {
  const held = useRef(null)
  // The button being pressed is drawn pressed (the pointer handlers prevent the browser's own :active), for
  // at least PRESS_MS so a quick tap is seen too.
  const [down, setDown] = useState(null)
  const downAt = useRef(0)
  const release = key => setTimeout(() => setDown(d => d === key ? null : d), Math.max(0, PRESS_MS - (Date.now() - downAt.current)))
  const cam = f.autofocus != null
  const [auto, setAuto] = useState(f.autofocus)
  const [afBusy, setAfBusy] = useState(false), [afTick, setAfTick] = useState(0)
  useEffect(() => setAuto(f.autofocus), [f.autofocus])
  const [fast, setFast] = useState(false)
  const st = usePoll(on(unit, '/api/focus/auto') + '#' + afTick, fast || afBusy ? 700 : 10000, cam)
  const running = !!st?.running
  useEffect(() => setFast(running), [running])
  // The run's end: say what it did, once.
  const wasRunning = useRef(false)
  useEffect(() => {
    if (running) { wasRunning.current = true; setAfBusy(false); return }
    if (!wasRunning.current || !st?.last) return
    wasRunning.current = false
    const l = st.last
    if (l.ok) toast(l.gain_pct > 1 ? t('pj_af_done', fmt(l.gain_pct, 0) + ' %') : t('pj_af_same'))
    else if (l.error !== 'stopped') toast(t('pj_af_failed', l.error || '?'), true)
  }, [running, st?.last?.at])
  const step = async (dir, coarse, isHeld) => {
    const r = await post(on(unit, '/api/focus?' + q({ dir, held: isHeld ? 1 : 0, coarse: coarse ? 1 : 0 })))
    if (r?.error) throw new Error(r.error)
    return r
  }
  // Press and hold: one request at a time (a coarse step takes ~0.5 s), the next as soon as the last is done.
  const start = async (dir, coarse) => {
    const me = {}; held.current = me
    const key = dir + (coarse ? 'c' : ''); setDown(key); downAt.current = Date.now()
    let first = true
    try {
      while (held.current === me) {
        const t0 = Date.now()
        const r = await step(dir, coarse, !first)
        if (r?.end) { toast(t('pj_focus_end')); break }
        if (first) { first = false; await sleep(Math.max(0, 350 - (Date.now() - t0))); continue }
        await sleep(Math.max(0, (f.repeat_ms || 400) - (Date.now() - t0)))
      }
    } catch (e) { toast(e.message, true) }
    if (held.current === me) held.current = null
    release(key)
  }
  const stop = () => { held.current = null }
  useEffect(() => stop, [])
  const btn = (dir, coarse) => {
    const label = t(coarse ? (dir === 'up' ? 'pj_focus_coarse_up' : 'pj_focus_coarse_down') : (dir === 'up' ? 'pj_focus_fine_up' : 'pj_focus_fine_down'))
    return html`<button class=${'btn focusbtn' + (coarse ? ' coarse' : '') + (down === dir + (coarse ? 'c' : '') ? ' pressed' : '')} aria-pressed=${down === dir + (coarse ? 'c' : '')} aria-label=${label} title=${label} disabled=${running}
      onPointerDown=${e => { e.preventDefault(); e.currentTarget.setPointerCapture?.(e.pointerId); start(dir, coarse) }}
      onPointerUp=${stop} onPointerCancel=${stop} onLostPointerCapture=${stop}
      onKeyDown=${e => { if ((e.key === 'Enter' || e.key === ' ') && !e.repeat) { e.preventDefault(); start(dir, coarse) } }} onKeyUp=${stop}>
      ${coarse ? html`<svg viewBox="0 0 24 24" width="22" height="22" aria-hidden="true"><path d=${dir === 'up' ? 'M5 6l6 6-6 6M12 6l6 6-6 6' : 'M19 6l-6 6 6 6M12 6l-6 6 6 6'} fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"/></svg>`
        : dir === 'up' ? '+' : '−'}</button>`
  }
  const setAf = async v => {
    setAuto(v)
    try { const r = await post(on(unit, '/api/settings?' + q({ autofocus: v ? 'true' : 'false' }))); if (r?.error) throw new Error(r.error) }
    catch (e) { setAuto(!v); toast(e.message, true) }
  }
  const autoFocus = async () => {
    setAfBusy(true)
    try { const r = await post(on(unit, '/api/focus/auto')); if (r?.error) throw new Error(r.error); setAfTick(x => x + 1) }
    catch (e) { setAfBusy(false); toast(e.message, true) }
  }
  const stopAf = async () => { try { await post(on(unit, '/api/focus/auto/stop')) } catch (e) { toast(e.message, true) } setAfTick(x => x + 1) }
  return html`<div class=${'pjfocus' + (flat ? ' flat' : '')}>
    ${flat && html`<div class="pslabel"><span>${t('pj_focus')}</span></div>`}
    <div class="pjfocusrow">
      <div class="focuspad" role="group" aria-label=${t('pj_focus')}>${btn('down', true)}${btn('down', false)}${btn('up', false)}${btn('up', true)}</div>
      ${(cam || align) && html`<div class="focusauto">
        ${cam && html`<button class="btn small primary pjaf" disabled=${afBusy || running || st?.available === false} title=${st?.why_not || t('pj_af_hint')} onClick=${autoFocus}>${t('pj_af')}</button>`}
        ${align}</div>`}
    </div>
    ${cam && html`<${AfStatus} st=${st} busy=${afBusy} onStop=${stopAf} />`}
    <p class="muted small">${t('pj_focus_hint')}</p>
    ${cam && html`<details class="pjmore"><summary>${t('adv_more')}</summary>
      <label class="pjswitch"><span>${t('pj_autofocus')}<small class="muted">${t('note_autofocus')}</small></span><${Switch} on=${auto} label=${t('pj_autofocus')} onChange=${setAf} /></label>
    </details>`}
  </div>`
}

const PRESS_MS = 180
const sleep = ms => new Promise(r => setTimeout(r, ms))

/** The status line under the focus buttons: the run's progress with Stop, else what the last run did. */
function AfStatus({ st, busy, onStop }) {
  const p = st?.progress
  if (st?.running || busy) {
    const gain = p && p.start > 0 ? (p.best / p.start - 1) * 100 : 0
    const text = !p || p.phase === 'start' ? t('pj_af_p_start')
      : p.phase === 'search' ? t('pj_af_p_search', p.steps)
      : t(p.phase === 'fine' ? 'pj_af_p_fine' : 'pj_af_p_walk', fmt(Math.max(0, gain), 0) + ' %', p.steps)
    return html`<div class="afstatus live" role="status"><span class="afdot" aria-hidden="true"></span><span>${text}</span>
      <button class="btn small" onClick=${onStop}>${t('pj_af_stop')}</button></div>`
  }
  const l = st?.last
  if (!l || !l.at) return null
  const when = new Date(l.at).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })
  const text = l.ok ? (l.gain_pct > 1 ? t('pj_af_last_ok', when, fmt(l.gain_pct, 0) + ' %') : t('pj_af_last_same', when))
    : l.error === 'stopped' ? t('pj_af_last_stopped', when) : t('pj_af_last_fail', when, l.error || '?')
  return html`<div class=${'afstatus' + (l.ok ? ' ok' : ' bad')} role="status"><span>${text}</span></div>`
}
