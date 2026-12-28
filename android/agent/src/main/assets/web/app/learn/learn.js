import { html, useState, useEffect, useCallback } from '../../vendor/preact-htm.js'
import { api, post } from '../core/api.js'
import { Sec } from '../core/controls.js'
import { t } from '../core/i18n.js'

// ---- Învățăm (plan learn-v1 §5, learn-v2): the children's profiles, progress and what is released --------
//
// Names live in the cluster doc only. Kids are never testers (§1.5): what is new stays in test until the
// adult test profile has tried it on the wall, then the parent releases it here.

const GRADES = [0, 1, 2, 3, 4, 5, 6, 7, 8]
const ROMAN = ['I', 'II', 'III', 'IV', 'V', 'VI', 'VII', 'VIII']
const gradeName = g => g === 0 ? t('ln_grade_0') : g === 1 ? t('ln_grade_1') : t('ln_grade_n', ROMAN[g - 1], g)
const STATES = { mastered: 'on', learning: '', due: 'alert', new: '' }

/** The grades an exam's programme can be chosen in. */
const EXAM_GRADES = [7, 8]
const EXAM_DAILY = 30, EXAM_CAP = 60

function ChildForm({ child, accents, programs, released, onSave, onCancel }) {
  const [name, setName] = useState(child?.name || '')
  const [grade, setGrade] = useState(child?.grade ?? 1)
  const [accent, setAccent] = useState(child?.accent ?? -1)
  const [daily, setDaily] = useState(child?.daily ?? 15)
  const [cap, setCap] = useState(child?.cap ?? 40)
  const [height, setHeight] = useState(child?.height ?? '')
  const [preview, setPreview] = useState(!!child?.preview)
  const [program, setProgram] = useState(child?.program || '')
  const [share, setShare] = useState(!!child?.shares)
  const [busy, setBusy] = useState(false)
  // A child who has a programme keeps it, even one no longer offered.
  const offered = [...new Set([...(programs || []), child?.program].filter(Boolean))]
  const pickProgram = p => {
    setProgram(p)
    if (p && daily < EXAM_DAILY) { setDaily(EXAM_DAILY); if (cap < EXAM_CAP) setCap(EXAM_CAP) }
  }
  // The 8th grade starts with the exam; the parent can take the general lessons instead.
  const pickGrade = g => {
    setGrade(g)
    if (g === EXAM_GRADES.at(-1) && !program && programs?.length) pickProgram(programs[0])
  }
  const save = async e => {
    e.preventDefault()
    if (!name.trim()) return
    setBusy(true)
    try {
      await onSave({ ...(child ? { id: child.id } : {}), name: name.trim(), grade, ...(accent >= 0 ? { accent } : {}), daily, cap: Math.max(cap, daily), preview: preview ? 1 : 0,
        program: EXAM_GRADES.includes(grade) ? program : '', share: share && !preview ? 1 : 0,
        ...(height && +height !== child?.height ? { height: +height } : {}) })
    } finally { setBusy(false) }
  }
  return html`<form class="card wide" onSubmit=${save}>
    <div class="title" style="font-size:16px">${child ? t('ln_edit', child.name) : t('ln_add')}</div>
    <label class="f">${t('ln_name')}
      <input class="txt" maxlength="24" autocomplete="off" value=${name} onInput=${e => setName(e.target.value)} placeholder=${t('ln_name_hint')} /></label>
    <label class="f">${t('ln_grade')}
      <select class="txt" value=${grade} onChange=${e => pickGrade(+e.target.value)}>
        ${GRADES.map(g => html`<option value=${g}>${gradeName(g)}</option>`)}</select></label>
    ${offered.length > 0 && EXAM_GRADES.includes(grade) && html`<label class="f">${t('ln_program')}
      <select class="txt" name="program" value=${program} onChange=${e => pickProgram(e.target.value)}>
        <option value="">${t('ln_program_general')}</option>
        ${offered.map(p => html`<option value=${p}>${t('ln_program_' + p.replaceAll('-', '_'))}</option>`)}</select>
      ${program && html`<span class="muted" style="font-size:13px">${t(released || preview ? 'ln_program_hint' : 'ln_program_test')}</span>`}</label>`}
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
      <label class="f">${t('ln_height')}
        <input class="txt" type="number" min="80" max="200" name="height" value=${height} onInput=${e => setHeight(e.target.value)} /></label>
    </div>
    <label class="f" style="flex-direction:row;align-items:flex-start;gap:10px;margin-top:8px">
      <input type="checkbox" checked=${preview} onChange=${e => setPreview(e.target.checked)} style="margin-top:4px" />
      <span>${t('ln_preview')}<br /><span class="muted" style="font-size:13px">${t('ln_preview_hint')}</span></span></label>
    ${!preview && html`<label class="f" style="flex-direction:row;align-items:flex-start;gap:10px;margin-top:8px">
      <input type="checkbox" name="share" checked=${share} onChange=${e => setShare(e.target.checked)} style="margin-top:4px" />
      <span>${t('ln_share')}<br /><span class="muted" style="font-size:13px">${t('ln_share_hint')}</span></span></label>`}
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

const KEY_STATES = { owned: 'on', learning: '', new: '' }
const GAMES = ['hands', 'fly', 'meteor', 'story', 'race', 'free']

/**
 * Tastez for one person (plan typing-v1): keys open, best speed, the keys by state, the best speed of each of the
 * last 14 days; Open on the wall; a test profile tries any game.
 */
function Typing({ who, ty, colour, onOpen, onTry, preview }) {
  const top = Math.max(ty.target_cpm || 1, ...ty.days.map(d => d.best_cpm), 1)
  const weak = ty.keys.filter(k => k.state === 'learning').sort((a, b) => (a.accuracy ?? 1) - (b.accuracy ?? 1)).slice(0, 5)
  return html`<div style="margin-top:12px;border-top:1px solid var(--faint,#2e2e2e);padding-top:10px">
    <div class="row" style="justify-content:space-between;align-items:flex-start">
      <div>
        <div style="font-size:15px">${t('item_typing')}</div>
        <div class="muted" style="font-size:13px">${ty.runs
          ? [t('ln_typing_keys', ty.known, ty.of), ty.best_cpm ? t('ln_typing_best', ty.best_cpm, Math.round(ty.best_cpm / 5)) : null, t('ln_typing_goal', ty.target_cpm)].filter(Boolean).join(' · ')
          : t('ln_typing_none')}</div>
        ${weak.length > 0 && html`<div style="font-size:13px;margin-top:4px">${t('ln_typing_weak', weak.map(k => k.key.toUpperCase()).join(' '))}</div>`}
      </div>
      <button class="btn small" onClick=${() => onOpen(who)}>${t('ln_typing_open')}</button>
    </div>
    <div class="row" style="align-items:flex-end;gap:4px;height:44px;margin-top:8px" aria-label=${t('ln_typing_days')}>
      ${ty.days.map(d => html`<div title=${`${d.day}: ${d.best_cpm} ${t('ln_typing_cpm')}, ${d.runs} ${t('ln_rounds')}`}
        style=${`flex:1;height:${Math.max(3, 40 * d.best_cpm / top)}px;border-radius:3px;background:${d.best_cpm ? colour : 'var(--faint,#2e2e2e)'}`}></div>`)}
    </div>
    <div style="display:flex;flex-wrap:wrap;gap:4px;margin-top:8px">
      ${ty.keys.map(k => html`<span class=${'pill ' + KEY_STATES[k.state]} style=${`font-size:12px;min-width:14px;text-align:center;${k.state === 'new' ? 'opacity:.45' : ''}`}
        title=${k.presses ? t('ln_typing_key_tip', k.presses, Math.round((k.accuracy ?? 0) * 100) + '%', k.ms ?? '–') : ''}>${k.key.toUpperCase()}</span>`)}
    </div>
    ${preview && html`<div style="display:flex;flex-wrap:wrap;gap:6px;margin-top:10px">
      ${GAMES.map(g => html`<button type="button" class="pill" style="cursor:pointer" onClick=${() => onTry(who, g)}>${t('typing_game_' + g)}</button>`)}</div>`}
  </div>`
}

/** The exam: the points on what the wall can check, the last weeks, the kinds of question missed again and again. */
function Exam({ x, colour }) {
  const weeks = x.weeks.some(w => w.answers)
  return html`<div style="margin-top:12px;border-top:1px solid var(--faint,#2e2e2e);padding-top:10px">
    ${x.test ? html`<div style="font-size:18px">${t('ln_exam_test', x.test.round, x.test.of)}</div>
        <div class="muted" style="font-size:13px">${t('ln_exam_test_hint')}</div>`
      : x.points && html`<div style="font-size:18px">${t('ln_exam_points', x.points.value, x.points.of)}</div>
        <div style="font-size:14px;margin-top:2px">${t('ln_exam_parts', x.points.numbers, x.points.geometry)}</div>
        <div class="muted" style="font-size:13px;margin-top:2px">${t('ln_exam_range', x.points.lo, x.points.hi)}</div>`}
    ${!x.test && html`<div style="font-size:14px;margin-top:6px">${t('ln_exam_known', x.known, x.topics)}</div>`}
    ${weeks && html`<div class="muted" style="font-size:13px;margin-top:10px">${t('ln_exam_weeks')}</div>
      <div class="row" style="align-items:flex-end;gap:8px;height:84px;margin-top:4px">
        ${x.weeks.map(w => { const p = w.answers ? Math.round(100 * w.right / w.answers) : 0
          return html`<div style="flex:1;text-align:center;font-size:12px" title=${t('ln_exam_week_tip', new Date(w.week).toLocaleDateString(), w.right, w.answers)}>
            ${w.answers ? p + '%' : ''}<div style=${`height:${Math.max(3, 0.6 * p)}px;border-radius:3px;background:${w.answers ? colour : 'var(--faint,#2e2e2e)'}`}></div></div>` })}
      </div>`}
    ${x.mistakes.length > 0 && html`<div style="font-size:14px;margin-top:10px">${t('ln_exam_mistakes')}</div>
      <ul style="margin:4px 0 0;padding-left:20px;font-size:14px">${x.mistakes.map(m => html`<li title=${m.topic}>${t('ln_exam_missed', m.name, m.missed, m.of)}</li>`)}</ul>`}
  </div>`
}

function GuestCard({ g, accents, onOpen, onForget }) {
  const colour = accents?.[g.accent] || '#3FD8E8'
  return html`<div class="card wide">
    <div class="row" style="justify-content:space-between;align-items:flex-start">
      <div>
        <div class="title" style="font-size:18px;color:${colour}">${g.name}</div>
        <div class="muted" style="font-size:13px">${t('ln_guest_last', new Date(g.last).toLocaleDateString())}</div>
      </div>
      <button class="btn small danger" onClick=${() => onForget(g)}>${t('ln_forget')}</button>
    </div>
    <${Typing} who=${g} ty=${g.typing} colour=${colour} onOpen=${onOpen} />
  </div>`
}

function ChildCard({ c, accents, onEdit, onForget, onOpen, onTry, onType, onTypeTry, wall }) {
  const colour = accents?.[c.accent] || '#3FD8E8'
  const mastered = c.skills.filter(s => s.state === 'mastered' || s.state === 'due').length
  const next = c.next.map(id => c.skills.find(s => s.id === id)?.title).filter(Boolean)
  const here = wall?.open && wall.child === c.id
  return html`<div class="card wide">
    <div class="row" style="justify-content:space-between;align-items:flex-start">
      <div>
        <div class="title" style="font-size:20px;color:${colour}">${c.name}${c.preview && html` <span class="pill" style="font-size:12px;vertical-align:middle">${t('ln_test_badge')}</span>`}</div>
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
    ${c.exam && html`<${Exam} x=${c.exam} colour=${colour} />`}
    ${c.preview && html`<div class="muted" style="font-size:13px;margin-top:10px">${t('ln_try_hint')}</div>`}
    <div style="display:flex;flex-wrap:wrap;gap:6px;margin-top:10px">
      ${c.skills.map(s => {
        const label = `${s.title}${s.recent != null ? ` · ${Math.round(s.recent * 100)}%` : ''}`
        // A test profile tries any skill on the wall at once; a child's skills are only shown.
        return c.preview
          ? html`<button type="button" class=${'pill ' + STATES[s.state]} style="cursor:pointer" onClick=${() => onTry(c, s)}>${label}</button>`
          : html`<span class=${'pill ' + STATES[s.state]} title=${s.answers ? t('ln_skill_tip', s.right, s.answers) : ''}>${label}</span>`
      })}
    </div>
    ${c.typing && html`<${Typing} who=${c} ty=${c.typing} colour=${colour} onOpen=${onType} onTry=${onTypeTry} preview=${c.preview} />`}
  </div>`
}

const PACKS = {
  voice: ['ln_pack_voice', 'ln_pack_voice_hint'], read: ['ln_pack_read', 'ln_pack_read_hint'], problems: ['ln_pack_problems', 'ln_pack_problems_hint'],
  typing: ['ln_pack_typing', 'ln_pack_typing_hint'], table: ['ln_pack_table', 'ln_pack_table_hint'], exam: ['ln_pack_exam', 'ln_pack_exam_hint'],
}

/** What the children get: each new pack in test until the parent releases it (plan v1 §1.5). */
function Packs({ packs, voice, onRelease, onSay }) {
  return html`<div class="card wide">
    ${packs.map(p => html`<div class="row" style="justify-content:space-between;align-items:flex-start;gap:12px;padding:8px 0">
      <div style="flex:1">
        <div style="font-size:15px">${t(PACKS[p.id]?.[0] || p.id)}
          <span class=${'pill' + (p.state === 'released' ? ' on' : '')} style="margin-left:8px;font-size:12px">${t(p.state === 'released' ? 'ln_state_released' : 'ln_state_preview')}</span></div>
        <div class="muted" style="font-size:13px">${t(PACKS[p.id]?.[1] || '')}</div>
        ${p.id === 'voice' && voice && html`<div class="muted" style="font-size:12px;margin-top:2px">${t('ln_voice_kept', voice.kept || 0)}</div>`}
      </div>
      <div class="row">
        ${p.id === 'voice' && html`<button class="btn small" onClick=${onSay}>${t('ln_voice_check')}</button>`}
        <button class=${'btn small' + (p.state === 'released' ? '' : ' primary')} onClick=${() => onRelease(p.id, p.state === 'released' ? 'preview' : 'released')}>
          ${t(p.state === 'released' ? 'ln_unrelease' : 'ln_release')}</button>
      </div>
    </div>`)}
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
  const tryOn = async (c, s) => {
    try { await post('/api/learn/open', { child: c.id, skill: s.id }); toast(t('ln_opened', s.title)); load() } catch (e) { toast(e.message, true) }
  }
  const release = async (pack, state) => {
    try { setOv(await post('/api/learn/release', { pack, state })); toast(t('ln_saved')) } catch (e) { toast(e.message, true) }
  }
  const sayLine = async () => {
    try { await post('/api/learn/say', { text: t('ln_voice_line') }) } catch (e) { toast(e.message, true) }
  }
  const type = async w => {
    try { await post('/api/learn/typing/open', { who: w.id }); toast(t('ln_opened', w.name)); load() } catch (e) { toast(e.message, true) }
  }
  const typeTry = async (w, game) => {
    try { await post('/api/learn/typing/open', { who: w.id, game }); toast(t('ln_opened', t('typing_game_' + game))); load() } catch (e) { toast(e.message, true) }
  }
  const forgetGuest = async g => {
    if (!confirm(t('ln_guest_forget_confirm', g.name))) return
    try { setOv(await post('/api/learn/guest/forget', { id: g.id })) } catch (e) { toast(e.message, true) }
  }
  const kids = ov?.children || []
  const guests = ov?.guests || []
  const examOut = ov?.packs?.some(p => p.id === 'exam' && p.state === 'released')
  return html`
    <div class="top"><h1>${t('ux_learn')}</h1></div>
    <p class="muted">${t('ln_hint')}</p>
    ${ov && ov.romanian === false && html`<p>${t('ln_only_ro')}</p>`}
    <${Sec} icon="SPARK" title=${t('ln_children')} sub=${t('ln_children_hint')} />
    <div class="grid setgrid">
      ${kids.map(c => editing === c.id
        ? html`<${ChildForm} key=${c.id} child=${c} accents=${ov.accents} programs=${ov.programs} released=${examOut} onSave=${save} onCancel=${() => setEditing(null)} />`
        : html`<${ChildCard} key=${c.id} c=${c} accents=${ov.accents} wall=${ov.wall} onEdit=${x => setEditing(x.id)} onForget=${forget} onOpen=${open} onTry=${tryOn}
            onType=${type} onTypeTry=${typeTry} />`)}
      ${(adding || (ov && !kids.length))
        ? html`<${ChildForm} accents=${ov?.accents} programs=${ov?.programs} released=${examOut} onSave=${save} onCancel=${kids.length ? () => setAdding(false) : null} />`
        : html`<div class="card wide"><button class="btn small" onClick=${() => setAdding(true)}>${t('ln_add')}</button></div>`}
    </div>
    ${guests.length > 0 && html`
      <${Sec} icon="SPARK" title=${t('ln_guests')} sub=${t('ln_guests_hint')} />
      <div class="grid setgrid">${guests.map(g => html`<${GuestCard} key=${g.id} g=${g} accents=${ov.accents} onOpen=${type} onForget=${forgetGuest} />`)}</div>`}
    ${ov?.packs?.length > 0 && html`
      <${Sec} icon="SPARK" title=${t('ln_packs')} sub=${t('ln_packs_hint')} />
      <div class="grid setgrid"><${Packs} packs=${ov.packs} voice=${ov.voice} onRelease=${release} onSay=${sayLine} /></div>`}`
}
