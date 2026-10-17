// Prepended to synth-worklet.js by build.sh, before the Emscripten glue. AudioWorkletGlobalScope
// lacks a few things the glue and pse.c (clock_gettime -> performance.now) may touch.
if (typeof globalThis.performance === 'undefined') {
  globalThis.performance = { now: () => Date.now() };
}
if (typeof globalThis.TextDecoder === 'undefined') {
  globalThis.TextDecoder = class {
    decode(a) { let s = ''; for (let i = 0; i < a.length; i++) s += String.fromCharCode(a[i]); return s; }
  };
}
