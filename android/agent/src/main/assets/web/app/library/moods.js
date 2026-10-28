// Library › Moods (one-app plan, phase 3): the Studio is where moods live. Its start screen is the
// library (installed moods, live AI sessions, light shapes, built-in scenes, examples) and opening
// one is the workspace (chat, stage, knobs, code). It runs full-bleed in a frame under the shell's
// navigation; deep links (#example=, #session=, #drawer=connections) pass straight through.
import { html } from '../../vendor/preact-htm.js'
import { t, LANG } from '../core/i18n.js'

export function Moods({ query }) {
  const deep = new URLSearchParams()
  for (const k of ['example', 'session', 'shape', 'drawer', 'view', 'walls', 'code']) if (query?.get(k)) deep.set(k, query.get(k))
  const hash = deep.toString()
  return html`<iframe class="plannerframe studioframe" title=${t('web_pg_moods')}
    src=${`studio/index.html?embed=1&lang=${LANG}${hash ? '#' + hash : ''}`} />`
}
