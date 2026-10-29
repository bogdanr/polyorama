import { html } from '../../vendor/preact-htm.js'
import { t } from '../core/i18n.js'
import { Icon } from '../core/ui.js'
import { CATEGORIES } from '../library/browse.js'

export function Organize() {
  return html`<div class="top"><div><p class="eyebrow">${t('ux_studio')}</p><h1>${t('ux_organize')}</h1><p class="sub">${t('ux_organize_hint')}</p></div></div>
    <div class="editorgrid">${CATEGORIES.filter(c => c[0] !== 'apps').map(([id, icon, label]) => html`<a class="editorlink" href=${'#/library/' + id}>
      <${Icon} name=${icon} size=${36} /><h2>${t(label)}</h2><span>${t('ux_options')} ›</span></a>`)}</div>`
}
