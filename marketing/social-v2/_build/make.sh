#!/bin/bash
# usage: make.sh <page-name> [variant a|b|c] [outdir]  -> ../out/<name>.mp4 (variant!=a => ../out/alt/<name>-hook-<v>.mp4)
set -e; cd "$(dirname "$0")"
N=$1; V=${2:-a}; export PYTHONWARNINGS=ignore
python3 tts.py $N $V 2>&1 | grep -v -i -E "deprec|import piper"
D=/tmp/fr2/$N-$V; rm -rf $D; mkdir -p $D
node render.js $N.html $D 0 0 "?v=$V" >/dev/null
TOT=$(python3 -c "import json;print(round(json.load(open('$D.json'))['dur']*30))"); H=$((TOT/3))
node render.js $N.html $D 0 $H "?v=$V" >/dev/null & P1=$!
node render.js $N.html $D $H $((2*H)) "?v=$V" >/dev/null & P2=$!
node render.js $N.html $D $((2*H)) $TOT "?v=$V" >/dev/null & P3=$!
wait $P1 $P2 $P3
python3 audio2.py $D.json vo/$N-$V.wav $D.wav
OUT=../out/$N.mp4; [ "$V" != "a" ] && OUT=../out/alt/$N-hook-$V.mp4
ffmpeg -y -loglevel error -framerate 30 -i $D/f%04d.jpg -i $D.wav -c:v libx264 -preset medium -crf 19 -pix_fmt yuv420p -profile:v high -r 30 -c:a aac -b:a 160k -movflags +faststart -shortest $OUT
echo made $OUT
