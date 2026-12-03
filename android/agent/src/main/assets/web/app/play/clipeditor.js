import { html, useState, useEffect, useLayoutEffect, useRef, useMemo } from '../../vendor/preact-htm.js'
import { post, q, SELF } from '../core/api.js'
import { t } from '../core/i18n.js'
import { Dialog, Seg } from '../core/ui.js'
import { Switch, SaveMark } from '../core/controls.js'
import { R18Toggle } from '../core/adult.js'
import { memberPath, mediaPoster, bytes, wallLabel, checked } from './media.js'
import { NEUTRAL, PRESETS, lookName, effectiveLook, lookFilter, vignetteMap, vtimeFine } from './videolook.js'

// The clip editor (owner: 'like a modern video editor but very simple'). A clip is edited once,
// for every projector: what is saved here is the clip's shared edit (POST /api/video/edit), not a
// projector's playlist entry. The stage is a real player on the clip's own file, so the picture
// follows every change before it is saved; the timeline carries the in and out points.

const FULL = { x0: 0, y0: 0, x1: 1, y1: 1 }
const FRAME = 1 / 30
const MIN_LEN = 0.1
const TILES = 60, COLS = 10, ROWS = 6
const clamp = (v, a, b) => Math.min(b, Math.max(a, v))
const n3 = v => Math.round(v * 1000) / 1000
const fromServer = e => ({
  start: +e?.start || 0, end: +e?.end || 0, loop: e?.loop || 'freeze', audio: !!e?.audio,
  crop: { ...FULL, ...(e?.crop || {}) }, look: { ...NEUTRAL, ...(e?.look || {}) },
})
const allParams = d => ({
  start: n3(d.start), end: n3(d.end), loop: d.loop, audio: d.audio ? 1 : 0,
  x0: d.crop.x0, y0: d.crop.y0, x1: d.crop.x1, y1: d.crop.y1,
  desaturate: d.look.desaturate, contrast: d.look.contrast, brightness: d.look.brightness, gamma: d.look.gamma,
  tint: d.look.tint, threshold: d.look.threshold, invert: d.look.invert ? 1 : 0, vignette: d.look.vignette, fade: d.look.fade,
})
const tileStyle = (url, i) => `background-image:url(${url});background-size:${COLS * 100}% ${ROWS * 100}%;background-position:${(i % COLS) * 100 / (COLS - 1)}% ${Math.floor(i / COLS) * 100 / (ROWS - 1)}%`
const tileAt = (time, dur) => dur > 0 ? clamp(Math.floor(time / dur * TILES), 0, TILES - 1) : 0

function useSize(ref) {
  const [size, setSize] = useState({ w: 0, h: 0 })
  useLayoutEffect(() => {
    const el = ref.current
    if (!el) return
    const read = () => setSize(s => (s.w === el.clientWidth && s.h === el.clientHeight) ? s : { w: el.clientWidth, h: el.clientHeight })
    read()
    const ro = new ResizeObserver(read)
    ro.observe(el)
    return () => ro.disconnect()
  }, [])
  return size
}

const PlayIcon = ({ on }) => html`<svg viewBox="0 0 24 24" width="22" height="22" aria-hidden="true" fill="currentColor">${on
  ? html`<rect x="6" y="5" width="4.2" height="14" rx="1"/><rect x="13.8" y="5" width="4.2" height="14" rx="1"/>`
  : html`<path d="M8 5.2v13.6a.6.6 0 0 0 .92.5l10.4-6.8a.6.6 0 0 0 0-1L8.92 4.7A.6.6 0 0 0 8 5.2z"/>`}</svg>`
const SoundIcon = ({ on }) => html`<svg viewBox="0 0 24 24" width="20" height="20" aria-hidden="true" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
  <path d="M4 9.5h3.2L12 5.6v12.8l-4.8-3.9H4z" fill="currentColor" stroke="none"/>${on
    ? html`<path d="M15.5 9.2a4 4 0 0 1 0 5.6M18 6.8a7.4 7.4 0 0 1 0 10.4"/>`
    : html`<path d="M16 9.5l4.5 5M20.5 9.5l-4.5 5"/>`}</svg>`

export function ClipEditor({ clip, walls, records, edits, scene, toast, onClose, onRename, load }) {
  const file = clip.file, info = clip.info || {}
  const shared = edits?.[file]
  const [draft, setDraft] = useState(() => {
    if (shared) return fromServer(shared)
    // No shared edit yet: what a projector that plays it shows.
    for (const w of walls) { const c = records[w.unit_id]?.data?.clips?.find(c => c.file === file); if (c) return fromServer(c) }
    return fromServer(null)
  })
  const dr = useRef(draft)
  const put = next => { dr.current = next; setDraft(next) }
  const first = useRef(draft)
  const ver = useRef(shared?.ver || '')
  // No shared edit yet: the first save carries everything this editor shows, not just what changed.
  const whole = useRef(!shared)
  const dragging = useRef(false)

  // ---- The player --------------------------------------------------------------------------------
  const video = useRef(null), stage = useRef(null)
  // Who the clip is read from: the projector serving this page when it has the file at all (no
  // second hop), then one on this build (it has the filmstrip), then an own copy before a cached one.
  const newer = w => !!records[w.unit_id]?.data?.edits_v
  const holders = walls.filter(w => w.online && clip.on[w.unit_id]?.stored)
    .sort((a, b) => (+(b.unit_id === SELF) - +(a.unit_id === SELF)) || (+newer(b) - +newer(a)) || (+!!clip.on[a.unit_id].cached - +!!clip.on[b.unit_id].cached))
  const stripFrom = holders.find(newer)?.unit_id || ''
  const sources = useMemo(() => {
    // The size goes along: once the file is cut it is another file to the browser's cache.
    const name = '/api/video/file?' + q({ name: file, v: info.bytes || undefined })
    const out = []
    for (const w of holders) {
      if (w.unit_id !== SELF && w.addr && location.protocol === 'http:') {
        // Straight from the projector that has it, as uploads go; else through the relay.
        const host = w.addr.includes(':') ? w.addr : w.addr + ':' + (location.port || 8400)
        out.push('http://' + host + name)
      }
      out.push(memberPath(w.unit_id, name))
    }
    return out
  }, [file, info.bytes, holders.map(w => w.unit_id).join()])
  const [si, setSi] = useState(0)
  const [mode, setMode] = useState(sources.length ? 'loading' : 'stills')
  const [playing, setPlaying] = useState(false), [muted, setMuted] = useState(true)
  const [head, setHead] = useState(draft.start), [vdur, setVdur] = useState(0), [vsize, setVsize] = useState(null)
  const [ghost, setGhost] = useState(null), [stillAt, setStillAt] = useState(Math.max(draft.start, 0))
  const [view, setView] = useState('frame'), [tab, setTab] = useState('look')
  const dur = vdur || info.duration || 0
  const durRef = useRef(dur); durRef.current = dur
  const outOf = d => d.end > 0 ? Math.min(d.end, durRef.current || d.end) : durRef.current
  const srcW = vsize?.w || info.width || 16, srcH = vsize?.h || info.height || 9

  const fail = () => { if (si + 1 < sources.length) setSi(si + 1); else { setMode('stills'); setPlaying(false) } }
  useEffect(() => {
    if (mode !== 'loading') return
    // No metadata: a projector this page can't reach, or a file whose index is at its end.
    const timer = setTimeout(fail, 8000)
    return () => clearTimeout(timer)
  }, [si, mode])
  // The keys go to the stage from the start (Space would otherwise press the dialog's close button).
  useEffect(() => { stage.current?.focus({ preventScroll: true }) }, [])
  useEffect(() => () => {
    // Let the projector's writer go: an idle player would hold it until the page closes.
    const v = video.current
    if (v) { try { v.pause(); v.removeAttribute('src'); v.load() } catch (e) { /* gone already */ } }
  }, [])

  // One seek at a time: the newest target replaces the one waiting, so a drag never queues.
  const seeker = useRef({ busy: false, want: null, watchdog: 0, ghost: 0, idle: 0, t0: 0, slow: false })
  const pump = () => {
    const s = seeker.current, v = video.current, w = s.want
    s.want = null
    if (!w || !v) return
    if (Math.abs(v.currentTime - w.t) < 1 / 120 && !v.seeking) { setGhost(null); return }
    s.busy = true; s.t0 = performance.now(); s.exact = w.exact || !(v.fastSeek && s.slow)
    clearTimeout(s.watchdog); s.watchdog = setTimeout(() => { s.busy = false; pump() }, 1500)
    // The filmstrip stands in when the frame is slow to come.
    clearTimeout(s.ghost); s.ghost = setTimeout(() => { if (s.busy) setGhost(tileAt(w.t, durRef.current)) }, 120)
    if (s.exact) v.currentTime = w.t; else v.fastSeek(w.t)
  }
  const seeked = () => {
    const s = seeker.current
    clearTimeout(s.watchdog); clearTimeout(s.ghost)
    // A browser slow at exact seeks jumps between keyframes while dragging, and lands exactly on release.
    if (s.exact) s.slow = performance.now() - s.t0 > 220
    s.busy = false
    if (s.want) pump(); else setGhost(null)
  }
  const seek = (time, exact = true) => {
    const s = seeker.current, tt = clamp(time, 0, durRef.current || time)
    setHead(tt)
    if (mode !== 'video') {
      // Still frames: the filmstrip while moving, one real frame once settled.
      setGhost(tileAt(tt, durRef.current))
      clearTimeout(s.idle)
      if (exact) setStillAt(n3(tt)); else s.idle = setTimeout(() => setStillAt(n3(tt)), 220)
      return
    }
    s.want = { t: tt, exact }
    if (!s.busy) pump()
    clearTimeout(s.idle)
    if (!exact) s.idle = setTimeout(() => { s.want = { t: tt, exact: true }; if (!s.busy) pump() }, 160)
  }
  useEffect(() => () => { const s = seeker.current; clearTimeout(s.watchdog); clearTimeout(s.ghost); clearTimeout(s.idle) }, [])

  const eff = effectiveLook(draft.look, scene)
  // The wall fades to black before the out-point and up again after the in-point, over the clip's
  // fade (a third of the kept part at most); a cut loop doesn't. Shown while playing only: a
  // dimmed frame is no help when choosing one.
  const fadeAt = (time, d) => {
    const len = outOf(d) - d.start, fade = Math.min(d.look.fade || 0, len / 3)
    if (!(fade > 0) || d.loop === 'cut' || len <= 0) return 1
    const x = clamp(time - d.start, 0, len)
    return clamp(Math.min(x / fade, (len - x) / fade), 0, 1)
  }
  // Playback loops inside the in and out points, the way the wall will.
  useEffect(() => {
    if (!playing) return
    let raf = 0
    const tick = () => {
      const v = video.current, d = dr.current
      if (!v) return
      const end = outOf(d)
      if (v.currentTime >= end - 0.02 || v.ended) {
        if (d.loop === 'off') { v.pause(); setHead(end); return }
        v.currentTime = d.start; setHead(d.start)
        if (v.paused) v.play().catch(() => {})
      } else setHead(v.currentTime)
      raf = requestAnimationFrame(tick)
    }
    raf = requestAnimationFrame(tick)
    return () => cancelAnimationFrame(raf)
  }, [playing])
  const toggle = () => {
    const v = video.current
    if (!v || mode !== 'video') return
    if (!v.paused) { v.pause(); return }
    const d = dr.current
    if (v.currentTime < d.start - 0.05 || v.currentTime >= outOf(d) - 0.05) v.currentTime = d.start
    v.play().catch(() => {})
  }
  const pause = () => { video.current?.pause() }

  // ---- Saving: as you go, one request in flight, later changes merged into the next ---------------
  const queue = useRef({ pending: null, busy: false, timer: 0 })
  const [saving, setSaving] = useState('')
  const flush = async () => {
    const s = queue.current
    if (s.busy || !s.pending) return
    const params = s.pending
    s.pending = null; s.busy = true; setSaving('busy')
    try {
      const d = checked(await post('/api/video/edit?' + q({ file, dur: durRef.current ? n3(durRef.current) : undefined, ...params })))
      if (d.ver) ver.current = d.ver
      // The in and out points as the projector kept them (it clamps them to the file), unless
      // something newer is already on its way. The rest is as this editor has it.
      if (!s.pending && !s.soon && !dragging.current && d.edit && ('start' in params || 'end' in params)) put({ ...dr.current, start: +d.edit.start || 0, end: +d.edit.end || 0 })
      setSaving(s.pending ? 'busy' : 'ok')
    } catch (e) { setSaving('err'); toast(e.message, true) }
    finally { s.busy = false; if (s.pending) flush() }
  }
  const commit = params => {
    const s = queue.current
    s.pending = { ...(whole.current ? allParams(dr.current) : {}), ...(s.pending || {}), ...params }
    whole.current = false
    flush()
  }
  /** A run of small steps (the keyboard, the nudge buttons) is one save. */
  const commitSoon = params => {
    const s = queue.current
    s.soon = { ...(s.soon || {}), ...params }
    clearTimeout(s.timer); s.timer = setTimeout(() => { const p = s.soon; s.soon = null; commit(p) }, 400)
  }
  useEffect(() => () => { const s = queue.current; if (s.soon) { clearTimeout(s.timer); commit(s.soon); s.soon = null } }, [])
  // Edited somewhere else meanwhile: take it, unless this editor is in the middle of a change.
  useEffect(() => {
    const s = queue.current
    if (!shared || shared.ver === ver.current || dragging.current || s.busy || s.pending || s.soon) return
    ver.current = shared.ver
    put(fromServer(shared))
  }, [shared?.ver])
  // ---- Keep only this part: the file itself is cut down, on every projector -----------------------
  const [cut, setCut] = useState('') // '' | 'ask' | 'busy'
  const copyingNow = walls.some(w => { const c = clip.on[w.unit_id]?.copy; return c && !c.error })
  const cutFrom = holders.filter(newer).sort((a, b) => +!!clip.on[a.unit_id].cached - +!!clip.on[b.unit_id].cached)[0]
  const idle = async () => {
    const s = queue.current
    if (s.soon) { clearTimeout(s.timer); const p = s.soon; s.soon = null; commit(p) }
    while (s.busy || s.pending) await new Promise(r => setTimeout(r, 60))
  }
  const cutFile = async () => {
    setCut('busy'); pause()
    try {
      await idle()
      const d0 = dr.current
      const d = checked(await post(memberPath(cutFrom.unit_id, '/api/video?' + q({ action: 'trim', file, start: n3(d0.start), end: n3(d0.end) }))))
      // The file is another one now: this is the clip's edit to go back to, and its length.
      const next = { ...d0, start: +d.edit?.start || 0, end: +d.edit?.end || 0 }
      if (d.ver) ver.current = d.ver
      first.current = next; put(next); setVdur(0); setHead(next.start)
      // Every other projector that has it, or plays it, reads the cut file from that one again.
      const failed = []
      for (const w of walls) {
        const on = clip.on[w.unit_id]
        if (w.unit_id === cutFrom.unit_id || !w.online || !on || !(on.stored || on.plays)) continue
        try { checked(await post(memberPath(w.unit_id, '/api/video?' + q({ action: 'replace', file, from: cutFrom.unit_id })))) }
        catch (e) { failed.push(wallLabel(w) + ': ' + e.message) }
      }
      if (failed.length) toast(t('video_ed_cut_partly', failed.join('; ')), true)
      else toast(t('video_ed_cut_done', bytes(d.freed)))
      await load()
    } catch (e) { toast(e.message, true) }
    finally { setCut('') }
  }

  const changed = JSON.stringify(allParams(draft)) !== JSON.stringify(allParams(first.current))
  const revert = () => { pause(); put(first.current); commit(allParams(first.current)); seek(first.current.start) }

  // ---- In and out ---------------------------------------------------------------------------------
  const origin = useRef(null)
  const onDrag = (which, time, phase) => {
    const d = dr.current, D = durRef.current
    if (phase === 'start') { dragging.current = true; origin.current = d; pause() }
    if (phase === 'cancel') { dragging.current = false; put(origin.current); seek(which === 'out' ? outOf(origin.current) : which === 'in' ? origin.current.start : head); return }
    let v = time
    if (which === 'in') { v = clamp(time, 0, Math.max(0, outOf(d) - MIN_LEN)); put({ ...d, start: v }) }
    else if (which === 'out') { v = clamp(time, d.start + MIN_LEN, D); put({ ...d, end: v >= D - 0.05 ? 0 : v }) }
    seek(v, phase === 'end')
    if (phase !== 'end') return
    dragging.current = false
    if (which === 'in') commit({ start: n3(v) })
    else if (which === 'out') commit({ end: v >= D - 0.05 ? 0 : n3(v) })
  }
  const nudge = (which, delta) => {
    const d = dr.current, D = durRef.current
    pause()
    if (which === 'in') { const v = clamp(d.start + delta, 0, Math.max(0, outOf(d) - MIN_LEN)); put({ ...d, start: v }); seek(v); commitSoon({ start: n3(v) }) }
    else if (which === 'out') { const v = clamp(outOf(d) + delta, d.start + MIN_LEN, D); put({ ...d, end: v >= D - 0.05 ? 0 : v }); seek(v); commitSoon({ end: v >= D - 0.05 ? 0 : n3(v) }) }
    else seek(clamp(head + delta, 0, D))
  }
  const mark = which => {
    const d = dr.current, D = durRef.current
    if (!D) return
    if (which === 'in') { const v = clamp(head, 0, Math.max(0, outOf(d) - MIN_LEN)); put({ ...d, start: v }); commit({ start: n3(v) }) }
    else { const v = clamp(head, d.start + MIN_LEN, D); put({ ...d, end: v >= D - 0.05 ? 0 : v }); commit({ end: v >= D - 0.05 ? 0 : n3(v) }) }
  }
  const key = e => {
    const el = e.target, tag = el.tagName
    if (/^(INPUT|SELECT|TEXTAREA)$/.test(tag) || e.altKey || e.ctrlKey || e.metaKey || el.closest?.('.vrect')) return
    const handle = el.classList?.contains('vedhandle') ? (el.classList.contains('in') ? 'in' : 'out') : 'head'
    if (e.key === ' ') { if (tag === 'BUTTON' && handle === 'head') return; e.preventDefault(); toggle() }
    else if (e.key === 'i' || e.key === 'I') mark('in')
    else if (e.key === 'o' || e.key === 'O') mark('out')
    else if (e.key === 'ArrowLeft' || e.key === 'ArrowRight') { e.preventDefault(); nudge(handle, (e.key === 'ArrowLeft' ? -1 : 1) * (e.shiftKey ? 1 : FRAME)) }
    else if (e.key === 'Home') { e.preventDefault(); pause(); seek(dr.current.start) }
    else if (e.key === 'End') { e.preventDefault(); pause(); seek(outOf(dr.current)) }
  }

  // ---- Look, crop ---------------------------------------------------------------------------------
  const setLook = (patch, save) => { const d = dr.current; put({ ...d, look: { ...d.look, ...patch } }); if (save) commit(Object.fromEntries(Object.entries(patch).map(([k, v]) => [k, typeof v === 'boolean' ? (v ? 1 : 0) : v]))) }
  const preset = name => { const d = dr.current, look = { ...PRESETS[name] }; put({ ...d, look }); commit(allParamsLook(look)) }
  const onCrop = (crop, phase) => {
    const d = dr.current
    if (phase === 'start') { dragging.current = true; return }
    put({ ...d, crop })
    if (phase === 'end') { dragging.current = false; commit({ x0: n3(crop.x0), y0: n3(crop.y0), x1: n3(crop.x1), y1: n3(crop.y1) }) }
    else if (phase === 'step') commitSoon({ x0: n3(crop.x0), y0: n3(crop.y0), x1: n3(crop.x1), y1: n3(crop.y1) })
  }
  const cropped = !['x0', 'y0', 'x1', 'y1'].every(k => Math.abs(draft.crop[k] - FULL[k]) < 0.0005)

  // ---- The filmstrip ------------------------------------------------------------------------------
  const [strip, setStrip] = useState({ url: '', making: null })
  useEffect(() => {
    let live = true, timer = 0, url = ''
    const from = stripFrom
    const ask = async n => {
      try {
        const r = await fetch(memberPath(from, '/api/video/strip?' + q({ name: file, v: info.bytes || undefined })))
        if (!live) return
        if (r.status === 200) { const b = await r.blob(); if (!live) return; url = URL.createObjectURL(b); setStrip({ url, making: null }) }
        else if (r.status === 202 && n < 120) { const d = await r.json().catch(() => ({})); if (live) { setStrip({ url: '', making: d }); timer = setTimeout(() => ask(n + 1), 1500) } }
        else setStrip({ url: '', making: null })
      } catch (e) { if (live) setStrip({ url: '', making: null }) }
    }
    if (from) ask(0)
    return () => { live = false; clearTimeout(timer); if (url) URL.revokeObjectURL(url) }
  }, [file, stripFrom, info.bytes])

  // ---- Layout of the stage -----------------------------------------------------------------------
  const PAD = 12 // room for the crop handles around the frame
  const stageSize = useSize(stage), room = { w: Math.max(0, stageSize.w - 2 * PAD), h: Math.max(0, stageSize.h - 2 * PAD) }
  const cw = draft.crop.x1 - draft.crop.x0, ch = draft.crop.y1 - draft.crop.y0
  const aspect = view === 'wall' ? (cw * srcW) / (ch * srcH) : srcW / srcH
  const fit = room.w && room.h ? (room.w / room.h > aspect ? { w: Math.round(room.h * aspect), h: room.h } : { w: room.w, h: Math.round(room.w / aspect) }) : { w: 0, h: 0 }
  const zoom = view === 'wall' ? `left:${-draft.crop.x0 / cw * 100}%;top:${-draft.crop.y0 / ch * 100}%;width:${100 / cw}%;height:${100 / ch}%` : 'left:0;top:0;width:100%;height:100%'
  const filter = lookFilter(eff)
  const filterSvg = !filter ? '' : `<svg width="0" height="0" aria-hidden="true" focusable="false"><filter id="vedlook" color-interpolation-filters="sRGB" x="0" y="0" width="100%" height="100%"><feColorMatrix type="matrix" values="${filter.matrix}"/><feComponentTransfer>${
    filter.table ? ['R', 'G', 'B'].map(c => `<feFunc${c} type="table" tableValues="${filter.table}"/>`).join('')
      : ['R', 'G', 'B'].map((c, i) => `<feFunc${c} type="gamma" amplitude="${filter.gamma.amplitude}" exponent="${filter.gamma.exponent}" offset="${filter.gamma.offsets[i]}"/>`).join('')
  }</feComponentTransfer></filter></svg>`

  const sceneAdds = []
  if (scene) {
    if (lookName(draft.look) === 'plain' && PRESETS[scene.look] && scene.look !== 'plain') sceneAdds.push(t('video_ed_scene_look', t('video_preset_' + scene.look)))
    if (scene.brightness === 'low' || scene.brightness === 'high') sceneAdds.push(t('video_ed_scene_brightness_' + scene.brightness))
    if (eff.vignette > draft.look.vignette + 0.005) sceneAdds.push(t('video_ed_scene_vignette_' + (scene.vignette === 'strong' ? 'strong' : 'soft')))
  }
  const older = walls.filter(w => w.online && records[w.unit_id]?.data && !records[w.unit_id].data.edits_v && (clip.on[w.unit_id]?.plays || clip.on[w.unit_id]?.stored))
  const slider = (k, label, min, max, step, show) => html`<label class="vedslider"><span>${label}<b>${show(draft.look[k])}</b></span>
    <input type="range" min=${min} max=${max} step=${step} value=${draft.look[k]} aria-label=${label}
      onInput=${e => setLook({ [k]: +e.target.value })} onChange=${e => setLook({ [k]: +e.target.value }, true)}/></label>`
  const two = v => (+v).toFixed(2)
  const lname = lookName(draft.look)
  const out = outOf(draft)

  return html`<${Dialog} className="clipeditor" title=${t('video_ed_title', file.replace(/\.mp4$/i, ''))} onClose=${onClose}
      actions=${html`<span class="vedsaved" role="status" title=${saving === 'ok' ? t('video_ed_saved') : ''}>${saving === 'busy' ? t('video_ed_saving') : saving === 'err' ? t('video_ed_not_saved') : saving === 'ok' ? html`<span class="long">${t('video_ed_saved')}</span><span class="short">${t('video_ed_saved_short')}</span>` : ''}<${SaveMark} state=${saving === 'busy' ? 'busy' : saving === 'err' ? 'err' : ''}/></span>
        <button class="btn small" disabled=${!changed} title=${t('video_ed_revert_hint')} onClick=${revert}>${t('video_ed_revert')}</button>`}>
    <div class=${'ved' + (cut === 'busy' ? ' busy' : '')} onKeyDown=${key} inert=${cut === 'busy'}>
      <div class="vedmain">
        <div class="vedstage" ref=${stage} tabindex="0" aria-label=${t('video_ed_stage')}>
          <div class="vedbox" style=${`width:${fit.w}px;height:${fit.h}px`}>
            <div class="vedclip"><div class="vedzoom" style=${zoom}>
              <div class="vedframe" style=${(filter ? 'filter:url(#vedlook);' : '') + (playing ? 'opacity:' + n3(fadeAt(head, draft)) : '')}>
                ${mode === 'stills'
                  ? html`<img src=${mediaPoster(clip.source, file, stillAt, info.bytes)} alt="" draggable=${false} onLoad=${() => setGhost(null)}/>`
                  : html`<video ref=${video} key=${si} src=${sources[si]} muted=${muted} playsinline preload="auto" poster=${mode === 'loading' ? mediaPoster(clip.source, file, Math.max(first.current.start, 0), info.bytes) : undefined}
                      onLoadedMetadata=${e => {
                        const v = e.target
                        if (!v.videoWidth) { fail(); return }
                        setVdur(Number.isFinite(v.duration) ? v.duration : 0); setVsize({ w: v.videoWidth, h: v.videoHeight }); setMode('video')
                        if (dr.current.start > 0) v.currentTime = dr.current.start
                      }}
                      onError=${fail} onSeeked=${seeked} onPlay=${() => setPlaying(true)} onPause=${() => setPlaying(false)}/>`}
                ${ghost != null && strip.url && html`<div class="vedghost" style=${tileStyle(strip.url, ghost)}/>`}
              </div>
              ${eff.vignette > 0.001 && html`<div class="vedvig" style=${`background-image:url(${vignetteMap()});opacity:${eff.vignette}`}/>`}
            </div></div>
            ${view === 'frame' && fit.w > 0 && html`<${CropRect} crop=${draft.crop} onChange=${onCrop} onTap=${toggle} label=${t('video_crop')}/>`}
            ${view === 'wall' && html`<button class="vedtap" aria-label=${playing ? t('video_ed_pause') : t('video_ed_play')} onClick=${toggle}/>`}
          </div>
          ${mode === 'loading' && html`<p class="vedwait" role="status">${t('video_ed_loading')}</p>`}
          <span class="vedsvg" dangerouslySetInnerHTML=${{ __html: filterSvg }}/>
        </div>
        ${mode === 'stills' && html`<p class="medianotice">${sources.length ? t('video_ed_no_decode') : t('video_ed_no_holder')}</p>`}
        <div class="vedbar">
          <button class="btn vedplay" disabled=${mode !== 'video'} aria-label=${playing ? t('video_ed_pause') : t('video_ed_play')} onClick=${toggle}><${PlayIcon} on=${playing}/></button>
          <span class="vedclock"><b>${vtimeFine(head)}</b> / ${vtimeFine(dur)}</span>
          <span class="vedgrow"/>
          <${Seg} small value=${view} options=${[['frame', t('video_ed_view_frame')], ['wall', t('video_ed_view_wall')]]} onChange=${setView}/>
          ${cropped && view === 'frame' && html`<button class="btn small" onClick=${() => { put({ ...dr.current, crop: FULL }); commit({ reset_crop: 1 }) }}>${t('video_ed_reset_crop')}</button>`}
          <button class="btn small vedmute" disabled=${mode !== 'video'} aria-pressed=${!muted} aria-label=${muted ? t('video_ed_unmute') : t('video_ed_mute')} title=${muted ? t('video_ed_unmute') : t('video_ed_mute')} onClick=${() => setMuted(!muted)}><${SoundIcon} on=${!muted}/></button>
        </div>
        <${Timeline} dur=${dur} start=${draft.start} out=${out} head=${head} strip=${strip.url} tileAspect=${srcW / srcH} onDrag=${onDrag}/>
        <div class="vedtimes">
          <div class="vedpoint"><span>${t('video_start')}</span><b>${vtimeFine(draft.start)}</b>
            <button class="btn small" aria-label=${t('video_ed_earlier', t('video_start'))} onClick=${() => nudge('in', -FRAME)}>−</button>
            <button class="btn small" aria-label=${t('video_ed_later', t('video_start'))} onClick=${() => nudge('in', FRAME)}>+</button>
            <button class="btn small vedmark" title=${t('video_ed_set_in_hint')} onClick=${() => mark('in')}>${t('video_ed_set_in')}</button></div>
          <div class="vedlen"><span>${t('video_ed_length')}</span><b>${vtimeFine(Math.max(0, out - draft.start))}</b></div>
          <div class="vedpoint end"><span>${t('video_end')}</span><b>${vtimeFine(out)}</b>
            <button class="btn small" aria-label=${t('video_ed_earlier', t('video_end'))} onClick=${() => nudge('out', -FRAME)}>−</button>
            <button class="btn small" aria-label=${t('video_ed_later', t('video_end'))} onClick=${() => nudge('out', FRAME)}>+</button>
            <button class="btn small vedmark" title=${t('video_ed_set_out_hint')} onClick=${() => mark('out')}>${t('video_ed_set_out')}</button></div>
        </div>
        <p class="vedkeys muted small">${strip.making ? t('video_ed_strip_making', strip.making.done ?? 0, strip.making.of ?? TILES) + ' · ' : ''}${t('video_ed_keys')}</p>
      </div>
      <div class="vedside">
        <div class="vedtabs"><${Seg} small value=${tab} options=${[['look', t('video_look')], ['loop', t('video_ed_group_loop')], ['clip', t('video_ed_group_clip')]]} onChange=${setTab}/></div>
        <section class=${'vedgroup' + (tab === 'look' ? ' on' : '')}>
          <h3>${t('video_look')}</h3>
          <div class="vedpresets" role="group" aria-label=${t('video_look')}>${['plain', 'curtain', 'ambient'].map(p => html`<button class=${'btn small' + (lname === p ? ' on' : '')} aria-pressed=${lname === p} onClick=${() => preset(p)}>${t('video_preset_' + p)}</button>`)}</div>
          <div class="vedlook">
            ${slider('desaturate', t('video_desaturate'), 0, 1, 0.01, two)}
            ${slider('contrast', t('video_contrast'), 0.2, 3, 0.01, two)}
            ${slider('brightness', t('video_brightness'), 0.1, 2, 0.01, two)}
            ${slider('gamma', t('video_gamma'), 0.3, 3, 0.01, two)}
            ${slider('tint', t('video_tint'), -1, 1, 0.01, two)}
            ${slider('vignette', t('video_vignette'), 0, 1, 0.01, two)}
            ${slider('threshold', t('video_threshold'), 0, 1, 0.01, two)}
            ${draft.look.threshold > 0.001 && html`<label class="vedswitch"><span>${t('video_ed_invert')}</span><${Switch} on=${draft.look.invert} label=${t('video_ed_invert')} onChange=${v => setLook({ invert: v }, true)}/></label>`}
          </div>
          ${sceneAdds.length > 0 && html`<p class="vednote">${t('video_ed_scene_adds', sceneAdds.join(' · '))}</p>`}
        </section>
        <section class=${'vedgroup' + (tab === 'loop' ? ' on' : '')}>
          <h3>${t('video_ed_group_loop')}</h3>
          <${Seg} small value=${draft.loop} options=${[['freeze', t('video_loop_freeze')], ['cut', t('video_loop_cut')], ['off', t('video_loop_off')]]}
            onChange=${v => { put({ ...dr.current, loop: v }); commit({ loop: v }) }}/>
          <p class="vednote">${t('video_ed_loop_' + draft.loop)}</p>
          <div class="vedlook one">${slider('fade', t('video_fade'), 0, 30, 0.5, v => (+v).toFixed(1) + ' s')}</div>
          <label class="vedswitch"><span>${t('video_audio')}</span><${Switch} on=${draft.audio} label=${t('video_audio')} onChange=${v => { put({ ...dr.current, audio: v }); commit({ audio: v ? 1 : 0 }) }}/></label>
          ${draft.audio && scene?.sound === 'off' && html`<p class="vednote">${t('video_ed_sound_scene_off')}</p>`}
          ${!draft.audio && scene?.sound && scene.sound !== 'off' && html`<p class="vednote">${t('video_ed_sound_clip_off')}</p>`}
        </section>
        <section class=${'vedgroup' + (tab === 'clip' ? ' on' : '')}>
          <h3>${t('video_ed_group_clip')}</h3>
          <p class="vedfile">${file}</p>
          <p class="muted small">${info.width || srcW} × ${info.height || srcH} · ${vtimeFine(dur)} · ${bytes(info.bytes)}</p>
          <div class="row vedcliprow"><button class="btn small" onClick=${() => { pause(); onRename(clip) }}>${t('video_ed_rename')}</button>
            <${R18Toggle} k=${'video:' + file} on=${info.r18} toast=${toast} after=${load}/></div>
          <p class="vednote">${t('video_ed_all_walls')}</p>
          ${older.length > 0 && html`<p class="medianotice">${t('video_ed_old_wall', older.map(wallLabel).join(', '))}</p>`}
          <div class="vedcut">
            <h4>${t('video_ed_cut')}</h4>
            ${(() => {
              const keeps = out - draft.start, part = dur > 0 ? clamp((keeps + 1.5) / dur, 0, 1) : 1
              const why = !(draft.start > 0.05 || (draft.end > 0 && draft.end < dur - 0.05)) || part > 0.9 ? t('video_ed_cut_need_trim')
                : !cutFrom ? t('video_ed_no_holder') : older.length ? t('video_ed_cut_old') : copyingNow ? t('video_ed_cut_copying') : ''
              if (cut === 'busy') return html`<p class="vednote" role="status">${t('video_ed_cutting')}</p>`
              if (cut === 'ask') return html`<div class="vedconfirm" role="alertdialog" aria-label=${t('video_ed_cut')}>
                <p>${t('video_ed_cut_confirm', vtimeFine(draft.start), vtimeFine(out), bytes((info.bytes || 0) * (1 - part)))}</p>
                <div class="row"><button class="btn small" onClick=${() => setCut('')}>${t('video_ed_cancel')}</button>
                  <button class="btn small danger" onClick=${cutFile}>${t('video_ed_cut_go')}</button></div></div>`
              return html`<p class="vednote">${why || t('video_ed_cut_hint', vtimeFine(keeps), bytes((info.bytes || 0) * (1 - part)))}</p>
                <button class="btn small" disabled=${!!why} onClick=${() => setCut('ask')}>${t('video_ed_cut_ask')}</button>`
            })()}
          </div>
        </section>
      </div>
    </div>
  </${Dialog}>`
}
const allParamsLook = look => ({
  desaturate: look.desaturate, contrast: look.contrast, brightness: look.brightness, gamma: look.gamma,
  tint: look.tint, threshold: look.threshold, invert: look.invert ? 1 : 0, vignette: look.vignette, fade: look.fade,
})

/**
 * The timeline: the filmstrip, the kept part between the two handles, the playhead. Pressing the
 * track moves the playhead there; a handle moves the in or the out point and the picture follows
 * it. Pulling the pointer away from the track slows the drag, for the exact frame.
 */
function Timeline({ dur, start, out, head, strip, tileAspect, onDrag }) {
  const track = useRef(null), drag = useRef(null)
  const size = useSize(track)
  const [fine, setFine] = useState(1)
  const pct = time => dur > 0 ? clamp(time / dur, 0, 1) * 100 : 0
  const down = (e, which) => {
    if (!dur || (e.button != null && e.button > 0)) return
    e.preventDefault(); e.stopPropagation()
    const el = track.current, b = el.getBoundingClientRect()
    try { el.setPointerCapture(e.pointerId) } catch (x) { /* older webview */ }
    const time = which === 'head' ? clamp((e.clientX - b.left) / b.width, 0, 1) * dur : which === 'in' ? start : out
    drag.current = { which, x: e.clientX, t: time }
    if (which !== 'head') e.currentTarget.focus?.()
    onDrag(which, time, 'start'); onDrag(which, time, 'move')
  }
  const move = e => {
    const d = drag.current
    if (!d) return
    const b = track.current.getBoundingClientRect()
    const away = Math.abs(e.clientY - (b.top + b.height / 2))
    const k = away < 60 ? 1 : away < 140 ? 0.25 : 1 / 16
    d.t = clamp(d.t + (e.clientX - d.x) / b.width * dur * k, 0, dur); d.x = e.clientX
    if (k !== fine) setFine(k)
    onDrag(d.which, d.t, 'move')
  }
  const up = cancel => {
    const d = drag.current
    if (!d) return
    drag.current = null; setFine(1)
    onDrag(d.which, d.t, cancel ? 'cancel' : 'end')
  }
  // As many frames as fit at the strip's own proportions.
  const slots = size.w && size.h ? clamp(Math.round(size.w / (size.h * (tileAspect || 16 / 9))), 3, TILES) : 0
  const handle = (which, time, label) => html`<button class=${'vedhandle ' + which} style=${`left:${pct(time)}%`} role="slider" aria-label=${label}
    aria-valuemin="0" aria-valuemax=${n3(dur)} aria-valuenow=${n3(time)} aria-valuetext=${vtimeFine(time)} onPointerDown=${e => down(e, which)}><i/></button>`
  return html`<div class=${'vedtl' + (fine < 1 ? ' fine' : '')}>
    <div class="vedtrack" ref=${track} onPointerDown=${e => down(e, 'head')} onPointerMove=${move} onPointerUp=${() => up(false)} onPointerCancel=${() => up(true)}>
      <div class="vedstrip" aria-hidden="true">${strip && [...Array(slots).keys()].map(i => html`<i style=${tileStyle(strip, tileAt((i + 0.5) / slots * dur, dur))}/>`)}</div>
      <div class="vedshade l" style=${`left:0;width:${pct(start)}%`}/>
      <div class="vedshade r" style=${`left:${pct(out)}%;right:0`}/>
      <div class="vedkept" style=${`left:${pct(start)}%;width:${Math.max(0, pct(out) - pct(start))}%`}/>
      <div class="vedhead" style=${`left:${pct(head)}%`}><i/></div>
      ${handle('in', start, t('video_start'))}
      ${handle('out', out, t('video_end'))}
    </div>
    ${fine < 1 && html`<span class="vedfine" role="status">${t('video_ed_fine', fine === 0.25 ? '¼' : '1⁄16')}</span>`}
  </div>`
}

/** The crop rectangle over the whole frame: drag it, or any edge or corner; the outside dims. */
function CropRect({ crop, onChange, onTap, label }) {
  const ref = useRef(null), drag = useRef(null)
  const norm = e => { const b = ref.current.getBoundingClientRect(); return [(e.clientX - b.left) / b.width, (e.clientY - b.top) / b.height] }
  const down = (e, how) => {
    if (e.button != null && e.button > 0) return
    e.preventDefault(); e.stopPropagation()
    try { ref.current.setPointerCapture(e.pointerId) } catch (x) { /* older webview */ }
    drag.current = { how, p0: norm(e), r0: { ...crop }, moved: false, last: crop }
    onChange(crop, 'start')
  }
  const move = e => {
    const d = drag.current
    if (!d) return
    const p = norm(e), dx = p[0] - d.p0[0], dy = p[1] - d.p0[1], MIN = 0.05
    if (Math.abs(dx) + Math.abs(dy) > 0.006) d.moved = true
    let { x0, y0, x1, y1 } = d.r0
    if (d.how === 'move') {
      const w = x1 - x0, h = y1 - y0
      x0 = clamp(x0 + dx, 0, 1 - w); x1 = x0 + w
      y0 = clamp(y0 + dy, 0, 1 - h); y1 = y0 + h
    } else {
      if (d.how.includes('w')) x0 = clamp(d.r0.x0 + dx, 0, x1 - MIN)
      if (d.how.includes('e')) x1 = clamp(d.r0.x1 + dx, x0 + MIN, 1)
      if (d.how.includes('n')) y0 = clamp(d.r0.y0 + dy, 0, y1 - MIN)
      if (d.how.includes('s')) y1 = clamp(d.r0.y1 + dy, y0 + MIN, 1)
    }
    d.last = { x0, y0, x1, y1 }
    onChange(d.last, 'move')
  }
  const up = () => {
    const d = drag.current
    if (!d) return
    drag.current = null
    onChange(d.moved ? d.last : d.r0, 'end')
    if (!d.moved && d.how === 'move') onTap?.()
  }
  const key = e => {
    const step = e.shiftKey ? 0.05 : 0.01, w = crop.x1 - crop.x0, h = crop.y1 - crop.y0
    const by = { ArrowLeft: [-step, 0], ArrowRight: [step, 0], ArrowUp: [0, -step], ArrowDown: [0, step] }[e.key]
    if (!by) return
    e.preventDefault(); e.stopPropagation()
    const x0 = clamp(crop.x0 + by[0], 0, 1 - w), y0 = clamp(crop.y0 + by[1], 0, 1 - h)
    onChange({ x0, y0, x1: x0 + w, y1: y0 + h }, 'step')
  }
  const pc = v => n3(v * 100) + '%'
  return html`<div class="vedcrop" ref=${ref} onPointerMove=${move} onPointerUp=${up} onPointerCancel=${up}>
    <div class="veddim" style=${`clip-path:polygon(evenodd,0 0,100% 0,100% 100%,0 100%,0 0,${pc(crop.x0)} ${pc(crop.y0)},${pc(crop.x0)} ${pc(crop.y1)},${pc(crop.x1)} ${pc(crop.y1)},${pc(crop.x1)} ${pc(crop.y0)},${pc(crop.x0)} ${pc(crop.y0)})`}/>
    <div class="vrect" tabindex="0" role="group" aria-label=${label} onKeyDown=${key}
      style=${`left:${crop.x0 * 100}%;top:${crop.y0 * 100}%;width:${(crop.x1 - crop.x0) * 100}%;height:${(crop.y1 - crop.y0) * 100}%`} onPointerDown=${e => down(e, 'move')}>
      ${['nw', 'n', 'ne', 'e', 'se', 's', 'sw', 'w'].map(m => html`<i class=${'vh ' + m} onPointerDown=${e => down(e, m)}/>`)}
    </div>
  </div>`
}
