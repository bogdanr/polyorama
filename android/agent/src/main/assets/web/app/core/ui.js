import { html, useState } from '../../vendor/preact-htm.js'
import { iconSvg } from '../../icons.js'

// ---- Small pieces --------------------------------------------------------------------------------

export const Icon = ({ name, size = 28, stroke = 6 }) => html`<span style="display:inline-flex" dangerouslySetInnerHTML=${{ __html: iconSvg(name, size, stroke) }} />`
export const accentVar = wall => `var(--a${((wall % 6) + 6) % 6})`
export const fmt = (v, d = 0) => v == null || Number.isNaN(v) ? '–' : Number(v).toFixed(d)
export const dur = s => {
  if (s == null || s < 0) return '–'
  const d = Math.floor(s / 86400), h = Math.floor(s % 86400 / 3600), m = Math.floor(s % 3600 / 60)
  return d ? `${d}d ${h}h` : h ? `${h}h ${m}m` : `${m}m`
}

export function Tile({ icon, label, hint, onClick, disabled, accent }) {
  const [busy, setBusy] = useState(false)
  const run = async () => { setBusy(true); try { await onClick() } finally { setBusy(false) } }
  return html`<button class=${'tile' + (busy ? ' busy' : '')} disabled=${disabled || busy} onClick=${run}
      style=${accent ? `--accent:${accent}` : ''}>
    <${Icon} name=${icon} size=${34} />
    <div><div class="lbl">${label}</div>${hint && html`<div class="hint">${hint}</div>`}</div>
  </button>`
}

export function Seg({ value, options, onChange, disabled, small }) {
  return html`<div class=${'seg' + (small ? ' small' : '')}>${options.map(([v, l]) => html`<button class=${v === value ? 'on' : ''} disabled=${disabled}
    aria-pressed=${v === value} onClick=${() => v !== value && onChange(v)}>${l}</button>`)}</div>`
}
export const Bars = () => html`<span class="bars">${[0, 1, 2].map(i => html`<i style=${`background:${accentVar(i)}`} />`)}</span>`
