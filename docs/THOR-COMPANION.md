# Thor companion implementation

The launcher enables a separate Android Presentation only during an opted-in game launch. It accepts one non-primary, non-game presentation display with physical mode 1240 × 1080 in either orientation. A non-focusable window keeps touch gestures local. The existing controller focus-loss protections remain in place. The gear toggle, activity pause, session exit and display removal stop the reader and dismiss the window. Reattachment checks eligibility again.

The existing checksum-qualified frame helper reads the in-process TazUO 5.2.0 world after Update. A worker binds to the client's actual model. The game thread copies bounded data, never performs file I/O, and never waits for the map generator. A single replaceable pending snapshot limits backlog. The worker publishes versioned JSON by atomic replacement in the private, per-launch /session directory. The visibility marker must match the session ID. File observation and a watchdog reject stale sequences and clear the panel after four seconds without fresh data. The companion requires no new network listener, public web map or plugin configuration.

Vitals and position update at up to 2 or 5 Hz. Detailed rows refresh about once a second. The companion keeps up to 100 skill entries, 24 effects and the most recent 32 journal lines. Data is transient, excluded from session archives and diagnostic exports. Fixed MEMENTO_COMPANION events in client-wine.log identify helper readiness, the first published player and map, and failure types without the payload.

The Map page accepts only the running client's current, content-keyed PNG beneath its imported executable. It checks the active facet, image header, dimensions and end marker. Decode is off the UI thread with a 2048-pixel maximum side. Map generation remains under TazUO's control. A cold or changed facet can require opening the in-game map first. The coordinate label uses the client map number because Memento realms can share a map ID. A changed character or facet invalidates outstanding work.

## Pack and Actions

Once per second the helper walks only the current character’s equipment and backpack tree in breadth-first order. It follows at most 256 links and emits at most 192 rows. A 128 KiB frame limit protects the Android reader. If a frame would exceed the limit, the worker retains a safe prefix of inventory rows and flags it as partial. Cached labels and existing item data avoid tooltip requests and opening containers. The Android list loads available MUL or UOP art off the UI thread and uses local symbols as a fallback.

The Tracked view counts matching artwork and hue across reachable bags. Incomplete results are lower bounds or unknowns. Up to 24 favorites are stored locally by character serial and name in Android preferences. The first three appear on Map and Status. Favorites stay on this installation. Optional F1–F12 captions are launcher settings and travel with a complete session export.

Actions starts with twelve function keys and can follow or browse the existing controller layers. Only a deliberate tap can send a keyboard binding. A fresh player, visible Actions page, focused game and live connection are required. DisplayInput rejects held-key conflicts and modifiers already down. RfbConnection writes each press and release together over the existing input connection. Macro definitions remain in TazUO.

## Item requests

A bag row browses known items locally. Opening a container in game, using an item, moving a stack, equipping or unequipping each requires an explicit tap. The display must be showing Pack with a fresh player, the main game must have input focus and the helper must advertise item support. The Android reader verifies the selected item and destination, then atomically publishes a single request to `companion.item.json` in the private session directory. The command carries numeric identifiers and an allowed action. No script text, coordinates or game packets are accepted.

The worker claims the request once, checks the launch token and increasing ID and matches it to an actual published inventory frame no older than three seconds. This includes any truncation for the frame size limit. The game thread has half a second to take the request. It rechecks the live character, inventory revision, slot, quantity, container chain and game state, then uses the client's own DoubleClick or MoveRequest operation. Existing targeting, dragging, cooldown and modal state can block the action. An occupied slot must be cleared first. The companion never retries a tap.

The next feed includes a receipt tied to the request ID. Sent indicates client dispatch. Normal game updates and the server determine the resulting inventory. Tracked totals remain display-only because they can combine several different stacks. Item requests and receipts are transient and stay out of support logs and backups.

## Building and validating

Use the existing runtime asset preparation from the Android workflow. For a side-by-side test, build with `gradle -PthorTrial=true :app:assembleRelease :app:lintRelease` and sign the unsigned APK privately with the Thor test identity. The normal application ID is unchanged when this property is omitted. For a Thor update compare the package and signer against the previous Thor APK. The separate Mobile package uses its own signing identity. Keep keys and personal client files out of source control.

- Run `python3 -m unittest discover -s tests`, `bash scripts/check-companion-map.sh`, `bash scripts/check-input.sh`, and `bash scripts/check-session-archive.sh`.
- Fetch the pinned client assemblies with `python3 scripts/fetch-music-fixture.py runtime-work/music-fixture/original`. Run `dotnet run --project diagnostics/frame-budget/companion-probe/CompanionProbe.csproj -c Release -- runtime-work/music-fixture/original 5` and repeat with 2. This uses synthetic character values on the real client model and checks item operations against its in-memory outgoing buffer with no server connection.
- Run the [Android 13 tests](../tests/companion-ui/README.md) and the Chromium launcher suite. Run `bash scripts/check-client-assets.sh path/to/signed.apk` after preparing the helper and client fixtures.
- Validate simultaneous touch/controller use, Wine/FEX updates, sustained performance and save/relaunch on a physical Thor. Host simulations cannot establish those results.
