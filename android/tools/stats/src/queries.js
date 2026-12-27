// The dashboard's numbers, one row per projector: the page itself counts, filters and compares, so marking or hiding a
// projector asks nothing of the database. A period in `usage` is a day (2026-12-25) or a compacted month (2026-12); as
// text a month sorts just before its first day, so "from the month's start" takes in both.
import { netOf } from './report.js'

/**
 * What a range is cut into. `n` buckets, and `back`: how many earlier the time it is compared with lies, always whole
 * weeks, so that no Saturday is measured against a Thursday (30 days: the 30 that ended four weeks ago).
 */
export const RANGES = {
  7: { by: 'day', n: 7, back: 7, keepS: 300 },
  30: { by: 'day', n: 30, back: 28, keepS: 600 },
  90: { by: 'week', n: 13, back: 13, keepS: 3600 }, // whole weeks from Monday; the last one is not over
  365: { by: 'month', n: 12, keepS: 6 * 3600 },
  all: { by: 'month', keepS: 6 * 3600 },
}
const EPOCH = '2026-10'
const LIST = 2000
const DAY = 86_400_000
const day = ms => new Date(ms).toISOString().slice(0, 10)
const months = p => +p.slice(0, 4) * 12 + +p.slice(5, 7)

/** The first period of [range], of the time before it, and the first one after that. */
export function span(range, now) {
  const r = RANGES[range], to = day(now)
  if (r.by === 'month') {
    const n = r.n ?? months(to) - months(EPOCH) + 1, d = new Date(now)
    const from = new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth() - n + 1, 1)).toISOString().slice(0, 7)
    return { by: r.by, n, back: 0, from, to, before: from, until: from }
  }
  const step = r.by === 'week' ? 7 * DAY : DAY
  const last = r.by === 'week' ? now - (new Date(now).getUTCDay() + 6) % 7 * DAY : now
  const first = last - (r.n - 1) * step
  return { by: r.by, n: r.n, back: r.back, from: day(first), to, before: day(first - r.back * step), until: day(first + (r.n - r.back) * step) }
}

/**
 * Every projector used in [range] or in the time before it. Bit k of `lit` is the k-th bucket, bit k of `was` the bucket
 * `back` earlier than it. items: {"pong": [starts, minutes, days of use, used in the time before]}.
 */
export async function usage(db, range, now) {
  const s = span(range, now)
  const k = s.by === 'month' ? `substr(u.period, 1, 4) * 12 + substr(u.period, 6, 2) - ${months(s.from)}`
    : `CAST(floor((julianday(u.period) - julianday(?2)) / ${s.by === 'week' ? 7 : 1}) AS INTEGER)`
  const [lit, items, since] = await db.batch([
    db.prepare(`SELECT install, SUM(CASE WHEN k >= 0 THEN days ELSE 0 END) AS days, SUM(CASE WHEN k >= 0 THEN 1 << k ELSE 0 END) AS lit,
        SUM(CASE WHEN k < 0 THEN 1 << (k + ${s.back}) ELSE 0 END) AS was
      FROM (SELECT u.install, MIN(${k}, ${s.n - 1}) AS k, SUM(u.days) AS days FROM usage u WHERE u.period >= ?1 GROUP BY 1, 2) GROUP BY install`)
      .bind(...s.by === 'month' ? [s.before] : [s.before, s.from]),
    db.prepare(`SELECT install, json_group_object(item, json_array(starts, minutes, days, was)) AS items FROM (
        SELECT u.install, j.key AS item, SUM(CASE WHEN u.period >= ?2 THEN j.value ->> 0 ELSE 0 END) AS starts,
          SUM(CASE WHEN u.period >= ?2 THEN j.value ->> 1 ELSE 0 END) AS minutes, SUM(u.period >= ?2) AS days, MAX(u.period < ?3) AS was
        FROM usage u, json_each(u.items) j WHERE u.period >= ?1 GROUP BY 1, 2) GROUP BY install`).bind(s.before, s.from, s.until),
    db.prepare('SELECT MIN(period) AS since FROM usage'),
  ])
  const by = new Map(items.results.map(r => [r.install, r.items]))
  return { range, ...s, since: since.results[0].since, made_at: Math.floor(now / 1000), rows_read: read(lit, items, since),
    use: lit.results.map(r => ({ id: r.install, days: r.days, lit: r.lit, was: r.was, items: by.get(r.install) ?? '{}' })) }
}

/** Days of use in the 28 days from the install, of those installed 28 to 180 days ago and after the counting began. */
export async function firsts(db, now) {
  const to = day(now - 28 * DAY), from = day(now - 180 * DAY)
  const r = await db.prepare(`WITH RECURSIVE n(k) AS (SELECT 0 UNION ALL SELECT k + 1 FROM n WHERE k < 27)
    SELECT i.id, COUNT(u.period) AS days FROM install i CROSS JOIN n
    LEFT JOIN usage u ON u.period = date(i.installed, '+' || n.k || ' days') AND u.install = i.id
    WHERE i.installed BETWEEN MAX(?1, (SELECT MIN(period) FROM usage)) AND ?2 GROUP BY i.id`).bind(from, to).all()
  return { from, to, made_at: Math.floor(now / 1000), rows_read: read(r), use: r.results }
}

/** Everything known about the projectors but their use; the marked and labelled ones first if there are too many. */
export async function projectors(db) {
  const r = await db.prepare(`SELECT id, installed, first_at, last_at, ip, country, dev, mine, hidden, label, note, model, soc, android, version, channel, walls, devices, hw, health
    FROM install ORDER BY mine DESC, label = '' AND note = '', last_at DESC LIMIT ${LIST}`).all()
  const total = r.results.length < LIST ? r.results.length : (await db.prepare('SELECT COUNT(*) AS n FROM install').all()).results[0].n
  for (const i of r.results) i.net = netOf(i.ip)
  return { total, bytes: r.meta.size_after ?? 0, rows_read: read(r), projectors: r.results }
}

/** One projector's use since it was installed. Looks its days up one by one: `usage` is ordered by day, not by projector. */
export async function projector(db, id, now) {
  const r = await db.prepare(`WITH RECURSIVE d(p) AS (SELECT installed FROM install WHERE id = ?1 UNION ALL SELECT date(p, '+1 day') FROM d WHERE p < ?2)
    SELECT u.period, u.days, u.items FROM (SELECT p FROM d UNION SELECT substr(p, 1, 7) FROM d) q
    CROSS JOIN usage u ON u.period = q.p AND u.install = ?1 ORDER BY 1`).bind(id, day(now + DAY)).all()
  return { rows_read: read(r), use: r.results }
}

const read = (...all) => all.reduce((s, r) => s + (r.meta.rows_read ?? 0), 0)
