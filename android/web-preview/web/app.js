// Polyorama engine preview: wires the wasm builds of :synth (AudioWorklet), :musicviz and
// :audiofeatures (main thread) together, like an app module does on the projector.
// URL options (for headless checks): ?autostart=1&demo=1&mic=1&preset=<name>&quality=0.5&keep=1
'use strict';
const $ = (id) => document.getElementById(id);
const Q = new URLSearchParams(location.search);
const OUT_W = 1280, OUT_H = 720; // the projector's output size

const pv = (window.pv = {
  media: null, ctx: null, synth: null, afx: 0, presets: [], presetIdx: -1, frames: 0,
  renderMs: 0, fps: 0, loadMs: 0, lastError: '', synthReady: false, synthStats: null,
  events: [], onsets: 0, beats: 0, notes: [], pcmChunks: 0, micOn: false,
});

function status(s) { $('status').textContent = s; }

// ---------------- media module (projectM + aubio) ----------------
let pcmPtr = 0, monoPtr = 0, strPtr = 0, strCap = 0;

function cstr(M, s) {
  const n = M.lengthBytesUTF8(s) + 1;
  if (n > strCap) { if (strPtr) M._free(strPtr); strCap = Math.max(n, 65536); strPtr = M._malloc(strCap); }
  M.stringToUTF8(s, strPtr, n);
  return strPtr;
}

function renderSize() {
  const s = parseFloat($('quality').value);
  return [Math.round(OUT_W * s), Math.round(OUT_H * s)];
}

async function initMedia() {
  const M = await createPolyMedia({ canvas: $('viz') });
  const [rw, rh] = renderSize();
  const r = M._viz_create(cstr(M, '#viz'), rw, rh, OUT_W, OUT_H, 32, 24, 30, Q.get('keep') === '1' ? 1 : 0);
  if (r !== 0) throw new Error('WebGL2/projectM init failed (' + r + ')');
  pcmPtr = M._malloc(4096 * 4);
  monoPtr = M._malloc(4096 * 4);
  pv.afx = M._afxw_new(48000);
  pv.media = M;
}

// ---------------- presets (served by serve.py from a host directory) ----------------
async function loadPresetList() {
  try {
    const r = await fetch('presets/index.json');
    pv.presets = r.ok ? await r.json() : [];
  } catch (e) { pv.presets = []; }
  const sel = $('preset');
  sel.innerHTML = '';
  if (!pv.presets.length) {
    sel.innerHTML = '<option>(no presets: run serve.py with a preset directory)</option>';
    return;
  }
  pv.presets.forEach((p, i) => { const o = document.createElement('option'); o.value = i; o.textContent = p.replace(/\.milk$/, ''); sel.appendChild(o); });
}

async function loadPreset(i, smooth = true) {
  if (!pv.presets.length || !pv.media) return;
  i = ((i % pv.presets.length) + pv.presets.length) % pv.presets.length;
  pv.presetIdx = i;
  $('preset').value = i;
  const name = pv.presets[i];
  const text = await (await fetch('presets/' + name.split('/').map(encodeURIComponent).join('/'))).text();
  const M = pv.media;
  const t0 = performance.now();
  const r = M._viz_load_preset(cstr(M, text), smooth ? 1 : 0);
  pv.loadMs = performance.now() - t0;
  pv.lastError = r === 0 ? '' : M.UTF8ToString(M._viz_last_error());
  if (r !== 0) console.warn('preset failed', name, pv.lastError);
  lastSwitch = performance.now();
}

// ---------------- render loop (30 fps cap like Visualizer's FramePacer) ----------------
let lastFrame = 0, lastSwitch = 0, fpsT0 = 0, fpsN = 0;
function frame(t) {
  requestAnimationFrame(frame);
  const M = pv.media;
  if (!M) return;
  const cap = parseInt($('fps').value, 10);
  if (t - lastFrame < 1000 / cap - 2) return;
  lastFrame = t;
  const t0 = performance.now();
  M._viz_render();
  const dt = performance.now() - t0;
  pv.renderMs = pv.renderMs ? pv.renderMs * 0.9 + dt * 0.1 : dt;
  pv.frames++;
  fpsN++;
  if (t - fpsT0 >= 1000) { pv.fps = (fpsN * 1000) / (t - fpsT0); fpsT0 = t; fpsN = 0; }
  const auto = parseInt($('auto').value, 10);
  if (auto && pv.presets.length && t - lastSwitch > auto * 1000) loadPreset(pv.presetIdx + 1);
  const [rw, rh] = renderSize();
  $('vizinfo').textContent = `${pv.fps.toFixed(0)} fps  cpu ${pv.renderMs.toFixed(1)} ms  ${rw}x${rh}->${OUT_W}x${OUT_H}` +
    (pv.lastError ? '  preset error: ' + pv.lastError.slice(0, 80) : '');
}

// ---------------- audio ----------------
async function startAudio() {
  if (pv.ctx) { pv.ctx.resume(); return; }
  const ctx = new AudioContext({ sampleRate: 48000, latencyHint: 'interactive' });
  pv.ctx = ctx;
  const wasm = await (await fetch('polysynth.wasm')).arrayBuffer();
  await ctx.audioWorklet.addModule('synth-worklet.js');
  await ctx.audioWorklet.addModule('tap-worklet.js');
  const node = new AudioWorkletNode(ctx, 'polysynth', {
    numberOfInputs: 0, numberOfOutputs: 1, outputChannelCount: [2],
    processorOptions: { wasm, voices: 16 },
  });
  node.port.onmessage = (e) => onSynthMessage(e.data);
  node.connect(ctx.destination);
  pv.synth = node;
  await ctx.resume();
  $('start').textContent = ctx.state === 'running' ? 'Audio on' : 'Resume audio';
  setInterval(() => node.port.postMessage({ stats: true }), 1000);
}

function onSynthMessage(m) {
  if (m.ready) {
    pv.synthReady = true;
    status(`Synth ready (${m.rate} Hz, 128-frame blocks).`);
    setPatch();
    send('V' + $('vol').value + 'Z');
    if (Q.get('demo') === '1') toggleDemo();
  } else if (m.error) {
    status('Synth error: ' + m.error);
    console.error('synth', m.error);
  } else if (m.pcm) {
    pv.pcmChunks++;
    if ($('vizsrc').value === 'synth') feedViz(m.pcm, 2);
    if ($('afxsrc').value === 'synth') feedAfx(m.pcm, 2);
  } else if (m.stats) {
    pv.synthStats = m.stats;
  }
}

function send(wire) { if (pv.synth) pv.synth.port.postMessage({ wire }); }

function feedViz(chunk, channels) {
  const M = pv.media;
  if (!M) return;
  const frames = chunk.length / channels;
  if (channels === 2) M.HEAPF32.set(chunk, pcmPtr >> 2);
  else { const H = M.HEAPF32, b = pcmPtr >> 2; for (let i = 0; i < frames; i++) H[b + 2 * i] = H[b + 2 * i + 1] = chunk[i]; }
  M._viz_pcm(pcmPtr, frames);
}

const NOTE_NAMES = ['C', 'C#', 'D', 'D#', 'E', 'F', 'F#', 'G', 'G#', 'A', 'A#', 'B'];
const noteName = (n) => NOTE_NAMES[((n % 12) + 12) % 12] + (Math.floor(n / 12) - 1);

function feedAfx(chunk, channels) {
  const M = pv.media;
  if (!M || !pv.afx) return;
  const frames = chunk.length / channels;
  const H = M.HEAPF32, b = monoPtr >> 2;
  if (channels === 2) for (let i = 0; i < frames; i++) H[b + i] = 0.5 * (chunk[2 * i] + chunk[2 * i + 1]);
  else H.set(chunk, b);
  const k = M._afxw_process(pv.afx, monoPtr, frames);
  const E = M.HEAPF64, e = M._afxw_events() >> 3;
  for (let i = 0; i < k; i++) {
    const kind = E[e + 4 * i], pos = E[e + 4 * i + 1], a = E[e + 4 * i + 2], bb = E[e + 4 * i + 3];
    const t = (pos / 48000).toFixed(2) + 's';
    if (kind === 1) { pv.onsets++; flash('onset'); log(`${t} onset ${a.toFixed(2)}`); }
    else if (kind === 2) { pv.beats++; flash('beat'); log(`${t} beat ${a.toFixed(1)} bpm`); }
    else if (kind === 3) { pv.notes.push(a); log(`${t} note on ${noteName(a)} (${a}) vel ${bb.toFixed(0)}`); }
    else if (kind === 4) { log(`${t} note off ${noteName(a)}`); }
  }
  const s = M._afxw_state(pv.afx) >> 3;
  const bpm = E[s], pitch = E[s + 2], pconf = E[s + 3], lvl = E[s + 4];
  $('bpm').textContent = bpm > 0 ? bpm.toFixed(1) : '--';
  if (pitch > 0 && pconf > 0.8) {
    const midi = 69 + 12 * Math.log2(pitch / 440);
    $('pitch').textContent = noteName(Math.round(midi));
    $('pitchhz').textContent = pitch.toFixed(1) + ' Hz';
  }
  const pct = isFinite(lvl) ? Math.max(0, Math.min(100, ((lvl + 70) / 70) * 100)) : 0;
  $('lvl').style.width = pct + '%';
  $('lvltxt').textContent = isFinite(lvl) ? lvl.toFixed(0) + ' dB' : '-inf dB';
  pv.level = lvl; pv.bpm = bpm; pv.pitch = pitch;
}

function log(s) {
  pv.events.push(s);
  if (pv.events.length > 200) pv.events.splice(0, 100);
  $('events').textContent = pv.events.slice(-8).join('\n');
}
function flash(id) { const el = $(id); el.classList.add('hit'); setTimeout(() => el.classList.remove('hit'), 90); }

async function enableMic() {
  if (pv.micOn) return;
  await startAudio();
  const stream = await navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: false, noiseSuppression: false, autoGainControl: false } });
  const src = pv.ctx.createMediaStreamSource(stream);
  const tap = new AudioWorkletNode(pv.ctx, 'tap', { numberOfInputs: 1, numberOfOutputs: 1, outputChannelCount: [1] });
  tap.port.onmessage = (e) => {
    if ($('vizsrc').value === 'mic') feedViz(e.data, 1);
    if ($('afxsrc').value === 'mic') feedAfx(e.data, 1);
  };
  src.connect(tap);
  const mute = pv.ctx.createGain(); mute.gain.value = 0; // keeps the tap pulled, plays nothing
  tap.connect(mute).connect(pv.ctx.destination);
  pv.micOn = true;
  $('mic').textContent = 'Microphone on';
  $('mic').classList.add('on');
  $('afxsrc').value = 'mic';
}

// ---------------- synth UI ----------------
function buildPatches() {
  const sel = $('patch');
  const add = (label, from, to, fmt) => {
    const g = document.createElement('optgroup'); g.label = label;
    for (let i = from; i <= to; i++) { const o = document.createElement('option'); o.value = i; o.textContent = fmt(i); g.appendChild(o); }
    sel.appendChild(g);
  };
  add('Piano', 256, 256, () => 'Piano (256)');
  add('Juno-6 (0-127)', 0, 127, (i) => 'Juno ' + i);
  add('DX7 (128-255)', 128, 255, (i) => 'DX7 ' + (i - 128) + ' (' + i + ')');
  sel.value = 256;
}
function setPatch() { send('i1iv8K' + $('patch').value + 'Z'); }

let octave = 4;
const held = new Map(); // midi -> source
function noteOn(n, src) {
  if (held.has(n)) return;
  held.set(n, src);
  send(`i1n${n}l${$('vel').value}Z`);
  keyEl(n, true);
}
function noteOff(n) {
  if (!held.has(n)) return;
  held.delete(n);
  send(`i1n${n}l0Z`);
  keyEl(n, false);
}
function keyEl(n, down) { const el = document.querySelector(`.key[data-n="${n}"]`); if (el) el.classList.toggle('down', down); }

function buildKeys() {
  const box = $('keys');
  box.innerHTML = '';
  const base = 12 * (octave + 1);
  const whites = [0, 2, 4, 5, 7, 9, 11], blacks = { 1: 0, 3: 1, 6: 3, 8: 4, 10: 5 };
  const nW = 15, w = 100 / nW;
  for (let i = 0; i < nW; i++) {
    const n = base + 12 * Math.floor(i / 7) + whites[i % 7];
    const k = document.createElement('div');
    k.className = 'key w'; k.dataset.n = n; k.style.left = i * w + '%'; k.style.width = w + '%';
    if (n % 12 === 0) k.innerHTML = `<span>${noteName(n)}</span>`;
    box.appendChild(k);
  }
  for (let o = 0; o < 2; o++) for (const [semi, wi] of Object.entries(blacks)) {
    const n = base + 12 * o + parseInt(semi, 10);
    const k = document.createElement('div');
    k.className = 'key b'; k.dataset.n = n; k.style.left = (o * 7 + wi + 0.68) * w + '%'; k.style.width = w * 0.64 + '%';
    box.appendChild(k);
  }
  $('oct').textContent = octave;
}
function setupKeyPointer() {
  const box = $('keys');
  const ptr = new Map();
  const at = (e) => { const el = document.elementFromPoint(e.clientX, e.clientY); return el && el.dataset && el.dataset.n ? parseInt(el.dataset.n, 10) : null; };
  box.addEventListener('pointerdown', async (e) => { await startAudio(); box.setPointerCapture(e.pointerId); const n = at(e); if (n != null) { ptr.set(e.pointerId, n); noteOn(n, 'ptr'); } });
  box.addEventListener('pointermove', (e) => { if (!ptr.has(e.pointerId)) return; const n = at(e), o = ptr.get(e.pointerId); if (n != null && n !== o) { noteOff(o); noteOn(n, 'ptr'); ptr.set(e.pointerId, n); } });
  const up = (e) => { if (ptr.has(e.pointerId)) { noteOff(ptr.get(e.pointerId)); ptr.delete(e.pointerId); } };
  box.addEventListener('pointerup', up); box.addEventListener('pointercancel', up);
}

const KEYMAP = 'awsedftgyhujkolp;';
const DRUMS = [[36, 'Kick'], [38, 'Snare'], [42, 'Hat'], [46, 'Open hat'], [45, 'Low tom'], [48, 'Hi tom'], [49, 'Crash'], [51, 'Ride']];
function drum(i) {
  const [n] = DRUMS[i];
  send(`i10n${n}l${$('vel').value}Z`);
  const b = $('pads').children[i]; b.classList.add('hit'); setTimeout(() => b.classList.remove('hit'), 100);
}
function buildPads() {
  DRUMS.forEach(([, name], i) => {
    const b = document.createElement('button'); b.textContent = `${i + 1} ${name}`;
    b.addEventListener('pointerdown', async () => { await startAudio(); drum(i); });
    $('pads').appendChild(b);
  });
}
function setupKeyboard() {
  window.addEventListener('keydown', async (e) => {
    if (e.repeat || e.target.tagName === 'SELECT' || e.target.tagName === 'INPUT') return;
    const k = e.key.toLowerCase();
    const i = KEYMAP.indexOf(k);
    if (i >= 0) { await startAudio(); noteOn(12 * (octave + 1) + i, 'kbd'); }
    else if (k >= '1' && k <= '8') { await startAudio(); drum(k.charCodeAt(0) - 49); }
    else if (k === 'z') { octave = Math.max(1, octave - 1); buildKeys(); }
    else if (k === 'x') { octave = Math.min(7, octave + 1); buildKeys(); }
  });
  window.addEventListener('keyup', (e) => {
    const i = KEYMAP.indexOf(e.key.toLowerCase());
    if (i >= 0) noteOff(12 * (octave + 1) + i);
  });
}

// Demo: a 120 BPM loop (arpeggio + drums), timed by the page (no sample-exact scheduling here).
let demoTimer = 0, demoStep = 0;
function toggleDemo() {
  if (demoTimer) { clearInterval(demoTimer); demoTimer = 0; $('demo').classList.remove('on'); panic(); return; }
  $('demo').classList.add('on');
  const chords = [[57, 60, 64], [53, 57, 60], [48, 52, 55], [55, 59, 62]]; // Am F C G
  demoStep = 0;
  demoTimer = setInterval(() => {
    const s = demoStep++ % 64, ch = chords[Math.floor(s / 16)], v = $('vel').value;
    const n = ch[s % 3] + (s % 8 >= 4 ? 12 : 0);
    send(`i1n${n}l${v}Z`);
    setTimeout(() => send(`i1n${n}l0Z`), 110);
    if (s % 4 === 0) send(`i10n36l${v}Z`);
    if (s % 8 === 4) send(`i10n38l${v}Z`);
    if (s % 2 === 1) send(`i10n42l${(v * 0.6).toFixed(2)}Z`);
  }, 125);
}
function panic() {
  for (const n of [...held.keys()]) noteOff(n);
  for (let n = 24; n < 109; n++) send(`i1n${n}l0Z`);
}

function updateStats() {
  const s = pv.synthStats;
  const c = pv.ctx;
  $('stats').textContent = [
    `audio      ${c ? c.state + ', ' + c.sampleRate + ' Hz, base latency ' + (c.baseLatency * 1000).toFixed(1) + ' ms' + (c.outputLatency ? ', output ' + (c.outputLatency * 1000).toFixed(1) + ' ms' : '') : 'not started'}`,
    `synth      ${s ? `load ${(s.loadAvg * 100).toFixed(1)}% (max ${(s.loadMax * 100).toFixed(0)}%), clock ${(s.clockMs / 1000).toFixed(1)} s, drops ${s.drops}, oom ${s.oom}` : '-'}`,
    `visuals    ${pv.fps.toFixed(1)} fps, cpu ${pv.renderMs.toFixed(1)} ms/frame, preset load ${pv.loadMs.toFixed(0)} ms`,
    `presets    ${pv.presets.length}${pv.presetIdx >= 0 ? ', #' + pv.presetIdx : ''}`,
    `analysis   ${pv.onsets} onsets, ${pv.beats} beats, ${pv.notes.length} notes`,
  ].join('\n');
}

// ---------------- boot ----------------
async function main() {
  buildPatches(); buildKeys(); buildPads(); setupKeyPointer(); setupKeyboard();
  $('start').onclick = () => startAudio().catch((e) => status('Audio failed: ' + e));
  $('patch').onchange = setPatch;
  $('vol').oninput = () => send('V' + $('vol').value + 'Z');
  $('octdn').onclick = () => { octave = Math.max(1, octave - 1); buildKeys(); };
  $('octup').onclick = () => { octave = Math.min(7, octave + 1); buildKeys(); };
  $('demo').onclick = async () => { await startAudio(); toggleDemo(); };
  $('panic').onclick = panic;
  $('mic').onclick = () => enableMic().catch((e) => status('Microphone failed: ' + e));
  $('prev').onclick = () => loadPreset(pv.presetIdx - 1);
  $('next').onclick = () => loadPreset(pv.presetIdx + 1);
  $('rand').onclick = () => loadPreset(Math.floor(Math.random() * pv.presets.length));
  $('preset').onchange = () => loadPreset(parseInt($('preset').value, 10));
  $('quality').onchange = () => { const [rw, rh] = renderSize(); pv.media && pv.media._viz_set_size(rw, rh, OUT_W, OUT_H); };
  if (Q.get('quality')) $('quality').value = Q.get('quality');
  try {
    await initMedia();
  } catch (e) {
    status('Visuals unavailable: ' + e.message);
    console.error(e);
  }
  await loadPresetList();
  if (pv.presets.length) {
    const want = Q.get('preset');
    const i = want ? pv.presets.findIndex((p) => p.includes(want)) : 0;
    await loadPreset(i >= 0 ? i : 0, false);
  }
  requestAnimationFrame(frame);
  setInterval(updateStats, 500);
  if (!pv.ctx) status(`Engines loaded (${pv.presets.length} presets). Press "Start audio" or play a key.`);
  if (Q.get('autostart') === '1') startAudio().catch((e) => status('Audio failed: ' + e));
  if (Q.get('mic') === '1') enableMic().catch((e) => status('Microphone failed: ' + e));
  pv.booted = true;
}
main();
