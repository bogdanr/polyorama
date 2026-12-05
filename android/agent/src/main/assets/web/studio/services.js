// Polyorama Studio: Connections (content packs v5). One card per outside service: its key
// field(s), what it unlocks, and the tools it gives the AI.
//
// The brain (the model that designs moods) is the ROOM's assistant, chosen once in the web UI's
// Settings › Connections (plan studio-inputs v1, A): its key lives on the projectors and never
// reaches this page; chats go through the projector, which adds the key. Only without a projector
// (`poly serve` on a computer) does a brain's key live in this browser, as the asset services'
// keys still do (localStorage of this page, never in the cluster settings). Those calls go
// straight from the browser; a service that refuses browser calls (CORS) goes through the
// projector's relay, which forwards one request and keeps nothing.
//
// Adding a service = one entry in SERVICES + its tools (name, description, JSON schema, run).

import { imageToFile, modelToAtlas, credit } from './assets.js'
import { unzip } from './pack.js'

const KEYS = 'polyorama.studio.keys'

export function loadKeys() { try { return JSON.parse(localStorage.getItem(KEYS) || '{}') } catch (e) { return {} } }
export function saveKeys(k) { localStorage.setItem(KEYS, JSON.stringify(k)) }

// ---- The room's assistant ------------------------------------------------------------------------

let room = null
/** Asks the projector which assistant the room has; null without a projector. */
export async function loadRoom(projector) { room = projector ? await projector.assistantInfo() : null; return room }
/** What the projector last said: {provider, name, format, model, model_default, ready, key_needed, key_set, host}, or null. */
export const roomInfo = () => room
/** The room's assistant when a chat can be sent to it now, else null. */
export const roomBrain = () => (room && room.ready ? room : null)

/**
 * Model ids, in one place. Use a provider's moving "-latest" alias where one exists, so the Studio
 * follows new releases without an update; otherwise the provider's current recommended model.
 * Checked against each provider's model docs on 2026-10-26:
 *   OpenRouter: default DeepSeek V4.1 Flash 1017 (fast, cheap, tools + image input so it can see its
 *     renders); "~vendor/family-latest" aliases are offered as suggestions.
 *   Groq (2026-12-05): default Qwen 3.8 27B (the owner's choice: tools and pictures, very fast); its
 *     free plan allows about 8000 tokens a minute for each of these models.
 *   Anthropic: no -latest alias; default Sonnet 5.5 (fast); Opus 5.5 / Fable 5.1 for the hardest work.
 *   OpenAI: gpt-6-astra is the flagship (no chat alias with tools; chat-latest is the ChatGPT model).
 *   Gemini: gemini-flash-latest, the moving fast alias; gemini-4-argon is the flagship.
 * The first entry of each list is the default; the rest are suggestions in the model field.
 */
export const MODELS = {
  openrouter: ['deepseek/deepseek-v4.1-flash-1017', '~anthropic/claude-sonnet-latest', '~anthropic/claude-opus-latest', '~anthropic/claude-fable-latest', '~openai/gpt-astra-latest', '~google/gemini-pro-latest', '~openai/gpt-sol-latest', '~google/gemini-flash-latest', '~x-ai/grok-latest', '~moonshotai/kimi-latest'],
  groq: ['qwen/qwen3.8-27b', 'openai/gpt-oss-120b', 'minimaxai/minimax-m2.7', 'openai/gpt-oss-20b'],
  anthropic: ['claude-sonnet-5-5', 'claude-opus-5-5', 'claude-fable-5-1', 'claude-haiku-5-5'],
  openai: ['gpt-6-astra', 'gpt-6.1-sol', 'gpt-6-luna'],
  gemini: ['gemini-flash-latest', 'gemini-4-argon'],
  ollama: [],
  // Asset models
  openai_image: 'gpt-image-latest',
  openai_tts: 'gpt-4o-mini-tts',
  openrouter_image: ['google/gemini-nano-banana-2.1', 'black-forest-labs/flux-3-image', 'qwen/qwen-image-2.1-pro', 'bytedance-seed/seedream-5-0-flash'],
  eleven_voice: 'eleven_v4',
  eleven_sfx: 'eleven_text_to_sound_v3',
}
export const modelOf = (id, keys) => keys?.[id]?.model || MODELS[id]?.[0]

/** Brains: the model that designs moods. Exactly one is used at a time. */
export const BRAINS = [
  { id: 'openrouter', name: 'OpenRouter', what: 'One key for Claude, GPT, Gemini, Grok and more', fields: [{ key: 'key', label: 'API key', secret: true, placeholder: 'sk-or-…' }, { key: 'model', label: 'Model', models: MODELS.openrouter }], url: 'https://openrouter.ai/settings/keys' },
  { id: 'groq', name: 'Groq', what: 'Very fast open models (Qwen, GPT-OSS); has a free plan', fields: [{ key: 'key', label: 'API key', secret: true, placeholder: 'gsk_…' }, { key: 'model', label: 'Model', models: MODELS.groq }], url: 'https://console.groq.com/keys' },
  { id: 'anthropic', name: 'Anthropic Claude', fields: [{ key: 'key', label: 'API key', secret: true, placeholder: 'sk-ant-…' }, { key: 'model', label: 'Model', models: MODELS.anthropic }], url: 'https://console.anthropic.com/settings/keys' },
  { id: 'openai', name: 'OpenAI', fields: [{ key: 'key', label: 'API key', secret: true, placeholder: 'sk-…' }, { key: 'model', label: 'Model', models: MODELS.openai }], url: 'https://platform.openai.com/api-keys' },
  { id: 'gemini', name: 'Google Gemini', fields: [{ key: 'key', label: 'API key', secret: true, placeholder: 'AIza…' }, { key: 'model', label: 'Model', models: MODELS.gemini }], url: 'https://aistudio.google.com/apikey' },
  { id: 'ollama', name: 'Ollama (local)', fields: [{ key: 'url', label: 'Address', placeholder: 'http://localhost:11434' }, { key: 'model', label: 'Model', placeholder: 'any model with tool calling' }], url: 'https://ollama.com', free: true },
]

/** Asset services: each one unlocks tools. */
export const SERVICES = [
  { id: 'polyhaven', name: 'Poly Haven', what: 'Free CC0 textures and skies', fields: [], free: true, url: 'https://polyhaven.com' },
  { id: 'sketchfab', name: 'Sketchfab', what: 'Find 3D models (owl, jellyfish…) and turn them into animated sprites', fields: [{ key: 'key', label: 'API token', secret: true }], url: 'https://sketchfab.com/settings/password' },
  { id: 'openrouter_images', name: 'OpenRouter images', what: 'Generate backdrops, silhouettes and sprite sheets (Nano Banana, FLUX, Qwen, Seedream…)', fields: [{ key: 'model', label: 'Image model', models: MODELS.openrouter_image }], uses: 'openrouter', url: 'https://openrouter.ai/settings/keys' },
  { id: 'openai_images', name: 'OpenAI images', what: 'Generate backdrops, silhouettes and sprite sheets', fields: [], uses: 'openai', url: 'https://platform.openai.com/api-keys' },
  { id: 'stability', name: 'Stability AI', what: 'Generate images', fields: [{ key: 'key', label: 'API key', secret: true }], url: 'https://platform.stability.ai/account/keys' },
  { id: 'elevenlabs', name: 'ElevenLabs', what: 'Sound effects, ambience loops and voices (narrator, whispers)', fields: [{ key: 'key', label: 'API key', secret: true }], url: 'https://elevenlabs.io/app/settings/api-keys' },
  { id: 'openai_tts', name: 'OpenAI voice', what: 'A narrator or storyteller voice', fields: [], uses: 'openai', url: 'https://platform.openai.com/api-keys' },
  { id: 'freesound', name: 'Freesound', what: 'Recorded ambience: rain, forest, fire (CC licences)', fields: [{ key: 'key', label: 'API key', secret: true }], url: 'https://freesound.org/apiv2/apply' },
]

/** Is [id] usable with [keys]? (`uses` = borrows another card's key.) */
export function connected(id, keys) {
  const s = SERVICES.find(x => x.id === id) || BRAINS.find(x => x.id === id)
  if (!s) return false
  // A tool that borrows the brain's account (images, voice): this browser's key, or the room's.
  if (s.uses) return !!keys[s.uses]?.key || roomBrain()?.provider === s.uses
  if (s.id === 'ollama') return !!keys.ollama?.model
  if (s.free && !s.fields.length) return keys[s.id]?.off !== true
  return s.fields.filter(f => f.secret).every(f => !!keys[s.id]?.[f.key])
}

/** 'room' = the room's assistant (through the projector); else a brain whose key is in this browser. */
export function activeBrain(keys) {
  if (roomBrain()) return 'room'
  const pref = keys._brain
  if (pref && connected(pref, keys)) return pref
  return BRAINS.map(b => b.id).find(id => connected(id, keys)) || null
}

// ---- HTTP with relay fallback --------------------------------------------------------------------

/**
 * fetch() from the browser; on a CORS / network refusal, the same request through the projector.
 * [ctx.projector] may be null (dev server without a projector): then direct only.
 */
export async function call(ctx, url, { method = 'GET', headers = {}, body, binary = false, signal } = {}) {
  // The brain's own host and no key for it in this browser: the key is the room's, so the projector
  // makes the call and adds it (headers that would carry a key are left out; it ignores them anyway).
  const r = roomBrain()
  if (r?.host && ctx.projector && new URL(url).host === r.host && !ctx.keys?.[r.provider]?.key) {
    const req = { url, method, headers: Object.fromEntries(Object.entries(headers).filter(([k]) => !/^(authorization|x-api-key|x-goog-api-key)$/i.test(k))) }
    if (body instanceof Uint8Array || body instanceof ArrayBuffer) req.body_base64 = b64(new Uint8Array(body))
    else if (body != null) req.body = body
    return ctx.projector.assistantRelay(req, signal)
  }
  try {
    const r = await fetch(url, { method, headers, body, signal })
    return r
  } catch (e) {
    if (e.name === 'AbortError') throw e
    if (!ctx.projector) throw new Error(`${new URL(url).host} refused a browser call and there is no projector to relay it`)
    const req = { url, method, headers }
    if (body instanceof Uint8Array || body instanceof ArrayBuffer) req.body_base64 = b64(new Uint8Array(body))
    else if (body != null) req.body = body
    return ctx.projector.relay(req)
  }
}
const b64 = u => { let s = ''; for (let i = 0; i < u.length; i += 0x8000) s += String.fromCharCode.apply(null, u.subarray(i, i + 0x8000)); return btoa(s) }
async function okJson(r, what) {
  const t = await r.text()
  let j = null
  try { j = JSON.parse(t) } catch (e) { /* not JSON */ }
  if (!r.ok) throw new Error(`${what}: HTTP ${r.status} ${(j && (j.error?.message || j.detail?.message || j.detail || j.message || j.error)) || t.slice(0, 200)}`)
  return j
}
async function okBytes(r, what) {
  if (!r.ok) throw new Error(`${what}: HTTP ${r.status} ${(await r.text()).slice(0, 200)}`)
  return new Uint8Array(await r.arrayBuffer())
}

// ---- Licences ------------------------------------------------------------------------------------
// "Only reusable licences" is on by default (keys._prefs.anyLicence turns it off). Reusable means
// CC0 / public domain, CC-BY and CC-BY-SA: no NonCommercial (a store may sell packs) and no
// NoDerivatives (we always resize, re-encode or render models into sprites).
export const reusableOnly = keys => keys?._prefs?.anyLicence !== true
/** Is the licence (label, slug or URL, e.g. "CC Attribution-NonCommercial", "by-nc", ".../by-nd/4.0/") reusable? */
export function licenceOk(l) {
  const s = String(l || '').trim().toLowerCase()
  if (!s) return false
  if (['cc0', 'by', 'by-sa'].includes(s)) return true          // Sketchfab slugs
  if (['st', 'ed'].includes(s)) return false                   // Sketchfab Standard / Editorial
  if (/non-?commercial|by-nc|-nc\b|\bnc\b|no-?deriv|by-nd|-nd\b|\bnd\b|sampling|editorial|standard/.test(s)) return false
  return /cc0|publicdomain|public domain|creative commons 0|\/licenses\/by(-sa)?\/|attribution/.test(s)
}
// Freesound's search filter takes licence names; these are the reusable ones.
const FREESOUND_REUSABLE = 'license:("Creative Commons 0" OR "Attribution")'

const safeName = (s, ext) => (String(s || 'asset').toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 40) || 'asset') + '.' + ext

// ---- Tools per service ---------------------------------------------------------------------------
// run(args, ctx): ctx = {keys, projector, ws}. ws.addFile(name, bytes, credit) puts a file in the
// pack and records its source in mood.json; ws.card(card) shows an asset card in the chat.

export const SERVICE_TOOLS = {
  polyhaven: [{
    name: 'polyhaven_search',
    description: 'Search Poly Haven (free, CC0) for textures or HDRI skies by keywords. Returns ids, names, tags and thumbnails.',
    schema: { type: 'object', properties: { query: { type: 'string' }, type: { type: 'string', enum: ['textures', 'hdris'] } }, required: ['query'] },
    async run(a, ctx) {
      const t = a.type || 'textures'
      const all = await okJson(await call(ctx, `https://api.polyhaven.com/assets?t=${t}`), 'Poly Haven')
      const words = String(a.query).toLowerCase().split(/\s+/).filter(Boolean)
      const hits = Object.entries(all).map(([id, x]) => {
        const hay = [id, x.name, ...(x.tags || []), ...(x.categories || [])].join(' ').toLowerCase()
        return { id, name: x.name, score: words.filter(w => hay.includes(w)).length, tags: (x.tags || []).slice(0, 6) }
      }).filter(x => x.score > 0).sort((p, q) => q.score - p.score).slice(0, 8)
      return { results: hits.map(h => ({ ...h, thumbnail: `https://cdn.polyhaven.com/asset_img/thumbs/${h.id}.png?width=256` })) }
    },
  }, {
    name: 'polyhaven_get',
    description: 'Download a Poly Haven texture (diffuse map) or HDRI preview into the pack as a WebP image (max 1024 px). Use it as a sprites.atlas (e.g. a full-wall backdrop sprite with grid [1,1]).',
    schema: { type: 'object', properties: { id: { type: 'string' }, name: { type: 'string', description: 'file name without extension' }, size: { type: 'integer', description: 'max side in px (256-2048, default 1024)' } }, required: ['id'] },
    async run(a, ctx) {
      const files = await okJson(await call(ctx, `https://api.polyhaven.com/files/${encodeURIComponent(a.id)}`), 'Poly Haven')
      const map = files.Diffuse || files.diffuse || files.Color || files.tonemapped || Object.values(files).find(v => v?.['1k'])
      const url = map?.['1k']?.jpg?.url || map?.['1k']?.png?.url || map?.url || files.tonemapped?.url
      if (!url) throw new Error(`${a.id}: no downloadable map`)
      const raw = await okBytes(await call(ctx, url), 'Poly Haven download')
      const f = await imageToFile(raw, { max: a.size || 1024 })
      const name = safeName(a.name || a.id, 'webp')
      ctx.ws.addFile(name, f.bytes, credit(name, `https://polyhaven.com/a/${a.id}`, 'Poly Haven', 'CC0'))
      ctx.ws.card({ kind: 'image', name, src: f.url, source: 'Poly Haven', license: 'CC0' })
      return { file: name, width: f.width, height: f.height, bytes: f.bytes.length }
    },
  }],

  sketchfab: [{
    name: 'sketchfab_search',
    description: 'Search Sketchfab for downloadable 3D models. Returns uid, name, author, licence, animation count and thumbnail. Prefer low-poly, animated models.',
    schema: { type: 'object', properties: { query: { type: 'string' }, animated: { type: 'boolean' } }, required: ['query'] },
    async run(a, ctx) {
      const only = reusableOnly(ctx.keys)
      // Sketchfab's search accepts a single licence per query, so ask for more and filter here.
      const q = new URLSearchParams({ type: 'models', q: a.query, downloadable: 'true', count: only ? '24' : '8', sort_by: '-likeCount' })
      if (a.animated) q.set('animated', 'true')
      const j = await okJson(await call(ctx, `https://api.sketchfab.com/v3/search?${q}`, { headers: { Authorization: `Token ${ctx.keys.sketchfab.key}` } }), 'Sketchfab')
      const all = j.results || []
      const kept = only ? all.filter(m => licenceOk(m.license?.slug || m.license?.label)) : all
      return {
        licence_filter: only ? `reusable only (CC0, CC-BY, CC-BY-SA); ${all.length - kept.length} hidden` : 'off',
        results: kept.slice(0, 8).map(m => ({
          uid: m.uid, name: m.name, author: m.user?.displayName || m.user?.username, license: m.license?.label,
          faces: m.faceCount, animations: m.animationCount, thumbnail: (m.thumbnails?.images || []).sort((x, y) => Math.abs(x.width - 256) - Math.abs(y.width - 256))[0]?.url,
          url: m.viewerUrl,
        })),
      }
    },
  }, {
    name: 'sketchfab_sprites',
    description: 'Download a Sketchfab model and render it into a sprite sheet (atlas) in the browser: its animation (or a slow turn) as frames. mode "glow" = emissive silhouette for add blending, "lit" = shaded colours for alpha blending, "silhouette" = black shape. Then set sprites.atlas and sprites.grid in mood.json.',
    schema: {
      type: 'object', properties: {
        uid: { type: 'string' }, name: { type: 'string' }, frames: { type: 'integer', description: '4-32 (default 16)' },
        size: { type: 'integer', description: 'px per frame (64-256, default 128)' }, mode: { type: 'string', enum: ['lit', 'glow', 'silhouette'] },
        view: { type: 'string', enum: ['side', 'front', 'top', 'turn'], description: 'camera; turn = rotate around the model' },
      }, required: ['uid'],
    },
    async run(a, ctx) {
      const auth = { Authorization: `Token ${ctx.keys.sketchfab.key}` }
      const info = await okJson(await call(ctx, `https://api.sketchfab.com/v3/models/${a.uid}`, { headers: auth }), 'Sketchfab')
      if (reusableOnly(ctx.keys) && !licenceOk(info.license?.slug || info.license?.label)) throw new Error(`"${info.name}" is ${info.license?.label || 'not openly licensed'}; the reusable-licence filter is on. Pick a CC0 / CC-BY / CC-BY-SA model.`)
      const dl = await okJson(await call(ctx, `https://api.sketchfab.com/v3/models/${a.uid}/download`, { headers: auth }), 'Sketchfab download')
      const url = dl.glb?.url || dl.gltf?.url
      if (!url) throw new Error('this model has no glTF download')
      const raw = await okBytes(await call(ctx, url), 'Sketchfab file')
      const files = dl.glb?.url ? { 'scene.glb': raw } : await unzip(raw)
      const sheet = await modelToAtlas(files, { frames: a.frames || 16, size: a.size || 128, mode: a.mode || 'lit', view: a.view || 'side' })
      const name = safeName(a.name || info.name, 'webp')
      ctx.ws.addFile(name, sheet.bytes, credit(name, info.viewerUrl, info.user?.displayName || info.user?.username, info.license?.label || 'see Sketchfab'))
      ctx.ws.card({ kind: 'image', name, src: sheet.url, source: `Sketchfab · ${info.name}`, license: info.license?.label })
      return { file: name, grid: [sheet.cols, sheet.rows], frames: sheet.frames, frame_aspect: sheet.aspect, animated: sheet.animated, note: `set "sprites": {"atlas": "${name}", "grid": [${sheet.cols}, ${sheet.rows}]} and animate with s.frame` }
    },
  }],

  openrouter_images: [{
    name: 'image_generate_openrouter',
    description: 'Generate an image through OpenRouter into the pack as WebP. For sprites ask for a single centred object on a pure black background (add blending) or a sprite sheet as a grid of N frames. Backdrops: dark, mostly black, with glowing accents.',
    schema: { type: 'object', properties: { prompt: { type: 'string' }, name: { type: 'string' }, aspect: { type: 'string', enum: ['1:1', '16:9', '9:16'] }, max: { type: 'integer', description: 'max side after resize (default 1024)' } }, required: ['prompt'] },
    async run(a, ctx) {
      const model = ctx.keys.openrouter_images?.model || MODELS.openrouter_image[0]
      const body = JSON.stringify({ model, prompt: a.prompt, aspect_ratio: a.aspect || '1:1', n: 1 })
      const j = await okJson(await call(ctx, 'https://openrouter.ai/api/v1/images', { method: 'POST', headers: { Authorization: `Bearer ${ctx.keys.openrouter?.key}`, 'Content-Type': 'application/json', 'X-Title': 'Polyorama Studio' }, body }), 'OpenRouter images')
      const d = j.data?.[0] || {}
      const bin = d.b64_json ? Uint8Array.from(atob(d.b64_json), c => c.charCodeAt(0)) : d.url ? await okBytes(await call(ctx, d.url), 'OpenRouter image') : null
      if (!bin) throw new Error('OpenRouter returned no image')
      const f = await imageToFile(bin, { max: a.max || 1024 })
      const name = safeName(a.name || a.prompt.split(' ').slice(0, 4).join(' '), 'webp')
      ctx.ws.addFile(name, f.bytes, credit(name, `generated: ${model} via OpenRouter`, 'AI', 'generated', a.prompt))
      ctx.ws.card({ kind: 'image', name, src: f.url, source: `${model} (generated)`, license: 'generated' })
      return { file: name, width: f.width, height: f.height, model }
    },
  }],

  openai_images: [{
    name: 'image_generate',
    description: 'Generate an image (OpenAI gpt-image-latest) into the pack as WebP. For sprites ask for a single centred object on a transparent background; for a sprite sheet, describe a grid of N frames. Backdrops: dark, mostly black, with glowing accents.',
    schema: { type: 'object', properties: { prompt: { type: 'string' }, name: { type: 'string' }, transparent: { type: 'boolean' }, size: { type: 'string', enum: ['1024x1024', '1536x1024', '1024x1536'] }, max: { type: 'integer', description: 'max side after resize (default 1024)' } }, required: ['prompt'] },
    async run(a, ctx) {
      const body = JSON.stringify({ model: MODELS.openai_image, prompt: a.prompt, size: a.size || '1024x1024', n: 1, background: a.transparent ? 'transparent' : 'opaque', output_format: 'png' })
      const j = await okJson(await call(ctx, 'https://api.openai.com/v1/images/generations', { method: 'POST', headers: { Authorization: `Bearer ${ctx.keys.openai?.key}`, 'Content-Type': 'application/json' }, body }), 'OpenAI images')
      const bin = Uint8Array.from(atob(j.data[0].b64_json), c => c.charCodeAt(0))
      const f = await imageToFile(bin, { max: a.max || 1024 })
      const name = safeName(a.name || a.prompt.split(' ').slice(0, 4).join(' '), 'webp')
      ctx.ws.addFile(name, f.bytes, credit(name, `generated: OpenAI ${MODELS.openai_image}`, 'AI', 'generated', a.prompt))
      ctx.ws.card({ kind: 'image', name, src: f.url, source: 'OpenAI (generated)', license: 'generated' })
      return { file: name, width: f.width, height: f.height }
    },
  }],

  stability: [{
    name: 'image_generate_stability',
    description: 'Generate an image with Stability AI (Stable Image Core) into the pack as WebP.',
    schema: { type: 'object', properties: { prompt: { type: 'string' }, name: { type: 'string' }, aspect: { type: 'string', enum: ['1:1', '16:9', '9:16'] } }, required: ['prompt'] },
    async run(a, ctx) {
      const fd = new FormData()
      fd.append('prompt', a.prompt); fd.append('aspect_ratio', a.aspect || '1:1'); fd.append('output_format', 'png')
      const r = await fetch('https://api.stability.ai/v2beta/stable-image/generate/core', { method: 'POST', headers: { Authorization: `Bearer ${ctx.keys.stability.key}`, Accept: 'image/*' }, body: fd })
      const f = await imageToFile(await okBytes(r, 'Stability'), { max: 1024 })
      const name = safeName(a.name || a.prompt.split(' ').slice(0, 4).join(' '), 'webp')
      ctx.ws.addFile(name, f.bytes, credit(name, 'generated: Stability AI', 'AI', 'generated', a.prompt))
      ctx.ws.card({ kind: 'image', name, src: f.url, source: 'Stability (generated)', license: 'generated' })
      return { file: name, width: f.width, height: f.height }
    },
  }],

  elevenlabs: [{
    name: 'sound_generate',
    description: 'Generate a sound effect or ambience loop (ElevenLabs) into the pack as MP3, e.g. "gentle night crickets, distant owl, seamless loop". Then set "audio": {"loop": file}.',
    schema: { type: 'object', properties: { prompt: { type: 'string' }, seconds: { type: 'number', description: '1-22 (default 20)' }, name: { type: 'string' } }, required: ['prompt'] },
    async run(a, ctx) {
      const body = JSON.stringify({ text: a.prompt, model_id: MODELS.eleven_sfx, duration_seconds: Math.min(22, Math.max(1, a.seconds || 20)), prompt_influence: 0.4, loop: true })
      const bytes = await okBytes(await call(ctx, 'https://api.elevenlabs.io/v1/sound-generation', { method: 'POST', headers: { 'xi-api-key': ctx.keys.elevenlabs.key, 'Content-Type': 'application/json' }, body }), 'ElevenLabs')
      const name = safeName(a.name || a.prompt.split(' ').slice(0, 3).join(' '), 'mp3')
      ctx.ws.addFile(name, bytes, credit(name, 'generated: ElevenLabs sound effects', 'AI', 'generated', a.prompt))
      ctx.ws.card({ kind: 'audio', name, src: URL.createObjectURL(new Blob([bytes], { type: 'audio/mpeg' })), source: 'ElevenLabs (generated)', license: 'generated' })
      return { file: name, bytes: bytes.length }
    },
  }, {
    name: 'voice_elevenlabs',
    description: 'Speak a text with an ElevenLabs voice (narrator, whisper, storyteller) into the pack as MP3.',
    schema: { type: 'object', properties: { text: { type: 'string' }, voice: { type: 'string', description: 'voice id (default: a calm narrator)' }, name: { type: 'string' } }, required: ['text'] },
    async run(a, ctx) {
      const v = a.voice || 'JBFqnCBsd6RMkjVDRZzb'
      const body = JSON.stringify({ text: a.text, model_id: MODELS.eleven_voice })
      const bytes = await okBytes(await call(ctx, `https://api.elevenlabs.io/v1/text-to-speech/${v}`, { method: 'POST', headers: { 'xi-api-key': ctx.keys.elevenlabs.key, 'Content-Type': 'application/json', Accept: 'audio/mpeg' }, body }), 'ElevenLabs voice')
      const name = safeName(a.name || 'voice', 'mp3')
      ctx.ws.addFile(name, bytes, credit(name, 'generated: ElevenLabs voice', 'AI', 'generated', a.text))
      ctx.ws.card({ kind: 'audio', name, src: URL.createObjectURL(new Blob([bytes], { type: 'audio/mpeg' })), source: 'ElevenLabs voice', license: 'generated' })
      return { file: name }
    },
  }],

  openai_tts: [{
    name: 'voice_openai',
    description: 'Speak a text with an OpenAI voice into the pack as MP3. "instructions" sets the tone (e.g. "slow, warm, whispering storyteller").',
    schema: { type: 'object', properties: { text: { type: 'string' }, voice: { type: 'string', enum: ['alloy', 'ash', 'ballad', 'coral', 'echo', 'fable', 'onyx', 'nova', 'sage', 'shimmer'] }, instructions: { type: 'string' }, name: { type: 'string' } }, required: ['text'] },
    async run(a, ctx) {
      const body = JSON.stringify({ model: MODELS.openai_tts, input: a.text, voice: a.voice || 'fable', instructions: a.instructions || '', response_format: 'mp3' })
      const bytes = await okBytes(await call(ctx, 'https://api.openai.com/v1/audio/speech', { method: 'POST', headers: { Authorization: `Bearer ${ctx.keys.openai?.key}`, 'Content-Type': 'application/json' }, body }), 'OpenAI voice')
      const name = safeName(a.name || 'voice', 'mp3')
      ctx.ws.addFile(name, bytes, credit(name, 'generated: OpenAI TTS', 'AI', 'generated', a.text))
      ctx.ws.card({ kind: 'audio', name, src: URL.createObjectURL(new Blob([bytes], { type: 'audio/mpeg' })), source: 'OpenAI voice', license: 'generated' })
      return { file: name }
    },
  }],

  freesound: [{
    name: 'freesound_search',
    description: 'Search Freesound for recorded sounds (rain, forest, fire). Returns id, name, duration, licence, author.',
    schema: { type: 'object', properties: { query: { type: 'string' }, min_seconds: { type: 'number' } }, required: ['query'] },
    async run(a, ctx) {
      const q = new URLSearchParams({ query: a.query, fields: 'id,name,duration,license,username,previews', page_size: '8', token: ctx.keys.freesound.key })
      const only = reusableOnly(ctx.keys)
      const filters = []
      if (a.min_seconds) filters.push(`duration:[${a.min_seconds} TO *]`)
      if (only) filters.push(FREESOUND_REUSABLE)
      if (filters.length) q.set('filter', filters.join(' '))
      const j = await okJson(await call(ctx, `https://freesound.org/apiv2/search/text/?${q}`), 'Freesound')
      return { licence_filter: only ? 'reusable only (CC0, CC-BY)' : 'off', results: (j.results || []).filter(s => !only || licenceOk(s.license)).map(s => ({ id: s.id, name: s.name, seconds: Math.round(s.duration), license: s.license, author: s.username })) }
    },
  }, {
    name: 'freesound_get',
    description: 'Put a Freesound sound into the pack (its high-quality OGG preview).',
    schema: { type: 'object', properties: { id: { type: 'integer' }, name: { type: 'string' } }, required: ['id'] },
    async run(a, ctx) {
      const s = await okJson(await call(ctx, `https://freesound.org/apiv2/sounds/${a.id}/?token=${ctx.keys.freesound.key}`), 'Freesound')
      if (reusableOnly(ctx.keys) && !licenceOk(s.license)) throw new Error(`"${s.name}" is ${s.license}; the reusable-licence filter is on. Pick a CC0 or CC-BY sound.`)
      const bytes = await okBytes(await call(ctx, s.previews['preview-hq-ogg']), 'Freesound download')
      const name = safeName(a.name || s.name, 'ogg')
      ctx.ws.addFile(name, bytes, credit(name, s.url, s.username, s.license))
      ctx.ws.card({ kind: 'audio', name, src: URL.createObjectURL(new Blob([bytes], { type: 'audio/ogg' })), source: `Freesound · ${s.username}`, license: s.license })
      return { file: name, seconds: Math.round(s.duration), license: s.license }
    },
  }],
}

/** The asset tools the AI may use now, plus a line per unconnected service for suggestions. */
export function availableServiceTools(keys) {
  const tools = [], missing = []
  for (const s of SERVICES) {
    if (connected(s.id, keys)) tools.push(...(SERVICE_TOOLS[s.id] || []))
    else missing.push(`${s.name}: ${s.what}`)
  }
  return { tools, missing }
}
