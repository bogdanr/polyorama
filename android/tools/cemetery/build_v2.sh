#!/bin/bash
# Round 2: albedo + normal atlases (the app relights), index v2, LICENCES.json, contact.png, GIFs.
#   ./build_v2.sh [ASSETS]     (default /mnt/nvme0n1p6/hy300/tmp/cimitir-assets-v2)
# Renders come from render_v2.sh (pass renders in $DATA/tmp/cimitir-work/r2/<name>/).
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
DATA=/mnt/nvme0n1p6/hy300
R=$DATA/tmp/cimitir-work/r2
A=${1:-$DATA/tmp/cimitir-assets-v2}
SRC=$DATA/tmp/cimitir-src
SF=https://sketchfab.com/3d-models
mkdir -p "$A"
E() { python3 -I "$HERE/export_passes.py" "$@" | tail -1; }
CAVAN="Cavan3D DH_Age (Sketchfab: Cavan3D)"
ST="--albedo 0.34 --sat 0.8"
E --src $R/hs_ae0f --out $A --id hs_celtic    --kind headstone --height 340 $ST --licence CC0 --author "$CAVAN" --source $SF/ae0f3420458a4ecab0d4bcf3a69eab9c --title "Drumgoon Hill - Old Graveyard Headstone 537"
E --src $R/hs_4d1d --out $A --id hs_ornate    --kind headstone --height 340 --albedo 0.42 --sat 0.8 --licence CC0 --author "$CAVAN" --source $SF/4d1d0606e7e44a84ac532d02f35d9919 --title "Drumgoon Hill - Old Graveyard Headstone 488"
E --src $R/hs_2a04 --out $A --id hs_inscribed --kind headstone --height 290 $ST --licence CC0 --author "$CAVAN" --source $SF/2a041c6bc4d4473b94d9af2e7b01b0d4 --title "Drumgoon Hill - Old Graveyard Headstone 678"
E --src $R/hs_4e4f --out $A --id hs_roundtop  --kind headstone --height 270 $ST --licence CC0 --author "$CAVAN" --source $SF/4e4f8c023bfd4619bda98de98a13960c --title "Drumgoon Hill - Old Graveyard Headstone 543"
E --src $R/hs_f0e5 --out $A --id hs_leaning   --kind headstone --height 300 $ST --licence CC0 --author "$CAVAN" --source $SF/f0e50b9eccf64603b1f94669d5e2abdd --title "Drumgoon Hill - Old Graveyard Headstone 569"
E --src $R/hs_db33 --out $A --id hs_chipped   --kind headstone --height 280 --albedo 0.30 --sat 0.8 --licence CC0 --author "$CAVAN" --source $SF/db33fbc959784e9e84a610bef5d6cbcf --title "Drumgoon Hill - Old Graveyard Headstone 429"
E --src $R/hs_7c3e --out $A --id cross_stone  --kind cross --height 300 $ST --licence CC0 --author "$CAVAN" --source $SF/7c3ebebfadad42f6bc0efba47c0313c8 --title "Drumgoon Hill - Old Graveyard Headstone 474"
E --src $R/cr_3778 --out $A --id cross_celtic_high --kind cross --height 360 $ST --licence CC0 --author "Clare3d DH_Age (Sketchfab: Clare3d)" --source $SF/3778a9b9664543b3952a247f03853ea8 --title "CL016-015014- Kinfenora/Killaoe Cross"
E --src $R/cr_d7f1_Object_4 --out $A --id cross_cossack_a --kind cross --height 300 --albedo 0.30 --sat 0.6 --licence CC-BY --author "Vishchun (Sketchfab: vishchun)" --source $SF/d7f19b00a53b4689a7d8fc830a44d72c --title "Cossacs stone grave crosses (cross Object_4)"
E --src $R/cr_d7f1_Object_6 --out $A --id cross_cossack_b --kind cross --height 300 --albedo 0.30 --sat 0.6 --licence CC-BY --author "Vishchun (Sketchfab: vishchun)" --source $SF/d7f19b00a53b4689a7d8fc830a44d72c --title "Cossacs stone grave crosses (cross Object_6)"
E --src $R/ob_3a46 --out $A --id obelisk_carvalho --kind obelisk --height 360 --albedo 0.45 --sat 0.5 --licence CC-BY --author "Santa Cruz Museum of Art and History (Sketchfab: santacruzmah)" --source $SF/3a4668d5ecd34c1797b3cc689da87344 --title "Charles and Maranda Carvalho Obelisk"
T="--kind tree --height ${TREE_H:-1000} --albedo 0.24 --sat 0.35 --normal-scale 0.5 --quality 76 --nquality 72"
E --src $R/tr_3db4 --out $A --id tree_gnarled  $T --licence CC-BY --author "YN14R" --source $SF/3db412498aec432da8687afe37cc32bb --title "Dead tree"
E --src $R/tr_ec6a --out $A --id tree_thin     $T --licence CC-BY --author "YN14R" --source $SF/ec6a65e8a9c9440d94927a6c15ef4bf5 --title "Dead tree"
E --src $R/tr_c3c7 --out $A --id tree_snag     $T --licence CC-BY --author "iGauravRajput" --source $SF/c3c76aade9ec42b9a452034a825d623f --title "Old Tree 3d model free"
E --src $R/tr_bd52 --out $A --id tree_spread   $T --licence CC-BY --author "iGauravRajput" --source $SF/bd523d5b8ec243a0989ba18f69ebbf70 --title "Skeleton old Tree 3d model free"
E --src $R/tr_3d36 --out $A --id tree_sentinel $T --licence CC-BY --author "iGauravRajput" --source $SF/3d36b51cd5264ed0b59a291069ea9920 --title "Gnarled Sentinel tree 3d model free"
E --src $R/tr_fabc --out $A --id tree_bare     $T --licence CC-BY --author "Epic_Tree_Store (Sketchfab: johngreenstone)" --source $SF/fabc5ef137854b369152062b59444159 --title "Free Tree fullsize photogrammetry scan 2 Draft"
# Skeleton: rendered at 630 px standing height, exported at x0.5 for BOTH strips -> one scale.
SKA="--licence CC-BY --author TK.Pong (Sketchfab: TK_Pong)"
python3 -I "$HERE/export_passes.py" --src $R/skel_emerge --out $A --id skel_emerge --kind skel_emerge --scale 0.5 --cols 8 --albedo 0.55 --normal-scale 0.5 --quality ${EQ:-74} --nquality 70 \
  --licence CC-BY --author "TK.Pong (skeleton, Sketchfab 72dbc65f27d449d19fb1c3cf95857ccc); motion: Mixamo 'Climbing To Top' via ikejun3d (Sketchfab c954b3ce53264237aeba7a851d7603a5) + hand-keyed beats" \
  --source $SF/72dbc65f27d449d19fb1c3cf95857ccc --title "Skeleton climbing out of its grave" | tail -1
python3 -I "$HERE/export_passes.py" --src $R/skel_walk --out $A --id skel_walk --kind skel_walk --scale 0.5 --cols 10 --albedo 0.55 --normal-scale 0.5 --quality 76 --nquality 72 \
  --licence CC-BY --author "TK.Pong (skeleton, Sketchfab 72dbc65f27d449d19fb1c3cf95857ccc); motion: Mixamo 'Zombie Walk' via paripas (Sketchfab 9aa7d48ddacc4326b3450d9d624b6dfe) + upper-body layer" \
  --source $SF/72dbc65f27d449d19fb1c3cf95857ccc --title "Skeleton zombie walk cycle (in place)" | tail -1
python3 -I "$HERE/export_ground_tile.py" --tex $SRC/tex_forest_leaves_02 --out $A --id ground --licence CC0 --author "Rob Tuytel (Poly Haven)" --source https://polyhaven.com/a/forest_leaves_02 --title "Forest Leaves 02"
python3 -I "$HERE/contact_v2.py" "$A" "$R"
AY=$(grep '^skel_emerge ' $A/index.txt | cut -d' ' -f6)
python3 -I "$HERE/make_gif.py" $R/skel_emerge $A/emerge_preview.gif --fps 10.7 --clip-y $AY
python3 -I "$HERE/make_gif.py" $R/skel_walk $A/walk_preview.gif --fps 14
ls -la $A; echo "webp total: $(cat $A/*.webp | wc -c) bytes; dir without contact.png: $(( $(du -sb $A | cut -f1) - $(stat -c %s $A/contact.png) ))"
