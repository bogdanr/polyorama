import { plannerStorageKey } from '../app/core/frame-context.js'
// The plan on the walls (one-app plan P2, P4): the Planner document is the room's, kept by the
// projectors (GET/POST /api/room/plan) so every phone and browser opens the same one. This
// browser keeps a copy (localStorage) and the revision it last agreed with the projectors on:
//
//   saved     the projectors have exactly this document
//   saving    a save is on its way
//   draft     edited while no projector answered (off, out of reach, `poly serve` without --proxy);
//             it goes up by itself as soon as one answers again
//
// Nobody is asked whose copy wins (it was a "Changed elsewhere: keep mine / take theirs" notice; the
// owner met it without having edited anything: an automatic fill in an open page had collided with a
// save from another one, 2026-11-16). The projectors' plan is the plan:
//   - an open page that has nothing unsaved follows what the projectors have (`refresh`, polled);
//   - unsaved changes left from an earlier visit give way to a plan saved meanwhile (kept in
//     localStorage under `dropped`, in case);
//   - a save that finds the plan changed meanwhile: changes made by the page itself (room-auto fills
//     and placements) give way and are made again on the new plan; a change made by hand a moment ago
//     is saved over it (the page was following the plan until then, so little can be lost).
//   local     not served by a projector at all (a plain copy of the Planner): nothing to sync
//
// Only the document is synced; applying it to the walls stays an explicit step (roomlink.js).
import * as D from './kernel/doc.js'

const REV_KEY = plannerStorageKey('rev'), DIRTY_KEY = plannerStorageKey('dirty'), DROPPED_KEY = plannerStorageKey('dropped')
const store = {
  get: k => { try { return localStorage.getItem(k) } catch (e) { return null } },
  set: (k, v) => { try { v == null ? localStorage.removeItem(k) : localStorage.setItem(k, v) } catch (e) { /* private mode */ } },
}
const session = () => store.get('polyorama.session') || ''

class Offline extends Error {}

async function call(path, body) {
  const headers = {}
  if (session()) headers.Authorization = 'Bearer ' + session()
  if (body) headers['Content-Type'] = 'application/json'
  let r
  try { r = await fetch(path, { method: body ? 'POST' : 'GET', headers, body: body ? JSON.stringify(body) : undefined }) } catch (e) { throw new Offline(e.message) }
  let data = null
  try { data = await r.json() } catch (e) { /* empty */ }
  // The dev server without a projector, a relay that lost its unit, a unit still starting.
  if (r.status === 502 || r.status === 503 || (r.status === 404 && /no projector/.test(data?.error || ''))) throw new Offline(data?.error || r.statusText)
  return { status: r.status, data }
}

const same = (a, b) => JSON.stringify(D.strip(a)) === JSON.stringify(D.strip(b))

export class PlanSync extends EventTarget {
  constructor() {
    super()
    this.state = 'local'
    this.rev = +(store.get(REV_KEY) || 0)
    this.dirty = store.get(DIRTY_KEY) === '1'
    this.base = null        // the document the projectors have, as far as this page knows
    this.hand = false       // something unsaved was changed by hand (not only by the page itself)
    this.error = ''
    this.timer = 0
    this.pending = null
  }

  set(state, error = '') { this.state = state; this.error = error; this.dispatchEvent(new Event('change')) }
  remember(rev, dirty) {
    this.rev = rev; this.dirty = dirty
    store.set(REV_KEY, String(rev)); store.set(DIRTY_KEY, dirty ? '1' : null)
  }

  /**
   * Which document to open: [local] (this browser's copy) or the projectors'. Returns
   * { doc | null, from: 'unit' | 'local', note }; null doc = no plan anywhere yet.
   */
  async boot(local) {
    let got
    try { got = await call('/api/room/plan') } catch (e) {
      if (!(e instanceof Offline)) throw e
      // No projector: work on this browser's copy; anything changed is a draft until one answers.
      this.set(this.dirty ? 'draft' : 'offline')
      return { doc: local, from: 'local' }
    }
    if (got.status === 401) { this.set('signin'); return { doc: local, from: 'local' } }
    if (got.status === 404) {
      // On a unit, no plan yet: this browser's room becomes the plan (if it has one).
      if (local && local.room.corners.length >= 3) { this.set('saving'); this.queue(local, 0) }
      else this.set('saved')
      return { doc: local, from: 'local' }
    }
    if (got.status !== 200 || !got.data?.doc) { this.set('local'); return { doc: local, from: 'local' } }
    const theirs = { rev: got.data.rev, doc: D.normalize(got.data.doc) }
    this.base = theirs.doc
    // Edited here on top of what the projectors still have: send it up.
    if (this.dirty && local && !same(local, theirs.doc) && this.rev === theirs.rev) { this.set('saving'); this.queue(local, theirs.rev); return { doc: local, from: 'local' } }
    // Untouched here, the same document, or the projectors' plan changed since: theirs is the plan.
    if (this.dirty && local && !same(local, theirs.doc)) store.set(DROPPED_KEY, JSON.stringify({ at: Date.now(), rev: this.rev, doc: D.strip(local) }))
    this.remember(theirs.rev, false); this.set('saved')
    return { doc: theirs.doc, from: 'unit' }
  }

  /** The projectors' plan replaces this page's: `theirs` event with the document to open. */
  adopt(rev, doc) {
    clearTimeout(this.timer)
    this.pending = null; this.hand = false; this.base = doc
    this.remember(rev, false); this.set('saved')
    this.dispatchEvent(Object.assign(new Event('theirs'), { doc }))
  }

  /** An open page with nothing unsaved follows the projectors' plan (called every few seconds). */
  async refresh() {
    if (this.state !== 'saved' || this.pending || this.busy) return
    this.busy = true
    try {
      const got = await call('/api/room/plan')
      if (this.state !== 'saved' || this.pending || got.status !== 200 || !got.data?.doc || got.data.rev === this.rev) return
      const doc = D.normalize(got.data.doc)
      if (this.base && same(doc, this.base)) { this.remember(got.data.rev, false); return }
      this.adopt(got.data.rev, doc)
    } catch (e) { /* out of reach right now: the next round */ } finally { this.busy = false }
  }

  /**
   * A changed document: save it after a pause (drags and typing settle first). `auto`: the page changed
   * it by itself (room-auto), nobody by hand.
   */
  queue(doc, rev = this.rev, { auto = false } = {}) {
    if (this.state === 'local' || this.state === 'signin') return
    // Back to what the projectors have (their plan just opened here, or an undo): nothing to save.
    if (this.base && same(doc, this.base)) {
      if (this.pending) { clearTimeout(this.timer); this.pending = null; this.hand = false; this.remember(this.rev, false); this.set('saved') }
      return
    }
    if (!auto) this.hand = true
    this.remember(rev, true)
    this.pending = doc
    if (this.state !== 'saving') this.set(this.state === 'offline' || this.state === 'draft' ? 'draft' : 'saving')
    clearTimeout(this.timer)
    this.timer = setTimeout(() => this.flush(), 1200)
  }

  async flush(overwrite = false) {
    const doc = this.pending
    if (!doc) return
    try {
      const r = await call('/api/room/plan', { doc: D.strip(doc), ...(overwrite ? {} : { rev: String(this.rev) }) })
      if (this.pending !== doc) return // a newer edit is queued; it saves next
      if (r.status === 409) {
        // Saved from elsewhere meanwhile. The page's own changes give way; a change made by hand goes over it.
        if (!this.hand && r.data?.doc) this.adopt(r.data.rev, D.normalize(r.data.doc))
        else if (!overwrite) return this.flush(true)
        else this.set('error', r.data?.error || '409')
        return
      }
      if (r.status !== 200) { this.set('error', r.data?.error || String(r.status)); return }
      this.pending = null; this.hand = false; this.base = D.normalize(doc)
      this.remember(r.data.rev, false)
      this.set('saved')
    } catch (e) {
      if (!(e instanceof Offline)) { this.set('error', e.message); return }
      this.set('draft')
      // Try again in a while: a projector that comes back takes the draft by itself.
      clearTimeout(this.timer)
      this.timer = setTimeout(() => this.flush(), 15_000)
    }
  }

  /** After "Apply to walls" saved the document with the apply step. */
  applied(rev) { this.pending = null; this.hand = false; this.base = null; clearTimeout(this.timer); this.remember(rev, false); this.set('saved') }
}
