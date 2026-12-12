#!/usr/bin/env bash
# Runs inside the client runtime image under the memento-client-links AppArmor
# profile, which denies every hard link as Android 16+ app storage does. Each guest
# launch uses the app's exact PRoot command line (commands/*.args, from ClientCommand)
# with tests/client-links-probe.py as the entry. See scripts/check-client-links.sh.
set -euo pipefail
export PROOT_LOADER=/check/proot/src/loader/loader TRASC_PROOT_REPORT=1
storage=/check/app

fresh() {
  # The app empties its session and tmp folders before every client launch.
  rm -rf "$storage/session" "$storage/tmp" "$storage/logs"
  mkdir -p "$storage/session" "$storage/tmp" "$storage/logs"
  export PROOT_TMP_DIR="$storage/tmp"
}

# guest MODE COMMAND NAME: launch the client guest; output in logs/NAME.log.
guest() {
  local mode=$1 command=$2 name=$3 code=0
  mapfile -t argv < "/check/commands/$command.args"
  fresh
  if [ "$mode" = compatibility ]; then export PROOT_NO_SECCOMP=1; else unset PROOT_NO_SECCOMP; fi
  timeout 180 "${argv[@]}" >"/check/logs/$name.log" 2>&1 || code=$?
  if [ -f "$storage/logs/client-links-xtigervnc.log" ]; then cp "$storage/logs/client-links-xtigervnc.log" "/check/logs/$name-xtigervnc.log"; fi
  if [ "$mode" = accelerated ] && ! grep -q 'seccomp acceleration observed' "/check/logs/$name.log"; then
    echo "$name: PRoot did not use seccomp acceleration"; return 90
  fi
  return "$code"
}

expect_pass() { # MODE COMMAND NAME MARKER
  if ! guest "$1" "$2" "$3"; then echo "$3 failed"; return 1; fi
  grep -q "$4" "/check/logs/$3.log" || { echo "$3: missing $4"; return 1; }
  echo "pass: $3"
}

expect_failure() { # MODE COMMAND NAME MESSAGE
  local code=0
  guest "$1" "$2" "$3" || code=$?
  if [ "$code" = 0 ] || [ "$code" = 90 ] || [ "$code" = 124 ]; then echo "$3 should have failed with: $4 (exit $code)"; return 1; fi
  grep -qF "$4" "/check/logs/$3.log" /check/logs/"$3"-xtigervnc.log 2>/dev/null || { echo "$3 failed without: $4"; return 1; }
  echo "pass (reproduced): $3"
}

# The denial is in force for ordinary programs, with Android's EACCES.
fresh
: > "$storage/session/link-source"
if ln "$storage/session/link-source" "$storage/session/link-target" 2>/check/logs/denied-ln.log; then
  echo "AppArmor did not deny a hard link"; exit 1
fi
grep -q 'Permission denied' /check/logs/denied-ln.log
ln -s "$storage/session/link-source" "$storage/session/symlink-target"
echo "pass: hard links denied (EACCES), symlinks allowed"

# 0.3.0 command line (no link emulation), accelerated as on the Pixel 9 Pro.
expect_failure accelerated control-xauth control-xauth 'xauth:  error in locking authority file /session/Xauthority'
expect_failure accelerated control-x-lock control-x-lock 'Linking lock file (/tmp/.X8-lock) in place failed: Permission denied'
# The 0.3.1 runner alone starts an authenticated display without hard links.
expect_pass accelerated control-display control-display DISPLAY_AUTH_OK

# 0.3.1 command line: hard links are emulated in both PRoot modes.
for mode in compatibility accelerated; do
  expect_pass "$mode" current-xauth "current-xauth-$mode" XAUTH_OK
  expect_pass "$mode" current-hard-links "current-hard-links-$mode" HARD_LINKS_OK
  expect_pass "$mode" current-x-lock "current-x-lock-$mode" X_LOCK_OK
  expect_pass "$mode" current-display "current-display-$mode" DISPLAY_AUTH_OK
done
echo "Client display and hard links qualified with Android-style link denial in PRoot compatibility and accelerated modes"
