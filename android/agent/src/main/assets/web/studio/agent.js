// Polyorama Studio: the built-in agent (content packs v5). The user describes a mood; the agent
// writes the pack files, compiles them here, renders the walls and LOOKS at them, asks the
// projector what they cost, fixes what it sees, and tunes the knobs.
//
// Tools are defined ONCE in ../engine/tools.json, which the projector's MCP server (McpServer.kt)
// reads too: same names, same meaning, same parameters. This file only binds the Studio side
// (STUDIO_IMPL) to the names marked "studio" there. Asset-service tools (Sketchfab, ElevenLabs…)
// live in services.js and exist only in the browser, where the user's keys are.
//
// Providers: Anthropic, OpenAI, OpenRouter, Groq, Gemini, Ollama and fono (OpenAI's format). On a projector
// the brain is the room's assistant (Settings › Connections; plan studio-inputs v1, A): the request is
// written here in the provider's own format and sent to the projector, which adds the address and the
// key. Without a projector (`poly serve`) it is called straight from the browser with a key kept here.
// Every provider streams: words appear in the chat as they are written. Stopping (or an error)
// keeps what happened so far in the history, so the model knows which files it already changed.

import { availableServiceTools, call, roomBrain, loadRoom, BRAINS, MODELS } from './services.js'

const MAX_STEPS = 24
const TOOLS_URL = new URL('../engine/tools.json', import.meta.url).href
const ABOUT_URL = new URL('./examples/about.json', import.meta.url).href

// ---- Shared tool definitions ---------------------------------------------------------------------

let toolsP = null
/** tools.json, loaded once: {tools: [{name, description, on: ['studio'|'mcp'], input_schema}]} */
export function loadToolDefs(url = TOOLS_URL) {
  if (!toolsP) toolsP = fetch(url).then(r => { if (!r.ok) throw new Error('engine/tools.json: HTTP ' + r.status); return r.json() })
    .catch(e => { toolsP = null; throw e })
  return toolsP
}

/**
 * The errors of a compile, as the model is told them: the first eight. One mistake near the top of
 * a shader gives twenty more below it, and all of them went back at every step (seen 2026-12-05: 24
 * errors for one file, and with them the request was over what the provider takes).
 */
export const errorsOf = r => {
  const e = r.issues.filter(i => i.level === 'error')
  return e.length <= MAX_ERRORS ? e : [...e.slice(0, MAX_ERRORS), { level: 'error', file: e[0].file, line: null, message: `and ${e.length - MAX_ERRORS} more errors after these: fix these first, the later ones often follow from them`, more: e.length - MAX_ERRORS }]
}
const MAX_ERRORS = 8
/** How many errors a tool's answer stands for (the list may be cut: `errorsOf`). */
export const errorCount = errors => (errors || []).reduce((n, e) => n + (e.more || 1), 0)
/**
 * The files of a write_mood call as [name, text] pairs, from the shapes models send: {files: {name:
 * text}}, the names at the top ({"bg.glsl": "..."}), a list ([{name, text}]) or one file ({name,
 * text}); seen 2026-12-06, two steps lost to "not 0" and "not name".
 */
export function moodFiles(a) {
  let f = a?.files ?? a
  if (typeof f === 'string') { try { f = JSON.parse(f) } catch (e) { return [] } }
  if (Array.isArray(f)) return f.filter(x => x && typeof x === 'object' && typeof (x.name ?? x.file) === 'string').map(x => [x.name ?? x.file, String(x.text ?? x.content ?? '')])
  if (!f || typeof f !== 'object') return []
  if (typeof f.name === 'string' && typeof (f.text ?? f.content) === 'string' && !('mood.json' in f)) return [[f.name, String(f.text ?? f.content)], ...Object.entries(f).filter(([n, v]) => TEXT_NAME.test(n) && typeof v === 'string')]
  return Object.entries(f).filter(([, v]) => typeof v === 'string')
}
const TEXT_NAME = /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}\.(json|glsl|md|txt)$/
const adviceOf = r => r.issues.filter(i => i.level === 'warn').slice(0, 8)
const blobUrl = b => new Promise(r => { const f = new FileReader(); f.onload = () => r(f.result); f.readAsDataURL(b) })

/**
 * The Studio's implementation of each tool marked "studio" in tools.json. ctx.ws is the workspace
 * (files, compile(), sheet(), setKnobs(), projector…). In the Studio the session is the open
 * workspace, so the optional `session` argument is ignored.
 */
export const STUDIO_IMPL = {
  list_files: (a, { ws }) => ({ files: Object.entries(ws.files).map(([n, v]) => ({ name: n, bytes: v.length })) }),
  read_file: (a, { ws }) => {
    const v = ws.files[a.name]
    if (v == null) throw new Error(`no file ${a.name}`)
    if (typeof v !== 'string') throw new Error(`${a.name} is binary`)
    return { name: a.name, text: v }
  },
  write_mood: async (a, { ws }) => {
    const files = moodFiles(a)
    if (!files.length) throw new Error('write_mood: files = {"mood.json": "...", "bg.glsl": "...", "sprites.glsl": "..."}')
    for (const [name] of files) if (!TEXT_NAME.test(name || '')) throw new Error(`write_mood is for text files (mood.json, bg.glsl, sprites.glsl, raw.glsl); not ${name}`)
    for (const [name, text] of files) ws.setFile(name, String(text ?? ''))
    const r = await ws.compile()
    return { written: files.map(([n]) => n), ok: r.ok, errors: errorsOf(r), advice: adviceOf(r) }
  },
  write_file: async (a, { ws }) => {
    if (!TEXT_NAME.test(a.name || '')) throw new Error('write_file is for text files (mood.json, bg.glsl, sprites.glsl, raw.glsl); use add_asset for images and sound')
    ws.setFile(a.name, String(a.text ?? ''))
    const r = await ws.compile()
    return { written: a.name, ok: r.ok, errors: errorsOf(r), advice: adviceOf(r) }
  },
  edit_file: async (a, { ws }) => {
    const v = ws.files[a.name]
    if (typeof v !== 'string') throw new Error(`no text file ${a.name}`)
    const n = v.split(a.find).length - 1
    if (n !== 1) throw new Error(n === 0 ? `find text not in ${a.name} (it must match exactly, whitespace too)` : `find text occurs ${n} times in ${a.name}: include more context`)
    ws.setFile(a.name, v.replace(a.find, () => a.replace))
    const r = await ws.compile()
    return { edited: a.name, ok: r.ok, errors: errorsOf(r), advice: adviceOf(r) }
  },
  delete_file: async (a, { ws }) => { if (!(a.name in ws.files)) throw new Error(`no file ${a.name}`); ws.deleteFile(a.name); return { deleted: a.name } },
  add_asset: async (a, { ws }) => {
    if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,63}\.[a-z0-9]{2,5}$/.test(a.name || '')) throw new Error('name: a file name like owl.webp')
    const u = new URL(a.url)
    if (u.protocol !== 'https:') throw new Error('https URLs only')
    const r = await fetch(u.href).catch(() => { throw new Error(`${u.host} refused a browser download; use a service tool or download it yourself`) })
    if (!r.ok) throw new Error(`${u.host}: HTTP ${r.status}`)
    const bytes = new Uint8Array(await r.arrayBuffer())
    ws.addFile(a.name, bytes, { file: a.name, source: a.source || u.href, author: a.author || '', license: a.license || '' })
    return { added: a.name, bytes: bytes.length, credited: true }
  },
  render_mood: async (a, { ws }) => {
    const r = await ws.compile()
    if (!r.ok) return { ok: false, errors: errorsOf(r) }
    const times = a.times?.length ? a.times : [5, 60, 600]
    const walls = a.walls || ws.walls
    const s = await ws.sheet({ times, walls, settings: a.settings, w: 384, numbers: true })
    // The same picture measured: light (mean brightness 0..1), black and blown_out (share of the picture),
    // the main colours and each wall's light per moment, how much it moves in one second and over time.
    return { ok: true, note: `one contact sheet: rows ${times.map(t => `t=${t}s`).join(', ')}; columns walls 1..${walls} side by side`, numbers: s.numbers, advice: s.advice, image: s.url }
  },
  check_mood: async (a, { ws }) => {
    const local = await ws.compile()
    if (!local.ok) return { ok: false, errors: errorsOf(local) }
    if (!ws.projector) return { ok: true, note: 'no projector connected (dev server): compiled in the browser only', browser_ms: ws.localCost() }
    return ws.projector.check(ws.files, true)
  },
  set_knobs: async (a, { ws }) => { ws.setKnobs(a.settings || {}, a.look); const r = await ws.compile(); return { ok: r.ok, knobs: ws.knobValues() } },
  try_mood: async (a, { ws }) => {
    if (!ws.projector) throw new Error('no projector connected')
    return ws.projector.trial(ws.files, { all: a.all_walls !== false, minutes: a.minutes || 15, settings: ws.knobValues() })
  },
  stop_trial: async (a, { ws }) => { if (!ws.projector) throw new Error('no projector connected'); return ws.projector.stop() },
  wall_photo: async (a, { ws }) => {
    if (!ws.projector) throw new Error('no projector connected')
    const blob = await ws.projector.shot(a.unit)
    if (!(blob instanceof Blob)) return blob
    return { image: await blobUrl(blob) }
  },
  list_moods: async (a, { ws }) => {
    if (!ws.projector) return { moods: [], note: 'no projector connected' }
    return ws.projector.info()
  },
  get_mood_file: async (a, { ws }) => {
    if (!ws.projector) throw new Error('no projector connected')
    const { files } = await ws.projector.load(a.id)
    const v = files[a.name]
    if (v == null) throw new Error(`${a.id} has no ${a.name}`)
    return typeof v === 'string' ? { id: a.id, name: a.name, text: v } : { id: a.id, name: a.name, bytes: v.length, note: 'binary' }
  },
  list_examples: async () => {
    const about = await fetch(ABOUT_URL).then(r => r.json()).catch(() => ({}))
    return { examples: Object.entries(about).map(([id, about]) => ({ id, about })) }
  },
  read_example: async (a, { ws }) => {
    const { files } = await ws.example(a.id)
    return { id: a.id, files: Object.fromEntries(Object.entries(files).filter(([, v]) => typeof v === 'string')) }
  },
}

/** The tools this Studio offers the model: tools.json ∩ "studio", bound to STUDIO_IMPL, plus services. */
export async function studioTools(keys, defs) {
  defs = defs || await loadToolDefs()
  const shared = defs.tools.filter(t => t.on.includes('studio')).map(t => {
    const run = STUDIO_IMPL[t.name]
    if (!run) throw new Error(`tools.json lists ${t.name} for the Studio but agent.js has no implementation`)
    const props = { ...(t.input_schema.properties || {}) }
    delete props.session // the Studio's session is the open workspace
    return { name: t.name, description: t.description, schema: { ...t.input_schema, properties: props }, run }
  })
  const { tools: service, missing } = availableServiceTools(keys)
  return { tools: [...shared, ...service], missing }
}

// ---- System prompt -------------------------------------------------------------------------------

/**
 * The part of CONTRACT.md the Studio's agent is given: up to the line that says so. What follows
 * it there (the `poly` CLI, MCP, where to run things) is for people and outside tools, and every
 * request carried it (plan studio-inputs v1, R: the request is paid for at every step).
 *
 * [small]: for a provider with little room (it said so: `tokenLimit`), also without the parts
 * marked `<!-- more -->` there: raw.glsl, sprite atlases and look(), sound and credits, the advice
 * on beauty the prompt already gives in a line. A mood of a background, sprites and knobs needs
 * none of them.
 */
export function agentContract(text, small = false) {
  let t = String(text || '')
  const i = t.indexOf('<!-- The Studio\'s own agent is given the text above this line')
  if (i >= 0) t = t.slice(0, i)
  t = small ? t.replace(/<!-- more -->[\s\S]*?<!-- \/more -->\n?/g, '') : t.replace(/<!-- \/?more -->\n?/g, '')
  return t.replace(/\n{3,}/g, '\n\n').trim()
}

/**
 * The tools a provider with little room is offered: what a mood is written and changed with. It is
 * shown how the mood looks and what the projector measured after every change without asking
 * (`moodReport`), and starts from an example (`starterFor`), so it needs no tool for those.
 */
export const SMALL_TOOLS = new Set(['write_mood', 'write_file', 'edit_file', 'read_file', 'delete_file', 'set_knobs', 'try_mood'])

export function systemPrompt(contract, { missing = [], walls = 3, panel = '1280x720', lang = 'en', blind = false, small = false, maxOut = 0 } = {}) {
  return `You are the Polyorama Studio agent. You design immersive "moods" for a room lit by 1-6 low-end projectors (Mali-G31 GPU), with a non-programmer who describes what they want.

How you work, in as few replies as it takes:
1. Understand the feeling wanted (place, time, colour, motion, sound). From a short prompt, decide boldly yourself; ask at most one question, only when it really matters.
2. ${maxOut ? `This assistant's replies are limited to about ${maxOut * 3} characters, so write ONE file per reply with write_file, each shorter than that (a file cut short does not compile): mood.json, then bg.glsl, then sprites.glsl` : 'Write the WHOLE mood in ONE write_mood call: mood.json, bg.glsl and/or sprites.glsl'} (raw.glsl only for feedback effects), with 2-5 meaningful settings (knobs, remote and Home Assistant options): counts, speed, weather, time of night... When an example is given to start from, build on what it does right.
3. Every change you make is answered with "now": compile errors, or how the mood looks on the walls (${blind ? 'you cannot see pictures: "numbers" are your eyes: light = mean brightness 0..1, black / blown_out = share of the picture, colours, each wall\'s light, how much it moves in 1 s and over time' : 'the image, and the same in "numbers"'}, with "advice") and what the projector measured ("projector"). You never need to ask for it: do not call render_mood or check_mood unless you want other moments or walls.
4. Read "now" like an art director: dark room, small bright accents, slow organic motion, variety, things crossing between walls, no banding, nothing blown out. Act on every line of advice. "projector.says" tells you whether speed needs anything: GOOD and GOOD ENOUGH need nothing; otherwise cut what it names by the milliseconds it gives. Fix everything you found in ONE reply: several edit_file calls together, or write_mood again when much changes.
5. Before you write, add up the cost with the figures in Performance (an empty mood 8 to 13 ms of 35; each fbm 2.5 ms with the background at half size; sprites 7.6 ms x count x size^2) so the first version already fits. Sharp things (edges, drops, stars, glints) go in sprites, soft things in the background. Stop as soon as it compiles, the advice is answered, projector.says is GOOD or GOOD ENOUGH, and it is genuinely beautiful: usually after one or two rounds of fixes. Say plainly if that cannot be reached without losing the look.
6. Finish with 1-3 short sentences in plain words: what you made and which knobs to try. The chat shows your words as typed: no markdown (no ** or lists), and never code; the user sees the result on the stage.

To save room the Studio leaves text out of older steps of this chat and says so in its place, "[LEFT OUT OF THIS CHAT BY THE STUDIO ...]": that note is never what a file holds. Your files are saved exactly as you wrote them; read_file shows one as it is now.
${small ? '' : 'Use asset tools when they add real value (a sound loop makes a mood; a model or texture for a recognisable creature or surface). Credit is recorded automatically.'}${!small && missing.length ? `\nNot connected (suggest connecting one when it would clearly help, in one short line): ${missing.join('; ')}.` : ''}

The stage shows ${walls} wall(s); the selected projector panel is ${panel}. Reply in the user's language (${lang === 'ro' ? 'Romanian' : 'their language'}).

=== The mood contract ===
${agentContract(contract, small)}`
}

// ---- Provider adapters ---------------------------------------------------------------------------
// Internal history: [{role: 'user'|'assistant', parts: [...]}], parts:
//   {type:'text', text} | {type:'image', url (data URL)} | {type:'tool_call', id, name, input}
//   {type:'tool_result', id, name, result (JSON), images: [dataUrl], error}
//
// send(conn, system, history, tools, ctx, signal, onText) streams the reply: onText(textSoFar) is
// called as words arrive; it resolves to the finished parts. A reply that is plain JSON (a relay
// or proxy that ignores "stream") is parsed whole, so both paths give the same parts.

const dataOf = url => ({ mime: url.slice(5, url.indexOf(';')), data: url.slice(url.indexOf(',') + 1) })

/** Yields each JSON event of an SSE ("data: …") or NDJSON body, as it arrives. */
async function* events(r, ndjson = false) {
  const reader = r.body.getReader()
  const dec = new TextDecoder()
  let buf = ''
  const parse = line => {
    line = line.replace(/\r$/, '')
    if (!ndjson) { if (!line.startsWith('data:')) return undefined; line = line.slice(5).trim() } else line = line.trim()
    if (!line || line === '[DONE]') return undefined
    try { return JSON.parse(line) } catch (e) { return undefined }
  }
  for (;;) {
    const { value, done } = await reader.read()
    if (done) break
    buf += dec.decode(value, { stream: true })
    let i
    while ((i = buf.indexOf('\n')) >= 0) { const e = parse(buf.slice(0, i)); buf = buf.slice(i + 1); if (e !== undefined) yield e }
  }
  const e = parse(buf + dec.decode())
  if (e !== undefined) yield e
}

const isJson = r => /application\/json/i.test(r.headers.get('content-type') || '')

/**
 * The provider call of a chat. conn.room: through the projector, which knows the address and holds
 * the key ([pathModel]: the model, where the provider wants it in the address); else [url] from here.
 */
async function llm(ctx, conn, url, opts, pathModel) {
  const send = () => conn.room ? ctx.projector.assistantChat(opts.body, { model: pathModel, signal: opts.signal }) : call(ctx, url, opts)
  // "Too many requests" is not a failure: the provider says how long to wait, so wait and ask again
  // (seen on the owner's fono, 2026-12-05: 7000 input tokens a minute, one Studio request is about 5900).
  for (let attempt = 0; ; attempt++) {
    const r = await send()
    if (![429, 503, 529].includes(r.status) || attempt >= MAX_WAITS) return r
    const words = await r.clone().text().catch(() => '')
    const lim = tokenLimit(words)
    if (lim) ctx.onLimit?.(lim)
    const out = outputLimit(words)
    if (out && /exceed|reduce max_tokens|too large/i.test(words) && conn.maxOut !== out) { conn.maxOut = out; ctx.onOutput?.(out); return r }
    const said = retryAfterMs(r.headers.get('retry-after'), words)
    // Asked to wait for minutes: say so instead of hanging.
    if (said != null && said > MAX_WAIT_MS) return r
    const wait = said ?? Math.min(MAX_WAIT_MS, 4000 * 2 ** attempt)
    ctx.onWait?.(wait, { status: r.status, limit: limitWords(words) })
    await pause(wait + 400, opts.signal)
  }
}
const MAX_WAITS = 6, MAX_WAIT_MS = 75_000

/**
 * A provider that checks the model's tool call itself and refuses a wrong one ("tool call
 * validation failed: parameters for tool edit_file did not match schema: errors: [missing
 * properties: 'name']", Groq, seen 2026-12-05 twice in two sessions): the model's slip, not a
 * failure of the service. True for such words: the turn tells the model and goes on.
 */
export const badCall = said => /tool call validation failed|tool_use_failed|failed to call a function|did not match schema/i.test(String(said || ''))

/**
 * The most tokens a provider said it takes in a request, or in a minute, from its own words
 * ("... on input tokens per minute (ITPM): Limit 7000, Used 2600, Requested 5852"); null when it
 * names no such limit. A request must fit in it whole, so it is the size the chat is fitted to.
 */
/** A provider's limit in its own words, for the person: "7000 input tokens per minute"; null when it names none. */
export function limitWords(text) {
  const m = /\bon ([a-z ]{3,40}? per (?:minute|hour|day))\b[^:]{0,20}:\s*Limit:?\s+(\d+)/i.exec(String(text || ''))
  return m ? `${m[2]} ${m[1].trim()}` : null
}

/**
 * The most tokens a provider lets a reply be ("... on output tokens per minute (OTPM): Limit 1000,
 * Requested 1584. The request's expected output tokens exceed the enforced limit; reduce
 * max_tokens", Groq's free plan, 2026-12-06); null when it names none.
 */
export function outputLimit(text) {
  const t = String(text || '')
  if (!/output tokens|\(OTPM\)|max_tokens/i.test(t)) return null
  const m = /Limit:?\s+(\d{2,7})\b/i.exec(t)
  return m ? +m[1] : null
}

export function tokenLimit(text) {
  const t = String(text || '')
  if (!/tokens?/i.test(t) || /output tokens|\(OTPM\)|max_tokens/i.test(t)) return null
  const m = /Limit:?\s+(\d{3,9})\b[^.]{0,80}?Requested:?\s+\d+/i.exec(t)
  return m ? +m[1] : null
}
const pause = (ms, signal) => new Promise((done, stop) => {
  if (signal?.aborted) return stop(Object.assign(new Error('stopped'), { name: 'AbortError' }))
  const t = setTimeout(done, ms)
  signal?.addEventListener('abort', () => { clearTimeout(t); stop(Object.assign(new Error('stopped'), { name: 'AbortError' })) }, { once: true })
})

/**
 * How long a provider that answered "too many requests" asks us to wait, in ms: its Retry-After
 * header (seconds), or its own words ("try again in 12.44s", "in 1m3.2s", "in 850ms"); null when it
 * does not say.
 */
export function retryAfterMs(header, text) {
  const h = header == null || header === '' ? NaN : Number(header)
  if (isFinite(h) && h >= 0) return Math.round(h * 1000)
  const t = String(text || '')
  let m = /try again in\s+(\d+(?:\.\d+)?)\s*ms\b/i.exec(t)
  if (m) return Math.round(+m[1])
  m = /try again in\s+(?:(\d+(?:\.\d+)?)\s*h)?\s*(?:(\d+(?:\.\d+)?)\s*m(?!s))?\s*(?:(\d+(?:\.\d+)?)\s*s)?/i.exec(t)
  if (m && (m[1] || m[2] || m[3])) return Math.round(((+m[1] || 0) * 3600 + (+m[2] || 0) * 60 + (+m[3] || 0)) * 1000)
  return null
}

async function failed(r, what) {
  const t = await r.text()
  let j = null
  try { j = JSON.parse(t) } catch (e) { /* not JSON */ }
  const said = (j && (j.error?.message || j.error)) || t.slice(0, 300)
  // A request bigger than the provider takes at all (seen on the owner's fono, 2026-12-05: its provider
  // allows 7000 input tokens a minute; a Studio request with two files written is past that): waiting
  // cannot help, so say what can.
  const tooBig = r.status === 413 || /request too large|reduce your message size|context length|maximum context/i.test(String(said))
  const daily = r.status === 429 && /per day|\(TPD\)|\(RPD\)|daily/i.test(String(said))
  return Object.assign(new Error(`${what}: ${r.status} ${said}${daily ? '\n\nThis assistant\'s allowance for the day is used up. It comes back by itself (the service says when, above); or choose another model or assistant in Settings › Connections.' : ''}${tooBig ? '\n\nThis is more than this assistant takes in one request. The Studio sends the mood\'s rules, its tools and the files so far, so it needs a model with room for them: choose another model or assistant in Settings › Connections.' : ''}`), { tooBig, limit: tokenLimit(said), badCall: badCall(said), outLimit: outputLimit(said) })
}

const ADAPTERS = {
  anthropic: {
    async send(conn, system, history, tools, ctx, signal, onText) {
      const { key, model } = conn
      const messages = history.map(m => ({
        role: m.role,
        content: m.parts.map(p => {
          if (p.type === 'text') return { type: 'text', text: p.text || ' ' }
          if (p.type === 'image') { const d = dataOf(p.url); return { type: 'image', source: { type: 'base64', media_type: d.mime, data: d.data } } }
          if (p.type === 'tool_call') return { type: 'tool_use', id: p.id, name: p.name, input: p.input || {} }
          if (p.type === 'tool_result') return { type: 'tool_result', tool_use_id: p.id, is_error: !!p.error, content: [{ type: 'text', text: JSON.stringify(p.result) }, ...(p.images || []).map(u => { const d = dataOf(u); return { type: 'image', source: { type: 'base64', media_type: d.mime, data: d.data } } })] }
        }).filter(Boolean),
      }))
      const body = JSON.stringify({ model: model || MODELS.anthropic[0], max_tokens: 16000, stream: true, system, messages, tools: tools.map(t => ({ name: t.name, description: t.description, input_schema: t.schema })) })
      const r = await llm(ctx, conn, 'https://api.anthropic.com/v1/messages', { method: 'POST', body, headers: { 'x-api-key': key, 'anthropic-version': '2023-06-01', 'content-type': 'application/json', 'anthropic-dangerous-direct-browser-access': 'true' }, signal })
      if (!r.ok) throw await failed(r, 'Anthropic')
      if (isJson(r)) {
        const j = await r.json()
        const parts = j.content.map(c => c.type === 'text' ? { type: 'text', text: c.text } : c.type === 'tool_use' ? { type: 'tool_call', id: c.id, name: c.name, input: c.input } : null).filter(Boolean)
        onText(parts.filter(p => p.type === 'text').map(p => p.text).join('\n'))
        return parts
      }
      const blocks = []
      for await (const e of events(r)) {
        if (e.type === 'error') throw new Error('Anthropic: ' + (e.error?.message || 'stream error'))
        if (e.type === 'content_block_start') {
          const c = e.content_block
          blocks[e.index] = c.type === 'text' ? { type: 'text', text: c.text || '' } : c.type === 'tool_use' ? { type: 'tool_call', id: c.id, name: c.name, json: '' } : { type: 'skip' }
        } else if (e.type === 'content_block_delta') {
          const b = blocks[e.index]
          if (!b) continue
          if (e.delta.type === 'text_delta') { b.text += e.delta.text; onText(textOf(blocks)) }
          else if (e.delta.type === 'input_json_delta') b.json += e.delta.partial_json
        }
      }
      return blocks.filter(b => b && b.type !== 'skip').map(b => b.type === 'tool_call' ? { type: 'tool_call', id: b.id, name: b.name, input: safeJson(b.json) } : b)
    },
  },
  openai: {
    // Also OpenRouter, Groq and fono: same Chat Completions format, other URL and model ids.
    async send(conn, system, history, tools, ctx, signal, onText, via = 'openai') {
      const { key, model } = conn
      const messages = [{ role: 'system', content: system }]
      for (const m of history) {
        if (m.role === 'assistant') {
          const text = m.parts.filter(p => p.type === 'text').map(p => p.text).join('\n')
          const calls = m.parts.filter(p => p.type === 'tool_call').map(p => ({ id: p.id, type: 'function', function: { name: p.name, arguments: JSON.stringify(p.input || {}) } }))
          messages.push({ role: 'assistant', content: text || null, ...(calls.length ? { tool_calls: calls } : {}) })
        } else {
          const imgs = []
          for (const p of m.parts.filter(p => p.type === 'tool_result')) { messages.push({ role: 'tool', tool_call_id: p.id, content: JSON.stringify(p.result) }); imgs.push(...(p.images || [])) }
          const content = [...m.parts.filter(p => p.type === 'text').map(p => ({ type: 'text', text: p.text })), ...m.parts.filter(p => p.type === 'image').map(p => ({ type: 'image_url', image_url: { url: p.url } })), ...imgs.map(u => ({ type: 'image_url', image_url: { url: u } }))]
          if (imgs.length && !m.parts.some(p => p.type === 'text')) content.unshift({ type: 'text', text: 'The rendered image(s) from the tool above.' })
          // Words alone go as plain text for Groq: its models that take no pictures take no list of parts either.
          if (content.length) messages.push({ role: 'user', content: via === 'groq' && content.every(c => c.type === 'text') ? content.map(c => c.text).join('\n') : content })
        }
      }
      const or = via === 'openrouter'
      const name = or ? 'OpenRouter' : via === 'fono' ? 'fono' : via === 'groq' ? 'Groq' : 'OpenAI'
      // fono serves whatever model it runs under its own name.
      // Groq ends an answer at about 1000 tokens unless told how many it may write, and closes the tool
      // call it was in as if it were whole: a file arrived cut in the middle of a line and never compiled
      // (seen 2026-12-05 with its qwen3.8-27b: asked for the numbers 1 to 1500 in a file, it wrote 1 to 279,
      // "finish_reason": "tool_calls"; with this, all of them).
      const room = via === 'groq' ? { max_completion_tokens: Math.min(8192, conn.maxOut || 8192) } : {}
      const body = JSON.stringify({ model: model || MODELS[via]?.[0] || 'fono', stream: true, ...room, messages, tools: tools.map(t => ({ type: 'function', function: { name: t.name, description: t.description, parameters: t.schema } })) })
      const url = or ? 'https://openrouter.ai/api/v1/chat/completions' : via === 'groq' ? 'https://api.groq.com/openai/v1/chat/completions' : 'https://api.openai.com/v1/chat/completions'
      const headers = { Authorization: `Bearer ${key}`, 'Content-Type': 'application/json', ...(or ? { 'X-Title': 'Polyorama Studio' } : {}) }
      const r = await llm(ctx, conn, url, { method: 'POST', body, headers, signal })
      if (!r.ok) throw await failed(r, name)
      if (isJson(r)) {
        const j = await r.json()
        if (!j.choices?.length) throw new Error(`${name}: no answer${j.error?.message ? ' (' + j.error.message + ')' : ''}`)
        const msg = j.choices[0].message
        if (msg.content) onText(msg.content)
        return [...(msg.content ? [{ type: 'text', text: msg.content }] : []), ...(msg.tool_calls || []).map(c => ({ type: 'tool_call', id: c.id, name: c.function.name, input: safeJson(c.function.arguments) }))]
      }
      let text = ''
      const calls = []
      for await (const e of events(r)) {
        if (e.error) { const said = e.error.message || JSON.stringify(e.error); throw Object.assign(new Error(`${name}: ${said}`), { badCall: badCall(said) }) }
        const d = e.choices?.[0]?.delta
        if (!d) continue
        if (d.content) { text += d.content; onText(text) }
        for (const c of d.tool_calls || []) {
          const i = c.index ?? calls.length
          const t = calls[i] || (calls[i] = { id: '', name: '', args: '' })
          if (c.id) t.id = c.id
          if (c.function?.name) t.name += c.function.name
          if (c.function?.arguments) t.args += c.function.arguments
        }
      }
      return [...(text ? [{ type: 'text', text }] : []), ...calls.filter(Boolean).map((c, i) => ({ type: 'tool_call', id: c.id || 'c' + i + Date.now(), name: c.name, input: safeJson(c.args) }))]
    },
  },
  gemini: {
    async send(conn, system, history, tools, ctx, signal, onText) {
      const { key, model } = conn
      const contents = history.map(m => ({
        role: m.role === 'assistant' ? 'model' : 'user',
        parts: m.parts.flatMap(p => {
          if (p.type === 'text') return [{ text: p.text || ' ' }]
          if (p.type === 'image') { const d = dataOf(p.url); return [{ inlineData: { mimeType: d.mime, data: d.data } }] }
          if (p.type === 'tool_call') return [{ functionCall: { name: p.name, args: p.input || {} }, ...(p.sig ? { thoughtSignature: p.sig } : {}) }]
          if (p.type === 'tool_result') return [{ functionResponse: { name: p.name, response: { result: p.result } } }, ...(p.images || []).map(u => { const d = dataOf(u); return { inlineData: { mimeType: d.mime, data: d.data } } })]
          return []
        }),
      }))
      const body = JSON.stringify({ systemInstruction: { parts: [{ text: system }] }, contents, tools: [{ functionDeclarations: tools.map(t => ({ name: t.name, description: t.description, parameters: geminiSchema(t.schema) })) }] })
      const m = model || MODELS.gemini[0]
      const r = await llm(ctx, conn, `https://generativelanguage.googleapis.com/v1beta/models/${m}:streamGenerateContent?alt=sse&key=${encodeURIComponent(key)}`, { method: 'POST', body, headers: { 'Content-Type': 'application/json' }, signal }, m)
      if (!r.ok) throw await failed(r, 'Gemini')
      const chunks = isJson(r) ? [].concat(await r.json()) : events(r)
      let text = ''
      const calls = []
      for await (const j of chunks) {
        if (j.error) throw new Error('Gemini: ' + (j.error.message || 'stream error'))
        for (const p of j.candidates?.[0]?.content?.parts || []) {
          if (p.text && !p.thought) { text += p.text; onText(text) }
          if (p.functionCall) calls.push({ type: 'tool_call', id: 'g' + calls.length + Date.now(), name: p.functionCall.name, input: p.functionCall.args || {}, sig: p.thoughtSignature })
        }
      }
      return [...(text ? [{ type: 'text', text }] : []), ...calls]
    },
  },
  openrouter: {
    send: (conn, system, history, tools, ctx, signal, onText) => ADAPTERS.openai.send(conn, system, history, tools, ctx, signal, onText, 'openrouter'),
  },
  groq: {
    send: (conn, system, history, tools, ctx, signal, onText) => ADAPTERS.openai.send(conn, system, history, tools, ctx, signal, onText, 'groq'),
  },
  fono: {
    send: (conn, system, history, tools, ctx, signal, onText) => ADAPTERS.openai.send(conn, system, history, tools, ctx, signal, onText, 'fono'),
  },
  ollama: {
    async send(conn, system, history, tools, ctx, signal, onText) {
      const { url, model } = conn
      const messages = [{ role: 'system', content: system }]
      for (const m of history) {
        if (m.role === 'assistant') messages.push({ role: 'assistant', content: m.parts.filter(p => p.type === 'text').map(p => p.text).join('\n'), tool_calls: m.parts.filter(p => p.type === 'tool_call').map(p => ({ function: { name: p.name, arguments: p.input || {} } })) })
        else {
          const imgs = []
          for (const p of m.parts.filter(p => p.type === 'tool_result')) { messages.push({ role: 'tool', content: JSON.stringify(p.result) }); imgs.push(...(p.images || [])) }
          const text = m.parts.filter(p => p.type === 'text').map(p => p.text).join('\n')
          const all = [...m.parts.filter(p => p.type === 'image').map(p => p.url), ...imgs]
          if (text || all.length) messages.push({ role: 'user', content: text || 'The rendered image(s) from the tool above.', images: all.map(u => dataOf(u).data) })
        }
      }
      const base = (url || 'http://localhost:11434').replace(/\/+$/, '')
      const body = JSON.stringify({ model: model || MODELS.ollama?.[0], messages, stream: true, tools: tools.map(t => ({ type: 'function', function: { name: t.name, description: t.description, parameters: t.schema } })) })
      let r
      try {
        // The room's Ollama is asked by the projector (no browser-origin setting needed on it).
        r = conn.room ? await ctx.projector.assistantChat(body, { signal }) : await fetch(base + '/api/chat', { method: 'POST', headers: { 'Content-Type': 'application/json' }, signal, body })
      } catch (e) {
        if (e.name === 'AbortError') throw e
        throw new Error(`Ollama at ${base} refused the browser: start it with OLLAMA_ORIGINS=* (and OLLAMA_HOST=0.0.0.0 if it runs on another PC)`)
      }
      if (!r.ok) throw await failed(r, 'Ollama')
      let text = ''
      const calls = []
      for await (const j of events(r, true)) {
        if (j.error) throw new Error('Ollama: ' + j.error)
        if (j.message?.content) { text += j.message.content; onText(text) }
        for (const c of j.message?.tool_calls || []) calls.push({ type: 'tool_call', id: 'o' + calls.length + Date.now(), name: c.function.name, input: typeof c.function.arguments === 'string' ? safeJson(c.function.arguments) : c.function.arguments })
      }
      return [...(text ? [{ type: 'text', text }] : []), ...calls]
    },
  },
}

const textOf = parts => parts.filter(p => p && p.type === 'text').map(p => p.text).join('\n')
function safeJson(s) { try { return JSON.parse(s || '{}') } catch (e) { return {} } }
/** Gemini's schema dialect: no additionalProperties, typed enums. */
function geminiSchema(s) {
  if (!s || typeof s !== 'object') return s
  const o = {}
  for (const [k, v] of Object.entries(s)) {
    if (k === 'additionalProperties') continue
    if (k === 'properties') o.properties = Object.fromEntries(Object.entries(v).map(([pk, pv]) => [pk, geminiSchema(Object.keys(pv).length ? pv : { type: 'string' })]))
    else if (k === 'items') o.items = geminiSchema(v)
    else o[k] = v
  }
  if (o.type === 'object' && o.properties && !Object.keys(o.properties).length) delete o.properties
  return o
}

// ---- The loop ------------------------------------------------------------------------------------

/** The tools that change the mood: after a step that used one, the model is shown the result without asking. */
const CHANGES = new Set(['write_mood', 'write_file', 'edit_file', 'delete_file', 'set_knobs', 'add_asset'])

/**
 * What the mood is like now, after a step that changed it (plan studio-inputs v1, E; owner
 * 2026-12-06: "We need to be way more efficient of getting a very good result"): it compiles or not;
 * how it looks on the walls (the contact sheet, its numbers and advice); what the projector
 * measured. The model had to ask for each of these in a step of its own (write, write, write,
 * render, check: five requests before it knew anything; thirteen to sixteen for a mood), and
 * sometimes did not ask at all. Now every change is answered with all of it.
 */
export async function moodReport(ws) {
  const r = await ws.compile()
  if (!r.ok) return { ok: false, errors: errorsOf(r) }
  const times = [5, 60, 600]
  const s = await ws.sheet({ times, walls: ws.walls, w: 384, numbers: true })
  const out = { ok: true, look: { note: `one contact sheet: rows ${times.map(t => `t=${t}s`).join(', ')}; columns walls 1..${ws.walls} side by side`, numbers: s.numbers, advice: s.advice }, image: s.url }
  if (ws.projector) {
    try {
      const c = await (ws.projectorCheck ? ws.projectorCheck() : ws.projector.check(ws.files, true))
      const b = c?.bench
      out.projector = b ? projectorSays(b) : { error: c?.error || 'no answer' }
    } catch (e) { out.projector = { error: e.message || String(e) } }
  }
  return out
}

/**
 * The projector's measurement as the model is told it: the figures, and in one line whether there is
 * anything to do. Without that line "lower" read as a fault: a mood that played at 20 fps with its
 * background at 35 % was reworked for twelve more steps to reach "ok" (seen 2026-12-06, 183 s).
 */
export function projectorSays(b) {
  const first = b.tries?.[0]
  const budget = Math.round(1000 / Math.max(b.fps || 20, 20) * 0.7)
  const over = first ? Math.round(first.mean_ms - budget) : null
  // The next size up, tried and not kept: what a sharper background would have to cost.
  const larger = b.verdict === 'ok' && b.scale < 0.99 ? (b.tries || []).filter(t => t.scale > b.scale + 0.01).sort((x, y) => x.scale - y.scale)[0] : null
  const says = b.verdict === 'refuse' ? `REFUSED: it cannot be installed. ${b.why}`
    : b.slow ? `TOO SLOW: it would play at ${b.fps} fps. ${b.why}`
    : b.poor ? `SOFT: it plays at ${b.fps} fps only with the background at ${Math.round(b.scale * 100)} %. ${b.why}`
    : b.verdict === 'ok' ? `GOOD: it plays at ${b.fps} fps with the background ${b.scale >= 0.99 ? 'at full size, as sharp as it gets' : b.scale > 0.51 ? `at ${Math.round(b.scale * 100)} %, sharp` : `at ${Math.round(b.scale * 100)} %`}. Nothing to do about speed.${larger ? ` (A lighter background would be drawn larger and sharper: at ${Math.round(larger.scale * 100)} % a frame took ${Math.round(larger.mean_ms)} ms and may take ${budget}. Only worth it when the picture has fine detail in bg.glsl; sharp things belong in sprites.)` : ''}`
    : `GOOD ENOUGH: it plays at ${b.fps} fps with the background at ${Math.round(b.scale * 100)} %, a little soft. Do not spend a step on speed.`
  return { says, verdict: b.verdict, fps: b.fps, background_scale: b.scale, ms_per_frame: b.mean_ms, slow: !!b.slow, poor: !!b.poor,
    ...(first && over > 0 && (b.slow || b.poor || b.verdict === 'refuse') ? { to_cut_ms: over, note: `at full quality a frame takes ${Math.round(first.mean_ms)} ms and may take ${budget}: cut about ${over} ms (Performance has what each thing costs)` } : {}) }
}

/**
 * The example a new mood starts from, by the words of what was asked: a pack that compiles, plays
 * at 20 fps and shows the idioms (the room's coordinates, knobs with values, the look), so the first
 * version is built on something that works instead of from the rules alone. Fireflies when no word
 * says otherwise: a background, sprites and knobs, what most moods are.
 */
export function starterFor(prompt) {
  const t = ' ' + String(prompt || '').toLowerCase() + ' '
  let best = 'firefly-meadow', score = 0
  for (const [id, words] of Object.entries(STARTERS)) {
    const n = words.filter(w => t.includes(w)).length
    if (n > score) { best = id; score = n }
  }
  return best
}
const STARTERS = {
  'firefly-meadow': ['firefl', 'meadow', 'grass', 'summer', 'lantern', 'ember', 'spark', 'campfire', 'fire', 'candle', 'glow', 'snow', 'flake', 'petal', 'leaf', 'leaves', 'dust', 'pollen', 'fairy', 'magic'],
  'northern-lights': ['aurora', 'northern', 'polar', 'arctic', 'curtain', 'ribbon', 'sky', 'sunset', 'sunrise', 'dawn', 'dusk', 'cloud', 'mist', 'fog', 'nebula glow'],
  'deep-sea': ['sea', 'ocean', 'underwater', 'jellyfish', 'fish', 'whale', 'reef', 'coral', 'aquarium', 'water', 'lake', 'pond', 'creature', 'bird', 'butterfl'],
  starfield: ['star', 'space', 'galaxy', 'nebula', 'cosmos', 'universe', 'planet', 'comet', 'night sky', 'milky'],
  'rainy-window': ['rain', 'window', 'drop', 'storm', 'city', 'bokeh', 'street', 'neon', 'traffic', 'glass', 'wet', 'lens', 'refract', 'bubble', 'dew', 'frost'],
  'ink-garden': ['ink', 'paint', 'smoke', 'trail', 'fluid', 'feedback', 'watercolo', 'marbl'],
}

/**
 * How the room's assistant is asked: the model the home chose for this provider, else the
 * provider's usual one as the projector names it (each provider keeps its own model).
 */
const roomConn = r => ({ room: true, model: r.model || r.model_default || undefined })

const STOPPED = '(Stopped by the user here. Files already changed above stay changed.)'
const isAbort = (e, signal) => signal?.aborted || e?.name === 'AbortError'

/**
 * One user turn: runs the model and its tools until it answers in words (or MAX_STEPS).
 * ui: {step(kind, info), done(text)}; kinds: 'thinking', 'delta' {text so far}, 'say' {text},
 * 'tool', 'result', 'stopped', 'wait' {seconds}, 'paused' {steps}. Returns the new history, also when the user stops: the history
 * then keeps every finished step, the words written so far, and a note that it was stopped, so
 * the model knows next turn what it already did. On an error the thrown Error carries .history.
 */
export async function runTurn({ brain, keys, history, userParts, ctx, ui, contract, signal, toolDefs }) {
  // 'room': the room's assistant, in its provider's format, through the projector.
  const r = brain === 'room' ? roomBrain() : null
  if (brain === 'room' && !r) throw new Error('the room has no assistant yet: choose one in Settings › Connections')
  const adapter = ADAPTERS[r ? r.provider : brain]
  if (!adapter) throw new Error('connect an AI brain first')
  const conn = r ? roomConn(r) : keys[brain] || {}
  // What the room's assistant can do, found out once for the home (one small question): without tools
  // it cannot build anything; without eyes it works from the renders' numbers and gets no pictures.
  const can = r ? await roomCan(ctx.projector, signal).catch(e => { if (isAbort(e, signal)) throw e; return null }) : null
  if (can && !can.tools) throw new Error(`${r.name}${r.model ? ' (' + r.model + ')' : ''} did not call a tool when asked, so it cannot build moods. Choose another model or assistant in Settings › Connections.`)
  const blind = can?.sees === false
  if (blind) userParts = userParts.map(p => (p.type === 'image' ? { type: 'text', text: '(a reference picture was attached; this assistant cannot see pictures)' } : p))
  const { tools, missing } = await studioTools(keys, toolDefs)
  const byName = Object.fromEntries(tools.map(t => [t.name, t]))
  const limitKey = (r ? r.provider : brain) + '|' + (conn.model || '')
  const about = { missing, walls: ctx.ws.walls, panel: ctx.ws.panel, lang: ctx.ws.lang, blind }
  const wire = t => ({ type: 'function', function: { name: t.name, description: t.description, parameters: t.schema } })
  const sized = (system, tools) => ({ system, tools, fixed: system.length + JSON.stringify(tools.map(wire)).length })
  if (outs.has(limitKey)) conn.maxOut = outs.get(limitKey)
  const made = new Map()
  // The rules as this provider gets them: whole or short ([small]), and for one that limits its replies, saying so.
  const rules = small => {
    const k = `${small}|${conn.maxOut || 0}`
    if (!made.has(k)) made.set(k, sized(systemPrompt(contract, { ...about, small, maxOut: conn.maxOut || 0 }), small ? tools.filter(t => SMALL_TOOLS.has(t.name)) : conn.maxOut ? tools.filter(t => t.name !== 'write_mood') : tools))
    return made.get(k)
  }
  /**
   * What every request carries whatever the chat: the rules and the tools. A provider that said it
   * takes fewer tokens than twice that (seen: 7000 a minute, and the rules and tools alone are about
   * 5300) is given the short rules and the ten tools a mood is made with, so the chat has room.
   */
  const carried = () => { const lim = limits.get(limitKey); return rules(!!lim && rules(false).fixed / 3 > lim * 0.5) }
  // A new mood (nothing written, nothing said yet) starts from the example closest to what was asked.
  if (!history.length && ctx.ws.empty && ctx.ws.example && !userParts.some(p => p.starter)) {
    const id = starterFor(userParts.filter(p => p.type === 'text').map(p => p.text).join(' '))
    const ex = await ctx.ws.example(id).catch(() => null)
    const files = ex && Object.fromEntries(Object.entries(ex.files).filter(([, v]) => typeof v === 'string'))
    if (files && Object.keys(files).length) userParts = [...userParts, { type: 'text', starter: true, text: `(From the Studio, not the user: a mood that works here, to build on: the example "${id}". It compiles, fits the projector and was tuned by eye on a wall, so change it as far as the request needs and no further: where it already draws what was asked, keep its code and adapt colours, pace, knobs and words; where it does not, replace that part. Always a new id and name. Its files:\n${Object.entries(files).map(([n, v]) => `--- ${n}\n${v.trim()}`).join('\n')}\n--- end of the example)` }]
  }
  // A turn after a stop may follow a user-role message (tool results): merge, roles must alternate.
  const h = [...history]
  if (h.length && h[h.length - 1].role === 'user') h[h.length - 1] = { role: 'user', parts: [...h[h.length - 1].parts, ...userParts] }
  else h.push({ role: 'user', parts: userParts })

  // How short the chat is sent (fitHistory).
  let level = 0
  let partial = ''          // words streamed in the step being written
  let pending = null        // tool calls of the last assistant message, with results so far
  const stop = () => {
    if (pending) {          // every tool call needs a result, or the next request is rejected
      for (const c of pending.calls) if (!pending.results.some(r => r.id === c.id)) pending.results.push({ type: 'tool_result', id: c.id, name: c.name, result: { error: 'stopped by the user before this ran' }, images: [], error: true })
      h.push({ role: 'user', parts: pending.results })
    }
    h.push({ role: 'assistant', parts: [{ type: 'text', text: (partial ? partial + '\n' : '') + STOPPED }] })
    ui.step('stopped', { text: partial })
    return h
  }

  try {
    for (let step = 0; step < MAX_STEPS; step++) {
      if (signal?.aborted) return stop()
      ui.step('thinking', { step })
      partial = ''
      let parts, slips = 0
      for (let smaller = 0; ; smaller++) {
        const req = carried()
        const fit = fitHistory(h, req.fixed, limits.get(limitKey), level)
        level = Math.max(level, fit.level) // a chat once shortened stays so: the model was told what it no longer has
        try {
          parts = await adapter.send(conn, req.system, fit.history, req.tools, { ...ctx, onLimit: n => limits.set(limitKey, n), onOutput: n => outs.set(limitKey, n), onWait: (ms, why) => ui.step('wait', { seconds: Math.ceil(ms / 1000), who: r?.name || BRAINS.find(b => b.id === brain)?.name, limit: why?.limit, busy: why?.status !== 429 }) }, signal, t => { partial = t; ui.step('delta', { text: t }) })
          break
        } catch (e) {
          if (isAbort(e, signal)) throw e
          // The provider lets a reply be only so long, and the one asked for was longer: ask for shorter ones
          // (waiting cannot help), and tell the model to write a file at a time.
          if (e.outLimit && outs.get(limitKey) !== e.outLimit) { outs.set(limitKey, e.outLimit); conn.maxOut = e.outLimit; ui.step('thinking', { step }); continue }
          // The provider refused the model's own tool call (a parameter missing): the model is told, and asks again.
          if (e.badCall && slips < 2) {
            slips++
            const note = { type: 'text', text: `(The service refused your last tool call and nothing was done: ${e.message.slice(0, 300)}. Make the call again with every required parameter, as the tool's description gives them.)` }
            if (h[h.length - 1].role === 'user') h[h.length - 1] = { role: 'user', parts: [...h[h.length - 1].parts, note] }
            else h.push({ role: 'user', parts: [note] })
            ui.step('thinking', { step })
            continue
          }
          // Too large for this provider: it says what it takes, so the request is made to fit that and sent
          // again: shorter rules and fewer tools if its room is that small, and a shorter chat.
          if (!e.tooBig || smaller >= 2) throw e
          if (e.limit) limits.set(limitKey, e.limit)
          if (carried() === req && fit.level >= MAX_LEVEL) throw e // nothing left to shorten
          level = Math.min(MAX_LEVEL, fit.level + 1)
        }
      }
      partial = ''
      h.push({ role: 'assistant', parts })
      const said = textOf(parts)
      if (said.trim()) ui.step('say', { text: said })
      const calls = parts.filter(p => p.type === 'tool_call')
      if (!calls.length) { ui.done(said); return h }
      pending = { calls, results: [] }
      for (const c of calls) {
        if (signal?.aborted) return stop()
        const t = byName[c.name]
        ui.step('tool', { name: c.name, input: c.input })
        let result, images = [], error = false
        try {
          if (!t) throw new Error(`unknown tool ${c.name}`)
          result = await t.run(c.input || {}, ctx)
          if (result && typeof result.image === 'string') { images = [result.image]; result = { ...result, image: blind ? '(not sent: you cannot see pictures; use "numbers" and "advice")' : '(image attached)' } }
        } catch (e) {
          if (isAbort(e, signal)) return stop()
          result = { error: e.message || String(e) }; error = true
        }
        // The person always sees the picture; a model without eyes is not sent it.
        ui.step('result', { name: c.name, result, images, error })
        pending.results.push({ type: 'tool_result', id: c.id, name: c.name, result, images: blind ? [] : images, error })
      }
      // The step changed the mood: its last change is answered with what the mood is like now.
      const last = pending.results.map((r, i) => (CHANGES.has(r.name) && !r.error ? i : -1)).filter(i => i >= 0).pop()
      if (last != null && !signal?.aborted) {
        ui.step('tool', { name: 'report', input: {} })
        let rep
        try { rep = await moodReport(ctx.ws) } catch (e) { if (isAbort(e, signal)) return stop(); rep = { ok: false, report_error: e.message || String(e) } }
        const picture = typeof rep.image === 'string' ? rep.image : null
        if (picture) rep = { ...rep, image: blind ? '(not sent: you cannot see pictures; use "numbers" and "advice")' : '(image attached)' }
        ui.step('result', { name: 'report', result: { ...rep, bench: rep.projector && !rep.projector.error ? { verdict: rep.projector.verdict, fps: rep.projector.fps, mean_ms: rep.projector.ms_per_frame } : undefined }, images: picture ? [picture] : [], error: false })
        const r0 = pending.results[last]
        pending.results[last] = { ...r0, result: { ...r0.result, now: rep }, images: blind || !picture ? r0.images : [picture] }
      }
      h.push({ role: 'user', parts: pending.results })
      pending = null
      ctx.ws.snapshot?.(`AI: ${calls.map(c => c.name).join(', ')}`)
    }
    // Said in the chat: a turn that ends on a tool step, with no word, reads as a hang
    // (seen on p1, 2026-12-05: a session stopped here after its 24th step and showed nothing).
    ui.step('paused', { steps: MAX_STEPS })
    ui.done('(stopped after many steps; say "continue" to go on)')
    return h
  } catch (e) {
    if (isAbort(e, signal)) return stop()
    // Keep what was done: finished steps plus a note, so "try again" knows where it was.
    if (pending) {
      for (const c of pending.calls) if (!pending.results.some(r => r.id === c.id)) pending.results.push({ type: 'tool_result', id: c.id, name: c.name, result: { error: 'not run: the turn failed' }, images: [], error: true })
      h.push({ role: 'user', parts: pending.results })
    }
    h.push({ role: 'assistant', parts: [{ type: 'text', text: (partial ? partial + '\n' : '') + `(This turn failed: ${e.message}. Files already changed above stay changed.)` }] })
    e.history = h
    throw e
  }
}

// ---- What the room's assistant can do --------------------------------------------------------------

/** A small picture of one flat colour, as a data URL. */
function swatch(css) {
  // 64 pixels a side: Groq refuses a picture under 32 ("Image must have at least 32 pixels in each
  // dimension"), and the refusal read as "cannot see" (seen 2026-12-05 with its qwen3.8-27b, which sees).
  const c = Object.assign(document.createElement('canvas'), { width: 64, height: 64 })
  const g = c.getContext('2d')
  g.fillStyle = css; g.fillRect(0, 0, 64, 64)
  return c.toDataURL('image/png')
}

const PROBE_TOOL = { name: 'report_colour', description: 'Report the colour you were asked about.', schema: { type: 'object', properties: { colour: { type: 'string', enum: ['red', 'green', 'blue', 'yellow'] } }, required: ['colour'] } }
const PROBE_SYSTEM = 'You are being checked. Answer only by calling the tool report_colour. Do not write anything else.'

/**
 * Asks the room's assistant one small question through the very path a real chat takes: "call the
 * tool with the colour of this picture" (it is blue). {tools: it called the tool, sees: it said blue}.
 * A provider that refuses pictures outright is asked again without one (sees = false).
 */
export async function probeBrain(projector, r, signal) {
  const adapter = ADAPTERS[r.provider]
  if (!adapter) throw new Error('no adapter for ' + r.provider)
  const conn = roomConn(r), ctx = { projector, keys: {} }
  const ask = parts => adapter.send(conn, PROBE_SYSTEM, [{ role: 'user', parts }], [PROBE_TOOL], ctx, signal, () => {})
  const called = parts => parts.find(p => p.type === 'tool_call' && p.name === 'report_colour')
  let out
  try {
    out = await ask([{ type: 'text', text: 'Call report_colour with the colour of this picture.' }, { type: 'image', url: swatch('#0000ff') }])
  } catch (e) {
    if (isAbort(e, signal)) throw e
    // It may have refused the picture, not the tool: ask without one.
    out = await ask([{ type: 'text', text: 'Call report_colour with colour "green".' }])
    return { tools: !!called(out), sees: false }
  }
  const c = called(out)
  if (c) return { tools: true, sees: String(c.input?.colour || '').toLowerCase() === 'blue' }
  // No call with a picture: perhaps the picture is what stopped it.
  const again = await ask([{ type: 'text', text: 'Call report_colour with colour "green".' }]).catch(e => { if (isAbort(e, signal)) throw e; return [] })
  return { tools: !!called(again), sees: called(again) ? false : null }
}

/**
 * What the room's assistant can do: the home's kept answer, or found out now and kept for every
 * phone and computer of the home (the room setting `assistant_can`, about this provider and model).
 */
export async function roomCan(projector, signal, again = false) {
  let r = roomBrain()
  if (!r) return null
  if (r.can && !again) return r.can
  const can = await probeBrain(projector, r, signal)
  await projector.json('/api/settings', { method: 'POST', body: { assistant_can: [r.provider, r.model || r.model_default || '', can.tools ? 1 : 0, can.sees === true ? 1 : can.sees === false ? 0 : '?'].join('|') } }).catch(() => {})
  r = await loadRoom(projector)
  return r?.can || can
}

/**
 * The chat as it is sent: the same steps, with what is no longer needed made short (plan
 * studio-inputs v1, R). Every request carries the whole chat again, so a session's cost grew with
 * every step: each version of each file ever written, every example read, every render's numbers
 * (seen on p1, 2026-12-05: a request of 5852 tokens at the first step was 7038 at the fourth, over
 * all a provider with 7000 a minute takes). Shortened, never removed: a call keeps its answer, so
 * the chat stays one a provider accepts. The history kept by the Studio is not touched.
 *
 *  - a file written whole again later: the older text (read_file shows it as it is now);
 *  - an example, an installed mood's file, a file read, a list: after [fresh] further steps;
 *  - a render's or a check's answer: all but the last two of each.
 */
export function compactHistory(h, { level = 0 } = {}) {
  const fresh = level > 0 ? 1 : 2, kept = level > 0 ? 1 : 2
  const lastWrite = {}, turnOf = new Map(), seen = { render_mood: [], check_mood: [] }, reports = []
  let turn = 0, lastMood = -1
  h.forEach((m, mi) => {
    if (m.role === 'assistant') turn++
    for (const p of m.parts) {
      if (p.type === 'tool_result' && p.result?.now) reports.push(p.id)
      if (p.type !== 'tool_call') continue
      turnOf.set(p.id, turn)
      if (p.name === 'write_mood') lastMood = mi
      if (p.name === 'write_file' && p.input?.name) lastWrite[p.input.name] = mi
      if (seen[p.name]) seen[p.name].push(p.id)
    }
  })
  const old = new Set([...seen.render_mood.slice(0, -kept), ...seen.check_mood.slice(0, -kept)])
  const oldReports = new Set(reports.slice(0, -kept))
  const BULKY = new Set(['read_example', 'get_mood_file', 'read_file', 'list_examples', 'list_moods', 'list_files'])
  const age = id => turn - (turnOf.get(id) ?? turn)
  // Said so that it cannot be read as the file's own text (seen 2026-12-05: a model took a short note in
  // the place of a file it had written for what the file now held, "corrupted in transit", and wrote it again).
  const left = what => `[LEFT OUT OF THIS CHAT BY THE STUDIO TO SAVE ROOM: ${what}]`
  const cut = t => left(`${t.length} characters; the change was made`)
  return h.map((m, mi) => ({
    role: m.role,
    parts: m.parts.map(p => {
      // The example a new mood started from: two steps later the mood is the model's own.
      if (p.type === 'text' && p.starter && turn >= fresh) return { type: 'text', text: left('the example this mood started from') }
      if (p.type === 'tool_call' && p.name === 'write_mood' && p.input?.files && typeof p.input.files === 'object' && (level > 1 && age(p.id) >= 1 || Object.keys(p.input.files).every(n => lastWrite[n] > mi || lastMood > mi)))
        return { ...p, input: { files: Object.fromEntries(Object.entries(p.input.files).map(([n, t]) => [n, left(`${String(t).length} characters of ${n}; the file was saved whole, and read_file shows it as it is now`)])) } }
      if (p.type === 'tool_call' && p.name === 'write_file' && typeof p.input?.text === 'string') {
        if (lastWrite[p.input.name] > mi || lastMood > mi) return { ...p, input: { ...p.input, text: left(`${p.input.text.length} characters, an older version of ${p.input.name}, written again since`) } }
        // A provider with little room (level 2): the files are not carried in the chat at all.
        if (level > 1 && age(p.id) >= 1) return { ...p, input: { ...p.input, text: left(`${p.input.text.length} characters of ${p.input.name}; the file was saved whole, and read_file shows it as it is now`) } }
      }
      if (p.type === 'tool_call' && p.name === 'edit_file' && level > 0 && age(p.id) >= (level > 1 ? 1 : 2) && typeof p.input?.find === 'string')
        return { ...p, input: { ...p.input, find: cut(p.input.find), replace: cut(String(p.input.replace ?? '')) } }
      if (p.type !== 'tool_result' || p.error) return p
      // What the mood was like after an older step: the later reports show it as it is now.
      if (oldReports.has(p.id)) {
        const n = p.result.now
        p = { ...p, images: [], result: { ...p.result, now: { earlier: true, ok: n.ok, ...(n.projector ? { projector: { verdict: n.projector.verdict, fps: n.projector.fps, ms_per_frame: n.projector.ms_per_frame } } : {}) } } }
      }
      // Least room: the errors of a file as it was before the last step are not carried either.
      if (level > 1 && (p.name === 'write_file' || p.name === 'edit_file') && age(p.id) >= 1 && p.result?.errors?.length)
        return { ...p, result: { ok: false, note: `${p.result.errors.length} error(s) in a version written before the last step` } }
      if (BULKY.has(p.name) && age(p.id) >= fresh) return { ...p, result: { note: 'shown earlier in this chat; call it again if you need it' } }
      if (old.has(p.id)) {
        const b = p.result?.bench
        return { ...p, images: [], result: b ? { earlier: true, bench: { verdict: b.verdict, fps: b.fps, scale: b.scale, mean_ms: b.mean_ms } } : { note: 'an earlier render; the later ones show the mood as it is now' } }
      }
      return p
    }),
  }))
}

/** About how many tokens a request is: its text at three characters a token (shader code and JSON), a picture at 1600. */
export function requestTokens(fixedChars, history) {
  let chars = fixedChars, pictures = 0
  for (const m of history) for (const p of m.parts) {
    if (p.type === 'image') { pictures++; continue }
    pictures += p.images?.length || 0
    chars += JSON.stringify(p.type === 'tool_result' ? p.result ?? '' : p.type === 'tool_call' ? p.input ?? '' : p.text ?? '').length + 30
  }
  return Math.round(chars / 3 + pictures * 1600)
}

/**
 * The chat as it is sent to a provider that takes [limit] tokens (null: no limit known): the
 * least shortening that fits, starting at [from]. Level 0 is what every provider gets; 1 keeps
 * one render and one check and the last two steps' edits; 2 carries no file's text at all (the
 * model reads the one it works on); 3 no picture either (one costs about 1600 tokens: a render's
 * numbers and advice say the same in words). A provider that said "Limit 7000" is given requests under it
 * instead of the error it answered a larger one with.
 */
export function fitHistory(h, fixedChars, limit, from = 0) {
  const at = level => trimImages(compactHistory(h, { level: Math.min(2, level) }), level > 2 ? 0 : 1)
  let level = Math.min(MAX_LEVEL, from), out = at(level)
  while (limit && level < MAX_LEVEL && requestTokens(fixedChars, out) > limit * 0.9) out = at(++level)
  return { history: out, level, tokens: requestTokens(fixedChars, out) }
}
/** The shortest a chat is sent: no file's text, and (3) no picture either: its numbers and advice are in words. */
const MAX_LEVEL = 3

/** What each provider and model said it takes, and how long it lets a reply be, for as long as this page is open. */
const limits = new Map(), outs = new Map()

/** Only the last image stays in the chat as sent (a picture costs 1500 to 2000 tokens at every step); older ones become a note. */
function trimImages(h, keep = 1) {
  const gone = keep > 0 ? '(older render, dropped)' : '(not sent: this assistant has little room for pictures; its "numbers" and "advice" say what the picture shows)'
  const out = []
  for (let i = h.length - 1; i >= 0; i--) {
    const m = h[i]
    out.unshift({
      role: m.role,
      parts: m.parts.map(p => {
        if (p.type === 'tool_result' && p.images?.length) { if (keep > 0) { keep -= p.images.length; return p } return { ...p, images: [], result: { ...p.result, image: gone } } }
        if (p.type === 'image') { if (keep > 0) { keep--; return p } return { type: 'text', text: '(an earlier image)' } }
        return p
      }),
    })
  }
  return out
}

export { BRAINS, ADAPTERS }
