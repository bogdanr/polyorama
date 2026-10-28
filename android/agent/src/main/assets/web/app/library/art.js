import { html, useState, useEffect, useRef, useCallback } from '../../vendor/preact-htm.js'
import { api, onUnauthorized, post, q, summarize } from '../core/api.js'
import { Switch } from '../core/controls.js'
import { LANG, has, t } from '../core/i18n.js'
import { Seg } from '../core/ui.js'
import { FrameGL } from './frame-gl.js'

// ---- Art (art gallery plan): curated collections from any source ----------------------------------
// A collection is one small JSON file (`*.polygallery.json`): its look (frame, mat, label, works per
// wall, order, pace) and its works as image URLs with label texts. No image is stored in it: every
// wall fetches the works itself and keeps a small copy for offline use.

/** Art collection titles by gallery slot (a1..a32), for the scene option labels. */
export let ARTS = {}
export const loadArts = () => api('/api/art').then(r => {
  ARTS = Object.fromEntries((r?.collections || []).filter(c => c.slot).map(c => [c.slot, c.title])); return r
})
/** Empty art slots are not offered in the scene's collection list. */
export const optShown = (p, o) => !(p.key === 'collection' && /^a\d+$/.test(o) && !ARTS[o])

/** The frames the editor offers, in the order a curator thinks of them (the shader's order is FRAME_STYLES). */
export const ART_STYLES = ['period', 'black', 'white', 'oak', 'walnut', 'gold', 'baroque', 'cassetta', 'ebony', 'whitegold', 'silver', 'shadowbox', 'flat', 'none', 'vignette']
export const ART_MEDIA = ['painting', 'photograph', 'print', 'drawing']
export const ART_SCHOOLS = ['italian', 'flemish', 'dutch', 'spanish', 'french', 'impressionist', 'german', 'british', 'russian', 'romanian', 'american', 'japanese', 'other']
const FRAME_WIDTH = { black: 0.04, oak: 0.05, white: 0.04, gold: 0.08, flat: 0.04, none: 0, walnut: 0.06, silver: 0.045, shadowbox: 0.06,
  baroque: 0.12, ebony: 0.09, cassetta: 0.1, whitegold: 0.06, vignette: 0.08 }
/** The frame a museum would give a work (core/gallery/PeriodFrame.kt). */
export function periodFrame(yearText, school, medium) {
  if (medium === 'photograph') return 'black'
  if (medium === 'print' || medium === 'drawing') return 'oak'
  if (school === 'impressionist') return 'whitegold'
  const y = +(String(yearText || '').match(/\d{4}/) || [])[0]
  if (!y) return 'gold'
  return y < 1600 ? 'cassetta' : y < 1700 ? (school === 'dutch' || school === 'flemish' ? 'ebony' : 'baroque')
    : y < 1800 ? 'baroque' : y < 1910 ? 'gold' : 'black'
}
/** The liner a frame carries around a painting (core PeriodFrame.slip): [style, width]. */
export const frameSlip = style => ({ baroque: ['gilt', 0.012], ebony: ['gilt', 0.012], gold: ['linen', 0.02], cassetta: ['linen', 0.02],
  whitegold: ['linen', 0.015], oak: ['linen', 0.015], walnut: ['linen', 0.015] })[style] || ['none', 0]

/** The look one work hangs with: its own overrides, and a `period` frame resolved (core ArtItem.frame). */
export function workLook(look, it) {
  const L = artLook(look)
  const medium = it?.medium || L.medium, school = it?.school || L.school
  let style = it?.frame?.style || L.frame.style
  let width = it?.frame?.width ?? (it?.frame?.style ? FRAME_WIDTH[style] : L.frame.width)
  if (style === 'period') {
    style = periodFrame(it?.year, school, medium)
    width = medium === 'photograph' && style === 'black' ? 0.02 : FRAME_WIDTH[style]
  }
  // A work may also override its passepartout and label (as the walls read them, core ArtLook.parse).
  const label = typeof it?.label === 'boolean' ? { ...L.label, show: it.label } : { ...L.label, ...(it?.label || {}) }
  // Paintings: no passepartout, the frame's own liner. Works on paper: the passepartout, no liner.
  const painting = medium === 'painting'
  const [slipStyle, slipWidth] = painting ? frameSlip(style) : ['none', 0]
  const mat = { ...L.mat, ...(it?.mat || {}) }
  return { ...L, frame: { ...L.frame, ...(it?.frame || {}), style, width }, mat: { ...mat, width: painting ? 0 : mat.width },
    slip: { style: slipStyle, width: slipWidth }, label, medium, school }
}
/** Colours the preview uses for the textured mouldings (the wall draws them with grain and light). */
export const ART_MOULD = { gold: '#b8913f', oak: '#7a5532', black: '#151413', white: '#dcd9d3' }
/**
 * Passepartout colours: a few that work on a projected wall. Pure white glares next to the dark
 * wall, so the whites are softened; the darks suit photographs. Keep in sync with core ArtLook.MATS.
 */
export const ART_MATS = [
  ['white', '#f3f1ec'], ['ivory', '#ebe3d0'], ['cream', '#ded2b4'],
  ['stone', '#b9b6ae'], ['charcoal', '#3b3a38'], ['black', '#141414'],
]
export const artText = (v, lang = LANG) => typeof v === 'string' ? v : (v?.[lang] ?? v?.en ?? Object.values(v || {})[0] ?? '')
export const artSlug = s => {
  const x = (s || '').normalize('NFD').replace(/[̀-ͯ]/g, '').toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 30)
  return /^[a-z]/.test(x) && x.length >= 2 ? x : ('c-' + x).slice(0, 32).replace(/-+$/, '') || 'collection'
}
/**
 * Collection texts (name, description, a work's title and description) are `{"en": …, "fr": …}`:
 * English is the primary language and always there; any other language is just another key, so
 * nothing about Romanian (or any language) is built in. The walls show their own language, else English.
 */
export const ART_PRIMARY = 'en'
const LANG_CODE = /^[a-z]{2,3}(-[A-Za-z0-9]{2,8})?$/
/** Languages offered by "Add language" (any other code can be typed). */
const ART_LANG_OFFER = ['ro', 'fr', 'de', 'it', 'es', 'pt', 'nl', 'pl', 'hu', 'cs', 'sk', 'bg', 'el', 'sv', 'da', 'fi', 'nb',
  'ru', 'uk', 'tr', 'he', 'ar', 'ja', 'zh', 'ko']
/** The languages a collection's texts use: English first. */
export const artLangs = p => {
  const s = new Set([ART_PRIMARY])
  const scan = v => { if (v && typeof v === 'object' && !Array.isArray(v)) for (const k of Object.keys(v)) if (LANG_CODE.test(k)) s.add(k) }
  scan(p?.name); scan(p?.description)
  for (const it of p?.items || []) { scan(it.title); scan(it.description) }
  return [...s]
}
export const langName = code => {
  try { const n = new Intl.DisplayNames([LANG], { type: 'language' }).of(code); return n ? n[0].toUpperCase() + n.slice(1) : code } catch (e) { return code }
}
/** [v] (a text or a language map) with [lang] set to [text] (empty removes it). */
const i18nSet = (v, lang, text) => {
  const o = typeof v === 'string' ? { [ART_PRIMARY]: v } : { ...(v || {}) }
  if (text) o[lang] = text; else delete o[lang]
  return o
}
const i18nDrop = (v, lang) => {
  if (!v || typeof v !== 'object' || Array.isArray(v)) return v
  const o = { ...v }; delete o[lang]; return o
}
/** Empty translations out, and a map with only English back to a plain text where that is what it was. */
const i18nClean = v => {
  if (!v || typeof v !== 'object' || Array.isArray(v)) return v
  const o = Object.fromEntries(Object.entries(v).filter(([, x]) => typeof x === 'string' && x.trim()))
  return Object.keys(o).length ? o : undefined
}

export const artThumb = u => /Special:FilePath/.test(u || '') ? u.replace(/width=\d+/, 'width=320') : u

// The file as typed (api() would re-encode it); 422 = the collection has issues, shown in the editor.
export const postText = (path, text) => api(path, { method: 'POST', text }).catch(e => { if (e.status === 422 && e.data) return e.data; throw e })

export function saveFile(name, text) {
  const a = document.createElement('a')
  a.href = URL.createObjectURL(new Blob([text], { type: 'application/json' }))
  a.download = name
  document.body.appendChild(a); a.click(); a.remove()
  setTimeout(() => URL.revokeObjectURL(a.href), 2000)
}

export const pickFile = () => new Promise(res => {
  const i = document.createElement('input')
  i.type = 'file'; i.accept = '.json,application/json'
  i.onchange = () => { const f = i.files?.[0]; if (!f) return res(null); f.text().then(res) }
  i.click()
})

/** The look with defaults (the same ones the walls use, core/gallery/ArtPack.kt). */
export const artLook = l => ({
  frame: { style: 'black', color: '#1a1a1a', width: 0.04, ...(l?.frame || {}) },
  mat: { color: '#f3f1ec', width: 0.10, ...(l?.mat || {}) },
  label: { show: true, size: 1, ...(typeof l?.label === 'boolean' ? { show: l.label } : l?.label || {}) },
  perWall: l?.perWall ?? 1, order: l?.order || 'shuffle', paceS: l?.paceS ?? 180, brightness: l?.brightness ?? 1,
  height: l?.height ?? 0.74,
  medium: l?.medium || 'painting', school: l?.school || '', tone: l?.tone || 'museum', intro: l?.intro ?? true,
})

/**
 * Where a work and its label go on one wall: the walls' museum hang (core/photos/Hang.kt), in wall
 * units (1280 x 720, y down here). Returns { outer, photo, mould, mat, label, below }.
 */
export function artPlace(count, i, aspect, mould, mat, label, ls = 1, maxH = 0.74, slip = 0) {
  const W = 1280, H = 720, M = 40, G = 44, EDGE = 8, MAXH = Math.min(Math.max(0.3, Math.min(1, maxH)) * H, H - 2 * EDGE), LG = 18, LW = 230, LMIN = 150, LBH = 104
  const n = Math.max(1, Math.min(4, count))
  const cw = (W - 2 * M - (n - 1) * G) / n
  const col = { x: M + i * (cw + G), w: cw }
  const a = aspect > 0.05 ? aspect : 0.8
  const s = mould + mat + slip
  const lsc = Math.min(2, Math.max(0.5, ls))
  const lw = Math.min(LW * lsc, col.w * 0.4)
  const beside = label && lw >= LMIN * Math.min(1, lsc) && col.w - (lw + LG) > col.w * 0.5
  const below = label && !beside
  const availH = below ? MAXH - LG - LBH * lsc : MAXH
  const [ux, uy] = a >= 1 ? [a + 2 * s, 1 + 2 * s] : [1 + 2 * s, 1 / a + 2 * s]
  const fit = aw => Math.max(0, Math.min(aw / ux, availH / uy))
  let short, shift = 0
  if (beside) {
    const sym = fit(col.w - 2 * (lw + LG)), grp = fit(col.w - (lw + LG))
    if (sym >= grp * 0.85) short = sym; else { short = grp; shift = -(lw + LG) / 2 }
  } else short = fit(col.w)
  const ow = short * ux, oh = short * uy
  const cx = col.x + col.w / 2 + shift
  const band = below ? LG + LBH * lsc : 0
  // On the eye line, but never off the wall (core/photos/Hang.kt).
  const cy = Math.min(Math.max(H * 0.48 - band / 2, EDGE + oh / 2), Math.max(EDGE + oh / 2, H - EDGE - band - oh / 2))
  const outer = { x: cx - ow / 2, y: cy - oh / 2, w: ow, h: oh }
  const inset = s * short
  const photo = { x: outer.x + inset, y: outer.y + inset, w: ow - 2 * inset, h: oh - 2 * inset }
  const lab = beside ? { x: outer.x + ow + LG, y: outer.y, w: lw, h: oh }
    : below ? { x: Math.min(outer.x, col.x + col.w - Math.max(ow, Math.min(col.w, LW * lsc))), y: outer.y + oh + LG, w: Math.max(ow, Math.min(col.w, LW * lsc)), h: LBH * lsc }
    : null
  return { outer, photo, mould: mould * short, mat: mat * short, slip: slip * short, label: lab, below }
}

/** A wall drawn in the browser: black, the frame, the mat, the work and its label, with the walls' fonts. */
export function ArtPreview({ look, item, lang = LANG }) {
  const ref = useRef(null)
  const glRef = useRef(null)
  const fgl = useRef(null)
  const [glOk, setGlOk] = useState(0)
  // The frames come from the walls' own shader (WebGL2); without it, flat colours stand in.
  useEffect(() => {
    try { const f = new FrameGL(glRef.current); fgl.current = f; f.ready.then(() => setGlOk(1), () => { fgl.current = null; setGlOk(-1) }) }
    catch (e) { setGlOk(-1) }
  }, [])
  const [img, setImg] = useState(null)
  const [fonts, setFonts] = useState(0)
  useEffect(() => {
    if (!document.fonts) return
    Promise.all(['italic 500 20px PolyTitle', '400 14px PolySans'].map(f => document.fonts.load(f))).then(() => setFonts(1)).catch(() => {})
  }, [])
  useEffect(() => {
    if (!item?.url) { setImg(null); return }
    const i = new Image(); i.onload = () => setImg(i); i.onerror = () => setImg(null); i.src = item.url
  }, [item?.url])
  useEffect(() => {
    const c = ref.current; if (!c) return
    const g = c.getContext('2d'), k = c.width / 1280
    g.fillStyle = '#000'; g.fillRect(0, 0, c.width, c.height)
    // The selected work as the walls hang it: its period frame, its slip or passepartout.
    const L = workLook(look, item)
    const n = Math.max(1, Math.min(4, +L.perWall || 1))
    const aspect = img ? img.naturalWidth / img.naturalHeight : 0.78
    // No frame means the bare work: no passepartout or slip either (the walls do the same). A
    // vignette is bare too, its edges fading to black over the frame's width (core ArtLook.fadeShown).
    const vignette = L.frame.style === 'vignette'
    const bare = L.frame.style === 'none' || vignette
    const mould = bare ? 0 : +L.frame.width
    const slip = bare || L.slip.style === 'none' ? 0 : +L.slip.width
    const frames = []
    for (let i = 0; i < n; i++) {
      const p = artPlace(n, i, aspect, mould, bare ? 0 : +L.mat.width, !!L.label.show, +L.label.size, +L.height, slip)
      if (vignette) {
        // Whole canvas pixels: a part-covered edge pixel of the work would escape the shader's fade
        // and show as a faint rectangle round it (the walls draw the work in the shader itself).
        const x0 = Math.round(p.photo.x * k), y0 = Math.round(p.photo.y * k)
        const x1 = Math.round((p.photo.x + p.photo.w) * k), y1 = Math.round((p.photo.y + p.photo.h) * k)
        p.photo = p.outer = { x: x0 / k, y: y0 / k, w: (x1 - x0) / k, h: (y1 - y0) / k }
      }
      const R = r => [r.x * k, r.y * k, r.w * k, r.h * k]
      if (fgl.current && glOk === 1) {
        // A vignette gets a few px of black round it (the shader's band for it), see frame.frag.
        const pad = vignette ? 4 : 0
        frames.push({ outer: { x: p.outer.x * k - pad, y: p.outer.y * k - pad, w: p.outer.w * k + 2 * pad, h: p.outer.h * k + 2 * pad },
          mould: p.mould * k + pad, mat: p.mat * k, slip: p.slip * k, slipStyle: L.slip.style, style: L.frame.style,
          frameColor: L.frame.color, matColor: L.mat.color, fade: vignette ? +L.frame.width * Math.min(p.photo.w, p.photo.h) * k : 0 })
      } else {
        if (p.mould > 0) {
          g.fillStyle = L.frame.style === 'flat' ? L.frame.color : ART_MOULD[L.frame.style] || '#222'
          g.fillRect(...R(p.outer))
        }
        g.fillStyle = L.mat.color
        g.fillRect(p.outer.x * k + p.mould * k, p.outer.y * k + p.mould * k, (p.outer.w - 2 * p.mould) * k, (p.outer.h - 2 * p.mould) * k)
      }
      if (img) g.drawImage(img, ...R(p.photo)); else { g.fillStyle = '#333'; g.fillRect(...R(p.photo)) }
      if (vignette && !(fgl.current && glOk === 1)) {
        // Without WebGL: the same fade, side by side (the walls round its corners).
        const [x, y, w, h] = R(p.photo), d = +L.frame.width * Math.min(w, h)
        for (const [x0, y0, x1, y1, rx, ry, rw, rh] of [[x, 0, x + d, 0, x, y, d, h], [x + w, 0, x + w - d, 0, x + w - d, y, d, h],
          [0, y, 0, y + d, x, y, w, d], [0, y + h, 0, y + h - d, x, y + h - d, w, d]]) {
          const gr = g.createLinearGradient(x0, y0, x1, y1); gr.addColorStop(0, '#000'); gr.addColorStop(1, 'rgba(0,0,0,0)')
          g.fillStyle = gr; g.fillRect(rx, ry, rw, rh)
        }
      }
      if (!p.label || !item) continue
      const sz = 14.5 * k * (+L.label.size || 1)
      let y = p.below ? p.label.y * k : 0
      const lines = []
      const wrap = (text, font, size, color, max, gap) => {
        if (!text) return
        g.font = `${font.style || ''} ${font.weight || 400} ${size}px ${font.family}`
        const words = String(text).split(/\s+/); let line = '', out = []
        for (const w of words) { const t2 = line ? line + ' ' + w : w; if (g.measureText(t2).width > p.label.w * k && line) { out.push(line); line = w } else line = t2 }
        if (line) out.push(line)
        lines.push({ font: g.font, size, color, gap: lines.length ? gap : 0, rows: out.slice(0, max) })
      }
      // Museum order, all white (as on the walls): ARTIST, *Title, date*, the text. No credit or size.
      wrap(String(item.artist || '').toUpperCase(), { family: 'PolySans' }, sz * 0.86, '#fff', 2, 0)
      wrap([artText(item.title, lang) || artText(item.title, ART_PRIMARY), item.year].filter(Boolean).join(', '),
        { family: 'PolyTitle', style: 'italic', weight: 500 }, 21 * k * (+L.label.size || 1), '#fff', 3, sz * 0.3)
      wrap(artText(item.description, lang) || artText(item.description, ART_PRIMARY), { family: 'PolySans' }, sz, '#fff', 7, sz * 0.9)
      const total = lines.reduce((h, l) => h + l.gap + l.rows.length * l.size * 1.22, 0)
      y = p.below ? y : (p.label.y + p.label.h) * k - total
      for (const l of lines) {
        y += l.gap; g.font = l.font; g.fillStyle = l.color; g.textBaseline = 'top'
        for (const r of l.rows) { g.fillText(r, p.label.x * k, y); y += l.size * 1.22 }
      }
    }
    if (fgl.current && glOk === 1) fgl.current.draw(frames)
    else fgl.current?.draw([])
  }, [look, item, img, fonts, lang, glOk])
  return html`<div class="artprev"><canvas ref=${ref} width="960" height="540" /><canvas ref=${glRef} width="960" height="540" /></div>`
}

/** Search the Met and Wikimedia Commons; "Add" turns a result into a work of the collection. */
export function ArtSearch({ onAdd, has: hasUrl, toast }) {
  const [src, setSrc] = useState('met')
  const [text, setText] = useState('')
  const [res, setRes] = useState(null)
  const [busy, setBusy] = useState(false)
  const go = async () => {
    if (text.trim().length < 2) return
    setBusy(true)
    try { setRes((await api('/api/art/search?' + q({ source: src, q: text.trim() })))?.items || []) }
    catch (e) { toast(e.message, true); setRes(null) } finally { setBusy(false) }
  }
  return html`<div class="artsearch">
    <div class="row">
      <${Seg} small=${true} value=${src} onChange=${v => { setSrc(v); setRes(null) }} options=${[['met', t('art_src_met')], ['commons', t('art_src_commons')]]} />
      <input class="txt" style="flex:1;min-width:180px" placeholder=${t('art_search_ph')} value=${text}
        onInput=${e => setText(e.target.value)} onKeyDown=${e => { if (e.key === 'Enter') go() }} />
      <button class="btn small" disabled=${busy || text.trim().length < 2} onClick=${go}>${busy ? '…' : t('art_search')}</button>
    </div>
    ${res && (res.length === 0 ? html`<p class="muted">${t('art_search_none')}</p>` : html`<div class="artresults">
      ${res.map(r => html`<div class="artres" key=${r.url}>
        <img src=${r.thumb || r.url} loading="lazy" alt="" />
        <div class="artres-t" title=${r.title}>${r.title || '—'}</div>
        <div class="muted artres-m">${[r.artist, r.year].filter(Boolean).join(', ')}</div>
        <button class="btn small" disabled=${hasUrl(r.url)} onClick=${() => onAdd(r)}>${hasUrl(r.url) ? '✓' : t('art_add')}</button>
      </div>`)}</div>`)}
  </div>`
}

/** One work in the editor: the image, its label texts, its real size; details fold away. */
export function ArtItemRow({ it, i, n, lang, look, onChange, onMove, onDelete }) {
  const set = (k, v) => onChange({ ...it, [k]: v })
  const setI18n = (k, v) => onChange({ ...it, [k]: i18nSet(it[k], lang, v) })
  const own = k => typeof it[k] === 'string' ? (lang === ART_PRIMARY ? it[k] : '') : (it[k]?.[lang] ?? '')
  const primary = k => artText(it[k], ART_PRIMARY)
  const hint = (k, label) => lang === ART_PRIMARY ? label : (primary(k) || label)
  const frame = workLook(look, it).frame.style
  // Empty = as the collection says; the work's own value otherwise.
  const setOwn = (k, v) => { const c = { ...it }; if (v) c[k] = v; else delete c[k]; onChange(c) }
  const setFrame = v => { const c = { ...it }; if (v) c.frame = { ...(it.frame || {}), style: v }; else delete c.frame; onChange(c) }
  const size = Array.isArray(it.size) ? it.size : ['', '']
  const setSize = (j, v) => {
    const s = [...size]; s[j] = v === '' ? '' : +v
    onChange({ ...it, size: s[0] > 0 && s[1] > 0 ? s : (s[0] === '' && s[1] === '' ? undefined : s) })
  }
  return html`<div class="artitem">
    <img class="artthumb" src=${artThumb(it.url)} loading="lazy" alt="" />
    <div class="artitem-body">
      <div class="row">
        <input class="txt" style="flex:2;min-width:160px" placeholder=${hint('title', t('art_title'))} value=${own('title')}
          onInput=${e => setI18n('title', e.target.value)} />
        <input class="txt" style="flex:1.4;min-width:120px" placeholder=${t('art_artist')} value=${it.artist || ''} onInput=${e => set('artist', e.target.value)} />
        <input class="txt" style="width:110px" placeholder=${t('art_year')} value=${it.year || ''} onInput=${e => set('year', e.target.value)} />
        <span class="artitem-btns">
          <button class="btn small" disabled=${i === 0} onClick=${() => onMove(-1)} aria-label="↑">↑</button>
          <button class="btn small" disabled=${i === n - 1} onClick=${() => onMove(1)} aria-label="↓">↓</button>
          <button class="btn small danger" onClick=${onDelete} aria-label=${t('web_delete')}>✕</button></span>
      </div>
      <details>
        <summary class="muted">${t('art_details')} · <span class="artframe">${t('art_style_' + frame)}</span></summary>
        <div class="form" style="margin-top:8px">
          <label class="f">${t('art_frame')}<select class="txt" value=${it.frame?.style || ''} onChange=${e => setFrame(e.target.value)}>
            <option value="">${t('art_as_collection')}</option>
            ${ART_STYLES.filter(x => x !== 'period').map(x => html`<option value=${x}>${t('art_style_' + x)}</option>`)}</select></label>
          <label class="f">${t('art_school')}<select class="txt" value=${it.school || ''} onChange=${e => setOwn('school', e.target.value)}>
            <option value="">${t('art_as_collection')}</option>
            ${ART_SCHOOLS.map(x => html`<option value=${x}>${t('art_school_' + x)}</option>`)}</select></label>
          <label class="f">${t('art_medium')}<select class="txt" value=${it.medium || ''} onChange=${e => setOwn('medium', e.target.value)}>
            <option value="">${t('art_as_collection')}</option>
            ${ART_MEDIA.map(x => html`<option value=${x}>${t('art_medium_' + x)}</option>`)}</select></label>
          <label class="f" style="grid-column:1/-1">${t('art_url')}<input class="txt" value=${it.url} onInput=${e => set('url', e.target.value.trim())} /></label>
          <label class="f" style="grid-column:1/-1">${t('art_desc')} · ${langName(lang)}<textarea class="txt" rows="2" maxlength="400"
            value=${own('description')} placeholder=${lang === ART_PRIMARY ? '' : primary('description')}
            onInput=${e => setI18n('description', e.target.value)} /></label>
          <label class="f">${t('art_credit')}<input class="txt" value=${it.credit || ''} onInput=${e => set('credit', e.target.value)} /></label>
          <label class="f">${t('art_page')}<input class="txt" value=${it.page || ''} onInput=${e => set('page', e.target.value.trim())} /></label>
          <label class="f">${t('art_size')}<div class="row">
            <input class="txt" type="number" min="1" style="width:90px" value=${size[0] ?? ''} onInput=${e => setSize(0, e.target.value)} /> ×
            <input class="txt" type="number" min="1" style="width:90px" value=${size[1] ?? ''} onInput=${e => setSize(1, e.target.value)} /> cm</div></label>
        </div>
      </details>
    </div>
  </div>`
}

export function ArtLookPanel({ look, onChange }) {
  const L = artLook(look)
  const set = (path, v) => {
    const n = JSON.parse(JSON.stringify(L)); let o = n
    const ks = path.split('.'); for (const k of ks.slice(0, -1)) o = o[k]
    o[ks[ks.length - 1]] = v; onChange(n)
  }
  const bare = L.frame.style === 'none' || L.frame.style === 'vignette'
  const setStyle = st => {
    const n = JSON.parse(JSON.stringify(L))
    n.frame.style = st
    if (FRAME_WIDTH[st] != null) n.frame.width = FRAME_WIDTH[st]
    onChange(n)
  }
  // Paintings hang in their frame (with the frame's own liner); works on paper in a passepartout.
  const setMedium = md => {
    const n = JSON.parse(JSON.stringify(L))
    n.medium = md
    if (md !== 'painting' && !(n.mat.width > 0)) n.mat.width = 0.15
    onChange(n)
  }
  const period = L.frame.style === 'period'
  const paper = L.medium !== 'painting'
  const pct = v => Math.round(v * 100)
  return html`<div>
    <div class="form">
      <label class="f">${t('art_medium')}<select class="txt" value=${L.medium} onChange=${e => setMedium(e.target.value)}>
        ${ART_MEDIA.map(m => html`<option value=${m}>${t('art_medium_' + m)}</option>`)}</select></label>
      <label class="f">${t('art_frame')}<select class="txt" value=${L.frame.style} onChange=${e => setStyle(e.target.value)}>
        ${ART_STYLES.map(s => html`<option value=${s}>${t('art_style_' + s)}</option>`)}</select></label>
      ${paper && !bare && html`
        <label class="f">${t('art_mat_color')}<div class="swatches">
          ${[...ART_MATS, ...(ART_MATS.some(([, c]) => c === L.mat.color.toLowerCase()) ? [] : [['custom', L.mat.color]])].map(([k, c]) => html`
            <button class=${'swatch' + (c === L.mat.color.toLowerCase() ? ' on' : '')} style=${'background:' + c}
              title=${t('art_mat_' + k)} aria-label=${t('art_mat_' + k)} aria-pressed=${c === L.mat.color.toLowerCase()} onClick=${() => set('mat.color', c)} />`)}
        </div></label>
        <label class="f">${t('art_mat_width')} · ${pct(L.mat.width)}%<input type="range" min="0" max="80" step="5"
          value=${pct(L.mat.width)} onInput=${e => set('mat.width', +e.target.value / 100)} /></label>`}
      <label class="f">${t('art_label')}<div class="row"><${Switch} on=${L.label.show} label=${t('art_label')} onChange=${v => set('label.show', v)} />
        <input type="range" min="60" max="200" step="5" value=${Math.round(L.label.size * 100)} disabled=${!L.label.show}
          onInput=${e => set('label.size', +e.target.value / 100)} /><span class="muted">${Math.round(L.label.size * 100)}%</span></div></label>
      <label class="f">${t('art_per_wall')}<${Seg} small=${true} value=${String(L.perWall)} onChange=${v => set('perWall', +v)}
        options=${[['1', '1'], ['2', '2'], ['3', '3'], ['4', '4']]} /></label>
      <label class="f">${t('art_height')} · ${pct(L.height)}%<input type="range" min="40" max="100" step="2" value=${pct(L.height)}
        onInput=${e => set('height', +e.target.value / 100)} /></label>
      <label class="f">${t('art_order')}<${Seg} small=${true} value=${L.order} onChange=${v => set('order', v)}
        options=${[['shuffle', t('art_order_shuffle')], ['sequence', t('art_order_sequence')]]} /></label>
      <label class="f">${t('art_pace')} · ${Math.round(L.paceS / 60 * 10) / 10} min<input type="range" min="30" max="1800" step="30" value=${L.paceS}
        onInput=${e => set('paceS', +e.target.value)} /></label>
    </div>
    <details class="artmore">
      <summary class="muted">${t('art_more')}</summary>
      <div class="form" style="margin-top:10px">
        <label class="f">${t(L.frame.style === 'vignette' ? 'art_fade_width' : 'art_frame_width')} · ${period ? t('art_auto') : pct(L.frame.width) + '%'}<input type="range" min="0" max="20"
          value=${pct(L.frame.width)} disabled=${L.frame.style === 'none' || period} onInput=${e => set('frame.width', +e.target.value / 100)} /></label>
        ${L.frame.style === 'flat' && html`<label class="f">${t('art_frame_color')}<input type="color" value=${L.frame.color}
          onInput=${e => set('frame.color', e.target.value)} /></label>`}
        ${period && html`<label class="f">${t('art_school')}<select class="txt" value=${L.school} onChange=${e => set('school', e.target.value)}>
          <option value="">${t('art_school_any')}</option>
          ${ART_SCHOOLS.map(m => html`<option value=${m}>${t('art_school_' + m)}</option>`)}</select></label>`}
        <label class="f">${t('art_tone')}<${Seg} small=${true} value=${L.tone} onChange=${v => set('tone', v)}
          options=${[['museum', t('art_tone_museum')], ['natural', t('art_tone_natural')], ['vivid', t('art_tone_vivid')]]} /></label>
        <label class="f">${t('art_brightness')} · ${pct(L.brightness)}%<input type="range" min="50" max="130" step="5" value=${pct(L.brightness)}
          onInput=${e => set('brightness', +e.target.value / 100)} /></label>
        <label class="f">${t('art_intro')}<div class="row"><${Switch} on=${L.intro} label=${t('art_intro')} onChange=${v => set('intro', v)} />
          <span class="muted" style="font-size:12px">${t('art_intro_hint')}</span></div></label>
      </div>
    </details>
  </div>`
}

/** English first, then the collection's other languages; "Add language" offers more, or any code. */
function ArtLangBar({ langs, cur, onPick, onAdd, onRemove }) {
  const offer = ART_LANG_OFFER.filter(c => !langs.includes(c)).map(c => [c, langName(c)]).sort((a, b) => a[1].localeCompare(b[1]))
  const add = e => {
    let v = e.target.value; e.target.value = ''
    if (v === '*') v = (prompt(t('art_lang_other_ph')) || '').trim().toLowerCase()
    if (!v) return
    if (!LANG_CODE.test(v)) return alert(t('art_lang_bad', v))
    onAdd(v)
  }
  return html`<div class="artlangs">
    <span class="muted">${t('art_languages')}</span>
    ${langs.map(l => html`<span class=${'artlang' + (l === cur ? ' on' : '')}>
      <button onClick=${() => onPick(l)} aria-pressed=${l === cur}>${langName(l)}${l === ART_PRIMARY ? html` <small>${t('art_primary')}</small>` : ''}</button>
      ${l !== ART_PRIMARY && html`<button class="x" title=${t('art_lang_remove')} aria-label=${t('art_lang_remove')} onClick=${() => onRemove(l)}>×</button>`}
    </span>`)}
    <select class="txt" onChange=${add} aria-label=${t('art_add_language')}>
      <option value="">${t('art_add_language')}</option>
      ${offer.map(([c, nm]) => html`<option value=${c}>${nm}</option>`)}
      <option value="*">${t('art_lang_other')}</option>
    </select>
  </div>`
}

export function ArtEditor({ start, isNew, builtIn, onCancel, onSaved, toast }) {
  const [p, setP] = useState(() => JSON.parse(JSON.stringify(start)))
  const [langs, setLangs] = useState(() => artLangs(start))
  const [lang, setLang] = useState(ART_PRIMARY)
  const box = useRef(null)
  // Opened from a card far down the list: bring it into view.
  useEffect(() => { box.current?.scrollIntoView({ block: 'start', behavior: 'smooth' }) }, [])
  const [sel, setSel] = useState(0)
  const [link, setLink] = useState('')
  const [busy, setBusy] = useState(false)
  const [issues, setIssues] = useState([])
  const items = p.items || []
  const setItems = f => setP(x => ({ ...x, items: f(x.items || []) }))
  const has = url => items.some(it => it.url === url)
  const add = r => {
    if (has(r.url)) return
    const it = { url: r.url, title: r.title || '', artist: r.artist || '', year: r.year || '', credit: r.credit || '', page: r.page || '' }
    if (Array.isArray(r.size)) it.size = r.size
    setItems(l => [...l, it]); setSel(items.length)
  }
  const addLink = async () => {
    const u = link.trim(); if (!u) return
    try { const r = await api('/api/art/resolve?' + q({ url: u })); add(r.item); setLink('') } catch (e) { toast(e.message, true) }
  }
  const name = v => setP(x => {
    const n = i18nSet(x.name, lang, v)
    const id = isNew && !builtIn && lang === ART_PRIMARY ? artSlug(n[ART_PRIMARY] || '') : x.id
    return { ...x, name: n, id }
  })
  const desc = v => setP(x => ({ ...x, description: i18nSet(x.description, lang, v) }))
  const own = v => typeof v === 'string' ? (lang === ART_PRIMARY ? v : '') : (v?.[lang] ?? '')
  const addLang = l => { if (!langs.includes(l)) setLangs(ls => [...ls, l]); setLang(l) }
  const removeLang = l => {
    if (!confirm(t('art_lang_remove_confirm', langName(l)))) return
    setP(x => ({ ...x, name: i18nDrop(x.name, l), description: i18nDrop(x.description, l),
      items: (x.items || []).map(it => ({ ...it, title: i18nDrop(it.title, l), description: i18nDrop(it.description, l) })) }))
    setLangs(ls => ls.filter(x => x !== l)); if (lang === l) setLang(ART_PRIMARY)
  }
  /** The file as it is saved or exported: defaults filled in, empty translations out. */
  const file = () => {
    const out = { format: 'polyorama.gallery', version: 1, ...p, look: artLook(p.look) }
    out.name = i18nClean(out.name) || { [ART_PRIMARY]: out.id }
    out.description = i18nClean(out.description)
    out.items = (out.items || []).map(it => {
      const c = { ...it, title: i18nClean(it.title), description: i18nClean(it.description) }
      if (!Array.isArray(c.size) || !(c.size[0] > 0 && c.size[1] > 0)) delete c.size
      for (const k of Object.keys(c)) if (c[k] === undefined || c[k] === '') delete c[k]
      return c
    })
    if (!out.description) delete out.description
    return JSON.stringify(out, null, 2)
  }
  const save = async () => {
    setBusy(true)
    try {
      const r = await postText('/api/art/install', file())
      setIssues(r?.issues || [])
      if (!r?.ok) { toast(r?.error || '?', true); return }
      toast(t('web_done')); onSaved()
    } catch (e) { toast(e.message, true) } finally { setBusy(false) }
  }
  const move = (i, d) => setItems(l => { const a = [...l]; const [x] = a.splice(i, 1); a.splice(i + d, 0, x); return a })
  const hintOf = v => lang === ART_PRIMARY ? '' : artText(v, ART_PRIMARY)
  return html`<div class="card wide artedit" ref=${box}>
    <${ArtLangBar} langs=${langs} cur=${lang} onPick=${setLang} onAdd=${addLang} onRemove=${removeLang} />
    <div class="form">
      <label class="f">${t('art_name')} · ${langName(lang)}<input class="txt" maxlength="60" value=${own(p.name)} placeholder=${hintOf(p.name)}
        onInput=${e => name(e.target.value)} /></label>
      <label class="f">${t('art_curator')}<input class="txt" maxlength="80" value=${p.curator || ''} onInput=${e => setP(x => ({ ...x, curator: e.target.value }))} /></label>
      <label class="f">${t('art_id')}<input class="txt" maxlength="32" value=${p.id || ''} disabled=${!isNew || builtIn}
        onInput=${e => setP(x => ({ ...x, id: e.target.value.toLowerCase() }))} /></label>
      <label class="f" style="grid-column:1/-1">${t('art_about')} · ${langName(lang)}<input class="txt" maxlength="300" value=${own(p.description)}
        placeholder=${hintOf(p.description)} onInput=${e => desc(e.target.value)} /></label>
    </div>

    <h3>${t('art_look')}</h3>
    <div class="artlook">
      <${ArtPreview} look=${p.look} lang=${lang} item=${items[Math.min(sel, items.length - 1)]} />
      <${ArtLookPanel} look=${p.look} onChange=${l => setP(x => ({ ...x, look: l }))} />
    </div>
    <p class="muted" style="font-size:12px">${t('art_preview_hint')}</p>

    <h3>${t('art_works')} (${items.length})</h3>
    <${ArtSearch} onAdd=${add} has=${has} toast=${toast} />
    <div class="row" style="margin:10px 0">
      <input class="txt" style="flex:1;min-width:220px" placeholder=${t('art_link_ph')} value=${link}
        onInput=${e => setLink(e.target.value)} onKeyDown=${e => { if (e.key === 'Enter') addLink() }} />
      <button class="btn small" disabled=${!link.trim()} onClick=${addLink}>${t('art_add')}</button>
    </div>
    <div class="artitems">${items.map((it, i) => html`<div key=${it.url + i} onFocusIn=${() => setSel(i)} onClick=${() => setSel(i)}
      class=${i === sel ? 'sel' : ''}>
      <${ArtItemRow} it=${it} i=${i} n=${items.length} lang=${lang} look=${p.look} onChange=${v => setItems(l => l.map((x, j) => j === i ? v : x))}
        onMove=${d => move(i, d)} onDelete=${() => setItems(l => l.filter((_, j) => j !== i))} /></div>`)}</div>

    ${issues.length > 0 && html`<ul class="artissues">${issues.map(x => html`<li class=${x.level}>${x.message}</li>`)}</ul>`}
    <div class="row end" style="margin-top:14px">
      <button class="btn small" onClick=${onCancel}>${t('web_cancel')}</button>
      <button class="btn small" disabled=${!items.length} title=${t('art_save_file_hint')}
        onClick=${() => saveFile((p.id || 'collection') + '.polygallery.json', file())}>${t('art_save_file')}</button>
      <button class="btn small primary" disabled=${busy || !items.length || !/^[a-z][a-z0-9-]{1,31}$/.test(p.id || '')} onClick=${save}>${t('web_save')}</button></div>
  </div>`
}

export function ArtCard({ c, onShow, onEdit, onCopy, onExport, onDelete, onOffline }) {
  const status = [t('art_count', c.items), c.cached < c.items ? t('art_offline_n', c.cached, c.items) : t('art_offline_all'),
    c.broken ? t('art_broken', c.broken) : null].filter(Boolean)
  return html`<div class="card artcard">
    ${c.thumb && html`<img class="artcover" src=${c.thumb} alt="" loading="lazy" onError=${e => { e.target.style.display = 'none' }} />`}
    <div class="title" style="font-size:18px">${c.title}</div>
    <div class="muted" style="font-size:13px">${[c.curator, c.built_in ? t('art_builtin') : c.edited ? t('art_edited') : null].filter(Boolean).join(' · ')}</div>
    <div class="muted" style="font-size:13px;margin:6px 0">${status.join(' · ')}
      ${c.warming && html` · <span class="pill on">${t('art_fetching', c.warming.done, c.warming.total)}</span>`}</div>
    <div class="row">
      <button class="btn small primary" onClick=${onShow}>${t('photos_show')}</button>
      <button class="btn small" onClick=${onEdit}>${t('web_edit')}</button>
      <button class="btn small" onClick=${onCopy}>${t('art_copy')}</button>
      <button class="btn small" onClick=${onExport}>${t('art_export')}</button>
      ${c.cached < c.items && !c.warming && html`<button class="btn small" onClick=${onOffline}>${t('art_keep_offline')}</button>`}
      ${!c.built_in && html`<button class="btn small danger" onClick=${onDelete}>${c.edited ? t('art_reset') : t('web_delete')}</button>`}
    </div>
  </div>`
}

export function Art({ toast }) {
  const [st, setSt] = useState(null)
  const [editing, setEditing] = useState(null)
  const load = useCallback(() => loadArts().then(setSt).catch(e => toast(e.message, true)), [])
  useEffect(() => { load() }, [])
  // While walls fetch works for offline use, follow the count.
  useEffect(() => {
    if (!(st?.collections || []).some(c => c.warming)) return
    const h = setTimeout(load, 3000); return () => clearTimeout(h)
  }, [st])
  const colls = st?.collections || []
  const text = async id => { const r = await fetch('/api/art/' + encodeURIComponent(id)); if (!r.ok) throw new Error(r.statusText); return r.text() }
  const edit = async (c, copy) => {
    try {
      const p = JSON.parse(await text(c.id))
      if (copy) {
        const nm = typeof p.name === 'object' ? { ...p.name } : { en: p.name || c.id }
        for (const k of Object.keys(nm)) nm[k] = t('art_copy_of', nm[k])
        setEditing({ p: { ...p, id: artSlug(nm.en || c.id + '-2'), name: nm }, isNew: true })
      } else setEditing({ p, isNew: false, builtIn: c.built_in || c.edited })
    } catch (e) { toast(e.message, true) }
  }
  const show = async c => {
    const r = await post('/api/actions/run?' + q({ id: 'scene.gallery', target: 'all', collection: c.slot })).catch(e => ({ ok: false, error: e.message }))
    toast(`${c.title}: ${summarize(r)}`, !r?.ok)
  }
  const exp = async c => { try { saveFile(c.id + '.polygallery.json', await text(c.id)) } catch (e) { toast(e.message, true) } }
  const del = async c => {
    if (!confirm(t(c.edited ? 'art_reset_confirm' : 'art_delete_confirm', c.title))) return
    try { await post('/api/art/' + encodeURIComponent(c.id) + '/delete'); toast(t('web_done')); load() } catch (e) { toast(e.message, true) }
  }
  const offline = async c => { try { await post('/api/art/' + encodeURIComponent(c.id) + '/offline?retry=1'); load() } catch (e) { toast(e.message, true) } }
  const install = async txt => {
    const r = await postText('/api/art/install', txt)
    if (!r?.ok) throw new Error(r?.error || '?')
    toast(t('art_imported', r.items)); load()
  }
  const importFile = async () => { const txt = await pickFile(); if (txt) install(txt).catch(e => toast(e.message, true)) }
  const importUrl = async () => {
    const u = prompt(t('art_import_url_ph')); if (!u) return
    try { const r = await post('/api/art/install?' + q({ url: u.trim() })); if (!r?.ok) throw new Error(r?.error || '?'); toast(t('art_imported', r.items)); load() }
    catch (e) { toast(e.message, true) }
  }
  // The editor sits where its card was (a new collection: on top), so it opens where you clicked.
  const editor = () => html`<${ArtEditor} key=${(editing.isNew ? 'new:' : '') + (editing.p.id || '')} start=${editing.p} isNew=${editing.isNew}
    builtIn=${editing.builtIn} toast=${toast} onCancel=${() => setEditing(null)} onSaved=${() => { setEditing(null); load() }} />`
  const fresh = () => setEditing({ isNew: true, p: { format: 'polyorama.gallery', version: 1, id: '', name: { [ART_PRIMARY]: '' }, curator: '',
    look: artLook({ frame: { style: 'black', width: 0.025 } }), items: [] } })
  return html`
    <div class="top"><h1>${t('art_title_page')}</h1></div>
    <p class="muted">${t('art_hint')}</p>
    <div class="row" style="margin-bottom:var(--gap)">
      <button class="btn small primary" onClick=${fresh}>${t('art_new')}</button>
      <button class="btn small" onClick=${importFile}>${t('art_import_file')}</button>
      <button class="btn small" onClick=${importUrl}>${t('art_import_url')}</button>
      ${st?.cache && html`<span class="muted" style="font-size:13px">${t('art_cache', st.cache.works, st.cache.used_mb, st.cache.budget_mb)}</span>`}
    </div>
    <div class="grid setgrid">
      ${editing?.isNew && editor()}
      ${colls.map(c => editing && !editing.isNew && editing.p.id === c.id ? editor()
        : html`<${ArtCard} key=${c.id} c=${c} onShow=${() => show(c)} onEdit=${() => edit(c, false)} onCopy=${() => edit(c, true)}
        onExport=${() => exp(c)} onDelete=${() => del(c)} onOffline=${() => offline(c)} />`)}
    </div>`
}
