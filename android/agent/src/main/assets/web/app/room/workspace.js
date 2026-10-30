import { DiskUsage } from '../core/storage.js'
import { useWallMedia } from '../play/media.js'
import { html, useState, useEffect } from '../../vendor/preact-htm.js'
import { api, post } from '../core/api.js'
import { Icon, fmt } from '../core/ui.js'
import { t } from '../core/i18n.js'
import { KinectCalib, KinectPeople, usePoll } from './sensors.js'
import { Status } from '../system/status.js'
import { ProjectorCalib } from './projector.js'

const Entry = ({ href, icon, title, hint }) => html`<a class="workspaceentry" href=${href}><${Icon} name=${icon} size=${28} /><div><h3>${title}</h3><p>${hint}</p></div><span>›</span></a>`

export function RoomWorkspace({ view = 'overview', roomId, roomName, cluster, unit, pick, kinects, toast }) {
  const { records: disks } = useWallMedia(view === 'devices' ? cluster?.walls || [] : [], 'storage')
  const [room, setRoom] = useState(null), [plan, setPlan] = useState(null), [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const load = () => Promise.all([api('/api/room'), api('/api/room/plan').catch(e => { if (e.status === 404) return null; throw e })])
    .then(([r, p]) => { setRoom(r); setPlan(p); setError('') }).catch(e => setError(e.message))
  useEffect(() => { setRoom(null); setPlan(null); load(); addEventListener('polyorama-room', load); return () => removeEventListener('polyorama-room', load) }, [roomId])
  const cameras = (cluster?.walls || []).filter(w => kinects?.[w.unit_id]?.present)
  const run = async task => { setBusy(true); try { await task() } catch (e) { toast(e.message, true) } finally { setBusy(false) } }
  const active = room?.workspace?.active || (room?.advanced?.calibs?.some(c => c.tuned) ? 'detailed' : 'simple')
  return html`<div class="roomworkspace">
    <div class="top"><div><p class="eyebrow">${roomName || t('ux_room')}</p><h1>${t(view === 'devices' ? 'ux_devices' : view === 'calibrate' ? 'ux_calibrate' : 'ux_room')}</h1><p class="sub">${t(view === 'calibrate' ? 'ux_calibrate_hint' : 'ux_room_hint')}</p></div>
      <a class="btn" href="#/room/calibrate"><${Icon} name="IDENTIFY" size=${18} />${t('ux_calibrate')}</a></div>
    ${error && html`<div class="empty-state" role="status"><p>${error}</p><button class="btn" onClick=${load}>${t('ux_retry')}</button></div>`}
    ${view === 'overview' && html`
      <section class="layoutsummary"><div><p class="eyebrow">${t('ux_active_layout')}</p><h2>${t(active === 'detailed' ? 'ux_layout_detailed' : 'ux_layout_simple')}</h2><p>${t('ux_plan_hint')}</p></div>
        <div class="row">${active === 'detailed' && room.workspace && html`<button class="btn" onClick=${() => run(async () => { const r = await post('/api/room', { op: 'layout_simple', rev: room.rev }); if (r.error) throw new Error(r.error); load() })}>${t('ux_use_simple')}</button>`}<a class="btn" href="#/room/layout">${t('ux_simple')}</a><a class="btn primary" href="#/room/plan">${t(plan ? 'ux_resume_plan' : 'ux_detailed')}</a></div>
        <div class="draftstatus"><span class="statusdot" />${plan ? t('ux_plan_draft') + ' · ' + new Date(plan.saved_ms || Date.now()).toLocaleDateString() : t('ux_no_plan')}</div>
      </section>
      <div class="workspacelinks"><${Entry} href="#/room/devices" icon="POWER" title=${t('ux_devices')} hint=${t('ux_projectors')} />
        <${Entry} href="#/room/calibrate" icon="IDENTIFY" title=${t('ux_calibrate')} hint=${t('ux_calibrate_hint')} />
        <${Entry} href="#/room/monitor" icon="PULSE" title=${t('ux_monitor')} hint=${t('ux_monitor_hint')} />
        <${Entry} href="#/room/sound" icon="WAVES" title=${t('snd_title')} hint=${t('ux_speaker_hint')} /></div>`}
    ${view === 'devices' && html`<div class="devicegrid">${(cluster?.walls || []).map(w => html`<article class="devicecard">
      <span class="devicenumber">${(w.wall || 0) + 1}</span><h2>${w.name}</h2><p>${t(w.online ? 'ux_online' : 'ux_offline')}${kinects?.[w.unit_id]?.present ? ' · Kinect' : ''}</p>
      <${DiskUsage} storage=${disks[w.unit_id]?.storage}/><div class="row"><button class="btn small" disabled=${!w.online} onClick=${() => pick(w.unit_id, '#/room/projectors')}>${t('ux_configuration')}</button>
        <button class="btn small" disabled=${!w.online} onClick=${() => pick(w.unit_id, '#/room/calibrate')}>${t('ux_calibrate')}</button></div>
    </article>`)}</div>
      <div class="workspacelinks"><${Entry} href="#/room/sensors" icon="KINECT" title=${t('web_pg_sensors')} hint=${t('ux_monitor_people')} />
        <${Entry} href="#/room/sound" icon="WAVES" title=${t('snd_title')} hint=${t('ux_speaker_hint')} />
        <${Entry} href="#/room/members" icon="ROOM" title=${t('web_pg_units')} hint=${t('ux_room_pick')} /></div>`}
    ${view === 'calibrate' && html`
      <div class="workspacelinks"><${Entry} href="#/room/advanced" icon="KEYSTONE" title=${t('ux_projection_check')} hint=${t('ux_projection_hint')} />
        <${Entry} href="#/room/sound" icon="WAVES" title=${t('ux_speaker_check')} hint=${t('ux_speaker_hint')} /></div>
      <section class="pjsection"><h2>${t('pj_title')}</h2><p class="muted">${t('pj_hint')}</p>
        <div class="calibrationgrid">${(cluster?.walls || []).filter(w => w.online).map(w => html`<${ProjectorCalib} key=${w.unit_id} w=${w} toast=${toast} />`)}</div></section>
      <div class="calibrationgrid" aria-busy=${busy}>${cameras.map(w => html`<section class="card" key=${w.unit_id}><h2>${w.name} · Kinect</h2><${KinectCalib} unit=${w.unit_id} run=${run} toast=${toast} /></section>`)}</div>
      ${!cameras.length && html`<div class="empty-state"><${Icon} name="KINECT" size=${36} /><p>${t('ux_missing_hardware')}</p><a href="#/room/devices">${t('ux_devices')} ›</a></div>`}
      <p class="roadmapnote">${t('ux_future_hint')}</p>`}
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
