# API for other systems

The agent exposes a plain REST + Server-Sent Events API on port `8400`, so Node-RED, openHAB or a script can drive the installation without Home Assistant. The API is versioned (`api_version` in `GET /api/info` and in the zeroconf TXT record); a mismatch raises a clear error instead of failing silently.

```sh
GET  /api/info                 api_version, unit id, name, wall, model, version, auth state
GET  /api/status               power, guard, clock, boot timing
GET  /api/events               Server-Sent Events: status, then telemetry/power/alarm/guard/keys
POST /api/power?state=standby|wake   lamp off / on (Android stays awake)
GET  /api/lamp                 lamp on/off, why, seconds until auto-off, room presence, playing
POST /api/actions/run?id=&target=self|all
GET  /api/presets              POST /api/presets/run?id=&target=all|self
GET  /api/cluster              every wall (name, wall, online, power)
GET  /api/cluster/state        every member's status and telemetry, from any member
GET  /api/cluster/members      members, online state, versions, candidates found on the LAN
GET  /api/settings             settings schema + values (scope, source: cluster/override/unit)
POST /api/settings             change settings (cluster-wide ones reach every member)
ANY  /api/u/<unit_id>/api/...  the same call on another member, relayed by this one
GET  /api/events?scope=cluster every member's events as {unit_id, data}
POST /api/scene?id=ghosts[&seed=][&<setting>=<option>]   start in this room
POST /api/scene?if_scene=ghosts&<setting>=<option>    update only if that scene is still running (409 otherwise)
GET  /api/light                the lamp: on, brightness, rgb/temp, mask, fade, transition, content
POST /api/light?on=&brightness=&rgb=&mask=&fade=&transition=&content=   set the lamp (on=1 lights the lamps, on=0 turns them off)
GET  /api/room                 the walls' layout: each projector's surface, row, column, rotation, picture
GET  /api/room/plan[?room=]    the room's 3D plan {rev, doc} (Planner document, format polyorama.room3d); 404 = none yet
POST /api/room/plan            {doc, rev} save it (rev = what you read, 0 = none; 409 + theirs on a conflict);
                               + stage=1, spots=, features=, room_rev= stages a linked detailed draft without changing projection
                               legacy apply=1 retains its original explicit-apply behavior
GET  /api/room/tuning          live alignment session and active layout
POST /api/room/tuning          {action: start|keep|revert, session?}; session snapshot survives restarts
POST /api/room                 op=layout_simple|layout_detailed switches the room-wide active layout
GET  /api/instrument           instrument session, transport and controller assignments
POST /api/instrument           action=open|play|record|note|step|parameter|save|load|close
GET|POST /api/instrument/tests listening clips and silent AMY rendering
GET  /api/instrument/test.wav?id=  one rendered listening clip
GET  /api/music                music visuals: file, title, mood, fav, thumb; what plays; groups
POST /api/music/play?file=&group=   show a visual on every wall (group: all|favs|calm|flow|energetic|dark|strobe)
POST /api/music/fav?file=&on=0|1    favourites (shared by every wall)
POST /api/music/mood?file=&mood=[&all=1]   move a visual to a mood group (all=1: every wall)
GET  /api/music/files          the preset folder: path, size, sha256 (*.milk, catalog.tsv, thumbs/*.jpg)
GET  /api/music/file?path=     one file;  POST it (octet-stream body) to add/replace, &delete=1 to remove (this wall only)
GET  /shapes/<id>.glsl, /masks/<id>.png   the lamp's shapes and image masks (the Light page's preview draws them)
POST /api/pair/start|finish    pairing code -> long-lived token
POST /api/auth/login?pin=      web UI session
```

GETs are open on the LAN; mutating calls are open until you set a PIN, then they need a caller. The API is LAN-only and nothing is exposed to the internet.

**AI agents (MCP).** Every projector is also an MCP server at `http://<projector>:8400/mcp`. Make a token under System › Security, then:

```
claude mcp add --transport http polyorama http://<projector>:8400/mcp --header "Authorization: Bearer <token>"
```

- **Tools** (defined in `android/agent/src/main/assets/web/engine/tools.json`, with what each does and when to use it):
  - mood making: `contract`, `open_session`, `write_file`, `render_mood`, `try_mood`, `install_mood` and the others;
  - the room: `room_plan`, `save_room_plan`;
  - music visuals: `music_visuals`, `play_music_visual`, `set_music_mood`.
- **What agents can't do:** saving a plan never moves the walls, because Apply to walls stays the user's step. Strobe visuals only play when asked.
- **Without MCP:** a script or agent with shell access can use this REST API, or `android/tools/poly`. Run `poly -h` for the commands: moods, art collections, `music-pull` / `music-push`, and `serve`.
