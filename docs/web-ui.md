# The web page

Every wall serves the same app on port `8400`, so one address controls the installation without an account or cloud service. A rooted wall also answers on port 80, so `http://<projector>/` is enough in a browser (`port80` in `GET /api/info` says whether it does); programs keep using `8400`, which every wall has. The walls also answer to a name on the local network: `http://polyorama.local/` opens whichever wall is on (`http://polyorama.local:8400/` when none is rooted), and `polyorama-<number>.local` is one projector by the number it shows (numbers are per room, so two rooms can share one). Select a room in the header; commands retain that destination. Desktop has six workspaces in its sidebar. Mobile keeps Home, Library, Room and Studio in the bottom bar, with Remote and Settings under More.

- **Home** shows the current room, running content, projector state, power controls, calibration shortcuts and quick effects.
- **Library** browses scenes, music visuals, panoramic video, art, photos, stories, games, light, saved shows and projector apps. Search also finds collections and individual visuals. Opening a card shows details; Play is explicit. Music filters do not change playback. **Apps** is its own page: the projector is chosen in the top bar, one click opens an app, each app is on every projector or only on one (its `⋯`), and "Add app" is one sheet with suggestions and what any projector has. An app for every projector installs by itself (from another projector or Google Play); removing one only takes it off the list.
- **Room** contains Overview, Room setup, Devices, Checks & alignment and Monitor. Room setup keeps projector naming, room assignment, picture arrangement and physical planning together. Devices leads to camera, sound, Bluetooth and headband controls; projector pairing is in Settings → Connections.
- **Studio** provides the mood creation workspace and links to content organization and specialized editors. Focus mode hides general navigation. Art, photo-collection and saved-show drafts survive navigation; art preview on projectors is opt-in.
- **Remote** points the keys at a projector and provides D-pad, Back, Home, Show projector menu and external media controls.
- **Settings** contains preferences, connections and media-server setup, access and developer tools. Sections expand as needed; a search helps find controls.

The now-playing bar keeps room playback available while browsing. Projector-specific pages identify their target. An unavailable selected room never silently becomes a command for the whole home. Playback and remote state are shared inside a room; installation configuration still replicates throughout the home.

Old hash routes and `/planner/` and `/studio/` links redirect to the corresponding workspaces. English and Romanian labels use the launcher's resource system. The interface keeps Polyorama's dark surfaces and wall accents, with keyboard focus, accessible dialogs, touch targets and reduced-motion support.

## Music visuals

Play › Music shows projectM visuals that listen to the room. Every projector starts with a **starter set** of ten, in `android/agent/src/main/assets/musicviz` (see its `CREDITS.md`).
- **How they were picked:** projectM's 9,795-preset "Cream of the Crop" pack was rendered and measured with our own projectM build. The ten were picked for cost on the HY300, no strobing, how they look on a wall, and range (energetic, flowing, calm, dark).
- **Sort:** moves a visual to another mood group on every wall.
- **A bigger pack of your own** stays out of git, since MilkDrop presets carry no licence:

```
android/tools/poly music-pull            # a projector's presets -> android/musicviz/presets.local ($POLY_PRESETS)
android/tools/poly music-push [--delete] # that folder -> every projector (only what differs)
```

Play › Light has a live **preview** of one wall, drawn with the projector's own lamp and shape shaders, so a light can be designed with the projectors off.

## Instrument (preview)

Open **Create → Instrument** on a wall or **Library → Instruments** in the web interface. On the phone, the instrument face on Home and **Library → Instruments** open the standalone instrument, including when no room is paired or reachable. Jam captures and layers phrases; Compose edits steps; Shape exposes envelopes, filters, modulation, EQ and effects. Four parts share eight patterns. Recordings keep notes and control movements editable, and timing quantization preserves the original performance. Save creates a checkpoint; automatic recovery keeps the working session.

Each controller keeps its own part. On first MIDI use, play two different keys or pads to assign a command gesture, then hold them together for one second to enter or leave command mode. The wall shows the commands. Phone Controls can change assignments and map MIDI CCs. Kinect offers a simpler body instrument with explicit engagement and visible dwell feedback. Hardware-specific controller mappings still need verification.

Live playing sounds on one instrument host. Recorded parts follow room placement through the configured speaker outputs. Structure, Strings and Constellation use the musical timeline and the existing room panorama slices. Pitch bend is currently unmapped because AMY applies it globally across instruments. Tempo changes currently require stopping playback.

**Phone instrument:** AMY synthesis and effects run on the phone, with the interface bundled in the APK. Play pads, adjust rotary controls, drag envelope stages, record phrases, edit steps and save sessions without a projector or network connection. The Studio drawer holds session, timing and output controls. **Play on the walls** opens an explicit room control surface when a paired room is reachable; phone and room sessions remain separate. Audio stops when the phone instrument leaves the foreground.

**Phone listening tests:** choose **Studio → Audio tests** in the standalone instrument. Four instruments, slow attack/release, dry/wet effects and the current pattern play through the phone's native engine without changing the song. The browser room surface retains projector-rendered WAV listening tests. Projector latency, distributed timing and thermal behaviour require separate device tests.

The shared-core, Android compilation and silent native tests run on the host. This preview still needs real-controller and distributed-output acceptance tests before being treated as a performance-ready release.

## Working with the projectors off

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

## Room and Planner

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
