#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
build=$(mktemp -d)
trap 'rm -r -- "$build"' EXIT
kotlinc app/src/main/java/com/zcc/noisemonitor/Dsp.kt tools/DspCheck.kt -include-runtime -d "$build/check.jar"
java -Xms24m -Xmx48m -jar "$build/check.jar" "$@"
