'use strict';
(() => {
  if (!Element.prototype.replaceChildren) Element.prototype.replaceChildren = function (...nodes) { while (this.firstChild) this.removeChild(this.firstChild); nodes.forEach(n => this.appendChild(n)); };
  const local = !!window.PolyoramaInstrument;
  // Native bridge is installed only on the trusted, network-blocked APK page.
  const fetch = async (path, options = {}) => {
    if (local && path.startsWith('/api/instrument')) {
      const reply = JSON.parse(window.PolyoramaInstrument.request(options.method || 'GET', path, String(options.body || '')));
      return { ok: reply.status === 200, json: async () => reply.data };
    }
    return window.fetch(path, options);
  };
  const $ = id => document.getElementById(id);
  let octave = 4, noteLength = 24, shapeTab = 'sound';
  let state, part = 0, view = location.hash === '#tests' ? 'tests' : 'jam', bar = 0, token = localStorage.getItem('polyorama.session') || '', dictionary = {}, ready = false, pollBusy = false;
  const source = 'touch:' + (sessionStorage.instrumentSurface || (sessionStorage.instrumentSurface = Math.random().toString(36).slice(2)));
  const targetUnit = new URLSearchParams(location.search).get('unit');
  const endpoint = path => targetUnit ? '/api/u/' + encodeURIComponent(targetUnit) + path : path;
  const colors = ['#3fd8e8', '#ffb54a', '#ff5ca8', '#a6e86b']; // Design.accent(0..3), wall design source of truth.
  const partKeys = ['drums', 'bass', 'chords', 'lead'];
  const pitches = [36, 38, 42, 46, 39, 45, 49, 51];
  const melodic = [48, 50, 52, 55, 57, 60, 62, 64];
  const defaults = { attack: .015, decay: .22, sustain: .65, release: .35, cutoff: .8, resonance: .15, lfo_rate: .35, lfo_depth: 0, eq_low: .5, eq_mid: .5, eq_high: .5, level: .65, pan: .5, drive: 0, chorus: 0, delay: 0, feedback: .3, reverb: .12, azimuth: .5 };
  const paramKeys = Object.keys(defaults);
  const t = key => dictionary['instrument_' + key] || key;
  const text = (tag, str, cls) => { const n = document.createElement(tag); n.textContent = str; if (cls) n.className = cls; return n; };
  let queue = Promise.resolve(), signature = '', previousRevision = -1;
  const pressed = new Map();
  function headers() { return token ? { Authorization: 'Bearer ' + token } : {}; }
  async function request(action, args = {}) {
    const body = new URLSearchParams(Object.assign({ action, source, part: String(part) }, args));
    const response = await fetch(endpoint('/api/instrument'), { method: 'POST', headers: Object.assign({ 'Content-Type': 'application/x-www-form-urlencoded' }, headers()), body: body.toString(), credentials: 'same-origin' });
    const data = await response.json();
    if (!response.ok || data.ok === false) throw new Error(data.error || t('unavailable'));
    return data;
  }
  function command(action, args = {}) {
    const current = Object.assign({ part: String(part) }, args);
    queue = queue.catch(() => {}).then(() => request(action, current)).then(data => { state = data; receivedAt = performance.now(); render(); return data; }).catch(e => { $('message').textContent = e.message; return null; });
    return queue;
  }
  function button(label, fn, active = false) { const b = text('button', label); b.type = 'button'; b.classList.toggle('active', active); b.onclick = fn; return b; }
  const value = key => state.session.parts[part].parameters[key] === undefined ? defaults[key] : state.session.parts[part].parameters[key];
  function select(p) { releaseAll(); part = p; signature = ''; command('select', { part: p }); }
  function setView(v) { view = v; signature = ''; if (['jam', 'compose', 'shape'].includes(v)) command('view', { view: v }); else render(); }
  function releaseAll() { for (const [pointer, p] of pressed) { command('note', { pitch: p.pitch, velocity: 0, part: p.part }); pressed.delete(pointer); } }
  function pads() {
    $('pads').replaceChildren();
    const notes = part === 0 ? pitches : melodic;
    notes.forEach((pitch, i) => {
      const b = button(part === 0 ? [t('kick'), t('snare'), t('hat'), t('open_hat'), t('clap'), t('tom'), t('crash'), t('ride')][i] : ['C', 'D', 'E', 'G', 'A', 'C', 'D', 'E'][i], () => {});
      b.className = 'pad'; b.setAttribute('aria-label', t('play') + ' ' + pitch);
      b.onpointerdown = e => { e.preventDefault(); b.setPointerCapture(e.pointerId); pressed.set(e.pointerId, { pitch, part }); b.classList.add('held'); command('note', { pitch, velocity: $('velocity').value, part }); };
      const up = e => { const n = pressed.get(e.pointerId); if (!n) return; pressed.delete(e.pointerId); b.classList.remove('held'); command('note', { pitch: n.pitch, velocity: 0, part: n.part }); };
      b.onpointerup = up; b.onpointercancel = up; b.onlostpointercapture = up;
      $('pads').append(b);
    });
  }
  function slider(key, container) {
    const label = text('label', '', 'parameter'); const title = text('span', t(key)); const out = text('output', ''); title.append(out);
    const input = document.createElement('input'); input.type = 'range'; input.min = 0; input.max = 1; input.step = .005; input.value = value(key); input.dataset.parameter = key;
    const show = v => { out.textContent = ['attack', 'decay', 'release'].includes(key) ? ((.005 * Math.pow(1000, v)).toFixed(2) + ' s') : key === 'lfo_rate' ? (.05 * Math.pow(400, v)).toFixed(2) + ' Hz' : key.startsWith('eq_') ? ((v - .5) * 24).toFixed(1) + ' dB' : Math.round(v * 100) + '%'; };
    show(+input.value);
    let pending, timer;
    input.oninput = () => { show(+input.value); pending = input.value; if (!timer) timer = setTimeout(() => { timer = null; command('parameter', { parameter: key, value: pending }); }, 60); };
    input.onchange = () => { if (timer) clearTimeout(timer); timer = null; command('parameter', { parameter: key, value: input.value }); };
    input.onfocus = () => { const hint = $('parameterHint'); if (hint) hint.textContent = dictionary['instrument_help_' + key] || ''; };
    label.append(title, input); container.append(label);
  }
  function shape(root) {
    const s = state.session.parts[part];
    const patches = document.createElement('select'); patches.setAttribute('aria-label', t('sound'));
    (part === 0 ? [[258, 'drums']] : [[0, 'subtractive'], [4, 'strings_sound'], [7, 'pluck'], [128, 'fm'], [256, 'piano']]).forEach(([id, name]) => { const o = text('option', t(name)); o.value = id; o.selected = s.patch === id; patches.append(o); });
    patches.onchange = () => command('patch', { patch: patches.value }); root.append(patches);
    if (s.patch < 128) {
      const a = .005 * Math.pow(1000, value('attack')), d = .005 * Math.pow(1000, value('decay')), r = .005 * Math.pow(1000, value('release')), total = a + d + 1 + r;
      const x1 = 20 + a / total * 940, x2 = x1 + d / total * 940, x3 = x2 + 940 / total, y = 150 - value('sustain') * 120;
      const box = document.createElement('div'); box.innerHTML = '<svg class="envelope" viewBox="0 0 1000 180" role="img" aria-label="' + t('envelope') + '"><line class="axis" x1="20" y1="150" x2="980" y2="150"/><path d="M20 150 L' + x1 + ' 30 L' + x2 + ' ' + y + ' L' + x3 + ' ' + y + ' L960 150"/></svg>'; root.append(box);
    } else root.append(text('p', t('engine_envelope'), 'muted'));
    const tabs = text('div', '', 'toolbar'); ['sound', 'effects', 'output'].forEach(tab => tabs.append(button(t(tab), () => { shapeTab = tab; signature = ''; render(); }, shapeTab === tab))); root.append(tabs);
    const hint = text('p', '', 'muted'); hint.id = 'parameterHint'; root.append(hint);
    const parameters = text('div', '', 'parameters'); root.append(parameters);
    const soundKeys = ['attack', 'decay', 'sustain', 'release', 'cutoff', 'resonance', 'lfo_rate', 'lfo_depth'];
    const outputKeys = ['level', 'pan', 'azimuth'];
    const keys = shapeTab === 'sound' ? (s.patch < 128 ? soundKeys : outputKeys) : shapeTab === 'output' ? outputKeys : paramKeys.filter(key => !soundKeys.includes(key) && !outputKeys.includes(key));
    keys.forEach(key => slider(key, parameters));
  }
  function jam(root) {
    state.session.patterns[state.pattern].clips.forEach((clip, p) => {
      const row = text('div', '', 'track'); row.style.setProperty('--part', colors[p]); row.append(button(t(partKeys[p]), () => select(p), p === part));
      const phrase = text('div', '', 'phrase'); const ticks = state.session.patterns[state.pattern].bars * 384;
      clip.notes.forEach(n => { const note = text('i', '', 'note'); note.style.left = (n[0] / ticks * 100) + '%'; note.style.width = Math.max(.3, n[1] / ticks * 100) + '%'; phrase.append(note); });
      phrase.append(text('i', '', 'playhead')); row.append(phrase); root.append(row);
    });
    const tools = text('div', '', 'toolbar'); tools.append(button(t('mute'), () => command('mute'), state.session.parts[part].muted), button(t('solo'), () => command('solo'), state.session.parts[part].solo), button(t('shape'), () => setView('shape'))); root.append(tools);
    root.append(text('p', t('capture_hint'), 'muted'));
  }
  function compose(root) {
    const pattern = state.session.patterns[state.pattern]; bar = Math.min(bar, pattern.bars - 1);
    const header = text('div', '', 'stephead');
    header.append(button('‹', () => { bar = (bar + pattern.bars - 1) % pattern.bars; signature = ''; render(); }), text('span', t('bars') + ' ' + (bar + 1) + ' / ' + pattern.bars), button('›', () => { bar = (bar + 1) % pattern.bars; signature = ''; render(); })); root.append(header);
    const oct = document.createElement('select'); oct.setAttribute('aria-label', t('octave'));
    for (let i = 0; i <= 10; i++) { const o = text('option', t('octave') + ' ' + (i - 1)); o.value = i; oct.append(o); } oct.value = octave;
    oct.onchange = () => { octave = +oct.value; signature = ''; render(); }; header.append(oct);
    const len = document.createElement('select'); len.setAttribute('aria-label', t('note_length'));
    [12, 24, 48, 96, 192, 384].forEach(n => { const o = text('option', n < 96 ? '1/' + (384 / n) : (n / 96) + ' ♩'); o.value = n; len.append(o); }); len.value = noteLength;
    len.onchange = () => { noteLength = +len.value; }; header.append(len);
    const rows = part === 0 ? [42, 39, 38, 36] : Array.from({ length: 12 }, (_, i) => octave * 12 + 11 - i).filter(n => n <= 127);
    const pitchesBox = text('div', '', 'pitches');
    rows.forEach(pitch => {
      const grid = text('div', '', 'stepgrid'); grid.setAttribute('aria-label', t('note') + ' ' + pitch);
      for (let step = 0; step < 16; step++) {
        const tick = bar * 384 + step * 24;
        const on = pattern.clips[part].notes.some(n => n[2] === pitch && Math.round(n[0] / 24) === tick / 24);
        const b = button('', () => command('step', { tick, pitch, length: noteLength })); b.setAttribute('aria-label', t('note') + ' ' + pitch + ', ' + t('step') + ' ' + (step + 1)); b.setAttribute('aria-pressed', on); b.classList.toggle('on', on); b.classList.toggle('beat', step % 4 === 0); b.dataset.step = step; grid.append(b);
      }
      const row = text('div', '', 'pitchrow'); row.append(text('span', ['C', 'C♯', 'D', 'D♯', 'E', 'F', 'F♯', 'G', 'G♯', 'A', 'A♯', 'B'][pitch % 12] + (Math.floor(pitch / 12) - 1)), grid); pitchesBox.append(row);
    }); root.append(pitchesBox);
  }
  function room(root) {
    if (local) { root.append(text('p', t('local_room_hint'), 'muted')); return; }
    root.append(text('p', t('room_hint'), 'muted'));
    const routes = text('div', '', 'routing'); root.append(routes);
    state.session.parts.forEach((p, i) => {
      const row = text('label', '', 'route'); row.append(text('span', t(partKeys[i])));
      const select = document.createElement('select'); const auto = text('option', t('follow_position')); auto.value = ''; select.append(auto);
      state.members.forEach(m => { const o = text('option', m.name); o.value = m.id; select.append(o); }); select.value = p.unit; select.onchange = () => command('route', { part: i, unit: select.value }); row.append(select); routes.append(row);
    });
    slider('azimuth', root); root.append(text('p', t('live_hint'), 'muted'));
  }
  function surfaces(root) {
    root.append(text('p', t('surface_hint'), 'muted'));
    state.surfaces.forEach(s => {
      const row = text('div', '', 'surface'); row.append(text('span', s.label || t(s.id.startsWith('touch:') ? 'phone' : s.id.startsWith('kinect:') ? 'kinect' : s.id === 'wall' ? 'control_wall' : 'controller')));
      const select = document.createElement('select'); partKeys.forEach((k, i) => { const o = text('option', t(k)); o.value = i; select.append(o); }); select.value = s.part;
      select.onchange = () => command('select', { source: s.id, part: select.value }); row.append(select);
      if (s.id.startsWith('midi:')) {
        row.append(button(t('learn_trigger'), () => command('learn', { source: s.id })), button(t('command'), () => command('command', { source: s.id }), s.command));
        row.append(text('small', s.learning ? t('play_two_keys') : t('hold_keys') + ' ' + s.trigger.join(' + ')));
        const cc = document.createElement('input'); cc.type = 'number'; cc.min = 0; cc.max = 119; cc.value = 74; cc.setAttribute('aria-label', 'MIDI CC');
        const param = document.createElement('select'); paramKeys.forEach(k => { const o = text('option', t(k)); o.value = k; param.append(o); });
        row.append(cc, param, button(t('map'), () => command('map', { source: s.id, cc: cc.value, parameter: param.value })));
        row.append(text('p', t('command_legend'), 'muted'));
      }
      root.append(row);
    });
    if (!local) root.append(button(t('kinect'), () => command('kinect', { on: state.kinect.enabled ? '0' : '1' }), state.kinect.enabled));
  }
  let testAudio, testPoll;
  function tests(root) {
    if (local) {
      root.append(text('p', t('local_tests_hint'), 'muted'));
      const list = text('div', '', 'toolbar');
      ['sounds', 'envelope', 'dry', 'wet', 'session'].forEach(id => list.append(button(t('test_' + id), () => command('audition', { id }))));
      list.append(button(t('test_stop'), () => command('stop'))); root.append(list); return;
    }
    root.append(text('p', t('tests_hint'), 'muted'));
    const renderButton = button(t('render_tests'), async () => {
      renderButton.disabled = true;
      try { const r = await fetch(endpoint('/api/instrument/tests'), { method: 'POST', headers: headers() }); if (!r.ok) throw new Error(t('unavailable')); pollTests(); }
      catch (e) { $('message').textContent = e.message; renderButton.disabled = false; }
    });
    root.append(renderButton);
    const list = text('div', '', 'toolbar'); root.append(list);
    async function pollTests() {
      try {
        const data = await (await fetch(endpoint('/api/instrument/tests'), { headers: headers(), cache: 'no-store' })).json();
        if (!root.isConnected || view !== 'tests') return;
        renderButton.disabled = data.busy;
        if (data.error) $('message').textContent = data.error;
        list.replaceChildren(...data.clips.map(clip => {
          const b = button(t('test_' + clip.id), async () => {
            try {
              if (testAudio) { testAudio.pause(); URL.revokeObjectURL(testAudio.src); }
              const r = await fetch(endpoint('/api/instrument/test.wav?id=' + encodeURIComponent(clip.id)), { headers: headers() });
              if (!r.ok) throw new Error(t('unavailable'));
              testAudio = new Audio(URL.createObjectURL(await r.blob()));
              testAudio.controls = true; testAudio.preload = 'auto';
              const old = root.querySelector('audio'); if (old) old.remove(); root.append(testAudio);
              await testAudio.play();
            } catch (e) { $('message').textContent = e.message; }
          }); b.disabled = !clip.ready; return b;
        }));
        if (data.busy) testPoll = setTimeout(pollTests, 700);
      } catch (e) { $('message').textContent = e.message; }
    }
    pollTests();
  }
  function render() {
    if (!state || !state.session) return;
    document.documentElement.style.setProperty('--part', colors[part]);
    $('play').disabled = view === 'tests'; $('record').disabled = view === 'tests';
    document.querySelector('.performance').hidden = view === 'tests';
    $('play').textContent = t(state.running ? 'stop' : 'play'); $('play').classList.toggle('active', state.running);
    $('record').classList.toggle('active', state.recording); $('tempo').disabled = state.running;
    if (document.activeElement !== $('tempo')) $('tempo').value = state.session.bpm;
    $('bars').value = state.session.patterns[state.pattern].bars; $('grid').value = state.session.grid;
    const nextSig = JSON.stringify([part, view, bar, state.pattern, state.pending, state.session, state.surfaces, state.members, state.kinect.enabled]);
    if (nextSig !== signature && !document.querySelector('input[type=range]:focus') && pressed.size === 0) {
      signature = nextSig;
      $('views').replaceChildren(...['jam', 'compose', 'shape', 'room', 'surfaces', 'tests'].map(v => button(t(v), () => setView(v), view === v)));
      $('parts').replaceChildren(...partKeys.map((k, i) => { const b = button(t(k), () => select(i), part === i); b.classList.add('part'); b.style.setProperty('--part', colors[i]); b.append(text('span', state.session.parts[i].muted ? t('muted') : t('part') + ' ' + (i + 1))); return b; }));
      $('workspace').replaceChildren(); ({ jam, compose, shape, room, surfaces, tests }[view] || jam)($('workspace')); pads();
      $('patterns').replaceChildren(...Array.from({ length: 8 }, (_, i) => button((i + 1) + (state.pending === i ? ' ·' : ''), () => command('pattern', { pattern: i }), state.pattern === i)));
      $('visuals').replaceChildren(...['structure', 'strings', 'constellation'].map(v => button(t(v), () => command('visual', { visual: v }), state.session.visual === v)));
    }
    if (previousRevision !== state.revision) {
      previousRevision = state.revision;
      if (document.activeElement !== $('name')) $('name').value = state.session.name;
    }
    const takeSignature = JSON.stringify(state.takes);
    if ($('takes').dataset.signature !== takeSignature) {
      $('takes').dataset.signature = takeSignature; $('takes').replaceChildren(...state.takes.map(take => { const o = text('option', take.name || new Date(Number(take.id.replace('take-', ''))).toLocaleString()); o.value = take.id; return o; }));
    }
    $('connection').textContent = t(local ? 'phone_ready' : state.active ? 'connected' : 'ready');
    if (state.error) $('message').textContent = state.error;
  }
  let receivedAt = performance.now();
  function animate() {
    if (state) {
      const now = state.show_ms + performance.now() - receivedAt;
      const ticks = (now - state.start_ms) * state.session.bpm * 96 / 60000;
      const total = state.session.patterns[state.pattern].bars * 384;
      const phase = state.running ? Math.max(0, ticks % total) / total : 0;
      document.querySelectorAll('.playhead').forEach(p => { p.style.left = phase * 100 + '%'; });
      $('position').textContent = state.running && ticks < 0 ? String(Math.ceil(-ticks / 96)) : (Math.floor(phase * total / 384) + 1) + ' : ' + (Math.floor(phase * total / 96) % 4 + 1);
      document.querySelectorAll('[data-step]').forEach(b => b.classList.toggle('current', state.running && +b.dataset.step === Math.floor((ticks % 384) / 24)));
    }
    requestAnimationFrame(animate);
  }
  async function poll() {
    if (pollBusy || document.hidden) return;
    pollBusy = true;
    try {
      const r = await fetch(endpoint('/api/instrument?source=' + encodeURIComponent(source)), { headers: headers(), credentials: 'same-origin', cache: 'no-store' });
      if (!r.ok) throw new Error(t('pair_first'));
      state = await r.json(); receivedAt = performance.now(); render();
    } catch (e) { $('connection').textContent = e.message; } finally { pollBusy = false; }
  }
  $('play').onclick = () => command('play'); $('record').onclick = () => command('record'); $('undo').onclick = () => command('undo'); $('redo').onclick = () => command('redo');
  $('tempo').onchange = () => command('tempo', { bpm: $('tempo').value }); $('bars').onchange = () => command('bars', { bars: $('bars').value }); $('grid').onchange = () => command('grid', { grid: $('grid').value });
  $('save').onclick = () => command('save', { name: $('name').value }).then(data => { if (data) $('message').textContent = t('saved'); });
  $('load').onclick = () => { if ($('takes').value) { releaseAll(); command('load', { id: $('takes').value }); } };
  $('duplicate').onclick = () => command('duplicate', { pattern: (state.pattern + 1) % 8 });
  $('exit').onclick = () => { releaseAll(); command('disconnect').then(() => { if (local) window.PolyoramaInstrument.close(); else if (window.PolyoramaClose) window.PolyoramaClose(); else location.href = '/'; }); };
  window.addEventListener('hashchange', () => { if (location.hash === '#tests') setView('tests'); });
  window.addEventListener('blur', releaseAll); document.addEventListener('visibilitychange', () => { if (document.hidden) releaseAll(); else poll(); });
  window.addEventListener('pagehide', () => { fetch(endpoint('/api/instrument'), { method: 'POST', headers: Object.assign({ 'Content-Type': 'application/x-www-form-urlencoded' }, headers()), body: new URLSearchParams({ action: 'disconnect', source }).toString(), keepalive: true }).catch(() => {}); });
  window.polyoramaReady = async auth => {
    token = auth || token;
    if (ready) { poll(); return; } ready = true;
    try { const data = await (await fetch('/i18n.json')).json(); const lang = (navigator.language || 'en').split('-')[0]; dictionary = data[lang] || data.en || {}; } catch (_) {}
    document.querySelectorAll('[data-i18n]').forEach(n => { n.textContent = dictionary[n.dataset.i18n] || n.dataset.i18n.replace('instrument_', ''); });
    await poll(); setInterval(poll, 350); requestAnimationFrame(animate);
  };
  setTimeout(() => window.polyoramaReady(''), 400);
})();
