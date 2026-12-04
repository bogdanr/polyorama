import { html, useState, useEffect, useCallback } from '../../vendor/preact-htm.js'
import { api, post, q } from '../core/api.js'
import { t } from '../core/i18n.js'
import { accentVar, dur } from '../core/ui.js'

// ---- Members (cluster plan C6.4) --------------------------------------------------------------------

export function Members({ toast, reload, connectionsOnly = false }) {
  const [m, setM] = useState(null)
  const [addr, setAddr] = useState('')
  const [step, setStep] = useState('ip')  // ip -> code
  const [code, setCode] = useState('')
  const [pin, setPin] = useState('')
  const [newRoom, setNewRoom] = useState('')
  const [busy, setBusy] = useState(false)
  const load = useCallback(() => api('/api/cluster/members').then(setM).catch(e => toast(e.message, true)), [])
  useEffect(() => { load(); const i = setInterval(() => { if (!document.hidden) load() }, 10_000); return () => clearInterval(i) }, [])
  const busyDo = async f => { setBusy(true); try { await f() } catch (e) { toast(e.message, true) } finally { setBusy(false) } }
  const createRoom = () => busyDo(async () => {
    const r = await post('/api/rooms?' + q({ op: 'create', name: newRoom }))
    if (r?.error) throw new Error(r.error)
    setNewRoom(''); load(); reload()
  })
  const assign = (unit, room) => busyDo(async () => {
    const r = await post('/api/rooms?' + q({ op: 'assign', unit, room }))
    if (r?.error) throw new Error(r.error)
    load(); reload()
  })
  const renameRoom = r => { const name = prompt(t('web_room_rename'), r.name); if (name && name.trim() && name !== r.name) busyDo(async () => { await post('/api/rooms?' + q({ op: 'rename', id: r.id, name: name.trim() })); load(); reload() }) }
  const deleteRoom = r => { if (confirm(t('web_room_delete') + ': ' + r.name + '?')) busyDo(async () => { await post('/api/rooms?' + q({ op: 'delete', id: r.id })); load(); reload() }) }
  const showCode = a => busyDo(async () => {
    const r = await post('/api/cluster/join?' + q({ addr: a }))
    setAddr(a); setStep('code')
    if (!r?.ok) toast(r?.error || '?', true)
  })
  const join = () => busyDo(async () => {
    const r = await post('/api/cluster/join?' + q({ addr, code, pin }))
    if (!r?.ok) throw new Error(r?.error || '?')
    toast(t('web_joined', r.name || r.unit_id) + (r.overwritten?.length ? ' · ' + t('web_overwritten', r.overwritten.join(', ')) : ''))
    setStep('ip'); setCode(''); setPin(''); setAddr(''); load(); reload()
  })
  const remove = x => { if (confirm(t('web_remove_confirm', x.name || x.unit_id))) busyDo(async () => { const r = await post('/api/cluster/remove?' + q({ unit: x.unit_id })); toast(r?.rekey ? `${t('web_done')} · ${r.rekey}` : t('web_done')); load(); reload() }) }
  const rekey = () => busyDo(async () => { const r = await post('/api/cluster/rekey'); toast(r?.result, r?.result !== 'ok') })
  const ago = ms => ms ? dur(Math.max(0, ((m?.show_ms || Date.now()) - ms) / 1000)) : '–'
  const versions = new Set((m?.members || []).map(x => x.version))
  return html`
    <div class="top"><div><h1>${t('web_pg_units')}</h1><p class="sub">${t('web_cluster')} · ${m?.cluster_id || ''}</p></div></div>

    ${!connectionsOnly && html`    <h2>${t('web_rooms') || 'Rooms'}</h2>
    <div class="card"><div class="form">
      <div class="grid">${(m?.rooms || []).map(r => html`<div class="row" style="justify-content:space-between">
        <span><b>${r.name}</b></span>
        <span class="row" style="gap:8px"><span class="muted">${(m?.members || []).filter(x => x.room === r.id).length} ${t('web_projectors') || 'projectors'}</span>
          <button class="btn small" disabled=${busy} onClick=${() => renameRoom(r)}>${t('web_room_rename')}</button>
          ${(m?.rooms || []).length > 1 && !(m?.members || []).some(x => x.room === r.id) && html`<button class="btn small danger" disabled=${busy} onClick=${() => deleteRoom(r)}>${t('web_room_delete')}</button>`}</span></div>`)}</div>
      <label class="f">${t('web_new_room') || 'New room'}<div class="row" style="flex-wrap:nowrap">
        <input value=${newRoom} placeholder="Living room" onInput=${e => setNewRoom(e.target.value)} style="flex:1;min-width:150px" />
        <button class="btn" disabled=${busy || !newRoom.trim()} onClick=${createRoom}>${t('web_add')}</button></div></label>
    </div></div>
`}

    <div class="grid">${(m?.members || []).slice().sort((a, b) => a.wall - b.wall).map(x => html`<div class=${'card wall' + (x.online ? '' : ' off') + (x.self ? ' lit' : '')} style=${`--accent:${accentVar(x.wall)}`}>
      <div class="head"><div class="num">${x.wall + 1}</div><div><div class="title">${x.name}</div>
        <div class="meta">${x.addr} · ${x.unit_id}</div></div></div>
      <div class="row">${x.online ? html`<span class="pill on">online</span>` : html`<span class="pill alert">${t('web_offline')}</span>`}
        ${x.self ? html`<span class="pill">${t('web_this_wall')}</span>` : html`<span class="muted" style="font-size:13px">${t('web_last_seen', ago(x.last_seen_ms))}</span>`}</div>
      ${!connectionsOnly && html`      <label class="f">${t('web_room') || 'Room'}<select value=${x.room} disabled=${busy} onChange=${e => assign(x.unit_id, e.target.value)}>
        ${(m?.rooms || []).map(r => html`<option value=${r.id}>${r.name}</option>`)}</select></label>`}
      <div class="meta">${(x.version || '').replace(/^0\.1-agent-?/, '')}${versions.size > 1 ? html` <span class="pill warn">${t('web_version_mismatch')}</span>` : ''}</div>
      ${!x.self && html`<div class="row"><button class="btn small danger" disabled=${busy} onClick=${() => remove(x)}>${t('web_remove')}</button></div>`}
    </div>`)}</div>

    <h2>${t('web_add_unit')}</h2>
    <div class="card"><div class="form">
      ${(m?.candidates || []).length ? html`<div class="f">${t('web_candidates')}${m.candidates.map(c => html`<div class="row" style="justify-content:space-between">
          <span>${c.name || c.unit_id} <span class="muted">· ${c.addr}${c.joinable ? '' : ' · API v' + c.api_version}</span></span>
          <button class="btn small" disabled=${busy || !c.joinable} onClick=${() => showCode(c.addr)}>${t('web_add')}…</button></div>`)}</div>`
        : html`<p class="muted">${t('web_no_candidates')}</p>`}
      ${step === 'ip' ? html`<label class="f">${t('web_add_ip')}<div class="row" style="flex-wrap:nowrap">
          <input value=${addr} placeholder="192.168.0.x" onInput=${e => setAddr(e.target.value.trim())} style="flex:1;min-width:150px" />
          <button class="btn" disabled=${busy || !/^\d+\.\d+\.\d+\.\d+$/.test(addr)} onClick=${() => showCode(addr)}>${t('web_add_show_code')}</button></div></label>`
      : html`<div class="f">${addr}</div>
          <label class="f">${t('web_add_code')}<input inputmode="numeric" maxlength="6" autofocus value=${code} onInput=${e => setCode(e.target.value.replace(/\D/g, ''))} /></label>
          <label class="f">${t('web_add_pin')}<input type="password" inputmode="numeric" maxlength="8" value=${pin} onInput=${e => setPin(e.target.value.replace(/\D/g, ''))} /></label>
          <div class="row"><button class="btn" onClick=${() => { setStep('ip'); setCode(''); setPin('') }}>${t('web_cancel')}</button>
            <button class="btn primary" disabled=${busy || (code.length !== 6 && pin.length < 4)} onClick=${join}>${t('web_add')}</button></div>`}
    </div></div>

    ${(m?.legacy_peers || []).length > 0 && html`<p class="muted">${t('web_legacy')}: ${m.legacy_peers.join(', ')}</p>`}
    <div class="row" style="margin-top:18px"><button class="btn" disabled=${busy} title=${t('web_rekey_hint')} onClick=${rekey}>${t('web_rekey')}</button>
      <span class="muted" style="font-size:13px">${t('web_rekey_hint')}</span></div>`
}
