#!/bin/bash
# Agentul T (plan hacker v1, HK0): a plate graded for our projectors, and its numbers.
#
#   projector.sh check IMG...           the numbers only
#   projector.sh grade IN OUT [LIFT]    graded copy (LIFT: midtone gamma, default 1.9), then its numbers
#
# Owner 2026-12-12: "unele imagini sunt prea întunecate… fundal negru și mult negru, dar contrast bun". On a projector
# the black is grey and the room is rarely dark, so what sits between black and dark grey is lost. The grade keeps the
# background pure black and moves everything else up into what the wall shows:
#   - black point 5 % (BLACK=9 for a bright plate with haze): the near-black haze becomes black;
#   - white point at the image's own 99.7th percentile: its brightest lights reach white;
#   - midtone gamma LIFT: the subject's shadows and midtones come up where the eye still sees them;
#   - saturation +15 %: colour survives the projector's washed-out primaries.
# The numbers (luma, on a 640x360 copy): black = below 4 %, lost = 4-22 % (seen on a monitor, gone on the wall),
# visible = above 22 %. Target for a plate: lost <= 15 % (the one that matters), the visible part's median >= 45 %,
# p98 >= 80 % (real highlights), black >= 30 % (the wall still disappears around the subject).
# Grading alone rarely gets a dim plate there: ask the image model for a large, brightly lit subject on a pure black void.
set -euo pipefail

stats() {
  magick "$1" -resize 640x360 -colorspace gray -depth 8 -define histogram:unique-colors=false -format %c histogram:info:- |
  awk -v f="$(basename "$1")" '
    { gsub(/[(),:]/," "); n=$1; v=$2; h[v]+=n; tot+=n }
    END {
      for (i=0;i<256;i++) { if (i<10) b+=h[i]; else if (i<56) l+=h[i]; else { vis+=h[i] } }
      c=0; for (i=56;i<256;i++) { c+=h[i]; if (c>=vis/2) { med=i; break } }
      c=0; for (i=0;i<256;i++) { c+=h[i]; if (c>=0.98*tot) { p98=i; break } }
      ok = (b/tot>=0.3 && l/tot<=0.15 && med/255>=0.45 && p98/255>=0.8) ? "ok" : "too dark"
      printf "%-26s black %3.0f%%  lost %3.0f%%  visible %3.0f%%  median %3.0f%%  p98 %3.0f%%  %s\n", f, 100*b/tot, 100*l/tot, 100*vis/tot, 100*med/255, 100*p98/255, ok
    }'
}

case "${1:-}" in
  check) shift; for f in "$@"; do stats "$f"; done ;;
  grade)
    in=$2; out=$3; lift=${4:-1.9}
    white=$(magick "$in" -resize 640x360 -colorspace gray -format "%[fx:100*maxima]" info: >/dev/null; \
            magick "$in" -resize 640x360 -colorspace gray -depth 8 -format %c histogram:info:- |
            awk '{ gsub(/[(),:]/," "); h[$2]+=$1; t+=$1 } END { c=0; for (i=0;i<256;i++) { c+=h[i]; if (c>=0.997*t) { printf "%.1f", 100*i/255; exit } } }')
    magick "$in" -level "${BLACK:-5}%,${white}%,${lift}" -modulate 100,115 -quality 94 "$out"
    stats "$out" ;;
  *) sed -n 2,6p "$0"; exit 1 ;;
esac
