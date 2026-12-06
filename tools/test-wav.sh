#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
kotlinc app/src/main/java/com/zcc/noisemonitor/WavClip.kt tools/WavCheck.kt -include-runtime -d "$work/check.jar"
java -jar "$work/check.jar" "$work/clips"
python3 tools/check-wav.py "$work/clips"
