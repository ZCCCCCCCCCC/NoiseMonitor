#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
d=$(mktemp -d)
trap 'rm -rf -- "$d"' EXIT
src=app/src/main/java/com/zcc/noisemonitor
kotlinc "$src"/{Dsp,Detector,AudioRing,Vibrations,CaseFormat}.kt tools/{CaseCheck,CaseSoak}.kt -include-runtime -d "$d/test.jar"
java -Xms24m -Xmx48m -cp "$d/test.jar" com.zcc.noisemonitor.CaseCheckKt
java -Xms24m -Xmx48m -cp "$d/test.jar" com.zcc.noisemonitor.CaseSoakKt
python3 tools/check-schema.py
