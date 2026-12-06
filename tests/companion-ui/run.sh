#!/usr/bin/env bash
# Run in isolation from the APK so the fake runtime/reader can never be packaged.
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_JAR:?Set ANDROID_JAR to the SDK platform android.jar (API 35 or newer)}"
: "${ROBOLECTRIC_CP:?Set ROBOLECTRIC_CP to the JUnit and Robolectric runtime classpath}"
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
src=../../app/src/main/java/io/github/russianranger/trasc
javac --release 17 -cp "$ANDROID_JAR" -d "$out" "$src"/{LocalLogs,LogRetention,ControllerInput,DisplayInput}.java \
    "$src"/Companion{MapCache,MapCamera,MapView,Presentation,Displays,ActionsView,Labels,ItemView}.java "$src"/CompanionInventory*.java Fakes.java
javac --release 17 -proc:none -cp "$out:$ROBOLECTRIC_CP" -d "$out" Companion{Ui,MapAndroid,Inventory,InventoryArt,Actions}Test.java
java "$@" -cp "$out:$ROBOLECTRIC_CP" org.junit.runner.JUnitCore io.github.russianranger.trasc.Companion{Ui,MapAndroid,Inventory,InventoryArt,Actions}Test
# Exercise the real file observer separately from the display lifecycle fakes.
mkdir -p "$out/feed"
javac --release 17 -proc:none -cp "$ANDROID_JAR:$ROBOLECTRIC_CP" -d "$out/feed" "$src/CompanionReader.java" CompanionFeedTest.java
java "$@" -cp "$out/feed:$ROBOLECTRIC_CP" org.junit.runner.JUnitCore io.github.russianranger.trasc.CompanionFeedTest
