#!/usr/bin/env bash
# Retrieves CC0 fixture recordings for the optional DSP test (not bundled in the app).
set -euo pipefail
dest=$(mkdir -p "${1:-fixtures}"; cd "${1:-fixtures}"; pwd)
work=$(mktemp -d)
trap 'rm -r -- "$work"' EXIT
for n in 01 02 03 04 05 06; do
  curl -fsSL "https://opengameart.org/sites/default/files/$n-footstep.ogg" -o "$work/$n.ogg"
  ffmpeg -v error -i "$work/$n.ogg" -ac 1 -ar 48000 -af apad -t 1.2 -f s16le "$work/$n.pcm"
done
cat "$work"/0{1,2,3,4,5,6}.pcm > "$dest/footsteps.pcm"
curl -fsSL https://cdn.freesound.org/previews/457/457042_9159316-hq.mp3 -o "$work/door.mp3"
ffmpeg -y -v error -i "$work/door.mp3" -ac 1 -ar 48000 -f s16le "$dest/door.pcm"
