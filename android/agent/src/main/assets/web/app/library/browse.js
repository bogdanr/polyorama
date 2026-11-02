import { html, useState, useEffect, useRef } from '../../vendor/preact-htm.js'
import { api, post, q, session, contextPath, apiContext } from '../core/api.js'
import { t, has } from '../core/i18n.js'
import { Icon, Dialog, ProjectorPicker } from '../core/ui.js'
import { readView, saveView } from '../core/context.js'
import { optLabel } from '../play/show.js'
import { optShown } from './art.js'
import { useAdult, R18, R18Toggle } from '../core/adult.js'

export const CATEGORIES = [
  ['scenes', 'SPARK', 'ux_scenes'], ['music', 'PULSE', 'scene_music'], ['instruments', 'WAVES', 'instrument_library'], ['video', 'FILM', 'card_video'],
  ['art', 'EASEL', 'art_title_page'], ['photos', 'FRAME', 'photos_title'], ['stories', 'SPARK', 'ux_stories'],
  ['games', 'PONG', 'web_games_title'], ['light', 'SUN', 'light_title'], ['shows', 'CLOCK', 'ux_shows'], ['apps', 'APP', 'ux_apps'],
]
const categoryLabel = i => ({ scene: 'ux_scenes', ambient: 'ux_scenes', game: 'web_games_title', app: 'ux_apps', art: 'art_title_page', photos: 'photos_title', visual: 'scene_music', video: 'card_video', story: 'ux_stories', show: 'ux_shows', instrument: 'instrument_library' }[i.kind] || 'ux_scenes')
const itemKind = i => ['pong', 'fight', 'paint'].includes(i.id) ? 'game' : i.kind
const playable = i => !['system', 'add_app'].includes(i.id) && ['scene', 'ambient', 'game', 'app', 'instrument'].includes(itemKind(i))
const itemPath = i => i.detailPath || (i.id === 'music' ? 'library/music' : i.id === 'gallery' ? 'library/photos'
  : i.id === 'constellation' ? 'library/stories' : i.kind === 'video' ? 'library/video' : null)

export function Library({ category, actions, roomId, roomName, unit, toast, query, presets, cluster, pick }) {
  const viewKey = `${roomId || 'local'}.library.${category || 'all'}`
  const [find, setFind] = useState(() => readView(viewKey, '').find || '')
  const [mood, setMood] = useState(() => readView(viewKey, {}).mood || 'all')
  const [catalog, setCatalog] = useState(null), [error, setError] = useState('')
  const [busy, setBusy] = useState(''), [extra, setExtra] = useState([])
  const version = useRef(0)
  const adult = useAdult()
  const load = async () => {
    const generation = ++version.current
    setError('')
    try {
      const cat = await api('/api/catalog')
      if (generation !== version.current) return
      setCatalog(cat)
      if (!category) {
        const [art, photos, music, video, stories] = await Promise.all(['/api/art', '/api/immich/collections', '/api/music', '/api/video', '/api/journey'].map(path => api(path).catch(() => null)))
        if (generation !== version.current) return
        const entries = []
        for (const c of art?.collections || []) entries.push({ id: 'art:' + c.id, kind: 'art', label: c.title, hint: t('art_count', c.items), icon: 'EASEL', thumb: c.thumb, r18: c.r18,
          playRequest: c.slot ? { path: '/api/actions/run?' + q({ id: 'scene.gallery', collection: c.slot, target: 'room:' + roomId }) } : null,
          detailPath: 'library/art?collection=' + encodeURIComponent(c.id) })
        for (const c of photos?.collections || []) entries.push({ id: 'photos:' + c.slot, kind: 'photos', label: c.name, hint: t('photos_title'), icon: 'FRAME', r18: c.r18,
          playRequest: { path: '/api/actions/run?' + q({ id: 'scene.gallery', collection: c.slot, target: 'room:' + roomId }) }, detailPath: 'library/photos?collection=' + encodeURIComponent(c.slot) })
        for (const v of music?.visuals || []) entries.push({ id: 'visual:' + v.file, kind: 'visual', label: v.title, hint: t('scene_music'), icon: 'PULSE', mood: v.mood,
          thumb: v.thumb ? contextPath('/api/music/thumb?' + q({ file: v.file, token: session })) : null,
          playRequest: { path: '/api/music/play?' + q({ file: v.file }) }, detailPath: 'library/music?find=' + encodeURIComponent(v.title) })
        for (const v of video?.files || []) entries.push({ id: 'video:' + v.file, kind: 'video', label: v.file, hint: t('card_video'), icon: 'FILM', r18: v.r18, detailPath: 'library/video?file=' + encodeURIComponent(v.file) })
        for (const s of stories?.stories || []) entries.push({ id: 'story:' + s.id, kind: 'story', label: s.title || s.name || s.id, hint: t('ux_stories'), icon: 'SPARK', r18: s.r18,
          playRequest: { path: '/api/journey/play', body: { id: s.id } }, detailPath: 'library/stories' })
        setExtra(entries)
      }
    } catch (e) { if (generation === version.current) setError(e.message) }
  }
  useEffect(() => { setCatalog(null); setExtra([]); load(); return () => { version.current++ } }, [roomId, unit, adult])
  useEffect(() => { saveView(viewKey, { find, mood }) }, [viewKey, find, mood])
  useEffect(() => { if (catalog) requestAnimationFrame(() => dispatchEvent(new Event('polyorama-page-ready'))) }, [catalog])
  const items = [...(catalog?.items || []).filter(playable), ...extra, ...(!category ? (presets?.presets || []).map(p => ({ id: 'show:' + p.id, label: p.name, hint: t('ux_shows'), kind: 'show', icon: 'CLOCK', playRequest: { path: '/api/presets/run?' + q({ id: p.id, target: 'room:' + roomId }) }, detailPath: 'library/shows' })) : [])].filter(i => adult?.unlocked || (!i.r18 && i.mood !== 'adult')).filter(i => !category || (category === 'scene' ? ['scene', 'ambient'].includes(itemKind(i)) : itemKind(i) === category))
  const needle = find.trim().toLocaleLowerCase()
  const list = items.filter(i => (mood === 'all' || i.mood === mood) && (!needle || `${i.label} ${i.hint || ''}`.toLocaleLowerCase().includes(needle)))
  const detail = items.find(i => i.id === query?.get('item'))
  const show = id => { const p = new URLSearchParams(location.hash.split('?')[1] || ''); id ? p.set('item', id) : p.delete('item'); location.hash = location.hash.split('?')[0] + (p.toString() ? '?' + p : '') }
  const run = async (item, params = {}) => {
    setBusy(item.id)
    try {
      if (item.playRequest) {
        const r = await post(item.playRequest.path, item.playRequest.body)
        if (r?.ok === false || r?.error) throw new Error(r.error || r.result)
        if (item.id === 'instrument') { location.href = '/instrument/?unit=' + encodeURIComponent(apiContext().unit || ''); return }
      toast(t('web_done')); dispatchEvent(new Event('polyorama-playback')); return
      }
      const path = itemPath(item)
      if (path) { location.hash = '#/' + path; return }
      const id = item.kind === 'app' ? 'app:' + (catalog.apps || []).find(a => a.slot === item.slot)?.package : item.id
      if (!id || id === 'app:undefined') throw new Error(t('ux_unavailable'))
      const r = await post('/api/catalog/start?' + q({ id, ...params }))
      if (r?.ok === false || r?.error) throw new Error(r.error || r.result)
      if (id === 'instrument') { location.href = '/instrument/?unit=' + encodeURIComponent(apiContext().unit || ''); return }
      toast(t('web_done')); dispatchEvent(new Event('polyorama-playback')); await load()
    } catch (e) { toast(e.message, true) } finally { setBusy('') }
  }
  const moods = (catalog?.moods || []).filter(m => m.items?.some(id => items.some(i => i.id === id)))
  return html`<div class="librarypage">
    <div class="top"><div><p class="eyebrow">${roomName || t('ux_library')}</p><h1>${t(category === 'app' ? 'ux_apps' : category ? 'ux_scenes' : 'ux_library')}</h1>
      <p class="sub">${t('ux_browse_hint')}</p></div><a class="btn" href="#/studio/workspace"><${Icon} name="APP" size=${18} />${t('ux_create')}</a></div>
    ${category === 'app' && html`<${ProjectorPicker} cluster=${cluster} unit=${unit} pick=${pick} />`}
    <label class="mobilecategories"><span class="sr-only">${t('ux_library')}</span><select value=${category === 'scene' ? 'scenes' : category === 'app' ? 'apps' : 'browse'} onChange=${e => { location.hash = '#/library/' + e.target.value }}>
      <option value="browse">${t('ux_all')}</option>${CATEGORIES.map(([id, icon, label]) => html`<option value=${id}>${t(label)}</option>`)}</select></label>
    ${!category && html`<div class="categorygrid">${CATEGORIES.map(([id, icon, label]) => html`<a class="categorylink" href=${'#/library/' + id}>
      <${Icon} name=${icon} size=${23} /><span>${t(label)}</span><span class="chevron">›</span></a>`)}</div>`}
    <div class="librarytoolbar">
      <label class="searchfield"><span class="sr-only">${t('ux_search')}</span><input type="search" placeholder=${t('ux_search')} value=${find} onInput=${e => setFind(e.target.value)} /></label>
      <span class="resultcount" aria-live="polite">${list.length}</span>
    </div>
    ${moods.length > 0 && html`<div class="filterchips" aria-label=${t('ux_filters')}>
      ${[{ id: 'all', label: t('ux_all') }, ...moods].map(m => html`<button class=${'filterchip' + (mood === m.id ? ' on' : '')} aria-pressed=${mood === m.id} onClick=${() => setMood(m.id)}>${m.label}</button>`)}
    </div>`}
    ${error ? html`<div class="empty-state" role="status"><p>${error}</p><button class="btn" onClick=${load}>${t('ux_retry')}</button></div>`
      : !catalog ? html`<div class="contentgrid" aria-label=${t('ux_loading')}>${[0, 1, 2, 3].map(() => html`<div class="contentcard skeleton" />`)}</div>`
      : !list.length ? html`<div class="empty-state"><${Icon} name="GRID" size=${40} /><h2>${t('ux_no_results')}</h2>
          ${needle && html`<button class="btn" onClick=${() => { setFind(''); setMood('all') }}>${t('ux_clear_search')}</button>`}</div>`
      : html`<div class="contentgrid">${list.map(i => html`<article class=${'contentcard' + (i.running ? ' running' : '')} key=${i.id}>
        <button class=${'contentopen art-' + i.id.replace(/[^a-z0-9-]/gi, '')} onClick=${() => show(i.id)} aria-label=${i.label + ' · ' + t('ux_details')}>
          <div class="contentvisual">${i.thumb && html`<img src=${i.thumb} loading="lazy" alt="" />`}<${Icon} name=${(i.icon || 'SPARK').toUpperCase()} size=${66} />${i.running && html`<span class="runningdot">${t('music_now')}</span>`}</div>
          <div class="contentcopy"><h2>${i.label}<${R18} on=${i.r18} /></h2><p>${i.hint || t('ux_preview_only')}</p></div>
        </button>
        <footer><span class="muted">${i.off ? i.reason || t('ux_unavailable') : t(categoryLabel(i))}</span>
          <button class="btn small primary playitem" disabled=${i.off || !!busy} onClick=${() => run(i)}>${t(itemPath(i) && !i.playRequest ? 'ux_options' : 'ux_play')}</button></footer>
      </article>`)}</div>`}
    ${detail && html`<${ItemDetails} key=${detail.id} item=${detail} actions=${actions} roomName=${roomName} toast=${toast}
      busy=${!!busy} run=${params => run(detail, params)} onClose=${() => show(null)} />`}
  </div>`
}

function ItemDetails({ item, actions, roomName, busy, run, onClose, toast }) {
  const a = actions?.actions?.find(a => a.id === 'scene.' + item.id)
  const [values, setValues] = useState(Object.fromEntries((item.settings || []).map(s => [s.key, s.value])))
  const [applying, setApplying] = useState(false)
  const apply = async () => {
    setApplying(true)
    try { const r = await post('/api/scene?' + q({ if_scene: item.id, ...values })); if (r?.error) throw new Error(r.error); toast(t('web_done')); dispatchEvent(new Event('polyorama-playback')) }
    catch (e) { toast(e.message, true) } finally { setApplying(false) }
  }
  return html`<${Dialog} title=${item.label} onClose=${onClose}>
    <div class=${'detailvisual art-' + item.id}><${Icon} name=${(item.icon || 'SPARK').toUpperCase()} size=${90} /></div>
    <p>${item.hint}</p><p class="destination">${t('ux_destination')}: <b>${roomName || t('ux_room')}</b>${item.placement === 'camera' ? ' · Kinect' : ''}</p>
    <p class="muted">${t('ux_preview_only')}</p>
    <div class="detailsettings">${(item.settings || []).map(s => {
      const p = a?.params?.find(p => p.key === s.key) || { ...s, labels: s.options.map(() => ''), label: 'set_' + item.id + '_' + s.key }
      const label = has(p.label) ? t(p.label) : s.key.replace(/_/g, ' ')
      return html`<label class="f">${label}<select value=${values[s.key]} onChange=${e => setValues({ ...values, [s.key]: e.target.value })}>
        ${s.options.filter(o => optShown(p, o)).map(o => html`<option value=${o}>${optLabel(p, o)}</option>`)}</select></label>`
    })}</div>
    ${item.kind === 'scene' && html`<${R18Toggle} k=${'scene:' + item.id} on=${item.r18} toast=${toast} />`}
    ${item.detailPath && html`<a class="btn" href=${'#/' + item.detailPath}>${t('ux_options')} ›</a>`}
    <div class="row end">${item.running && item.settings?.length > 0 && html`<button class="btn applyitem" disabled=${applying || busy} onClick=${apply}>${t('ux_apply_live')}</button>`}<button class="btn" onClick=${onClose}>${t('ux_close')}</button>
      <button class="btn primary" disabled=${item.off || busy} onClick=${() => run(values)}>${t(itemPath(item) && !item.playRequest ? 'ux_options' : 'ux_play')}</button></div>
  </${Dialog}>`
}
