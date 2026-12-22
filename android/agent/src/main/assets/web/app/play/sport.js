import { html, useState, useEffect, useCallback } from '../../vendor/preact-htm.js'
import { api, post } from '../core/api.js'
import { Sec } from '../core/controls.js'
import { t } from '../core/i18n.js'

// ---- Sport (plan sport-v1): who trains, what each can do now, their sessions --------------------------------
//
// The adults' profiles are made here (or "Me" on the wall); the children are Învățăm's. A session that was counted
// for the wrong person moves to the right one, or is deleted. Children are never compared or ranked.

function AdultForm({ adult, accents, onSave, onCancel }) {
  const [name, setName] = useState(adult?.name || '')
  const [accent, setAccent] = useState(adult?.accent ?? -1)
  const [busy, setBusy] = useState(false)
  const save = async e => {
    e.preventDefault()
    if (!name.trim()) return
    setBusy(true)
    try { await onSave({ ...(adult ? { id: adult.id } : {}), name: name.trim(), ...(accent >= 0 ? { accent } : {}) }) } finally { setBusy(false) }
  }
  return html`<form class="card wide" onSubmit=${save}>
    <div class="title" style="font-size:16px">${adult ? t('ln_edit', adult.name) : t('sp_add')}</div>
    <label class="f">${t('ln_name')}
      <input class="txt" maxlength="24" autocomplete="off" value=${name} onInput=${e => setName(e.target.value)} /></label>
    <div class="f">${t('ln_colour')}
      <div class="row" style="gap:10px;margin-top:6px">
        ${(accents || []).map((c, i) => html`<button type="button" aria-label=${t('ln_colour') + ' ' + (i + 1)} aria-pressed=${accent === i} onClick=${() => setAccent(i)}
          style=${`width:34px;height:34px;border-radius:50%;background:${c};border:3px solid ${accent === i ? 'var(--text,#d9d9d9)' : 'transparent'};cursor:pointer`}></button>`)}
      </div></div>
    <div class="row" style="justify-content:flex-end;margin-top:12px">
      ${onCancel && html`<button type="button" class="btn small" onClick=${onCancel}>${t('ln_cancel')}</button>`}
      <button class="btn small primary" disabled=${busy || !name.trim()}>${t('ln_save')}</button></div>
  </form>`
}

// The weights in the house: the programme asks for nothing else. Shown as it was meant ("2-20/2"), kept as numbers.
const list = l => {
  const out = []
  for (let i = 0; i < l.length;) {
    let j = i + 1
    const step = l[j] - l[i]
    while (j + 1 < l.length && Math.abs(l[j + 1] - l[j] - step) < 0.01) j++
    // Four or more in even steps are a range.
    if (j < l.length && j - i >= 3) { out.push(`${l[i]}-${l[j]}/${+step.toFixed(2)}`); i = j + 1 } else out.push(l[i++])
  }
  return out.join(', ')
}

function GearForm({ gear, onSave }) {
  const told = { hand: list(gear.hand), bar: list(gear.bar), vest: list(gear.vest), band: gear.band, adjust: !!gear.adjust }
  const [now, setNow] = useState(told)
  const [busy, setBusy] = useState(false)
  const key = JSON.stringify(told)
  useEffect(() => setNow(told), [key])
  const save = async e => {
    e.preventDefault()
    setBusy(true)
    // 7,5 is seven and a half here: a comma between two digits without a space after it.
    const kg = s => s.replace(/(\d),(\d)/g, '$1.$2')
    try { await onSave({ hand: kg(now.hand), bar: kg(now.bar), vest: kg(now.vest), band: now.band ? 1 : 0, adjust: now.adjust ? 1 : 0 }) } finally { setBusy(false) }
  }
  const field = (k, label) => html`<label class="f">${label}
    <input class="txt" name=${k} inputmode="text" autocomplete="off" placeholder="—" value=${now[k]} onInput=${e => { const v = e.target.value; setNow(n => ({ ...n, [k]: v })) }} /></label>`
  return html`<form class="card wide gear" onSubmit=${save}>
    ${field('hand', t('sp_gear_hand'))}
    <label class="row" style="gap:10px;margin:8px 0 12px"><input type="checkbox" name="adjust" checked=${now.adjust} onChange=${e => { const v = e.target.checked; setNow(n => ({ ...n, adjust: v })) }} />${t('sp_gear_adjust')}</label>
    ${field('bar', t('sp_gear_bar'))}
    ${field('vest', t('sp_gear_vest'))}
    <label class="row" style="gap:10px;margin-top:12px"><input type="checkbox" name="band" checked=${now.band} onChange=${e => { const v = e.target.checked; setNow(n => ({ ...n, band: v })) }} />${t('sp_gear_band')}</label>
    <div class="row" style="justify-content:flex-end;margin-top:12px">
      <button class="btn small primary" disabled=${busy || JSON.stringify(now) === key}>${t('ln_save')}</button></div>
  </form>`
}

const day = ms => new Date(ms).toLocaleDateString(undefined, { weekday: 'short', day: 'numeric', month: 'short' })

function Session({ s, person, people, onMove }) {
  const what = [...s.sets.map(x => `${t('sport_ex_' + x.id)}${x.kg ? ' ' + x.kg : ''}: ${x.reps.join(', ')}`), s.jump_cm ? t('sport_jump_cm', Math.round(s.jump_cm)) : null].filter(Boolean)
  return html`<div class="row" style="justify-content:space-between;align-items:flex-start;gap:12px;padding:8px 0;border-top:1px solid var(--faint,#2e2e2e)">
    <div style="flex:1;min-width:0">
      <div style="font-size:14px">${day(s.id)}<span class="muted">${[s.minutes ? ' · ' + t('sport_minutes', s.minutes) : '', s.effort ? ' · ' + t('sp_effort_of', s.effort) : ''].join('')}</span></div>
      ${what.map(l => html`<div class="muted" style="font-size:13px">${l}</div>`)}
    </div>
    <select class="txt" style="width:auto;max-width:130px" aria-label=${t('sp_move_to')} value="" onChange=${e => { const to = e.target.value; e.target.value = ''; if (to) onMove(person, s, to) }}>
      <option value="">${t('sp_move_to')}</option>
      ${people.filter(p => p.id !== person.id).map(p => html`<option value=${p.id}>${p.name}</option>`)}
      <option value="-">${t('sp_delete_session')}</option></select>
  </div>`
}

function PersonCard({ p, ov, onEdit, onForget, onOpen, onMove }) {
  const colour = ov.accents?.[p.accent] || '#3FD8E8'
  const [all, setAll] = useState(false)
  const sessions = all ? p.sessions : p.sessions.slice(0, 3)
  const here = ov.wall?.open && ov.wall.who === p.id
  return html`<div class="card wide">
    <div class="row" style="justify-content:space-between;align-items:flex-start">
      <div>
        <div class="title" style="font-size:20px;color:${colour}">${p.name}</div>
        <div class="muted" style="font-size:13px">${[p.height ? p.height + ' cm' : null, t('sp_today_' + (p.today?.mode || 'play')), p.jump_cm ? t('sport_jump_cm', Math.round(p.jump_cm)) : null].filter(Boolean).join(' · ')}</div>
        ${here && html`<span class="pill on" style="margin-top:6px">${t('ln_on_wall')}</span>`}
      </div>
      <div class="row">
        <button class="btn small primary" disabled=${!ov.camera} onClick=${() => onOpen(p)}>${t('ln_open')}</button>
        ${p.kind === 'adult' && html`<button class="btn small" onClick=${() => onEdit(p)}>${t('ln_change')}</button>
        <button class="btn small danger" onClick=${() => onForget(p)}>${t('ln_forget')}</button>`}</div>
    </div>
    ${p.exercises?.some(x => x.best) && html`<div style="margin-top:10px">${p.exercises.filter(x => x.best).map(x => html`<div style="font-size:14px;margin-top:4px">${t('sport_ex_' + x.id)}${x.kg ? ' · ' + x.kg : ''}
      <span class="muted">${' · ' + [t('sp_best', x.best), x.expected ? t('sp_expected', ...x.expected) : null, x.in_2_weeks ? t('sp_outlook', ...x.in_2_weeks) : null].filter(Boolean).join(' · ')}</span></div>`)}</div>`}
    <div style="margin-top:12px">
      ${p.sessions.length ? sessions.map(s => html`<${Session} key=${s.id} s=${s} person=${p} people=${ov.people} onMove=${onMove} />`) : html`<div class="muted" style="font-size:13px">${t('sp_none')}</div>`}
      ${p.sessions.length > 3 && !all && html`<button class="btn small" style="margin-top:8px" onClick=${() => setAll(true)}>${t('sp_sessions')} (${p.sessions.length})</button>`}
    </div>
  </div>`
}

export function Sport({ toast }) {
  const [ov, setOv] = useState(null)
  const [editing, setEditing] = useState(null)
  const [adding, setAdding] = useState(false)
  const load = useCallback(async () => {
    const o = await api('/api/sport').catch(e => { toast(e.message, true); return null })
    if (o) setOv(o)
  }, [])
  useEffect(() => {
    load()
    const i = setInterval(() => { if (!document.hidden) load() }, 5000)
    return () => clearInterval(i)
  }, [])
  const act = async (path, body, said) => {
    try { const o = await post(path, body); if (o?.people) setOv(o); else load(); if (said) toast(said); return true } catch (e) { toast(e.message, true); return false }
  }
  const save = async body => { if (await act('/api/sport/adult', body, t('ln_saved'))) { setEditing(null); setAdding(false) } }
  const forget = p => { if (confirm(t('sp_forget_confirm', p.name))) act('/api/sport/forget', { id: p.id }) }
  const open = p => act('/api/sport/open', { who: p.id }, t('ln_opened', p.name))
  const move = (p, s, to) => {
    const name = ov.people.find(x => x.id === to)?.name
    if (confirm(to === '-' ? t('sp_delete_confirm') : t('sp_move_confirm', name))) act('/api/sport/move', { who: p.id, session: s.id, to })
  }
  const adults = (ov?.people || []).filter(p => p.kind === 'adult'), kids = (ov?.people || []).filter(p => p.kind === 'child')
  const card = p => editing === p.id
    ? html`<${AdultForm} key=${p.id} adult=${p} accents=${ov.accents} onSave=${save} onCancel=${() => setEditing(null)} />`
    : html`<${PersonCard} key=${p.id} p=${p} ov=${ov} onEdit=${x => setEditing(x.id)} onForget=${forget} onOpen=${open} onMove=${move} />`
  return html`
    <div class="top"><h1>${t('ux_sport')}</h1></div>
    <p class="muted">${t('sp_hint')}</p>
    ${ov && !ov.camera && html`<p>${t('sp_no_camera')}</p>`}
    <${Sec} icon="SPORT" title=${t('sp_adults')} sub=${t('sp_adults_hint')} />
    <div class="grid setgrid">
      ${adults.map(card)}
      ${(adding || (ov && !adults.length))
        ? html`<${AdultForm} accents=${ov?.accents} onSave=${save} onCancel=${adults.length ? () => setAdding(false) : null} />`
        : ov && html`<div class="card wide"><button class="btn small" onClick=${() => setAdding(true)}>${t('sp_add')}</button></div>`}
    </div>
    ${ov?.gear && html`<${Sec} icon="SPORT" title=${t('sp_gear')} sub=${t('sp_gear_hint')} />
      <div class="grid setgrid"><${GearForm} gear=${ov.gear} onSave=${body => act('/api/sport/gear', body, t('ln_saved'))} /></div>`}
    ${kids.length > 0 && html`<${Sec} icon="SPORT" title=${t('sp_kids')} sub=${t('sp_kids_hint')} />
      <div class="grid setgrid">${kids.map(card)}</div>`}`
}
