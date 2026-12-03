#!/usr/bin/env bash
# Compiles all HydraGrid sources into ./out with plain javac (no build tool).
set -euo pipefail
cd "$(dirname "$0")"

rm -rf out
mkdir -p out
# --release 17 keeps the bytecode compatible with the Java 17 runtime used in Docker.
javac --release 17 -Xlint:all -Werror -d out $(find src -name '*.java')
echo "Build OK: $(find out -name '*.class' | wc -l) classes in out/"
