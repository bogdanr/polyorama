// What a projector may send. Anyone can post here (the app is open source, it can hold no secret), so
// everything is checked and whatever does not fit refuses the whole report.

const ID = /^(\d{4})(\d\d)(\d\d)-[a-z0-9]{4}$/
const DAY = /^\d{4}-\d\d-\d\d$/
const ITEM = /^[a-z0-9][a-z0-9_.:-]{0,47}$/
const DEVICE = /^(kinect|bt:[a-z]{1,16}|usb:[0-9a-f]{4}:[0-9a-f]{4}(:[a-z]{1,12})?)$/
const WORD = /^[A-Za-z0-9][A-Za-z0-9 _.+()-]{0,39}$/
const VERSION = /^(\d{4})\.(\d\d)\.(\d\d)-g[0-9a-f]{8}(-dirty)?$/

const PANEL = /^\d{1,5}x\d{1,5}$/

export const MAX_BODY = 16 * 1024
const MAX_DAYS = 40
const MAX_ITEMS = 60
const DAY_MS = 86_400_000
/** Before the app counted anything: no install date and no day of use is older. */
const EPOCH = '2026-10-01'

const dayOf = ms => new Date(ms).toISOString().slice(0, 10)
const realDay = d => DAY.test(d) && !Number.isNaN(Date.parse(d)) && dayOf(Date.parse(d)) === d
const int = (v, lo, hi) => Number.isInteger(v) && v >= lo && v <= hi

/** `hw`: what the projector is. */
const hardware = h => h !== null && typeof h === 'object' && PANEL.test(h.panel) && typeof h.focus === 'boolean' && typeof h.root === 'boolean' &&
  int(h.ram_mb, 0, 1_000_000) && WORD.test(h.fw) && { panel: h.panel, focus: h.focus, root: h.root, ram_mb: h.ram_mb, fw: h.fw }

/** `health`: `on` and `max_c` are minutes with power and the hottest °C (0 = unknown) of `day`, the day before it, ... */
const healthy = (h, newest) => h !== null && typeof h === 'object' && realDay(h.day) && h.day >= EPOCH && h.day <= newest &&
  Array.isArray(h.on) && Array.isArray(h.max_c) && h.on.length >= 1 && h.on.length <= 30 && h.max_c.length === h.on.length &&
  h.on.every(m => int(m, 0, 1500)) && h.max_c.every(c => int(c, 0, 150)) && int(h.lamp_h, 0, 200_000) && int(h.crashes, 0, 999) &&
  int(h.free_mb, 0, 9_999_999) && int(h.wifi_dbm, -126, 0) &&
  { day: h.day, on: h.on, max_c: h.max_c, lamp_h: h.lamp_h, crashes: h.crashes, free_mb: h.free_mb, wifi_dbm: h.wifi_dbm }

/** The checked report, or a string that says what is wrong with it. */
export function check(r, now) {
  if (r === null || typeof r !== 'object' || r.v !== 1) return 'v'
  const id = ID.exec(r.id)
  if (!id) return 'id'
  const installed = `${id[1]}-${id[2]}-${id[3]}`
  // The projector counts days in its own time zone, which can be ahead of ours.
  const newest = dayOf(now + 14 * 3_600_000)
  if (!realDay(installed) || installed < EPOCH || installed > newest) return 'install date'

  // versionCode is the minutes from 2026 to the newest commit, versionName starts with the commit's day.
  const ver = VERSION.exec(r.version)
  if (!ver || !int(r.code, 1, 2 ** 31)) return 'version'
  const built = Date.UTC(2026, 0, 1) + r.code * 60_000
  if (built > now + DAY_MS || Math.abs(built - Date.UTC(+ver[1], ver[2] - 1, +ver[3])) > 3 * DAY_MS) return 'version'

  if (!['prod', 'beta', 'off'].includes(r.channel)) return 'channel'
  if (typeof r.dev !== 'boolean') return 'dev'
  if (!WORD.test(r.model) || !WORD.test(r.soc)) return 'model'
  if (!int(r.android, 21, 99) || !int(r.walls, 1, 64)) return 'numbers'
  if (!Array.isArray(r.devices) || r.devices.length > 24 || !r.devices.every(d => typeof d === 'string' && DEVICE.test(d))) return 'devices'

  // Both came later: an app from before 2026-12-27 has neither, and one that has just started has no health yet.
  const hw = r.hw === undefined ? {} : hardware(r.hw), health = r.health === undefined ? {} : healthy(r.health, newest)
  if (!hw) return 'hw'
  if (!health) return 'health'

  if (r.days === null || typeof r.days !== 'object' || Array.isArray(r.days)) return 'days'
  const days = Object.entries(r.days)
  if (days.length > MAX_DAYS) return 'days'
  for (const [day, items] of days) {
    if (!realDay(day) || day < installed || day > newest) return `day ${day.slice(0, 10)}`
    if (items === null || typeof items !== 'object' || Array.isArray(items)) return 'items'
    const list = Object.entries(items)
    if (!list.length || list.length > MAX_ITEMS) return 'items'
    // One wall shows one thing at a time: no more minutes than that day has had anywhere on Earth.
    let left = Math.min(1500, (now - Date.parse(day)) / 60_000 + 14 * 60 + 10)
    for (const [item, use] of list) {
      if (!ITEM.test(item) || !Array.isArray(use) || use.length !== 2 || !int(use[0], 0, 5000) || !int(use[1], 0, 1500)) return 'items'
      left -= use[1]
    }
    if (left < 0) return 'minutes'
  }
  return {
    id: r.id, installed, version: r.version, channel: r.channel, dev: r.dev ? 1 : 0, model: r.model, soc: r.soc,
    android: r.android, walls: r.walls, devices: JSON.stringify([...new Set(r.devices)].sort()),
    hw: JSON.stringify(hw), health: JSON.stringify(health),
    days: days.map(([day, items]) => [day, JSON.stringify(items)]),
  }
}

export const isId = id => typeof id === 'string' && ID.test(id)

/** Whose limits an address counts for: an IPv6 home (or attacker) has a whole /64 to send from. */
export function netOf(ip) {
  if (!ip.includes(':')) return ip
  const [head, tail] = ip.split('::')
  const h = head ? head.split(':') : []
  const groups = tail === undefined ? h : [...h, ...Array(Math.max(0, 8 - h.length - (tail ? tail.split(':').length : 0))).fill('0'), ...(tail ? tail.split(':') : [])]
  return groups.slice(0, 4).map(g => g.toLowerCase().replace(/^0+(?=.)/, '')).join(':') + '::/64'
}
