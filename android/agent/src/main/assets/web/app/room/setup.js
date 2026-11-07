import { Settings } from '../system/settings.js'
import { DiskUsage } from '../core/storage.js'
import { html, useState, useEffect, useRef } from '../../vendor/preact-htm.js'
import { api, post, q, setTuningSession } from '../core/api.js'
import { t } from '../core/i18n.js'
import { Seg, Icon, accentVar } from '../core/ui.js'
import { readView, saveView } from '../core/context.js'
import { Room, RoomDetails, SURF_KEY } from './quick.js'
import { PlannerFrame } from './plan.js'
import { ProjectorCalib } from './projector.js'
import { Tuning } from './tuning.js'
import { memberPath, checked, useWallMedia } from '../play/media.js'

export function Setup(props) {
  const visible = props.visible !== false
  const { roomId, roomName, query, toast, reload, rooms, info } = props
  const [room, setRoom] = useState(null), [busy, setBusy] = useState(false), [saving, setSaving] = useState(false)
  const [selected, setSelected] = useState(() => readView('setup.unit.' + roomId, ''))
  const [name, setName] = useState(''), [renaming, setRenaming] = useState(false), [session, setSession] = useState(null), [resumed, setResumed] = useState(false), [error, setError] = useState('')
  const [hardwareOpen, setHardwareOpen] = useState(false)
  const [manage, setManage] = useState(query?.get('manage') === 'rooms')
  const metadataKey = 'setup.undo.' + info?.cluster_id + '.' + roomId
  const [lastMeta, setLastMeta] = useState(() => readView(metadataKey, null))
  useEffect(() => { saveView(metadataKey, lastMeta) }, [metadataKey, lastMeta])
  const controller = useRef(null)
  const view = ['pictures','physical','align'].includes(query?.get('view')) ? query.get('view') : 'pictures'
  const [physicalSeen, setPhysicalSeen] = useState(view === 'physical')
  useEffect(() => { if (view === 'physical') setPhysicalSeen(true) }, [view])
  const unit = query?.get('unit') || selected
  const projectors = [...(room?.projectors || [])].sort((a,b) => a.number - b.number)
  const p = projectors.find(p => p.unit_id === unit) || projectors[0]
  const { records: disks } = useWallMedia(visible ? props.cluster?.walls || [] : [], 'storage')
  const storage = disks[p?.unit_id]?.storage
  const wall = (props.cluster?.walls || []).find(w => w.unit_id === p?.unit_id)
  const go = (nextView, nextUnit = p?.unit_id) => { const params = new URLSearchParams(query?.toString() || ''); params.set('view', nextView); if (nextView !== 'align') params.delete('source'); if (nextUnit) params.set('unit', nextUnit); location.hash = '#/room/setup?' + params }
  const pick = id => { setSelected(id); saveView('setup.unit.' + roomId, id); if (id === p?.unit_id && (!query?.get('unit') || query.get('unit') === id)) return; go(view, id) }
  const loadSession = () => api('/api/room/tuning').then(setSession).catch(e => setError(e.message))
  useEffect(() => { loadSession(); addEventListener('polyorama-room', loadSession); return () => { removeEventListener('polyorama-room', loadSession); setTuningSession('') } }, [roomId])
  useEffect(() => { setTuningSession(visible && resumed && session?.active ? session.session : '') }, [visible, resumed, session?.session, view])
  useEffect(()=>{if(!visible)setResumed(false)},[visible])
  useEffect(()=>{if(visible && room)requestAnimationFrame(()=>dispatchEvent(new Event('polyorama-page-ready')))},[visible,!!room])
  useEffect(() => { setName(p?.name || ''); setRenaming(false) }, [p?.unit_id, p?.name])
  useEffect(() => { setHardwareOpen(false) }, [p?.unit_id])
  const run = async task => { setSaving(true); setError(''); try { return await task() } catch(e) { setError(e.message) } finally { setSaving(false) } }
  const resumeSession = () => run(async()=>{
    const s=checked(await post('/api/room/tuning',{action:'resume',session:session.session,source:query?.get('source')==='plan'?'draft':'current'}))
    setSession(s); setResumed(true); setTuningSession(s.session); return !!s.active
  })
  // "Check alignment" after a move: the picture kept its alignment; this says it still fits (inside a session too).
  const acceptAlignment = () => run(async () => {
    if (session?.active && !resumed && !(await resumeSession())) return
    checked(await post('/api/room', { op: 'accept', unit: p.unit_id }))
    await controller.current?.reload(); dispatchEvent(new Event('polyorama-room'))
  })
  const rename = () => run(async () => {
    checked(await post(memberPath(p.unit_id, '/api/settings?' + q({ name: name.trim() }))))
    setLastMeta({kind:'name',unit:p.unit_id,label:name.trim(),before:p.name,after:name.trim()})
    await controller.current?.reload(); reload(); setRenaming(false); toast(t('setup_name_saved'))
  })
  const assign = destination => run(async () => {
    checked(await post('/api/rooms?' + q({ op: 'assign', unit: p.unit_id, room: destination })))
    setLastMeta({kind:'room',unit:p.unit_id,label:p.name,before:roomId,after:destination})
    await controller.current?.reload(); reload()
  })
  // The projector number is identity, not placement: setting one that's taken swaps the two (server side).
  const setNumber = n => run(async () => {
    checked(await post('/api/rooms?' + q({ op: 'wall', unit: p.unit_id, wall: n })))
    await controller.current?.reload(); reload()
  })
  const undoMetadata = () => run(async()=>{
    const members = await api('/api/cluster/members')
    const member = members.members?.find(m=>m.unit_id===lastMeta.unit)
    if (!member || member[lastMeta.kind === 'name' ? 'name' : 'room'] !== lastMeta.after) throw new Error(t('setup_metadata_conflict'))
    if (lastMeta.kind === 'name') checked(await post(memberPath(lastMeta.unit, '/api/settings?'+q({name:lastMeta.before}))))
    else checked(await post('/api/rooms?'+q({op:'assign',unit:lastMeta.unit,room:lastMeta.before})))
    setLastMeta(null); await controller.current?.reload(); reload()
  })
  const finishSession = action => { if (action === 'revert' && !confirm(t('setup_revert_confirm'))) return; return run(async () => {
    const s = checked(await post('/api/room/tuning', { action, session: session.session }))
    setSession(s); setResumed(false); setTuningSession(''); await controller.current?.reload()
    if (s.result === 'draft') toast(t('ux_tuning_draft'))
  }) }
  return html`<div class="setupworkspace" hidden=${!visible}>
    <div class="top"><div><div class="eyebrow">${roomName}</div><h1>${t('setup_title')}</h1><p class="sub">${t('setup_hint')}</p></div><button class="btn small" onClick=${() => setManage(!manage)}>${t('setup_rooms')}</button></div>
    ${manage && html`<${ManageRooms} rooms=${rooms} reload=${reload} run=${run} busy=${saving}/>`}
    ${error && html`<p class="setupalert" role="alert">${error}</p>`}
    ${session?.active && html`<section class="tuningbanner" role="status"><div><b>${t('setup_session')}</b><p class="muted small">${session.started_ms ? new Date(session.started_ms).toLocaleString() : ''} · ${t(resumed ? 'setup_live' : 'setup_session_hint')}</p></div><div class="row">${!resumed && html`<button class="btn small primary" onClick=${resumeSession}>${t('setup_resume')}</button>`}<button class="btn small" disabled=${saving} onClick=${() => finishSession('keep')}>${t('ux_keep')}</button><button class="btn small" disabled=${saving} onClick=${() => finishSession('revert')}>${t('ux_revert')}</button></div></section>`}
    ${lastMeta && html`<div class="setupmetaundo"><span class="muted small">${lastMeta.label}</span><button class="btn small" disabled=${saving} onClick=${undoMetadata}>${t('setup_undo_metadata')}</button></div>`}
    <div class="setupgrid"><aside class="setupprojectors" aria-label=${t('setup_projectors')}>
      ${projectors.map(x => html`<button class=${'setupprojector ' + (p?.unit_id === x.unit_id ? 'on' : '')} aria-pressed=${p?.unit_id === x.unit_id} onClick=${() => pick(x.unit_id)}><b class="devicenumber" style=${'color:' + accentVar(x.number - 1) + ';border-color:' + accentVar(x.number - 1)}>${x.number}</b><span><strong>${x.name}</strong><small>${t(SURF_KEY[x.surface])} · ${t(x.online ? 'ux_online' : 'ux_offline')}</small><small>${t(x.alignment === 'stale' ? 'setup_needs_alignment' : x.alignment === 'fine_tuned' ? 'setup_aligned' : 'setup_basic')}</small><${DiskUsage} storage=${disks[x.unit_id]?.storage} compact=${true}/></span></button>`)}
      ${!room && html`<p class="muted">…</p>`}
      ${room && !p && html`<p class="muted">${t('setup_no_projectors')}</p>`}
      <a class="btn small" href="#/settings/connections">${t('web_add_unit')}</a>
    </aside><div class="setupmain">
      ${p && html`<section class="setupidentity"><div class="mediaheading"><h2 style=${'color:' + accentVar(p.number - 1)}>${p.number} · ${p.name}</h2><div class="row"><button class="btn small" onClick=${()=>setRenaming(!renaming)}>${t('setup_rename')}</button><button class="btn small" aria-label=${t('setup_identify')} disabled=${!p.online || saving} onClick=${() => run(async () => { const r = await post('/api/actions/run?' + q({ id: 'identify', target: 'unit:' + p.unit_id })); if (!r?.ok) throw new Error(r?.error || r?.result); })}><${Icon} name="IDENTIFY" size=${16}/> <span class="identifylong">${t('setup_identify')}</span><span class="identifyshort">${t('setup_identify_short')}</span></button></div></div>
        ${renaming && html`<form class="setupname" onSubmit=${e => { e.preventDefault(); rename() }}><label class="f">${t('web_name')}<input aria-label=${t('web_name')} value=${name} maxlength="40" onInput=${e => setName(e.target.value)} disabled=${saving || !p.online}/></label><button class="btn small" disabled=${saving || !p.online || !name.trim() || name.trim() === p.name}>${t('web_save')}</button><button type="button" class="btn small" disabled=${name === p.name} onClick=${() => {setName(p.name);setRenaming(false)}}>${t('web_cancel')}</button></form><p class="muted small">${t('setup_name_hint')}</p>`}
        <div class="setup-room-assign"><label class="f">${t('setup_number')}<select aria-label=${t('setup_number')} value=${p.number} disabled=${saving || session?.active} onChange=${e => setNumber(+e.target.value - 1)}>${Array.from({ length: 6 }, (_, i) => i + 1).map(n => { const o = projectors.find(x => x.number === n && x.unit_id !== p.unit_id); return html`<option value=${n}>${n}${o ? ' · ' + o.name : ''}</option>` })}</select></label>
          <label class="f">${t('web_room')}<select aria-label=${t('web_room')} value=${roomId} disabled=${saving || session?.active} title=${session?.active ? t('setup_assignment_locked') : ''} onChange=${e => assign(e.target.value)}>${(rooms?.rooms || []).map(r => html`<option value=${r.id}>${r.name}</option>`)}</select></label>${session?.active && html`<small class="muted">${t('setup_assignment_locked')}</small>`}</div>
        ${p.alignment === 'stale' && html`<div class="medianotice">${t('adv_stale_hint')} <button class="btn small primary" disabled=${saving} onClick=${acceptAlignment}>${t('adv_accept')}</button>${view !== 'align' && html` <button class="btn small" onClick=${() => go('align')}>${t('setup_align')}</button>`}</div>`}
      </section>`}
      <${Seg} value=${view} onChange=${v => go(v)} options=${[['pictures',t('setup_pictures')],['physical',t('setup_physical')],['align',t('setup_adjust')]]}/>
      ${p && view === 'pictures' && html`<div class="setupplacement"><p class="muted small">${t('setup_live')}</p><${RoomDetails} p=${p} name=${p.name} busy=${busy || saving} edit=${args => controller.current?.edit(args)}/></div>`}
      <div hidden=${view !== 'pictures'} class="setupmap"><${Room} toast=${toast} roomId=${roomId} homeId=${info?.cluster_id} embedded=${true} selected=${p?.unit_id || ''} onSelect=${pick} controller=${controller} onRoomChange=${setRoom} onBusy=${setBusy} onResume=${resumeSession}/></div>
      <div hidden=${view !== 'physical'} class="setupphysical"><p class="medianotice">${t('setup_mount_hint')}</p>${physicalSeen && html`<${PlannerFrame} hidden=${!visible || view !== 'physical'} roomId=${roomId} frameUnit=${props.unit} homeId=${info?.cluster_id} selectedUnit=${p?.unit_id} projectors=${projectors} onSelectUnit=${pick} tab=${query?.get('tab') || 'devices'}/>`}</div>
      ${visible && view === 'align' && (!session?.active || resumed) && html`<${Tuning} key=${roomId + (session?.active ? 'active' : 'idle')} ...${props} embedded=${true} selected=${p?.unit_id} onSelect=${pick} onSession=${s => { setSession(s); setResumed(!!s.active) }} cluster=${{ ...props.cluster, walls: wall ? [wall] : [] }}/>`}
      ${view === 'align' && session?.active && !resumed && html`<p class="empty-state">${t('setup_session_hint')}</p>`}
      ${p && view !== 'align' && html`<details key=${p.unit_id} class="mediasettings" onToggle=${e=>setHardwareOpen(e.currentTarget.open)}><summary>${t('setup_hardware')}</summary>${hardwareOpen && html`<${DiskUsage} storage=${storage}/><${ProjectorCalib} key=${p.unit_id} w=${wall || p} toast=${toast}/><${Settings} ...${props} embedded=${true} unit=${p.unit_id} cluster=${{...props.cluster,walls:wall?[wall]:[]}} only=${['identity','picture','apps','safety']} excludeKeys=${['name','wall']} categories=${['projectors']} />`}</details>`}
    </div></div></div>`
}

function ManageRooms({ rooms, reload, run, busy }) {
  const [name,setName] = useState('')
  return html`<section class="setuprooms"><h2>${t('setup_rooms')}</h2>${(rooms?.rooms || []).map(r => html`<${RoomName} key=${r.id} room=${r} run=${run} reload=${reload} busy=${busy}/>`)}<form class="row" onSubmit=${e => { e.preventDefault(); run(async () => { checked(await post('/api/rooms?' + q({ op:'create',name:name.trim() }))); setName(''); reload() }) }}><input aria-label=${t('web_new_room')} placeholder=${t('web_new_room')} value=${name} onInput=${e=>setName(e.target.value)}/><button class="btn small" disabled=${busy || !name.trim()}>${t('web_add')}</button></form></section>`
}
function RoomName({ room,run,reload,busy }) {
  const [name,setName] = useState(room.name)
  useEffect(()=>setName(room.name),[room.name])
  return html`<form class="row" onSubmit=${e=>{e.preventDefault();run(async()=>{checked(await post('/api/rooms?'+q({op:'rename',id:room.id,name:name.trim()})));reload()})}}><input aria-label=${t('web_room_rename')} value=${name} onInput=${e=>setName(e.target.value)}/><button class="btn small" disabled=${busy || !name.trim() || name===room.name}>${t('web_save')}</button>${room.projectors===0 && html`<button type="button" class="btn small danger" disabled=${busy} onClick=${()=>{if(confirm(t('web_room_delete')+': '+room.name))run(async()=>{checked(await post('/api/rooms?'+q({op:'delete',id:room.id})));reload()})}}>${t('web_room_delete')}</button>`}</form>`
}
