#!/bin/bash
# Export every cemetery sprite from its render dir into ASSETS (index.txt + LICENCES.json).
# Renders come from render_all.sh; this step is host python3 only and takes seconds.
#   ./build_assets.sh [ASSETS]          (default /mnt/nvme0n1p6/hy300/tmp/cimitir-assets)
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
DATA=/mnt/nvme0n1p6/hy300
R=$DATA/tmp/cimitir-work/r
A=${1:-$DATA/tmp/cimitir-assets}
SF=https://sketchfab.com/3d-models
E() { python3 -I "$HERE/export_sprite.py" "$@" | tail -1; }

CAVAN="Cavan3D DH_Age (Sketchfab: Cavan3D)"
E --src $R/hs_ae0f --out $A --id hs_celtic   --kind headstone --height 340 --licence CC0 --author "$CAVAN" --source $SF/ae0f3420458a4ecab0d4bcf3a69eab9c --title "Drumgoon Hill - Old Graveyard Headstone 537"
E --src $R/hs_4d1d --out $A --id hs_ornate   --kind headstone --height 340 --licence CC0 --author "$CAVAN" --source $SF/4d1d0606e7e44a84ac532d02f35d9919 --title "Drumgoon Hill - Old Graveyard Headstone 488"
E --src $R/hs_2a04 --out $A --id hs_inscribed --kind headstone --height 290 --licence CC0 --author "$CAVAN" --source $SF/2a041c6bc4d4473b94d9af2e7b01b0d4 --title "Drumgoon Hill - Old Graveyard Headstone 678"
E --src $R/hs_4e4f --out $A --id hs_roundtop --kind headstone --height 270 --licence CC0 --author "$CAVAN" --source $SF/4e4f8c023bfd4619bda98de98a13960c --title "Drumgoon Hill - Old Graveyard Headstone 543"
E --src $R/hs_f0e5 --out $A --id hs_leaning  --kind headstone --height 300 --licence CC0 --author "$CAVAN" --source $SF/f0e50b9eccf64603b1f94669d5e2abdd --title "Drumgoon Hill - Old Graveyard Headstone 569"
E --src $R/hs_db33 --out $A --id hs_chipped  --kind headstone --height 280 --licence CC0 --author "$CAVAN" --source $SF/db33fbc959784e9e84a610bef5d6cbcf --title "Drumgoon Hill - Old Graveyard Headstone 429"
E --src $R/hs_7c3e --out $A --id cross_stone --kind cross --height 300 --licence CC0 --author "$CAVAN" --source $SF/7c3ebebfadad42f6bc0efba47c0313c8 --title "Drumgoon Hill - Old Graveyard Headstone 474"
E --src $R/cr_3778 --out $A --id cross_celtic_high --kind cross --height 360 --licence CC0 --author "Clare3d DH_Age (Sketchfab: Clare3d)" --source $SF/3778a9b9664543b3952a247f03853ea8 --title "CL016-015014- Kinfenora/Killaoe Cross"
E --src $R/cr_d7f1_Object_4 --out $A --id cross_cossack_a --kind cross --height 300 --licence CC-BY --author "Vishchun (Sketchfab: vishchun)" --source $SF/d7f19b00a53b4689a7d8fc830a44d72c --title "Cossacs stone grave crosses (cross Object_4)"
E --src $R/cr_d7f1_Object_6 --out $A --id cross_cossack_b --kind cross --height 300 --licence CC-BY --author "Vishchun (Sketchfab: vishchun)" --source $SF/d7f19b00a53b4689a7d8fc830a44d72c --title "Cossacs stone grave crosses (cross Object_6)"
E --src $R/ob_3a46 --out $A --id obelisk_carvalho --kind obelisk --height 360 --sat 0.6 --white 0.6 --licence CC-BY --author "Santa Cruz Museum of Art and History (Sketchfab: santacruzmah)" --source $SF/3a4668d5ecd34c1797b3cc689da87344 --title "Charles and Maranda Carvalho Obelisk"

if [ -f $R/tr_fabc/meta.json ]; then
  T="--kind tree --height ${TREE_H:-1000} --sat 0.55 --quality 78"
  E --src $R/tr_3db4 --out $A --id tree_gnarled  $T --licence CC-BY --author "YN14R" --source $SF/3db412498aec432da8687afe37cc32bb --title "Dead tree"
  E --src $R/tr_ec6a --out $A --id tree_thin     $T --licence CC-BY --author "YN14R" --source $SF/ec6a65e8a9c9440d94927a6c15ef4bf5 --title "Dead tree"
  E --src $R/tr_c3c7 --out $A --id tree_snag     $T --licence CC-BY --author "iGauravRajput" --source $SF/c3c76aade9ec42b9a452034a825d623f --title "Old Tree 3d model free"
  E --src $R/tr_bd52 --out $A --id tree_spread   $T --licence CC-BY --author "iGauravRajput" --source $SF/bd523d5b8ec243a0989ba18f69ebbf70 --title "Skeleton old Tree 3d model free"
  E --src $R/tr_3d36 --out $A --id tree_sentinel $T --licence CC-BY --author "iGauravRajput" --source $SF/3d36b51cd5264ed0b59a291069ea9920 --title "Gnarled Sentinel tree 3d model free"
  E --src $R/tr_fabc --out $A --id tree_bare     $T --licence CC-BY --author "Epic_Tree_Store (Sketchfab: johngreenstone)" --source $SF/fabc5ef137854b369152062b59444159 --title "Free Tree fullsize photogrammetry scan 2 Draft"
fi

if [ -f $R/skel_rise/meta.json ]; then
  # Both strips share one scale (px per metre): the rise frame is taller because of the raised
  # arm, so its height is the walk height times the ratio of the two frame heights (meta.json).
  WH=300
  RH=$(python3 -I -c "import json,sys;w=json.load(open(sys.argv[1]));r=json.load(open(sys.argv[2]));print(round($WH*r['size_m'][2]/w['size_m'][2]))" $R/skel_walk/meta.json $R/skel_rise/meta.json)
  python3 -I "$HERE/export_sprite.py" --src $R/skel_walk --out $A --id skel_walk --kind skel_walk --height $WH --cols 8 --licence CC-BY --author "TK.Pong (Sketchfab: TK_Pong)" --source $SF/72dbc65f27d449d19fb1c3cf95857ccc --title "Grumpy Skeleton Walk Cycle (mocap walk, in place)" | tail -1
  python3 -I "$HERE/export_sprite.py" --src $R/skel_rise --out $A --id skel_rise --kind skel_rise --height $RH --cols 8 --licence CC-BY --author "TK.Pong (Sketchfab: TK_Pong)" --source $SF/72dbc65f27d449d19fb1c3cf95857ccc --title "Grumpy Skeleton Walk Cycle (rig re-posed: rising)" | tail -1
fi

python3 -I "$HERE/export_ground.py" --src $R/ground --out $A --id ground_moss --p99 0.4 --licence CC0 --author "Rob Tuytel (Poly Haven)" --source https://polyhaven.com/a/forest_leaves_02 --title "Forest Leaves 02 (rendered as a moonlit ground strip)" | tail -1
python3 -I "$HERE/contact_sheet.py" "$A"
du -ch "$A"/*.webp | tail -1
