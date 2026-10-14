// Polyorama Planner – simulation worker (plan planner-3d v2, 5.4). Keeps the per-device cache
// between runs, so moving one device recomputes only that device.
import { simulate } from './kernel/sim.js'

self.onmessage = e => {
  const { id, doc, opt } = e.data
  try {
    const res = simulate(doc, opt || {})
    const transfer = []
    // Copies (the cache keeps the originals) so they can be transferred.
    for (const s of res.surfaces) for (const k of ['lux', 'lum', 'px', 'count', 'shadow', 'rgb']) if (s[k]) transfer.push(s[k].buffer)
    self.postMessage({ id, res }, transfer.filter((b, i, a) => a.indexOf(b) === i))
  } catch (err) {
    self.postMessage({ id, error: String(err && err.stack || err) })
  }
}
