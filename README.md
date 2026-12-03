<div align="center">

<img src="custom_components/polyorama/brand/icon.png" alt="Polyorama" width="120">

### Turn a few cheap projectors into one canvas.

Polyorama makes a handful of Magcubic projectors behave like a single light instalation.<br>
Each one runs the same app and renders its own window into one shared world, so scenes<br>
flow from wall to wall. It keeps the remote, YouTube, Plex and casting one tap away,<br>
and it is safe to leave running for weeks.

<a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-555049?style=flat-square&amp;labelColor=16140f" alt="License: GPL-3.0"></a>
<a href="#home-assistant"><img src="https://img.shields.io/badge/Home%20Assistant-custom%20integration-3FD8E8?style=flat-square&amp;labelColor=16140f" alt="Home Assistant custom integration"></a>
<img src="https://img.shields.io/badge/status-early%20preview-d9342f?style=flat-square&amp;labelColor=16140f" alt="Status: early preview">

<a href="#install-on-a-projector">Install</a> ·
<a href="#the-web-ui">Web UI</a> ·
<a href="#cluster">Cluster</a> ·
<a href="#light">Light</a> ·
<a href="#home-assistant">Home Assistant</a> ·
<a href="#api-for-other-systems">API</a> ·
<a href="#firmware-facts-and-safety">Safety</a> ·
<a href="#build-from-source">Build</a> ·
<a href="#contributing">Contributing</a>

</div>

No PC on site, no microcontroller, no master node. Each projector is self-sufficient: it renders its own slice of the show, keeps a full copy of the cluster configuration, and can control every other wall. The projectors are named after the *Polyorama Panoptique* (Paris, 1849), an optical viewer whose scenes turned from day to night — Polyorama does the same on the walls of a room.

## What it is

Cheap Android projectors are sold as TVs. Polyorama treats them as pixels.

- **One world, N windows.** The room is modelled as one continuous strip — the walls unrolled, measured in metres. Every projector runs the same app and renders only its own window into that strip. Something that leaves the right edge of one wall appears on the next wall, because there is only one world.
- **Shared time, not streamed pixels.** No pixels are sent between devices. Each one knows the show time (from NTP), the scene and its seed. Scene state is a deterministic function of `(seed, time)`, so every node computes the same world on its own, and a projector that reboots or wakes catches up instantly.
- **A peer cluster with no master.** Every node runs the same agent, keeps the full cluster configuration, and can serve the web UI and control the others.
- **Kiosk-like, but not a cage.** Our launcher is HOME. Projector settings, YouTube, Plex and casting are still one tap away, and leaving the show for another app just releases that wall until you come back.

## What it does today

| Feature | Status |
|---|---|
| Custom launcher (HOME) | **Working** |
| Safe standby / wake (fan-watchdog guard) | **Working** |
| Lamp off when nobody uses a wall, instant relight (key, Kinect, Home Assistant) | **Working** |
| Web UI served by every wall | **Working** |
| Cluster: any wall controls all | **Working** |
| Home Assistant integration (HACS) | **Working** |
| Generative scenes (Ghosts, Cemetery) | **Working** |
| Photo gallery (Immich) and curated art collections | **Working** |
| Projector as a Home Assistant light (colour, brightness, shape) | **Working** |
| Four-part room instrument, MIDI/touch/Kinect controls and phone listening tests | Preview; hardware validation pending |
| Bluetooth devices (speakers, game controllers, BLE MIDI, Muse headband): pair from the web, the phone or the remote | In progress |
| Synchronized panoramic video (M1) | Coming |
| More ambient scenes | In progress |
| Kinect body interaction | Planned |
| One HA config entry per cluster, with failover | **Working** |

## Concept

- **Light on a dark wall.** The background is pure black — no light means the wall disappears. Colour, texture and glow appear only on the focused card, the active-wall marker and alerts. Content is dark-first and crisp-first: small bright accents next to true black, not big grey areas (the lamp is weak and LCD black is grey).
- **Settings parity.** Everything on the remote is also in the web UI, the API and Home Assistant. The remote menus are never the only path.
- **Robust by design.** The installation survives power cuts, long running hours and weeks without anyone touching it. The fan watchdog never causes a surprise shutdown.
- **No hardcoded walls.** Nothing assumes three projectors. Wall order and count live in the cluster configuration, so a fourth or fifth wall is one more slice.

## Supported devices

| Model | Firmware (`ro.build.display.id`) | Status |
|---|---|---|
| Magcubic HY300 Pro | `UI_Veng.projector.20260417.190407` | Verified |
| Other Magcubic / Allwinner H713 clones | — | Untested |

At startup the app checks the model, the firmware build id, the fan file and the `sys.shutdown_backlight` behaviour. On unknown firmware it disables the guard and power features and shows a warning instead of risking a surprise shutdown. If you have another model, open an issue with the one-page compatibility report the app can produce.

## Install on a projector

Releases are not published yet — build the APK from source for now (see [Build from source](#build-from-source)). Then, on each projector:

```sh
# 1. Sideload the app (one APK runs on every wall, there is no master).
adb install agent-debug.apk

# 2. Make it a device admin (needed for the safe sleep path), let it switch Android's own idle
#    sleep off, show the black lamp-off screen over other apps, see what is playing (so a film
#    keeps the lamp on), and keep it out of battery optimisations (it guards the lamp, so it
#    must always run).
adb shell dpm set-active-admin io.github.bogdanr.polyorama.agent/.AdminReceiver
adb shell appops set io.github.bogdanr.polyorama.agent WRITE_SETTINGS allow
adb shell appops set io.github.bogdanr.polyorama.agent RUN_IN_BACKGROUND allow
adb shell appops set io.github.bogdanr.polyorama.agent SYSTEM_ALERT_WINDOW allow
adb shell cmd notification allow_listener io.github.bogdanr.polyorama.agent/io.github.bogdanr.polyorama.agent.journey.MediaListener
adb shell dumpsys deviceidle whitelist +io.github.bogdanr.polyorama.agent

# 3. Press Home on the remote and choose Polyorama, then "Always".
# 4. Open the web UI from any phone on the same network.
open http://<projector>:8400/
```

That's it. The agent starts at boot, becomes HOME, and begins guarding the lamp. To remove it later, first set `adb shell settings put system screen_off_timeout 2147483647` (without the agent nothing guards an idle sleep, which would become a cold shutdown), then deactivate the admin (`POST /api/admin/remove`) — the app refuses to uninstall while it is an active device admin.

> The projector's own settings, YouTube, Plex and the stock launcher stay installed and reachable. Polyorama is a launcher, not a replacement firmware.

## The web UI

Every wall serves the same app on port `8400`, so one address controls the installation without an account or cloud service. A rooted wall also answers on port 80, so `http://<projector>/` is enough in a browser (`port80` in `GET /api/info` says whether it does); programs keep using `8400`, which every wall has. The walls also answer to a name on the local network: `http://polyorama.local/` opens whichever wall is on (`http://polyorama.local:8400/` when none is rooted), and `polyorama-<number>.local` is one projector by the number it shows (numbers are per room, so two rooms can share one). Select a room in the header; commands retain that destination. Desktop has six workspaces in its sidebar. Mobile keeps Home, Library, Room and Studio in the bottom bar, with Remote and Settings under More.

- **Home** shows the current room, running content, projector state, power controls, calibration shortcuts and quick effects.
- **Library** browses scenes, music visuals, panoramic video, art, photos, stories, games, light, saved shows and projector apps. Search also finds collections and individual visuals. Opening a card shows details; Play is explicit. Music filters do not change playback. **Apps** is its own page: the projector is chosen in the top bar, one click opens an app, each app is on every projector or only on one (its `⋯`), and "Add app" is one sheet with suggestions and what any projector has. An app for every projector installs by itself (from another projector or Google Play); removing one only takes it off the list.
- **Room** contains Overview, Room setup, Devices, Checks & alignment and Monitor. Room setup keeps projector naming, room assignment, picture arrangement and physical planning together. Devices leads to camera, sound, Bluetooth and headband controls; projector pairing is in Settings → Connections.
- **Studio** provides the mood creation workspace and links to content organization and specialized editors. Focus mode hides general navigation. Art, photo-collection and saved-show drafts survive navigation; art preview on projectors is opt-in.
- **Remote** points the keys at a projector and provides D-pad, Back, Home, Show projector menu and external media controls.
- **Settings** contains preferences, connections and media-server setup, access and developer tools. Sections expand as needed; a search helps find controls.

The now-playing bar keeps room playback available while browsing. Projector-specific pages identify their target. An unavailable selected room never silently becomes a command for the whole home. Playback and remote state are shared inside a room; installation configuration still replicates throughout the home.

Old hash routes and `/planner/` and `/studio/` links redirect to the corresponding workspaces. English and Romanian labels use the launcher's resource system. The interface keeps Polyorama's dark surfaces and wall accents, with keyboard focus, accessible dialogs, touch targets and reduced-motion support.

### Music visuals

Play › Music shows projectM visuals that listen to the room. Every projector starts with a **starter set** of ten, in `android/agent/src/main/assets/musicviz` (see its `CREDITS.md`).
- **How they were picked:** projectM's 9,795-preset "Cream of the Crop" pack was rendered and measured with our own projectM build. The ten were picked for cost on the HY300, no strobing, how they look on a wall, and range (energetic, flowing, calm, dark).
- **Sort:** moves a visual to another mood group on every wall.
- **A bigger pack of your own** stays out of git, since MilkDrop presets carry no licence:

```
android/tools/poly music-pull            # a projector's presets -> android/musicviz/presets.local ($POLY_PRESETS)
android/tools/poly music-push [--delete] # that folder -> every projector (only what differs)
```

Play › Light has a live **preview** of one wall, drawn with the projector's own lamp and shape shaders, so a light can be designed with the projectors off.

### Instrument (preview)

Open **Create → Instrument** on a wall or **Library → Instruments** in the web interface. On the phone, the instrument face on Home and **Library → Instruments** open the standalone instrument, including when no room is paired or reachable. Jam captures and layers phrases; Compose edits steps; Shape exposes envelopes, filters, modulation, EQ and effects. Four parts share eight patterns. Recordings keep notes and control movements editable, and timing quantization preserves the original performance. Save creates a checkpoint; automatic recovery keeps the working session.

Each controller keeps its own part. On first MIDI use, play two different keys or pads to assign a command gesture, then hold them together for one second to enter or leave command mode. The wall shows the commands. Phone Controls can change assignments and map MIDI CCs. Kinect offers a simpler body instrument with explicit engagement and visible dwell feedback. Hardware-specific controller mappings still need verification.

Live playing sounds on one instrument host. Recorded parts follow room placement through the configured speaker outputs. Structure, Strings and Constellation use the musical timeline and the existing room panorama slices. Pitch bend is currently unmapped because AMY applies it globally across instruments. Tempo changes currently require stopping playback.

**Phone instrument:** AMY synthesis and effects run on the phone, with the interface bundled in the APK. Play pads, adjust rotary controls, drag envelope stages, record phrases, edit steps and save sessions without a projector or network connection. The Studio drawer holds session, timing and output controls. **Play on the walls** opens an explicit room control surface when a paired room is reachable; phone and room sessions remain separate. Audio stops when the phone instrument leaves the foreground.

**Phone listening tests:** choose **Studio → Audio tests** in the standalone instrument. Four instruments, slow attack/release, dry/wet effects and the current pattern play through the phone's native engine without changing the song. The browser room surface retains projector-rendered WAV listening tests. Projector latency, distributed timing and thermal behaviour require separate device tests.

The shared-core, Android compilation and silent native tests run on the host. This preview still needs real-controller and distributed-output acceptance tests before being treated as a performance-ready release.

### Working with the projectors off

The app keeps what the projectors last said in the browser. You can open it while they are off (or from a computer with `android/tools/poly serve`), see the last known state, and keep designing:

- **Room plan**: kept as a draft.
- **Moods**: the Studio previews in the browser.
- **Light**: the preview shows the lamp; the Sun and Moon looks are kept as drafts.
- **Music**: the starter set and your own pack can be browsed and sorted; favourites and moods are kept as drafts.
- **Presets**, **art collections** and shared settings: kept as drafts.

Live pages (the remote, power, music visuals, light, Kinect views) say that they need a projector, above whatever the projectors said last. With no projector, `poly serve` still lists the built-in art collections. When one answers again, a **Pending changes** bar lists the drafts, and *Apply all* sends them. If the room plan was changed elsewhere meanwhile, the Planner asks which one to keep.

```
android/tools/poly serve                        # finds a projector ($POLY_HOST, else _polyorama._tcp on the LAN), keeps looking; offline meanwhile
android/tools/poly serve --proxy http://p1:8400 # always this one
android/tools/poly serve --offline               # no projector at all
```

Instrument interaction checks (silent browser fixture, phone and desktop): `python3 android/agent/src/test/instrument/run.py`.

Web UI tests (every page on a desktop and a phone, plan sync, offline drafts): `python3 android/agent/src/test/web/run.py`.

### Room and Planner

Room → Room setup → Physical room plan is the Planner: one room document per room, kept by the projectors (`GET/POST /api/room/plan`, cluster key `plan.<room>`), so every phone and browser opens the same plan. Use it to decide where projectors and Kinects go *before* you mount anything, and to keep the walls in step with the room afterwards.

- **Saving**: every change is saved on the projectors after a short pause. The chip next to the room name says *Saved*, *Draft* (no projector answers) or *Changed elsewhere* (keep mine / take theirs).
- **Match projectors** connects each physical-plan marker to a real projector by stable identity. Use Identify, then choose an existing marker or tap to place a new one. Numbers, names, colors and selection follow the real projector across the plan and picture arrangement. Matching preserves positions, picture destinations and calibration; Undo restores the previous link. Unassigned markers and projectors not yet placed remain visible.
- **Prepare detailed layout** uses explicitly matched projectors and saves placement and object shapes as a draft. The working projection layout stays unchanged. Kinect positions remain in the plan until a separate placement/calibration operation applies them.
- **Picture arrangement** changes the live room immediately, with guarded Undo. Choose a projector, rename it, or select where its picture projects. Moving a picture preserves saved mapping and marks affected alignment for review; the physical mounting position is a separate control.
- **Adjust picture** starts or resumes an explicit, recoverable session from the current room. Keep retains ordinary adjustments, including partial alignment; Revert restores the starting configuration. Applying a separately prepared detailed plan still requires every participating projector to be aligned and accepted before activation. Incomplete mapped-plan alignment remains a draft and restores the preceding working layout.
- **Views share a projector selection**: switching between picture arrangement, physical planning and adjustment does not activate a different layout. An interrupted live session remains visible to resume, keep or revert.
- **Checks & alignment** explains focus, picture fitting, Kinect-to-picture alignment and speaker routing before starting anything. Identify and projected patterns are explicit actions.

It runs entirely in the browser (three.js, no build step), and also works from any static web server with no projector.

- **Room**: start from a template (rectangle, L, U) or draw corner by corner; set the height and the 3D room appears. Walls can be slanted or curved; add doors, windows, passages, no-projection zones, pillars, beams, furniture and a movable person (everything solid casts shadows).
- **Devices**: 1–10 projectors and 1–10 Kinects, added from model cards. Each stands at any point on the floor plus a height: *Tripod* or *Hung from the ceiling* (hanging flips the device upside down and puts it just below the ceiling; Kinects can hang upside down too). Move it by dragging (plan or 3D arrows; the height badge or the blue arrow for up/down), turn it with the compass dial or the 3D rings, or tap "Aim at…" and then a wall. Keys: arrows, PgUp/PgDn, Q/E, W/S.
- **Place by the picture**: drag a projector's lit image (on a wall bar or floor rectangle in the plan, or directly in 3D) and the projector follows, keeping its angles and never leaving the room; it can follow the image round a corner. Drag the image's corners, use the wheel, pinch or +/− to resize it (the projector moves back or forward; digital zoom is optional). Images close to each other snap edge to edge (or with a chosen blend overlap), align, or stack; Alt turns snapping off. Overlaps are allowed (projection mapping, stacking) and listed with how much brighter they are.
- **Overlaps and clutter**: overlapping Kinect IR patterns (red) and projector images (amber) are hatched live while you move or turn devices, listed under each device and summed up in a pill; *Spread Kinects* turns them apart a little. A *Show* menu picks which lines are drawn (all, selected only, none; image outlines, light beams, Kinect cones, labels) and can cast each Kinect's IR dot pattern into the room (v2: a soft glow). The eye in the Devices list hides single devices.
- **Prepare detailed layout** links Planner projectors to real units and stages the draft; *Open my room* (File menu) goes the other way and builds projectors from the current Easy layout.
- **Objects**: pillars, beams and furniture receive light (counted separately as "On objects"); per object the picture can continue, be blacked out, dimmed or outlined (projection mapping).
- **Models**: HY300, HY450 Max and "Define your own projector…" (resolution, throw ratio, lens offset, lumens, uniformity, with a live preview); Kinect v1 (supported) and Kinect v2 (simulation only, it needs USB 3.0). Results shows what the same layout would give with Kinect v2 and can switch all Kinects in one step.
- **Results**: a *Realistic* view (the room in the dark, each projector painting its own colour, overlaps adding up) and an *Analyse* view with lux, cd/m², px/cm, overlap, shadow and Kinect coverage maps (one scale per walls / floor / ceiling); per-projector image size and a gain that matches its neighbours; warnings in plain words that select the device they name.
- Examples (File menu): the 360° rig, an L-room, a large basement room with a column and beams.
- Saved on the projectors (and in the browser); export / import JSON and share the whole scene as a link.

The HY300 / HY450 Max numbers are estimates until measured. Kernel tests: `python3 android/agent/src/test/planner/run.py` (headless Chromium).

## Art gallery

The *Galerie* scene shows your Immich photos, and it also hangs **art collections**: paintings and photographs from museums and from any image link, in a frame chosen for each collection, with a small museum label beside each work.

- **Collections are small files.** One `.polygallery.json` holds the collection's name, its look and its works: an image URL, the title, artist, year, a short description (EN/RO), the credit, a link to the work's page and, optionally, the real size in cm. No images are stored or shipped: every projector fetches the works itself.
- **Built in:** Famous Portraits, Historic Photographs, Architecture in Painting, Irving Penn, Impressionists, Japanese Prints, Dutch Golden Age, Romanian Painters, Helmut Newton (Big Nudes), Monumental Paintings, Night Terrors (Halloween), Architecture in Photographs, Post-Impressionists, Romantic Landscapes, Early Modern and Abstract, and The Universe from NASA and ESA. Each holds one medium (paintings, photographs or prints) and, where a museum record gives it, the work's real size. They are links only. Edit one and your version replaces it on every wall; *Reset* brings the original back.
- **The look of each collection:** frame (black satin, white lacquer, natural oak, dark walnut, carved gold leaf, baroque gilt (wide, carved, with corner and middle cartouches, for monumental paintings), Italian cassetta, Dutch ebony ripple, white and gold, brushed silver, a shadow box, a flat colour you pick, or none: the bare work, without a passepartout either), frame width, passepartout width (5 % steps up to 80 % of the work's short side, 10 % by default) and colour (six tones chosen for a projected wall), works per wall (1–4), how much of the wall's height they may take (up to the full projection), shuffled or in your order, how long each work stays, brightness, and the label on/off with its size. A single work can override the frame.
- **The label** is plain white text on the wall, no panel: the title in an italic serif (Cormorant Garamond), artist and year, the description and the credit in a geometric sans (Jost; both fonts are OFL and bundled). It sits beside the work, or under it when the column is narrow, and is only as large as it needs to be readable.
- **Hung like a museum.**
  - **Period frames:** with the frame set to *Period*, each work gets the frame of its time and school: an Italian *cassetta* before 1600, Dutch ebony ripple for 17th-century Dutch and Flemish painting, Baroque gilding for the 17th–18th century, carved gold for the 19th, white and gold for the Impressionists, thin black for photographs and natural wood for prints. Any work can override it.
  - **Passepartouts only for works on paper:** a collection says what its works are (paintings, photographs, prints, drawings). Paintings hang in their frame, which brings its own liner as real frames do (a gilt fillet on Baroque and Dutch frames, linen on 19th-century ones); photographs, prints and drawings get a passepartout, kept just below the work's white so it never outshines it on a projector.
  - **Labels in museum order:** ARTIST, *Title, date*, then the text.
  - **Room text:** a collection opens with its title and introduction on the main wall.
  - **Projector-aware tone:** a gentle exposure toward a common level (±0.5 EV) and lifted deep shadows, so dark Old Masters keep their detail above the projector's grey black (per collection: museum, as scanned, vivid).
  - **Museum height:** with the picture's width and its height above the floor measured on the Room page, works are centred at 145 cm, as in a museum.
- **Never cropped.** A work keeps its proportions: the frame is built around it.
- **Realistic frames.** Each frame is a real moulding profile (coves, beads, bevels, carving) lit by a picture light from above, with real wood (CC0 scans from ambientCG), gold leaf and brushed metal; it casts its shadow onto the passepartout and the work. One shader (`assets/web/gallery/frame.frag`) draws them on the walls and in the web editor's preview, so the preview is what the walls show. `http://<projector>:8400/gallery/frames.html` shows every frame side by side.
- **Real size.** Measure the width of each projector's picture and enter it on the Room page. With the gallery's `size` set to *Real size*, works with a known size hang at their real size, shrunk only when they don't fit.
- **Curating:** on the **Art** page, search The Met and Wikimedia Commons and add works with one click, paste an image address or a Met or Commons page, edit the label texts, reorder, and preview the look with the walls' fonts.
- **Offline and fast start.** Every projector keeps a small copy of each work it showed (~1600 px, ~300 KB; cluster setting `art_cache_mb`, 300 MB by default). It asks its peers first, so a cluster downloads each work once and the walls cover each other when the internet is down. *Keep offline* fetches a whole collection ahead of time. A link that has gone is skipped and reported as broken.
- **Sharing:** *Export* saves the collection file; *Import a file* or *Import from a link* adds one to every wall. Collections replicate across the cluster like mood packs.

```sh
GET  /api/art                          collections (slot, works, offline and broken counts) + cache
GET  /api/art/<id>                     the collection file (export)
POST /api/art/install[?url=]           save a collection (body or a shared link) on every wall
POST /api/art/<id>/delete | offline    remove everywhere | fetch every work now
GET  /api/art/search?source=met|commons&q=   open-access works, ready to add
POST /api/scene?id=gallery&collection=a1      show a collection (a1..a20 built in, a21..a32 yours)
```

From a checkout: `tools/poly art-check <file>` validates a collection and checks that every link still answers (no projector needed); `poly art-install`, `poly art-export` and `poly art-list` talk to the cluster.

## Cluster

The projectors form one cluster by themselves: they find each other over zeroconf (`_polyorama._tcp`), and a new one is added from the **Members** page of any wall, with the 6-digit code shown on its wall (or the cluster's PIN). There is no master and no vote: every member keeps a full copy of the cluster configuration, a change made anywhere is pushed to the others at once, and every minute the members compare a digest and fetch what they are missing. A projector that was off catches up within seconds of coming back. On a conflict, the newest change of each setting wins.

Every setting has a scope:

| Scope | Settings |
|---|---|
| **Cluster** (set once, every projector) | cluster name, time zone, time server, language, display mode, idle walls and delay, lamp off after idle, what someone entering the room does, ambient level, presets, PIN and paired clients |
| **Cluster, with a per-projector override** | temperature warning / critical thresholds |
| **Per projector** | name, wall position, remote, behaviour on power, picture mode and picture values, projection (front / rear / ceiling), auto keystone |

The time zone changes the launcher's clock at once and the system default for every app from its next start (Android doesn't let an app announce a time-zone change to the whole system). Keystone corners are shown read-only; change them with auto keystone or the projector's own menu, which any wall can open on any projector.

Calls between projectors are signed with a cluster secret (HMAC, time-stamped, never replayed); being on the LAN or having a member's IP address is not enough. Removing a projector rotates the secret, and **Members → New cluster secret** does it on demand.

## Lamp off when nobody is there

The light source wears with every hour it burns, so a wall turns its lamp off when nobody uses it and back on the moment someone does. Android keeps running while the lamp is off, so whatever was on the wall (Plex paused, a scene, the launcher) is still there when the lamp comes back, about a quarter of a second later.

- **Off.** After *lamp off after idle* minutes (cluster setting, default 10, 0 = never) with no remote key, no command (web UI, Home Assistant, API), nobody seen by any Kinect and nothing playing. A film in Plex or YouTube keeps the lamp on until it stops. **Standby** in the menu, the web UI and Home Assistant is the same lamp-off.
- **On.** Any key on the remote, a command, or someone entering the room. *When someone enters* (cluster setting) is `resume` by default (the lamp comes back with what was there), `light` (the walls turn on as lights) or `off` (Home Assistant decides, from the room presence sensor or its own sensors). Right after someone turns the lamp off by hand, presence leaves it off for two minutes.
- **Kinects.** Works with none, one or several: the room counts as occupied when any Kinect of the cluster saw someone in the last 10 seconds. A Kinect that stops answering neither keeps the lamp on nor turns it off.
- **Heat.** The fan stops with the lamp. If the chip reaches 80 °C while the lamp is off, the lamp (and the fan) come back on.

`GET /api/lamp` (and the `lamp` part of `/api/status`) says whether the lamp is on, why, and how long until it turns off by itself.

## Light

**Show** is content you play; **Light** is the projector behaving like a lamp. They never mix: a show lives on the Show screen, the lamp lives in Home Assistant (and a discreet Light menu on the wall). A scene can *optionally* be used as a light — that is the only bridge.

A light has **on/off, colour, brightness, a shape and a transition**:

- **A room light first.** The default shape, **flood**, lights the whole picture at full with only a soft band at its edges: the most light the projectors can put on the walls. Other shapes (a feathered wash, a panel, animated ones such as aurora, fire or stained glass) are generated on the GPU and span every wall of the room; a contributed shape can also be a small alpha image. The entrance is a fade or a **sweep** across the whole room, wall after wall.
- **A scene can be a light.** Sun, Planets and a warm wash are tagged *light-capable*, so `light.turn_on` can play them — the same object, two entry points.
- **One scene spans every wall.** There are no per-wall roles: a scene renders one shared world across however many projectors there are, using each wall's index and the total count. Adding a projector extends the world.
- **A fade of 0–5 s** wraps light on/off and scene changes, so entering a room can fade in or sweep across every wall rather than a hard switch.
- **Configurable from both sides.** Home Assistant is the primary control; the wall's own Light menu writes the *same* state through the *same* endpoint, so the two can never disagree.

## Home Assistant

Polyorama ships a custom integration, installed through HACS — no MQTT broker, no YAML, no add-on.

1. **HACS → Integrations → ⋮ → Custom repositories**, add `https://github.com/bogdanr/polyorama` as an *Integration*.
2. Download **Polyorama**, restart Home Assistant.
3. The projectors are discovered by themselves over zeroconf (`_polyorama._tcp`). Confirm, then type the 6-digit code shown on that wall (or the PIN if the lamp is off).

One config entry covers the whole cluster: adding any one projector adds all of them, and projectors that join later appear by themselves. Home Assistant talks to one projector and, if it stops answering, moves to the next one of the cluster; only the entities of a projector that is really off become unavailable. Address changes (DHCP) are followed automatically. Commands for a projector go through the one Home Assistant is talking to. Older setups with one entry per projector are merged into one entry on upgrade, keeping their entity ids and history.

Each projector becomes a device with:

- a **power** switch (lamp on / lamp off, through the agent's safety rules);
- **lamp** and **overheating** binary sensors;
- sensors for temperature (the hotter of CPU and GPU), CPU and memory usage, free storage, Wi-Fi signal, fan, last boot, temperature alarm, and lifetime counters (lamp hours, lamp starts, wake-ups, boots, highest temperature);
- **temperature warning / critical** thresholds as numbers;
- a **remote key** event entity, so automations can trigger on a key press on a given wall;
- an **Identify** button (shows the wall's number and colour);
- a **light** entity (colour, brightness, shape and a scene-as-light content), so the projector is an ordinary light fixture in Home Assistant;
- its **per-projector settings** as configuration entities (picture, projection, auto keystone, wall position, threshold overrides…), plus a **Keystone menu** button that opens the projector's keystone screen on its wall.

The **cluster-wide settings** (time zone, language, display mode, idle behaviour…) are configuration entities of the cluster device. A **cluster device** also adds group buttons (Wake all, Standby all, Identify all), a preset select, a **light** entity for the whole cluster, a **Light content** select (which scene-as-light plays) and a **Light shape** select. Four ready-made blueprints are included under `blueprints/automation/polyorama/`: motion runs a preset, motion turns the light on (a shaped, faded light fixture), temperature alert, and offline alert.

The light's defaults (colour, brightness, shape, fade, and what a bare `light.turn_on` does) live in the integration's **Configure** options, so an automation that only calls `light.turn_on` still looks good.

## API for other systems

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

## Firmware facts and safety

These facts come from one firmware (HY300 Pro `.20260417`) and are why the app does what it does. They are the public subset of the hardware notes; the code comments cite these headings.

### power

`PhoneWindowManager` in the framework runs a fan watchdog every ~1.8 s. If the fan tachometer reads below a threshold while the lamp is on, it increments a counter and, after four hits, calls `PowerManager.shutdown()`. In practice: when Android goes to sleep the firmware switches the light source off and the fan stops, and about 7 seconds later the watchdog powers the whole projector off — a cold shutdown, not a sleep. A cold boot then takes about a minute.

Setting the property `sys.shutdown_backlight=1` disarms the watchdog, and on this firmware it also makes init switch the light source off (`bl_power=5`) and the fan stop, even while Android stays awake. The app's guard uses it in two places: right *after* Android falls asleep (well inside the 7-second window), and as the lamp-off itself, with Android awake. Either way the lamp is off with the watchdog disarmed: a real, instant, recoverable state instead of a shutdown.

The lamp comes back on with tvserver PQ 19 (`setBacklightEnable(1)`, about 0.1–0.25 s); after it, `bl_power` reads `6`, which looks the same as `0` on the wall. The guard re-arms the watchdog only once the fan is back.

The launcher owns the guard and the lamp: on a projector where Polyorama is installed it is the only thing that writes that property, and the guard always runs while the app runs (there is no mode to switch). Android's own idle sleep is switched off; the app's lamp-off replaces it. Lamp-off is refused only when it can't be guarded (the last property write failed), and the refusal says how to fix it.

### bl_power

`/sys/class/backlight/tv/bl_power` is the light source. It is world-writable, but **never write it**. Writing `0` to relight the lamp while Android is awake did not work on one firmware and rebooted the projector on `.20260417`. The safe ways to relight the lamp are tvserver PQ 19 with Android awake, and a full sleep → disarm → wake cycle through Android (the guard's recovery when PQ 19 doesn't bring it back).

Also never write `/sys/devices/platform/prj343x/sensor_offset`. Any write re-zeroes the tilt sensor to the current pose and breaks auto keystone; it can only be fixed from the OEM service menu.

### invariants

The guard's rules, whatever the implementation:

- Only disarm the watchdog once Android is asleep, or as an intended lamp-off (the disarm *is* the lamp-off).
- Never write `bl_power`.
- Never re-arm while a lamp-off is wanted.
- If the lamp stays off, recover with a sleep → disarm → wake cycle.
- Re-arm only when the fan peak is at least 200 and the lamp is lit (`bl_power=0`, or `6` after a PQ 19 relight) on two consecutive readings.

A few more things worth knowing:

- **Standby is not a low-power state.** The kernel never suspends, adb keeps working, and the SoC stays warm; only the lamp and fan stop. That is also why waking is instant. With the lamp off and Android awake the chip settles around 77 °C with the fan stopped, so the app relights at 80 °C.
- **No `adb reboot`** on a unit you are not standing in front of — on this firmware it can leave a projector off with no network and a dead power button. A framework restart (`setprop ctl.restart surfaceflinger`) is the soft alternative.
- **Thermals.** The CPU already sits near its first throttle trip while running. The app steps content down when it gets hot and reports it in the status.
- **The USB-A port is an OTG port in device mode by default.** It starts as a host at boot, then about 15 s later the firmware switches it to device mode (`persist.sys.usb0device=1`). Anything plugged in still looks connected but stops answering; a Kinect goes dark (LED off). For a Kinect or any other USB sensor, set `adb shell setprop persist.sys.usb0device 0` once and reboot with the device plugged in. The cost: that port can no longer act as a USB device (no adb or flashing over a USB A-A cable); adb over the network is unaffected. The web UI's Kinect tab shows the port mode and this fix.

## Build from source

The Gradle project is in `android/`.

- **JDK 17** and **Android SDK 34** (`build-tools;34.0.0`). The NDK is only needed for the probe's Kinect code.
- Build the app: `./gradlew :agent:assembleDebug`
- The probe (a developer tool that answers the privilege and rendering questions on a real unit): `./gradlew :probe:assembleDebug`
- Unit tests for the shared logic: `./gradlew :core:test`
- The Home Assistant integration is plain Python; test it against a Home Assistant checkout.

The app targets Android 11 (SDK 30), `armeabi-v7a` only, and expects a Mali-G31-class GPU with no Vulkan.

### Instrument signal atlas

Instrument projections show the selected track as a vector signal path: sources, envelope/filter,
then effects/output. Three visual walls divide these compositions; extra walls show the native
output travelling through the room. A single wall follows the sound section being edited; Up
cycles its views, V/Menu switches between instrument controls and visualization. Visual layout
leaves audio speaker assignments unchanged. Native observations use the existing synth instance.
FM diagrams read AMY’s operator routing and authored breakpoints; sample hits retain their ROM
identity and playback rate. Unsupported per-patch envelope/filter controls are not invented.
The old instrument light renderer has been removed.

Projectors render with native Android Canvas, without a WebView or a second audio engine.
`:musicviz:signalAtlas` generates the shared preset catalog and the offline browser bundle from
pinned AMY metadata and the browser drawing sources; generated assets stay in the configured
build directory. A visual-only wall observes the synthesis owner asynchronously; unavailable
observations expire instead of inventing a waveform. Output meters report native RMS levels. A 64-point native trace is not
used to infer a spectrum or true peak. The browser study can measure its own full-resolution FFT.

Visual state is prepared on a background worker; the UI draws at a bounded 20 fps (15 when
thermal policy reduces it); lamp-off walls stop drawing. A dark, stopped instrument releases
its audio instance after a continuously quiet idle interval and resumes it for keys, playback or
lamp-on. The render thread tracks effect-tail energy independently of UI polling. Immutable song and pattern wire data is reused, and HTTP encoding
runs outside the instrument lock. Vector paths use hardware Canvas; a bounded text bitmap cache
avoids the projector glyph atlas. `GET /api/instrument/preview?light=perf` reports local frame
rate, draw time and state-preparation time. `GET /api/audio` reports synth load, queue drops,
underruns and latency estimates. These estimates exclude physical MIDI and acoustic measurement;
AAudio underrun counters are per stream and can reset when a stream reopens.

Audio observations use bounded, one-way atomic snapshots: the render thread never waits for a
visual reader. RMS work is distributed across audio blocks, with only display points retained.
Snapshot boxing and phone JSON encoding run outside the music-state lock; sequencer workers
have higher OS scheduling priority than visual-state workers. This reduces contention but is
not a substitute for measuring audio underruns on the target hardware.

On the phone, Source / Shaping / Effects select the three stages directly. Spectacle fits the
complete stage into the viewport and suppresses technical annotations and construction grids;
Explore retains the guides and allows vertical portrait scrolling for larger diagrams. Both
modes use the same real sound observations. Closing the visual view stops its rendering loop,
and hidden instrument controls do not animate behind it.

Debug builds expose `POST /api/dev/synth-mute` (`on=1` / `on=0`) for silent real-time checks.
It gates final PCM and routed stems after rendering, preserving synthesis clocks and analysis
taps. Release held notes, stop transport and let effect tails decay before restoring output.

### Browser signal atlas (experimental)

Run `python3 -B android/web-preview/study.py` and open `http://localhost:8481/light-study/`.
The server reads live sources under `android/musicviz/src/main/assets/light-study/`; edit and
reload. No APK build is needed. The three vector compositions show sources and harmonics,
envelope and filter, then drive, chorus, delay, reverb and output. All three remain on the page.
Matching A/B ports and a shared-clock animated signal path connect them in the actual AMY order.
**Three walls** shows the compositions side by side with their signal paths aligned.

Drums, Bass, Chords and Lead select the track to inspect; selection leaves the mix playing.
Press **Play** to run all four through the existing AMY engine with monitoring muted. Enable
**Sound** explicitly to listen. The note buttons, Space key and optional Web MIDI play the selected
track. Separate Mute buttons change the mix. Reset restores sound parameters while preserving
notes; Undo restores the previous parameters. Drag the cutoff/resonance point, envelope points
or delay diagram, or use the accessible parameter sliders below each composition.

Source descriptions and drum profiles are read from the pinned AMY preset and sample ROM.
The study uses patches 258, 4, 0 and 7, with one bass/lead voice and three chord voices. It does
not yet read a running room session or cover other presets. Source geometry and filter/envelope
curves are labelled models; the spectrum, waveform and levels are measured from each real
post-FX bus using browser analysers. The source spectrum remains a preset model before processing;
the measured spectrum appears at the output. Every slider has an explanatory graphic and a short
causal hint; recent settings appear as comparison traces where applicable. Delay uses a fixed
two-second timing model with normalized input and relative repeat levels. Bypassed timing
previews stay grey. Reverb geometry is an explanatory diffusion model; wet level changes the
strength of reflections, keeping room size fixed. These are distinct from sample-exact internal signal taps.

With the project's Emscripten toolchain configured, build the existing AMY engine with
`SYNTH_ONLY=1 HY300_BUILD_TAG=light-study android/web-preview/build.sh`.
The server's `--engine` option can point to another build output directory. Browser audio/MIDI
requires localhost or HTTPS; `--bind 0.0.0.0` exposes the visual page on the LAN. `?screen=1`,
`?screen=2` or `?screen=3` shows a single composition; `&part=0` through `&part=3` selects the
initial track. `&presentation=1` hides the controls (Escape restores them). These views are local
previews; they do not synchronize separate projectors. This prototype is separate from the
installed phone/projector instrument.

## Contributing

Pull requests are welcome. Small commits, one topic each. If you are touching the power, lamp or guard code, read the safety section above first and keep the invariants intact. If you test on another Magcubic model, the compatibility report from the app is the most useful thing you can attach to an issue.

### Writing a scene

A scene is one file plus one manifest entry. It renders its slice of one shared world from a deterministic function of `(seed, time, wall, walls)`, so nothing is streamed between projectors. A scene can opt in to being usable as a light (`canBeLight`); it then appears in the Show grid, the web UI, the Home Assistant `Light content` select and the light entity at once, with no UI code changes.

### Writing a mask (a light shape)

A mask is an **alpha field, not a coloured image**: white means full light, black means none. The light's colour and brightness are applied at render time, so the same mask works for every colour.

- **Any resolution is accepted.** The image is decoded, **downscaled to fit the 1280×720 panel**, centred, and **black margins** are added when the aspect ratio does not fit (letterbox/pillarbox). It is never upscaled; oversized inputs are capped to protect memory.
- Supply at least 1280×720; anything larger is fine. A static PNG is preferred — soft feathered edges need real alpha (a GIF's 1-bit alpha ruins them). Gentle motion is better done by animating a static mask on the GPU than by baking frames.
- A procedural shape (Glow, Wash, Beam, Panel) needs no file at all.

Drop the file in the mask library and add a manifest entry; it then shows up in the Light menus, the web UI and Home Assistant automatically.

## License

GPL-3.0-only. See [LICENSE](LICENSE).

Bundled third-party code keeps its own license files next to its sources: libusb (LGPL-2.1-or-later) and libfreenect (Apache-2.0 / GPL-2.0 dual, used here under Apache-2.0).

The DualShock 4 drawn by Controller Live (`android/agent/src/main/assets/models/ds4.mesh`) is "PS4 Dualshock Controller" by Jeppe Hove-Nyborg, https://sketchfab.com/3d-models/b0cbb5caba6b4a6bb49c44cd27ff1aff, licensed under CC BY 4.0 (https://creativecommons.org/licenses/by/4.0/); converted for Polyorama by `android/tools/ds4_mesh.py` (see that folder's `CREDITS.md`).

The Moon maps in `android/agent/src/main/assets/sky/` are derived from the CGI Moon Kit (LRO LROC WAC colour mosaic, LRO LOLA elevation), public domain. Credit: NASA's Scientific Visualization Studio, https://svs.gsfc.nasa.gov/4720. `android/tools/make_sky_assets.py` rebuilds them from the originals.

The Sun's H-alpha surface map (`android/agent/src/main/assets/sky/sun_halpha.webp`) is built from four full-disc H-alpha images of the Global Oscillation Network Group (https://gong2.nso.edu/HA/hag/): data acquired by GONG instruments operated by NISP/NSO/AURA/NSF with contribution from NOAA. `android/tools/make_sun_assets.py` rebuilds it from the originals.

---

Polyorama is not affiliated with, endorsed by, or sponsored by Magcubic. "Magcubic", "HY300" and other product names are trademarks of their respective owners and are used only to describe compatibility.
