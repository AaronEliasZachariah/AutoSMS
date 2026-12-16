# usage: sheet.py out.png cols thumbW file1 file2 ...  (contact sheet with filename captions)
import sys
from PIL import Image, ImageDraw
out,cols,tw=sys.argv[1],int(sys.argv[2]),int(sys.argv[3]);fs=sys.argv[4:]
ims=[Image.open(f).convert('RGB') for f in fs]
th=max(int(i.height*tw/i.width) for i in ims)
rows=(len(ims)+cols-1)//cols
S=Image.new('RGB',(cols*(tw+10)+10,rows*(th+34)+10),(40,40,48));d=ImageDraw.Draw(S)
for k,(f,i) in enumerate(zip(fs,ims)):
    x=10+(k%cols)*(tw+10);y=10+(k//cols)*(th+34)
    S.paste(i.resize((tw,int(i.height*tw/i.width)),Image.LANCZOS),(x,y+22));d.text((x,y+4),f.split('/')[-1],fill=(255,255,255))
S.save(out)
