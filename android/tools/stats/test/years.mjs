// How big it gets and how long the dashboard takes: node test/years.mjs [projectors] [years], every one used every day.
import { server, setNow, DAY, dayOf } from './fake.mjs'
const [n, years] = [Number(process.argv[2] ?? 100), Number(process.argv[3] ?? 5)]
const s = server(), start = Date.parse('2027-01-01'), scenes = 'travellers jungle gallery windows music timemachine pong sun moon archeology learn vms app:youtube app:plex'.split(' ')
const inst = s.db.prepare("INSERT INTO install (id, installed, first_at, last_at, ip, first_net, country, hidden, dev, model, soc, android, version, channel, walls, devices) VALUES (?, '2027-01-01', ?, ?, '203.0.113.7', '203.0.113.7', 'RO', 0, 0, 'HY300', 'sun50iw12p1', 30, '2026.12.20-gabcdef12', 'prod', 1, '[\"bt:speaker\",\"kinect\"]')")
const use = s.db.prepare('INSERT INTO usage VALUES (?, ?, 1, ?)')
const end = start + years * 365 * DAY
s.db.exec('BEGIN')
for (let i = 0; i < n; i++) inst.run(`20270101-${i.toString(36).padStart(4, '0')}`, start / 1000, end / 1000)
for (let t = start; t < end; t += DAY) for (let i = 0; i < n; i++) {
  const o = {}; for (let k = 0; k < 6; k++) o[scenes[(i + k * 5 + t / DAY) % scenes.length]] = [k + 1, 20 + k * 9]
  use.run(dayOf(t), `20270101-${i.toString(36).padStart(4, '0')}`, JSON.stringify(o))
}
s.db.exec('COMMIT'); setNow(end - 3_600_000)
const rows = n * years * 365
for (const r of ['7', '30', '90', '365', 'all']) {
  const t = performance.now(), b = (await s.admin(`/api/usage?range=${r}`)).body
  console.log(`${r.padEnd(4)} ${(performance.now() - t).toFixed(0)} ms, ${b.use.length} used`)
}
const { bytes } = (await s.admin('/api/projectors')).body
console.log(`${n} projectors, ${years} years: ${rows} rows, ${(bytes / 1e6).toFixed(1)} MB, ${(bytes / rows).toFixed(0)} bytes a row`)
