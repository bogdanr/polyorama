// The clip editor's picture maths, kept apart from its screens: the look as the wall's shader
// draws it (agent/video/VideoGl.kt), what the Video scene adds on the walls
// (VideoDraw.effectiveLook), and where a clip sits on a wall (core VideoFit.quad).

export const NEUTRAL = { desaturate: 0, contrast: 1, brightness: 1, gamma: 1, tint: 0, threshold: 0, invert: false, vignette: 0, fade: 0 }
/** The one-tap looks (core VideoPresets). */
export const PRESETS = {
  curtain: { ...NEUTRAL, desaturate: 1, contrast: 1.3, brightness: 0.85, gamma: 1.1, threshold: 0.35, vignette: 0.55, fade: 8 },
  ambient: { ...NEUTRAL, contrast: 1.05, brightness: 0.9, tint: 0.15, vignette: 0.4, fade: 12 },
  plain: { ...NEUTRAL },
}
const near = (a, b) => Math.abs((+a || 0) - (+b || 0)) < 0.006
const same = (a, b) => ['desaturate', 'contrast', 'brightness', 'gamma', 'tint', 'threshold', 'vignette', 'fade'].every(k => near(a[k], b[k])) && !!a.invert === !!b.invert
/** 'curtain' | 'ambient' | 'plain' | 'custom'. */
export const lookName = look => Object.keys(PRESETS).find(k => same({ ...NEUTRAL, ...look }, PRESETS[k])) || 'custom'
/** The shader skips the whole look (core VideoLook.neutral: the fade is not part of it). */
export const isNeutral = l => same({ ...l, fade: 0 }, NEUTRAL)

const clamp = (v, a, b) => Math.min(b, Math.max(a, v))

/**
 * The look as the walls show it: the clip's own, with what the Video scene's settings add to every
 * clip (its look when the clip has none, its brightness, at least its vignette, its fade when the
 * clip has none). [scene] is `scene` of GET /api/video/room; null = the clip's look alone.
 */
export function effectiveLook(look, scene) {
  const l = { ...NEUTRAL, ...look }
  if (!scene) return l
  const base = isNeutral(l) ? (PRESETS[scene.look] || PRESETS.plain) : l
  const bright = scene.brightness === 'low' ? 0.6 : scene.brightness === 'high' ? 1.35 : 1
  const vig = scene.vignette === 'off' ? 0 : scene.vignette === 'strong' ? 0.85 : 0.5
  const fade = base.fade > 0 ? base.fade : scene.fade === 'cut' ? 0 : scene.fade === 'very_slow' ? 25 : 10
  return { ...base, brightness: clamp(base.brightness * bright, 0.1, 2), vignette: Math.max(base.vignette, vig), fade }
}

const smoothstep = (a, b, x) => { const t = clamp((x - a) / (b - a), 0, 1); return t * t * (3 - 2 * t) }
const n4 = v => +(+v).toFixed(4)

/**
 * The look as SVG filter steps, in the shader's order. Null when the picture is untouched (no
 * filter at all). Values are attribute strings for <feColorMatrix> and <feFunc*>.
 *  - colour: greyscale and contrast in one matrix, then gamma, brightness and warmth per channel;
 *  - silhouette (threshold above 0): the luma of the source through a soft step, optionally inverted.
 */
export function lookFilter(look) {
  const l = { ...NEUTRAL, ...look }
  if (l.threshold > 0.001) {
    const row = '0.299 0.587 0.114 0 0'
    const table = []
    for (let i = 0; i <= 64; i++) { const m = smoothstep(l.threshold - 0.14, l.threshold + 0.14, i / 64); table.push(n4(l.invert ? 1 - m : m)) }
    return { matrix: `${row} ${row} ${row} 0 0 0 1 0`, table: table.join(' ') }
  }
  if (same({ ...l, vignette: 0, fade: 0 }, NEUTRAL)) return null
  // A filter step can't hold a value above 1, and contrast above 1 makes them (the shader carries
  // them on to the gamma step): the matrix writes the colour divided by the most it can reach,
  // and the gamma step's amplitude puts it back.
  const d = l.desaturate, k = l.contrast, top = Math.max(1, 0.5 + 0.5 * k), off = 0.5 * (1 - k) / top
  const lum = [0.299, 0.587, 0.114]
  const rows = [0, 1, 2].map(c => lum.map((w, i) => (k / top * ((i === c ? 1 - d : 0) + d * w)).toFixed(6)).join(' ') + ' 0 ' + off.toFixed(6))
  const exponent = 1 / Math.max(l.gamma, 0.05)
  const tint = [0.06, 0.02, -0.05].map(w => n4(w * l.tint))
  return { matrix: rows.join(' ') + ' 0 0 0 1 0', gamma: { exponent: +exponent.toFixed(5), amplitude: +(l.brightness * Math.pow(top, exponent)).toFixed(5), offsets: tint } }
}

/** One pixel through the shader's look (no vignette): [r, g, b] in 0..1. For the tests. */
export function shade(rgb, look) {
  const l = { ...NEUTRAL, ...look }
  const lum = 0.299 * rgb[0] + 0.587 * rgb[1] + 0.114 * rgb[2]
  if (l.threshold > 0.001) { const m = smoothstep(l.threshold - 0.14, l.threshold + 0.14, lum); const v = l.invert ? 1 - m : m; return [v, v, v] }
  const tint = [0.06, 0.02, -0.05]
  return rgb.map((c, i) => {
    let v = c + (lum - c) * l.desaturate
    v = (v - 0.5) * l.contrast + 0.5
    v = Math.pow(Math.max(v, 0), 1 / Math.max(l.gamma, 0.05))
    return clamp(v * l.brightness + tint[i] * l.tint, 0, 1)
  })
}

let vignette = ''
/**
 * The shader's edge falloff as a picture: black, its alpha the falloff at full strength, to lay
 * over the frame with the vignette amount as its opacity. Made once.
 */
export function vignetteMap() {
  if (vignette) return vignette
  const n = 96, c = document.createElement('canvas')
  c.width = c.height = n
  const ctx = c.getContext('2d'), img = ctx.createImageData(n, n)
  for (let y = 0; y < n; y++) for (let x = 0; x < n; x++) {
    const qx = Math.abs((x + 0.5) / n * 2 - 1), qy = Math.abs((y + 0.5) / n * 2 - 1)
    const e = Math.hypot(Math.max(qx - 0.8, 0), Math.max(qy - 0.8, 0)) / 0.3
    img.data[(y * n + x) * 4 + 3] = Math.round(255 * smoothstep(0, 1, e))
  }
  ctx.putImageData(img, 0, 0)
  return (vignette = c.toDataURL())
}

/**
 * Where a clip sits on a wall (core VideoFit.quad): fitted inside without stretching, then scaled
 * and moved. Fractions of the wall box: { left, top, width, height } (top-left origin).
 */
export function fitQuad(cropAspect, wallAspect, p) {
  const a = cropAspect > 0 ? cropAspect : 1, w = wallAspect > 0 ? wallAspect : 16 / 9
  let hw = a >= w ? 1 : a / w, hh = a >= w ? w / a : 1
  const s = clamp(p?.scale ?? 1, 0.2, 3)
  hw *= s; hh *= s
  const cx = clamp(p?.x ?? 0, -1, 1), cy = clamp(p?.y ?? 0, -1, 1)
  return { left: (cx - hw + 1) / 2, top: (1 - cy - hh) / 2, width: hw, height: hh }
}

/** m:ss.cc, for choosing a frame. */
export const vtimeFine = s => {
  if (s == null || s < 0 || Number.isNaN(s)) return '–'
  const c = Math.round(s * 100)
  return `${Math.floor(c / 6000)}:${String(Math.floor(c / 100) % 60).padStart(2, '0')}.${String(c % 100).padStart(2, '0')}`
}
