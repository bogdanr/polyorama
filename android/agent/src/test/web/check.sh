#!/usr/bin/env bash
# Keep Chromium profiles, caches, screenshots and Python scratch off the RAM-backed root.
set -euo pipefail
source /mnt/nvme0n1p6/hy300/env.sh
export PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
export XDG_CACHE_HOME="$TMPDIR/web-workspaces/cache"
export XDG_CONFIG_HOME="$TMPDIR/web-workspaces/config"
exec python3 "$(dirname "$0")/run.py" "$@"
