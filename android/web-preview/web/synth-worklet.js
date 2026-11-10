// AudioWorklet processor around :synth's engine (pse.c + AMY compiled to wasm). build.sh puts the
// Emscripten glue (createPolySynth) in front of this file. The page sends the .wasm bytes in
// processorOptions.wasm; messages on this.port:
//   in:  {wire: "i1n60l0.8Z"} | {midi: [0x90, 60, 100]} | {stats: true}
//   out: {ready: true} | {error} | {pcm: Float32Array interleaved stereo, 1024 frames} | {stats}
class PolySynthProcessor extends AudioWorkletProcessor {
  constructor(options) {
    super();
    this.M = null;
    this.raw = !!options.processorOptions.raw;
    this.stems = !!options.processorOptions.stems;
    this.pending = [];
    this.tap = new Float32Array(1024 * 2);
    this.tapFill = 0;
    this.port.onmessage = (e) => this.onMessage(e.data);
    try {
      createPolySynth({ wasmBinary: options.processorOptions.wasm }).then((M) => {
        const r = this.stems ? M._ps_start_stems(options.processorOptions.voices || 8) : this.raw ? M._ps_start_raw(options.processorOptions.voices || 8) : M._ps_start(options.processorOptions.voices || 16);
        if (r !== 0) { this.port.postMessage({ error: 'ps_start ' + r }); return; }
        this.M = M;
        this.wireBuf = M._malloc(4096);
        this.midiBuf = M._malloc(256);
        for (const m of this.pending) this.onMessage(m);
        this.pending = [];
        this.port.postMessage({ ready: true, rate: sampleRate });
      }, (err) => this.port.postMessage({ error: String(err) }));
    } catch (err) {
      this.port.postMessage({ error: String(err && err.stack || err) });
    }
  }

  onMessage(m) {
    const M = this.M;
    if (!M) { this.pending.push(m); return; }
    if (m.wire) {
      M.stringToUTF8(m.wire, this.wireBuf, 4096);
      M._ps_send(this.wireBuf);
    } else if (m.midi) {
      M.HEAPU8.set(m.midi.slice(0, 256), this.midiBuf);
      M._ps_midi(this.midiBuf, Math.min(m.midi.length, 256));
    } else if (m.stats) {
      const p = M._ps_stats() >> 3, H = M.HEAPF64;
      this.port.postMessage({ stats: { loadAvg: H[p], loadMax: H[p + 1], drops: H[p + 2], oom: H[p + 3],
        clockMs: M._ps_clock_ms() } });
    }
  }

  process(inputs, outputs) {
    const out = outputs[0];
    const M = this.M;
    if (!M || !out || !out[0]) return true;
    const n = out[0].length;
    const p = M._ps_render(n) >> 2;
    const H = M.HEAPF32;
    if(this.stems) {
      for(let bus=0;bus<4;bus++) {
        const stem=M._ps_stem(bus,n)>>2;
        outputs[bus]?.[0]?.set(H.subarray(stem,stem+n));
      }
    } else out[0].set(H.subarray(p, p + n));
    if (!this.stems && out[1]) out[1].set(H.subarray(p + n, p + 2 * n));
    // Copy to the visualizer / analyser tap (interleaved stereo), post every 1024 frames.
    for (let i = 0; i < n; i++) {
      this.tap[this.tapFill * 2] = H[p + i];
      this.tap[this.tapFill * 2 + 1] = H[p + n + i];
      if (++this.tapFill === 1024) {
        const chunk = this.tap;
        const message={pcm:chunk},transfer=[chunk.buffer];
        if(this.raw && M._ps_light) {
          const p=M._ps_light();
          if(p){message.light=M.HEAPF32.slice(p>>2,(p>>2)+4*3*65);transfer.push(message.light.buffer);}
        }
        this.port.postMessage(message,transfer);
        this.tap = new Float32Array(1024 * 2);
        this.tapFill = 0;
      }
    }
    return true;
  }
}
registerProcessor('polysynth', PolySynthProcessor);
