import { html, useState, useEffect } from '../../vendor/preact-htm.js'
import { post, postBackground, pinPath } from '../core/api.js'
import { t } from '../core/i18n.js'
import { Icon } from '../core/ui.js'
import { ProjectorCalib } from './projector.js'
import { KinectCalib } from './sensors.js'
import { ColourCheck } from './colours.js'

/** Task descriptions precede controls. Opening this screen never starts a live procedure. */
export function Checks(props) {
  const { cluster, kinects, toast, roomName, roomId, unit, query } = props
  const walls = cluster?.walls || []
  const [selected,setSelected] = useState(query?.get('unit') || unit)
  const [task,setTask] = useState(query?.get('task') || ''), [busy,setBusy] = useState(false), [grid,setGrid] = useState(false)
  const wall = walls.find(w => w.unit_id === selected) || walls[0]
  const cameras = walls.filter(w => kinects?.[w.unit_id]?.present)
  const run = async fn => { setBusy(true); try { await fn() } catch(e) { toast(e.message,true) } finally { setBusy(false) } }
  useEffect(() => {
    if (!grid) return
    const path = pinPath('/api/room/setup')
    const ping = (bg=false) => (bg?postBackground:post)(path,{ on:'1', align:'1', unit:wall?.unit_id || '' }).catch(e=>toast(e.message,true))
    ping(); const interval=setInterval(()=>ping(true),20000)
    return ()=>{ clearInterval(interval); post(path,{on:'0'}).catch(()=>{}) }
  },[grid,wall?.unit_id])
  useEffect(()=>setGrid(false),[task])
  return html`<div class="checkworkspace"><div class="top"><div><div class="eyebrow">${roomName}</div><h1>${t('setup_checks')}</h1><p class="sub">${t('setup_checks_hint')}</p></div></div>
    <div class="checktasks">${[['focus','IDENTIFY'],['fit','KEYSTONE'],['colours','SUN'],['tracking','KINECT'],['speakers','WAVES']].map(([id,icon])=>html`<button class=${'checktask '+(task===id?'on':'')} aria-pressed=${task===id} onClick=${()=>setTask(task===id?'':id)}><${Icon} name=${icon} size=${28}/><h2>${t('setup_check_'+id)}</h2><p>${t('setup_check_'+id+'_why')}</p><span>${t('setup_open_task')} →</span></button>`)}</div>
    ${task && html`<section class="checkprocedure"><div class="mediaheading"><h2>${t('setup_check_'+task)}</h2><button class="btn small" onClick=${()=>{setTask('');setGrid(false)}}>${t('setup_close_task')}</button></div><p class="medianotice">${t('setup_check_'+task+'_expect')}</p>
      ${['focus','fit'].includes(task) && html`<label class="f">${t('setup_projectors')}<select aria-label=${t('setup_projectors')} value=${wall?.unit_id} onChange=${e=>setSelected(e.target.value)}>${walls.map(w=>html`<option value=${w.unit_id}>${w.wall+1} · ${w.name}${w.online?'':' · '+t('ux_offline')}</option>`)}</select></label>`}
      ${task==='focus' && wall && html`<div class="row"><button class="btn small" disabled=${!wall.online} onClick=${()=>setGrid(!grid)}>${t(grid?'setup_stop_grid':'setup_show_grid')}</button><span class="muted small">${t('setup_grid_scope')}</span></div><${ProjectorCalib} key=${wall.unit_id} w=${wall} toast=${toast}/>`}
      ${task==='fit' && wall && html`<a class="btn primary" href=${'#/room/setup?view=align&unit='+encodeURIComponent(wall.unit_id)}>${t('setup_align')}</a>`}
      ${task==='colours' && html`<${ColourCheck} walls=${walls} roomId=${roomId} toast=${toast}/>`}
      ${task==='tracking' && html`<div class="calibrationgrid">${cameras.map(w=>html`<section class="card" key=${w.unit_id}><h3>${w.name}</h3><${KinectCalib} unit=${w.unit_id} run=${run} toast=${toast}/></section>`)}</div>${!cameras.length&&html`<p class="muted">${t('ux_missing_hardware')}</p><a href="#/room/devices">${t('ux_devices')}</a>`}`}
      ${task==='speakers' && html`<a class="btn primary" href="#/room/sound">${t('setup_speaker_test')}</a>`}
    </section>`}</div>`
}
