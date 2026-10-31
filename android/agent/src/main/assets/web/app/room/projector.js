import { memberPath as on } from '../play/media.js'
import { html, useState, useEffect, useRef } from '../../vendor/preact-htm.js'
import { post, q } from '../core/api.js'
import { Switch } from '../core/controls.js'
import { t } from '../core/i18n.js'
import { Icon, fmt } from '../core/ui.js'
import { usePoll } from './sensors.js'

/**
 * One wall's projector while it is being placed (plan hy450-keystone-off-v1): the tilt sensor live
 * (tilt and roll, a level line), whether the built-in keystone reshapes the picture (with the
 * switch-off), and on the HY450 the focus motor (press and hold) and autofocus.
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
    <h2>${w.name}</h2>
    ${!p ? html`<p class="muted">–</p>` : html`<div class="pjimu">
      <svg viewBox="-50 -50 100 100" aria-hidden="true">
        <circle class="ring" r="44" />
        <line class="ref" x1="-44" y1="0" x2="44" y2="0" />
        <line class=${'lvl' + (level ? ' ok' : '')} x1="-40" y1="0" x2="40" y2="0" transform=${`rotate(${(-off).toFixed(1)})`} />
      </svg>
      <div class="pjnums">
        <span><b>${t('pj_tilt')}</b> ${fmt(imu.elevation, 1)}°</span>
        <span><b>${t('pj_roll')}</b> ${fmt(off, 1)}°</span>
        <span class="muted">${moving ? t('pj_moving') : level ? t('pj_level') : pose || '–'}</span>
      </div>
    </div>
    ${ksText && html`<p class="muted">${t(ksText)}</p>`}
    ${(k.on || k.auto) && html`<button class="btn small primary" disabled=${busy} onClick=${ksOff}><${Icon} name="KEYSTONE" size=${16} />${t('pj_ks_off')}</button>`}
    ${f && html`<${Focus} unit=${unit} f=${f} toast=${toast} />`}`}
  </section>`
}

/** Focus − / +: a tap is one step, holding repeats at the firmware's own key-repeat pace. */
function Focus({ unit, f, toast }) {
  const timer = useRef(null)
  const [pos, setPos] = useState(f.position)
  const [auto, setAuto] = useState(f.autofocus)
  useEffect(() => setPos(f.position), [f.position])
  useEffect(() => setAuto(f.autofocus), [f.autofocus])
  const step = async (dir, held) => {
    try { const r = await post(on(unit, '/api/focus?' + q({ dir, held: held ? 1 : 0 }))); if (r?.error) throw new Error(r.error); if (r?.position != null) setPos(r.position) }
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
  return html`<div class="pjfocus">
    <div class="row"><b>${t('pj_focus')}</b>${btn('down', '−')}<span class="pos">${pos ?? '–'}</span>${btn('up', '+')}</div>
    <p class="muted">${t('pj_focus_hint')}</p>
    <div class="row"><b>${t('pj_autofocus')}</b><${Switch} on=${auto} label=${t('pj_autofocus')} onChange=${setAf} /></div>
  </div>`
}
