#!/usr/bin/env bash
# Builds the asynchronous Turnip presenter layer against the client runtime's
# Debian 12 libc, plus a bookworm build of its probe for the runtime tests.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p backend-assets runtime-work/turnip-present
context=$(mktemp -d)
present_container=
trap 'rm -rf "$context"; if [ -n "$present_container" ]; then docker rm -f "$present_container" >/dev/null 2>&1 || true; fi' EXIT
cp native/turnip-present/Dockerfile native/turnip-present/present.c tests/turnip-present-probe.c "$context/"
docker build --platform linux/arm64 -t memento-turnip-present:1 "$context"
present_container=$(docker create memento-turnip-present:1)
docker cp "$present_container:/out/libmemento-turnip-present.so" backend-assets/
docker cp "$present_container:/out/turnip-present-notices.txt" backend-assets/
docker cp "$present_container:/out/turnip-present-probe" runtime-work/turnip-present/
python3 - <<'PY'
from pathlib import Path
import hashlib, json
p = Path('backend-assets/libmemento-turnip-present.so')
p.with_name('turnip-present-bundle.json').write_text(json.dumps({'format': 1, 'revision': 1, 'sha256': hashlib.sha256(p.read_bytes()).hexdigest()}) + '\n')
PY
echo "Built libmemento-turnip-present.so $(sha256sum backend-assets/libmemento-turnip-present.so | cut -d' ' -f1)"
