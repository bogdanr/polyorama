// Microphone tap: posts mono float chunks (1024 frames) to the page for afx (aubio) and the
// visualizer. Outputs silence, so the mic is never played back.
class TapProcessor extends AudioWorkletProcessor {
  constructor() {
    super();
    this.buf = new Float32Array(1024);
    this.fill = 0;
  }
  process(inputs) {
    const ch = inputs[0] && inputs[0][0];
    if (!ch) return true;
    for (let i = 0; i < ch.length; i++) {
      this.buf[this.fill++] = ch[i];
      if (this.fill === 1024) {
        const b = this.buf;
        this.port.postMessage(b, [b.buffer]);
        this.buf = new Float32Array(1024);
        this.fill = 0;
      }
    }
    return true;
  }
}
registerProcessor('tap', TapProcessor);
