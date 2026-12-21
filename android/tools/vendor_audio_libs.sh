#!/usr/bin/env bash
# Re-vendors the audio/visual engines used by :synth, :musicviz and :audiofeatures into
# android/third_party/ at pinned upstream commits, trimmed to what the Android build needs.
# Local changes are marked "HY300 PATCH" in the sources and applied below, so an upgrade is:
# bump a pin, run this script, review the diff, rebuild, re-run the host and device benches.
#
#   AMY       MIT        https://github.com/shorepine/amy               (:synth)
#   projectM  LGPL-2.1   https://github.com/projectM-visualizer/projectm (:musicviz)
#   aubio     GPL-3.0    https://github.com/aubio/aubio                 (:audiofeatures)
#
# Clones go to $TMPDIR (DATA partition when env.sh is sourced), never to ~ or /tmp.
set -euo pipefail

AMY_PIN=c4433d4fff70739a8db0cafd63b4ba88f40e7ea6        # 1.2.200 (2026-10-14)
PROJECTM_PIN=4967dc003e5206d7df3ff447287f7609c47d2343   # v4.1.8
PROJECTM_EVAL_PIN=e8c311e86f4d8c082e96e02b6a33525034eee6d4
AUBIO_PIN=90bd27a23123fcc524c31787c9c8fc0ae4c79378      # 0.4.9

here=$(cd "$(dirname "$0")/.." && pwd)          # android/
tp=$here/third_party
work=${TMPDIR:?source /mnt/nvme0n1p6/hy300/env.sh first}/vendor-audio
mkdir -p "$work"

fetch() { # name url pin
  local d=$work/$1
  [ -d "$d/.git" ] || git clone -q --filter=blob:none "$2" "$d"
  git -C "$d" fetch -q origin
  git -C "$d" checkout -q "$3"
}

# --- AMY --------------------------------------------------------------------------------------
fetch amy https://github.com/shorepine/amy "$AMY_PIN"
rm -rf "$tp/amy"; mkdir -p "$tp/amy/src"
cp "$work/amy/LICENSE" "$tp/amy/"
for f in algorithms amy api custom cv_trigger note_output delay envelope examples filters \
         instrument interp_partials log2_exp2 midi_mappings oscillators parse patches pcm \
         sequencer transfer amy_midi; do
  cp "$work/amy/src/$f.c" "$tp/amy/src/"
done
for h in amy.h amy_midi.h amy_fixedpoint.h clipping_lookup_table.h delay.h examples.h \
         interp_partials.h log2_exp2_fxpt_lutable.h patches.h pcm_tiny.h saw_lutset_fxpt.h \
         sine_lutset_fxpt.h triangle_lutset_fxpt.h sequencer.h transfer.h usb.h; do
  cp "$work/amy/src/$h" "$tp/amy/src/"
done
# HY300 PATCH: the built-in tiny PCM set (808 kit etc.) without its optional wavetable block, so
# the file stays under the repo's 512 KB limit. We never build with AMY_WAVETABLE.
awk '
  /^#if defined\(AMY_WAVETABLE\)/ && !done { print; print "#error \"HY300 PATCH: the wavetable block of pcm_samples_tiny.h is not vendored\""; skip=1; done=1; next }
  skip && /^#endif/ { skip=0 }
  !skip { print }
' "$work/amy/src/pcm_samples_tiny.h" > "$tp/amy/src/pcm_samples_tiny.h"
# HY300 PATCH: let the host choose the sample rate (-DAMY_SAMPLE_RATE=48000, the projector's
# native rate) instead of the hard-wired 44100.
python3 - "$tp/amy/src/amy.h" <<'EOF'
import sys
p = sys.argv[1]; s = open(p).read()
old = "#ifdef AMY_DAISY\n#define AMY_SAMPLE_RATE 48000\n"
new = "#ifdef AMY_SAMPLE_RATE\n// HY300 PATCH: sample rate chosen by the host build.\n#elif defined AMY_DAISY\n#define AMY_SAMPLE_RATE 48000\n"
assert s.count(old) == 1, "AMY sample-rate block moved upstream; update this patch"
open(p, "w").write(s.replace(old, new))
EOF
# HY300 PATCH: all_notes_off() (the panic every game screen sends on close) dereferenced synth[i] for
# voice-mapped oscs that were never allocated -> SIGSEGV on the audio thread (p1 2026-10-29).
python3 - "$tp/amy/src/patches.c" <<'EOF'
import sys
p = sys.argv[1]; s = open(p).read()
old = "        if (AMY_IS_SET(osc_to_voice[i])) {\n            if(synth[i]->status == SYNTH_AUDIBLE) {"
new = ("        // HY300 PATCH: oscs are allocated lazily; a voice-mapped osc may have no synth yet (null deref, p1 2026-10-29).\n"
       "        if (AMY_IS_SET(osc_to_voice[i]) && synth[i] != NULL) {\n            if(synth[i]->status == SYNTH_AUDIBLE) {")
assert s.count(old) == 1, "AMY all_notes_off moved upstream; update this patch"
open(p, "w").write(s.replace(old, new))
EOF

# HY300 PATCH: pcm_load() links a new memory preset into the list last, when it is whole: the sampler loads
# samples from another thread than the renderer (pse_sample_load).
python3 - "$tp/amy/src/pcm.c" <<'EOF'
import sys
p = sys.argv[1]; s = open(p).read()
old = ("    new_preset_pointer->next = memorypcm_ll_start;\n"
       "    memorypcm_ll_start = new_preset_pointer;\n"
       "    new_preset_pointer->preset_number = preset_number;\n"
       "    memorypcm_preset_t *memory_preset = (memorypcm_preset_t *)(((uint8_t *)new_preset_pointer) + sizeof(memorypcm_ll_t));\n")
new = ("    // HY300 PATCH: the new preset joins the list only once it is whole (below), so a loader on another\n"
       "    // thread than the renderer never shows it a half-made entry.\n"
       "    new_preset_pointer->next = memorypcm_ll_start;\n"
       "    new_preset_pointer->preset_number = preset_number;\n"
       "    memorypcm_preset_t *memory_preset = (memorypcm_preset_t *)(((uint8_t *)new_preset_pointer) + sizeof(memorypcm_ll_t));\n")
assert s.count(old) == 1, "AMY pcm_load moved upstream; update this patch"
s = s.replace(old, new)
old = "    new_preset_pointer->preset = memory_preset;\n    return memory_preset->sample_ram;\n"
new = ("    new_preset_pointer->preset = memory_preset;\n"
       "    __atomic_store_n(&memorypcm_ll_start, new_preset_pointer, __ATOMIC_RELEASE);  // HY300 PATCH: linked last.\n"
       "    return memory_preset->sample_ram;\n")
assert s.count(old) == 1, "AMY pcm_load moved upstream; update this patch"
open(p, "w").write(s.replace(old, new))
EOF

# HY300 PATCH: read-only pre/post-filter observation for instrument light-flow visuals.
patch -d "$tp/amy" -p1 < "$here/tools/patches/amy-light-observer.patch"
# HY300 PATCH: opt-in pre-root-envelope and per-bus effect-stage PCM observation.
patch -d "$tp/amy" -p1 < "$here/tools/patches/amy-journey-observer.patch"

# --- projectM ---------------------------------------------------------------------------------
fetch projectm https://github.com/projectM-visualizer/projectm "$PROJECTM_PIN"
git -C "$work/projectm" submodule update -q --init
git -C "$work/projectm/vendor/projectm-eval" checkout -q "$PROJECTM_EVAL_PIN"
rm -rf "$tp/projectm"; mkdir -p "$tp/projectm"
( cd "$work/projectm" && git ls-files --recurse-submodules ) | grep -vE \
  '^(tests/|docs/|presets/tests/|src/sdl-test-ui/.+/|\.github/|background\.png|vendor/projectm-eval/(tests|benchmarks|docs)/|.*\.(png|icns|ico|jpg)$)' |
  while read -r f; do mkdir -p "$tp/projectm/$(dirname "$f")"; cp "$work/projectm/$f" "$tp/projectm/$f"; done
# The SDL UI and tests are switched off on Android; keep only their CMake stubs.
find "$tp/projectm/src/sdl-test-ui" -type f ! -name CMakeLists.txt -delete
# HY300 PATCH files (tools/patches/projectm-*.patch, -p1 from the projectM root), e.g. 0001:
# batched custom-shape draws + orphaned buffer uploads (5-10x less CPU on shape-heavy presets
# on Mali; upstream sends one tiny glBufferSubData + draw per shape instance). 0002: output target
# and size (projectm_hy300_set_output): presets render at a small window size and the final copy
# upscales (bilinear) into the real surface, no extra pass. 0004: the idle preset is black (no
# projectM logo before the chosen preset or on an empty playlist).
for p in "$here"/tools/patches/projectm-*.patch; do
  [ -e "$p" ] || continue
  patch -s -p1 -d "$tp/projectm" < "$p" || { echo "patch failed: $p (rebase it on the new pin)"; exit 1; }
done

# --- aubio ------------------------------------------------------------------------------------
fetch aubio https://github.com/aubio/aubio "$AUBIO_PIN"
rm -rf "$tp/aubio"; mkdir -p "$tp/aubio/src"
cp "$work/aubio/COPYING" "$work/aubio/AUTHORS" "$work/aubio/VERSION" "$tp/aubio/"
( cd "$work/aubio/src" && find . -name '*.[ch]' ! -path './io/*' ) |
  while read -r f; do mkdir -p "$tp/aubio/src/$(dirname "$f")"; cp "$work/aubio/src/$f" "$tp/aubio/src/$f"; done
# The I/O layer (files, CoreAudio, libav) is not used: audio comes from our own buffers.
mkdir -p "$tp/aubio/src/io"
for f in source.h sink.h ioutils.h; do cp "$work/aubio/src/io/$f" "$tp/aubio/src/io/"; done

echo "vendored into $tp:"; du -sh "$tp"/amy "$tp"/projectm "$tp"/aubio
find "$tp"/amy "$tp"/projectm "$tp"/aubio -type f -size +500k -printf 'TOO BIG (>500 KB): %p\n'
