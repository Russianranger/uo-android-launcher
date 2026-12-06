# Companion display tests

These isolated Robolectric tests use Android 13 with native graphics, the production presentation, display manager and map views. A fake runtime and reader count active subscriptions without starting a game or writing any session data. The tests do not require a game installation. They cannot validate controller routing on physical hardware or communication with the Wine client.

Use JDK 17 or 21. Set `ANDROID_JAR` to an absolute SDK platform jar path and `ROBOLECTRIC_CP` to an absolute classpath containing JUnit 4.13.2, Robolectric 4.15.1, its runtime dependencies, the AndroidX test monitor and Espresso idling resource AARs' extracted classes jars, and the Android 13 framework jar. The tested preinstrumented framework was `android-all-instrumented-13-robolectric-9030017-i7.jar`.

Run `tests/companion-ui/run.sh`. Additional arguments are passed to Java. Use `-Drobolectric.offline=true -Drobolectric.dependency.dir=/path/to/framework-directory` for an offline run, and optionally `-Dcompanion.screenshots=/absolute/output/directory` to save the synthetic screen captures.

The map test decodes a synthetic 7170 × 4098 PNG using the native Android graphics path, verifies marker placement, dispatches drag and pinch events, changes facets and tests stale work after logout. The second JVM loads the production companion reader without any fake classes. It checks session markers, stale and replayed data, logout, malformed files and symlink refusal.

The inventory tests cover nested bags, character-specific tracking, partial counts, scrolling and synthetic item artwork in both asset formats. The action tests exercise key labels, controller layers, tap handling and stale views. A combined display test follows a starred item onto Map and Status, taps a named function key and switches characters. Run `bash scripts/check-input.sh` from the repository root to verify the corresponding wire events and held-key behavior.

The Pack action tests cover local bag browsing, explicit game actions, choosing a destination and quantity, stale controls and acknowledgements. The standalone reader suite checks single-flight publication, receipt matching, visibility, snapshot freshness and cleanup. The managed companion probe checks the matching game operations against TazUO’s own in-memory output at both refresh rates.
