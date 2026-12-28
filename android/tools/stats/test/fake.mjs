// The Worker on this computer without Cloudflare: D1 as node's own SQLite, a clock that can be moved.
import { DatabaseSync } from 'node:sqlite'
import { readFileSync } from 'node:fs'
import { registerHooks } from 'node:module'

registerHooks({
  load(url, ctx, next) {
    if (!url.endsWith('.html')) return next(url, ctx)
    return { format: 'module', shortCircuit: true, source: `export default ${JSON.stringify(readFileSync(new URL(url), 'utf8'))}` }
  },
})
const worker = (await import('../src/worker.js')).default
const file = name => readFileSync(new URL(`../${name}`, import.meta.url), 'utf8')

export const DAY = 86_400_000
let clock = Date.parse('2026-12-25T20:00:00Z')
Date.now = () => clock
export const now = () => clock
export const setNow = t => { clock = typeof t === 'string' ? Date.parse(t) : t }

class Statement {
  constructor(db, sql, args = []) { Object.assign(this, { db, sql, args }) }
  bind(...args) { return new Statement(this.db, this.sql, args) }
  run1() {
    const st = this.db.prepare(this.sql)
    const named = Object.fromEntries(this.args.map((v, i) => [`?${i + 1}`, v]))
    const size = () => this.db.prepare('SELECT page_count * page_size AS n FROM pragma_page_count, pragma_page_size').get().n
    if (/^\s*(SELECT|WITH)/i.test(this.sql)) return { results: st.all(named), meta: { size_after: size() } }
    const r = st.run(named)
    return { results: [], meta: { changes: r.changes, size_after: size() } }
  }
  async all() { return this.run1() }
  async run() { return this.run1() }
}

const limiter = limit => {
  const used = new Map()
  return { async limit({ key }) { const k = `${key}|${Math.floor(clock / 60_000)}`; used.set(k, (used.get(k) ?? 0) + 1); return { success: used.get(k) <= limit } } }
}

export function server() {
  const db = new DatabaseSync(':memory:')
  db.exec(file('migrations/0001_init.sql') + file('migrations/0002_mine.sql') + file('migrations/0003_health.sql') + file('migrations/0004_lessons.sql'))
  const env = {
    DB: {
      prepare: sql => new Statement(db, sql),
      async batch(list) {
        db.exec('BEGIN')
        try { const r = list.map(s => s.run1()); db.exec('COMMIT'); return r } catch (e) { db.exec('ROLLBACK'); throw e }
      },
    },
    REPORTS: limiter(30), FORGETS: limiter(10), NEXT_S: '0', NEW_PER_IP: '20', NEW_PER_DAY: '500',
  }
  const cache = new Map()
  globalThis.caches = { default: { match: async u => cache.get(u)?.clone(), put: async (u, r) => { cache.set(u, r) } } }
  const call = async (method, path, body, { ip = '203.0.113.7', login = false, origin = 'https://s.test', country = 'RO' } = {}) => {
    const req = new Request(`https://s.test${path}`, { method, body: body === undefined ? undefined : typeof body === 'string' ? body : JSON.stringify(body),
      headers: { 'cf-connecting-ip': ip, ...(origin && method === 'POST' && login ? { origin } : {}) } })
    Object.defineProperty(req, 'cf', { value: { country } })
    const r = await worker.fetch(req, env, login ? { access: {} } : {})
    const text = await r.text()
    return { status: r.status, body: r.headers.get('content-type').includes('json') ? JSON.parse(text) : text }
  }
  return { db, env, call,
    report: (r, o) => call('POST', '/v1/report', r, o),
    admin: (path, body, o) => call(body ? 'POST' : 'GET', `/admin${path}`, body, { login: true, ...o }),
    compact: month => db.exec(file('compact.sql').replaceAll('2026-12', month)) }
}

export const dayOf = t => new Date(t).toISOString().slice(0, 10)
/** A report as the agent makes it. */
export function sample(over = {}) {
  const built = Date.parse('2026-12-20T10:00:00Z')
  return { v: 1, id: '20261225-9f3a', version: '2026.12.20-gabcdef12', code: (built - Date.UTC(2026, 0, 1)) / 60_000, channel: 'prod', dev: false,
    model: 'HY300', soc: 'sun50iw12p1', android: 30, walls: 1, devices: ['kinect', 'bt:speaker', 'usb:045e:02ae'],
    days: { '2026-12-25': { travellers: [2, 95], pong: [1, 12] } }, ...over }
}
