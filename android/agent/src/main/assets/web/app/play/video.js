// Ambient video editor (plan curtain-shadows v1, B0.12/B0.13).
// One wall's playlist and each clip's crop / in-out / look. The player applies all of it live, so
// every control posts to /api/video/clip and the wall changes at once: no re-encode, no host step.
import { html, useState, useEffect, useRef, useCallback } from '../../vendor/preact-htm.js'
import { api, post, on, q, uploadFile } from '../core/api.js'
import { t } from '../core/i18n.js'

const vtime = s => {
  if (s == null || s < 0 || Number.isNaN(s)) return '–'
  const m = Math.floor(s / 60), x = Math.floor(s % 60)
  return `${m}:${String(x).padStart(2, '0')}`
}

// A poster at t=0 is whatever the file opens with (studio cards, black leader), not the clip.
// Sample a little way in, so the picker shows content. The 3 s floor keeps short clips honest;
// the 30 s ceiling clears the intro cards these long files carry (measured on p2: real content
// from ~10 s, a 712 s clip samples at 30 s instead of 3 s and no longer shows its logo card).
// Module scope: both the editor and its clip panel need it.
const posterAt = f => Math.min(30, Math.max(3, (f.duration || 0) * 0.1))

export function VideoEditor({ unit, toast, onClose }) {
  const [data, setData] = useState(null)
  // null until the first load: the editor then opens on the clip the wall is playing, not on the
  // first one (the owner expects to land on what he is looking at).
  const [sel, setSel] = useState(null)
  const [busy, setBusy] = useState(false)
  const [prog, setProg] = useState(-1)
  const base = on(unit, '/api/video')
  const clipBase = on(unit, '/api/video/clip')

  const load = useCallback(async () => {
    try {
      const d = await api(base)
      setData(d)
      setSel(i => i == null ? (d.index ?? 0) : Math.min(i, Math.max(0, (d.clips?.length || 1) - 1)))
    } catch (e) { toast(e.message, true) }
  }, [base])
  useEffect(() => { load() }, [load])

  // Keep the selection inside the playlist: a delete (or a remove) can shrink it under us.
  const keep = d => { setData(d); setSel(i => Math.min(i, Math.max(0, (d.clips?.length || 1) - 1))) }
  const send = async params => {
    setBusy(true)
    try { const d = await post(base + '?' + q(params)); keep(d); return d }
    catch (e) { toast(e.message, true) }
    finally { setBusy(false) }
  }
  const edit = async params => {
    setBusy(true)
    try { const d = await post(clipBase + '?' + q({ index: sel, ...params })); setData(d) }
    catch (e) { toast(e.message, true) }
    finally { setBusy(false) }
  }
  // The clip leaves the unit: file, posters and playlist entry. Ask first, it cannot be undone.
  const del = async file => {
    if (!confirm(t('video_delete_confirm', file))) return
    await send({ action: 'delete', file })
  }
  const upload = async f => {
    if (!f) return
    setBusy(true); setProg(0)
    try {
      const d = await uploadFile(on(unit, '/api/video/upload?' + q({ name: f.name })), f, setProg)
      setData(d)
      toast(t('video_uploaded', f.name))
    } catch (e) { toast(e.message, true) }
    finally { setBusy(false); setProg(-1) }
  }

  if (!data) return html`<div class="top"><button class="btn small" onClick=${onClose}>‹</button><h1>${t('video_title')}</h1></div>`

  const clips = data.clips || []
  const files = data.files || []
  const clip = clips[sel] || null
  const inPlaylist = f => clips.findIndex(c => c.file === f)
  const poster = (file, at) => on(unit, '/api/video/poster?' + q({ name: file, at: at ?? 0 }))

  return html`<div class="videoed">
    <div class="top">
      <button class="btn small" onClick=${onClose}>‹ ${t('video_back')}</button>
      <h1>${t('video_title')}</h1>
      <div class="row" style="margin-left:auto">
        <button class="btn small ${data.running ? '' : 'primary'}" disabled=${busy} onClick=${() => send({ action: 'play' })}>${t('video_play')}</button>
        <button class="btn small" disabled=${busy || !data.running} onClick=${() => send({ action: 'stop' })}>${t('video_stop')}</button>
        ${data.running && html`<span class="pill on">${t('video_running')}</span>`}
      </div>
    </div>

    <h2>${t('video_library')}</h2>
    <div class="row" style="margin-bottom:8px">
      <label class=${'btn small primary' + (busy ? ' disabled' : '')}>
        ${prog >= 0 ? t('video_uploading', Math.round(prog * 100) + '%') : t('video_upload')}
        <input type="file" accept="video/mp4,.mp4" style="display:none" disabled=${busy}
          onChange=${e => { const f = e.target.files && e.target.files[0]; e.target.value = ''; upload(f) }} />
      </label>
      <span class="muted small">${t('video_upload_hint')}</span>
    </div>
    ${files.length === 0 ? html`<div class="muted">${t('video_no_files')}</div>` : html`
      <div class="vstrip">${files.map(f => html`<div class="vitem">
        <button class=${'vthumb' + (inPlaylist(f.file) >= 0 ? ' in' : '')} disabled=${busy}
          onClick=${() => inPlaylist(f.file) >= 0 ? send({ action: 'select', index: inPlaylist(f.file) }) : send({ action: 'add', file: f.file })}>
          <img src=${poster(f.file, posterAt(f))} loading="lazy" alt="" />
          <span>${f.file}</span><small>${vtime(f.duration)}</small></button>
        <button class="vdel" title=${t('video_delete')} disabled=${busy} onClick=${() => del(f.file)}>×</button>
      </div>`)}</div>`}

    <h2>${t('video_playlist')}</h2>
    ${clips.length === 0 ? html`<div class="muted">${t('video_no_clips')}</div>` : html`
      <div class="vstrip">${clips.map((c, i) => html`<button class=${'vthumb' + (i === sel ? ' on' : '')} disabled=${busy}
        onClick=${() => setSel(i)}>
        <img src=${poster(c.file, Math.max(c.start, posterAt(c)))} loading="lazy" alt="" />
        <span>${c.title || c.name}</span><small>${vtime(c.duration)}</small></button>`)}</div>`}

    ${clip && html`<${VideoClipEditor} key=${clip.file + ':' + sel} clip=${clip} index=${sel} busy=${busy}
        unit=${unit} toast=${toast} edit=${edit} send=${send} poster=${poster} count=${clips.length} />`}
  </div>`
}

function VideoClipEditor({ clip, index, busy, unit, toast, edit, send, poster, count }) {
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
      await send({ action: 'select', index })
      await post(on(unit, '/api/scene/trial?' + q({ id: 'video', ttl: 120 })))
      toast(t('video_preview_on'))
    } catch (e) { toast(e.message, true) }
  }

  return html`<div class="vclip">
    <div class="row" style="justify-content:space-between;align-items:center">
      <div class="title" style="font-size:18px">${clip.title || clip.name}</div>
      <div class="row">
        <button class="btn small" disabled=${busy || index <= 0} onClick=${() => send({ action: 'move', from: index, to: index - 1 })}>↑</button>
        <button class="btn small" disabled=${busy || index >= count - 1} onClick=${() => send({ action: 'move', from: index, to: index + 1 })}>↓</button>
        <button class="btn small" disabled=${busy} onClick=${() => send({ action: 'remove', file: clip.file })}>${t('video_remove')}</button>
        <button class="btn small danger" disabled=${busy}
          onClick=${() => confirm(t('video_delete_confirm', clip.file)) && send({ action: 'delete', file: clip.file })}>${t('video_delete')}</button>
        <button class="btn small primary" disabled=${busy} onClick=${preview}>${t('video_preview')}</button>
      </div>
    </div>

    <h3>${t('video_crop')}</h3>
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

    <h3>${t('video_look')}</h3>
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
  </div>`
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
    <div class="row"><span class="muted">${t('video_aspect', aspect.toFixed(2))}</span>
      <button class="btn small" disabled=${busy} onClick=${() => edit({ reset_crop: 1 })}>${t('video_reset')}</button></div>
  </div>`
}
