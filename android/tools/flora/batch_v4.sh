#!/usr/bin/env bash
# Renders and exports the Jungle v4 jungle elements (plan flora-jungle v4, P2).
#
# Jungle elements go through the night rig, the Forest by day's through the day rig (J12), at its real height (render_plant.py --rig night
# --height-m), then export_sprite.py into the library on DATA (J13: the walls download it from R2,
# tools/flora/publish.py; index.txt and CREDITS.md stay in git under tools/flora/library). Models are Sketchfab CC-BY downloads on
# DATA (models/sf/<uid8>/model.glb + LICENCE.txt, never in git); credits go to CREDITS.md.
#
#   tools/flora/batch_v4.sh [id-filter]      # e.g. `alocasia` renders only the alocasia lines
set -euo pipefail
DATA=/mnt/nvme0n1p6/hy300
source "$DATA/env.sh" >/dev/null
HERE=$(cd "$(dirname "$0")" && pwd)
ASSETS=$DATA/flora/library
LIBRARY=$HERE/library
mkdir -p "$ASSETS"
BLENDER=$DATA/toolchain/blender/blender
MODELS=$DATA/flora/models/sf
RENDERS=$DATA/flora/renders_v4
FILTER=${1:-}
mkdir -p "$RENDERS"

# id species tier uid8 height_m yaw px objects(comma list, - = all) [extra render args, comma list]
RECIPES=$(cat <<'EOF'
alocasia_a alocasia hero 568898ca 1.6 0 1024 -
alocasia_b alocasia hero 568898ca 1.6 120 1024 -
alocasia_c alocasia hero 568898ca 1.5 240 1024 -
banana_a banana hero 85695b82 2.6 0 1024 -
banana_b banana hero 85695b82 2.3 100 1024 -
schefflera_a schefflera hero b39f0e8d 3.4 0 1024 tree_Dwarf_Umbrella_pbul42_0
schefflera_b schefflera hero b39f0e8d 3.0 60 1024 tree_Dwarf_Umbrella_pbul42_0.001
schefflera_c schefflera hero b39f0e8d 3.6 200 1024 tree_Dwarf_Umbrella_pbul42_0.002
fern_male_a fern_male mid 5186272e 0.9 0 2048 -
fern_male_b fern_male mid 5186272e 0.8 140 2048 -
palm_a palm far d05c8ffb 14 0 1536 M_Palm_P2_1_Trunk_0,M_Palm_P2_1_Leaf_0
palm_b palm far d05c8ffb 6 30 1536 M_Palm_P2_7_Trunk_0,M_Palm_P2_7_Leaf_0
palm_c palm far d05c8ffb 8 0 1536 M_Palm_P2_6_Trunk_0,M_Palm_P2_6_Leaf_0
canopy_a canopy far 8d81758a 16 0 1536 -
canopy_b canopy far 8d81758a 15 170 1536 -
trunk_a trunk far e6fac27a 7 0 1536 -
trunk_b trunk far e6fac27a 7 180 1536 -
spruce_a spruce far dcc2eae5 28 0 2048 - --rig=day,--prune-below=0.3
spruce_b spruce far 522f917e 26 60 2048 - --rig=day,--prune-below=0.35
spruce_c spruce far 03dfd6ca 30 0 2048 - --rig=day,--prune-below=0.35
spruce_d spruce far 3f2674f6 32 120 2048 - --rig=day,--prune-below=0.4
spruce_e spruce far 972d7491 27 0 2048 - --rig=day,--prune-below=0.3
spruce_f spruce far e72d189f 24 200 2048 - --rig=day,--prune-below=0.3
fir_b fir far f58e8b6d 22 90 2048 Christmas+tree_2_LOD0_Bark_Mat_0,Christmas+tree_2_LOD0_Brunches_Mat_0 --rig=day,--prune-below=0.3
pine_a pine far d0937b76 22 0 2048 - --rig=day
birch_a birch far aa842dff 14 0 2048 - --rig=day
spruce_young_a spruce_young hero 522f917e 3.5 200 1536 - --rig=day
spruce_young_b spruce_young hero 03dfd6ca 4.5 90 1536 - --rig=day
boulder_a boulder hero 26d9808f 1.6 0 1536 Object_3 --rig=day
boulder_b boulder hero 26d9808f 1.4 150 1536 Object_3 --rig=day
stone_a stone hero 2a8274b2 0.8 0 1024 - --rig=day
stump_a stump hero d3fdff34 0.9 0 1024 defaultMaterial --rig=day
bracken_a bracken mid fde43188 1.0 0 1536 - --rig=day
bracken_b bracken mid fde43188 0.9 130 1536 - --rig=day
polypody_a polypody mid 1e673c2b 0.45 0 1024 - --rig=day
agaric_a agaric filler d6c3876f 0.22 0 512 - --rig=day
agaric_b agaric filler d6c3876f 0.18 90 512 - --rig=day
EOF
)

cd "$DATA/tmp"
while read -r id species tier uid h yaw px objs extra; do
    [ -z "$id" ] && continue
    [ -n "$FILTER" ] && [[ "$id" != *"$FILTER"* ]] && continue
    out=$RENDERS/$id
    # The Forest by day (J12) has its own renders: the night ones stay for the jungle's rig.
    [[ "$extra" == *--rig=day* ]] && out=$RENDERS/day/$id
    if [ ! -f "$out/beauty.png" ]; then
        args=(--model "$MODELS/$uid/model.glb" --out "$out" --rig night --height-m "$h" --yaw "$yaw"
              --px "$px" --samples 64 --exposure 0 --pitch 4 --threads 6 --licence CC-BY)
        # `+` stands for a space in an object name (the recipe is space separated).
        [ "$objs" != "-" ] && args+=(--objects "${objs//+/ }")
        # Extra render options, e.g. `--prune-below=0.5,--bark-tint=0.4` (mature trees).
        [ -n "$extra" ] && IFS=, read -ra more <<< "$extra" && args+=("${more[@]}")
        timeout 1800 "$BLENDER" -b --python "$HERE/render_plant.py" -- "${args[@]}" 2>&1 |
            grep -E "FLORA_|Error" || true
    fi
    [ -f "$out/beauty.png" ] || { echo "$id: no render" >&2; continue; }
    q=82
    python3 -I "$HERE/export_sprite.py" --src "$out" --id "$id" --species "$species" --tier "$tier" \
        --out "$ASSETS" --index-dir "$LIBRARY" --height "$px" --quality "$q" --licence CC-BY --source "sketchfab:$uid"
done <<< "$RECIPES"

# Credits for every CC-BY model the index uses (CC-BY requires attribution).
USED=$(awk 'NF {print $4}' <<< "$RECIPES" | sort -u | tr '\n' ' ')
python3 -I - "$LIBRARY" "$MODELS" $USED <<'PY'
import os, sys
assets, models, used = sys.argv[1], sys.argv[2], sys.argv[3:]
rows = []
for uid in used:
    p = os.path.join(models, uid, "LICENCE.txt")
    if os.path.exists(p):
        kv = dict(l.strip().split("=", 1) for l in open(p) if "=" in l)
        rows.append(f"- \"{kv['name'].replace('_', ' ')}\" by {kv['author']} "
                    f"(https://sketchfab.com/3d-models/{kv['uid']}), {kv["licence"]} 4.0. "
                    "Rendered as a still sprite.")
with open(os.path.join(assets, "CREDITS.md"), "w") as f:
    f.write("# Jungle plant credits\n\nEvery plant is a still rendered from a Sketchfab model (CC BY 4.0):\n\n")
    f.write("\n".join(rows) + "\n")
    f.write("\nThe surface textures are photo textures (CC0; tools/flora/prep_textures.py):\n\n"
            "- forest_floor.webp: \"Forest Leaves 02\" by Poly Haven (https://polyhaven.com/a/forest_leaves_02), CC0.\n"
            "- bark.webp, bark_h.webp: \"Bark Willow 02\" by Poly Haven (https://polyhaven.com/a/bark_willow_02), CC0.\n"
            "- moss.webp, moss_h.webp: \"Moss 003\" by ambientCG (https://ambientcg.com/view?id=Moss003), CC0.\n"
            "- litter.webp, litter_h.webp: \"Forrest Ground 03\" by Poly Haven (https://polyhaven.com/a/forrest_ground_03), CC0.\n")
PY
du -sh "$ASSETS"
