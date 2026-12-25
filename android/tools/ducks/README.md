# Ducks: the pictures of the duck game

`ducks/duck.webp`, `pond.webp`, `scene.webp`, `water.webp`, `action.webp`, `float.webp` and `life.webp`, each with its index (`.txt`), are drawn by script and from three downloaded models (`assets/ducks/CREDITS.md`):

    D=/mnt/nvme0n1p6/hy300/tmp/duck; A=../../agent/src/main/assets/ducks          # models and renders stay on DATA
    ./render.sh render.py $D/duck.glb $D/full [frame...]                           # the duck, all frames or some
    ./render.sh pond.py   $D/log.glb  $D/pfull [frame...]                          # the props
    ./render.sh shore.py  $D/moon.png $D/sfull [frame...]                          # far bank, moon, frog, dragonfly, grass, gold
    python3 atlas.py $D/full  $A duck $D/sheet.png 78                              # atlas, index, a sheet as the wall shows it
    python3 atlas.py $D/pfull $A pond $D/pond.png
    python3 atlas.py $D/sfull $A scene $D/scene.png 88

The splashes, the falls and dives, the swimming duck cut by a real water line, ducklings and who else gets hit:

    ./render.sh liquid.py $D/fluid big 144; ./render.sh liquid.py $D/fluid small 160   # the solver, 5-20 min each
    ./render.sh water.py $D/fluid $D/wfull;  ALPHA=72 python3 atlas.py $D/wfull $A water $D/water.png 74
    ./render.sh render.py $D/duck.glb $D/afull cart0 ... rise5;  python3 atlas.py $D/afull $A action $D/action.png 78             # the poses of moves.py
    WET=1 ./render.sh render.py $D/duck.glb $D/ffull swim0 ... grumpy1;  python3 atlas.py $D/ffull $A float $D/float.png 78
    ./render.sh life.py - $D/lfull;  python3 atlas.py $D/lfull $A life $D/life.png 86

- `liquid.py`: water by Blender's liquid solver, surfaces kept as arrays; `water.py`: draws them as glass before black; `skim` is `small`
  again and again on a beat of 8 solver pictures, each left behind by the duck, so its four frames loop; `atlas.py` then takes the brightness for the opacity (fact `light`).
- `moves.py`: the poses of `action`. Frames with the fact `wet` get a curved water line and wet feathers over it in `atlas.py`, not in Blender.
- `life.py`: ducklings, the frog knocked off its pad, the dazed dragonfly.
- `poses.py`: every pose, numbers only. `scene.py`: a pose as meshes, plus eyes, lids, curled tail. `duckmodel.py`: skeleton, open wings.
- `studio.py`: light, camera, materials, the same for all; `shapes.py`: sheets, tubes, a pad, a feather. `frog.py`: the frog's skin and poses. `SS=1 SAMPLES=12` gives a quick draft.
- `preview.py duck.glb out.png [frame...]`: a look at the poses without Blender.
- Index: `f <name> <u> <v> <w> <h> <pivot x> <pivot y> <head x> <head y>`, texels from the frame's top left; `line <name> <y>` = its water line;
  `s <name> <texels a metre>` = a frame drawn at another scale than the atlas (`bank`).
