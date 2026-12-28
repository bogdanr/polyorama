-- Lesson answers of children whose parent turned it on (README.md "Lessons"). Nothing here says which projector, home or
-- network they came from.
CREATE TABLE lesson_child (
  code     TEXT PRIMARY KEY,            -- random, made by the home; whoever knows it can delete the answers
  first_at INTEGER NOT NULL,            -- seconds
  last_at  INTEGER NOT NULL,
  grade    INTEGER NOT NULL,
  program  TEXT NOT NULL,               -- '' or 'ro-en8-2027'
  version  TEXT NOT NULL,
  gone     INTEGER NOT NULL DEFAULT 0   -- deleted by the parent: answers still on their way are refused
) WITHOUT ROWID;

CREATE TABLE lesson_answer (
  code   TEXT NOT NULL,
  source TEXT NOT NULL,                 -- tells a home's projectors apart, not which one it is
  seq    INTEGER NOT NULL,
  at     INTEGER NOT NULL,              -- seconds
  skill  TEXT NOT NULL,                 -- ex_eq
  item   TEXT NOT NULL,                 -- ex_eq:eqboth.12, the same question on every projector
  given  TEXT NOT NULL,
  ok     INTEGER NOT NULL,
  ms     INTEGER NOT NULL,
  how    TEXT NOT NULL,                 -- first try, retest…; remote, camera…
  PRIMARY KEY (code, source, seq)
) WITHOUT ROWID;

CREATE INDEX lesson_answer_at ON lesson_answer (at);
