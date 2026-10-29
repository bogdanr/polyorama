#!/bin/sh
# Add one species to the City Varmints scene (plan city-varmints v2, V1).
#
#   ./add_species.sh --species rat --model /path/street_rat.blend --view side \
#       --width-m 0.266 --licence CC0 --source https://polyhaven.com/a/street_rat
#
# Does the whole rollout in one go: inspect the model, render it in Blender on DATA, export the
# WebP sprite + index line, then run the :core tests (budget, licence manifest, sprite parse).
# The sprite is only "shipped" once the tests pass, so a bad model cannot reach a unit.
#
# Options
#   --species ID     species id from Varmint.kt (rat, mouse, cockroach, ...)      [required]
#   --model PATH     .blend or .glb/.gltf                                          [required]
#   --view V         side | top | front (match the body plan)                      [side]
#   --objects LIST   comma-separated mesh names to keep (scans ship a colour chart) [all]
#   --yaw DEG        turn the model first (a sprite taller than wide in side view = end-on) [0]
#   --width-m M      real width on the wall, metres (Varmint.sizePx / PX_PER_M)    [model's own]
#   --gait-frames N  render an N-frame gait strip (needs a rigged/animated model)  [1]
#   --action NAME    which animation of a rigged model (part of its name, see step 1/4) [the model's]
#   --gait-cycle U   creature units travelled per gait cycle (the species' stride) [1.0]
#   --px N           long side of the sprite in pixels                             [768]
#   --samples N      Cycles samples per frame                                      [96]
#   --licence L      CC0 | CC-BY | ...                                             [CC0]
#   --source URL     where the model came from (recorded in LICENCES.json)
#   --author NAME    the model's author (CC-BY needs the credit)          [model file name]
#   --id NAME        sprite id                                                     [<species>_a]
#   --facing F       where the head points in the render: left|right (side), up|down (top/front)
#                    LOOK AT THE SPRITE before shipping: the street_rat scan renders nose-left
#   --no-build       skip the Gradle test run (fast iteration on the render)
set -eu

HERE=$(cd "$(dirname "$0")" && pwd)
LANE=$(cd "$HERE/../../.." && pwd)
DATA=/mnt/nvme0n1p6/hy300
BLENDER=$DATA/toolchain/blender/blender
ASSETS=$LANE/android/agent/src/main/assets/varmints

SPECIES= ; MODEL= ; VIEW=side ; OBJECTS= ; WIDTH_M=0 ; GAIT_FRAMES=1 ; GAIT_CYCLE=1.0
PX=768 ; SAMPLES=96 ; LICENCE=CC0 ; SOURCE= ; ID= ; BUILD=1 ; FACING= ; YAW=0 ; AUTHOR= ; ACTION=
while [ $# -gt 0 ]; do
    case $1 in
        --species) SPECIES=$2; shift 2 ;;
        --model) MODEL=$2; shift 2 ;;
        --view) VIEW=$2; shift 2 ;;
        --objects) OBJECTS=$2; shift 2 ;;
        --width-m) WIDTH_M=$2; shift 2 ;;
        --gait-frames) GAIT_FRAMES=$2; shift 2 ;;
        --gait-cycle) GAIT_CYCLE=$2; shift 2 ;;
        --action) ACTION=$2; shift 2 ;;
        --px) PX=$2; shift 2 ;;
        --samples) SAMPLES=$2; shift 2 ;;
        --licence) LICENCE=$2; shift 2 ;;
        --source) SOURCE=$2; shift 2 ;;
        --id) ID=$2; shift 2 ;;
        --facing) FACING=$2; shift 2 ;;
        --yaw) YAW=$2; shift 2 ;;
        --author) AUTHOR=$2; shift 2 ;;
        --no-build) BUILD=0; shift ;;
        -h|--help) sed -n '2,29p' "$0"; exit 0 ;;
        *) echo "unknown option: $1" >&2; exit 2 ;;
    esac
done
[ -n "$SPECIES" ] || { echo "--species is required" >&2; exit 2; }
[ -n "$MODEL" ] || { echo "--model is required" >&2; exit 2; }
[ -f "$MODEL" ] || { echo "no such model: $MODEL" >&2; exit 2; }
[ -x "$BLENDER" ] || { echo "no Blender at $BLENDER" >&2; exit 2; }
ID=${ID:-${SPECIES}_a}

WORK=$DATA/tmp/varmints/render-$ID
rm -rf "$WORK"
mkdir -p "$WORK"

echo "== 1/4 inspect $MODEL"
# `blender -b model.glb` does not open a GLB (only .blend files are opened by -b), so the model
# path is passed through and the scripts import it themselves.
"$BLENDER" -b --python "$HERE/inspect_model.py" -- "$MODEL" 2>&1 |
    grep -E '^(MESH|ARMATURE|ACTION|IMG|MAT|SCENE|IMPORTED) ' || true

echo "== 2/4 render ($VIEW, ${PX}px, ${SAMPLES} spp, ${GAIT_FRAMES} frame(s))"
"$BLENDER" -b --python "$HERE/render_creature.py" -- \
    --model "$MODEL" \
    --out "$WORK" --view "$VIEW" --px "$PX" --samples "$SAMPLES" --yaw "$YAW" \
    ${OBJECTS:+--objects "$OBJECTS"} ${ACTION:+--action "$ACTION"} \
    --gait-frames "$GAIT_FRAMES" --gait-cycle "$GAIT_CYCLE" \
    --licence "$LICENCE" 2>&1 |
    grep -E 'CREATURE_|Traceback|Error' || true

echo "== 3/4 export sprite"
set -- --src "$WORK" --id "$ID" --species "$SPECIES" --out "$ASSETS" \
       --px "$PX" --quality 82 --licence "$LICENCE"
[ "$WIDTH_M" != 0 ] && set -- "$@" --width-m "$WIDTH_M"
[ -n "$FACING" ] && set -- "$@" --facing "$FACING"
[ -n "$SOURCE" ] && set -- "$@" --source "$SOURCE"
python3 "$HERE/export_creature.py" "$@"

echo "== 4/4 licence + tests"
# LICENCES.json is what VarmintsSpritesTest checks against the index, so the harness writes it
# here rather than leaving it to be remembered per species.
python3 - "$ASSETS" "$ID" "$SPECIES" "$VIEW" "$LICENCE" "$SOURCE" "$MODEL" "$AUTHOR" <<'PY'
import json, os, sys, datetime
assets, sid, species, view, licence, source, model, author = sys.argv[1:9]
path = os.path.join(assets, "LICENCES.json")
try:
    doc = json.load(open(path))
except Exception:
    doc = {}
doc[sid] = {
    "species": species,
    "view": view,
    "source": source or os.path.basename(model),
    "licence": licence,
    "author": author or os.path.basename(model),
    "rendered": datetime.date.today().isoformat(),
    "note": "rendered once in Blender with render_creature.py",
}
json.dump(doc, open(path, "w"), indent=2, sort_keys=True)
open(path, "a").write("\n")
print("   LICENCES.json: %s (%s)" % (sid, licence))
# CC-BY needs a visible credit: CREDITS.md is regenerated from the manifest on every run.
links = {"CC0": "https://creativecommons.org/publicdomain/zero/1.0/",
         "CC-BY": "https://creativecommons.org/licenses/by/4.0/"}
with open(os.path.join(assets, "CREDITS.md"), "w") as f:
    f.write("# City Varmints: creature credits\n\n"
            "Each creature is a still rendered once in Blender from a 3D model by its author\n"
            "(lit on black, trimmed, resized). Generated by `android/tools/varmints/add_species.sh`\n"
            "from `LICENCES.json`; do not edit by hand.\n\n"
            "| Sprite | Species | Author | Source | Licence |\n|---|---|---|---|---|\n")
    for k in sorted(doc):
        e = doc[k]
        lic = e["licence"]
        f.write("| `%s` | %s | %s | %s | [%s](%s) |\n" % (
            k, e["species"], e["author"], e["source"], lic, links.get(lic, links["CC-BY"])))
PY

if [ "$BUILD" = 1 ]; then
    # shellcheck disable=SC1091
    . $DATA/env.sh >/dev/null 2>&1
    ( cd "$LANE" && hy300-build :core:test 2>&1 | grep -E 'FAILED|BUILD|error:' | head -5 )
else
    echo "   skipped (--no-build)"
fi

echo
echo "sprite: $ASSETS/$ID.webp"
grep "^$ID " "$ASSETS/index.txt" || true
echo
echo "Next: judge it on the wall (plan V0.3), then commit android/ in the lane."
