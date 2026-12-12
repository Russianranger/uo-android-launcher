#!/usr/bin/env bash
# Builds libmemento-execmod.so for the client runtime (Debian bookworm, arm64)
# into backend-assets, with execmod-bundle.json recording its SHA-256.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p backend-assets
docker build --platform linux/arm64 -t memento-execmod:1 native/execmod
container=$(docker create memento-execmod:1)
trap 'docker rm -f "$container" >/dev/null 2>&1 || true' EXIT
docker cp "$container:/out/libmemento-execmod.so" backend-assets/
python3 - <<'PY'
import hashlib, json, pathlib
library = pathlib.Path('backend-assets/libmemento-execmod.so')
data = library.read_bytes()
assert data[:5] == b'\x7fELF\x02' and int.from_bytes(data[18:20], 'little') == 183, 'not an arm64 ELF'
library.with_name('execmod-bundle.json').write_text(json.dumps({'format': 1, 'sha256': hashlib.sha256(data).hexdigest()}) + '\n')
PY
