import { html, useState } from '../../vendor/preact-htm.js'
import { t } from '../core/i18n.js'
import { Room } from './quick.js'
import { ProjectorCalib } from './projector.js'

/** Room setup's "Adjust picture": the corners and the objects, saved as they are changed (Undo, Back to how it was). */
export function Tuning(props) {
  // The walls show the grid from the first change on, not for opening the page (a film may be playing).
  const [grid, setGrid] = useState(false)
  return html`<div class=${'tuningworkspace' + (props.embedded ? ' embedded' : '')}>
    <${Room} ...${props} mode="adv" alignmentPatterns=${grid} onGrid=${setGrid} />
    <section class="pjsection"><h2>${t('pj_title')}</h2><p class="muted">${t('pj_hint')}</p>
      <div class="calibrationgrid">${(props.cluster?.walls || []).filter(w => w.online).map(w => html`<${ProjectorCalib} key=${w.unit_id} w=${w} toast=${props.toast} />`)}</div></section>
  </div>`
}
