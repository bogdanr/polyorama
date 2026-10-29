import { html, useState, useEffect, useCallback } from '../../vendor/preact-htm.js'
import { session, api, post, q, summarize } from '../core/api.js'
import { SaveMark, Sec, SettingCard, Switch, TextField, useSave } from '../core/controls.js'
import { t } from '../core/i18n.js'
import { useEditorDraft } from '../core/editor-draft.js'
import { Icon, Seg } from '../core/ui.js'
import { R18, R18Toggle } from '../core/adult.js'

// ---- Photos (photo gallery plan v1 phase 3): Immich server, key, collections ----------------------
// The key is write-only here: the unit answers with a hint (…ab12), never the key. People names
// come live from Immich; the cluster stores only their ids and the collection's own name.

/** Collection names by slot, for the gallery's scene option labels (loaded by App and Photos). */
export let COLLS = {}
export const loadColls = () => api('/api/immich/collections').then(r => {
  COLLS = Object.fromEntries((r?.collections || []).map(c => [c.slot, c.name])); return r
})
export const faceUrl = id => '/api/immich/person.jpg?' + q({ id, token: session })

export function Face({ p, on: isOn, onClick, small }) {
  return html`<button class=${'face' + (isOn ? ' on' : '') + (small ? ' small' : '')} onClick=${onClick} title=${p.name} aria-pressed=${!!isOn}>
    <img src=${faceUrl(p.id)} loading="lazy" alt="" /><span>${p.name}</span></button>`
}

export function ImmichServerCard({ st, urlDef, reload, toast }) {
  const [urlSt, saveUrl] = useSave()
  const [keySt, saveKey] = useSave()
  const [key, setKey] = useState('')
  const [all, setAll] = useState(true)
  const [tests, setTests] = useState(null)
  const [testing, setTesting] = useState(false)
  const setUrl = v => saveUrl(async () => {
    try { const r = await post('/api/settings', { immich_url: v }); if (r?.error) throw new Error(r.error); reload() }
    catch (e) { toast(e.message, true); throw e }
  })
  const storeKey = clear => saveKey(async () => {
    try {
      const r = await post('/api/immich/key', clear ? { clear: '1', target: all ? 'all' : 'self' } : { key: key.trim(), target: all ? 'all' : 'self' })
      setKey('')
      const bad = Object.entries(r?.units || {}).filter(([, v]) => v !== 'set' && v !== 'cleared')
      toast(bad.length ? bad.map(([u, v]) => `${u}: ${v}`).join(' · ') : t('web_done'), bad.length > 0)
      reload()
    } catch (e) { toast(e.message, true); throw e }
  })
  const test = async () => {
    setTesting(true)
    try { setTests((await post('/api/immich/test'))?.results || []) } catch (e) { toast(e.message, true) } finally { setTesting(false) }
  }
  return html`<${SettingCard} icon="GLOBE" title=${t('photos_server')} hint=${t('photos_url_hint')} state=${urlSt || keySt} wide=${true}>
    <div class="form" style="grid-template-columns:1fr">
      <label class="f">${t('cs_immich_url')}
        <${TextField} value=${urlDef?.value || ''} max=${urlDef?.max || 400} placeholder="http://… https://…" onSave=${setUrl} /></label>
      <label class="f">${t('photos_key')} · ${st?.key_set ? t('photos_key_set', st.key_hint || '') : t('photos_key_none')}
        <div class="row">
          <input class="txt" type="password" autocomplete="off" spellcheck="false" style="flex:1;min-width:200px" value=${key}
            placeholder=${t('photos_key_placeholder')} onInput=${e => setKey(e.target.value)} />
          <button class="btn small primary" disabled=${key.trim().length < 20} onClick=${() => storeKey(false)}>${t('photos_key_save')}</button>
          ${st?.key_set && html`<button class="btn small danger" onClick=${() => storeKey(true)}>${t('photos_key_clear')}</button>`}
        </div></label>
      <div class="row muted" style="font-size:13px">
        <${Switch} on=${all} onChange=${setAll} label=${t('photos_key_all')} />${t('photos_key_all')}</div>
      <div class="muted" style="font-size:12px">${t('photos_key_hint')}</div>
      <div class="row">
        <button class="btn small" disabled=${testing} onClick=${test}>${t('photos_test')}</button>
        ${tests && tests.map(r => html`<span class=${'pill ' + (r.ok && r.key_ok ? 'on' : 'alert')}>${r.url}: ${
          r.ok && r.key_ok ? t('photos_test_ok', r.version || '?', r.ms ?? 0) : r.ok ? t('photos_test_nokey') : (r.error || '?')}</span>`)}
      </div>
    </div>
  </${SettingCard}>`
}

export function CollectionEditor({ c, people, onCancel, onSave }) {
  const [draft, setDraft, clearDraft] = useEditorDraft('photos', c.slot, { name: c.name || '', mode: c.mode || 'any', sel: c.people || [], fav: !!c.fav, otd: !!c.otd, from: c.from ?? '', to: c.to ?? '' })
  const { name, mode, sel, fav, otd, from, to } = draft
  const set = key => value => setDraft(d => ({ ...d, [key]: typeof value === 'function' ? value(d[key]) : value }))
  const setName = set('name'), setMode = set('mode'), setSel = set('sel'), setFav = set('fav'), setOtd = set('otd'), setFrom = set('from'), setTo = set('to')
  const [find, setFind] = useState('')
  const [busy, setBusy] = useState(false)
  const toggle = id => setSel(s => s.includes(id) ? s.filter(x => x !== id) : s.length >= 10 ? s : [...s, id])
  const shown = (people || []).filter(p => !find || p.name.toLowerCase().includes(find.toLowerCase()))
  const ok = name.trim() && sel.length > 0
  const save = async () => {
    setBusy(true)
    try {
      const saved = await onSave({ slot: c.slot, name: name.trim(), mode, people: sel.join(','), fav: fav ? '1' : '0', otd: otd ? '1' : '0',
        from: String(from || ''), to: String(to || '') }); if (saved !== false) clearDraft()
    } finally { setBusy(false) }
  }
  return html`<div class="card wide coll-edit">
    <div class="form">
      <label class="f">${t('photos_name')}<input class="txt" maxlength="40" value=${name} onInput=${e => setName(e.target.value)} /></label>
      <label class="f">${t('photos_people')}
        <${Seg} value=${mode} onChange=${setMode} options=${[['any', t('photos_mode_any')], ['all', t('photos_mode_all')]]} /></label>
      <label class="f">${t('photos_from')}<input class="txt" type="number" min="1900" max="2100" value=${from} onInput=${e => setFrom(e.target.value)} /></label>
      <label class="f">${t('photos_to')}<input class="txt" type="number" min="1900" max="2100" value=${to} onInput=${e => setTo(e.target.value)} /></label>
    </div>
    <div class="row" style="margin:12px 0">
      <${Switch} on=${fav} onChange=${setFav} label=${t('photos_fav')} /><span>${t('photos_fav')}</span>
      <span style="width:16px" />
      <${Switch} on=${otd} onChange=${setOtd} label=${t('photos_otd')} /><span>${t('photos_otd')}</span>
    </div>
    <div class="muted" style="font-size:13px">${t('photos_people_hint')} (${sel.length}/10)</div>
    ${sel.length > 0 && html`<div class="faces" style="margin:8px 0">${sel.map(id => (people || []).find(p => p.id === id) || { id, name: '?' })
      .map(p => html`<${Face} key=${p.id} p=${p} on=${true} small=${true} onClick=${() => toggle(p.id)} />`)}</div>`}
    <input class="txt" placeholder=${t('photos_search')} value=${find} onInput=${e => setFind(e.target.value)} style="margin:8px 0;max-width:320px" />
    <div class="faces">${shown.map(p => html`<${Face} key=${p.id} p=${p} on=${sel.includes(p.id)} onClick=${() => toggle(p.id)} />`)}</div>
    <div class="row end" style="margin-top:14px">
      <button class="btn small" onClick=${onCancel}>${t('web_cancel')}</button>
      <button class="btn small primary" disabled=${!ok || busy} onClick=${save}>${t('web_save')}</button></div>
  </div>`
}

export function CollectionCard({ c, people, onEdit, onDelete, onShow, toast, reload }) {
  const [n, setN] = useState(null)
  useEffect(() => { api('/api/immich/collection?' + q({ slot: c.slot })).then(r => setN(r?.photos ?? null)).catch(() => setN(null)) }, [c])
  const who = c.people.map(id => (people || []).find(p => p.id === id) || { id, name: '?' })
  return html`<div class="card coll">
    <div class="row" style="justify-content:space-between">
      <div><div class="title" style="font-size:18px">${c.name}<${R18} on=${c.r18} /></div>
        <div class="muted" style="font-size:13px">${[c.people.length > 1 ? t(c.mode === 'all' ? 'photos_mode_all' : 'photos_mode_any') : null,
          c.fav ? t('photos_fav') : null, c.otd ? t('photos_otd') : null, c.from || c.to ? `${c.from || '…'}–${c.to || '…'}` : null,
          n != null ? t('photos_count', n) : null].filter(Boolean).join(' · ')}</div></div>
      <${Icon} name="FRAME" size=${30} /></div>
    <div class="faces" style="margin:10px 0">${who.map(p => html`<${Face} key=${p.id} p=${p} small=${true} onClick=${onEdit} />`)}</div>
    <div class="row"><button class="btn small primary" onClick=${onShow}>${t('photos_show')}</button>
      <button class="btn small" onClick=${onEdit}>${t('web_edit')}</button>
      <button class="btn small danger" onClick=${onDelete}>${t('web_delete')}</button>
      <${R18Toggle} k=${'gallery:' + c.slot} on=${c.r18} toast=${toast} after=${reload} /></div>
  </div>`
}

export function Photos({ toast, query }) {
  const [st, setSt] = useState(null)
  const [urlDef, setUrlDef] = useState(null)
  const [people, setPeople] = useState(null)
  const [book, setBook] = useState(null)
  const [editing, setEditing] = useState(null)
  const [exSt, saveEx] = useSave()
  const load = useCallback(async () => {
    const [s, defs] = await Promise.all([api('/api/immich').catch(() => null), api('/api/settings').catch(() => null)])
    setSt(s); setUrlDef((defs?.settings || []).find(d => d.key === 'immich_url') || null)
    loadColls().then(setBook).catch(() => {})
    if (s?.configured && s?.key_set) {
      api('/api/immich/people').then(r => setPeople((r?.people || []).filter(p => p.name).sort((a, b) => a.name.localeCompare(b.name))))
        .catch(e => { setPeople(null); toast(e.message, true) })
    }
  }, [])
  useEffect(() => { load() }, [])
  useEffect(() => { const refresh = () => { setEditing(null); load() }; addEventListener('polyorama-adult', refresh); return () => removeEventListener('polyorama-adult', refresh) }, [load])
  const ready = st?.configured && st?.key_set
  const colls = (book?.collections || []).filter(c => !query?.get('collection') || c.slot === query.get('collection'))
  const freeSlot = (book?.slots || ['c1', 'c2', 'c3', 'c4', 'c5', 'c6', 'c7', 'c8']).find(s => !(book?.collections || []).some(c => c.slot === s))
  const saveColl = async body => {
    try { const r = await post('/api/immich/collections', body); COLLS = Object.fromEntries((r?.collections || []).map(c => [c.slot, c.name])); setBook(r); setEditing(null); toast(t('web_done')); return true }
    catch (e) { toast(e.message, true); return false }
  }
  const del = async c => {
    if (!confirm(t('photos_delete_confirm', c.name))) return
    await saveColl({ slot: c.slot, delete: '1' })
  }
  const show = async c => {
    const r = await post('/api/actions/run?' + q({ id: 'scene.gallery', target: 'all', collection: c.slot })).catch(e => ({ ok: false, error: e.message }))
    toast(`${c.name}: ${summarize(r)}`, !r?.ok)
  }
  const ex = book?.exclude_people || []
  const toggleEx = id => saveEx(async () => {
    const next = ex.includes(id) ? ex.filter(x => x !== id) : [...ex, id]
    try { const r = await post('/api/immich/collections', { exclude_people: next.join(',') }); setBook(r) } catch (e) { toast(e.message, true); throw e }
  })
  return html`
    <div class="top"><h1>${t('photos_title')}</h1></div>
    <p class="muted">${t('photos_hint')}</p>
    <a class="btn small" href="#/settings/connections">${t('photos_server')} ›</a>

    <${Sec} icon="FRAME" title=${t('photos_collections')} sub=${t('photos_collections_hint')} />
    ${!ready ? html`<p class="muted">${t('photos_not_ready')}</p>` : html`
      <div class="grid setgrid">
        ${editing && html`<${CollectionEditor} key=${editing.slot} c=${editing} people=${people} onCancel=${() => setEditing(null)} onSave=${saveColl} />`}
        ${colls.filter(c => c.slot !== editing?.slot).map(c => html`<${CollectionCard} key=${c.slot} c=${c} people=${people}
          onEdit=${() => setEditing(c)} onDelete=${() => del(c)} onShow=${() => show(c)} toast=${toast} reload=${load} />`)}
        ${!editing && (freeSlot
          ? html`<button class="tile" onClick=${() => setEditing({ slot: freeSlot, name: '', mode: 'any', people: [] })}>
              <span class="muted" style="font-size:34px;line-height:34px">+</span><div class="lbl">${t('photos_new')}</div></button>`
          : html`<p class="muted">${t('photos_full')}</p>`)}
      </div>
      <details class="card" style="margin-top:var(--gap)">
        <summary>${t('photos_exclude')} (${ex.length}) <${SaveMark} state=${exSt} /></summary>
        <div class="muted" style="font-size:13px;margin:8px 0">${t('photos_exclude_hint')}</div>
        <div class="faces">${(people || []).map(p => html`<${Face} key=${p.id} p=${p} on=${ex.includes(p.id)} small=${true} onClick=${() => toggleEx(p.id)} />`)}</div>
      </details>`}`
}
