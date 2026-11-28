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
 * Focus − / +: a tap is one step, holding repeats at the firmware's own key-repeat pace; at the end of
 * the lens's travel the repeat stops and says so. Auto focus and Refocus after moving need the
 * projector's camera (f.autofocus null = none, the H713 HY350): not shown without it.
 */
function Focus({ unit, f, toast, flat = false, align = null }) {
  const timer = useRef(null)
  const cam = f.autofocus != null
  const [auto, setAuto] = useState(f.autofocus)
  const [afBusy, setAfBusy] = useState(false), [afTick, setAfTick] = useState(0)
  useEffect(() => setAuto(f.autofocus), [f.autofocus])
  const step = async (dir, held) => {
    try {
      const r = await post(on(unit, '/api/focus?' + q({ dir, held: held ? 1 : 0 }))); if (r?.error) throw new Error(r.error)
      // Only a running hold (or a tap) says it: the steps still on their way after the first answer stay quiet.
      if (r?.end && (timer.current || !held)) { stop(); toast(t('pj_focus_end')) }
    }
    catch (e) { stop(); toast(e.message, true) }
  }
  const stop = () => { clearInterval(timer.current); timer.current = null }
  const start = dir => { stop(); step(dir, false); timer.current = setInterval(() => step(dir, true), f.repeat_ms || 400) }
  useEffect(() => stop, [])
  const btn = (dir, label) => html`<button class="btn focusbtn" aria-label=${t('pj_focus') + ' ' + label}
    onPointerDown=${e => { e.preventDefault(); start(dir) }} onPointerUp=${stop} onPointerLeave=${stop} onPointerCancel=${stop}
    onKeyDown=${e => { if ((e.key === 'Enter' || e.key === ' ') && !e.repeat) start(dir) }} onKeyUp=${stop}>${label}</button>`
  const setAf = async v => {
    setAuto(v)
    try { const r = await post(on(unit, '/api/settings?' + q({ autofocus: v ? 'true' : 'false' }))); if (r?.error) throw new Error(r.error) }
    catch (e) { setAuto(!v); toast(e.message, true) }
  }
  const st = usePoll(on(unit, '/api/focus/auto') + '#' + afTick, 10000, cam)
  const autoFocus = async () => {
    setAfBusy(true)
    try { const r = await post(on(unit, '/api/focus/auto')); if (r?.error) throw new Error(r.error); toast(t('pj_af_done', fmt(r.gain_pct, 1) + ' %')) }
    catch (e) { toast(e.message, true) } finally { setAfBusy(false); setAfTick(x => x + 1) }
  }
  const last = st?.last
  const lastText = last && !last.error && t('pj_af_last', fmt(last.end, 3), last.at ? new Date(last.at).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }) : '')
  // Room setup's flat list: two label | control rows (Focus, Refocus after moving).
  if (flat) return html`<div class="psrow psfocus"><div class="pslabel"><span>${t('pj_focus')}</span><small>${t('pj_focus_hint')}${lastText ? ' · ' + lastText : ''}</small></div>
      <div class="psctl">${btn('down', '−')}${btn('up', '+')}
        ${cam && html`<button class="btn small pjaf" disabled=${afBusy || st?.running || st?.available === false} title=${st?.why_not || t('pj_af_hint')} onClick=${autoFocus}>
          ${afBusy || st?.running ? t('pj_af_running') : t('pj_af')}</button>`}${align}</div></div>
    ${cam && html`<div class="psrow"><div class="pslabel"><span>${t('pj_autofocus')}</span><small>${t('note_autofocus')}</small></div><${Switch} on=${auto} label=${t('pj_autofocus')} onChange=${setAf} /></div>`}`
  return html`<div class="pjfocus">
    <div class="row">${btn('down', '−')}${btn('up', '+')}
      ${cam && html`<button class="btn small primary pjaf" disabled=${afBusy || st?.running || st?.available === false} title=${st?.why_not || t('pj_af_hint')} onClick=${autoFocus}>
        ${afBusy || st?.running ? t('pj_af_running') : t('pj_af')}</button>`}${align}</div>
    ${last && !last.error && html`<p class="muted small">${t('pj_af_last', fmt(last.end, 3), last.at ? new Date(last.at).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }) : '')}</p>`}
    <p class="muted small">${t('pj_focus_hint')}</p>
    ${cam && html`<label class="pjswitch"><span>${t('pj_autofocus')}<small class="muted">${t('note_autofocus')}</small></span><${Switch} on=${auto} label=${t('pj_autofocus')} onChange=${setAf} /></label>`}
  </div>`
}
