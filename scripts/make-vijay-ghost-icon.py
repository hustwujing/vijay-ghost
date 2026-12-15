#!/usr/bin/env python3
"""Extract the supplied ink illustration locally; preserve enclosed pale skin.

Requires Pillow and OpenCV. The background sample points are specific to the
user-supplied source, not a general-purpose portrait segmentation model.
"""
import pathlib
import cv2
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

ROOT=pathlib.Path(__file__).resolve().parents[1]
source=Image.open(ROOT/'assets/branding/vijay-ghost-source.png').convert('RGB')
rgb=np.asarray(source).astype(np.int16)
r,g,b=rgb[:,:,0],rgb[:,:,1],rgb[:,:,2]
paper=(r>185)&(g>160)&(b>110)&((r-g)<50)&((g-b)<60)&((r-b)<100)
count,labels,stats,centroids=cv2.connectedComponentsWithStats(paper.astype(np.uint8),8)
exterior=set(np.unique(np.concatenate((labels[0],labels[-1],labels[:,0],labels[:,-1]))))-{0}
alpha=np.asarray(Image.open(ROOT/'assets/branding/vijay-ghost-vision.png').getchannel('A')).copy()
# Restore enclosed pale skin regions that the subject model mistook for paper.
for x,y in [(693,889),(905,848),(707,1504)]:
    label=labels[y,x]
    if label and label not in exterior:
        region=cv2.dilate((labels==label).astype(np.uint8),np.ones((3,3),np.uint8))
        alpha[region>0]=255
# Clear the enclosed paper gap behind the hair, tassel and long red ribbon.
hole=labels[650,1100]
if hole and hole not in exterior: alpha[labels==hole]=0
mask=Image.fromarray(alpha)
# The right foot is cut by the original canvas edge; retain its visible skin.
ImageDraw.Draw(mask).polygon([(829,1476),(897,1477),(906,1500),(909,1520),
    (903,1534),(892,1541),(757,1541),(788,1521),(815,1503)],fill=255)
mask=mask.filter(ImageFilter.GaussianBlur(.35))
cutout=source.convert('RGBA');cutout.putalpha(mask)
bounds=mask.getbbox();cutout=cutout.crop(bounds)
cutout.save(ROOT/'assets/branding/vijay-ghost-cutout.png')

def icon(size,fraction):
    canvas=Image.new('RGBA',(size,size))
    scaled=cutout.copy();scaled.thumbnail((round(size*fraction),round(size*fraction)),Image.Resampling.LANCZOS)
    canvas.alpha_composite(scaled,((size-scaled.width)//2,(size-scaled.height)//2))
    return canvas

icon(1024,.9).save(ROOT/'assets/branding/vijay-ghost-icon.png')
preview=Image.new('RGB',(1024,1024),'white');draw=ImageDraw.Draw(preview)
for y in range(16):
    for x in range(16):
        if (x+y)%2==0:draw.rectangle((x*64,y*64,(x+1)*64-1,(y+1)*64-1),fill='#DDE1E6')
preview.paste(icon(1024,.9),mask=icon(1024,.9).getchannel('A'))
preview.save(ROOT/'assets/branding/vijay-ghost-preview.png')
for density,size in [('mdpi',48),('hdpi',72),('xhdpi',96),('xxhdpi',144),('xxxhdpi',192)]:
    for name in ['ic_launcher','ic_launcher_round']:
        icon(size,.88).save(ROOT/f'app/src/main/res/mipmap-{density}/{name}.png')
folder=ROOT/'app/src/main/res/drawable-nodpi';folder.mkdir(exist_ok=True)
icon(432,.88).save(folder/'vijay_ghost_launcher.png')
foreground=icon(432,.63);foreground.save(folder/'vijay_ghost_foreground.png')
mono=Image.new('RGBA',foreground.size,'white');mono.putalpha(foreground.getchannel('A'))
mono.save(folder/'vijay_ghost_monochrome.png')
print('Transparent cutout and launcher PNGs exported:',cutout.size)
