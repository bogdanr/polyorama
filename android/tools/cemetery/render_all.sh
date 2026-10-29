#!/bin/bash
# Download (once) and render every cemetery model. Serial on purpose: one Blender at a time
# (the host is short on RAM). Renders land in $DATA/tmp/cimitir-work/r/<name>/.
# Then run ./build_assets.sh to export the WebP sprites, index.txt, LICENCES.json, contact.png.
set -u
HERE=$(cd "$(dirname "$0")" && pwd)
DATA=/mnt/nvme0n1p6/hy300
S=$DATA/tmp/cimitir-src         # downloads (untrusted data, nothing is executed from there)
R=$DATA/tmp/cimitir-work/r
cd "$HERE"

# name -> Sketchfab uid (all downloadable, CC0 or CC-BY; see README.md)
declare -A UID_OF=(
  [hs_ae0f]=ae0f3420458a4ecab0d4bcf3a69eab9c [hs_4d1d]=4d1d0606e7e44a84ac532d02f35d9919
  [hs_7c3e]=7c3ebebfadad42f6bc0efba47c0313c8 [hs_2a04]=2a041c6bc4d4473b94d9af2e7b01b0d4
  [hs_db33]=db33fbc959784e9e84a610bef5d6cbcf [hs_4e4f]=4e4f8c023bfd4619bda98de98a13960c
  [hs_f0e5]=f0e50b9eccf64603b1f94669d5e2abdd [cr_3778]=3778a9b9664543b3952a247f03853ea8
  [cr_d7f1]=d7f19b00a53b4689a7d8fc830a44d72c [ob_3a46]=3a4668d5ecd34c1797b3cc689da87344
  [sk_72db]=72dbc65f27d449d19fb1c3cf95857ccc
  [tr_3db4]=3db412498aec432da8687afe37cc32bb [tr_ec6a]=ec6a65e8a9c9440d94927a6c15ef4bf5
  [tr_c3c7]=c3c76aade9ec42b9a452034a825d623f [tr_bd52]=bd523d5b8ec243a0989ba18f69ebbf70
  [tr_3d36]=3d36b51cd5264ed0b59a291069ea9920 [tr_fabc]=fabc5ef137854b369152062b59444159
)
for n in "${!UID_OF[@]}"; do
  [ -s $S/$n/model.glb ] || ./sketchfab.sh download "${UID_OF[$n]}" $S/$n
done
[ -s $S/tex_forest_leaves_02/Diffuse.jpg ] || {
  mkdir -p $S/tex_forest_leaves_02
  curl -s -A polyorama-cemetery/1.0 https://api.polyhaven.com/files/forest_leaves_02 |
    python3 -I -c 'import sys,json;d=json.load(sys.stdin);[print(m,d[m]["2k"]["jpg"]["url"]) for m in ("Diffuse","nor_gl","Rough","Displacement")]' |
    while read -r m u; do curl -s -A polyorama-cemetery/1.0 -o $S/tex_forest_leaves_02/$m.jpg "$u"; done
}

P() { n=$1; o=$2; shift 2; ./blender.sh --python render_prop.py -- --model $S/$n/model.glb --out $R/$o "$@" 2>&1 | grep -E "PROP_RENDER|Error|Traceback" -A3; }
# Headstones / crosses / obelisk: ~960 px renders, exported at ~300 px. The Drumgoon Hill scans
# carry only an AO map, so --stone gives them a grey weathered albedo. --yaw is the model's front
# plus 20 deg, so the left edge (moon side) shows.
HS="--px 960 --samples 48 --stone 0.45"
P hs_ae0f hs_ae0f $HS --yaw 20
P hs_4d1d hs_4d1d $HS --yaw 290
P hs_7c3e hs_7c3e $HS --yaw 20 --keep-largest
P hs_2a04 hs_2a04 $HS --yaw 20 --keep-largest
P hs_4e4f hs_4e4f $HS --yaw 20 --keep-largest
P hs_f0e5 hs_f0e5 $HS --yaw 20 --keep-largest
P hs_db33 hs_db33 $HS --yaw 20
P cr_3778 cr_3778 --px 960 --samples 48 --yaw 20
for o in Object_4 Object_6; do P cr_d7f1 cr_d7f1_$o --objects $o --px 960 --samples 48 --yaw 290; done
P ob_3a46 ob_3a46 --px 960 --samples 48 --yaw 270 --zcut 0.15

# Dead trees: 2048 px, no denoiser (it smears twigs), exported at 1000 px.
T="--px 2048 --samples 96 --denoise 0"
P tr_3db4 tr_3db4 $T --yaw 20
P tr_ec6a tr_ec6a $T --yaw 110
P tr_c3c7 tr_c3c7 $T --yaw 20
P tr_bd52 tr_bd52 $T --yaw 200
P tr_3d36 tr_3d36 $T --yaw 290
P tr_fabc tr_fabc $T --yaw 200

# Skeleton: walk = the model's own mocap action (one cycle = frames 0..32), rise = rig posed here.
K="--model $S/sk_72db/model.glb --bone-material --samples 32"
./blender.sh --python render_skeleton.py -- $K --out $R/skel_walk --mode walk --frames 8 --walk-range 0:32 --px 1000 2>&1 | grep -E "SKEL_RENDER|Error|Trace" -A3
./blender.sh --python render_skeleton.py -- $K --out $R/skel_rise --mode rise --frames 16 --px 1300 2>&1 | grep -E "SKEL_RENDER|Error|Trace" -A3

# Ground strip
./blender.sh --python render_ground.py -- --tex $S/tex_forest_leaves_02 --out $R/ground 2>&1 | grep -E "GROUND|Error|Traceback" -A3
