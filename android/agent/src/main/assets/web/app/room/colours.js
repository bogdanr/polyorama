import { html, useState, useEffect, useRef } from '../../vendor/preact-htm.js'
import { api, post, on, q } from '../core/api.js'
import { t } from '../core/i18n.js'
import { accentVar } from '../core/ui.js'

const FIELDS = ['white', 'red', 'green', 'blue', 'black']
const CHANNELS = ['red', 'green', 'blue']
const SWATCH = { white: '#fff', red: '#f00', green: '#0f0', blue: '#00f', black: '#000' }

/**
 * The colour check (plan colour-test v1): plain white, red, green, blue or black on one projector
 * or on every projector of the room, and each projector's colour match (how much of each channel
 * it shows) next to it, so the walls can be brought to the same white while they all show it.
 *
 * Nothing starts by opening the task. Leaving it ends the test on every wall of the room.
 */
export function ColourCheck({ walls, roomId, toast }) {
  const [target, setTarget] = useState('room')
  const [field, setField] = useState('')
  const [busy, setBusy] = useState(false)
  const shown = useRef({ target: 'room', field: '' })

  const send = (to, colour) => post('/api/actions/run?' + q({ id: 'colour_test', colour, target: to === 'room' ? 'room:' + roomId : 'unit:' + to }))
  const show = async (to, colour) => {
    setBusy(true)
    try {
      // A new destination: the walls that showed the test go back to their content first.
      if (shown.current.field && shown.current.target !== to) await send(shown.current.target, 'off').catch(() => {})
      const r = colour ? await send(to, colour) : shown.current.field ? await send(to, 'off') : null
      const bad = (r?.results || []).filter(x => !x.ok)
      if (bad.length) toast(bad.map(x => x.result).join(' · '), true)
      shown.current = { target: to, field: colour }
      setTarget(to); setField(colour)
    } catch (e) { toast(e.message, true) } finally { setBusy(false) }
  }
  // Leaving the task: no wall stays on a test field.
  useEffect(() => () => { if (shown.current.field) send(shown.current.target, 'off').catch(() => {}) }, [roomId])

  return html`<div class="colourcheck">
    <label class="f">${t('setup_projectors')}<select aria-label=${t('setup_projectors')} value=${target} disabled=${busy} onChange=${e => show(e.target.value, field)}>
      <option value="room">${t('colour_all')}</option>
      ${walls.map(w => html`<option value=${w.unit_id} disabled=${!w.online}>${w.wall + 1} · ${w.name}${w.online ? '' : ' · ' + t('ux_offline')}</option>`)}</select></label>
    <div class="colourfields" role="group" aria-label=${t('card_colour_test')}>
      ${FIELDS.map(c => html`<button class=${'colourfield' + (field === c ? ' on' : '')} aria-pressed=${field === c} disabled=${busy} onClick=${() => show(target, field === c ? '' : c)}>
        <i style=${'background:' + SWATCH[c]} />${t('colour_' + c)}</button>`)}
      <button class="btn small" disabled=${busy || !field} onClick=${() => show(target, '')}>${t('colour_end')}</button>
    </div>
    <h3>${t('colour_match')}</h3>
    <p class="muted small">${t('colour_match_hint')}</p>
    <div class="colourwalls">${walls.map(w => html`<${WallGain} key=${w.unit_id} w=${w} toast=${toast} />`)}</div>
  </div>`
}

/** One projector's three channels. A slider applies while it is dragged (a few times a second). */
function WallGain({ w, toast }) {
  const [gain, setGain] = useState(null)
  const sending = useRef({ busy: false, next: null })
  useEffect(() => {
    if (!w.online) return
    let live = true
    api(on(w.unit_id, '/api/colour')).then(r => { if (live) setGain(r?.gain || { unknown: true }) }).catch(() => { if (live) setGain({ unknown: true }) })
    return () => { live = false }
  }, [w.unit_id, w.online])

  // One request at a time per projector; the newest values wait and go next.
  const save = g => {
    const s = sending.current
    if (s.busy) { s.next = g; return }
    s.busy = true
    post(on(w.unit_id, '/api/colour?' + q({ red: g.red, green: g.green, blue: g.blue })))
      .then(r => { if (r?.error) throw new Error(r.error); setGain(now => ({ ...now, problem: null })) })
      .catch(e => { setGain(now => ({ ...now, problem: e.message })); toast(e.message, true) })
      .finally(() => { const next = s.next; s.busy = false; s.next = null; if (next) save(next) })
  }
  const set = change => { const g = { ...gain, ...change }; setGain(g); save(g) }
  const ready = gain && !gain.unknown
  const changed = ready && CHANNELS.some(n => gain[n] !== 100)

  return html`<section class="colourwall" style=${'--accent:' + accentVar(w.wall)}>
    <div class="colourwallhead"><b>${w.wall + 1}</b><span>${w.name}</span>
      <button class="btn small" disabled=${!changed} onClick=${() => set({ red: 100, green: 100, blue: 100 })}>${t('colour_reset')}</button></div>
    ${!w.online ? html`<p class="muted small">${t('ux_offline')}</p>`
      : !gain ? html`<p class="muted small">…</p>`
      : gain.unknown ? html`<p class="muted small">${t('colour_needs_update')}</p>`
      : html`${CHANNELS.map(n => html`<label class="colourgain"><span>${t('colour_' + n)}</span>
          <input type="range" min="40" max="100" value=${gain[n]} aria-label=${w.name + ' · ' + t('colour_' + n)} onInput=${e => set({ [n]: +e.target.value })} />
          <span class="sval">${gain[n]}</span></label>`)}
        ${gain.problem && html`<p class="colourproblem">${gain.problem}</p>`}`}
  </section>`
}
