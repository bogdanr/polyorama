// Studio engine tests (headless Chromium, software WebGL2): run by run.py.
// Every example compiles, draws something, flows across walls; the shader assembly and the
// manifest parser agree with the projector's rules; compile errors name the pack's own lines.
import { loadEngine, MoodGL, assemble, lintPack, parseManifest, noiseBytes, place, logIssues, lookCut } from '../../main/assets/web/studio/engine.js'
import { packFromExample, EXAMPLES } from '../../main/assets/web/studio/pack.js'
import { Workspace, sheetNumbers } from '../../main/assets/web/studio/ws.js'
import { runTurn, loadToolDefs, STUDIO_IMPL, retryAfterMs } from '../../main/assets/web/studio/agent.js'
import { loadShapes, SHAPES, BUILTIN } from '../../main/assets/web/studio/library.js'
import { BRAINS, MODELS, licenceOk, reusableOnly, loadRoom, activeBrain, connected } from '../../main/assets/web/studio/services.js'

const lines = []
let passed = 0, failed = 0
const ok = (name, cond, info = '') => { if (cond) passed++; else failed++; lines.push((cond ? 'ok   ' : 'FAIL ') + name + (cond ? '' : '  [' + info + ']')) }

function lit(gl, w, h) {
  const px = new Uint8Array(w * h * 4)
  gl.readPixels(0, 0, w, h, gl.RGBA, gl.UNSIGNED_BYTE, px)
  let n = 0, sum = 0
  for (let i = 0; i < px.length; i += 4) { const s = px[i] + px[i + 1] + px[i + 2]; sum += s; if (s > 24) n++ }
  return { frac: n / (w * h), mean: sum / (w * h * 3) }
}

async function main() {
  await loadEngine('../../main/assets/web/engine/')
  // Noise bytes: same xorshift as MoodEngine.noiseBytes() (first bytes pinned).
  const nb = noiseBytes()
  ok('noise is deterministic', nb.length === 262144 && nb[0] === noiseBytes()[0] && new Set(nb.slice(0, 64)).size > 30)
  // Manifest parity checks.
  ok('manifest: bad id is an error', parseManifest('{"id":"X"}').m === null)
  ok('manifest: unknown grade is a warning', (() => { const r = parseManifest('{"id":"ab","look":{"grade":"zz"}}'); return r.m && r.m.look.grade === 'neutral' && r.issues.some(i => i.level === 'warn') })())
  ok('manifest: engine too new blocks', parseManifest('{"id":"ab","engine":9}').m === null)
  ok('lint: a pack needs a shader', lintPack({ 'mood.json': '{"id":"ab"}' }).issues.some(i => i.level === 'error'))
  ok('log parse maps pack lines', (() => { const r = logIssues("ERROR: 1:3: 'oops' : undeclared identifier", 'bg.glsl')[0]; return r.file === 'bg.glsl' && r.line === 3 })())

  const cv = document.createElement('canvas')
  cv.width = 320; cv.height = 180
  document.body.appendChild(cv)
  const eng = new MoodGL(cv)
  const gl = eng.gl

  // A compile error names the pack's own line.
  const bad = await eng.load({ 'mood.json': '{"id":"bad-one"}', 'bg.glsl': 'vec3 bg(vec2 uv, vec2 p, vec2 w, float t) {\n  float a = 1.0;\n  return vec3(oops);\n}' })
  ok('compile error -> pack line', !bad.ok && bad.issues.some(i => i.file === 'bg.glsl' && i.line === 3), JSON.stringify(bad.issues))

  for (const id of EXAMPLES) {
    const pk = await packFromExample(id, '../../main/assets/web/studio/examples/')
    const r = await eng.load(pk.files)
    ok(`${id}: compiles`, r.ok, JSON.stringify(r.issues.filter(i => i.level === 'error')))
    if (!r.ok) continue
    // One wall, a few moments: something is lit, but it stays a dark-room picture.
    let any = 0, mean = 0
    for (const t of [5, 60, 600]) {
      eng.draw({ t, seed: 7, ...place(0, 1) })
      const L = lit(gl, cv.width, cv.height)
      any = Math.max(any, L.frac); mean = Math.max(mean, L.mean)
    }
    ok(`${id}: draws light`, any > 0.002, any.toFixed(4))
    ok(`${id}: dark room (mean < 140)`, mean < 140, mean.toFixed(1))
    // Three walls side by side: each draws, and the walls differ (a room, not a copy).
    const sums = []
    for (let i = 0; i < 3; i++) {
      eng.draw({ t: 30, seed: 7, ...place(i, 3) })
      const px = new Uint8Array(cv.width * cv.height * 4)
      gl.readPixels(0, 0, cv.width, cv.height, gl.RGBA, gl.UNSIGNED_BYTE, px)
      let h = 0; for (let k = 0; k < px.length; k += 97) h = (h * 31 + px[k]) | 0
      sums.push(h)
    }
    ok(`${id}: walls differ`, new Set(sums).size === 3 || id === 'ink-garden', sums.join(','))
    // The look answers a pixel that ends black at once (look.glsl): the picture is the same to the
    // last bit as when it does all its work for every pixel, at every moment and on every wall.
    // (Not for a raw.glsl pack: it draws from its own last frame, so two draws are never the same.)
    if (!pk.files['raw.glsl']) {
      let diff = 0, skipped = 0, total = 0
      const shot = (t, i, n) => { eng.draw({ t, seed: 7, ...place(i, n) }); const px = new Uint8Array(cv.width * cv.height * 4); gl.readPixels(0, 0, cv.width, cv.height, gl.RGBA, gl.UNSIGNED_BYTE, px); return px }
      for (const [t, i, n] of [[5, 0, 1], [60, 1, 3], [600, 2, 3], [30, 0, 6]]) {
        eng.lookCut = false; const full = shot(t, i, n)
        eng.lookCut = true; const fast = shot(t, i, n)
        for (let k = 0; k < full.length; k++) diff += full[k] !== fast[k]
        for (let k = 0; k < fast.length; k += 4) { total++; if (!fast[k] && !fast[k + 1] && !fast[k + 2]) skipped++ }
      }
      eng.lookCut = true
      ok(`${id}: the look's shortcut for black pixels changes nothing`, diff === 0, `${diff} bytes differ`)
      lines.push(`     ${id}: ${Math.round(skipped / total * 100)} % of the picture is black`)
    }
    // Determinism: the same inputs draw the same picture (what keeps 6 walls in step).
    if (!pk.files['raw.glsl']) {
      const grab = () => { eng.draw({ t: 42.5, seed: 3, ...place(1, 3) }); const px = new Uint8Array(cv.width * cv.height * 4); gl.readPixels(0, 0, cv.width, cv.height, gl.RGBA, gl.UNSIGNED_BYTE, px); return px }
      const a = grab(), b = grab()
      let diff = 0; for (let k = 0; k < a.length; k++) diff += a[k] !== b[k]
      ok(`${id}: deterministic`, diff === 0, diff)
    }
  }
  // The library: every light shape opens as a mood that compiles, lints and draws on 1-6 walls.
  const shapes = await loadShapes('../../main/assets/shapes/')
  ok('library: all light shapes load', shapes.length === SHAPES.length, `${shapes.length}/${SHAPES.length}`)
  for (const s of shapes) {
    const lp = lintPack(s.files)
    const r = await eng.load(s.files)
    ok(`shape ${s.id}: compiles as a mood`, r.ok && !lp.issues.some(i => i.level === 'error'), JSON.stringify([...lp.issues, ...r.issues].filter(i => i.level === 'error')).slice(0, 300))
    if (!r.ok) continue
    let any = 0
    for (const t of [3, 40]) for (const [i, n] of [[0, 1], [2, 6]]) { eng.draw({ t, seed: 7, ...place(i, n) }); any = Math.max(any, lit(gl, cv.width, cv.height).frac) }
    ok(`shape ${s.id}: draws light`, any > 0.002, any.toFixed(4))
  }
  ok('look: the cut is the grade\'s black level over the most it can raise a colour, a little under', Math.abs(lookCut([1, 1, 1], [1, 1, 1], 1, 1, 0.005) - 0.0049) < 1e-9
    && Math.abs(lookCut([1.25, 0.8, 0.55], [1.08, 0.98, 0.85], 1.1, 0.85, 0.005) - 0.005 / (1.1 * 1.25 * 0.85) * 0.98) < 1e-9 && lookCut([1, 1, 1], [1, 1, 1], 1, 0, 0.005) === 0 && lookCut([1, 1, 1], [1, 1, 1], 1, 1, 0) === 0)
  ok('library: built-in scenes listed', BUILTIN.length >= 9 && BUILTIN.every(b => b.id && b.name && b.hint))
  ok('brains: OpenRouter is offered', !!BRAINS.openrouter || (Array.isArray(BRAINS) && BRAINS.some(b => b.id === 'openrouter')))
  ok('assembly starts like MoodShaders', assemble('BG', parseManifest('{"id":"ab","settings":[{"key":"k","options":["a","b"]}]}').m, 'x').startsWith('#version 300 es\nprecision highp float;\nprecision highp int;\n#define POLY_BG\nin vec2 v_uv;\nout vec4 o_frag;\n'))
  eng.dispose()
  await agentLoop()
  await sessionFollow()
  window.__report = { lines, passed, failed }
  window.__done = true
  document.getElementById('out').textContent = lines.join('\n') + `\n${passed} passed, ${failed} failed`
}

/**
 * The built-in agent, end to end against a scripted Anthropic: it writes a broken shader, gets
 * the compile error with its own line number, fixes it with edit_file, renders a contact sheet
 * (an image goes back to the model), then answers in words. No network.
 */
async function agentLoop() {
  const ws = new Workspace()
  ws.engine = await loadEngine('../../main/assets/web/engine/')
  ws.example = id => packFromExample(id, '../../main/assets/web/studio/examples/')
  const stage = document.createElement('canvas')
  stage.width = 320; stage.height = 180
  await ws.attach(new MoodGL(stage)) // what the stage does once it has a canvas
  const seen = []
  const script = [
    [{ type: 'tool_use', id: 't1', name: 'write_file', input: { name: 'mood.json', text: '{"id":"test-glow","engine":1,"name":{"en":"Test glow"}}' } },
     { type: 'tool_use', id: 't2', name: 'write_file', input: { name: 'bg.glsl', text: 'vec3 bg(vec2 uv, vec2 p, vec2 w, float t) {\n  return vec3(0.1, 0.2, glw);\n}' } }],
    [{ type: 'tool_use', id: 't3', name: 'edit_file', input: { name: 'bg.glsl', find: 'glw', replace: '0.3 + 0.2 * sin(t)' } }],
    [{ type: 'tool_use', id: 't4', name: 'render_mood', input: { times: [5, 60], walls: 2 } }],
    [{ type: 'text', text: 'A soft blue glow across both walls.' }],
  ]
  const realFetch = window.fetch
  window.fetch = async (url, init) => {
    if (!String(url).startsWith('https://api.anthropic.com/')) return realFetch(url, init)
    const body = JSON.parse(init.body)
    seen.push(body)
    return new Response(JSON.stringify({ content: script[seen.length - 1] || [{ type: 'text', text: 'done' }], stop_reason: 'end_turn' }), { status: 200, headers: { 'Content-Type': 'application/json' } })
  }
  const steps = []
  let answer = ''
  try {
    const h = await runTurn({
      brain: 'anthropic', keys: { anthropic: { key: 'sk-test' } }, history: [],
      userParts: [{ type: 'text', text: 'a soft blue glow' }],
      ctx: { ws, projector: null, keys: {} }, contract: '(contract)',
      ui: { step: (k, i) => steps.push([k, i]), done: t => { answer = t } },
    })
    ok('agent: answers in words', answer === 'A soft blue glow across both walls.', answer)
    ok('agent: 4 model calls', seen.length === 4, seen.length)
    ok('agent: tools sent to the model', seen[0].tools.some(t => t.name === 'render_mood') && seen[0].system.includes('(contract)'))
    const r1 = seen[1].messages.at(-1).content.find(c => c.tool_use_id === 't2')
    const e1 = JSON.parse(r1.content[0].text)
    ok('agent: compile error reaches the model with the pack line', !e1.ok && e1.errors.some(e => e.file === 'bg.glsl' && e.line === 2), r1.content[0].text.slice(0, 200))
    const fixed = JSON.parse(seen[2].messages.at(-1).content[0].content[0].text)
    ok('agent: edit_file fixes it', fixed.ok === true, JSON.stringify(fixed).slice(0, 200))
    const shot = seen[3].messages.at(-1).content[0].content
    ok('agent: the render goes back as an image', shot.some(c => c.type === 'image' && c.source.data.length > 1000), JSON.stringify(shot).slice(0, 200))
    const num = JSON.parse(shot.find(c => c.type === 'text').text)
    ok('agent: and in numbers: each moment, each wall, its colours, how much it moves', num.numbers?.moments?.length === 2 && num.numbers.moments.every(m => m.walls.length === 2 && m.light > 0.03 && m.light < 0.7)
      && num.numbers.moments.every(m => m.colours.length && m.colours.every(c => /^(green|cyan|blue) \d+%$/.test(c))) && num.numbers.moves_in_1s > 0
      && num.advice.some(a => a.includes('Bright for a dark room')), JSON.stringify(num).slice(0, 600))
    ok('agent: the workspace holds the result', ws.files['bg.glsl'].includes('sin(t)') && ws.result.ok)
    ok('agent: each round that changed files is a version (renders are not)', ws.versions.length === 2, ws.versions.length)
    ok('agent: history ends with the answer', h.at(-1).role === 'assistant')
  } catch (e) {
    ok('agent loop', false, e.stack || e)
  } finally {
    window.fetch = realFetch
  }

  await pictureNumbers()
  await roomAssistant(ws)

  // ---- tools.json: one definition for the Studio and the projector's MCP server
  try {
    const defs = await loadToolDefs()
    const names = defs.tools.map(t => t.name)
    ok('tools.json: unique names', new Set(names).size === names.length, names.join(','))
    ok('tools.json: every tool has description, on, input_schema', defs.tools.every(t => t.description && Array.isArray(t.on) && t.input_schema?.type === 'object'))
    const studio = defs.tools.filter(t => t.on.includes('studio')).map(t => t.name)
    ok('tools.json: every "studio" tool is implemented in agent.js', studio.every(n => STUDIO_IMPL[n]), studio.filter(n => !STUDIO_IMPL[n]).join(','))
    ok('tools.json: agent.js implements nothing outside tools.json', Object.keys(STUDIO_IMPL).every(n => studio.includes(n)), Object.keys(STUDIO_IMPL).filter(n => !studio.includes(n)).join(','))
  } catch (e) { ok('tools.json', false, e.stack || e) }

  // ---- licence filter
  ok('licence: on by default', reusableOnly({}) === true && reusableOnly({ _prefs: { anyLicence: true } }) === false)
  ok('licence: CC0 / CC-BY / CC-BY-SA pass', ['cc0', 'by', 'by-sa', 'Creative Commons 0', 'Attribution', 'http://creativecommons.org/licenses/by/4.0/'].every(licenceOk))
  ok('licence: NC / ND / standard / editorial are refused', !['by-nc', 'by-nd', 'by-nc-sa', 'by-nc-nd', 'st', 'ed', 'Attribution NonCommercial', 'http://creativecommons.org/licenses/by-nc/4.0/', ''].some(licenceOk))
  ok('brains: Groq is offered, asking for qwen/qwen3.8-27b unless told otherwise', BRAINS.some(b => b.id === 'groq' && b.fields.some(f => f.secret)) && MODELS.groq[0] === 'qwen/qwen3.8-27b', JSON.stringify(MODELS.groq))
  ok('models: requested defaults', MODELS.anthropic[0] === 'claude-sonnet-5-5' && MODELS.gemini[0] === 'gemini-flash-latest' && MODELS.openrouter[0] === 'deepseek/deepseek-v4.1-flash-1017', JSON.stringify([MODELS.anthropic[0], MODELS.gemini[0], MODELS.openrouter[0]]))

  // ---- streaming + stop keeps the turn
  {
    const ws2 = ws
    const sse = evs => new Response(evs.map(e => 'data: ' + JSON.stringify(e) + '\n\n').join(''), { status: 200, headers: { 'Content-Type': 'text/event-stream' } })
    const realFetch = window.fetch
    const deltas = []
    let answer = ''
    window.fetch = async (url, init) => {
      if (String(url).startsWith('https://api.anthropic.com/')) return sse([
        { type: 'message_start' },
        { type: 'content_block_start', index: 0, content_block: { type: 'text', text: '' } },
        { type: 'content_block_delta', index: 0, delta: { type: 'text_delta', text: 'Deep ' } },
        { type: 'content_block_delta', index: 0, delta: { type: 'text_delta', text: 'sea.' } },
        { type: 'message_stop' }])
      if (String(url).startsWith('https://openrouter.ai/')) {
        const body = JSON.parse(init.body)
        if (body.messages.some(m => m.role === 'tool')) return sse([{ choices: [{ delta: { content: 'Done.' } }] }])
        return sse([
          { choices: [{ delta: { content: 'Reading ' } }] },
          { choices: [{ delta: { tool_calls: [{ index: 0, id: 'c1', function: { name: 'read_file', arguments: '{"na' } }] } }] },
          { choices: [{ delta: { tool_calls: [{ index: 0, function: { arguments: 'me":"mood.json"}' } }] } }] }])
      }
      return realFetch(url, init)
    }
    try {
      await runTurn({ brain: 'anthropic', keys: { anthropic: { key: 'k' } }, history: [], userParts: [{ type: 'text', text: 'hi' }], ctx: { ws: ws2, keys: {} }, contract: '',
        ui: { step: (k, i) => { if (k === 'delta') deltas.push(i.text) }, done: t => { answer = t } } })
      ok('stream: Anthropic words arrive as they are written', deltas.join('|') === 'Deep |Deep sea.' && answer === 'Deep sea.', deltas.join('|'))
      const seen = []
      const h = await runTurn({ brain: 'openrouter', keys: { openrouter: { key: 'k' } }, history: [], userParts: [{ type: 'text', text: 'hi' }], ctx: { ws: ws2, keys: {} }, contract: '',
        ui: { step: (k, i) => seen.push(k === 'result' ? 'result:' + (i.error ? 'err' : 'ok') : k), done: t => { answer = t } } })
      ok('stream: OpenRouter tool call assembled from pieces', seen.includes('result:ok') && answer === 'Done.', seen.join(','))
      ok('stream: history has the call and its result', h.some(m => m.parts.some(p => p.type === 'tool_call' && p.input.name === 'mood.json')) && h.some(m => m.parts.some(p => p.type === 'tool_result')))
      // Groq without a projector: its key in this browser, Groq's own address, the same format.
      {
        let groq = null
        const f0 = window.fetch
        window.fetch = async (url, init) => String(url).startsWith('https://api.groq.com/') ? (groq = { url: String(url), auth: init.headers.Authorization, body: JSON.parse(init.body) }, sse([{ choices: [{ delta: { content: 'Hi.' } }] }])) : f0(url, init)
        try { await runTurn({ brain: 'groq', keys: { groq: { key: 'gsk_k' } }, history: [], userParts: [{ type: 'text', text: 'hi' }], ctx: { ws: ws2, keys: {} }, contract: '', ui: { step: () => {}, done: t => { answer = t } } }) } finally { window.fetch = f0 }
        ok('groq: a key in this browser calls Groq itself, for its usual model', groq?.url === 'https://api.groq.com/openai/v1/chat/completions' && groq.auth === 'Bearer gsk_k' && groq.body.model === 'qwen/qwen3.8-27b' && groq.body.stream === true && answer === 'Hi.', JSON.stringify(groq).slice(0, 200))
      }

      // Stop during a tool: the turn is kept, every call gets a result, the model is told.
      const ctl = new AbortController()
      const before = ws2.files['mood.json']
      window.fetch = async (url, init) => String(url).startsWith('https://openrouter.ai/') ? sse([{ choices: [{ delta: { content: 'Writing two files. ', tool_calls: [
        { index: 0, id: 'w1', function: { name: 'edit_file', arguments: JSON.stringify({ name: 'mood.json', find: '"deep-sea"', replace: '"deep-sea"' }) } },
        { index: 1, id: 'w2', function: { name: 'read_file', arguments: '{"name":"mood.json"}' } }] } }] }]) : realFetch(url, init)
      const steps = []
      const h2 = await runTurn({ brain: 'openrouter', keys: { openrouter: { key: 'k' } }, history: h, userParts: [{ type: 'text', text: 'more' }], ctx: { ws: ws2, keys: {} }, contract: '', signal: ctl.signal,
        ui: { step: (k, i) => { steps.push(k); if (k === 'result') ctl.abort() }, done: () => {} } })
      const last = h2.at(-1), prev = h2.at(-2)
      ok('stop: returns the history instead of losing it', h2.length > h.length && steps.includes('stopped'), steps.join(','))
      ok('stop: every tool call has a result', prev.role === 'user' && ['w1', 'w2'].every(id => prev.parts.some(p => p.type === 'tool_result' && p.id === id)), JSON.stringify(prev.parts.map(p => [p.id, p.error])))
      ok('stop: the model is told it was stopped', last.role === 'assistant' && /Stopped by the user/.test(last.parts[0].text) && h2.some(m => m.role === 'assistant' && m.parts.some(p => /Writing two files/.test(p.text || ''))), last.parts[0].text)
      ok('stop: files already changed stay', ws2.files['mood.json'] === before)
      // The next turn after a stop is accepted: roles alternate.
      window.fetch = async (url, init) => String(url).startsWith('https://openrouter.ai/') ? (seen.length = 0, seen.push(JSON.parse(init.body)), sse([{ choices: [{ delta: { content: 'ok' } }] }])) : realFetch(url, init)
      await runTurn({ brain: 'openrouter', keys: { openrouter: { key: 'k' } }, history: h2, userParts: [{ type: 'text', text: 'go on' }], ctx: { ws: ws2, keys: {} }, contract: '', ui: { step: () => {}, done: () => {} } })
      const msgs = seen[0].messages
      ok('stop: next turn sends the stopped turn too', msgs.some(m => m.role === 'assistant' && /Stopped by the user/.test(m.content || '')) && msgs.at(-1).role === 'user')
    } catch (e) { ok('streaming/stop', false, e.stack || e) } finally { window.fetch = realFetch }
  }

}

/**
 * Following a projector session (an MCP agent's draft): the Studio loads it, fetches only the file
 * an event names, skips its own echoes, pushes its edits back, survives a push racing an event,
 * and reloads after a reconnect if the session moved on. A fake projector, no network.
 */
async function sessionFollow() {
  const ws = new Workspace()
  ws.engine = await loadEngine('../../main/assets/web/engine/')
  const stage = document.createElement('canvas')
  stage.width = 320; stage.height = 180
  await ws.attach(new MoodGL(stage))
  const ex = (await packFromExample('firefly-meadow', '../../main/assets/web/studio/examples/')).files
  const srv = { rev: 3, files: { ...ex }, settings: {}, gets: [], puts: [], gate: null }
  const meta = () => ({ id: 'abc123', label: 'Fireflies', by: 'mcp', rev: srv.rev, settings: srv.settings, files: Object.keys(srv.files).map(name => ({ name, bytes: 1 })) })
  let emit = null, reopen = null
  ws.projector = {
    sessionInfo: async id => { if (id !== 'abc123') throw Object.assign(new Error('no session'), { status: 404 }); return meta() },
    sessionFile: async (id, n) => { srv.gets.push(n); if (!(n in srv.files)) throw Object.assign(new Error('gone'), { status: 404 }); return srv.files[n] },
    sessionPut: async (id, n, v, by) => { if (srv.gate) await srv.gate; srv.puts.push([n, v === null ? null : typeof v, by]); if (v === null) delete srv.files[n]; else srv.files[n] = v; return { rev: ++srv.rev } },
    sessionSettings: async (id, v, by) => { srv.settings = { ...v }; srv.puts.push(['settings', JSON.stringify(v), by]); return { rev: ++srv.rev } },
    events: (on, re) => { emit = on; reopen = re; return () => {} },
  }
  const sleep = ms => new Promise(r => setTimeout(r, ms))
  const settle = async () => { await sleep(350); await ws._liveQ; await ws._compiling }
  // Agent-side change: write a file on the "projector" and send the event the server would.
  const agent = (op, file, v, by = 'mcp') => { if (op === 'put') srv.files[file] = v; if (op === 'delete') delete srv.files[file]; ws.onSessionEvent({ id: 'abc123', label: 'Fireflies', by, op, file, rev: ++srv.rev, settings: srv.settings }) }
  try {
    await ws.follow('abc123')
    await ws.compile()
    ok('session: follow loads the pack and compiles', ws.live?.id === 'abc123' && ws.files['mood.json'] === ex['mood.json'] && ws.result.ok, JSON.stringify(ws.result.issues).slice(0, 200))
    ok('session: listening for events', typeof emit === 'function')

    const remote = []
    ws.addEventListener('remote', e => remote.push(e.detail))
    srv.gets.length = 0
    const bg2 = ex['bg.glsl'].replace(/\}\s*$/, '') + '\n}\n// tuned by the agent\n'
    agent('put', 'bg.glsl', bg2)
    await settle()
    ok('session: an event fetches only the file it names', srv.gets.join() === 'bg.glsl', srv.gets.join())
    ok('session: the change is in the workspace and compiles', ws.files['bg.glsl'] === bg2 && ws.result.ok, JSON.stringify(ws.result.issues).slice(0, 200))
    ok('session: the UI hears about it', remote.length === 1 && remote[0].file === 'bg.glsl' && remote[0].by === 'mcp')
    ok('session: nothing pushed back for an outside change', srv.puts.length === 0, JSON.stringify(srv.puts))

    srv.gets.length = 0
    agent('put', 'bg.glsl', bg2, ws.by)
    await settle()
    ok('session: our own echo is skipped', srv.gets.length === 0, srv.gets.join())

    const bg3 = bg2 + '// edited in the Studio\n'
    ws.setFile('bg.glsl', bg3)
    await settle()
    ok('session: Studio edits go back to the session', srv.files['bg.glsl'] === bg3 && srv.puts.length === 1 && srv.puts[0][0] === 'bg.glsl' && srv.puts[0][2] === ws.by, JSON.stringify(srv.puts))

    // A push in flight while the agent writes another file: both survive, in order.
    let open; srv.gate = new Promise(r => { open = r })
    ws.setFile('bg.glsl', bg3 + '// again\n')
    await sleep(350)
    agent('put', 'notes.md', 'agent notes\n')
    open(); srv.gate = null
    await settle()
    ok('session: a push racing an outside change keeps both', srv.files['bg.glsl'].endsWith('// again\n') && ws.files['notes.md'] === 'agent notes\n', Object.keys(ws.files).join())

    agent('delete', 'notes.md')
    await settle()
    ok('session: an outside delete removes the file', !('notes.md' in ws.files))

    const s0 = ws.m.settings[0]
    if (s0) {
      ws.setParam(s0.key, s0.options.length - 1)
      await settle()
      ok('session: knobs go back as setting values', srv.settings[s0.key] === s0.options.at(-1), JSON.stringify(srv.settings))
      srv.settings = { [s0.key]: s0.options[0] }
      ws.onSessionEvent({ id: 'abc123', by: 'mcp', op: 'settings', rev: ++srv.rev, settings: srv.settings })
      await settle()
      ok('session: outside knob values move the Studio knobs', ws.params[s0.key] === 0, JSON.stringify(ws.params))
    }

    // Missed events during a disconnect: the reconnect reloads the files.
    srv.files['later.md'] = 'written while we were away\n'; srv.rev++
    reopen()
    await settle()
    ok('session: a reconnect catches up on missed changes', ws.files['later.md'] === 'written while we were away\n')

    ws.onSessionEvent({ id: 'abc123', by: 'mcp', op: 'close', rev: ++srv.rev })
    await settle()
    ok('session: close is shown, the copy stays', ws.live.closed === true && ws.files['bg.glsl'])
    ws.replace(ex, 'Other')
    ok('session: opening something else stops following', ws.live === null)
  } catch (e) { ok('session follow', false, e.stack || e) }
}

/** A render in numbers (plan studio-inputs v1, A6): what plain code can say about a picture. */
async function pictureNumbers() {
  try {
    const W = 96, H = 54
    const pic = (n, f) => { const px = new Uint8ClampedArray(W * n * H * 4); for (let y = 0; y < H; y++) for (let x = 0; x < W * n; x++) { const c = f(x, y, Math.floor(x / W)); px.set([c[0], c[1], c[2], 255], (y * W * n + x) * 4) } return px }
    const says = (r, word) => r.advice.some(a => a.includes(word))
    const black = pic(2, () => [0, 0, 0])
    let r = sheetNumbers([{ t: 5, px: black }, { t: 60, px: black }], black, 2)
    ok('numbers: a black picture is said to be black', r.numbers.moments[0].light === 0 && r.numbers.moments[0].black === 1 && says(r, 'black at every moment'), JSON.stringify(r))
    // Wall 1 a soft blue with a few bright red dots, wall 2 empty; a second later the dots have moved.
    const scene = shift => pic(2, (x, y, wall) => wall === 1 ? [0, 0, 0] : ((x + shift) % 16 < 2 && y % 16 < 2) ? [255, 30, 20] : [10, 20, 90])
    r = sheetNumbers([{ t: 5, px: scene(0) }, { t: 60, px: scene(7) }], scene(3), 2)
    const m = r.numbers.moments[0]
    ok('numbers: the colours are named, the main one first', m.colours[0].startsWith('blue') && m.colours.some(c => c.startsWith('red')), m.colours.join(', '))
    ok('numbers: each wall has its own light, and an empty wall is pointed out', m.walls[0] > 0.03 && m.walls[1] === 0 && says(r, 'Wall 2 is almost empty'), JSON.stringify(m.walls) + ' ' + r.advice.join(' | '))
    ok('numbers: it moves, a little', r.numbers.moves_in_1s > 0.0015 && r.numbers.moves_in_1s < 0.12 && !says(r, 'Nothing moves') && !says(r, 'changes a lot'), r.numbers.moves_in_1s)
    r = sheetNumbers([{ t: 5, px: scene(0) }, { t: 60, px: scene(0) }], scene(0), 2)
    ok('numbers: a still picture is said to be still, now and after minutes', says(r, 'Nothing moves within one second') && says(r, 'looks the same after minutes'), r.advice.join(' | '))
    const white = pic(1, () => [255, 255, 255])
    r = sheetNumbers([{ t: 5, px: white }], white, 1)
    ok('numbers: a white wash is too bright for a dark room, and blown out', says(r, 'Bright for a dark room') && says(r, 'blown-out') && r.numbers.moments[0].colours[0].startsWith('white') && r.numbers.changes_over_time === null, r.advice.join(' | '))
    const good = shift => pic(3, (x, y) => ((x * 7 + y * 13 + shift) % 97 < 2) ? [255, 200, 80] : [0, 0, 0])
    r = sheetNumbers([{ t: 5, px: good(0) }, { t: 60, px: good(31) }, { t: 600, px: good(53) }], good(2), 3)
    ok('numbers: small bright lights on black, moving, on every wall: no advice', r.advice.length === 0, r.advice.join(' | ') + ' ' + JSON.stringify(r.numbers.moments[0]))
  } catch (e) { ok('picture numbers', false, e.stack || e) }
}

/**
 * The room's assistant (plan studio-inputs v1, A): the brain is the projector's, asked through it
 * in the provider's format, with no key in this page. It is asked once what it can do; one that
 * cannot see pictures is sent none and told to work from the numbers.
 */
async function roomAssistant(ws) {
  const chats = [], settings = []
  let blind = true
  const reply = msg => new Response(JSON.stringify({ choices: [{ message: msg }] }), { status: 200, headers: { 'Content-Type': 'application/json' } })
  const script = []
  const proj = {
    info: { provider: 'openrouter', name: 'OpenRouter', format: 'openai', model: 'm1', ready: true, key_needed: true, key_set: true, host: 'openrouter.ai', can: null },
    async assistantInfo() { return this.info },
    async json(path, { body } = {}) {
      if (path === '/api/settings' && body?.assistant_can) { settings.push(body.assistant_can); const p = body.assistant_can.split('|'); if (p[0] === this.info.provider && p[1] === this.info.model) this.info = { ...this.info, can: { tools: p[2] === '1', sees: p[3] === '1' ? true : p[3] === '0' ? false : null } } }
      return { status: 200, data: { ok: true } }
    },
    async assistantChat(body, { model } = {}) {
      const b = JSON.parse(body)
      chats.push({ ...b, _pathModel: model })
      if (b.tools.some(t => t.function.name === 'report_colour')) {
        const seen = JSON.stringify(b.messages).includes('image_url')
        return reply({ content: null, tool_calls: [{ id: 'p', type: 'function', function: { name: 'report_colour', arguments: JSON.stringify({ colour: seen ? (blind ? 'red' : 'blue') : 'green' }) } }] })
      }
      return reply(script.shift() || { content: 'done' })
    },
  }
  const realFetch = window.fetch
  const outside = []
  window.fetch = async (url, init) => { if (/^https:\/\/(openrouter\.ai|api\.)/.test(String(url))) { outside.push(String(url)); throw new TypeError('no network in tests') } return realFetch(url, init) }
  try {
    ok('room: no assistant known yet, no brain', activeBrain({}) === null)
    await loadRoom(proj)
    ok('room: the room\'s assistant is the brain, with no key in the page', activeBrain({}) === 'room' && activeBrain({ anthropic: { key: 'k' }, _brain: 'anthropic' }) === 'room')
    ok('room: a tool that borrows the brain\'s account is connected through the room', connected('openrouter_images', {}) && !connected('openai_images', {}))
    // 1. A model that cannot see.
    script.push({ content: null, tool_calls: [{ id: 'r1', type: 'function', function: { name: 'render_mood', arguments: '{"times":[5],"walls":2}' } }] }, { content: 'A soft glow.' })
    const steps = []
    let answer = ''
    const h = await runTurn({ brain: 'room', keys: {}, history: [], userParts: [{ type: 'text', text: 'softer' }, { type: 'image', url: 'data:image/png;base64,AAAA' }],
      ctx: { ws, projector: proj, keys: {} }, contract: '(contract)', ui: { step: (k, i) => steps.push([k, i]), done: t => { answer = t } } })
    ok('room: it is asked once what it can do, before the first chat', chats[0].tools.length === 1 && chats[0].tools[0].function.name === 'report_colour' && JSON.stringify(chats[0].messages).includes('image_url'), JSON.stringify(chats[0]).slice(0, 200))
    ok('room: the home keeps the answer for this provider and model', settings.length === 1 && settings[0] === 'openrouter|m1|1|0', settings.join(','))
    const turn = chats.slice(1)
    ok('room: the chat is in the provider\'s format with the room\'s model', turn.length === 2 && turn[0].model === 'm1' && turn[0].stream === true && turn[0].messages[0].role === 'system' && turn[0].tools.some(t => t.function.name === 'render_mood'), JSON.stringify(turn.map(t => t.model)))
    ok('room: one that cannot see is told to work from the numbers', turn[0].messages[0].content.includes('you cannot see pictures') && turn[0].messages[0].content.includes('(contract)'))
    ok('room: and is sent no picture: not the render, not the reference', !JSON.stringify(turn).includes('image_url') && JSON.stringify(turn[0].messages).includes('cannot see pictures'), JSON.stringify(turn[1].messages.slice(-2)).slice(0, 300))
    const res = JSON.parse(turn[1].messages.find(m => m.role === 'tool').content)
    ok('room: it gets the render in numbers instead', res.ok && res.numbers.moments.length === 1 && Array.isArray(res.advice) && res.image.includes('cannot see pictures'), JSON.stringify(res).slice(0, 300))
    ok('room: the person still sees the picture', steps.some(([k, i]) => k === 'result' && i.name === 'render_mood' && i.images.length === 1 && i.images[0].startsWith('data:image/jpeg')))
    ok('room: it answers', answer === 'A soft glow.' && h.at(-1).role === 'assistant', answer)
    // 2. The next sentence asks nothing again.
    script.push({ content: 'Slower now.' })
    const n = chats.length
    await runTurn({ brain: 'room', keys: {}, history: h, userParts: [{ type: 'text', text: 'slower' }], ctx: { ws, projector: proj, keys: {} }, contract: '', ui: { step: () => {}, done: () => {} } })
    ok('room: the next sentence asks nothing again', chats.length === n + 1 && !chats.at(-1).tools.some(t => t.function.name === 'report_colour'), chats.length - n)
    // 3. Another model, one that sees: asked once, then sent the picture.
    blind = false
    proj.info = { ...proj.info, model: 'm2', can: null }
    await loadRoom(proj)
    script.push({ content: null, tool_calls: [{ id: 'r2', type: 'function', function: { name: 'render_mood', arguments: '{"times":[5],"walls":1}' } }] }, { content: 'Looks right.' })
    const n2 = chats.length
    await runTurn({ brain: 'room', keys: {}, history: [], userParts: [{ type: 'text', text: 'look at it' }], ctx: { ws, projector: proj, keys: {} }, contract: '', ui: { step: () => {}, done: () => {} } })
    ok('room: another model is asked again, once', settings.at(-1) === 'openrouter|m2|1|1' && chats.slice(n2).filter(c => c.tools.some(t => t.function.name === 'report_colour')).length === 1, settings.join(','))
    ok('room: one that sees is sent the render', JSON.stringify(chats.at(-1).messages).includes('image_url') && !chats.at(-2).messages[0].content.includes('you cannot see pictures'))
    // 4. One that calls no tool cannot build moods: said plainly.
    proj.info = { ...proj.info, model: 'm3', can: null }
    await loadRoom(proj)
    const keep = proj.assistantChat
    proj.assistantChat = async body => { chats.push(JSON.parse(body)); return reply({ content: 'I am just a chat model.' }) }
    let err = ''
    try { await runTurn({ brain: 'room', keys: {}, history: [], userParts: [{ type: 'text', text: 'hi' }], ctx: { ws, projector: proj, keys: {} }, contract: '', ui: { step: () => {}, done: () => {} } }) } catch (e) { err = e.message }
    proj.assistantChat = keep
    ok('room: one that calls no tool is refused in plain words', /did not call a tool/.test(err) && /Settings › Connections/.test(err) && settings.at(-1).startsWith('openrouter|m3|0|'), err + ' ' + settings.at(-1))
    // 5. A busy provider is waited for, not failed on (the owner's fono, 2026-12-05).
    ok('wait: a provider says how long in a header or in its own words', retryAfterMs('12', '') === 12000 && retryAfterMs(null, 'Limit 7000, Used 2600, Requested 5852. Please try again in 12.445714285s. Need more') === 12446
      && retryAfterMs(null, 'try again in 1m3.2s') === 63200 && retryAfterMs(null, 'Please try again in 850ms.') === 850 && retryAfterMs('', 'try again in 2h') === 7200000
      && retryAfterMs(null, 'Rate limit reached') === null && retryAfterMs(undefined, '') === null, [retryAfterMs(null, 'Please try again in 12.445714285s.'), retryAfterMs(null, 'try again in 1m3.2s'), retryAfterMs(null, 'Please try again in 850ms.')].join(','))
    proj.info = { ...proj.info, model: 'm2', can: { tools: true, sees: true } }
    await loadRoom(proj)
    let busyLeft = 2
    const waits = []
    proj.assistantChat = async body => {
      chats.push(JSON.parse(body))
      if (busyLeft-- > 0) return new Response(JSON.stringify({ error: { message: 'Rate limit reached. Please try again in 30ms.' } }), { status: 429, headers: { 'Content-Type': 'application/json' } })
      return reply({ content: 'Here now.' })
    }
    let said = ''
    const n5 = chats.length
    await runTurn({ brain: 'room', keys: {}, history: [], userParts: [{ type: 'text', text: 'hi' }], ctx: { ws, projector: proj, keys: {} }, contract: '', ui: { step: (k, i) => { if (k === 'wait') waits.push(i.seconds) }, done: t => { said = t } } })
    ok('wait: "too many requests" is waited for and asked again, and the person is told', said === 'Here now.' && chats.length === n5 + 3 && waits.length === 2 && waits.every(s => s === 1), `${said} ${chats.length - n5} ${waits}`)
    proj.assistantChat = async () => new Response(JSON.stringify({ error: { message: 'Rate limit reached. Please try again in 9m30s.' } }), { status: 429, headers: { 'Content-Type': 'application/json' } })
    let err5 = ''
    const t5 = performance.now()
    try { await runTurn({ brain: 'room', keys: {}, history: [], userParts: [{ type: 'text', text: 'hi' }], ctx: { ws, projector: proj, keys: {} }, contract: '', ui: { step: () => {}, done: () => {} } }) } catch (e) { err5 = e.message }
    ok('wait: asked to wait for minutes, it says so at once instead of hanging', /429/.test(err5) && /9m30s/.test(err5) && performance.now() - t5 < 3000, err5)
    proj.assistantChat = async () => new Response(JSON.stringify({ error: { message: 'Request too large for model `m`: Limit 7000, Requested 7038, please reduce your message size and try again.' } }), { status: 413, headers: { 'Content-Type': 'application/json' } })
    let err6 = ''
    try { await runTurn({ brain: 'room', keys: {}, history: [], userParts: [{ type: 'text', text: 'hi' }], ctx: { ws, projector: proj, keys: {} }, contract: '', ui: { step: () => {}, done: () => {} } }) } catch (e) { err6 = e.message }
    ok('too big: a request the provider cannot take at all says what can help', /Limit 7000, Requested 7038/.test(err6) && /choose another model or assistant in Settings › Connections/.test(err6), err6)
    proj.assistantChat = keep
    // 7. Groq as the room's assistant, and each provider's own model (owner 2026-12-05).
    proj.info = { provider: 'groq', name: 'Groq', format: 'openai', model: '', model_default: 'qwen/qwen3.8-27b', ready: true, key_needed: true, key_set: true, host: 'api.groq.com', can: { tools: true, sees: true } }
    await loadRoom(proj)
    script.length = 0
    script.push({ content: 'Fireflies.' })
    const n7 = chats.length
    let said7 = ''
    await runTurn({ brain: 'room', keys: {}, history: [], userParts: [{ type: 'text', text: 'fireflies' }], ctx: { ws, projector: proj, keys: {} }, contract: '', ui: { step: () => {}, done: t => { said7 = t } } })
    const g = chats.at(-1)
    ok('groq: the room\'s Groq is asked for its usual model when the home chose none', chats.length === n7 + 1 && g.model === 'qwen/qwen3.8-27b' && g.stream === true && said7 === 'Fireflies.', `${chats.length - n7} ${g.model} ${said7}`)
    ok('groq: words alone go as plain text', g.messages.at(-1).role === 'user' && g.messages.at(-1).content === 'fireflies', JSON.stringify(g.messages.at(-1)))
    proj.info = { ...proj.info, model: 'openai/gpt-oss-120b' }
    await loadRoom(proj)
    script.push({ content: 'I see it.' })
    await runTurn({ brain: 'room', keys: {}, history: [], userParts: [{ type: 'text', text: 'like this' }, { type: 'image', url: 'data:image/png;base64,AAAA' }], ctx: { ws, projector: proj, keys: {} }, contract: '', ui: { step: () => {}, done: () => {} } })
    const g2 = chats.at(-1)
    ok('groq: the model the home chose for Groq is the one asked for, and a picture still goes as a picture', g2.model === 'openai/gpt-oss-120b' && Array.isArray(g2.messages.at(-1).content) && g2.messages.at(-1).content.some(c => c.type === 'image_url'), JSON.stringify(g2.messages.at(-1)).slice(0, 200))
    // 8. A turn that never ends in words pauses, and says so (p1, 2026-12-05: it ended on a tool step, silently).
    proj.assistantChat = async body => { chats.push(JSON.parse(body)); return reply({ content: null, tool_calls: [{ id: 'l' + chats.length, type: 'function', function: { name: 'list_files', arguments: '{}' } }] }) }
    const kinds = []
    const h8 = await runTurn({ brain: 'room', keys: {}, history: [], userParts: [{ type: 'text', text: 'go' }], ctx: { ws, projector: proj, keys: {} }, contract: '', ui: { step: (k, i) => kinds.push(k === 'paused' ? 'paused:' + i.steps : k), done: () => {} } })
    ok('paused: after many steps the turn stops and says so', kinds.at(-1) === 'paused:24' && kinds.filter(k => k === 'tool').length === 24 && h8.at(-1).role === 'user', kinds.slice(-3).join(','))
    proj.assistantChat = keep
    ok('room: nothing went from this page to a provider', outside.length === 0, outside.join(','))
  } catch (e) {
    ok('room assistant', false, e.stack || e)
  } finally {
    window.fetch = realFetch
    await loadRoom(null)
  }
}

main().catch(e => { lines.push('FAIL exception ' + (e.stack || e)); failed++; window.__report = { lines, passed, failed }; window.__done = true })
