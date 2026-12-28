// Polyorama's usage statistics (README.md here).
//   POST /v1/report   a projector's totals, day by day; sending a day again replaces it
//   POST /v1/forget   {"id"}: deletes everything that projector sent
//   POST /v1/lessons  a child's lesson answers, when the parent turned that on (lessons.js); /v1/lessons/forget {"code"}
//   /admin            the dashboard, behind Cloudflare Access
import page from './admin.html'
import lessonsPage from './lessons.html'
import * as lessons from './lessons.js'
import { check, isId, netOf, MAX_BODY } from './report.js'
import { firsts, projector, projectors, span, usage, RANGES } from './queries.js'

const json = (o, status = 200) => new Response(JSON.stringify(o) + '\n', {
  status, headers: { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store' },
})
const no = (status, error) => json({ ok: false, error }, status)

async function body(request, max = MAX_BODY) {
  if (Number(request.headers.get('content-length')) > max) return null
  const text = await request.text()
  if (text.length > max) return null
  try { return JSON.parse(text) } catch { return null }
}

async function report(request, env, ip) {
  const net = netOf(ip)
  if (!(await env.REPORTS.limit({ key: net })).success) return no(429, 'too many')
  const raw = await body(request)
  if (raw === null) return no(400, 'body')
  const now = Date.now()
  const r = check(raw, now)
  if (typeof r === 'string') return no(400, r)

  // Counted before looking whether this projector is known. A network that used up its new installs is refused
  // for all of them until tomorrow, so the answers never tell which IDs exist, and guessing one costs a new install.
  const today = Math.floor(now / 86_400_000) * 86_400
  const [fresh, known] = await env.DB.batch([
    env.DB.prepare('SELECT COUNT(*) AS n, COALESCE(SUM(first_net = ?2), 0) AS mine FROM install WHERE first_at >= ?1').bind(today, net),
    env.DB.prepare('SELECT 1 FROM install WHERE id = ?1').bind(r.id),
  ])
  const { n, mine } = fresh.results[0]
  if (mine >= Number(env.NEW_PER_IP)) return no(429, 'tomorrow')
  if (!known.results.length && n >= Number(env.NEW_PER_DAY)) return no(429, 'tomorrow')

  const at = Math.floor(now / 1000)
  await env.DB.batch([
    env.DB.prepare(`INSERT INTO install (id, installed, first_at, last_at, first_net, ip, country, dev, model, soc, android, version, channel, walls, devices, hw, health)
      VALUES (?1, ?2, ?3, ?3, ?14, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?15, ?16)
      ON CONFLICT (id) DO UPDATE SET last_at = ?3, ip = ?4, country = ?5, dev = ?6, model = ?7, soc = ?8, android = ?9,
        version = ?10, channel = ?11, walls = ?12, devices = ?13, hw = ?15, health = ?16`)
      .bind(r.id, r.installed, at, ip, request.cf?.country ?? '??', r.dev, r.model, r.soc, r.android, r.version, r.channel, r.walls, r.devices, net, r.hw, r.health),
    ...r.days.map(([day, items]) => env.DB.prepare('INSERT OR REPLACE INTO usage (period, install, items) VALUES (?1, ?2, ?3)').bind(day, r.id, items)),
  ])
  return json({ ok: true, next_s: Number(env.NEXT_S) || 0 })
}

const forgetting = (env, id) => [
  env.DB.prepare('DELETE FROM usage WHERE install = ?1').bind(id),
  env.DB.prepare('DELETE FROM install WHERE id = ?1').bind(id),
]

async function forget(request, env, ip) {
  if (!(await env.FORGETS.limit({ key: netOf(ip) })).success) return no(429, 'too many')
  const id = (await body(request))?.id
  if (!isId(id)) return no(400, 'id')
  await env.DB.batch(forgetting(env, id))
  return json({ ok: true })
}

/** The address is only counted against the minute's limit, never kept. */
async function lesson(request, env, ip, path) {
  const forget = path === '/v1/lessons/forget'
  if (!(await env[forget ? 'FORGETS' : 'REPORTS'].limit({ key: `lessons ${netOf(ip)}` })).success) return no(429, 'too many')
  const raw = await body(request, lessons.MAX_LESSONS), now = Date.now()
  if (forget) {
    if (!lessons.isCode(raw?.code)) return no(400, 'code')
    await env.DB.batch(lessons.forgetting(env.DB, raw.code, now))
    return json({ ok: true })
  }
  const r = lessons.check(raw, now)
  if (typeof r === 'string') return no(400, r)
  const why = await lessons.store(env.DB, r, now, Number(env.NEW_PER_DAY))
  // Deleted: taken and thrown away, so the projector doesn't try for ever.
  return why === 'tomorrow' ? no(429, why) : json({ ok: true })
}

const CSP = "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; base-uri 'none'; form-action 'none'"
const html = text => new Response(text, { headers: {
  'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store', 'x-frame-options': 'DENY', 'referrer-policy': 'no-referrer', 'content-security-policy': CSP,
} })

async function admin(request, env, path) {
  if (request.method === 'GET') {
    const q = new URL(request.url).searchParams
    if (path === '/admin') return html(page)
    if (path === '/admin/lessons') return html(lessonsPage)
    const now = Date.now(), today = new Date(now).toISOString().slice(0, 10)
    if (path === '/admin/api/lessons') return cached('lessons', 600, q.has('fresh'), () => lessons.summary(env.DB))
    if (path === '/admin/api/projectors') return json(await projectors(env.DB))
    if (path === '/admin/api/projector') return isId(q.get('id')) ? json(await projector(env.DB, q.get('id'), now)) : no(400, 'id')
    if (path === '/admin/api/firsts') return cached(`firsts/${today}`, 6 * 3600, q.has('fresh'), () => firsts(env.DB, now))
    if (path === '/admin/api/usage') {
      const range = q.get('range') ?? '30'
      if (!Object.hasOwn(RANGES, range)) return no(400, 'range')
      // Kept until its buckets move on: the day, the week or the month.
      const { by, from, to } = span(range, now)
      return cached(`usage/${range}/${by === 'week' ? from : by === 'month' ? to.slice(0, 7) : to}`, RANGES[range].keepS, q.has('fresh'), () => usage(env.DB, range, now))
    }
  }
  if (request.method === 'POST') {
    // The login is a cookie, so a page elsewhere could post with it.
    if (request.headers.get('origin') !== new URL(request.url).origin) return no(403, 'origin')
    const b = await body(request)
    if (path === '/admin/api/note') {
      const text = (v, max) => typeof v === 'string' && v.length <= max
      if (!isId(b?.id) || !text(b.label, 60) || !text(b.note, 2000)) return no(400, 'note')
      const r = await env.DB.prepare('UPDATE install SET label = ?2, note = ?3 WHERE id = ?1').bind(b.id, b.label.trim(), b.note.trim()).run()
      return r.meta.changes ? json({ ok: true }) : no(404, 'this projector is gone')
    }
    const ids = b?.ids
    if (!Array.isArray(ids) || !ids.length || ids.length > 100 || !ids.every(isId)) return no(400, 'ids')
    if (path === '/admin/api/hide' || path === '/admin/api/show') {
      const set = env.DB.prepare('UPDATE install SET hidden = ?2 WHERE id = ?1')
      await env.DB.batch(ids.map(id => set.bind(id, path.endsWith('hide') ? 1 : 0)))
      return json({ ok: true })
    }
    if (path === '/admin/api/mine') {
      if (b.mine !== 0 && b.mine !== 1) return no(400, 'mine')
      const set = env.DB.prepare('UPDATE install SET mine = ?2 WHERE id = ?1')
      await env.DB.batch(ids.map(id => set.bind(id, b.mine)))
      return json({ ok: true })
    }
    if (path === '/admin/api/delete') {
      await env.DB.batch(ids.flatMap(id => forgetting(env, id)))
      return json({ ok: true })
    }
  }
  return no(404, 'not found')
}

/** What one kind of answer (there are seven) may read in a day, of the 5 million rows that are free. */
const ROWS_A_DAY = 800_000

/** An answer is kept for [keepS], and the longer the more rows it read, so reloading the page stays free at any size. */
async function cached(key, keepS, fresh, make) {
  const url = `https://polyorama.nimblex.net/cache/2/${key}`
  const hit = fresh ? undefined : await caches.default.match(url)
  if (hit) return new Response(hit.body, { headers: { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store' } })
  const made = await make()
  made.keep_s = Math.max(keepS, Math.ceil(86_400 * made.rows_read / ROWS_A_DAY))
  const text = JSON.stringify(made)
  await caches.default.put(url, new Response(text, { headers: { 'cache-control': `public, max-age=${made.keep_s}` } }))
  return new Response(text, { headers: { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store' } })
}

export default {
  async fetch(request, env, ctx) {
    const path = new URL(request.url).pathname
    const ip = request.headers.get('cf-connecting-ip') ?? '?'
    try {
      if (request.method === 'POST' && path === '/v1/report') return await report(request, env, ip)
      if (request.method === 'POST' && (path === '/v1/lessons' || path === '/v1/lessons/forget')) return await lesson(request, env, ip, path)
      if (request.method === 'POST' && path === '/v1/forget') return await forget(request, env, ip)
      if (path === '/admin' || path.startsWith('/admin/')) return ctx.access ? await admin(request, env, path) : no(403, 'login')
    } catch (e) {
      console.error(e.stack ?? String(e))
      return no(500, 'server')
    }
    return no(404, 'not found')
  },
}
