#!/bin/sh
# Snow Globe (plan snow-globe v1, SG7): build the sleigh sprite sheet end to end.
#   sleigh_build.sh [PAINT_MATTE.png]
# 1. the guide (sleigh + 3D Santa, cropped, 4x), 2. the painted sleigh fitted onto it (sleigh_compose register),
# 3. the galloping team with reins carrying on from the painted ones, 4. composed, 5. packed (sprite_sheet.py).
# The painting is made once from the guide: imagegen.py gen ... --ref guide-green.png (prompts/sleigh-santa.txt),
# then matte.py; its default is the one chosen on 2026-12-07 (paint2).
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
SG=/mnt/nvme0n1p6/hy300/snowglobe
R=$SG/renders
B=/mnt/nvme0n1p6/hy300/toolchain/blender/blender
PY=/mnt/nvme0n1p6/hy300/toolchain/sgvenv/bin/python
PAINT=${1:-$R/sleigh-guide/paint2-matte.png}
SAMPLES=${SAMPLES:-64}
cd "$HERE"
$B -b --python sleigh_render.py -- --out $R/sleigh-guide --pass sleigh --px 1024 --samples 32 --zoom 4 2>&1 | grep -E "^DONE|Traceback|Error"
$PY -I sleigh_compose.py register $R/sleigh-guide "$PAINT" | tee $R/sleigh-guide/register.log
REINS=$(sed -n 's/^--rein-from //p' $R/sleigh-guide/register.log)
rm -rf $R/sleigh-team
$B -b --python sleigh_render.py -- --out $R/sleigh-team --pass team --px 1024 --samples $SAMPLES --frames 10 --rein-from "$REINS" 2>&1 | grep -E "^DONE|Traceback|Error"
rm -rf $R/sleigh
$PY -I sleigh_compose.py compose $R/sleigh-guide $R/sleigh-team $R/sleigh
AX=$($PY -c "import json; print(round(json.load(open('$R/sleigh/meta.json'))['sleigh_x'], 4))")
$PY -I sprite_sheet.py $R/sleigh sleigh --cols 2 --fps 24 --ax "$AX" --ay 0.6
