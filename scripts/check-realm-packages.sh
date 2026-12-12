#!/usr/bin/env bash
# Qualify Realm package setup where Android denies app hard links (reported on a
# Pixel 9 Pro running Android 16). The published runtime-v1 rootfs runs under the
# app's pinned PRoot while link(2)/linkat(2) fail with EACCES, as SELinux does:
#   1. control: the pre-0.2.28 command line must reproduce the device's dpkg
#      failure and leave dpkg interrupted, like the reported installation;
#   2. fix: the app's exact Realm command must repair that state and install
#      Mono through the real engine.prepare_runtime; Mono must compile and run C#;
#   3. Git keeps ordinary object files, and every emulated link stays inside its
#      session component so complete session backups can make it portable.
# Needs an ARM64 Linux host with network access, sudo apt-get, a JDK and cc.
set -euo pipefail
cd "$(dirname "$0")/.."
repo="$PWD"
root="$repo/runtime-work/realm-packages"
logs="$root/logs"
rm -rf "$root"
mkdir -p "$logs" "$root/home"
home="$(realpath "$root/home")"   # stands in for the app's files directory
mkdir -p "$home/work/incoming" "$home/work/logs" "$home/work/run" "$home/work/exports" "$home/backend" "$home/tmp/server"

echo '== Fetch and verify runtime-v1 as RuntimeManager.installOnline() does'
release=https://github.com/Russianranger/trasc-server-android/releases/download/runtime-v1
curl -fsSL --retry 3 "$release/runtime-manifest.json" -o "$root/runtime-manifest.json"
manifest="$(python3 -c 'import json,sys; i=json.load(open(sys.argv[1])); assert i["format"]==1 and i["architecture"]=="arm64" and i["file"]=="runtime-arm64.tar.gz", i; print(i["file"], i["sha256"])' "$root/runtime-manifest.json")"
read -r archive sha <<<"$manifest"
curl -fsSL --retry 3 "$release/$archive" -o "$root/$archive"
echo "$sha  $root/$archive" | sha256sum --check --quiet
mkdir "$home/rootfs"
tar -xzf "$root/$archive" -C "$home/rootfs" --no-same-owner
rm "$root/$archive"
test -f "$home/rootfs/etc/trasc-runtime.json"

echo '== Build the pinned PRoot with the app patches'
sudo apt-get update -qq
sudo apt-get install -y --no-install-recommends libtalloc-dev gawk >"$logs/build-dependencies.log" 2>&1
pin="$(sed -n 's/.*checkout \([0-9a-f]\{40\}\).*/\1/p' scripts/build-proot.sh | head -n 1)"
test -n "$pin"
git init -q "$root/proot"
git -C "$root/proot" remote add origin https://github.com/termux/proot.git
git -C "$root/proot" fetch -q --depth 1 origin "$pin"
git -C "$root/proot" checkout -q --detach FETCH_HEAD
git -C "$root/proot" apply "$repo/native/proot-acceleration.patch" "$repo/native/proot-sysvipc.patch"
sed -i '1i #include <string.h>' "$root/proot/src/extension/ashmem_memfd/ashmem_memfd.c"
make -C "$root/proot/src" -j"$(nproc)" HAS_LOADER_32BIT= PROOT_UNBUNDLE_LOADER=/unused >"$logs/proot-build.log" 2>&1
proot="$root/proot/src/proot"
"$proot" --help >"$logs/proot-help.txt" 2>&1 || true
grep -q -- '--link2symlink' "$logs/proot-help.txt"

echo '== Deny hard links the way Android does'
cc -O2 -Wall -Wextra -Werror tests/link-denied-exec.c -o "$root/link-denied"
touch "$root/link-probe"
if "$root/link-denied" ln "$root/link-probe" "$root/link-probe.hard" 2>/dev/null; then
  echo 'The denial wrapper allowed a hard link' >&2; exit 1
fi
"$root/link-denied" ln -s "$root/link-probe" "$root/link-probe.soft"

echo '== Stage the guest as RuntimeManager.start() does'
mapfile -t assets < <(python3 -c 'import re,sys; t=open(sys.argv[1]).read(); m=re.search(r"for\(String n:new String\[\]\{([^}]*)\}\)try\(InputStream", t); print("\n".join(re.findall(r"\"([^\"]+)\"", m.group(1))))' app/src/main/java/io/github/russianranger/trasc/RuntimeManager.java)
test "${#assets[@]}" -ge 5
for name in "${assets[@]}"; do cp "backend/$name" "$home/backend/"; done
cp tests/realm-prepare-probe.py "$home/backend/"
rm -f "$home/rootfs/etc/hosts" "$home/rootfs/etc/resolv.conf"
printf '127.0.0.1 localhost\n::1 localhost\n' >"$home/rootfs/etc/hosts"
cat /etc/resolv.conf >"$home/rootfs/etc/resolv.conf"   # the app writes public resolvers
classes="$root/classes"
javac -d "$classes" app/src/main/java/io/github/russianranger/trasc/RealmCommand.java tests/RealmCommandHostTest.java
export PROOT_LOADER="$root/proot/src/loader/loader" PROOT_TMP_DIR="$home/tmp/server" PROOT_NO_SECCOMP=1
realm() { # the app's exact Realm command, for an entry inside the guest
  java -cp "$classes" io.github.russianranger.trasc.RealmCommandHostTest --print \
    "$proot" "$home/rootfs" "$home/work" "$home/backend" "$home/tmp/server" -- "$@"
}
run_realm() { # log entry...
  local log="$1" argv; shift
  mapfile -t argv < <(realm "$@")
  test "${#argv[@]}" -gt 20
  "$root/link-denied" "${argv[@]}" >"$log" 2>&1
}

echo '== 1. Control: the pre-0.2.28 command line reproduces the device failure'
mapfile -t current < <(realm /bin/sh -c 'export DEBIAN_FRONTEND=noninteractive; apt-get update && apt-get install -y mono-devel libgdiplus zlib1g git ca-certificates')
test "${#current[@]}" -gt 20
previous=()
for arg in "${current[@]}"; do case "$arg" in --link2symlink|GIT_CONFIG_*) ;; *) previous+=("$arg") ;; esac; done
if "$root/link-denied" "${previous[@]}" >"$logs/control.log" 2>&1; then
  echo 'Package setup unexpectedly succeeded without hard-link emulation' >&2; exit 1
fi
grep -E '(unable to make backup link|error creating new backup file).*Permission denied' "$logs/control.log"
if [ -z "$(ls -A "$home/rootfs/var/lib/dpkg/updates")" ]; then
  echo 'The control did not leave dpkg interrupted' >&2; exit 1
fi
echo 'Control reproduced the reported dpkg failure and interrupted state.'

echo '== 2. Fix: the app command repairs dpkg and installs Mono via engine.prepare_runtime'
if ! run_realm "$logs/prepare.log" /usr/bin/python3 /opt/uo/realm-prepare-probe.py; then
  cat "$logs/prepare.log"; tail -n 80 "$home/work/logs/setup.log"; exit 1
fi
cat "$logs/prepare.log"
grep -q '"ok": true' "$logs/prepare.log"
run_realm "$logs/dpkg-audit.log" /bin/sh -c 'dpkg --audit; command -v mcs; command -v mono'   # dash reports one name per call
grep -q '/mcs$' "$logs/dpkg-audit.log" && grep -q '/mono$' "$logs/dpkg-audit.log"
test "$(grep -c -v -E '/(mcs|mono)$' "$logs/dpkg-audit.log")" -eq 0
printf 'public static class RealmCheck { public static void Main() { System.Console.WriteLine("Realm Mono OK " + System.Environment.Version); } }\n' >"$home/work/realm-check.cs"
run_realm "$logs/mono.log" /bin/sh -c 'mcs -out:/work/realm-check.exe /work/realm-check.cs && mono /work/realm-check.exe'
grep 'Realm Mono OK' "$logs/mono.log"

echo '== 3. Git layout and emulated-link portability'
run_realm "$logs/git.log" /bin/sh -c 'git init -q /work/git-check && cd /work/git-check && echo realm >file && git add file && git -c user.name=CI -c user.email=ci@example.invalid -c commit.gpgsign=false commit -qm check && git fsck --no-progress'
test -z "$(find "$home/work/git-check/.git/objects" -type l -print -quit)"
test -z "$(find "$home/work/git-check" -name '.l2s.*' -print -quit)"
test -s "$home/rootfs/var/lib/dpkg/status-old"
python3 - "$home" "$logs/emulated-links.txt" <<'PY'
import os, sys
home, report = sys.argv[1].rstrip('/') + '/', sys.argv[2]
links = []
for top in ('rootfs', 'work'):
    for directory, dirnames, filenames in os.walk(home + top):
        for name in dirnames + filenames:
            path = os.path.join(directory, name)
            if not os.path.islink(path) or not os.path.basename(os.readlink(path)).startswith('.l2s.'):
                continue
            target = os.readlink(path)
            # SessionArchive makes links into the app home relative; an emulated
            # link must stay inside its own component (rootfs or work).
            assert target.startswith(home + top + '/'), (path, target)
            links.append(path[len(home):] + ' -> ' + target[len(home):])
open(report, 'w').write('\n'.join(links) + '\n')
assert links, 'dpkg status-old should be an emulated link'
print(len(links), 'emulated links, all inside their session component')
PY
echo 'Realm package setup passed with Android hard links denied.'
