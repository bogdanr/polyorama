import { memberPath as on } from '../play/media.js'
import { html, useState, useEffect, useRef } from '../../vendor/preact-htm.js'
import { post, q } from '../core/api.js'
import { Switch } from '../core/controls.js'
import { t } from '../core/i18n.js'
import { Icon, Seg, fmt } from '../core/ui.js'
import { usePoll } from './sensors.js'

/**
 * One wall's projector while it is being placed: position (tilt sensor live: tilt, roll, a level
 * line), picture (Auto align: measured size, what it is level with; the keystone state) and, on the
 * HY450, focus (the motor, press and hold; its count is relative and resets on reboot, so it is not
 * shown) and the vendor's refocus after a move. Three blocks side by side, stacked on a phone.
 */
export function ProjectorCalib({ w, toast }) {
  const unit = w.unit_id
  const [tick, setTick] = useState(0)
  const p = usePoll(on(unit, '/api/projector') + '#' + tick, 1000, !!w.online)
  const [busy, setBusy] = useState(false)
  const imu = p?.imu || {}, k = p?.keystone || {}, f = p?.focus
  const moving = imu.g != null && Math.abs(imu.g - 1) > 0.08
  // The level line: roll is 0 level, ±90 on a side, ±180 upside down; the line shows the offset from the nearest of those.
  const off = imu.roll == null ? 0 : ((imu.roll % 90) + 135) % 90 - 45
  const level = Math.abs(off) < 0.5 && Math.abs(imu.elevation ?? 99) < 0.5
  const pose = imu.pose && [t('pj_pose_' + imu.pose.kind), imu.pose.upside_down && t('pj_upside'), (imu.pose.rotation === 90 || imu.pose.rotation === 270) && t('pj_vertical')].filter(Boolean).join(' · ')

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
    <header class="pjhead"><h2>${w.name}</h2>${p && html`<${AutoAlign} unit=${unit} toast=${toast} onDone=${() => setTick(x => x + 1)} />`}</header>
    ${!p ? html`<p class="muted">–</p>` : html`<div class="pjgrid">
      <div class="pjblock">
        <h3>${t('pj_position')}</h3>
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
        <p class="pjstate">${moving ? t('pj_moving') : level ? t('pj_level') : pose || '–'}</p>
      </div>
      <div class="pjblock">
        <h3>${t('pj_picture')}</h3>
        <${AlignResult} unit=${unit} tick=${tick} />
        <${Compare} unit=${unit} tick=${tick} toast=${toast} />
        ${ksText && html`<p class="muted small">${t(ksText)}</p>`}
        ${(k.on || k.auto) && !k.synced && html`<button class="btn small" disabled=${busy} onClick=${ksOff}><${Icon} name="KEYSTONE" size=${16} />${t('pj_ks_off')}</button>`}
      </div>
      ${f && html`<div class="pjblock"><h3>${t('pj_focus')}</h3><${Focus} unit=${unit} f=${f} toast=${toast} /></div>`}
    </div>`}
  </section>`
}

/** "Auto align": measure the wall, level by the room's lines, the largest level picture (POST /api/align/auto, ~20 s). */
function AutoAlign({ unit, toast, onDone }) {
  const st = usePoll(on(unit, '/api/align/auto'), 5000, true)
  const [busy, setBusy] = useState(false)
  const run = async () => {
    setBusy(true)
    try {
      const r = await post(on(unit, '/api/align/auto?' + q({ apply: 1 })))
      if (r?.error) throw new Error(r.error)
      toast(t('pj_align_done', `${fmt(r.after.width_m, 2)} × ${fmt(r.after.height_m, 2)} m`)); onDone?.()
    } catch (e) { toast(e.message, true) } finally { setBusy(false) }
  }
  const why = st && !st.available ? (st.why_not === 'needs the Kinect for now' ? t('pj_align_kinect') : st.why_not === 'no projector camera' ? t('pj_align_nocam') : st.why_not) : null
  return html`<div class="pjalign">
    <button class="btn primary" disabled=${busy || st?.running || !st?.available} title=${why || t('pj_align_hint')} onClick=${run}>
      <${Icon} name="KEYSTONE" size=${18} />${busy || st?.running ? t('pj_aligning') : t('pj_auto_align')}</button>
    ${why && html`<small class="muted">${why}</small>`}
  </div>`
}

/** Yours vs auto: puts either alignment on the wall to judge them (inside an open session it is a step of it). */
function Compare({ unit, tick, toast }) {
  const [n, setN] = useState(0)
  const st = usePoll(on(unit, '/api/align/compare') + '#' + tick + '.' + n, 5000, true)
  const [busy, setBusy] = useState(false)
  if (!st?.mine || !st?.auto) return null
  const show = async v => {
    setBusy(true)
    try { const r = await post(on(unit, '/api/align/compare?' + q({ show: v }))); if (r?.error) throw new Error(r.error); setN(x => x + 1) }
    catch (e) { toast(e.message, true) } finally { setBusy(false) }
  }
  return html`<div class="pjcompare"><span class="muted small">${t('pj_compare')}</span>
    <${Seg} small value=${st.showing} disabled=${busy} onChange=${show} options=${[['mine', t('pj_compare_mine')], ['auto', t('pj_compare_auto')]]} /></div>`
}

/** The last auto align's result on this unit: the picture's size and what it is level with. */
function AlignResult({ unit, tick }) {
  const st = usePoll(on(unit, '/api/align/auto') + '#' + tick, 10000, true)
  const r = st?.last
  if (!r || r.error) return html`<p class="muted">${t('pj_align_none')}</p>`
  const when = r.at ? new Date(r.at).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }) : ''
  // Applied: the picture it made; measured only: the picture as it was.
  const s = r.applied ? r.after : { ...r.before, aspect: r.before.width_m / r.before.height_m }
  return html`<div class="pjresult">
    <p class="pjsize">${fmt(s.width_m, 2)} × ${fmt(s.height_m, 2)} m <span class="muted">· ${fmt(s.aspect, 2)}</span></p>
    <p class="muted small">${t(r.level_reference === 'room lines' ? 'pj_level_room' : 'pj_level_gravity')} · ${t(r.applied ? 'pj_align_applied' : 'pj_align_measured', when)}</p>
  </div>`
}

/** Focus − / +: a tap is one step, holding repeats at the firmware's own key-repeat pace. */
function Focus({ unit, f, toast }) {
  const timer = useRef(null)
  const [auto, setAuto] = useState(f.autofocus)
  const [afBusy, setAfBusy] = useState(false), [afTick, setAfTick] = useState(0)
  useEffect(() => setAuto(f.autofocus), [f.autofocus])
  const step = async (dir, held) => {
    try { const r = await post(on(unit, '/api/focus?' + q({ dir, held: held ? 1 : 0 }))); if (r?.error) throw new Error(r.error);  }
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
  const st = usePoll(on(unit, '/api/focus/auto') + '#' + afTick, 10000, true)
  const autoFocus = async () => {
    setAfBusy(true)
    try { const r = await post(on(unit, '/api/focus/auto')); if (r?.error) throw new Error(r.error); toast(t('pj_af_done', fmt(r.gain_pct, 1) + ' %')) }
    catch (e) { toast(e.message, true) } finally { setAfBusy(false); setAfTick(x => x + 1) }
  }
  const last = st?.last
  return html`<div class="pjfocus">
    <div class="row">${btn('down', '−')}${btn('up', '+')}
      <button class="btn small primary pjaf" disabled=${afBusy || st?.running || st?.available === false} title=${st?.why_not || t('pj_af_hint')} onClick=${autoFocus}>
        ${afBusy || st?.running ? t('pj_af_running') : t('pj_af')}</button></div>
    ${last && !last.error && html`<p class="muted small">${t('pj_af_last', fmt(last.end, 3), last.at ? new Date(last.at).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }) : '')}</p>`}
    <p class="muted small">${t('pj_focus_hint')}</p>
    <label class="pjswitch"><span>${t('pj_autofocus')}<small class="muted">${t('note_autofocus')}</small></span><${Switch} on=${auto} label=${t('pj_autofocus')} onChange=${setAf} /></label>
  </div>`
}
