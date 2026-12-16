# Pre-upscale lifestyle photos 2x (Lanczos + gentle unsharp) so Chromium downsamples instead of upscaling.
from PIL import Image, ImageFilter
import os
A=os.path.join(os.path.dirname(__file__),'..','assets'); O=os.path.join(os.path.dirname(__file__),'img')
for n in ['life-cafe-owner','life-birthday','life-team-manager']:
    im=Image.open(f'{A}/{n}.png').convert('RGB')
    im=im.resize((im.width*2,im.height*2),Image.LANCZOS).filter(ImageFilter.UnsharpMask(radius=2.0,percent=55,threshold=2))
    im.save(f'{O}/{n}.jpg',quality=93); print(n,im.size)
