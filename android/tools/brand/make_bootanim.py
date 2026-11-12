#!/usr/bin/env python3
"""Polyorama boot animation frames (agent brand/BootAnim, HY450 boot splash).

    python3 -I make_bootanim.py [out_dir] [light.ttf]     (default out: ../../agent/src/bootanim)

Design: black canvas, light wordmark, a crisp cyan sweep along a faint track; no flashes.
Writes desc.txt + part0/ (one full frame, played once) + part1/ (sweep loop). No fade-in: the
power-on logo before Android (u-boot bootlogo.bmp) is this very frame, so the animation must take
over from it without going dark first (owner 2026-11-12). The agent's Gradle task
`bootAnim` packs them into assets/bootanimation.zip (entries stored, as the boot animation wants).
"""
import os, sys
from PIL import Image, ImageDraw, ImageFont

W, H, FPS = 1920, 1080, 24
BLACK=(0,0,0); TEXT=(0xD9,0xD9,0xD9); FAINT=(0x2E,0x2E,0x2E); CYAN=(0x3F,0xD8,0xE8)
HERE=os.path.dirname(os.path.abspath(__file__))
OUT=sys.argv[1] if len(sys.argv)>1 else os.path.join(HERE,"..","..","agent","src","bootanim")
LIGHT=sys.argv[2] if len(sys.argv)>2 else "/usr/share/fonts/TTF/NotoSans-Light.ttf"

os.makedirs(OUT, exist_ok=True)
for d in ("part0","part1"):
    p=os.path.join(OUT,d); os.makedirs(p, exist_ok=True)
    for f in os.listdir(p): os.remove(os.path.join(p,f))

word="Polyorama"
font=ImageFont.truetype(LIGHT, 150)
# measure, with light letter-spacing
LS=10
def draw_word(draw, cx, cy, alpha):
    # total width with letter spacing
    widths=[draw.textlength(ch, font=font) for ch in word]
    total=sum(widths)+LS*(len(word)-1)
    x=cx-total/2
    col=tuple(int(c*alpha) for c in TEXT)
    for ch,wd in zip(word,widths):
        draw.text((x, cy), ch, font=font, fill=col, anchor="lm")
        x+=wd+LS
    return total

CX, CY = W//2, int(H*0.46)
TRACK_W=560; TRACK_Y=int(H*0.46)+130; TRACK_X0=CX-TRACK_W//2

def base(alpha_word=1.0, alpha_track=1.0):
    img=Image.new("RGB",(W,H),BLACK); dr=ImageDraw.Draw(img)
    draw_word(dr, CX, CY, alpha_word)
    # faint track line (thin, crisp)
    tc=tuple(int(c*alpha_track) for c in FAINT)
    dr.rectangle([TRACK_X0, TRACK_Y, TRACK_X0+TRACK_W, TRACK_Y+2], fill=tc)
    return img, dr

def save(img, part, i):
    img.save(os.path.join(OUT,part,"%04d.png"%i), optimize=True)

# part0: the wordmark and its track at full, the same frame as the power-on logo (play once)
N0=1
img,_=base(1.0, 1.0)
save(img,"part0",0)

# part1: cyan highlight sweeps along the track (loop)
N1=48; SEG=120
for i in range(N1):
    t=i/N1
    img,dr=base(1.0,1.0)
    # highlight segment position (eased back-and-forth feel via smooth wrap)
    import math
    # travel left->right then fade/wrap; use smoothstep on a ping sweep
    pos = TRACK_X0 + (TRACK_W-SEG) * (0.5-0.5*math.cos(t*2*math.pi))
    x0=int(pos); x1=int(pos+SEG)
    # soft-ended segment: draw with slight alpha ramp at ends
    for xx in range(x0,x1):
        d=min(xx-x0, x1-xx)/ (SEG/2)
        a=max(0.0,min(1.0,d*1.2))
        col=tuple(int(c*a) for c in CYAN)
        dr.line([xx,TRACK_Y,xx,TRACK_Y+2], fill=col)
    save(img,"part1",i)

# desc.txt: w h fps ; p <count> <pause> <folder>
desc="%d %d %d\np 1 0 part0\np 0 0 part1\n"%(W,H,FPS)
open(os.path.join(OUT,"desc.txt"),"w").write(desc)

print("frames part0=%d part1=%d -> %s"%(N0,N1,OUT))
