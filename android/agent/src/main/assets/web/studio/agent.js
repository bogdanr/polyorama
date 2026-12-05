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

const errorsOf = r => r.issues.filter(i => i.level === 'error')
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
  write_file: async (a, { ws }) => {
    if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,63}\.(json|glsl|md|txt)$/.test(a.name || '')) throw new Error('write_file is for text files (mood.json, bg.glsl, sprites.glsl, raw.glsl); use add_asset for images and sound')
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

export function systemPrompt(contract, { missing = [], walls = 3, panel = '1280x720', lang = 'en', blind = false } = {}) {
  return `You are the Polyorama Studio agent. You design immersive "moods" for a room lit by 1-6 low-end projectors (Mali-G31 GPU), working with a non-programmer who describes what they want.

How you work:
1. Understand the feeling the user wants (place, time, colour, motion, sound). If they gave a short prompt, decide boldly yourself; ask at most one question, only when it really matters.
2. Write mood.json first, then bg.glsl and/or sprites.glsl (raw.glsl only for feedback effects). write_file compiles at once: fix every error before moving on.
3. ALWAYS call render_mood ${blind ? 'and read its "numbers" and "advice" before you say you are done (you cannot see pictures: the numbers are your eyes: light = mean brightness 0..1, black / blown_out = share of the picture, colours, each wall\'s light, how much it moves in 1 s and over time). Act on every line of advice.' : 'and look at the image before you say you are done; its "numbers" and "advice" say the same in figures: act on every line of advice.'} Judge it like an art director: dark room, small bright accents, slow organic motion, variety, things crossing between walls, no banding, nothing blown out. Iterate (edit_file) until it is genuinely beautiful. Two or three render rounds is normal.
4. Give the mood 2-5 meaningful settings (they become knobs, remote options and Home Assistant options): counts, speed, weather, time of night...
5. If a projector is connected, call check_mood once the look is right. If its bench says "slow": true, "poor": true or verdict "refuse", the mood is too heavy for the room: simplify the shader (fewer loop steps, fewer fbm calls, the noise texture instead of computed noise, no soft shadows or reflections, detail moved into sprites) and check again until it plays at 20 fps or more with a sharp background. Say plainly if that cannot be reached without losing the look.
6. Finish with 1-3 short sentences in plain words about what you made and which knobs to try. Never paste code in the chat; the user sees the result on the stage.

Use asset tools when they add real value (a sound loop makes a mood; a model or texture for a recognisable creature or surface). Credit is recorded automatically.${missing.length ? `\nNot connected (suggest connecting one when it would clearly help, in one short line): ${missing.join('; ')}.` : ''}

The stage shows ${walls} wall(s); the selected projector panel is ${panel}. Reply in the user's language (${lang === 'ro' ? 'Romanian' : 'their language'}).

=== The mood contract ===
${contract}`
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
    const said = retryAfterMs(r.headers.get('retry-after'), await r.clone().text().catch(() => ''))
    // Asked to wait for minutes: say so instead of hanging.
    if (said != null && said > MAX_WAIT_MS) return r
    const wait = said ?? Math.min(MAX_WAIT_MS, 4000 * 2 ** attempt)
    ctx.onWait?.(wait)
    await pause(wait + 400, opts.signal)
  }
}
const MAX_WAITS = 6, MAX_WAIT_MS = 75_000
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
  return new Error(`${what}: ${r.status} ${said}${tooBig ? '\n\nThis is more than this assistant takes in one request. The Studio sends the mood\'s rules, its tools and the files so far, so it needs a model with room for them: choose another model or assistant in Settings › Connections.' : ''}`)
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
      const body = JSON.stringify({ model: model || MODELS[via]?.[0] || 'fono', stream: true, messages, tools: tools.map(t => ({ type: 'function', function: { name: t.name, description: t.description, parameters: t.schema } })) })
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
        if (e.error) throw new Error(`${name}: ${e.error.message || JSON.stringify(e.error)}`)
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
  const system = systemPrompt(contract, { missing, walls: ctx.ws.walls, panel: ctx.ws.panel, lang: ctx.ws.lang, blind })
  // A turn after a stop may follow a user-role message (tool results): merge, roles must alternate.
  const h = [...history]
  if (h.length && h[h.length - 1].role === 'user') h[h.length - 1] = { role: 'user', parts: [...h[h.length - 1].parts, ...userParts] }
  else h.push({ role: 'user', parts: userParts })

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
      const parts = await adapter.send(conn, system, trimImages(h), tools, { ...ctx, onWait: ms => ui.step('wait', { seconds: Math.ceil(ms / 1000) }) }, signal, t => { partial = t; ui.step('delta', { text: t }) })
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
  await projector.json('/api/settings', { method: 'POST', body: { assistant_can: [r.provider, r.model || '', can.tools ? 1 : 0, can.sees === true ? 1 : can.sees === false ? 0 : '?'].join('|') } }).catch(() => {})
  r = await loadRoom(projector)
  return r?.can || can
}

/** Only the last 2 images stay in the history (tokens); older ones become a note. */
function trimImages(h) {
  let keep = 2
  const out = []
  for (let i = h.length - 1; i >= 0; i--) {
    const m = h[i]
    out.unshift({
      role: m.role,
      parts: m.parts.map(p => {
        if (p.type === 'tool_result' && p.images?.length) { if (keep > 0) { keep -= p.images.length; return p } return { ...p, images: [], result: { ...p.result, image: '(older render, dropped)' } } }
        if (p.type === 'image') { if (keep > 0) { keep--; return p } return { type: 'text', text: '(an earlier image)' } }
        return p
      }),
    })
  }
  return out
}

export { BRAINS, ADAPTERS }
