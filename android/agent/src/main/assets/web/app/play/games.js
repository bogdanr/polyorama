import { html, useState, useEffect } from '../../vendor/preact-htm.js'
import { SELF, api, on, post, q } from '../core/api.js'
import { Sec } from '../core/controls.js'
import { t } from '../core/i18n.js'
import { Icon } from '../core/ui.js'
import { DefCard } from '../system/settings.js'

// ---- Games (plan kinect-pong-game v4, 5.3) ------------------------------------------------------------

export const PONG_PHASE = { join: 'web_pong_join', countdown: 'web_pong_countdown', play: 'web_pong_play', point: 'web_pong_play', won: 'web_pong_won' }

/**
 * Pong runs only on the wall with the Kinect: this page finds that wall, shows the live score and
 * the reach bands, opens/closes the game and starts a new one. Settings are cluster settings.
 */
export function Games({ cluster, toast }) {
  const [host, setHost] = useState(undefined) // unit id of the Kinect wall ('' = this one), null = none
  const [g, setG] = useState(null)
  const [defs, setDefs] = useState([])
  const walls = cluster?.walls || []
  const find = async () => {
    try {
      const mine = await api('/api/games/pong')
      if (mine?.here) { setHost(''); setG(mine); return }
      for (const w of walls.filter(w => w.unit !== 'self' && w.online)) {
        const r = await api(on(w.unit_id, '/api/games/pong')).catch(() => null)
        if (r?.here) { setHost(w.unit_id); setG(r); return }
      }
      setHost(null)
    } catch (e) { setHost(null) }
  }
  const loadDefs = () => api('/api/settings').then(r => setDefs((r?.settings || []).filter(d => d.group === 'games'))).catch(() => {})
  useEffect(() => { find(); loadDefs() }, [walls.length])
  // Live: the Kinect wall publishes a `pong` event on every phase change and point.
  useEffect(() => {
    const f = e => { const d = e.detail; if (host !== undefined && host !== null && (d.unit === host || (host === '' && d.unit === SELF))) setG(o => ({ ...(o || {}), ...d.data })) }
    addEventListener('polyorama-pong', f)
    const i = setInterval(() => { if (host !== undefined && host !== null) api(on(host, '/api/games/pong')).then(setG).catch(() => {}) }, 3000)
    return () => { removeEventListener('polyorama-pong', f); clearInterval(i) }
  }, [host])
  useEffect(() => { const f = () => loadDefs(); addEventListener('polyorama-settings', f); return () => removeEventListener('polyorama-settings', f) }, [])
  const act = async a => {
    try {
      const r = await post(on(host ?? '', '/api/games/pong?' + q({ action: a })))
      if (r?.error) throw new Error(r.error)
      if (a === 'open' && r?.wall) toast(t('web_pong_opened', r.wall))
      setTimeout(() => api(on(host ?? '', '/api/games/pong')).then(setG).catch(() => {}), 800)
    } catch (e) { toast(e.message, true) }
  }
  const setShared = async (d, v) => {
    const r = await api('/api/settings', { method: 'POST', body: { [d.key]: v } })
    if (r?.error) { toast(r.error, true); throw new Error(r.error) }
    toast(t('web_saved_all')); loadDefs()
  }
  const hostWall = host === null || host === undefined ? null : walls.find(w => host === '' ? w.unit === 'self' : w.unit_id === host)
  // "Adult · 170–180 cm" (seats plan v3), "≈ Kid" without a floor, "measuring…" until steady.
  const heightLabel = s => {
    if (!s?.class) return s?.seat === 'human' ? t('pong_measuring') : ''
    if (!s.steady) return t('pong_measuring')
    const cls = t(s.class === 'kid' ? 'pong_class_kid' : 'pong_class_adult')
    return s.height_cm ? t('pong_height_label', cls, s.height_cm[0], s.height_cm[1]) : t('pong_height_approx', cls)
  }
  const side = (i, name) => {
    const s = g?.sides?.[i]
    const hl = heightLabel(s)
    const st = g?.stats
    return html`<div class="card" style=${s?.color ? `border-top:4px solid ${s.color}` : ''}>
      <div class="row" style="justify-content:space-between"><b>${name}</b>
        <span style=${`font-size:32px;font-weight:700;color:${s?.color || 'inherit'}`}>${g?.score?.[i] ?? 0}</span></div>
      <div class="muted small">${s?.player ? t('web_pong_player') : s?.bot ? t('pong_bot') : t('pong_step_in')}
        ${hl ? ` · ${hl}` : ''}
        ${s?.range_m ? ` · ${t('pong_range', s.range_m[0].toFixed(2), s.range_m[1].toFixed(2))}` : ''}
        ${s?.waiting ? ` · ${t(s.bot ? 'pong_bot_next' : 'pong_next_game')}` : ''}</div>
      ${st && html`<div class="muted small">${t('pong_board_hits', st.hits?.[i] ?? 0)}
        · ${t('pong_board_best', (st.best_speed?.[i] ?? 0).toFixed(2))}</div>`}
    </div>`
  }
  return html`
    <div class="top"><h1>${t('web_games_title')}</h1>
      ${g && html`<span class=${'live' + (g.open ? ' on' : '')}><i />${g.open ? t(PONG_PHASE[g.phase] || 'web_pong_play') : t('web_pong_closed')}</span>`}</div>
    <${Sec} icon="PONG" title=${t('item_pong')} sub=${t('item_pong_hint')} />
    ${host === undefined ? html`<p class="muted">…</p>` : host === null ? html`<p class="muted">${t('web_pong_no_kinect')}</p>` : html`
      <p class="sub">${t('web_pong_on_wall', (hostWall?.wall ?? 0) + 1, hostWall?.name || '')}</p>
      <p class="muted small">${t('pong_how')}: ${t('pong_how_detail')}</p>
      <div class="row" style="gap:8px;margin:8px 0 16px">
        ${!g?.open ? html`<button class="btn primary" onClick=${() => act('open')}><${Icon} name="PLAY" size=${18} />${t('web_pong_open')}</button>`
          : html`<button class="btn primary" onClick=${() => act('new')}>${t('web_pong_new')}</button>
            <button class="btn" onClick=${() => act('close')}>${t('web_pong_close')}</button>`}
      </div>
      ${g?.open && html`<div class="grid">${side(0, t('pong_left'))}${side(1, t('pong_right'))}</div>
        <div class="muted small" style="margin-top:8px">${t('web_pong_speed', (g.speed ?? 1).toFixed(2), (g.boost ?? 1).toFixed(1))}
          ${g.winner ? ` · ${t('pong_wins', t(g.winner === 'left' ? 'pong_left' : 'pong_right'))}` : ''}
          ${g.next_game_in_ms != null ? ` · ${t('pong_next_game_in', Math.max(1, Math.ceil(g.next_game_in_ms / 1000)))}` : ''}</div>
        ${g.stats && html`<div class="muted small">${t('pong_board_rally', g.stats.rally ?? 0, g.stats.longest_rally ?? 0)}
          · ${t('pong_board_top', (g.stats.top_speed ?? 0).toFixed(2))}
          ${g.stats.games_won ? ` · ${t('pong_board_session', g.stats.games_won[0] ?? 0, g.stats.games_won[1] ?? 0)}` : ''}</div>`}`}`}
    <${Sec} icon="GEAR" title=${t('web_pong_settings')} sub=${t('web_pong_settings_hint')} />
    <div class="grid setgrid">${defs.map(d => html`<${DefCard} d=${d} value=${d.value} onSet=${v => setShared(d, v)} />`)}</div>`
}
