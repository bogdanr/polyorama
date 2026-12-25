-- One row per projector, overwritten by each report, kept for good.
CREATE TABLE install (
  id        TEXT PRIMARY KEY,           -- 20261225-9f3a: the day it was installed, then four random characters
  installed TEXT NOT NULL,              -- 2026-12-25
  first_at  INTEGER NOT NULL,           -- first and last report, seconds
  last_at   INTEGER NOT NULL,
  first_net TEXT NOT NULL,              -- the network of its first report, for the limit on new installs
  ip        TEXT NOT NULL,              -- the latest
  country   TEXT NOT NULL,
  dev       INTEGER NOT NULL,           -- a development build: ours, left out of the dashboard
  hidden    INTEGER NOT NULL DEFAULT 0, -- marked as fake on the dashboard
  label     TEXT NOT NULL DEFAULT '',   -- written on the dashboard, never by a report
  note      TEXT NOT NULL DEFAULT '',
  model     TEXT NOT NULL,
  soc       TEXT NOT NULL,
  android   INTEGER NOT NULL,
  version   TEXT NOT NULL,
  channel   TEXT NOT NULL,
  walls     INTEGER NOT NULL,           -- projectors in its home
  devices   TEXT NOT NULL               -- JSON list: "kinect", "bt:speaker", "usb:045e:02ae"
) WITHOUT ROWID;

CREATE INDEX install_first ON install (first_at);

-- One row per projector per day it was used. `period` is a day (2026-12-25), or a month (2026-12) once compact.sql
-- has folded its days into one row of the same shape.
CREATE TABLE usage (
  period  TEXT NOT NULL,
  install TEXT NOT NULL,
  days    INTEGER NOT NULL DEFAULT 1,   -- days of use in this row
  items   TEXT NOT NULL,                -- JSON: {"travellers":[starts,minutes], …}
  PRIMARY KEY (period, install)
) WITHOUT ROWID;
