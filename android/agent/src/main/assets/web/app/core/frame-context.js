// Embedded editors keep native fetch but share the shell's explicit destination.
const params = new URLSearchParams(location.search)
let unit = params.get('unit') || '', unavailable = params.get('unavailable') === '1'
const room = params.get('room') || '', home = params.get('home') || ''
// A frame that stays (the Studio) is told when its room's projector changes, instead of being loaded
// again: a reload loses the chat and the assistant's turn in progress.
window.addEventListener('message', e => {
  if (e.origin !== location.origin || e.source !== window.parent || e.data?.polyorama !== 'context') return
  unit = e.data.unit || ''; unavailable = !!e.data.unavailable
})
const contextual = /^\/api\/(room|catalog|remote|scene|light|video|music|kinect|audio|journey)(?:[/?]|$)/
const originalFetch = window.fetch.bind(window)
if (params.get('embed') === '1') window.fetch = (input, init) => {
  const url = new URL(typeof input === 'string' || input instanceof URL ? input : input.url, location.href)
  if (url.origin === location.origin && contextual.test(url.pathname)) {
    if (unavailable) return Promise.resolve(new Response('{"error":"no projector in this room"}', { status: 503, headers: { 'Content-Type': 'application/json' } }))
    if (unit) url.pathname = '/api/u/' + encodeURIComponent(unit) + url.pathname
    input = input instanceof Request ? new Request(url, input) : url
  }
  return originalFetch(input, init)
}

export const plannerStorageKey = part => 'polyorama.planner.' + part + (room ? '.' + encodeURIComponent(JSON.stringify([home, room])) : '')

// Upgrade the previous single-room browser draft only into the serving room. Keep its old
// document as a backup; move the dirty flag so Pending changes cannot apply it twice.
try {
  const cached = JSON.parse(localStorage.getItem('polyorama.cache') || '{}')
  const legacy = localStorage.getItem('polyorama.planner.doc')
  if (room && legacy && cached['/api/rooms']?.self_room === room && cached['/api/info']?.cluster_id === home
      && !localStorage.getItem(plannerStorageKey('doc')) && !localStorage.getItem('polyorama.planner.migrated')) {
    for (const part of ['doc', 'rev', 'dirty']) {
      const value = localStorage.getItem('polyorama.planner.' + part)
      if (value != null) localStorage.setItem(plannerStorageKey(part), value)
    }
    localStorage.setItem('polyorama.planner.migrated', plannerStorageKey('doc'))
    localStorage.removeItem('polyorama.planner.dirty')
  }
} catch (_) { /* unavailable storage: the editors still work */ }
