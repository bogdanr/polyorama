import { html, useState, useMemo } from '../../vendor/preact-htm.js'
import { post, q, summarize } from '../core/api.js'
import { has, t } from '../core/i18n.js'
import { Icon, Tile } from '../core/ui.js'
import { ARTS, optShown } from '../library/art.js'
import { COLLS } from '../library/photos.js'
import { VideoEditor } from './video.js'
import { useEditorDraft } from '../core/editor-draft.js'
import { R18, R18Toggle, adultState, useAdult } from '../core/adult.js'

// ---- Show: presets, scenes, ambient, effects ----------------------------------------------------

export function Show({ actions, presets, reload, toast, info, unit, roomId, presetsOnly = false }) {
  const [editing, setEditing] = useState(null) // preset being edited, or {} for a new one
  const [videoOpen, setVideoOpen] = useState(false)
  const byId = useMemo(() => Object.fromEntries((actions?.actions || []).map(a => [a.id, a])), [actions])
  const run = async (id, params = {}, target = 'all') => {
    const r = await post('/api/actions/run?' + q({ id, target, ...params })); toast(summarize(r), !r?.ok)
  }
  const runPreset = async p => { const r = await post('/api/presets/run?' + q({ id: p.id, target: 'room:' + roomId })); toast(`${p.name}: ${summarize(r)}`, !r?.ok) }
  const scenes = (actions?.actions || []).filter(a => a.kind === 'scene')
  const effects = (actions?.actions || []).filter(a => a.kind === 'effect')
  const savePresets = async list => {
    await post('/api/presets', { presets: list })
    setEditing(null); reload(); toast(t('web_done'))
  }
  if (editing) return html`<${PresetEditor} preset=${editing} presets=${presets} byId=${byId} actions=${actions}
    onCancel=${() => setEditing(null)} onSave=${savePresets} toast=${toast} />`
  if (videoOpen) return html`<${VideoEditor} unit=${unit} toast=${toast} onClose=${() => setVideoOpen(false)} />`
  return html`
    <div class="top"><h1>${t(presetsOnly ? 'ux_shows' : 'page_show')}</h1></div>
    <h2>${t('web_presets')}</h2>
    <div class="grid">
      ${(presets?.presets || []).map(p => html`<div class="card preset">
        <div class="title" style="font-size:20px">${p.name}</div>
        <div class="meta">${p.steps.map(s => stepText(s, byId)).join(' → ')}</div>
        <div class="row"><button class="btn primary small" onClick=${() => runPreset(p)}>${t('web_run')}</button>
          <button class="btn small" onClick=${() => setEditing(p)}>${t('web_edit')}</button></div>
      </div>`)}
      <button class="tile" onClick=${() => setEditing({ name: '', steps: [{ action: 'wake', params: {}, walls: [], delay_ms: 0 }] })}>
        <span class="muted" style="font-size:34px;line-height:34px">+</span><div class="lbl">${t('web_new_preset')}</div></button>
    </div>

    ${!presetsOnly && html`<h2>${t('card_scenes')}</h2>
    <div class="grid">${scenes.map(s => html`<${SceneCard} a=${s} run=${run} toast=${toast} />`)}
      <div class="card"><div class="row" style="justify-content:space-between">
        <div><div class="title" style="font-size:18px">${t('card_ambient')}</div><div class="muted" style="font-size:13px">${t('card_ambient_hint')}</div></div>
        <${Icon} name="WAVES" size=${34} /></div>
        <div class="row" style="margin-top:12px">
          <button class="btn small" onClick=${() => run('show_ambient')}>${t('web_run')}</button>
          <button class="btn small" onClick=${() => run('menu')}>${t('act_menu')}</button></div>
      </div>
    </div>

    <h2>${t('web_effects')}</h2>
    <div class="grid tiles">
      ${effects.map(e => html`<${Tile} icon=${e.icon} label=${t(e.label)} hint=${t('web_all_walls')} onClick=${() => run(e.id)} />`)}
      <${Tile} icon="FILM" label=${t('card_video')} hint=${t('card_video_hint')} onClick=${() => setVideoOpen(true)} />
    </div>`}`
}

/** 18+ (adult lock plan v3): `key` is labelled. Only known while unlocked; locked, nothing 18+ is listed. */
export const isR18 = key => (adultState()?.labels || []).includes(key)
const r18Tag = (p, o) => p.key === 'collection' && isR18('gallery:' + o) ? ' · ' + t('web_r18') : ''

export const optLabel = (p, o) => {
  // The gallery's collection slots carry the names given on the Photos page.
  if (/^c[1-8]$/.test(o) && p.key === 'collection') return (COLLS[o] || t('opt_gallery_slot', +o.slice(1))) + r18Tag(p, o)
  if (/^a\d+$/.test(o) && p.key === 'collection') return (ARTS[o] || o) + r18Tag(p, o)
  if (o === 'all' && p.key === 'collection') return t('opt_gallery_all')
  const i = p.options.indexOf(o); const l = p.labels[i]
  if (l && !has(l) && has('opt_frame_' + o)) return t('opt_frame_' + o)
  return l ? t(l) : o
}
export function stepText(s, byId) {
  const a = byId[s.action]
  let txt = a ? t(a.label) : s.action
  const ps = Object.entries(s.params || {})
  if (a && ps.length) txt += ' (' + ps.map(([k, v]) => { const p = a.params.find(x => x.key === k); return p ? optLabel(p, v) : v }).join(', ') + ')'
  if (s.walls?.length) txt += ' · ' + s.walls.map(w => w + 1).join(',')
  if (s.delay_ms) txt += ' · ' + t('web_after_s', s.delay_ms / 1000)
  return txt
}

export function SceneCard({ a, run, toast }) {
  const [vals, setVals] = useState(Object.fromEntries(a.params.map(p => [p.key, p.default])))
  useAdult() // re-render on lock and label changes
  const key = 'scene:' + a.id.replace(/^scene\./, '')
  return html`<div class="card"><div class="row" style="justify-content:space-between">
      <div class="title" style="font-size:18px">${t(a.label)}<${R18} on=${isR18(key)} /></div><${Icon} name=${a.icon} size=${34} /></div>
    <${R18Toggle} k=${key} on=${isR18(key)} toast=${toast} />
    <div class="form" style="margin:12px 0">${a.params.map(p => html`<label class="f">${t(p.label)}
      <select value=${vals[p.key]} onChange=${e => setVals({ ...vals, [p.key]: e.target.value })}>
        ${p.options.filter(o => optShown(p, o)).map(o => html`<option value=${o}>${optLabel(p, o)}</option>`)}</select></label>`)}</div>
    <div class="row"><button class="btn primary small" onClick=${() => run(a.id, vals)}>${t('web_run')}</button>
      <button class="btn small" onClick=${() => run('menu')}>${t('act_menu')}</button></div>
  </div>`
}

export function PresetEditor({ preset, presets, byId, actions, onCancel, onSave, toast }) {
  const [draft, setDraft, clearDraft] = useEditorDraft('show', preset.id || 'new', { name: preset.name || '', steps: preset.steps.map(s => ({ ...s, params: { ...(s.params || {}) }, walls: [...(s.walls || [])] })) })
  const { name, steps } = draft
  const setName = name => setDraft(d => ({ ...d, name }))
  const setSteps = steps => setDraft(d => ({ ...d, steps }))
  const choices = (actions?.actions || []).filter(a => a.available !== 'coming')
  const set = (i, patch) => setSteps(steps.map((s, j) => j === i ? { ...s, ...patch } : s))
  const others = (presets?.presets || []).filter(p => p.id !== preset.id)
  const save = async () => {
    const mine = { ...(preset.id ? { id: preset.id } : {}), name: name.trim(), steps }
    try { await onSave([...others, mine]); clearDraft() } catch (e) { toast(e.message, true) }
  }
  const remove = async () => { try { await onSave(others); clearDraft() } catch (e) { toast(e.message, true) } }
  return html`
    <div class="top"><h1>${preset.id ? t('web_edit') : t('web_new_preset')}</h1></div>
    <div class="card">
      <label class="f">${t('web_name')}<input value=${name} maxlength="40" onInput=${e => setName(e.target.value)} /></label>
      <div class="steps">${steps.map((s, i) => {
        const a = byId[s.action]
        return html`<div class="step">
          <select value=${s.action} onChange=${e => {
            const na = byId[e.target.value]
            set(i, { action: e.target.value, params: Object.fromEntries((na?.params || []).filter(p => p.required).map(p => [p.key, p.default])) })
          }}>${choices.map(c => html`<option value=${c.id}>${t(c.label)}</option>`)}</select>
          <button class="btn small danger" onClick=${() => setSteps(steps.filter((_, j) => j !== i))}>×</button>
          <div class="opts">
            ${(a?.params || []).map(p => html`<select value=${s.params[p.key] ?? ''} onChange=${e => set(i, { params: { ...s.params, [p.key]: e.target.value } })}>
              ${!p.required && html`<option value="">${t(p.label)}: –</option>`}
              ${p.options.filter(o => optShown(p, o)).map(o => html`<option value=${o}>${t(p.label)}: ${optLabel(p, o)}</option>`)}</select>`)}
            <label class="muted" style="font-size:13px">${t('web_after_s', '')}
              <input type="number" min="0" max="600" step="0.5" value=${s.delay_ms / 1000}
                onInput=${e => set(i, { delay_ms: Math.round(Math.max(0, +e.target.value || 0) * 1000) })} /></label>
            <input placeholder=${t('web_every_wall')} style="width:120px" value=${s.walls.map(w => w + 1).join(',')}
              onChange=${e => set(i, { walls: e.target.value.split(',').map(x => parseInt(x, 10) - 1).filter(x => x >= 0 && x < 12) })} />
          </div>
        </div>`
      })}</div>
      <div class="row" style="justify-content:space-between">
        <button class="btn small" disabled=${steps.length >= 16} onClick=${() => setSteps([...steps, { action: 'effect.sweep', params: {}, walls: [], delay_ms: 0 }])}>+ ${t('web_add_step')}</button>
        <div class="row">
          ${preset.id && html`<button class="btn danger" onClick=${remove}>${t('web_delete')}</button>`}
          <button class="btn" onClick=${onCancel}>${t('web_cancel')}</button>
          <button class="btn primary" disabled=${!name.trim() || !steps.length} onClick=${save}>${t('web_save')}</button>
        </div>
      </div>
    </div>`
}
