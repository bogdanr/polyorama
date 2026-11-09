import { html, useState, useEffect } from '../../vendor/preact-htm.js'
import { api } from '../core/api.js'
import { Icon } from '../core/ui.js'
import { t } from '../core/i18n.js'
import { KinectPeople, usePoll } from './sensors.js'
import { Status } from '../system/status.js'
import { DiskUsage } from '../core/storage.js'
import { useWallMedia } from '../play/media.js'

const Entry = ({ href, icon, title, hint }) => html`<a class="workspaceentry" href=${href}><${Icon} name=${icon} size=${28} /><div><h3>${title}</h3><p>${hint}</p></div><span>›</span></a>`

export function RoomWorkspace({ view = 'overview', roomId, roomName, cluster, unit, pick, kinects, toast }) {
  const [room, setRoom] = useState(null), [plan, setPlan] = useState(null), [error, setError] = useState('')
  const { records: disks } = useWallMedia(view === 'devices' ? (cluster?.walls || []) : [], 'storage')
  const load = () => Promise.all([api('/api/room'), api('/api/room/plan').catch(e => { if (e.status === 404) return null; throw e })])
    .then(([r, p]) => { setRoom(r); setPlan(p); setError('') }).catch(e => setError(e.message))
  useEffect(() => { setRoom(null); setPlan(null); load(); addEventListener('polyorama-room', load); return () => removeEventListener('polyorama-room', load) }, [roomId])
  return html`<div class="roomworkspace">
    <div class="top"><div><p class="eyebrow">${roomName || t('ux_room')}</p><h1>${t(view === 'devices' ? 'ux_devices' : 'ux_room')}</h1><p class="sub">${t('ux_room_hint')}</p></div>
      <a class="btn" href="#/room/calibrate"><${Icon} name="IDENTIFY" size=${18} />${t('setup_checks')}</a></div>
    ${error && html`<div class="empty-state" role="status"><p>${error}</p><button class="btn" onClick=${load}>${t('ux_retry')}</button></div>`}
    ${view === 'overview' && html`
      <section class="layoutsummary"><div><p class="eyebrow">${t('setup_projectors')}</p><h2>${t('setup_title')}</h2><p>${t('setup_hint')}</p></div>
        <div class="row"><a class="btn primary" href="#/room/setup">${t('setup_pictures')}</a><a class="btn" href="#/room/setup?view=physical">${t('setup_physical')}</a></div>
        <div class="draftstatus"><span class="statusdot" />${t(plan ? 'setup_model_saved' : 'setup_model_empty')}</div>
      </section>
      <div class="workspacelinks"><${Entry} href="#/room/devices" icon="POWER" title=${t('ux_devices')} hint=${t('setup_devices_short')} />
        <${Entry} href="#/room/calibrate" icon="IDENTIFY" title=${t('setup_checks')} hint=${t('setup_checks_hint')} />
        <${Entry} href="#/room/monitor" icon="PULSE" title=${t('ux_monitor')} hint=${t('ux_monitor_hint')} />
        <${Entry} href="#/room/sound" icon="WAVES" title=${t('snd_title')} hint=${t('ux_speaker_hint')} /></div>`}
    ${view === 'devices' && html`<p class="medianotice">${t('setup_devices_hint')} <a href="#/room/setup">${t('setup_title')} →</a></p>
      <div class="workspacelinks"><${Entry} href="#/room/sensors" icon="KINECT" title=${t('web_pg_sensors')} hint=${t('ux_monitor_people')} />
        <${Entry} href="#/room/sound" icon="WAVES" title=${t('snd_title')} hint=${t('ux_speaker_hint')} />
        <${Entry} href="#/room/bluetooth" icon="BT" title=${t('bt_title')} hint=${t('setup_connected_hint')} />
        <${Entry} href="#/room/muse" icon="HEADBAND" title=${t('muse_title')} hint=${t('setup_connected_hint')} /></div>
      <section class="devstorage"><h2>${t('ux_storage')}</h2>
        <div class="devstoragegrid">${((cluster?.walls || []).slice().sort((a, b) => (a.wall ?? 99) - (b.wall ?? 99))).map(w => html`<div class="card devstoragecard" key=${w.unit_id}>
          <h3>${w.name}</h3><${DiskUsage} storage=${disks[w.unit_id]?.storage} /></div>`)}</div>
      </section>`}

  </div>`
}

function PeoplePanel({ w }) {
  const placement = usePoll('/api/u/' + encodeURIComponent(w.unit_id) + '/api/kinect/room', 3000)
  return html`<section class="card"><h3>${w.name}</h3>${!placement?.spot && html`<p class="muted">${t('ux_not_mapped')}</p>`}<${KinectPeople} unit=${w.unit_id} posture=${true} walls=${!!placement?.spot} /></section>`
}

export function RoomMonitor(props) {
  const cameras = (props.cluster?.walls || []).filter(w => props.kinects?.[w.unit_id]?.present)
  return html`<div class="monitorworkspace"><div class="top"><div><p class="eyebrow">${props.roomName}</p><h1>${t('ux_monitor')}</h1><p class="sub">${t('ux_monitor_hint')}</p></div></div>
    ${cameras.length > 0 && html`<section><h2>${t('ux_monitor_people')}</h2><div class="grid">${cameras.map(w => html`<${PeoplePanel} key=${w.unit_id} w=${w} />`)}</div></section>`}
    <${Status} ...${props} />
  </div>`
}
