// The lesson answers a parent agreed to send (README.md "Lessons"). Kept apart from the usage statistics: another code,
// other tables, no address and no country.
const CODE = /^[0-9a-f]{32}$/
const SOURCE = /^[0-9a-f]{12}$/
const PROGRAM = /^[a-z0-9-]{0,24}$/
const SKILL = /^[a-z0-9_]{1,24}$/
const HOW = /^[fargp][rkw]$/
const VERSION = /^[A-Za-z0-9.-]{1,48}$/

export const MAX_LESSONS = 96 * 1024
const PAGE = 200
const YEAR_S = 365 * 86_400
const EPOCH_S = Date.UTC(2026, 9, 1) / 1000
/** Answers one child can have here: ten years of a hundred a day. A code that has them all takes no more. */
const MOST = 365_000

export const isCode = c => typeof c === 'string' && CODE.test(c)
const int = (v, lo, hi) => Number.isInteger(v) && v >= lo && v <= hi
const text = (v, max) => typeof v === 'string' && v.length <= max && !/[\u0000-\u001f]/.test(v)

/** The checked answers, or a string that says what is wrong with them. */
export function check(r, now) {
  if (r === null || typeof r !== 'object' || r.v !== 1) return 'v'
  if (!isCode(r.code)) return 'code'
  if (typeof r.source !== 'string' || !SOURCE.test(r.source)) return 'source'
  if (!int(r.grade, 0, 8) || typeof r.program !== 'string' || !PROGRAM.test(r.program)) return 'grade'
  if (typeof r.version !== 'string' || !VERSION.test(r.version)) return 'version'
  if (!Array.isArray(r.answers) || r.answers.length < 1 || r.answers.length > PAGE) return 'answers'
  const newest = now / 1000 + 86_400
  for (const a of r.answers) {
    if (!Array.isArray(a) || a.length !== 8) return 'answer'
    const [seq, at, skill, item, given, ok, ms, how] = a
    if (!int(seq, 1, 2 ** 40) || !Number.isInteger(at) || typeof skill !== 'string' || !SKILL.test(skill) || !text(item, 80) || !text(given, 80) ||
      (ok !== 0 && ok !== 1) || !int(ms, 0, 86_400_000) || typeof how !== 'string' || !HOW.test(how)) return 'answer'
  }
  // A projector whose clock is wrong loses those answers, not the whole page of them.
  return { ...r, answers: r.answers.filter(a => a[1] >= EPOCH_S && a[1] <= newest) }
}

export async function store(db, r, now, newPerDay) {
  const at = Math.floor(now / 1000), today = at - at % 86_400
  const [mine, fresh, size] = await db.batch([
    db.prepare('SELECT gone FROM lesson_child WHERE code = ?1').bind(r.code),
    db.prepare('SELECT COUNT(*) AS n FROM lesson_child WHERE first_at >= ?1').bind(today),
    db.prepare('SELECT COUNT(*) AS n FROM lesson_answer WHERE code = ?1').bind(r.code),
  ])
  if (mine.results[0]?.gone || size.results[0].n >= MOST) return 'gone'
  if (!mine.results.length && fresh.results[0].n >= newPerDay) return 'tomorrow'
  await db.batch([
    db.prepare(`INSERT INTO lesson_child (code, first_at, last_at, grade, program, version) VALUES (?1, ?2, ?2, ?3, ?4, ?5)
      ON CONFLICT (code) DO UPDATE SET last_at = ?2, grade = ?3, program = ?4, version = ?5`).bind(r.code, at, r.grade, r.program, r.version),
    ...r.answers.map(a => db.prepare(`INSERT OR IGNORE INTO lesson_answer (code, source, seq, at, skill, item, given, ok, ms, how)
      VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)`).bind(r.code, r.source, ...a)),
    // Nothing is kept longer than a year.
    db.prepare('DELETE FROM lesson_answer WHERE at < ?1').bind(at - YEAR_S),
    db.prepare('DELETE FROM lesson_child WHERE last_at < ?1').bind(at - YEAR_S),
  ])
  return null
}

/** Everything of [code] goes; only the code stays, so that answers still on their way are refused. */
export const forgetting = (db, code, now) => [
  db.prepare('DELETE FROM lesson_answer WHERE code = ?1').bind(code),
  db.prepare("UPDATE lesson_child SET gone = 1, first_at = 0, last_at = ?2, grade = 0, program = '', version = '' WHERE code = ?1").bind(code, Math.floor(now / 1000)),
]

/** For whoever corrects the lessons: how each kind of question goes at the first try, the wrong answers given most, the children. */
export async function summary(db) {
  const [kinds, wrong, kids] = await db.batch([
    db.prepare(`SELECT CASE WHEN instr(item, '.') > 0 THEN substr(item, 1, instr(item, '.') - 1) ELSE item END AS kind, COUNT(*) AS n, SUM(ok) AS right,
      COUNT(DISTINCT code) AS kids, CAST(AVG(ms) AS INTEGER) AS ms FROM lesson_answer WHERE how LIKE 'f%' GROUP BY kind ORDER BY 1.0 * SUM(ok) / COUNT(*), n DESC LIMIT 1000`),
    db.prepare(`SELECT item, given, COUNT(*) AS n, COUNT(DISTINCT code) AS kids FROM lesson_answer WHERE ok = 0 AND how LIKE 'f%'
      GROUP BY item, given HAVING COUNT(*) > 1 ORDER BY kids DESC, n DESC LIMIT 200`),
    db.prepare(`SELECT substr(c.code, 1, 8) AS code, c.grade, c.program, c.version, c.last_at, COUNT(a.seq) AS n, COALESCE(SUM(a.ok), 0) AS right
      FROM lesson_child c LEFT JOIN lesson_answer a ON a.code = c.code WHERE c.gone = 0 GROUP BY c.code ORDER BY c.last_at DESC LIMIT 500`),
  ])
  return { kinds: kinds.results, wrong: wrong.results, kids: kids.results, rows_read: [kinds, wrong, kids].reduce((s, r) => s + (r.meta?.rows_read ?? 0), 0) }
}
