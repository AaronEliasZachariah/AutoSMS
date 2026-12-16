#!/bin/bash
# usage: vsheet.sh video.mp4 out.png [fps=2] [cols=8]
V=$1; O=$2; F=${3:-2}; C=${4:-8}; T=$(mktemp -d)
ffmpeg -loglevel error -i $V -vf fps=$F,scale=216:-1 $T/f%03d.png
python3 - "$T" "$O" "$F" "$C" <<'P'
import sys,glob
from PIL import Image,ImageDraw
T,O,F,C=sys.argv[1],sys.argv[2],float(sys.argv[3]),int(sys.argv[4])
fs=sorted(glob.glob(T+'/f*.png'));ims=[Image.open(f).convert('RGB') for f in fs]
w,h=ims[0].size;rows=(len(ims)+C-1)//C
S=Image.new('RGB',(C*(w+6)+6,rows*(h+22)+6),(30,30,38));d=ImageDraw.Draw(S)
for i,im in enumerate(ims):
    x=6+(i%C)*(w+6);y=6+(i//C)*(h+22);S.paste(im,(x,y+18));d.text((x+2,y+3),f't={i/F:.1f}s',fill=(255,255,255))
S.save(O)
P
rm -rf $T
