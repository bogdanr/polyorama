#!/bin/sh
# Host tests of the Kinect native code. Build output goes to $TMPDIR (DATA partition on the dev host).
#   run.sh                    body pipeline (kbody.c), projector calibration capture (kcal.c) and
#                             microphone front end (kaudio.c) unit tests
#   run.sh replay <file> [--quiet]   replay a krec.sh recording through the body pipeline
#   run.sh ball <file.kdr>    ball-sized things per frame of a raw depth recording (kball.c)
#   run.sh audio              only the kaudio tests (synthetic room, onsets from truth and from aubio)
#   run.sh audio-replay <file.kar> [--quiet]   replay a kaudrec.sh mic recording through kaudio + aubio
set -e
here=$(cd "$(dirname "$0")" && pwd)
cpp=$here/../../main/cpp
cflags="-std=c11 -D_GNU_SOURCE -O2 -Wall -Wextra -Wno-unused-parameter"
if [ "$1" = replay ]; then
    shift
    out=${TMPDIR:-/tmp}/kreplay
    cc $cflags -o "$out" "$here/kreplay.c" "$cpp/kbody.c" -lm -lz
    exec "$out" "$@"
fi
if [ "$1" = ball ]; then
    out=${TMPDIR:-/tmp}/kballreplay
    cc $cflags -o "$out" "$here/kballreplay.c" "$cpp/kball.c" "$cpp/kbody.c" -lm -lz
    exec "$out" "$2"
fi
audio() {
    # Onsets as on the unit: aubio through :audiofeatures' afx.c (test-only link; the modules stay independent).
    afx=$here/../../../../audiofeatures/src/main/cpp
    aub=$here/../../../../third_party/aubio/src
    out=${TMPDIR:-/tmp}/kaudio_test
    srcs=$(find "$aub" -name '*.c' ! -path '*/synth/sampler.c' | sort)
    cc -std=gnu11 -O2 -w -DWITH_AFX $(cat "$afx/aubio_defs.txt") -I"$cpp" -I"$afx" -I"$aub" -o "$out" \
        "$here/kaudio_test.c" "$cpp/kaudio.c" "$afx/afx.c" $srcs -lm
    "$out"
}
if [ "$1" = audio ]; then audio; exit; fi
if [ "$1" = audio-replay ]; then
    shift
    afx=$here/../../../../audiofeatures/src/main/cpp
    aub=$here/../../../../third_party/aubio/src
    out=${TMPDIR:-/tmp}/kaudreplay
    srcs=$(find "$aub" -name '*.c' ! -path '*/synth/sampler.c' | sort)
    # KA_CFLAGS: tuning experiments, e.g. KA_CFLAGS="-DVAD_OVER=6.0f" (kaudio.c #ifndef constants)
    cc -std=gnu11 -O2 -w $KA_CFLAGS $(cat "$afx/aubio_defs.txt") -I"$cpp" -I"$afx" -I"$aub" -o "$out" \
        "$here/kaudreplay.c" "$cpp/kaudio.c" "$afx/afx.c" $srcs -lm
    exec "$out" "$@"
fi
out=${TMPDIR:-/tmp}/kbody_test
cc $cflags -o "$out" "$here/kbody_test.c" "$cpp/kbody.c" -lm
"$out"
kc=${TMPDIR:-/tmp}/kcal_test
cc $cflags -pthread -o "$kc" "$here/kcal_test.c" "$cpp/kcal.c" -lm
"$kc"
audio
