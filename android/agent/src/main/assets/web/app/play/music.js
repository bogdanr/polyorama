import { html, useState, useEffect } from '../../vendor/preact-htm.js'
import { api, post, q } from '../core/api.js'
import { drafts, isOffline } from '../core/offline.js'
import { t } from '../core/i18n.js'
import { Seg } from '../core/ui.js'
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

export function Music({ toast }) {
  const [m0, setM] = useState(null)
  const [sorting, setSorting] = useState(false)
  const [, redraw] = useState(0)
  useEffect(() => { const f = () => redraw(x => x + 1); addEventListener('polyorama-drafts', f); return () => removeEventListener('polyorama-drafts', f) }, [])
  const m = withDrafts(m0)
  const [group, setGroup] = useState(null)
  const [find, setFind] = useState('')
  const [busy, setBusy] = useState('')
  const load = () => api('/api/music').then(r => { setM(r); setGroup(g => g ?? r.group) }).catch(e => { if (!e.offline) toast(e.message, true) })
  useEffect(() => { load(); const id = setInterval(load, 5000); return () => clearInterval(id) }, [])
  if (!m) return html`<div class="top"><h1>${t('scene_music')}</h1></div><p class="muted">…</p>`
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
    <div class="top"><h1>${t('scene_music')}</h1>
      <span class=${'live' + (m.running ? ' on' : '')}><i />${m.running ? (cur ? cur.title : t('music_now')) : t('light_off')}</span></div>
    <p class="sub">${t('web_music_hint')}</p>
    <div class="card"><div class="form">
      <label class="f">${t('set_music_group')}
        <${Seg} value=${g} onChange=${setGroup} options=${m.groups.map(x => [x, t(MUSIC_GROUPS[x] || x)])} /></label>
      <label class="f">${t('set_music_change')}
        <${Seg} value=${m.change} onChange=${v => play(m.running ? m.current : undefined, { change: v })}
          options=${m.changes.map(x => [x, t('opt_' + x)])} /></label>
      <div class="row" style="gap:8px;flex-wrap:wrap">
        <input type="search" placeholder=${t('web_music_find')} value=${find} onInput=${e => setFind(e.target.value)} style="flex:1;min-width:160px" />
        <button class="btn" disabled=${!m.visuals.length} onClick=${() => step('prev')} title=${t('web_music_prev')}><${Chev} d=${CHEV.left} size=${18} /></button>
        <button class="btn" disabled=${!m.visuals.length} onClick=${() => step('next')} title=${t('web_music_next')}><${Chev} d=${CHEV.right} size=${18} /></button>
        <button class="btn" disabled=${!list.length} onClick=${() => play(list[Math.floor(Math.random() * list.length)].file)}>${t('web_music_random')}</button>
        ${m.running && html`<button class="btn" onClick=${stop}>${t('web_music_stop')}</button>`}
        <button class=${'btn' + (sorting ? ' primary' : '')} disabled=${!m.visuals.length} aria-pressed=${sorting} onClick=${() => setSorting(!sorting)}
          title=${t('web_music_sort_tip')}>${t('web_music_sort')}</button>
      </div>
    </div></div>
    ${!m.visuals.length ? html`<p class="muted">${t('web_music_none')}</p>`
      : !list.length ? html`<p class="muted">${g === 'favs' ? t('music_no_favs') : '–'}</p>`
      : html`<div class="mviz">${list.map(v => html`
        <button class=${'mv' + (v.file === m.current ? ' on' : '') + (busy === v.file ? ' busy' : '')} onClick=${() => !sorting && play(v.file)} title=${v.file}>
          ${v.thumb ? html`<img loading="lazy" src=${'/api/music/thumb?' + q({ file: v.file })} alt="" />`
            : html`<span class="ph" style=${`background:${MUSIC_MOOD_BG[v.mood] || 'var(--faint)'}`} />`}
          <span class="nm">${v.title}</span>
          ${sorting ? html`<select class="md" value=${v.mood} onClick=${e => e.stopPropagation()} onChange=${e => setMood(v, e.target.value)}>
              ${['calm', 'flow', 'energetic', 'dark', 'strobe'].map(x => html`<option value=${x}>${t(MUSIC_GROUPS[x])}</option>`)}</select>`
            : html`<span class="md">${t(MUSIC_GROUPS[v.mood] || v.mood)}</span>`}
          <span class=${'st' + (v.fav ? ' on' : '')} onClick=${e => fav(v, e)} title=${t('music_group_favs')}>★</span>
        </button>`)}</div>`}`
}
