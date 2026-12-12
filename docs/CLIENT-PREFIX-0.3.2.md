# Wine prefix setup on Android 16 and later · 0.3.2

## Report

0.3.1's display fix worked on the Pixel 9 Pro (Android 17): the X server, frame bridge and input all started. Four attempts then stopped while preparing Wine, about 0.7 seconds after `wineboot -u` began:

```
RuntimeError: Setup exited with code 1. Open client-prefix.log
```

`client-prefix.log` was the same each time, for two Wine processes:

```
err:virtual:map_image_into_view failed to set 60000020 protection on L"\\??\\C:\\windows\\system32\\ntdll.dll" section .text, noexec filesystem?
err:virtual:map_image_into_view failed to set 60000020 protection on L"\\??\\C:\\windows\\system32\\ntdll.dll" section .hexpthk, noexec filesystem?
err:virtual:virtual_setup_exception stack overflow 416 bytes addr 0x6fffa16720 ...
```

## Cause

This is not a hard link. It is Android's SELinux `execmod` rule.

- Wine 10.13 maps each PE section from its DLL file as a private, read-write file mapping. It then writes to the image: it zero-fills the rest of the header page, and applies relocations and ARM64X fix-ups where needed. Only then does it make the code sections executable with `mprotect`.
- The kernel merges adjacent mappings of the same file. After the first copy-on-write, the merged mapping carries an anonymous-memory record that every piece split from it keeps. Making such a mapping executable requires the SELinux `execmod` permission.
- Android grants `execmod` only to apps that target API 28 or lower, and UO Memento Mobile targets 35. `mprotect` therefore failed with `EACCES`. Wine could not run `ntdll`'s code, and its exception handling, which is also `ntdll` code, overflowed the stack.
- The `ntdll.dll` in question is the runtime's built-in copy (`lib/wine/aarch64-windows`), which Wine names `C:\windows\system32\ntdll.dll`. The failure happens in the first Wine process, before `wineboot` changes the prefix, so no hard link is involved.
- Everything else that works on the Pixel follows the same rules. PRoot maps guest programs executable straight from app storage (file `execute`), and Mono's JIT makes anonymous memory executable (`execmem`). Both are allowed.
- The Thor evidently does not enforce this rule, just as it allows the hard links the Pixel denies.

## Change

- `libmemento-execmod.so` (`native/execmod`) is preloaded into the client's processes. When adding execute permission to a private mapping fails with `EACCES`, it copies the range into anonymous memory, makes that executable and moves it into place with one `mremap`, so no thread sees a gap.
  - Every other `mprotect` result is unchanged.
  - Shared mappings are never replaced.
  - It uses only system calls, because Wine can call `mprotect` from signal handlers.
  - Where `execmod` is allowed, as on the Thor, it never activates.
- The runner puts the library first in `LD_PRELOAD` for every Wine process and records `execmod_fallback` in `client-state.json`. Each process that needs the fallback writes one line to its log: `memento-execmod: Android denied execmod; moved … KiB of code to anonymous memory`.
- Starting the client with **Turnip** on a device without a Qualcomm Adreno GPU now stops at once with a clear message. Turnip drives Adreno through `/dev/kgsl-3d0` and cannot run elsewhere. See "Graphics on the Pixel" below.

## Hard-link audit

Every place that could still create a hard link was checked:

| Where | Result |
| --- | --- |
| Android side: Java, the app's native libraries, the VirGL server | No hard links. Runtime extraction expands archive hard links into copies, and session backups copy files. |
| The launcher's own Python, in both guests | No hard links. |
| Git in the Realm | Clones only from the remote and writes objects by rename (since 0.3.0). |
| Third-party programs in either guest (dpkg, fontconfig, Wine, Xtigervnc and others) | Emulated by PRoot's link2symlink in both guests: the Realm since 0.3.0, the client since 0.3.1. `xauth` and Xtigervnc's display lock no longer link at all (0.3.1). |

Emulation has one limit: an emulated link resolves only when both of its names lie in the same PRoot mount. CI now records every emulated link created during prefix setup in the app's exact layout, and fails if one does not resolve in the guest. It also lists every emulated link created by the Wine, .NET, FNA and audio probes.

## Qualification

The kernel's `execmod` test depends on a detail user space cannot see. `tests/execmod-model.c` therefore models the rule from user space, slightly more strictly: it denies adding execute permission to any private file mapping that is writable or holds copied pages.

- `scripts/check-execmod.sh` runs Wine's mapping sequence in miniature. Without the model the fallback stays inert, and the model reproduces the denial. With the fallback, the same code runs from anonymous memory. A shared mapping stays denied and shared. CI runs this on x86-64, and on the packaged ARM64 build.
- `scripts/check-client-links.sh` uses the exact client runtime and the app's PRoot command line. AppArmor denies every hard link and the model denies `execmod`.
  - 0.3.1's prefix setup reproduces the device log: `ntdll.dll`'s `.text` protection fails and setup exits with an error.
  - 0.3.2 repairs that partial prefix in accelerated mode, as the Pixel will. It then builds a new prefix in compatibility mode.
  - In both cases every emulated link resolves.
- The FEX runtime probes (Wine, .NET JIT and garbage collection, FNA Vulkan, WASAPI audio) run in both PRoot modes with the model and the fallback. CI checks that the fallback actually ran.

A physical Android 16 or 17 device remains the final confirmation.

## Graphics on the Pixel

The Pixel 9 Pro has an Arm Mali GPU, so Turnip cannot run on it. **VirGL** (OpenGL through Android's own GPU driver) and **Software** remain. VirGL was found unstable on the Thor in 0.1.12 ([VirGL comparison](CRASH-0.1.12-VIRGL.md)), and neither renderer has been tested on a Mali GPU.
