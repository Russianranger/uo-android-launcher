#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p runtime-work/input-test
compiler=(javac)
if ! command -v javac >/dev/null; then compiler=(java -m jdk.compiler/com.sun.tools.javac.Main); fi
src=app/src/main/java/io/github/russianranger/trasc
"${compiler[@]}" -d runtime-work/input-test "$src"/{ControllerInput,DisplayInput,RfbConnection,ClientFrameStats}.java tests/{InputHostTest,CompanionShortcutHostTest}.java
java -cp runtime-work/input-test io.github.russianranger.trasc.InputHostTest
java -cp runtime-work/input-test io.github.russianranger.trasc.CompanionShortcutHostTest
