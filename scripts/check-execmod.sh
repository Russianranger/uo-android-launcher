#!/usr/bin/env bash
# Builds libmemento-execmod.so, the CI execmod model and a host test, then checks:
#   - without the model the fallback is inert (code stays file-backed);
#   - the model denies exec on a written private file mapping, as Android does;
#   - with the fallback, the same code runs from anonymous memory.
# usage: check-execmod.sh [output-dir [prebuilt-libmemento-execmod.so]]
set -euo pipefail
cd "$(dirname "$0")/.."
out="${1:-$(mktemp -d)}"
mkdir -p "$out"
cc=(cc -std=gnu11 -O2 -Wall -Wextra -Werror)
if [ -n "${2:-}" ]; then
  cp "$2" "$out/libmemento-execmod.so"
else
  "${cc[@]}" -shared -fPIC native/execmod/memento-execmod.c -ldl -o "$out/libmemento-execmod.so"
fi
"${cc[@]}" -shared -fPIC tests/execmod-model.c -ldl -o "$out/libexecmod-model.so"
"${cc[@]}" tests/execmod-host-test.c -o "$out/execmod-host-test"
run() { LD_PRELOAD="$1" "$out/execmod-host-test" ${2:-} || true; }
check() { # name expected actual
  if [ "$3" != "$2" ]; then echo "$1: expected '$2', got '$3'"; exit 1; fi
  echo "pass: $1 ($3)"
}
check "no fallback, no model" "exec ok file" "$(run '')"
check "fallback where exec is allowed" "exec ok file" "$(run "$out/libmemento-execmod.so")"
check "model reproduces Android's execmod denial" "exec denied Permission denied" "$(run "$out/libexecmod-model.so")"
check "fallback under the model" "exec ok anonymous" "$(run "$out/libmemento-execmod.so $out/libexecmod-model.so")"
check "fallback never replaces a shared mapping" "shared exec denied Permission denied, shared file" \
  "$(EXECMOD_MODEL_SHARED=1 run "$out/libmemento-execmod.so $out/libexecmod-model.so" shared)"
