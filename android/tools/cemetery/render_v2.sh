#!/bin/bash
# Round 2 renders (unlit passes: albedo x AO + camera normals) into $DATA/tmp/cimitir-work/r2/.
# Models are downloaded by render_all.sh (round 1) plus the two Mixamo clips below.
# Serial: one Blender at a time. Then ./build_v2.sh.
set -u
HERE=$(cd "$(dirname "$0")" && pwd)
DATA=/mnt/nvme0n1p6/hy300
S=$DATA/tmp/cimitir-src
R=$DATA/tmp/cimitir-work/r2
cd "$HERE"
[ -s $S/an_su_eb10/model.glb ] || ./sketchfab.sh download eb10c53e0f044a968190ba7ea5d64700 $S/an_su_eb10   # Zombie Stand Up
[ -s $S/an_wk_9aa7/model.glb ] || ./sketchfab.sh download 9aa7d48ddacc4326b3450d9d624b6dfe $S/an_wk_9aa7   # Zombie Walk

P() { n=$1; o=$2; shift 2; rm -rf $R/$o; ./blender.sh --python render_prop.py -- --model $S/$n/model.glb --out $R/$o --passes "$@" 2>&1 | grep -E "PROP_RENDER|Error|Traceback" -A3; }
HS="--px 960 --samples 32 --stone 0.45"
P hs_ae0f hs_ae0f $HS --yaw 20
P hs_4d1d hs_4d1d $HS --yaw 290
P hs_7c3e hs_7c3e $HS --yaw 20 --keep-largest
P hs_2a04 hs_2a04 $HS --yaw 20 --keep-largest
P hs_4e4f hs_4e4f $HS --yaw 20 --keep-largest
P hs_f0e5 hs_f0e5 $HS --yaw 20 --keep-largest
P hs_db33 hs_db33 $HS --yaw 20
P cr_3778 cr_3778 --px 960 --samples 32 --yaw 20
for o in Object_4 Object_6; do P cr_d7f1 cr_d7f1_$o --objects $o --px 960 --samples 32 --yaw 290; done
P ob_3a46 ob_3a46 --px 960 --samples 32 --yaw 270 --zcut 0.15
T="--px 2048 --samples 40"
P tr_3db4 tr_3db4 $T --yaw 20
P tr_ec6a tr_ec6a $T --yaw 110
P tr_c3c7 tr_c3c7 $T --yaw 20
P tr_bd52 tr_bd52 $T --yaw 200
P tr_3d36 tr_3d36 $T --yaw 290
P tr_fabc tr_fabc $T --yaw 200 --zcut 0.5      # --zcut removes the scanned base slab

# Skeleton: both strips at 630 px standing height (exported x0.5 -> 315 px), one fixed camera each.
K="--skel $S/sk_72db/model.glb --stand-px 630 --samples 24"
rm -rf $R/skel_walk $R/skel_emerge
./blender.sh --python skelanim.py -- $K --clip $S/an_wk_9aa7/model.glb --out $R/skel_walk --mode walk --zombify --frames 20 2>&1 | grep -E "WALK|SKEL2|Error|Trace" -A3
# Climb out of the grave (round 3): ends on the walk's first pose, so dump that pose first.
./blender.sh --python skelanim.py -- $K --samples 4 --clip $S/an_wk_9aa7/model.glb --out $R/walk_pose --mode walk --zombify --frames 20 --only 0 --dump-pose $R/walk_pose0.json 2>&1 | grep -E "DUMPED|Error|Trace" -A3
./blender.sh --python skelanim.py -- $K --clip $S/an_cl_c954/model.glb --out $R/skel_emerge --mode climb --end-pose $R/walk_pose0.json --frames 72 2>&1 | grep -E "CLIMB|SKEL2|Error|Trace" -A3
