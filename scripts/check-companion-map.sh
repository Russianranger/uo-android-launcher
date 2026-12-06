#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
out=runtime-work/companion-map-test
mkdir -p "$out"
compiler=(javac)
if ! command -v javac >/dev/null; then compiler=(java -m jdk.compiler/com.sun.tools.javac.Main); fi
src=app/src/main/java/io/github/russianranger/trasc
"${compiler[@]}" -d "$out" "$src"/{LocalLogs,LogRetention,CompanionMapCache,CompanionMapCamera}.java tests/CompanionMapHostTest.java
java -Djava.awt.headless=true -cp "$out" io.github.russianranger.trasc.CompanionMapHostTest
