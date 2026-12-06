# Thor companion implementation

The launcher enables a separate Android Presentation only during an opted-in game launch. It accepts one non-primary, non-game presentation display with physical mode 1240 × 1080 in either orientation. A non-focusable window keeps touch gestures local. The existing controller focus-loss protections remain in place. The gear toggle, activity pause, session exit and display removal stop the reader and dismiss the window. Reattachment checks eligibility again.

The existing checksum-qualified frame helper reads the in-process TazUO 5.2.0 world after Update. A worker binds to the client's actual model. The game thread copies bounded data, never performs file I/O, and never waits for the map generator. A single replaceable pending snapshot limits backlog. The worker publishes versioned JSON by atomic replacement in the private, per-launch /session directory. The visibility marker must match the session ID. File observation and a watchdog reject stale sequences and clear the panel after four seconds without fresh data. No new listener, game commands, world mutation, public web map or plugin configuration is involved.

Vitals and position update at up to 2 or 5 Hz. Detailed rows refresh about once a second. The companion keeps up to 100 skill entries, 24 effects and the most recent 32 journal lines. Data is transient, excluded from session archives and diagnostic exports. Fixed MEMENTO_COMPANION events in client-wine.log identify helper readiness, the first published player and map, and failure types without the payload.

The Map page accepts only the running client's current, content-keyed PNG beneath its imported executable. It checks the active facet, image header, dimensions and end marker. Decode is off the UI thread with a 2048-pixel maximum side. Map generation remains under TazUO's control. A cold or changed facet can require opening the in-game map first. The coordinate label uses the client map number because Memento realms can share a map ID. A changed character or facet invalidates outstanding work.

## Building and validating

Use the existing runtime asset preparation from the Android workflow. For a side-by-side test, build with `gradle -PthorTrial=true :app:assembleRelease :app:lintRelease` and sign the unsigned APK privately with the Thor test identity. The normal application ID is unchanged when this property is omitted. Compare the certificate against 0.2.22 before offering any build as an in-place update. Keep keys and personal client files out of source control.

- Run `python3 -m unittest discover -s tests`, `bash scripts/check-companion-map.sh`, `bash scripts/check-input.sh`, and `bash scripts/check-session-archive.sh`.
- Fetch the pinned client assemblies with `python3 scripts/fetch-music-fixture.py runtime-work/music-fixture/original`. Run `dotnet run --project diagnostics/frame-budget/companion-probe/CompanionProbe.csproj -c Release -- runtime-work/music-fixture/original 5` and repeat with 2. This uses synthetic character values on the real client model.
- Run the [Android 13 tests](../tests/companion-ui/README.md) and the Chromium launcher suite. Run `bash scripts/check-client-assets.sh path/to/signed.apk` after preparing the helper and client fixtures.
- Validate simultaneous touch/controller use, Wine/FEX updates, sustained performance and save/relaunch on a physical Thor. Host simulations cannot establish those results.
