#!/usr/bin/env bash
# Plan 0.4: test clips for the video spike, made from one source clip.
#
# Every derived clip is SDR (HDR10 sources are tone-mapped: the projector is an SDR panel),
# silent (no audio track, so ExoPlayer runs on its own clock and speed changes don't touch
# audio), constant 30 fps, one keyframe per second (cheap seeks), and has a 9-bit frame
# counter burned into the top strip: 9 boxes, box k lit when bit k of the frame index is set
# (bit 0 on the right). A photo of two walls then gives the frame offset between them.
#
# Usage: source /mnt/nvme0n1p6/hy300/env.sh; android/probe/video_clips.sh SOURCE.mp4
# Output: $HY300_BUILD_ROOT/video/{hevc10-1080-src,avc-1080,avc-720,hevc-720}.mp4 + clips.txt
set -eu
SRC=${1:?usage: $0 SOURCE.mp4}
OUT=${HY300_BUILD_ROOT:?source /mnt/nvme0n1p6/hy300/env.sh first}/video
mkdir -p "$OUT"

# Tone map only when the source is PQ/HLG.
trc=$(ffprobe -v error -select_streams v:0 -show_entries stream=color_transfer -of csv=p=0 "$SRC")
case $trc in
  smpte2084|arib-std-b67)
    TONE="zscale=t=linear:npl=100,format=gbrpf32le,zscale=p=bt709,tonemap=tonemap=hable:desat=0,zscale=t=bt709:m=bt709:r=tv,format=yuv420p," ;;
  *) TONE="format=yuv420p," ;;
esac

# Frame counter boxes for a W-wide frame: strip at the top, 9 cells of W/12.
counter() {
  local w=$1 h=$2 cell bh k f
  cell=$((w / 12)); bh=$((h / 14))
  f="drawbox=x=0:y=0:w=iw:h=$((bh + 8)):color=black:t=fill"
  for k in 0 1 2 3 4 5 6 7 8; do
    f="$f,drawbox=x=$(( (10 - k) * cell )):y=4:w=$((cell - 8)):h=$bh:color=white:t=fill:enable='eq(mod(floor(n/$((1 << k))),2),1)'"
  done
  echo "$f"
}

enc() { # name w h codec-args...
  local name=$1 w=$2 h=$3; shift 3
  echo "== $name"
  nice ffmpeg -hide_banner -loglevel error -y -i "$SRC" -an -map_metadata -1 \
    -vf "${TONE}scale=$w:$h:flags=lanczos,fps=30,$(counter "$w" "$h")" \
    -color_primaries bt709 -color_trc bt709 -colorspace bt709 -color_range tv \
    -g 30 -keyint_min 30 "$@" -movflags +faststart "$OUT/$name.mp4"
}

# The source as recorded (HEVC Main10 HDR10 on phones), minus audio: tests the decoder limits.
echo "== hevc10-1080-src"
ffmpeg -hide_banner -loglevel error -y -i "$SRC" -an -c:v copy -movflags +faststart "$OUT/hevc10-1080-src.mp4"

enc avc-1080 1920 1080 -c:v libx264 -preset medium -crf 20 -profile:v high -level 4.1 -pix_fmt yuv420p
enc avc-720 1280 720 -c:v libx264 -preset medium -crf 20 -profile:v high -level 4.0 -pix_fmt yuv420p
enc hevc-720 1280 720 -c:v libx265 -preset medium -crf 22 -pix_fmt yuv420p -x265-params log-level=error:keyint=30:min-keyint=30

: > "$OUT/clips.txt"
for f in "$OUT"/*.mp4; do
  info=$(ffprobe -v error -select_streams v:0 -count_packets \
    -show_entries stream=codec_name,profile,width,height,pix_fmt,nb_read_packets,r_frame_rate:format=bit_rate,size \
    -of compact=p=0:nk=0 "$f" | paste -sd'|')
  echo "${f##*/}|$info" | tee -a "$OUT/clips.txt"
done
