import { html, useState } from '../../vendor/preact-htm.js'
import { post, q, apiContext } from '../core/api.js'
import { t } from '../core/i18n.js'

/** A discoverable front door, independent of whether an older unit lists the catalogue item. */
export function Instruments({ toast }) {
  const [busy, setBusy] = useState(false)
  async function open() {
    setBusy(true)
    try {
      const result = await post('/api/catalog/start?' + q({ id: 'instrument' }))
      if (result?.ok === false || result?.error) throw new Error(result.error || t('ux_unavailable'))
      location.href = '/instrument/?unit=' + encodeURIComponent(apiContext().unit || '')
    } catch (e) { toast(e.message, true); setBusy(false) }
  }
  return html`<div class="instrument-entry"><p class="eyebrow">Polyorama · ${t('instrument_library')}</p>
    <div class="instrument-entry-heading"><h1>${t('instrument_title')}</h1><p>${t('instrument_library_hint')}</p></div>
    <svg class="instrument-entry-art" viewBox="0 0 1000 290" role="img" aria-label=${t('instrument_scope_label')}>
      ${['#3fd8e8', '#ffb54a', '#ff5ca8', '#a6e86b'].map((color, i) => html`<g fill="none" stroke=${color} stroke-width="2">
        <circle cx=${100 + i * 262} cy="135" r="55"/><path d=${`M${45 + i * 262} 135 q27 -95 55 0t55 0`} />
        <circle cx=${100 + i * 262} cy="135" r="9"/><path d=${`M${100 + i * 262} 190v35h155`} stroke="var(--faint)" />
      </g>`)}
    </svg>
    <div class="instrument-entry-footer"><div><p>${t('instrument_web_hint')}</p><small>${t('instrument_room_surface')}</small></div>
      <div class="row"><a class="btn helplink" href="#/library/help?topic=synth">${t('help_lesson_link')}</a>
      <button class="btn primary" onClick=${open} disabled=${busy}>${busy ? '…' : t('instrument_open')} ↗</button></div></div>
    <div class="instrument-entry-modes">${['jam', 'compose', 'shape'].map((mode, i) => html`<div><small>0${i + 1}</small><h2>${t('instrument_' + mode)}</h2><p>${t('instrument_' + ['capture_hint', 'editable_notes', 'dial_hint'][i])}</p></div>`)}</div>
  </div>`
}
