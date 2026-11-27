#!/bin/sh
# Preview of a painted world (plan time-machine v1): the layers dumped by the host test
# (`hy300-build -q :core:test --tests '*WorldDump*' -Ptm.dump=$D/world`) through world.glsl.
#   world.sh [era] [out.png] [extra preview.py options…]
# The sky and haze values below mirror core/timemachine/art/<World>.kt (the wall sends its own).
D=/mnt/nvme0n1p6/hy300/tmp/time-machine
era=${1:-dinosaurs}; out=${2:-$D/world.png}; [ $# -ge 2 ] && shift 2 || shift $#
here=$(cd "$(dirname "$0")" && pwd)
exec "$here/preview.py" world -o "$out" --walls 3 --size 1280x720 \
  --tex "u_l0=$D/world/$era-w{wall}-l0.png" --tex "u_l1=$D/world/$era-w{wall}-l1.png" --tex "u_l2=$D/world/$era-w{wall}-l2.png" \
  --tex "u_l3=$D/world/$era-w{wall}-l3.png" --tex "u_l4=$D/world/$era-w{wall}-l4.png" \
  -u u_margin=0.14 -u u_alpha=1 -u u_bright=1 -u u_strip=3 \
  -u 'u_par[0]=0,1' -u 'u_par[1]=0,1' -u 'u_par[2]=0,1' -u 'u_par[3]=0,1' -u 'u_par[4]=0,1' \
  -u 'u_haze[0]=1.0,0.706,0.541,0.55' -u 'u_hazeY[0]=0.36,0.30' \
  -u 'u_haze[1]=1.0,0.706,0.541,0.50' -u 'u_hazeY[1]=0.30,0.22' \
  -u 'u_haze[2]=0.878,0.541,0.471,0.42' -u 'u_hazeY[2]=0.22,0.26' \
  -u 'u_haze[3]=0.541,0.353,0.502,0.30' -u 'u_hazeY[3]=0.07,0.30' \
  -u 'u_haze[4]=0.188,0.149,0.290,0.0' -u 'u_hazeY[4]=0.0,0.2' \
  -u u_skyTop=0.039,0.059,0.180 -u u_skyMid=0.231,0.165,0.388 -u u_skyLow=0.761,0.345,0.235 -u u_skyHor=1.0,0.761,0.451 \
  -u u_horizon=0.36 -u u_water=0.232,0.10 -u u_sun=1.68,0.50,0.23 -u u_sunCol=1.0,0.914,0.722 -u u_glowCol=1.0,0.604,0.290 -u u_cloud=0.910,0.518,0.416 -u u_stars=0.5 "$@"
