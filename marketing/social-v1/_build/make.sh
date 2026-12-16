#!/bin/bash
# usage: make.sh name [hook]  -> ../out/<name>.mp4 (hook given => ../out/alt/<name>-hook-<hook>.mp4, re-rendering only first 2s)
set -e; cd "$(dirname "$0")"
N=$1; HK=$2; HF=${3:-60}; PAGE=$N.html; export PATH=$PATH
if [ -z "$HK" ]; then
  D=/tmp/frames/$N; rm -rf $D; mkdir -p $D
  node render.js $PAGE $D 0 0 "?h=a" >/dev/null
  TOT=$(python3 -c "import json;print(round(json.load(open('$D.json'))['dur']*30))"); HALF=$((TOT/2))
  node render.js $PAGE $D 0 $HALF "?h=a" & P1=$!
  node render.js $PAGE $D $HALF $TOT "?h=a" & P2=$!
  wait $P1 $P2
  python3 audio.py $D.json /tmp/frames/$N.wav
  ffmpeg -y -loglevel error -framerate 30 -i $D/f%04d.jpg -i /tmp/frames/$N.wav -c:v libx264 -preset medium -crf 18 -pix_fmt yuv420p -profile:v high -r 30 -c:a aac -b:a 128k -movflags +faststart -shortest ../out/$N.mp4
else
  D=/tmp/frames/$N-$HK; rm -rf $D; mkdir -p $D
  node render.js $PAGE $D 0 $HF "?h=$HK"
  M=/tmp/frames/$N; for f in $(seq $HF $(( $(ls $M | grep -c jpg) -1 ))); do ln -sf $M/f$(printf %04d $f).jpg $D/f$(printf %04d $f).jpg; done
  python3 -c "
import json;m=json.load(open('$D.json'));print(m['dur'])"
  python3 audio.py $D.json /tmp/frames/$N-$HK.wav
  ffmpeg -y -loglevel error -framerate 30 -i $D/f%04d.jpg -i /tmp/frames/$N-$HK.wav -c:v libx264 -preset medium -crf 18 -pix_fmt yuv420p -profile:v high -r 30 -c:a aac -b:a 128k -movflags +faststart -shortest ../out/alt/$N-hook-$HK.mp4
fi
echo made $N $HK
