import { html, useState, useEffect } from '../../vendor/preact-htm.js'
import { api, post, q, contextPath, session } from '../core/api.js'
import { drafts, isOffline } from '../core/offline.js'
import { t } from '../core/i18n.js'
import { Seg, Dialog } from '../core/ui.js'
import { CHEV, Chev } from '../now/remote.js'

// ---- Music visuals (plan kinect-instruments-v5 M1.3): the same picker as on the wall --------------
// GET /api/music lists this unit's visuals (every wall has the same set), POST /api/music/play shows
// one on every wall, /api/music/fav toggles the shared favourites. Thumbnails: /api/music/thumb.

export const MUSIC_GROUPS = { all: 'music_group_all', favs: 'music_group_favs', calm: 'music_group_calm', flow: 'music_group_flow', energetic: 'music_group_energetic', dark: 'music_group_dark', strobe: 'music_group_strobe' }
export const MUSIC_MOOD_BG = { calm: 'var(--a4)', flow: 'var(--a2)', energetic: 'var(--a0)', dark: '#111', strobe: 'var(--a1)' }

/** Favourites and moods changed while offline: shown as they will be once applied. */
function withDrafts(m) {
  const ds = drafts()
  if (!m || !ds.some(d => d.label === 'fav' || d.label === 'mood')) return m
  const fav = {}, mood = {}
  for (const d of ds) {
    const p = new URLSearchParams(d.path.split('?')[1] || '')
    if (d.label === 'fav') fav[p.get('file')] = p.get('on') === '1'
    if (d.label === 'mood') mood[p.get('file')] = p.get('mood')
  }
  return { ...m, visuals: m.visuals.map(v => ({ ...v, ...(v.file in fav ? { fav: fav[v.file] } : {}), ...(v.file in mood ? { mood: mood[v.file] } : {}) })) }
}

export function Music({ toast, query }) {
  const [options, setOptions] = useState(false)
  const [change, setChange] = useState(null)
  const [m0, setM] = useState(null)
  const [sorting, setSorting] = useState(false)
  const [, redraw] = useState(0)
  useEffect(() => { const f = () => redraw(x => x + 1); addEventListener('polyorama-drafts', f); return () => removeEventListener('polyorama-drafts', f) }, [])
  const m = withDrafts(m0)
  const [group, setGroup] = useState(null)
  const [find, setFind] = useState(query?.get('find') || '')
  const [busy, setBusy] = useState('')
  const load = () => document.hidden ? Promise.resolve() : api('/api/music').then(r => { setM(r); setGroup(g => g ?? r.group) }).catch(e => { if (!e.offline) toast(e.message, true) })
  useEffect(() => { load(); const id = setInterval(load, 5000); return () => clearInterval(id) }, [])
  if (!m) return html`<div class="top"><h1>${t('scene_music')}</h1><a class="btn" href="#/library/instruments">${t('instrument_library')} ↗</a></div><p class="muted">…</p>`
  const g = group || 'all'
  const needle = find.trim().toLowerCase()
  const list = m.visuals
    .filter(v => g === 'all' || (g === 'favs' ? v.fav : v.mood === g))
    .filter(v => !needle || v.title.toLowerCase().includes(needle))
    .sort((a, b) => a.title.localeCompare(b.title))
  const play = async (file, extra = {}) => {
    setBusy(file || 'x')
    try { await post('/api/music/play?' + q({ file, group: g, ...extra })); await load() }
    catch (e) { toast(e.message, true) } finally { setBusy('') }
  }
  const step = async dir => {
    setBusy('step')
    try { await post('/api/music/step?' + q({ dir })); await load() }
    catch (e) { toast(e.message, true) } finally { setBusy('') }
  }
  const fav = async (v, e) => {
    e.stopPropagation()
    try { await post('/api/music/fav?' + q({ file: v.file, on: v.fav ? 0 : 1 })); await load() }
    catch (err) { toast(err.message, true) }
  }
  // A visual's mood is in each wall's catalogue: all=1 has this wall pass it on to the others
  // (offline: a draft, sent the same way later).
  const setMood = async (v, mood) => {
    try { await post('/api/music/mood?' + q({ file: v.file, mood, all: 1 })); if (!isOffline()) await load() }
    catch (e) { toast(e.message, true) }
  }
  const stop = async () => { try { await post('/api/scene?stop=1'); await load() } catch (e) { toast(e.message, true) } }
  const cur = m.visuals.find(v => v.file === m.current)
  return html`
    <div class="top"><h1>${t('scene_music')}</h1><a class="btn" href="#/library/instruments">${t('instrument_library')} ↗</a>
      <span class=${'live' + (m.running ? ' on' : '')}><i />${m.running ? (cur ? cur.title : t('music_now')) : t('light_off')}</span></div>
    <p class="sub">${t('web_music_hint')}</p>
    <div class="librarytoolbar"><label class="searchfield"><span class="sr-only">${t('web_music_find')}</span>
      <input type="search" placeholder=${t('web_music_find')} value=${find} onInput=${e => setFind(e.target.value)} /></label>
      <span class="resultcount" aria-live="polite">${list.length}</span><button class="btn" onClick=${() => setOptions(true)}>${t('ux_playback_options')}</button></div>
    <div class="filterchips" aria-label=${t('ux_filters')}>${m.groups.map(x => html`<button class=${'filterchip' + (g === x ? ' on' : '')} aria-pressed=${g === x} onClick=${() => setGroup(x)}>${t(MUSIC_GROUPS[x] || x)}</button>`)}</div>
    <div class="row musictransport">
      ${m.running && html`<button class="btn" onClick=${() => step('prev')} aria-label=${t('web_music_prev')}><${Chev} d=${CHEV.left} size=${18} /></button>
        <button class="btn" onClick=${stop}>${t('ux_stop')}</button><button class="btn" onClick=${() => step('next')} aria-label=${t('web_music_next')}><${Chev} d=${CHEV.right} size=${18} /></button>`}
      <button class="btn" disabled=${!list.length || !!busy} onClick=${() => play(list[Math.floor(Math.random() * list.length)].file)}>${t('web_music_random')}</button>
      <button class=${'btn' + (sorting ? ' primary' : '')} aria-pressed=${sorting} onClick=${() => setSorting(!sorting)}>${t('ux_manage_moods')}</button>
    </div>
    ${options && html`<${Dialog} title=${t('ux_playback_options')} onClose=${() => setOptions(false)}>
      <label class="f">${t('set_music_change')}<${Seg} value=${change ?? m.change} onChange=${setChange} options=${m.changes.map(x => [x, t('opt_' + x)])} /></label>
      <p class="muted">${t('ux_preview_only')}</p><button class="btn primary" disabled=${!m.running} onClick=${async () => { await play(m.current, { change: change ?? m.change }); setOptions(false) }}>${t('ux_apply_live')}</button>
    </${Dialog}>`}
    ${!m.visuals.length ? html`<p class="muted">${t('web_music_none')}</p>`
      : !list.length ? html`<p class="muted">${g === 'favs' ? t('music_no_favs') : '–'}</p>`
      : html`<div class="mviz">${list.map(v => html`
        <article class=${'mv' + (v.file === m.current ? ' on' : '') + (busy === v.file ? ' busy' : '')}>
          <button class="visualplay" disabled=${!!busy || sorting} onClick=${() => play(v.file)} aria-label=${t('ux_play') + ' · ' + v.title}>
            ${v.thumb ? html`<img loading="lazy" src=${contextPath('/api/music/thumb?' + q({ file: v.file, token: session }))} alt="" />`
              : html`<span class="ph" style=${`background:${MUSIC_MOOD_BG[v.mood] || 'var(--faint)'}`} />`}
            <span class="nm">${v.title}</span></button>
          <div class="visualfooter">${sorting ? html`<select aria-label=${t('ux_manage_moods') + ' · ' + v.title} value=${v.mood} onChange=${e => setMood(v, e.target.value)}>
              ${['calm', 'flow', 'energetic', 'dark', 'strobe'].map(x => html`<option value=${x}>${t(MUSIC_GROUPS[x])}</option>`)}</select>`
            : html`<span>${t(MUSIC_GROUPS[v.mood] || v.mood)}</span>`}
            <button class=${'favorite' + (v.fav ? ' on' : '')} aria-label=${t('music_group_favs') + ' · ' + v.title} aria-pressed=${!!v.fav} onClick=${e => fav(v, e)}>★</button></div>
        </article>`)}</div>`}`
}
