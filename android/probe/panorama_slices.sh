#!/usr/bin/env bash
# Plan v3 5.1 / lanes H2: a neutral test panorama for N walls, cut into one file per wall.
#
# No source footage: the panorama is synthetic, made to show sync and alignment errors.
#  - background: a horizontal colour gradient across all walls whose hue turns once per loop
#    (so the loop seam is invisible);
#  - grid: vertical lines every 160 px (8 per wall, aligned with the wall edges) and horizontal
#    lines every 120 px, continuous across walls;
#  - a white bar sweeping the whole panorama twice per loop, 2*N*1280/DUR px/s: when two walls
#    are one frame apart the bar jumps by that many pixels / 30 at the seam;
#  - per wall: the 9-bit frame counter in the top strip (same layout as video_clips.sh: box k
#    lit when bit k of the frame index is set, bit 0 on the right), a green marker on the left
#    edge and a magenta one on the right edge (a correct order shows magenta|green at every
#    seam), and K small squares bottom-left for wall K.
# Every slice: AVC High 1280x720, 30 fps CFR, SDR BT.709, no audio, GOP 30 fixed (no scene-cut
# keyframes), identical frame count. DUR * 30 must stay ≤ 512 so the counter doesn't wrap.
#
# Usage: source /mnt/nvme0n1p6/hy300/env.sh; android/probe/panorama_slices.sh [N=3] [DUR=16]
# Output: $HY300_BUILD_ROOT/video/pano<N>-w<K>.mp4 (K = 1..N, left to right) + pano<N>.txt
# Play:   HY300_SET="p1 p2 p3" android/probe/video_spike.sh sync 10 'pano3-w{k}.mp4'
set -eu
N=${1:-3}
DUR=${2:-16}
OUT=${HY300_BUILD_ROOT:?source /mnt/nvme0n1p6/hy300/env.sh first}/video
FPS=30
W=1280 H=720
PW=$((N * W))
FRAMES=$((DUR * FPS))
[ "$N" -ge 1 ] && [ "$N" -le 8 ] || { echo "N must be 1..8" >&2; exit 1; }
[ "$FRAMES" -le 512 ] || { echo "DUR*30 must be <= 512 (9-bit frame counter)" >&2; exit 1; }
mkdir -p "$OUT"

counter() { # 9 boxes in a black top strip, as in video_clips.sh
  local cell=$((W / 12)) bh=$((H / 14)) k f
  f="drawbox=x=0:y=0:w=iw:h=$((bh + 8)):color=black:t=fill"
  for k in 0 1 2 3 4 5 6 7 8; do
    f="$f,drawbox=x=$(( (10 - k) * cell )):y=4:w=$((cell - 8)):h=$bh:color=white:t=fill:enable='eq(mod(floor(n/$((1 << k))),2),1)'"
  done
  echo "$f"
}

wall() { # K (1-based): edge markers + K squares bottom-left
  local k=$1 i f
  f="drawbox=x=0:y=0:w=8:h=ih:color=0x00ff00:t=fill,drawbox=x=iw-8:y=0:w=8:h=ih:color=0xff00ff:t=fill"
  for ((i = 0; i < k; i++)); do
    f="$f,drawbox=x=$((24 + i * 40)):y=$((H - 56)):w=28:h=28:color=white:t=fill"
  done
  echo "$f"
}

# Panorama: gradient, hue turning once per loop, grid, sweeping bar.
g="gradients=s=${PW}x${H}:r=$FPS:d=$DUR:c0=0x1d3557:c1=0x2a9d8f:c2=0xe9c46a:c3=0xe76f51:nb_colors=4:x0=0:y0=$((H / 2)):x1=$PW:y1=$((H / 2)):speed=0.000001"
g="$g,format=yuv420p,hue=H='2*PI*t/$DUR'"
g="$g,drawgrid=w=160:h=120:t=2:color=white@0.35[bg]"
# The bar is an overlay: drawbox evaluates x only once (the bar stood still), overlay per frame.
g="$g;color=c=white:s=24x$H:r=$FPS:d=$DUR[bar]"
g="$g;[bg][bar]overlay=x='mod(t*$((2 * PW))/$DUR,$PW)-12':y=0:eval=frame"
graph="$g,split=$N"
for ((k = 1; k <= N; k++)); do graph="$graph[s$k]"; done
for ((k = 1; k <= N; k++)); do
  graph="$graph;[s$k]crop=$W:$H:$(((k - 1) * W)):0,$(wall "$k"),$(counter)[o$k]"
done

outs=()
for ((k = 1; k <= N; k++)); do
  outs+=(-map "[o$k]" -frames:v "$FRAMES" -an -map_metadata -1
    -c:v libx264 -preset medium -crf 20 -profile:v high -level 4.0 -pix_fmt yuv420p
    -g $FPS -keyint_min $FPS -sc_threshold 0
    -color_primaries bt709 -color_trc bt709 -colorspace bt709 -color_range tv
    -movflags +faststart "$OUT/pano$N-w$k.mp4")
done
echo "== pano$N: $N x ${W}x$H, $DUR s, $FRAMES frames"
nice ffmpeg -hide_banner -loglevel error -y -filter_complex "$graph" "${outs[@]}"

# Check: identical frame count and keyframe positions on every slice.
: > "$OUT/pano$N.txt"
ref=""
for ((k = 1; k <= N; k++)); do
  f=$OUT/pano$N-w$k.mp4
  frames=$(ffprobe -v error -select_streams v:0 -count_packets -show_entries stream=nb_read_packets -of csv=p=0 "$f")
  keys=$(ffprobe -v error -select_streams v:0 -show_entries packet=flags -of csv=p=0 "$f" | grep -n K | cut -d: -f1 | paste -sd,)
  line="pano$N-w$k.mp4 frames=$frames keyframes_at=$keys size=$(stat -c %s "$f") period_us=$((DUR * 1000000))"
  echo "$line" | tee -a "$OUT/pano$N.txt"
  [ "$frames" = "$FRAMES" ] || { echo "ERROR: $f has $frames frames, expected $FRAMES" >&2; exit 1; }
  [ -z "$ref" ] && ref=$keys
  [ "$keys" = "$ref" ] || { echo "ERROR: $f keyframes differ from wall 1" >&2; exit 1; }
done
