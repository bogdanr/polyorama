#!/usr/bin/env bash
# The statistics server. ./run.sh test | dev | deploy   (README.md)
# dev and deploy need wrangler: $WRANGLER, or `npx wrangler`. On the dev host env.sh finds it on DATA.
set -euo pipefail
cd "$(dirname "$0")"
export WRANGLER_SEND_METRICS=false
data=/mnt/nvme0n1p6/hy300
if [ -z "${WRANGLER:-}" ] && [ -x $data/toolchain/wrangler/node_modules/.bin/wrangler ]; then
  WRANGLER=$data/toolchain/wrangler/node_modules/.bin/wrangler
  export HOME=$data/tmp/wrangler-home; mkdir -p "$HOME"
fi
w() { ${WRANGLER:-npx wrangler} "$@"; }
state=${TMPDIR:-/tmp}/polyorama-stats

case ${1:-} in
  test) node --test test/worker.test.mjs ;;
  dev)
    w d1 migrations apply polyorama-stats --local --persist-to "$state" </dev/null
    echo "dashboard: http://127.0.0.1:8787/admin   fill it: node test/simulate.mjs"
    w dev --port 8787 --persist-to "$state" ;;
  deploy)
    node --test test/worker.test.mjs >/dev/null || { echo "the tests fail: ./run.sh test"; exit 1; }
    if [ -z "${CLOUDFLARE_API_TOKEN:-}" ] && [ -r $data/ssh/stats.token ]; then
      CLOUDFLARE_API_TOKEN=$(tr -d '\r\n' < $data/ssh/stats.token); CLOUDFLARE_ACCOUNT_ID=$(tr -d '\r\n' < $data/ssh/r2.account)
      export CLOUDFLARE_API_TOKEN CLOUDFLARE_ACCOUNT_ID
    fi
    grep -q '"00000000-0000-0000-0000-000000000000"' wrangler.jsonc && { echo "put the database's id in wrangler.jsonc first (README.md)"; exit 1; }
    w d1 migrations apply polyorama-stats --remote </dev/null
    w deploy ;;
  *) echo "usage: ./run.sh test | dev | deploy"; exit 2 ;;
esac
