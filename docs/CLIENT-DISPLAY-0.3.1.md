# Client start on Android 16 and later · 0.3.1

## Report

A Pixel 9 Pro running 0.3.0 (Android 17, SDK 37, security patch 2026-10-05) finished Realm setup and compiled Memento, and the server listened on `127.0.0.1:2593`. Play then stopped while starting the client:

```
Command '['xauth', '-f', '/session/Xauthority', 'add', ':8', '.', '…']' returned non-zero exit status 1.
```

`client-proot.log` showed the cause:

```
xauth:  error in locking authority file /session/Xauthority
```

The client never reached Wine. Its phases went `starting → checking_client → checking_libraries → error` in under three seconds, on two attempts.

## Cause

This is the Android hard-link denial that 0.3.0 fixed for the Realm ([Realm package setup](REALM-PACKAGES-0.3.0.md)). SELinux rejects an app's `link(2)` calls with `EACCES`. 0.3.0 added link emulation only to the Realm's PRoot, so the client runtime's PRoot still passed hard links to the kernel. Two steps of the client's display start use them:

- `xauth` locks its authority file by creating `Xauthority-c` and linking it to `Xauthority-l`. libXau treats `EACCES` from `link` as a lock error, so `xauth add` fails before it writes the cookie.
- Xtigervnc then makes its display lock the same way: it writes `/tmp/.tX8-lock` and links it to `/tmp/.X8-lock`. With hard links denied it stops with `Linking lock file (/tmp/.X8-lock) in place failed: Permission denied`.

Devices that allow app hard links, such as the Thor, never reach either failure.

## Change

- `ClientCommand` builds the client PRoot command. It adds `--link2symlink`, as `RealmCommand` does, so every hard link in the client guest is emulated with symbolic links. A host test pins the 0.3.0 command line; the new one may differ only by this option.
- The runner writes the display's cookie itself: one `MIT-MAGIC-COOKIE-1` entry for display `:8`. It uses the wildcard address family, so it does not depend on the guest's hostname. The file is written once, before the X server starts, so it needs no lock.
- Xtigervnc starts with `-nolock`. Each launch gets an empty `/tmp` and one X server, so the lock file protects nothing. With these two changes, starting the display needs no hard links even without emulation.
- One dropped status check no longer ends Play while the server starts. The same log showed one `unexpected end of stream` from the local control connection, which ended an earlier Play attempt. Play now checks again. A timeout, a stopped runtime or three drops in a row still end it.

## Performance

Link emulation makes PRoot also stop when `stat`-family calls (`stat`, `fstat`, `newfstatat`) return, and around `unlink` and `rename`. PRoot already traps these calls for path translation, so emulation adds to calls that are already slow. On an x86-64 test host with the pinned PRoot and seccomp acceleration, a `stat` rose from 65 to 71 µs and an `fstat` from 58 to 61 µs. Untrapped calls stayed at 0.2 µs. The FEX runtime CI now runs its Wine, .NET, Vulkan and audio probes with the client's exact PRoot options, in both PRoot modes.

## Qualification

`scripts/check-client-links.sh` runs on an ARM64 CI host. It uses:

- the exact client runtime the app installs (the v0.2.0 assets, SHA-256 pinned), extracted to its own guest root as the app does. PRoot maps an emulated link back into the guest through the folder that both names share;
- the pinned PRoot with the app's patches, and the client backend the app deploys;
- the app's exact command lines, from `ClientCommand`.

An AppArmor profile denies every hard link with `EACCES`, as SELinux does on the device. AppArmor checks a link after PRoot rewrites the call, so the denial holds in compatibility mode and with seccomp acceleration, the app's default. A seccomp denial would outrank PRoot's own seccomp tracing.

1. Control, with the 0.3.0 command line, accelerated as on the device:
   - the 0.3.0 cookie step fails with `xauth:  error in locking authority file /session/Xauthority`;
   - Xtigervnc with 0.3.0's flags fails with `Linking lock file (/tmp/.X8-lock) in place failed: Permission denied`.
2. The 0.3.1 display start succeeds even on the 0.3.0 command line: Xtigervnc comes up, an X client with the cookie connects, and one without it is refused.
3. With the 0.3.1 command line, in both PRoot modes, every step passes:
   - the 0.3.0 cookie step;
   - hard links in `/session` and `/tmp`;
   - Xtigervnc with its lock;
   - the 0.3.1 display start.

A local reproduction with the same PRoot build matched the device output exactly. It used a seccomp denial in compatibility mode, and it also showed the X server lock failure that would have followed. This qualification simulates the device's denial. A physical Android 16 or 17 device remains the final confirmation.
