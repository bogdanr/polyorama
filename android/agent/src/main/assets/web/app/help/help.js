import { html, useState, useEffect } from '../../vendor/preact-htm.js'
import { api, post, q } from '../core/api.js'
import { t } from '../core/i18n.js'

// ---- How to play (SMC-PAD plan PD8) ----------------------------------------------------------------
//
// One page per thing to play: the menu, the pad as a remote, VMS-1, the Experimental synth. Each shows its lesson
// step by step (the wall's own lines, GET /api/tutorial), the pad's cheat sheet for every mode (the wall's own views,
// GET /api/tutorial/sheets: what the HUDs and Pad Live draw) and "Start the lesson on the wall". Nothing here sounds:
// only that button acts, on the wall this page talks to (VMS-1's and the synth's lessons open their instrument).
//
// A mode has a second sheet where PAD BANK shows other pads (VMS-1: an instrument played, then its 16 steps written),
// named after its mode ("Drums · after PAD BANK"). Every knob is named for both knob banks, as on the wall's own help:
// what it is at first, then in amber what it is after KNOB BANK.

export const TOPICS = [
  { id: 'menu', title: 'tut_menu', lessons: ['menu'], keys: ['help_menu_remote_keys', 'help_menu_ds4_keys'] },
  { id: 'pad', title: 'tut_pad', lessons: ['pad'], sheet: 'remote' },
  { id: 'vms', title: 'pad_r_vms', lessons: ['vms_first_beat', 'vms_jamming'], sheet: 'vms' },
  { id: 'synth', title: 'pad_r_synth', lessons: ['synth_first_song'], sheet: 'synth' },
]
const INPUT_LABEL = { remote: 'help_with_remote', ds4: 'help_with_ds4', pad: 'help_with_pad', phone: 'help_with_phone' }
// the transport buttons as printed on the SMC-PAD (Stop is two bars there)
const BUTTONS = [['prev', '<'], ['next', '>'], ['play', '▶'], ['stop', '‖'], ['record', '●']]
// the knobs in one column, as the wall's help draws them
const KNOB_ORDER = [7, 6, 5, 4, 3, 2, 1, 0]   // 8 at the top to 1 at the bottom (owner 2026-12-04)
const word = k => k ? t(k) : ''

/**
 * One sheet: the pads as they lie (pad 13 top-left), the knobs in one column (8 at the top), the buttons, its hint.
 * A knob's two names come from the wall (`knob_names`, `knob_names_2`); a wall that does not send them yet names the
 * knobs of the one bank it shows.
 */
const used = k => k && k !== 'pad_r_unused'
const knob = (one, two, i) => html`<span class=${used(one) || two ? '' : 'faint'}><b>K${i + 1}</b> ${used(one) ? word(one) : two ? '–' : word(one)}${two
  ? html` <span class="helpknob2">${word(two)}</span>` : ''}</span>`

function Sheet({ v }) {
  const rows = [3, 2, 1, 0].map(r => [0, 1, 2, 3].map(c => v.pads[r * 4 + c]))
  const one = v.knob_names || (v.knobs || []).map(k => k.label), two = v.knob_names_2 || []
  const name = word(v.mode) + (v.bank_name ? ' · ' + word(v.bank_name) : '')
  return html`<section class="helpsheet" aria-label=${name} data-bank=${v.bank || 0}>
    <h3>${name}</h3>
    ${v.hint && html`<p class="muted">${word(v.hint)}</p>`}
    <div class="helppads" role="list" aria-label=${t('help_pads')}>${rows.flat().map(p => html`<span role="listitem"
      class=${'helppad ' + (p?.level || 'off')} style=${p?.color && p.color !== '#000000' ? `--c:${p.color}` : ''}>${p?.text || word(p?.label)}</span>`)}</div>
    <div class="helpknobs" aria-label=${t('help_knobs')}>${(one.length === 8 ? KNOB_ORDER : one.map((_, i) => i)).map(i => knob(one[i], two[i], i))}
      ${two.some(Boolean) && html`<span class="helpknob2 helpknoblegend">${t('pad_help_knobs_2')}</span>`}</div>
    <div class="helpbuttons" aria-label=${t('help_buttons')}>${BUTTONS.filter(([id]) => v.buttons?.[id]).map(([id, sym]) => html`<span><b>${sym}</b> ${word(v.buttons[id].label)}</span>`)}</div>
  </section>`
}

function Lesson({ l, toast }) {
  const inputs = Object.keys(l.lines || {})
  const [input, setInput] = useState(inputs.includes('pad') && l.inputs?.[0] === 'pad' ? 'pad' : inputs[0])
  const [busy, setBusy] = useState(false)
  const start = async () => {
    setBusy(true)
    try {
      const r = await post('/api/tutorial/start?' + q({ id: l.id, input, open: 1 }))
      if (r?.error || r?.ok === false) throw new Error(r.error || t('ux_unavailable'))
      toast(t('help_on_wall'))
    } catch (e) { toast(e.message, true) } finally { setBusy(false) }
  }
  return html`<article class="card helplesson" data-lesson=${l.id}>
    <div class="helplessonhead"><div><h2>${word(l.title)}${l.done ? html` <span class="helpdone" title=${t('help_done')}>✓</span>` : ''}</h2>
      <p class="muted">${word(l.about)}</p></div>
      <button class="btn primary helpstart" disabled=${busy} onClick=${start}>${busy ? '…' : t('help_start_on_wall')}</button></div>
    ${inputs.length > 1 && html`<div class="filterchips" role="tablist" aria-label=${t('help_lesson_steps')}>${inputs.map(i => html`<button role="tab"
      class=${'filterchip' + (i === input ? ' on' : '')} aria-selected=${i === input} onClick=${() => setInput(i)}>${t(INPUT_LABEL[i])}</button>`)}</div>`}
    <ol class="helpsteps">${(l.lines?.[input] || []).map((k, i) => html`<li>${word(k)}</li>`)}</ol>
  </article>`
}

export function Help({ toast, query }) {
  const topic = TOPICS.find(x => x.id === query?.get('topic')) || TOPICS[0]
  const [data, setData] = useState(null), [sheets, setSheets] = useState(null), [error, setError] = useState('')
  const load = () => api('/api/tutorial').then(setData).catch(e => setError(e.message))
  useEffect(() => { load(); api('/api/tutorial/sheets').then(setSheets).catch(() => setSheets({ sheets: {} })) }, [])
  const go = id => { location.hash = '#/library/help?topic=' + id }
  const reset = async () => { try { await post('/api/tutorial/reset'); toast(t('help_reset_done')); load() } catch (e) { toast(e.message, true) } }
  const lessons = (data?.lessons || []).filter(l => topic.lessons.includes(l.id))
  const modes = topic.sheet ? sheets?.sheets?.[topic.sheet] || [] : []
  return html`<div class="helppage">
    <div class="top"><div><p class="eyebrow">${t('help_title')}</p><h1>${t('help_how_to_play')} · ${word(topic.title)}</h1>
      <p class="sub">${t('help_lessons_intro')}</p></div></div>
    <div class="filterchips helptopics" role="tablist">${TOPICS.map(x => html`<button role="tab" class=${'filterchip' + (x.id === topic.id ? ' on' : '')}
      aria-selected=${x.id === topic.id} onClick=${() => go(x.id)}>${word(x.title)}</button>`)}</div>
    ${error ? html`<div class="empty-state" role="status"><p>${error}</p></div>` : !data ? html`<div class="muted">…</div>`
      : lessons.map(l => html`<${Lesson} key=${l.id} l=${l} toast=${toast} />`)}
    ${topic.keys && html`<div class="card helpkeys">${topic.keys.map(k => html`<p>${t(k)}</p>`)}</div>`}
    ${modes.length > 0 && html`<h2 class="helph">${t('help_with_pad')}</h2>
      <p class="helppadhelp">${t('pad_help_hint')}</p>
      <p class="helppadhelp">${t('pad_help_menu_hint')}</p>
      ${modes.length > 1 && html`<p class="muted">${t('help_modes')}</p>`}
      <div class="helpsheets">${modes.map(v => html`<${Sheet} key=${v.mode + '/' + (v.bank || 0)} v=${v} />`)}</div>`}
    ${data && html`<h2 class="helph">${t('help_lessons')}</h2>
      <ul class="helplist">${data.lessons.map(l => html`<li><a href=${'#/library/help?topic=' + (TOPICS.find(x => x.lessons.includes(l.id))?.id || 'menu')}>${word(l.title)}</a>
        <span class="muted">${l.done ? '✓ ' + t('help_done') : l.step != null ? t('help_lesson_step', l.step, l.steps) : ''}</span></li>`)}</ul>
      <button class="btn helpreset" onClick=${reset}>${t('help_reset')}</button>`}
  </div>`
}
