import { html, useState, useEffect, useCallback } from '../../vendor/preact-htm.js'
import { api, on, post, q, summarize } from '../core/api.js'
import { Sec } from '../core/controls.js'
import { LANG, has, t } from '../core/i18n.js'
import { Face } from '../library/photos.js'

// ---- Constellation (plan life-journey v4, 3.1) --------------------------------------------------------

export const JR_NEEDS = ['listener', 'app', 'immich']
export const mmss = ms => ms == null ? '-' : `${Math.floor(ms / 60000)}:${String(Math.floor(ms / 1000) % 60).padStart(2, '0')}`

/** What the middle wall still needs (2.3): one line each, with a Fix button where Android has a screen. */
export function JourneyReady({ r, hero, toast }) {
  if (!r) return null
  const fix = async what => {
    try { await post(on(hero, '/api/journey/fix?' + q({ what }))); toast(t('jr_fix_opened')) } catch (e) { toast(e.message, true) }
  }
  const rows = [
    !r.silent && !r.listener && ['listener', t('jr_need_listener'), true],
    !r.silent && r.link_ok !== false && !r.app && ['app', t('jr_need_app'), false],
    !r.immich && ['immich', t('jr_need_immich'), false],
    !r.silent && !r.loudness && ['loudness', t('jr_opt_loudness'), true],
  ].filter(Boolean)
  if (!rows.length) return html`<div class="row"><span class="pill on">${t('jr_ready_ok')}</span>
    ${r.player && html`<span class="muted" style="font-size:13px">${t('jr_player', r.player)}</span>`}</div>`
  return html`<div class="card wide" style="border-color:var(--warn,#c90)">
    <div class="title" style="font-size:16px">${t('jr_ready_title')}</div>
    ${rows.map(([k, text, canFix]) => html`<div class="row" style="justify-content:space-between;margin-top:8px">
      <span class=${JR_NEEDS.includes(k) ? '' : 'muted'}>${text}</span>
      ${canFix && html`<button class="btn small" onClick=${() => fix(k)}>${t('jr_fix')}</button>`}</div>`)}
    <div class="muted" style="font-size:12px;margin-top:8px">${t('jr_fix_hint')}</div>
  </div>`
}

export function Journey({ toast }) {
  const [ov, setOv] = useState(null)
  const [people, setPeople] = useState(null)
  const [sel, setSel] = useState([])
  const [link, setLink] = useState('')
  // Minutes of a silent story, used when no link is given (no link = no song).
  const [mins, setMins] = useState(3)
  const [find, setFind] = useState('')
  const [ready, setReady] = useState(null)
  const [busy, setBusy] = useState(false)
  const hero = ov?.hero_unit || ''
  const load = useCallback(async () => {
    const o = await api('/api/journey').catch(e => { toast(e.message, true); return null })
    setOv(o)
    return o
  }, [])
  useEffect(() => {
    load()
    api('/api/immich/people').then(r => setPeople((r?.people || []).filter(p => p.name).sort((a, b) => a.name.localeCompare(b.name)))).catch(() => setPeople([]))
    const i = setInterval(() => { if (!document.hidden) load() }, 3000)
    return () => clearInterval(i)
  }, [])
  // The middle wall answers for the song (its music app, its media access).
  const quiet = link.trim() ? 0 : mins
  useEffect(() => {
    if (!ov) return
    const song = quiet ? 'quiet:' + quiet * 60 : link.trim()
    const h = setTimeout(() => api(on(hero, '/api/journey/ready?' + q({ song }))).then(setReady).catch(() => setReady(ov.ready)), 400)
    return () => clearTimeout(h)
  }, [hero, link, quiet, !!ov])
  const toggle = id => setSel(s => s.includes(id) ? s.filter(x => x !== id) : s.length >= 10 ? s : [...s, id])
  const shown = (people || []).filter(p => !find || p.name.toLowerCase().includes(find.toLowerCase()))
  const byId = id => (people || []).find(p => p.id === id) || { id, name: '?' }
  const run = ov?.run
  const okToPlay = ready ? ready.ok : true
  const play = async body => {
    setBusy(true)
    try {
      const r = await post('/api/journey/play', body)
      if (r?.error) throw new Error(r.error)
      toast(t('jr_starting')); setSel([]); setLink(''); load()
    } catch (e) { toast(e.message, true) } finally { setBusy(false) }
  }
  const forget = async s => {
    if (!confirm(t('jr_forget_confirm'))) return
    try { setOv(await post('/api/journey/forget', { id: s.id })) } catch (e) { toast(e.message, true) }
  }
  const pause = async () => { try { await post('/api/journey/pause'); load() } catch (e) { toast(e.message, true) } }
  const stop = async () => {
    const r = await post('/api/actions/run?' + q({ id: 'show_ambient', target: 'all' })).catch(e => ({ ok: false, error: e.message }))
    toast(summarize(r), !r?.ok); load()
  }
  const linkBad = !quiet && !!link.trim() && ready?.link_ok === false
  return html`
    <div class="top"><h1>${t('scene_constellation')}</h1></div>
    <p class="muted">${t('jr_hint')}</p>

    ${run && html`<div class="card wide">
      <div class="row" style="justify-content:space-between">
        <div><div class="title" style="font-size:18px">${run.title || t('jr_now')}</div>
          <div class="muted" style="font-size:13px">${[
            run.problem ? null : `${mmss(run.pos_ms)} / ${mmss(run.song_ms)}`,
            run.photos != null ? t('jr_photos', run.photos) : null,
            run.paused ? t('journey_msg_paused') : null, run.ended ? t('jr_ended') : null,
          ].filter(Boolean).join(' · ')}</div>
          ${run.problem && html`<div class="pill alert" style="margin-top:6px;white-space:pre-line">${has('journey_msg_' + run.problem) ? t('journey_msg_' + run.problem) : run.problem}</div>`}
        </div>
        <div class="row">
          ${!run.problem && !run.ended && html`<button class="btn small" onClick=${pause}>${run.paused ? t('jr_resume') : t('jr_pause')}</button>`}
          <button class="btn small danger" onClick=${stop}>${t('jr_stop')}</button></div>
      </div></div>`}

    <${Sec} icon="SPARK" title=${t('jr_new')} sub=${t('jr_new_hint')} />
    <div class="grid setgrid">
      <${JourneyReady} r=${ready} hero=${hero} toast=${toast} />
      <div class="card wide">
        <label class="f">${t('jr_song')}
          <input class="txt" type="url" inputmode="url" autocomplete="off" spellcheck="false" maxlength="500" value=${link}
            placeholder="https://music.youtube.com/watch?v=..." onInput=${e => setLink(e.target.value)} /></label>
        <div class="muted" style="font-size:12px;margin-top:6px">${t('jr_song_hint')}</div>
        ${quiet ? html`<label class="f" style="margin-top:10px">${t('jr_length')}
          <select class="txt" value=${mins} onChange=${e => setMins(+e.target.value)}>
            ${[1, 2, 3, 4, 5, 7, 10].map(m => html`<option value=${m}>${t('jr_minutes', m)}</option>`)}</select></label>
          <div class="muted" style="font-size:12px;margin-top:6px">${t('jr_no_song_hint')}</div>` : ''}
        ${linkBad && html`<div class="pill alert" style="margin-top:6px">${t('jr_bad_link')}</div>`}
        <div class="muted" style="font-size:13px;margin-top:14px">${t('jr_people_hint')} (${sel.length}/10)</div>
        ${sel.length > 0 && html`<div class="faces" style="margin:8px 0">${sel.map(byId).map(p => html`<${Face} key=${p.id} p=${p} on=${true} small=${true} onClick=${() => toggle(p.id)} />`)}</div>`}
        ${people == null ? html`<p class="muted">...</p>` : people.length === 0 ? html`<p class="muted">${t('photos_not_ready')}</p>` : html`
          <input class="txt" placeholder=${t('photos_search')} value=${find} onInput=${e => setFind(e.target.value)} style="margin:8px 0;max-width:320px" />
          <div class="faces">${shown.map(p => html`<${Face} key=${p.id} p=${p} on=${sel.includes(p.id)} onClick=${() => toggle(p.id)} />`)}</div>`}
        <div class="row end" style="margin-top:14px">
          <span class="muted" style="font-size:12px;flex:1">${quiet ? '' : t('jr_premium')}</span>
          <button class="btn primary" disabled=${busy || !sel.length || linkBad || !okToPlay}
            onClick=${() => play(quiet ? { people: sel.join(','), quiet: quiet * 60 } : { people: sel.join(','), song: link.trim() })}>${t('jr_play')}</button></div>
      </div>
    </div>

    <${Sec} icon="FRAME" title=${t('jr_stories')} sub=${t('jr_stories_hint')} />
    ${!(ov?.stories || []).length ? html`<p class="muted">${t('jr_stories_none')}</p>` : html`<div class="grid setgrid">
      ${ov.stories.map(s => html`<div class="card coll" key=${s.id}>
        <div class="title" style="font-size:16px">${s.title || (s.song.startsWith('quiet:') ? t('jr_no_song') : s.song)}</div>
        <div class="muted" style="font-size:13px">${[s.song_ms ? mmss(s.song_ms) : null, s.loudness ? t('jr_learned') : null,
          s.played_ms ? new Date(s.played_ms).toLocaleDateString(LANG) : null].filter(Boolean).join(' · ')}</div>
        <div class="faces" style="margin:10px 0">${s.people.map(byId).map(p => html`<${Face} key=${p.id} p=${p} small=${true} />`)}</div>
        <div class="row"><button class="btn small primary" disabled=${busy || (ready && !((ready.listener || s.song.startsWith('quiet:')) && ready.immich))} onClick=${() => play({ id: s.id })}>${t('jr_replay')}</button>
          <button class="btn small" onClick=${() => {
            const qs = s.song.startsWith('quiet:') ? Math.round(+s.song.slice(6) / 60) || 3 : 0
            setSel(s.people); if (qs) setMins(qs); setLink(qs ? '' : (s.link || '')); scrollTo(0, 0) }}>${t('web_edit')}</button>
          <button class="btn small danger" onClick=${() => forget(s)}>${t('jr_forget')}</button></div>
      </div>`)}</div>`}`
}
