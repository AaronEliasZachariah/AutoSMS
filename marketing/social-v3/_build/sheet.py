# usage: sheet.py out.png img1 img2 ...  (grid, 4 columns, 0.33 scale, with safe-zone guides)
import sys
from PIL import Image,ImageDraw
out,*ims=sys.argv[1:];W,H=360,640;cols=min(int(__import__("os").environ.get("COLS",4)),len(ims));rows=(len(ims)+cols-1)//cols
S=Image.new('RGB',(cols*(W+8),rows*(H+8)),(40,40,40))
for i,p in enumerate(ims):
    im=Image.open(p).convert('RGB').resize((W,H),Image.LANCZOS);d=ImageDraw.Draw(im)
    d.rectangle([0,0,W-1,H*.1],outline=(255,0,0));d.rectangle([0,H*.8,W,H],outline=(255,0,0));d.line([W*.85,0,W*.85,H],fill=(255,0,0))
    S.paste(im,((i%cols)*(W+8)+4,(i//cols)*(H+8)+4))
S.save(out)
