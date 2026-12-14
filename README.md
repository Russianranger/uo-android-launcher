# UO Memento Mobile

## Official release 0.4.2

[Download the APK](https://github.com/Russianranger/uo-android-launcher/releases/download/v0.4.2/UO-Memento-Mobile-0.4.2.apk) · [Release and checksums](https://github.com/Russianranger/uo-android-launcher/releases/tag/v0.4.2) · [Instructions](docs/UO-Memento-Mobile-0.4.2-Instructions.txt)

**Typed chat commands keep every letter.** The in-game **Keyboard** dialog sent `-syncfps` as `cfps`: TazUO clears its chat box when it acts on a chat prefix such as `-`, `/` or `: `, and the letters typed together with the prefix went with it. The dialog now pauses briefly after a prefix, as a person typing would. TazUO's "monitor supports 60 fps" notice is expected at the 30 FPS target; change the rate in **Client options → Game & display target**, not with `-syncfps`.

**Faster Turnip frame delivery (Adreno, experimental, 0.4.1).** **Client options → Faster Turnip frame delivery** lets the game start its next frame while the GPU finishes the last one: a background thread sends finished frames to the display through shared memory instead of the game waiting for the GPU and copying each frame itself. Off by default. On an AYN Thor it cut the game's time to present a frame from 5.6 ms to 1.3 ms at the same 30 FPS ([details](docs/PRESENTATION-0.4.1.md)).

**Capture frames as they arrive (0.4.1).** Native Surface grabs each new frame as soon as the game draws it, at most at your display target, instead of on a fixed timer. On by default; turn it off in Client options to compare.

**Guided Build tab (0.4.0).** **Build** lists setup in order: realm runtime, Mono compiler, pull and build the server, import the client, client runtime and .NET. Finished steps show a checkmark read from what is installed, so they stay when you leave and come back; **Back to Play** returns to the launch panel. Pull & update world and the offline imports now live in Build.

**Experimental Mali support (0.4.0).** On phones without an Adreno GPU, such as Pixels, **Client options → Experimental Mali support** runs VirGL through ANGLE on the phone's Vulkan driver. It is opt-in, untested on Mali so far, and never shown on Adreno phones, whose graphics are unchanged ([details](docs/MALI-0.4.0.md)).

**Wine setup fix for Android 16 and later (0.3.2).** Wine no longer stops with `failed to set … protection on … ntdll.dll … noexec filesystem?` on devices that enforce Android's app memory rules, such as a Pixel 9 Pro. Every remaining source of hard links was also audited. Turnip graphics now say at once when a device has no Adreno GPU ([cause and qualification](docs/CLIENT-PREFIX-0.3.2.md)). 0.3.2 installs over 0.3.0 and 0.3.1 and keeps your world.

**Client start fix (0.3.1).** The client no longer stops with `xauth: error in locking authority file` on devices that deny apps hard links, such as a Pixel 9 Pro on Android 17. Starting the display now needs no hard links, and the client runtime emulates them like the Realm runtime ([cause and qualification](docs/CLIENT-DISPLAY-0.3.1.md)). 0.3.1 installs over 0.3.0 and keeps your world.

**New app identity (0.3.0).** 0.2.22's signing key was lost, so 0.3.0 installs as a new app (`io.github.russianranger.uomemento.mobile`) next to the old one. From now on it is signed with a permanent key ([signing](docs/SIGNING.md)). Move your world with **Saves → Save & export** in the old app, or everything with a complete session backup, then import it in the new app.

**Update your world the Memento way (0.3.0).** **Realm → Forge the server → Pull & update world** automates Memento's upgrade guide. It backs up your current world, installs the new release, and copies your Info, Saves and Backups into it, so accounts, characters, items and houses carry over. **Preserve old accounts** is checked by default; unchecking it starts over in the release's own world, after a confirmation ([details](docs/WORLD-UPDATE-0.3.0.md)).

**Android 16 setup fix (0.3.0).** **Prepare Mono compiler** no longer fails on devices that deny apps hard links, and it repairs an interrupted package step ([cause and qualification](docs/REALM-PACKAGES-0.3.0.md)). The launcher builds the newest Memento (`d30bef6`). This release also contains the optional Thor companion below, which is off by default.

## Thor companion test · 0.2.27

**Pack → ⋯** now opens item controls. Use an item, move a full or partial stack between your bags, equip a wearable item or return gear to the backpack. Tap a bag to browse it and choose **Open in game** to load it on the main screen. [Controls and installation](docs/UO-Memento-Mobile-0.2.27-Instructions.txt)

**Imported saves** now receive any missing literal settings from the installed server's matching local source. This repairs the older save error for `S_AllowTravelToSpecialPlaces` on the next Play or Start server. Keep the existing world and launch it normally. See [save compatibility and device checks](docs/UO-Memento-Mobile-0.2.26-Instructions.txt).

**Client → Client options → Thor second screen** adds Map, Status, Skills, Journal, Pack and Actions on the lower touchscreen. Browse loaded bags and equipment, star supplies for totals on Map and Status, or tap a function key or controller shortcut. Assign macros in TazUO and name the buttons in Client options.

The companion defaults off. It runs locally with the supported TazUO 5.2.0 client and Smooth world loading enabled. The upper display keeps its existing settings. The signed **UO Memento Thor** APK updates Thor 0.2.23 through 0.2.26 in place. Keep your existing installation and world. See [setup and controls](docs/UO-Memento-Mobile-0.2.25-Instructions.txt) and [implementation and tests](docs/THOR-COMPANION.md).

Mobile 0.2.22 and Thor use separate private data. Only run one local realm at a time. For a 0.2.22 backup that stops at `rootfs/opt/uo`, see the [one-time, offline backup repair](docs/UO-Memento-Mobile-0.2.24-Instructions.txt). The new app automatically repairs inaccessible PRoot mount folders during its own backups. The original app keeps its own private data.

## Official release 0.2.22

[Download the APK](https://github.com/Russianranger/uo-android-launcher/releases/download/v0.2.22/UO-Memento-Mobile-0.2.22.apk) · [Release and checksums](https://github.com/Russianranger/uo-android-launcher/releases/tag/v0.2.22)

Runtime extraction now copies archive hard links into ordinary files, addressing devices that deny Android hard-link creation. The accepted Realm and Wine/FEX archives stay unchanged. Both exact archives passed host extraction checks under simulated `EACCES`; a physical Android 16 setup test remains pending.

**Realm setup & updates → step 2** now offers **Upstream** (`Jascen/ultima-memento`, the default), **My source** (`Russianranger/ultima-memento`), or a custom public HTTPS Git source, with a branch/tag/commit field. Offline server ZIP import stages validated source; **Compile staged server source** is a separate step. Installing this APK does not change an existing deployed server.

**Journal** adds complete session backup/export and preview/restore, including installed runtimes, server/source, world, imported client/assets, Wine prefix, .NET, controller mappings and launcher choices. Restore validates before closing the current session and requires a complete local snapshot before replacing an existing installation. App exports, logs and temporary/download caches are excluded; the archive list keeps export available after picker cancellation. Allow room for the imported ZIP, unpacked replacement and automatic backup in addition to the existing installation.

The [physical 0.2.20 Thor comparison](docs/THOR-0.2.20-ANALYSIS.md) confirms the scoped map-metadata optimization: marked cold-interior main-thread chunks peaked at 5.795 ms, versus the prior 6,578.185 ms interior chunk. Every completed map-1 chunk in emitted windows used three original length getters instead of 2,115. Recorded marked outdoor/interior frame gaps stayed below 250 ms. A separate initial-world packet-55 stall remains documented; this release carries forward the tested client behavior.

Install **UO-Memento-Mobile-0.2.22.apk** over the current app, retaining data, client, saves and accepted Wine/FEX runtime. Leave **Faster map loading** and **Smooth world loading** ON; turn **Cold-load timing (Thor test)** OFF for normal play. Keep optional SDL OFF and your working Surface, graphics, audio, controls and server settings. See the [short instructions](docs/UO-Memento-Mobile-0.2.22-Instructions.txt) and [setup, session backup and device checks](docs/SETUP-AND-SESSION-0.2.22.md). The prior diagnostic path and reversible option remain available. Release download links are populated when 0.2.22 is published.

## Updating to 0.2.20

This update targets the [measured 0.2.19 bottleneck](docs/THOR-0.2.19-ANALYSIS.md): 2,115 file-length checks consumed 6.56 seconds of a 6.58-second cold interior chunk. **Client options → Faster map loading** defaults ON and reuses successful map-length checks only while one synchronous chunk is constructed. New chunks reread lengths, replaced readers are observed, and the general file reader remains live.

Install **UO-Memento-Mobile-0.2.20.apk** over the current app, retaining data, imported client, caches and Wine/FEX runtime. Keep optional SDL OFF and your working Surface, audio, control and server settings. The [focused cold/warm test](docs/UO-Memento-Mobile-0.2.20-Instructions.txt) used the previous 0.2.19 export as its before baseline; [physical improvement is now confirmed](docs/THOR-0.2.20-ANALYSIS.md). Turning Faster map loading OFF and restarting restores the previous supported client, including its existing diagnostic path. See [scope, invalidation and qualification](docs/OPTIMIZATION-0.2.20.md).

## Updating to 0.2.19

This diagnostic release measures work inside synchronous map-chunk loading, identified in the [0.2.18 Thor test](docs/THOR-0.2.18-ANALYSIS.md). Separate bounded chunk summaries report map/coordinates and time spent in file-length checks, terrain height/stretching, construction, marker lookup and tile insertion. It preserves live file changes and the working rendering/runtime settings; no new performance optimization is assumed.

Install **UO-Memento-Mobile-0.2.19.apk** over the current app, retaining data, client, caches and Wine/FEX runtime. Keep **Use SDL 3.4.16 (optional) OFF**, enable **Cold-load timing (Thor test)** for one marked cold/warm outdoor and interior session, and export the complete Journal ZIP. Then disable cold timing for normal play. See the [short procedure](docs/UO-Memento-Mobile-0.2.19-Instructions.txt) and [record guide](docs/DIAGNOSTICS-0.2.19.md).

## Updating to 0.2.18

This corrective diagnostic release addresses the black screen before login reported with 0.2.17. The client was progressing through startup assets extremely slowly: the new resource observer made two Wine CPU-time queries for each tiny primitive read. 0.2.18 removes those resource-scoped CPU queries while retaining wall/self/FNA/lock/allocation records, frame/EndDraw/native CPU measurements and bounded graphics correlation. Resource-window overhead is now visible even before the first game frame. See the [device evidence](docs/THOR-0.2.17-STARTUP-REGRESSION.md).

Install **UO-Memento-Mobile-0.2.18.apk** over the current app, keeping data/runtime/client. Leave **Use SDL 3.4.16 (optional) OFF**, use **Cold-load timing (Thor test) ON** for the launch check, and keep the working Turnip / Native Surface / changed regions / Smooth world loading / music / layout / input settings. See the [short procedure](docs/UO-Memento-Mobile-0.2.18-Instructions.txt) and [updated diagnostic guide](docs/DIAGNOSTICS-0.2.18.md).

The [October 4 Thor test](docs/THOR-0.2.18-ANALYSIS.md) confirms login recovery, with first Update reached in about 46 seconds and smooth marked warm revisits. Cold stutters remain: the largest interior freeze contains 6.75 seconds in synchronous chunk loading during packet handling, and two outdoor Draw stalls contain the same chunk boundary. The next investigation targets work inside chunk loading; no further SDL, atlas or packet-budget change is selected by this evidence. Turn cold timing OFF for normal play.

## Updating to 0.2.17

This diagnostic pass follows the measured native fence/submission stalls and the remaining long Draw time. **Cold-load timing (Thor test)** adds resource/loading/lock observations and bounded Vulkan fence, submission and command/resource correlation. It retains the existing frame, packet, atlas, GC/CPU and Android presentation records. Enable it for a fresh marked outdoor/interior/retrace test, then export the complete Journal ZIP.

The diagnostic session uses **original SDL 3.2.27**, including restoration from the verified backup if the optional update preference was left on. Keep **Use SDL 3.4.16 (optional)** OFF on Thor. Install **UO-Memento-Mobile-0.2.17.apk** over the working app with data/runtime/client retained; keep current Turnip, Native Surface, changed regions, Smooth world loading, music caching, 60 FPS, layout, audio and controller choices. See the [short procedure](docs/UO-Memento-Mobile-0.2.17-Instructions.txt) and [record guide and limits](docs/DIAGNOSTICS-0.2.17.md). This pass adds diagnostics; the logs still determine the next performance change.

## Updating to 0.2.16

This diagnostic build investigates the remaining cold first-visit pauses measured on Thor. **Client → Client options → Cold-load timing (Thor test)** adds bounded individual long-frame records, FNA/native Vulkan timing and **Mark test phase** in the touch menu. It defaults off. Enable it for one fresh outdoor/interior/re-entry/retrace session, then export the complete Journal ZIP before selecting the next optimization.

Install **UO-Memento-Mobile-0.2.16.apk** over the working app, retaining data/runtime/client, the current 60 FPS and other settings. Keep Smooth world loading on and the older detailed/crash tracing off. See the [short Thor procedure](docs/UO-Memento-Mobile-0.2.16-Instructions.txt) and [record guide, reversibility and limits](docs/DIAGNOSTICS-0.2.16.md). This release makes no new performance optimization or claim that the stutters are fixed.

Keep **Use SDL 3.4.16 (optional)** OFF on Thor. The device comparison ended in an Android low-memory termination; the earlier recommendation to enable it is withdrawn. Turning it off and starting a fresh client restores the verified original library from its retained backup. See the [failure evidence and recovery procedure](docs/THOR-0.2.16-SDL-FAILURE.md).

## Updating to 0.2.15

The touch quick-menu return action now says **Back to Launcher Menu**; matching display-failure messages use the same destination. Install **UO-Memento-Mobile-0.2.15.apk** over your working app, retaining its data/runtime/client. This release contains the wording correction and [0.2.14 Thor telemetry analysis](docs/THOR-0.2.14-ANALYSIS.md); it introduces no new performance change. See the [short device check](docs/UO-Memento-Mobile-0.2.15-Instructions.txt).

## Updating to 0.2.14

The latest first-visit traces show repeated FNA presentation waits while Android copy/post stays inexpensive. This update coalesces adjacent new terrain/animation atlas uploads on the supported Turnip client, reducing separate GPU upload commands with unchanged sprite pixels and ordering. Staging is bounded to 4 MiB; drawing, readbacks, mutations and disposal flush it before proceeding. It retains the Surface geometry fix, packet budget, music cache and existing launcher features.

Install **UO-Memento-Mobile-0.2.14.apk** over your working app after logging out and saving/stopping the session. Keep app data and the installed runtime/client. Keep your current 60 FPS and other settings, **Smooth world loading** on, and **Render trace** / **Managed diagnostics** off. Compare the same fresh route/interior with two revisits, then export Journal logs. See the [device checklist](docs/UO-Memento-Mobile-0.2.14-Instructions.txt) and [implementation and limitations](docs/OPTIMIZATION-0.2.14.md). Actual improvement on Thor still requires this comparison.

## Updating to 0.2.13

This diagnostic update isolates first-visit area and interior stalls. The latest 0.2.12 Thor logs show that repeated Surface setup is fixed, while one network/update stall lasted about 4.5 seconds and other long frame gaps occurred outside the existing update timings. Warm routes were much smoother. Those measurements do not yet identify which asset, packet handler or graphics operation caused the pauses.

With **Smooth world loading** enabled, the existing five-second summaries now include registered packet-handler dispatch timing and packet IDs, separated by network/plugin origin, plus game drawing, presentation and music-switch timing. This adds evidence for the next loading change; it does not change asset loading, texture creation, graphics calls or the existing packet budget.

Install **UO-Memento-Mobile-0.2.13.apk** over your working app after logging out and saving/stopping the session. Keep app data and the installed runtime/client. The exact supported client is upgraded from its verified original backup on launch; no runtime reinstall or client reimport is needed. Keep your current 60 FPS, resolution, graphics and audio settings, **Smooth world loading** on, and **Render trace** / **Managed diagnostics** off. Start a fresh client, reproduce a cold route and first interior visit, then repeat them two or three times in the same process. Note the clock time and action at each large stutter, then export support logs from Journal. See the [short device checklist](docs/UO-Memento-Mobile-0.2.13-Instructions.txt) and [evidence and diagnostic scope](docs/OPTIMIZATION-0.2.13.md).

## Previous update: 0.2.12

Native Surface now retains its successful buffer configuration for the current Surface reader. A larger onscreen view no longer causes buffer setup and a forced full redraw on every changed frame. New readers and actual game-resolution changes still configure and redraw a complete baseline; Android's returned redraw bounds remain authoritative.

Install **UO-Memento-Mobile-0.2.12.apk** over your working app after logging out and saving/stopping the session. Keep app data and your installed runtime/client. Leave **Send changed regions** enabled and compare cursor/gump movement, walking and app resume using the [device checks](docs/UO-Memento-Mobile-0.2.12-Instructions.txt) and [fix details](docs/OPTIMIZATION-0.2.12.md).

## Previous update: 0.2.11

The app is now named **UO Memento Mobile**. It updates the existing Recovery installation with the same application identity and certificate; keep app data and your installed runtime/client.

Native Surface can deliver exact changed regions instead of a complete image on every changed frame. It redraws Android's returned Surface bounds from a complete retained image, including buffer-age expansion. Initial connections, resizing and broad changes still deliver full frames. Full X11 readback is retained.

**Client → Client options → Send changed regions** is enabled by default. Turn it off and restart the client for a full-frame comparison. Capture, transport, comparison, copy and Surface counters distinguish smaller transfers from actual device savings; display posts are not game FPS.

Install **UO-Memento-Mobile-0.2.11.apk** over Recovery after logging out and saving/stopping the session. See the [device checks](docs/UO-Memento-Mobile-0.2.11-Instructions.txt), [delivery design and measurement guide](docs/OPTIMIZATION-0.2.11.md) and [release notes](docs/RELEASE-NOTES.md).

## Previous update: Recovery 0.2.10

This pass adds a persistent backup browser, a touch-friendly server settings editor, complete session controls, and four generated UO-inspired backgrounds that follow the selected tab.

1. Log out, save and stop your existing session, then install **UO-Memento-0.2.10-Recovery.apk** over Recovery, keeping app data. Your working runtime, client, graphics and audio settings are retained.
2. Use **Save & close session** next to Play to close the client, save the world and close the realm runtime. During Play startup, **Cancel launch & close** requests the same graceful shutdown. The notification uses the same sequence.
3. In **Saves**, **Save & export** closes the client, saves/stops the server, creates a three-folder ZIP and opens Android's destination picker. The persistent list shows existing app backups, creation times, sizes and completed exports; it is available with the runtime off. You can preview, restore, export or delete an app copy, or explicitly remove older copies while keeping the newest 3, 5 or 10. Nothing is pruned automatically.
4. **Import & preview a ZIP** displays included folders and file counts before restoration. Confirming a restore saves/closes the current session first and automatically creates a pre-restore backup. Existing app archives remain in the list after restoration. Only `Info`, `Saves` and `Backups` are transferred.
5. In **Realm → Server settings**, load the installed settings, search or select a category, and edit values. Stop the server before applying. The app validates values and compiles the candidate settings before an atomic replacement. **Discard edits** resets the draft; **Undo last applied edit** restores the exact previous settings file. Local connection values are managed by the launcher; custom expressions and settings defined in a custom override file are preserved and shown read-only.

See [release notes](docs/RELEASE-NOTES.md), [device test instructions](docs/UO-Memento-0.2.10-Instructions.txt) and [artwork prompts](docs/ARTWORK-0.2.10.md).

## Previous update: Recovery 0.2.9

This update limits save-data transfers to **Info, Saves and Backups**, groups client settings in a collapsed **Client options** menu, and adds **Play Memento** to open the realm runtime, start the server, wait for it to be ready, and launch TazUO.

1. Stop the client and save/stop the realm, then install **UO-Memento-0.2.9-Recovery.apk** over Recovery, keeping app data. Existing installations do not need their runtimes or client imported again.
2. Tap **Play Memento** after setup is complete. **Start server** also opens the installed realm runtime automatically. First-time installation and repair controls are under setup sections.
3. Open **Client options** to change graphics, resolution, display mode, FPS, audio, performance or diagnostic settings. Your existing values are retained; restart the client to apply changes.
4. Use **Saves** to export or import save data. New ZIPs contain only `Info/`, `Saves/` and `Backups/`; installed `Data` and server files are not replaced by an import. Save and stop the server before transferring data.

See [release notes](docs/RELEASE-NOTES.md) for the supported archive formats and device checks.

## Previous audio update: 0.2.8

This update targets audio delivery overhead with buffered socket reads and playback-worker priority. It keeps the working 40 ms audio ring and immediate startup behavior, along with the existing Wine/FEX runtime, music cache, world-loading budget, graphics, controls and viewport.

1. Stop the client and save/stop the realm, then install the APK over **UO Memento Recovery**, keeping app data. No runtime reinstall or client reimport is needed.
2. Keep your existing settings. The tested baseline is **Client acceleration**, **WASAPI**, **Turnip / Native Surface**, **30 FPS**, and **1280×720 with the 1098×720 world view**.
3. Leave **Smooth audio delivery**, **Smooth world loading** and **Cache music folder during loading** enabled.
4. Test music, short sound effects and the same walking route for 10–15 minutes, including the first few minutes after launch. Log out and export support logs. If audio is worse, turn **Smooth audio delivery** off, stop and relaunch the client, and compare the same route. This restores ordinary worker priority and unbuffered reads.
5. Open the world map, close it and reopen it. Its first image generation is already cached by TazUO; compare the second opening without deleting the cache. Report if the long pause repeats on the same unchanged map.

Audio gains still need device testing. See [release notes](docs/RELEASE-NOTES.md) and [audio and map investigation](docs/AUDIO-0.2.8.md). The retained world-loading patch applies only to the checksum-matched TazUO 5.2.0 DLL; see [its verification details](docs/OPTIMIZATION-0.2.7.md).

## 0.1.1 recovery build

The original preview's signing key was not saved by CI, so 0.1.1 installs separately as **UO Memento Recovery**. Keep the original app installed; do not clear its data. The new APK fixes log export and the evidenced Wine startup issues.

Use the [recovery guide](docs/RECOVERY.md) to copy your complete installation with the supplied ADB tool, or export the world from the old Saves tab and set up the recovery app separately. The tool can also export the old logs without using the broken export button.

After migration, retry **Play Memento** and export a support ZIP from the Journal. World entry is now verified on the Thor; longer-session stability is still under investigation.


A standalone ARM64 Android launcher for **Ultima Memento + the imported Windows TazUO client**, with a gold UO shield and a retro fantasy interface.

## First test on the AYN Thor

1. Install the APK. Open **Build** and follow its steps in order, starting with **Install realm runtime** and **Prepare Mono compiler**. These first downloads require internet.
2. In step 3, select **Upstream** (the default, `Jascen/ultima-memento`), **My source** (`Russianranger/ultima-memento`), or a custom public HTTPS Git repository. Use **Pull & compile** with `main`, a tag or a commit SHA. The staged source and compiled revision appear separately. For offline server setup, **Import server source ZIP**, then explicitly **Compile staged server source** after preparing Mono and importing the complete client.
3. In **Build → Import your Memento client**, import your **complete Windows Memento client folder or ZIP**, including `TazUO.exe` (or `ClassicUO.exe`), its DLL/runtimeconfig, and the Memento asset directory. ZIPs may contain an outer folder. Include exactly one client and one asset directory with `tiledata.mul`, `cliloc.enu`, and `map0.mul`. Your imported settings, client version, credentials and plugins are retained; the server address and asset path are prepared for this app.
4. Select **Install FEX runtime**, then **Prepare required .NET**. The app detects the required version and x64/x86 architecture and downloads Microsoft's matching portable runtime with SHA-512 verification. A self-contained client uses its included runtime.
5. Tap **Start server** at the top. Wait for **ONLINE**; first-start script compilation can take several minutes. If it fails, read `server.log` in Journal.
6. Tap **Play Memento** with **Turnip 26 · Vulkan**, **1280×720**, **Native Surface**, **30 FPS**, WASAPI audio and client acceleration enabled. Use **Client options → Test Wine desktop** if client startup fails. The gear menu provides keyboard, Esc, mappings and return to the launcher.
7. Log in, enter the world, move, open inventory, test targeting and audio. LT cycles the four initial layers and displays the active layer at the top. Map your TazUO macros to the chosen keys. Do not enable conflicting native controller bindings in TazUO.
8. Log out, use **Save & close session**, restart the server and confirm the character and items persist. Use **Saves** to export world save folders, or **Journal → Back up & export complete session** for the installed runtimes, client, world and settings together. Review and test restore with a disposable session; export the automatic pre-restore snapshot. Use **Journal → Export support logs** to report any issue.

This is an initial device-test preview. Android compilation, automated input/import/backup checks and CI server compilation are distinct from a successful Thor game session. The previous Box64 runtime reached the world on the Thor but remained unstable. The new FEX runtime requires a fresh device session. VirGL/OpenGL and software rendering are comparison paths. The app does not invoke installed Winlator or Termux.

## Controller methodology

The input engine, relative mouse transport, editable profiles, up to six named layers, hold/cycle/switch actions, and on-screen layer notification are adapted from TRASC. Inputs release on focus loss, disconnect, layer changes and menus.

| Control | Initial action |
|---|---|
| Left stick | Arrow keys (TazUO movement) |
| Right stick | Mouse pointer |
| RB / LB | Left / right mouse button |
| LT / RT | Next layer / Tab |
| A / X / Y / B | F / 1 / 2 / 3 |
| D-pad up / right / down / left | 4 / 5 / 6 / 7 |
| Select / Start | Esc / I |
| L3 / R3 | Home / C |

## Storage and world updates

Everything is app-private, independent of TRASC. Uninstalling deletes it, so export backups first. Server state is saved through a Memento Timer on its main thread, followed by `World.WaitForWriteCompletion()`. A missing save acknowledgement leaves the server running and reports the failure. Source updates back up and preserve `Saves`, `Info`, `Data` and `Backups`, compile in staging, and retain the previous deployment. No changes are pushed to the Memento source repository.

Save-data archives contain only `Info`, `Saves` and `Backups`, matching the [Memento upgrade procedure](https://github.com/Jascen/ultima-memento/releases/tag/2.4.1). They exclude `Data`, game assets, compiled server files and runtime downloads. Imports preserve the installed server and `Data`, stage the replacement save folders, and back up the current save data before activating it. Failed or unsafe client imports leave the existing client intact. Updates preserve existing configuration; changes to upstream settings may need review against your retained `Info` files.

Journal's complete session archives additionally include the installed Realm and FEX/Wine runtimes, Mono compiler, deployed server and staged source, `Data`, full imported client/assets, Wine prefix, .NET, controller mappings and launcher/source preferences. They exclude app export archives, logs, temporary/staging state and downloadable Git caches. Restore replaces all backed installation components, removes components absent from the selected backup, and preserves existing app export ZIPs. Before replacing an existing installed Realm, it must create a complete local snapshot; insufficient storage or a failed save/snapshot stops restoration. See the [complete session guide](docs/SETUP-AND-SESSION-0.2.22.md).

## Build

.NET SDK 10, JDK 17, Gradle 8.11.1, Android SDK 35/build tools 35.0.0:

```sh
python3 -m unittest discover -s tests -v
bash scripts/check-input.sh
bash scripts/check-client-readiness.sh
bash scripts/check-tar-extractor.sh
bash scripts/check-session-archive.sh
python3 scripts/prepare-assets.py
bash scripts/build-diagnostics.sh
# On an ARM64 Docker build host, rebuild the two changed native endpoints:
bash scripts/build-audio.sh
bash scripts/build-presentation.sh
python3 scripts/package-bridges.py
gradle --no-daemon :app:assembleDebug :app:lintDebug
```

The APK bundles verified ARM64 PRoot, display, audio, VirGL and Turnip components plus DXVK 2.7.1 D3D11/DXGI for x64 and x86. The server runtime currently reuses TRASC's Debian compiler rootfs and installs Mono into this app's separate copy; the client runtime is built separately from pinned Wine ARM64EC and FEX sources in `client-runtime/Dockerfile`. It contains no Box64 or x86 Linux libraries. The APK retains the existing in-app display, controller and audio transports. Runtime downloads validate their manifests and checksums. Offline archive imports are available for both rootfs downloads.

The internal Java/JNI namespace is retained for compatibility with the reused native display library; the current Android application ID is **`io.github.russianranger.uomemento.recovery`**. Realm control binds `127.0.0.1:18785`, game service `127.0.0.1:2593`; client X11 uses `:8` with a random cookie and local Unix sockets. No RFB TCP listener is exposed.

See [component provenance](docs/COMPONENTS.md) and [release notes](docs/RELEASE-NOTES.md).
