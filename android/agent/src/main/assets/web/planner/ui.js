// Polyorama Planner – small form widgets (Preact + htm, like the web UI).
import { html, useRef } from '../vendor/preact-htm.js'

export const fmt = (v, d = 1) => (v == null || !isFinite(v) ? '–' : (+v).toFixed(d))
export const pct = v => (v == null || !isFinite(v) ? '–' : Math.round(v * 100) + ' %')

/** Number field: commits on change (blur / Enter), not on every keystroke. */
export function Num({ label, value, onChange, step = 1, min, max, unit, disabled, title }) {
  return html`<label class="f" title=${title || ''}>
    <span>${label}</span>
    <span class="in">
      <input type="number" inputmode="decimal" step=${step} min=${min} max=${max} value=${Math.round(value * 100) / 100} disabled=${disabled}
        onChange=${e => { const v = parseFloat(e.target.value); if (isFinite(v)) onChange(min != null ? Math.max(min, max != null ? Math.min(max, v) : v) : (max != null ? Math.min(max, v) : v)); else e.target.value = value }} />
      ${unit && html`<em>${unit}</em>`}
    </span>
  </label>`
}

export function Text({ label, value, onChange, placeholder, disabled }) {
  return html`<label class="f"><span>${label}</span><span class="in"><input type="text" value=${value} disabled=${disabled} placeholder=${placeholder || ''} onChange=${e => onChange(e.target.value)} /></span></label>`
}

export function Sel({ label, value, options, onChange }) {
  return html`<label class="f"><span>${label}</span><span class="in"><select value=${value} onChange=${e => onChange(e.target.value)}>
    ${options.map(([v, l]) => html`<option value=${v} selected=${v === value}>${l}</option>`)}
  </select></span></label>`
}

export function Check({ label, value, onChange }) {
  return html`<label class="ck"><input type="checkbox" checked=${value} onChange=${e => onChange(e.target.checked)} /><span>${label}</span></label>`
}

export function Seg({ value, options, onChange, small }) {
  return html`<div class=${'seg' + (small ? ' sm' : '')}>${options.map(([v, l, tip]) => html`<button type="button" title=${tip || ''} class=${v === value ? 'on' : ''} onClick=${() => onChange(v)}>${l}</button>`)}</div>`
}

/**
 * Slider that updates live while dragging (onLive) and commits once on release (onCommit with
 * the value at the start of the drag), so a whole drag is one undo step.
 */
export function Slider({ label, value, min, max, step = 1, unit, onLive, onCommit }) {
  const start = useRef(null)
  return html`<label class="f sl">
    <span>${label}</span>
    <span class="in">
      <input type="range" min=${min} max=${max} step=${step} value=${value}
        onInput=${e => { if (start.current == null) start.current = value; onLive(+e.target.value) }}
        onChange=${e => { const s = start.current ?? value; start.current = null; onCommit(+e.target.value, s) }} />
      <input type="number" class="sm" step=${step} min=${min} max=${max} value=${Math.round(value)} onChange=${e => { const v = parseFloat(e.target.value); if (isFinite(v)) onCommit(Math.max(min, Math.min(max, v)), value) }} />
      ${unit && html`<em>${unit}</em>`}
    </span>
  </label>`
}

export function Card({ title, children, actions, cls }) {
  return html`<section class=${'card ' + (cls || '')}>
    ${(title || actions) && html`<header><h3>${title}</h3><div class="acts">${actions}</div></header>`}
    ${children}
  </section>`
}

export function Btn({ onClick, children, kind, title, disabled, on }) {
  return html`<button type="button" class=${'btn ' + (kind || '') + (on ? ' on' : '')} title=${title || ''} disabled=${disabled} onClick=${onClick}>${children}</button>`
}

/** Saves a text file through a temporary link. */
export function download(name, text, type = 'application/json') {
  const a = document.createElement('a')
  a.href = URL.createObjectURL(new Blob([text], { type }))
  a.download = name
  document.body.appendChild(a); a.click(); a.remove()
  setTimeout(() => URL.revokeObjectURL(a.href), 2000)
}

/** Opens a file picker and resolves with the text of the chosen file. */
export function pickFile(accept = '.json,application/json') {
  return new Promise(resolve => {
    const i = document.createElement('input')
    i.type = 'file'; i.accept = accept
    i.onchange = () => { const f = i.files[0]; if (!f) return resolve(null); f.text().then(resolve) }
    i.click()
  })
}
