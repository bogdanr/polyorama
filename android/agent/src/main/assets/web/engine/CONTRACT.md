# Polyorama mood contract (engine 1)

A **mood** is an immersive scene shown across 1–6 projectors ("walls"). It is a folder of a few
files. No Kotlin, no build: the projector compiles and measures it when it is installed.

```
my-mood/
  mood.json      required: id, names, settings, look, sprites, audio
  bg.glsl        a background: vec3 bg(vec2 uv, vec2 p, vec2 w, float t)
  sprites.glsl   up to 4096 things that move: Sprite sprite(int i, float t) [+ vec4 look(vec2 q, Sprite s)]
  raw.glsl       OR a whole fragment shader of your own (replaces bg.glsl), with the previous frame
  atlas.webp     optional sprite sheet (png/webp/jpg, at most 4096 px a side)
  rain.ogg       optional sound loop (ogg/mp3/m4a/wav)
```

You need at least one of `bg.glsl`, `sprites.glsl`, `raw.glsl`.

These are **guidelines, not rules**. Only three things stop a mood: it does not compile on the
projector, it is far too slow there even at the lowest quality, or it does not fit in memory.
Everything else is advice in the check results.

## The one idea: draw in the room, not on a screen

Every wall runs the same shader with the same seed and the same clock. Each wall draws only its
own slice of the room. Nothing is sent between walls. So:

- Draw in **`w`** (world coordinates) and motion flows from one wall to the next, with 1 or 6 walls.
- Use **`t`** (shared seconds) and **`rnd(i)`** (seeded random): never state that builds up.
- Don't assume a resolution. 720p and 1080p projectors sit side by side; each renders at its own.

## Coordinates

| name | range | meaning |
|---|---|---|
| `uv` | 0..1, y up | this projector's picture |
| `p`  | y −0.5..0.5, x ±0.89 (one wall) | centred on this picture, 1.0 = picture height |
| `w`  | y −0.5..0.5, x `worldLeft()`..`worldRight()` | the whole room; 0 = middle of the room; one wall is `WALL_ASPECT` (1.78) wide |
| `t`  | seconds | show time, the same on every wall |

With 3 walls, `w.x` runs from −2.67 to +2.67. Use `worldLeft()` / `worldRight()` to wrap things
around the room: `x = worldLeft() + mod(speed * t + rnd(i) * 100.0, worldRight() - worldLeft())`.

## bg.glsl

```glsl
vec3 bg(vec2 uv, vec2 p, vec2 w, float t) {
    float n = fbm(w * 1.5 + vec2(t * 0.05, 0.0));
    return pal(n) * 0.25 * n;          // linear light, 0..1
}
```

It is drawn at reduced resolution (about half; the projector picks after measuring), so keep it
smooth. Fine detail belongs in sprites.

## sprites.glsl

`sprite(i, t)` is called for `i = 0 .. sprites.count-1` on the GPU, every frame. It returns where
sprite *i* is now: a pure function of `i` and `t`.

```glsl
Sprite sprite(int i, float t) {
    Sprite s = sprite0();                         // size 0 = hidden
    float r = rnd(i);
    s.pos = vec2(worldLeft() + mod(t * 0.05 + r * 50.0, worldRight() - worldLeft()),
                 rnd(i + 1000) - 0.5 + 0.03 * sin(t + r * TAU));
    s.size = 0.01 + 0.02 * rnd(i + 2000);         // half height, world units
    s.color = vec4(pal(r) * 2.0, 0.6 + 0.4 * sin(t * 3.0 + r * 40.0));
    s.frame = floor(t * 8.0 + r * 8.0);           // atlas frame (if there is an atlas)
    return s;
}
```

`Sprite` fields: `pos` (world), `size` (half height), `rot` (radians), `color` (linear rgb + alpha),
`frame` (atlas frame, row-major from the top left).

How a sprite is filled:
1. If you write `vec4 look(vec2 q, Sprite s)`, it is called per pixel with `q` in −1..1 (y up). Return linear rgb + alpha.
2. Else, with an atlas: `atlas(q, s.frame) * s.color`.
3. Else: a soft round glow in `s.color`.

`"blend": "add"` (default) suits light (fireflies, sparks, stars); `"alpha"` suits solid things
(leaves, fish, silhouettes). With an atlas, set `"grid": [cols, rows]`.

## raw.glsl (the escape hatch)

Write your own `main()`. You get `v_uv`, you write `o_frag = vec4(enc(linearColour), 1.0)`.
`prev(uv)` is the last frame (linear), for trails, feedback and reaction–diffusion. Use `toP(uv)`
and `toW(uv)` for the coordinates above. Note: `prev` only knows *this* wall's last frame, so
feedback effects don't cross seams exactly. Keep them soft.

## Helpers (always available)

`PI TAU WALL_ASPECT` · `rnd(i)` seeded 0..1 · `hash1(vec2)` `hash2(vec2)` · `vnoise(vec2)` smooth
noise (one texture fetch) · `fbm(vec2)` 4 octaves · `rnd4(cell)` · `rot(a)` 2×2 rotation ·
`sat(x)` · `frame(uv, k)` fade at picture edges · `pal(x)` the mood's palette ·
`worldLeft() worldRight()` · `toP(uv) toW(uv)` · `atlas(q, frame)` · `enc/dec` · `prev(uv)` (raw).
Uniforms: `u_time u_res u_seed u_place` and one `float s_<key>` per setting.

## mood.json

```json
{
  "id": "firefly-meadow",
  "engine": 1,
  "version": "1",
  "name": {"en": "Firefly meadow", "ro": "Pajiștea cu licurici"},
  "hint": {"en": "Warm summer night, fireflies drifting over grass"},
  "row": "calm",
  "fps": 20,
  "settings": [
    {"key": "count", "label": {"en": "Fireflies"}, "options": ["few", "many", "swarm"], "values": [80, 250, 600], "default": "many"},
    {"key": "wind",  "label": {"en": "Wind"}, "options": ["still", "breeze"], "default": 0}
  ],
  "look": {"grade": "ember", "bloom": 0.6, "exposure": "dim"},
  "sprites": {"count": 600, "blend": "add"},
  "audio": {"loop": "night.ogg", "volume": 0.5, "spread": "all"},
  "credits": [{"file": "night.ogg", "source": "freesound.org/s/12345", "author": "…", "license": "CC0"}]
}
```

- `id`: a–z, 0–9, `-`; 2–32 characters. It must not clash with a built-in scene.
- `row`: `calm`, `discover`, `create`, `play` or `party` (where it appears in the launcher).
- `fps`: 5–60, in practice 20, 30 or 60 (whole numbers of the panel's 60 Hz refreshes; 24 would judder).
  Slow ambient moods look great at 15–20 and keep the projector cool; 30 suits fast motion; ask for 60
  only when the mood answers a key, a clap or a person at once, and keep such a shader light.
- `settings`: each becomes `uniform float s_<key>`. The value is the `values` entry, else the
  option itself if it is a number, else its index. Users change them with the remote, the web UI,
  Home Assistant and the Studio's knobs.
- `sprites.count` is the most you draw. Hide extras with `size = 0` (e.g. `if (float(i) >= s_count) return sprite0();`).
- `scale` (optional, 0.25–1): fix the background resolution yourself instead of letting the projector pick.
- `audio.spread`: `all` (every wall plays it, in sync) or `center` (only the middle wall).

## The Polyorama look

After your shader, the engine applies one shared finish so every mood looks good on these panels:

- **grade**: `neutral`, `moonlight`, `ember`, `abyss` or `aurora`. A colour tint for shadows and highlights, plus the palette `pal(x)`.
- **bloom** 0–2: a soft glow around bright things (computed on a tiny copy: cheap).
- **exposure**: `dim`, `normal`, `bright` or a number.
- **true black** and a **dither** against banding in dark gradients.

`"look": "none"` turns it all off; your colours go out as they are.

## Making it look stunning

- Dark rooms: mostly black, with small bright accents. Projectors show black as dark grey, so a
  black background with glowing details reads as depth; a bright full-screen wash reads as a
  screen.
- Slow motion. Things that drift for minutes feel like a place; fast loops feel like a screensaver.
- Use the whole room: things that travel from wall to wall are the magic of Polyorama.
- Vary with `rnd(i)`: size, speed, phase, colour. No two fireflies alike.
- Linear colours above ~0.8 bloom; use that for lights, not for surfaces.

## Performance (Mali-G31, the slowest projector)

At 20 fps a mood gets about 35 ms per frame (70 % of the slot); at 30 fps about 23 ms; at 60 fps
about 12 ms. When a mood does not fit, the projector draws its background smaller (50 %, then 35 %,
then 25 % of the panel) before it lowers the frame rate, and it never lowers the rate under 20 fps
while a smaller background can still save it. So the check's answer has three warnings to act on:
`"poor": true` (the background is down to 25 %: it plays, and looks soft), `"slow": true` (it plays
under 20 fps: simplify it) and the verdict `refuse` (not even 10 fps: it cannot be installed). The check
tells you what it measured. Rules of thumb:
- `fbm` costs 4 texture fetches. 2–3 `fbm` calls in `bg` are fine, 10 are not.
- Fixed-length loops are fine; up to ~32 iterations in `bg` is fine at half resolution.
- Hundreds of small sprites are cheap; a few dozen *huge* overlapping ones are not (fill rate).
- The projector lowers the background resolution and the frame rate by itself if needed.

## The loop (Studio, `poly` CLI or MCP tools)

1. Write `mood.json` and the GLSL.
2. **check**: errors (with your line numbers) and advice, plus the cost measured on the projector.
3. **render**: look at the picture at a few times (`t` = 5, 60, 600) and with 1 and 3 walls. Check the seams.
4. **try**: show it on the real walls (it ends by itself); **wall photo**: see what the wall shows.
5. **install**: every projector gets it; it appears in the remote, the web UI and Home Assistant.

### Where to run it

- **Studio:** `http://<projector>:8400/studio/` (or `android/tools/poly serve` on a computer, with
  `--proxy <projector>:8400` to reach real walls).
- **CLI:** `poly new my-mood --from deep-sea`, then `poly check my-mood --measure`, `poly frame my-mood
  -o f.png --walls 3 --wall 1`, `poly trial my-mood`, `poly shot -o wall.png`, `poly install my-mood`,
  or `poly dev my-mood` to re-trial on every save. Set `POLY_HOST` and `POLY_TOKEN` (a paired token).
- **MCP:** point an MCP client at `http://<projector>:8400/mcp` with `Authorization: Bearer <token>`;
  the tools are the same as the Studio agent's.
