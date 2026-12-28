# Usage statistics

Which scenes and apps projectors show, for how long, and what is connected to them. A Cloudflare Worker (`src/worker.js`)
takes the reports, a D1 database keeps them, and `/admin` is a private dashboard. It fits the free plan.

The projector's side: `core/…/core/stats/UsageStats.kt` (what is counted, when it is sent) and `agent/…/agent/stats/Stats.kt`.
It is on unless the home turns it off: Settings > System > Maintenance.

## What a report is

`POST /v1/report`, checked strictly by `src/report.js`; `test/report.json` is one, written by the app's own test.

- **Projector**: an ID made of the install's day and four random characters (`20261225-9f3a`), version, the model name it is
  sold under, chip, Android, how many projectors its home has, connected devices by kind (`kinect`, `bt:speaker`,
  `usb:0d8c:0014:audio`) and `hw`: panel, focus motor, root, memory, the maker's firmware.
- **Health**: for each of the last 30 days, minutes with power and the hottest it got; lamp hours since the install, crashes of
  this version in 7 days, free space, Wi-Fi signal. Only the latest is kept, on the projector's own row.
- **Use**: for each day not sent yet, `{"travellers": [2, 30]}` = started twice, on the wall for 30 minutes. The day's
  totals are sent whole each time, so a report that is lost or repeated changes nothing.
- **Never**: names, the unit's own ID, serial numbers, MAC addresses, anything labelled 18+, headband signals, or lesson results (see "Lessons").
- The server stores the address and country the report came from; the projector does not send them.

A projector sends after a minute of light, every 5 minutes for the first hour, every 15 after that, and when the lamp goes
off; left plugged in and dark, once a day without use. `POST /v1/forget` with `{"id": …}` deletes everything it sent.

The dashboard works out the rest from the projector's own row, in the page (`src/admin.html`, "Counting"; the exact limits are
under "How this is counted" there):

- **Model**: the name in the shop (`HY450MAX` is HY450 Max). Apps from before 2026-12-27 sent the name their firmware was copied
  from (`ADT-3`, `rk3566_rgo`); for those only the chip is told, "HY450 or HY350 Max".
- **Power**: average hours a day over the last 14 whole days before the last report, a day off is 0. 23 h or more is always on,
  12 h or more most of the day, less only for use; under 7 whole days it is too early. Off or offline: silent for 2 days when it
  is on always or mostly, for 14 days otherwise.
- **Worth a look**: of those heard from in the last 7 days, 90 °C or more, a crash, less than 500 MB free, Wi-Fi at -80 dBm or weaker.
- **USB**: named by kind and maker; the camera `9876:abcd` is part of the HY450 and HY350 Max and never shown.

Against made-up data: strict format, limits per network (reports a minute, new installs a day) and overall, and
hiding or deleting on the dashboard. There is no key: the app is open source, so a determined person can still invent reports.

## Lessons

A parent can turn on "Send progress, to improve the lessons" for one child (off until then; its own agreement, apart from the
statistics). `POST /v1/lessons` then takes the answers after each round: the question, what was given, right or not, the time,
with the grade, the programme and the app's version, under a random code. Never the name, the height, the projector, the address or
the country. Checked by `src/lessons.js`; `test/lessons.json` is a page of them, written by the app's own test. Turning it off
sends `POST /v1/lessons/forget` with `{"code": …}`, which deletes them; nothing is kept longer than a year.

`/admin/lessons` shows which questions are missed most and which wrong answers come again and again: those are the ones to look at.

## Work on it

```sh
./run.sh test                 # node only
./run.sh dev                  # http://127.0.0.1:8787/admin, on a local database
node test/simulate.mjs 100    # fills that database with invented projectors
```

A projector on a development build can report to it: `adb reverse tcp:8787 tcp:8787`, then
`adb shell setprop debug.polyorama.stats_url http://127.0.0.1:8787` and `POST /api/stats/send` on the projector.

## Put it online

1. A Cloudflare API token with: Workers Scripts edit, D1 edit, Workers Routes edit, Zone read, Access apps and policies edit.
   `run.sh` takes it from `CLOUDFLARE_API_TOKEN` (with `CLOUDFLARE_ACCOUNT_ID`).
2. **The login first.** Zero Trust > Access > Applications: a self-hosted application for `<host>/admin` with a policy that
   allows only you. The Worker refuses `/admin` unless the request came through Access, so without it nobody gets in.
3. A D1 database; its ID goes into `wrangler.jsonc`, with your host name in `routes` (and in `Stats.kt`, `SERVER`).
4. `./run.sh deploy` runs the tests, applies the migrations and deploys. Change the tables only by adding a migration.

`NEXT_S` in `wrangler.jsonc` calms every projector down at once: the least number of seconds between two of its reports.

## When it gets big

One row per projector and day of use, about 150 bytes: 100 projectors used every day for five years are 28 MB, a thousand
for one year 56 MB; the free plan holds 500 MB. Nothing is ever deleted by itself. To fold an old month into one row per
projector, put the month into `compact.sql` and run it:

```sh
wrangler d1 execute polyorama-stats --remote --file compact.sql
```

Only fold months more than six months old: the dashboard compares periods and follows a projector's first four weeks by day.
