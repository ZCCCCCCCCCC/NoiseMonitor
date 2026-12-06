#!/usr/bin/env bash
set -euo pipefail
repo=$(cd "$(dirname "$0")/.." && pwd)
zip=$1; shift
temp=$(mktemp -d)
trap 'rm -rf -- "$temp"' EXIT
app="$repo/app/src/main/java/com/zcc/noisemonitor"
kotlinc "$app/Dsp.kt" "$app/Detector.kt" "$repo/tools/RunRegression.kt" -include-runtime -d "$temp/run.jar"
python3 "$repo/tools/extract-probes.py" "$zip" >"$temp/input.csv"
java -jar "$temp/run.jar" "$temp/input.csv" "$@"
