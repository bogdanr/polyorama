import { html, useState, useEffect, useRef, useCallback } from '../../vendor/preact-htm.js'
import { t } from './i18n.js'
import { Icon } from './ui.js'

export function Sec({ icon, title, sub, right }) {
  return html`<div class="sec">
    <h2><${Icon} name=${icon} size=${16} />${title}</h2>${right || ''}
    ${sub && html`<p class="secsub">${sub}</p>`}
  </div>`
}

/** Save state of one card: '' | 'busy' | 'ok' | 'err'. The mark fades by itself. */
export function useSave() {
  const [st, setSt] = useState('')
  const timer = useRef(0)
  useEffect(() => () => clearTimeout(timer.current), [])
  const run = useCallback(async f => {
    clearTimeout(timer.current); setSt('busy')
    try { await f(); setSt('ok'); timer.current = setTimeout(() => setSt(''), 1800) }
    catch (e) { setSt('err'); timer.current = setTimeout(() => setSt(''), 4000) }
  }, [])
  return [st, run]
}

export const SaveMark = ({ state }) => html`<span class=${'savemark ' + (state || '')} aria-live="polite">${state === 'ok' ? '✓' : state === 'err' ? '!' : ''}</span>`

/** One setting card. [inline]: the control sits in the header row (text, switch). */
export function SettingCard({ icon, title, hint, state, inline = false, wide = false, chip, children }) {
  return html`<div class=${'card set' + (inline ? ' inline' : '') + (wide ? ' wide' : '')}>
    <div class="sethead">
      <span class="setic"><${Icon} name=${icon} size=${22} /></span>
      <div class="stitle">${title}</div>
      ${inline && children}
      <${SaveMark} state=${state} />
      ${chip}
    </div>
    ${hint && html`<div class="shint">${hint}</div>`}
    ${!inline && children && html`<div class="setbody">${children}</div>`}
  </div>`
}

export function Switch({ on: isOn, disabled, onChange, label }) {
  return html`<button class=${'switch' + (isOn ? ' on' : '')} role="switch" aria-checked=${!!isOn} aria-label=${label}
    disabled=${disabled} onClick=${() => onChange(!isOn)} />`
}

/** A − value + stepper. */
export function Stepper({ label, color, value, unit, onDec, onInc, decOff, incOff }) {
  return html`<div class="stepper">
    ${label && html`<span class="slbl" style=${color ? `color:${color}` : ''}>${label}</span>`}
    <div class="sctl">
      <button onClick=${onDec} disabled=${decOff} aria-label="−">−</button>
      <span class="sv">${value}${unit && html`<small>${unit}</small>`}</span>
      <button onClick=${onInc} disabled=${incOff} aria-label="+">+</button>
    </div>
  </div>`
}

/** Text saved on Enter or when the field loses focus; Escape puts the saved value back. */
export function TextField({ value, max, placeholder, disabled, onSave }) {
  const [draft, setDraft] = useState(value ?? '')
  const esc = useRef(false)
  useEffect(() => setDraft(value ?? ''), [value])
  const commit = () => {
    if (esc.current) { esc.current = false; setDraft(value ?? ''); return }
    const v = draft.trim()
    if (v !== (value ?? '')) onSave(v); else setDraft(value ?? '')
  }
  return html`<input class="txt" value=${draft} maxlength=${max || 253} placeholder=${placeholder || ''} disabled=${disabled}
    onInput=${e => setDraft(e.target.value)} onBlur=${commit}
    onKeyDown=${e => { if (e.key === 'Enter') e.target.blur(); if (e.key === 'Escape') { esc.current = true; e.target.blur() } }} />`
}

/** A range slider that saves on release; the number follows the thumb. */
export function Slider({ value, min, max, step = 1, disabled, onSave }) {
  const [v, setV] = useState(value)
  useEffect(() => setV(value), [value])
  // A range around 0 (a trim) shows its sign, so 0 reads as "no change", not as half way.
  const shown = v == null ? '–' : min < 0 && v > 0 ? '+' + v : v
  return html`<div class="slider">
    <input type="range" min=${min} max=${max} step=${step} value=${v ?? min} disabled=${disabled || value == null}
      onInput=${e => setV(+e.target.value)} onChange=${e => onSave(e.target.value)} />
    <span class="sval">${shown}</span></div>`
}

/** Minutes with sensible steps; 0 = never. Saved after a short pause, so a few taps make one change. */
export const MIN_STEPS = [0, 1, 2, 3, 5, 10, 15, 20, 30, 45, 60, 90, 120, 180, 240]
export function MinutesField({ d, value, onSave }) {
  const [v, setV] = useState(+value || 0)
  const timer = useRef(0)
  useEffect(() => setV(+value || 0), [value])
  useEffect(() => () => clearTimeout(timer.current), [])
  const steps = MIN_STEPS.filter(x => x >= d.min && x <= d.max)
  const move = dir => {
    const next = dir > 0 ? steps.find(x => x > v) : [...steps].reverse().find(x => x < v)
    if (next == null) return
    setV(next); clearTimeout(timer.current)
    timer.current = setTimeout(() => onSave(String(next)), 700)
  }
  return html`<${Stepper} value=${v === 0 ? t('idle_never') : v} unit=${v === 0 ? '' : ' min'}
    onDec=${() => move(-1)} onInc=${() => move(1)} decOff=${v <= d.min} incOff=${v >= d.max} />`
}
