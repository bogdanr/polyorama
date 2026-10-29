# Cemetery sprites (Cimitir v3, realistic look)

Photoreal moonlit sprites for the Halloween cemetery scene, rendered once in Blender from
CC0 / CC-BY scans and models, then packed as WebP. Nothing here runs on a unit.

Host rules: Blender, caches, downloads and renders stay on DATA (`/mnt/nvme0n1p6/hy300/`).
`blender.sh` sets `HOME`/`TMPDIR` there. Downloads are untrusted data: nothing is executed from
`tmp/cimitir-src/`, and Python only reads them with `-I`.

## Pipeline

```sh
cd android/tools/cemetery            # (or tmp/cimitir-tools on DATA)
./render_all.sh                      # download once + render every model (serial, ~45 min)
./build_assets.sh [ASSETS_DIR]       # WebP + index.txt + LICENCES.json + contact.png (seconds)
```

| File | What it does |
|---|---|
| `sketchfab.sh` | `search "<q>" [cc0\|by]`, `info <uid>`, `thumbs <dir> <uid>...`, `download <uid> <dir>`. Token from `ssh/sketchfab.token`, sent with `curl -K -`, never on argv. |
| `montage.py`, `preview_sheet.py`, `view.py` | Contact sheets for picking: Sketchfab thumbnails (search hits lie: look before downloading), 4-yaw previews, sprites on black + grey. |
| `render_prop.py` | Static props (headstone, cross, obelisk, tree). `--preview` renders yaw 0/90/180/270 at 360 px to pick `--yaw`. `--stone G` gives AO-only scans a weathered grey albedo, `--zcut M` / `--keep-largest` remove scanned ground and debris, `--drop-mats RE` deletes faces by material. |
| `render_skeleton.py` | Mixamo-rigged skeleton. `--mode walk` samples the model's own action; `--mode rise` poses the rig in Python (aim-bone keys); pelvis yaw is cancelled per frame (always profile, facing +X), hips pinned at x = 0, lowest vertex on z = 0, one camera frame for the whole strip. |
| `render_ground.py` | Seamless-in-x ground strip: displaced grid with a tiling PBR texture, ortho camera framing exactly one texture repeat, sun lamps only. |
| `export_sprite.py` | Union crop for all frames, one gain per strip (brightest rim -> `--white` 0.92), premultiplied resize, 4 px colour bleed under alpha 0 (no black fringe), straight-alpha WebP q80, `index.txt` + `LICENCES.json`. |
| `export_ground.py` | Ground strip: resize, desaturate/cool, dark gain, alpha fade at the top, seam check. |
| `contact_sheet.py` | `contact.png`: every sprite on black, strips as a row of frames, anchor as a red cross. |

## Look

Black world, orthographic camera looking along +Y (no pitch, so a base sits on the bottom edge).
Moon = sun lamp, colour (0.78, 0.87, 1.0), strength 14, from the upper LEFT (elevation 35 deg)
and 5 deg behind the object plane; fill = weak cold area light from the front (x1.4). Props are
turned +20 deg so their left (moon) edge shows. AgX, medium-high contrast. The app mirrors sprites
to put the rim on the moon side.

## index.txt

```
# polyorama cemetery sprite index v1
# id kind w h anchorX anchorY frames cols file licence
```
`w h` = one frame; frames tiled left-to-right, top-to-bottom, `cols` per row; anchor = base point
(bottom centre / trunk base / hips projected to the feet baseline) as fractions of one frame.
`skel_walk` and `skel_rise` share one scale (px per metre): the rise frame is taller because of
the raised arm (`build_assets.sh` derives its height from the two `meta.json` files).

## Models

| Sprite | Model (Sketchfab uid unless noted) | Licence | Author |
|---|---|---|---|
| hs_celtic | ae0f3420458a4ecab0d4bcf3a69eab9c Drumgoon Hill Headstone 537 | CC0 | Cavan3D DH_Age |
| hs_ornate | 4d1d0606e7e44a84ac532d02f35d9919 Headstone 488 | CC0 | Cavan3D DH_Age |
| hs_inscribed | 2a041c6bc4d4473b94d9af2e7b01b0d4 Headstone 678 | CC0 | Cavan3D DH_Age |
| hs_roundtop | 4e4f8c023bfd4619bda98de98a13960c Headstone 543 | CC0 | Cavan3D DH_Age |
| hs_leaning | f0e50b9eccf64603b1f94669d5e2abdd Headstone 569 | CC0 | Cavan3D DH_Age |
| hs_chipped | db33fbc959784e9e84a610bef5d6cbcf Headstone 429 | CC0 | Cavan3D DH_Age |
| cross_stone | 7c3ebebfadad42f6bc0efba47c0313c8 Headstone 474 | CC0 | Cavan3D DH_Age |
| cross_celtic_high | 3778a9b9664543b3952a247f03853ea8 Kilfenora/Killaloe Cross | CC0 | Clare3d DH_Age |
| cross_cossack_a/b | d7f19b00a53b4689a7d8fc830a44d72c Cossacs stone grave crosses (Object_4, Object_6) | CC-BY | Vishchun |
| obelisk_carvalho | 3a4668d5ecd34c1797b3cc689da87344 Charles and Maranda Carvalho Obelisk | CC-BY | Santa Cruz Museum of Art and History |
| tree_gnarled | 3db412498aec432da8687afe37cc32bb Dead tree | CC-BY | YN14R |
| tree_thin | ec6a65e8a9c9440d94927a6c15ef4bf5 Dead tree | CC-BY | YN14R |
| tree_snag | c3c76aade9ec42b9a452034a825d623f Old Tree | CC-BY | iGauravRajput |
| tree_spread | bd523d5b8ec243a0989ba18f69ebbf70 Skeleton old Tree | CC-BY | iGauravRajput |
| tree_sentinel | 3d36b51cd5264ed0b59a291069ea9920 Gnarled Sentinel tree | CC-BY | iGauravRajput |
| tree_bare | fabc5ef137854b369152062b59444159 Free Tree fullsize photogrammetry scan 2 | CC-BY | Epic_Tree_Store (johngreenstone) |
| skel_walk, skel_rise | 72dbc65f27d449d19fb1c3cf95857ccc Grumpy Skeleton Walk Cycle (Mixamo rig, mocap walk) | CC-BY | TK.Pong |
| ground_moss | Poly Haven `forest_leaves_02` (2k Diffuse/nor_gl/Rough/Displacement) | CC0 | Rob Tuytel |

Notes
- The Drumgoon Hill (Cavan3D) scans ship only an AO map (no colour, also in the source zip),
  hence `--stone`.
- `--keep-largest` welds vertices by position before finding loose parts: these scans are
  triangle soups split at UV seams, and labelling unwelded parts shreds the stone.
- The skeleton mesh has no texture (`lambert1` grey); `--bone-material` gives it an ivory
  noise + AO bone shader.
- Blender `-b model.glb` does not open a GLB: the scripts import it.

## Round 2 (assets v2: albedo + normal, the app relights)

```sh
./render_v2.sh                       # unlit pass renders -> tmp/cimitir-work/r2/ (~40 min, serial)
./build_v2.sh [ASSETS_DIR]           # default tmp/cimitir-assets-v2: atlases, index v2, LICENCES,
                                     # contact.png, emerge_preview.gif, walk_preview.gif
```

Every sprite is two atlases with the same grid: `<id>.webp` = albedo (diffuse colour x AO pass,
sRGB, straight alpha, colour bled under alpha 0) and `<id>_n.webp` = camera-space normal
(rgb = 0.5 + 0.5 n; x right, y up, z towards the camera; same alpha). Tree and skeleton normals
are at half the albedo size (same grid; read the size from the image). No lights are baked.

| File | What it does |
|---|---|
| `render_prop.py --passes` | Props as unlit passes (`f_0001.npz`: float16 albedo / normal / alpha). glTF "unlit" materials (the Santa Cruz obelisk, the photogrammetry tree) are rebuilt as Principled so they have a diffuse colour. |
| `skelanim.py` | Skeleton animation. Retargets any Mixamo clip (bone names matched without namespace / `_NN` suffix) onto the TK.Pong Mixamo skeleton: limbs and spine are aimed along the source bones (rest-pose independent), hips / head / hands copy the world rotation delta, hips translation scaled by hip height. `--mode walk --zombify`: mocap shamble + an upper-body layer (dangling far arm with lagging pendulum overlap, near arm half raised, shoulder roll, head loll/bob; all periodic so it loops), pelvis turn de-meaned and halved so it stays in profile, hips pinned (in place), lowest vertex on the baseline. `--mode emerge`: mocap stand-up time-warped into effort pulses + hand-keyed beats (burst, claw, tension, second hand, slam with 2-bone IK, heaves, knee out, stagger, head snap to camera, sway) with root motion; ground plane z = 0, no ground mesh. `--stand-px` fixes px per model unit from the standing height, so both strips share one scale. `meta.json` has `stance_px_per_frame` for the walk. |
| `export_passes.py` | npz frames -> albedo + normal atlases, union crop (fixed camera), albedo level per kind (`--albedo` median sRGB, `--sat`), index v2, LICENCES.json, `relit_NNNN.png` previews. |
| `export_ground_tile.py` | Seamless ground: periodic resize (wraps in x and y), albedo median 0.22, normal from Poly Haven `nor_gl` (OpenGL, y up). Prints the seam error. |
| `contact_v2.py`, `make_gif.py`, `relit_sheet.py` | contact.png (albedo / normal / relit rows), relit GIFs (ground clip for the emerge), sheets. |

`skelanim.py --mode climb` (round 3, replaces `emerge` in the app): the body stands upright in the
grave and climbs out like out of a pit: mocap "Climbing To Top" (`c954b3ce53264237aeba7a851d7603a5`,
ikejun3d, CC-BY as uploaded, Mixamo) with its ledge on the ground plane; before it, a hand punches up,
claws and both hands slam on the grass (2-bone IK, pinned while the clip's wrists are under the
ground); after it, `--end-pose` (dumped by `--mode walk --dump-pose`) blends into the walk's first
pose and the skull snaps to the camera. The camera stops at the ground (nothing under it is shown).
While the first hand searches (1.6 s of the 6.6 s strip, 72 frames) the hidden body is held with the
shoulder 0.30 m under the grass and the neck bowed, so the arm reaches out to the elbow and the skull
stays under: on the wall the hand must come out alone and long enough to read. `Cemetery.HAND_S` and
the earth bursts in `CemeteryDraw` follow these beats.

Motion sources (Sketchfab, CC-BY as uploaded; both are Adobe Mixamo motion-capture clips):
`eb10c53e0f044a968190ba7ea5d64700` "Zombie Stand Up" (redcliffcommander, 64 frames @ 24 fps),
`9aa7d48ddacc4326b3450d9d624b6dfe` "Zombie Walk" (paripas, one cycle 0..69.6). Other clips
looked at (`an_*` in tmp/cimitir-src): Walking zombie d276d9df, Zombie Walking 4a07f837, Zombie
Walk c87fdfe3, Injured Walk 8a2fb1a9 (deep bob), Zombie Crawl e599e9ac, stand-ups 6bb8b921 /
9a1c37e6 / fead0be8. Lesson: Cycles parses the script's argv too, so never name an option
`--cycle...` (it broke the round-1 walk run).
