#!/usr/bin/env bash
# Compile ClientCommand without Android and run its host test. Arguments after the
# script name are passed to the test, so "--print ..." and "--print-options" work too.
set -euo pipefail
cd "$(dirname "$0")/.."
verify_dir="$(mktemp -d)"
trap 'rm -rf "$verify_dir"' EXIT
compiler=(javac)
if ! command -v javac >/dev/null; then compiler=(java -m jdk.compiler/com.sun.tools.javac.Main); fi
"${compiler[@]}" -d "$verify_dir" \
  app/src/main/java/io/github/russianranger/trasc/ClientCommand.java \
  tests/ClientCommandHostTest.java
java -cp "$verify_dir" io.github.russianranger.trasc.ClientCommandHostTest "$@"
