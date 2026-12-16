#!/bin/bash
# usage: make_video.sh name page.html W H DUR [query]   -> ../out/video/name.mp4  (2 parallel renderers)
set -e
cd "$(dirname "$0")"
N=$1; PAGE=$2; W=$3; H=$4; DUR=$5; Q=$6; FPS=30
D=/tmp/frames/$N; rm -rf $D; mkdir -p $D
TOT=$((DUR*FPS)); HALF=$((TOT/2))
node render_frames.js $PAGE $D $W $H $FPS $DUR 0 $HALF "$Q" &
node render_frames.js $PAGE $D $W $H $FPS $DUR $HALF $TOT "$Q" &
wait
ffmpeg -y -loglevel error -framerate $FPS -i $D/f%04d.jpg -f lavfi -i anullsrc=channel_layout=stereo:sample_rate=44100 \
  -t $DUR -c:v libx264 -preset slow -crf 17 -pix_fmt yuv420p -profile:v high -r $FPS -movflags +faststart \
  -c:a aac -b:a 96k -shortest ../out/video/$N.mp4
echo done $N
