#!/bin/bash
# usage: qa.sh <mp4> <outsheet.png> : 16 evenly spaced frames, grid with safe-zone guides
cd "$(dirname "$0")"; M=$1; O=$2; T=/tmp/qa_$$; mkdir -p $T
D=$(ffprobe -v error -show_entries format=duration -of csv=p=0 $M)
for i in $(seq 0 15); do ts=$(python3 -c "print(round(($i+.5)*$D/16,2))"); ffmpeg -y -loglevel error -ss $ts -i $M -frames:v 1 $T/f$(printf %02d $i).png; done
python3 sheet.py $O $T/f*.png; rm -rf $T
