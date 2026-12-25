-- Folds the days of one month into one row per projector (nothing runs this by itself; see README.md, "When it gets big").
-- Only a month that ended more than six months ago: "3 months" is compared with the three before, and "The first four weeks"
-- looks 180 days back, both day by day. Replace 2026-12 with the month. Running it again also takes in days that arrived late. The daily detail is gone afterwards.
INSERT OR REPLACE INTO usage (period, install, days, items)
SELECT '2026-12', d.install, d.days, i.items
FROM (SELECT install, SUM(days) AS days FROM usage WHERE period >= '2026-12' AND period <= '2026-12-31' GROUP BY install) d
JOIN (SELECT install, json_group_object(item, json_array(starts, minutes)) AS items
      FROM (SELECT u.install, j.key AS item, SUM(j.value ->> 0) AS starts, SUM(j.value ->> 1) AS minutes
            FROM usage u, json_each(u.items) j
            WHERE u.period >= '2026-12' AND u.period <= '2026-12-31'
            GROUP BY u.install, j.key)
      GROUP BY install) i ON i.install = d.install;
DELETE FROM usage WHERE period > '2026-12' AND period <= '2026-12-31';
