#!/usr/bin/env bash
# Exercises the asynchronous Turnip presenter on lavapipe with a real TigerVNC X
# server: colors read back from the window, resize with the old swapchain
# destroyed at once (SDL's order), every image acquirable, NOT_READY/TIMEOUT,
# fence-only acquire and two swapchains in one present. Khronos validation runs
# below the layer (its own Vulkan use) and above it (the app's use of it).
set -euo pipefail
cd "$(dirname "$0")/.."
work="$PWD/runtime-work/turnip-present"
logs="$work/logs"
mkdir -p "$logs" "$work/layer" "$work/sanitized"
shipped="${1:-backend-assets/libmemento-turnip-present.so}"
cc -std=c11 -O2 -Wall -Wextra -Werror tests/turnip-present-probe.c -lvulkan -lxcb -o "$work/probe"
cp "$shipped" "$work/layer/libmemento-turnip-present.so"
# The same source with AddressSanitizer and UBSan, to catch lifetime mistakes.
cc -std=c11 -g -O1 -fsanitize=address,undefined -fno-omit-frame-pointer tests/turnip-present-probe.c -lvulkan -lxcb -o "$work/probe-sanitized"
cc -std=gnu11 -g -O1 -shared -fPIC -fsanitize=address,undefined -fno-omit-frame-pointer native/turnip-present/present.c -ldl -pthread \
  -o "$work/sanitized/libmemento-turnip-present.so"
python3 - "$work" <<'PY'
import json, sys
from pathlib import Path
for folder in ('layer', 'sanitized'):
    d = Path(sys.argv[1]) / folder
    (d / 'present.json').write_text(json.dumps({'file_format_version': '1.0.0', 'layer': {
        'name': 'VK_LAYER_MEMENTO_turnip_present', 'type': 'GLOBAL', 'library_path': str(d / 'libmemento-turnip-present.so'),
        'api_version': '1.3.0', 'implementation_version': '1', 'description': 'test'}}))
PY
export DISPLAY=:94
Xtigervnc "$DISPLAY" -geometry 1280x720 -depth 24 -SecurityTypes None -localhost -rfbport -1 > "$logs/xserver.log" 2>&1 &
xserver=$!
trap 'kill "$xserver" 2>/dev/null || true' EXIT
for attempt in $(seq 1 100); do
  if [ -S /tmp/.X11-unix/X94 ]; then break; fi
  sleep .05
done
layer=VK_LAYER_MEMENTO_turnip_present
validation=VK_LAYER_KHRONOS_validation
run() {
  local name=$1 mode=$2; shift 2
  if ! env "$@" timeout 180 "${PROBE:-$work/probe}" "$mode" > "$logs/$name.log" 2>&1; then
    cat "$logs/$name.log"; exit 1
  fi
  grep -q "TURNIP_PRESENT_PROBE_OK mode=$mode" "$logs/$name.log"
  echo "$name: $(grep TURNIP_PRESENT_PROBE_OK "$logs/$name.log")"
}
run driver-fifo fifo
run layer-fifo fifo VK_LAYER_PATH="$work/layer" VK_INSTANCE_LAYERS=$layer PROBE_LAYER=1
run layer-immediate immediate VK_LAYER_PATH="$work/layer" VK_INSTANCE_LAYERS=$layer PROBE_LAYER=1
# VK_LAYER_PATH replaces the search path, so name the system layer folder too.
system_layers=/usr/share/vulkan/explicit_layer.d
run validated-below fifo VK_LAYER_PATH="$work/layer:$system_layers" VK_INSTANCE_LAYERS=$layer:$validation PROBE_LAYER=1 PROBE_DEBUG_UTILS=1
run validated-above immediate VK_LAYER_PATH="$work/layer:$system_layers" VK_INSTANCE_LAYERS=$validation:$layer PROBE_LAYER=1 PROBE_DEBUG_UTILS=1
run disabled fifo VK_LAYER_PATH="$work/layer" VK_INSTANCE_LAYERS=$layer MEMENTO_TURNIP_PRESENT_DISABLE=1
PROBE="$work/probe-sanitized" run sanitized immediate VK_LAYER_PATH="$work/sanitized" VK_INSTANCE_LAYERS=$layer PROBE_LAYER=1 \
  ASAN_OPTIONS=detect_leaks=0 UBSAN_OPTIONS=halt_on_error=1:print_stacktrace=1
for name in layer-fifo layer-immediate validated-below validated-above sanitized; do
  # Three swapchains (first, resized, second), each on the layer with MIT-SHM.
  test "$(grep -c 'TURNIP_PRESENT_ACTIVE.* shm=1' "$logs/$name.log")" -eq 3
  if grep -E 'TURNIP_PRESENT_(PASSTHROUGH|X_ERROR|DEVICE_LOST)|runtime error|AddressSanitizer' "$logs/$name.log"; then exit 1; fi
  grep -q 'TURNIP_PRESENT_WINDOW .*put_errors=0' "$logs/$name.log"
done
grep -q 'TURNIP_PRESENT_PASSTHROUGH .*MEMENTO_TURNIP_PRESENT_DISABLE' "$logs/disabled.log"
if grep -q TURNIP_PRESENT_ACTIVE "$logs/disabled.log"; then exit 1; fi
grep -h 'TURNIP_PRESENT_ACTIVE' "$logs/layer-fifo.log" | head -1
echo TURNIP_PRESENT_CHECK_OK
