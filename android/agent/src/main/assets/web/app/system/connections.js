import { Members } from './members.js'
import { html, useState, useEffect } from '../../vendor/preact-htm.js'
import { api } from '../core/api.js'
import { t } from '../core/i18n.js'
import { ImmichServerCard } from '../library/photos.js'
import { Settings } from './settings.js'

export function Connections(props) {
  const [server, setServer] = useState(null), [url, setUrl] = useState(null)
  const load = async () => {
    try { const [s, defs] = await Promise.all([api('/api/immich'), api('/api/settings')]); setServer(s); setUrl(defs?.settings?.find(d => d.key === 'immich_url')) }
    catch (e) { props.toast(e.message, true) }
  }
  useEffect(() => { load() }, [])
  return html`<div class="top"><div><h1>${t('ux_connections')}</h1><p class="sub">${t('photos_server')}</p></div></div>
    <div class="grid setgrid"><${ImmichServerCard} st=${server} urlDef=${url} reload=${load} toast=${props.toast} /></div>
    <${Settings} ...${props} categories=${['connection']} skip=${['servers']} /><details class="mediasettings"><summary>${t('setup_connections')}</summary><${Members} ...${props} connectionsOnly=${true}/></details>`
}
