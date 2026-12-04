import { html, useState, useEffect, useRef } from '../../vendor/preact-htm.js'
import { api, on, post, q } from '../core/api.js'
import { has, t } from '../core/i18n.js'
import { Icon } from '../core/ui.js'

// ---- Remote: the phone as a remote (phone-remote plan v2, S2) -----------------------------------
// A normal touch page, not a D-pad only: the rail picks the wall the keys go to (tap the power
// icon to turn that projector off), the pad sends the same keys the IR remote does, and the strip
// says what is running. The keys are relayed by the wall that answers, so the phone talks to one
// unit only. All of it works in a phone browser, with nothing to install.

export const Chev = ({ d, size = 30 }) => html`<svg width=${size} height=${size} viewBox="0 0 24 24" fill="none"
  stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d=${d} /></svg>`
export const CHEV = { up: 'M6 15l6-6 6 6', down: 'M6 9l6 6 6-6', left: 'M15 6l-6 6 6 6', right: 'M9 6l6 6-6 6' }

/** What plays on [unit] (the phone's media keys): nothing when no session is active. */
export function MediaBar({ toast, unit }) {
  const [m, setM] = useState(null)
  const load = () => api(on(unit, '/api/media')).then(setM).catch(() => setM(null))
  useEffect(() => { load(); const id = setInterval(() => { if (!document.hidden) load() }, 5000); return () => clearInterval(id) }, [unit])
  if (!m?.access) return null
  const s = (m.sessions || [])[0]
  if (!s) return null
  const act = async a => {
    try { await post(on(unit, '/api/media?' + q({ action: a, package: s.package }))); load() }
    catch (e) { toast(e.message, true) }
  }
  return html`<div class="media">
    <div class="mrow">
      <div class="mtxt"><div class="mt">${s.title || s.app || s.package}</div>
        <div class="ma">${[s.artist, s.app].filter(Boolean).join(' · ')}</div></div>
      <div class="mctl">
        <button class="btn small" disabled=${!s.can_prev} onClick=${() => act('prev')} title=${t('web_media_prev')}><${Chev} d=${CHEV.left} size=${18} /></button>
        <button class="btn small primary" onClick=${() => act('toggle')} title=${t('web_media_play')}>
          ${s.playing ? html`<span class="pz">❚❚</span>` : html`<${Chev} d="M8 5l11 7-11 7z" size=${18} />`}</button>
        <button class="btn small" disabled=${!s.can_next} onClick=${() => act('next')} title=${t('web_media_next')}><${Chev} d=${CHEV.right} size=${18} /></button>
        <button class="btn small" onClick=${() => act('stop')} title=${t('web_media_stop')}>■</button>
      </div>
    </div>
    ${s.dur_ms > 0 && html`<div class="mbar"><i style=${`width:${Math.min(100, 100 * (s.pos_ms || 0) / s.dur_ms)}%`} /></div>`}
  </div>`
}

/** [unit]'s volume (volume plan v1): a slider that follows the finger, and the remote's own steps. */
export function VolumeBar({ toast, unit }) {
  const [v, setV] = useState(null)
  const drag = useRef(false)
  const load = () => unit && api(on(unit, '/api/volume')).then(r => { if (!drag.current) setV(r.volume) }).catch(() => setV(null))
  useEffect(() => { setV(null); load(); const id = setInterval(() => { if (!document.hidden) load() }, 4000); return () => clearInterval(id) }, [unit])
  const send = async query => {
    try { const r = await post(on(unit, '/api/volume?' + q(query))); setV(r.volume) } catch (e) { toast(e.message, true) }
  }
  // At most one call in flight while dragging; the last position always goes out.
  const live = useRef({ busy: false, next: null })
  const slide = async n => {
    setV(n); const s = live.current
    if (s.busy) { s.next = n; return }
    s.busy = true
    try { await post(on(unit, '/api/volume?' + q({ volume: n }))) } catch (e) { toast(e.message, true) }
    s.busy = false
    if (s.next != null) { const m = s.next; s.next = null; slide(m) }
  }
  if (!unit || v == null) return null
  return html`<div class="volrow">
    <button class="btn small" onClick=${() => send({ step: 'down' })} aria-label=${t('web_volume_down')}>−</button>
    <label class="vol"><span>${t('cs_volume')}</span>
      <input type="range" min="0" max="100" step="1" value=${v} aria-label=${t('cs_volume')}
        onPointerDown=${() => { drag.current = true }} onPointerUp=${() => { drag.current = false }}
        onInput=${e => slide(+e.target.value)} />
      <b>${v}</b></label>
    <button class="btn small" onClick=${() => send({ step: 'up' })} aria-label=${t('web_volume_up')}>+</button>
  </div>`
}

export function Remote({ toast }) {
  const [room, setRoom] = useState(null)
  const [busy, setBusy] = useState('')
  const load = () => api('/api/remote/room').then(setRoom).catch(() => {})
  useEffect(() => {
    load()
    const id = setInterval(() => { if (!document.hidden) load() }, 4000)
    const f = () => load()
    addEventListener('polyorama-room', f)
    return () => { clearInterval(id); removeEventListener('polyorama-room', f) }
  }, [])
  const key = async k => {
    setBusy(k)
    try {
      const r = await post('/api/remote/key?' + q({ key: k }))
      if (r && r.ok === false) toast(r.result || k, true)
    } catch (e) { toast(e.message, true) } finally { setBusy(''); load() }
  }
  const point = async wall => { try { await post('/api/remote/target?' + q({ wall })); load() } catch (e) { toast(e.message, true) } }
  const power = async u => {
    const lit = !!u.lamp?.on
    try {
      const r = await post(on(u.unit, '/api/power?' + q({ state: lit ? 'standby' : 'wake' })))
      toast(`${u.name || u.unit}: ${r?.result || ''}`, !r?.ok)
    } catch (e) { toast(e.message, true) }
    load()
  }
  if (!room) return html`<div class="top"><h1>${t('web_nav_remote')}</h1></div><p class="muted">…</p>`
  const units = room.units || []
  const tgt = units.find(u => u.wall === room.target)
  const cur = units.find(u => u.wall === room.active)
  const running = room.running ? (has('scene_' + room.running) ? t('scene_' + room.running) : room.running) : t('web_remote_nothing')
  return html`
    <div class="top"><h1>${t('web_nav_remote')}</h1>
      <span class=${'live' + (room.menu ? ' on' : '')}><i />${room.menu ? t('web_remote_menu') : t('web_remote_quiet')}</span></div>
    <p class="sub">${t('web_remote_hint')}</p>
    <div class="rail">${units.map(u => html`
      <div class=${'chip' + (u.wall === room.target ? ' on' : '') + (u.online ? '' : ' off')} style=${`--accent:${u.accent}`}>
        <button class="chipselect" disabled=${!u.online} onClick=${() => point(u.wall)} aria-pressed=${u.wall === room.target}>
          <span class="n">${u.wall + 1}</span><span class="nm">${u.name || u.unit.slice(0, 6)}</span></button>
        <button class="projectorpower" disabled=${!u.online || !u.lamp} aria-label=${(u.lamp?.on ? t('act_standby') : t('act_wake')) + ' · ' + u.name}
          onClick=${() => power(u)}><${Icon} name="POWER" size=${18} /></button>
      </div>`)}</div>
    <div class="padwrap">
      <div class="pad">
        <button class="k up" disabled=${!!busy} onClick=${() => key('up')} aria-label=${t('web_remote_up')}><${Chev} d=${CHEV.up} /></button>
        <button class="k left" disabled=${!!busy} onClick=${() => key('left')} aria-label=${t('web_remote_left')}><${Chev} d=${CHEV.left} /></button>
        <button class="k ok" disabled=${!!busy} onClick=${() => key('ok')}>${t('web_remote_ok')}</button>
        <button class="k right" disabled=${!!busy} onClick=${() => key('right')} aria-label=${t('web_remote_right')}><${Chev} d=${CHEV.right} /></button>
        <button class="k down" disabled=${!!busy} onClick=${() => key('down')} aria-label=${t('web_remote_down')}><${Chev} d=${CHEV.down} /></button>
      </div>
      <div class="keys">
        <button class="btn" onClick=${() => key('back')}>${t('web_remote_back')}</button>
        <button class="btn" onClick=${() => key('home')}>${t('web_remote_home')}</button>
        <button class="btn" onClick=${() => key('menu')}>${t('ux_menu')}</button>
      </div>
      <${VolumeBar} toast=${toast} unit=${tgt?.unit} />
    </div>
    <div class="card nowcard">
      <div class="nowline"><b>${t('web_remote_now')}</b> · ${running} · ${t('web_remote_target')} ${tgt ? `${tgt.wall + 1} · ${tgt.name || tgt.unit}` : '–'}${cur ? ` · ${t('web_remote_active')} ${cur.wall + 1}` : ''}</div>
      <${MediaBar} toast=${toast} unit=${tgt?.unit} />
    </div>`
}
