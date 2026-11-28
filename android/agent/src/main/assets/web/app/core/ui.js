import { html, useState, useEffect, useLayoutEffect, useRef } from '../../vendor/preact-htm.js'
import { iconSvg } from '../../icons.js'
import { t } from './i18n.js'

// ---- Small pieces --------------------------------------------------------------------------------

export const Icon = ({ name, size = 28, stroke = 6 }) => html`<span style="display:inline-flex" dangerouslySetInnerHTML=${{ __html: iconSvg(name, size, stroke) }} />`
// A projector's own colour by number (owner 2026-11-15, core ProjectorColors): wall projectors take
// eight computed colours in number order, ceiling and floor ones are white. The agent sends the
// room's table with /api/cluster (`colors`); until then, the eight by number.
const WALL_COLORS = ['#ff00b4', '#00a52d', '#ff5a00', '#00c3ff', '#f0b42d', '#d2ff00', '#7878e1', '#1ef0d2']
let wallColors = {}
export const setWallColors = c => { wallColors = c && typeof c === 'object' ? c : {} }
export const accentVar = wall => wallColors[wall] || WALL_COLORS[(((wall | 0) % 8) + 8) % 8]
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
export const Bars = () => html`<span class="bars">${[0, 1, 2].map(i => html`<i style=${`background:var(--a${i})`} />`)}</span>`

export function ProjectorPicker({ cluster, unit, pick }) {
  return html`<label class="projectortarget"><span>${t('ux_destination')}</span><select value=${unit} onChange=${e => pick(e.target.value)}>
    ${(cluster?.walls || []).map(w => html`<option value=${w.unit_id} disabled=${!w.online}>${(w.wall ?? 0) + 1} · ${w.name}${w.online ? '' : ' · ' + t('ux_offline')}</option>`)}</select></label>`
}

/** Accessible modal shared by content details and workspace confirmations. */
export function Dialog({ title, onClose, children, className = '', actions }) {
  const ref = useRef(null)
  useLayoutEffect(() => {
    const previous = document.activeElement, el = ref.current
    const targets = () => [...el.querySelectorAll('button, input, select, textarea, a[href], [tabindex="0"]')].filter(x => !x.disabled && x.getClientRects().length)
    const key = e => {
      if (e.key === 'Escape') { e.preventDefault(); onClose() }
      if (e.key === 'Tab') {
        const xs = targets(), first = xs[0], last = xs[xs.length - 1]
        if (!xs.length) { e.preventDefault(); return }
        if (e.shiftKey && document.activeElement === first) { e.preventDefault(); last.focus() }
        else if (!e.shiftKey && document.activeElement === last) { e.preventDefault(); first.focus() }
      }
    }
    const old = document.body.style.overflow
    document.body.style.overflow = 'hidden'; (targets()[0] || el).focus()
    el.addEventListener('keydown', key)
    return () => { el.removeEventListener('keydown', key); document.body.style.overflow = old; previous?.focus() }
  }, [])
  return html`<div class="sheet" onClick=${e => { if (e.target === e.currentTarget) onClose() }}>
    <section class=${'panel contentdialog ' + className} role="dialog" aria-modal="true" aria-label=${title} ref=${ref} tabindex="-1">
      <header class="hd"><h2>${title}</h2>${actions && html`<div class="hdactions">${actions}</div>`}<button class="btn small" aria-label=${t('ux_close')} onClick=${onClose}>×</button></header>
      <div class="dialogbody">${children}</div>
    </section></div>`
}
