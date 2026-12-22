#!/bin/sh
# Host test of the synth engine (pse.c + vendored AMY), offline. Output goes to $TMPDIR.
#   run.sh          correctness test
#   run.sh bench    polyphony benchmark (host CPU; bench.sh runs it on a unit)
#   run.sh light-bench  silent callback costs with visual observation off/on
#   run.sh journey  the journey observer leaves the audio bit-identical
#   run.sh vms [cost]  VMS-1 voice recipes (vms_recipes.h): parse, sound, parameters, effects, cost
#   run.sh taps     VMS-1 taps (pse_taps_*): passive, whole blocks, the right sound at each stage
#   run.sh sampler [cost]  the sampler: samples in memory (load, swap, free under sound), pad recipes, cost of 16 pads
#   run.sh roomfx [bench]  the room receiver effect: channels, crossover, spread, limiter, what passes untouched
#   run.sh room [bench]    the live output (pse_room.c) without a card: placing, the feed, the volume, the limiter
set -e
here=$(cd "$(dirname "$0")" && pwd)
if [ "${1:-}" = roomfx ]; then
    # The room receiver effect (src/main/cpp/roomfx), with the plan core's ReceiverPlanTest also holds.
    shift
    out=${TMPDIR:-/tmp}/roomfx_test
    ${CC:-cc} -std=gnu11 -O2 -Wall -Wextra -Wno-unused-parameter -I"$here/../../main/cpp/roomfx" -o "$out" "$here/roomfx_test.c" -lm -lpthread
    exec "$out" "$here/../../../../core/src/test/resources/roomfx_plan.hex" "$@"
fi
amy=$here/../../../../third_party/amy/src
cpp=$here/../../main/cpp
out=${TMPDIR:-/tmp}/pse_test
test_source="$here/pse_test.c"
if [ "${1:-}" = journey ]; then test_source="$here/journey_tap_test.c";out=${TMPDIR:-/tmp}/pse_journey_test;shift;fi
if [ "${1:-}" = vms ]; then test_source="$here/vms_recipe_test.c";out=${TMPDIR:-/tmp}/pse_vms_test;shift;fi
if [ "${1:-}" = sampler ]; then test_source="$here/sampler_test.c";out=${TMPDIR:-/tmp}/pse_sampler_test;shift;fi
if [ "${1:-}" = taps ]; then test_source="$here/vms_tap_test.c";out=${TMPDIR:-/tmp}/pse_vms_tap_test;shift;fi
extra=""
if [ "${1:-}" = room ]; then
    shift; test_source="$here/room_test.c"; out=${TMPDIR:-/tmp}/pse_room_test; extra="$cpp/pse_room.c"
    set -- "$here/../../../../core/src/test/resources/roomfx_plan.hex" "$@"
fi
srcs=""
for f in algorithms amy api custom cv_trigger note_output delay envelope examples filters \
         instrument interp_partials log2_exp2 midi_mappings oscillators parse patches pcm \
         sequencer transfer amy_midi; do srcs="$srcs $amy/$f.c"; done
${CC:-cc} -std=gnu11 -O2 -DAMY_SAMPLE_RATE=48000 -DBLOCK_SIZE_BITS=7 -DAMY_NO_MINIAUDIO \
    -Wno-everything -w -I"$amy" -I"$cpp" -o "$out" \
    "$test_source" "$cpp/pse.c" "$cpp/pse_platform.c" $extra $srcs -lm -lpthread
exec "$out" "$@"
