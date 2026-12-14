#!/usr/bin/env bash
# Compile SetupProgress and GpuSupport without Android: Build step completion and
# when experimental Mali graphics apply.
set -euo pipefail
cd "$(dirname "$0")/.."
verify_dir="$(mktemp -d)"
trap 'rm -rf "$verify_dir"' EXIT
compiler=(javac)
if ! command -v javac >/dev/null; then compiler=(java -m jdk.compiler/com.sun.tools.javac.Main); fi
"${compiler[@]}" -d "$verify_dir" \
  app/src/main/java/io/github/russianranger/trasc/SetupProgress.java \
  app/src/main/java/io/github/russianranger/trasc/GpuSupport.java \
  tests/SetupProgressHostTest.java tests/GpuSupportHostTest.java
java -cp "$verify_dir" io.github.russianranger.trasc.SetupProgressHostTest
java -cp "$verify_dir" io.github.russianranger.trasc.GpuSupportHostTest
