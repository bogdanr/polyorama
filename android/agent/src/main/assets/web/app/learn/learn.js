import { html, useState, useEffect, useCallback } from '../../vendor/preact-htm.js'
import { api, post } from '../core/api.js'
import { Sec } from '../core/controls.js'
import { t } from '../core/i18n.js'

// ---- Învățăm (plan learn-v1 §5): the children's profiles and progress --------------------------------
//
// Names live in the cluster doc only. Until the adult acceptance there is no menu card on the wall:
// "Open on the wall" here is how the wall opens (§1.5, kids are never testers).

const GRADES = [0, 1, 2, 3, 4, 5, 6, 7, 8]
const ROMAN = ['I', 'II', 'III', 'IV', 'V', 'VI', 'VII', 'VIII']
const gradeName = g => g === 0 ? t('ln_grade_0') : g === 1 ? t('ln_grade_1') : t('ln_grade_n', ROMAN[g - 1], g)
const STATES = { mastered: 'on', learning: '', due: 'alert', new: '' }

function ChildForm({ child, accents, onSave, onCancel }) {
  const [name, setName] = useState(child?.name || '')
  const [grade, setGrade] = useState(child?.grade ?? 1)
  const [accent, setAccent] = useState(child?.accent ?? -1)
  const [daily, setDaily] = useState(child?.daily ?? 15)
  const [cap, setCap] = useState(child?.cap ?? 40)
  const [busy, setBusy] = useState(false)
  const save = async e => {
    e.preventDefault()
    if (!name.trim()) return
    setBusy(true)
    try {
      await onSave({ ...(child ? { id: child.id } : {}), name: name.trim(), grade, ...(accent >= 0 ? { accent } : {}), daily, cap: Math.max(cap, daily) })
    } finally { setBusy(false) }
  }
  return html`<form class="card wide" onSubmit=${save}>
    <div class="title" style="font-size:16px">${child ? t('ln_edit', child.name) : t('ln_add')}</div>
    <label class="f">${t('ln_name')}
      <input class="txt" maxlength="24" autocomplete="off" value=${name} onInput=${e => setName(e.target.value)} placeholder=${t('ln_name_hint')} /></label>
    <label class="f">${t('ln_grade')}
      <select class="txt" value=${grade} onChange=${e => setGrade(+e.target.value)}>
        ${GRADES.map(g => html`<option value=${g}>${gradeName(g)}</option>`)}</select></label>
    <div class="f">${t('ln_colour')}
      <div class="row" style="gap:10px;margin-top:6px">
        ${(accents || []).map((c, i) => html`<button type="button" aria-label=${t('ln_colour') + ' ' + (i + 1)} aria-pressed=${accent === i}
          onClick=${() => setAccent(i)}
          style=${`width:34px;height:34px;border-radius:50%;background:${c};border:3px solid ${accent === i ? 'var(--text,#d9d9d9)' : 'transparent'};cursor:pointer`}></button>`)}
      </div></div>
    <div class="row" style="gap:14px">
      <label class="f">${t('ln_daily')}
        <input class="txt" type="number" min="5" max="120" value=${daily} onInput=${e => setDaily(+e.target.value || 15)} /></label>
      <label class="f">${t('ln_cap')}
        <input class="txt" type="number" min="5" max="180" value=${cap} onInput=${e => setCap(+e.target.value || 40)} /></label>
    </div>
    <div class="row" style="justify-content:flex-end;margin-top:12px">
      ${onCancel && html`<button type="button" class="btn small" onClick=${onCancel}>${t('ln_cancel')}</button>`}
      <button class="btn small primary" disabled=${busy || !name.trim()}>${t('ln_save')}</button></div>
  </form>`
}

/** Minutes per day, the last 14 days: thin bars in the child's colour. */
function Days({ days, colour, daily }) {
  const top = Math.max(daily, ...days.map(d => d.minutes), 1)
  return html`<div class="row" style="align-items:flex-end;gap:4px;height:64px;margin-top:8px" aria-label=${t('ln_days')}>
    ${days.map(d => html`<div title=${`${d.day}: ${d.minutes} min, ${d.rounds} ${t('ln_rounds')}`}
      style=${`flex:1;height:${Math.max(3, 60 * d.minutes / top)}px;border-radius:3px;background:${d.minutes ? colour : 'var(--faint,#2e2e2e)'}`}></div>`)}
  </div>`
}

function ChildCard({ c, accents, onEdit, onForget, onOpen, wall }) {
  const colour = accents?.[c.accent] || '#3FD8E8'
  const mastered = c.skills.filter(s => s.state === 'mastered' || s.state === 'due').length
  const next = c.next.map(id => c.skills.find(s => s.id === id)?.title).filter(Boolean)
  const here = wall?.open && wall.child === c.id
  return html`<div class="card wide">
    <div class="row" style="justify-content:space-between;align-items:flex-start">
      <div>
        <div class="title" style="font-size:20px;color:${colour}">${c.name}</div>
        <div class="muted" style="font-size:13px">${[gradeName(c.grade), t('ln_today', c.today.minutes, c.daily), t('ln_stars', mastered, c.skills.length)].join(' · ')}</div>
        ${next.length > 0 && html`<div style="font-size:14px;margin-top:6px">${t('ln_next', next.join(' / '))}</div>`}
        ${here && html`<span class="pill on" style="margin-top:6px">${t('ln_on_wall')}</span>`}
      </div>
      <div class="row">
        <button class="btn small primary" onClick=${() => onOpen(c)}>${t('ln_open')}</button>
        <button class="btn small" onClick=${() => onEdit(c)}>${t('ln_change')}</button>
        <button class="btn small danger" onClick=${() => onForget(c)}>${t('ln_forget')}</button></div>
    </div>
    <${Days} days=${c.days} colour=${colour} daily=${c.daily} />
    <div style="display:flex;flex-wrap:wrap;gap:6px;margin-top:10px">
      ${c.skills.map(s => html`<span class=${'pill ' + STATES[s.state]} title=${s.answers ? t('ln_skill_tip', s.right, s.answers) : ''}>
        ${s.title}${s.recent != null ? ` · ${Math.round(s.recent * 100)}%` : ''}</span>`)}
    </div>
  </div>`
}

export function Learn({ toast }) {
  const [ov, setOv] = useState(null)
  const [editing, setEditing] = useState(null)
  const [adding, setAdding] = useState(false)
  const load = useCallback(async () => {
    const o = await api('/api/learn').catch(e => { toast(e.message, true); return null })
    if (o) setOv(o)
    return o
  }, [])
  useEffect(() => {
    load()
    const i = setInterval(() => { if (!document.hidden) load() }, 4000)
    return () => clearInterval(i)
  }, [])
  const save = async body => {
    try { setOv(await post('/api/learn/child', body)); setEditing(null); setAdding(false); toast(t('ln_saved')) }
    catch (e) { toast(e.message, true) }
  }
  const forget = async c => {
    if (!confirm(t('ln_forget_confirm', c.name))) return
    try { setOv(await post('/api/learn/forget', { id: c.id })) } catch (e) { toast(e.message, true) }
  }
  const open = async c => {
    try { await post('/api/learn/open', { child: c.id }); toast(t('ln_opened', c.name)); load() } catch (e) { toast(e.message, true) }
  }
  const kids = ov?.children || []
  return html`
    <div class="top"><h1>${t('ux_learn')}</h1></div>
    <p class="muted">${t('ln_hint')}</p>
    <${Sec} icon="SPARK" title=${t('ln_children')} sub=${t('ln_children_hint')} />
    <div class="grid setgrid">
      ${kids.map(c => editing === c.id
        ? html`<${ChildForm} key=${c.id} child=${c} accents=${ov.accents} onSave=${save} onCancel=${() => setEditing(null)} />`
        : html`<${ChildCard} key=${c.id} c=${c} accents=${ov.accents} wall=${ov.wall} onEdit=${x => setEditing(x.id)} onForget=${forget} onOpen=${open} />`)}
      ${(adding || (ov && !kids.length))
        ? html`<${ChildForm} accents=${ov?.accents} onSave=${save} onCancel=${kids.length ? () => setAdding(false) : null} />`
        : html`<div class="card wide"><button class="btn small" onClick=${() => setAdding(true)}>${t('ln_add')}</button></div>`}
    </div>`
}
