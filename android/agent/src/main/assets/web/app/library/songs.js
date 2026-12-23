import { html, useState, useEffect, useRef } from '../../vendor/preact-htm.js'
import { api, post, q, session, contextPath, uploadFile } from '../core/api.js'
import { t } from '../core/i18n.js'
import { Dialog } from '../core/ui.js'

// ---- VMS-1's songs (pad layout plan VP3) ------------------------------------------------------------
//
// The songs as the pad's Songs mode lays them out: sixteen places from the top-left, sixteen more after PAD BANK. A
// place is a song in its family's colour (a copy keeps its parent's, so the variations of one song look alike), or
// empty. What a tap on the pad does is here too (play from the next bar, a copy, a new empty song, back to how it
// was loaded), and what the pad leaves to a screen: a name, the lock, a file to keep or to bring, the bin.
// GET /api/vms/songs, POST /api/vms/songs?do=… (any wall: the one that is heard does it).

const PLACES = 32
const colour = c => `var(--a${((c | 0) % 6 + 6) % 6})`
const ago = at => { const d = Math.floor((Date.now() - at) / 86400000); return d <= 0 ? t('vms_songs_today') : t('vms_songs_days', d) }

function Tile({ place, song, onClick }) {
  const state = song?.state
  return html`<button class=${'songtile' + (song ? ' full' : '') + (state === 'playing' ? ' playing' : '') + (state === 'queued' ? ' queued' : '')}
    style=${song ? `--c:${colour(song.colour)}` : ''} data-place=${place} onClick=${onClick}
    aria-label=${(place + 1) + ' · ' + (song ? song.name : t('vms_songs_empty'))}>
    <span class="songno">${place + 1}</span>
    ${song ? html`<b>${song.name}</b><span class="songmeta">${t('vms_songs_bpm', song.tempo)}${song.locked ? ' · ' + t('vms_songs_locked') : ''}</span>`
      : html`<span class="songmeta">${t('vms_songs_empty')}</span>`}
    ${state === 'playing' && html`<span class="songstate">${t('vms_songs_playing')}</span>`}
    ${state === 'queued' && html`<span class="songstate">${t('vms_songs_queued')}</span>`}
  </button>`
}

export function Songs({ toast }) {
  const [data, setData] = useState(null), [error, setError] = useState('')
  const [open, setOpen] = useState(null), [name, setName] = useState(''), [busy, setBusy] = useState(false)
  const file = useRef(null), into = useRef(null)
  const load = () => api('/api/vms/songs').then(d => { setData(d); setError('') }).catch(e => setError(e.message))
  useEffect(() => { load(); const id = setInterval(() => { if (!document.hidden) load() }, 2000); return () => clearInterval(id) }, [])
  useEffect(() => { if (data) requestAnimationFrame(() => dispatchEvent(new Event('polyorama-page-ready'))) }, [!!data])
  const at = place => data?.songs?.find(s => s.place === place)
  const act = async (args, done = 'web_done') => {
    setBusy(true)
    try { const r = await post('/api/vms/songs?' + q(args)); if (r?.error) throw new Error(r.error); toast(t(done)); setOpen(null); await load() }
    catch (e) { toast(e.message, true) } finally { setBusy(false) }
  }
  const start = async () => {
    setBusy(true)
    try { const r = await post('/api/catalog/start?' + q({ id: 'vms' })); if (r?.ok === false || r?.error) throw new Error(r.error || r.result); toast(t('web_done')); setTimeout(load, 1500) }
    catch (e) { toast(e.message, true) } finally { setBusy(false) }
  }
  const pick = place => { into.current = place; file.current?.click() }
  const bring = async e => {
    const f = e.target.files?.[0]; e.target.value = ''
    if (!f) return
    setBusy(true)
    try { await uploadFile(contextPath('/api/vms/songs?' + q({ do: 'import', to: into.current ?? undefined }), 'POST'), f); toast(t('web_done')); setOpen(null); await load() }
    catch (e2) { toast(e2.message, true) } finally { setBusy(false) }
  }
  const show = place => { setName(at(place)?.name || ''); setOpen(place) }
  const song = open != null ? at(open) : null
  const running = !!data?.running
  const grid = from => html`<div class="songgrid" role="list">${Array.from({ length: 16 }, (_, i) => from + i).map(p =>
    html`<${Tile} key=${p} place=${p} song=${at(p)} onClick=${() => show(p)} />`)}</div>`
  return html`<div class="songspage">
    <div class="top"><div><p class="eyebrow">VMS-1</p><h1>${t('pad_v_songs')}</h1><p class="sub">${t('vms_songs_sub')}</p></div>
      <div class="row">${running && html`<button class="btn" disabled=${busy} onClick=${() => act({ do: 'clear' })}>${t('vms_songs_zero')}</button>`}
        <button class="btn" disabled=${busy} onClick=${() => pick(null)}>${t('vms_songs_import')}</button></div></div>
    <input type="file" accept=".json,application/json" ref=${file} onChange=${bring} hidden />
    ${error ? html`<div class="empty-state" role="status"><p>${error}</p><button class="btn" onClick=${load}>${t('ux_retry')}</button></div>`
      : !data ? html`<div class="muted">${t('ux_loading')}</div>` : html`
      ${!running && html`<div class="card songsoff" role="status"><p>${t('vms_songs_off')}</p>
        <button class="btn primary" disabled=${busy} onClick=${start}>${t('vms_songs_start')}</button></div>`}
      <h2 class="helph">${t('vms_songs_first')}</h2>${grid(0)}
      <h2 class="helph">${t('vms_songs_second')}</h2>${grid(16)}
      ${data.bin?.length > 0 && html`<h2 class="helph">${t('vms_songs_bin_title')}</h2><p class="muted">${t('vms_songs_bin_hint')}</p>
        <ul class="songbin">${data.bin.map(b => html`<li key=${b.id}><i style=${`background:${colour(b.colour)}`} /><span>${b.name || '–'}</span>
          <span class="muted">${ago(b.at)}</span>
          <button class="btn small" disabled=${busy || data.songs.length >= PLACES} onClick=${() => act({ do: 'restore', id: b.id })}>${t('vms_songs_restore')}</button></li>`)}</ul>`}
      ${data.problems?.length > 0 && html`<p class="muted">${t('vms_songs_problems', data.problems.join(', '))}</p>`}`}
    ${open != null && song && html`<${Dialog} title=${(open + 1) + ' · ' + song.name} onClose=${() => setOpen(null)}>
      <p class="muted">${t('vms_songs_bpm', song.tempo)}${song.state === 'playing' ? ' · ' + t('vms_songs_playing') : song.state === 'queued' ? ' · ' + t('vms_songs_queued') : ''}</p>
      <div class="songactions">
        ${running && song.state !== 'playing' && html`<button class="btn primary" disabled=${busy} onClick=${() => act({ do: 'load', place: open })}>${t('vms_songs_load')}</button>`}
        ${running && song.state === 'playing' && html`<button class="btn" disabled=${busy} onClick=${() => act({ do: 'back' })}>${t('vms_songs_back')}</button>`}
        <button class="btn" disabled=${busy || data.songs.length >= PLACES} onClick=${() => act({ do: 'copy', place: open })}>${t('vms_songs_copy')}</button>
        <button class="btn" disabled=${busy} onClick=${() => act({ do: 'lock', place: open, on: song.locked ? 0 : 1 })}>${t(song.locked ? 'vms_songs_unlock' : 'vms_songs_lock')}</button>
        <a class="btn" href=${contextPath('/api/vms/songs/file?' + q({ id: song.id, token: session }))} download>${t('vms_songs_download')}</a>
        ${song.state !== 'playing' && html`<button class="btn danger" disabled=${busy} onClick=${() => act({ do: 'bin', place: open })}>${t('vms_songs_bin')}</button>`}
      </div>
      <form class="songname" onSubmit=${e => { e.preventDefault(); act({ do: 'rename', place: open, name }) }}>
        <label class="f">${t('vms_songs_name')}<input value=${name} maxlength="40" onInput=${e => setName(e.target.value)} /></label>
        <button class="btn" disabled=${busy || !name.trim() || name.trim() === song.name}>${t('web_save')}</button></form>
      ${song.locked && html`<p class="muted">${t('vms_songs_locked_hint')}</p>`}
    </${Dialog}>`}
    ${open != null && !song && html`<${Dialog} title=${(open + 1) + ' · ' + t('vms_songs_empty')} onClose=${() => setOpen(null)}>
      <div class="songactions">
        ${running && html`<button class="btn primary" disabled=${busy} onClick=${() => act({ do: 'new', to: open })}>${t('pad_v_song_new')}</button>`}
        ${running && data.place >= 0 && html`<button class="btn" disabled=${busy} onClick=${() => act({ do: 'copy', place: data.place, to: open })}>${t('vms_songs_copy_playing')}</button>`}
        <button class="btn" disabled=${busy} onClick=${() => pick(open)}>${t('vms_songs_import')}</button>
      </div>
      ${!running && html`<p class="muted">${t('vms_songs_off')}</p>`}
    </${Dialog}>`}
  </div>`
}
