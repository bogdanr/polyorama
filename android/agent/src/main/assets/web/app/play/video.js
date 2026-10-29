import { html, useState, useEffect, useRef } from '../../vendor/preact-htm.js'
import { api, post, q, uploadFile } from '../core/api.js'
import { t } from '../core/i18n.js'
import { Dialog, Icon } from '../core/ui.js'
import { R18, R18Toggle, useAdult } from '../core/adult.js'
import { memberPath, mediaPoster, bytes, wallLabel, checked, useWallMedia } from './media.js'

const vtime = s => {
  if (s == null || s < 0 || Number.isNaN(s)) return '–'
  return `${Math.floor(s / 60)}:${String(Math.floor(s % 60)).padStart(2, '0')}`
}
const posterAt = f => Math.min(30, Math.max(3, (f.duration || 0) * 0.1))
const title = c => c.title || c.name || c.file
const usedBytes = d => (d?.files || []).reduce((sum, f) => sum + (f.bytes || 0), 0)

function Storage({ storage, data }) {
  const free = storage?.free_mb, total = storage?.total_mb
  const known = free != null && total > 0
  return html`<div class="mediastorage"><div><strong>${known ? bytes(free * 1048576) + ' free' : 'Storage unavailable'}</strong><span>${known ? 'of ' + bytes(total * 1048576) : 'Reconnect to check capacity'}</span></div>
    <div class="storagebar" role=${known ? 'meter' : undefined} aria-label="Projector storage used" aria-valuemin=${known ? 0 : undefined} aria-valuemax=${known ? 100 : undefined} aria-valuenow=${known ? Math.round((1 - free / total) * 100) : undefined}><i class=${known && free / total < .1 ? 'low' : ''} style=${`width:${known ? Math.max(0, Math.min(100, (1 - free / total) * 100)) : 0}%`}/></div>
    <small class="muted">${data ? bytes(usedBytes(data)) + ' of video · ' + (data.files || []).length + ' files' : 'Video inventory unavailable'}</small></div>`
}

export function VideoPage({ cluster, unit, pick, toast, roomName, query }) {
  const walls = cluster?.walls || []
  const { records, refreshing, load } = useWallMedia(walls, 'video')
  const [editing, setEditing] = useState(null), [busy, setBusy] = useState(false), [search, setSearch] = useState(query?.get('file') || '')
  useEffect(() => { setSearch(query?.get('file') || '') }, [query?.get('file')])
  const ready = walls.filter(w => w.online && records[w.unit_id]?.data)
  const running = ready.some(w => records[w.unit_id].data.running)
  const playable = ready.filter(w => records[w.unit_id].data.clips?.length)
  const play = async action => {
    const host = playable[0] || ready[0]
    if (!host) return
    setBusy(true)
    try { checked(await post(memberPath(host.unit_id, '/api/video?' + q({ action })))); await load(); toast(action === 'play' ? 'Video started in ' + roomName : 'Room scene stopped') }
    catch (e) { toast(e.message, true) }
    finally { setBusy(false) }
  }
  return html`<div class="medialibrary videolibrary">
    <div class="top"><div><div class="eyebrow">${roomName || 'Your room'} / Library</div><h1>Video walls</h1><p class="sub">A clear picture of what goes on every wall.</p></div><button class="btn small" disabled=${refreshing} onClick=${load}>${refreshing ? 'Refreshing…' : 'Refresh'}</button></div>
    <section class="videoroom"><div><span class=${'mediastatus ' + (running ? 'active' : '')}>${running ? 'Video scene active' : 'Ready when you are'}</span><h2>${roomName || 'Your room'}</h2><p>Each wall plays its own playlist. Files stay on the projector you upload them to.</p><div class="roomcounts"><b>${walls.length}</b> walls <span>·</span> <b>${playable.length}</b> with a playlist <span>·</span> <b>${ready.length}</b> checked</div></div>
      <div class="videoroomactions"><button class="btn primary" disabled=${busy || !playable.length} onClick=${() => play('play')}><${Icon} name="PLAY" size=${18}/> Play video in room</button>${running && html`<button class="btn" disabled=${busy} onClick=${() => play('stop')}>Stop room scene</button>`}<small class="muted">Playback controls affect the whole room.</small></div></section>
    ${playable.length < walls.length && !refreshing && html`<p class="medianotice">${walls.length - playable.length} wall(s) have an empty playlist or could not be checked. Review them before starting.</p>`}
    <div class="mediatoolbar"><input type="search" aria-label="Find video across walls" placeholder="Find a video across all projectors…" value=${search} onInput=${e => setSearch(e.target.value)}/><span class="muted small">${search ? walls.filter(w => records[w.unit_id]?.data?.files?.some(f => f.file.toLowerCase().includes(search.toLowerCase()))).length + ' walls with matching videos' : 'Your room at a glance'}</span></div>
    <div class="wallvideogrid">${walls.map(w => {
      const r = records[w.unit_id], d = r?.data, clips = d?.clips || [], c = d?.current || clips[d?.index || 0]
      return html`<article class=${'wallvideo ' + (!w.online ? 'unavailable' : '')} key=${w.unit_id}>
        <header><div><span class="eyebrow">Wall ${(w.wall ?? 0) + 1}</span><h2>${w.name || 'Projector'}</h2></div><span class=${'mediastatus ' + (d?.running ? 'active' : '')}>${!w.online ? 'Offline' : r?.error ? 'Unavailable' : !d ? 'Checking…' : d.running ? 'Video active' : 'Video stopped'}</span></header>
        <div class="wallcapacity"><${Storage} storage=${r?.storage} data=${d}/></div>
        <div class="wallpreview">${c ? html`<img src=${mediaPoster(w.unit_id, c.file, Math.max(c.start || 0, posterAt(c)))} alt="" loading="lazy"/>` : html`<${Icon} name="FILM" size=${52}/>`}<div><span class="eyebrow">${c ? 'Starts with' : d ? 'No playlist yet' : 'Content unknown'}</span><h3>${c ? title(c) : d ? 'Build this wall’s playlist' : 'Connect to see this wall'}</h3>${c && html`<small>${vtime(c.start || 0)} – ${vtime(c.end > 0 ? c.end : c.duration)} · ${c.loop === 'off' ? 'Continues to next clip' : c.loop === 'freeze' ? 'Holds last frame' : 'Repeats clip'}</small>`}</div></div>
        <div class="wallvideobody">
          <div class="wallqueue"><b>Playlist <span class="muted">${d ? clips.length + ' clips' : 'unknown'}</span></b>${clips.length ? html`<ol>${clips.slice(0, 3).map((clip, i) => html`<li><span>${title(clip)}</span>${i === d.index && html`<small>Start</small>`}</li>`)}</ol>${clips.length > 3 && html`<details><summary>+${clips.length - 3} more clips</summary><ol start="4">${clips.slice(3).map(c => html`<li>${title(c)}</li>`)}</ol></details>`}` : html`<p class="muted small">${r?.error || (d ? 'Add a stored video or upload an MP4.' : 'Waiting for this projector.')}</p>`}</div>
          ${d && html`<details class="wallinventory" open=${!!search}><summary>Stored videos · ${(d.files || []).length}</summary><ul>${(d.files || []).filter(f => f.file.toLowerCase().includes(search.toLowerCase())).map(f => html`<li><span>${f.file}</span><small>${bytes(f.bytes)} · ${clips.some(c => c.file === f.file) ? 'In playlist' : 'Stored only'}</small></li>`)}</ul>${search && !(d.files || []).some(f => f.file.toLowerCase().includes(search.toLowerCase())) && html`<p class="muted small">No matching files on this wall.</p>`}</details>`}
          <button class="btn ${d ? 'primary' : ''}" disabled=${!d} onClick=${() => { pick(w.unit_id); setEditing(w.unit_id) }}>Manage ${w.name || 'wall'} →</button>
        </div></article>`
    })}</div>
    <p class="muted small">“Starts with” is the saved starting clip. The player may advance during playback; live frame position is not reported.</p>
    ${editing && html`<${Dialog} className="videomanager" title=${'Manage ' + wallLabel(walls.find(w => w.unit_id === editing) || {})} onClose=${() => { setEditing(null); load() }}><${VideoEditor} key=${editing} unit=${editing} toast=${toast} wall=${walls.find(w => w.unit_id === editing)} onChanged=${load}/></${Dialog}>`}
  </div>`
}

export function VideoEditor({ unit, toast, onClose, wall, onChanged }) {
  const [data, setData] = useState(null), [storage, setStorage] = useState(null), [sel, setSel] = useState(null)
  const [busy, setBusy] = useState(false), [prog, setProg] = useState(-1), [search, setSearch] = useState(''), [error, setError] = useState(''), [fileSel, setFileSel] = useState(null)
  const [upR18, setUpR18] = useState(false), adult = useAdult()
  const request = useRef(0)
  const base = memberPath(unit, '/api/video'), clipBase = memberPath(unit, '/api/video/clip')
  const load = async () => {
    const id = ++request.current
    try { const d = checked(await api(base)); if (id === request.current) { setData(d); setError('') } } catch (e) { if (id === request.current) setError(e.message) }
    try { const d = await api(memberPath(unit, '/api/telemetry')); if (id === request.current) setStorage(d?.storage) } catch (e) { if (id === request.current) setStorage(null) }
  }
  useEffect(() => { let live = true; load(); const f = () => { if (live) { setSel(null); setFileSel(null); setData(null); load() } }; addEventListener('polyorama-adult', f); return () => { live = false; request.current++; removeEventListener('polyorama-adult', f) } }, [base])
  const keep = d => {
    checked(d)
    const selectedFile = sel == null ? null : data?.clips?.[sel]?.file
    setData(d)
    if (selectedFile) { const index = (d.clips || []).findIndex(c => c.file === selectedFile); setSel(index < 0 ? null : index) }
    onChanged?.()
    return d
  }
  const send = async params => {
    setBusy(true)
    const version = request.current
    try { const d = await post(base + '?' + q(params)); return version === request.current ? keep(d) : null }
    catch (e) { toast(e.message, true); return null }
    finally { setBusy(false) }
  }
  const edit = async params => {
    setBusy(true)
    const version = request.current
    try { const d = await post(clipBase + '?' + q({ index: sel, ...params })); if (version === request.current) keep(d) }
    catch (e) { toast(e.message, true) }
    finally { setBusy(false) }
  }
  const upload = async f => {
    if (!f) return
    if (!/\.mp4$/i.test(f.name)) { toast('Choose an MP4 video.', true); return }
    if (f.size > 512 * 1048576) { toast('Videos must be 512 MB or smaller.', true); return }
    if (storage?.free_mb != null && f.size > storage.free_mb * 1048576) { toast('There is not enough free space on this projector.', true); return }
    setBusy(true); setProg(0)
    const version = request.current
    try { const uploaded = await uploadFile(memberPath(unit, '/api/video/upload?' + q({ name: f.name, r18: upR18 && adult?.unlocked ? '1' : undefined })), f, setProg); if (version === request.current) keep(uploaded); toast(t('video_uploaded', f.name)); await load() }
    catch (e) { toast(e.message, true) }
    finally { setBusy(false); setProg(-1) }
  }
  if (!data) return html`<div class="empty-state"><p role="status">${error || 'Loading this projector…'}</p><button class="btn" onClick=${load}>Retry</button></div>`
  const clips = data.clips || [], files = data.files || [], clip = sel == null ? null : clips[sel]
  const poster = (file, at) => mediaPoster(unit, file, at)
  return html`<div class="videoed">
    ${onClose && html`<button class="btn small" onClick=${onClose}>‹ Back</button>`}
    <p class="medianotice">Editing ${wall ? wallLabel(wall) : 'this projector'}. Playlist and look changes apply immediately to this wall.</p>
    <${Storage} storage=${storage} data=${data}/>
    <div class="mediaheading"><div><h2>Playlist</h2><p class="muted small">Choose a starting clip. Use Edit for crop, trim and appearance.</p></div></div>
    ${clips.length ? html`<ol class="editqueue">${clips.map((c, i) => html`<li key=${c.file + ':' + i} class=${i === data.index ? 'starting' : ''}>
      <span class="queuenumber">${i + 1}</span><img src=${poster(c.file, posterAt(c))} alt=""/><div class="queueinfo"><b>${title(c)}<${R18} on=${c.r18}/></b><small>${vtime(c.start || 0)} – ${vtime(c.end > 0 ? c.end : c.duration)} · ${c.loop === 'off' ? 'Next clip' : c.loop === 'freeze' ? 'Hold frame' : 'Repeat'}${i === data.index ? ' · Starting clip' : ''}</small></div>
      <div class="queueactions"><button class="btn small" disabled=${busy || i === data.index} onClick=${() => send({ action: 'select', index: i })}>Start here</button><button class="btn small" disabled=${busy} onClick=${() => setSel(sel === i ? null : i)}>Edit</button><button class="btn small" aria-label=${'Move ' + title(c) + ' up'} disabled=${busy || i === 0} onClick=${() => send({ action: 'move', from: i, to: i - 1 })}>↑</button><button class="btn small" aria-label=${'Move ' + title(c) + ' down'} disabled=${busy || i === clips.length - 1} onClick=${() => send({ action: 'move', from: i, to: i + 1 })}>↓</button><button class="btn small" disabled=${busy} onClick=${async () => { await send({ action: 'remove', file: c.file }); setSel(null) }}>Remove</button></div></li>`)}</ol>` : html`<div class="empty-state"><h3>This wall is a blank canvas.</h3><p>Add a video below to give it a playlist.</p></div>`}
    ${clips.length > 1 && html`<div class="playlistoptions"><label><input type="checkbox" checked=${data.shuffle} disabled=${busy} onChange=${e => send({ action: 'edit', shuffle: e.target.checked ? 1 : 0 })}/> Shuffle order</label><label>Gap between clips (seconds) <input type="number" min="0" max="30" step="0.5" value=${data.gap || 0} disabled=${busy} onChange=${e => send({ action: 'edit', gap: +e.target.value })}/></label></div>`}
    ${clip && html`<section class="focusedclip"><div class="mediaheading"><h2>Edit clip · ${title(clip)}</h2><button class="btn small" onClick=${() => setSel(null)}>Done</button></div><${VideoClipEditor} key=${clip.file + ':' + sel} clip=${clip} index=${sel} busy=${busy} unit=${unit} toast=${toast} edit=${edit} send=${send} poster=${poster} count=${clips.length} reload=${load}/></section>`}
    <div class="mediaheading"><div><h2>Stored on this projector <span class="muted">${files.length}</span></h2><p class="muted small">Upload here, then add to this wall’s playlist.</p></div><label class="btn small primary">${prog >= 0 ? 'Uploading ' + Math.round(prog * 100) + '%' : 'Upload MP4'}<input type="file" accept="video/mp4,.mp4" disabled=${busy} class="mediafileinput" aria-label="Upload MP4" onChange=${e => { upload(e.target.files?.[0]); e.target.value = '' }}/></label></div>
    ${prog >= 0 && html`<progress max="1" value=${prog} aria-label="Upload progress"/>`}
    <div class="mediatoolbar"><input type="search" aria-label="Search stored videos" placeholder="Search videos on this projector…" value=${search} onInput=${e => setSearch(e.target.value)}/><span class="muted small">MP4 · up to 512 MB per file</span>${adult?.unlocked && html`<label><input type="checkbox" checked=${upR18} onChange=${e => setUpR18(e.target.checked)}/> Upload as 18+</label>`}</div>
    <div class="storedvideos">${files.filter(f => f.file.toLowerCase().includes(search.toLowerCase())).map(f => {
      const queued = clips.some(c => c.file === f.file)
      return html`<article class="storedvideo"><button class="storedpreview" aria-label=${'Details for ' + f.file} onClick=${() => setFileSel(fileSel === f.file ? null : f.file)}><img src=${poster(f.file, posterAt(f))} alt="" loading="lazy"/><span>${vtime(f.duration)}</span></button><div><b>${f.file}<${R18} on=${f.r18}/></b><p class="muted small">${f.width} × ${f.height} · ${bytes(f.bytes)}</p><button class="btn small" disabled=${busy || queued} onClick=${() => send({ action: 'add', file: f.file })}>${queued ? '✓ In playlist' : '+ Add to playlist'}</button>${fileSel === f.file && html`<div class="filedetails"><${R18Toggle} k=${'video:' + f.file} on=${f.r18} toast=${toast} after=${load}/><button class="btn small danger" disabled=${busy} onClick=${async () => { if (confirm(t('video_delete_confirm', f.file))) { await send({ action: 'delete', file: f.file }); setSel(null); await load() } }}>Delete from projector</button></div>`}</div></article>`
    })}</div>
    ${!files.length && html`<p class="muted">No videos stored here yet. Upload an MP4 to get started.</p>`}${files.length > 0 && !files.some(f => f.file.toLowerCase().includes(search.toLowerCase())) && html`<p class="muted">No videos match your search.</p>`}
  </div>`
}

function VideoClipEditor({ clip, index, busy, unit, toast, edit, send, poster, count, reload }) {
  const durS = clip.duration || 0
  const endVal = clip.end > 0 ? clip.end : durS
  const look = clip.look || {}
  const [start, setStart] = useState(clip.start)
  const [end, setEnd] = useState(endVal)
  useEffect(() => { setStart(clip.start); setEnd(clip.end > 0 ? clip.end : durS) }, [clip.file, clip.start, clip.end, durS])
  const loopLen = Math.max(0, (end > start ? end : durS) - start)

  const slider = (key, label, min, max, step, val, show) => html`<label class="vslider">
    <span>${label} <b>${show ? show(val) : val}</b></span>
    <input type="range" min=${min} max=${max} step=${step} value=${val} disabled=${busy}
      onChange=${e => edit({ [key]: +e.target.value })} />
  </label>`

  // Preview this clip on the wall. The player always shows the playlist's *current* clip, so
  // select it first: without this the button re-started the scene on whichever clip was current
  // and looked like it did nothing (owner report, 2026-10-28).
  const preview = async () => {
    try {
      const selected = await send({ action: 'select', index }); if (!selected) return
      checked(await post(memberPath(unit, '/api/scene/trial?' + q({ id: 'video', ttl: 120 }))))
      toast(t('video_preview_on'))
    } catch (e) { toast(e.message, true) }
  }

  return html`<div class="vclip">
    <div class="row"><button class="btn small" disabled=${busy} onClick=${preview}>Preview on this projector · 2 min</button><${R18Toggle} k=${'video:' + clip.file} on=${clip.r18} toast=${toast} after=${reload}/></div>

    <details open><summary>${t('video_crop')} & ${t('video_inout')}</summary>
    <${VideoCrop} clip=${clip} busy=${busy} edit=${edit} poster=${poster} at=${Math.max(clip.start, posterAt(clip))} />

    <h3>${t('video_inout')}</h3>
    <div class="vinout">
      <label class="vslider"><span>${t('video_start')} <b>${vtime(start)}</b></span>
        <input type="range" min="0" max=${durS} step="0.1" value=${start} disabled=${busy}
          onInput=${e => setStart(+e.target.value)}
          onChange=${e => { const v = +e.target.value; edit({ start: v, end: end > v ? end : 0 }) }} /></label>
      <label class="vslider"><span>${t('video_end')} <b>${vtime(end)}</b></span>
        <input type="range" min="0" max=${durS} step="0.1" value=${end} disabled=${busy}
          onInput=${e => setEnd(+e.target.value)}
          onChange=${e => { const v = +e.target.value; edit({ end: v >= durS - 0.05 ? 0 : v }) }} /></label>
      <div class="muted">${t('video_loop_len', vtime(loopLen))}</div>
    </div>

    </details><details><summary>${t('video_look')} & placement</summary>
    <div class="row vpresets">
      <button class="btn small" disabled=${busy} onClick=${() => edit({ preset: 'curtain' })}>${t('video_preset_curtain')}</button>
      <button class="btn small" disabled=${busy} onClick=${() => edit({ preset: 'ambient' })}>${t('video_preset_ambient')}</button>
      <button class="btn small" disabled=${busy} onClick=${() => edit({ preset: 'plain' })}>${t('video_preset_plain')}</button>
    </div>
    ${slider('desaturate', t('video_desaturate'), 0, 1, 0.01, look.desaturate, v => (+v).toFixed(2))}
    ${slider('contrast', t('video_contrast'), 0.2, 3, 0.01, look.contrast, v => (+v).toFixed(2))}
    ${slider('brightness', t('video_brightness'), 0.1, 2, 0.01, look.brightness, v => (+v).toFixed(2))}
    ${slider('gamma', t('video_gamma'), 0.3, 3, 0.01, look.gamma, v => (+v).toFixed(2))}
    ${slider('tint', t('video_tint'), -1, 1, 0.01, look.tint, v => (+v).toFixed(2))}
    ${slider('threshold', t('video_threshold'), 0, 1, 0.01, look.threshold, v => (+v).toFixed(2))}
    ${slider('vignette', t('video_vignette'), 0, 1, 0.01, look.vignette, v => (+v).toFixed(2))}
    ${slider('fade', t('video_fade'), 0, 30, 0.5, look.fade, v => (+v).toFixed(1) + 's')}
    ${slider('scale', t('video_scale'), 0.2, 3, 0.01, clip.placement?.scale ?? 1, v => (+v).toFixed(2))}

    <div class="row" style="margin-top:12px">
      <label class="f">${t('video_loop')}
        <select value=${clip.loop} disabled=${busy} onChange=${e => edit({ loop: e.target.value })}>
          <option value="freeze">${t('video_loop_freeze')}</option>
          <option value="cut">${t('video_loop_cut')}</option>
          <option value="off">${t('video_loop_off')}</option>
        </select></label>
      <label class="f"><input type="checkbox" checked=${clip.audio} disabled=${busy}
        onChange=${e => edit({ audio: e.target.checked ? 1 : 0 })} /> ${t('video_audio')}</label>
    </div>
  </details></div>`
}

/** The poster frame with a draggable, resizable crop rectangle; the outside dims. */
function VideoCrop({ clip, busy, edit, poster, at }) {
  const ref = useRef(null)
  const [r, setR] = useState(clip.crop)
  const drag = useRef(null)
  useEffect(() => { setR(clip.crop) }, [clip.file, clip.crop.x0, clip.crop.y0, clip.crop.x1, clip.crop.y1])

  const norm = e => { const b = ref.current.getBoundingClientRect(); return [(e.clientX - b.left) / b.width, (e.clientY - b.top) / b.height] }
  const down = (e, mode) => {
    e.preventDefault(); e.stopPropagation()
    try { ref.current.setPointerCapture(e.pointerId) } catch (x) { /* older webview */ }
    drag.current = { mode, p0: norm(e), r0: { ...r } }
  }
  const move = e => {
    const d = drag.current
    if (!d) return
    const p = norm(e)
    const dx = p[0] - d.p0[0], dy = p[1] - d.p0[1]
    const MIN = 0.05
    let { x0, y0, x1, y1 } = d.r0
    if (d.mode === 'move') {
      const w = x1 - x0, h = y1 - y0
      x0 = Math.min(Math.max(0, x0 + dx), 1 - w); x1 = x0 + w
      y0 = Math.min(Math.max(0, y0 + dy), 1 - h); y1 = y0 + h
    } else {
      if (d.mode.includes('w')) x0 = Math.min(Math.max(0, d.r0.x0 + dx), x1 - MIN)
      if (d.mode.includes('e')) x1 = Math.max(Math.min(1, d.r0.x1 + dx), x0 + MIN)
      if (d.mode.includes('n')) y0 = Math.min(Math.max(0, d.r0.y0 + dy), y1 - MIN)
      if (d.mode.includes('s')) y1 = Math.max(Math.min(1, d.r0.y1 + dy), y0 + MIN)
    }
    setR({ x0, y0, x1, y1 })
  }
  const up = () => {
    if (!drag.current) return
    drag.current = null
    edit({ x0: r.x0, y0: r.y0, x1: r.x1, y1: r.y1 })
  }
  const aspect = clip.width && clip.height
    ? ((r.x1 - r.x0) * clip.width) / ((r.y1 - r.y0) * clip.height) : 1
  return html`<div class="vcrop">
    <div class="vcropbox" ref=${ref} onPointerMove=${move} onPointerUp=${up} onPointerCancel=${up}>
      <img src=${poster(clip.file, at ?? clip.start)} alt="" draggable=${false} />
      <div class="vrect" style=${`left:${r.x0 * 100}%;top:${r.y0 * 100}%;width:${(r.x1 - r.x0) * 100}%;height:${(r.y1 - r.y0) * 100}%`}
        onPointerDown=${e => down(e, 'move')}>
        ${['nw', 'ne', 'sw', 'se'].map(m => html`<i class=${'vh ' + m} onPointerDown=${e => down(e, m)} />`)}
      </div>
    </div>
    <div class="cropnumbers">${['x0', 'y0', 'x1', 'y1'].map(k => html`<label>${({ x0: 'Left', y0: 'Top', x1: 'Right', y1: 'Bottom' })[k]} (%)<input type="number" min="0" max="100" step="1" value=${Math.round(r[k] * 100)} disabled=${busy} onChange=${e => edit({ [k]: +e.target.value / 100 })}/></label>`)}</div>
    <div class="row"><span class="muted">${t('video_aspect', aspect.toFixed(2))}</span>
      <button class="btn small" disabled=${busy} onClick=${() => edit({ reset_crop: 1 })}>${t('video_reset')}</button></div>
  </div>`
}
