#!/usr/bin/env bash
# Qualifies the client's PRoot command line and display start where Android denies
# app hard links (Pixel 9 Pro, Android 17: "xauth: error in locking authority file").
#
# An AppArmor profile denies every hard link in the client runtime container, as
# SELinux does in Android 16+ app storage. AppArmor checks a link after PRoot has
# rewritten the syscall, so the denial holds in PRoot's compatibility mode and with
# seccomp acceleration, the app's default. A seccomp denial would outrank PRoot's own
# seccomp tracing and could only test compatibility mode.
#
# The guest root is its own folder, as in the app. PRoot maps an emulated link's
# target back into the guest through the binding both names live in; with "-r /"
# every path counts as guest root and that mapping would not be exercised.
set -euo pipefail
cd "$(dirname "$0")/.."
test "$(uname -m)" = aarch64
repo="$PWD"
root="$repo/runtime-work/client-links"
logs="$root/logs"
finish() {
  result=$?
  # Container steps run as root; let the artifact uploader read their output.
  sudo chown -R "$(id -u):$(id -g)" "$root" 2>/dev/null || true
  if [ "$result" != 0 ]; then
    for log in "$logs"/*.log; do
      [ -f "$log" ] || continue
      echo "== ${log##*/}"; tail -c 6000 "$log"
    done
  fi
  exit "$result"
}
trap finish EXIT
sudo rm -rf "$root"
mkdir -p "$logs" "$root/commands" "$root/app"/{root,client,dotnet,prefix,session,logs,client-backend,tmp}

# AppArmor must be enforcing, or the denial would be silently missing.
test "$(cat /sys/module/apparmor/parameters/enabled)" = Y
sudo apparmor_parser -r -W tests/apparmor/memento-client-links
sudo cat /sys/kernel/security/apparmor/profiles | grep -qx 'memento-client-links (enforce)'

# The exact client runtime the app installs (v0.2.0 assets, SHA-256 pinned).
python3 scripts/fetch-stable-fex.py
docker import runtime-work/fex/release/client-runtime-arm64.tar.gz memento-fex:1 >/dev/null

mkdir -p "$root/source"
cp native/execmod/memento-execmod.c tests/execmod-model.c "$root/source/"
# PRoot from the app's pinned sources and patches, built against the runtime's libc,
# and the runtime extracted as the guest root (the app extracts the same archive).
pin="$(sed -n 's/.*checkout \([0-9a-f]\{40\}\).*/\1/p' scripts/build-proot.sh | head -n 1)"
test -n "$pin"
git init -q "$root/proot"
git -C "$root/proot" remote add origin https://github.com/termux/proot.git
git -C "$root/proot" fetch -q --depth 1 origin "$pin"
git -C "$root/proot" checkout -q --detach FETCH_HEAD
git -C "$root/proot" apply "$repo/native/proot-acceleration.patch" "$repo/native/proot-sysvipc.patch"
sed -i '1i #include <string.h>' "$root/proot/src/extension/ashmem_memfd/ashmem_memfd.c"
docker rm -f memento-client-links-build >/dev/null 2>&1 || true
docker run --name memento-client-links-build -v "$root:/check" -v "$repo/runtime-work/fex/release:/runtime:ro" memento-fex:1 bash -c '
  set -e
  apt-get update -qq >/check/logs/proot-install.log 2>&1
  apt-get install -y --no-install-recommends build-essential libtalloc-dev gawk >>/check/logs/proot-install.log 2>&1
  make -C /check/proot/src -j4 HAS_LOADER_32BIT= PROOT_UNBUNDLE_LOADER=/unused >/check/logs/proot-build.log 2>&1
  /check/proot/src/proot --help 2>&1 | grep -q -- --link2symlink
  # PRoot binds /dev, /proc and /sys over the guest, as in the app.
  tar -xzf /runtime/client-runtime-arm64.tar.gz -C /check/app/root --numeric-owner --exclude="dev/*" --exclude="./dev/*"
  printf "127.0.0.1 localhost\n::1 localhost\n" >/check/app/root/etc/hosts
  test -x /check/app/root/usr/bin/Xtigervnc && test -x /check/app/root/usr/bin/xauth && test -x /check/app/root/usr/bin/python3
  # The execmod fallback the app deploys, and the CI model of the Android execmod denial.
  cc -std=gnu11 -O2 -Wall -Wextra -Werror -shared -fPIC /check/source/memento-execmod.c -ldl -o /check/app/client-backend/libmemento-execmod.so
  cc -std=gnu11 -O2 -Wall -Wextra -Werror -shared -fPIC /check/source/execmod-model.c -ldl -o /check/app/client-backend/libexecmod-model.so'
# The build image keeps talloc for the test container; the rootfs is otherwise unchanged.
docker commit memento-client-links-build memento-client-links:1 >/dev/null
docker rm memento-client-links-build >/dev/null

# The client backend the app deploys to /opt/uo-client, plus the probe.
cp backend/*.py "$root/app/client-backend/"
cp tests/client-links-probe.py "$root/app/client-backend/client_links_probe.py"
cp tests/run-client-links.sh "$root/run-client-links.sh"

# Exact app command lines with probe entries. The 0.3.0 control drops only link emulation.
for step in xauth hard-links x-lock display prefix prefix-0.3.1; do
  bash scripts/check-client-command.sh --print /check/proot/src/proot /check/app/root /check/app/client /check/app/dotnet /check/app/prefix \
    /check/app/session /check/app/logs /check/app/client-backend /check/app/tmp \
    -- /usr/bin/python3 /opt/uo-client/client_links_probe.py "$step" >"$root/commands/current-$step.args"
  grep -vx -- '--link2symlink' "$root/commands/current-$step.args" >"$root/commands/control-$step.args"
  test "$(($(wc -l <"$root/commands/current-$step.args") - $(wc -l <"$root/commands/control-$step.args")))" = 1
done
cp "$root/commands/current-display.args" "$logs/client-command.txt"
# On Android all app storage belongs to the app, and PRoot -0 shows it as root's.
# The guest runs as root here, so give it the folders the host created (Wine's
# server refuses a prefix that is "not owned by you"). finish() hands them back.
sudo chown -R 0:0 "$root/app"

docker run --rm --init --cap-add SYS_PTRACE --security-opt seccomp=unconfined \
  --security-opt apparmor=memento-client-links -v "$root:/check" memento-client-links:1 \
  bash /check/run-client-links.sh 2>&1 | tee "$logs/client-links.log"
