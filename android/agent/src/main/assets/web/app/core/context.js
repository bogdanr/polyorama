import { api, on, post, q, summarize } from './api.js'
import { t } from './i18n.js'

// Context is explicit at each call site. A missing room never means the whole home.
export const roomAction = (roomId, id, params = {}) => {
  if (!roomId) return Promise.reject(new Error(t('ux_offline_room')))
  return post('/api/actions/run?' + q({ id, target: 'room:' + roomId, ...params }))
}
export const localRead = (unit, path) => api(on(unit, path))
export const localPost = (unit, path, body) => post(on(unit, path), body)
export const report = (toast, r) => toast(summarize(r), r?.ok === false)

/** Browser-only view preferences, namespaced by home/room. Never stores credentials or commands. */
export function readView(key, fallback) {
  try { return JSON.parse(sessionStorage.getItem('polyorama.view.' + key)) ?? fallback } catch (_) { return fallback }
}
export function saveView(key, value) {
  try { sessionStorage.setItem('polyorama.view.' + key, JSON.stringify(value)) } catch (_) { /* private mode */ }
}
