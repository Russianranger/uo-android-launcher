# Realm package setup on Android 16 · 0.3.0

## Report

A Pixel 9 Pro running 0.2.22 installed the Realm runtime, but **Prepare Mono compiler** failed with `Command failed (code 100)`. Every retry failed the same way, including after clearing app data. Pull & compile and Play then stopped with "Prepare the Mono compiler first" and "Open Realm setup and pull & compile the server first".

`setup.log` showed the first `apt-get install` upgrading packages already in runtime-v1 (`zlib1g`, `zlib1g-dev`, `ca-certificates`):

```
 unable to make backup link of './usr/include/zconf.h' before installing new version: Permission denied
dpkg: error: error creating new backup file '/var/lib/dpkg/status-old': Permission denied
```

Each later attempt stopped at `E: dpkg was interrupted, you must manually run 'dpkg --configure -a'`.

## Cause

This is the same Android hard-link denial that 0.2.22 handled for runtime extraction, one step later. The device's SELinux policy rejects app `link(2)` calls with `EACCES`. The Realm runtime ran PRoot without hard-link emulation, so dpkg's calls reached the kernel:

- dpkg links each installed file to a backup before replacing it during an upgrade;
- dpkg links `status` to `status-old` on **every** write of its package database.

With hard links denied, no dpkg operation can complete, including `dpkg --configure -a`. The first failure left dpkg's journal in `/var/lib/dpkg/updates`, and the old setup step never repaired it. The Thor permits app hard links, so this path never failed there.

## Change

- `RealmCommand` builds the Realm PRoot command. It adds `--link2symlink`, which emulates hard links with symbolic links. The client runtime was unchanged in 0.3.0; 0.3.1 adds the same emulation there ([client start](CLIENT-DISPLAY-0.3.1.md)).
- The Realm guest sets `core.createObject=rename` for Git. Git already falls back to `rename(2)` when a link fails. Keeping that behavior leaves server source caches as ordinary files, not emulated link chains.
- **Prepare Mono compiler** runs `dpkg --configure -a`, then `apt-get update` and `apt-get install --fix-broken` with `--force-confdef --force-confold`. An interrupted install from an earlier build is repaired in place. It then confirms that `mcs` and `mono` exist. If this attempt's output shows the hard-link signature, the error names Android's denial.
- Support log exports record the manufacturer, Android release, SDK level and security patch.

## Emulated links and backups

After setup, the only lasting emulated link is dpkg's `status-old` backup: `status-old → .l2s.status0001 → .l2s.status0001.0001`. PRoot writes canonical absolute host paths into these links. Complete session backups already store links into the app home as relative links. The emulated chain therefore restores readable at any installation path. The session archive host test covers this chain. If dpkg runs after a restore, PRoot cannot follow the relative chain for link counting, so it leaves the previous copy of the database file. Package setup skips dpkg once Mono is installed.

## Qualification

`scripts/check-realm-packages.sh` runs on an ARM64 CI host. It downloads the published runtime-v1 archive and verifies the manifest checksum, as the app does. It builds the pinned PRoot with the app patches and denies `link`/`linkat` with `EACCES` through seccomp. The app's exact command line comes from `RealmCommand`.

1. Control: the 0.2.22 command line must fail with the reported dpkg errors and leave dpkg interrupted.
2. Fix: the real `engine.prepare_runtime` must repair that state and install Mono. `dpkg --audit` must be clean, and Mono must compile and run C#.
3. Git must write regular object files. Every emulated link must stay inside its session component.

Local reproduction with Debian's dpkg inside the same PRoot build matched the device output exactly. Without `--link2symlink`, `dpkg --configure -a` also failed on `status-old`. With it, the interrupted database was repaired and the upgrade completed.

This qualification simulates the device's denial. A physical Android 16 setup remains the final confirmation.

## Newest Memento compatibility

The launcher was reviewed against Memento `d30bef6` (fork and upstream `main`, 176 commits after the previous CI pin):

- `compile-world-linux.sh` still uses the launcher's exact `mcs` core flags. `Assemblies.cfg`, `ServerList.cs`, `SocketOptions.cs` and `icon.ico` are unchanged, so the local-network patch applies.
- `MementoAndroidControl.cs` uses `Timer`, `World.Save`, `World.WaitForWriteCompletion`, `World.Saving` and `Core.Kill`. They are unchanged.
- `Info` changes only add `S_AllowTravelToSpecialPlaces`, which the existing repair adds to older saves. `Data` only adds `GumpBounds.bin`, which the update merge keeps.
- New `GumpBounds.bin` loading uses `Core.BaseDirectory` and a forward-slash path. Client data is read only by an administrator command.
- The core avoids authentication IDs starting with `0xEF`, which were mistaken for a seed packet.

CI now compiles `d30bef6` with every script, the save/stop bridge and edited settings. It also updates a world built from the older fork to `d30bef6`, then checks retained settings, scripts, saves and Data, save restore and startup repair.

Client note: relic boxes, house remodeling tools and achievements now add TazUO `hitbox`/`onclick` gump commands. TazUO 5.2.0 logs `Invalid Gump Command` and skips them. Only TazUO's development branch parses them. Each affected card keeps a regular radio or arrow button with the same reply, so the gumps remain usable. Tapping the card body needs a newer TazUO than the supported 5.2.0 client.
