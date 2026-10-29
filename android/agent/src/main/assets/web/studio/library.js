// Polyorama Studio: what already exists, so it can be watched, tested and improved here.
//
//  - Light shapes (assets/shapes/*.glsl, the lamp's animated masks): GLSL with the same
//    coordinates as a mood's bg(), so each one opens as an editable mood pack ("shape-<id>").
//  - Built-in scenes (Kotlin, compiled into the APK): they can't run in a browser, but the Studio
//    lists them and plays them on the walls (Live), with their settings.
//  - Installed moods and the examples come from ws.info / examples/ (studio.js).
//
// SHAPES mirrors core Masks.SHAPES (MoodLibraryTest keeps them in step).

const SHAPES_BASE = new URL('../../shapes/', import.meta.url).href

export const SHAPES = [
  ['breathe', 'Breathe', 15], ['drift', 'Drift', 15], ['candle', 'Candle', 20], ['caustics', 'Caustics', 20],
  ['aurora', 'Aurora', 20], ['rays', 'Rays', 20], ['leaves', 'Leaves', 20], ['fire', 'Fire', 30],
  ['lava', 'Lava lamp', 20], ['nebula', 'Nebula', 15], ['disco', 'Disco', 20], ['kaleido', 'Kaleidoscope', 20],
  ['glass', 'Stained glass', 10], ['fireflies', 'Fireflies', 20], ['warp', 'Warp', 30], ['laser', 'Laser scan', 30],
  ['crt', 'CRT', 20],
].map(([id, name, fps]) => ({ id, name, fps }))

/** Built-in Kotlin scenes (core Scenes.builtIn). Offline list; on a projector /api/catalog adds settings. */
export const BUILTIN = [
  { id: 'ghosts', name: 'Ghosts', hint: 'Translucent ghosts drifting through the room, wall to wall' },
  { id: 'cemetery', name: 'Cemetery', hint: 'Moonlit graves and dead trees, fog, a lantern, ghosts and rising skeletons' },
  { id: 'jungle', name: 'Jungle', hint: 'Hero plants on every wall, glow rising from the ground' },
  { id: 'varmints', name: 'Varmints', hint: 'Creatures creeping across the walls' },
  { id: 'sun', name: 'Sun', hint: 'A 3D Sun with spots, filaments and flares' },
  { id: 'moon', name: 'Moon & sky', hint: 'Tonight\'s Moon from NASA maps, stars and planets' },
  { id: 'constellation', name: 'Constellation', hint: 'A flight through the years you share' },
  { id: 'gallery', name: 'Gallery', hint: 'Framed photos on every wall' },
  { id: 'music', name: 'Music visuals', hint: 'projectM listening to the room' },
]

const cache = {}
async function shapeSource(id, base = SHAPES_BASE) {
  const r = await fetch(`${base}${id}.glsl`, { cache: 'no-cache' })
  if (!r.ok) throw new Error(`shape ${id}: HTTP ${r.status}`)
  return r.text()
}

/** The shape's own first comment line, without "Name:" (its one-line description). */
export function shapeHint(src) {
  const l = (src.match(/^\s*\/\/\s*(.*)$/m) || [])[1] || ''
  return l.replace(/^[^:]{1,30}:\s*/, '').trim()
}

/**
 * A light shape as a mood pack. Same contract, renamed: shape(uv, p, w, t) is called by bg();
 * u_wall (wall index, wall count) is the mood's u_place (x0, total) for a one-wall picture.
 * The look stays neutral and normal brightness, so it looks like the lamp shape with a white lamp.
 */
export function shapeToPack(shape, src) {
  const body = src.replace(/\bu_wall\b/g, 'vec2(u_place.x, u_place.z)')
  const bg = `${body.trimEnd()}

// --- Studio: this light shape as a mood background (same uv, p, w, t). ---
vec3 bg(vec2 uv, vec2 p, vec2 w, float t) { return shape(uv, p, w, t); }
`
  const mood = {
    id: 'shape-' + shape.id,
    engine: 1,
    version: '1',
    name: { en: shape.name },
    hint: { en: shapeHint(src) || 'A light shape' },
    row: 'calm',
    fps: shape.fps,
    look: { grade: 'neutral', bloom: 0.35, exposure: 'normal' },
  }
  return { 'mood.json': JSON.stringify(mood, null, 2) + '\n', 'bg.glsl': bg }
}

/** {id, name, hint, files} for one light shape. */
export async function loadShape(id, base) {
  const s = SHAPES.find(x => x.id === id)
  if (!s) throw new Error('no light shape ' + id)
  const src = cache[id] ??= await shapeSource(id, base)
  return { ...s, hint: shapeHint(src), files: shapeToPack(s, src) }
}

/** All light shapes that load (a missing file is skipped, not fatal). */
export async function loadShapes(base) {
  const out = await Promise.all(SHAPES.map(s => loadShape(s.id, base).catch(() => null)))
  return out.filter(Boolean)
}

/** Built-in scenes, with the projector's labels and settings when there is one. */
export async function builtinScenes(projector) {
  if (!projector) return BUILTIN
  try {
    const { data } = await projector.json('/api/catalog')
    const byId = Object.fromEntries((data?.items || []).filter(i => i.kind === 'scene').map(i => [i.id, i]))
    return BUILTIN.map(b => byId[b.id] ? { ...b, name: byId[b.id].label || b.name, hint: byId[b.id].hint || b.hint, settings: byId[b.id].settings, off: byId[b.id].off, running: byId[b.id].running } : b)
  } catch (e) { return BUILTIN }
}

/** Start a built-in scene on every wall (the same as the remote / web UI). */
export function playBuiltin(projector, id) {
  return projector.json('/api/catalog/start?id=' + encodeURIComponent(id), { method: 'POST', body: '', raw: true }).then(r => r.data)
}
