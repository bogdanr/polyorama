import { html, useState, useEffect } from '../../vendor/preact-htm.js'
import { api, on, post, q } from '../core/api.js'
import { roomAction, report } from '../core/context.js'
import { Icon, accentVar } from '../core/ui.js'
import { t } from '../core/i18n.js'
import { MediaBar } from './remote.js'

export function useNow(unit) {
  const [now, setNow] = useState(null)
  useEffect(() => {
    let dead = false
    // The catalogue (30 KB) only when what plays changes, not with every 5 s look (web load plan WL2).
    let known = { id: undefined, item: undefined }
    const load = async () => {
      if (document.hidden) return
      try {
        const room = await api(on(unit, '/api/remote/room'))
        if (room?.running !== known.id) {
          const catalog = room?.running ? await api(on(unit, '/api/catalog')) : null
          known = { id: room?.running, item: catalog?.items?.find(i => i.id === room?.running) }
        }
        if (!dead) setNow({ ...room, item: known.item })
      } catch (_) { /* retain last known state */ }
    }
    setNow(null); load()
    const timer = setInterval(load, 5000)
    addEventListener('polyorama-playback', load); document.addEventListener('visibilitychange', load)
    return () => { dead = true; clearInterval(timer); removeEventListener('polyorama-playback', load); document.removeEventListener('visibilitychange', load) }
  }, [unit])
  return now
}

/** Every online projector's lamp is off: the room sleeps, whatever scene it would show (owner 2026-12-17). */
export const roomAsleep = now => {
  const known = (now?.units || []).filter(u => u.online && u.lamp)
  return known.length > 0 && known.every(u => !u.lamp.on)
}

export function NowPlaying({ unit, roomName, toast, expanded = false }) {
  const now = useNow(unit)
  const active = !!(now?.running && now.running !== 'ambient') && !roomAsleep(now)
  // The floating mini-player is fixed over the page; flag the shell so .main reserves space for it
  // (otherwise it covers the bottom of the workspace — the drag map, "Add a projector", the toolbar).
  useEffect(() => {
    if (expanded) return
    document.documentElement.classList.toggle('has-nowbar', active)
    return () => document.documentElement.classList.remove('has-nowbar')
  }, [expanded, active])
  if (!active) return null
  const act = async path => {
    try { const r = await post(on(unit, path)); if (r?.ok === false) throw new Error(r.error || r.result); dispatchEvent(new Event('polyorama-playback')) }
    catch (e) { toast(e.message, true) }
  }
  return html`<aside class=${expanded ? 'nowhero' : 'miniplayer'} aria-label=${t('ux_room_content')}>
    <a class="nowidentity" href=${'#/library/browse?item=' + encodeURIComponent(now.running)}>
      <span class="nowart"><${Icon} name=${(now.item?.icon || 'PLAY').toUpperCase()} size=${expanded ? 54 : 26} /></span>
      <span><small>${roomName || t('ux_room_content')}</small><b>${now.item?.label || now.running}</b></span></a>
    <div class="row"><button class="btn small" aria-label=${t('web_music_prev')} onClick=${() => act('/api/catalog/step?dir=prev')}>‹</button>
      <button class="btn small" onClick=${() => act('/api/catalog/stop')}>${t('ux_stop')}</button>
      <button class="btn small" aria-label=${t('web_music_next')} onClick=${() => act('/api/catalog/step?dir=next')}>›</button></div>
  </aside>`
}

/** The room's lights in the page header: one switch whose lit half shows the real state (all on, all
 *  off, or how many are on), and one dot per projector in its wall colour, filled when its lamp is on. */
function RoomLights({ walls, lamp, busy, run }) {
  const [sent, setSent] = useState('')
  const known = walls.filter(w => w.online && lamp(w.unit_id)), lit = known.filter(w => lamp(w.unit_id).on).length
  const state = !known.length ? 'unknown' : lit === known.length ? 'on' : lit === 0 ? 'off' : 'mixed'
  // The pressed half pulses until the walls report the new state (a lamp takes a few seconds), 20 s at most.
  useEffect(() => {
    if (!sent) return
    if (state === sent) { setSent(''); return }
    const timer = setTimeout(() => setSent(''), 20000)
    return () => clearTimeout(timer)
  }, [state, sent])
  const label = state === 'on' ? t('ux_lights_all_on') : state === 'off' ? t('ux_lights_all_off')
    : state === 'mixed' ? t('ux_lights_some', lit, known.length) : t('ux_status_unknown')
  const go = async (want, id) => { setSent(want); await run(id) }
  const Half = (want, id, icon, text) => html`<button class=${state === want ? 'on' : ''} aria-pressed=${state === want}
    aria-busy=${sent === want} disabled=${busy} onClick=${() => go(want, id)}><${Icon} name=${icon} size=${18} />${text}</button>`
  return html`<div class=${'roomlights ' + state} role="group" aria-label=${t('ux_lights')}>
    <div class="roomlightsstate" aria-live="polite"><small>${t('ux_lights')}</small><b>${label}</b>
      <span class="lampdots" aria-hidden="true">${walls.map(w => {
        const l = w.online && lamp(w.unit_id)
        return html`<i class=${l ? (l.on ? 'lit' : '') : 'gone'} style=${'--c:' + accentVar(w.wall || 0)} title=${w.name}></i>`
      })}</span></div>
    <div class="lightswitch">${Half('on', 'wake', 'SUN', t('ux_on'))}${Half('off', 'standby', 'MOON', t('ux_off'))}</div>
  </div>`
}

export function Home({ cluster, roomId, roomName, unit, pick, toast, actions, reload }) {
  const now = useNow(unit), [busy, setBusy] = useState(false)
  const run = async (id, target) => {
    setBusy(true)
    try { report(toast, target ? await post('/api/actions/run?' + q({ id, target: 'unit:' + target })) : await roomAction(roomId, id)); reload(); dispatchEvent(new Event('polyorama-playback')) }
    catch (e) { toast(e.message, true) } finally { setBusy(false) }
  }
  const walls = cluster?.walls || [], lamp = id => now?.units?.find(u => u.unit === id)?.lamp
  return html`<div class="homeworkspace">
    <div class="top hometop"><div><p class="eyebrow">Polyorama</p><h1>${roomName || t('ux_home')}</h1><p class="sub">${walls.filter(w => w.online).length} / ${walls.length} ${t('ux_online').toLowerCase()}</p></div>
      <div class="homecontrols">
        <${RoomLights} walls=${walls} lamp=${lamp} busy=${busy} run=${run} />
        <div class="homesecondary">
          <button class="btn" disabled=${busy} onClick=${() => run('identify')}><${Icon} name="IDENTIFY" size=${18} />${t('card_identify')}</button>
          <a class="btn" href="#/room/calibrate"><${Icon} name="KEYSTONE" size=${18} />${t('ux_calibrate')}</a>
          <a class="btn" href="#/room/overview"><${Icon} name="ROOM" size=${18} />${t('ux_setup')}</a></div></div></div>
    ${roomAsleep(now) ? html`<section class="welcomehero sleephero"><${Icon} name="MOON" size=${52} /><h2>${t('ux_room_sleeping')}</h2><p>${t('ux_room_sleeping_hint')}</p><button class="btn primary" disabled=${busy} onClick=${() => run('wake')}><${Icon} name="SUN" size=${18} />${t('ux_wake_room')}</button></section>`
      : now?.running && now.running !== 'ambient' ? html`<${NowPlaying} expanded=${true} unit=${unit} roomName=${roomName} toast=${toast} />`
      : html`<section class="welcomehero"><${Icon} name="SPARK" size=${52} /><h2>${t('ux_nothing')}</h2><p>${t('ux_nothing_hint')}</p><a class="btn primary" href="#/library/browse">${t('ux_browse')}</a></section>`}
    <div class="sectionheading"><h2>${t('ux_devices')}</h2><a href="#/room/devices">${t('ux_configuration')} ›</a></div>
    <div class="devicegrid">${walls.map(w => {
      const l = lamp(w.unit_id)
      return html`<article class=${'devicecard' + (w.online ? '' : ' off')} style=${'--device-accent:' + accentVar(w.wall || 0)}>
        <span class="devicenumber">${(w.wall || 0) + 1}</span><h3>${w.name}</h3><p>${!w.online ? t('ux_offline') : l ? t(l.on ? 'ux_lamp_state_on' : 'ux_lamp_state_off') : t('ux_status_unknown')}</p>
        <div class="row"><button class="btn small" disabled=${!w.online} onClick=${() => pick(w.unit_id, '#/remote/control')}>${t('ux_remote')}</button>
          ${/* The power button shows the lamp's real state: lit in the wall's colour when on, dark when off (owner 2026-12-17). */ ''}
          <button class=${'btn small powerbtn ' + (!w.online || !l ? 'unknown' : l.on ? 'lit' : 'dark')} aria-pressed=${!!l?.on} aria-label=${t('ux_lamp_of', w.name)}
            disabled=${busy || !w.online || !l} onClick=${() => run(l?.on ? 'standby' : 'wake', w.unit_id)}><${Icon} name="POWER" size=${18} /><span aria-hidden="true">${!w.online || !l ? '' : t(l.on ? 'ux_lamp_short_on' : 'ux_lamp_short_off')}</span></button></div>
      </article>`
    })}</div>
    <${MediaBar} unit=${unit} toast=${toast} />
    <details class="quickeffects" open><summary>${t('ux_quick_effects')}</summary><div class="row">${(actions?.actions || []).filter(a => a.kind === 'effect').map(a => html`<button class="btn" disabled=${busy} onClick=${() => run(a.id)}><${Icon} name=${a.icon} size=${18} />${t(a.label)}</button>`)}</div></details>
  </div>`
}
