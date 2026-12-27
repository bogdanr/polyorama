-- What the projector is and how it is doing: the latest report's `hw` and `health`, whole (src/report.js). One value per
-- projector, overwritten, so a projector left plugged in takes no more room. '{}' = an app from before it told them.
ALTER TABLE install ADD COLUMN hw TEXT NOT NULL DEFAULT '{}';     -- {"panel":"1920x1080","focus":true,"root":true,"ram_mb":1961,"fw":"Projector_20260824.180914"}
ALTER TABLE install ADD COLUMN health TEXT NOT NULL DEFAULT '{}'; -- {"day":"2026-12-27","on":[600,1440],"max_c":[71,65],"lamp_h":127,"crashes":0,"free_mb":9137,"wifi_dbm":-61}
