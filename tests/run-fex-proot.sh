#!/usr/bin/env bash
# One PRoot process owns Wine, services and probes, just as the Android supervisor does.
set -euo pipefail
export DISPLAY=:9
# Android denies apps "execmod". Run every guest process with the CI model of that
# denial behind the execmod fallback the app deploys (native/execmod), as on a
# stock Android device.
export LD_PRELOAD="/check/execmod/libmemento-execmod.so /check/execmod/libexecmod-model.so"
# Keep X11 and Wine in the same SysV IPC namespace, as in the app.
Xtigervnc :9 -geometry 1280x720 -depth 24 -rfbport -1 -SecurityTypes None -nolisten tcp -ac >/check/logs/proot-display.log 2>&1 &
display_pid=$!
trap '/opt/wine/bin/wineserver -k || true; kill "$display_pid" || true' EXIT
sleep 2
/bin/true
WINEDLLOVERRIDES="winemenubuilder,mshtml,mscoree=" timeout 180 /opt/wine/bin/wine wineboot -u >/check/logs/proot-prefix.log 2>&1
# The model applied and the fallback carried Wine's PE code past it.
grep -q 'memento-execmod: Android denied execmod' /check/logs/proot-prefix.log
if grep -q 'noexec filesystem?' /check/logs/proot-prefix.log; then echo 'Wine could not make code executable'; exit 1; fi
python3 /check/prefix-wine-probe.py >/check/logs/proot-prefix-recovery.log 2>&1
grep -q FEX_PREFIX_RECOVERY_OK /check/logs/proot-prefix-recovery.log
WINEDEBUG=-all,err+all,trace+loaddll timeout 150 /opt/wine/bin/wine /check/stress/FexProbe.exe >/check/logs/proot-stress.log 2>&1
grep -q FEX_DOTNET_STRESS_OK /check/logs/proot-stress.log
FNA3D_FORCE_DRIVER=Vulkan SDL_GPU_DRIVER=vulkan timeout 180 /opt/wine/bin/wine /check/graphics/probe.exe >/check/logs/proot-graphics.log 2>&1
grep -q FNA_VULKAN_LIFETIME_OK /check/logs/proot-graphics.log
FNA3D_FORCE_DRIVER=Vulkan SDL_GPU_DRIVER=vulkan VK_LAYER_PATH=/check/trace-layer VK_INSTANCE_LAYERS=VK_LAYER_MEMENTO_cold_trace timeout 180 /opt/wine/bin/wine /check/graphics/probe.exe >/check/logs/proot-graphics-observed.log 2>&1
grep -q FNA_VULKAN_LIFETIME_OK /check/logs/proot-graphics-observed.log
grep -q VULKAN_TRACE_ACTIVE /check/logs/proot-graphics-observed.log
for operation in vkAllocateMemory vkQueueSubmit vkQueuePresentKHR vkWaitForFences; do
  grep -q "op=$operation " /check/logs/proot-graphics-observed.log
done
# The Turnip presenter's MIT-SHM segment goes through PRoot's SysV IPC emulation, as on Android.
VK_LAYER_PATH=/check/present-layer VK_INSTANCE_LAYERS=VK_LAYER_MEMENTO_turnip_present FNA3D_FORCE_DRIVER=Vulkan SDL_GPU_DRIVER=vulkan \
  timeout 180 /opt/wine/bin/wine /check/graphics/probe.exe >/check/logs/proot-graphics-present.log 2>&1
grep -q FNA_VULKAN_LIFETIME_OK /check/logs/proot-graphics-present.log
grep -q 'TURNIP_PRESENT_ACTIVE.* shm=1' /check/logs/proot-graphics-present.log
if grep -E 'TURNIP_PRESENT_(PASSTHROUGH|X_ERROR|DEVICE_LOST)' /check/logs/proot-graphics-present.log; then exit 1; fi
VK_LAYER_PATH=/check/present-layer VK_INSTANCE_LAYERS=VK_LAYER_MEMENTO_turnip_present PROBE_LAYER=1 \
  timeout 120 /check/present-layer/probe fifo >/check/logs/proot-present-native.log 2>&1
grep -q TURNIP_PRESENT_PROBE_OK /check/logs/proot-present-native.log
grep -q 'TURNIP_PRESENT_ACTIVE.* shm=1' /check/logs/proot-present-native.log
MEMENTO_COLD_TRACE=1 DOTNET_STARTUP_HOOKS='Z:\check\trace-layer\Memento.FrameBudget.dll' timeout 120 /opt/wine/bin/wine /check/cold-boundaries/GraphicsBoundaryProbe.exe 'Z:\check\cold-fixture' 'Z:\check\trace-layer\shim.dll' >/check/logs/proot-cold-boundaries.log 2>&1
grep -q GRAPHICS_BOUNDARY_OK /check/logs/proot-cold-boundaries.log
for mode in enabled disabled; do
  if [ "$mode" = enabled ]; then cold_enabled=1; else cold_enabled=0; fi
  MEMENTO_COLD_TRACE="$cold_enabled" DOTNET_STARTUP_HOOKS='Z:\check\trace-layer\Memento.FrameBudget.dll' timeout 120 /opt/wine/bin/wine /check/resource-probe/ResourceTraceProbe.exe 'Z:\check\resource-fixture' "$mode" >"/check/logs/proot-resource-chunk-$mode.log" 2>&1
  grep -q "RESOURCE_TRACE_OK mode=$mode.*jit_all_scopes=32" "/check/logs/proot-resource-chunk-$mode.log"
  grep -q "RESOURCE_STARTUP_READS_OK mode=$mode" "/check/logs/proot-resource-chunk-$mode.log"
  grep -q "RESOURCE_STARTUP_ASSETS_OK mode=$mode" "/check/logs/proot-resource-chunk-$mode.log"
  grep -q "CHUNK_VENDOR_OK mode=$mode" "/check/logs/proot-resource-chunk-$mode.log"
  if [ "$mode" = enabled ]; then grep -q CHUNK_ACCOUNTING_OK "/check/logs/proot-resource-chunk-$mode.log"; fi
done
MEMENTO_COLD_TRACE=0 DOTNET_STARTUP_HOOKS='Z:\check\trace-layer\Memento.FrameBudget.dll' timeout 120 /opt/wine/bin/wine /check/resource-probe/ResourceTraceProbe.exe 'Z:\check\resource-base' disabled >/check/logs/proot-resource-chunk-base-disabled.log 2>&1
python3 /check/compare_resource_probes.py /check/logs/proot-resource-chunk-base-disabled.log /check/logs/proot-resource-chunk-disabled.log /check/logs/proot-resource-chunk-enabled.log
bash /check/map-metadata-probes.sh proot-map-metadata

python3 /check/check_wasapi_audio.py >/check/logs/proot-wasapi.log 2>&1
grep -q WINE_WASAPI_PCM_OK /check/logs/proot-wasapi.log

# Hard-link audit: every link the Wine, .NET, FNA and audio workload made was
# emulated (link2symlink). List them, so their locations can be checked against
# the app's PRoot mounts (an emulated link resolves only within one mount).
find /tmp /root /var /etc /opt /check -xdev -name '.l2s.*' 2>/dev/null | sort >/check/logs/proot-emulated-links-$(basename "$WINEPREFIX").log || true
echo "Emulated hard links: $(wc -l </check/logs/proot-emulated-links-$(basename "$WINEPREFIX").log)"
