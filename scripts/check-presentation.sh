#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p runtime-work/presentation-test
probe="$PWD/runtime-work/presentation-test"
bridge="${1:-$probe/x11-frame-bridge}"
if [ "$#" -eq 0 ]; then
  cc -std=c11 -O2 -Wall -Wextra -Werror native/presentation/x11-frame-bridge.c -lXdamage -lXtst -lX11 -lXext -lXfixes -o "$bridge"
fi
bridge=$(realpath "$bridge")
cc -std=c11 -O2 -Wall -Wextra -Werror tests/presentation-cache-probe.c -lX11 -lXfixes -o "$probe/probe"
export DISPLAY=:91
Xtigervnc "$DISPLAY" -geometry 1280x720 -depth 24 -SecurityTypes None -localhost -rfbport -1 > "$probe/xserver.log" 2>&1 &
xserver=$!
trap 'kill "$xserver" 2>/dev/null || true' EXIT
for attempt in $(seq 1 100); do
  if xrandr >/dev/null 2>&1; then break; fi
  sleep .05
done
# Capture follows changes by default; one run keeps the fixed timer for comparison.
for run in shared-full shared-regions fallback-full fallback-regions shared-regions-timer; do
  IFS=- read -r mode transport timing <<<"$run"
  fps=30
  if [ "$mode-$transport" = fallback-regions ]; then fps=60; fi
  if ! timeout 30 "$probe/probe" "$bridge" "$probe/frame.sock" "$mode" "$transport" "$fps" $timing 2> "$probe/$run.log"; then
    cat "$probe/$run.log" "$probe/xserver.log"; exit 1
  fi
  cat "$probe/$run.log"
done
python3 - <<'PY'
import json,pathlib
for mode in ('shared-full','shared-regions','fallback-full','fallback-regions','shared-regions-timer'):
    reports=[json.loads(x) for x in pathlib.Path(f'runtime-work/presentation-test/{mode}.log').read_text().splitlines() if x.startswith('{')]
    assert reports, mode
    timing='timer' if mode.endswith('timer') else 'on_change'
    assert all(r['capture_timing']==timing for r in reports), (mode,reports)
    totals={key:sum(r[key] for r in reports) for key in ('requests','window_queries','cursor_queries','pointer_queries','change_waits','change_wakes')}
    assert totals['requests']>=25, totals
    assert totals['window_queries']<totals['requests']//2, totals
    assert totals['cursor_queries']<totals['requests']//2, totals
    if timing=='timer':
        assert totals['pointer_queries']==totals['requests'] and totals['change_waits']==0, totals
    else:
        # One extra pointer query follows each wait for a change.
        assert totals['pointer_queries']==totals['requests']+totals['change_waits'], totals
        assert totals['change_waits']>=20 and totals['change_wakes']>=(0 if mode=='fallback-regions' else 1), totals
        print('CAPTURE_ON_CHANGE_OK',mode,{k:totals[k] for k in ('requests','change_waits','change_wakes')})
    frames={key:sum(r[key] for r in reports) for key in ('region_frames','pixel_bytes','full_frame_bytes')}
    if mode.endswith('regions'):
        assert frames['region_frames']>=4 and frames['pixel_bytes']<frames['full_frame_bytes'], frames
    else:
        assert frames['region_frames']==0 and frames['pixel_bytes']==frames['full_frame_bytes'], frames
    print('CACHED_X11_QUERIES_OK',mode,totals)
    print('CHANGED_FRAME_DELIVERY_OK',mode,frames)
PY
