import { DiskUsage } from '../core/storage.js'
import { html, useState, useEffect, useRef } from '../../vendor/preact-htm.js'
import { api, post, q, uploadTo } from '../core/api.js'
import { t } from '../core/i18n.js'
import { Dialog, Icon, accentVar } from '../core/ui.js'
import { R18, R18Toggle, useAdult } from '../core/adult.js'
import { memberPath, mediaPoster, bytes, wallLabel, checked, useWallMedia } from './media.js'
import { ClipEditor } from './clipeditor.js'
import { fitQuad, lookName } from './videolook.js'

const vtime = s => {
  if (s == null || s < 0 || Number.isNaN(s)) return '–'
  return `${Math.floor(s / 60)}:${String(Math.floor(s % 60)).padStart(2, '0')}`
}
const posterAt = f => Math.min(30, Math.max(3, (f.duration || 0) * 0.1))
const title = c => c.title || c.name || c.file

const n3 = v => Math.round(v * 1000) / 1000
/** "0:12–0:20 · Curtain shadow": what the editor did to a clip, in a few words ('' = nothing). */
const editLine = (e, duration) => {
  if (!e) return ''
  const look = lookName(e.look || {})
  return ((e.start > 0 || e.end > 0) ? ` · ${vtime(e.start || 0)}–${vtime(e.end > 0 ? e.end : duration)}` : '')
    + (look === 'plain' ? '' : ' · ' + (look === 'custom' ? t('video_ed_look_custom') : t('video_preset_' + look)))
}

function Storage({ storage }) { return html`<${DiskUsage} storage=${storage}/>` }

/**
 * Every clip stored anywhere in the room, once ({file: {file, info, source, on: {unit: state}}}).
 * A clip is the same clip on every projector when it has the same file name.
 */
function roomLibrary(walls, records) {
  const lib = new Map()
  for (const w of walls) {
    const d = w.online && records[w.unit_id]?.data
    if (!d) continue
    const entry = name => {
      if (!lib.has(name)) lib.set(name, { file: name, info: null, source: null, on: {} })
      return lib.get(name)
    }
    for (const f of d.files || []) {
      const e = entry(f.file)
      // Posters and streams come from a projector's own copy first, then a cached one.
      if (!e.info || (e.cachedSource && !f.cached)) { e.info = f; e.source = w.unit_id; e.cachedSource = !!f.cached }
      e.on[w.unit_id] = { stored: true, cached: !!f.cached, plays: (d.clips || []).some(c => c.file === f.file) }
    }
    for (const c of d.clips || []) {
      if (c.where !== 'stream') continue
      const e = entry(c.file)
      e.on[w.unit_id] = { ...(e.on[w.unit_id] || {}), plays: true, stream: true, noRoom: !!c.no_room }
    }
    for (const c of d.copies || []) {
      const e = entry(c.file)
      e.on[w.unit_id] = { ...(e.on[w.unit_id] || {}), copy: c }
    }
  }
  return lib
}

export function VideoPage({ cluster, unit, pick, toast, roomName, query }) {
  const walls = cluster?.walls || []
  const { records, refreshing, load, edits, scene } = useWallMedia(walls, 'video')
  const [editing, setEditing] = useState(null), [busy, setBusy] = useState(false), [search, setSearch] = useState(query?.get('file') || '')
  // The clip open in the editor (by file name) and the one being renamed.
  const [clipEdit, setClipEdit] = useState(null), [renaming, setRenaming] = useState(null), [deleting, setDeleting] = useState(null)
  useEffect(() => { setSearch(query?.get('file') || '') }, [query?.get('file')])
  // 18+ locked or unlocked: a clip in the editor may no longer be there to edit.
  useEffect(() => { const f = () => { setClipEdit(null); setRenaming(null); setDeleting(null) }; addEventListener('polyorama-adult', f); return () => removeEventListener('polyorama-adult', f) }, [])
  const lib = roomLibrary(walls, records)
  // The editor keeps its clip while the lists are asked again (a projector that answers late).
  const kept = useRef(null)
  const editClip = clipEdit ? (lib.get(clipEdit)?.info ? lib.get(clipEdit) : kept.current?.file === clipEdit ? kept.current : null) : null
  if (editClip) kept.current = editClip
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
    <div class="top"><div><div class="eyebrow">${roomName || 'Your room'} / Library</div><h1>Video walls</h1><p class="sub">Edit a clip once, then choose which projectors play it and where on their wall.</p></div><button class="btn small" disabled=${refreshing} onClick=${load}>${refreshing ? 'Refreshing…' : 'Refresh'}</button></div>
    <section class="videoroom"><div><span class=${'mediastatus ' + (running ? 'active' : '')}>${running ? 'Video scene active' : 'Ready when you are'}</span><h2>${roomName || 'Your room'}</h2><p>Each wall plays its own playlist. Pick a clip for any projector below: it streams from a projector that has it until a copy is cached.</p><div class="roomcounts"><b>${walls.length}</b> walls <span>·</span> <b>${playable.length}</b> with a playlist <span>·</span> <b>${ready.length}</b> checked</div></div>
      <div class="videoroomactions"><button class="btn primary" disabled=${busy || !playable.length} onClick=${() => play('play')}><${Icon} name="PLAY" size=${18}/> Play video in room</button>${running && html`<button class="btn" disabled=${busy} onClick=${() => play('stop')}>Stop room scene</button>`}<small class="muted">Playback controls affect the whole room.</small></div></section>
    ${playable.length < walls.length && !refreshing && html`<p class="medianotice">${walls.length - playable.length} wall(s) have an empty playlist or could not be checked. Review them before starting.</p>`}
    <${RoomClips} walls=${walls} records=${records} lib=${lib} edits=${edits} load=${load} toast=${toast} search=${search} onEdit=${setClipEdit} onDelete=${setDeleting}/>
    <h2 class="wallsheading">Projectors</h2>
    <p class="muted small wallssub">What each projector plays, and where on its wall.</p>
    <div class="mediatoolbar"><input type="search" aria-label="Find video across walls" placeholder="Find a video across all projectors…" value=${search} onInput=${e => setSearch(e.target.value)}/><span class="muted small">${search ? walls.filter(w => records[w.unit_id]?.data?.files?.some(f => f.file.toLowerCase().includes(search.toLowerCase()))).length + ' walls with matching videos' : 'Your room at a glance'}</span></div>
    <div class="wallvideogrid">${walls.map(w => {
      const r = records[w.unit_id], d = r?.data, clips = d?.clips || [], c = d?.current || clips[d?.index || 0]
      return html`<article class=${'wallvideo ' + (!w.online ? 'unavailable' : '')} key=${w.unit_id} style=${'--accent:' + accentVar(w.wall ?? 0)}>
        <header><div><span class="eyebrow wallnum"><i/>Wall ${(w.wall ?? 0) + 1}</span><h2>${w.name || 'Projector'}</h2></div><span class=${'mediastatus ' + (d?.running ? 'active' : '')}>${!w.online ? 'Offline' : r?.error ? 'Unavailable' : !d ? 'Checking…' : d.running ? 'Video active' : 'Video stopped'}</span></header>
        <div class="wallcapacity"><${Storage} storage=${r?.storage} data=${d}/></div>
        <div class="wallpreview">${c ? html`<img src=${mediaPoster(w.unit_id, c.file, Math.max(c.start || 0, posterAt(c)))} alt="" loading="lazy"/>` : html`<${Icon} name="FILM" size=${52}/>`}<div><span class="eyebrow">${c ? 'Starts with' : d ? 'No playlist yet' : 'Content unknown'}</span><h3>${c ? title(c) : d ? 'Build this wall’s playlist' : 'Connect to see this wall'}</h3>${c && html`<small>${vtime(c.start || 0)} – ${vtime(c.end > 0 ? c.end : c.duration)} · ${c.loop === 'off' ? 'Continues to next clip' : c.loop === 'freeze' ? 'Holds last frame' : 'Repeats clip'}</small>`}</div></div>
        <div class="wallvideobody">
          <div class="wallqueue"><b>Playlist <span class="muted">${d ? clips.length + ' clips' : 'unknown'}</span></b>${clips.length ? html`<ol>${clips.slice(0, 3).map((clip, i) => html`<li><span>${title(clip)}</span>${i === d.index && html`<small>Start</small>`}</li>`)}</ol>${clips.length > 3 && html`<details><summary>+${clips.length - 3} more clips</summary><ol start="4">${clips.slice(3).map(c => html`<li>${title(c)}</li>`)}</ol></details>`}` : html`<p class="muted small">${r?.error || (d ? 'Add a stored video or upload an MP4.' : 'Waiting for this projector.')}</p>`}</div>
          ${d && html`<details class="wallinventory" open=${!!search}><summary>Stored videos · ${(d.files || []).length}</summary><ul>${(d.files || []).filter(f => f.file.toLowerCase().includes(search.toLowerCase())).map(f => html`<li><span>${f.file}</span><small>${bytes(f.bytes)} · ${clips.some(c => c.file === f.file) ? 'In playlist' : 'Stored only'}</small></li>`)}</ul>${search && !(d.files || []).some(f => f.file.toLowerCase().includes(search.toLowerCase())) && html`<p class="muted small">No matching files on this wall.</p>`}</details>`}
          <button class="btn ${d ? 'primary' : ''}" disabled=${!d} onClick=${() => { pick(w.unit_id); setEditing(w.unit_id) }}>Manage ${w.name || 'wall'} →</button>
        </div></article>`
    })}</div>
    <p class="muted small">“Starts with” is the saved starting clip. The player may advance during playback; live frame position is not reported.</p>
    ${editing && html`<${Dialog} className="videomanager" title=${'Manage ' + wallLabel(walls.find(w => w.unit_id === editing) || {})} onClose=${() => { setEditing(null); load() }}><${VideoEditor} key=${editing} unit=${editing} toast=${toast} wall=${walls.find(w => w.unit_id === editing)} onChanged=${load} lib=${lib} onEditClip=${setClipEdit}/></${Dialog}>`}
    ${editClip && html`<${ClipEditor} key=${editClip.file} clip=${editClip} walls=${walls} records=${records} edits=${edits} scene=${scene} toast=${toast} load=${load}
      onClose=${() => { setClipEdit(null); load() }} onRename=${setRenaming}/>`}
    ${renaming && html`<${RenameClip} clip=${renaming} walls=${walls} records=${records} toast=${toast} onClose=${async (changed, name) => {
      const was = renaming.file
      setRenaming(null)
      if (!changed) return
      await load()
      // The editor follows the clip to its new name.
      if (clipEdit === was && name) setClipEdit(name)
    }}/>`}
    ${deleting && html`<${DeleteClip} clip=${deleting} walls=${walls} records=${records} toast=${toast} onClose=${async changed => { setDeleting(null); if (changed) await load() }}/>`}
  </div>`
}

export function VideoEditor({ unit, toast, onClose, wall, onChanged, lib, onEditClip }) {
  // [placing]: the clip whose position on this wall is open.
  const [data, setData] = useState(null), [storage, setStorage] = useState(null), [placing, setPlacing] = useState(null)
  const [busy, setBusy] = useState(false), [prog, setProg] = useState(-1), [search, setSearch] = useState(''), [error, setError] = useState(''), [fileSel, setFileSel] = useState(null)
  const [upR18, setUpR18] = useState(false), adult = useAdult()
  const request = useRef(0)
  const base = memberPath(unit, '/api/video')
  const load = async () => {
    const id = ++request.current
    try { const d = checked(await api(base)); if (id === request.current) { setData(d); setError('') } } catch (e) { if (id === request.current) setError(e.message) }
    try { const d = await api(memberPath(unit, '/api/telemetry')); if (id === request.current) setStorage(d?.storage) } catch (e) { if (id === request.current) setStorage(null) }
  }
  useEffect(() => {
    let live = true
    load()
    const f = () => { if (live) { setPlacing(null); setFileSel(null); setData(null); load() } }
    // A clip was edited (here or elsewhere in the room): this playlist shows it.
    const edited = () => { if (live) load() }
    addEventListener('polyorama-adult', f); addEventListener('polyorama-video', edited)
    return () => { live = false; request.current++; removeEventListener('polyorama-adult', f); removeEventListener('polyorama-video', edited) }
  }, [base])
  const keep = d => {
    checked(d)
    setData(d)
    if (placing && !(d.clips || []).some(c => c.file === placing)) setPlacing(null)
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
  const upload = async f => {
    if (!f) return
    if (!/\.mp4$/i.test(f.name)) { toast('Choose an MP4 video.', true); return }
    if (f.size > 512 * 1048576) { toast('Videos must be 512 MB or smaller.', true); return }
    if (storage?.free_mb != null && f.size > storage.free_mb * 1048576) { toast('There is not enough free space on this projector.', true); return }
    setBusy(true); setProg(0)
    const version = request.current
    try { const uploaded = await uploadTo(unit, wall?.addr, '/api/video/upload?' + q({ name: f.name, r18: upR18 && adult?.unlocked ? '1' : undefined }), f, setProg); if (version === request.current) keep(uploaded); toast(t('video_uploaded', f.name)); await load() }
    catch (e) { toast(e.message, true) }
    finally { setBusy(false); setProg(-1) }
  }
  if (!data) return html`<div class="empty-state"><p role="status">${error || 'Loading this projector…'}</p><button class="btn" onClick=${load}>Retry</button></div>`
  const clips = data.clips || [], files = data.files || []
  const poster = (file, at) => mediaPoster(unit, file, at)
  // The last copy in the room takes the clip's edit and its 18+ label with it.
  const lastCopy = file => !Object.entries(lib?.get(file)?.on || {}).some(([u, s]) => u !== unit && s.stored)
  const placed = c => { const p = c.placement || {}, moved = Math.abs(p.x || 0) > 0.005 || Math.abs(p.y || 0) > 0.005; return `${moved ? t('video_pos_moved') : t('video_pos_centred')} · ${Math.round((p.scale ?? 1) * 100)} %` }
  return html`<div class="videoed" style=${wall ? '--accent:' + accentVar(wall.wall ?? 0) : ''}>
    ${onClose && html`<button class="btn small" onClick=${onClose}>‹ Back</button>`}
    <p class="medianotice">${wall ? wallLabel(wall) : 'This projector'}: its playlist, and where each clip sits on its wall. Crop, trim and look belong to the clip, for every projector.</p>
    <${Storage} storage=${storage} data=${data}/>
    <div class="mediaheading"><div><h2>Playlist</h2><p class="muted small">Choose a starting clip. Position moves and sizes it on this wall.</p></div></div>
    ${clips.length ? html`<ol class="editqueue">${clips.map((c, i) => html`<li key=${c.file + ':' + i} class=${i === data.index ? 'starting' : ''}>
      <span class="queuenumber">${i + 1}</span><img src=${poster(c.file, posterAt(c))} alt=""/><div class="queueinfo"><b>${title(c)}<${R18} on=${c.r18}/></b><small>${vtime(c.start || 0)} – ${vtime(c.end > 0 ? c.end : c.duration)} · ${c.loop === 'off' ? 'Next clip' : c.loop === 'freeze' ? 'Hold frame' : 'Repeat'}${i === data.index ? ' · Starting clip' : ''}${c.where === 'stream' ? ' · Streams over Wi-Fi' : c.where === 'cached' ? ' · Cached copy' : ''} · ${placed(c)}</small></div>
      <div class="queueactions"><button class="btn small" disabled=${busy || i === data.index} onClick=${() => send({ action: 'select', index: i })}>Start here</button><button class="btn small" aria-expanded=${placing === c.file} disabled=${busy} onClick=${() => setPlacing(placing === c.file ? null : c.file)}>${t('video_pos_title')}</button><button class="btn small" disabled=${busy || !onEditClip} onClick=${() => onEditClip(c.file)}>${t('video_ed_edit_clip')}</button><button class="btn small" aria-label=${'Move ' + title(c) + ' up'} disabled=${busy || i === 0} onClick=${() => send({ action: 'move', from: i, to: i - 1 })}>↑</button><button class="btn small" aria-label=${'Move ' + title(c) + ' down'} disabled=${busy || i === clips.length - 1} onClick=${() => send({ action: 'move', from: i, to: i + 1 })}>↓</button><button class="btn small" disabled=${busy} onClick=${() => send({ action: 'remove', file: c.file })}>Remove</button>${c.where && c.where !== 'here' && html`<button class="btn small" title="Keep a copy on this projector that is never cleared for space" disabled=${busy} onClick=${() => send({ action: 'keep', file: c.file, from: c.from || undefined })}>Keep here</button>`}</div>
      ${placing === c.file && html`<${PlacementControl} key=${c.file} unit=${unit} clip=${c} poster=${poster(c.file, Math.max(c.start || 0, posterAt(c)))} toast=${toast} onSaved=${keep}/>`}</li>`)}</ol>` : html`<div class="empty-state"><h3>This wall is a blank canvas.</h3><p>Add a video below to give it a playlist.</p></div>`}
    ${clips.length > 1 && html`<div class="playlistoptions"><label><input type="checkbox" checked=${data.shuffle} disabled=${busy} onChange=${e => send({ action: 'edit', shuffle: e.target.checked ? 1 : 0 })}/> Shuffle order</label><label>Gap between clips (seconds) <input type="number" min="0" max="30" step="0.5" value=${data.gap || 0} disabled=${busy} onChange=${e => send({ action: 'edit', gap: +e.target.value })}/></label></div>`}
    <div class="mediaheading"><div><h2>Stored on this projector <span class="muted">${files.length}</span></h2><p class="muted small">Upload here, then add to this wall’s playlist.</p></div><label class="btn small primary">${prog >= 1 ? 'Saving on the projector…' : prog >= 0 ? 'Uploading ' + Math.round(prog * 100) + '%' : 'Upload MP4'}<input type="file" accept="video/mp4,.mp4" disabled=${busy} class="mediafileinput" aria-label="Upload MP4" onChange=${e => { upload(e.target.files?.[0]); e.target.value = '' }}/></label></div>
    ${prog >= 0 && html`<progress max="1" value=${prog} aria-label="Upload progress"/>`}
    <div class="mediatoolbar"><input type="search" aria-label="Search stored videos" placeholder="Search videos on this projector…" value=${search} onInput=${e => setSearch(e.target.value)}/><span class="muted small">MP4 · up to 512 MB per file</span>${adult?.unlocked && html`<label><input type="checkbox" checked=${upR18} onChange=${e => setUpR18(e.target.checked)}/> Upload as 18+</label>`}</div>
    <div class="storedvideos">${files.filter(f => f.file.toLowerCase().includes(search.toLowerCase())).map(f => {
      const queued = clips.some(c => c.file === f.file)
      return html`<article class="storedvideo"><button class="storedpreview" aria-label=${'Details for ' + f.file} onClick=${() => setFileSel(fileSel === f.file ? null : f.file)}><img src=${poster(f.file, posterAt(f))} alt="" loading="lazy"/><span>${vtime(f.duration)}</span></button><div><b>${f.file}<${R18} on=${f.r18}/></b><p class="muted small">${f.width} × ${f.height} · ${bytes(f.bytes)}${f.cached ? ' · cached copy' : ''}</p><button class="btn small" disabled=${busy || queued} onClick=${() => send({ action: 'add', file: f.file })}>${queued ? '✓ In playlist' : '+ Add to playlist'}</button>${fileSel === f.file && html`<div class="filedetails"><${R18Toggle} k=${'video:' + f.file} on=${f.r18} toast=${toast} after=${load}/><button class="btn small danger" disabled=${busy} onClick=${async () => { if (confirm(t('video_delete_confirm', f.file))) { await send({ action: 'delete', file: f.file, everywhere: lastCopy(f.file) ? 1 : undefined }); await load() } }}>Delete from projector</button></div>`}</div></article>`
    })}</div>
    ${!files.length && html`<p class="muted">No videos stored here yet. Upload an MP4 to get started.</p>`}${files.length > 0 && !files.some(f => f.file.toLowerCase().includes(search.toLowerCase())) && html`<p class="muted">No videos match your search.</p>`}
  </div>`
}

/**
 * Where a clip sits on this projector's wall: drag the picture, pull its corner (or the slider) to
 * size it. The wall follows while it is dragged (quiet saves, one at a time); the last one is kept.
 */
function PlacementControl({ unit, clip, poster, toast, onSaved }) {
  const of = c => ({ scale: c.placement?.scale ?? 1, x: c.placement?.x ?? 0, y: c.placement?.y ?? 0 })
  const [p, setP] = useState(() => of(clip))
  const pr = useRef(p), box = useRef(null), drag = useRef(null), live = useRef({ busy: false, want: null })
  useEffect(() => { if (!drag.current && !live.current.busy) { pr.current = of(clip); setP(pr.current) } }, [clip.placement?.scale, clip.placement?.x, clip.placement?.y])
  const pump = async () => {
    const s = live.current
    if (s.busy) return
    s.busy = true
    while (s.want) {
      const final = s.want === 'final'
      s.want = null
      try {
        const d = await post(memberPath(unit, '/api/video/clip?' + q({ file: clip.file, scale: n3(pr.current.scale), px: n3(pr.current.x), py: n3(pr.current.y), quiet: final ? undefined : 1 })))
        if (final) onSaved(d)
      } catch (e) { if (final) toast(e.message, true) }
    }
    s.busy = false
  }
  const set = (next, final) => {
    const n = { scale: Math.min(3, Math.max(0.2, next.scale)), x: Math.min(1, Math.max(-1, next.x)), y: Math.min(1, Math.max(-1, next.y)) }
    pr.current = n; setP(n)
    const s = live.current
    s.want = final || s.want === 'final' ? 'final' : 'quiet'
    pump()
  }
  const crop = clip.crop || { x0: 0, y0: 0, x1: 1, y1: 1 }
  const aspect = clip.width && clip.height ? ((crop.x1 - crop.x0) * clip.width) / ((crop.y1 - crop.y0) * clip.height) : 16 / 9
  const r = fitQuad(aspect, 16 / 9, p)
  const at = e => { const b = box.current.getBoundingClientRect(); return [(e.clientX - b.left) / b.width, (e.clientY - b.top) / b.height] }
  const down = (e, how) => {
    if (e.button != null && e.button > 0) return
    e.preventDefault(); e.stopPropagation()
    try { box.current.setPointerCapture(e.pointerId) } catch (x) { /* older webview */ }
    const c = [r.left + r.width / 2, r.top + r.height / 2], p0 = at(e)
    drag.current = { how, p0, from: { ...pr.current }, c, d0: Math.max(0.02, Math.hypot(p0[0] - c[0], (p0[1] - c[1]) * 9 / 16)) }
  }
  const move = e => {
    const d = drag.current
    if (!d) return
    const q0 = at(e)
    if (d.how === 'move') set({ ...d.from, x: d.from.x + (q0[0] - d.p0[0]) * 2, y: d.from.y - (q0[1] - d.p0[1]) * 2 })
    else set({ ...d.from, scale: d.from.scale * Math.hypot(q0[0] - d.c[0], (q0[1] - d.c[1]) * 9 / 16) / d.d0 })
  }
  const up = () => { if (drag.current) { drag.current = null; set(pr.current, true) } }
  const key = e => {
    const by = { ArrowLeft: [-0.02, 0], ArrowRight: [0.02, 0], ArrowUp: [0, 0.02], ArrowDown: [0, -0.02] }[e.key]
    if (!by) return
    e.preventDefault()
    set({ ...pr.current, x: pr.current.x + by[0], y: pr.current.y + by[1] }, true)
  }
  const home = Math.abs(p.x) < 0.005 && Math.abs(p.y) < 0.005
  return html`<div class="placement">
    <div class="placewall" ref=${box} onPointerMove=${move} onPointerUp=${up} onPointerCancel=${up}>
      <div class="placeclip" tabindex="0" role="group" aria-label=${t('video_pos_title')} onKeyDown=${key} onPointerDown=${e => down(e, 'move')}
        style=${`left:${r.left * 100}%;top:${r.top * 100}%;width:${r.width * 100}%;height:${r.height * 100}%;background-image:url(${poster})`}>
        <i onPointerDown=${e => down(e, 'scale')}/></div>
    </div>
    <div class="placeside">
      <label class="vedslider"><span>${t('video_scale')}<b>${Math.round(p.scale * 100)} %</b></span>
        <input type="range" min="0.2" max="3" step="0.01" value=${p.scale} aria-label=${t('video_scale')}
          onInput=${e => set({ ...pr.current, scale: +e.target.value })} onChange=${e => set({ ...pr.current, scale: +e.target.value }, true)}/></label>
      <div class="row"><button class="btn small" disabled=${home} onClick=${() => set({ ...pr.current, x: 0, y: 0 }, true)}>${t('video_pos_centre')}</button>
        <button class="btn small" disabled=${home && Math.abs(p.scale - 1) < 0.005} onClick=${() => set({ scale: 1, x: 0, y: 0 }, true)}>${t('video_reset')}</button></div>
      <p class="muted small">${t('video_pos_hint')}</p>
    </div>
  </div>`
}

/**
 * Every clip stored anywhere in the room, once, with a switch per projector (room video library).
 * A clip is the same clip on every projector when it has the same file name. Filled = in that
 * projector's playlist; outline = stored there only; dashed = not there. Tapping a dashed one plays
 * the clip there at once, streamed over Wi-Fi from a projector that has it; that projector caches
 * a copy in the background while it has room (the cache gives way whenever space is needed).
 */
function RoomClips({ walls, records, lib, edits, load, toast, search, onEdit, onDelete }) {
  const [busy, setBusy] = useState('')
  const live = walls.filter(w => w.online && records[w.unit_id]?.data)
  const copying = live.some(w => (records[w.unit_id].data.copies || []).some(c => !c.error))
  useEffect(() => {
    if (!copying) return
    const tick = setInterval(() => { if (!document.hidden) load() }, 2000)
    return () => clearInterval(tick)
  }, [copying, load])
  const needle = (search || '').toLowerCase()
  const clips = [...lib.values()].filter(c => c.info && c.file.toLowerCase().includes(needle)).sort((a, b) => a.file.localeCompare(b.file))
  const act = async (key, w, params) => {
    setBusy(key)
    try {
      const d = checked(await post(memberPath(w.unit_id, '/api/video?' + q(params))))
      // A picked clip plays at once: start the room's video scene when it isn't on yet.
      if (params.action === 'solo' && d && !d.running) checked(await post(memberPath(w.unit_id, '/api/video?' + q({ action: 'play' }))))
      await load()
    }
    catch (e) { toast(e.message, true) }
    finally { setBusy('') }
  }
  const toggle = (clip, w) => {
    const s = clip.on[w.unit_id] || {}, key = clip.file + '@' + w.unit_id
    if (s.copy?.keep && !s.copy.error) return
    if (s.plays) return act(key, w, { action: 'remove', file: clip.file })
    // A projector plays one clip from here: the new one replaces whatever it played.
    if (s.stored) return act(key, w, { action: 'solo', file: clip.file })
    const from = holder(clip)
    if (!from) { toast('No online projector has this clip to stream from.', true); return }
    return act(key, w, { action: 'solo', from: from.unit_id, file: clip.file })
  }
  const holder = clip => walls.find(x => x.online && clip.on[x.unit_id]?.stored && !clip.on[x.unit_id]?.cached) || walls.find(x => x.online && clip.on[x.unit_id]?.stored)
  const pct = c => c.total > 0 ? Math.floor(c.done * 100 / c.total) + '%' : bytes(c.done)
  // [class, what it means, short badge]
  const state = (clip, w) => {
    const s = clip.on[w.unit_id] || {}
    if (!w.online || !records[w.unit_id]?.data) return ['off', 'offline', '']
    if (s.copy?.keep && s.copy.error) return ['failed', 'copy failed: ' + s.copy.error, '!']
    if (s.copy?.keep) return ['copying', 'copying ' + pct(s.copy), pct(s.copy)]
    const out = ' · tap to take it out of the playlist'
    if (s.plays && s.stream) return s.copy && !s.copy.error ? ['plays', 'streams over Wi-Fi, caching ' + pct(s.copy) + out, pct(s.copy)]
      : ['plays', 'streams over Wi-Fi' + (s.noRoom ? ' (no room to cache it)' : s.copy?.error ? ' (caching failed: ' + s.copy.error + ')' : '') + out, 'Wi-Fi']
    if (s.plays) return ['plays', (s.cached ? 'plays from its cached copy' : 'plays from its own copy') + out, s.cached ? 'cached' : '']
    if (s.stored) return ['stored', (s.cached ? 'cached copy, not playing (may be cleared for space)' : 'stored, not playing') + ' · tap to add to the playlist', s.cached ? 'cached' : '']
    return ['missing', 'not on this projector · tap to stream it here', '']
  }
  return html`<section class="roomclips">
    <div class="mediaheading"><div><h2>Clips in this room <span class="muted">${clips.length}</span></h2>
      <p class="muted small">Edit a clip once; it looks the same on every projector. Then pick which projectors play it: one without the file streams it from one that has it, and keeps a cached copy while it has room.</p></div></div>
    <p class="cliplegend muted small"><span class="pchip plays"><b>1</b></span> plays there <span class="pchip stored"><b>1</b></span> stored, not playing <span class="pchip missing"><b>1</b></span> not there (tap to stream it)<br/><i>Wi-Fi</i> streams from another projector · <i>cached</i> a local copy, cleared first when space is needed</p>
    ${!clips.length ? html`<p class="muted">${live.length ? (needle ? 'No clips match your search.' : 'No clips in this room yet. Upload one from a projector’s Manage page.') : 'Checking projectors…'}</p>`
      : html`<div class="roomcliplist">${clips.map(c => html`<article class="roomclip" key=${c.file}>
        <img src=${mediaPoster(c.source, c.file, posterAt(c.info), c.info.bytes)} alt="" loading="lazy"/>
        <div class="roomclipinfo"><b>${c.file}<${R18} on=${c.info.r18}/></b><small class="muted">${vtime(c.info.duration)} · ${c.info.width} × ${c.info.height} · ${bytes(c.info.bytes)}${editLine(edits?.[c.file], c.info.duration)}</small>
          <div class="pchips" role="group" aria-label=${'Projectors for ' + c.file}>${walls.map(w => {
            const [cls, what, badge] = state(c, w)
            return html`<button class=${'pchip ' + cls} style=${'--c:' + accentVar(w.wall ?? 0)} key=${w.unit_id}
              disabled=${cls === 'off' || cls === 'copying' || !!busy} aria-pressed=${cls === 'plays'}
              title=${wallLabel(w) + ': ' + what} aria-label=${wallLabel(w) + ': ' + what} onClick=${() => toggle(c, w)}>
              <b>${(w.wall ?? 0) + 1}</b><span>${w.name || 'Projector'}</span>${badge && html`<small>${badge}</small>`}</button>`
          })}</div></div>
        <button class="btn small roomclipedit" disabled=${!!busy || !holder(c)} title=${holder(c) ? '' : t('video_ed_no_holder')} onClick=${() => onEdit(c.file)}>${t('video_ed_edit')}</button>
        <button class="btn small roomclipdelete" disabled=${!!busy} aria-label=${t('video_del_label', c.file)} title=${t('video_del_label', c.file)} onClick=${() => onDelete(c)}><${Trash}/></button>
      </article>`)}</div>`}
  </section>`
}

const Trash = () => html`<svg viewBox="0 0 24 24" width="18" height="18" aria-hidden="true" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
  <path d="M4 7h16M9.5 7V4.8h5V7M6.5 7l.9 12.2h9.2L17.5 7M10 10.5v5.5M14 10.5v5.5"/></svg>`

/**
 * Deletes a clip from the room: its file on every projector that has it, and its place in every
 * playlist. When every projector is on, its edit and its 18+ label go with it.
 */
function DeleteClip({ clip, walls, records, toast, onClose }) {
  const [busy, setBusy] = useState(false)
  const live = w => w.online && records[w.unit_id]?.data
  const holders = walls.filter(w => live(w) && clip.on[w.unit_id]?.stored)
  const streamers = walls.filter(w => live(w) && clip.on[w.unit_id]?.plays && !clip.on[w.unit_id]?.stored)
  const playing = walls.filter(w => live(w) && clip.on[w.unit_id]?.plays)
  const offline = walls.filter(w => !live(w))
  const freed = holders.length * (clip.info?.bytes || 0)
  const go = async () => {
    setBusy(true)
    const failed = []
    // The clip's edit and 18+ label go only when no projector can still be holding the file.
    const everywhere = offline.length ? undefined : 1
    for (const w of [...streamers, ...holders]) {
      const stored = clip.on[w.unit_id]?.stored
      try { checked(await post(memberPath(w.unit_id, '/api/video?' + q(stored ? { action: 'delete', file: clip.file, everywhere } : { action: 'remove', file: clip.file })))) }
      catch (err) { failed.push(wallLabel(w) + ': ' + err.message) }
    }
    setBusy(false)
    if (failed.length) toast(t('video_del_partly', failed.join('; ')), true)
    else toast(t('video_del_done', clip.file))
    onClose(true)
  }
  return html`<${Dialog} title=${t('video_del_title')} onClose=${() => onClose(false)}>
    <p class="delname">${clip.file}</p>
    <p>${t('video_del_text', holders.length, bytes(freed))}${playing.length ? ' ' + t('video_del_playing', playing.length) : ''}</p>
    ${offline.length > 0 && html`<p class="medianotice" role="alert">${t('video_del_offline', offline.map(wallLabel).join(', '))}</p>`}
    <p class="muted small">${t('video_del_forever')}</p>
    <div class="row end"><button type="button" class="btn" disabled=${busy} onClick=${() => onClose(false)}>${t('video_ed_cancel')}</button>
      <button class="btn danger delgo" disabled=${busy} onClick=${go}>${busy ? t('video_del_busy') : t('video_del_go')}</button></div>
  </${Dialog}>`
}

/** Renames a clip on every projector that stores it, so it stays one clip across the room. */
function RenameClip({ clip, walls, records, toast, onClose }) {
  const [name, setName] = useState(clip.file.replace(/\.mp4$/i, '')), [busy, setBusy] = useState(false)
  const holders = walls.filter(w => clip.on[w.unit_id]?.stored)
  const streamers = walls.filter(w => clip.on[w.unit_id]?.stream && !clip.on[w.unit_id]?.stored)
  const offline = walls.filter(w => !(w.online && records[w.unit_id]?.data))
  const target = name.trim().replace(/\.mp4$/i, '') + '.mp4'
  const clash = target !== clip.file && walls.some(w => (records[w.unit_id]?.data?.files || []).some(f => f.file === target))
  const bad = !name.trim() ? 'Type a name.' : /[\\/]/.test(name) || name.trim().startsWith('.') ? 'Use a plain name, without / or \\.' : target.length > 96 ? 'That name is too long.' : clash ? 'Another clip already has this name.' : ''
  const save = async e => {
    e?.preventDefault()
    if (bad || target === clip.file) { if (!bad) onClose(false); return }
    setBusy(true)
    const failed = []
    for (const w of [...holders, ...streamers]) {
      try { checked(await post(memberPath(w.unit_id, '/api/video?' + q({ action: 'rename', file: clip.file, to: target })))) }
      catch (err) { failed.push(wallLabel(w) + ': ' + err.message) }
    }
    setBusy(false)
    if (failed.length) toast('Not renamed on ' + failed.join('; '), true)
    else toast('Renamed to ' + target)
    onClose(true, target)
  }
  return html`<${Dialog} title=${'Rename ' + clip.file} onClose=${() => onClose(false)}>
    <form onSubmit=${save}>
      <label class="f">New name<span class="renamefield"><input value=${name} maxlength="92" autofocus onInput=${e => setName(e.target.value)}/><span class="muted">.mp4</span></span></label>
      ${bad && name !== clip.file.replace(/\.mp4$/i, '') && html`<p class="medianotice" role="alert">${bad}</p>`}
      <p class="muted small">Renames the file on ${holders.length === 1 ? '1 projector' : holders.length + ' projectors'}; playlists and edits keep working.${offline.length ? ' Offline projectors keep the old name until you rename it again.' : ''}</p>
      <div class="row end"><button type="button" class="btn" onClick=${() => onClose(false)}>Cancel</button><button class="btn primary" disabled=${busy || !!bad}>${busy ? 'Renaming…' : 'Rename'}</button></div>
    </form>
  </${Dialog}>`
}
