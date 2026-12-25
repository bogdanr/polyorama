// Made-up projectors reporting over HTTP to `./run.sh dev`: node test/simulate.mjs [projectors] [url] [the database's folder]
// A report carries no country or time of its own, so those, and what the dashboard writes (mine, label, note, hidden), are
// put into the local database afterwards.
import { execFileSync } from 'node:child_process'
import { writeFileSync } from 'node:fs'
const [n, url] = [Number(process.argv[2] ?? 100), process.argv[3] ?? 'http://127.0.0.1:8787']
const tmp = process.env.TMPDIR ?? '/tmp', state = process.argv[4] ?? `${tmp}/polyorama-stats`
const DAY = 86_400_000, day = t => new Date(t).toISOString().slice(0, 10), pick = a => a[Math.floor(Math.random() * a.length)], some = p => Math.random() < p
const weigh = o => { const l = Object.entries(o), sum = l.reduce((s, [, w]) => s + w, 0); return () => { let r = Math.random() * sum; for (const [k, w] of l) if ((r -= w) < 0) return k; return l[0][0] } }
const scene = weigh({ travellers: 20, jungle: 16, 'app:youtube': 15, snowglobe: 9, music: 7, learn: 6, 'app:plex': 5, menu: 9, light: 5, gallery: 5, windows: 4, moon: 4, sun: 3, vms: 3, timemachine: 3, ambient: 3, varmints: 2, archeology: 2, 'app:other': 2, 'app:netflix': 2, sampler: 1, instrument: 1, mood: 1 })
const game = weigh({ pong: 6, paint: 4, fight: 3, duck: 2, hoops: 1, sport: 1 }), country = weigh({ RO: 45, DE: 14, US: 9, FR: 7, IT: 5, ES: 4, NL: 3, GB: 3, PL: 2, JP: 1 })
const VERSIONS = [2, 9, 21].map(ago => Date.now() - ago * DAY), MINE = ['Living room, left wall', 'Living room, right wall', 'Bedroom', 'Test bench', 'Kitchen']
const from = Math.max(Date.parse('2026-10-05'), Date.now() - 82 * DAY), now = Date.now(), sql = []
const text = s => `'${s.replaceAll("'", "''")}'`
let ok = 0, refused = 0
for (let i = 0; i < n; i++) {
  const mine = n >= 20 ? i < 8 : i < 1, inst = mine ? from + i * DAY : from + Math.random() ** .8 * (now - from), days = {}
  const habit = mine ? 0.75 : some(0.3) ? 0 : some(0.55) ? 0.14 : 0.6 // once, now and then, nearly daily
  const end = !mine && some(0.15) ? inst + Math.random() * (now - inst) : now, kinect = mine ? i % 2 === 0 : some(0.25), band = some(0.08)
  for (let t = inst, first = true; t < end; t += DAY, first = false) {
    const weekend = [0, 6].includes(new Date(t).getUTCDay()) ? 1.5 : 1, today = day(t) === day(now)
    if (!(first && some(0.93)) && !some(habit * weekend * (today ? 0.5 : 1))) continue
    const o = {}, add = (k, m) => { o[k] = [(o[k]?.[0] ?? 0) + 1 + Math.floor(Math.random() * 3), (o[k]?.[1] ?? 0) + m] }
    for (let k = 0; k < 1 + Math.random() * 4; k++) add(scene(), 1 + Math.floor(Math.random() ** 2 * (today ? 25 : 110)))
    if (kinect && some(0.4)) add(game(), 5 + Math.floor(Math.random() * 35))
    if (band && some(0.4)) add(pick(['muse', 'relax']), 10)
    days[day(t)] = o
  }
  const [model, soc, android] = pick([['HY300', 'sun50iw12p1', 30], ['HY300', 'sun50iw12p1', 30], ['HY450', 'rk30board', 34], ['ADT-3', 'amlogic', 31]])
  const devices = [kinect && 'kinect', band && 'bt:headband', some(0.35) && 'bt:speaker', some(0.25) && 'bt:gamepad', some(0.08) && 'bt:midi', some(0.12) && 'usb:0d8c:0014', some(0.03) && 'usb:1c75:0288', some(0.05) && 'bt:keyboard'].filter(Boolean)
  const built = VERSIONS[some(0.6) ? 0 : some(0.6) ? 1 : 2], id = `${day(inst).replaceAll('-', '')}-${Math.random().toString(36).slice(2, 6).padEnd(4, '0')}`
  const list = Object.entries(days).sort(), walls = mine ? 5 : pick([1, 1, 1, 1, 2, 2, 3]), ip = mine ? '198.51.100.7' : `198.51.${100 + (i >> 8)}.${i & 255}`
  let taken = true
  for (let k = 0; k < Math.max(1, list.length); k += 40) {
    const r = await fetch(url + '/v1/report', { method: 'POST', headers: { 'cf-connecting-ip': ip }, body: JSON.stringify({ v: 1, id, version: `${day(built).replaceAll('-', '.')}-g${Math.floor(built / DAY).toString(16).padStart(8, 'a')}`,
      code: Math.floor((built - Date.UTC(2026, 0, 1)) / 60_000), channel: some(0.9) ? 'prod' : some(0.7) ? 'beta' : 'off', dev: mine && i > 5, model, soc, android, walls, devices, days: Object.fromEntries(list.slice(k, k + 40)) }) })
    if (!r.ok) { taken = false; if (++refused < 4) console.log(r.status, await r.text()) }
  }
  if (taken) ok++
  const lastDay = list.at(-1)?.[0], last = some(0.7) && end === now ? now - Math.random() * DAY / 3 : Math.min(now, Date.parse(lastDay ?? day(inst)) + 20 * 3_600_000)
  const said = mine ? [MINE[i] ?? '', i === 0 ? 'Left wall. Kinect on the shelf above it.' : ''] : i === 9 ? ['Classroom 4B', 'Lessons every weekday morning'] : i === 10 ? ["Ana's, kitchen", 'Reported the black screen after sleep.\nFixed on 12 Dec.'] : ['', '']
  sql.push(`UPDATE install SET first_at = ${Math.floor(Math.min(now, inst) / 1000)}, last_at = ${Math.floor(Math.max(last, inst) / 1000)}, country = '${mine ? 'RO' : country()}', mine = ${mine && i < 5 ? 1 : 0}, hidden = ${n >= 20 && (i === 11 || i === 12) ? 1 : 0}, label = ${text(said[0])}, note = ${text(said[1])} WHERE id = '${id}';`)
}
console.log(`${ok} taken, ${refused} refused`)
const file = `${tmp}/polyorama-stats-simulate.sql`; writeFileSync(file, sql.join('\n'))
execFileSync(process.env.WRANGLER ?? 'npx', [...process.env.WRANGLER ? [] : ['wrangler'], 'd1', 'execute', 'polyorama-stats', '--local', '--persist-to', state, '--file', file], { stdio: ['ignore', 'ignore', 'inherit'] })
