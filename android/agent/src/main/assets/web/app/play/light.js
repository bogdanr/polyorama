import { html, useState, useEffect } from '../../vendor/preact-htm.js'
import { api, post, q } from '../core/api.js'
import { t } from '../core/i18n.js'
import { Seg } from '../core/ui.js'
import { DefCard } from '../system/settings.js'
import { isOffline } from '../core/offline.js'
import { LightPreview, OFFLINE_LIGHT } from './lightpreview.js'

// ---- Light: the projector as a lamp (plan light-fixtures v3) ---------------------------------------

/** #RRGGBB <-> the API's decimal rgb. */
export const toHex = n => '#' + (n & 0xFFFFFF).toString(16).padStart(6, '0')
export const fromHex = s => parseInt(s.slice(1), 16)

export function Light({ toast }) {
  const [l, setL] = useState(null)
  // The Sun/Moon lamp's look: cluster settings lamp_<scene>_<setting> (one value, every wall).
  const [looks, setLooks] = useState([])
  const loadLooks = () => api('/api/settings').then(r => setLooks((r?.settings || []).filter(d => d.key.startsWith('lamp_')))).catch(() => {})
  // No projector: the last known lamp (or the defaults) to design with; nothing goes to the walls.
  const [preview, setPreview] = useState(isOffline())
  const [play, setPlay] = useState(0)
  useEffect(() => {
    api('/api/light').then(r => { setL(r); setPreview(isOffline()) }).catch(() => { setL(OFFLINE_LIGHT); setPreview(true) })
    loadLooks()
    const f = e => { const off = e.detail === 'offline'; setPreview(off); if (!off) api('/api/light').then(setL).catch(() => {}) }
    addEventListener('polyorama-offline', f)
    return () => removeEventListener('polyorama-offline', f)
  }, [])
  if (!l) return html`<div class="top"><h1>${t('light_title')}</h1></div><p class="muted">…</p>`
  const sceneLabel = id => id === 'sun' ? t('scene_sun') : (id === 'moon' || id === 'planets') ? t('scene_moon') : id
  const set = async patch => {
    const n = { ...l, ...patch }
    setL(n)
    if ('transition' in patch || 'fade_ms' in patch || patch.on === true) setPlay(x => x + 1)
    if (preview) return
    try {
      // content always goes out, even empty: q() drops '' and "plain light" IS the empty content
      // (left out, the server keeps the Sun/Moon; HA sends content= explicitly).
      const r = await post('/api/light?' + q({ on: n.on ? 1 : 0, brightness: n.brightness, rgb: n.rgb,
        mask: n.mask, fade: n.fade_ms, transition: n.transition }) + '&content=' + encodeURIComponent(n.content || ''))
      setL(r)
    } catch (e) { toast(e.message, true) }
  }
  // ▶ plays the entrance here and, with the projectors on, on every wall of the room (replay=1).
  const replay = async () => {
    setPlay(x => x + 1)
    if (preview || !l.on) return
    try { setL(await post('/api/light?replay=1')) } catch (e) { toast(e.message, true) }
  }
  return html`
    <div class="top"><h1>${t('light_title')}</h1>
      <span class=${'live' + (l.on ? ' on' : '')}><i />${l.on ? t('light_on') : t('light_off')}</span></div>
    <p class="sub">${t('set_light_hint')}</p>
    ${preview && html`<div class="planhint">${t('web_light_preview_only')}</div>`}
    <div class="lightlayout">
    <div class="lpcol"><${LightPreview} l=${l} play=${play} offLabel=${t('light_off')} />
      <div class="row" style="margin-top:8px;gap:8px"><button class="btn small" onClick=${replay}>▶ ${t('web_light_play')}</button>
        <span class="muted" style="font-size:13px">${t('web_light_preview')}</span></div></div>
    <div class="card"><div class="form">
      <label class="f">${t('light_on')}
        <${Seg} value=${l.on ? 'on' : 'off'} options=${[['on', t('light_on')], ['off', t('light_off')]]} onChange=${v => set({ on: v === 'on' })} /></label>
      <label class="f">${t('light_brightness')} · ${Math.round(l.brightness * 100 / 255)}%
        <input type="range" min="0" max="255" value=${l.brightness} onInput=${e => set({ brightness: +e.target.value })} /></label>
      <label class="f">${t('light_color')}
        <input type="color" value=${toHex(l.rgb)} onInput=${e => set({ rgb: fromHex(e.target.value) })} /></label>
      <label class="f">${t('light_mask')}
        <select value=${l.mask} onChange=${e => set({ mask: e.target.value })}>
          ${(l.masks || []).map(m => html`<option value=${m.id}>${t('mask_' + m.id) !== 'mask_' + m.id ? t('mask_' + m.id) : m.name}</option>`)}</select></label>
      <label class="f">${t('light_transition')}
        <${Seg} value=${l.transition} options=${(l.transitions || []).map(x => [x, t('trans_' + x)])} onChange=${v => set({ transition: v })} /></label>
      <label class="f">${t('light_fade')} · ${l.fade_ms === 0 ? t('light_fade_instant') : l.fade_ms + ' ms'}
        <input type="range" min="0" max=${l.max_fade_ms || 5000} step="250" value=${l.fade_ms} onInput=${e => set({ fade_ms: +e.target.value })} /></label>
      <label class="f">${t('light_content')}
        <select value=${l.content} onChange=${e => set({ content: e.target.value })}>
          <option value="">${t('light_plain')}</option>
          ${(l.scenes || []).map(s => html`<option value=${s}>${sceneLabel(s)}</option>`)}</select></label>
      ${looks.filter(d => l.content && d.key.startsWith('lamp_' + (l.content === 'planets' ? 'moon' : l.content) + '_')).map(d => html`
        <${DefCard} d=${d} value=${d.value} onSet=${async v => {
          try { const r = await post('/api/settings', { [d.key]: v }); if (r?.error) throw new Error(r.error); loadLooks() }
          catch (e) { toast(e.message, true) } }} />`)}
    </div></div>
    </div>
    <p class="muted" style="font-size:13px">${t('web_light_hint')}</p>`
}
