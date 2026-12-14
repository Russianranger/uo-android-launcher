# UO Memento Mobile 0.4.2 — Typed chat commands keep every letter

**Typed commands arrive whole.** Typing `-syncfps` in the in-game menu's **Keyboard** dialog (gear button) ran `cfps` instead. The dialog sends the whole line at once. TazUO clears its chat box in the game update after it sees a chat prefix such as `-` (command), `/` (party) or `: ` (emote), so the letters that arrived together with the prefix were erased: `-syn` one time, `-sy` or `-s` another. The dialog now waits a quarter of a second after a prefix, as a person typing would, and then sends the rest. Text without a prefix is sent at once, as before.

**About the "monitor supports 60 fps" notice.** At the default 30 FPS target, TazUO says your monitor supports 60 fps and suggests `-syncfps`. That is expected: the virtual display reports 60 Hz. `-syncfps` raises only the game's own limit, not the display capture, and the launcher sets it back at the next launch. To change the rate, use **Client options → Game & display target**; its description now says so.

**Faster Turnip frame delivery, measured on a Thor.** In two sessions on an AYN Thor at 1280×720 and 30 FPS, one with the option on and one off, presenting a frame took the game 1.3 ms instead of 5.6 ms. Both held 30 FPS. The background thread logged no errors and skipped no frames. The longer pauses in both sessions came from the game loading things (logging in, music, new map art), not from presenting. The option stays off by default.

0.4.2 installs over 0.4.1, 0.4.0 and 0.3.x with the same permanent key, and keeps your world and settings.

# UO Memento Mobile 0.4.1 — Faster Turnip frame delivery and change-timed capture

**Faster Turnip frame delivery (Adreno, experimental).** With Turnip graphics, the game waited for the GPU to finish each frame and then copied the whole picture through the display connection before it could start the next one. **Client options → Faster Turnip frame delivery** hands each frame to a background thread instead: the GPU copies it into cached memory, the game continues, and the thread sends it to the display through shared memory. It is off by default and has not run on a phone yet; turn it off if the picture freezes or stays black. It appears only on Adreno phones such as the Thor. Details: [PRESENTATION-0.4.1.md](docs/PRESENTATION-0.4.1.md).

**Capture frames as they arrive.** Native Surface used to grab the screen on a fixed 30 or 60 Hz timer, so a new frame could wait most of an interval and some frames were shown twice or skipped. It now grabs each frame as soon as the game draws it, still at most at your display target. This is on by default for every graphics option; turn it off in Client options to compare.

**Measuring it.** With Cold-load timing on, support logs record how long presenting takes, and with the new option on, `TURNIP_PRESENT` lines record the background thread's timings. Send one export with the option off and one with it on, from the same route.

0.4.1 installs over 0.4.0 and 0.3.x with the same permanent key, and keeps your world and settings.

# UO Memento Mobile 0.4.0 — Guided Build tab and experimental Mali graphics

**Build, one step at a time.** A new **Build** tab gathers setup in order: install the realm runtime, prepare the Mono compiler, pull and build the server, import your Memento client, install the client runtime and prepare .NET. Each finished step shows a checkmark and folds away; the next step is highlighted. The checkmarks come from what is installed, so they stay when you leave the app, restart it or restore a session backup. **Back to Play** returns to the launch panel. A new or unfinished installation opens on Build, and a missing prerequisite during Play now points to its step. Pull & update world and the offline imports moved here from Realm and Client; Server settings and Client options stay where they were.

**Experimental Mali support.** On phones without an Adreno GPU, such as Pixels, **Client options → Experimental Mali support** runs VirGL through [ANGLE](https://chromium.googlesource.com/angle/angle) on the phone's Vulkan driver instead of its OpenGL ES driver, which Termux users report failing on Mali. It is off by default and selects VirGL when turned on. These phones now start on VirGL, and Turnip is shown as needing an Adreno GPU. Adreno phones, including the Thor, keep their existing graphics paths unchanged and never see the option. The ANGLE build comes from Termux's signed repository and is checksum-verified in CI ([details](MALI-0.4.0.md)). It has not been tested on a Mali phone yet; if graphics fail, turn it off and send support logs.

0.4.0 installs over 0.3.x with the same permanent key, and keeps your world and settings.

# UO Memento Mobile 0.3.2 — Wine setup fix for Android 16 and later

**Wine starts on stock Android.** With 0.3.1's display fix, the Pixel 9 Pro reached the next step and stopped while preparing Wine: `Setup exited with code 1`, with `failed to set 60000020 protection on … ntdll.dll section .text, noexec filesystem?` in `client-prefix.log`. This was not a hard link. Android does not let apps that target current Android versions make a file mapping executable after writing to it (SELinux `execmod`), and Wine loads its code exactly that way. A small library, `libmemento-execmod.so`, now moves such code into anonymous memory, which apps may make executable. It acts only when Android refuses, so other devices are unaffected. CI reproduces the device error with a model of Android's rule, then builds the prefix and runs the Wine, .NET, graphics and audio probes past it ([details](CLIENT-PREFIX-0.3.2.md)).

**Hard links, audited.** Every remaining source of hard links was checked: the Android side, the launcher's own code, Git, and the programs inside both runtimes. Those inside the runtimes are emulated since 0.3.0 and 0.3.1. CI now also checks that every emulated link the client's setup creates still resolves.

**Clear message for non-Adreno GPUs.** **Turnip** graphics need a Qualcomm Adreno GPU. On other devices, such as the Pixel's Mali GPU, Play now says so at once instead of failing inside Vulkan. Choose **VirGL** or **Software** in Client options; neither has been tested on a Mali GPU yet.

0.3.2 installs over 0.3.0 and 0.3.1 with the same permanent key, and keeps your world and settings.

# UO Memento Mobile 0.3.1 — Client start fix for Android 16 and later

**The client starts on devices that deny hard links.** On a Pixel 9 Pro running Android 17, Play stopped right after the server came up, with `Command '['xauth', …]' returned non-zero exit status 1`. The support log showed `xauth: error in locking authority file /session/Xauthority`. Android denies apps hard links, and xauth locks its file with one. The X server's display lock, the next step, uses one too. The client runtime now emulates hard links inside PRoot, as the Realm runtime has since 0.3.0. The launcher also writes the display's login cookie itself and starts the X server without a lock file, so starting the display needs no hard links at all. CI reproduces both device failures with hard links denied, then starts an authenticated display in both PRoot modes ([details](CLIENT-DISPLAY-0.3.1.md)).

**Steadier Play.** While the server was starting, one dropped status check could end Play with `unexpected end of stream`. Play now checks again. A stopped runtime or repeated failures still end it.

0.3.1 installs over 0.3.0 with the same permanent key, and keeps your world and settings. Coming from 0.2.22 or earlier, see the 0.3.0 notes below to move your world to the new app.

# UO Memento Mobile 0.3.0 — New app identity, Update World and Android 16 setup fix

**A new app with a permanent key.** The signing key of UO Memento Mobile 0.2.22 was lost, so Android cannot update it. 0.3.0 is a new app, `io.github.russianranger.uomemento.mobile`, that installs next to the old one. It is signed with a permanent key that lives in repository secrets and offline copies. CI can no longer generate, cache or lose it ([signing](SIGNING.md)).

To move your world, use **Saves → Save & export** in the old app and import that ZIP in the new one. To move everything, use **Journal → Back up & export complete session**. Run only one app at a time, and uninstall the old app once the new one plays your world.

**Update your world the Memento way.** **Realm → Forge the server → Pull & update world** automates Memento's upgrade guide. It backs up your current world as "Before world update", installs the new release, and copies your Info, Saves and Backups into it, so accounts, characters, items and houses carry over. **Preserve old accounts** is checked by default; unchecking it starts over in the release's own world, after a confirmation. Data now comes from the release, as in Memento's steps, instead of the previous Data overriding updated game files ([details](WORLD-UPDATE-0.3.0.md)).

**Android 16 Realm setup.** On some Android 16 devices, including a Pixel 9 Pro, **Prepare Mono compiler** failed with `Command failed (code 100)`, and every retry failed again. Android denied the hard links that Debian's package manager needs, which left package setup interrupted. The Realm runtime now emulates hard links inside PRoot, and setup finishes an interrupted package step before installing. CI reproduces the device failure with hard links denied, then repairs it and installs Mono ([details](REALM-PACKAGES-0.3.0.md)). Support log exports now include the Android version and security patch.

**Newest Memento.** The launcher compiles the newest Memento (`d30bef6`, fork and upstream `main`). It updates older worlds to it and adds the new `S_AllowTravelToSpecialPlaces` setting. Relic boxes, house remodeling tools and achievements now use TazUO tap areas, which the supported TazUO 5.2.0 client skips. Each card keeps its regular radio or arrow button.

This release also includes the optional Thor companion and imported-save repair from 0.2.23–0.2.27 below. The companion is off by default. See the [instructions](UO-Memento-Mobile-0.3.2-Instructions.txt).

# UO Memento Thor 0.2.27 — Backpack and equipment controls

Tap ⋯ on Pack to use an item, move it between bags or equip it. Select a quantity and confirm before moving a stack. Use Equipped to return gear to the backpack. Open in game loads the current container through TazUO. The upper screen handles targets. Existing tracking, shortcuts and imported saves are preserved.

The companion checks the current character, item, destination and game state before dispatch. The local server decides the result. See [controls and installation](UO-Memento-Mobile-0.2.27-Instructions.txt).

# UO Memento Thor 0.2.26 — Imported save compatibility

An older save can include a Settings.cs that predates fields required by the installed server. Play and Start server now repair missing literal settings offline, including the upstream travel flag that caused CS0117 in World.cs. The same check runs before an imported save replaces the live world. The launcher uses matching source metadata, checks the candidate against all scripts and preserves an original settings copy before writing. Existing values and custom scripts stay in place.

Install over the previous Thor APK and launch the existing world. The first start can take longer while Mono checks the repair. See [instructions](UO-Memento-Mobile-0.2.26-Instructions.txt).

# UO Memento Thor 0.2.25 — Pack, tracking and touch shortcuts

Pack shows loaded bags, stacks, equipped items and weight. Star up to 24 item types per character to track totals by art and hue. The first three appear on Map and Status. Open bags in the game to load missing contents. Incomplete counts are marked.

Actions adds twelve nameable function keys and a browser for the keyboard bindings in your controller layers. Each tap sends one key or chord. Assign macros inside TazUO. The main game still handles item movement and equipment changes.

The signed Thor APK updates Thor 0.2.23 or 0.2.24 in place. See [setup and controls](UO-Memento-Mobile-0.2.25-Instructions.txt).

# UO Memento Mobile 0.2.24 — Complete session backup fix

After a session closes, a PRoot mount directory can remain inaccessible to the app. Session export now repairs those specific directories before reading them. Unrelated unreadable data still stops the export. The error identifies the affected path.

The Thor trial updates 0.2.23 in place. Mobile 0.2.22 is a separate app. Follow the [one-time recovery steps](UO-Memento-Mobile-0.2.24-Instructions.txt) if its export stops at `rootfs/opt/uo`.

# UO Memento Mobile 0.2.23 — Thor companion test

An optional lower-screen display adds a touch map, persistent vitals, character status and effects, skills with session changes, and the recent in-game journal. Turn it on in Client → Client options with Smooth world loading enabled. The gear menu hides or shows the display during play. No new Realm build or graphics changes are needed.

The separate UO Memento Thor trial uses a distinct package and does not replace the signed Recovery app. Follow [the session-copy and test instructions](UO-Memento-Mobile-0.2.23-Instructions.txt). Hardware acceptance is pending.

# UO Memento Mobile 0.2.22 — Official release

0.2.22 fixes runtime extraction on devices that deny hard-link creation, adds upstream/fork/custom Realm source selection and offline server compilation, and adds complete session backup and restore in Journal. The accepted Wine/FEX archive, application/signing identity, startup fixes, native rendering, audio, controls and tested map-loading optimization are retained.

## Runtime extraction

The client archive's 45 hard links and the Realm archive's six hard links now extract as independent ordinary files. Executable files use `0755`, other regular files use `0644`, and guest symbolic links are preserved. Copies count toward expanded-size and free-space limits. Both online and offline extraction use this behavior; the archives are unchanged and existing working runtimes do not need reinstalling.

Both exact runtime archives passed Java host extraction with simulated Android `EACCES` denial: 45/six independent byte-identical copies, 988/1,345 preserved guest symbolic links, and verified file sizes and modes. A physical Android 16 setup test remains pending.

## Realm setup and updates

Step 2 defaults to **Upstream**, `Jascen/ultima-memento`. **My source**, `Russianranger/ultima-memento`, and a custom public HTTPS Git URL remain available with a branch/tag/commit field. Preferences persist, and staged provenance and the installed build revision are reported separately. Choosing a source or updating the APK does not replace the installed server; **Pull & compile** performs the explicit update.

**Offline server setup → Import server source ZIP** validates and stages supported Memento source. **Compile staged server source** is the separate deployment step, using prepared Mono and imported client map files without a Git download. Online and offline updates compile candidates before activation and preserve the existing world and settings. Have runtimes, compiler, client and required .NET prepared before disconnecting.

## Complete session backup and restore

Journal's **Back up & export complete session** saves/closes the session and archives the installed Realm runtime/compiler, staged source and server build, world `Info`/`Saves`/`Backups`/`Data` and settings, imported client/assets, FEX/Wine runtime, Wine prefix, .NET, controller mappings and launcher/source choices. App exports, logs, temporary/staging state and downloadable Git caches are excluded. A persistent catalog supports later export and preview/restore, including retry after cancelling the external picker.

Preview works with runtimes closed and on a fresh setup. Archive contents are validated before closing the current session. Confirming restore saves/closes it and must create a complete local snapshot before replacing an existing installed Realm. Restore replaces the complete backed installation; components absent from the backup are removed. A fresh setup has no installed Realm to snapshot. Existing app export ZIPs remain available, including the automatic snapshot for later export.

Restoration stages and verifies the replacement before activation, restores portable launcher/controller preferences, and reloads server settings. A durable transaction record supports recovery after interruption. Sufficient additional app storage is needed for the imported ZIP, unpacked replacement and automatic backup alongside the existing installation, with a 128 MiB reserve. **Saves** remains the separate `Info`/`Saves`/`Backups` transfer flow.

## Existing map fix and device checks

The October 5 Thor comparison for 0.2.20 recorded three original file-length getters instead of 2,115 for completed map-1 chunks in emitted windows, with a cold-interior main-thread chunk peak of 5.795 ms versus the prior 6,578.185 ms. Marked outdoor/interior phases had no frame gaps of 250 ms or longer. The chunk-scoped cache, live first accesses, per-chunk refresh, reader replacement/disposal behavior and retained diagnostic path carry forward unchanged.

A separate initial-world frame lasted about 5.2 seconds, including 4.65 seconds in packet-55/network handling. This setup/backup update does not add a new client-performance optimization or claim to remove that remaining startup pause.

Install **UO-Memento-Mobile-0.2.22.apk** over the current app while keeping app data. Leave **Faster map loading** and **Smooth world loading** ON, **Cold-load timing (Thor test)** OFF for normal play, optional SDL OFF on Thor, and retain working graphics/audio/controller choices. Check a fresh startup, cold outdoor area and first interior visit, then warm revisits, save/close and persistence on relaunch. Check source/ref switching, offline staging/compilation, session export retry, preview/cancel and restore of a disposable session.

The existing client delta, host/Wine/FEX/both PRoot and packaged-APK release gates remain required, alongside extraction, Realm source, session archive/transaction and mobile UI checks. The 0.2.22 physical device pass remains pending.

See the [0.2.22 instructions](https://github.com/Russianranger/uo-android-launcher/releases/download/v0.2.22/UO-Memento-Mobile-0.2.22-Instructions.txt), [setup/session guide](https://github.com/Russianranger/uo-android-launcher/blob/main/docs/SETUP-AND-SESSION-0.2.22.md), [physical comparison](https://github.com/Russianranger/uo-android-launcher/blob/main/docs/THOR-0.2.20-ANALYSIS.md), and [map-cache qualification](https://github.com/Russianranger/uo-android-launcher/blob/main/docs/OPTIMIZATION-0.2.20.md). The [release and checksums](https://github.com/Russianranger/uo-android-launcher/releases/tag/v0.2.22) and download URLs are populated when 0.2.22 is published.
