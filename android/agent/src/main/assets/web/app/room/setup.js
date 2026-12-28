import { Settings } from '../system/settings.js'
import { html, useState, useEffect, useRef } from '../../vendor/preact-htm.js'
import { api, post, q } from '../core/api.js'
import { t } from '../core/i18n.js'
import { Seg, Icon, accentVar } from '../core/ui.js'
import { readView, saveView } from '../core/context.js'
import { Room, RoomDetails, SURF_KEY } from './quick.js'
import { PlannerFrame } from './plan.js'
import { ProjectorAlignRows, AutoAlign, ProjectorLevel } from './projector.js'
import { Tuning } from './tuning.js'
import { memberPath, checked } from '../play/media.js'

export function Setup(props) {
  const visible = props.visible !== false
  const { roomId, roomName, query, toast, reload, rooms, info } = props
  const [room, setRoom] = useState(null), [busy, setBusy] = useState(false), [saving, setSaving] = useState(false)
  const [selected, setSelected] = useState(() => readView('setup.unit.' + roomId, ''))
  const [name, setName] = useState(''), [error, setError] = useState('')
  const [hardwareOpen, setHardwareOpen] = useState(false)
  const metadataKey = 'setup.undo.' + info?.cluster_id + '.' + roomId
  const [lastMeta, setLastMeta] = useState(() => readView(metadataKey, null))
  useEffect(() => { saveView(metadataKey, lastMeta) }, [metadataKey, lastMeta])
  const controller = useRef(null)
  const view = ['pictures','physical','align'].includes(query?.get('view')) ? query.get('view') : 'pictures'
  const [physicalSeen, setPhysicalSeen] = useState(view === 'physical')
  useEffect(() => { if (view === 'physical') setPhysicalSeen(true) }, [view])
  // The selected projector is the shell's (the top-bar pills drive it); props.unit (this wall) is the
  // default. A ?unit= deep link is reconciled into the shell by the effect below, not read directly.
  const unit = props.rawUnit || props.unit
  const projectors = [...(room?.projectors || [])].sort((a,b) => a.number - b.number)
  const roomCount = rooms?.rooms?.length || 0
  const surfaceCounts = projectors.reduce((m, x) => (m[x.surface] = (m[x.surface] || 0) + 1, m), {})
  const p = projectors.find(p => p.unit_id === unit) || projectors[0]
  const wall = (props.cluster?.walls || []).find(w => w.unit_id === p?.unit_id)
  // Live status for the identity bar: lamp on/off and temperature (offline falls back to a plain badge).
  const tl = props.teles?.[p?.unit_id] || props.tele
  const lampOn = tl?.power?.lamp_on
  const tempC = tl?.temp?.c
  const tempClass = tl?.alarm?.level === 'crit' ? 'crit' : tl?.alarm?.level === 'warn' ? 'warn' : 'ok'
  const go = (nextView, nextUnit = p?.unit_id) => { const params = new URLSearchParams(query?.toString() || ''); params.set('view', nextView);  if (nextUnit) params.set('unit', nextUnit); location.hash = '#/room/setup?' + params }
  const pick = id => { if (!id) return; props.pick?.(id); setSelected(id); saveView('setup.unit.' + roomId, id); if (query?.get('unit') !== id) go(view, id) }
  // A ?unit= deep link (e.g. from Checks) selects that projector in the shell so the top-bar pills agree.
  const appliedUnit = useRef(null)
  useEffect(() => { const u = query?.get('unit'); if (u && u !== appliedUnit.current && u !== props.rawUnit && (room?.projectors || []).some(x => x.unit_id === u)) { appliedUnit.current = u; props.pick?.(u) } }, [query, room])
  useEffect(()=>{if(visible && room)requestAnimationFrame(()=>dispatchEvent(new Event('polyorama-page-ready')))},[visible,!!room])
  useEffect(() => { setName(p?.name || '') }, [p?.unit_id, p?.name])
  useEffect(() => { setHardwareOpen(false) }, [p?.unit_id])
  const run = async task => { setSaving(true); setError(''); try { return await task() } catch(e) { setError(e.message) } finally { setSaving(false) } }
  // "Check alignment" after a move: the picture kept its alignment; this says it still fits.
  const acceptAlignment = () => run(async () => {
    checked(await post('/api/room', { op: 'accept', unit: p.unit_id }))
    await controller.current?.reload(); dispatchEvent(new Event('polyorama-room'))
  })
  const rename = () => run(async () => {
    checked(await post(memberPath(p.unit_id, '/api/settings?' + q({ name: name.trim() }))))
    setLastMeta({kind:'name',unit:p.unit_id,label:name.trim(),before:p.name,after:name.trim()})
    await controller.current?.reload(); reload(); toast(t('setup_name_saved'))
  })
  // Inline name edit: commit on blur/Enter when it actually changed; Esc restores.
  const commitName = () => { const nm = name.trim(); if (!nm || nm === p?.name) { setName(p?.name || '') } else rename() }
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
  return html`<div class="setupworkspace" hidden=${!visible}>
    ${error && html`<p class="setupalert" role="alert">${error}</p>`}
    ${lastMeta && html`<div class="setupmetaundo"><span class="muted small">${lastMeta.label}</span><button class="btn small" disabled=${saving} onClick=${undoMetadata}>${t('setup_undo_metadata')}</button></div>`}
    <div class="setupmain">
      ${!room && html`<p class="muted setupmainempty">…</p>`}
      ${room && !p && html`<div class="medianotice">${t('setup_no_projectors')} <a class="btn small" href="#/settings/connections">${t('web_add_unit')}</a></div>`}
      ${p && html`<div class="setupidbar">
        <span class="setupidnum" style=${'color:' + accentVar(p.number - 1)}>${p.number}</span>
        <input class="setupidname" aria-label=${t('web_name')} value=${name} maxlength="40" disabled=${saving || !p.online}
          onInput=${e => setName(e.target.value)} onBlur=${commitName}
          onKeyDown=${e => { if (e.key === 'Enter') { e.preventDefault(); e.target.blur() } else if (e.key === 'Escape') { setName(p.name || ''); e.target.blur() } }} />
        <label class="setupnum">${t('setup_number')}<select aria-label=${t('setup_number')} value=${p.number} disabled=${saving} onChange=${e => setNumber(+e.target.value - 1)}>${Array.from({ length: 12 }, (_, i) => i + 1).map(n => { const o = projectors.find(x => x.number === n && x.unit_id !== p.unit_id); return html`<option value=${n}>${n}${o ? ' · ' + o.name : ''}</option>` })}</select></label>
        ${roomCount > 1 && html`<label class="setupnum">${t('web_room')}<select aria-label=${t('web_room')} value=${roomId} disabled=${saving} onChange=${e => assign(e.target.value)}>${(rooms?.rooms || []).map(r => html`<option value=${r.id}>${r.name}</option>`)}</select></label>`}
        <button class="btn small" aria-label=${t('setup_identify')} disabled=${!p.online || saving} onClick=${() => run(async () => { const r = await post('/api/actions/run?' + q({ id: 'identify', target: 'unit:' + p.unit_id })); if (!r?.ok) throw new Error(r?.error || r?.result); })}><${Icon} name="IDENTIFY" size=${16}/> ${t('setup_identify_short')}</button>
        ${p.online && html`<${AutoAlign} unit=${p.unit_id} toast=${toast} compact=${true} onDone=${() => { controller.current?.reload(); reload() }} />`}
        <span class="grow"></span>
        ${!p.online
          ? html`<span class="metachip off">${t('web_offline')}</span>`
          : html`<span class=${'metachip lamp ' + (lampOn ? 'on' : 'off')}>${t(lampOn ? 'setup_lamp_on' : 'setup_lamp_off')}</span>${tempC != null && html`<span class=${'metachip temp ' + tempClass} title=${t('setup_temp')}>${Math.round(tempC)}°</span>`}`}
        ${wall?.addr && html`<span class="setupaddr muted" title=${wall.version ? 'v' + wall.version : ''}>${wall.addr}</span>`}
        ${surfaceCounts[p.surface] > 1 && html`<small class="muted setupshares">${t('setup_shares_wall')}</small>`}
      </div>`}
        ${p && p.alignment === 'stale' && html`<div class="medianotice">${t('adv_stale_hint')} <button class="btn small primary" disabled=${saving} onClick=${acceptAlignment}>${t('adv_accept')}</button>${view !== 'align' && html` <button class="btn small" onClick=${() => go('align')}>${t('setup_align')}</button>`}</div>`}
      <div class="setupviewbar">
        <${Seg} value=${view} onChange=${v => go(v)} options=${[['pictures',t('setup_pictures')],['physical',t('setup_physical')],['align',t('setup_adjust')]]}/>
        ${p && p.online && html`<${ProjectorLevel} unit=${p.unit_id} />`}
      </div>
      ${view === 'pictures' && html`<p class="muted small setuplive">${t('setup_live')}</p>`}
      <div hidden=${view !== 'pictures'} class="setupmap"><${Room} toast=${toast} roomId=${roomId} homeId=${info?.cluster_id} embedded=${true} selected=${p?.unit_id || ''} onSelect=${pick} controller=${controller} onRoomChange=${setRoom} onBusy=${setBusy}/></div>
      ${p && view === 'pictures' && html`<div class="setupplacement"><${RoomDetails} p=${p} name=${p.name} busy=${busy || saving} edit=${args => controller.current?.edit(args)}/></div>`}
      <div hidden=${view !== 'physical'} class="setupphysical"><p class="medianotice">${t('setup_mount_hint')}</p>${physicalSeen && html`<${PlannerFrame} hidden=${!visible || view !== 'physical'} roomId=${roomId} frameUnit=${props.unit} homeId=${info?.cluster_id} selectedUnit=${p?.unit_id} projectors=${projectors} onSelectUnit=${pick} tab=${query?.get('tab') || 'devices'}/>`}</div>
      ${visible && view === 'align' && html`<${Tuning} key=${roomId} ...${props} embedded=${true} selected=${p?.unit_id} onSelect=${pick} cluster=${{ ...props.cluster, walls: wall ? [wall] : [] }}/>`}
      ${p && view !== 'align' && html`<details key=${p.unit_id} class="mediasettings projsettings" style=${'--accent:' + accentVar(p.number - 1)} onToggle=${e=>setHardwareOpen(e.currentTarget.open)}>
        <summary><span class="pstitle">${t('setup_hardware')}</span><span class="psunit"><i></i>${p.number} · ${p.name}</span>
          <span class="pssummary muted">${[!p.online ? t('web_offline') : p.alignment === 'stale' ? t('adv_st_stale') : p.alignment === 'fine_tuned' ? t('adv_st_fine_tuned') : null, p.online && tempC != null ? Math.round(tempC) + ' °C' : null].filter(Boolean).join(' · ')}</span></summary>
        ${hardwareOpen && html`<div class="psbody"><${ProjectorAlignRows} key=${p.unit_id} w=${wall || p} alignment=${p.alignment} toast=${toast} onDone=${() => { controller.current?.reload(); reload() }}/>
          <${Settings} ...${props} embedded=${true} flat=${true} unit=${p.unit_id} cluster=${{...props.cluster,walls:wall?[wall]:[]}} only=${['identity','picture','apps','safety']} excludeKeys=${['name','wall','identify']} categories=${['projectors']} /></div>`}</details>`}
    </div></div>`
}
