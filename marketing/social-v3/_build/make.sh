#!/bin/bash
# usage: make.sh <id 01..08>  -> ../out/<file>.mp4   (renders frames in 2 parallel shards; 2 CPUs)
set -e; cd "$(dirname "$0")"
ID=$1; D=/tmp/fr3/$ID; mkdir -p /tmp/fr3; rm -rf $D; mkdir -p $D
node render.js v3.html $D 0 0 "?id=$ID" >/dev/null
TOT=$(python3 -c "import json;print(round(json.load(open('$D.json'))['dur']*30))"); H=$((TOT/2))
node render.js v3.html $D 0 $H "?id=$ID" >/dev/null & P1=$!
node render.js v3.html $D $H $TOT "?id=$ID" >/dev/null & P2=$!
wait $P1 $P2
python3 audio.py $D.json $D.wav
NAME=$(node -e "global.window={};eval(require('fs').readFileSync('data.js','utf8').replace(/const /g,'global.'));console.log(VIDEOS['$ID'].file)")
mkdir -p ../out
ffmpeg -y -loglevel error -framerate 30 -i $D/f%04d.jpg -i $D.wav -c:v libx264 -preset medium -crf 18 -pix_fmt yuv420p -profile:v high -r 30 -c:a aac -b:a 160k -movflags +faststart -shortest ../out/$NAME.mp4
echo made ../out/$NAME.mp4
