import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { DatabaseSync } from 'node:sqlite'
import { server, sample, setNow, now, DAY, dayOf } from './fake.mjs'
import { netOf } from '../src/report.js'
import { span } from '../src/queries.js'

const T0 = '2026-12-25T20:00:00Z'
const rows = (s, sql) => s.db.prepare(sql).all().map(r => ({ ...r }))
const page = readFileSync(new URL('../src/admin.html', import.meta.url), 'utf8')
const between = (a, b) => page.slice(page.indexOf(a), page.indexOf(b))
/** The page's own names and counting (src/admin.html); what it needs from around it comes first. */
const counting = (...args) => new Function(...args.slice(0, -1), between('const DEVICES', '/* ---- The address') + between('/* ---- Counting:', '/* ---- Counting ends') + args.at(-1))
const own = counting('P', 'G', 'F', 'S', 'return { modelOf, take, powerOf, hottest, troubleOf, deviceName, deviceKind, kindName, deviceFull }')()
/** The page's own counting on what the server answers. */
async function dashboard(s, range = '30', who = '') {
  const get = async p => (await s.admin(`/api/${p}`)).body, P = new Map((await get('projectors')).projectors.map(p => [p.id, own.take(p)]))
  return counting('P', 'G', 'F', 'S', `
    join(); const l = people(), n = k => l.filter(p => p.group === k).length
    return { P, cmp, who: who(), ids: l.map(p => p.id).sort(), used: l.filter(p => p.lit).length, before: l.filter(p => p.before).length, again: l.filter(p => p.again).length,
      stopped: n('stopped'), fresh: n('new'), back: n('back'), weeks: WEEKS.map(w => l.filter(p => inWeeks(p, w[0])).length) }`)(P, await get(`usage?range=${range}&fresh`), await get('firsts?fresh'), { who })
}
const on = (...days) => Object.fromEntries(days.map(d => [d, { travellers: [1, 10] }]))

test('a day sent again replaces itself, a projector is one row', async () => {
  setNow(T0); const s = server()
  assert.deepEqual((await s.report(sample())).body, { ok: true, next_s: 0 })
  setNow(now() + 300_000)
  await s.report(sample({ days: { '2026-12-25': { travellers: [2, 100], pong: [1, 12] } }, walls: 3 }), { ip: '198.51.100.9' })
  const [i, ...more] = rows(s, 'SELECT * FROM install')
  assert.equal(more.length, 0)
  assert.deepEqual([i.installed, i.walls, i.ip, i.first_net, i.last_at - i.first_at, i.country], ['2026-12-25', 3, '198.51.100.9', '203.0.113.7', 300, 'RO'])
  assert.deepEqual(rows(s, 'SELECT * FROM usage'), [{ period: '2026-12-25', install: '20261225-9f3a', days: 1, items: '{"travellers":[2,100],"pong":[1,12]}' }])
})

test('what the app sends is taken (core UsageStatsTest writes the same text)', async () => {
  setNow(T0); const s = server()
  const r = await s.report(JSON.parse(readFileSync(new URL('./report.json', import.meta.url), 'utf8')))
  assert.deepEqual([r.status, r.body], [200, { ok: true, next_s: 0 }])
})

test('an idle projector left plugged in adds no rows', async () => {
  setNow(T0); const s = server()
  for (let d = 0; d < 400; d++) { setNow(Date.parse(T0) + d * DAY); assert.equal((await s.report(sample({ days: {} }))).status, 200) }
  assert.equal(rows(s, 'SELECT * FROM usage').length, 0)
  assert.equal(rows(s, 'SELECT * FROM install').length, 1)
})

test('days kept from last year arrive with the next start', async () => {
  setNow('2027-12-24T18:00:00Z'); const s = server()
  const r = await s.report(sample({ days: { '2026-12-25': { snowglobe: [1, 20] }, '2027-12-24': { snowglobe: [1, 1] } } }))
  assert.equal(r.status, 200)
  assert.equal(rows(s, 'SELECT * FROM usage').length, 2)
})

test('what does not fit is refused, and nothing of it is kept', async () => {
  setNow(T0); const s = server()
  const bad = {
    'no version': { v: 2 }, 'long id': { id: '20261225-9f3a1' }, 'no such day': { id: '20261399-9f3a' }, 'installed tomorrow': { id: '20261228-9f3a' },
    'too old': { id: '20250101-9f3a' }, 'odd version': { version: 'latest' }, 'version and code apart': { code: 100 }, 'built in the future': { code: 900_000, version: '2027.09.18-gabcdef12' },
    'before the install': { days: { '2026-12-24': { a: [1, 1] } } }, 'future day': { days: { '2026-12-28': { a: [1, 1] } } }, 'no items': { days: { '2026-12-25': {} } },
    'too many minutes': { days: { '2026-12-25': { a: [1, 1000], b: [1, 1200] } } }, 'text minutes': { days: { '2026-12-25': { a: [1, '1'] } } }, 'negative': { days: { '2026-12-25': { a: [1, -5] } } },
    'html item': { days: { '2026-12-25': { '<b>': [1, 1] } } }, 'html model': { model: '<script>' }, 'device name': { devices: ["bt:Ana's AirPods"] }, 'list of days': { days: [] },
    'many items': { days: { '2026-12-25': Object.fromEntries([...Array(61)].map((_, i) => [`i${i}`, [1, 1]])) } }, 'walls': { walls: 0 }, 'proto': { days: null },
  }
  let n = 0
  for (const [what, over] of Object.entries(bad)) { if (++n % 25 === 0) setNow(now() + 60_000); assert.equal((await s.report(sample(over))).status, 400, what) }
  setNow(now() + 60_000)
  for (const b of ['', 'null', '[]', '{', '7', JSON.stringify(sample({ x: 'y'.repeat(20_000) }))]) assert.equal((await s.report(b)).status, 400)
  assert.equal(rows(s, 'SELECT * FROM install').length + rows(s, 'SELECT * FROM usage').length, 0)
})

const id = n => `20261225-${n.toString(36).padStart(4, '0')}`

test('one network: 30 reports a minute, 20 new installs a day', async () => {
  setNow(T0); const s = server()
  let ok = 0
  for (let i = 0; i < 40; i++) if ((await s.report(sample())).status === 200) ok++
  assert.equal(ok, 30)
  for (let i = 0; i < 60; i++) { setNow(now() + 10_000); await s.report(sample({ id: id(i) })) }
  assert.equal(rows(s, 'SELECT * FROM install').length, 20)
  // Used up: known and unknown IDs get the same answer.
  setNow(now() + 60_000)
  assert.deepEqual(await s.report(sample()), await s.report(sample({ id: id(999) })))
  assert.equal((await s.report(sample({ id: id(999) }), { ip: '198.51.100.1' })).status, 200)
  setNow(now() + DAY)
  assert.equal((await s.report(sample())).status, 200)
})

test('all networks: 500 new installs a day, known projectors go on', async () => {
  setNow(T0); const s = server()
  await s.report(sample({ id: '20261220-aaaa' }))
  for (let i = 0; i < 600; i++) await s.report(sample({ id: id(i) }), { ip: `198.51.${i >> 8}.${i & 255}` })
  assert.equal(rows(s, 'SELECT * FROM install').length, 500)
  assert.equal((await s.report(sample({ id: '20261220-aaaa' }), { ip: '192.0.2.1' })).status, 200)
})

test('an IPv6 home is one network', () => {
  assert.equal(netOf('203.0.113.7'), '203.0.113.7')
  assert.equal(netOf('2001:db8:1:2:3:4:5:6'), '2001:db8:1:2::/64')
  assert.equal(netOf('2001:0DB8:1:2::9'), '2001:db8:1:2::/64')
  assert.equal(netOf('2001:db8::1'), '2001:db8:0:0::/64')
  assert.equal(netOf('::1'), '0:0:0:0::/64')
})

test('forget deletes one projector and answers the same for any id', async () => {
  setNow(T0); const s = server()
  await s.report(sample()); await s.report(sample({ id: id(1) }))
  const a = await s.call('POST', '/v1/forget', { id: '20261225-9f3a' }), b = await s.call('POST', '/v1/forget', { id: '20261225-zzzz' })
  assert.deepEqual(a, b)
  assert.deepEqual(rows(s, 'SELECT id FROM install'), [{ id: id(1) }])
  assert.deepEqual(rows(s, 'SELECT install FROM usage'), [{ install: id(1) }])
  assert.equal((await s.call('POST', '/v1/forget', { id: '%' })).status, 400)
})

test('the dashboard needs the login, and its posts our own page', async () => {
  setNow(T0); const s = server(); await s.report(sample())
  for (const p of ['/admin', '/admin/', '/admin/api/projectors', '/admin/api/usage', '/admin/api/firsts', '/admin/api/projector?id=20261225-9f3a']) assert.equal((await s.call('GET', p)).status, 403, p)
  for (const p of ['delete', 'hide', 'show', 'mine', 'note']) assert.equal((await s.call('POST', `/admin/api/${p}`, { ids: ['20261225-9f3a'], id: '20261225-9f3a', mine: 1, label: 'x', note: '' })).status, 403, p)
  for (const origin of [null, 'https://evil.test']) for (const p of ['delete', 'mine']) assert.equal((await s.admin(`/api/${p}`, { ids: ['20261225-9f3a'], mine: 1 }, { origin })).status, 403)
  assert.deepEqual(rows(s, 'SELECT mine, hidden, label FROM install'), [{ mine: 0, hidden: 0, label: '' }])
  assert.match((await s.admin('')).body, /<title>Polyorama</)
  assert.equal((await s.call('GET', '/')).status, 404)
})

test('other people, mine, everyone; hidden ones nowhere until shown again', async () => {
  setNow(T0); const s = server()
  for (const [i, dev] of [[1, false], [2, true], [3, false], [4, false]]) await s.report(sample({ id: id(i), dev }))
  assert.equal((await s.admin('/api/mine', { ids: [id(1)], mine: 1 })).status, 200)
  assert.equal((await s.admin('/api/hide', { ids: [id(3)] })).status, 200)
  const both = async () => [(await dashboard(s)).ids, (await dashboard(s, '30', 'mine')).ids, (await dashboard(s, '30', 'all')).used]
  assert.deepEqual(await both(), [[id(4)], [id(1), id(2)], 3]) // a development build is mine without a mark
  assert.equal((await s.admin('/api/show', { ids: [id(3)] })).status, 200)
  assert.deepEqual(await both(), [[id(3), id(4)], [id(1), id(2)], 4])
  setNow(now() + 300_000); await s.report({ ...sample({ id: id(1) }), mine: 0 }) // a report never takes the mark away
  assert.deepEqual((await dashboard(s, '30', 'mine')).ids, [id(1), id(2)])
  await s.admin('/api/mine', { ids: [id(1)], mine: 0 })
  assert.deepEqual((await dashboard(s, '30', 'mine')).ids, [id(2)])
  for (const bad of [{ ids: [id(1)] }, { ids: [id(1)], mine: true }, { ids: ['%'], mine: 1 }, { ids: [], mine: 1 }]) assert.equal((await s.admin('/api/mine', bad)).status, 400)
  await s.admin('/api/hide', { ids: [id(1), id(3), id(4)] })
  assert.equal((await dashboard(s)).who, 'mine') // nobody else yet: my own, rather than an empty page
})

test('a period is compared with whole weeks back', () => {
  for (const t of [T0, '2026-12-27T23:59:00Z', '2026-12-28T00:00:00Z', '2027-03-01T12:00:00Z', '2028-02-29T12:00:00Z']) {
    const at = Date.parse(t), week = d => new Date(d).getUTCDay(), days = (a, b) => (Date.parse(b) - Date.parse(a)) / DAY
    const [a, b, c] = ['7', '30', '90'].map(r => span(r, at))
    assert.deepEqual([days(a.before, a.from), days(b.before, b.from), days(c.before, c.from)], [7, 28, 91])
    for (const s of [a, b, c]) assert.equal(week(s.before), week(s.from))
    assert.deepEqual([week(c.from), days(a.from, a.to), days(b.from, b.to), days(b.from, b.until)], [1, 6, 29, 2])
  }
  assert.deepEqual([span('all', Date.parse(T0)).n, span('365', Date.parse(T0)).from], [3, '2026-01'])
})

test('used = earlier - stopped + new + back after a break', async () => {
  setNow(T0); const s = server(), put = (n, day, ...days) => s.report(sample({ id: `${day.replaceAll('-', '')}-${n}`, days: on(...days) }), { ip: `192.0.2.${n.charCodeAt(0)}` })
  // 30 days: 26 Nov to today, against 29 Oct to 27 Nov
  await put('aaaa', '2026-10-05', '2026-10-05', '2026-11-10', '2026-12-10') // stayed
  await put('bbbb', '2026-10-05', '2026-10-29') // stopped, on the first day that counts
  await put('cccc', '2026-10-05', '2026-10-28', '2026-12-20') // back: not used in the 30 days before
  await put('dddd', '2026-12-01', '2026-12-01') // new
  await put('eeee', '2026-10-05', '2026-11-27') // the two days both have: used, used before, but not again
  await put('ffff', '2026-10-05', '2026-10-06') // neither
  const d = await dashboard(s)
  assert.deepEqual([d.cmp, d.used, d.before, d.stopped, d.fresh, d.back, d.again], [true, 4, 3, 1, 1, 1, 1])
  assert.equal(d.used, d.before - d.stopped + d.fresh + d.back)
  const w = await dashboard(s, '7')
  assert.deepEqual([w.cmp, w.used, w.before, w.stopped, w.fresh, w.back], [true, 1, 0, 0, 0, 1])
  // The earlier 13 weeks began before the counting did: nothing is compared, rather than a wrong number.
  const q = await dashboard(s, '90')
  assert.deepEqual([q.cmp, q.used, q.before, q.stopped], [false, 6, 0, 0])
  assert.equal((await s.admin('/api/usage?range=9')).status, 400)
  assert.equal((await s.admin('/api/usage?range=toString')).status, 400)
})

test('what was used: starts, minutes, days, and whether before', async () => {
  setNow(T0); const s = server()
  await s.report(sample({ id: '20261201-aaaa', days: { '2026-12-14': { pong: [1, 9] }, '2026-12-15': { sun: [1, 3] }, '2026-12-20': { pong: [2, 30], sun: [1, 5] }, '2026-12-25': { pong: [1, 10] } } }))
  const g = (await s.admin('/api/usage?range=7')).body
  assert.deepEqual(g.use.map(u => [u.days, u.lit, u.was, JSON.parse(u.items)]), [[2, 0b1000010, 0b1100, { pong: [3, 40, 2, 1], sun: [1, 5, 1, 1] }]])
  assert.equal((await s.admin('/api/usage?range=90')).body.use[0].lit, 0b1100000000000) // weeks: the one from Monday 14 December, and this one
  // A projector where it is already tomorrow was used today.
  await s.report(sample({ id: '20261226-bbbb', days: on('2026-12-26') }))
  assert.equal((await s.admin('/api/usage?range=7&fresh')).body.use.find(u => u.id === '20261226-bbbb').lit, 0b1000000)
})

test('an answer is kept, a longer one the more it read; Refresh reads again', async () => {
  setNow(T0); const s = server(); await s.report(sample())
  const n = async q => (await s.admin(`/api/usage?range=30${q}`)).body.use.length
  assert.equal(await n(''), 1)
  await s.report(sample({ id: id(1) }))
  assert.deepEqual([await n(''), await n('&fresh'), await n('')], [1, 2, 2])
  assert.equal((await s.admin('/api/projectors')).body.projectors.length, 2) // the list is always new
})

test('the first four weeks: only who had all of them', async () => {
  setNow(T0); const s = server(), put = (n, day, days) => s.report(sample({ id: `${day.replaceAll('-', '')}-${n}`, days }), { ip: `192.0.2.${n.charCodeAt(0)}` })
  const run = (from, n, step = 1) => on(...Array.from({ length: n }, (_, i) => dayOf(Date.parse(from) + i * step * DAY)))
  await put('aaaa', '2026-10-10', {}) // never
  await put('bbbb', '2026-10-10', { ...run('2026-10-10', 1), ...run('2026-11-07', 9) }) // one day; the 29th day and later do not count
  await put('cccc', '2026-10-10', run('2026-10-10', 4, 9)) // the 1st, 10th, 19th and 28th day
  await put('dddd', '2026-11-27', run('2026-11-27', 13)) // installed 28 days ago
  await put('eeee', '2026-11-28', run('2026-11-28', 13)) // 27 days ago: not yet
  await put('ffff', '2026-10-01', run('2026-10-10', 5)) // before the counting began
  assert.deepEqual((await dashboard(s)).weeks, [1, 1, 1, 0, 1])
})

test('one projector: its own days, folded months too', async () => {
  setNow('2027-01-20T12:00:00Z'); const s = server()
  await s.report(sample({ days: on('2026-12-25', '2026-12-26', '2027-01-03') })); await s.report(sample({ id: id(1), days: on('2026-12-30') }))
  const get = async () => (await s.admin('/api/projector?id=20261225-9f3a')).body.use.map(u => [u.period, u.days])
  assert.deepEqual(await get(), [['2026-12-25', 1], ['2026-12-26', 1], ['2027-01-03', 1]])
  s.compact('2026-12')
  assert.deepEqual(await get(), [['2026-12', 2], ['2027-01-03', 1]])
  assert.deepEqual((await s.admin(`/api/projector?id=${id(9)}`)).body.use, [])
  assert.equal((await s.admin('/api/projector?id=%25')).status, 400)
})

test('0002 goes on a database that is in use', () => {
  const db = new DatabaseSync(':memory:'), sql = n => readFileSync(new URL(`../migrations/${n}.sql`, import.meta.url), 'utf8')
  db.exec(sql('0001_init'))
  db.exec("INSERT INTO install (id, installed, first_at, last_at, ip, first_net, country, hidden, dev, label, note, model, soc, android, version, channel, walls, devices) VALUES ('20261225-9f3a', '2026-12-25', 1, 2, '192.0.2.1', '192.0.2.1', 'RO', 0, 0, 'Kitchen', 'n', 'HY300', 's', 30, 'v', 'prod', 1, '[]')")
  db.exec(sql('0002_mine'))
  assert.deepEqual({ ...db.prepare('SELECT label, mine FROM install').get() }, { label: 'Kitchen', mine: 0 })
})

test('the page knows every name the app sends, and says nothing about the rest', () => {
  const app = p => readFileSync(new URL(`../../../${p}`, import.meta.url), 'utf8'), scenes = app('core/src/main/kotlin/io/github/bogdanr/polyorama/core/scene/Scenes.kt'), stats = app('agent/src/main/java/io/github/bogdanr/polyorama/agent/stats/Stats.kt')
  const items = new Function(between('const ITEMS = {', 'const DEVICES') + 'return ITEMS')(), scene = v => scenes.match(new RegExp(`val ${v} = SceneDef\\((?:"([a-z0-9]+)"|[\\w.]+\\.SCENE)`))[1] ?? v.toLowerCase()
  const builtIn = scenes.match(/val builtIn = listOf\(([^)]+)\)/)[1].split(',').map(v => scene(v.trim()))
  const screens = stats.match(/SCREENS = mapOf\(([\s\S]+?)\n {8}\)/)[1], sent = [...builtIn, 'vms', 'sampler', 'menu', 'light', 'ambient', 'mood', 'app:other',
    ...[...screens.matchAll(/to (?:Catalog\.([A-Z]+)|"([a-z]+)")/g)].map(m => (m[1] ?? m[2]).toLowerCase()), ...[...stats.match(/APPS = [\s\S]+?\n {8}\}/)[0].matchAll(/-> "([a-z]+)"/g)].map(m => 'app:' + m[1])]
  assert.deepEqual(Object.keys(items).sort(), [...new Set(sent)].sort())
})

test('what the projector is and how it does: the latest only, and an older app may leave it out', async () => {
  setNow(T0); const s = server()
  const hw = { panel: '1920x1080', focus: true, root: true, ram_mb: 1961, fw: 'Projector_20260824.180914' }
  const health = { day: '2026-12-25', on: [600, 1440], max_c: [71, 0], lamp_h: 127, crashes: 0, free_mb: 9137, wifi_dbm: -61 }
  const get = async () => { const [i] = (await s.admin('/api/projectors')).body.projectors; return [JSON.parse(i.hw), JSON.parse(i.health)] }
  assert.equal((await s.report({ ...sample(), devices: ['usb:0d8c:0102:audio', 'usb:0d8c:0102'] })).status, 200)
  assert.deepEqual(await get(), [{}, {}])
  assert.equal((await s.report({ ...sample(), hw, health: { ...health, extra: 'x' } })).status, 200)
  assert.deepEqual(await get(), [hw, health])
  for (const bad of [{ hw: null }, { hw: { ...hw, panel: '<b>' } }, { hw: { ...hw, focus: 1 } }, { health: null }, { health: [] }, { health: { ...health, on: [1501, 0] } },
    { health: { ...health, on: [1] } }, { health: { ...health, on: Array(31).fill(1), max_c: Array(31).fill(1) } }, { health: { ...health, day: '2027-02-01' } }, { health: { ...health, wifi_dbm: 5 } }])
    assert.equal((await s.report({ ...sample(), ...bad })).status, 400, JSON.stringify(bad))
  assert.deepEqual(await get(), [hw, health])
})

test('the name in the shop, or honestly what the chip tells', () => {
  const name = (raw, soc = 'sun50iw12p1', old = false) => own.modelOf(raw, soc, old).name, H726 = 'sun50iw15p1'
  for (const [raw, shop] of Object.entries({ HY450MAX: 'HY450 Max', HY350MAX: 'HY350 Max', HY350: 'HY350', HY300Pro: 'HY300 Pro', 'HY300 Pro+': 'HY300 Pro+', HY300HIFI: 'HY300 Pro', HY450C: 'HY450C', hy300_pro_plus: 'HY300 Pro+', HY300: 'HY300',
    'HY320 Mini': 'HY320 Mini', 'Smart Beam X1': 'Smart Beam X1', constructor: 'constructor', HY300constructor: 'HY300 constructor' })) assert.equal(name(raw), shop, raw)
  for (const raw of ['ADT-3', 'adt3', 'rk3566_rgo', 'HY350']) assert.deepEqual([name(raw, H726, true), name(raw, 'sun50iw12p1', true)], ['HY450 or HY350 Max', 'HY300 or HY350'], raw)
  assert.deepEqual([name('HY450MAX', H726, true), name('ADT-3', 'amlogic', true), name('HY350', H726, false)], ['HY450 Max', 'ADT-3', 'HY350'])
  assert.equal(own.modelOf('ADT-3', H726, true).vague, 'app too old to say')
  assert.notEqual(own.modelOf('ADT-3', H726, false).vague, 'app too old to say') // a new app that found no better name
})

const AT = Date.parse('2026-12-25T20:00:00Z') / 1000, HW = '{"panel":"1280x720","focus":false,"root":false,"ram_mb":998,"fw":"f"}'
/** A projector of the dashboard, heard from [silent] days ago, with these hours a day; the first of them is the day of the report. */
const kept = (hours, silent = 0, health = {}, over = {}) => own.take({ last_at: AT - silent * 86400, model: 'HY300Pro', soc: 'sun50iw12p1', devices: '[]', hw: HW,
  health: JSON.stringify({ day: dayOf((AT - silent * 86400) * 1000), on: hours.map(h => Math.round(h * 60)), max_c: hours.map(() => 60), lamp_h: 1, crashes: 0, free_mb: 5000, wifi_dbm: -50, ...health }), ...over }, AT)

test('how it is kept on: always, most of the day, only for use, off, too early', () => {
  const days = (h, n = 7) => [1, ...Array(n).fill(h), 2], is = (...a) => { const w = kept(...a).power; return [w.kind, w.habit, w.group] }
  assert.deepEqual(is(days(24)), ['always', 'always', 'always'])
  assert.deepEqual([is(days(23))[0], is(days(22.9))[0], is(days(12))[0], is(days(11.9))[0], is(days(0))[0]], ['always', 'most', 'most', 'use', 'use'])
  assert.deepEqual(is(days(24, 6)), ['early', 'early', 'unsure']) // the first day and the day of the report are not whole
  assert.deepEqual([kept(days(24, 6)).power.days, kept([5]).power.days], [6, 0])
  const w = kept([9, 24, 0, 24, 0, 24, 0, 24, 0, 3]).power // a day off is no hours, not an unknown day
  assert.deepEqual([w.kind, w.h, w.days, w.none], ['most', 12, 8, 4])
  assert.equal(kept([1, ...Array(14).fill(24), ...Array(15).fill(0)]).power.kind, 'always') // only the last 14 whole days
  // One that is always on is missed after two days, one that is switched on for use after fourteen, whatever is known of it.
  assert.deepEqual([is(days(24), 1.9)[0], is(days(24), 2.1), is(days(15), 2.1)[0]], ['always', ['off', 'always', 'off'], 'off'])
  assert.deepEqual([is(days(3), 13.9)[0], is(days(3), 14.1)[0], is([1], 3)[0], is([1], 15)[0]], ['use', 'off', 'early', 'off'])
  const old = n => kept([], n, {}, { hw: '{}', health: '{}' }).power
  assert.deepEqual([old(3).kind, old(3).group, old(15).kind], ['old', 'unsure', 'off'])
  assert.deepEqual([kept([], 0, {}, { health: '{}' }).power.kind, kept([], 0, {}, { health: '{}' }).hot], ['early', null]) // started a minute ago
})

test('the hottest of 30 days, and what is worth a look', () => {
  const hot = (max_c, silent = 0, h = {}) => kept(max_c.map(() => 5), silent, { max_c, ...h })
  assert.deepEqual(hot([60, 0, 91, 91]).hot, { c: 91, day: '2026-12-23' })
  assert.equal(hot([0, 0]).hot, null)
  assert.deepEqual(hot([60, 95], 29).hot, { c: 60, day: '2026-11-26' }) // the day before is 30 days ago
  assert.equal(hot([95, 95], 40).hot, null)
  const t = p => Object.keys(p.trouble).filter(k => p.trouble[k])
  assert.deepEqual([t(hot([89])), t(hot([90])), t(hot([60, 60, 60, 60, 60, 60, 90])), t(hot([60, 60, 60, 60, 60, 60, 60, 90]))], [[], ['hot'], ['hot'], []]) // of the last 7 days
  assert.deepEqual([t(hot([60], 0, { crashes: 1 })), t(hot([60], 0, { free_mb: 499 })), t(hot([60], 0, { free_mb: 500 })), t(hot([60], 0, { free_mb: 0 }))], [['crash'], ['full'], [], []]) // 0: not known
  assert.deepEqual([t(hot([60], 0, { wifi_dbm: -80 })), t(hot([60], 0, { wifi_dbm: -79 })), t(hot([60], 0, { wifi_dbm: 0 }))], [['wifi'], [], []]) // 0: no Wi-Fi
  assert.deepEqual(t(hot([95], 8, { crashes: 3, free_mb: 10, wifi_dbm: -90 })), []) // not heard from for a week: nothing to do now
  assert.deepEqual(t(kept([], 0, {}, { hw: '{}', health: '{}' })), [])
})

test('devices have names people know; the camera inside the projector is not one', () => {
  const n = own.deviceName
  assert.deepEqual(['usb:0d8c:0102:audio', 'usb:0d8c:0102', 'usb:ffff:0001:audio', 'usb:046d:c52b', 'usb:ffff:0001', 'usb:ffff:0001:toaster', 'usb:ffff:0001:constructor', 'kinect', 'bt:speaker', 'bt:toaster'].map(n),
    ['USB sound, C-Media', 'USB sound, C-Media', 'USB sound', 'USB device, Logitech', 'USB device', 'USB device', 'USB device', 'Kinect', 'Bluetooth speaker', 'bt:toaster'])
  assert.equal(own.deviceFull('usb:0d8c:0102:audio'), 'USB sound, C-Media (0d8c:0102)')
  assert.deepEqual([own.deviceKind('usb:0d8c:0102:audio'), own.kindName('usb:audio')], ['usb:audio', 'USB sound'])
  assert.deepEqual(kept([1], 0, {}, { devices: '["kinect","usb:9876:abcd","usb:9876:abcd:camera","usb:9876:abce"]' }).devices, ['kinect', 'usb:9876:abce'])
  // Every kind the app can send has a name here.
  const kinds = readFileSync(new URL('../../../core/src/main/kotlin/io/github/bogdanr/polyorama/core/stats/UsageStats.kt', import.meta.url), 'utf8').split('object UsbKind')[1].split('class ReportPace')[0]
  for (const [, k] of kinds.matchAll(/-> "([a-z]+)"/g)) assert.equal(own.deviceKind(`usb:0000:0000:${k}`), `usb:${k}`)
})

test('a label and a note are ours: a report never touches them', async () => {
  setNow(T0); const s = server(); await s.report(sample())
  const of = '20261225-9f3a', get = async () => { const [i] = (await s.admin('/api/projectors')).body.projectors; return [i.label, i.note] }
  assert.equal((await s.admin('/api/note', { id: of, label: ' Mine, p2 ', note: 'Living room\nleft wall' })).status, 200)
  setNow(now() + 300_000); await s.report({ ...sample(), label: 'theirs', note: 'theirs' })
  assert.deepEqual(await get(), ['Mine, p2', 'Living room\nleft wall'])
  for (const bad of [{ id: of, label: 'x'.repeat(61), note: '' }, { id: of, label: 'x' }, { id: '%', label: '', note: '' }]) assert.equal((await s.admin('/api/note', bad)).status, 400)
  assert.equal((await s.admin('/api/note', { id: id(9), label: 'x', note: '' })).status, 404)
  assert.equal((await s.call('POST', '/admin/api/note', { id: of, label: 'x', note: '' })).status, 403)
  assert.deepEqual(await get(), ['Mine, p2', 'Living room\nleft wall'])
})

test('compacting a month changes no total', async () => {
  setNow('2027-02-10T12:00:00Z'); const s = server()
  for (let k = 0; k < 5; k++) {
    const days = {}
    for (let d = 0; d < 38; d += k + 1) days[dayOf(Date.parse('2026-12-25') + d * DAY)] = { travellers: [1, 10 + d], [`x${d % 3}`]: [2, 5] }
    await s.report(sample({ id: id(k), days }))
  }
  const read = async () => (await s.admin('/api/usage?range=all&fresh')).body.use.map(u => ({ ...u, items: Object.entries(JSON.parse(u.items)).sort().map(([i, [starts, minutes]]) => [i, starts, minutes]) })) // days of one item are not kept in a folded month
  const before = await read()
  s.compact('2026-12')
  assert.equal(rows(s, "SELECT * FROM usage WHERE period LIKE '2026-12%'").length, 5)
  assert.deepEqual(await read(), before)
  s.compact('2026-12') // again: the same
  assert.deepEqual(await read(), before)
  // A day that arrives after the compaction counts too, and folds in with the next one.
  await s.report(sample({ id: id(4), days: { '2026-12-26': { late: [1, 7] } } }))
  const late = await read()
  s.compact('2026-12')
  assert.deepEqual(await read(), late)
  assert.deepEqual(late.find(u => u.id === id(4)).items.find(i => i[0] === 'late'), ['late', 1, 7])
})

test('lessons: what the app sends is taken once, holds no address, and goes when the parent says so', async () => {
  setNow('2026-12-29T10:00:00Z'); const s = server()
  const page = JSON.parse(readFileSync(new URL('./lessons.json', import.meta.url), 'utf8')), send = (o, over) => s.call('POST', '/v1/lessons', { ...page, ...over }, o)
  assert.deepEqual((await send()).body, { ok: true })
  assert.equal((await send({ ip: '198.51.100.9' })).status, 200)
  assert.equal(rows(s, 'SELECT * FROM lesson_answer').length, 2)
  assert.deepEqual(rows(s, 'SELECT * FROM lesson_child').map(c => [c.grade, c.program, c.gone]), [[8, 'ro-en8-2027', 0]])
  assert.ok(!/203\.0|198\.51|RO"/.test(JSON.stringify([rows(s, 'SELECT * FROM lesson_child'), rows(s, 'SELECT * FROM lesson_answer')])))
  assert.equal(rows(s, 'SELECT * FROM install').length, 0)
  const sum = (await s.admin('/api/lessons')).body
  assert.deepEqual(sum.kinds, [{ kind: 'ex_eq:eqsub', n: 2, right: 0, kids: 1, ms: 9000 }])
  assert.deepEqual([sum.wrong[0].given, sum.wrong[0].n, sum.kids[0].code], ['−4', 2, page.code.slice(0, 8)])
  assert.match((await s.admin('/lessons')).body, /<title>Lessons/)
  assert.equal((await s.call('GET', '/admin/api/lessons')).status, 403)
  assert.equal((await s.call('POST', '/v1/lessons/forget', { code: page.code })).status, 200)
  await send()
  assert.equal(rows(s, 'SELECT * FROM lesson_answer').length, 0, 'answers still on their way are thrown away')
  assert.deepEqual(rows(s, 'SELECT grade, program, version, gone FROM lesson_child'), [{ grade: 0, program: '', version: '', gone: 1 }])
})

test('lessons: what does not fit is refused, a wrong clock loses only its own, a year is the most kept', async () => {
  setNow('2026-12-29T10:00:00Z'); const s = server()
  const page = JSON.parse(readFileSync(new URL('./lessons.json', import.meta.url), 'utf8')), a = page.answers[0]
  const w = (i, v) => ({ answers: [a.with(i, v)] })
  for (const over of [{ code: 'x' }, { source: 'p3' }, { grade: 9 }, { program: '<b>' }, { version: '' }, { answers: [] }, { answers: Array(201).fill(a) }, w(2, 'A B'), w(4, 'x'.repeat(81)), w(5, true), w(7, 'zz'), { v: 2 }])
    assert.equal((await s.call('POST', '/v1/lessons', { ...page, ...over })).status, 400, JSON.stringify(over).slice(0, 60))
  setNow(now() + 60_000)
  assert.equal((await s.call('POST', '/v1/lessons', { ...page, answers: [a, a.with(0, 9).with(1, 5)] })).status, 200)
  assert.equal(rows(s, 'SELECT * FROM lesson_answer').length, 1)
  setNow(now() + 370 * DAY)
  await s.call('POST', '/v1/lessons', { ...page, code: 'f'.repeat(32), answers: [a.with(1, Math.floor(now() / 1000))] })
  assert.deepEqual(rows(s, 'SELECT code FROM lesson_child').map(c => c.code[0]), ['f'])
  assert.equal(rows(s, 'SELECT * FROM lesson_answer').length, 1)
})
