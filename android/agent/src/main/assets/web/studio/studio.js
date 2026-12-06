import '../app/core/frame-context.js'
// Polyorama Studio (content packs v5): AI-first mood making. Describe a mood; the agent writes
// it, renders and checks it, and you shape it with knobs, chips and chat. Code is one click away.
//
// Served by the projector at /studio/ (same origin as /api/moods, so trials and checks run on the
// real device), or by `poly serve` on a computer without any projector. Inside the web UI it is
// Library › Moods (?embed=1): the shell has the navigation, the Studio is the page.

import { html, render, useEffect, useRef, useState, useMemo } from '../vendor/preact-htm.js'
import { Workspace, blankPack } from './ws.js'
import { examplesIndex, packFromExample, zip, readDropped } from './pack.js'
import { GRADES, title } from './engine.js'
import { runTurn, errorCount } from './agent.js'
import { BRAINS, SERVICES, loadKeys, saveKeys, connected, activeBrain, reusableOnly, loadRoom, roomInfo, roomBrain } from './services.js'
import { previewUrl } from './assets.js'
import { WallView, RoomView, LiveView, useClock, fmtT } from './ui-stage.js'
import { loadShapes, loadShape, builtinScenes, playBuiltin } from './library.js'

const IDEAS = [
  'A bioluminescent forest at night',
  'Calm deep ocean with drifting jellyfish',
  'Northern lights over a frozen lake',
  'A cozy fireplace with floating embers',
  'Rain on a window, city lights behind',
  'Fireflies over a summer meadow',
  'A slow starfield for falling asleep',
  'Spooky Halloween fog with lanterns',
]
const MAKE_IT = ['calmer', 'darker', 'more magical', 'more colourful', 'slower', 'more alive', 'more mysterious', 'warmer']

let toastT
function toast(msg, bad = false) {
  const el = document.querySelector('.toast') || Object.assign(document.body.appendChild(document.createElement('div')), {})
  el.className = 'toast' + (bad ? ' bad' : '')
  el.textContent = msg
  el.hidden = false
  clearTimeout(toastT)
  toastT = setTimeout(() => { el.hidden = true }, bad ? 6000 : 3000)
}

/**
 * Settings › Connections › Assistant in the web UI: where the room's AI is chosen (plan studio-inputs
 * v1, A). The Studio is a frame of that UI (Library › Moods), or its own page on the projector.
 */
function openAssistant() {
  const hash = '#/settings/connections?service=assistant'
  try { if (EMBED && window.top !== window) { window.top.location.hash = hash; return } } catch (e) { /* another origin: open it apart */ }
  window.open('../index.html' + hash, '_blank')
}

// ---- Start ---------------------------------------------------------------------------------------

function Start({ ws, keys, onStart, onFollow, openConnections, onResume }) {
  const [text, setText] = useState('')
  const [drop, setDrop] = useState(false)
  const [att, setAtt] = useState([])
  const [examples, setExamples] = useState([])
  const [shapes, setShapes] = useState([])
  const [scenes, setScenes] = useState([])
  const [installed, setInstalled] = useState([])
  const [live, setLive] = useState([])
  const brain = activeBrain(keys)
  useEffect(() => {
    // Sessions an outside agent (MCP) is working on: the list refreshes as they open, change and close.
    if (!ws.projector || ws.needLogin) return
    let t
    const load = () => ws.projector.sessions().then(setLive).catch(() => {})
    const on = () => { clearTimeout(t); t = setTimeout(load, 500) }
    load(); ws.watch(); ws.addEventListener('session', on)
    return () => { clearTimeout(t); ws.removeEventListener('session', on) }
  }, [])
  useEffect(() => {
    examplesIndex().then(async ids => setExamples(await Promise.all(ids.map(async id => ({ id, files: (await packFromExample(id)).files })))))
    loadShapes().then(setShapes)
    builtinScenes(ws.projector && !ws.needLogin ? ws.projector : null).then(setScenes)
    setInstalled(ws.info?.moods || [])
  }, [])
  const tryInstalled = async m => {
    try { const r = await ws.projector.trial((await ws.projector.load(m.id)).files, { all: true, minutes: 15 }); if (r?.ok === false || r?.error) throw new Error(r.error || 'the projector refused it'); toast(`Trying “${title(m, ws.lang)}” on your walls for 15 minutes`) } catch (e) { toast(e.message, true) }
  }
  // The pack needs the session header, so it is fetched here rather than followed as a link.
  const downloadPack = async (e, m) => {
    e.preventDefault()
    try { const a = document.createElement('a'); a.href = URL.createObjectURL(zip((await ws.projector.load(m.id)).files)); a.download = m.id + '.polypack'; a.click() } catch (x) { toast(x.message, true) }
  }
  const removeInstalled = async m => {
    if (!confirm(`Remove “${title(m, ws.lang)}” from every projector?`)) return
    try { const r = await ws.projector.remove(m.id); if (r?.ok === false || r?.error) throw new Error(r.error); setInstalled(installed.filter(x => x.id !== m.id)); toast('Removed from every projector') } catch (e) { toast(e.message, true) }
  }
  const playScene = async s => {
    try { const r = await playBuiltin(ws.projector, s.id); if (r?.ok === false || r?.error) throw new Error(r.error || 'the projector refused it'); toast(`Playing “${s.name}” on your walls`) } catch (e) { toast(e.message, true) }
  }
  const go = (prompt, files) => onStart({ prompt: (prompt || '').trim(), attachments: att, files })
  const onDrop = async e => {
    e.preventDefault(); setDrop(false)
    const fl = [...(e.dataTransfer?.files || [])]
    if (fl.some(f => /\.(polypack|zip|json|glsl)$/i.test(f.name))) return go('', await readDropped(fl))
    const imgs = await Promise.all(fl.filter(f => f.type.startsWith('image/')).map(f => new Promise(r => { const fr = new FileReader(); fr.onload = () => r({ name: f.name, url: fr.result }); fr.readAsDataURL(f) })))
    setAtt([...att, ...imgs])
  }
  return html`<div class="start">
    <div class="hero">
      <h1>What should your room feel like?</h1>
      <p>Describe a mood. The Studio designs it for every wall, checks it on your projectors, and lets you shape it.</p>
      ${!brain ? (roomInfo()
        ? html`<div class="warnbar">Choose the room's assistant to create from a sentence. You can still open an example or start blank.<button class="btn small" data-assistant onClick=${openAssistant}>Settings › Connections</button></div>`
        : html`<div class="warnbar">Connect an AI brain to create from a sentence. You can still open an example or start blank.<button class="btn small" onClick=${openConnections}>Connect</button></div>`) : null}
      <div class=${'prompt' + (drop ? ' drag' : '')} onDragOver=${e => { e.preventDefault(); setDrop(true) }} onDragLeave=${() => setDrop(false)} onDrop=${onDrop}>
        <textarea autofocus placeholder="A bioluminescent forest at night, fireflies drifting from wall to wall…" value=${text}
          onInput=${e => setText(e.target.value)} onKeyDown=${e => { if (e.key === 'Enter' && !e.shiftKey && text.trim() && brain) { e.preventDefault(); go(text) } }}></textarea>
        ${att.length ? html`<div class="attach">${att.map(a => html`<span>${a.name}</span>`)}</div>` : null}
        <div class="bar">
          <label class="btn small ghost" title="Add a reference image, or open a .polypack">＋ Reference
            <input type="file" hidden multiple accept="image/*,.polypack,.zip,.json,.glsl" onChange=${e => onDrop({ preventDefault() {}, dataTransfer: { files: e.target.files } })} /></label>
          <div class="spacer"></div>
          <button class="btn small ghost" onClick=${() => go('', blankPack())}>Start blank</button>
          <button class="btn primary" disabled=${!text.trim() || !brain} onClick=${() => go(text)}>Create ↵</button>
        </div>
      </div>
      <div class="chips">${IDEAS.map(i => html`<button class="chip" onClick=${() => brain ? go(i) : setText(i)}>${i}</button>`)}</div>
    </div>
    <div class="section">
      ${!ws.empty && onResume ? html`<h2>Continue</h2><div class="grid"><${Card} files=${ws.files} name=${ws.name} tag="draft" sub="Where you left off, kept in this browser" onClick=${onResume} /></div>` : null}
      ${live.length ? html`<h2>Live sessions</h2><p class="lede">Moods an AI tool is making on this projector right now. Follow one to watch it take shape, and change it together.</p><div class="grid">${live.map(s => html`<div class="card static" key=${s.id}><div class="thumb glyph">◉</div><div class="meta"><b>${s.label}<span class="tag" style="color:var(--ok)">live</span></b><span>${who(s.by)} · ${ago(s.updated_ms)}</span>
        <div class="acts"><button class="btn small" onClick=${() => onFollow(s.id)}>Follow live</button></div></div></div>`)}</div>` : null}
      ${installed.length ? html`<h2>Installed moods</h2><p class="lede">On your projectors now, and in the Library. Open one to change it, then install the new version; Remove takes it off every projector.</p><div class="grid">${installed.map(m => html`<${Card} key=${m.id} name=${title(m, ws.lang)} tag="installed" sub=${'v' + m.version}
        onClick=${async () => { try { go('', (await ws.projector.load(m.id)).files) } catch (e) { toast(e.message, true) } }}
        acts=${html`<button class="btn small" onClick=${() => tryInstalled(m)}>▶ Try on walls</button>
          <a class="btn small ghost" href=${'/api/moods/' + encodeURIComponent(m.id) + '/pack'} download=${m.id + '.polypack'} onClick=${e => downloadPack(e, m)}>Download</a>
          <button class="btn small ghost danger" onClick=${() => removeInstalled(m)}>Remove</button>`} />`)}</div>` : null}
      <h2 class="examples">Start from an example</h2>
      <p class="lede">Ready-made moods. Open one to see it on your walls, change it, and install it as your own. They are not on the projectors until you install one.</p>
      <div class="grid">${examples.map(e => html`<${Card} key=${e.id} files=${e.files} name=${nameOf(e.files, ws.lang) || e.id} tag="example" sub=${hintOf(e.files, ws.lang)} onClick=${() => go('', e.files)} />`)}</div>
      <h2>Light shapes</h2>
      <p class="lede">The lamp's animated shapes. Open one to watch it on 1–6 walls, tune it, or turn it into a full mood.</p>
      <div class="grid">${shapes.map(s => html`<${Card} key=${s.id} files=${s.files} name=${s.name} tag="shape" sub=${s.hint} onClick=${() => go('', s.files)} />`)}</div>
      <h2>Built-in scenes</h2>
      <p class="lede">${ws.projector && !ws.needLogin ? 'Compiled into the app, so they can\'t be previewed or edited here. Play them on your walls to compare.' : 'Compiled into the app, so they can\'t be previewed in a browser. Open the Studio from a projector to play them on your walls.'}</p>
      <div class="grid">${scenes.map(s => html`<div class="card static" key=${s.id}><div class="thumb glyph">▣</div><div class="meta"><b>${s.name}${s.running ? html`<span class="tag" style="color:var(--ok)">playing</span>` : html`<span class="tag">built-in</span>`}</b><span>${s.hint}</span>
        ${ws.projector && !ws.needLogin ? html`<div class="acts"><button class="btn small" disabled=${s.off} onClick=${() => playScene(s)}>▶ Play on walls</button></div>` : null}</div></div>`)}</div>
    </div>
  </div>`
}
/** Who made a session change, in words. */
const who = by => by === 'mcp' ? 'Your AI tool' : String(by || '').startsWith('studio') ? 'Another Studio' : by || 'someone'
const ago = ms => { const m = Math.round((Date.now() - ms) / 60000); return m < 1 ? 'just now' : m < 60 ? m + ' min ago' : Math.round(m / 60) + ' h ago' }
const nameOf = (files, lang) => { try { const o = JSON.parse(files['mood.json']); return o.name?.[lang] || o.name?.en || o.id } catch (e) { return '' } }
const hintOf = (files, lang) => { try { const o = JSON.parse(files['mood.json']); return o.hint?.[lang] || o.hint?.en || '' } catch (e) { return '' } }

/** A card with a live-rendered thumbnail (rendered once, off the main loop). */
function Card({ files, name, sub, tag, onClick, acts }) {
  const [src, setSrc] = useState(null)
  useEffect(() => {
    if (!files) return
    let alive = true
    thumbQueue = thumbQueue.then(async () => {
      if (!alive) return
      try {
        thumbWs ||= new Workspace()
        thumbWs.files = files; thumbWs.params = {}
        const u = await thumbWs.sheet({ times: [40], walls: 1, w: 384 })
        if (alive) setSrc(u)
      } catch (e) { /* no thumbnail */ }
    })
    return () => { alive = false }
  }, [])
  return html`<div class="card" onClick=${onClick}><div class="thumb" style=${src ? { backgroundImage: `url(${src})` } : {}}></div><div class="meta"><b>${name}${tag ? html`<span class="tag">${tag}</span>` : null}</b><span>${sub}</span>${acts ? html`<div class="acts" onClick=${e => e.stopPropagation()}>${acts}</div>` : null}</div></div>`
}
// One shared renderer for all thumbnails (browsers allow only ~16 WebGL contexts).
let thumbQueue = Promise.resolve()
let thumbWs = null

// ---- Chat ----------------------------------------------------------------------------------------

const TOOL_WORDS = {
  write_file: a => `Writing ${a.name}`, edit_file: a => `Refining ${a.name}`, read_file: a => `Reading ${a.name}`, delete_file: a => `Removing ${a.name}`,
  write_mood: a => `Writing the mood (${Object.keys(a.files || {}).join(', ') || 'files'})`, report: () => 'Looking at it on the walls',
  render_mood: () => 'Looking at the walls', check_mood: () => 'Asking the projector how fast it runs', set_knobs: () => 'Tuning the knobs',
  try_mood: () => 'Playing it on your walls', wall_photo: () => 'Taking a photo of the wall', list_examples: () => 'Browsing examples', read_example: a => `Studying the ${a.id} example`,
  polyhaven_search: a => `Searching Poly Haven for “${a.query}”`, polyhaven_get: a => `Downloading ${a.id}`,
  sketchfab_search: a => `Searching Sketchfab for “${a.query}”`, sketchfab_sprites: () => 'Turning a 3D model into sprites',
  image_generate: () => 'Generating an image', image_generate_stability: () => 'Generating an image', image_generate_openrouter: () => 'Generating an image', sound_generate: a => `Making a sound: ${a.prompt}`,
  voice_elevenlabs: () => 'Recording a voice', voice_openai: () => 'Recording a voice', freesound_search: a => `Searching Freesound for “${a.query}”`, freesound_get: () => 'Downloading a sound',
}

function Chat({ ws, keys, items, setItems, history, setHistory, busy, setBusy, openConnections, pending, clearPending }) {
  const [text, setText] = useState('')
  const box = useRef()
  const abort = useRef(null)
  const brain = activeBrain(keys)
  useEffect(() => { box.current && (box.current.scrollTop = box.current.scrollHeight) }, [items.length, busy])
  useEffect(() => { if (pending) { clearPending(); send(pending.prompt, pending.attachments) } }, [pending])
  useEffect(() => {
    const onCard = e => setItems(x => [...x, { kind: 'card', card: e.detail }])
    // Changes from the followed session: one line per file, repeats of the same change folded.
    const onRemote = ({ detail: e }) => {
      const text = `${who(e.by)} ${e.op === 'put' ? 'wrote ' + e.file : e.op === 'delete' ? 'removed ' + e.file : e.op === 'settings' ? 'changed the knobs' : 'changed several files'}`
      setItems(x => x.at(-1)?.remote && x.at(-1).text === text ? x : [...x, { kind: 'step', name: 'remote', text, remote: true }])
    }
    ws.addEventListener('card', onCard); ws.addEventListener('remote', onRemote)
    return () => { ws.removeEventListener('card', onCard); ws.removeEventListener('remote', onRemote) }
  }, [])

  const send = async (msg, attachments = []) => {
    msg = (msg || '').trim()
    if (!msg || busy) return
    if (!brain) { roomInfo() ? openAssistant() : openConnections(); return }
    setText('')
    setItems(x => [...x, { kind: 'user', text: msg, images: attachments.map(a => a.url) }])
    setBusy(true)
    const ctl = new AbortController(); abort.current = ctl
    const ui = {
      step: (k, d) => {
        // Streaming: one live bubble per model step, replaced as words arrive, then made final.
        if (k === 'delta') setItems(x => { const y = [...x], l = y[y.length - 1]; if (l?.kind === 'ai' && l.live) y[y.length - 1] = { ...l, text: d.text }; else y.push({ kind: 'ai', text: d.text, live: true }); return y })
        if (k === 'say') setItems(x => { const y = [...x], l = y[y.length - 1]; if (l?.kind === 'ai' && l.live) y[y.length - 1] = { kind: 'ai', text: d.text }; else y.push({ kind: 'ai', text: d.text }); return y })
        // The provider asked for a pause (its rate limit): say so once, with the latest wait, and carry on.
        if (k === 'wait') setItems(x => [...x.filter(i => !i.waiting), { kind: 'note', waiting: true, text: `${d.who || 'The assistant'} ${d.limit ? `allows ${d.limit}` : d.busy ? 'is busy' : 'asked for a pause'}. Trying again in ${d.seconds} s…` }])
        if (k === 'paused') setItems(x => [...x, { kind: 'note', text: `The assistant paused after ${d.steps} steps. What it made so far is kept: say “continue” to let it go on.` }])
        if (k === 'stopped') setItems(x => [...x.map(i => i.live ? { kind: 'ai', text: i.text } : i), { kind: 'note', text: 'Stopped. What was done so far is kept; the AI remembers it.' }])
        if (k === 'tool') setItems(x => [...x, { kind: 'step', name: d.name, text: (TOOL_WORDS[d.name] || (() => d.name))(d.input || {}), pending: true }])
        if (k === 'result') setItems(x => {
          const y = [...x]
          for (let i = y.length - 1; i >= 0; i--) if (y[i].kind === 'step' && y[i].name === d.name && y[i].pending) {
            const errs = errorCount(d.result?.errors)
            y[i] = { ...y[i], pending: false, bad: d.error || errs > 0 || d.result?.ok === false, note: d.error ? d.result.error : errs ? `${errs} error${errs > 1 ? 's' : ''} to fix` : d.result?.bench ? d.result.bench.verdict + ' · ' + (d.result.bench.verdict === 'refuse' && d.result.bench.fps === 0 ? 'too heavy to measure' : d.result.bench.mean_ms + ' ms') : '', image: d.images?.[0] }
            break
          }
          return y
        })
      },
      done: () => {},
    }
    try {
      const userParts = [{ type: 'text', text: ws.empty ? msg : `${msg}\n\n(Current pack: ${ws.textFiles().join(', ')}${ws.binaryFiles().length ? '; assets: ' + ws.binaryFiles().join(', ') : ''}. Knobs: ${JSON.stringify(ws.knobValues())}.)` }, ...attachments.map(a => ({ type: 'image', url: a.url }))]
      const h = await runTurn({ brain, keys, history, userParts, ctx: { ws, keys, projector: ws.projector }, ui, contract: ws.engine.contract, signal: ctl.signal })
      setHistory(h)
      ws.snapshot('AI: ' + msg.slice(0, 40))
    } catch (e) {
      if (e.history) setHistory(e.history) // keep the steps that did happen
      setItems(x => [...x, { kind: 'err', text: e.message }])
    } finally { setBusy(false); abort.current = null; setItems(x => x.map(i => i.pending ? { ...i, pending: false } : i.live ? { kind: 'ai', text: i.text } : i)) }
  }

  return html`<aside class="chat">
    <div class="msgs" ref=${box}>
      ${!items.length ? html`<div class="empty-chat">${brain ? 'Tell the Studio what to change: “more fireflies near the floor”, “add soft rain sound”, “make it feel like 3 am”.' : ''}</div>` : null}
      ${!brain ? (roomInfo()
        ? html`<div class="connect-card"><b>Choose the room's assistant</b> to describe moods in words: fono in one tap when the voice is connected, or OpenRouter, Groq, Claude, GPT, Gemini, Ollama. It is set once for the whole home; its key stays on the projectors.<div style="margin-top:8px"><button class="btn small" data-assistant onClick=${openAssistant}>Settings › Connections</button></div></div>`
        : html`<div class="connect-card"><b>Connect an AI brain</b> (OpenRouter, Groq, Claude, GPT, Gemini or a local Ollama) to describe moods in words. Your key stays in this browser.<div style="margin-top:8px"><button class="btn small" onClick=${openConnections}>Connections</button></div></div>`) : null}
      ${items.map(i => i.kind === 'user' ? html`<div class="msg user">${i.text}${(i.images || []).map(u => html`<img src=${u} style="display:block;max-width:100%;border-radius:8px;margin-top:6px" />`)}</div>`
        : i.kind === 'ai' ? html`<div class="msg ai">${i.text}</div>`
        : i.kind === 'err' ? html`<div class="msg err">${i.text}</div>`
        : i.kind === 'note' ? html`<div class="msg note">${i.text}</div>`
        : i.kind === 'card' ? html`<div class="asset">${i.card.kind === 'image' ? html`<img src=${i.card.src} />` : html`<audio controls src=${i.card.src}></audio>`}<div><b>${i.card.name}</b><small>${i.card.source}${i.card.license ? ' · ' + i.card.license : ''}</small></div></div>`
        : html`<div class=${'step' + (i.bad ? ' bad' : '')}><span class="ic">${i.pending ? '◌' : i.bad ? '!' : '✓'}</span><div style="flex:1;min-width:0">${i.text}${i.note ? html` <span>· ${i.note}</span>` : null}${i.image ? html`<img class="shot" src=${i.image} onClick=${() => zoom(i.image)} />` : null}</div></div>`)}
      ${busy && !items[items.length - 1]?.live ? html`<div class="thinking"><i></i><i></i><i></i></div>` : null}
    </div>
    <div class="compose">
      ${!ws.empty ? html`<div class="make">${MAKE_IT.map(w => html`<button class="chip" disabled=${busy} onClick=${() => send('Make it ' + w + '.')}>${w}</button>`)}</div>` : null}
      <div class="box">
        <textarea rows="1" placeholder=${brain ? 'Ask for a change…' : roomInfo() ? 'Choose the room\'s assistant first' : 'Connect an AI brain first'} value=${text} onInput=${e => { setText(e.target.value); e.target.style.height = 'auto'; e.target.style.height = e.target.scrollHeight + 'px' }}
          onKeyDown=${e => { if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); send(text) } }}></textarea>
        ${busy ? html`<button class="btn small" onClick=${() => abort.current?.abort()}>Stop</button>` : html`<button class="btn small primary" disabled=${!text.trim()} onClick=${() => send(text)}>Send</button>`}
      </div>
    </div>
  </aside>`
}

function zoom(src) {
  const d = document.body.appendChild(document.createElement('div'))
  d.className = 'zoom'
  d.innerHTML = `<img src="${src}">`
  d.onclick = () => d.remove()
}

// ---- Knobs ---------------------------------------------------------------------------------------

function Knobs({ ws, fps, onCode }) {
  const m = ws.m
  const grades = ws.engine?.grades || {}
  const look = m?.look
  const sw = g => { const p = grades[g]?.pal; if (!p) return '#222'; const c = x => p[0].map((a, i) => Math.round(255 * Math.min(1, Math.max(0, a + p[1][i] * Math.cos(6.2832 * (p[2][i] * x + p[3][i])))))); return `linear-gradient(135deg, rgb(${c(0.15)}), rgb(${c(0.5)}), rgb(${c(0.85)}))` }
  const ck = ws.check
  const errs = ws.result.issues.filter(i => i.level === 'error')
  const warns = ws.result.issues.filter(i => i.level === 'warn')
  return html`<aside class="knobs">
    ${m?.settings?.length ? html`<h3>Knobs</h3>${m.settings.map(s => {
      const lbl = s.label?.[ws.lang] || s.label?.en || s.key.replace(/_/g, ' ')
      const opts = s.labels?.[ws.lang] || s.labels?.en || s.options
      const cur = ws.params[s.key] ?? s.default
      return html`<div class="knob"><label>${lbl}<span>${opts[cur]}</span></label>
        ${s.options.length > 5
          ? html`<input type="range" min="0" max=${s.options.length - 1} step="1" value=${cur} onInput=${e => ws.setParam(s.key, +e.target.value)} />`
          : html`<div class="opts">${s.options.map((o, i) => html`<button class=${'chip' + (i === cur ? ' on' : '')} onClick=${() => ws.setParam(s.key, i)}>${opts[i]}</button>`)}</div>`}
      </div>`
    })}` : null}
    ${m ? html`<h3>Look</h3>
      <div class="grades">${GRADES.map(g => html`<div class=${'grade' + (look.grade === g && !look.off ? ' on' : '')} style=${{ background: sw(g) }} title=${g} onClick=${() => { ws.setKnobs({}, { grade: g }); ws.compile() }}><span>${g}</span></div>`)}</div>
      <div style="height:24px"></div>
      <div class="knob"><label>Glow<span>${look.bloom.toFixed(2)}</span></label><input type="range" min="0" max="1.2" step="0.05" value=${look.bloom} onChange=${e => { ws.setKnobs({}, { bloom: +e.target.value }); ws.compile() }} /></div>
      <div class="knob"><label>Brightness<span>${look.exposure.toFixed(2)}</span></label><input type="range" min="0.3" max="1.2" step="0.05" value=${look.exposure} onChange=${e => { ws.setKnobs({}, { exposure: +e.target.value }); ws.compile() }} /></div>` : null}
    <h3>Health</h3>
    <div class="cost">
      <div><span>Compiles</span>${errs.length ? html`<b style="color:var(--alert)">${errs.length} error${errs.length > 1 ? 's' : ''}</b>` : m ? html`<b style="color:var(--ok)">yes</b>` : html`<b>—</b>`}</div>
      ${warns.length ? html`<div><span>Advice</span><b style="color:var(--warn);cursor:pointer" onClick=${onCode}>${warns.length} note${warns.length > 1 ? 's' : ''}</b></div>` : null}
      <div><span>Preview</span><b>${fps ? fps + ' fps' : '—'}</b></div>
      ${ws.projector ? html`<div><span>On the projector</span>${ck?.pending ? html`<b>measuring…</b>` : ck?.bench ? html`<b title=${ck.bench.why || ''} style=${{ color: ck.bench.verdict === 'ok' ? 'var(--ok)' : ck.bench.verdict === 'lower' && !ck.bench.slow && !ck.bench.poor ? 'var(--warn)' : 'var(--alert)' }}>${ck.bench.verdict === 'ok' ? 'fits' : ck.bench.verdict === 'refuse' ? 'too slow' : ck.bench.slow ? 'slow' : ck.bench.poor ? 'soft' : 'reduced'} · ${ck.bench.mean_ms} ms</b>` : ck?.error ? html`<b style="color:var(--alert)" title=${ck.error}>failed</b>` : html`<button class="btn small" disabled=${!m || errs.length} onClick=${() => ws.projectorCheck()}>Measure</button>`}</div>` : null}
      ${ck?.bench ? html`<div><span>Plays at</span><b>${Math.round(ck.bench.scale * 100)}% · ${ck.bench.fps} fps</b></div>` : null}
    </div>
    ${ws.binaryFiles().length ? html`<h3>Assets</h3><div class="files">${ws.binaryFiles().map(n => html`<${AssetRow} key=${n} name=${n} v=${ws.files[n]} onRemove=${() => ws.deleteFile(n)} />`)}</div>` : null}
    ${m?.credits?.length ? html`<h3>Credits</h3><div class="files">${m.credits.map(c => html`<div style="display:block;color:var(--dim)"><b style="color:var(--text);font-weight:500">${c.file}</b> · ${c.author || 'unknown'} · ${c.license}</div>`)}</div>` : null}
  </aside>`
}
function AssetRow({ name, v, onRemove }) {
  const url = useMemo(() => previewUrl(name, v), [v])
  return html`<div>${url && /\.(webp|png|jpe?g)$/i.test(name) ? html`<img src=${url} />` : html`<span style="width:28px;text-align:center">♪</span>`}<code>${name}</code><button title="Remove" onClick=${onRemove}>✕</button></div>`
}

// ---- Code ----------------------------------------------------------------------------------------

function Code({ ws, close }) {
  const names = ws.textFiles()
  const [cur, setCur] = useState(names[0] || 'mood.json')
  const [val, setVal] = useState(ws.files[cur] ?? '')
  const ta = useRef(), gut = useRef(), timer = useRef(), pushed = useRef(null)
  useEffect(() => { pushed.current = null; setVal(ws.files[cur] ?? '') }, [cur])
  // Outside edits (AI, undo) show up; our own debounced writes never overwrite newer typing.
  useEffect(() => { const v = ws.files[cur] ?? ''; if (v !== pushed.current && v !== val) setVal(v) }, [ws.rev])
  const issues = ws.result.issues
  const mine = issues.filter(i => i.file === cur)
  const lines = (val.match(/\n/g) || []).length + 1
  const byLine = {}
  for (const i of mine) if (i.line) byLine[i.line] = i.level === 'error' ? 'e' : byLine[i.line] || 'w'
  const edit = v => { setVal(v); pushed.current = v; clearTimeout(timer.current); timer.current = setTimeout(() => { ws.setFile(cur, v); ws.compile() }, 350) }
  const goto = ln => { const a = ta.current; const pos = val.split('\n').slice(0, ln - 1).join('\n').length + (ln > 1 ? 1 : 0); a.focus(); a.setSelectionRange(pos, pos); a.scrollTop = (ln - 5) * 20 }
  return html`<div class="code">
    <div class="tabs">
      ${names.map(n => { const ne = issues.filter(i => i.file === n && i.level === 'error').length; return html`<button class=${n === cur ? 'on' : ''} onClick=${() => setCur(n)}>${n}${ne ? html`<span class="n">●</span>` : null}</button>` })}
      ${['bg.glsl', 'sprites.glsl', 'raw.glsl'].filter(n => !names.includes(n)).length ? html`<button title="Add a file" onClick=${() => { const n = prompt('New file (bg.glsl, sprites.glsl, raw.glsl):', ['bg.glsl', 'sprites.glsl', 'raw.glsl'].find(x => !names.includes(x))); if (n && /\.(glsl|json|md)$/.test(n)) { ws.setFile(n, n === 'sprites.glsl' ? 'Sprite sprite(int i, float t) {\n    Sprite s = sprite0();\n    return s;\n}\n' : ''); setCur(n) } }}>＋</button>` : null}
      <div class="spacer"></div>
      <button onClick=${close} style="font-family:inherit">Close ✕</button>
    </div>
    <div class="editor">
      <div class="gutter" ref=${gut}>${Array.from({ length: lines }, (_, i) => html`<div class=${byLine[i + 1] || ''}>${i + 1}</div>`)}</div>
      <textarea ref=${ta} spellcheck="false" value=${val} onInput=${e => edit(e.target.value)} onScroll=${e => { gut.current.scrollTop = e.target.scrollTop }}
        onKeyDown=${e => { if (e.key === 'Tab') { e.preventDefault(); const a = e.target, s = a.selectionStart; const v = val.slice(0, s) + '    ' + val.slice(a.selectionEnd); edit(v); requestAnimationFrame(() => a.setSelectionRange(s + 4, s + 4)) } }}></textarea>
    </div>
    <div class="issues">
      ${!issues.length ? html`<div class="ok">✓ Compiles. No advice.</div>` : issues.map(i => html`<div class=${i.level === 'error' ? 'e' : 'w'} onClick=${() => { if (i.file !== cur && ws.files[i.file] != null) setCur(i.file); if (i.line) setTimeout(() => goto(i.line), 30) }}>${i.level === 'error' ? '✕' : '△'} ${i.file}${i.line ? ':' + i.line : ''}  ${i.message}</div>`)}
    </div>
  </div>`
}

// ---- Connections ---------------------------------------------------------------------------------

function Connections({ keys, setKeys, close, ws }) {
  const set = (id, k, v) => { const n = { ...keys, [id]: { ...(keys[id] || {}), [k]: v } }; setKeys(n); saveKeys(n) }
  const pick = id => { const n = { ...keys, _brain: id }; setKeys(n); saveKeys(n) }
  const only = reusableOnly(keys)
  const setOnly = v => { const n = { ...keys, _prefs: { ...(keys._prefs || {}), anyLicence: !v } }; setKeys(n); saveKeys(n) }
  const brain = activeBrain(keys)
  // Null without a projector (`poly serve` alone) and on a projector too old to have a room assistant:
  // the brain is then a key kept in this browser, as it always was.
  const info = roomInfo()
  // Brain keys typed in this browser before the room had an assistant: they still work from here,
  // and one tap makes one the room's (it then lives on the projectors, not in this browser).
  const legacy = BRAINS.filter(b => connected(b.id, keys))
  const homeReach = b => b.id !== 'ollama' || (!!keys.ollama?.url && !/localhost|127\.0\.0\.1|\[::1\]/.test(keys.ollama.url))
  const adopt = async b => {
    try {
      const k = keys[b.id] || {}
      await ws.projector.assistantAdopt(b.id, k.key, k.model, k.url)
      await loadRoom(ws.projector)
      const n = { ...keys }
      delete n[b.id]
      if (n._brain === b.id) delete n._brain
      setKeys(n); saveKeys(n)
      toast(`${b.name} is now the room's assistant`)
    } catch (e) { toast(e.message, true) }
  }
  const host = location.host || '<projector>:8400'
  // Model fields: empty = the default (first suggestion, shown as placeholder); any id can be typed.
  const Field = ({ s, f }) => html`<div class="f"><label>${f.label}${f.models?.length ? html` <small>(empty = ${f.models[0]})</small>` : null}</label><input type=${f.secret ? 'password' : 'text'} autocomplete="off" list=${f.models ? 'dl-' + s.id + f.key : null} placeholder=${f.placeholder || f.models?.[0] || ''} value=${keys[s.id]?.[f.key] || ''} onChange=${e => set(s.id, f.key, e.target.value.trim())} />
    ${f.models ? html`<datalist id=${'dl-' + s.id + f.key}>${f.models.map(m => html`<option value=${m} />`)}</datalist>` : null}</div>`
  return html`<div class="scrim" onClick=${close}></div><div class="drawer">
    <header><h2>Connections</h2><button class="btn icon ghost" onClick=${close}>✕</button></header>
    <div class="body">
      ${info ? html`
      <p class="lead">The AI is the room's assistant: chosen once in Settings › Connections, used by every phone and computer of the home. Its key stays on the projectors. The asset keys below stay in this browser.</p>
      <h3 style="font-size:11px;letter-spacing:.18em;text-transform:uppercase;color:var(--dim);font-weight:500">Assistant</h3>
      <div class=${'svc roombrain' + (roomBrain() ? ' on' : '')}>
        <div class="h"><span class=${'dot' + (roomBrain() ? ' on' : '')}></span><b>${info && info.provider !== 'none' ? info.name : 'No assistant yet'}</b>
          <button class=${'btn small' + (roomBrain() ? '' : ' lit')} data-assistant onClick=${openAssistant}>${info && info.provider !== 'none' ? 'Change' : 'Choose'}</button></div>
        <p>${roomBrain() ? `In use for this room${info.model || info.model_default ? ' · ' + (info.model || info.model_default) : ''}.`
          : info && info.provider !== 'none' ? (info.key_needed && !info.key_set ? 'Its key is missing: add it in Settings › Connections.' : 'Not ready yet: check it in Settings › Connections.')
          : 'Choose one in Settings › Connections: fono in one tap when the voice is connected, or a key from OpenRouter, Groq, Claude, GPT or Gemini, or your own Ollama.'}</p>
      </div>
      ${legacy.map(b => html`<div class="svc on legacybrain">
        <div class="h"><span class="dot on"></span><b>${b.name}</b>
          ${homeReach(b) ? html`<button class="btn small lit" data-adopt=${b.id} onClick=${() => adopt(b)}>Use for the whole home</button>` : null}</div>
        <p>${homeReach(b) ? `A ${b.name} key is saved in this browser only. One tap makes it the room's assistant: it moves to the projectors and leaves this browser.` : 'Ollama on this computer: the projectors cannot reach it, so it stays a connection of this browser.'}
          ${roomBrain() ? '' : ' Until then the Studio uses it from here.'}</p>
      </div>`)}` : html`
      <p class="lead">Keys stay in this browser. They are never saved on the projectors or shared with the cluster. The AI only uses what is connected here.</p>
      <h3 style="font-size:11px;letter-spacing:.18em;text-transform:uppercase;color:var(--dim);font-weight:500">Brain · pick one</h3>
      ${BRAINS.map(s => { const on = connected(s.id, keys); return html`<div class=${'svc' + (on ? ' on' : '')}>
        <div class="h"><span class=${'dot' + (on ? ' on' : '')}></span><b>${s.name}</b>${s.free ? html`<span class="free">free</span>` : null}
          ${on ? html`<button class=${'btn small' + (brain === s.id ? ' lit' : '')} onClick=${() => pick(s.id)}>${brain === s.id ? 'In use' : 'Use'}</button>` : html`<a href=${s.url} target="_blank" rel="noopener" class="btn small ghost">Get a key ↗</a>`}</div>
        ${s.what ? html`<p>${s.what}</p>` : null}
        ${s.fields.map(f => html`<${Field} s=${s} f=${f} />`)}
      </div>` })}`}
      <h3 style="font-size:11px;letter-spacing:.18em;text-transform:uppercase;color:var(--dim);font-weight:500;margin-top:22px">Assets</h3>
      <div class=${'svc licence' + (only ? ' on' : '')}>
        <div class="h"><span class=${'dot' + (only ? ' on' : '')}></span><b>Only reusable licences</b>
          <button class=${'btn small' + (only ? ' lit' : '')} data-licence onClick=${() => setOnly(!only)}>${only ? 'On' : 'Off'}</button></div>
        <p>${only ? 'Sketchfab and Freesound only offer CC0, CC-BY and CC-BY-SA assets, so moods can be shared, edited and sold. NonCommercial and NoDerivatives assets are hidden and refused.' : 'Off: NonCommercial / NoDerivatives assets may appear. Moods using them must not be published or sold.'}</p>
      </div>
      ${SERVICES.map(s => { const on = connected(s.id, keys); return html`<div class=${'svc' + (on ? ' on' : '')}>
        <div class="h"><span class=${'dot' + (on ? ' on' : '')}></span><b>${s.name}</b>${s.free ? html`<span class="free">free</span>` : null}
          ${s.free && !s.fields.length ? html`<button class="btn small" onClick=${() => set(s.id, 'off', on)}>${on ? 'On' : 'Off'}</button>` : !on ? html`<a href=${s.url} target="_blank" rel="noopener" class="btn small ghost">Get a key ↗</a>` : null}</div>
        <p>${s.what}${s.uses ? (roomBrain()?.provider === s.uses && !keys[s.uses]?.key ? ` · uses the room's ${BRAINS.find(b => b.id === s.uses)?.name} account` : ` · uses your ${BRAINS.find(b => b.id === s.uses)?.name} key`) : ''}</p>
        ${s.fields.map(f => html`<${Field} s=${s} f=${f} />`)}
      </div>` })}
      <h3 style="font-size:11px;letter-spacing:.18em;text-transform:uppercase;color:var(--dim);font-weight:500;margin-top:22px">Use your own AI tool (MCP)</h3>
      <p class="lead">Claude Code, Claude Desktop and other MCP clients can make moods on your walls with the same tools. Create an API token in the web UI (Settings → Tokens), then:</p>
      <div class="mcp">claude mcp add --transport http polyorama http://${host}/mcp --header "Authorization: Bearer &lt;token&gt;"</div>
      ${!ws.projector ? html`<p class="lead" style="margin-top:10px">(This Studio runs on the dev server: MCP needs a projector.)</p>` : null}
    </div>
  </div>`
}

// ---- Versions ------------------------------------------------------------------------------------

function Versions({ ws, close }) {
  return html`<div class="scrim" style="background:transparent" onClick=${close}></div>
  <div class="pop" style="right:16px">${[...ws.versions].map((v, i) => ({ v, i })).reverse().map(({ v, i }) => html`<div class=${'v' + (i === ws.vi ? ' cur' : '')} onClick=${() => { ws.restore(i); close() }}>${i === ws.vi ? '●' : '○'} ${v.label}<small>${new Date(v.at).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}</small></div>`)}
  ${!ws.versions.length ? html`<div class="v" style="color:var(--dim)">No versions yet</div>` : null}</div>`
}

// ---- App -----------------------------------------------------------------------------------------

function App({ ws, deep = {} }) {
  const [, setRev] = useState(0)
  // Library › Moods opens on the library; the draft you left is one tap away (Continue). A deep
  // link to an example, a shape or a session opens that one.
  const [screen, setScreen] = useState(ws.empty || (EMBED && !deep.example && !deep.shape && !deep.session) ? 'start' : 'work')
  const [tab, setTab] = useState(deep.view || 'wall')
  const [code, setCode] = useState(deep.code === '1')
  const [drawer, setDrawer] = useState(deep.drawer || null)
  // Side panels: open on wide screens and stacked on phones; on in-between widths they start
  // folded so the stage keeps the centre (the Chat / Knobs buttons bring them back).
  const W = typeof innerWidth === 'undefined' ? 1920 : innerWidth
  const [showChat, setShowChat] = useState(deep.chat !== '0' && (W <= 980 || W > 1100))
  const [showKnobs, setShowKnobs] = useState(deep.knobs !== '0' && (W <= 980 || W > 1280))
  const [keys, setKeys] = useState(loadKeys())
  const [items, setItems] = useState([])
  const [history, setHistory] = useState([])
  const [busy, setBusy] = useState(false)
  const [fps, setFps] = useState(0)
  const [pending, setPending] = useState(null)
  const [dragAll, setDragAll] = useState(false)
  const clock = useClock()
  useEffect(() => {
    const f = () => setRev(r => r + 1)
    ws.addEventListener('change', f); ws.addEventListener('compiled', f)
    return () => { ws.removeEventListener('change', f); ws.removeEventListener('compiled', f) }
  }, [])
  // The room's assistant (Settings › Connections): asked at the start, and again when the web UI
  // around this frame says a setting or a connection changed, or this page gets the focus back.
  useEffect(() => {
    if (!ws.projector) return
    let gone = false
    const load = () => loadRoom(ws.projector).then(() => { if (!gone) setRev(r => r + 1) })
    // Shown again after a visit to another page of the web UI (the frame stays alive, hidden): ask again.
    // The first sight of the page is such a moment too, so this is also the first question.
    const seen = typeof IntersectionObserver === 'undefined' ? null : new IntersectionObserver(es => { if (es.some(e => e.isIntersecting)) load() })
    if (seen) seen.observe(document.documentElement); else load()
    const wins = [window]
    try { if (window.top !== window && window.top.location.host === location.host) wins.push(window.top) } catch (e) { /* another origin */ }
    const evs = ['polyorama-settings', 'polyorama-connections', 'focus']
    for (const w of wins) for (const e of evs) w.addEventListener(e, load)
    return () => { gone = true; seen?.disconnect(); for (const w of wins) for (const e of evs) w.removeEventListener(e, load) }
  }, [ws.projector, ws.needLogin])
  useEffect(() => {
    const k = e => {
      if (e.target.closest?.('textarea,input')) return
      if ((e.ctrlKey || e.metaKey) && e.key === 'z') { e.preventDefault(); e.shiftKey ? ws.redo() : ws.undo() }
      else if (e.key === ' ' && screen === 'work') { e.preventDefault(); clock.toggle() }
    }
    addEventListener('keydown', k)
    return () => removeEventListener('keydown', k)
  }, [screen])

  const start = ({ prompt, attachments, files }) => {
    setItems([]); setHistory([])
    if (files) { ws.replace(files, 'Opened'); ws.compile() }
    else { ws.replace({}, 'Start'); setPending({ prompt, attachments }) }
    clock.set(0)
    setScreen('work')
  }
  const follow = async id => {
    try {
      await ws.follow(id)
      setItems([]); setHistory([])
      clock.set(0)
      setScreen('work')
    } catch (e) { toast(e.message, true) }
  }
  // The address names the followed session, so a reload (or a shared link) follows it again.
  useEffect(() => {
    const id = ws.live?.id
    if (id && !location.hash.includes('session=' + id)) window.history.replaceState(null, '', '#session=' + id)
    else if (!id && location.hash.includes('session=')) window.history.replaceState(null, '', location.pathname + location.search)
  }, [ws.live?.id])
  const download = () => {
    const a = document.createElement('a')
    a.href = URL.createObjectURL(zip(ws.files))
    a.download = (ws.id || 'mood') + '.polypack'
    a.click()
  }
  const install = async () => {
    try {
      const r = await ws.projector.install(ws.files)
      if (r?.ok) toast(`Installed “${ws.name}” on every projector`)
      else toast(r?.error || r?.issues?.find(i => i.level === 'error')?.message || 'The projector did not accept it', true)
    } catch (e) { toast(e.message, true) }
  }

  const drop = async e => {
    e.preventDefault(); setDragAll(false)
    const fl = [...(e.dataTransfer?.files || [])]
    if (!fl.length) return
    const got = await readDropped(fl)
    if (got['mood.json'] && fl.some(f => /\.(polypack|zip)$/i.test(f.name))) { start({ files: got }); return }
    for (const [n, v] of Object.entries(got)) ws.setFile(n, v)
    ws.compile(); ws.snapshot('Added ' + Object.keys(got).join(', '))
    toast('Added ' + Object.keys(got).join(', '))
  }

  return html`<div onDragOver=${e => { if (screen === 'work') { e.preventDefault(); setDragAll(true) } }} onDragLeave=${e => { if (!e.relatedTarget) setDragAll(false) }} onDrop=${e => screen === 'work' && drop(e)}>
    <header class="top">
      <div class="brand" onClick=${() => setScreen('start')} title="All moods"><i></i>${EMBED ? (screen === 'work' ? '‹ Moods' : 'Moods') : html`Studio <small class="hide-narrow">Polyorama</small>`}</div>
      ${screen === 'work' ? html`<div class="moodname">· <b>${ws.name}</b></div>` : null}
      ${screen === 'work' && ws.live ? html`<span class=${'livepill' + (ws.live.closed || ws.live.error ? ' off' : '')} title=${ws.live.error || (ws.live.closed ? 'The session was closed or expired. Your copy stays here.' : `Following session ${ws.live.id} live: changes from ${who(ws.live.by)} appear here, and yours go back to it.`)}>
        <span class=${'dot' + (ws.live.closed || ws.live.error ? ' warn' : ' on')}></span>${ws.live.closed ? 'Session ended' : ws.live.error ? 'Sync problem' : 'Live'}<button title="Stop following (keep this copy)" onClick=${() => ws.unfollow()}>✕</button></span>` : null}
      <div class="spacer"></div>
      ${screen === 'work' ? html`
        <button class="btn icon ghost" title="Undo (Ctrl+Z)" disabled=${ws.vi <= 0} onClick=${() => ws.undo()}>↶</button>
        <button class="btn icon ghost" title="Redo" disabled=${ws.vi >= ws.versions.length - 1} onClick=${() => ws.redo()}>↷</button>
        <button class="btn small ghost hide-narrow" onClick=${() => setDrawer(drawer === 'versions' ? null : 'versions')}>Versions</button>
        <button class=${'btn small' + (code ? ' lit' : '')} onClick=${() => setCode(!code)}>${'</>'} Code</button>
        <button class="btn small hide-narrow" onClick=${download}>Download</button>
        ${ws.projector ? html`<button class="btn small primary" disabled=${!ws.result.ok} onClick=${install}>Install</button>` : null}` : null}
      <button class="btn small ghost" onClick=${() => setDrawer('connections')} title="Connections">
        <span class=${'dot' + (activeBrain(keys) ? ' on' : '')}></span><span class="hide-narrow">${roomBrain() ? roomInfo().name : 'Connections'}</span></button>
      <div class="unit">${ws.projector ? html`<span class=${'dot' + (ws.needLogin ? ' warn' : ' on')}></span><span>${ws.needLogin ? 'sign in' : ws.info?.unit || 'projector'}</span>` : html`<span class="dot"></span><span>dev</span>`}</div>
    </header>
    ${ws.needLogin ? html`<div class="warnbar" style="position:fixed;top:64px;left:50%;transform:translateX(-50%);z-index:21">Sign in to the projector to try and install moods. <a class="btn small" href="/" target="_top">Open the web UI</a></div>` : null}

    ${screen === 'start' ? html`<${Start} ws=${ws} keys=${keys} onStart=${start} onFollow=${follow} openConnections=${() => setDrawer('connections')} onResume=${() => setScreen('work')} />` : html`
    <main class=${'ws' + (showChat ? '' : ' nochat') + (showKnobs ? '' : ' noknobs')}>
      <${Chat} ws=${ws} keys=${keys} items=${items} setItems=${setItems} history=${history} setHistory=${setHistory} busy=${busy} setBusy=${setBusy}
        openConnections=${() => setDrawer('connections')} pending=${pending} clearPending=${() => setPending(null)} />
      <section class="stage">
        <div class="stagebar">
          <button class=${'btn small' + (showChat ? ' lit' : '')} title="Show or hide the AI chat" onClick=${() => setShowChat(!showChat)}>Chat</button>
          <div class="seg">${['wall', 'room', 'live'].map(t => html`<button class=${tab === t ? 'on' : ''} onClick=${() => setTab(t)}>${{ wall: 'Walls', room: 'Room', live: 'Live' }[t]}</button>`)}</div>
          <div class="spacer"></div>
          <div class="seg" title="How many walls">${[1, 2, 3, 4, 5, 6].map(n => html`<button class=${ws.walls === n ? 'on' : ''} onClick=${() => ws.setWalls(n)}>${n}</button>`)}</div>
          <div class="seg" title="Projector panel">${['1280x720', '1920x1080'].map(p => html`<button class=${ws.panel === p ? 'on' : ''} onClick=${() => { ws.panel = p; ws.emit() }}>${p === '1280x720' ? '720p' : '1080p'}</button>`)}</div>
          <button class=${'btn small' + (showKnobs ? ' lit' : '')} title="Show or hide knobs, look and health" onClick=${() => setShowKnobs(!showKnobs)}>Knobs</button>
        </div>
        ${tab === 'wall' ? html`<${WallView} key=${'w' + ws.walls + ws.panel} ws=${ws} clock=${clock} onFps=${setFps} />`
          : tab === 'room' ? html`<${RoomView} key=${'r' + ws.walls} ws=${ws} clock=${clock} />`
          : html`<${LiveView} ws=${ws} toast=${toast} />`}
        ${!code && ws.result.issues.some(i => i.level === 'error') && !busy ? html`<div class="overlaymsg" style="cursor:pointer" onClick=${() => setCode(true)}>${ws.result.issues.filter(i => i.level === 'error').slice(0, 4).map(i => `${i.file}${i.line ? ':' + i.line : ''}  ${i.message}`).join('\n')}\n(the stage keeps the last version that worked; click to open the code)</div>` : null}
        ${busy ? html`<div class="busy"><div class="thinking"><i></i><i></i><i></i></div>Designing</div>` : null}
        ${code ? html`<${Code} ws=${ws} close=${() => setCode(false)} />` : null}
      </section>
      <${Knobs} ws=${ws} fps=${fps} onCode=${() => setCode(true)} />
      <footer class="timeline">
        <button class="btn icon" title="Play / pause (space)" onClick=${() => clock.toggle()}>${clock.playing ? '❚❚' : '▶'}</button>
        <span class="t">${fmtT(clock.t)}</span>
        <input type="range" min="0" max="1800" step="1" value=${Math.min(1800, clock.t)} onInput=${e => clock.set(+e.target.value)} title="Moods change over minutes: scrub to see later" />
        <div class="seg">${[1, 10, 60].map(s => html`<button class=${clock.speed === s ? 'on' : ''} onClick=${() => clock.setSpeed(s)}>${s}×</button>`)}</div>
        <button class="btn small ghost" title="Another random layout" onClick=${() => { ws.seed = Math.floor(Math.random() * 1000); ws.emit() }}>Seed ${ws.seed}</button>
      </footer>
    </main>`}
    ${drawer === 'connections' ? html`<${Connections} keys=${keys} setKeys=${setKeys} ws=${ws} close=${() => setDrawer(null)} />` : null}
    ${drawer === 'versions' ? html`<${Versions} ws=${ws} close=${() => setDrawer(null)} />` : null}
    ${dragAll ? html`<div class="dropall">Drop images, sounds or a .polypack</div>` : null}
  </div>`
}

const EMBED = new URLSearchParams(location.search).get('embed') === '1'
if (EMBED) document.documentElement.classList.add('embed')

// Re-render the timeline label while playing (cheap: 4 Hz).
setInterval(() => document.querySelector('.timeline .t') && window.__studioTick?.(), 250)

;(async () => {
  try {
    const ws = await new Workspace().init()
    window.__studio = ws // tests and power users
    // Deep links: #example=<id>&walls=3&view=wall|room|live&code=1&drawer=connections, #session=<id>
    const deep = Object.fromEntries(new URLSearchParams(location.hash.slice(1)))
    let bootErr = null
    if (deep.session) { try { await ws.follow(deep.session) } catch (e) { bootErr = `Session ${deep.session}: ${e.message}` } }
    else if (deep.example) ws.replace((await packFromExample(deep.example)).files, 'Opened ' + deep.example)
    else if (deep.shape) ws.replace((await loadShape(deep.shape)).files, 'Opened shape ' + deep.shape)
    if (deep.walls) ws.setWalls(+deep.walls)
    const root = document.getElementById('app')
    root.innerHTML = ''
    function Root() { const [, f] = useState(0); window.__studioTick = () => f(x => x + 1); return html`<${App} ws=${ws} deep=${deep} />` }
    render(html`<${Root} />`, root)
    if (!ws.empty) await ws.compile()
    if (bootErr) toast(bootErr, true)
    window.__studioReady = true
  } catch (e) {
    document.getElementById('app').innerHTML = `<div class="boot" style="color:#ff8b80;letter-spacing:0;text-transform:none;font-size:14px">Studio failed to start: ${String(e.message).replace(/</g, '&lt;')}</div>`
  }
})()
