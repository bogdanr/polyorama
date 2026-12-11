import { html, useState, useEffect, useCallback } from '../../vendor/preact-htm.js'
import { session, api, on, onUnauthorized, post, q } from '../core/api.js'
import { SaveMark, Slider, Switch, useSave } from '../core/controls.js'
import { has, t } from '../core/i18n.js'
import { Seg, accentVar, fmt } from '../core/ui.js'
import { near } from './finetune.js'

// ---- Kinect lab (plan kinect-lab v1, D6) -----------------------------------------------------------
// One card per projector with a Kinect. Frames come from /api/kinect/frame.jpg (relayed for other
// members), fetched with the session header, one at a time, paused while the page is hidden; the
// probe closes the Kinect ~15 s after the last frame. State and settings arrive as `kinect` events.

export const sleep = ms => new Promise(r => setTimeout(r, ms))
export const kinectShown = k => !!k?.present
export const KSTATUS_PILL = { streaming: 'on', blocked: 'alert', error: 'alert', no_probe: 'warn', disabled: 'warn' }

/** The live view: depth or IR JPEGs at [fps]; errors show in place of the picture and retry. */
export function KinectView({ unit, kind, fps, overlay }) {
  const [src, setSrc] = useState('')
  const [err, setErr] = useState('')
  useEffect(() => {
    let stop = false, last = ''
    ;(async () => {
      while (!stop) {
        if (document.hidden) { await sleep(1000); continue }
        const t0 = performance.now()
        try {
          const r = await fetch(on(unit, '/api/kinect/frame.jpg') + '?' + q({ kind, w: 320, q: 70, overlay: overlay ? 1 : 0 }),
            { headers: session ? { Authorization: 'Bearer ' + session } : {} })
          if (r.status === 401) { onUnauthorized(); return }
          if (!r.ok) { const j = await r.json().catch(() => null); setErr(j?.error || `${r.status}`); await sleep(2500); continue }
          const u = URL.createObjectURL(await r.blob())
          if (stop) { URL.revokeObjectURL(u); break }
          setSrc(u); setErr('')
          if (last) URL.revokeObjectURL(last)
          last = u
        } catch (e) { setErr(e.message); await sleep(2500); continue }
        await sleep(Math.max(60, 1000 / fps - (performance.now() - t0)))
      }
    })()
    return () => { stop = true; if (last) URL.revokeObjectURL(last); setSrc('') }
  }, [unit, kind, fps, overlay])
  return html`<div class="kview">
    ${src ? html`<img src=${src} alt=${kind} />` : html`<div class="kwait">${err || t('kinect_waiting')}</div>`}
    ${src && html`<span class="kbadge"><i />${t('kinect_live')}</span>`}
    ${src && err && html`<div class="kerr">${err}</div>`}
  </div>`
}

/**
 * The built-in camera's live view (camera-aware CH6): /api/camera/frame.jpg, one at a time, paused while the
 * page is hidden. 409 = the camera is measuring (auto align, focus): said in place, tried again.
 */
export function BuiltInView({ unit }) {
  const [src, setSrc] = useState('')
  const [err, setErr] = useState('')
  useEffect(() => {
    let stop = false, last = ''
    ;(async () => {
      while (!stop) {
        if (document.hidden) { await sleep(1000); continue }
        try {
          const r = await fetch(on(unit, '/api/camera/frame.jpg') + '?' + q({ q: 70 }),
            { headers: session ? { Authorization: 'Bearer ' + session } : {} })
          if (r.status === 401) { onUnauthorized(); return }
          if (!r.ok) { const j = await r.json().catch(() => null); setErr(r.status === 409 ? t('cam_builtin_busy') : j?.error || `${r.status}`); await sleep(2500); continue }
          const u = URL.createObjectURL(await r.blob())
          if (stop) { URL.revokeObjectURL(u); break }
          setSrc(u); setErr('')
          if (last) URL.revokeObjectURL(last)
          last = u
        } catch (e) { setErr(e.message); await sleep(2500); continue }
        await sleep(150)
      }
    })()
    return () => { stop = true; if (last) URL.revokeObjectURL(last); setSrc('') }
  }, [unit])
  return html`<div class="kview">
    ${src ? html`<img src=${src} alt=${t('cam_builtin_title')} />` : html`<div class="kwait">${err || t('kinect_waiting')}</div>`}
    ${src && html`<span class="kbadge"><i />${t('kinect_live')}</span>`}
    ${src && err && html`<div class="kerr">${err}</div>`}
  </div>`
}

/** Polls a JSON endpoint every [ms] while the page is visible (null on errors). */
export function usePoll(url, ms, enabled = true) {
  const [v, setV] = useState(null)
  useEffect(() => {
    if (!enabled) { setV(null); return }
    let stop = false
    ;(async () => {
      while (!stop) {
        if (!document.hidden) { const r = await api(url).catch(() => null); if (!stop) setV(r) }
        await sleep(ms)
      }
    })()
    return () => { stop = true }
  }, [url, ms, enabled])
  return v
}

export const wallName = w => has('wall_' + w) ? t('wall_' + w) : w

export function KinectPeople({ unit, posture, walls }) {
  const p = usePoll(on(unit, '/api/kinect/people'), 1000)
  const room = usePoll(on(unit, '/api/kinect/room'), 1000, walls)
  const list = p?.list || []
  const near = id => room?.people?.find(r => r.id === id)
  return html`<div class="kpeople">
    <div class="kbig">${p ? p.count : '–'}<small>${t('kinect_people')}</small></div>
    ${list.length > 0 && html`<table class="ktable"><tbody>${list.map(x => { const r = walls && near(x.id); return html`<tr>
      <td>#${x.id}</td><td>${t('kinect_distance')} ${fmt(x.dist, 2)} m</td>
      <td>${x.head_h != null ? `${t('kinect_height')} ${fmt(x.head_h, 2)} m` : `${fmt(x.top - x.bottom, 2)} m`}</td>
      ${posture && html`<td>${t('posture_' + (x.posture || 'unknown'))}</td>`}
      ${walls && html`<td>${r ? `${wallName(r.nearest)} ${fmt(r.nearest_m, 2)} m` : t('kinect_unplaced')}</td>`}</tr>` })}</tbody></table>`}
  </div>`
}

/** Microphones (plan kinect-microphone K1/K2): 4 mic levels, beam level, direction. Levels only, no audio. */
export function KinectMic({ unit, run, toast }) {
  const [open, setOpen] = useState(false)
  const a = usePoll(on(unit, '/api/kinect/audio'), 500)
  const live = !!a?.streaming
  useEffect(() => { if (a) setOpen(live) }, [live])
  const toggle = v => run(async () => {
    try {
      const r = await post(on(unit, v ? '/api/kinect/audio/open' : '/api/kinect/audio/close'))
      if (r?.error) throw new Error(r.error)
      if (v && !r?.streaming) throw new Error(r?.result || 'audio')
      setOpen(v)
    } catch (e) { toast(e.message, true); throw e }
  })
  const bar = db => Math.max(0, Math.min(100, (db + 90) * 100 / 90))
  const dir = a?.direction_deg
  return html`
    <div class="kexp"><${Switch} on=${open} label=${t('kinect_mic')} onChange=${toggle} />
      <div><div>${t('kinect_mic')}</div><div class="muted small">${a && !a.firmware_file && !live ? t('kinect_mic_nofw') : t('kinect_mic_hint')}</div></div></div>
    ${live && html`<div class="kmic">
      ${a.mics_dbfs.map((db, i) => html`<div class="kmicrow"><span class="muted small">${i + 1}</span>
        <div class="kmicbar"><i style=${`width:${bar(db)}%`} /></div><span class="small">${fmt(db)} dB</span></div>`)}
      <div class="muted small">${a.rate_hz} Hz · peak ${fmt(a.peak_dbfs)} dBFS · ${t('kinect_mic_dir')}
        ${dir != null ? `${dir < 0 ? '◀' : '▶'} ${fmt(Math.abs(dir))}°` : '–'}</div>
    </div>`}
    ${live && html`<${KinectHear} unit=${unit} />`}`
}

/**
 * What the mics hear (plan kinect-sound 1.4): claps, voices and (optionally) other sounds with their
 * direction, from /api/kinect/audio/events. A fan seen from above with the Kinect at the bottom: the
 * last few seconds as fading dots, plus a short list (a voice = one row from start to end). Grey =
 * flagged `source` (a busy direction: probably a TV/music speaker). Only events, never audio.
 */
export const HEAR_FADE_MS = 6000
export const median = a => { if (!a.length) return null; const s = [...a].sort((x, y) => x - y); return s[s.length >> 1] }
export const azText = az => az == null ? '–' : `${az < 0 ? '◀' : '▶'} ${fmt(Math.abs(az))}°`

export function KinectHear({ unit }) {
  const [view, setView] = useState({ items: [], dots: [], front: null })
  const [others, setOthers] = useState(false)
  useEffect(() => {
    let stop = false, since = 0, cur = null
    let items = [], dots = []
    ;(async () => {
      while (!stop) {
        if (!document.hidden) {
          const r = await api(on(unit, '/api/kinect/audio/events') + '?since=' + since).catch(() => null)
          if (stop) break
          if (r && Array.isArray(r.events)) {
            if (r.last_seq != null && r.last_seq < since) { since = 0; cur = null; continue } // agent restarted
            const now = Date.now()
            for (const e of r.events) {
              const ev = { ...e, at: now - (e.age_ms || 0) }
              const az = e.no_dir ? null : e.az_deg ?? null
              if (e.kind === 'voice_start' || (e.kind === 'voice' && !cur)) {
                cur = { kind: 'voice', at: ev.at, az: [], n: 0, src: 0, live: true }
                items = [cur, ...items]
              }
              if (e.kind === 'voice') {
                cur.n++
                if (e.source) cur.src++
                if (az != null) cur.az.push(az)
                dots.push({ ...ev, az })
              } else if (e.kind === 'voice_end') {
                if (cur) { cur.live = false; cur.end = ev.at; cur = null }
              } else if (e.kind === 'clap' || e.kind === 'onset') {
                items = [{ ...ev, az }, ...items]
                dots.push({ ...ev, az })
              }
            }
            since = r.seq ?? since
            items = items.slice(0, 40)
            dots = dots.filter(d => now - d.at < HEAR_FADE_MS)
            setView({ items: [...items], dots: [...dots], front: r.front || null, now })
          }
        }
        await sleep(400)
      }
    })()
    return () => { stop = true }
  }, [unit])

  const { items, dots, front, now = Date.now() } = view
  const shown = items.filter(i => others || i.kind !== 'onset').slice(0, 12)
  // fan: Kinect at (0,0), az 0 straight ahead (up), negative az to the left like the arrow above
  const P = (az, r) => [r * Math.sin(az * Math.PI / 180), -r * Math.cos(az * Math.PI / 180)]
  const R = { clap: 88, voice: 62, onset: 38 }
  const c = front?.counts || {}
  return html`
    <div class="ksec">${t('kinect_hear')}</div>
    <div class="muted small">${t('kinect_hear_hint')}</div>
    <div class="khear">
      <svg class="khearfan" viewBox="-108 -104 216 112" aria-hidden="true">
        <path class="kfan" d="M0 0 L-100 0 A100 100 0 0 1 100 0 Z" />
        ${[-45, 0, 45].map(a => { const [x, y] = P(a, 100); return html`<line class="kfanline" x1="0" y1="0" x2=${x} y2=${y} />` })}
        ${[-45, 45].map(a => { const [x, y] = P(a, 104); return html`<text class="kfantxt" x=${x} y=${y} text-anchor="middle">${azText(a)}</text>` })}
        ${dots.filter(d => d.az != null && (others || d.kind !== 'onset')).map(d => {
          const [x, y] = P(d.az, R[d.kind] || 50)
          const op = Math.max(0, 1 - (now - d.at) / HEAR_FADE_MS)
          return html`<circle class=${'kdot k' + d.kind + (d.source ? ' ksrc' : '')} cx=${x} cy=${y}
            r=${d.kind === 'clap' ? 7 : d.kind === 'voice' ? 4 : 3} style=${`opacity:${op.toFixed(2)}`} />`
        })}
        <rect class="kbox" x="-14" y="-5" width="28" height="9" rx="3" />
      </svg>
      <div class="khearside">
        <div class=${'pill' + (front?.voice ? ' on' : '')}>${front?.voice ? t('kinect_hear_speaking') : t('kinect_hear_quiet')}</div>
        ${front?.level_db != null && front?.floor_db != null && html`<div class="muted small">
          ${t('kinect_hear_level', fmt(front.level_db - front.floor_db))}</div>`}
        <div class="muted small">${t('kinect_hear_counts', c.clap ?? 0, c.voice_start ?? 0)}</div>
        <div class="kexp"><${Switch} on=${others} label=${t('kinect_hear_others')} onChange=${setOthers} />
          <div class="small">${t('kinect_hear_others')}</div></div>
      </div>
    </div>
    <div class="kheartab">
      ${shown.length === 0 && html`<div class="muted small">${t('kinect_hear_none')}</div>`}
      ${shown.map(i => {
        const ago = Math.max(0, Math.round((now - i.at) / 1000))
        if (i.kind === 'voice') {
          const src = i.n > 0 && i.src * 2 > i.n
          const dur = ((i.live ? now : i.end) - i.at) / 1000
          return html`<div class=${'kheardrow' + (src ? ' ksrc' : '')}>
            <span class="kvoice">${t('kinect_hear_voice')}</span><span>${azText(median(i.az))}</span>
            <span class="muted small">${i.live ? t('kinect_hear_now') : fmt(dur, 1) + ' s'}${src ? ' · ' + t('kinect_hear_speaker') : ''}</span>
            <span class="muted small">${t('kinect_hear_ago', ago)}</span></div>`
        }
        return html`<div class=${'kheardrow' + (i.source ? ' ksrc' : '')}>
          <span class=${i.kind === 'clap' ? 'kclap' : 'muted'}>${t(i.kind === 'clap' ? 'kinect_hear_clap' : 'kinect_hear_onset')}</span>
          <span>${azText(i.az)}</span>
          <span class="muted small">${fmt(i.peak_dbfs)} dBFS · ${fmt(i.score, 2)}${i.source ? ' · ' + t('kinect_hear_speaker') : ''}</span>
          <span class="muted small">${t('kinect_hear_ago', ago)}</span></div>`
      })}
    </div>`
}

/** Kinect -> projector calibration: automatic (projected stripes), or dots + a hand on each (fallback). */
export function KinectCalib({ unit, run, toast }) {
  const c = usePoll('/api/u/' + encodeURIComponent(unit) + '/api/kinect/calibrate', 1000)
  const ses = c?.session
  const active = ses && ses.phase !== 'done' && ses.phase !== 'failed'
  const call = (arg, okMsg) => run(async () => {
    try { const r = await post('/api/u/' + encodeURIComponent(unit) + '/api/kinect/calibrate' + arg); if (r?.error) throw new Error(r.error); if (okMsg) toast(okMsg) }
    catch (e) { toast(e.message, true); throw e }
  })
  const mdl = c?.model
  return html`
    <div class="ksec">${t('kinect_calib')}</div>
    <div class="muted small">${t('kinect_calib_hint')}</div>
    <div class="muted small">${mdl ? t('kinect_calib_ok', fmt(mdl.error_pct, 1), fmt(mdl.points))
      + (mdl.projector_m ? ` · ${t('kinect_calib_proj')} ${fmt(mdl.projector_m, 2)} m` : mdl.kind === 'kinect_beside_projector' ? ` · ${t('kinect_calib_beside')}` : '')
      : t('kinect_calib_none')}</div>
    ${mdl?.partial && html`<div class="muted small">${t('kinect_calib_partial')}</div>`}
    ${mdl && html`<div class=${c.stale ? 'kerr' : 'muted small'}>${t(c.stale ? 'kinect_calib_row_stale' : 'kinect_calib_row_ok')}${c.check?.verdict
      ? ` · ${t('kinect_calib_last_check')}: ${c.check.verdict}${c.check.median_pct != null ? ` (${fmt(c.check.median_pct, 1)} %, ${c.check.spots})` : ''}` : ''}</div>`}
    ${active && html`<div class="small">${t('kinect_calib_phase_' + ses.phase)}${ses.progress ? ` · ${Math.round(ses.progress * 100)} %` : ''}${ses.signal != null ? ` · ${t('kinect_calib_signal')} ${fmt(ses.signal, 0)}` : ''}</div>`}
    ${ses?.phase === 'failed' && ses.error && html`<div class="kerr">${ses.error}</div>`}
    ${ses?.phase === 'done' && ses.error_cm != null && html`<div class="muted small">${t('kinect_calib_auto_ok', fmt(ses.error_cm, 1))}</div>`}
    ${ses?.phase === 'done' && ses.note && html`<div class="muted small">${ses.note}</div>`}
    <div class="row">
      ${active ? html`<button class="btn small" onClick=${() => call('?cancel=1')}>${t('kinect_calib_cancel')}</button>`
        : html`<button class="btn small" onClick=${() => call('', t('kinect_calib_started'))}>${t('kinect_calib_start')}</button>
          <button class="btn small" onClick=${() => call('?mode=wall', t('kinect_calib_started'))}>${t('kinect_calib_wall_only')}</button>`}
      ${mdl && !active && html`<button class="btn small" onClick=${() => call('?mode=check')}>${t('ux_quick_check')}</button><button class="btn small" onClick=${() => call('?clear=1')}>${t('kinect_calib_clear')}</button>`}
    </div>`
}

/** D4 placement: wall, position along it, yaw, mirror (cluster keys kinect.<unit>). */
export function KinectPlace({ unit, k, run, toast }) {
  const sp = k.spot
  const place = args => run(async () => {
    try { const r = await post(on(unit, '/api/kinect/place') + '?' + q(args)); if (r?.error) throw new Error(r.error) }
    catch (e) { toast(e.message, true); throw e }
  })
  return html`
    <div class="ksec">${t('kinect_place')}</div>
    <div class="muted small">${t('kinect_place_hint')}</div>
    <${Seg} small value=${sp?.wall || ''} onChange=${w => place({ wall: w })}
      options=${['left', 'front', 'right', 'back'].map(w => [w, wallName(w)])} />
    ${sp ? html`
      <label class="pqrow"><span>${t('kinect_along')} %</span>
        <${Slider} value=${Math.round(sp.pos * 100)} min=${0} max=${100} onSave=${v => place({ pos: v / 100 })} /></label>
      <label class="pqrow"><span>${t('kinect_yaw')} °</span>
        <${Slider} value=${Math.round(sp.yaw)} min=${-90} max=${90} onSave=${v => place({ yaw: v })} /></label>
      <div class="kexp"><${Switch} on=${!!sp.mirror} label=${t('kinect_mirror')} onChange=${v => place({ mirror: v ? 1 : 0 })} />
        <div>${t('kinect_mirror')}</div></div>`
      : html`<div class="muted small">${t('kinect_unplaced')}</div>`}`
}

export function KinectCard({ unit, k, wall, toast }) {
  const [kind, setKind] = useState('depth')
  const [fps, setFps] = useState(2)
  const [overlay, setOverlay] = useState(true)
  const [st, run] = useSave()
  const name = wall?.name || unit
  const s = k.settings || {}
  const people = !!s.kinect_exp_people || !!s.kinect_exp_posture
  const blocked = k.status === 'blocked'
  const usable = !blocked && k.enabled && k.status !== 'no_service' && k.status !== 'no_probe'
  const set = args => run(async () => {
    const r = await api(on(unit, '/api/settings'), { method: 'POST', body: args })
    if (r?.error) { toast(r.error, true); throw new Error(r.error) }
  })
  const act = (path, okMsg) => run(async () => {
    try { const r = await post(on(unit, path)); if (r?.error) throw new Error(r.error); toast(okMsg || (r?.mount_h_m ? `${t('kinect_mount_h')}: ${r.mount_h_m} m` : t('web_done'))) }
    catch (e) { toast(e.message, true); throw e }
  })
  const m = k.mount
  const pill = KSTATUS_PILL[k.status] || ''
  return html`<div class="card kcard wide" style=${`--accent:${accentVar(wall?.wall ?? 0)}`}>
    <div class="khead">
      <span class="wbnum">${(wall?.wall ?? 0) + 1}</span>
      <div class="kname"><div>${name}</div><div class="muted small">Kinect ${k.model || ''}${k.audio_fw ? ' · audio ' + k.audio_fw : ''}</div></div>
      <span class=${'pill ' + pill}>${has('kinect_st_' + k.status) ? t('kinect_st_' + k.status) : k.status}</span>
      <${SaveMark} state=${st} />
      <${Switch} on=${!!k.enabled} label=${t('cs_kinect_enabled')} onChange=${v => set({ kinect_enabled: v ? 'true' : 'false' })} />
    </div>

    ${blocked && html`<div class="kblock">
      <b>${t('kinect_blocked_title')}</b>
      <p>${t('kinect_blocked_text')}</p>
      <pre>adb shell setprop persist.sys.usb0device 0</pre>
      <p class="muted small">${t('kinect_blocked_cost')}</p>
    </div>`}
    ${k.error && !blocked && html`<div class="kerr">${k.error}</div>`}
    ${k.manual && html`<div class="row"><span class="muted small">kinect_test.sh / manual session</span>
      <button class="btn small" onClick=${() => act('/api/kinect/release')}>release</button></div>`}

    ${usable && html`<div class="kbody">
      <div class="kleft">
        <div class="row">
          <${Seg} small value=${kind} onChange=${setKind} options=${[['depth', t('kinect_view_depth')], ['ir', t('kinect_view_ir')], ['rgb', t('kinect_view_rgb')], ['off', t('kinect_view_off')]]} />
          <${Seg} small value=${fps} onChange=${setFps} options=${[[1, '1'], [2, '2'], [5, '5']]} />
          <span class="muted small">fps</span>
          ${people && html`<label class="row small"><${Switch} on=${overlay} label=${t('kinect_overlay')} onChange=${setOverlay} />${t('kinect_overlay')}</label>`}
        </div>
        ${kind !== 'off' ? html`<${KinectView} unit=${unit} kind=${kind} fps=${fps} overlay=${overlay && people} />`
          : html`<div class="kview"><div class="kwait">${t('kinect_view_off')}</div></div>`}
      </div>

      <div class="kright">
        <div class="ksec">${t('kinect_health')}</div>
        <div class="kstats">
          <div><span class="k">depth</span><span class="v">${fmt(k.depth_fps, 1)}<small>fps</small></span></div>
          ${k.video && k.video !== 'none' ? html`<div><span class="k">${k.video === 'ir' ? t('kinect_view_ir') : k.video === 'rgb' ? t('kinect_view_rgb') : k.video}</span><span class="v">${fmt(k.video_fps, 1)}<small>fps</small></span></div>`
            : html`<div><span class="k">${t('kinect_people')}</span><span class="v">${k.people ? fmt(k.people.count) : '–'}</span></div>`}
          <div><span class="k">CPU</span><span class="v">${fmt(k.cpu_pct)}<small>%</small></span></div>
          <div><span class="k">°C</span><span class="v">${fmt(k.cpu_c)}</span></div>
        </div>
        <div class="muted small">USB ${k.usb_role || '?'}${k.reopens ? ` · reopened ${fmt(k.reopens)}×` : ''} · ${t('kinect_coverage')} ${k.coverage ? k.coverage.valid_pct + ' %' : '–'}</div>

        <div class="ksec">${t('kinect_mount')}</div>
        <label class="pqrow"><span>${t('cs_kinect_tilt')}</span>
          <${Slider} value=${s.kinect_tilt ?? 0} min=${-27} max=${27} onSave=${v => set({ kinect_tilt: v })} /></label>
        <div class="muted small">${t('kinect_pitch')} ${m ? fmt(m.pitch_deg, 1) + '°' : '–'} · ${t('kinect_roll')} ${m ? fmt(m.roll_deg, 1) + '°' : '–'}
          · ${t('kinect_mount_h')} ${k.people?.mount_h_m > 0.5 ? fmt(k.people.mount_h_m, 2) + ' m' : '–'}</div>
        <div class="muted small">${t('kinect_bg_' + (k.people?.background || 'none'))} · ${t('kinect_learn_hint')}</div>
        <div class="row">
          <button class="btn small" title=${t('kinect_learn_hint')} onClick=${() => act('/api/kinect/learn', t('kinect_learn_hint'))}>${t('kinect_learn')}</button>
          <button class="btn small" onClick=${() => act('/api/kinect/forget')}>${t('kinect_forget')}</button>
          <button class="btn small" onClick=${() => act('/api/kinect/floor')}>${t('kinect_floor')}</button>
        </div>

        <div class="ksec">${t('kinect_lab')}</div>
        ${[['kinect_exp_people', 'note_kinect_exp_people'], ['kinect_exp_posture', 'note_kinect_exp_posture'],
          ['kinect_exp_walls', 'note_kinect_exp_walls']].map(([key, note]) => html`
          <div class="kexp"><${Switch} on=${!!s[key]} label=${t('cs_' + key)} onChange=${v => set({ [key]: v ? 'true' : 'false' })} />
            <div><div>${t('cs_' + key)}</div><div class="muted small">${t(note)}</div></div></div>`)}
        ${people && html`
          <${KinectPeople} unit=${unit} posture=${!!s.kinect_exp_posture} walls=${!!s.kinect_exp_walls} />`}
        ${s.kinect_exp_walls && k.near && Object.keys(k.near).length > 0 && html`<div class="muted small">${t('kinect_near')}:
          ${Object.entries(k.near).map(([w, n]) => `${wallName(w)} ${n}`).join(' · ')}</div>`}
        <div class="ksec">${t('kinect_fx')}</div>
        <label class="pqrow"><span>${t('cs_kinect_interactive')}</span>
          <${Seg} small value=${s.kinect_interactive || 'off'} options=${['off', 'costumes', 'mirror', 'fire', 'snow', 'jump', 'area', 'debug'].map(o => [o, t('kinect_interactive_' + o)])}
            onChange=${v => set({ kinect_interactive: v })} /></label>
        <div class="muted small">${t('note_kinect_interactive')}</div>
        ${(s.kinect_interactive === 'debug' || s.kinect_interactive === 'area') && html`<div class="muted small">${t('kinect_lab_legend')}</div>`}
        <${KinectCalib} unit=${unit} run=${run} toast=${toast} />
        ${[['kinect_costume_all', 'note_kinect_costume_all'], ['kinect_gestures', 'note_kinect_gestures'],
          ['kinect_presence', 'note_kinect_presence'], ['kinect_calib_check', 'note_kinect_calib_check']].map(([key, note]) => html`
          <div class="kexp"><${Switch} on=${s[key] === true || s[key] === 'true'} label=${t('cs_' + key)} onChange=${v => set({ [key]: v ? 'true' : 'false' })} />
            <div><div>${t('cs_' + key)}</div><div class="muted small">${t(note)}</div></div></div>`)}
        ${k.presence && html`<div class="muted small">${t('cs_kinect_presence')}: ${k.presence.present ? t('kinect_present') + ' (' + fmt(k.presence.count) + ')' : t('kinect_absent')}</div>`}
        <div class="ksec">${t('kinect_camera')}</div>
        <div class="kexp"><${Switch} on=${s.kinect_camera === true || s.kinect_camera === 'true'} label=${t('cs_kinect_camera')} onChange=${v => set({ kinect_camera: v ? 'true' : 'false' })} />
          <div><div>${t('cs_kinect_camera')}</div><div class="muted small">${t('note_kinect_camera')}</div></div></div>
        ${(s.kinect_camera === true || s.kinect_camera === 'true') && html`<div class="muted small">${k.stream_clients > 0
          ? t('kinect_camera_live', fmt(k.stream_fps, 1), fmt((k.stream_age_ms || 0) / 1000, 1))
          : t('kinect_camera_idle')}</div>`}
        ${(s.kinect_camera === true || s.kinect_camera === 'true') && html`<div class="muted small">${k.rtsp && k.rtsp.clients > 0
          ? t('kinect_rtsp_live', fmt(k.rtsp.clients), fmt((k.h264 || {}).fps, 1), fmt((k.h264 || {}).kbps))
          : t('kinect_rtsp_idle')}</div>`}
        ${(s.kinect_camera === true || s.kinect_camera === 'true') && html`<div class="muted small">${!k.frigate || !k.frigate.configured
          ? t('kinect_frigate_off')
          : k.frigate.last_error
            ? t('kinect_frigate_error', k.frigate.last_error)
            : t('kinect_frigate_ok', k.frigate.camera, k.frigate.url)}</div>`}
        <${KinectMic} unit=${unit} run=${run} toast=${toast} />

        <${KinectPlace} unit=${unit} k=${k} run=${run} toast=${toast} />
      </div>
    </div>`}
  </div>`
}

// ---- Merged view (D6, plan 6.1): the room from above, people from every placed Kinect ----------------
// Floor frame as in core/kinect/KinectPlace.kt: front wall y = 0 (drawn at the top), x from the left
// wall to the right wall, metres. Driven by small JSON polls (/api/kinect/room per unit), no images.

export const KIN = { front: [0, 1], back: [0, -1], left: [1, 0], right: [-1, 0] }
export function onWall(R, wall, pos) {
  return wall === 'front' ? [pos * R.w, 0] : wall === 'right' ? [R.w, pos * R.d]
    : wall === 'back' ? [R.w - pos * R.w, R.d] : [0, R.d - pos * R.d]
}
export function facing(sp) {
  const n = KIN[sp.wall], r = [-n[1], n[0]], a = sp.yaw * Math.PI / 180
  return [n[0] * Math.cos(a) + r[0] * Math.sin(a), n[1] * Math.cos(a) + r[1] * Math.sin(a)]
}
export function mergePts(pts) {
  const g = []
  for (const p of pts) {
    const h = g.find(x => x.some(o => Math.hypot(o.x - p.x, o.y - p.y) < 0.4))
    h ? h.push(p) : g.push([p])
  }
  return g.map(x => ({ x: x.reduce((s, o) => s + o.x, 0) / x.length, y: x.reduce((s, o) => s + o.y, 0) / x.length, n: x.length,
    units: [...new Set(x.map(o => o.unit))], o: x[0] }))
}

export function RoomPoll({ unit, onData }) {
  const r = usePoll(on(unit, '/api/kinect/room'), 1000)
  useEffect(() => { onData(unit, r) }, [r])
  return null
}

export function KinectMerged({ units, kinects, walls, toast }) {
  const R = units.map(u => kinects[u]?.room).find(Boolean) || { w: 4, d: 4 }
  const [data, setData] = useState({})
  const onData = useCallback((u, r) => setData(d => ({ ...d, [u]: r })), [])
  const placed = units.filter(u => kinects[u]?.spot)
  const live = placed.filter(u => kinects[u]?.experiments?.includes?.('people') || kinects[u]?.settings?.kinect_exp_people || kinects[u]?.settings?.kinect_exp_walls)
  const pts = live.flatMap(u => (data[u]?.people || []).map(p => ({ ...p, unit: u })))
  const merged = mergePts(pts)
  const [st, run] = useSave()
  const setRoom = args => run(async () => {
    const u = units[0]
    try { const r = await post(on(u, '/api/kinect/place') + '?' + q(args)); if (r?.error) throw new Error(r.error) }
    catch (e) { toast(e.message, true); throw e }
  })
  const M = 0.4, S = 100
  const vb = `${-M * S} ${-M * S} ${(R.w + 2 * M) * S} ${(R.d + 2 * M) * S}`
  const color = u => accentVar(walls.find(w => w.unit_id === u)?.wall ?? 0)
  const roomDoc = usePoll('/api/room', 15000)
  const projOn = w => (roomDoc?.projectors || []).filter(x => x.surface === w)
    .map(x => (walls.find(y => y.unit_id === x.unit_id)?.wall ?? 0) + 1)
  const labels = { front: [R.w / 2, -0.15], back: [R.w / 2, R.d + 0.28], left: [-0.28, R.d / 2], right: [R.w + 0.28, R.d / 2] }
  return html`<div class="card wide kmerged">
    <div class="khead"><div class="kname"><div>${t('kinect_merged')}</div><div class="muted small">${t('kinect_merged_hint')}</div></div>
      <${SaveMark} state=${st} /></div>
    ${live.map(u => html`<${RoomPoll} key=${u} unit=${u} onData=${onData} />`)}
    <div class="row">
      <label class="pqrow"><span>${t('kinect_room_w')} (m)</span>
        <input type="number" min="1" max="20" step="0.1" value=${R.w} onChange=${e => setRoom({ room_w: e.target.value })} /></label>
      <label class="pqrow"><span>${t('kinect_room_d')} (m)</span>
        <input type="number" min="1" max="20" step="0.1" value=${R.d} onChange=${e => setRoom({ room_d: e.target.value })} /></label>
    </div>
    <svg class="kmap" viewBox=${vb}>
      <rect class="floor" x="0" y="0" width=${R.w * S} height=${R.d * S} />
      ${Object.entries(labels).map(([w, [x, y]]) => html`<text class="wl" x=${x * S} y=${y * S} text-anchor="middle"
        transform=${w === 'left' || w === 'right' ? `rotate(-90 ${x * S} ${y * S})` : ''}>${wallName(w)}${projOn(w).length ? ' · ' + projOn(w).join(', ') : ''}</text>`)}
      ${placed.map(u => { const sp = kinects[u].spot, o = onWall(R, sp.wall, sp.pos), f = facing(sp)
        const h = 28.5 * Math.PI / 180, L = 4.0
        const rot = (v, a) => [v[0] * Math.cos(a) - v[1] * Math.sin(a), v[0] * Math.sin(a) + v[1] * Math.cos(a)]
        const a1 = rot(f, h), a2 = rot(f, -h)
        return html`<g style=${`--c:${color(u)}`}>
          <polygon class="cone" points=${`${o[0] * S},${o[1] * S} ${(o[0] + a1[0] * L) * S},${(o[1] + a1[1] * L) * S} ${(o[0] + a2[0] * L) * S},${(o[1] + a2[1] * L) * S}`} />
          <rect class="kin" x=${o[0] * S - 12} y=${o[1] * S - 12} width="24" height="24" rx="5" />
          <text class="kn" x=${o[0] * S} y=${o[1] * S + 5} text-anchor="middle">${(walls.find(w => w.unit_id === u)?.wall ?? 0) + 1}</text></g>` })}
      ${merged.map(p => { const near = p.o.nearest, d = p.o.walls?.[near]
        const w = near === 'front' ? [p.x, 0] : near === 'back' ? [p.x, R.d] : near === 'left' ? [0, p.y] : [R.w, p.y]
        return html`<g style=${`--c:${color(p.units[0])}`}>
          ${near && html`<line class="dl" x1=${p.x * S} y1=${p.y * S} x2=${w[0] * S} y2=${w[1] * S} />
            <text class="dt" x=${(p.x + w[0]) / 2 * S + 6} y=${(p.y + w[1]) / 2 * S - 6}>${fmt(d, 2)} m</text>`}
          <circle class=${'pp' + (p.units.length > 1 ? ' both' : '')} cx=${p.x * S} cy=${p.y * S} r="16" />
          ${p.o.posture && html`<text class="dt" x=${p.x * S} y=${p.y * S + 34} text-anchor="middle">${t('posture_' + p.o.posture)}</text>`}</g>` })}
    </svg>
    <div class="muted small">${t('kinect_people')}: ${merged.length}${placed.length < units.length ? ` · ${units.length - placed.length} ${t('kinect_unplaced')}` : ''}</div>
  </div>`
}

export function Kinect({ cluster, kinects, toast }) {
  const walls = (cluster?.walls || []).slice().sort((a, b) => (a.wall ?? 99) - (b.wall ?? 99))
  const units = walls.map(w => w.unit_id).filter(u => kinectShown(kinects[u]))
  // Built-in cameras (CH6): every projector that reports one, from its member entry.
  const builtIn = walls.filter(w => (w.cams || []).includes('projector'))
  return html`
    <div class="top"><h1>${t('web_pg_sensors')}</h1></div>
    <p class="muted">${t('kinect_hint')}</p>
    <div class="planhint"><span>${t('web_sensors_from_plan')}</span>
      <a class="btn small" href="#/room/plan?tab=devices">${t('web_pg_plan3d')} ›</a></div>
    ${units.length === 0 ? html`<p class="muted">${t('kinect_none')}</p>`
      : html`<div class="grid setgrid">
          <${KinectMerged} units=${units} kinects=${kinects} walls=${walls} toast=${toast} />
          ${units.map(u => html`<${KinectCard} key=${u} unit=${u} k=${kinects[u]}
          wall=${walls.find(w => w.unit_id === u)} toast=${toast} />`)}</div>`}
    ${builtIn.length > 0 && html`<h2>${t('cam_builtin_title')}</h2><p class="muted">${t('cam_builtin_hint')}</p>
      <div class="grid setgrid">${builtIn.map(w => html`<section class="card" key=${w.unit_id} style=${`--accent:${accentVar(w.wall ?? 0)}`}>
        <h3>${w.name}</h3><${BuiltInView} unit=${w.unit_id} /></section>`)}</div>`}`
}
