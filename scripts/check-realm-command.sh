#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
verify_dir="$(mktemp -d)"
trap 'rm -rf "$verify_dir"' EXIT
compiler=(javac)
if ! command -v javac >/dev/null; then compiler=(java -m jdk.compiler/com.sun.tools.javac.Main); fi
"${compiler[@]}" -d "$verify_dir" \
  app/src/main/java/io/github/russianranger/trasc/RealmCommand.java \
  tests/RealmCommandHostTest.java
java -cp "$verify_dir" io.github.russianranger.trasc.RealmCommandHostTest
